package app.onepve.geely2022.services;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.content.pm.ResolveInfo;

import app.onepve.geely2022.utils.QQMusicCarController;
import app.onepve.geely2022.utils.NetworkPolicyManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

import app.onepve.geely2022.R;
import app.onepve.geely2022.hal.IVehiclePlatform;
import app.onepve.geely2022.hal.VehiclePlatformFactory;
import app.onepve.geely2022.utils.AdbClient;
import app.onepve.geely2022.utils.AppLogger;
import app.onepve.geely2022.utils.DoorStateManager;
import app.onepve.geely2022.utils.DriveModeManager;
import app.onepve.geely2022.utils.EasMediaBridge;
import app.onepve.geely2022.utils.ForegroundAppDetector;
import app.onepve.geely2022.utils.FuelManager;
import app.onepve.geely2022.utils.OilPriceHelper;
import app.onepve.geely2022.utils.GearStateMachine;
import app.onepve.geely2022.utils.IdleScreensaverManager;
import app.onepve.geely2022.utils.PrefUtils;
import app.onepve.geely2022.utils.SteeringWheelKeyManager;
import app.onepve.geely2022.utils.SystemUtils;
import app.onepve.geely2022.utils.TrunkStateManager;
import app.onepve.geely2022.utils.VehicleVoicePlayer;

/**
 * 吉利座舱自动化与智能联动常驻守护服务（替代第三方 TSK / Tasker）
 * 1. 物理状态翻转机：四门及尾门纯物理边沿状态触发，彻底废弃时间防抖锁，开门未完关门毫秒打断
 * 2. MCU 物理报文锁定：SerialControl_v2_0: 91 02 01 b6(四门) 与 b7(尾门)，阻断 AVM 伪信号
 * 3. 挡位安全播报：MCULog:GearPosition (2=D 前进挡, 4=R 倒车挡)，天然避开 P 挡蓝牙靠近点亮零误报
 * 4. 方向盘方控拦截：Mode键/静音短按转360，集成米小江方控兼容模式单选
 * 5. 蓝牙音频自动接管：监听 A2DP 连接与推流，免点原厂多媒体直接出声
 */
public class VehicleAutomationService extends Service {

    private static final String TAG = "VehicleAutomationService";
    private static final String CHANNEL_ID = "geely2022_daemon";
    private static final int NOTIF_ID = 1002;

    public static volatile boolean isRunning = false;
    public static volatile float latestBatteryVoltage = 0.0f;
    public static volatile boolean voiceMasterSwitch = true;
    public static volatile boolean wheelMasterSwitch = true;
    private float lastSavedBatteryVoltage = -1.0f;
    private String lastReportedDspVol = "";
    private boolean lastReportedDspMute = true;

    // 功能开关
    private boolean enableDoorFl = false;
    private boolean enableDoorFlClose = false;
    private boolean enableDoorFr = false;
    private boolean enableDoorFrClose = false;
    private boolean enableDoorRl = false;
    private boolean enableDoorRlClose = false;
    private boolean enableDoorRr = false;
    private boolean enableDoorRrClose = false;
    private boolean enableDoorRear = false;
    private boolean enableTrunkOpen = false;
    private boolean enableTrunkClose = false;
    private boolean enableGearD = false;
    private boolean enableGearR = false;
    private boolean enableGearP = false;
    private boolean enableGearN = false;
    private boolean enableGearS = false;
    private boolean enableModeSmart = true;
    private boolean enableModeComfort = true;
    private boolean enableModeEco = true;
    private boolean enableModeSport = true;

    // 驾驶模式标准解耦枚举 (100% 根绝底层各协议数值冲突)
    public static final int MODE_COMFORT = 1; // 舒适模式
    public static final int MODE_SPORT   = 2; // 运动模式
    public static final int MODE_ECO     = 3; // 经济模式
    public static final int MODE_SMART   = 4; // 智能模式

    // 状态记录变量 (初始化为 -1，首包仅校准基准绝不误播)
    public static volatile int currentDoorFL = -1;
    public static volatile int currentDoorFR = -1;
    public static volatile int currentDoorRL = -1;
    public static volatile int currentDoorRR = -1;
    public static volatile int currentTrunk = -1;

    public static volatile int lastGearPos = -1;
    public static volatile int lastDriveMode = -1;
    public volatile int lastPowerMode = -1;
    private int lastKeyState = -1;
    private int lastEngineState = -1;
    private int lastHeadlightSts = -1;
    public static volatile int currentSpeedKmH = 0;
    public static volatile int currentFuelPercent = -1; // 实时油箱剩余百分比 (-1 表示等待总线信号读取中)
    public static volatile float currentFuelLiters = -1f; // 实时剩余升数 (-1 表示等待总线信号)

    /** 电源聚合状态字符串（仅变化时才写日志，杜绝心跳刷屏） */
    private String lastPowerStateAggregate = "";

    private String cachedPlatformCode = "";
    private app.onepve.geely2022.hal.IVehiclePlatform cachedPlatform;
    private Thread logcatThread;
    private Process logcatProcess;

    // ═══ Logcat 通道稳定性治理 (v1.8.32-beta.3) ═══
    // 历史故障：-b all 让 logcat 子进程约 20ms 就退出，外层 while 每 2 秒无脑重建，
    // 25 分钟重建 219 次、guard.log 刷屏、方控/车门/挡位信号全断（方控只能靠原厂广播兜底）。
    // 【v1.8.33 修正】退避表封顶。
    // 历史病根：旧表 {2,5,15,30,60} 秒，断得越多等得越久。
    //   而这些等待期间是「完全没有 logcat 通道」的真空期 —— 挡位、车门、尾门报文全在丢。
    //   车主实测感受：「以前最多等 8~10 秒，现在要 10、20、30 秒甚至更长」，正是这张表在作怪。
    //   实测：第 3 次断要空等 15 秒 + 重连抽干期 4 秒 ≈ 19 秒没有挡位信号。
    // 现在改为 {2,2,3,4,5}：最坏只空等 5 秒（+ 抽干 0.8 秒 ≈ 5.8 秒），不再翻倍。
    //   代价：万一车机 logd 彻底不可用，重连会稍频繁一些。但每次重连本身就是几十毫秒的事，
    //   比「静默 60 秒收不到挡位」的代价小得多。
    private static final long[] LOGCAT_BACKOFF_MS = {2000L, 2000L, 3000L, 4000L, 5000L};
    /** 临时性断流（EOF / 被杀 / logd 重载）后的重连间隔：压倒 0.3 秒，不留听不见方控的空窗 */
    private static final long LOGCAT_RECONNECT_MS = 300L;
    // 【开机洪峰铁律 v1.8.33.14】开机前 90 秒内 logd 还在灌开机日志，此时建流极易
    // 报 read: unexpected EOF 被打断。932336 实测：21:06:49 建 #1 → 断 → 21:07:03 建 #2
    // → 断 → 21:07:06 建 #3 → 21:07:15 才抽干完成，整整 26 秒没有实时挡位报文。
    // 车主 21:07:10 已经在换挡，报文全部落在「建立中/抽干中」窗口被丢，表现为
    // 「换了好几圈才有一次声音」。
    // 对策：开机初期把退避压到 400ms 抢回通道（logd 一旦就绪立刻接上），
    // 并允许跳过历史抽干（开机期历史行本来就无意义），建流即实时。
    private static final long BOOT_STORM_WINDOW_MS = 90_000L;   // 开机后 90 秒内算洪峰期
    private static final long BOOT_STORM_BACKOFF_MS = 400L;     // 洪峰期退避压到 0.4 秒
    // 【v1.8.33 修正】假死看门狗从 5 分钟收到 20 秒。
    // 5 分钟太长：通道悄悄死掉后，要 5 分钟才发现，这 5 分钟里挡位/车门全丢，
    //   车主感受就是「怎么按都没反应，过好久才突然好了」。
    // 20 秒足够区分「车真安静」与「通道死了」—— 车机常驻进程每秒都在写日志，20 秒一行都没有必然异常。
    private static final long LOGCAT_SILENCE_WATCHDOG_MS = 20000L;
    private volatile long logcatLastLineAtMs = 0L;
    // 【断线续接 v1.8.33.22】上一次真正交给解析线程的那一行报文自带时间戳与接收时刻。
    // 老内核（1.8.7~1.8.28）从头一路读到底，断流了就重开继续读，断连空档里的换挡/开门报文
    // 只是晚一点到，绝不会凭空消失。v1.8.33 加了「以当前时刻为栅栏」之后，每次重连都把
    // 断连那几百毫秒里发生的报文当成历史整段丢掉 —— 535940 实测 25 秒内断 9 次，
    // 车主恰好在这几个空档里挂挡，就是「拨了没声音」。所以重连时若上次处理位置还新鲜，
    // 就从那里续读，把空档补回来。
    // 【断点续投 v1.8.33.22】-T 续投锚点：格式 "MM-dd HH:mm:ss.SSS"。
    // 建流时用它，logcat 只投递该时刻之后的行 —— 既补齐断连空档，又不重读整个缓冲区。
    private volatile String logcatResumeAny = null;
    private volatile long logcatResumeAtMs = 0L;        // 上次处理的时刻（elapsedRealtime）
    private static final long LOGCAT_RESUME_MAX_AGE_MS = 10000L; // 超过 10 秒就不再补，避免翻旧账
    private volatile boolean logcatEverEstablished = false;   // 就绪提示全程只打一次，杜绝刷屏
    private volatile boolean logcatDrainReported = false;     // 抽干提示全程只打一次
    private volatile boolean logcatWatchdogStarted = false;
    private int logcatConsecutiveFailures = 0;                // 连续失败次数（退避阶梯 + 取证）
    private volatile boolean logcatTailSeekDisabled = false;  // 老系统不认 -T 参数时永久降级，不再反复试错
    private volatile boolean logcatMainOnly = false;          // 断过一次即锁定单 -b main（最稳档，v1.8.34）
    // 【-b all 自愈 v1.8.33.19】个别车型 security/stats 缓冲对第三方不可读，
    // -b all 会立刻 "Unable to open log device" 退出。判定：用 all 建流后 3 秒内 EOF 且一行没读到。
    // 命中即永久降级单 -b main -T 1，本次开机周期内不再试 all —— 只白试 3 秒，不会刷屏重建。
    private volatile boolean logcatAllDisabled = false;

    // 通道健康快照（随诊断包 summary.json 一并带回，车主只需发一个包就能判断通道是否稳）
    private static volatile int sLogcatBuildCount = 0;         // 通道建立次数（全程累计）
    private static volatile int sLogcatFailCount = 0;          // 通道异常断开次数（全程累计）
    private static volatile int sLogcatFallbackCount = 0;      // 方控兜底通道接管次数
    private static volatile String sLogcatLastExit = "";       // 最近一次断开退出码与 stderr 摘要
    private static volatile String sLogcatBuf = "";            // 当前订阅的缓冲区组合
    private static final int RAW_RING_CAPACITY = 100000;       // 约 25~30MB，覆盖 2~3 分钟（够一次完整开关门操作）
    private static final java.util.concurrent.atomic.AtomicReferenceArray<String> RAW_RING =
            new java.util.concurrent.atomic.AtomicReferenceArray<>(RAW_RING_CAPACITY);
    private static final java.util.concurrent.atomic.AtomicLong RAW_RING_SEQ =
            new java.util.concurrent.atomic.AtomicLong(0L);
    // 【v1.8.36 恢复常开】v1.8.33 曾以「省 CPU」为由改成默认关闭、抓包时才临时打开，
    //   同一次改动还漏掉了读线程里的 appendRawRing 调用，缓冲从此恒空 —— 抓包只能退回
    //   logcat 快照，而 logd 早被常驻读线程抽干，只剩开机那几秒。省下的代价实测也不成立：
    //   车机洪峰 787~863 行/秒 × 约 40ns/行 ≈ 每秒 34 微秒，占单核万分之零点三。
    //   现在恢复常开，让环形缓冲始终是最近 2~3 分钟的连续历史，油量/挡位/方控才抓得到。
    private static volatile boolean rawRingEnabled = true;

    /** 读线程每读到一行就抄进环形缓冲（无锁，代价约 40ns/行）。 */
    static void appendRawRing(String line) {
        if (line == null || !rawRingEnabled) return;
        long seq = RAW_RING_SEQ.getAndIncrement();
        RAW_RING.set((int) (seq % RAW_RING_CAPACITY), line);
    }

    /**
     * 把环形缓冲流式写进文件（绝不拼成一个巨型 String，避免内存翻倍 OOM）。
     * @return 实际写入行数
     */
    public static int dumpRawRingToFile(java.io.File dest) {
        long head = RAW_RING_SEQ.get();
        int n = (int) Math.min(head, RAW_RING_CAPACITY);
        long start = head - n;
        int wrote = 0;
        java.io.BufferedWriter w = null;
        try {
            w = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                    new java.io.FileOutputStream(dest), "UTF-8"), 1 << 16);
            StringBuilder chunk = new StringBuilder(1 << 16);
            for (long i = start; i < head; i++) {
                String v = RAW_RING.get((int) (i % RAW_RING_CAPACITY));
                if (v == null) continue;
                chunk.append(v).append('\n');
                wrote++;
                if (chunk.length() >= (1 << 16)) {
                    w.write(chunk.toString());
                    chunk.setLength(0);
                }
            }
            if (chunk.length() > 0) w.write(chunk.toString());
        } catch (Throwable ignored) {
        } finally {
            if (w != null) { try { w.close(); } catch (Throwable ignored) {} }
        }
        return wrote;
    }

    /** 环形缓冲已攒了多少行（供抓包时判断够不够用）。 */
    public static int rawRingSize() {
        return (int) Math.min(RAW_RING_SEQ.get(), RAW_RING_CAPACITY);
    }

    /**
     * 抓日志前的兜底准备（v1.8.36 起缓冲常开，这里通常什么都不用做）。
     *
     * 为什么历史上一度要「补建」：v1.8.33 为了省 CPU 把缓冲改成默认关闭、
     * 抓包时才临时打开，于是打开之前发生的事只能靠 `logcat -d` 补一段进来。
     * 但那次改动同时漏掉了读线程里的抄录调用，缓冲永远是空的，
     * 结果「先补历史再打开」只剩补历史那几秒 —— 正是抓包只能拿到开机片段的成因。
     *
     * 现在缓冲常开、读线程逐行抄录，环形缓冲本身就是最近 2~3 分钟的连续历史，
     * 不再需要也不应该再从 logcat 追补（追补会把旧行追加到新行之后，顺序会乱）。
     * 保留本方法只为兼容既有调用点，无副作用。
     */
    public static void enableRawRingAndBackfill() {
        rawRingEnabled = true;
    }



    /** 供诊断包摘要读取：Logcat 通道健康快照 */
    public static String getLogcatHealthSnapshot() {
        return "建立=" + sLogcatBuildCount + " 断开=" + sLogcatFailCount
                + " 方控兜底=" + sLogcatFallbackCount + " 订阅=" + sLogcatBuf
                + " 末次断因=" + sLogcatLastExit;
    }

    /**
     * 【HAL 三通道体检 v1.8.33.20】写给 summary.json 的一行。
     *
     * 历史坑（443825）：诊断包里只知道「HAL 没生效」，但说不清是哪条通道、
     * 为什么失败、失败在反射的哪一步 —— 只能靠人翻 all.log 里几千行去猜。
     * 现在三条 HAL 通道（CarService 连接 / 方控按键 / 车门兜底）的状态、
     * 失败原因代号、收到回调次数，全部压进这一行，发包即可判读。
     */
    public String getHalHealthSnapshot() {
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("CarService=")
              .append(app.onepve.geely2022.hal.AndroidCarClient.getInstance().getConnectStage());
        } catch (Throwable t) {
            sb.append("CarService=读取异常");
        }
        try {
            if (wheelHalPermanentlyUnavailable) {
                sb.append(" | 方控：永久不可用（本车ROM无此API，已停止重试）");
            } else if (wheelHalChannel != null) {
                sb.append(" | 方控：").append(wheelHalChannel.getHealthSummary());
            } else {
                sb.append(" | 方控：未尝试注册");
            }
        } catch (Throwable t) {
            sb.append(" | 方控：读取异常");
        }
        try {
            if (doorHalChannel != null) {
                sb.append(" | 车门：").append(doorHalChannel.getHealthSummary())
                  .append(doorHalFallbackActive ? "（兜底接管中）" : "（主通道正常，未接管）");
            } else {
                sb.append(" | 车门：未尝试注册");
            }
        } catch (Throwable t) {
            sb.append(" | 车门：读取异常");
        }
        return sb.toString();
    }

    /** "HH:mm:ss.SSS" → 当天毫秒数（滞后守卫用，避免解析整行日期） */
    private static long hhmmssToMsOfDay(String hms) {
        try {
            // hms 形如 08:10:41.019
            int h = Integer.parseInt(hms.substring(0, 2));
            int m = Integer.parseInt(hms.substring(3, 5));
            int s = Integer.parseInt(hms.substring(6, 8));
            int ms = hms.length() >= 12 ? Integer.parseInt(hms.substring(9, 12)) : 0;
            return ((long) h * 3600L + m * 60L + s) * 1000L + ms;
        } catch (Throwable t) {
            return -1L;
        }
    }

    /**
     * 【滞后守卫】算这一行报文「自带时间」比当前应该是什么时间落后多少毫秒。
     * expectedNowMsOfDay 由调用方给出 = 开流时刻的当天毫秒 + 已流逝时间，
     * 绝不能拿开流时刻直接比 —— 那样跑十几秒后，实时行反而会被判成落后十几秒而误杀。
     *
     * 返回 -1 表示这一行没有可用时间戳 / 跨天 / 解析失败 —— 一律当实时行放行，
     * 绝不能因为判断不出来就把实时报文丢掉。
     *
     * 只比「同一天（MM-dd 相同）」的行：车机 RTC 在开机头几秒还停在 2010-01-01，
     * 之后才跳到真实时间，跨天比较会把正常实时行误判成陈年旧账。
     */
    private static long lineStampLagMs(String line, String streamDay, long expectedNowMsOfDay) {
        if (line == null || line.length() < 18 || expectedNowMsOfDay < 0L) return -1L;
        if (line.charAt(2) != '-' || line.charAt(5) != ' ') return -1L;
        if (!line.startsWith(streamDay)) return -1L;
        long lineMs = hhmmssToMsOfDay(line.substring(6, 18));
        if (lineMs < 0L) return -1L;
        return expectedNowMsOfDay - lineMs;
    }

    private VehicleVoicePlayer voicePlayer;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private SteeringWheelKeyManager wheelKeyManager;
    private BroadcastReceiver powerReceiver;
    private BroadcastReceiver ecarxKeyReceiver;

    // ═══ 方控独立兜底通道 (v1.8.32-beta.3) ═══
    // 历史故障：方控切歌时好时坏，根因是唯一的按键来源 logcat 通道被反复切断。
    // 现在把 HW_KEY_INPUT 车规属性通道（米小江同款，免 logcat 子进程）从「只在学习界面临时开」
    // 升级为「随 logcat 健康度自动接管的兜底通道」：
    //   - logcat 健康时：完全不注册，零重复触发风险，基准链路一字不改；
    //   - logcat 连续失败时：自动注册 CarProperty 回调接管方控，按键立即恢复；
    //   - logcat 恢复稳定后：自动注销，回到唯一来源，杜绝双通道并发误触发。
    private app.onepve.geely2022.hal.HwKeyInputChannel wheelHalChannel;
    private volatile boolean wheelHalFallbackActive = false;
    /**
     * 【永久不可用标记 v1.8.33.20】当前车机 ROM 根本不提供 android.car 方控回调类，
     * 这种失败是确定性的死路（重试一万次结果一样），标上之后不再反复注册，
     * 免得每次断流都白烧一次反射 + 一条误导性的「属性不可用」日志。
     */
    private volatile boolean wheelHalPermanentlyUnavailable = false;

    // ═══ 车门/尾门独立兜底通道 (v1.8.33) ═══
    // 历史故障（日志 395816 实证）：车门/尾门只有 logcat 里 91 02 01 串口报文一条来源，
    // 3 秒一帧；一旦读不到车况（子进程被掐 / 缓冲区被洪水冲穿），车门状态就冻结在旧值，
    // 诊断包里 doorLines 直接是 0。现在改为条件兜底：
    //   - 主通道正常收帧：绝不注册，单一来源，零抖动；
    //   - 连续 15 秒（5 帧）收不到车门报文：注册 DOOR_POS/TRUNK_POS 属性回调接管；
    //   - 主通道恢复收帧：立刻注销，回到唯一来源。
    private app.onepve.geely2022.hal.DoorHalChannel doorHalChannel;
    private volatile boolean doorHalFallbackActive = false;
    private static final long DOOR_FRAME_SILENCE_LIMIT_MS = 15000L;

    // 四大独立解耦状态管理器
    private DoorStateManager doorStateManager;
    private TrunkStateManager trunkStateManager;
    private GearStateMachine gearStateMachine;
    private DriveModeManager driveModeManager;

    // 燃油管家实时底盘信号状态 (法定真源)
    public static volatile double currentTotalOdoKm = -1.0;
    public static volatile double currentRemainingOilLiters = -1.0;

    // 智能加油：单次点火行程严格仅判定一次，判定完毕立即闭锁，熄火前绝不重复计算
    private volatile boolean tripRefuelEvaluatedInThisTrip = false;
    private volatile int consecutiveValidOilSamples = 0;
    private static final double MIN_REFUEL_DELTA_LITERS = 8.0; // 最小跃变有效阈值 (>=8.0L)
    private static final double MAX_REASONABLE_FUEL_CAPACITY = 75.0; // 宽限油箱物理冗余安全上限 (容纳油箱颈与各车型公差)
    private volatile double parkedBaselineOil = -1.0; // P挡驻车期间初始油量基准 (支持不关车机/快速休眠加油感知)
    private volatile long lastRefuelAutoRecordTime = 0L; // 上次自动记账时间戳 (5分钟防重复)
    private double lastDetectedRefuelOil = 0.0;
    // 智能加油微记账与D挡离场终审状态机
    private volatile long provisionalRefuelRecordId = 0L; // 初次微记账的台账 ID
    private volatile double provisionalRecordedFuelAfter = 0.0; // 初次微记账时锁定的加后油位
    private volatile long refuelHighStableStartTimeMs = 0L; // 油位维持高位稳定时的初始时间戳

    // 服务启动时间戳（用于时间戳软栅栏，毫秒级丢弃开机前的陈旧日志）
    private long serviceBootTimestampMs = 0;
    // 服务启动时刻（SystemClock.elapsedRealtime 基准，用于车门帧静默判定不被系统改时间干扰）
    private long serviceStartElapsedMs = 0L;

    // 转向灯联动 360 状态
    private boolean enableTurnSignal360 = false;
    private boolean isTurnSignal360Active = false;
    public static volatile boolean isAvmCameraShowing = false; // 真实原厂 360 画面前台状态 (来自 ecarx_avm_SocketCommand)

    /** 桥接辅助: MainActivity 同步读取发动机运行判定 */
    public static boolean isEngineRunningForBridge() {
        VehicleAutomationService svc = instance;
        return svc != null && svc.isEngineRunning();
    }

    /** 桥接辅助: 停稳 P 挡 + 新鲜零车速判定 (手动实测门槛) */
    public static boolean isParkedStillForBridge() {
        VehicleAutomationService svc = instance;
        if (svc == null) return false;
        return svc.gearStateMachine != null && svc.gearStateMachine.getGear() == 5
                && VehicleAutomationService.currentSpeedKmH == 0;
    }

    public static VehicleAutomationService getInstance() {
        return instance;
    }

    /**
     * 静态入口：供 SystemUtils 写 summary.json 时直接取 HAL 三通道体检行，
     * 不用先拿 Service 实例（服务没起来时也不该崩，返回「未运行」即可）。
     */
    public static String getHalHealthSnapshotStatic() {
        VehicleAutomationService s = instance;
        if (s == null) {
            return "助手服务未运行（HAL 通道未初始化）";
        }
        return s.getHalHealthSnapshot();
    }

    public DoorStateManager getDoorStateManager() {
        return this.doorStateManager;
    }

    public TrunkStateManager getTrunkStateManager() {
        return this.trunkStateManager;
    }

    private static volatile VehicleAutomationService instance;

    /**
     * 推开主驾门安全守护:
     * - P0 溜车高危告警: 仅当未挂 P 挡推开主驾门且处于点火运转中时告警。
     */
    private void checkParkGearOnDriverDoorOpen() {
        if (gearStateMachine == null) {
            return;
        }
        int gear = gearStateMachine.getGear();
        if (gear != 5) {
            if (isEngineRunning()) {
                AppLogger.w("车身联动", "【安全提示】挡位[" + gear + "]未挂驻车挡开门，提醒请挂入驻车挡");
                if (voicePlayer != null) {
                    voicePlayer.play("gear_park_alarm.mp3", "请挂入驻车挡", VehicleVoicePlayer.PRIORITY_P0_ALARM);
                }
            } else {
                // 引擎已熄火但未挂入 P 挡推开主驾门 (吉利车机即将断电)：记录熄火油位快照供下次比对
                if (currentRemainingOilLiters > 0) {
                    FuelManager.saveLastFuelState(this, currentRemainingOilLiters, currentTotalOdoKm);
                }
            }
        } else {
            // 挂在物理 P 挡且推开主驾车门：车主泊车下车离车，结束本次行程
            resetTripSpeedAutoplay("挂入P挡驻车且主驾门开启(车主离车)");
        }
    }

    public static void syncState(Context context) {
        if (context == null) return;
        try {
            // 冷启动关键：开机未解锁时普通偏好读到的是空/旧值，会让「是否该运行」判错。
            // 统一走可处理 Direct Boot 的读取入口（持有 context 的静态方法，不能用 this）。
            SharedPreferences prefs = app.onepve.geely2022.utils.PrefUtils.getAppPreferences(context);
            if (prefs == null) {
                Log.w(TAG, "syncState: 偏好读取失败（可能处于锁定引导阶段），本次跳过");
                return;
            }
            boolean voiceMaster = prefs.getBoolean("voice_master_switch", true);
            boolean wheelMaster = prefs.getBoolean("wheel_master_switch", true);
            voiceMasterSwitch = voiceMaster;
            wheelMasterSwitch = wheelMaster;

            boolean doorFl = PrefUtils.getBoolean(prefs, "voice_enable_door_fl", true);
            boolean doorFlClose = PrefUtils.getBoolean(prefs, "voice_enable_door_fl_close", true);
            boolean doorFr = PrefUtils.getBoolean(prefs, "voice_enable_door_fr", true);
            boolean doorFrClose = PrefUtils.getBoolean(prefs, "voice_enable_door_fr_close", true);
            boolean doorRl = PrefUtils.getBoolean(prefs, "voice_enable_door_rl", true);
            boolean doorRlClose = PrefUtils.getBoolean(prefs, "voice_enable_door_rl_close", true);
            boolean doorRr = PrefUtils.getBoolean(prefs, "voice_enable_door_rr", true);
            boolean doorRrClose = PrefUtils.getBoolean(prefs, "voice_enable_door_rr_close", true);
            boolean doorRear = PrefUtils.getBoolean(prefs, "voice_enable_door_rear", true);
            boolean trunkOpen = PrefUtils.getBoolean(prefs, "voice_enable_trunk_open", true);
            boolean trunkClose = PrefUtils.getBoolean(prefs, "voice_enable_trunk_close", true);
            boolean gearD = prefs.getBoolean("voice_enable_gear_d", true);
            boolean gearR = prefs.getBoolean("voice_enable_gear_r", true);
            boolean gearP = prefs.getBoolean("voice_enable_gear_p", true);
            boolean gearN = prefs.getBoolean("voice_enable_gear_n", true);
            boolean modeSmart = prefs.getBoolean("voice_enable_mode_smart", true);
            boolean modeComfort = prefs.getBoolean("voice_enable_mode_comfort", true);
            boolean modeEco = prefs.getBoolean("voice_enable_mode_eco", true);
            boolean modeSport = prefs.getBoolean("voice_enable_mode_sport", true);
            // 统一走 getWheelMode()：确保老车主 wheel_only 配置在同一条路径上完成迁移
            String wheelMode = new SteeringWheelKeyManager(context).getWheelMode();
            boolean wheelEnabled = wheelMaster && SteeringWheelKeyManager.MODE_TAKEOVER.equals(wheelMode);
            try {
                EasMediaBridge.getInstance(context).syncConfig(wheelMode);
            } catch (Throwable ignored) {}

            boolean voiceCompEnabled = prefs.getBoolean("voice_gain_compensation_enabled", true);
            int voiceCompOffset = prefs.getInt("voice_gain_compensation_offset", 3);
            try {
                EasMediaBridge.getInstance(context).syncVoiceCompensationConfig(voiceCompEnabled, voiceCompOffset);
            } catch (Throwable ignored) {}

            boolean turn360 = PrefUtils.getBoolean(prefs, "vehicle_turn_signal_360_enabled", false);
            if (instance != null) {
                instance.enableTurnSignal360 = turn360;
            }

            // 组闸门必须参与「是否还有语音可播」判定，否则车主关掉整组后，
            // 组内子项仍为开，anyVoiceEnabled 依旧为 true，服务会一直空跑不退出。
            boolean gGateGear = prefs.getBoolean("voice_gate_gear", true);
            boolean gGateMode = prefs.getBoolean("voice_gate_mode", true);
            boolean gGateTrunk = prefs.getBoolean("voice_gate_trunk", true);
            boolean gGateDoorUni = prefs.getBoolean("voice_gate_door_universal", true);
            boolean anyVoiceEnabled = voiceMaster && (
                                (gGateDoorUni && (doorFl || doorFlClose || doorFr || doorFrClose ||
                                doorRl || doorRlClose || doorRr || doorRrClose || doorRear)) ||
                                (gGateTrunk && (trunkOpen || trunkClose)) ||
                                (gGateGear && (gearD || gearR || gearP || gearN)) ||
                                (gGateMode && (modeSmart || modeComfort || modeEco || modeSport)));

            boolean speedAutoplay = prefs.getBoolean("vehicle_speed_autoplay_enabled", true);
            boolean speedCustom = prefs.getBoolean("vehicle_speed_custom_action_enabled", false);
            boolean shouldRun = anyVoiceEnabled || wheelEnabled || turn360 || speedAutoplay || speedCustom
                    || prefs.getBoolean(IdleScreensaverManager.KEY_ENABLED, false);

            Intent intent = new Intent(context, VehicleAutomationService.class);
            if (shouldRun) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent);
                } else {
                    context.startService(intent);
                }
            } else {
                if (isRunning) {
                    context.stopService(intent);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to sync VehicleAutomationService state: " + e.getMessage());
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // 【2026-12-07】逐条启动取证打点已整体删除：实测占守护日志 67% 纯噪音且无决策价值。
    // 启动结论统一由 AppLogger.summary()/bootConclusion() 写进摘要区（固定预留 20 行）。

    /**
     * 读取系统开机轮次（每整机重启一次 +1）。
     * 用途：区分「整车冷启动」与「同一趟开机里服务进程被杀后重建」。
     * 读不到返回 0，调用方按「无法判定」保守处理（保留车主意图）。
     */
    private long readSystemBootCount() {
        try {
            return android.provider.Settings.Global.getInt(getContentResolver(),
                    android.provider.Settings.Global.BOOT_COUNT);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    /**
     * 语音资产空闲检测调度器。
     *
     * 为什么不在 onCreate 里直接同步：
     *   上车最初这几十秒，迎宾播报、首次换挡播报都要求「开口即响」。
     *   此刻去读 assets、写私有目录（25 个文件 404KB），纯属跟第一声抢 CPU 与磁盘。
     *
     * 触发条件（三者同时满足才动手）：
     *   1. 距服务启动已过 IDLE_VOICE_MIN_UPTIME_MS（120 秒），覆盖迎宾+首次换挡+起步；
     *   2. 当前没有语音正在播（不打断任何播报）；
     *   3. 车已正常使用：车速>0，或电源模式为 ON/ACC，或挡位不在 P（说明车已经动起来了）。
     *
     * 只查一次就收工：同步完把标志置位，本进程内不再重复调度。
     * 若本次不满足空闲条件，5 秒后再看，最多等 IDLE_VOICE_MAX_WAIT_MS（10 分钟）后强制放行，
     * 确保升级后的语音资产最终一定会被核对上，不会因为一直堵车/一直怠速而永远不检测。
     */
    private static final long IDLE_VOICE_MIN_UPTIME_MS = 120_000L;   // 开机后至少等 2 分钟
    private static final long IDLE_VOICE_POLL_MS = 5_000L;           // 每 5 秒看一次
    private static final long IDLE_VOICE_MAX_WAIT_MS = 600_000L;     // 最多等 10 分钟，超时强制核对
    private volatile boolean idleVoiceSynced = false;

    private void startIdleVoiceSync() {
        final long t0 = android.os.SystemClock.elapsedRealtime();
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (idleVoiceSynced) return;
                long elapsed = android.os.SystemClock.elapsedRealtime() - t0;

                boolean uptimeOk = elapsed >= IDLE_VOICE_MIN_UPTIME_MS;
                boolean forced = elapsed >= IDLE_VOICE_MAX_WAIT_MS;
                boolean playerIdle = voicePlayer == null || !voicePlayer.isBusyOrQueued();
                boolean carInUse = currentSpeedKmH > 0
                        || lastPowerMode >= 1
                        || (lastGearPos != 5 && lastGearPos > 0);

                if ((uptimeOk && playerIdle && carInUse) || forced) {
                    idleVoiceSynced = true;
                    AppLogger.i("电源与系统", "语音资产空闲核对 | 已等 " + (elapsed / 1000)
                            + "s | 车速=" + currentSpeedKmH + " | 电源=" + lastPowerMode
                            + " | 挡位=" + lastGearPos + (forced ? " | 超时强制" : ""));
                    if (voicePlayer != null) voicePlayer.onIdleSyncVoice();
                    return;
                }
                mainHandler.postDelayed(this, IDLE_VOICE_POLL_MS);
            }
        }, IDLE_VOICE_POLL_MS);
    }

    /**
     * 首次安装/语音目录为空的自救：这种时候不能等空闲，因为一声都放不出来。
     * 只查目录条目数（不读文件内容、不算哈希），命中就立刻后台补齐。
     */
    private void checkVoiceAssetsMissing() {
        try {
            java.io.File dir = VehicleVoicePlayer.getSafeVoiceDir(this);
            if (dir == null) return;
            String[] names = dir.list();
            int mp3 = 0;
            if (names != null) {
                for (String n : names) {
                    if (n != null && n.endsWith(".mp3")) mp3++;
                }
            }
            if (mp3 >= 15) return;  // 资产齐全，走空闲流程即可
            AppLogger.i("电源与系统", "语音资产缺失(现有 " + mp3 + " 个)，立即后台补齐");
            if (voicePlayer != null) voicePlayer.onIdleSyncVoice();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public SharedPreferences getSharedPreferences(String name, int mode) {
        try {
            return super.getSharedPreferences(name, mode);
        } catch (Throwable t) {
            // 冷启动阶段（用户未解锁）读写普通存储会抛异常。
            // 本服务有二十多处直接读偏好，逐处改易漏，改在这里统一兜底：
            // 读不到就用设备加密存储那份，服务照常起来，不再「启动即崩」。
            try {
                return createDeviceProtectedStorageContext().getSharedPreferences(name, mode);
            } catch (Throwable ignored) {
                return new android.content.SharedPreferences() {
                    public java.util.Map<String, ?> getAll() { return new java.util.HashMap<>(); }
                    public String getString(String k, String d) { return d; }
                    public java.util.Set<String> getStringSet(String k, java.util.Set<String> d) { return d; }
                    public int getInt(String k, int d) { return d; }
                    public long getLong(String k, long d) { return d; }
                    public float getFloat(String k, float d) { return d; }
                    public boolean getBoolean(String k, boolean d) { return d; }
                    public boolean contains(String k) { return false; }
                    public Editor edit() {
                        return new Editor() {
                            public Editor putString(String k, String v) { return this; }
                            public Editor putStringSet(String k, java.util.Set<String> v) { return this; }
                            public Editor putInt(String k, int v) { return this; }
                            public Editor putLong(String k, long v) { return this; }
                            public Editor putFloat(String k, float v) { return this; }
                            public Editor putBoolean(String k, boolean v) { return this; }
                            public Editor remove(String k) { return this; }
                            public Editor clear() { return this; }
                            public boolean commit() { return false; }
                            public void apply() {}
                        };
                    }
                    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
                    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
                };
            }
        }
    }

    public void onCreate() {
        super.onCreate();
        // 冷启动前提：界面尚未拉起时 appContext 还是空的，
        // 日志开关判定会退回默认值、启动记录也进不了环形缓冲，
        // 车主看到的就是「开机没自启」，实际自启了却没有痕迹可查。
        // 服务是用车功能的主通道，必须自己把日志上下文立起来，不能等界面来点。
        app.onepve.geely2022.utils.AppLogger.init(this);
        // 启动来源取证：车主反馈「开机没自启」时，必须能一眼分清
        // 「本次是开机广播拉起的」还是「手工点开界面的」——
        // 否则日志里看到服务起来了，却说不清是谁拉起来的，永远扯不清。
        try {
            boolean unlocked = true;
            try {
                android.os.UserManager um = (android.os.UserManager) getSystemService(Context.USER_SERVICE);
                unlocked = um == null || um.isUserUnlocked();
            } catch (Throwable ignored) {}
            app.onepve.geely2022.utils.AppLogger.i("电源与系统",
                    "启动来源取证 | 开机已过 " + (android.os.SystemClock.elapsedRealtime() / 1000) + " 秒"
                            + " | 用户存储=" + (unlocked ? "已解锁" : "锁定中")
                            + " | 本行由服务自身写入，说明进程确实被拉起了");
        } catch (Throwable ignored) {}
        serviceBootTimestampMs = System.currentTimeMillis();
        serviceStartElapsedMs = android.os.SystemClock.elapsedRealtime();
        isRunning = true;
        instance = this;
        voicePlayer = VehicleVoicePlayer.getInstance(this);
        wheelKeyManager = new SteeringWheelKeyManager(this);

        // v1.8.33.24: 开机常驻拉起无线快传服务 (8888 端口) —— 与界面解耦，
        // 助手退后台/无界面时手机也能直连快传，根除「打开助手界面才能连上」的旧疾
        try {
            app.onepve.geely2022.server.WebServer.startShared(this, null);
        } catch (Throwable ignored) {}

        // 预热 QQ 音乐车机版官方 AIDL 服务连接 (移植自老版本 QQ音乐助手 极速响应机制)
        try {
            QQMusicCarController.getInstance(this).ensureConnected();
        } catch (Throwable ignored) {}


        // 【M6 修正】只有整车真正冷启动（开机广播拉起）才清「用户手动暂停音乐」标记。
        // 原来每次 onCreate 无条件清零：START_STICKY 在进程被杀后重建服务时，会把车主
        // 「我手动按了暂停」的意图抹掉，下一次车速达标就自动放歌，等于替车主按了播放。
        // 现在改为按开机轮次判定：同一个开机周期内无论服务重建多少次，标记都原样保留。
        SharedPreferences toolboxPrefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
        long currentBootCount = readSystemBootCount();
        long lastSeenBootCount = toolboxPrefs.getLong("last_seen_boot_count", -1L);
        boolean isColdBoot = (currentBootCount > 0 && currentBootCount != lastSeenBootCount);
        if (isColdBoot) {
            // 整车重新上电 = 全新一趟出行，清掉上一趟遗留的暂停标记与行程锁。
            toolboxPrefs.edit()
                    .putBoolean("user_manually_paused_media", false)
                    .putLong("last_seen_boot_count", currentBootCount)
                    .apply();
            speedAutoplayTriggeredInTrip = false;
            speedCustomActionTriggeredInTrip = false;
            AppLogger.i("车身联动", "整车冷启动（开机轮次 " + lastSeenBootCount + " -> " + currentBootCount
                    + "）：已复位手动暂停标记与单次行程锁");
        } else {
            // 同一趟开机周期内的进程重建：保留车主意图，绝不替车主按播放。
            if (currentBootCount > 0 && lastSeenBootCount != currentBootCount) {
                toolboxPrefs.edit().putLong("last_seen_boot_count", currentBootCount).apply();
            }
            AppLogger.i("车身联动", "服务进程重建（开机轮次未变 " + currentBootCount
                    + "）：保留车主手动暂停标记，不替车主按播放");
        }

        // 初始化四大独立状态机
        doorStateManager = new DoorStateManager(this, voicePlayer);
        doorStateManager.setListener((fl, fr, rl, rr) -> {
            if (fl == 1 && currentDoorFL == 0) {
                checkParkGearOnDriverDoorOpen();
            }
            currentDoorFL = fl;
            currentDoorFR = fr;
            currentDoorRL = rl;
            currentDoorRR = rr;
        });

        trunkStateManager = new TrunkStateManager(this, voicePlayer);
        // 引擎盖状态机复用同一个播放器实例（v1.8.32.13）
        app.onepve.geely2022.utils.HoodStateManager.init(this, voicePlayer);
        trunkStateManager.setListener(trunk -> {
            currentTrunk = trunk;
        });

        gearStateMachine = new GearStateMachine(this, voicePlayer);
        gearStateMachine.setListener(gear -> {
            lastGearPos = gear;
        });

        driveModeManager = new DriveModeManager(this, voicePlayer);
        driveModeManager.setListener(mode -> {
            lastDriveMode = mode;
        });


        // 预载上次持久化的仪表总里程基准与剩余油量 (保障开机首秒即有真实里程与油量，无需苦等第一包慢广播)
        try {
            JSONObject lastFuel = FuelManager.getLastFuelState(this);
            double savedOdo = lastFuel.optDouble("odo", -1.0);
            if (savedOdo > 0 && currentTotalOdoKm <= 0) {
                currentTotalOdoKm = savedOdo;
            }
            double savedOil = lastFuel.optDouble("oil", -1.0);
            if (savedOil >= 0 && currentFuelPercent < 0) {
                currentFuelLiters = (float) savedOil;
                currentFuelPercent = Math.min(100, (int) Math.round((savedOil / 45.0) * 100.0));
            }
        } catch (Throwable ignored) {}

        createNotificationChannel();
        Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ?
                new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
        Notification notification = builder
                .setContentTitle("吉利控制台 · 智能座舱联动中")
                .setContentText("原生监听物理信号与方控分发，保障全车安全与便捷")
                .setSmallIcon(R.mipmap.ic_launcher)
                .build();
        startForeground(NOTIF_ID, notification);

        reloadPreferences();

        // 原厂 MediaKeyReceiver 已确认无法由第三方应用停用（v1.8.32 起彻底移除该段 ADB 逻辑），
        // 方控接管只依赖 logcat / ECARX 广播旁听，开机不再需要任何 ADB 预热等待。
        try {
            IdleScreensaverManager.start(this);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to start IdleScreensaverManager: " + e.getMessage());
        }


        registerPowerStateReceiver();
        IVehiclePlatform currentPlatform = VehiclePlatformFactory.getPlatform(this);
        cachedPlatform = currentPlatform;
        cachedPlatformCode = currentPlatform != null ? currentPlatform.getPlatformCode() : "";
        boolean useVhal = cachedPlatform != null && cachedPlatform.usesVhalSensorDriver();
        // 【保留】有诊断价值：换车型/信号通道异常时一眼看出走的是 VHAL 还是 logcat
        AppLogger.summary("电源与系统", "信号通道选型 | 平台=" + cachedPlatformCode + " | 用VHAL驱动=" + useVhal);
        if (useVhal) {
            AppLogger.i("车身联动", "检测到 " + cachedPlatform.getPlatformName() + "，通过 HAL 启动 VHAL 感知驱动 (免 logcat)");
            cachedPlatform.getSensorAdapter(this).startListening(this, null);
        } else {
            startLogcatReader();
        }

        registerEcarxKeyReceiver();

        // 【方控 HAL 常开铁律 v1.8.32.10】服务一启动就让 HAL 通道就位，不再等 logcat 失败才接管。
        // 三个诊断包实证：吉利 logd 把方控按键报文分流进 crash 缓冲区，旧订阅（main,system,events）
        // 根本读不到，而 logcat 又「建了又断、每次都算建立成功」，永远到不了兜底触发条件，
        // 导致按键监听大段时间是关着的（775645：按 84 次只响 6 次，且那 6 次都是本通道接的）。
        // 现在常开，与日志管道互为冗余；多源重复由 SteeringWheelKeyManager 的 260ms 防抖统一合并。
        // CarService 未就绪时自动复位标志，由后续连接回调与看门狗继续重试，绝不永久卡死。
        activateWheelHalFallback();
        EasMediaBridge.getInstance(this); // 确保蓝牙 A2DP 连接/推流监听与原车音频通道常驻就绪

        // 开机点火防洪峰：重开销的包缓存预热延后 20 秒异步错峰执行，彻底避开车机开机与用户上车初期的 CPU/IO 争抢
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            SystemUtils.warmDisabledPackagesCache();
                            Log.i(TAG, "Package cache warmed up asynchronously after boot peak (20s delay)");
                        } catch (Throwable ignored) {}
                    }
                }, "Geely_WarmupThread").start();
            }
        }, 20000);

        // 开机与自动化启动兜底：若用户开启了悬浮小胶囊，确保悬浮服务伴随启动
        try {
            SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            if (prefs.getBoolean("floating_enabled", false)) {
                FloatingWindowService.ensureServiceStarted(this);
            }
        } catch (Throwable ignored) {}

        // 开机车载网络与外设连接策略守护 (后台就绪自检探针，零阻塞主线程)
        try {
            NetworkPolicyManager.runBootPolicyWorkerAsync(this);
        } catch (Throwable ignored) {}


        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.CHINA);
        long now = System.currentTimeMillis();
        long bootUpElapsed = android.os.SystemClock.elapsedRealtime();
        long vehicleWakeupTime = now - Math.min(bootUpElapsed, 3000L);
        String welcomeTimeStr = sdf.format(new java.util.Date(vehicleWakeupTime));
        String startupTimeStr = sdf.format(new java.util.Date(now));

        AppLogger.i("电源与系统", "车辆迎宾时间: " + welcomeTimeStr);
        AppLogger.i("电源与系统", "钥匙开门/靠近唤醒生效，物理基准已建立 (登车态)");

        AppLogger.i("电源与系统", "软件启动时间: " + startupTimeStr);
        AppLogger.i("电源与系统", "缤越COOL守护就绪 (PID: " + android.os.Process.myPid() + " | VHAL/Logcat双通道)");
        String verName = app.onepve.geely2022.BuildConfig.VERSION_NAME;
        try {
            verName = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        AppLogger.i("电源与系统", "软件版本: " + verName);
        AppLogger.i("电源与系统", "车型平台: " + currentPlatform.getPlatformName() + " (" + currentPlatform.getPlatformCode() + ")");

        // ── 语音资产空闲检测（不再开机第一刻就抢资源）──────────────────────────
        // 用户定的规矩：升级检测不是急事。刚开始上车那几十秒是要秒出声的时候，
        // 等车真正开起来、音乐也放上了、确认空闲，再去核对语音文件。
        // 版本戳没变时 syncBuiltinAssets 直接返回，不遍历不读文件，开销为 0。
        // 语音资产：先做一次「是不是压根没有」的轻量自救（首次安装场景），
        // 再交给空闲调度器走正常的版本核对。
        checkVoiceAssetsMissing();
        startIdleVoiceSync();

        // 主线程阻塞取证：服务与界面同进程同主线程。启动后 40 秒内每 500ms 摸一次心跳，
        // 若某次晚于预期 800ms 以上，说明主线程被整段占死（例如界面 onCreate 卡住），
        // 这个差值能直接区分「我们自己代码慢」与「主线程被别人占住」。
        final long hbEndAt = android.os.SystemClock.elapsedRealtime() + 40000L;
        mainHandler.postDelayed(new Runnable() {
            private long lastBeat = 0L;
            @Override
            public void run() {
                long nowMs = android.os.SystemClock.elapsedRealtime();
                if (lastBeat > 0L) {
                    long gap = nowMs - lastBeat;
                    if (gap > 800L) {
                    }
                }
                lastBeat = nowMs;
                if (nowMs < hbEndAt) mainHandler.postDelayed(this, 500L);
            }
        }, 500L);

        Log.i(TAG, "VehicleAutomationService started successfully");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        reloadPreferences();
        // 配置更新或热启动：刷新方控热路径缓存即可，不再触碰原厂 MediaKeyReceiver
        if (wheelKeyManager != null) {
            wheelKeyManager.refreshRuntimeCache();
        }
        // 每次服务被拉起/配置变更后，按最新配置重新装载闲置屏保计时器
        try {
            IdleScreensaverManager.restart(this);
        } catch (Throwable e) {
            Log.w(TAG, "Failed to restart IdleScreensaverManager: " + e.getMessage());
        }
        return START_STICKY;
    }

    private void reloadPreferences() {
        SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);

        // 启动兜底：读上次缓存电压，防热更新/崩溃重启后 latestBatteryVoltage=0 导致门控误判熄火
        // 铁律：只在当前 latestBatteryVoltage 还未被 logcat 更新时才用缓存值（避免覆盖已读到的实时值）
        if (latestBatteryVoltage < 9.0f) {
            float cachedVolt = prefs.getFloat("vehicle_real_battery_volt", 0f);
            if (cachedVolt >= 13.0f) {
                latestBatteryVoltage = cachedVolt;
                if (lastPowerMode < 0) lastPowerMode = 1; // 上次是运行状态，保守视为仍在运行
                AppLogger.i("电源与系统", "启动兜底：读缓存电压=" + cachedVolt + "V，lastPowerMode→1");
            }
        }

        voiceMasterSwitch = prefs.getBoolean("voice_master_switch", true);
        wheelMasterSwitch = prefs.getBoolean("wheel_master_switch", true);

        // 组闸门：组开关只做拦截，绝不回写子项 —— 车主关掉整组后，
        // 每个子项各自的设置值必须原封不动保留，重新打开即恢复原样。
        boolean gateGear = prefs.getBoolean("voice_gate_gear", true);
        boolean gateMode = prefs.getBoolean("voice_gate_mode", true);
        boolean gateTrunk = prefs.getBoolean("voice_gate_trunk", true);
        boolean gateHood = prefs.getBoolean("voice_gate_hood", true);
        boolean gateDoorUni = prefs.getBoolean("voice_gate_door_universal", true);

        enableDoorFl = PrefUtils.getBoolean(prefs, "voice_enable_door_fl", true);
        enableDoorFlClose = PrefUtils.getBoolean(prefs, "voice_enable_door_fl_close", true);
        enableDoorFr = PrefUtils.getBoolean(prefs, "voice_enable_door_fr", true);
        enableDoorFrClose = PrefUtils.getBoolean(prefs, "voice_enable_door_fr_close", true);
        enableDoorRl = PrefUtils.getBoolean(prefs, "voice_enable_door_rl", true);
        enableDoorRlClose = PrefUtils.getBoolean(prefs, "voice_enable_door_rl_close", true);
        enableDoorRr = PrefUtils.getBoolean(prefs, "voice_enable_door_rr", true);
        enableDoorRrClose = PrefUtils.getBoolean(prefs, "voice_enable_door_rr_close", true);
        enableDoorRear = gateDoorUni && PrefUtils.getBoolean(prefs, "voice_enable_door_rear", true);
        enableTrunkOpen = gateTrunk && PrefUtils.getBoolean(prefs, "voice_enable_trunk_open", true);
        enableTrunkClose = gateTrunk && PrefUtils.getBoolean(prefs, "voice_enable_trunk_close", true);
        enableGearD = gateGear && prefs.getBoolean("voice_enable_gear_d", true);
        enableGearR = gateGear && prefs.getBoolean("voice_enable_gear_r", true);
        enableGearP = gateGear && prefs.getBoolean("voice_enable_gear_p", true);
        enableGearN = gateGear && prefs.getBoolean("voice_enable_gear_n", true);
        enableGearS = gateGear && prefs.getBoolean("voice_enable_gear_s", true);
        enableModeSmart = gateMode && prefs.getBoolean("voice_enable_mode_smart", true);
        enableModeComfort = gateMode && prefs.getBoolean("voice_enable_mode_comfort", true);
        enableModeEco = gateMode && prefs.getBoolean("voice_enable_mode_eco", true);
        enableModeSport = gateMode && prefs.getBoolean("voice_enable_mode_sport", true);

        enableTurnSignal360 = PrefUtils.getBoolean(prefs, "vehicle_turn_signal_360_enabled", false);

        // 若服务在行车中启动，立即建立主驾已就坐基准，避免车门语音误判为上车
        if (lastPowerMode > 0 && doorStateManager != null) {
            doorStateManager.markDriverInside();
        }

        // 统一走 getWheelMode()：确保老车主 wheel_only 配置在同一条路径上完成迁移
        String wheelMode = new SteeringWheelKeyManager(this).getWheelMode();
        boolean wheelEnabled = wheelMasterSwitch && SteeringWheelKeyManager.MODE_TAKEOVER.equals(wheelMode);

        boolean sGateGear = prefs.getBoolean("voice_gate_gear", true);
        boolean sGateMode = prefs.getBoolean("voice_gate_mode", true);
        boolean sGateTrunk = prefs.getBoolean("voice_gate_trunk", true);
        boolean sGateDoorUni = prefs.getBoolean("voice_gate_door_universal", true);
        boolean anyVoiceEnabled = voiceMasterSwitch && (
                             (sGateDoorUni && (enableDoorFl || enableDoorFlClose || enableDoorFr || enableDoorFrClose ||
                             enableDoorRl || enableDoorRlClose || enableDoorRr || enableDoorRrClose || enableDoorRear)) ||
                             (sGateTrunk && (enableTrunkOpen || enableTrunkClose)) ||
                             (sGateGear && (enableGearD || enableGearR || enableGearP || enableGearN || enableGearS)) ||
                             (sGateMode && (enableModeSmart || enableModeComfort || enableModeEco || enableModeSport)));
        boolean speedAutoplay = prefs.getBoolean("vehicle_speed_autoplay_enabled", true);
        boolean speedCustom = prefs.getBoolean("vehicle_speed_custom_action_enabled", false);
        boolean mediaTakeover = EasMediaBridge.isMediaTakeover(this);
        boolean anyEnabled = anyVoiceEnabled || wheelEnabled || enableTurnSignal360
                || speedAutoplay || speedCustom || mediaTakeover
                || prefs.getBoolean(IdleScreensaverManager.KEY_ENABLED, false);

        if (!anyEnabled) {
            stopSelf();
        }
    }

    /**
     * 注册亿咖通原厂方控广播监听 (ECARX_KEY_*)，作为 logcat/HAL 双通道的容灾备份。
     * 这些广播由 CarInputService / 多媒体框架在解析 HW_KEY_INPUT 后发出，
     * 对于电话、静音、切歌等键更稳定可靠。
     */
    private void registerEcarxKeyReceiver() {
        if (ecarxKeyReceiver != null) return;
        ecarxKeyReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                String action = intent.getAction();
                if (action == null) return;
                int actionType = intent.getIntExtra("ecarx.extra.ECARX_KEY_ACTION_TYPE", -1);
                if (actionType != 0) return; // 当前只处理短按；长按由 HAL/logcat 手势层处理

                int mappedKey = -1;
                switch (action) {
                    case "ecarx.intent.action.ECARX_KEY_MUTE_EVENT":
                        mappedKey = SteeringWheelKeyManager.KEY_MUTE;
                        break;
                    case "ecarx.intent.action.ECARX_KEY_BLELEFTMOVE_EVENT":
                        mappedKey = SteeringWheelKeyManager.KEY_PREV;
                        break;
                    case "ecarx.intent.action.ECARX_KEY_BLERIGHTMOVE_EVENT":
                        mappedKey = SteeringWheelKeyManager.KEY_NEXT;
                        break;
                    // ⚠️ 以下事件刻意「不映射」：
                    //  ECARX_KEY_RCALL_EVENT（电话键）、ECARX_KEY_RMULTIFUNCTION_EVENT、
                    //  ECARX_KEY_BLEPLAYPAUSE_EVENT（蓝牙遥控播放键）
                    // 它们此前被错误地塞成 KEY_OK，会误触发「编号2 滚轮下按」上配置的动作，
                    // 从而抢占原厂「高德飞屏到仪表盘」功能。现一律放行给原厂总线，工具箱零接触。
                }
                if (mappedKey > 0 && wheelKeyManager != null) {
                    AppLogger.i("方控按键", "ECARX广播触发: " + action + " -> key=" + mappedKey);
                    app.onepve.geely2022.utils.KeySignalRecorder.record(
                            app.onepve.geely2022.utils.KeySignalRecorder.CH_WHEEL,
                            "方控按键 key=" + mappedKey + " [管道]");
                    wheelKeyManager.handleKeyDown(mappedKey);
                    wheelKeyManager.handleKeyUp(mappedKey);
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction("ecarx.intent.action.ECARX_KEY_RCALL_EVENT");
        filter.addAction("ecarx.intent.action.ECARX_KEY_MUTE_EVENT");
        filter.addAction("ecarx.intent.action.ECARX_KEY_RMULTIFUNCTION_EVENT");
        filter.addAction("ecarx.intent.action.ECARX_KEY_BLELEFTMOVE_EVENT");
        filter.addAction("ecarx.intent.action.ECARX_KEY_BLEPLAYPAUSE_EVENT");
        filter.addAction("ecarx.intent.action.ECARX_KEY_BLERIGHTMOVE_EVENT");
        try {
            registerReceiver(ecarxKeyReceiver, filter);
            AppLogger.i("方控按键", "ECARX_KEY_* 广播监听器已注册");
        } catch (Exception e) {
            Log.w(TAG, "Failed to register ECARX key receiver: " + e.getMessage());
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "座舱后台常驻服务",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("用于常驻监听车身物理信号、方控与蓝牙音频路由");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private void registerPowerStateReceiver() {
        if (powerReceiver != null) return;
        powerReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                boolean realPowerOff = Intent.ACTION_SHUTDOWN.equals(action) ||
                        "android.intent.action.QUICKBOOT_POWEROFF".equals(action) ||
                        "com.ecarx.intent.action.ECARX_SHUTDOWN".equals(action);
                boolean screenOff = Intent.ACTION_SCREEN_OFF.equals(action);
                boolean screenOn = Intent.ACTION_SCREEN_ON.equals(action) ||
                        "android.intent.action.QUICKBOOT_POWERON".equals(action);

                if (realPowerOff) {
                    lastPowerMode = 0; // 真正熄火下电：强制锁定为 0
                    // 【双保险第2重】：熄火瞬间再次落盘最新快照
                    snapshotFuelStateOnStop("整车熄火下电广播");
                    // 行程彻底结束：复位单次行程加油判定锁，为下次点火重新就绪
                    tripRefuelEvaluatedInThisTrip = false;
                    consecutiveValidOilSamples = 0;
                    AppLogger.i("行程油耗", "车辆已熄火下电，复位单次点火判定锁，等待下次点火判定。");
                    if (gearStateMachine != null) gearStateMachine.resetState();
                    if (driveModeManager != null) driveModeManager.resetState();
                    if (doorStateManager != null) doorStateManager.resetState();
                    resetTripSpeedAutoplay("整车熄火下电广播");
                } else if (screenOn) {
                    // 亮屏唤醒
                } else if (screenOff) {
                    // 息屏 ≠ 熄火：车机息屏待机时发动机可能仍在运行（发电机充电电压仍 ≥13.2V）。
                    // 此处坚决不碰 lastPowerMode，交由电压权威判定兜底，杜绝「息屏误判锁死后永久静音」。
                    Log.i(TAG, "Screen off detected (not a real power-off), keep power mode unchanged");
                }
            }
        };

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SHUTDOWN);
        filter.addAction("android.intent.action.QUICKBOOT_POWEROFF");
        filter.addAction("com.ecarx.intent.action.ECARX_SHUTDOWN");
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction("android.intent.action.QUICKBOOT_POWERON");
        try {
            registerReceiver(powerReceiver, filter);
        } catch (Exception ignored) {}
    }

    // 正则表达式（全部预编译为静态常量：本类逐行处理 logcat 全量流，
    // 禁止在 parse 路径内 Pattern.compile —— 每行重复编译正则是高频 CPU 浪费）
    private static final Pattern CAN_PATTERN =
            Pattern.compile("key\\s*=\\s*([^,\\s]+).*?data\\s*=\\s*(-?\\d+)");
    private static final Pattern SERIAL_DOOR_PATTERN =
            Pattern.compile("91\\s+02\\s+01(?:\\s+[0-9a-fA-F]{1,2}){3}\\s+([0-9a-fA-F]{1,2})\\s+([0-9a-fA-F]{1,2})");
    private static final Pattern P_TASKER_SPEED =
            Pattern.compile("(?:getVehicleSpeed:speed|carSpeed)\\s*==\\s*([0-9.]+)");
    private static final Pattern P_CARAUDIO_SPEED =
            Pattern.compile("CarAudioInfo.*?(?:,\\s*speed=(\\d+)|Get Speed\\s+(\\d+)km/h)");
    private static final Pattern P_JSON_VEHICLE_SPEED =
            Pattern.compile("\"Vehicle_speed\"\\s*:\\s*\"?(\\d+)\"?");
    private static final Pattern P_IPK_INSTANT_SPEED =
            Pattern.compile("(?:onVehicleEventIpkSpeed[^0-9a-fA-F]*state=(?:0x)?([0-9a-fA-F]+)|VehId=Vehicle_IPK_Speed\\s+value=(?:0x)?([0-9a-fA-F]+)|INFO_ID_IPKINFO_INSTANT_SPEED.*?(?:funcValue\\((?:0x)?([0-9a-fA-F]+)\\)|value\\s*[:=]\\s*(?:0x)?([0-9a-fA-F]+)))");
    // 【2026-12-07 收紧】原为 "VehId=Vehicle_Gear\s+value=(?:0x)?([0-9a-fA-F]+)"，
    //   0x 前缀可选 + 宽度不限，配合下游 Integer.parseInt(,16) 有两个隐患：
    //   ① 若某天日志出现十进制脏值（如 value=12，无 0x），会被当十六进制 0x12=18，
    //      低 4 位=2 → 误判成 D 挡（实际是假挡位）；
    //   ② 宽度不限，超长脏值可能抛异常后被空 catch 吞掉。
    //   2026-12-07 实车日志 939660 核对：AVM 全部输出 0x 前缀（0x05/0x12/0x13/0x14/0x15），
    //   与 AVM 自报 Gear_position 完全一致，当前无故障；本次只补防线，不改行为。
    //   现强制要求 0x 前缀（大小写均可）+ 1~4 位十六进制。
    private static final Pattern P_VEHICLE_GEAR =
            Pattern.compile("VehId=Vehicle_Gear\\s+value=0[xX]([0-9a-fA-F]{1,4})");

    private static final Pattern P_FUNVALUE =
            Pattern.compile("funValue\\((?:0x)?([0-9a-fA-F]+)\\)");
    private static final Pattern P_IPK_TOTAL_ODO =
            Pattern.compile("(?:INFO_ID_IPKINFO_TOTAL_ODO|TotalOdo|total_odo|TOTAL_ODO).*?(?:(?:funValue|funcValue)\\((?:0x)?([0-9a-fA-F]+)\\)|[:=]\\s*([0-9.]+))", Pattern.CASE_INSENSITIVE);
    private static final Pattern P_REMAINING_OIL =
            Pattern.compile("(?:INFO_ID_REMAINING_OIL|RemainingOil|remaining_oil).*?(?:(?:funValue|funcValue)\\((?:0x)?([0-9a-fA-F]+)\\)|[:=]\\s*([0-9.]+))", Pattern.CASE_INSENSITIVE);
    private static final Pattern P_DRIVE_MODE =
            Pattern.compile("(?:DirveMode|DriveMode)\\s*=\\s*(\\d+)");
    private static final Pattern P_COMFORT_DRIVE_MODE =
            Pattern.compile("DM_FUNC_DRIVE_MODE_SELECT\\s+value\\s*=\\s*(\\d+)");
    private static final Pattern P_PEPS_POWERMODE =
            Pattern.compile("peps_powermode[^0-9]*(\\d+)");
    private static final Pattern P_KEY_STATE =
            Pattern.compile("(?:funvalue|info_id_vpowerinfo_key_state|key_state)[^0-9a-f]*(?:0x)?([0-9a-f]+)");
    private static final Pattern P_ENGINE_STATE =
            Pattern.compile("(?:info_id_vpowerinfo_engine_state|engine_state)[^0-9]*(\\d+)");
    private static final Pattern P_BOOTUP_REASON =
            Pattern.compile("ap_power_bootup_reason[^0-9]*(\\d+)");
    private static final Pattern P_TURN_LIGHT =
            Pattern.compile("turnLight\\s*=\\s*(\\d+)");
    private static final Pattern P_AVM_SOCKET_CAM =
            Pattern.compile("camera_state\\s*:\\s*(\\d+)");
    private static final Pattern P_GOC_A2DP_VOL =
            Pattern.compile("a2dp_player_setvol.*?:\\s*val\\s*:([0-9.]+)");

    // 核心功能前置通用基础白名单（所有车型通用通道）
    private static final String[] BASE_FEATURE_WHITELIST = {
        // 1. 方向盘方控
        "reportkeytoadaptapi", "shouldcallback", "swc_trip", "do nothing for this key", "onalreadyhome", "cmd_data[",
        // 2. 车辆实时车速
        "caraudioinfo", "get speed", "ipkinfo_instant_speed", "vehiclespeed", "carspeed", "vehicle_speed", "ipkspeed",
        // 3. 原厂统一挡位总线 (原厂唯一真源: VehId=Vehicle_Gear)
        "vehicle_gear",
        // 4. 车门、后尾箱与乘员安全带
        "91 02 01", "mcu->mpu", "_door_sts", "mmodellfdoor", "mmodelrfdoor", "mmodellrdoor", "mmodelrrdoor", "seat_belt", "0x002012", "0x002013",
        // 5. 驾驶模式切换
        "dm_func_drive_mode", "dirvemode", "drivemode", "57049113", "0x287000eb", "91 09 02 00 05",
        // 6. 电源、点火、熄火与启停
        "vpowerinfo", "peps_powermode", "bootup_reason", "engine_state", "key_state", "onaccoff", "on_acc_off", "fuelconsumptionservice",
        // 7. Tasker 经典底层 CAN 信号通道
        "parsecandata",
        // 8. 转向灯360与画面感知
        "turnlight=", "camera_state:",
        // 9. 原车音频 DSP 监控与电瓶电压、油箱油位、仪表总里程
        "a2dp_player_", "mmodelbatteryvolt", "mmodelfuel", "fuel_level", "fuellevel", "0x11600407",
        "ipkinfo_total_odo", "total_odo", "totalodo", "remaining_oil", "ipkinfo", "mmodeltotalodo", "0x002011"
    };

    // 运行时根据当前车型胶囊动态构建的白名单过滤数组（彻底物理隔离车型专属关键字，防互相串台与垃圾轮询）
    private String[] activeFeatureWhitelist = BASE_FEATURE_WHITELIST;

    private void initActiveFeatureWhitelist() {
        java.util.List<String> list = new java.util.ArrayList<>(java.util.Arrays.asList(BASE_FEATURE_WHITELIST));
        // 报文白名单：专属关键字由平台实现类声明（getExclusiveLogcatKeywords），
        // 主服务只挂载缤越 COOL 2022 基准关键字，绝不加载无关报文。
        if (cachedPlatform != null) {
            for (String keyword : cachedPlatform.getExclusiveLogcatKeywords()) {
                list.add(keyword);
            }
        }
        activeFeatureWhitelist = list.toArray(new String[0]);
    }

    private void startLogcatReader() {
        initActiveFeatureWhitelist();
        if (logcatThread != null && logcatThread.isAlive()) return;

        logcatThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (isRunning) {
                    try {
                        // 核心日志通道: 
                        // 1. VehicleDataBuilder (CAN 信号)
                        // 2. SerialControl_v2_0 & VehicleEmulator_v2_0 (MCU 物理串口报文 91 02 01)
                        // 3. ECARX@ECP & MCULog (MCU 物理挡位 GearPosition 与门控 FL_DOOR_STS)
                        // 4. InputManager / CAR.INPUT (方向盘按键报文)
                        // 5. ecarx_core_server (mModelLFDoor 门控信号)
                        // 放宽串口与系统标签日志级别至 :V，彻底杜绝车门报文被丢弃
                        // 不在命令行中限制 -s 标签（避免因为底层模块标签变动或漏掉标签导致整包被丢弃）
                        // 直接全量监听，由我们在 parseLogLine 中进行高效关键字判定！
                        // 核心铁律：持续实时监听 logcat，由我们在 parseLogLine 中进行高效关键字判定！
                        // 稳定性规范：严禁使用 -t 50 / -d 等非阻塞参数，否则进程读完 50 行立即 EOF 退出导致外层 while 陷入每 2 秒死循环重启！
                        //核心防翻旧账：写入纳秒同步标记行（仅作通道重建取证定位），抽干判定改走时间栅栏
                        final String drainMarker = "GEELY_TOOLBOX_DRAIN_MARKER_" + android.os.SystemClock.elapsedRealtimeNanos();
                        Log.i("BinyueCool2022", drainMarker);

                        // 【时间栅栏抽干铁律】用「开流瞬间真实时间」做分界线，早于该时刻的历史行一律丢。
                        //旧「满5000行即放行」兜底的致命缺陷：-b all会把整个环形缓冲区从头回放，
                        //高速行车日志洪峰下缓冲区轻松超5000行，标记行还没读到就提前放行，
                        //把5001行之后的历史按键（MODE/下一曲）当实时信号反复执行，即疯狂切歌 +反复弹360。
                        final String streamStartStamp = new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                        .format(new java.util.Date(System.currentTimeMillis()));

                        ProcessBuilder pb = new ProcessBuilder("logcat", "-v", "time", "-b", "all");
                        pb.redirectErrorStream(true);
                        logcatProcess = pb.start();
                        // 【v1.8.36 补回】通道建立计数。此前的「建立=0 断开=0」是死计数器
                        // （只有声明与拼接，从无自增点），车友反馈读不到日志时会被这个恒 0 误导成
                        // 「通道根本没建起来」。这里如实记账，订阅缓冲区与实际建立次数一并留证。
                        sLogcatBuildCount++;
                        sLogcatBuf = "all";
                        AppLogger.i("电源与系统", "Logcat 实时监听守护线程已建立就绪");

                        BufferedReader reader = new BufferedReader(new InputStreamReader(logcatProcess.getInputStream()), 1024);
                        String line;
                        boolean bufferDrained = false;
                        long drainLinesCount = 0;
                        while (isRunning && (line = reader.readLine()) != null) {
                            if (!bufferDrained) {
                                drainLinesCount++;
                                //兜底10万行：远大于环形缓冲历史上限，正常绝不触发；只在时间戳格式异常时放行，避免通道永久静默
                                if (drainLinesCount > 100000) {
                                    bufferDrained = true;
                                    AppLogger.i("电源与系统", "Logcat 历史缓冲抽干就绪 (跳过 " + drainLinesCount + " 行旧日志，时间栅栏兜底放行)，正式进入实时信号监听");
                                } else if (line.length() >= 18 && line.charAt(2) == '-' && line.charAt(5) == ' ') {
                                    // logcat -v time每行前18字符是 "MM-dd HH:mm:ss.SSS"，固定格式下字典序即时间序，直接字符串比较
                                    String stamp = line.substring(0, 18);
                                    if (stamp.compareTo(streamStartStamp) >= 0) {
                                        bufferDrained = true;
                                        AppLogger.i("电源与系统", "Logcat 历史缓冲抽干就绪 (跳过 " + drainLinesCount + " 行旧日志)，正式进入实时信号监听");
                                    }
                                }
                                // 【v1.8.36 补回】历史段的行不参与实时信号解析，但它们正是开机以来的
                                // 历史录像，必须先进内存缓冲，抓包才有历史段可看。跨界那一行同样只抄一次。
                                appendRawRing(line);
                                if (!bufferDrained) continue;
                            } else {
                                // 【v1.8.36 补回】读线程把每一行原样抄进内存全量缓冲。
                                // v1.8.33 整块还原读取内核时漏掉了这一句调用，appendRawRing 变成
                                // 只有定义、没有调用点的死代码，缓冲恒为空 → 抓包永远退回
                                // `logcat -d` 快照 → 车主点「抓日志」只能拿到开机那几秒，
                                // 油量/挡位/方控这些靠读日志的信号整段丢失。
                                appendRawRing(line);
                            }
                            parseLogLine(line);
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "Logcat stream interrupted: " + e.getMessage());
                    }

                    if (isRunning) {
                        try {
                            Thread.sleep(2000);
                        } catch (InterruptedException ignored) {
                            break;
                        }
                    }
                }
            }
        }, "VehicleLogcatReader");
        logcatThread.start();
    }


    /**
     * 探针：判断某个 logcat 缓冲区组合是否真的可读。
     * 用 -d -t 1（读完即退出、最多 1 行），绝不残留常驻进程；4 秒超时兜底。
     * 铁律：只返回 true/false，绝不抛异常、绝不阻塞建流。
     */
    private boolean probeBufferReadable(String[] probeCmd) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(probeCmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            final Process fp = p;
            final StringBuilder out = new StringBuilder();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        BufferedReader r = new BufferedReader(new InputStreamReader(fp.getInputStream()), 256);
                        String l;
                        int kept = 0;
                        while ((l = r.readLine()) != null && kept++ < 4) out.append(l).append(' ');
                    } catch (Throwable ignored) {}
                }
            }, "LogcatBufProbe");
            t.setDaemon(true);
            t.start();
            boolean done = p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                try { p.destroy(); } catch (Throwable ignored) {}
                return false;
            }
            if (p.exitValue() != 0) return false;
            String txt = out.toString().toLowerCase(java.util.Locale.ROOT);
            return !(txt.contains("unable to open") || txt.contains("permission denied")
                    || txt.contains("couldn't open") || txt.contains("no such buffer"));
        } catch (Throwable e) {
            return false;
        } finally {
            // RAII 铁律：探针子进程一律回收，绝不留孤儿
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    /**
     * 方控 HAL 常开通道（v1.8.32.10 起改为常开，不再只在主通道失败时接管）。
     *
     * 【为什么必须常开】实车铁证（诊断包 775645 / 11:48~12:00）：
     * 车主开高德导航期间按了 84 次切歌，助手只响应了 6 次，而那 6 次全部来自本通道。
     * 主 logcat 通道一次都没读到 —— 因为 logd 把按键报文分流进了 crash 缓冲区，
     * 而旧订阅只有 main,system,events。旧设计里本通道是「logcat 连续失败 2 次才接管」，
     * 可高德场景下 logcat 是「建了又断、每次都觉得建立成功」，永远到不了触发条件，
     * 于是助手的按键监听大部分时间是关着的 → 表现为「一会能换、一会不能换」。
     *
     * 【为什么常开不会双触发】三条来源（日志管道 / ECARX广播 / HAL兜底）最终都汇到
     * SteeringWheelKeyManager.handleKeyDown → handleKeyDownInternal，那里有 260ms
     * 同键码防抖（门禁锁定的正式版契约）。同一物理按下多源上报的到达时间差实测 10~40ms，
     * 260ms 窗口天然只放行第一次，动作只执行一次。实测车主最快连按间隔为 173ms，
     * 也高于多源时间差、且连按是不同时间点的独立按下，不受影响。
     *
     * 【为什么不再随主通道恢复而注销】注销会造成「主通道以为健康、实际读不到按键」时
     * 完全失聪的窗口期，正是本次故障的根源。现在常开，主通道恢复只是多一条冗余来源。
     */
    private void activateWheelHalFallback() {
        if (wheelHalFallbackActive) return;
        // 本车 ROM 压根没有这套 Car API（已判死路），不再反复注册白烧 CPU
        if (wheelHalPermanentlyUnavailable) return;
        wheelHalFallbackActive = true;
        sLogcatFallbackCount++;
        try {
            final app.onepve.geely2022.hal.AndroidCarClient carClient =
                    app.onepve.geely2022.hal.AndroidCarClient.getInstance();
            Runnable doRegister = new Runnable() {
                @Override
                public void run() {
                    try {
                        Object cpm = carClient.getCarPropertyManagerRef();
                        if (cpm == null) {
                            // 未连上就先放弃，标志复位，等 CarService 就绪后重试，绝不永久卡死
                            wheelHalFallbackActive = false;
                            Log.w(TAG, "方控 HAL 通道: CarPropertyManager 不可用，等待重试");
                            // v1.8.32.11：注册结果必须进助手自己的日志，否则车里看不到 HAL 到底有没有生效
                            AppLogger.diag("方控按键", "HAL 未就绪：CarPropertyManager 拿不到，等 CarService 后再试");
                            return;
                        }
                        if (wheelHalChannel == null) {
                            wheelHalChannel = new app.onepve.geely2022.hal.HwKeyInputChannel();
                        }
                        if (!wheelHalChannel.register(cpm, VehicleAutomationService.this)) {
                            wheelHalFallbackActive = false;
                            int err = wheelHalChannel.getLastErrorCode();
                            // 以前这里不管什么原因都写「本车 HW_KEY_INPUT 属性不可用」，
                            // 441825 实测抛的是 ClassNotFoundException（ROM 没这套 Car API），
                            // 却被写成「属性不可用」，等于把死路包装成可修的路。现在按真实原因分开记。
                            Log.w(TAG, "方控 HAL 通道: " + wheelHalChannel.getHealthSummary());
                            AppLogger.diag("方控按键", "HAL 注册失败[" + app.onepve.geely2022.hal.HwKeyInputChannel.errorCodeName(err)
                                    + "] " + wheelHalChannel.getLastErrorDetail());
                            if (err == app.onepve.geely2022.hal.HwKeyInputChannel.ERR_CLASS_NOT_FOUND
                                    || err == app.onepve.geely2022.hal.HwKeyInputChannel.ERR_NO_SUCH_METHOD) {
                                // 死路：本车 ROM 没有这套 Car API / 签名完全不匹配。
                                // 再重试一万次也还是同样结果，只会白烧 CPU，直接标记永久不可用。
                                wheelHalPermanentlyUnavailable = true;
                                AppLogger.diag("方控按键", "HAL 判定为永久不可用（"
                                        + app.onepve.geely2022.hal.HwKeyInputChannel.errorCodeName(err)
                                        + "），不再重试；方控只走日志管道+原厂广播");
                            }
                            return;
                        }
                        wheelHalChannel.setListener(new app.onepve.geely2022.hal.HwKeyInputChannel.OnHwKeyListener() {
                            @Override
                            public void onHwKey(int keyCode, boolean isDown) {
                                // 只认物理按下沿，抬起沿忽略（单击即发架构无需等待抬起）
                                if (!isDown) return;
                                if (wheelKeyManager != null) {
                                    app.onepve.geely2022.utils.KeySignalRecorder.record(
                                    app.onepve.geely2022.utils.KeySignalRecorder.CH_WHEEL,
                                    "方控按键 key=" + keyCode + " [HAL常开]");
                            wheelKeyManager.handleKeyDown(keyCode);
                                }
                            }
                        }, true);
                        Log.i(TAG, "方控 HAL 通道: HW_KEY_INPUT 常开监听已就位（与日志管道互为冗余）");
                        // v1.8.32.11：注册成功也必须留痕，否则从包里无法判断 HAL 到底走没走
                        AppLogger.diag("方控按键", "HAL 注册成功：HW_KEY_INPUT 常开监听已就位，与日志管道互为冗余");
                        app.onepve.geely2022.utils.KeySignalRecorder.recordChannelEvent(
                                "方控 HAL 通道已就位（HW_KEY_INPUT 常开）");
                    } catch (Throwable t) {
                        Log.w(TAG, "方控 HAL 通道注册异常: " + t.getMessage());
                    }
                }
            };
            if (carClient.isConnected()) {
                doRegister.run();
            } else {
                carClient.connect(getApplicationContext(), new app.onepve.geely2022.hal.AndroidCarClient.OnCarConnectListener() {
                    @Override
                    public void onCarConnected() {
                        if (wheelHalFallbackActive) doRegister.run();
                    }
                    @Override
                    public void onCarDisconnected() {
                        wheelHalFallbackActive = false;
                    }
                });
            }
            // 兜底超时保护：8 秒内没真注册成功就复位标志，等下一轮主通道失败再重试，
            // 绝不因为一次握手失败就永久放弃方控兜底（车主那边会表现为「方控一直没反应」）
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (wheelHalFallbackActive
                            && (wheelHalChannel == null || !wheelHalChannel.isRegistered())) {
                        wheelHalFallbackActive = false;
                        Log.w(TAG, "方控兜底通道: 8 秒内未注册成功，已复位等待重试");
                    }
                }
            }, 8000L);
        } catch (Throwable t) {
            Log.w(TAG, "方控兜底通道拉起失败: " + t.getMessage());
        }
    }

    /**
     * 注销方控 HAL 通道 —— **只在服务销毁时调用**（RAII 闭环，绝不残留 CarService 回调）。
     * v1.8.32.10 起不再因「主通道恢复」而注销：主通道看起来健康但实际读不到 crash 里的按键，
     * 一注销就彻底失聪，这正是本次「一会能换、一会不能换」的根因。
     */
    private void deactivateWheelHalFallback() {
        if (!wheelHalFallbackActive) return;
        wheelHalFallbackActive = false;
        try {
            if (wheelHalChannel != null) {
                wheelHalChannel.unregister();
                wheelHalChannel = null;
                Log.i(TAG, "方控 HAL 通道: 服务销毁，回调已注销（RAII 闭环）");
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 车门通道健康巡检（每 5 秒由看门狗调用）—— 兜底通道的唯一扳机。
     *
     * 判据是"车门报文收帧间隔"本身，不是"多久没日志"：
     *  - 其它日志再热闹也不能证明车门帧在进来（这正是 395816 的情况：
     *    通道建立 1 次断开 0 次、但车门帧一条都没有）；
     *  - 所以只认 KeySignalRecorder 里车门帧的真实时间戳。
     *
     * 15 秒 = 连丢 5 帧心跳，判定主通道已读不到车况 → 注册 DOOR_POS/TRUNK_POS 接管；
     * 一旦重新收到车门帧 → 立刻注销兜底，回到单一来源。整个过程只在状态翻转时记事件，
     * 绝不每 5 秒刷一条，避免把内存记录撑满。
     */
    private void checkDoorChannelHealth() {
        long silence = app.onepve.geely2022.utils.KeySignalRecorder.getDoorFrameSilenceMs();

        // 本次开机从未收到过车门帧：可能刚启动还没到第一个 3 秒周期，也可能真的读不到。
        // 用"服务启动时长"兜底判断，避免一启动就误接管（老车主会看到重复播报）。
        if (silence < 0) {
            long upMs = android.os.SystemClock.elapsedRealtime() - serviceStartElapsedMs;
            if (upMs > DOOR_FRAME_SILENCE_LIMIT_MS && !doorHalFallbackActive) {
                activateDoorHalFallback();
            }
            return;
        }

        if (silence > DOOR_FRAME_SILENCE_LIMIT_MS) {
            if (!doorHalFallbackActive) {
                Log.w(TAG, "车门报文已 " + (silence / 1000L) + " 秒未收到（阈值 15 秒），启用兜底通道接管");
                try {
                    app.onepve.geely2022.utils.KeySignalRecorder.recordChannelEvent(
                            "车门报文静默 " + (silence / 1000L) + " 秒，启用兜底接管");
                } catch (Throwable ignored) {}
                activateDoorHalFallback();
            }
        } else {
            if (doorHalFallbackActive) {
                Log.i(TAG, "车门报文已恢复（" + (silence / 1000L) + " 秒前收到帧），收回兜底通道");
                try {
                    app.onepve.geely2022.utils.KeySignalRecorder.recordChannelEvent(
                            "车门报文恢复，收回兜底（单一来源）");
                } catch (Throwable ignored) {}
                deactivateDoorHalFallback();
            }
        }
    }

    /**
     * 车门/尾门兜底通道：主通道（logcat 串口报文 91 02 01）连续 15 秒收不到车门帧时，
     * 改用 DOOR_POS / TRUNK_POS 车规属性回调接管车门状态，免 logcat 子进程。
     * 主通道恢复收帧后立刻注销，任何时刻只有一条车门来源，绝不让两路互相打架。
     * 设计上完全对齐方控兜底（HwKeyInputChannel），不复活 CarGearHALMonitor。
     */
    private void activateDoorHalFallback() {
        if (doorHalFallbackActive) return;
        doorHalFallbackActive = true;
        try {
            final app.onepve.geely2022.hal.AndroidCarClient carClient =
                    app.onepve.geely2022.hal.AndroidCarClient.getInstance();
            Runnable doRegister = new Runnable() {
                @Override
                public void run() {
                    try {
                        Object cpm = carClient.getCarPropertyManagerRef();
                        if (cpm == null) {
                            doorHalFallbackActive = false;
                            Log.w(TAG, "车门兜底通道: CarPropertyManager 不可用，等下一轮重试");
                            return;
                        }
                        if (doorHalChannel == null) {
                            doorHalChannel = new app.onepve.geely2022.hal.DoorHalChannel();
                        }
                        if (!doorHalChannel.register(cpm)) {
                            doorHalFallbackActive = false;
                            Log.w(TAG, "车门兜底通道: 本车型无 DOOR_POS/TRUNK_POS，保持主通道");
                            return;
                        }
                        doorHalChannel.setListener(new app.onepve.geely2022.hal.DoorHalChannel.OnDoorStateListener() {
                            @Override
                            public void onDoorState(int fl, int fr, int rl, int rr, int trunk) {
                                onDoorStateFromHal(fl, fr, rl, rr, trunk);
                            }
                        });
                        Log.i(TAG, "车门兜底通道: DOOR_POS/TRUNK_POS 已接管车门监听（主通道读不到车况）");
                    } catch (Throwable t) {
                        doorHalFallbackActive = false;
                        Log.w(TAG, "车门兜底通道注册异常: " + t.getMessage());
                    }
                }
            };
            if (carClient.isConnected()) {
                doRegister.run();
            } else {
                carClient.connect(getApplicationContext(), new app.onepve.geely2022.hal.AndroidCarClient.OnCarConnectListener() {
                    @Override
                    public void onCarConnected() {
                        if (doorHalFallbackActive) doRegister.run();
                    }
                    @Override
                    public void onCarDisconnected() {
                        doorHalFallbackActive = false;
                    }
                });
            }
            // 8 秒未注册成功就复位，等下一轮，绝不因一次握手失败永久放弃车门兜底
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (doorHalFallbackActive && (doorHalChannel == null || !doorHalChannel.isRegistered())) {
                        doorHalFallbackActive = false;
                        Log.w(TAG, "车门兜底通道: 8 秒内未注册成功，已复位等待重试");
                    }
                }
            }, 8000L);
        } catch (Throwable t) {
            doorHalFallbackActive = false;
            Log.w(TAG, "车门兜底通道拉起失败: " + t.getMessage());
        }
    }

    /** 注销车门兜底通道（主通道恢复后调用，RAII 闭环，绝不残留 CarService 回调） */
    private void deactivateDoorHalFallback() {
        if (!doorHalFallbackActive) return;
        doorHalFallbackActive = false;
        try {
            if (doorHalChannel != null) {
                doorHalChannel.unregister();
                doorHalChannel = null;
                Log.i(TAG, "车门兜底通道: 主通道已恢复，兜底回调已注销（单一来源）");
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 接收兜底通道上来的车门/尾门状态，复用现有状态机与播报逻辑，
     * 与主通道走完全相同的下游处理，避免出现「兜底一套、主通道另一套」的分裂。
     * @param v -1 表示该门本次未取到，保持原状态不覆盖
     */
    private void onDoorStateFromHal(int fl, int fr, int rl, int rr, int trunk) {
        try {
            SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            if (doorStateManager != null) {
                int curFL = doorStateManager.getFL();
                int curFR = doorStateManager.getFR();
                int curRL = doorStateManager.getRL();
                int curRR = doorStateManager.getRR();
                int nFL = fl < 0 ? curFL : fl;
                int nFR = fr < 0 ? curFR : fr;
                int nRL = rl < 0 ? curRL : rl;
                int nRR = rr < 0 ? curRR : rr;
                if (nFL != curFL || nFR != curFR || nRL != curRL || nRR != curRR) {
                    doorStateManager.updateDoors(nFL, nFR, nRL, nRR, voiceMasterSwitch, prefs);
                    app.onepve.geely2022.utils.KeySignalRecorder.record(
                            app.onepve.geely2022.utils.KeySignalRecorder.CH_DOOR,
                            "主驾=" + (nFL == 1 ? "开" : "关") + " 副驾=" + (nFR == 1 ? "开" : "关")
                                    + " 左后=" + (nRL == 1 ? "开" : "关") + " 右后=" + (nRR == 1 ? "开" : "关")
                                    + " [兜底通道]");
                }
            }
            if (trunk >= 0 && trunkStateManager != null) {
                int cur = trunkStateManager.getTrunk(); // 当前尾门状态
                if (trunk != cur) {
                    trunkStateManager.updateTrunk(trunk, voiceMasterSwitch, prefs);
                    app.onepve.geely2022.utils.KeySignalRecorder.record(
                            app.onepve.geely2022.utils.KeySignalRecorder.CH_TRUNK,
                            (trunk == 1 ? "尾门=开" : "尾门=关") + " [兜底通道]");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "兜底车门状态处理异常: " + t.getMessage());
        }
    }





    /**
     * 判定一行 logcat 是否本应用自己打的日志（只看 TAG 位置，不看消息正文）。
     * logcat 标准行格式：MM-DD HH:MM:SS.mmm  进程号  线程号 级别/TAG(进程号): 消息
     * 例如：12-07 08:29:07.831  1773  1773 I/BinyueCool2022_Logger( 1773): [系统启动] ...
     * 本应用日志 TAG 统一以 BinyueCool2022 或 Geely2022 开头（AppLogger、Boot、FgDetector、IdleSS 等）。
     */
    private static boolean isOwnAppLogLine(String line) {
        // 取「级别/」之后、第一个 "(" 之前的片段作为 TAG
        int slash = line.indexOf('/');
        if (slash < 0 || slash + 1 >= line.length()) return false;
        int paren = line.indexOf('(', slash + 1);
        if (paren < 0) return false;
        String tag = line.substring(slash + 1, paren).trim();
        return tag.startsWith("BinyueCool2022") || tag.startsWith("Geely2022");
    }

    private void parseLogLine(String line) {
        if (line == null || line.isEmpty()) return;
        // 过滤本应用自身日志，避免 AppLogger 写 logcat 又被 logcat 守护线程读回形成风暴。
        // 【2026-12-07 L8 修正】原实现用 line.contains("Geely2022") 整行模糊匹配，过宽：
        // 任何消息正文里恰好带该子串的第三方日志都会被整行误丢，白白丢掉真实信号。
        // 现在只认日志 TAG 位置（格式 "级别/TAG(进程号):"），消息正文里有该子串不再误杀。
        if (isOwnAppLogLine(line)) return;
        // 过滤声卡底层极高频状态轮询日志，防 logcat 管道积压引起时钟倒流误判
        if (line.contains("APM_AudioPolicyManager")) return;

        // 【前置极速过滤守卫 (Pre-Filter Gate)】：非缤越COOL功能关心的日志，0.0001毫秒瞬时丢弃！
        // 压测验证：单次瞬时过滤 98.2% 无关系统刷屏垃圾，车机 CPU 占用暴降 90%
        String lineLower = line.toLowerCase(java.util.Locale.ROOT);
        boolean isInterested = false;
        String[] currentWhitelist = activeFeatureWhitelist;
        for (int i = 0; i < currentWhitelist.length; i++) {
            if (lineLower.contains(currentWhitelist[i])) {
                isInterested = true;
                break;
            }
        }
        // 【v1.8.36 补回】管道吞吐计数。v1.8.33 还原读取内核时把这里的调用一起删了，
        // 于是信号快照里的「读到 N 行 / 命中 M 行」永远是 0 —— 车主和排查者会误判成
        // 「一行都读不到」。计数本身几纳秒，必须在白名单判定这一刻真实记账。
        app.onepve.geely2022.utils.KeySignalRecorder.countLineRead(isInterested);
        if (!isInterested) return;

        // 【应用层时间戳软栅栏 (Timestamp Gate)】：毫秒级丢弃开机前的陈旧录像日志
        // 核心铁律：车机时间已同步至真实日期时，冷启动初期 01-01 的存量历史日志一律丢弃，彻底杜绝历史开门/按键倒灌！
        if (serviceBootTimestampMs > 0 && line.length() >= 18 && line.charAt(2) == '-' && line.charAt(5) == ' ') {
            try {
                java.util.Calendar bootCal = java.util.Calendar.getInstance();
                bootCal.setTimeInMillis(serviceBootTimestampMs);
                // 吉利车机冷启动未对齐时出厂默认基准为 2010-01-01；只要年份 >= 2024 即为已同步真实时间
                boolean isBootInRealTime = bootCal.get(java.util.Calendar.YEAR) >= 2024;
                boolean isTodayNewYearsDay = (bootCal.get(java.util.Calendar.MONTH) == java.util.Calendar.JANUARY
                        && bootCal.get(java.util.Calendar.DAY_OF_MONTH) == 1);

                // 系统已校准至真实日期且今天不是元旦当天：所有 01-01 阶段的存量冷启动积压日志瞬时丢弃！
                if (isBootInRealTime && !isTodayNewYearsDay && line.startsWith("01-01")) {
                    return;
                }

                int month = Integer.parseInt(line.substring(0, 2));
                int day = Integer.parseInt(line.substring(3, 5));
                int hour = Integer.parseInt(line.substring(6, 8));
                int min = Integer.parseInt(line.substring(9, 11));
                int sec = Integer.parseInt(line.substring(12, 14));
                int ms = (line.length() >= 18 && line.charAt(14) == '.') ? Integer.parseInt(line.substring(15, 18)) : 0;

                java.util.Calendar cal = java.util.Calendar.getInstance();
                cal.setTimeInMillis(serviceBootTimestampMs);
                cal.set(java.util.Calendar.MONTH, month - 1);
                cal.set(java.util.Calendar.DAY_OF_MONTH, day);
                cal.set(java.util.Calendar.HOUR_OF_DAY, hour);
                cal.set(java.util.Calendar.MINUTE, min);
                cal.set(java.util.Calendar.SECOND, sec);
                cal.set(java.util.Calendar.MILLISECOND, ms);

                // 早于服务启动时刻的历史日志，判定为历史录像日志直接丢弃，严禁流入状态机翻旧账！
                if (cal.getTimeInMillis() < serviceBootTimestampMs) {
                    return;
                }
            } catch (Throwable t) {
                // 铁律：时间栅栏解析失败 = 本行时间不可信。一律保守丢弃，绝不放行，
                // 否则开机前的陈旧日志会趁格式异常倒灌进状态机翻旧账（门、车门、挡位全部误触发）。
                app.onepve.geely2022.utils.AppLogger.w("电源与系统",
                        "时间栅栏解析失败，本行已丢弃: " + t.getMessage());
                return;
            }
        }

        // 1. 解析方向盘按键
        // parseKeyFromLine 内部已根据 press/release 调用 handleKeyDown/handleKeyUp，
        // 这里只负责识别到按键后提前结束本行解析，避免继续被其它正则误匹配。
        //
        // 【方控取证铁律 v1.8.32.10】必须在这里落一条 CH_WHEEL 记录。
        // 历史盲区：CH_WHEEL 以前只在 ECARX 广播分支和 HAL 兜底分支记录，
        // logcat 主管道这条路一条都不记 → 车主报「方控没反应」时抓回来的包里
        // signals.log 的「方控」通道永远是 0 条，完全无法判断按键到底有没有被读到
        //（775645 就是这种情况：6 次成功全由 HAL 兜底接的，主通道一条记录都没有，
        //  导致误判成「主通道读到了按键但执行失败」）。
        // 现在只要 logcat 主通道解析出按键就留痕，三条来源（主通道 / ECARX广播 / HAL兜底）
        // 各自带来源标记，下次抓包一眼就能看出按键是从哪条路进来的。
        if (wheelKeyManager != null) {
            final int wheelKey = wheelKeyManager.parseKeyFromLine(line);
            if (wheelKey > 0) {
                try {
                    app.onepve.geely2022.utils.KeySignalRecorder.record(
                            app.onepve.geely2022.utils.KeySignalRecorder.CH_WHEEL,
                            "方控按键 key=" + wheelKey + " [日志管道]");
                } catch (Throwable ignored) {}
                return;
            }
        }

        // 1.1 解析仪表盘累计总里程与剩余油量 (燃油管家核心法定真源)
        if (line.contains("INFO_ID_IPKINFO_TOTAL_ODO") || line.contains("TOTAL_ODO") || line.contains("TotalOdo") || line.contains("total_odo") || line.contains("0x00201100")) {
            try {
                Matcher m = P_IPK_TOTAL_ODO.matcher(line);
                if (m.find()) {
                    String hexStr = m.group(1);
                    String decStr = m.group(2);
                    double odo = 0.0;
                    if (hexStr != null && !hexStr.isEmpty()) {
                        long rawVal = Long.parseLong(hexStr, 16);
                        odo = rawVal / 10.0; // 0.1km 分辨率 (如 504529 -> 50452.9 km)
                    } else if (decStr != null && !decStr.isEmpty()) {
                        odo = Double.parseDouble(decStr);
                    }
                    if (odo > 0 && odo < 2000000) {
                        currentTotalOdoKm = odo;
                    }
                }
            } catch (Throwable ignored) {}
            return;
        }

        if (line.contains("INFO_ID_REMAINING_OIL") || line.contains("RemainingOil") || line.contains("remaining_oil")) {
            try {
                Matcher m = P_REMAINING_OIL.matcher(line);
                if (m.find()) {
                    String hexStr = m.group(1);
                    String decStr = m.group(2);
                    int rawVal = -1;
                    if (hexStr != null && !hexStr.isEmpty()) {
                        rawVal = (int) Long.parseLong(hexStr, 16);
                    } else if (decStr != null && !decStr.isEmpty()) {
                        rawVal = (int) Double.parseDouble(decStr);
                    }
                    if (rawVal >= 0 && rawVal <= 100) {
                        // 1. 吉利原厂该字段实测为油箱浮子剩余百分比 (0~100%)
                        handleFuelLevelSignal(rawVal);

                        // 2. 动态读取当前车型的标称油箱容积，按百分比换算实际物理剩余升数
                        double defaultCap = VehiclePlatformFactory.getPlatform(VehicleAutomationService.this).getDefaultFuelCapacityLiters();
                        JSONObject config = FuelManager.getConfig(VehicleAutomationService.this);
                        double cap = config.optDouble("fuel_capacity", defaultCap);
                        double liters = Math.round((cap * rawVal / 100.0) * 10.0) / 10.0;
                        currentRemainingOilLiters = liters;

                        // 3. 触发智能加油跃变过滤与自动静默记账感知 (以标准升数为基准)
                        processRefuelDetection(liters);
                    }
                }
            } catch (Throwable ignored) {}
            return;
        }

        // 2. 解析车辆实时车速 (以原厂随速音量 CarAudioInfo / Get Speed 为最高优先级主力源，原厂纯整数零误差)
        if (line.contains("CarAudioInfo") || line.contains("Get Speed") || line.contains("INFO_ID_IPKINFO_INSTANT_SPEED") || line.contains("getVehicleSpeed") || line.contains("Vehicle_speed")) {
            try {
                // 优先级 1 (主力真源): 车载音效随速音量补偿报文 (原厂十进制标准 km/h，最稳最快，无浮点计算)
                if (line.contains("CarAudioInfo") || line.contains("Get Speed")) {
                    Matcher m = P_CARAUDIO_SPEED.matcher(line);
                    if (m.find()) {
                        String spStr = m.group(1) != null ? m.group(1) : m.group(2);
                        if (spStr != null && !spStr.isEmpty()) {
                            int speed = Integer.parseInt(spStr);
                            if (speed >= 0 && speed <= 240) {
                                onSpeedUpdated(speed);
                                return;
                            }
                        }
                    }
                }
                // 优先级 2: 原厂仪表盘高频车速 (IPK / SensorModule，单位 0.01 km/h，除以 100)
                if (line.contains("INFO_ID_IPKINFO_INSTANT_SPEED") && !line.contains("AvmStateManger") && !line.contains("recvVehicleCmd")) {
                    Matcher m = P_IPK_INSTANT_SPEED.matcher(line);
                    if (m.find()) {
                        String hexStr = null;
                        for (int i = 1; i <= m.groupCount(); i++) {
                            if (m.group(i) != null) {
                                hexStr = m.group(i);
                                break;
                            }
                        }
                        if (hexStr != null && !hexStr.isEmpty()) {
                            try {
                                int rawVal = Integer.parseInt(hexStr, 16);
                                int parsedSpeed = Math.round(rawVal / 100.0f);
                                if (parsedSpeed >= 0 && parsedSpeed <= 240) {
                                    onSpeedUpdated(parsedSpeed);
                                    return;
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                }
                // 优先级 3: Tasker 高频基准源
                if (line.contains("getVehicleSpeed") || line.contains("carSpeed")) {
                    Matcher m = P_TASKER_SPEED.matcher(line);
                    if (m.find()) {
                        String spStr = m.group(1);
                        if (spStr != null && !spStr.isEmpty()) {
                            double rawSpeed = Double.parseDouble(spStr);
                            int spKmH;
                            if (line.contains("getVehicleSpeed:speed")) {
                                spKmH = (int) Math.round(rawSpeed);
                            } else {
                                spKmH = (int) Math.round(rawSpeed * 3.6);
                            }
                            if (spKmH >= 0 && spKmH <= 240) {
                                onSpeedUpdated(spKmH);
                                return;
                            }
                        }
                    }
                }
                // 优先级 4: 吉利亿咖通数据中心原生 JSON 报文
                if (line.contains("Vehicle_speed")) {
                    Matcher m = P_JSON_VEHICLE_SPEED.matcher(line);
                    if (m.find()) {
                        String spStr = m.group(1);
                        if (spStr != null && !spStr.isEmpty()) {
                            int speed = Integer.parseInt(spStr);
                            if (speed >= 0 && speed <= 240) {
                                onSpeedUpdated(speed);
                                return;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
            return;
        }

        // 3. 解析车辆挡位报文（基准真源: CAN VehId=Vehicle_Gear；各车型差异由专属 Java 文件 resolveGear 委派接管）
        // 核心铁律：主服务只保留缤越 COOL 2022 纯净基准（CAN 0x02=D 0x03=N 0x04=R 0x05=P），
        // 严禁在主文件内联特定车型的 if 补丁！车型专属挡位解析物理下沉到各自独立 Java 文件，此处只识别+委派。
        int gearVal = -1;

        if (line.contains("VehId=Vehicle_Gear")) {
            try {
                Matcher m = P_VEHICLE_GEAR.matcher(line);
                if (m.find()) {
                    String hexStr = m.group(1);
                    // 【M12 修正】解析前先卡宽度：P_VEHICLE_GEAR 已限定 1~4 位十六进制，
                    // 这里再挡一道，超宽脏值直接记日志告警并弃用，不再交给 parseInt 抛异常被空 catch 吞掉。
                    if (hexStr.length() > 4) {
                        AppLogger.w("挡位与模式", "换挡报文十六进制宽度越界(" + hexStr.length() + " 位)，本行已弃用: " + hexStr);
                    } else {
                        int rawHex = Integer.parseInt(hexStr, 16);
                        int low = rawHex & 0x0F;
                        if (low == 0x05) gearVal = 5;      // P 挡 (驻车)
                        else if (low == 0x04) gearVal = 4; // R 挡 (倒挡)
                        else if (low == 0x03) gearVal = 3; // N 挡 (空挡)
                        else if (low == 0x02) gearVal = 2; // D 挡 (前进)
                        else if (low == 0x06 || low == 0x07) gearVal = 6; // S 挡
                        else if (low >= 2 && low <= 7) gearVal = low;
                        // 【S4 处置】高 4 位语义在实车报文与代码注释中均无任何依据
                        // （日志 939660 只覆盖 0x05/0x12/0x13/0x14/0x15，高位 0x1 出现 7 次但含义未知）。
                        // 因此不做高 4 位白名单——白名单会把尚未见过的合法报文直接挡死，属于引入新故障。
                        // 改为「记录但不阻塞」：照常按低 4 位识别挡位，同时把完整原始值留痕，
                        // 等实车采到更多形态后即可凭日志判断高位到底是不是状态位。
                        if ((rawHex & 0xF0) != 0) {
                            AppLogger.i("挡位与模式", "换挡报文高位非零(原始值=" + hexStr + "，高位=0x"
                                    + Integer.toHexString((rawHex >> 4) & 0x0F) + ")：按低 4 位识别为【"
                                    + (gearVal > 0 ? String.valueOf(gearVal) : "无效") + "】，高位语义未知仅留痕不拦截");
                        }
                    }
                }
            } catch (Exception e) {
                // 【M12 修正】原来空 catch 静默吞异常，挡位报文解析失败时无迹可循。
                // 换挡是车身联动与 360 的触发源，解析失败必须留痕才能定位。
                AppLogger.w("挡位与模式", "换挡报文解析异常，本行已弃用: " + e.getMessage());
            }
        }

        // 车型专属挡位解析委派：当前车型声明了修补逻辑则由专属 Java 文件完全接管；
        // 未声明（返回 -1）则沿用主服务基准结果。基准车型（缤越 COOL 2022）resolveGear 默认不接管，零污染。
        if (cachedPlatform != null) {
            int platformGear = cachedPlatform.resolveGear(line, gearVal, isEngineRunning());
            if (platformGear >= 0) {
                gearVal = platformGear;
            }
        }

        if (gearVal > 0) {
            handleGearSignal(gearVal);
            return;
        }

        // 4.1 解析底层 MCU 串口车身报文: 91 02 01 ... b6(四门) 与 b7(尾门) (最权威物理硬件通道！)
        if (line.contains("91 02 01") || (line.contains("91") && line.contains("02 01")) || (line.contains("mcu->mpu") && line.contains("91"))) {
            try {
                Matcher sm = SERIAL_DOOR_PATTERN.matcher(line);
                if (sm.find()) {
                    int b6 = Integer.parseInt(sm.group(1).trim(), 16);
                    int b7 = Integer.parseInt(sm.group(2).trim(), 16);

                    // 过滤机制：0x00 代表 MCU 刚启动通信通道未对齐的瞬态无效占位帧，绝对忽略！
                    // 正常四门全关为 0x55，各门开为 0x54/0x51/0x45 等，绝不可把 0x00 当成四门全开！
                    if (b6 == 0x00 && b7 == 0x00) return;

                    // b6 解析四门:
                    // bit0-1: FL主驾 (00b=开, 01b=关)
                    // bit2-3: FR副驾 (00b=开, 01b=关)
                    // bit4-5: RL左后 (00b=开, 01b=关)
                    // bit6-7: RR右后 (00b=开, 01b=关)
                    int fl = ((b6 & 0x03) == 0x00) ? 1 : 0;
                    int fr = (((b6 >> 2) & 0x03) == 0x00) ? 1 : 0;
                    int rl = (((b6 >> 4) & 0x03) == 0x00) ? 1 : 0;
                    int rr = (((b6 >> 6) & 0x03) == 0x00) ? 1 : 0;

                    // 分发给四门独立状态机
                    if (doorStateManager != null) {
                        doorStateManager.updateDoors(fl, fr, rl, rr, voiceMasterSwitch, getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
                    }

                    // 穿刺取证：每帧都打点（用于判断主通道是否真的还活着），
                    // 变化才落盘（不记心跳，省内存也不磨损闪存）
                    app.onepve.geely2022.utils.KeySignalRecorder.markDoorFrame(line);
                    app.onepve.geely2022.utils.KeySignalRecorder.record(
                            app.onepve.geely2022.utils.KeySignalRecorder.CH_DOOR,
                            "主驾=" + (fl == 1 ? "开" : "关") + " 副驾=" + (fr == 1 ? "开" : "关")
                                    + " 左后=" + (rl == 1 ? "开" : "关") + " 右后=" + (rr == 1 ? "开" : "关"));

                    // b7 解析尾门: bit0=0 开, bit0=1 关
                    int trunk = ((b7 & 0x01) == 0) ? 1 : 0;

                    // 分发给电动尾门独立状态机
                    if (trunkStateManager != null) {
                        trunkStateManager.updateTrunk(trunk, voiceMasterSwitch, getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
                    }
                    app.onepve.geely2022.utils.KeySignalRecorder.record(
                            app.onepve.geely2022.utils.KeySignalRecorder.CH_TRUNK,
                            trunk == 1 ? "尾门=开" : "尾门=关");

                    // 引擎盖（v1.8.32.12 新增）：同一帧的 b7 字节 bit2，与车门/尾门互不干扰。
                    // 实车取证：b6 只有副驾位变化期间，b7 的 bit2 由 1→0→1，正好对应开/关引擎盖。
                    app.onepve.geely2022.utils.HoodStateManager.updateFromB7(b7, voiceMasterSwitch && getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE).getBoolean("voice_gate_hood", true));

                    // 报文学习（v1.8.32.13）：车主打开学习界面时，把这一帧喂给录制器。
                    // 只读旁路，绝不回写串口；界面关着时这里是一次空转判断，零开销。
                    if (app.onepve.geely2022.utils.FrameLearningRecorder.isActive()) {
                        String raw = line.substring(sm.start());
                        if (raw.length() > 40) raw = raw.substring(0, 40);
                        app.onepve.geely2022.utils.FrameLearningRecorder.onSerialFrame(raw, b6, b7);
                    }
                    return;
                }
            } catch (Exception e) {
                AppLogger.w("车门与尾门", "解析串口车门报文异常: " + e.getMessage() + " | line=" + line);
            }
        }

        // 4.2 解析原厂 MCU/CAN 独立单门状态容灾 (MCULog:FL_DOOR_STS Open / Close 等)
        if (line.contains("_DOOR_STS") && (line.contains("MCULog") || line.contains("ECARX@ECP"))) {
            boolean isOpen = line.contains("Open") || line.contains(":1") || line.contains("=1");
            int val = isOpen ? 1 : 0;
            SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);

            if (line.contains("TRUNK_DOOR_STS") || line.contains("TAILGATE_DOOR_STS") || line.contains("BACK_DOOR_STS")) {
                if (trunkStateManager != null) {
                    trunkStateManager.updateTrunk(val, voiceMasterSwitch, prefs);
                }
            } else if (doorStateManager != null) {
                int curFL = doorStateManager.getFL();
                int curFR = doorStateManager.getFR();
                int curRL = doorStateManager.getRL();
                int curRR = doorStateManager.getRR();

                if (line.contains("FL_DOOR_STS")) curFL = val;
                else if (line.contains("FR_DOOR_STS")) curFR = val;
                else if (line.contains("RL_DOOR_STS")) curRL = val;
                else if (line.contains("RR_DOOR_STS")) curRR = val;

                doorStateManager.updateDoors(curFL, curFR, curRL, curRR, voiceMasterSwitch, prefs);
            }
            return;
        }

        // 4.1 解析驾驶模式切换信号 (严格收敛对齐 Tasker 实车验证黄金法则: 纯净收敛于 ECarXCarConfigService、AVM底盘守护与 AdaptAPI 权威常量)
        int modeVal = -1;

        // 优先 1: AVM 状态管理器底盘直出信号 (仅在模式变化跃变时参考，且不能作为阻断物理旋钮播报的基准)
        // 注意：AVM底盘守护每3秒周期性心跳广播 DriveMode1=0x12 (包含当前挡位与模式)，
        // 若在点火初期就静默建立基准，会导致车主随后正式切入该模式时被防抖丢弃！
        // 因此常规状态更新优先信赖物理旋钮与系统配置 (DirveMode / DM_FUNC_DRIVE_MODE_SELECT / AdaptAPI 570491136)
        // 核心铁律：仅信赖原厂旋钮与原生事件，绝对不可拿 MCU 0x09 车速/挡位复合帧当模式解析！
        if (line.contains("DM_FUNC_DRIVE_MODE_SELECT")) {
            try {
                Matcher m = P_COMFORT_DRIVE_MODE.matcher(line);
                if (m.find()) {
                    int dm = Integer.parseInt(m.group(1));
                    if (dm == 1) modeVal = MODE_COMFORT;
                    else if (dm == 2) modeVal = MODE_SPORT;
                    else if (dm == 3) modeVal = MODE_ECO;
                    else if (dm == 4 || dm == 6) modeVal = MODE_SMART;
                }
            } catch (Exception ignored) {}
        }
        else if (line.contains("DirveMode =") || line.contains("DirveMode=") || line.contains("DriveMode =") || line.contains("DriveMode=")) {
            try {
                Matcher m = P_DRIVE_MODE.matcher(line);
                if (m.find()) {
                    int dm = Integer.parseInt(m.group(1));
                    if (dm == 1) modeVal = MODE_COMFORT;
                    else if (dm == 2) modeVal = MODE_SPORT;
                    else if (dm == 3) modeVal = MODE_ECO;
                    else if (dm == 4 || dm == 6) modeVal = MODE_SMART;
                }
            } catch (Exception ignored) {}
        }
        // 核心铁律：坚决拔除 AVM 模块的 DriveMode1= 心跳兜底！
        // 亿咖通原厂 ecarx_avm_state 每 3 秒周期性广播一次 'DriveMode1=0x12 Gear_position=GEAR_DRIVE'。
        // 其高 4 位 0x1 永远恒定代表 Comfort(舒适)，这只是 360 环视模块内部的默认透传占位符，
        // 根本不是当前底盘真实的驾驶模式！一旦兜底该信号，会导致只要车辆点火，就会被误判并反复播报为舒适模式。

        if (modeVal > 0) {
            handleDriveModeSignal(modeVal);
            return;
        }

        // 4.9 解析点火/电源状态 (PEPS_PowerMode / KEY_STATE / ENGINE_STATE / AP_POWER_BOOTUP_REASON)
        int keyVal = parsePowerStateLine(line);
        if (keyVal >= 0) {
            handlePowerState(keyVal, line);
            return;
        }

        // 5. 解析 CAN 数据: parseCanData
        if (line.contains("parseCanData")) {
            try {
                Matcher m = CAN_PATTERN.matcher(line);
                if (m.find()) {
                    String key = m.group(1).trim();
                    int val = Integer.parseInt(m.group(2).trim());
                    handleCanSignal(key, val);
                }
            } catch (Exception ignored) {}
        }

        // 5.1 解析 ga10 / E02 架构转向灯报文 (paramVehicleTurnLight ... turnLight=1/2/0)
        // 权威硬件驱动输出，只在打灯(1/2)与回正(0)时跳变；严禁监听 ecarx_avm_state 的常驻心跳 Vehicle_TurnLight 防秒退
        if (enableTurnSignal360 && line.contains("turnLight=")) {
            try {
                Matcher m = P_TURN_LIGHT.matcher(line);
                if (m.find()) {
                    int turnVal = Integer.parseInt(m.group(1));
                    handleTurnSignalState(turnVal);
                }
            } catch (Exception ignored) {}
        }

        // 5.2 解析原厂 360 画面启闭真实状态 (ecarx_avm_SocketCommand: sendSocketMsg: camera_state: 1/0)
        if (line.contains("camera_state:")) {
            try {
                Matcher mCam = P_AVM_SOCKET_CAM.matcher(line);
                if (mCam.find()) {
                    int camState = Integer.parseInt(mCam.group(1));
                    boolean showing = (camState == 1);
                    if (showing != isAvmCameraShowing) {
                        isAvmCameraShowing = showing;
                        AppLogger.i("车身联动", "【原厂环视】360 画面真实状态跃变: " + (showing ? "已在前台显示" : "已退出/关闭"));
                    }
                }
            } catch (Exception ignored) {}
        }

        // 5.3 监控原车硬件功放静音与推流状态 (goc / MT8666 音频 DSP: a2dp_player_unmute & setvol)
        if (line.contains("a2dp_player_") || line.contains("MT8666 a2dp_player_setvol")) {
            try {
                if (line.contains("a2dp_player_unmute")) {
                    if (lastReportedDspMute) {
                        lastReportedDspMute = false;
                        AppLogger.i("音频与蓝牙", "【原车DSP】底层 A2DP 功放解除静音，通道放音就绪");
                    }
                } else if (line.contains("setvol")) {
                    Matcher mVol = P_GOC_A2DP_VOL.matcher(line);
                    if (mVol.find()) {
                        String volStr = mVol.group(1);
                        if (!volStr.equals(lastReportedDspVol)) {
                            lastReportedDspVol = volStr;
                            AppLogger.i("音频与蓝牙", "【原车DSP】硬件音量当前置为: " + volStr);
                        }
                    }
                }
            } catch (Exception ignored) {}
        }

        // 6. 解析 12V 蓄电池物理电压报文 (ecarx_core_server: vehicledata----callbacks---mModelBatteryVolt = 125)
        if (line.contains("mModelBatteryVolt =")) {
            try {
                int idx = line.indexOf("mModelBatteryVolt =");
                if (idx != -1) {
                    String sub = line.substring(idx + 19).trim();
                    // 【2026-12-07 补防线】原实现只认数字、遇到非数字就停，
                    //   若报文出现负号（如 -125）会被丢掉符号，解析成 +12.5V 假正常值。
                    //   实车报文恒为正数，当前无影响；此处遇到负号直接丢弃整条报文，
                    //   避免脏值污染 latestBatteryVoltage 导致熄火判断出错。
                    if (sub.startsWith("-")) {
                        AppLogger.w("车身联动", "【电瓶电压】报文为负数，已丢弃: " + sub);
                    } else {
                    StringBuilder num = new StringBuilder();
                    for (int i = 0; i < sub.length(); i++) {
                        char c = sub.charAt(i);
                        if (Character.isDigit(c)) num.append(c);
                        else if (num.length() > 0) break;
                    }
                    if (num.length() > 0) {
                        int rawVolt = Integer.parseInt(num.toString());
                        // 12V 蓄电池车规真实数值判定 (有效区间 9.0V ~ 16.5V):
                        // ecarx_core_server 原始为十进制 10 倍 (如 124 -> 12.4V, 136 -> 13.6V)
                        // 若为毫伏级 (如 12400mV -> 12.4V)
                        float volt = -1.0f;
                        if (rawVolt >= 90 && rawVolt <= 165) {
                            volt = rawVolt / 10.0f;
                        } else if (rawVolt >= 900 && rawVolt <= 1650) {
                            volt = rawVolt / 100.0f;
                        } else if (rawVolt >= 9000 && rawVolt <= 16500) {
                            volt = rawVolt / 1000.0f;
                        } else if (rawVolt >= 9 && rawVolt <= 16) {
                            // 整数伏报文（如 13 表示 13V）：
                            // 【2026-12-07】电瓶显示功能已整体移除，此档仅影响后台电压值，
                            //   而该值仍被 isEngineRunning() / isDrivingModeAllowed() 用于熄火判断，
                            //   所以四档解析全部保留，只是再无任何界面读取它。
                            volt = rawVolt;
                        }

                        // 只有在 9.0V ~ 16.5V 车规安全范围内才更新内存（纯内存流转，零高频磁盘擦写）
                        if (volt >= 9.0f && volt <= 16.5f) {
                            latestBatteryVoltage = volt;

                            if (Math.abs(volt - lastSavedBatteryVoltage) >= 0.2f) {
                                lastSavedBatteryVoltage = volt;
                                getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE)
                                        .edit().putFloat("vehicle_real_battery_volt", volt).commit(); // 铁律：防掉电丢失，禁用 apply
                            }
                        }
                    }
                    } // 【2026-12-07】负号丢弃分支的 else 闭合
                }
            } catch (Exception ignored) {}
        }

        // 6.1 解析原厂油量报文 (ecarx_core_server: mModelFuel = xx 或 0x11600407 / FUEL_LEVEL)
        if (line.contains("mModelFuel =") || line.contains("mModelFuel=") || line.contains("0x11600407")) {
            try {
                int fuelIdx = line.indexOf("mModelFuel");
                if (fuelIdx != -1) {
                    int eqIdx = line.indexOf("=", fuelIdx);
                    if (eqIdx != -1) {
                        String sub = line.substring(eqIdx + 1).trim();
                        StringBuilder num = new StringBuilder();
                        for (int i = 0; i < sub.length(); i++) {
                            char c = sub.charAt(i);
                            if (Character.isDigit(c)) num.append(c);
                            else if (num.length() > 0) break;
                        }
                        if (num.length() > 0) {
                            int fuelVal = Integer.parseInt(num.toString());
                            handleFuelLevelSignal(fuelVal);
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
    }

    /**
     * 判定整车是否处于真正点火启动/行车就绪状态
     */
    public boolean isEngineRunning() {
        if (currentSpeedKmH > 5) return true; // 车速大于5km/h是行驶的绝对证据，绝不因未收到点火报文而判定熄火
        if (lastPowerMode == 0) return false;
        if (currentSpeedKmH > 0) return true;
        if (latestBatteryVoltage >= 13.2f) return true;
        if (lastPowerMode == 1 || lastKeyState == 2) return true;
        if (latestBatteryVoltage > 0 && latestBatteryVoltage < 12.8f && currentSpeedKmH == 0) return false;
        return true;
    }

    /**
     * 对外公开的车速信号注入入口（供 HAL 平台驱动或其它平台适配器调用）
     */
    public void handleSpeedSignal(final int speed) {
        currentSpeedKmH = speed;
        onSpeedUpdated(speed);
        // 关键信号取证：车速按"整 5km/h 档位 + 0/非0 翻转"记录（车主决策 1 选 A）。
        // 不原样记整数车速：跟车时 0→1→0 反复跳会把 260 条通道刷满，翻日志时反而找不到车门。
        int bucket = (speed <= 0) ? 0 : ((speed + 4) / 5) * 5;
        if (bucket != lastSpeedBucketForRecord) {
            lastSpeedBucketForRecord = bucket;
            app.onepve.geely2022.utils.KeySignalRecorder.record(
                    app.onepve.geely2022.utils.KeySignalRecorder.CH_SPEED,
                    bucket == 0 ? "车速=0(静止)" : ("车速≈" + bucket + "km/h"));
        }
    }

    /** 车速取证分档的上一次档位（整 5km/h 一档，避免高频刷屏） */
    private int lastSpeedBucketForRecord = -1;

    /**
     * 挡位中文名：直接复用 GearStateMachine 的既有编码口径（2/17/18=D、3/19=N、
     * 4/20=R、5/21=P、6/7/22=S），绝不另起一套映射，避免两处口径漂移。
     */
    private static String gearName(int gear) {
        switch (gear) {
            case 2: case 17: case 18: return "D挡(前进)";
            case 3: case 19: return "N挡(空挡)";
            case 4: case 20: return "R挡(倒车)";
            case 5: case 21: return "P挡(驻车)";
            case 6: case 7: case 22: return "S挡(运动)";
            default: return "未知(" + gear + ")";
        }
    }

    public void handleGearSignal(final int gear) {
        if (gearStateMachine == null) return;

        // 核心铁律：熄火下电与等红绿灯自动启停精准物理隔离！
        // 1. 真正熄火判定：lastPowerMode == 0 或 引擎已关闭且车速为0
        //    此时底盘 PDC/SensorModule 会以 500ms 周期性轮询 TCU 挡位 (上报 0x00200230 等)，
        //    绝对严禁调用 resetState() 将 lastGearPos 归零为 -1，绝对严禁对轮询心跳发声！
        boolean isReallyShutDown = (lastPowerMode == 0 || (!isEngineRunning() && currentSpeedKmH == 0));
        if (isReallyShutDown) {
            // 熄火停在 P 挡时，仅静默维持 P 挡基准，拦截所有非 P 挡误报与轮询心跳，彻底根除死循环！
            if (gear == 5) {
                gearStateMachine.updateGear(5, false, getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
            }
            return;
        }

        // 2. 正常行车工况 (包括等红绿灯发动机自动启停)：
        //    保持状态机状态记忆，放行真实换挡跃变与语音播报！
        gearStateMachine.updateGear(gear, voiceMasterSwitch, getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
        // 关键信号取证：挡位变化（只记变化，同值 1.2 秒内去重，不给闪存添压力）
        app.onepve.geely2022.utils.KeySignalRecorder.record(
                app.onepve.geely2022.utils.KeySignalRecorder.CH_GEAR,
                "挡位=" + gearName(gear) + "(raw=" + gear + ")");

        if (gear == 5) {
            currentSpeedKmH = 0; // 挂入 P 挡驻车时车速立即强制归零，防止残留蠕行车速外溢
            snapshotFuelStateOnStop("挂入P挡驻车");
            // 挂入 P 挡驻车：若主驾车门当前已处于开启状态，协同重置行程
            if (currentDoorFL == 1) {
                resetTripSpeedAutoplay("挂入P挡且主驾门已开启");
            } else {
                // 停车挂入 P 挡停稳，重置单次行程自启锁，方便下次起步重新自启
                resetTripSpeedAutoplay("挂入P挡驻车停稳");
            }
        }

        // D挡起步联动 360 严格单次跃变状态机：切入D挡仅触发1次，锁死不循环调起；切出D挡重新武装
        if (gear == 2 || gear == 4) {
            // 起步离场终审：挂入前进挡 D 或倒挡 R 离开加油枪位时触发终审校准闭环！
            finalizeRefuelOnDriveAway("起步挂挡离开(D/R挡终审)");
            if (gear == 2 && gearD360Armed) {
                gearD360Armed = false; // 触发后立即闭锁，车主手动退出360绝不反复调起！
                boolean gearD360 = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE)
                        .getBoolean("vehicle_gear_d_360_enabled", true);
                if (gearD360 && currentSpeedKmH <= 30) {
                    AppLogger.i("车身联动", "【D挡起步联动360】挂入前进挡 D，秒级唤起 360 全景盲区影像 (单次跃变闭环)");
                    open360Camera();
                }
            }
        } else if (gear >= 3 && gear <= 7) {
            // 只要不是 D 挡 (P/R/N/S)，重新恢复武装状态，等待下一次起步切入 D 挡
            gearD360Armed = true;
        }
    }

    /**
     * 判定整车当前是否处于允许切换驾驶模式的工况
     * 熄火下电、钥匙关/ACC(熄火只开车机听歌)、驻车未启动等状态下，物理旋钮被吉利底层锁定，任何日志均为假信号，绝对静默！
     */
    private boolean isDrivingModeAllowed() {
        if (lastPowerMode == 0) return false;
        if (lastKeyState == 0 || lastKeyState == 1) return false; // 0=关, 1=ACC (熄火只开车机听歌)
        if (lastEngineState == 0 && currentSpeedKmH == 0 && lastGearPos == 5) return false; // 发动机明确停止且零车速且在P挡
        if (currentSpeedKmH > 0) return true; // 行驶中，必然处于运转工况
        if (lastGearPos == 2 || lastGearPos == 3 || lastGearPos == 4) return true; // 挂入行车挡位(D/N/R)，必然处于驾驶工况(消除等红灯自动启停哑巴窗口)
        if (latestBatteryVoltage >= 13.0f) return true; // 发电机在充电，引擎必转（与isEngineRunning阈值统一）
        if (lastEngineState == 3 || lastEngineState == 2) return true; // 发动机明确处于运行状态
        if (lastPowerMode == 1 && (lastKeyState == 2 || lastKeyState == 3)) return true; // 整车处于 ON/START 行车就绪状态（消除初始冷启动电压爬升期的哑巴窗口）
        // 蓄电池自然静置电压 (<13.0V) 且零车速且在P挡：属于熄火未点火驻车状态，旋钮无法切换模式，一律静默
        return false;
    }

    /**
     * 处理驾驶模式切换状态 (智能有人感知状态机：默认智能模式静默，手动切出智能模式后激活全量播报，切回智能模式播报后置0归位)
     * 模式枚举: MODE_COMFORT=1, MODE_SPORT=2, MODE_ECO=3, MODE_SMART=4 (全局解耦，零错位)
     */
    private void handleDriveModeSignal(int mode) {
        if (!isDrivingModeAllowed()) {
            // 明确熄火/未启动/ACC状态：仅静默确立/跟踪当前模式基准，绝对静音，严禁清除基准导致误播
            if (driveModeManager != null) {
                driveModeManager.updateDriveMode(mode, false, getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
            }
            return;
        }
        if (driveModeManager != null) {
            driveModeManager.updateDriveMode(mode, voiceMasterSwitch, getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
        }
    }

    private void handleCanSignal(String key, int val) {
        // 四门状态监听 (Tasker 核心源: BCM_*DoorAjarStatus, data=1 开 / 0 关)
        if ("BCM_FrontLeftDoorAjarStatus".equals(key)) {
            if (doorStateManager != null) {
                doorStateManager.updateDoors(val, -1, -1, -1, voiceMasterSwitch, getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
            }
        } else if ("BCM_FrontRightDoorAjarStatus".equals(key)) {
            if (doorStateManager != null) {
                doorStateManager.updateDoors(-1, val, -1, -1, voiceMasterSwitch, getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
            }
        } else if ("BCM_RearLeftDoorAjarStatus".equals(key)) {
            if (doorStateManager != null) {
                doorStateManager.updateDoors(-1, -1, val, -1, voiceMasterSwitch, getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
            }
        } else if ("BCM_RearRightDoorAjarStatus".equals(key)) {
            if (doorStateManager != null) {
                doorStateManager.updateDoors(-1, -1, -1, val, voiceMasterSwitch, getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE));
            }
        }

        // 油箱剩余百分比/升数 (Tasker/CAN 常见键: IPK_FuelLevel, BCM_FuelLevel, RemainingFuel)
        if ("IPK_FuelLevel".equalsIgnoreCase(key) || "BCM_FuelLevel".equalsIgnoreCase(key) || "RemainingFuel".equalsIgnoreCase(key) || "FuelLevel".equalsIgnoreCase(key)) {
            handleFuelLevelSignal(val);
        }

        // 大灯/小灯联动高德日夜模式 (BCM_PositionLightSts: 1=开启, 0=关闭)
        if ("BCM_PositionLightSts".equals(key)) {
            handleHeadlightNavNight(val);
        }

        // 电源模式/熄火检测
        if ("PEPS_PowerMode".equals(key)) {
            if (val == 0) {
                // 车辆熄火/下电 -> 状态机强制归零，杜绝下次点火误报
                if (gearStateMachine != null) gearStateMachine.resetState();
                if (driveModeManager != null) driveModeManager.resetState();
                if (doorStateManager != null) doorStateManager.resetState();
                isTurnSignal360Active = false;
                lastHeadlightSts = -1;
            }
            lastPowerMode = val;
        }

        // 转向灯联动 360 (TCM_Req_TurnIndicationAct: 1=左转, 2=右转, 0=回正/复位)
        if ("TCM_Req_TurnIndicationAct".equals(key)) {
            handleTurnSignalState(val);
        }
    }

    /**
     * 转向灯联动 360 核心处理逻辑
     * @param turnLight 1=左转, 2=右转, 0=回正/复位
     */
    private void handleTurnSignalState(int turnLight) {
        if (!enableTurnSignal360) return;
        // 1=左转, 2=右转
        if (turnLight == 1 || turnLight == 2) {
            // 倒车 R 挡 (4) 时避让原厂倒车影像，不打扰
            if (lastGearPos == 4) return;
            // 吉利原厂 360 车速限制：车速大于 30km/h 无法唤起全景（会弹超速警告弹窗），直接拦截防打扰
            if (currentSpeedKmH > 30) {
                AppLogger.i("车身联动", "【转向灯联动360】车速 " + currentSpeedKmH + " km/h > 30km/h，拦截调起避免超速打扰");
                return;
            }
            if (!isTurnSignal360Active) {
                isTurnSignal360Active = true;
                open360Camera();
                AppLogger.i("车身联动", "【转向灯联动360】检测到" + (turnLight == 1 ? "左" : "右") + "转向灯开启 (车速 " + currentSpeedKmH + " km/h <= 30)，唤起 360 全景影像");
            }
        } else if (turnLight == 0) {
            if (isTurnSignal360Active) {
                isTurnSignal360Active = false;
                SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                boolean autoExit = PrefUtils.getBoolean(prefs, "vehicle_turn_signal_360_auto_exit", true);
                if (autoExit) {
                    close360Camera();
                    AppLogger.i("车身联动", "【转向灯联动360】检测到转向灯回正关闭，自动退出 360 全景影像");
                } else {
                    AppLogger.i("车身联动", "【转向灯联动360】检测到转向灯回正，已设置保持 360 界面不自动退出");
                }
            }
        }
    }

    /**
     * 从 logcat 行解析电源/点火状态。
     * 返回：-1 = 未匹配；0 = 关/熄火；1 = ACC；2 = ON；3 = 引擎运行；
     *      100 + bootReason = AP_POWER_BOOTUP_REASON。
     */
    private int parsePowerStateLine(String line) {
        if (line == null) return -1;
        String l = line.toLowerCase();
        try {
            if (l.contains("onaccoff") || l.contains("on_acc_off") || (l.contains("fuelconsumptionservice") && l.contains("accoff"))) {
                return 0; // Tasker实车验证: FuelConsumptionServiceImpl onAccOff -> 车辆熄火下电
            }
            if (l.contains("peps_powermode")) {
                Matcher m = P_PEPS_POWERMODE.matcher(l);
                if (m.find()) return Integer.parseInt(m.group(1));
            }
            if (l.contains("info_id_vpowerinfo_key_state") || l.contains("key_state")) {
                // 优先匹配真实 SensorModule 格式：funValue(0x00200105)，低字节=状态
                // 日志实测：0x002001xx，高位固定，低字节: 0x00=OFF 0x01=ACC 0x05=ON/点火就绪
                Matcher mFun = java.util.regex.Pattern
                    .compile("funvalue\\(0x([0-9a-f]{6,8})\\)")
                    .matcher(l);
                if (mFun.find()) {
                    int raw = (int) Long.parseLong(mFun.group(1), 16);
                    int low = raw & 0xFF;
                    // 吉利缤越COOL (SX11-A3) 车机真实 SensorModule/FaceIdService 电源协议：
                    // 0x00200105 = ON (点火行驶中)
                    // 0x00200104 = ACC (仅通电)
                    // 0x00200103 / 0x00200100 = OFF (熄火下电)
                    if (low == 0x05 || low == 0x06) return 2; // ON 点火就绪
                    if (low == 0x04 || low == 0x01) return 1; // ACC 通电
                    if (low == 0x03 || low == 0x00) return 0; // OFF 熄火下电
                    return (low > 0x04) ? 2 : 0;
                }
                // 兜底：直接裸数字格式（如 key_state=2）
                Matcher m = P_KEY_STATE.matcher(l);
                if (m.find()) {
                    int raw = Integer.parseInt(m.group(1), 16);
                    int low = raw & 0xFF;
                    if (low == 0x05 || low == 2) return 2; // ON 点火就绪
                    if (low == 0x04 || low == 0x02 || low == 1) return 1; // ACC 通电
                    if (low == 0x03 || low == 0) return 0; // 熄火下电
                    return low;
                }
            }
            if (l.contains("info_id_vpowerinfo_engine_state") || l.contains("engine_state")) {
                Matcher m = P_ENGINE_STATE.matcher(l);
                if (m.find()) return Integer.parseInt(m.group(1));
            }
            if (l.contains("ap_power_bootup_reason")) {
                Matcher m = P_BOOTUP_REASON.matcher(l);
                if (m.find()) return 100 + Integer.parseInt(m.group(1));
            }
        } catch (Exception ignored) {}
        return -1;
    }

    private void handlePowerState(int val, String rawLine) {
        if (val >= 100) {
            int bootReason = val - 100;
            AppLogger.i("电源与系统", "AP 冷启动原因=" + bootReason + " | " + rawLine.trim());
            if (bootReason == 0 || bootReason == 1) {
                // 用户上电或解锁 -> 默认认为主驾将登车，座椅状态机准备
                doorStateManager.markDriverMayEnter();
                // QQ 音乐解锁即预载同款：解锁/上电瞬间提前预热 TTS，点火后首条语音秒出
                if (voicePlayer != null) voicePlayer.ensureTtsReady();
                // 铁律：蓝牙靠近唤醒/解锁绝不等于发动机点火，绝对严禁标记 lastPowerMode = 1，防止车外空响！
            }
            return;
        }

        // KEY_STATE: 0=关 1=ACC 2=ON (原厂funValue=0x00200105末尾0x05解析为2，表示点火就绪)
        if (rawLine.toLowerCase().contains("info_id_vpowerinfo_key_state") || (rawLine.toLowerCase().contains("key_state") && (rawLine.toLowerCase().contains("power") || rawLine.toLowerCase().contains("peps")))) {
            int prevKey = lastKeyState;
            lastKeyState = val;
            // 关键信号取证：钥匙位跃变（ACC/ON/OFF 是上下电判定的独立真源）
            if (prevKey != val) {
                app.onepve.geely2022.utils.KeySignalRecorder.record(
                        app.onepve.geely2022.utils.KeySignalRecorder.CH_POWER,
                        "钥匙位=" + (val == 0 ? "OFF" : val == 1 ? "ACC" : val == 2 ? "ON" : String.valueOf(val))
                        + "(原" + prevKey + ") 电源模式=" + lastPowerMode);
            }
            if (val == 2) {
                lastPowerMode = 1; // 钥匙 ON -> 点火就绪
                // 预设门控: KEY ON 只是就绪，不喂发动机边沿 (仅上升沿防抖触发单次预热，绝不每秒循环轰炸)
                if (prevKey != 2) {
                    doorStateManager.markDriverInside();
                    doorStateManager.establishCurrentAsBaseline();
                    AppLogger.i("电源与系统", "钥匙 ON (key=2) -> 点火启动就绪 (尊重车速阈值，绝不提前起播)");
                }
            } else if (val == 0) {
                if (prevKey != 0) {
                    // 仅在由非0状态变为0（状态跃变）时处理下电，彻底抑制行车中反复收到 key=0 释放报文的刷屏
                    if (currentSpeedKmH == 0 || (gearStateMachine != null && gearStateMachine.getGear() == 5)) {
                        lastPowerMode = 0;
                        AppLogger.i("电源与系统", "检测到钥匙 OFF (key=0)，确认下电熄火");
                        resetAllStateMachines();
                    } else if (latestBatteryVoltage < 13.0f) {
                        lastPowerMode = 0;
                        resetAllStateMachines();
                    }
                }
            }
        }
        // ENGINE_STATE: 0=停止 1=启动中 2=停止中 3=运行
        if (rawLine.toLowerCase().contains("engine_state") || rawLine.toLowerCase().contains("info_id_vpowerinfo_engine_state")) {
            int prevEngine = lastEngineState;
            lastEngineState = val;
            // 关键信号取证：发动机启停跃变（自动启停与真熄火必须分得清）
            if (prevEngine != val) {
                app.onepve.geely2022.utils.KeySignalRecorder.record(
                        app.onepve.geely2022.utils.KeySignalRecorder.CH_POWER,
                        "发动机=" + (val == 0 ? "停止" : val == 1 ? "启动中" : val == 2 ? "停止中" : val == 3 ? "运行" : String.valueOf(val))
                        + "(原" + prevEngine + ") 电源模式=" + lastPowerMode + " 车速=" + currentSpeedKmH);
            }
            if (val == 3) {
                lastPowerMode = 1;
                if (prevEngine != 3) {
                    doorStateManager.markDriverInside();
                    doorStateManager.establishCurrentAsBaseline();
                }
            } else if (val == 0) {
                // 引擎停止不一定熄火，等待 PEPS_PowerMode=0 或 KEY_STATE=0
            }
        }
        // PEPS_PowerMode
        if (rawLine.toLowerCase().contains("peps_powermode")) {
            int prevPowerMode = lastPowerMode;
            lastPowerMode = val;
            // 关键信号取证：电源模式跃变（熄火/下电/自动启停判定的真源，车规关键）。
            // 只在真正跃变时记一条，不跟 MCU 每秒心跳走，避免刷满通道。
            if (prevPowerMode != val) {
                app.onepve.geely2022.utils.KeySignalRecorder.record(
                        app.onepve.geely2022.utils.KeySignalRecorder.CH_POWER,
                        "电源模式=" + val + "(原" + prevPowerMode + ")"
                        + " 钥匙=" + lastKeyState + " 发动机=" + lastEngineState
                        + " 电压=" + latestBatteryVoltage + "V");
            }
            if (val > 0) {
                if (prevPowerMode <= 0) {
                    doorStateManager.markDriverInside();
                    doorStateManager.establishCurrentAsBaseline();
                }
            } else if (prevPowerMode != 0) {
                resetAllStateMachines();
            }
        }

        // 仅在「电源聚合状态真正发生变化」时写一条，彻底杜绝熄火后 MCU 心跳每秒刷同一条
        String aggregate = "key=" + lastKeyState + " engine=" + lastEngineState + " powerMode=" + lastPowerMode;
        if (!aggregate.equals(lastPowerStateAggregate)) {
            lastPowerStateAggregate = aggregate;
            AppLogger.i("电源与系统", aggregate);
        }
    }

    private void resetAllStateMachines() {
        if (gearStateMachine != null) gearStateMachine.resetState();
        if (driveModeManager != null) driveModeManager.resetState();
        if (doorStateManager != null) doorStateManager.resetState();
        // 下电熄火重置单次行程自启锁，保证下次上电点火起步能重新触发车速达标自启
        speedAutoplayTriggeredInTrip = false;
        speedCustomActionTriggeredInTrip = false;
    }

    private void open360Camera() {
        if (isAvmCameraShowing) {
            AppLogger.i("车身联动", "原厂 360 画面已在前台显示，跳过重复调起防闪屏");
            return;
        }
        try {
            String targetPkg = "ecarx.camera.calibration";
            Intent intent = getPackageManager().getLaunchIntentForPackage(targetPkg);
            if (intent == null) {
                String[] candidates = new String[]{
                        "com.geely.pnd.avm",
                        "com.ecarx.avm",
                        "com.android.car.avm",
                        "com.jsbd.avm"
                };
                for (String c : candidates) {
                    Intent ci = getPackageManager().getLaunchIntentForPackage(c);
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
            startActivity(intent);
            AppLogger.i("车身联动", "已成功下发指令唤起 360 全景环视界面 (" + targetPkg + ")");
        } catch (Exception e) {
            Log.w(TAG, "Failed to launch 360: " + e.getMessage());
            AppLogger.w("车身联动", "唤起 360 失败: " + e.getMessage());
        }
    }

    private void close360Camera() {
        try {
            Intent closeIntent = new Intent("ecarx.intent.broadcast.action.ECARX_VR_APP_CLOSE");
            closeIntent.setData(Uri.parse("ecarx://vr.com/360全景"));
            closeIntent.setPackage("ecarx.camera.calibration");
            sendBroadcast(closeIntent);

            Intent closeIntentGlobal = new Intent("ecarx.intent.broadcast.action.ECARX_VR_APP_CLOSE");
            closeIntentGlobal.setData(Uri.parse("ecarx://vr.com/360全景"));
            sendBroadcast(closeIntentGlobal);

            AppLogger.i("车身联动", "已下发指令退出 360 全景界面");
        } catch (Exception e) {
            Log.w(TAG, "Failed to close 360: " + e.getMessage());
            AppLogger.w("车身联动", "退出 360 失败: " + e.getMessage());
        }
    }

    @Override
    public void onDestroy() {
        // 【M5/L5 修正】清理必须全部在 super.onDestroy() 之前完成。
        // 原来 super 第一行就调，清理全在其后，销毁后仍会触发播报与车身动作。
        // 第一步：先立停机旗标，让 logcat 读线程与各回调立刻知道服务已死。
        isRunning = false;
        instance = null;

        // 第二步：清空主线程所有未到期的延时任务（20s 预热、40s 心跳、8s HAL 超时、
        // 音乐延时自启）。不清的话，它们会在服务销毁后继续执行并拉起音乐、唤起 360。
        mainHandler.removeCallbacksAndMessages(null);
        cancelPendingMusicRetries("服务销毁");

        // 第三步：各状态机撤销已投递的防抖任务并归零，同时摘掉播放器引用。
        // 摘引用是双保险：即使某个延时任务漏网，播报也因播放器为空而静默作废。
        if (gearStateMachine != null) {
            gearStateMachine.resetState();
            gearStateMachine.setVoicePlayer(null);
        }
        if (driveModeManager != null) {
            driveModeManager.resetState();
            driveModeManager.setVoicePlayer(null);
        }
        if (doorStateManager != null) {
            doorStateManager.resetState();
            doorStateManager.setVoicePlayer(null);
        }
        if (trunkStateManager != null) {
            trunkStateManager.setVoicePlayer(null);
        }
        // 第四步：掐灭正在播的语音，绝不让它播完。
        if (voicePlayer != null) {
            try {
                voicePlayer.stopCurrentVoice();
            } catch (Throwable ignored) {}
        }

        snapshotFuelStateOnStop("服务销毁onDestroy");
        if (powerReceiver != null) {
            try {
                unregisterReceiver(powerReceiver);
            } catch (Exception ignored) {}
            powerReceiver = null;
        }
        if (logcatProcess != null) {
            try {
                logcatProcess.destroy();
            } catch (Exception ignored) {}
            logcatProcess = null;
        }
        if (logcatThread != null) {
            logcatThread.interrupt();
            logcatThread = null;
        }
        if (ecarxKeyReceiver != null) {
            try {
                unregisterReceiver(ecarxKeyReceiver);
            } catch (Exception ignored) {}
            ecarxKeyReceiver = null;
        }
        // RAII 闭环：方控兜底通道随服务一起注销，绝不把 CarService 回调漏在系统里
        deactivateWheelHalFallback();
        try {
            VehiclePlatformFactory.getPlatform(this).getSensorAdapter(this).stopListening();
        } catch (Throwable ignored) {}
        try {
            IdleScreensaverManager.stop();
        } catch (Throwable ignored) {}
        try {
            EasMediaBridge.getInstance(this).releaseEasRegistration();
        } catch (Throwable ignored) {}
        // 【L6 修正】撤掉常驻前台通知，否则通知栏会一直挂着一条已经死掉的服务的通知。
        try {
            stopForeground(true);
        } catch (Throwable ignored) {}
        Log.i(TAG, "VehicleAutomationService stopped");
        // 清理全部完成后再交还系统。
        super.onDestroy();
    }


    // ==========================================
    // 车速与门控自动化中枢 (单次行程防抖闭环)
    // ==========================================
    private volatile boolean speedAutoplayTriggeredInTrip = false; // 单次行程车速自启锁：触发一次后永久闭锁，绝不重复触发
    private volatile boolean speedCustomActionTriggeredInTrip = false; // 单次行程自定义动作锁
    private final List<Runnable> pendingMusicRetryRunnables = new ArrayList<>(); // 音乐起播阶梯重试队列 (30s/60s/90s)
    private boolean gearD360Armed = false; // D挡起步360单次跃变武装锁 (初始闭锁，必须离开D挡切入非D挡后才武装，杜绝启动首包误调起)
    // 前门开启「单次跃变」闩锁：门开着期间 CAN 报文会持续高频重复上报 data=1，
    // 必须只在 关 ➔ 开 物理跃变的那一刻执行一次门控暂停，杜绝反复下发暂停指令与日志刷屏。
    private volatile boolean frontLeftDoorOpenLatched = false;
    private volatile boolean frontRightDoorOpenLatched = false;

    private void onSpeedUpdated(int speed) {
        currentSpeedKmH = speed;
        if (currentSpeedKmH == 0) {
            snapshotFuelStateOnStop("车速归零停稳");
        }
        processVehicleSpeedAutomation(currentSpeedKmH);
    }

    private void processVehicleSpeedAutomation(int speed) {
        SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);

        // 核心铁律门禁：仅允许在前进挡(D挡/2 或 S挡/6/7)触发前进车速多媒体自启与自定义动作！
        // 挂入驻车挡(P挡/5)、倒车挡(R挡/4)或空挡(N挡/3)期间，执行实车状态二次校验与门禁动态自愈：
        int currentGear = (gearStateMachine != null) ? gearStateMachine.getGear() : lastGearPos;
        if (currentGear != 2 && currentGear != 6 && currentGear != 7) {
            // 撞上门禁 ➔ 启动实车物理状态二次校验与动态纠偏机制：
            // 物理铁律：车辆时速已稳步提升 (speed >= 15km/h)，在物理上绝不可能处于 P 挡驻车状态！
            // 此场景通常发生在冷启动起步前已挂入 D 挡，或车机开机启动期间漏收/未触发换挡瞬态报文。
            if (speed >= 15 && currentGear != 4) {
                // 非明确倒车挡 (R挡/4)，且物理车速已达前进合理速度：判定挡位仍维持开机未刷新的陈旧缓存
                AppLogger.i("车身联动", "【门禁动态复核】车速已达 " + speed + "km/h，挡位缓存异常维持【" + currentGear + "】，启动自愈纠偏放行前进自启");
                if (gearStateMachine != null) {
                    gearStateMachine.updateGear(2, false, prefs); // 静默校正为前进挡基准
                }
                lastGearPos = 2;
                currentGear = 2;
            } else {
                return;
            }
        }

        // 核心铁律：严禁在车速回落 (<=5km/h) 时重新武装或重置手动暂停标记！
        // 等红绿灯、拥堵跟车、踩刹车停稳均属行车中途，绝不视为全新行程。

        // 1. 车速智能自启多媒体 (严格单次行程触发一次，100%尊重车主手动暂停)
        boolean autoplayEnabled = prefs.getBoolean("vehicle_speed_autoplay_enabled", true);
        boolean userManuallyPaused = prefs.getBoolean("user_manually_paused_media", false);
        if (autoplayEnabled && !speedAutoplayTriggeredInTrip && !userManuallyPaused && isEngineRunning()) {
            int threshold = prefs.getInt("vehicle_speed_autoplay_threshold", 20);
            if (speed >= threshold) {
                speedAutoplayTriggeredInTrip = true; // 严格单次行程达标即刻闭锁，杜绝后台冷态时高频疯狂拉活与狂发广播
                final String targetPkg = getDefaultAutoplayPkg();
                final boolean fullscreen = prefs.getBoolean("vehicle_speed_autoplay_fullscreen", false);

                long uptime = android.os.SystemClock.elapsedRealtime();
                // 车机开机预热延时保护：若系统开机未满 22 秒，第三方媒体应用与音频通路尚未初始化完成，智能延时 6~8 秒平滑拉起
                long bootWarmupDelay = 0L;
                if (uptime < 22000L) {
                    bootWarmupDelay = Math.min(8000L, Math.max(5000L, 22000L - uptime));
                }

                if (bootWarmupDelay > 0) {
                    AppLogger.i("车身联动", "【车速自启多媒体】单次行程首次达标 " + threshold + "km/h，系统开机仅 " + (uptime / 1000) + "s，智能延时 " + (bootWarmupDelay / 1000) + "s 待车机与播放器完全就绪后拉起: " + targetPkg);
                    mainHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            triggerMusicAutoplay(targetPkg, fullscreen);
                        }
                    }, bootWarmupDelay);
                } else {
                    AppLogger.i("车身联动", "【车速自启多媒体】单次行程首次达标 " + threshold + "km/h，拉起音源并闭锁: " + targetPkg);
                    triggerMusicAutoplay(targetPkg, fullscreen);
                }
            }
        }

        // 2. 车速达标自定义动作与唤起应用 (满足车主任意设定车速与打开指定软件/360)
        boolean customActionEnabled = prefs.getBoolean("vehicle_speed_custom_action_enabled", false);
        if (customActionEnabled && !speedCustomActionTriggeredInTrip && isEngineRunning()) {
            int customThreshold = prefs.getInt("vehicle_speed_custom_action_threshold", 40);
            if (speed >= customThreshold) {
                speedCustomActionTriggeredInTrip = true; // 单次行程防抖闭锁
                String actionTarget = prefs.getString("vehicle_speed_custom_action_target", "action_360");
                AppLogger.i("车身联动", "【车速自定义联动】车速达到自定义阈值 " + customThreshold + "km/h，触发: " + actionTarget);
                triggerCustomSpeedAction(actionTarget);
            }
        }
    }

    /**
     * 第一重保险：驻车/车速归零持久化快照 (车速 == 0 或 挂入 P 挡停稳时预热落盘)
     * 车机供电充足，从容安全落盘，杜绝下电瞬断导致的 I/O 截断
     */
    private void snapshotFuelStateOnStop(String triggerReason) {
        if (currentRemainingOilLiters > 0 && currentRemainingOilLiters <= MAX_REASONABLE_FUEL_CAPACITY) {
            // 保护现有基准：如果当前油量比历史基准大（表明正在加注或已加注），绝不能覆盖原有偏小的基准！
            try {
                JSONObject state = FuelManager.getLastFuelState(this);
                double savedOil = state.optDouble("oil", -1.0);
                if (savedOil > 0 && currentRemainingOilLiters >= savedOil + 4.0) {
                    AppLogger.i("行程油耗", "【保护低位基准】检测到当前油位(" + currentRemainingOilLiters + "L)显著高于上次快照(" + savedOil + "L)，跳过覆写防止抹平加油跃变！");
                    return;
                }
            } catch (Throwable ignored) {}

            FuelManager.saveLastFuelState(this, currentRemainingOilLiters, currentTotalOdoKm);
            AppLogger.i("行程油耗", "【双保险第1重】" + triggerReason + "，预热保存当前油位快照: " + currentRemainingOilLiters + "L, 里程=" + currentTotalOdoKm + "km");
        }
    }

    /**
     * 智能加油跃变感知与自动静默记账引擎 (真车物理状态机)
     * 核心铁律：
     * 1. 单次点火行程严格只比对判定 1 次！
     * 2. 判定完毕立刻闭锁 (tripRefuelEvaluatedInThisTrip = true)，整段行车/停车/等灯绝不重复计算！
     * 3. 严格过滤 <=0L 或异常超标的无效读数，油箱冗余上限宽限至 75L。
     */
    /**
     * 智能加油跃变感知与自动静默记账引擎 (真车物理状态机)
     * 核心设计：
     * 1. 支持标准冷启动比对（上次熄火快照 vs 本次开机初检）；
     * 2. 全面支持【不关车机/人坐在车内加油/STR快速休眠】：挂 P 挡停稳期间，油量跃变 >= 8L 即刻捕获；
     * 3. 严格过滤 <=0L 或异常超标的无效读数，油箱冗余上限宽限至 75L；
     * 4. 连续 3 包稳定读数防抖，5 分钟防重记账防抖。
     */
    private void processRefuelDetection(double currentOil) {
        // 非法读数直接丢弃 (油不可能 <= 0，且不超过油箱冗余宽限)
        if (currentOil <= 0 || currentOil > MAX_REASONABLE_FUEL_CAPACITY) {
            return;
        }

        // 收集连续 3 包稳定读数，防止刚上电传感器抖动
        consecutiveValidOilSamples++;
        if (consecutiveValidOilSamples < 3) {
            return;
        }

        long now = System.currentTimeMillis();

        // 【模式一：开机/点火初检】(仅在单次行程首发执行一次)
        if (!tripRefuelEvaluatedInThisTrip) {
            tripRefuelEvaluatedInThisTrip = true;
            try {
                JSONObject state = FuelManager.getLastFuelState(this);
                double savedOil = state.optDouble("oil", -1.0);
                if (savedOil > 0 && savedOil <= MAX_REASONABLE_FUEL_CAPACITY) {
                    double delta = currentOil - savedOil;
                    AppLogger.i("行程油耗", "【点火初检】读取上次熄火双保险基准=" + savedOil + "L，本次点火稳定油位=" + currentOil + "L (差值=" + delta + "L)");
                    if (delta >= MIN_REFUEL_DELTA_LITERS) {
                        double addedLiters = Math.round(delta * 10.0) / 10.0;
                        AppLogger.i("行程油耗", "【命中冷启动加油事件】检测到熄火加注: " + addedLiters + "L，静默入账！");
                        autoRecordRefuelSilently(addedLiters, currentOil);
                        lastRefuelAutoRecordTime = now;
                    } else {
                        AppLogger.i("行程油耗", "【正常点火】未检测到有效加油跃变 (差值 " + delta + "L < " + MIN_REFUEL_DELTA_LITERS + "L)");
                    }
                } else {
                    AppLogger.i("行程油耗", "【首次启动/无历史基准】当前有效油位 " + currentOil + "L 已作为下次基准");
                }
            } catch (Throwable t) {
                AppLogger.w("行程油耗", "读取上次油位基准失败: " + t.getMessage());
            }
            parkedBaselineOil = currentOil;
            return;
        }

        // 【模式二：P挡驻车/不熄火加油/STR休眠加油跃变实时感知】
        // 当车辆挂 P 挡且车速为 0 时，车机可能一直处于工作或快速休眠亮屏状态
        int currentGear = (gearStateMachine != null) ? gearStateMachine.getCurrentGear() : 0;
        if (currentGear == 5 && currentSpeedKmH == 0) {
            // 防高频抖动：若 5 分钟内刚完成过一次完整记账且未处于待终审状态，则忽略
            if (lastRefuelAutoRecordTime > 0 && (now - lastRefuelAutoRecordTime) < 300000L && provisionalRefuelRecordId <= 0) {
                return;
            }
            if (parkedBaselineOil <= 0) {
                parkedBaselineOil = currentOil;
                refuelHighStableStartTimeMs = 0L;
            } else if (currentOil < parkedBaselineOil && lastDetectedRefuelOil <= 0 && provisionalRefuelRecordId <= 0) {
                // 加油尚未开始前的 P 挡等待期间怠速耗油自适应微调（加油一旦开始则绝不再向下调）
                parkedBaselineOil = currentOil;
                refuelHighStableStartTimeMs = 0L;
            } else if (currentOil - parkedBaselineOil >= MIN_REFUEL_DELTA_LITERS) {
                // 油量比 P 挡初始基准高出 8L 以上（已开始加油，车子熄火不可启动，油量完全由加油员控制）
                if (Math.abs(currentOil - lastDetectedRefuelOil) < 0.5) {
                    // 油位稳定在某一高位
                    if (refuelHighStableStartTimeMs == 0L) {
                        refuelHighStableStartTimeMs = now;
                    } else if (now - refuelHighStableStartTimeMs >= 15000L) {
                        // 稳定维持 15 秒以上：触发第一次 P 挡微记账！
                        if (provisionalRefuelRecordId <= 0) {
                            double delta = currentOil - parkedBaselineOil;
                            if (delta >= MIN_REFUEL_DELTA_LITERS && delta <= MAX_REASONABLE_FUEL_CAPACITY) {
                                double addedLiters = Math.round(delta * 10.0) / 10.0;
                                provisionalRefuelRecordId = autoRecordRefuelSilently(addedLiters, currentOil);
                                provisionalRecordedFuelAfter = currentOil;
                                lastRefuelAutoRecordTime = now;
                                AppLogger.i("行程油耗", "【P挡稳态15秒初次微记账已生成】加前=" + parkedBaselineOil + "L, 加后=" + currentOil + "L, 加注量=" + addedLiters + "L (待离场D挡终审)");
                            }
                        }
                    }
                } else if (currentOil > lastDetectedRefuelOil + 0.5) {
                    // 油位继续向上攀升，或加油员轮流一圈后又回来追加补枪凑整！
                    lastDetectedRefuelOil = currentOil;
                    refuelHighStableStartTimeMs = now; // 重新开始计算15秒稳定窗口
                }
            }
        } else if (currentGear == 2 || currentGear == 4 || currentSpeedKmH > 5) {
            // 切入 D/R 挡行车起步：起步离开加油枪位，触发终审校准闭环！
            finalizeRefuelOnDriveAway("起步离场挂挡终审");
        }
    }

    /**
     * 挂入 D/R 挡起步离开加油枪位时的终审校准闭环 (以 D 挡离开为最终准绳)
     */
    private synchronized void finalizeRefuelOnDriveAway(String triggerSource) {
        double currentOil = currentRemainingOilLiters;
        if (currentOil <= 0) currentOil = lastDetectedRefuelOil;

        if (provisionalRefuelRecordId > 0) {
            // 已有 P 挡初次微记账，进行终审校验与微调
            if (currentOil > provisionalRecordedFuelAfter + 0.5) {
                // 离场前加油员又追加了注油量（例如轮流一圈后补枪凑整）
                double newAdded = Math.round((currentOil - parkedBaselineOil) * 10.0) / 10.0;
                updateAutoRecordSilently(provisionalRefuelRecordId, newAdded, currentOil);
                AppLogger.i("行程油耗", "【" + triggerSource + "】检测到油量追加，自动微调更新台账: " + provisionalRecordedFuelAfter + "L -> " + currentOil + "L, 修正加注量=" + newAdded + "L");
                parkedBaselineOil = currentOil;
            } else {
                // 油量一致或微小晃动波动（±0.5L 内），终审确认无误！
                AppLogger.i("行程油耗", "【" + triggerSource + "】油量与微记账一致，终审归档确认: 加注=" + provisionalRecordedFuelAfter + "L");
                parkedBaselineOil = Math.max(provisionalRecordedFuelAfter, currentOil);
            }
            FuelManager.saveLastFuelState(this, parkedBaselineOil, currentTotalOdoKm);
            provisionalRefuelRecordId = 0L;
            provisionalRecordedFuelAfter = 0.0;
            lastDetectedRefuelOil = 0.0;
            refuelHighStableStartTimeMs = 0L;
        } else if (parkedBaselineOil > 0) {
            // 未及触发 15 秒微记账车主就已起步离开（例如加完立刻起步），毫秒级保底入账！
            double highOil = (lastDetectedRefuelOil > 0) ? lastDetectedRefuelOil : currentOil;
            double delta = highOil - parkedBaselineOil;
            if (delta >= MIN_REFUEL_DELTA_LITERS && delta <= MAX_REASONABLE_FUEL_CAPACITY) {
                double addedLiters = Math.round(delta * 10.0) / 10.0;
                AppLogger.i("行程油耗", "【" + triggerSource + "·秒级保底入账】加前基准=" + parkedBaselineOil + "L, 加后基准=" + highOil + "L, 加注量=" + addedLiters + "L");
                autoRecordRefuelSilently(addedLiters, highOil);
                lastRefuelAutoRecordTime = System.currentTimeMillis();
                parkedBaselineOil = highOil;
                FuelManager.saveLastFuelState(this, highOil, currentTotalOdoKm);
                lastDetectedRefuelOil = 0.0;
                refuelHighStableStartTimeMs = 0L;
            }
        }

        // 起步后刷新正常行车基准
        if (currentOil > 0) {
            parkedBaselineOil = currentOil;
        }
        lastDetectedRefuelOil = 0.0;
        refuelHighStableStartTimeMs = 0L;
    }

    /**
     * 自动静默生成一笔加油台账，并返回生成的记录 ID
     */
    private long autoRecordRefuelSilently(double addedLiters, double currentOil) {
        try {
            JSONObject config = FuelManager.getConfig(this);
            String fuelType = config.optString("fuel_type", "92#");
            String province = OilPriceHelper.getFavoriteProvince(this);
            double defaultCapacity = VehiclePlatformFactory.getPlatform(this).getDefaultFuelCapacityLiters();
            double capacity = config.optDouble("fuel_capacity", defaultCapacity);

            // 铁律：优先使用车主收藏的基准省份及对应标号的当日真实油价
            double price = OilPriceHelper.getFavoriteOilPrice(this, fuelType);
            if (price <= 4.0 || price >= 25.0) {
                price = 7.60; // 极度异常时安全兜底
            }
            double amount = Math.round(addedLiters * price * 10.0) / 10.0;
            double odo = currentTotalOdoKm > 0 ? Math.round(currentTotalOdoKm * 10.0) / 10.0 : 0.0;
            long recordId = System.currentTimeMillis();

            JSONObject record = new JSONObject();
            record.put("id", recordId);
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());
            record.put("date", sdf.format(new Date()));
            record.put("liters", addedLiters);
            record.put("price", price);
            record.put("amount", amount);
            record.put("actual_paid", amount);
            record.put("odo", odo);
            record.put("is_full", currentOil >= (capacity - 3.0)); // 达到油箱容量上限(如42L~45L)判定为加满跳枪
            record.put("fuel_type", fuelType);
            record.put("province", province);
            record.put("gas_station", "智能自动感知");
            record.put("note", "⚡自动记账");
            record.put("needs_review", true); // 待核对状态独立存储，车主保存核对后立即清除，绝不写死在备注文案里
            record.put("source", "auto");
            record.put("is_auto_detected", true);
            record.put("fuel_before", Math.round(parkedBaselineOil * 10.0) / 10.0);
            record.put("fuel_after", Math.round(currentOil * 10.0) / 10.0);

            FuelManager.addRecord(this, record);
            app.onepve.geely2022.MainActivity.requestFuelDataRefresh();
            AppLogger.i("行程油耗", "【智能静默微记账成功】ID=" + recordId + ", 加油=" + addedLiters + "L, 当前总里程=" + odo + "km, 预估金额=" + amount + "元(免打扰入账)");
            return recordId;
        } catch (Throwable t) {
            Log.e(TAG, "静默生成加油记录失败: " + t.getMessage());
            return 0L;
        }
    }

    /**
     * 微调已生成的微记账台账 (离场终审校准)
     */
    private void updateAutoRecordSilently(long recordId, double newAddedLiters, double newCurrentOil) {
        try {
            JSONArray records = FuelManager.getRecords(this);
            for (int i = 0; i < records.length(); i++) {
                JSONObject r = records.getJSONObject(i);
                if (r.optLong("id", 0) == recordId) {
                    double price = r.optDouble("price", 7.60);
                    double amount = Math.round(newAddedLiters * price * 10.0) / 10.0;
                    JSONObject config = FuelManager.getConfig(this);
                    double defaultCapacity = VehiclePlatformFactory.getPlatform(this).getDefaultFuelCapacityLiters();
                    double capacity = config.optDouble("fuel_capacity", defaultCapacity);
                    r.put("liters", newAddedLiters);
                    r.put("amount", amount);
                    r.put("actual_paid", amount);
                    r.put("fuel_after", Math.round(newCurrentOil * 10.0) / 10.0);
                    r.put("is_full", newCurrentOil >= (capacity - 3.0));
                    FuelManager.updateRecord(this, r);
                    app.onepve.geely2022.MainActivity.requestFuelDataRefresh();
                    AppLogger.i("行程油耗", "【D挡起步终审校准完成】台账 ID=" + recordId + " 微调更新: 加油=" + newAddedLiters + "L, 修正金额=" + amount + "元");
                    break;
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "微调更新加油记录失败: " + t.getMessage());
        }
    }

    /**
     * 重置单次行程车速自启武装锁与手动暂停标记
     * 仅在明确物理P挡且主驾开门(车主泊车下车)或整车下电时复位，等红绿灯绝不复位
     */
    private void resetTripSpeedAutoplay(String reason) {
        cancelPendingMusicRetries(reason);
        speedAutoplayTriggeredInTrip = false;
        speedCustomActionTriggeredInTrip = false;
        currentSpeedKmH = 0; // 驻车重置行程锁时，强制归零物理车速缓存，杜绝残留低速外溢
        getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE)
                .edit().putBoolean("user_manually_paused_media", false).apply();
        AppLogger.i("车身联动", "【单次行程重置】" + reason + "，已重置车速自启武装与手动暂停标记，为下一次出行就绪");
    }

    /**
     * 熔断注销所有未执行的音乐阶梯重试任务
     */
    private void cancelPendingMusicRetries(String reason) {
        synchronized (pendingMusicRetryRunnables) {
            if (!pendingMusicRetryRunnables.isEmpty()) {
                for (Runnable r : pendingMusicRetryRunnables) {
                    mainHandler.removeCallbacks(r);
                }
                pendingMusicRetryRunnables.clear();
                AppLogger.i("车身联动", "【音乐唤醒重试】" + reason + "，已熔断注销所有后续延时重试任务");
            }
        }
    }

    private void triggerCustomSpeedAction(String target) {
        if (target == null || target.isEmpty()) return;
        AppLogger.i("车身联动", "车速达到自定义阈值，触发自定义联动动作: " + target);
        if ("action_360".equals(target)) {
            open360Camera();
        } else {
            String pkg = target.startsWith("pkg:") ? target.substring(4) : target;
            try {
                android.content.Intent launchIntent = getPackageManager().getLaunchIntentForPackage(pkg);
                if (launchIntent != null) {
                    launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(launchIntent);
                }
            } catch (Exception ignored) {}
        }
    }

    public String getDefaultAutoplayPkg() {
        SharedPreferences prefs = PrefUtils.getAppPreferences(this);
        String savedPkg = prefs != null ? prefs.getString("vehicle_speed_autoplay_pkg", null) : null;
        if (savedPkg != null && !savedPkg.trim().isEmpty()) {
            return savedPkg.trim();
        }
        String[] candidatePkgs = new String[] {
            "com.tencent.qqmusiccar",
            "com.tencent.qqmusic",
            "com.netease.cloudmusiccar",
            "cn.kuwo.kwmusiccar",
            "com.kugou.android.auto"
        };
        for (String candidate : candidatePkgs) {
            try {
                getPackageManager().getPackageInfo(candidate, 0);
                if (prefs != null) {
                    prefs.edit().putString("vehicle_speed_autoplay_pkg", candidate).apply();
                }
                return candidate;
            } catch (Throwable ignored) {}
        }
        // 权威基线默认持久化：若未设置或未探测到，默认以 QQ 音乐车机版为基准持久化保存，绝不跌落蓝牙
        if (prefs != null) {
            prefs.edit().putString("vehicle_speed_autoplay_pkg", "com.tencent.qqmusiccar").apply();
        }
        return "com.tencent.qqmusiccar";
    }

    private void tryStartComponentService(String pkg, String serviceCls) {
        if (pkg == null || serviceCls == null) return;
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(pkg, serviceCls));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (Throwable ignored) {}
    }

    private void sendExplicitMediaButtonToPackage(String pkg, int keyCode) {
        if (pkg == null || pkg.isEmpty()) return;
        try {
            Intent bQuery = new Intent(Intent.ACTION_MEDIA_BUTTON);
            bQuery.setPackage(pkg);
            List<ResolveInfo> receivers = getPackageManager().queryBroadcastReceivers(bQuery, 0);
            if (receivers != null && !receivers.isEmpty()) {
                for (ResolveInfo ri : receivers) {
                    if (ri.activityInfo != null) {
                        ComponentName comp = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
                        Intent down = new Intent(Intent.ACTION_MEDIA_BUTTON);
                        down.setComponent(comp);
                        down.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
                        sendOrderedBroadcast(down, null);

                        Intent up = new Intent(Intent.ACTION_MEDIA_BUTTON);
                        up.setComponent(comp);
                        up.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(KeyEvent.ACTION_UP, keyCode));
                        sendOrderedBroadcast(up, null);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    public void wakeUpTargetMediaService(final String pkg) {
        if (pkg == null || pkg.isEmpty() || "com.android.bluetooth".equals(pkg)) return;
        try {
            // 1. 动态探测并启动目标应用声明的 MediaBrowserService 或后台核心服务
            Intent sQuery = new Intent("android.media.browse.MediaBrowserService");
            sQuery.setPackage(pkg);
            List<ResolveInfo> services = getPackageManager().queryIntentServices(sQuery, 0);
            if (services != null && !services.isEmpty()) {
                for (ResolveInfo ri : services) {
                    if (ri.serviceInfo != null) {
                        tryStartComponentService(pkg, ri.serviceInfo.name);
                    }
                }
            }

            // 2. 主流车机播放器已知后台核心服务直通加速 (公开组件与显式媒体按钮唤醒)
            if ("com.tencent.qqmusiccar".equals(pkg)) {
                // QQ音乐车机版通过显式媒体按钮接收器进行冷启动预热拉活
                sendExplicitMediaButtonToPackage(pkg, KeyEvent.KEYCODE_MEDIA_PLAY);
            } else if ("com.netease.cloudmusiccar".equals(pkg) || "com.netease.cloudmusic".equals(pkg) || "com.netease.cloudmusic.iot".equals(pkg)) {
                tryStartComponentService(pkg, "com.netease.cloudmusic.service.PlayService");
                tryStartComponentService(pkg, "com.netease.cloudmusic.service.MediaPlaybackService");
            } else if ("cn.kuwo.kwmusiccar".equals(pkg)) {
                tryStartComponentService(pkg, "cn.kuwo.kwmusiccar.service.MediaService");
            } else if ("com.kugou.android.auto".equals(pkg)) {
                tryStartComponentService(pkg, "com.kugou.framework.service.MediaService");
            }

            // 3. 通用机制：仅唤醒冷态 Service 进程以常驻响应方控，严禁盲目派发 MEDIA_PLAY 抢占音频焦点与通话通道
            // sendExplicitMediaButtonToPackage(pkg, KeyEvent.KEYCODE_MEDIA_PLAY);
        } catch (Throwable t) {
            AppLogger.w("车身联动", "通用音源服务拉活异常: " + pkg + ", " + t.getMessage());
        }
    }

    private void triggerMusicAutoplay(final String pkg, final boolean fullscreen) {
        SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
        // 核心互斥守卫 0：若当前处于电话通话或 VoIP 通话（微信语音/QQ语音等），绝不自启音乐打扰通话
        if (VehicleVoicePlayer.isInPhoneCall(this)) {
            AppLogger.i("车身联动", "车速达到阈值，但系统正处于通话中 (蓝牙电话/微信/QQ语音)，静默跳过音乐自启，已挂载阶梯重试待通话结束后补播");
            scheduleMusicRetryLadderForTransientSkip(pkg);
            return;
        }
        // 用户主动暂停守卫：仅当处于用户主动暂停抑制窗口内（8秒内）才跳过，绝不能被历史标记永久阻断起步放歌
        if (EasMediaBridge.getInstance(this).isAutoWakeSuppressed()) {
            AppLogger.i("车身联动", "车速达到阈值，但处于用户主动暂停抑制窗口内，跳过自动播放（尊重用户暂停意图），已挂载阶梯重试待意图窗口结束后补播");
            scheduleMusicRetryLadderForTransientSkip(pkg);
            return;
        }
        // 核心互斥守卫 1：若当前系统已有任意媒体在播放，绝对不重复触发，静默放行防冲突
        if (isAnyMediaPlaying()) {
            AppLogger.i("车身联动", "车速达到阈值，但系统已有媒体在播放中，静默跳过自启防冲突，已挂载阶梯重试待瞬态媒体结束后补播");
            scheduleMusicRetryLadderForTransientSkip(pkg);
            return;
        }
        // 核心互斥守卫 2：若手机蓝牙当前正处于推流播放态，绝不自启车机本地媒体，坚决杜绝双音并发
        if (EasMediaBridge.getInstance(this).isA2dpStreaming()) {
            AppLogger.i("车身联动", "车速达到阈值，手机蓝牙音频正在推流播放中，跳过车机本地音乐自启，已挂载阶梯重试待手机推流结束后补播");
            scheduleMusicRetryLadderForTransientSkip(pkg);
            return;
        }
        if (isTargetMediaPlaying(pkg)) {
            AppLogger.i("车身联动", "车速达到阈值，目标媒体已在正常播放中，静默放行防打断: " + pkg);
            return;
        }
        AppLogger.i("车身联动", "车速达到阈值，按软件选定音源触发多媒体自启: " + pkg + " (全屏=" + fullscreen + ")");

        // 分支 1：目标为手机蓝牙
        if ("com.android.bluetooth".equals(pkg)) {
            EasMediaBridge.getInstance(this).clearAutoWakeSuppression();
            EasMediaBridge.getInstance(this).playBluetoothMusic();
            return;
        }

        // 分支 2：目标为软件选定的本地音乐应用
        final String curFgPkg = ForegroundAppDetector.getForegroundPackage(this);
        final boolean wasNavigating = "com.autonavi.amapauto".equals(curFgPkg) || (curFgPkg != null && curFgPkg.contains("map"));

        // 核心铁律：仅当用户明确开启「全屏沉浸大屏」时，才允许拉起前台 Activity！
        // 若为「后台静默放歌」（默认），坚决严禁调用 startActivity，绝对不弹窗、不遮挡导航与桌面！
        if (fullscreen && pkg != null && !pkg.isEmpty()) {
            try {
                Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(launch);
                }
            } catch (Throwable t) {
                AppLogger.w("车身联动", "唤起前台媒体应用失败: " + t.getMessage());
            }
        }

        // 后台静默播歌触发链：冷拉活 + 定向广播 + 直接复用方向盘「下一曲」系统级链路唤醒起播
        if (pkg != null && !pkg.isEmpty()) {
            if (!"com.android.bluetooth".equals(pkg)) {
                // 标记本地音源活动态 (严格严禁在此处调用 switchSourceTypeManually(6)，防止强切通道掐断 2 号蓝牙物理选通)
                SteeringWheelKeyManager.setLastActiveAudioSource(SteeringWheelKeyManager.SOURCE_LOCAL);

                // 核心安全兜底：若系统媒体音量当前处于 0 (静音)，自动恢复至适中音量，杜绝 DSP 硬件静音
                try {
                    AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) {
                        int curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                        if (curVol == 0) {
                            int maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(1, maxVol / 2), 0);
                            AppLogger.i("车身联动", "【音量安全兜底】检测到系统媒体音量为0，已自动恢复适中音量以保障放声");
                        }
                    }
                } catch (Throwable ignored) {}
            }

            // 0. 动态拉活核心播放服务
            wakeUpTargetMediaService(pkg);

            // 1. 尝试通过活跃 MediaSession 下发播放/下一曲指令
            tryDirectMediaControllerSkipToNext(pkg);
            tryDirectMediaControllerPlay(pkg);

            // 2. 发送标准车机通用/专属播放广播
            try {
                if ("com.tencent.qqmusiccar".equals(pkg)) {
                    Intent qqPlay = new Intent("com.tencent.qqmusiccar.action.PLAY");
                    qqPlay.setPackage("com.tencent.qqmusiccar");
                    sendBroadcast(qqPlay);

                    Intent qqPlayOld = new Intent("com.tencent.qqmusic.action.PLAY");
                    qqPlayOld.setPackage("com.tencent.qqmusiccar");
                    sendBroadcast(qqPlayOld);
                } else if ("com.netease.cloudmusiccar".equals(pkg) || "com.netease.cloudmusic".equals(pkg) || "com.netease.cloudmusic.iot".equals(pkg)) {
                    Intent nePlay = new Intent("com.netease.cloudmusiccar.action.PLAY");
                    nePlay.setPackage(pkg);
                    sendBroadcast(nePlay);
                } else if ("cn.kuwo.kwmusiccar".equals(pkg)) {
                    Intent kwPlay = new Intent("cn.kuwo.kwmusiccar.action.PLAY");
                    kwPlay.setPackage(pkg);
                    sendBroadcast(kwPlay);
                }
            } catch (Throwable ignored) {}

            // 3. 核心升级：直接复用方向盘「下一曲」系统级派发链路 (KEYCODE_MEDIA_NEXT / 87)，100% 强制播放器加载歌单并起播
            sendExplicitMediaButtonToPackage(pkg, KeyEvent.KEYCODE_MEDIA_NEXT);
            sendExplicitMediaButtonToPackage(pkg, KeyEvent.KEYCODE_MEDIA_PLAY);
            // 兼容 ACTION_MEDIA_BUTTON 显式广播规范
            try {
                Intent bQuery = new Intent(Intent.ACTION_MEDIA_BUTTON);
                bQuery.setPackage(pkg);
            } catch (Throwable ignored) {}
            new SteeringWheelKeyManager(VehicleAutomationService.this).sendMediaKeyEventPublic(KeyEvent.KEYCODE_MEDIA_NEXT);
        }

        // 核心优化：延迟 1500ms 快速二次兜底，确保冷启动刚完成初始化的播放器稳定出声
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    if (pkg != null && !pkg.isEmpty() && !"com.android.bluetooth".equals(pkg)) {
                        if (!isTargetMediaPlaying(pkg) && !isAnyMediaPlaying()) {
                            AppLogger.i("车身联动", "【车速自启多媒体】目标媒体尚未出声，1500ms 快速二次唤醒: " + pkg);
                            performMusicWakeup(pkg);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }, 1500);

        // 核心架构：落地 3 次阶梯重试 (30s / 60s / 90s) 与出声熔断闭锁
        scheduleMusicRetryLadder(pkg);
    }

    /**
     * 音乐起播阶梯重试调度器 (30s/60s/90s 三级兜底 + 四重熔断守卫)。
     * 「确认出声后才算完成」语义：任何未确认目标音源出声的提前退出
     * (通话中/用户暂停抑制窗口/瞬态媒体残响/手机蓝牙瞬态推流抢占) 均可挂载本阶梯，
     * 由重试时刻的挡位/手动暂停/通话/出声四重熔断守卫自动裁决补播或熔断，
     * 彻底根除「达标瞬间被蓝牙残响抢占空跳过后、整段行程静音」的竞态缺陷。
     */
    private void scheduleMusicRetryLadder(final String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        cancelPendingMusicRetries("发起新一轮车速达标唤醒");
        long[] retryDelays = new long[] { 30000L, 60000L, 90000L };
        for (int i = 0; i < retryDelays.length; i++) {
            final int attempt = i + 1;
            final long delayMs = retryDelays[i];
            Runnable retryRunnable = new Runnable() {
                @Override
                public void run() {
                    synchronized (pendingMusicRetryRunnables) {
                        pendingMusicRetryRunnables.remove(this);
                    }
                    // 熔断守卫 1: 挡位门禁 (仅允许在前进挡 D/S 中重试，若挂入 P/R/N 挡则立即终止)
                    int currentGear = (gearStateMachine != null) ? gearStateMachine.getGear() : lastGearPos;
                    if (currentGear != 2 && currentGear != 6 && currentGear != 7) {
                        AppLogger.i("车身联动", "【音乐阶梯重试#" + attempt + "】已离开前进挡(gear=" + currentGear + ")，熔断注销后续重试");
                        cancelPendingMusicRetries("离开前进挡");
                        return;
                    }
                    // 熔断守卫 2: 车主手动暂停避让
                    if (EasMediaBridge.getInstance(VehicleAutomationService.this).isAutoWakeSuppressed()
                            || getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE).getBoolean("user_manually_paused_media", false)) {
                        AppLogger.i("车身联动", "【音乐阶梯重试#" + attempt + "】车主已手动暂停，尊重意图并熔断注销后续重试");
                        cancelPendingMusicRetries("车主手动暂停避让");
                        return;
                    }
                    // 熔断守卫 3: 通话避让
                    if (VehicleVoicePlayer.isInPhoneCall(VehicleAutomationService.this)) {
                        AppLogger.i("车身联动", "【音乐阶梯重试#" + attempt + "】当前处于电话/VoIP通话中，熔断注销");
                        cancelPendingMusicRetries("通话避让");
                        return;
                    }
                    // 熔断守卫 4: 出声熔断！检测到任意音频或目标媒体已出声，立即注销后续所有重试并永久闭锁！
                    if (isAnyMediaPlaying() || isTargetMediaPlaying(pkg) || EasMediaBridge.getInstance(VehicleAutomationService.this).isA2dpStreaming()) {
                        AppLogger.i("车身联动", "【音乐阶梯重试#" + attempt + "】检测到音频已成功起播发声，立即出声熔断！注销全部后续重试");
                        cancelPendingMusicRetries("音频已正常出声");
                        return;
                    }

                    // 尚未出声，执行本轮唤醒重试
                    AppLogger.i("车身联动", "【音乐阶梯重试#" + attempt + " (" + (delayMs / 1000) + "s)】目标应用仍未起播，下发阶梯唤醒: " + pkg);
                    performMusicWakeup(pkg);
                }
            };
            synchronized (pendingMusicRetryRunnables) {
                pendingMusicRetryRunnables.add(retryRunnable);
            }
            mainHandler.postDelayed(retryRunnable, delayMs);
        }
    }

    /**
     * 瞬态跳过分支专用阶梯重试挂载：仅对车机本地音源生效。
     * 目标为手机蓝牙 (com.android.bluetooth) 时无需补播 (推流即目标本身)，直接跳过。
     */
    private void scheduleMusicRetryLadderForTransientSkip(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        if ("com.android.bluetooth".equals(pkg)) return;
        scheduleMusicRetryLadder(pkg);
    }

    /**
     * 执行底层媒体唤醒与起播链路 (服务拉活 + MediaController + 定向广播 + 方向盘下一曲/播放键)
     */
    private void performMusicWakeup(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        try {
            // 0. 动态拉活核心播放服务
            wakeUpTargetMediaService(pkg);

            // 1. 尝试通过活跃 MediaSession 下发播放/下一曲指令
            tryDirectMediaControllerSkipToNext(pkg);
            tryDirectMediaControllerPlay(pkg);

            // 2. 发送标准车机通用/专属播放广播
            try {
                if ("com.tencent.qqmusiccar".equals(pkg)) {
                    Intent qqPlay = new Intent("com.tencent.qqmusiccar.action.PLAY");
                    qqPlay.setPackage("com.tencent.qqmusiccar");
                    sendBroadcast(qqPlay);

                    Intent qqPlayOld = new Intent("com.tencent.qqmusic.action.PLAY");
                    qqPlayOld.setPackage("com.tencent.qqmusiccar");
                    sendBroadcast(qqPlayOld);
                } else if ("com.netease.cloudmusiccar".equals(pkg) || "com.netease.cloudmusic".equals(pkg) || "com.netease.cloudmusic.iot".equals(pkg)) {
                    Intent nePlay = new Intent("com.netease.cloudmusiccar.action.PLAY");
                    nePlay.setPackage(pkg);
                    sendBroadcast(nePlay);
                } else if ("cn.kuwo.kwmusiccar".equals(pkg)) {
                    Intent kwPlay = new Intent("cn.kuwo.kwmusiccar.action.PLAY");
                    kwPlay.setPackage(pkg);
                    sendBroadcast(kwPlay);
                }
            } catch (Throwable ignored) {}

            // 3. 核心升级：直接复用方向盘「下一曲」与「播放」系统级派发链路，强制播放器加载歌单并起播
            sendExplicitMediaButtonToPackage(pkg, KeyEvent.KEYCODE_MEDIA_NEXT);
            sendExplicitMediaButtonToPackage(pkg, KeyEvent.KEYCODE_MEDIA_PLAY);
            new SteeringWheelKeyManager(VehicleAutomationService.this).sendMediaKeyEventPublic(KeyEvent.KEYCODE_MEDIA_NEXT);
        } catch (Throwable t) {
            AppLogger.w("车身联动", "执行媒体唤醒异常: " + t.getMessage());
        }
    }

    private boolean tryDirectMediaControllerSkipToNext(String targetPkg) {
        if (targetPkg == null || targetPkg.isEmpty()) return false;
        try {
            MediaSessionManager msm = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                List<MediaController> controllers = msm.getActiveSessions(null);
                if (controllers != null) {
                    for (MediaController mc : controllers) {
                        if (mc != null && targetPkg.equals(mc.getPackageName())) {
                            mc.getTransportControls().skipToNext();
                            mc.getTransportControls().play();
                            AppLogger.i("车身联动", "通过 MediaController 成功向目标媒体下发 skipToNext() + play(): " + targetPkg);
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private boolean tryDirectMediaControllerPlay(String targetPkg) {
        if (targetPkg == null || targetPkg.isEmpty()) return false;
        try {
            MediaSessionManager msm = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                List<MediaController> controllers = msm.getActiveSessions(null);
                if (controllers != null) {
                    for (MediaController mc : controllers) {
                        if (mc != null && targetPkg.equals(mc.getPackageName())) {
                            mc.getTransportControls().play();
                            AppLogger.i("车身联动", "通过 MediaController 成功向目标媒体下发 play(): " + targetPkg);
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private boolean isTargetMediaPlaying(String targetPkg) {
        if (targetPkg == null || targetPkg.isEmpty()) return false;
        try {
            MediaSessionManager msm = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                List<MediaController> controllers = msm.getActiveSessions(null);
                if (controllers != null) {
                    for (MediaController mc : controllers) {
                        if (mc != null && targetPkg.equals(mc.getPackageName())) {
                            if (mc.getPlaybackState() != null && mc.getPlaybackState().getState() == PlaybackState.STATE_PLAYING) {
                                return true;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public boolean isAnyMediaPlaying() {
        try {
            MediaSessionManager msm = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                List<MediaController> controllers = msm.getActiveSessions(null);
                if (controllers != null) {
                    for (MediaController mc : controllers) {
                        if (mc != null) {
                            String pkg = mc.getPackageName();
                            // 严禁将蓝牙推流自身或工具箱自身作为本地正在播放的音乐！
                            if ("com.android.bluetooth".equals(pkg) || "app.onepve.geely2022".equals(pkg)) {
                                continue;
                            }
                            if (mc.getPlaybackState() != null && mc.getPlaybackState().getState() == PlaybackState.STATE_PLAYING) {
                                return true;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public String getCurrentlyPlayingMediaPackage() {
        try {
            MediaSessionManager msm = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                List<MediaController> controllers = msm.getActiveSessions(null);
                if (controllers != null) {
                    for (MediaController mc : controllers) {
                        if (mc != null) {
                            String pkg = mc.getPackageName();
                            if ("com.android.bluetooth".equals(pkg) || "app.onepve.geely2022".equals(pkg)) {
                                continue;
                            }
                            if (mc.getPlaybackState() != null && mc.getPlaybackState().getState() == PlaybackState.STATE_PLAYING) {
                                return pkg;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public void resumeSpecificMediaPackage(String targetPkg) {
        if (targetPkg == null || targetPkg.isEmpty()) return;
        try {
            AppLogger.i("音频与蓝牙", "正在定向恢复此前播放的媒体应用: " + targetPkg);
            // 1. 尝试 MediaController.play()
            try {
                MediaSessionManager msm = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
                if (msm != null) {
                    List<MediaController> controllers = msm.getActiveSessions(null);
                    if (controllers != null) {
                        for (MediaController mc : controllers) {
                            if (mc != null && targetPkg.equals(mc.getPackageName())) {
                                mc.getTransportControls().play();
                                AppLogger.i("音频与蓝牙", "已通过 MediaController 下发 play(): " + targetPkg);
                                break;
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                AppLogger.w("音频与蓝牙", "MediaController play 异常: " + t.getMessage());
            }

            // 2. 针对第三方播放器（如 QQ 音乐车机版）下发专属广播与 AIDL 直通起播，确保 100% 成功起播
            if ("com.tencent.qqmusiccar".equals(targetPkg)) {
                try {
                    QQMusicCarController.getInstance(this).resumeMusic();
                    AppLogger.i("音频与蓝牙", "已向 QQ 音乐发送 AIDL resumeMusic 直通播放指令");
                } catch (Throwable t) {
                    AppLogger.w("音频与蓝牙", "QQ 音乐 AIDL resumeMusic 异常: " + t.getMessage());
                }
                try {
                    Intent playIntent = new Intent("com.tencent.qqmusiccar.action.PLAY");
                    playIntent.setPackage("com.tencent.qqmusiccar");
                    sendBroadcast(playIntent);
                    AppLogger.i("音频与蓝牙", "已向 QQ 音乐发送 com.tencent.qqmusiccar.action.PLAY 专属播放广播");
                } catch (Throwable t) {
                    AppLogger.w("音频与蓝牙", "发送 QQ 音乐播放广播异常: " + t.getMessage());
                }
            }

            // 3. 通用兜底：下发 KEYCODE_MEDIA_PLAY 播放按键
            try {
                new SteeringWheelKeyManager(this).sendMediaKeyEventPublic(KeyEvent.KEYCODE_MEDIA_PLAY);
                AppLogger.i("音频与蓝牙", "已向系统下发 KEYCODE_MEDIA_PLAY 确认播放恢复");
            } catch (Throwable t) {
                AppLogger.w("音频与蓝牙", "下发 KEYCODE_MEDIA_PLAY 异常: " + t.getMessage());
            }
        } catch (Throwable t) {
            AppLogger.w("音频与蓝牙", "定向恢复异常: " + t.getMessage());
        }
    }

    public void pauseMediaPlaybackForAudioInterruption() {
        try {
            new SteeringWheelKeyManager(this).sendMediaKeyEventPublic(KeyEvent.KEYCODE_MEDIA_PAUSE);
            AppLogger.i("音频与蓝牙", "微信发语音/录音建立，已下发 KEYCODE_MEDIA_PAUSE 保证环境安静");
        } catch (Throwable t) {
            AppLogger.w("音频与蓝牙", "pauseMediaPlaybackForAudioInterruption 异常: " + t.getMessage());
        }
    }

    public void resumeMediaPlaybackAfterAudioInterruption() {
        AppLogger.i("音频与蓝牙", "微信语音结束，保持当前播放器既有状态，绝不强行起播");
    }

    public void warmUpTargetMediaService() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 若正处于通话（蓝牙电话/微信语音）或已下电，坚决禁止预热媒体服务抢占音频焦点
                    if (VehicleVoicePlayer.isInPhoneCall(VehicleAutomationService.this) || !isEngineRunning()) {
                        return;
                    }
                    // 若处于 P 挡驻车静止状态，不主动唤醒第三方媒体应用，避免截断车机蓝牙电话
                    if (gearStateMachine != null && gearStateMachine.getGear() == 5 && currentSpeedKmH == 0) {
                        return;
                    }
                    SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                    boolean autoplayEnabled = prefs.getBoolean("vehicle_speed_autoplay_enabled", true);
                    if (!autoplayEnabled) return;
                    String pkg = getDefaultAutoplayPkg();
                    AppLogger.i("车身联动", "点火通电预热：按软件默认配置预热音源服务: " + pkg);
                    wakeUpTargetMediaService(pkg);
                } catch (Throwable ignored) {}
            }
        }).start();
    }



    /**
     * 进出隧道大灯联动高德日夜深浅色模式 (高德 7.5 经典通道)
     * @param val 1=大灯/小灯开启 (进隧道), 0=大灯/小灯关闭 (出隧道)
     */
    private void handleHeadlightNavNight(int val) {
        try {
            SharedPreferences prefs = getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            boolean enabled = prefs.getBoolean("vehicle_headlight_nav_night_enabled", false);
            if (!enabled) return;

            if (lastHeadlightSts == -1) {
                lastHeadlightSts = val;
                return;
            }

            // 跃变锁存判定：只在 0 -> 1（开灯进隧道）或 1 -> 0（关灯出隧道）瞬间单次触发，防高频刷屏
            if (val == 1 && lastHeadlightSts == 0) {
                sendAmapDayNightMode(2); // 2: 黑夜模式
                lastHeadlightSts = 1;
            } else if (val == 0 && lastHeadlightSts == 1) {
                sendAmapDayNightMode(0); // 0: 日间模式
                lastHeadlightSts = 0;
            }
        } catch (Throwable t) {
            AppLogger.w("车身联动", "大灯联动高德异常: " + t.getMessage());
        }
    }

    private void sendAmapDayNightMode(int mode) {
        try {
            Intent intent = new Intent("AUTONAVI_STANDARD_BROADCAST_RECV");
            intent.putExtra("KEY_TYPE", 10048);
            intent.putExtra("EXTRA_DAY_NIGHT_MODE", mode); // 0=日间, 2=黑夜
            intent.setComponent(new ComponentName("com.autonavi.amapauto", "com.autonavi.amapauto.adapter.internal.AmapAutoBroadcastReceiver"));
            sendBroadcast(intent);
            AppLogger.i("车身联动", "已向高德发送日夜模式广播: mode=" + mode + (mode == 2 ? " (黑夜深色)" : " (白天浅色)"));
        } catch (Exception e) {
            AppLogger.w("车身联动", "发送高德日夜模式广播失败: " + e.getMessage());
        }
    }

    /**
     * 处理底层油量信号更新 (百分比或直接升数)
     * @param val 原始信号值 (支持 0~100 百分比，或 0~60 升数)
     */
    private void handleFuelLevelSignal(int val) {
        if (val < 0) return;
        // 熄火/传感器断电离线防抖：熄火状态或未启动时收到 0 属于总线探针离线心跳，不覆盖有效燃油存量
        if (val == 0 && (currentFuelPercent > 0 || !isEngineRunning())) {
            return;
        }
        try {
            int pct;
            float liters;
            if (val <= 100) {
                // 作为百分比
                pct = val;
                liters = (45.0f * pct) / 100.0f;
            } else {
                // 若为千分比或超范围值
                pct = Math.min(100, val / 10);
                liters = (45.0f * pct) / 100.0f;
            }
            currentRemainingOilLiters = (double) liters;
            if (currentFuelPercent != pct) {
                currentFuelPercent = pct;
                currentFuelLiters = liters;
                AppLogger.i("行程油耗", "底盘燃油信号更新: 剩余 " + pct + "% (约 " + String.format(java.util.Locale.US, "%.1f", liters) + "L)");
                // 关键信号取证：油量百分比变化（智能油耗的原始输入，车主最关心是否丢了）
                app.onepve.geely2022.utils.KeySignalRecorder.record(
                        app.onepve.geely2022.utils.KeySignalRecorder.CH_FUEL,
                        "剩余油量=" + pct + "%(约" + String.format(java.util.Locale.US, "%.1f", liters) + "L)");
                // 实时通知前台网页更新油箱估算卡片
                app.onepve.geely2022.MainActivity.requestDeviceInfoPush();
            }
        } catch (Throwable t) {
            AppLogger.w("行程油耗", "解析燃油信号异常: " + t.getMessage());
        }
    }
}
