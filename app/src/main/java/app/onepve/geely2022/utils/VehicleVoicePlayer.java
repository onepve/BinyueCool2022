package app.onepve.geely2022.utils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

import org.json.JSONObject;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * 车辆语音播报器（只播车机内置原声短音频）
 *
 * 仲裁架构 (v2)：对外公开 API (play / stopCurrentVoice) 全部
 * 收敛进 VoiceArbiter 单线程仲裁状态机，彻底修复以下历史缺陷：
 *  - 低优先级 else 分支会打断 P0 (旧代码无差别 stopCurrentVoice)
 *  - isPlaying() 在 prepare 阶段抛 IllegalStateException (不再参与仲裁判断)
 *  - 准备中的请求不占位 (PREPARING 态占位，抢占照常生效)
 *  - 过期队列回调会错清新会话 (generation 单调代数校验)
 *  - TTS 任意 onDone 都释放当前焦点 (onDone 与 generation 绑定，仅当前代生效)
 *  - 6s 超时把错误当完成 (超时是失败兜底，按 finish 处理并记录日志，出队照常衔接)
 *
 * 外部流避让：
 *  - 通话/VoIP/HFP：ExternalAudioDetector 检测，非 P0 全部闭嘴，P0 仅 best-effort。
 *  - 蓝牙 A2DP 活跃时免申请焦点 (防 AVRCP 反向下发暂停手机播放)。
 *
 * 音频解析：语音主题包与自定义音频已整体下线，直接读内置 assets；
 * 未命中任何内置音频时静默收场，绝不回落系统 TTS。（内置原声按版本号覆盖更新）
 */
public class VehicleVoicePlayer {

    /**
     * 归一化声效键：播放侧传文件名（gear_r.mp3），配置端存裸 key（gear_r）。
     * 不归一化就会查找错位、每声效的输出通道选择永远不生效。
     * 仅剥离已知音频后缀（与 aaptOptions noCompress 的 mp3/wav/ogg 对齐）；null / 空串 / 未知后缀原样返回。
     */
    private static String normalizeVoiceKey(String voiceType) {
        if (voiceType == null || voiceType.isEmpty()) {
            return voiceType;
        }
        String lower = voiceType.toLowerCase();
        for (String ext : new String[]{".mp3", ".wav", ".ogg", ".m4a"}) {
            if (lower.endsWith(ext)) {
                return voiceType.substring(0, voiceType.length() - ext.length());
            }
        }
        return voiceType;
    }

    public static AudioAttributes getVoiceAudioAttributes(Context context, String voiceType) {
        String channel = "music";
        try {
            SharedPreferences prefs = PrefUtils.getAppPreferences(context);
            // 每声效独立声道（voice_item_channel_<key>）优先；未设置则跟随全局语音通道
            // 归一化：voiceType 可能是文件名（gear_r.mp3），配置端存裸 key（gear_r），需先归一化才能命中。
            String key = normalizeVoiceKey(voiceType);
            String per = (key == null || key.isEmpty())
                    ? null : prefs.getString("voice_item_channel_" + key, null);
            channel = (per != null && !per.isEmpty())
                    ? per : prefs.getString("voice_audio_channel", "music");
        } catch (Exception ignored) {}

        AudioAttributes.Builder builder = new AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH);

        // 倒车挡核心铁律：回归默认媒体声道 (USAGE_MEDIA / STREAM_MUSIC)！
        // 实车证实：挂R挡时原厂倒车雷达与AVM独占系统通知通道，若倒挡走通知流会被系统底层互斥挂起，切回N挡雷达释放瞬间才突发滞后大声爆音！
        // 例外：用户对该声效显式选了「通知」声道（voice_item_channel_*），视为知情选择，予以放行。
        if ("notification".equals(channel)) {
            builder.setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT);
        } else if ("nav".equals(channel)) {
            builder.setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE);
        } else {
            // 默认走媒体主通道，保证车机主功放喇叭 100% 放出温润声音，永不静音！倒车挡亦走媒体主通道！
            builder.setUsage(AudioAttributes.USAGE_MEDIA);
        }
        return builder.build();
    }

    public static AudioAttributes getVoiceAudioAttributes(Context context) {
        return getVoiceAudioAttributes(context, null);
    }

    private static final String TAG = "VehicleVoicePlayer";
    private static VehicleVoicePlayer instance;

    private final Context context;
    private final AudioManager audioManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private MediaPlayer currentMediaPlayer = null;
    private final Object playerLock = new Object();
    private final java.util.concurrent.atomic.AtomicInteger playSessionId = new java.util.concurrent.atomic.AtomicInteger(0);
    // 物理掐断时刻 (单调时钟毫秒) 与抢占静音间隙。
    // 【2026-12-09 实车日志 722815 修正】原抢占路径是 stop() 紧接 begin()，中间 0ms：
    // 车机音频底层从 stop() 到功放真正静音有几十毫秒延迟，新一句在这个空档里已经起来，
    // 两句叠音 —— 这就是车主说的「快速操作时互相抢」。实测快速段起播延迟 30~155ms 剧烈抖动
    // (正常段稳定在 21~48ms)，正是抢占叠音的表现。现在新播报起声前强制让出 60ms 静音间隙。
    private volatile long lastHardStopAtMs = 0L;
    private static final long PREEMPT_GAP_MS = 60L;
    private Object activeFocusRequest = null;
    private Runnable focusReleaseRunnable = null;

    // ---- 车规三级语音仲裁金字塔 (Priority Scheduling & Queue) ----
    // 【2026-12-09 车主决策】原第四档 P0「极限高危安全警报」已连根拔除：它只服务于
    // 「未挂P挡开门」一条提醒，却会霸道掐掉换挡与车门语音，正是车主听到的「互相抢」。
    // 现在最高级是 P1；其余三档数值保持原值不动，不影响任何跨版本比对逻辑。
    public static final int PRIORITY_P1_ACTION = 1;   // 核心行车动作 (换挡、驾驶模式) - 瞬态覆盖响应
    public static final int PRIORITY_P2_DOOR = 2;     // 车身迎宾与车门 (车门开闭、后备箱) - 1条浅缓冲队列+3s超时丢弃
    public static final int PRIORITY_P3_ADVISORY = 3; // 舒适关怀 (方向盘未回正、低油量单次、超速) - 闲时顺延、遇忙丢弃

    // ---- VoiceArbiter 单线程仲裁核心 ----
    private final Object arbiterLock = new Object();
    private volatile VoiceArbiter arbiter;



    private final ExternalAudioDetector externalDetector;

    /** 仲裁时钟 (包内可见，测试可注入) */
    static final VoiceArbiter.Clock MONOTONIC_CLOCK = new VoiceArbiter.Clock() {
        @Override
        public long now() {
            return SystemClock.elapsedRealtime();
        }
    };

    public static int resolveDefaultPriority(String voiceFileName) {
        if (voiceFileName == null) return PRIORITY_P2_DOOR;
        String fn = voiceFileName.toLowerCase();
        // 【2026-12-09】原「alarm/epb/tcu/oil → P0」分支随 P0 一并拔除。
        // 这几个关键词原先只服务于「未挂P挡开门」提醒，该提醒连同音频资产已整体删除，
        // 故此分支彻底移除，不会误伤任何现有播报。
        if (fn.contains("gear") || fn.contains("mode")) {
            return PRIORITY_P1_ACTION;
        }
        if (fn.contains("fuel")) {
            return PRIORITY_P3_ADVISORY;
        }
        return PRIORITY_P2_DOOR;
    }

    /**
     * 通话/外部音频流检测器。
     * 检测维度 (全部为真实可获取状态，不编造能力)：
     *  1. AudioManager.getMode() == MODE_IN_CALL / MODE_IN_COMMUNICATION / MODE_RINGTONE
     *     (蓝牙 HFP 通话与 VoIP/微信 QQ 语音都会切 MODE_IN_COMMUNICATION)
     *  2. TelecomManager.isInCall() (API 26+)
     *  3. AudioManager.MODE_IN_COMMUNICATION 同样覆盖 HFP/SCO 蓝牙电话
     * 导航播报流 (AudioPlaybackConfiguration USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
     * 因本播报自身就是媒体流，不强制避让导航，仅通话类避让 (设计决策：导航与
     * 播报同为短促引导音，MAY_DUCK 焦点下可混音共存)。
     */
    static class ExternalAudioDetector {
        private final Context context;

        ExternalAudioDetector(Context context) {
            this.context = context != null ? context.getApplicationContext() : null;
        }

        /** 真实电话/VoIP/HFP 通话中 (含蓝牙 HFP：MODE_IN_CALL 同样成立) */
        boolean isPhoneCallActive() {
            return isPhoneCallActive(this.context);
        }

        /** 通话中或外部导航播报流活跃 (当前设计：仅通话避让) */
        boolean shouldBlockNormalVoice() {
            return isPhoneCallActive();
        }

        static boolean isPhoneCallActive(Context context) {
            if (context == null) return false;
            try {
                AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    int mode = am.getMode();
                    if (mode == AudioManager.MODE_IN_CALL
                            || mode == AudioManager.MODE_IN_COMMUNICATION
                            || mode == AudioManager.MODE_RINGTONE) {
                        return true;
                    }
                    // HFP/SCO：蓝牙电话通话中系统 mode 即为 MODE_IN_CALL，
                    // 不再依赖仅本地可见的 SCO 断言
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    android.telecom.TelecomManager tm = (android.telecom.TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
                    if (tm != null && tm.isInCall()) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {}
            return false;
        }
    }

    public static boolean isInPhoneCall(Context context) {
        return ExternalAudioDetector.isPhoneCallActive(context);
    }

    /** 仲裁引擎实现：VoiceArbiter -> 底层播放 */
    private class ArbiterEngine implements VoiceArbiter.Engine {
        @Override
        public void engineStop() {
            hardStopPlayback();
        }

        @Override
        public void enginePlay(final String voiceFileName, final String fallbackText) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                executeActualPlay(voiceFileName, fallbackText);
            } else {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        executeActualPlay(voiceFileName, fallbackText);
                    }
                });
            }
        }
    }

    private VoiceArbiter getArbiter() {
        VoiceArbiter a = arbiter;
        if (a == null) {
            synchronized (arbiterLock) {
                a = arbiter;
                if (a == null) {
                    // 【2026-12-09 修正】事件监听器原来传 null，仲裁器那套 begin/preempt/p1-latest/
                    // drop-busy/stale-finish 诊断一条都没落盘 —— 实测 722815 日志包 369 条助手行里
                    // 找不到任何仲裁记录，排查「播报错乱」只能靠播放器侧反推。现在全量落盘。
                    a = new VoiceArbiter(new ArbiterEngine(), new VoiceArbiter.Environment() {
                        @Override
                        public boolean isExternalAudioActive() {
                            return externalDetector.shouldBlockNormalVoice();
                        }
                    }, MONOTONIC_CLOCK, new VoiceArbiter.Listener() {
                        @Override
                        public void onEvent(String event) {
                            // 【2026-12-09 实车日志 392721 修正】原来用 AppLogger.i("语音仲裁", ...)，
                            // 但「语音仲裁」不在 AppLogger 的 9 大领域白名单里，且各领域日志默认关闭，
                            // 于是这条诊断被开关过滤掉 —— 实测 1.0.8 两份日志包里仲裁记录均为 0 条，
                            // 排查「换挡/模式无声」只能靠播放器侧反推，等于白加。
                            // 改用 diag()：不受领域开关管控，只进系统 logcat（all.log 天然包含），
                            // 不占内存环形缓冲区，不会把业务日志挤出窗口。
                            AppLogger.diag("语音仲裁", event);
                        }
                    });
                    arbiter = a;
                }
            }
        }
        return a;
    }

    // ------------------------------------------------------------------
    // 底层物理控制 (与仲裁状态解耦)
    // ------------------------------------------------------------------

    /**
     * 立即物理停止当前播报 (引擎层)。仲裁代数推进由 VoiceArbiter 负责。
     */
    private void hardStopPlayback() {
        // 记录物理掐断时刻：新播报起声前必须让出 PREEMPT_GAP_MS 静音间隙，
        // 否则 stop() 到功放真正静音有几十毫秒延迟，新一句已经起来 —— 两句叠音。
        lastHardStopAtMs = android.os.SystemClock.elapsedRealtime();
        playSessionId.incrementAndGet();
        if (focusReleaseRunnable != null) {
            mainHandler.removeCallbacks(focusReleaseRunnable);
            focusReleaseRunnable = null;
        }
        synchronized (playerLock) {
            if (currentMediaPlayer != null) {
                try {
                    currentMediaPlayer.stop();
                } catch (Exception ignored) {}
                try {
                    currentMediaPlayer.reset();
                } catch (Exception ignored) {}
                try {
                    currentMediaPlayer.release();
                } catch (Exception ignored) {}
                currentMediaPlayer = null;
            }
        }
        Mp3SoftAudioPlayer.stopCurrent();
        abandonAudioFocus();
    }

    private VehicleVoicePlayer(Context context) {
        this.context = context.getApplicationContext();
        this.audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
        this.externalDetector = new ExternalAudioDetector(this.context);
        getArbiter(); // 提前建立仲裁器
        // 注意：这里【不再】立刻解压内置音频。
        // 历史坑：过去在构造时就 extractAssetsAsync()，等于「点火开机第一刻」就去读 assets、
        // 写私有目录。刚上车时正是换挡播报、迎宾播报最需要秒响的时刻，此时抢 CPU 与磁盘 IO，
        // 反而拖慢第一声播报（实测首次 D 挡播报被拖到 4 秒以上）。
        // 正确时机：交给 onIdleSyncVoice()，等车开起来、有音乐在放、确实空闲了再核对。
    }

    /**
     * 空闲时机同步内置语音资产。
     *
     * 设计原则（用户拍板）：升级检测不是急事，绝不能跟「开口第一声」抢资源。
     *   1. 初始化时不检测，只记下「待检测」；
     *   2. 由后台在满足空闲条件时调用本方法：
     *      · 已过开机活跃期（默认 120 秒，覆盖迎宾 + 首次换挡 + 起步）
     *      · 当前没有语音在播、也没有排队
     *      · 车速>0 或 有音乐在放（说明车已正常开起来，不是刚上车的紧张时段）
     *   3. 版本戳未变则直接返回，不遍历、不读文件（0 毫秒放行）。
     */
    public void onIdleSyncVoice() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    syncBuiltinAssets(context, false);
                } catch (Exception e) {
                    Log.w(TAG, "Idle voice sync failed: " + e.getMessage());
                }
            }
        }, "VoiceIdleSync").start();
    }

    /**
     * 界面被打开时的立即同步（用户拍板的第二条路径）。
     *
     * 为什么界面打开就可以立即写、不用等空闲：
     *   人正站在车机前面点屏幕，这时候不可能同时在换挡、也不可能突然要听迎宾播报。
     *   就算他真去换挡，那也是他在测试，晚一点听到无所谓。
     *
     * 与 onIdleSyncVoice() 的分工：
     *   · 后台冷启动（点火自启，人不在屏幕前）→ onIdleSyncVoice()，等车开起来再写；
     *   · 用户点开界面 / 升级后点「打开」      → 本方法，立刻写。
     *
     * 两者都走 syncBuiltinAssets，靠版本戳与文件长度比对兜底，重复调用是安全的。
     */
    public void onUiOpenSyncVoice() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    int n = syncBuiltinAssets(context, false);
                    Log.i(TAG, "UI-open voice sync result=" + n);
                } catch (Exception e) {
                    Log.w(TAG, "UI-open voice sync failed: " + e.getMessage());
                }
            }
        }, "VoiceUiOpenSync").start();
    }

    /** 是否正在播放（供空闲判定使用）。 */
    public boolean isBusyOrQueued() {
        synchronized (playerLock) {
            MediaPlayer mp = currentMediaPlayer;
            if (mp == null) return false;
            try {
                return mp.isPlaying();
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static synchronized VehicleVoicePlayer getInstance(Context context) {
        if (instance == null) {
            instance = new VehicleVoicePlayer(context);
        }
        return instance;
    }

    private void extractAssetsAsync() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 版本号驱动：App 升级后全量覆盖内置原声，确保新音频立即生效
                    syncBuiltinAssets(context, false);
                } catch (Exception e) {
                    Log.w(TAG, "Failed to pre-extract assets: " + e.getMessage());
                }
            }
        }).start();
    }

    private static int currentVersionCode(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    public static final String PREF_LAST_VOICE_ASSET_VER = "last_voice_asset_version";
    public static final String PREF_LAST_ASSET_EXTRACTED_CODE = "last_asset_extracted_code";

    private static JSONObject loadVoiceManifest(Context context) {
        try (InputStream in = context.getAssets().open("audio/voice_version.json")) {
            byte[] buf = new byte[in.available() > 0 ? in.available() : 32 * 1024];
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            int len;
            while ((len = in.read(buf)) > 0) {
                baos.write(buf, 0, len);
            }
            return new JSONObject(baos.toString("UTF-8"));
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * 把 assets/audio 里的内置原声同步到私有目录。
     *
     * 支持双轨版本驱动 + 单文件哈希自愈：
     *   1. 检查 App 版本号 (versionCode) 与 语音资产版本号 (voice_version)；
     *   2. 对比各文件期望 MD5 与大小，若发现本地文件缺失、截断或为旧录音残留，即刻就地覆盖自愈；
     *   3. force=true 时无视版本号强制全量覆盖（「强制重装原声」调用）。
     *
     * @return 实际写入或修复的文件数；-1 表示当前版本无需刷新且资产完备
     */
    public static File getSafeVoiceDir(Context context) {
        if (context == null) return null;
        // 彻底回归标准应用私有目录，与 SharedPreferences 100% 同源同轨，坚决杜绝 DE 路径错位
        File dir = new File(context.getFilesDir(), "voices");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static int syncBuiltinAssets(Context context, boolean force) {
        if (context == null) return 0;
        try {
            SharedPreferences prefs = PrefUtils.getAppPreferences(context);
            int code = currentVersionCode(context);
            int lastCode = prefs != null ? prefs.getInt(PREF_LAST_ASSET_EXTRACTED_CODE, 0) : 0;

            JSONObject manifest = loadVoiceManifest(context);
            int targetVoiceVer = (manifest != null) ? manifest.optInt("voice_version", 1) : 1;
            int lastVoiceVer = prefs != null ? prefs.getInt(PREF_LAST_VOICE_ASSET_VER, 0) : 0;

            // 升级驱动：App 版本升级、语音清单升级或 force 强制，无条件全量覆盖解压最新原声
            boolean versionChanged = (code != 0 && code != lastCode) || (targetVoiceVer != lastVoiceVer);

            File voiceDir = getSafeVoiceDir(context);
            if (voiceDir == null) return -1;

            if (!force && !versionChanged) {
                // 平时日常用车：0 毫秒极轻快速放行，不遍历、不耗 CPU、不拖慢开机
                File[] existingFiles = voiceDir.listFiles();
                if (existingFiles != null && existingFiles.length >= 15) {
                    return -1; // 资产完备，极速放行
                }
            }

            // 升级后首次启动 / 强制重装 / 缺失自愈：逐个核对后补齐，不再无脑全量重写。
            //
            // 【v1.8.33 第4条：到底比什么】
            // 比「每个语音文件在 APK 里的大小」和「它在车机上的大小」，两者相等就跳过不写。
            //   · 左边：AssetManager.openFd("audio/xxx.mp3").getLength()，这是打包进 APK 的原始长度，
            //           APK 里 mp3 是不压缩存储的，所以这个数就是权威字节数。
            //   · 右边：new File(voiceDir, "xxx.mp3").length()，车机上现有文件的字节数。
            //   相等 → 说明这个文件已经是最新的，直接跳过（0 次磁盘写）。
            //   不等 → 说明是旧版本残留、上次写一半被打断（截断）、或压根没有，就地重写这一个。
            //
            // 为什么不用 MD5：MP3 是随 APK 一起打包下发的只读资产，我不会去改它、也不会被外部改。
            //   唯一可能出问题的是「写得完不完整」，而截断必然导致长度不同。
            //   所以长度比对已经能 100% 抓住「半新半旧」这个真正的病根，不必每次升级对 25 个文件算 404KB 摘要。
            //   （真需要逐字节确认时，代码里另有 force=true 的「强制重装原声」按钮，那条路是无条件全写。）
            String[] list = context.getAssets().list("audio");
            int count = 0;
            int skipped = 0;
            if (list != null) {
                byte[] buf = new byte[16 * 1024];
                for (String f : list) {
                    if ("voice_version.json".equals(f) || !f.endsWith(".mp3")) continue;
                    File dest = new File(voiceDir, f);
                    long expected = -1L;
                    try {
                        android.content.res.AssetFileDescriptor afd = context.getAssets().openFd("audio/" + f);
                        if (afd != null) {
                            expected = afd.getLength();
                            afd.close();
                        }
                    } catch (Exception ignored) {
                    }
                    // 大小一致 → 已是最新，跳过（这是升级时省掉 404KB 重写的地方）
                    if (!force && expected > 0 && dest.exists() && dest.length() == expected) {
                        skipped++;
                        continue;
                    }
                    try (InputStream in = context.getAssets().open("audio/" + f);
                         FileOutputStream out = new FileOutputStream(dest)) {
                        int len;
                        while ((len = in.read(buf)) > 0) {
                            out.write(buf, 0, len);
                        }
                        count++;
                    } catch (Exception e) {
                        Log.w(TAG, "Extract " + f + " failed: " + e.getMessage());
                    }
                }
            }
            if (prefs != null) {
                prefs.edit()
                        .putInt(PREF_LAST_ASSET_EXTRACTED_CODE, code)
                        .putInt(PREF_LAST_VOICE_ASSET_VER, targetVoiceVer)
                        .apply();
            }
            Log.i(TAG, "Builtin voice assets synced (force=" + force + ", verChanged=" + versionChanged
                    + "), updated=" + count + ", skipped=" + skipped);
            AppLogger.i("专车语音", "内置语音升级核对完成: 重写=" + count + "个, 大小一致跳过=" + skipped
                    + "个, 版本号=" + code);
            return count;
        } catch (Exception e) {
            Log.w(TAG, "syncBuiltinAssets error: " + e.getMessage());
            return -1;
        }
    }

    private void notifyArbiterStarted(final long gen) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                VoiceArbiter a = arbiter;
                if (a != null && gen >= 0) {
                    a.onEngineStarted(gen);
                }
            }
        });
    }

    private void notifyArbiterFinishedIfCurrent(final long gen) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (focusReleaseRunnable != null) {
                    mainHandler.removeCallbacks(focusReleaseRunnable);
                    focusReleaseRunnable = null;
                }
                abandonAudioFocus();
                VoiceArbiter a = arbiter;
                if (a != null && gen >= 0) {
                    a.onEngineFinished(gen);
                } else if (a != null) {
                    // 无代数信息的历史回调：按当前代结束 (兼容外部引擎)
                    a.onEngineFinished(a.currentGeneration());
                }
            }
        });
    }

    /**
     * 公开停止入口：换挡跃变第一毫秒掐灭 / 主开关关闭 / 服务销毁。
     * 仲裁代数推进 + 队列清空全部在主线程串行完成。
     * 若调用方已在主线程，立即同步同步执行 stopAll，杜绝 post 消息排队造成的切歌滞后。
     */
    public void stopCurrentVoice() {
        final VoiceArbiter a = getArbiter();
        if (Looper.myLooper() == Looper.getMainLooper()) {
            a.stopAll("stopCurrentVoice");
        } else {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    a.stopAll("stopCurrentVoice");
                }
            });
        }
    }

    // ------------------------------------------------------------------
    // 公开播报入口 (全部走仲裁)
    // ------------------------------------------------------------------

    public void play(String voiceFileName, final String fallbackText) {
        play(voiceFileName, fallbackText, resolveDefaultPriority(voiceFileName));
    }

    public void play(final String voiceFileName, final String fallbackText, final int priority) {
        // 【2026-12-09 实车日志 392721 修正】播报入口原来零日志：模式切换明明已确认跃变，
        // 却查不到任何「提交过播报」的痕迹，只能靠播放器侧反推。实测「换挡/模式无声」时
        // 仲裁记录也是 0 条（诊断被领域开关过滤），两端都黑，彻底无法定位。
        // 现在入口必留一条：用 diag() 不受领域开关过滤，只进系统 logcat（all.log 天然包含）。
        AppLogger.diag("语音仲裁", "play-enter " + voiceFileName + " p" + priority);

        // 核心优先判定：座舱车身语音播报总开关 (voice_master_switch)
        try {
            SharedPreferences prefs = PrefUtils.getAppPreferences(context);
            boolean masterSwitch = prefs.getBoolean("voice_master_switch", true);
            if (!masterSwitch) {
                AppLogger.diag("语音仲裁", "play-drop-master-off " + voiceFileName);
                Log.i(TAG, "Voice master switch is OFF, dropping audio: " + voiceFileName);
                return;
            }
        } catch (Exception e) {
            // 【修正】原来 catch (Exception ignored) 把异常整个吞掉：读偏好失败时既不播也不留痕，
            // 表现就是「确认切换了却一声不响」。现在至少留一条。
            AppLogger.diag("语音仲裁", "play-prefs-error " + voiceFileName + " " + e);
        }

        final VoiceArbiter a = getArbiter();
        final VoiceArbiter.Request req = new VoiceArbiter.Request(voiceFileName, fallbackText, priority, MONOTONIC_CLOCK.now());
        if (Looper.myLooper() == Looper.getMainLooper()) {
            a.submit(req);
        } else {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    a.submit(req);
                }
            });
        }
    }

    // ------------------------------------------------------------------
    // 仲裁引擎回调：解析并真实播放 (主线程)
    // ------------------------------------------------------------------

    private long arbiterCurrentGeneration() {
        VoiceArbiter a = arbiter;
        return a != null ? a.currentGeneration() : 0L;
    }

    private void executeActualPlay(String voiceFileName, final String fallbackText) {
        // 1. 内置音频资产播放（解压至应用专有目录播放，100% 免疫 FD 异常）
        File localAssetFile = getLocalAssetFile(voiceFileName);
        if (localAssetFile != null && localAssetFile.exists() && localAssetFile.length() > 0) {
            Log.i(TAG, "Playing local asset audio: " + localAssetFile.getAbsolutePath());
            AppLogger.i("专车语音", "触发播放[官方原声]: " + voiceFileName + " (" + fallbackText + ")");
            playAudioFile(localAssetFile, voiceFileName);
            return;
        }

        // 2. 纯净 MP3 模式：未匹配到指定音频时安全静默，杜绝调用怪异系统 TTS 破坏座舱体验
        Log.i(TAG, "Pure MP3 mode: No audio file found for " + voiceFileName + ", quiet finish.");
    }

    private File getLocalAssetFile(String voiceFileName) {
        try {
            File voiceDir = getSafeVoiceDir(context);
            if (voiceDir == null) return null;

            // 1. 直连精确命中原始文件名 (如 .mp3)
            File target = new File(voiceDir, voiceFileName);

            // 平时日常播报 0 毫秒直读：只要文件在且非空，直接返回推流，绝不执行耗时 MD5 计算
            if (target.exists() && target.length() > 0) {
                return target;
            }

            // 极端异常兜底：若该文件被意外误删，原地按需从 assets 极速单文件补齐
            try (InputStream in = context.getAssets().open("audio/" + voiceFileName);
                 FileOutputStream out = new FileOutputStream(target)) {
                byte[] buf = new byte[16 * 1024];
                int len;
                while ((len = in.read(buf)) > 0) {
                    out.write(buf, 0, len);
                }
            }
            if (target.exists() && target.length() > 0) {
                AppLogger.i("专车语音", "按需补齐缺失音频: " + voiceFileName);
                return target;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void playAudioFile(final File file, final String voiceType) {
        final int sessionId = playSessionId.incrementAndGet();
        final long arbiterGen = arbiterCurrentGeneration();
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 【2026-12-09 实车日志 722815 修正】原实现三处会话过期都是裸 return：
                // 提交了播报却被快速换挡掐掉时，声音一个字不出、日志零痕迹、仲裁器通道也可能悬空，
                // 实测 08:17:17.441 的 gear_d.mp3 就是这样凭空消失的，排查时完全无从下手。
                // 现在统一写明原因并归还仲裁通道，不再静默蒸发。
                if (playSessionId.get() != sessionId) {
                    Log.w(TAG, "播报已作废(会话被新请求顶替，尚未开声): " + file.getName());
                    AppLogger.w("专车语音", "播报作废未出声: " + file.getName() + " | 原因=被更新的播报顶替");
                    notifyArbiterFinishedIfCurrent(arbiterGen);
                    return;
                }

                MediaPlayer mp = null;
                try {
                    requestAudioFocus(voiceType);
                    mp = new MediaPlayer();
                    synchronized (playerLock) {
                        if (playSessionId.get() != sessionId) {
                            try { mp.release(); } catch (Exception ignored) {}
                            abandonAudioFocus();
                            Log.w(TAG, "播报已作废(播放器建好后被顶替): " + file.getName());
                            AppLogger.w("专车语音", "播报作废未出声: " + file.getName() + " | 原因=播放器建好后被更新的播报顶替");
                            notifyArbiterFinishedIfCurrent(arbiterGen);
                            return;
                        }
                        currentMediaPlayer = mp;
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        mp.setAudioAttributes(getVoiceAudioAttributes(context, voiceType));
                    } else {
                        boolean isRev = (voiceType != null && (voiceType.contains("gear_r") || voiceType.contains("reverse")));
                        mp.setAudioStreamType(isRev ? AudioManager.STREAM_NOTIFICATION : AudioManager.STREAM_MUSIC);
                    }
                    mp.setDataSource(file.getAbsolutePath());
                    mp.prepare();
                    if (playSessionId.get() != sessionId) {
                        try { mp.release(); } catch (Exception ignored) {}
                        synchronized (playerLock) {
                            if (currentMediaPlayer == mp) currentMediaPlayer = null;
                        }
                        abandonAudioFocus();
                        Log.w(TAG, "播报已作废(准备完成时被顶替): " + file.getName());
                        AppLogger.w("专车语音", "播报作废未出声: " + file.getName() + " | 原因=音频准备完成时被更新的播报顶替");
                        notifyArbiterFinishedIfCurrent(arbiterGen);
                        return;
                    }
                    mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                        @Override
                        public void onCompletion(MediaPlayer mediaPlayer) {
                            synchronized (playerLock) {
                                if (currentMediaPlayer == mediaPlayer) currentMediaPlayer = null;
                            }
                            abandonAudioFocus();
                            try { mediaPlayer.release(); } catch (Exception ignored) {}
                            notifyArbiterFinishedIfCurrent(arbiterGen);
                        }
                    });
                    mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                        @Override
                        public boolean onError(MediaPlayer mediaPlayer, int what, int extra) {
                            Log.w(TAG, "MediaPlayer onError: what=" + what + ", extra=" + extra);
                            synchronized (playerLock) {
                                if (currentMediaPlayer == mediaPlayer) currentMediaPlayer = null;
                            }
                            abandonAudioFocus();
                            try { mediaPlayer.release(); } catch (Exception ignored) {}
                            // 若系统 mediaserver 报解码器异常 (-2147483648)，无缝自动回退到 JLayer 纯软解二次兜底播放
                            if (file != null && file.exists() && file.getName().toLowerCase().endsWith(".mp3")) {
                                Log.i(TAG, "MediaPlayer decoder error, seamless fallback to Mp3SoftAudioPlayer: " + file.getName());
                                playViaSoftDecode(file, voiceType, sessionId, arbiterGen);
                                return true;
                            }
                            notifyArbiterFinishedIfCurrent(arbiterGen);
                            return true;
                        }
                    });
                    synchronized (playerLock) {
                        currentMediaPlayer = mp;
                    }
                    try {
                        SharedPreferences prefs = PrefUtils.getAppPreferences(context);
                        float speed = prefs.getFloat("voice_playback_speed", 1.0f);
                        if (speed != 1.0f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            android.media.PlaybackParams params = mp.getPlaybackParams();
                            params.setSpeed(speed);
                            params.setPitch(1.0f);
                            mp.setPlaybackParams(params);
                        }
                    } catch (Exception ignored) {}
                    // 抢占静音间隙：距上次物理掐断不足 PREEMPT_GAP_MS 就先等一等，
                    // 让功放把上一句的尾音彻底放完再起新句，杜绝两句叠音。
                    // 等待期间若会话已被顶替，立即作废，绝不出声。
                    long sinceStop = android.os.SystemClock.elapsedRealtime() - lastHardStopAtMs;
                    if (lastHardStopAtMs > 0 && sinceStop < PREEMPT_GAP_MS) {
                        long waitMs = PREEMPT_GAP_MS - sinceStop;
                        try {
                            Thread.sleep(waitMs);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                        if (playSessionId.get() != sessionId) {
                            try { mp.release(); } catch (Exception ignored) {}
                            synchronized (playerLock) {
                                if (currentMediaPlayer == mp) currentMediaPlayer = null;
                            }
                            abandonAudioFocus();
                            AppLogger.w("专车语音", "播报作废未出声: " + file.getName() + " | 原因=静音间隙等待期间被更新的播报顶替");
                            notifyArbiterFinishedIfCurrent(arbiterGen);
                            return;
                        }
                    }
                    mp.start();
                    notifyArbiterStarted(arbiterGen);
                    AppLogger.i("专车语音", "真实音频起播 | 文件=" + file.getName());
                    Log.i(TAG, "MediaPlayer started successfully for " + file.getName());
                } catch (Exception e) {
                    Log.e(TAG, "playAudioFile failed: " + e.getMessage(), e);
                    abandonAudioFocus();
                    if (mp != null) {
                        try { mp.release(); } catch (Exception ignored) {}
                    }
                    synchronized (playerLock) {
                        if (currentMediaPlayer == mp) currentMediaPlayer = null;
                    }
                    // 异常时若为 MP3 也尝试纯软解兜底
                    if (file != null && file.exists() && file.getName().toLowerCase().endsWith(".mp3")) {
                        Log.i(TAG, "Exception during MediaPlayer, falling back to Mp3SoftAudioPlayer: " + file.getName());
                        playViaSoftDecode(file, voiceType, sessionId, arbiterGen);
                        return;
                    }
                    // 准备失败也要通知仲裁器结束，否则通道永久卡死
                    notifyArbiterFinishedIfCurrent(arbiterGen);
                }
            }
        }).start();
    }

    private void playViaSoftDecode(final File file, final String voiceType, final int sessionId, final long arbiterGen) {
        try {
            requestAudioFocus(voiceType);
            AudioAttributes attrs = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                attrs = getVoiceAudioAttributes(context, voiceType);
            }
            Mp3SoftAudioPlayer.play(context, file, voiceType, attrs, playSessionId, sessionId, new Mp3SoftAudioPlayer.PlayCallback() {
                @Override
                public void onStarted() {
                    notifyArbiterStarted(arbiterGen);
                    AppLogger.i("专车语音", "纯软解播放启动[JLayer]: " + file.getName());
                }

                @Override
                public void onFinished() {
                    abandonAudioFocus();
                    notifyArbiterFinishedIfCurrent(arbiterGen);
                }

                @Override
                public void onError(String message) {
                    abandonAudioFocus();
                    notifyArbiterFinishedIfCurrent(arbiterGen);
                    AppLogger.w("专车语音", "纯软解播放异常: " + message);
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "playViaSoftDecode failed: " + t.getMessage(), t);
            abandonAudioFocus();
            notifyArbiterFinishedIfCurrent(arbiterGen);
        }
    }

    private void playAudioFile(final File file) {
        playAudioFile(file, null);
    }

    public void ensureTtsReady() {
        // Pure MP3 mode: TTS stripped
    }

    private void requestAudioFocus(String voiceType) {
        if (audioManager == null) return;
        try {
            // 核心铁律：车身提示音（换挡/模式/迎宾/车速）走原生 PCM 硬件混音，严禁向系统申请 MAY_DUCK 焦点！
            // 彻底拔除对 QQ 音乐下发 -3 (Duck) 压低广播，杜绝报个换挡音乐就抽搐一下的恶疾！
            // 车载蓝牙活跃/推流时，同样维持 bypassing requestAudioFocus，绝不打扰蓝牙与媒体！
            if (EasMediaBridge.getInstance(context).isBluetoothChannelActive() || EasMediaBridge.getInstance(context).isA2dpStreaming()) {
                Log.i(TAG, "Bluetooth channel active/streaming, bypassing requestAudioFocus to prevent Ducking and AVRCP PAUSE.");
                return;
            }
            // 普通状态下提示音直接叠加混音，不再向系统申请焦点抢占媒体
            return;
        } catch (Exception ignored) {}
    }

    private void requestAudioFocus() {
        requestAudioFocus(null);
    }

    private void abandonAudioFocus() {
        if (audioManager == null) return;
        try {
            if (activeFocusRequest == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activeFocusRequest instanceof AudioFocusRequest) {
                audioManager.abandonAudioFocusRequest((AudioFocusRequest) activeFocusRequest);
                activeFocusRequest = null;
            } else {
                audioManager.abandonAudioFocus(null);
                activeFocusRequest = null;
            }
        } catch (Exception ignored) {}
    }
}