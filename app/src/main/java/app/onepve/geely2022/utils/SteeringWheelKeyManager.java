package app.onepve.geely2022.utils;

import android.bluetooth.BluetoothAdapter;
import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;
import app.onepve.geely2022.hal.IVehiclePlatform;
import app.onepve.geely2022.hal.VehiclePlatformFactory;
import app.onepve.geely2022.hal.platform.BinyueCoolPlatform;
import app.onepve.geely2022.services.VehicleAutomationService;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import app.onepve.geely2022.utils.AppCatalog;

/**
 * 吉利方向盘方控与按键拦截管理器
 * 1. 拦截原厂多媒体 MediaKeyReceiver (拔掉原厂收音机/伴听抢占广播的耳朵)
 * 2. 兼容米小江方控 (CarMedia) 与 控制台独立接管模式
 * 3. 按键通道分级铁律：
 *    - 精确通道 (真实物理 Press/Release)：MCU SWC_TRIP、IMS reportKeyToAdaptApi、
 *      AdaptAPI handleMessage、ecarx_core_server cmd_data 状态位 —— 天然支持单击/双击/长按；
 *    - 合成兜底通道 (按下后 80ms 强制抬手)：HAL do nothing / shouldCallback / onAlreadyHome
 *      —— 结构上永远只能表达单击，仅在对应按键被证实没有精确通道时才启用。
 *    任一按键一旦被证实存在精确通道，其合成兜底通道即刻永久失效，彻底根治
 *    双击与长按被合成通道抢占吞成单击的问题。
 * 4. 支持按键手势化：单击 (Single)、双击 (Double)、长按 (Long Press)
 */
public class SteeringWheelKeyManager {

    private static final String TAG = "SteeringWheelKey";
    private static final String PREFS_NAME = "toolbox_settings";

    // 音频目标源常量与记忆态
    public static final int SOURCE_LOCAL = 1;
    public static final int SOURCE_BLUETOOTH = 2;
    private static int sLastActiveAudioSource = SOURCE_LOCAL;

    public static void setLastActiveAudioSource(int source) {
        sLastActiveAudioSource = source;
    }

    // 手势常量
    public static final String GESTURE_SINGLE = "single";
    public static final String GESTURE_DOUBLE = "double";
    public static final String GESTURE_LONG = "long";
    public static final int LONG_PRESS_MS = 1500; // 长按判定门限明确锁定 1.5 秒 (远离 10 秒看门狗硬重启)

    // ═══════════════════════════════════════════════════════════════════════
    // 方控接管模式：本键只管「方向盘按键归谁」，绝不掺和蓝牙多媒体
    // 蓝牙归谁由 EasMediaBridge 的 media_control_mode 独立决定，两者互不影响
    // ═══════════════════════════════════════════════════════════════════════
    /** 方向盘按键由助手接管 */
    public static final String MODE_TAKEOVER = "takeover";
    /** 方向盘按键全部交回原厂 */
    public static final String MODE_FACTORY = "factory";

    // ── 已下线的旧档位：仅用于老车主配置自动迁移，不得再写入 ──
    private static final String LEGACY_CARMEDIA_FIRST  = "carmedia_first";
    private static final String LEGACY_TOOLBOX_ALONE   = "toolbox_alone";
    private static final String LEGACY_WHEEL_ONLY      = "wheel_only";
    private static final String LEGACY_BT_ONLY         = "bt_only";
    private static final String LEGACY_FACTORY_DEFAULT = "factory_default";

    // 按键功能选项
    public static final String ACTION_OPEN_360 = "open_360";
    public static final String ACTION_OPEN_NAVI = "open_navi";
    public static final String ACTION_OPEN_MEDIA_SOURCE = "open_media_source";
    public static final String ACTION_PLAY_PAUSE = "play_pause";
    public static final String ACTION_NEXT_TRACK = "next_track";
    public static final String ACTION_PREV_TRACK = "prev_track";
    public static final String ACTION_MUTE_TOGGLE = "mute_toggle";
    public static final String ACTION_SCREEN_OFF = "screen_off";
    public static final String ACTION_DEFAULT = "default";

    // ═══ 方控按键学习录制 (借鉴米小江 CarMedia 1.6.8 KeyMonitor.startRecording/stopRecording) ═══
    // 静态单回调：服务端 logcat 通道与 UI 发起的 HW_KEY_INPUT 注册通道共用同一录制入口，
    // 谁先捕获第一个按键谁消费，捕获即自动结束（互斥不双写）。
    public interface KeyLearningCapture {
        void onKeyCaptured(int keyCode);
    }
    private static volatile KeyLearningCapture sKeyLearningCallback = null;

    // 键码定义 (SX-0017)
    public static final int KEY_MUTE = 300;     // 键 3: 静音键短按
    public static final int KEY_VOL_DOWN = 301; // 键 2: 滚轮向下拨动 (音量减)
    public static final int KEY_VOL_UP = 302;   // 键 2: 滚轮向上拨动 (音量加)
    public static final int KEY_PREV = 304;     // 键 7: 上一曲
    public static final int KEY_NEXT = 305;     // 键 4: 下一曲
    public static final int KEY_OK = 306;       // 键 2: 滚轮下按确认
    public static final int KEY_BACK = 307;     // 键 1/返回: 原厂返回按键
    public static final int KEY_CALL = 287;     // 键 8: 电话接听/挂断按键
    public static final int KEY_VOICE = 286;    // 键 5: 语音话筒按键
    public static final int KEY_WMODE = 348;    // 键 6: MODE 键
    public static final int KEY_CUSTOM = 349;   // 键 1: 自定义菱形键
    public static final int KEY_HOME_ALREADY = 9999; // 桌面二次按 Home 键

    private static final Pattern WHEEL_KEY_PATTERN =
            Pattern.compile("IMS\\s+reportKeyToAdaptApi\\s*:\\s*(\\d+)\\s+(press|release)", Pattern.CASE_INSENSITIVE);
    private static final Pattern OK_KEY_PATTERN =
            Pattern.compile("shouldCallback:\\s*code\\s*=\\s*(\\d+)\\s+action\\s*=\\s*1", Pattern.CASE_INSENSITIVE);
    private static final Pattern ADAPT_KEY_PATTERN =
            Pattern.compile("handleMessage\\s+down=(true|false).*?keycode=(\\d+)", Pattern.CASE_INSENSITIVE);

    private final Context context;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final Map<Integer, Long> lastKeyTriggerTime = new HashMap<>();
    private static final long KEY_DEBOUNCE_MS = 260L; // 260ms 单键防抖（过滤多源并发日志与物理接触抖动）

    /** cmd_data[0] 按键状态位解析：0x0 = 物理按下，0x1 = 物理抬起 (实车报文实证) */
    private static boolean parseCmdKeyStateIsPress(String raw) {
        try {
            if (raw == null) return false;
            String v = raw.trim().toLowerCase();
            long n = v.startsWith("0x") ? Long.parseLong(v.substring(2), 16) : Long.parseLong(v);
            return n == 0L;
        } catch (Throwable t) {
            return false;
        }
    }

    public SteeringWheelKeyManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        // 方控统一走原厂按键事件直连通道（logcat reportKeyToAdaptApi / shouldCallback）。
        // 「编号2 音量滚轮垂直下按」是原厂「高德飞屏到仪表盘」功能键，工具箱不再注册任何
        // CarProperty 硬件拦截通道去抢占它（原厂 HAL / CarService 直通实验通道已整体下线）。
        refreshRuntimeCache();
    }

    // ================= 热路径运行态缓存（性能铁律） =================
    private static volatile Boolean sMultimediaFrozenCache = null;

    public static void updateMultimediaFrozenCache(boolean frozen) {
        sMultimediaFrozenCache = frozen;
    }

    public static boolean isMultimediaFrozenFast(Context context) {
        if (sMultimediaFrozenCache != null) {
            return sMultimediaFrozenCache;
        }
        boolean frozen = (AppCatalog.getAppDetailedState(context, "com.ecarx.multimedia") == AppCatalog.APP_STATE_DISABLED);
        sMultimediaFrozenCache = frozen;
        return frozen;
    }
    // parseKeyFromLine 会被 logcat 全量监听的每一行调用，严禁每行都读 SharedPreferences。
    private volatile boolean wheelMasterCached = true;
    private volatile String wheelModeCached = MODE_TAKEOVER;

    /** 刷新热路径缓存（配置变更 / 服务启动时调用一次即可） */
    public void refreshRuntimeCache() {
        try {
            wheelMasterCached = prefs.getBoolean("wheel_master_switch", true);
            wheelModeCached = getWheelMode();
        } catch (Throwable ignored) {
        }
    }


    /**
     * 读取方控接管模式：只回 takeover / factory 两个值。
     *
     * 老车主配置一次性迁移（读写同一处，杜绝任何绕过迁移的裸读）：
     *   carmedia_first  / bt_only         -> factory   （按键原本就是全放行）
     *   toolbox_alone   / wheel_only      -> takeover  （按键原本就是全接管）
     *   factory_default                   -> factory
     *
     * 不再依据 com.ecarx.carmedia 是否安装来猜默认档 —— 那是在替车主做决定。
     */
    public String getWheelMode() {
        String saved = prefs.getString("wheel_control_mode", MODE_TAKEOVER);
        String migrated = migrateLegacyMode(saved);
        if (!migrated.equals(saved)) {
            try {
                prefs.edit().putString("wheel_control_mode", migrated).commit();
                AppLogger.i("方控按键", "老配置自动迁移: " + saved + " -> " + migrated);
            } catch (Throwable ignored) {}
        }
        return migrated;
    }

    /** 旧档位 -> 新档位映射，非旧档位原样返回 */
    private static String migrateLegacyMode(String saved) {
        if (saved == null) return MODE_TAKEOVER;
        switch (saved) {
            case LEGACY_CARMEDIA_FIRST:
            case LEGACY_BT_ONLY:
            case LEGACY_FACTORY_DEFAULT:
                return MODE_FACTORY;
            case LEGACY_TOOLBOX_ALONE:
            case LEGACY_WHEEL_ONLY:
                return MODE_TAKEOVER;
            case MODE_TAKEOVER:
            case MODE_FACTORY:
                return saved;
            default:
                return MODE_TAKEOVER;
        }
    }

    /** 方向盘按键是否需要助手接管 */
    public boolean isWheelTakeover() {
        return MODE_TAKEOVER.equals(wheelModeCached);
    }

    public String getKeyPrefix(int keyCode) {
        switch (keyCode) {
            case KEY_OK: return "ok";
            case KEY_MUTE: return "mute";
            case KEY_WMODE: return "mode";
            case KEY_NEXT: return "next";
            case KEY_PREV: return "prev";
            case KEY_BACK: return "back";
            case KEY_CALL: return "call";
            case KEY_VOICE: return "voice";
            case KEY_CUSTOM: return "custom";
            case KEY_HOME_ALREADY: return "home";
            default: return "key_" + keyCode;
        }
    }

    public String getGestureAction(int keyCode, String gesture) {
        String prefix = getKeyPrefix(keyCode);
        String specificKey = "wheel_action_" + prefix + "_" + gesture;
        if (prefs.contains(specificKey)) {
            return prefs.getString(specificKey, ACTION_DEFAULT);
        }
        // 兼容回退老配置 (单击模式：所有按键未配置时严格回归 default 放行原厂，绝不私自兜底代发)
        if (GESTURE_SINGLE.equals(gesture)) {
            String legacyKey = "wheel_action_" + prefix;
            if (keyCode == KEY_WMODE) return prefs.getString(legacyKey, ACTION_OPEN_360);
            if (keyCode == KEY_NEXT) return prefs.getString(legacyKey, ACTION_DEFAULT);
            if (keyCode == KEY_PREV) return prefs.getString(legacyKey, ACTION_DEFAULT);
            if (keyCode == KEY_CUSTOM) return prefs.getString(legacyKey, ACTION_DEFAULT);
            if (keyCode == KEY_OK) return prefs.getString(legacyKey, ACTION_DEFAULT);
            return prefs.getString(legacyKey, ACTION_DEFAULT);
        }
        return ACTION_DEFAULT;
    }

    /**
     * 在日志行中解析方向盘按键 (单击即发 · 0ms 零延迟极速响应)
     * 方控统一固定走本硬件事件直连通道
     */
    public int parseKeyFromLine(String line) {
        if (!wheelMasterCached) {
            return 0; // 方控总开关已关闭，坚决不匹配任何按键
        }
        if (line == null || line.isEmpty()) return 0;

        // 0. 原厂 MCU 物理按键事件 (MCULog:SWC_TRIP_Press / SWC_TRIP_Release)
        // ⑤ 自定义键 (HAL 侧编码 0x37)
        if (line.contains("SWC_TRIP_Press")) {
            onKeyTriggered(KEY_CUSTOM);
            return KEY_CUSTOM;
        }

        // 1. 标准物理按键 (press / release)
        if (line.contains("reportKeyToAdaptApi")) {
            Matcher m = WHEEL_KEY_PATTERN.matcher(line);
            if (m.find()) {
                try {
                    int code = Integer.parseInt(m.group(1));
                    if (code == 45) code = KEY_OK; // 缤越 COOL IHU516G 滚轮按压硬件码 45 映射为 KEY_OK
                    String act = m.group(2);
                    if ("press".equalsIgnoreCase(act)) {
                        onKeyTriggered(code);
                    }
                    return code;
                } catch (Exception ignored) {}
            }
        }

        // 2. 滚轮下按确认 (OK 键 / shouldCallback 容灾)
        // 铁律：严禁匹配 85 (KEYCODE_MEDIA_PLAY_PAUSE)
        if (line.contains("shouldCallback")) {
            Matcher m2 = OK_KEY_PATTERN.matcher(line);
            if (m2.find()) {
                try {
                    int code = Integer.parseInt(m2.group(1));
                    if (code == KEY_OK || code == 45 || code == 66) {
                        onKeyTriggered(KEY_OK);
                        return KEY_OK;
                    } else if (code == KEY_PREV) {
                        onKeyTriggered(KEY_PREV);
                        return KEY_PREV;
                    } else if (code == KEY_NEXT) {
                        onKeyTriggered(KEY_NEXT);
                        return KEY_NEXT;
                    } else if (code == KEY_BACK) {
                        onKeyTriggered(KEY_BACK);
                        return KEY_BACK;
                    }
                } catch (Exception ignored) {}
            }
        }

        // 3. AdaptAPI 物理按键与返回键 (307/300/348)，携带真实 down=true/false 按下抬起状态
        if (line.contains("handleMessage") && line.contains("keycode=")) {
            try {
                Matcher m3 = ADAPT_KEY_PATTERN.matcher(line);
                if (m3.find()) {
                    boolean isDown = Boolean.parseBoolean(m3.group(1));
                    int code = Integer.parseInt(m3.group(2));
                    if (isDown) {
                        onKeyTriggered(code);
                    }
                    return code;
                }
            } catch (Exception ignored) {}
        }

        // 4. 原厂桌面二次按 Home 键 ([JRWidget_SCROLL][onAlreadyHome])
        if (line.contains("onAlreadyHome")) {
            onKeyTriggered(KEY_HOME_ALREADY);
            return KEY_HOME_ALREADY;
        }

        // 5. DefaultVehicleHal_v2_0: do nothing for this key(0x37 / 0x2d) (HAL 哑键兜底，车友 XML 权威实证)
        if (line.contains("do nothing for this key") || (line.contains("DefaultVehicleHal") && (line.contains("0x37") || line.contains("0x2d")))) {
            if (line.contains("0x37")) {
                onKeyTriggered(KEY_CUSTOM);
                return KEY_CUSTOM;
            } else if (line.contains("0x2d")) {
                onKeyTriggered(KEY_OK);
                return KEY_OK;
            }
        }

        // 6. ecarx_core_server 物理硬按键 (cmd_data[0] = 按键状态 0x0按下 / 0x1抬起, cmd_data[1] = 键码)
        if (line.contains("cmd_data[1]")) {
            try {
                Matcher m = Pattern.compile("cmd_data\\[1\\]\\s*=\\s*(\\d+)").matcher(line);
                if (m.find()) {
                    final int code = Integer.parseInt(m.group(1));
                    if (code == KEY_PREV || code == KEY_NEXT || code == KEY_MUTE || code == KEY_BACK || code == KEY_WMODE) {
                        Matcher m0 = Pattern.compile("cmd_data\\[0\\]\\s*=\\s*(0[xX][0-9a-fA-F]+|\\d+)").matcher(line);
                        if (m0.find()) {
                            if (parseCmdKeyStateIsPress(m0.group(1))) {
                                onKeyTriggered(code);
                            }
                        } else {
                            onKeyTriggered(code);
                        }
                        return code;
                    }
                }
            } catch (Exception ignored) {}
        }
        return 0;
    }

    /**
     * 按键核心触发入口（单击即发 · 0ms 零延迟极速模式）
     */
    public void onKeyTriggered(final int keyCode) {
        handleKeyDownInternal(keyCode);
    }

    private void handleKeyDownInternal(final int keyCode) {
        // ═══ 方控按键学习录制门禁 (借鉴米小江 CarMedia KeyRecorder) ═══
        // 优先级最高：录制态下捕获到的第一个按键直接消费给录制回调，绝不触发任何业务动作，
        // 确保学习期间不会误触 360 / 切歌 / 高德等已有映射（门禁铁律：录制通道与业务通道物理隔离）。
        KeyLearningCapture cb = sKeyLearningCallback;
        if (cb != null) {
            sKeyLearningCallback = null; // 单次捕获即自动结束录制，绝不连续误捕
            Log.i(TAG, "按键学习: 捕获键码 " + keyCode + " (" + getKeyName(keyCode) + ")");
            try {
                cb.onKeyCaptured(keyCode);
            } catch (Throwable t) {
                Log.w(TAG, "按键学习回调异常: " + t.getMessage());
            }
            return;
        }

        if (!wheelMasterCached) return;
        long now = System.currentTimeMillis();
        Long lastTime = lastKeyTriggerTime.get(keyCode);
        // 同一按键防抖窗口内，过滤硬件触点抖动与多源并发日志重复。
        // 【多源统一闸门 v1.8.32.10】方控现在三条来源同时常开（日志管道 / ECARX广播 / HAL兜底），
        // 同一个物理按下会被多条来源各报一次，到达时间差实测 10~40ms。
        // 这里不需要额外改动：三条来源最终都汇到本方法，260ms 窗口天然把多源重复吃掉，
        // 一次物理按下只会执行一次动作（这也是先前的既有行为，保持不变）。
        if (lastTime != null && (now - lastTime) < KEY_DEBOUNCE_MS) {
            // 同一按键防抖窗口内，过滤硬件触点抖动与多源并发日志重复
            return;
        }
        lastKeyTriggerTime.put(keyCode, now);

        // 按键全交回原厂：本档不拦任何方向盘按键，全部放行
        if (!isWheelTakeover()) {
            AppLogger.i("方控按键", "处于[按键交回原厂]模式，放行按键事件: " + getKeyName(keyCode));
            return;
        }

        // ═══ 模式 B：自定义列表模式路由 (与模式 A 物理隔离) ═══
        String mappingMode = prefs.getString("wheel_mapping_mode", "preset");
        if ("custom_list".equals(mappingMode)) {
            handleCustomListTrigger(keyCode);
            return;
        }

        final String singleAction = getGestureAction(keyCode, GESTURE_SINGLE);
        if (ACTION_DEFAULT.equals(singleAction)) {
            // 【按键由助手接管】模式下，原厂 MediaKeyReceiver 始终保持启用、由原厂正常收键；
            // 若车主对上一曲/下一曲保留【原厂默认】，助手必须补上切歌职责，
            // 避免因原厂接收器在某些车型上不可用而出现「按键按了没反应」的空转。
            if (isWheelTakeover()) {
                if (keyCode == KEY_NEXT) {
                    AppLogger.i("方控按键", getKeyName(keyCode) + " 处于[原厂默认]，接管模式下执行下一曲切歌");
                    executeAction(ACTION_NEXT_TRACK);
                    return;
                } else if (keyCode == KEY_PREV) {
                    AppLogger.i("方控按键", getKeyName(keyCode) + " 处于[原厂默认]，接管模式下执行上一曲切歌");
                    executeAction(ACTION_PREV_TRACK);
                    return;
                }
            }
            return;
        }

        AppLogger.i("方控按键", getKeyName(keyCode) + " -> 触发【单击】(0ms极速): " + singleAction);
        executeAction(singleAction);
        if (keyCode == KEY_WMODE) {
            // MODE 键接管铁律：无论绑定什么自定义功能（360/高德/App/切歌等），执行后均严格执行防唤醒多媒体门禁
            suppressOriginalMultimedia();
        }
    }

    /**
     * 模式 B：自定义列表分发逻辑 (独立存储、动态查表、0ms 响应)
     */
    private void handleCustomListTrigger(final int keyCode) {
        String jsonStr = prefs.getString("wheel_custom_mapping_list", "[]");
        String targetAction = null;
        try {
            org.json.JSONArray arr = new org.json.JSONArray(jsonStr);
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject item = arr.getJSONObject(i);
                if (item.optInt("code", 0) == keyCode) {
                    targetAction = item.optString("action", ACTION_DEFAULT);
                    break;
                }
            }
        } catch (Throwable t) {
            AppLogger.w("方控按键", "解析自定义映射表异常: " + t.getMessage());
        }

        if (targetAction == null || targetAction.isEmpty() || ACTION_DEFAULT.equals(targetAction)) {
            AppLogger.i("方控按键", "自定义列表模式放行按键: " + getKeyName(keyCode) + " (键码 " + keyCode + ")");
            return;
        }

        AppLogger.i("方控按键", "自定义列表触发: " + getKeyName(keyCode) + " (键码 " + keyCode + ") -> " + targetAction);
        executeAction(targetAction);
        if (keyCode == KEY_WMODE) {
            suppressOriginalMultimedia();
        }
    }

    /**
     * 按下事件兼容入口
     */
    public void handleKeyDown(final int keyCode) {
        onKeyTriggered(keyCode);
    }

    /**
     * 抬起事件兼容入口
     */
    public void handleKeyUp(final int keyCode) {
        // 单击即发极速模式无需等待抬起
    }

    /**
     * 单次兼容分发入口 (兼容旧调用)
     */
    public void handleWheelKey(int keyCode) {
        onKeyTriggered(keyCode);
    }

    // ================= 方控按键学习 (录制键码) =================

    /**
     * 开始按键学习录制：下一个捕获到的方控按键将被录制回调消费，不触发任何业务动作。
     * @return true=受理成功（服务已在运行）
     */
    public static boolean startKeyLearning(KeyLearningCapture callback) {
        if (callback == null) return false;
        if (VehicleAutomationService.getInstance() == null) return false;
        sKeyLearningCallback = callback;
        Log.i(TAG, "按键学习: 录制已开启，等待车主按下方向盘按键...");
        return true;
    }

    /** 停止学习录制（弹窗取消 / 超时兜底） */
    public static void stopKeyLearning() {
        sKeyLearningCallback = null;
    }

    /** 当前是否处于学习录制态 */
    public static boolean isKeyLearning() {
        return sKeyLearningCallback != null;
    }

    private String getKeyName(int keyCode) {
        switch (keyCode) {
            case KEY_BACK: return "右方向盘 ① 主页/返回键";
            case KEY_OK: return "右方向盘 ② 滚轮垂直按压";
            case KEY_MUTE: return "右方向盘 ③ 静音键";
            case KEY_NEXT: return "右方向盘 ④ 下一曲";
            case KEY_CUSTOM: return "右方向盘 ⑤ 自定义按键";
            case KEY_WMODE: return "右方向盘 ⑥ MODE 键";
            case KEY_PREV: return "右方向盘 ⑦ 上一曲";
            case KEY_VOL_DOWN: return "音量减/滚轮下拨";
            case KEY_VOL_UP: return "音量加/滚轮上拨";
            case KEY_CALL: return "左方向盘 ⑤ 电话按键";
            case KEY_VOICE: return "左方向盘 ⑥ 语音按键";
            case KEY_HOME_ALREADY: return "桌面二次 Home 键";
            default: return "按键(Code:" + keyCode + ")";
        }
    }

    // 同一动作跨通道去重窗口：HAL/logcat/广播可能在短时间内同时到达，只执行一次
    private final Map<String, Long> lastActionTime = new HashMap<>();
    private static final long ACTION_DEDUP_MS = 300;

    // 播放/暂停方向缓存：媒体中心 PlaybackState 广播可能滞后 1~2 秒，
    // 窗口内以上次下发方向推算当前应处状态，杜绝读态滞后导致暂停/播放方向反转
    private volatile long lastToggleActionAt = 0L;
    private volatile boolean lastToggleWasPause = false;
    private static final long TOGGLE_STATE_CACHE_MS = 1200;

    // ═══ 防连切两首：让位观察与签名补刀算法 (借鉴米小江 CarMedia 1.6.8 scheduleReceiverCutFallback) ═══
    // 痛点：本地播放器自己也在监听 MEDIA_BUTTON 广播，方控再补发一次切歌 → 一次按压连跳两首。
    // 解法：执行 NEXT/PREV 前先记录曲目签名(歌名+歌手+时长)，若目标播放器已在活跃播放，
    // 先按兵不动等 900ms；900ms 后签名没变(播放器哑火没切动)才由助手补刀切歌；签名已变则静默退出。
    // 既有失败兜底不受影响：补刀后才进入原有的「多级互斥派发」链路。
    private static final long SKIP_VERIFY_DELAY_MS = 900;
    private static final long SKIP_DEDUP_MIN_MS = 150;
    private final android.os.Handler skipVerifyHandler = new android.os.Handler(Looper.getMainLooper());
    private final long[] lastSkipFallbackAt = new long[2]; // 0=PREV, 1=NEXT

    /** 播放目标包名 -> 是否自带 MEDIA_BUTTON 接收器（自带=可能与助手双触发连切两首） */
    private boolean targetHasOwnMediaButtonReceiver(String targetPkg) {
        if (targetPkg == null || targetPkg.isEmpty()) return false;
        try {
            android.content.Intent q = new android.content.Intent(android.content.Intent.ACTION_MEDIA_BUTTON);
            q.setPackage(targetPkg);
            java.util.List<android.content.pm.ResolveInfo> rs = context.getPackageManager().queryBroadcastReceivers(q, 0);
            return rs != null && !rs.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 采集当前活跃播放会话的曲目签名 (歌名|歌手|时长)，无活跃会话返回空串 */
    private String currentTrackSignature() {
        try {
            MediaSessionManager msm = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return "";
            List<MediaController> controllers = msm.getActiveSessions(null);
            if (controllers == null) return "";
            for (MediaController mc : controllers) {
                if (mc == null) continue;
                android.media.session.PlaybackState st = mc.getPlaybackState();
                if (st == null || st.getState() != android.media.session.PlaybackState.STATE_PLAYING) continue;
                String pkg = mc.getPackageName();
                if (isIgnoredMediaPackage(pkg)) continue;
                android.media.MediaMetadata md = mc.getMetadata();
                if (md == null) return "";
                String t = md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE);
                String a = md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST);
                long d = md.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION);
                return (t == null ? "" : t) + "|" + (a == null ? "" : a) + "|" + d;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /**
     * 防连切切歌入口：先让位观察，签名未变才补刀。
     * @param keyCode KEYCODE_MEDIA_NEXT 或 KEYCODE_MEDIA_PREVIOUS
     * @param targetSource 已解析的音频源
     */
    private void dispatchSkipWithDeferVerify(final int keyCode, final int targetSource) {
        // 蓝牙独占直发通道维持既有零等待行为（手机端 AVRCP 天然单次消费，无连切问题）
        if (targetSource == SOURCE_BLUETOOTH) {
            sendMediaKeyEvent(keyCode, targetSource);
            return;
        }
        final boolean isNext = (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT);
        final int dir = isNext ? 1 : 0;
        final String beforeSig = currentTrackSignature();
        final String targetPkg = resolveTargetMediaPackage();

        // 前置判定：无曲目活跃 / 目标播放器不自带媒体键接收器 → 直发（现状行为，无回归风险）
        if (beforeSig.isEmpty() || !targetHasOwnMediaButtonReceiver(targetPkg)) {
            sendMediaKeyEvent(keyCode, targetSource);
            return;
        }

        final long now = System.currentTimeMillis();
        // 跨通道抖动抑制：上次补刀极近(150ms 内)视为重复事件直接吞掉
        if (now - lastSkipFallbackAt[dir] < SKIP_DEDUP_MIN_MS) {
            Log.i(TAG, "防连切去重: " + (isNext ? "NEXT" : "PREV") + " 触发过近，忽略本次");
            return;
        }

        Log.i(TAG, "防连切让位观察: 目标 " + targetPkg + " 自带媒体键接收器，先等待其自行切歌 (900ms)");
        skipVerifyHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                String afterSig = currentTrackSignature();
                // 签名未变 = 播放器 900ms 内没有自行切歌(哑火) → 助手补刀执行
                if (afterSig.equals(beforeSig) && !beforeSig.isEmpty()) {
                    lastSkipFallbackAt[dir] = System.currentTimeMillis();
                    Log.i(TAG, "防连切补刀: 观察窗内曲目未变化，由助手接管切歌 (" + (isNext ? "NEXT" : "PREV") + ")");
                    sendMediaKeyEvent(keyCode, resolveCurrentAudioSource());
                } else {
                    Log.i(TAG, "防连切静默退出: 目标播放器已自行完成切歌，助手不再补发");
                }
            }
        }, SKIP_VERIFY_DELAY_MS);
    }

    private void executeAction(String action) {
        if (action == null || ACTION_DEFAULT.equals(action)) return;
        long now = System.currentTimeMillis();
        Long last = lastActionTime.get(action);
        if (last != null && (now - last) < ACTION_DEDUP_MS) {
            AppLogger.i("方控按键", "动作 " + action + " " + ACTION_DEDUP_MS + "ms 内重复触发，已去重");
            return;
        }
        lastActionTime.put(action, now);
        Log.i(TAG, "Executing wheel action: " + action);
        if (action.startsWith("app:")) {
            String pkg = action.substring(4).trim();
            launchCustomApp(pkg);
            return;
        }
        switch (action) {
            case ACTION_OPEN_360:
                toggle360Camera();
                break;
            case ACTION_OPEN_NAVI:
                openAmapNavi();
                break;
            case ACTION_OPEN_MEDIA_SOURCE:
                openActiveMediaSource();
                break;
            case ACTION_PLAY_PAUSE:
                // 根治「单击暂停后音乐又自动续播」（2026-09-16 用户真车复现）：
                // 1) 播放判定必须包含原厂多媒体（isAnyMediaPlaying 已修），否则原厂在放时
                //    抑制窗口不武装，原车 EAS 约 1.5 秒后重新仲裁把暂停强行顶回播放；
                // 2) 严禁下发 TOGGLE 型 KEYCODE_MEDIA_PLAY_PAUSE：官方级三重通道会重复注入
                //    （AudioManager 1 次 + 每活跃会话 1 次 + 3 个车机音乐包广播），
                //    toggle 键注入偶数次 = 净效果回原态，且通道间 PlaybackState 异步更新
                //    存在读态竞态会把暂停反向 play 回去。改为状态判定后下发幂等键
                //    （KEYCODE_MEDIA_PAUSE / KEYCODE_MEDIA_PLAY），无论注入几次语义不变。
                // 3) 1.2 秒方向缓存：媒体中心 PlaybackState 广播可能滞后 1~2 秒，
                //    缓存窗口内以上次下发方向推算当前应处状态，杜绝读态滞后导致反向。
                boolean playingNow;
                long toggleNow = System.currentTimeMillis();
                if (toggleNow - lastToggleActionAt < TOGGLE_STATE_CACHE_MS) {
                    playingNow = !lastToggleWasPause; // 上次发 PAUSE → 系统应处暂停态 → 本次视为不在放
                } else {
                    playingNow = isAnyMediaPlaying();
                }
                lastToggleActionAt = toggleNow;
                lastToggleWasPause = playingNow;

                int targetSource = resolveCurrentAudioSource();
                AppLogger.i("方控按键", "play_pause 仲裁目标: targetSource=" + (targetSource == SOURCE_BLUETOOTH ? "BLUETOOTH" : "LOCAL") + ", playingNow=" + playingNow);

                if (playingNow) {
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit().putBoolean("user_manually_paused_media", true).apply();
                    // 仅当目标源为手机蓝牙时，才武装 15 秒抑制窗口防反弹；本地音乐绝不抑制蓝牙！
                    if (targetSource == SOURCE_BLUETOOTH) {
                        EasMediaBridge.getInstance(context).suppressAutoWakeAfterUserPause(15000);
                    }
                    sendMediaKeyEvent(KeyEvent.KEYCODE_MEDIA_PAUSE, targetSource);
                } else {
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit().putBoolean("user_manually_paused_media", false).apply();
                    if (targetSource == SOURCE_BLUETOOTH) {
                        // 核心：用户主动恢复播放时，立即解除暂停抑制窗口，并重新激活选通蓝牙物理通道
                        EasMediaBridge.getInstance(context).clearAutoWakeSuppression();
                        EasMediaBridge.getInstance(context).activateBluetoothChannelExplicit();
                    }
                    sendMediaKeyEvent(KeyEvent.KEYCODE_MEDIA_PLAY, targetSource);
                }
                break;
            case ACTION_NEXT_TRACK:
                dispatchSkipWithDeferVerify(KeyEvent.KEYCODE_MEDIA_NEXT, resolveCurrentAudioSource());
                break;
            case ACTION_PREV_TRACK:
                dispatchSkipWithDeferVerify(KeyEvent.KEYCODE_MEDIA_PREVIOUS, resolveCurrentAudioSource());
                break;
            case ACTION_MUTE_TOGGLE:
                toggleMute();
                break;
            case ACTION_SCREEN_OFF:
                turnScreenOff();
                break;
        }
    }

    /**
     * 蓝牙开关是否已打开（蓝牙修复分入口判定：蓝牙关时走纯原厂直发，不武装抑制窗口）。
     */
    private boolean isBluetoothEnabled() {
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            return ba != null && ba.isEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 判定蓝牙是否处于已连接手机状态（A2DP Sink 已连通）
     */
    private boolean isBluetoothDeviceConnected() {
        try {
            if (EasMediaBridge.getInstance(context).isA2dpSinkConnected()) {
                return true;
            }
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba != null && ba.isEnabled()) {
                // 11 = BluetoothProfile.A2DP_SINK, 2 = BluetoothProfile.STATE_CONNECTED
                return ba.getProfileConnectionState(11) == 2;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * 获取系统底层当前持有音频焦点的包名（吉利系统权威真源）
     */
    private String getSystemAudioFocusPackage() {
        try {
            String focus = android.provider.Settings.System.getString(context.getContentResolver(), "audio_focus");
            if (focus != null) {
                return focus.trim();
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /**
     * 判定当前活跃音源：SOURCE_BLUETOOTH 还是 SOURCE_LOCAL
     * 覆盖开启蓝牙前、开启蓝牙后、以及多音源共存时的权威真源仲裁
     */
    private int resolveCurrentAudioSource() {
        try {
            String focusPkg = getSystemAudioFocusPackage();
            if ("com.android.bluetooth".equals(focusPkg)) {
                // 只有当蓝牙真正处于推流活跃状态时，才确认为蓝牙音源；
                // 若推流已停止，说明微信语音或瞬态播放已结束，绝不滞留独占蓝牙，应调度回本地音乐
                if (EasMediaBridge.getInstance(context).isBluetoothChannelActive()) {
                    sLastActiveAudioSource = SOURCE_BLUETOOTH;
                    return SOURCE_BLUETOOTH;
                }
            }
            if (!focusPkg.isEmpty() && !"app.onepve.geely2022".equals(focusPkg) && !"com.android.bluetooth".equals(focusPkg)) {
                // 本地应用（如 com.tencent.qqmusiccar、ecarx.xsf.mediacenter 等）明确持有焦点
                sLastActiveAudioSource = SOURCE_LOCAL;
                return SOURCE_LOCAL;
            }

            // 若 focus 为空或自身：通过底层推流与系统音乐状态辅助判定
            if (EasMediaBridge.getInstance(context).isBluetoothChannelActive()) {
                sLastActiveAudioSource = SOURCE_BLUETOOTH;
                return SOURCE_BLUETOOTH;
            }

            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.isMusicActive()) {
                sLastActiveAudioSource = SOURCE_LOCAL;
                return SOURCE_LOCAL;
            }

            // 核心仲裁：检查车主配置的【首选音源】(尊重车主设置，完美消除蓝牙与本地音乐冲突)
            try {
                SharedPreferences sp = context.getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                String primaryPkg = sp.getString("vehicle_speed_autoplay_pkg", "com.tencent.qqmusiccar");
                boolean primaryIsBt = "com.android.bluetooth".equals(primaryPkg) || (primaryPkg != null && primaryPkg.contains("bluetooth"));

                if (isBluetoothDeviceConnected()) {
                    if (primaryIsBt) {
                        // 车主首选音源即手机蓝牙：即使处于暂停(未推流)，按键也直接唤醒手机蓝牙播放！
                        sLastActiveAudioSource = SOURCE_BLUETOOTH;
                        return SOURCE_BLUETOOTH;
                    }
                }
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
        return SOURCE_LOCAL;
    }

    /**
     * 当前是否有媒体正在播放（用于判定本次 play_pause 究竟会「暂停」还是「恢复」）。
     * 结合吉利系统底层音频焦点、A2DP推流、AudioManager与MediaSession进行权威综合仲裁。
     */
    private boolean isAnyMediaPlaying() {
        try {
            String focusPkg = getSystemAudioFocusPackage();
            if ("com.android.bluetooth".equals(focusPkg)) {
                sLastActiveAudioSource = SOURCE_BLUETOOTH;
                return EasMediaBridge.getInstance(context).isBluetoothChannelActive();
            }
            if (!focusPkg.isEmpty() && !"app.onepve.geely2022".equals(focusPkg)) {
                sLastActiveAudioSource = SOURCE_LOCAL;
                AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
                if (am != null && am.isMusicActive()) {
                    return true;
                }
            }

            if (EasMediaBridge.getInstance(context).isBluetoothChannelActive()) {
                sLastActiveAudioSource = SOURCE_BLUETOOTH;
                return true;
            }

            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.isMusicActive()) {
                sLastActiveAudioSource = SOURCE_LOCAL;
                return true;
            }

            MediaSessionManager msm = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                java.util.List<MediaController> controllers = msm.getActiveSessions(null);
                if (controllers != null) {
                    for (MediaController mc : controllers) {
                        if (mc == null) continue;
                        String pkg = mc.getPackageName();
                        if (context.getPackageName().equals(pkg)) {
                            continue;
                        }
                        android.media.session.PlaybackState st = mc.getPlaybackState();
                        if (st != null && st.getState() == android.media.session.PlaybackState.STATE_PLAYING) {
                            if ("com.android.bluetooth".equals(pkg)) {
                                sLastActiveAudioSource = SOURCE_BLUETOOTH;
                            } else if (!"ecarx.xsf.mediacenter".equals(pkg) && !"com.ecarx.multimedia".equals(pkg)) {
                                sLastActiveAudioSource = SOURCE_LOCAL;
                            }
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void launchCustomApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        try {
            Intent intent = context.getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                context.startActivity(intent);
                AppLogger.i("方控按键", "已成功调起自定义应用: " + pkg);
                suppressOriginalMultimedia();
            } else {
                AppLogger.w("方控按键", "未找到应用启动入口: " + pkg);
            }
        } catch (Exception e) {
            AppLogger.e("方控按键", "调起自定义应用失败: " + e.getMessage());
        }
    }

    public boolean isBinyueCoolPlatform() {
        try {
            IVehiclePlatform platform = VehiclePlatformFactory.getPlatform(context);
            if (platform instanceof BinyueCoolPlatform) return true;
            if (platform != null && "binyue_cool_e02".equals(platform.getPlatformCode())) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    public static boolean is360PackageName(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if ("ecarx.camera.calibration".equals(pkg)
                || "com.geely.pnd.avm".equals(pkg)
                || "com.ecarx.avm".equals(pkg)
                || "com.android.car.avm".equals(pkg)
                || "com.jsbd.avm".equals(pkg)) {
            return true;
        }
        String lower = pkg.toLowerCase();
        return lower.contains("camera.calibration") || lower.contains(".avm") || lower.endsWith(".avm");
    }

    public boolean is360CameraActive() {
        if (VehicleAutomationService.isAvmCameraShowing) {
            return true;
        }
        try {
            String fg = ForegroundAppDetector.getForegroundPackage(context);
            if (is360PackageName(fg)) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static volatile boolean sNonCool360StateOpen = false;
    private static volatile long sLast360ToggleTimestamp = 0L;

    private void toggle360Camera() {
        boolean isCool = isBinyueCoolPlatform();
        if (isCool) {
            // 缤越 COOL 专车: 维持原汁原味的原厂循环态
            if (is360CameraActive()) {
                AppLogger.i("方控按键", "【缤越COOL循环态】检测到 360 全景正处于前台运行，按键执行【退出 360】");
                close360Camera();
            } else {
                AppLogger.i("方控按键", "【缤越COOL循环态】检测到 360 全景未在前台，按键执行【打开 360】");
                open360Camera();
            }
        } else {
            // 非本车平台时的一开一关兜底（专用版平台恒定，正常不会走到这里）
            long now = System.currentTimeMillis();
            boolean fgActive = is360CameraActive();
            // 若前台明确在 360，或最近 60 秒内通过本键打开过处于开启态，本次执行关闭
            boolean shouldClose = fgActive || (sNonCool360StateOpen && (now - sLast360ToggleTimestamp < 60_000L));
            if (shouldClose) {
                AppLogger.i("方控按键", "【一开一关兜底】当前处于开启态(fg=" + fgActive + ", stateOpen=" + sNonCool360StateOpen + ")，按键执行【退出 360】");
                sNonCool360StateOpen = false;
                sLast360ToggleTimestamp = now;
                close360Camera();
            } else {
                AppLogger.i("方控按键", "【一开一关兜底】当前处于关闭态，按键执行【打开 360】");
                sNonCool360StateOpen = true;
                sLast360ToggleTimestamp = now;
                open360Camera();
            }
        }
    }

    private void close360Camera() {
        try {
            // 1. 发送吉利官方原厂 VR 退出广播（缤越 COOL 等支持原厂 VR 广播的平台秒级退出）
            Intent closeIntent = new Intent("ecarx.intent.broadcast.action.ECARX_VR_APP_CLOSE");
            closeIntent.setData(Uri.parse("ecarx://vr.com/360全景"));
            closeIntent.setPackage("ecarx.camera.calibration");
            context.sendBroadcast(closeIntent);

            Intent closeIntentGlobal = new Intent("ecarx.intent.broadcast.action.ECARX_VR_APP_CLOSE");
            closeIntentGlobal.setData(Uri.parse("ecarx://vr.com/360全景"));
            context.sendBroadcast(closeIntentGlobal);
            AppLogger.i("方控按键", "已下发吉利原厂 VR 指令退出 360 全景界面");
        } catch (Exception e) {
            AppLogger.w("方控按键", "退出 360 失败: " + e.getMessage());
        }
    }

    private void open360Camera() {
        try {
            String targetPkg = "ecarx.camera.calibration";
            PackageManager pm = context.getPackageManager();
            Intent intent = pm.getLaunchIntentForPackage(targetPkg);
            if (intent == null) {
                // 非 COOL 车型常见包名探测
                String[] candidates = new String[]{
                        "com.geely.pnd.avm",
                        "com.ecarx.avm",
                        "com.android.car.avm",
                        "com.jsbd.avm"
                };
                for (String c : candidates) {
                    Intent ci = pm.getLaunchIntentForPackage(c);
                    if (ci != null) {
                        targetPkg = c;
                        intent = ci;
                        break;
                    }
                }
            }
            if (intent == null) {
                intent = new Intent(Intent.ACTION_MAIN);
                intent.setComponent(new ComponentName("ecarx.camera.calibration", "ecarx.camera.calibration.MainActivity"));
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            context.startActivity(intent);
            AppLogger.i("方控按键", "已下发指令秒级唤起 360 全景环视 (" + targetPkg + ")");

            suppressOriginalMultimedia();
        } catch (Exception e) {
            AppLogger.w("方控按键", "唤起 360 失败: " + e.getMessage());
        }
    }

    public void suppressOriginalMultimedia() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 若原厂多媒体已被车主在应用管理中冻结停用（纯内存变量 0ns 判断），直接返回，绝不重复调用 ADB
                    if (isMultimediaFrozenFast(context)) {
                        return;
                    }
                    Intent pauseIntent = new Intent("ecarx.intent.action.STOP");
                    pauseIntent.setPackage("com.ecarx.multimedia");
                    context.sendBroadcast(pauseIntent);
                } catch (Throwable ignored) {}
                // 【2026-12-07 已移除】原此处还有一条 am force-stop com.ecarx.multimedia 特权强杀。
                //   车主已用 ADB 工具把原厂多媒体冻结，助手不再需要管理多媒体；
                //   且该命令走 executePrivileged，会在 ADB 总开关关闭时回落普通 shell 绕过门禁。
                //   现在只保留上面那条普通广播（无需特权、不碰 ADB）。
            }
        }).start();
    }

    private void openAmapNavi() {
        try {
            String naviPkg = prefs.getString("preferred_navi_pkg", "com.autonavi.amapauto");
            Intent intent = context.getPackageManager().getLaunchIntentForPackage(naviPkg);
            if (intent == null && !"com.autonavi.amapauto".equals(naviPkg)) {
                intent = context.getPackageManager().getLaunchIntentForPackage("com.autonavi.amapauto");
            }
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                context.startActivity(intent);
                AppLogger.i("方控按键", "已唤起当前主力导航: " + (intent.getPackage() != null ? intent.getPackage() : naviPkg));
                suppressOriginalMultimedia();
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to launch Navigation: " + e.getMessage());
        }
    }

    private void toggleMute() {
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                boolean muted = am.isStreamMute(AudioManager.STREAM_MUSIC);
                am.setStreamMute(AudioManager.STREAM_MUSIC, !muted);
            }
        } catch (Exception ignored) {}
    }

    private void turnScreenOff() {
        try {
            // 优先采用 Android 原生系统屏保 Somnambulator（车友 XML 123.prj P#29 黄金方案实证）
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.setComponent(new ComponentName("com.android.systemui", "com.android.systemui.Somnambulator"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            context.startActivity(intent);
            AppLogger.i("方控按键", "已唤起 Android 原生屏保息屏 (Somnambulator)");
        } catch (Throwable e) {
            AppLogger.w("方控按键", "调起 Somnambulator 原生屏保失败，尝试回退屏保服务: " + e.getMessage());
            try {
                IdleScreensaverManager.triggerNow(context);
            } catch (Throwable ignored) {}
        }
    }

    /**
     * 媒体按键分发机制 (支持蓝牙通道独占直发与本地播放器分发)
     */
    public void sendMediaKeyEventPublic(int keyCode) {
        int target = resolveCurrentAudioSource();
        sendMediaKeyEvent(keyCode, target);
    }

    private void sendMediaKeyEvent(int keyCode) {
        sendMediaKeyEvent(keyCode, SOURCE_LOCAL);
    }

    private void sendMediaKeyEvent(int keyCode, int targetSource) {
        long now = SystemClock.uptimeMillis();

        // ════════════════════════════════════════════════════════════
        // 分支 A：蓝牙通道独占直发（当目标源为手机蓝牙时，100% 对齐 1.7.47 正式版精髓）
        // 核心铁律：严禁向 QQ音乐/本地播放器广播媒体键，严禁调用 AudioManager 全局分发，
        // 彻底杜绝本地音乐抢占系统音频焦点导致原生蓝牙协议栈下发 AVRCP PAUSE(70) 秒停手机！
        // 允许在暂停时按播放键唤醒手机蓝牙恢复播放！
        // ════════════════════════════════════════════════════════════
        if (targetSource == SOURCE_BLUETOOTH) {
            boolean dispatchedToBt = false;
            try {
                if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY) {
                    EasMediaBridge.getInstance(context).clearAutoWakeSuppression();
                    EasMediaBridge.getInstance(context).activateBluetoothChannelExplicit();
                }

                MediaSessionManager msm = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
                if (msm != null) {
                    List<MediaController> controllers = msm.getActiveSessions(null);
                    if (controllers != null) {
                        for (MediaController mc : controllers) {
                            if (mc != null && "com.android.bluetooth".equals(mc.getPackageName())) {
                                if (mc.getTransportControls() != null) {
                                    if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                                        mc.getTransportControls().skipToNext();
                                    } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                                        mc.getTransportControls().skipToPrevious();
                                    } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                                        mc.getTransportControls().pause();
                                    } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY) {
                                        mc.getTransportControls().play();
                                    } else {
                                        mc.dispatchMediaButtonEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                                        mc.dispatchMediaButtonEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                                    }
                                    dispatchedToBt = true;
                                    Log.i(TAG, "Exclusive TransportControls dispatched to com.android.bluetooth (code=" + keyCode + ")");
                                }
                                break;
                            }
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Exclusive Bluetooth TransportControls error: " + e.getMessage());
            }

            // 若 MediaSession 未命中（极端情况），定向显式广播仅发给 com.android.bluetooth
            if (!dispatchedToBt) {
                try {
                    Intent down = new Intent(Intent.ACTION_MEDIA_BUTTON);
                    down.setPackage("com.android.bluetooth");
                    down.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                    context.sendOrderedBroadcast(down, null);

                    Intent up = new Intent(Intent.ACTION_MEDIA_BUTTON);
                    up.setPackage("com.android.bluetooth");
                    up.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                    context.sendOrderedBroadcast(up, null);
                    Log.i(TAG, "Exclusive directed broadcast sent to com.android.bluetooth (code=" + keyCode + ")");
                } catch (Exception ignored) {}
            }
            return; // 蓝牙独占直发完毕，直接返回，绝不进入本地播放器逻辑！
        }

        // ════════════════════════════════════════════════════════════
        // ════════════════════════════════════════════════════════════
        // 分支 B：车机本地播放器 / HiCar / 互联盒子分发
        // 采用单点锁定 + 分级互斥派发架构（MediaSession优先 -> 定向广播次优 -> 系统兜底，杜绝按一次换两下歌）
        // ════════════════════════════════════════════════════════════
        // 0. 核心音源对齐：确保底层 EAS 物理通道切换至 6 号本地/在线通道，并同步桌面卡片状态
        EasMediaBridge.getInstance(context).activateLocalMediaChannel();

        // 1. 动态解析本次控制的目标应用（防串音核心真源）
        String targetPkg = resolveTargetMediaPackage();
        Log.i(TAG, "Resolved target media package: " + (targetPkg.isEmpty() ? "NONE" : targetPkg) + " (code=" + keyCode + ")");

        boolean isPlaying = isAnyMediaPlaying();
        boolean isTrackSkip = (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        boolean dispatched = false;

        // 2. 第一级优先通道: MediaSessionManager 传输控制 (现代播放器标准，直接控制 TransportControls，精准且零串音)
        // 2.1 专项硬件直通：若目标锁定为 QQ音乐车机版，优先使用老版本《QQ音乐助手》验证的 AIDL 直通通道
        if (!dispatched && QQMusicCarController.PACKAGE_QQMUSICCAR.equals(targetPkg)) {
            try {
                QQMusicCarController qqCtrl = QQMusicCarController.getInstance(context);
                if (qqCtrl.isInstalled()) {
                    if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                        dispatched = qqCtrl.skipToNext();
                        Log.i(TAG, "QQMusicCarController skipToNext result=" + dispatched);
                    } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                        dispatched = qqCtrl.skipToPrevious();
                        Log.i(TAG, "QQMusicCarController skipToPrevious result=" + dispatched);
                    } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY) {
                        dispatched = qqCtrl.resumeMusic();
                        Log.i(TAG, "QQMusicCarController resumeMusic result=" + dispatched);
                    } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                        dispatched = qqCtrl.pauseMusic();
                        Log.i(TAG, "QQMusicCarController pauseMusic result=" + dispatched);
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "QQMusicCarController direct dispatch error: " + t.getMessage());
            }
        }

        try {
            MediaSessionManager msm = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                List<MediaController> controllers = null;
                try {
                    controllers = msm.getActiveSessions(null);
                } catch (Exception ignored) {}
                if (controllers != null) {
                    for (MediaController mc : controllers) {
                        if (mc != null && mc.getTransportControls() != null) {
                            String pkg = mc.getPackageName();
                            if (isIgnoredMediaPackage(pkg)) {
                                continue;
                            }
                            // 防串音铁律：若已明确锁定目标应用，只对该应用执行 TransportControls！
                            if (!targetPkg.isEmpty() && !targetPkg.equals(pkg)) {
                                continue;
                            }
                            if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                                mc.getTransportControls().skipToNext();
                                if (!isPlaying) {
                                    mc.getTransportControls().play();
                                }
                                dispatched = true;
                            } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                                mc.getTransportControls().skipToPrevious();
                                if (!isPlaying) {
                                    mc.getTransportControls().play();
                                }
                                dispatched = true;
                            } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                                // 幂等暂停：无论状态广播是否滞后，pause() 语义恒定为暂停
                                mc.getTransportControls().pause();
                                dispatched = true;
                            } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY) {
                                // 幂等播放：与 pause() 对称，杜绝 TOGGLE 读态竞态反向
                                mc.getTransportControls().play();
                                dispatched = true;
                            } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                                android.media.session.PlaybackState state = mc.getPlaybackState();
                                if (state != null && state.getState() == android.media.session.PlaybackState.STATE_PLAYING) {
                                    mc.getTransportControls().pause();
                                } else if (state != null && (state.getState() == android.media.session.PlaybackState.STATE_PAUSED || state.getState() == android.media.session.PlaybackState.STATE_STOPPED)) {
                                    mc.getTransportControls().play();
                                } else {
                                    mc.dispatchMediaButtonEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                                    mc.dispatchMediaButtonEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                                }
                                dispatched = true;
                            }
                            Log.i(TAG, "TransportControls dispatched to " + pkg + ", completed single delivery");
                            if (!targetPkg.isEmpty() || dispatched) {
                                break; // 目标已命中，跳出循环，绝不再走后续通道防止切歌换两下
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "MediaSession transportControls error: " + e.getMessage());
        }

        // 3. 第二级通道: 定向显式广播调度 (若 MediaSession 未拦截命中，向目标或系统安装应用下发标准按键广播与酷我私有广播)
        if (!dispatched) {
            List<String> broadcastTargets = new ArrayList<>();
            if (!targetPkg.isEmpty()) {
                broadcastTargets.add(targetPkg);
            } else {
                // 未锁定具体单一应用时，向整车已安装的媒体应用派发标准按键
                broadcastTargets.addAll(getInstalledMediaPackages());
            }

            // 仅在明确是切歌键（NEXT/PREV）或对应键值时下发纯粹的媒体按键广播，绝不附加 KEYCODE_MEDIA_PLAY，绝不拉起前后台进程
            for (String pkg : broadcastTargets) {
                try {
                    // 查询应用声明的显式 MediaButtonReceiver 组件
                    Intent bQuery = new Intent(Intent.ACTION_MEDIA_BUTTON);
                    bQuery.setPackage(pkg);
                    List<ResolveInfo> receivers = context.getPackageManager().queryBroadcastReceivers(bQuery, 0);
                    boolean explicitSent = false;
                    if (receivers != null && !receivers.isEmpty()) {
                        for (ResolveInfo ri : receivers) {
                            if (ri.activityInfo != null) {
                                ComponentName comp = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
                                Intent down = new Intent(Intent.ACTION_MEDIA_BUTTON);
                                down.setComponent(comp);
                                down.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                                context.sendOrderedBroadcast(down, null);

                                Intent up = new Intent(Intent.ACTION_MEDIA_BUTTON);
                                up.setComponent(comp);
                                up.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                                context.sendOrderedBroadcast(up, null);
                                explicitSent = true;
                                Log.d(TAG, "Explicit media broadcast sent to " + comp.flattenToShortString() + " (code=" + keyCode + ")");
                            }
                        }
                    }
                    if (!explicitSent) {
                        Intent down = new Intent(Intent.ACTION_MEDIA_BUTTON);
                        down.setPackage(pkg);
                        down.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                        context.sendOrderedBroadcast(down, null);

                        Intent up = new Intent(Intent.ACTION_MEDIA_BUTTON);
                        up.setPackage(pkg);
                        up.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                        context.sendOrderedBroadcast(up, null);
                        Log.d(TAG, "Directed media broadcast sent to " + pkg + " (code=" + keyCode + ")");
                    }

                    // 特殊适配：吉利定制酷我音乐 (cn.kuwo.autolitDM / cn.kuwo.kwmusiccar) 额外监听专属 Action 广播
                    if ("cn.kuwo.autolitDM".equals(pkg) || "cn.kuwo.kwmusiccar".equals(pkg)) {
                        try {
                            Intent kwIntent = new Intent("cn.kuwo.autolite.action.MEDIA_BUTTON");
                            kwIntent.setPackage(pkg);
                            kwIntent.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                            if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                                kwIntent.putExtra("EXTRA", "MEDIA_NEXT");
                            } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                                kwIntent.putExtra("EXTRA", "MEDIA_PREV");
                            }
                            context.sendBroadcast(kwIntent);
                        } catch (Exception ignored) {}
                    }
                } catch (Exception ignored) {}
            }
        }

        // 4. 第三级兜底通道: 仅在既无活跃 MediaSession 且无定向广播目标时，才通过系统 AudioManager 全局兜底
        if (!dispatched) {
            try {
                AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                    am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                    Log.i(TAG, "Dispatched fallback media key via AudioManager: " + keyCode);
                }
            } catch (Exception e) {
                Log.w(TAG, "AudioManager fallback error: " + e.getMessage());
            }
        }
    }

    /**
     * 静态已知主流互联与媒体播放器包名兜底库（覆盖 HiCar、互联盒子、汽水、酷我、QQ、网易云等）
     */
    public static final String[] KNOWN_MEDIA_PKGS = {
        // 手机互联 / 投屏
        "com.huawei.hicar",              // 华为官方 HiCar 车机端
        "com.huawei.cvd",                // 华为 HiCar 车载协同服务
        "cn.manstep.phonemirrorBox",     // 车连易 / AutoKit 互联盒子
        "cn.manstep.phonemirror",        // AutoKit 系列
        "net.easyconn",                  // 亿连车机端 (EasyConn)
        "com.baidu.carlife",             // 百度 CarLife
        "com.suding.speedplay",          // 速顶 CarPlay / HiCar
        "com.zjinnova.zlink",            // ZLink 互联
        // 主流本地与在线音乐播放器
        "cn.kuwo.autolitDM",             // 吉利原厂定制酷我音乐车机版
        "cn.kuwo.kwmusiccar",            // 酷我音乐车机公开版
        "cn.kuwo.player",                // 酷我音乐手机版/HD
        "com.luna.music",                // 汽水音乐 (抖音车载/手机版)
        "com.tencent.qqmusiccar",        // QQ音乐车机版
        "com.tencent.qqmusic",           // QQ音乐手机版
        "com.netease.cloudmusiccar",     // 网易云音乐车机版
        "com.netease.cloudmusic",        // 网易云音乐手机版
        "com.kugou.androidCar",          // 酷狗音乐车机版
        "com.kugou.player",              // 酷狗音乐手机版
        "com.ximalaya.ting.androidCar",  // 喜马拉雅车机版
        "com.ximalaya.ting.android",     // 喜马拉雅手机版
        "cn.toside.music.mobile",        // 洛雪音乐 (LX Music)
        "com.kyant.music",               // 椒盐音乐 (Salt Player)
        "remix.myplayer"                 // 经典本地播放器
    };

    /**
     * 判断是否为需要排除的系统/原厂或自身包名（严禁打扰或下发播控以免死循环）
     */
    private boolean isIgnoredMediaPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        return "ecarx.xsf.mediacenter".equals(pkg)
                || "com.ecarx.multimedia".equals(pkg)
                || "com.android.bluetooth".equals(pkg)
                || context.getPackageName().equals(pkg)
                || "android".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.ecarx.xsf.mediacenter".equals(pkg);
    }

    /**
     * 动态探测整车已安装的声明了媒体控制特性的应用包名（合并系统广播扫描与已知兜底库）
     */
    public List<String> getInstalledMediaPackages() {
        List<String> pkgs = new ArrayList<>();
        try {
            PackageManager pm = context.getPackageManager();
            if (pm != null) {
                // 1. 查询声明接收 ACTION_MEDIA_BUTTON 的广播接收器
                Intent mediaIntent = new Intent(Intent.ACTION_MEDIA_BUTTON);
                List<ResolveInfo> receivers = pm.queryBroadcastReceivers(mediaIntent, 0);
                if (receivers != null) {
                    for (ResolveInfo ri : receivers) {
                        if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                            String p = ri.activityInfo.packageName;
                            if (!isIgnoredMediaPackage(p) && !pkgs.contains(p)) {
                                pkgs.add(p);
                            }
                        }
                    }
                }

                // 2. 将静态已知库中已安装的应用合并入列表
                for (String known : KNOWN_MEDIA_PKGS) {
                    if (!pkgs.contains(known)) {
                        try {
                            pm.getPackageInfo(known, 0);
                            pkgs.add(known);
                        } catch (PackageManager.NameNotFoundException ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {}
        return pkgs;
    }

    /**
     * 权威解析当前媒体播控的目标单一包名（防串音核心）：
     * 1. 优先读取系统底层音频焦点持有者；
     * 2. 其次查询当前正在播放 (STATE_PLAYING) 的 MediaSession；
     * 3. 再次读取上次发声应用的记忆 (last_active_media_pkg)；
     * 4. 再次取任意活跃的 MediaSession；
     * 5. 若均未命中，取整车已安装媒体应用中的首选。
     */
    public String resolveTargetMediaPackage() {
        // 1. 核心真源：检查向系统注册且正在播放 (STATE_PLAYING) 的 MediaSession
        // 遵循车规媒体标准生命周期：音乐软件注册到系统后，以系统活跃会话为最高裁决基准
        try {
            MediaSessionManager msm = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                List<MediaController> controllers = msm.getActiveSessions(null);
                if (controllers != null) {
                    for (MediaController mc : controllers) {
                        if (mc != null && mc.getPlaybackState() != null
                                && mc.getPlaybackState().getState() == android.media.session.PlaybackState.STATE_PLAYING) {
                            String pkg = mc.getPackageName();
                            if (!isIgnoredMediaPackage(pkg)) {
                                try {
                                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                            .edit().putString("last_active_media_pkg", pkg).apply();
                                } catch (Throwable ignored) {}
                                return pkg;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 2. 次级真源：读取系统底层音频焦点持有者
        String focusPkg = getSystemAudioFocusPackage();
        if (!focusPkg.isEmpty() && !isIgnoredMediaPackage(focusPkg)) {
            try {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit().putString("last_active_media_pkg", focusPkg).apply();
            } catch (Throwable ignored) {}
            return focusPkg;
        }

        // 3. 检查是否有任意已注册到系统的就绪态 MediaSession（已在后台注册挂载，但当前处于暂停或待机态）
        try {
            MediaSessionManager msm = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                List<MediaController> controllers = msm.getActiveSessions(null);
                if (controllers != null) {
                    for (MediaController mc : controllers) {
                        if (mc != null) {
                            String pkg = mc.getPackageName();
                            if (!isIgnoredMediaPackage(pkg)) {
                                return pkg;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 4. 兜底仲裁：严格尊重车主在设置中选定的【默认首选音源应用】（绝不可硬编码绑死或被过期历史缓存劫持）
        try {
            SharedPreferences sp = context.getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            String configuredPkg = sp.getString("vehicle_speed_autoplay_pkg", null);
            if (configuredPkg != null && !configuredPkg.trim().isEmpty() && !isIgnoredMediaPackage(configuredPkg.trim())) {
                try {
                    context.getPackageManager().getPackageInfo(configuredPkg.trim(), 0);
                    return configuredPkg.trim();
                } catch (PackageManager.NameNotFoundException ignored) {}
            }
        } catch (Throwable ignored) {}

        // 5. 读取上次发声的记忆应用（仅在无活跃会话且未指定默认音源时容灾参考）
        try {
            String lastPkg = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString("last_active_media_pkg", "");
            if (!lastPkg.isEmpty() && !isIgnoredMediaPackage(lastPkg)) {
                try {
                    context.getPackageManager().getPackageInfo(lastPkg, 0);
                    return lastPkg;
                } catch (PackageManager.NameNotFoundException ignored) {}
            }
        } catch (Throwable ignored) {}

        // 6. 若均未命中，返回已安装列表中的首选媒体应用
        List<String> installed = getInstalledMediaPackages();
        if (!installed.isEmpty()) {
            return installed.get(0);
        }

        return "";
    }

    /**
     * 唤起当前发声或活跃的媒体播放源 (零 ADB 耗时，极速响应，尊重助手排序与冻结状态)
     */
    private void openActiveMediaSource() {
        String pkg = resolveTargetMediaPackage();
        AppLogger.i("方控按键", "方控触发唤起当前音乐应用: " + pkg);

        if (pkg == null || pkg.isEmpty()) {
            showToast("未检测到运行中的音乐软件");
            return;
        }

        // 1. 若当前发声源为手机蓝牙：手机蓝牙无独立车机界面，直接友好提示，绝不误触冻结的原厂伴听
        if ("com.android.bluetooth".equals(pkg)) {
            showToast("当前为手机蓝牙音频 · 正在播放手机音乐");
            return;
        }

        // 2. 车载本地音乐应用 (QQ音乐/网易云/酷狗等)：直接拉起到前台
        try {
            Intent intent = context.getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                context.startActivity(intent);
                AppLogger.i("方控按键", "已成功将音乐应用唤起至前台: " + pkg);
            } else {
                showToast("未找到该音乐软件的启动界面");
            }
        } catch (Throwable e) {
            showToast("唤起音乐应用失败");
            AppLogger.w("方控按键", "唤起音乐应用失败: " + e.getMessage());
        }
    }

    private void showToast(final String msg) {
        if (msg == null || msg.isEmpty()) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {}
            }
        });
    }
}
