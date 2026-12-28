package app.onepve.geely2022.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilenameFilter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 【2026-12-18 车主定】行程日志落盘（完整保留，不脱敏、不折叠、不设总量上限）。
 *
 * 一次行程的完整生命周期（v5，含完成标记与断电兜底）：
 *
 *   钥匙唤醒 → 助手自启 = 预行程（立刻建文件夹开始写，迎宾日志一并进来）
 *   → 点火（怠速/行驶）= 预行程转正，同一文件夹继续写
 *   → 熄火 = 只记时刻，日志继续写（人还在车上）
 *   → 熄火后打开主驾驶车门 = 行程完成：写完成标记 trip_done.json、
 *     切到收尾节奏（每 4 条刷盘）继续写「人不在车上到断电」这段黑盒日志
 *   → 车机断电 = 关文件收尾（能走到这里就顺手补全 summary；走不到也不怕，完成标记已经落盘）
 *
 * 三种「结束」路径都要正确处理：
 *   1) 熄火 → 开主驾门 → 下车走 → 车机断电：正常路径，开门即写完成标记。
 *   2) 熄火但没开门，人还在车上等，之后又点火：上一段在「再次点火」这一刻结束，
 *      另开一条新行程（点火态直接转正）。
 *   3) 开门后又上车点火开走：上一段已结束，另开新行程。
 *
 * 下次唤醒时的兜底（settleStaleTrips）：见到完成标记 / 见过开门时刻的，一律补成「已结束」；
 * 点火过但已过续写窗口的补成「已结束」；只有「从未点火 + 没有完成标记 + 体积很小」的
 * 才当上车测试整段丢掉。summary.json 缺失或损坏时绝不删数据，改为保留并标已结束。
 *
 * 硬边界：本类只新增独立日志文件，绝不触碰 all.log 的内存环形缓冲、采集与导出脱敏链路。
 */
public final class TripLogRecorder {

    private static final String MODULE = "电源与系统";
    private static final String ROOT_NAME = "行程日志";
    private static final String ZIP_PREFIX = "行程日志_";
    /** 行程完成标记：开门即写，证明这条行程已经跑完，后面只是等断电容灾。 */
    private static final String MARKER_NAME = "trip_done.json";

    /** 单个分段上限：20MB 满就切下一个 part。车主定「分段小一点」，不设总量上限。 */
    private static final long PART_MAX_BYTES = 20L * 1024 * 1024;
    /** 正常阶段（预行程 + 行车）：攒够 4MB 或 20 秒刷一次盘，省闪存。 */
    private static final long FLUSH_BYTES = 4L * 1024 * 1024;
    private static final long FLUSH_INTERVAL_MS = 20_000L;
    /** 收尾阶段（主驾开门之后）：每 4 条刷一次盘，几乎是实时的。 */
    private static final int FINALE_FLUSH_LINES = 4;
    /** 压缩包单独滚动（和行程目录各清各的）：Download 里最多留最近 5 个压缩包。 */
    private static final int KEEP_ZIPS = 5;
    /** 重启续写判定：最后一次落盘在 5 分钟内视为同一次行程，继续往下写。 */
    private static final long RESUME_WINDOW_MS = 5L * 60_000L;
    /**
     * 车机刚上电时系统时钟还没对上：实测默认是 2010-01-01 08:00（日志里显示 01-01 08:00），
     * 等网络/GPS 对时后才跳到真实时间。小于这个值的时刻一律当「还没对时」。
     */
    private static final long MIN_VALID_MS = 1735689600000L; // 2025-01-01 00:00:00 UTC

    /** 固定槽位：目录名恒为 1~10，循环覆盖；开始/熄火时间只写在 summary.json 里，与目录名解耦。 */
    private static final int SLOT_COUNT = 10;
    /** 开新一趟前可写空间低于这个值：不管旧槽有没有打包，直接回收最旧的一槽，绝不把车机写满。 */
    private static final long MIN_FREE_BYTES = 2L * 1024 * 1024 * 1024;
    /**
     * 纯唤醒单独限额：车钥匙在范围内反复把车叫醒，每次只有一两分钟、全程没点火也没人动车机，
     * 这种趟只留最近 3 条目录用来打包，超了自己滚动清自己最旧的，**永远不挤占正式行程的槽位**。
     * 唤醒记录本身（时间 / 持续 / 结果）另存在「唤醒记录.json」里，留 7 天，不受这 3 条限制。
     */
    private static final int WELCOME_KEEP = 3;

    private static final SimpleDateFormat ZIP_FMT = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US);
    private static final SimpleDateFormat HUMAN_FMT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    /** 开关默认关（2026-12-22 车主定）：要用时自己点开，避免长期无谓写盘。 */
    private static final String KEY_ENABLED = "trip_log_enabled";
    /**
     * 一趟怎么算完（2026-12-28 车主定）：door=开主驾门（默认）｜engine=发动机熄火。
     * door：熄火后不开门（加油、在车里等人）再点火，仍算同一趟；熄火+开主驾门才记完。
     * engine：挂 P 挡熄火就算完，再点火另起一趟（等红灯自动启停不算熄火，见 markEngineOff）。
     */
    private static final String KEY_CUT_MODE = "trip_log_cut_mode";
    private static final String CUT_DOOR = "door";
    private static final String CUT_ENGINE = "engine";
    private static Context appContext;

    private static File tripDir;            // 当前行程文件夹
    private static File partFile;           // 当前分段文件
    private static BufferedWriter writer;
    private static long partBytes;
    private static int partIndex;
    private static final StringBuilder pending = new StringBuilder(256 * 1024);
    private static int pendingLines;
    /** 行程日志噪音折叠（只作用于助手自己写的日志） */
    private static TripNoiseFilter noise;
    /** 续写旧行程时把之前已折叠的条数接上，summary 里才是一个完整数 */
    private static long filteredBase;
    /** 续写旧行程时把之前已保留的条数接上，summary 里的「保留行数」才是整条行程的总数 */
    private static long keptBase;
    private static long lastFlushMs;
    private static boolean finaleMode;      // 主驾开门之后（行程已完成，还在写断电前的黑盒段）
    private static boolean ignited;         // 是否已点火（预行程转正）
    private static boolean closed = true;   // 是否已收尾关闭
    private static boolean writeFailed;
    private static boolean backfillAccepted; // 历史缓冲只抄一次，避免通道重建时重复灌入
    /** 续写行程时的断档栅栏：上次已写盘最后一行的日志时间戳，只补比它新的回放行。 */
    private static long backfillFenceMs = 0L;
    private static boolean backfillNoticeOpen = false;
    private static final Pattern P_LINE_TS =
            Pattern.compile("^(\\d{2})-(\\d{2})\\s+(\\d{2}):(\\d{2}):(\\d{2})\\.(\\d{3})");
    private static long tripStartMs;
    /** 这条行程的全局序号（只增不减），列表排序与回收都靠 summary 里的 startMs + seq。 */
    private static int seqNo;
    /** 开这一趟时可写空间（字节），写进 summary 供排查与界面显示；-1 表示没读到。 */
    private static long freeBytesAtStart = -1L;
    /** 建这条行程那一刻的单调时钟：车机对时后用它倒推真实开始时刻（墙钟会被对时改，单调时钟不会）。 */
    private static long tripStartElapsedMs;
    private static long ignitionMs;
    private static long engineOffMs;
    private static long doorOpenMs;
    /** 这一趟中途熄火又点火的次数与累计时长（只有「开主驾门」切分时才可能 >0，加油/等人）。 */
    private static int midStops;
    private static long midStopMs;
    /** 刚才那次熄火是等红灯自动启停（挡位不在 P）：不算真熄火，不切趟也不计中途熄火。 */
    private static boolean engineOffAutoStop;
    /**
     * 这一趟收尾时判定的结果（0/1/2）；收尾时必须赶在把 doorOpenMs 补成结束时刻之前判，
     * 否则补完再判会把纯唤醒一律判成「上车 · 用车机」，纯唤醒就又混回行程列表了。
     */
    private static int resultDecided = -1;
    private static long pendingDoorOpenMs;  // 先开门、后熄火的顺序：暂存开门时刻，熄火后 2 分钟内直接补判完成
    /**
     * 这一趟里第一次「有人真动了车机」的时刻（点屏幕 / 拍打包）；0 = 全程没人动。
     * 纯钥匙唤醒（门没开、屏没点、没点火、没打包）不进行程列表，只进唤醒记录。
     */
    private static long userActiveMs;

    private static HandlerThread tickThread;
    private static Handler tickHandler;

    // 打包（压缩）状态：由后台线程更新，界面轮询/回调读取
    private static volatile boolean zipping;
    private static volatile String zipDirName;
    /** 正在写的压缩包文件名（防止滚动清理把自己删掉）。 */
    private static volatile String zipFileName;
    /** 车主点了「中断打包」：打包循环看到就收手，删掉半截压缩包。 */
    private static volatile boolean zipCancelled;
    private static volatile int zipPercent;
    private static volatile String zipMessage;

    /** 打包回调：由 MainActivity 注册，用于把进度与结果送进 WebView。 */
    public interface ZipListener {
        void onProgress(int percent, String message);
        void onFinished(JSONObject result);
    }
    private static volatile ZipListener zipListener;

    /** 分段写满后排队压成 gz（原地保留全文，体积约 1/5~1/8）；压缩交给刷盘线程做，不卡日志读取。 */
    private static final Object COMPRESS_LOCK = new Object();
    private static final List<File> compressQueue = new ArrayList<>();

    private TripLogRecorder() {
    }

    // ==========================================================================
    // 目录
    // ==========================================================================

    public static File tripRoot() {
        File root = new File(StorageOps.getAppDownloadDir(), ROOT_NAME);
        if (!root.exists()) {
            try {
                root.mkdirs();
            } catch (Throwable ignored) {
            }
        }
        return root;
    }

    // ==========================================================================
    // 开关
    // ==========================================================================

    /** 只补上下文，不动开关状态：MainActivity 从 JSBridge 拨开关时用，避免服务没起时开关无效。 */
    public static void attach(Context context) {
        if (context != null && appContext == null) {
            try {
                appContext = context.getApplicationContext();
            } catch (Throwable ignored) {
            }
        }
    }

    public static boolean isEnabled() {
        if (appContext == null) {
            return false;
        }
        try {
            SharedPreferences sp = PrefUtils.getAppPreferences(appContext);
            // 专用版（车主自用）默认关闭：要用的时候自己点开，避免长期无谓写盘
            return sp != null && sp.getBoolean(KEY_ENABLED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 一趟怎么算完（2026-12-28 车主定，默认「开主驾门」）：
     * 车主开去加油，人不下车只是熄火再点火，应该还是同一趟；真下车（开主驾门）才算这一趟完了。
     * 想按老习惯「一熄火就切一趟」的，在行程日志页把选项拨到「发动机熄火」。
     */
    public static boolean isDoorCut() {
        if (appContext == null) {
            return true;
        }
        try {
            SharedPreferences sp = PrefUtils.getAppPreferences(appContext);
            if (sp == null) {
                return true;
            }
            return !CUT_ENGINE.equals(sp.getString(KEY_CUT_MODE, CUT_DOOR));
        } catch (Throwable t) {
            return true;
        }
    }

    /** 车主在行程日志页切「开主驾门 / 发动机熄火」：马上生效（这一趟接下来的熄火、点火就按新规则判）。 */
    public static synchronized String setCutMode(String mode) {
        String m = CUT_ENGINE.equals(mode) ? CUT_ENGINE : CUT_DOOR;
        try {
            if (appContext != null) {
                SharedPreferences sp = PrefUtils.getAppPreferences(appContext);
                if (sp != null) {
                    sp.edit().putString(KEY_CUT_MODE, m).apply();
                }
            }
        } catch (Throwable ignored) {
        }
        String tip = CUT_ENGINE.equals(m)
                ? "已改成按发动机熄火切分：挂 P 挡熄火就算一趟完，再点火另起一趟"
                : "已改成按开主驾门切分：熄火后不下车（加油、等人）再点火还算同一趟";
        AppLogger.diag(MODULE, "行程日志切分方式拨到「"
                + (CUT_ENGINE.equals(m) ? "发动机熄火" : "开主驾门") + "」：" + tip);
        JSONObject o = stateObject();
        try {
            o.put("toast", tip);
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    /**
     * 车主在「行程」弹窗里拨开关（1.0.80 改）：拨动只改偏好，不掐断、不重开当前这条。
     * 「开」在行程开始那一刻才生效（钥匙唤醒建预行程 / 点火时补建预行程），
     * 「关」在当前这条自然收尾（下车断电）后才生效，下一条行程起不再记。
     */
    public static synchronized String setEnabled(boolean on) {
        try {
            if (appContext != null) {
                SharedPreferences sp = PrefUtils.getAppPreferences(appContext);
                if (sp != null) {
                    sp.edit().putBoolean(KEY_ENABLED, on).apply();
                }
            }
        } catch (Throwable ignored) {
        }
        boolean active = !closed && tripDir != null;
        String tip;
        if (on) {
            tip = active
                    ? "已打开：这一趟照常记完，下一趟也接着记"
                    : "已打开：下一次上车解锁就开始记";
        } else if (!active) {
            tip = "已关闭：以后都不记了";
        } else {
            tip = "已关闭：这一趟照常记完，下一趟起不再记";
        }
        AppLogger.diag(MODULE, "行程日志开关拨到「" + (on ? "开" : "关") + "」：" + tip);
        JSONObject o = stateObject();
        try {
            o.put("toast", tip);
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    public static String enabledStateJson() {
        return stateObject().toString();
    }

    /** 开关状态 + 当前这条的真实处境，界面按这个显示「已开启·正在记录 / 已开启·等下次点火 / 已关闭·本条还在记」。 */
    private static JSONObject stateObject() {
        JSONObject o = new JSONObject();
        try {
            o.put("enabled", isEnabled());
            o.put("recording", !closed && tripDir != null);
            o.put("ignited", !closed && tripDir != null && ignited);
            o.put("pretrip", !closed && tripDir != null && !ignited);
            o.put("cutMode", isDoorCut() ? CUT_DOOR : CUT_ENGINE);
        } catch (Throwable ignored) {
        }
        return o;
    }

    // ==========================================================================
    // 生命周期
    // ==========================================================================

    /** 服务启动（钥匙唤醒后助手自启）时调用：先把上一条没走完的行程结清，再开新的预行程。 */
    public static synchronized void startPreTrip(Context context) {
        if (context != null) {
            try {
                appContext = context.getApplicationContext();
            } catch (Throwable ignored) {
            }
        }
        if (!closed) {
            return;
        }
        if (!isEnabled()) {
            return;
        }
        try {
            File root = tripRoot();
            if (!root.isDirectory() && !root.mkdirs()) {
                return;
            }

            // 1) 先把历史文件夹全部理顺（老的时间目录搬进空槽 / 补完成标记 / 补结束时刻）
            migrateLegacyDirs(root);
            File resume = settleStaleTrips(root);

            // 2) 上次进程被杀得急（5 分钟内还在写）：接着写同一条行程，不重复开新条
            if (resume != null && withinResumeWindow(dirLastModified(resume))) {
                resumeTrip(resume);
                return;
            }

            // 3) 开新的预行程（点火之后转正）
            if (!startNewTrip(false)) {
                return;
            }
            AppLogger.diag(MODULE, "行程日志已开预行程：" + tripDir.getName()
                    + "（点火后转正，熄火+主驾开门写完成标记，断电收尾）");
        } catch (Throwable t) {
            closed = true;
            AppLogger.diag(MODULE, "行程日志开预行程失败：" + t.getMessage());
        }
    }

    /** 新建一条行程并开始写盘：目录名恒为固定槽位（1~10），时间只写进 summary.json。 */
    private static boolean startNewTrip(boolean ignitedNow) {
        try {
            File root = tripRoot();
            if (root == null || (!root.isDirectory() && !root.mkdirs())) {
                closed = true;
                return false;
            }
            // 迎宾趟（没点火就被叫醒的那种）单独限额：先把自己最旧的滚到只剩 WELCOME_KEEP-1 条，
            // 给这一趟腾位置。腾不出来（槽位全被正式行程占着）就这一趟不记 —— 正式行程一条都不动。
            if (!ignitedNow) {
                int trimmed = trimWelcome(root);
                if (trimmed == 0 && firstFreeSlot(root) <= 0) {
                    tripDir = null;
                    closed = true;
                    AppLogger.diag(MODULE, "行程日志：槽位都被正式行程占着，这次迎宾趟不记（正式行程一条都不动）");
                    return false;
                }
            }
            int slot = pickSlot(root);
            if (slot <= 0) {
                tripDir = null;   // 没拿到槽位就别留旧句柄，免得点火时误判「还有一条在记」
                closed = true;
                return false;
            }
            tripStartMs = System.currentTimeMillis();
            tripStartElapsedMs = SystemClock.elapsedRealtime();
            tripDir = new File(root, String.valueOf(slot));
            seqNo = nextSeq(root);
            freeBytesAtStart = StorageOps.getFreeBytes();
            if (!tripDir.exists() && !tripDir.mkdirs()) {
                tripDir = null;
                closed = true;
                return false;
            }
            partIndex = 0;
            partBytes = 0;
            pending.setLength(0);
            pendingLines = 0;
            noise = new TripNoiseFilter();
            filteredBase = 0;
            keptBase = 0;
            ignited = ignitedNow;
            ignitionMs = ignitedNow ? tripStartMs : 0;
            engineOffMs = 0;
            doorOpenMs = 0;
            midStops = 0;
            midStopMs = 0L;
            engineOffAutoStop = false;
            resultDecided = -1;
            pendingDoorOpenMs = 0;
            userActiveMs = 0L;
            finaleMode = false;
            writeFailed = false;
            closed = false;
            backfillAccepted = ignitedNow; // 另开的新条不能再补灌开机历史段
            backfillFenceMs = 0L;      // 新条没有栅栏，回放行照旧全收（未点火时）
            backfillNoticeOpen = false;
            if (!openNextPart()) {
                closed = true;
                return false;
            }
            lastFlushMs = System.currentTimeMillis();
            writeSummary();
            startTicker();
            return true;
        } catch (Throwable t) {
            closed = true;
            return false;
        }
    }

    /** 1~10 里第一个空槽（没有就返回 0）。 */
    private static int firstFreeSlot(File root) {
        for (int i = 1; i <= SLOT_COUNT; i++) {
            if (!new File(root, String.valueOf(i)).exists()) {
                return i;
            }
        }
        return 0;
    }

    /**
     * 选一个槽位给新行程用：
     *   1) 有空槽（1~10 里还没有的）直接用空槽；
     *   2) 没有空槽时回收一槽：先「已打包 / 已上传」里最早的一槽（数据已经躺在压缩包里，
     *      删目录不丢东西），没有这样的才回收最旧的一槽；可写空间低于 2GB 时只看最旧，保车机不被写满。
     * 迎宾趟不走这条回收路：它能用的槽位只有「空槽」和「trimWelcome 刚腾出来的槽」，
     * 所以正式行程在结构上不可能被迎宾趟删掉一次。
     * 正在写的这一槽、正在打包的这一槽永远跳过。
     */
    private static int pickSlot(File root) {
        int free = firstFreeSlot(root);
        if (free > 0) {
            return free;
        }
        boolean lowSpace = StorageOps.getFreeBytes() >= 0 && StorageOps.getFreeBytes() < MIN_FREE_BYTES;
        File victim = null;
        boolean victimPacked = false;
        long victimStart = Long.MAX_VALUE;
        File packedVictim = null;
        long packedStart = Long.MAX_VALUE;
        for (int i = 1; i <= SLOT_COUNT; i++) {
            File d = new File(root, String.valueOf(i));
            if (!d.isDirectory()) {
                continue;
            }
            if (tripDir != null && !closed && tripDir.getAbsolutePath().equals(d.getAbsolutePath())) {
                continue;
            }
            if (zipping && String.valueOf(i).equals(zipDirName)) {
                continue;
            }
            JSONObject sum = readSummary(d);
            boolean packed = sum.optBoolean("packed", false) || sum.optBoolean("uploaded", false);
            long start = sum.optLong("startMs", dirLastModified(d));
            if (start < victimStart) {
                victim = d;
                victimStart = start;
                victimPacked = packed;
            }
            if (packed && start < packedStart) {
                packedVictim = d;
                packedStart = start;
            }
        }
        if (victim == null) {
            return 0;
        }
        // 空间紧张时只认最旧的那一槽；空间够用时优先回收「已打包 / 已上传」的（压缩包还在，删目录不丢数据）
        if (!lowSpace && packedVictim != null) {
            victim = packedVictim;
            victimStart = packedStart;
            victimPacked = true;
        }
        String why = lowSpace ? "可写空间不足 2GB" : (victimPacked ? "已打包/已上传" : "最旧");
        deleteRecursive(victim);
        AppLogger.diag(MODULE, "行程日志：槽位 " + victim.getName() + " 已回收（" + why + "），"
                + "开始时间 " + fmtHuman(victimStart));
        try {
            return Integer.parseInt(victim.getName());
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 这一趟是不是「纯唤醒」（钥匙把车叫醒，人没上车）：全程没点火，门没开、屏没点、也没拍过打包。
     * 只看有没有人真用车机，不看时长 —— 坐进去点了两下屏就算上车，站车外听 20 分钟歌只要没动过车机就算纯唤醒。
     * 老版本时间命名的目录一律不算（它们是最早那批真实行程）。
     */
    private static boolean isWelcomeTrip(File dir, JSONObject sum) {
        if (dir == null || isLegacyDirName(dir.getName())) {
            return false;
        }
        if (sum == null) {
            sum = readSummary(dir);
        }
        long start = sum.optLong("startMs", 0L);
        // 读不到 summary（断电正好撞上写盘）或没有开始时间：一律当正式行程保护起来。
        // 宁可多占一个槽位，也绝不把一条真行程误判成纯唤醒删掉。
        if (start <= 0L) {
            return false;
        }
        // 收尾时已经判过结果的，直接按结果算（0 = 没上车 = 纯唤醒）
        int result = sum.optInt("result", -1);
        if (result >= 0) {
            return result == WakeLogStore.RESULT_NONE;
        }
        // 还没收尾的老目录：没有点火，且没人动过车机，才算纯唤醒
        if (sum.optBoolean("ignited", false) || sum.optLong("ignitionMs", 0L) > 0L
                || sum.optLong("engineOffMs", 0L) > 0L) {
            return false;
        }
        return sum.optLong("userActiveMs", 0L) <= 0L
                && sum.optLong("doorOpenMs", 0L) <= 0L
                && !sum.optBoolean("packed", false);
    }

    /** 把迎宾趟压到 WELCOME_KEEP-1 条（给新的一趟腾位置）：只删迎宾趟自己，正式行程一个都不碰。返回删掉几条。 */
    private static int trimWelcome(final File root) {
        int removed = 0;
        try {
            File[] dirs = root == null ? null : root.listFiles();
            if (dirs == null) {
                return 0;
            }
            List<File> list = new ArrayList<>();
            for (File d : dirs) {
                if (!d.isDirectory() || d.getName().startsWith(".")) {
                    continue;
                }
                if (tripDir != null && !closed && tripDir.getAbsolutePath().equals(d.getAbsolutePath())) {
                    continue;
                }
                if (zipping && d.getName().equals(zipDirName)) {
                    continue;
                }
                if (isWelcomeTrip(d, null)) {
                    list.add(d);
                }
            }
            // 留下最近的 WELCOME_KEEP-1 条（给新的一趟腾一个位置出来）
            if (list.size() < WELCOME_KEEP) {
                return 0;
            }
            Collections.sort(list, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(readSummary(a).optLong("startMs", dirLastModified(a)),
                            readSummary(b).optLong("startMs", dirLastModified(b)));
                }
            });
            while (list.size() >= WELCOME_KEEP) {
                File old = list.remove(0);
                if (deleteRecursive(old)) {
                    removed++;
                    AppLogger.diag(MODULE, "行程日志：迎宾趟只留 " + WELCOME_KEEP + " 条，已滚动清掉最旧的一条（只清迎宾趟，正式行程不动）");
                }
            }
        } catch (Throwable ignored) {
        }
        return removed;
    }

    /** 全局序号：所有槽里 summary.seq 的最大值 + 1（只增不减，槽被回收也不会回头复用序号）。 */
    private static int nextSeq(File root) {
        int max = 0;
        try {
            File[] dirs = root == null ? null : root.listFiles();
            if (dirs != null) {
                for (File d : dirs) {
                    if (d.isDirectory() && !d.getName().startsWith(".")) {
                        int s = readSummary(d).optInt("seq", 0);
                        if (s > max) {
                            max = s;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return max + 1;
    }

    /** 是不是老版本的时间目录（yyyyMMdd_HHmmss）。 */
    private static boolean isLegacyDirName(String name) {
        return name != null && name.length() >= 15 && name.charAt(8) == '_'
                && folderStartMs(name) > 0L;
    }

    /**
     * 升级首启的一次性搬迁：老版本按时间命名的目录按开始时间倒序（新的先搬）搬进空槽，
     * 同时把 summary 的 folder 改成槽位名、补上 seq；槽位满了之后剩下的老目录原样保留不删，
     * 列表里照常能看到（标「旧格式」），由车主自己决定删不删。
     */
    private static void migrateLegacyDirs(File root) {
        try {
            File[] dirs = root == null ? null : root.listFiles();
            if (dirs == null) {
                return;
            }
            List<File> legacy = new ArrayList<>();
            for (File d : dirs) {
                if (d.isDirectory() && isLegacyDirName(d.getName())) {
                    legacy.add(d);
                }
            }
            if (legacy.isEmpty()) {
                return;
            }
            Collections.sort(legacy, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return b.getName().compareTo(a.getName());
                }
            });
            int seq = nextSeq(root);
            int moved = 0;
            for (File d : legacy) {
                int slot = 0;
                for (int i = 1; i <= SLOT_COUNT; i++) {
                    if (!new File(root, String.valueOf(i)).exists()) {
                        slot = i;
                        break;
                    }
                }
                if (slot <= 0) {
                    break;   // 槽位满了：剩下的老目录原样不动
                }
                File target = new File(root, String.valueOf(slot));
                if (!d.renameTo(target)) {
                    continue;
                }
                JSONObject sum = readSummary(target);
                if (sum.length() == 0) {
                    sum.put("startMs", folderStartMs(d.getName()));
                    sum.put("startTime", fmtHuman(sum.optLong("startMs", 0L)));
                }
                sum.put("folder", String.valueOf(slot));
                sum.put("seq", seq++);
                writeJson(new File(target, "summary.json"), sum);
                moved++;
            }
            if (moved > 0) {
                AppLogger.diag(MODULE, "行程日志：把 " + moved + " 条老的时间目录搬进固定槽位 1~" + SLOT_COUNT);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean withinResumeWindow(long lastModifiedMs) {
        if (lastModifiedMs <= 0) {
            return false;
        }
        return System.currentTimeMillis() - lastModifiedMs <= RESUME_WINDOW_MS;
    }

    private static long dirLastModified(File dir) {
        long max = 0;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.lastModified() > max) {
                    max = f.lastModified();
                }
            }
        }
        return max;
    }

    private static long tripSortKey(File d) {
        long start = readSummary(d).optLong("startMs", 0L);
        if (start <= 0L && isLegacyDirName(d.getName())) {
            start = folderStartMs(d.getName());
        }
        if (start <= 0L) {
            start = dirLastModified(d);
        }
        return start;
    }

    private static boolean hasAnyPart(File d) {
        File[] files = d == null ? null : d.listFiles();
        if (files != null) {
            for (File f : files) {
                String n = f.getName();
                if (n.startsWith("part_")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 【容错核心】下次唤醒时把所有历史行程文件夹理顺一遍，返回唯一允许续写的候选（可为 null）。
     *
     * 判定顺序（任何一步拿不准都往「保留」那边倒，绝不误删真实行程）：
     *   1. 有完成标记 trip_done.json        → 已结束，补时刻，不再续写
     *   2. 没标记但 summary 记过开门时刻     → 同上（补写标记后按已结束处理）
     *   3. 没标记但点火过                    → 记为续写候选（只认最新的一条）
     *   4. 从未点火（哪怕几十秒）            → 一律保留，标「未点火」收尾，不再丢弃
     *   5. 空壳目录（无 summary 又没有任何分段）→ 只是残留，清掉
     */
    private static File settleStaleTrips(File root) {
        File[] dirs = root == null ? null : root.listFiles();
        if (dirs == null || dirs.length == 0) {
            return null;
        }
        List<File> list = new ArrayList<>();
        for (File d : dirs) {
            if (d.isDirectory() && !d.getName().startsWith(".")) {
                list.add(d);
            }
        }
        Collections.sort(list, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long ka = tripSortKey(a);
                long kb = tripSortKey(b);
                if (ka != kb) {
                    return Long.compare(kb, ka);
                }
                return b.getName().compareTo(a.getName());
            }
        });
        File resume = null;
        for (File d : list) {
            try {
                JSONObject sum = readSummary(d);
                boolean hasSummary = sum.length() > 0;
                boolean marker = hasMarker(d);
                long doorMs = sum.optLong("doorOpenMs", 0);
                boolean wasIgnited = sum.optBoolean("ignited", false) || sum.optLong("ignitionMs", 0) > 0;

                if (marker || doorMs > 0) {
                    finalizeDir(d, marker ? "开机确认断电" : "补写完成标记", "开机发现这条已跑完");
                    continue;
                }
                if (wasIgnited) {
                    if (resume == null) {
                        resume = d;   // 只留最新一条候选，稍后由调用方按时间窗口决定续写还是补收尾
                    } else {
                        finalizeDir(d, "上次异常中断", "同一时刻有多条未收尾行程，除最新一条外一律收尾");
                    }
                    continue;
                }
                if (!hasSummary && !hasAnyPart(d)) {
                    deleteRecursive(d);
                    AppLogger.diag(MODULE, "行程日志：残留空目录（无 summary 也无分段），已清掉：" + d.getName());
                } else {
                    finalizeDir(d, "未点火", "全程没点火，按未点火行程保留");
                }
            } catch (Throwable ignored) {
            }
        }
        if (resume != null && !withinResumeWindow(dirLastModified(resume))) {
            finalizeDir(resume, "上次异常中断", "超过续写窗口，按中断收尾");
            resume = null;
        }
        return resume;
    }

    /** 续写：同一个文件夹往下接分段，不在新开一条行程。 */
    private static void resumeTrip(File dir) {
        JSONObject sum = readSummary(dir);
        tripDir = dir;
        tripStartMs = sum.optLong("startMs", dirLastModified(dir));
        seqNo = sum.optInt("seq", 0);
        freeBytesAtStart = sum.optLong("freeBytes", -1L);
        tripStartElapsedMs = 0L;   // 续写：上次开机过了多久不知道，对时修正交给日志里的跳变去算
        ignitionMs = sum.optLong("ignitionMs", 0);
        engineOffMs = sum.optLong("engineOffMs", 0);
        // 脏值自愈：熄火时刻早于点火时刻，物理上不可能 —— 这是 1.0.114 之前「还没点火就把
        // 钥匙 OFF 当成熄火」写下的假值，留着会让后面一有车速就误判成「熄火后又点火」切成两趟。
        if (engineOffMs > 0L && ignitionMs > 0L && engineOffMs < ignitionMs) {
            engineOffMs = 0L;
            AppLogger.diag(MODULE, "行程日志：清掉不合法的熄火时刻（早于点火时刻），按「一直在开」续写");
            writeSummary();
        }
        doorOpenMs = sum.optLong("doorOpenMs", 0);
        midStops = sum.optInt("midStops", 0);
        midStopMs = sum.optLong("midStopMs", 0L);
        engineOffAutoStop = false;
        userActiveMs = sum.optLong("userActiveMs", 0L);
        ignited = sum.optBoolean("ignited", ignitionMs > 0);
        finaleMode = false;      // 有开门记录的不会走到这里（已在 settle 里收尾）
        pendingDoorOpenMs = 0;
        resultDecided = -1;
        writeFailed = false;
        closed = false;
        backfillAccepted = false;   // 续写允许补回断档：由下面算出的时间栅栏控制，不会重复灌入
        backfillNoticeOpen = false;
        pending.setLength(0);
        pendingLines = 0;
        noise = new TripNoiseFilter();
        filteredBase = sum.optLong("filteredLines", 0);
        keptBase = sum.optLong("keptLines", 0);
        // 找到最大分段号，按追加方式续写
        int maxPart = 0;
        File lastPart = null;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                String n = f.getName();
                if (n.startsWith("part_") && n.endsWith(".log")) {
                    int idx = parsePartIndex(n);
                    if (idx >= maxPart) {
                        maxPart = idx;
                        lastPart = f;
                    }
                }
            }
        }
        partIndex = maxPart;
        partFile = lastPart;
        partBytes = lastPart == null ? 0 : lastPart.length();
        // 栅栏＝上次已写盘最后一行的日志时间，只补比它新的回放行（升级那十几秒就在其中）
        backfillFenceMs = lastStampOf(lastPart);
        boolean ok;
        if (lastPart == null) {
            ok = openNextPart();
        } else if (partBytes >= PART_MAX_BYTES) {
            ok = openNextPart();
        } else {
            ok = openWriter(lastPart, true);
            if (!ok) {
                ok = openNextPart();
            }
        }
        if (!ok) {
            closed = true;
            return;
        }
        // 上次没压完的旧分段，排队补压（正在追加的那一段不压）
        if (files != null) {
            String keep = partFile == null ? "" : partFile.getName();
            for (File f : files) {
                if (f.getName().startsWith("part_") && f.getName().endsWith(".log")
                        && !f.getName().equals(keep)) {
                    enqueueCompress(f);
                }
            }
        }
        lastFlushMs = System.currentTimeMillis();
        writeSummary();
        startTicker();
        AppLogger.diag(MODULE, "行程日志续写上次未收尾的行程：" + dir.getName()
                + "（分段=" + partIndex + "，已点火=" + ignited + "）");
    }

    private static int parsePartIndex(String name) {
        try {
            int start = "part_".length();
            int end = name.lastIndexOf(".log");
            return Integer.parseInt(name.substring(start, end));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 点火（怠速/行驶）＝预行程转正；上一段已结束的则另开新行程。 */
    public static synchronized void markIgnition(String reason) {
        // 开关在「行程开始」这一刻才生效：车主上车拨了开、之前又没在记，点火就把预行程补起来
        // （closed 也算「没在记」：上一趟被收尾/这次迎宾趟没记成，后面真点火了必须补上一条）
        if ((tripDir == null || closed) && isEnabled()) {
            startPreTrip(null);
        }
        if (tripDir == null || closed) {
            return;
        }
        syncClockIfNeeded();
        if (!ignited) {
            ignited = true;
            ignitionMs = System.currentTimeMillis();
            writeSummary();
            AppLogger.diag(MODULE, "行程日志：预行程转正式行程（点火，原因=" + reason + "）");
            return;
        }
        // 已经点过火，再收到点火信号只有三种真情况：
        // a) 主驾已开门（行程完成，正在写断电前黑盒段）→ 上一段结束，另开新条
        // b) 熄过火但没开门、人还在车上（加油、等人），按「开主驾门」切分 → 还是同一趟（1.1.2 起）
        // c) 熄过火没开门、按「发动机熄火」切分（或刚才那是等红灯自动启停）→ 上一段结束，另开新条
        if (finaleMode || engineOffMs > 0) {
            boolean autoStop = engineOffAutoStop;
            if (!finaleMode && (isDoorCut() || autoStop)) {
                long stopMs = engineOffMs;
                long dur = Math.max(0L, System.currentTimeMillis() - stopMs);
                if (!autoStop) {
                    midStops++;
                    midStopMs += dur;
                }
                engineOffMs = 0;
                engineOffAutoStop = false;
                writeSummary();
                AppLogger.diag(MODULE, "行程日志：" + (autoStop ? "等红灯自动启停后又点火" : "中途熄火后又点火")
                        + "（原因=" + reason + "），按开主驾门切分仍算同一趟"
                        + (midStops > 0 ? "（中途熄火 " + midStops + " 次，共 " + formatDuration(midStopMs) + "）" : ""));
                return;
            }
            String by = finaleMode
                    ? (isDoorCut() ? "开车门后再次点火" : "熄火后再次点火")
                    : "熄火后未开车门再次点火";
            closeCurrentTrip(by, reason);
            if (startNewTrip(true)) {
                AppLogger.diag(MODULE, "行程日志：上一段已收尾（" + by + "），已另开新行程 "
                        + tripDir.getName() + "（点火态直接转正）");
            }
            return;
        }
        AppLogger.diag(MODULE, "行程日志：点火信号重复（原因=" + reason + "），仍是同一条行程");
    }

    /** 熄火：只记时刻，日志继续写。 */
    /**
     * 车主真动了车机（点屏幕、拍打包）：这一趟立刻从「纯唤醒」升格成「上车 · 用车机」。
     * 只记第一次，后面的重复直接返回，避免每点一下都写一次盘。
     */
    public static synchronized void markUserActivity(String reason) {
        if (tripDir == null || closed) {
            return;
        }
        if (userActiveMs > 0L) {
            return;
        }
        userActiveMs = System.currentTimeMillis();
        writeSummary();
        // 【2026-12-24 实车 297449】原话不分场景一律说「按『上车 · 用车机』记」，
        //   可这趟是点了火开出去的，结果本来就是「已点火出发」——会误导看日志的人。
        boolean drive = ignited || ignitionMs > 0L || engineOffMs > 0L;
        AppLogger.diag(MODULE, "行程日志：这一趟有人用了车机（" + (reason == null ? "点屏幕" : reason) + "）"
                + (drive ? "，已点火出发，结果不变" : "，按「上车 · 用车机」记，不算纯唤醒"));
    }

    public static synchronized void markEngineOff(String reason) {
        markEngineOff(reason, false);
    }

    /**
     * @param autoStop 这次熄火时挡位不在 P（等红灯自动启停）：不算真熄火，不切趟、不计中途熄火。
     *                 「按发动机熄火」切分下尤其要靠它，否则等一个红灯就切一趟。
     */
    public static synchronized void markEngineOff(String reason, boolean autoStop) {
        if (tripDir == null || closed) {
            return;
        }
        if (engineOffMs > 0) {
            return;
        }
        // 还没点火就送来的「熄火」是假信号（钥匙 OFF / 熄火瞬间报文，发动机根本没着过）：
        // 记下去就会变成「熄火后又点火」，一趟真实行程被切成两趟（1.0.114 实车 146170 / 104252）。
        if (!ignited) {
            AppLogger.diag(MODULE, "行程日志：还没点火，不记熄火时刻（原因=" + reason + "）");
            return;
        }
        syncClockIfNeeded();
        engineOffMs = System.currentTimeMillis();
        engineOffAutoStop = autoStop;
        writeSummary();
        AppLogger.diag(MODULE, "行程日志：记录熄火时刻（原因=" + reason + "）"
                + (autoStop ? "，挡位不在 P 按等红灯自动启停算，不算一趟结束"
                            : "，日志继续写到车机断电"));
        // 有人先开门、后熄火（停车时先拉开车门再按熄火）：熄火后 2 分钟内补判为行程完成
        if (pendingDoorOpenMs > 0 && !finaleMode && ignited
                && engineOffMs - pendingDoorOpenMs <= 120_000L) {
            enterFinale("熄火（此前已打开主驾门）");
            return;
        }
        // 按「发动机熄火」切分：挂 P 挡的真熄火就是这一趟结束（等红灯自动启停不算）
        if (!isDoorCut() && !autoStop) {
            enterFinale("发动机熄火", "熄火（按发动机熄火切分）", engineOffMs);
        }
    }

    /**
     * 打开主驾驶车门：只有在「已经点火并且已经熄火」时才算行程完成。
     * 未点火（上车测试）或发动机还在转（中途下人）都只做记录，不结束行程。
     */
    public static synchronized void markTripEnd(String reason) {
        if (tripDir == null || closed || finaleMode) {
            return;
        }
        syncClockIfNeeded();
        if (!ignited) {
            AppLogger.diag(MODULE, "行程日志：预行程期间开主驾门（原因=" + reason + "），未点火不结束行程");
            return;
        }
        if (engineOffMs <= 0) {
            // 顺序反过来（先开门、后熄火）：先记下开门时刻，熄火那一刻再补判完成
            pendingDoorOpenMs = System.currentTimeMillis();
            AppLogger.diag(MODULE, "行程日志：主驾门开启但发动机还在运转（原因=" + reason
                    + "），先记下开门时刻，熄火后再判定行程完成");
            return;
        }
        enterFinale(reason);
    }

    /** 行程完成：写完成标记 → 关文件 → 重新打开句柄写断电前的黑盒段。 */
    private static void enterFinale(String reason) {
        enterFinale("主驾门开启", reason, 0L);
    }

    /**
     * @param by        完成标记里写的原因：主驾门开启 / 发动机熄火
     * @param endMsHint 结束时刻（按发动机熄火切分时用熄火那一刻；0＝现在）
     */
    private static void enterFinale(String by, String reason, long endMsHint) {
        if (tripDir == null || closed || finaleMode) {
            return;
        }
        syncClockIfNeeded();
        finaleMode = true;
        doorOpenMs = (endMsHint > 0) ? endMsHint
                : (pendingDoorOpenMs > 0 ? pendingDoorOpenMs : System.currentTimeMillis());
        pendingDoorOpenMs = 0;
        try {
            flushNow();
        } catch (Throwable ignored) {
        }
        // 先落完成标记（fsync），再关文件：标记落盘就证明这条跑完了
        writeMarker(tripDir, by, reason, doorOpenMs);
        closeWriter();
        writeSummary();
        // 重新打开写入句柄，继续写「人下车→车机断电」这段黑盒日志
        boolean reopened = partFile != null && openWriter(partFile, true);
        if (!reopened) {
            openNextPart();
        }
        AppLogger.diag(MODULE, "行程日志：行程完成（" + by + "，原因=" + reason
                + "），已写完成标记，进入收尾阶段写到车机断电，文件夹="
                + (tripDir == null ? "?" : tripDir.getName()));
    }

    /** 车机断电/服务销毁/关开关：收尾关文件；从未点火的预行程整段丢弃。 */
    public static synchronized void shutdown(String reason) {
        if (tripDir == null || closed) {
            return;
        }
        try {
            flushNow();
        } catch (Throwable ignored) {
        }
        try {
            if (!ignited) {
                // 2026-12-22 车主定：解锁之后全程没点火也照样保留，不再当空跑丢掉
                closeCurrentTrip("未点火", reason);
            } else {
                closeCurrentTrip("整车断电", reason);
            }
        } catch (Throwable ignored) {
        }
        tripDir = null;
        partFile = null;
        closed = true;
        finaleMode = false;
        stopTicker();
        pruneOldZips();
    }

    /**
     * 结束当前这条行程：刷盘 → 补完成标记（没有才补）→ 关文件 → summary 写「已结束」。
     */
    private static void closeCurrentTrip(String finalizedBy, String reason) {
        if (tripDir == null) {
            return;
        }
        syncClockIfNeeded();
        File dir = tripDir;
        long endMs = doorOpenMs > 0 ? doorOpenMs : System.currentTimeMillis();
        // 【2026-12-24】结果必须先判、再补 doorOpenMs：补完再判会把没开过门的纯唤醒
        // 一律判成「上车 · 用车机」，纯唤醒就又混回行程列表了（见 resultDecided 注释）。
        if (resultDecided < 0) {
            try {
                JSONObject snap = readSummary(dir);
                snap.put("ignited", ignited);
                snap.put("ignitionMs", ignitionMs);
                snap.put("engineOffMs", engineOffMs);
                snap.put("doorOpenMs", doorOpenMs);
                snap.put("userActiveMs", userActiveMs);
                resultDecided = resultOf(snap);
            } catch (Throwable ignored) {
            }
        }
        if (doorOpenMs <= 0) {
            doorOpenMs = endMs;
        }
        try {
            flushNow();
        } catch (Throwable ignored) {
        }
        if (!hasMarker(dir)) {
            writeMarker(dir, finalizedBy, reason, endMs);
        }
        closeWriter();
        partFile = null;
        closed = true;
        finaleMode = false;
        compressAllLogsInDir(dir);   // 收尾这段最后的分段也压掉，省体积
        writeSummary();
        AppLogger.diag(MODULE, "行程日志：行程结束（" + finalizedBy + "，原因=" + reason
                + "），文件夹=" + (tripDir == null ? "?" : tripDir.getName()) + "，分段=" + partIndex);
    }

    // ==========================================================================
    // 完成标记
    // ==========================================================================

    private static File markerFile(File dir) {
        return dir == null ? null : new File(dir, MARKER_NAME);
    }

    private static boolean hasMarker(File dir) {
        File f = markerFile(dir);
        return f != null && f.isFile() && f.length() > 0;
    }

    /** 写完成标记并 fsync 落盘：这是「这条行程跑完了」的唯一硬证明，突然断电也不丢。 */
    private static void writeMarker(File dir, String by, String reason, long endMs) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        try {
            JSONObject o = new JSONObject();
            o.put("done", true);
            o.put("finalizedBy", by);
            o.put("reason", reason == null ? "" : reason);
            o.put("endMs", endMs);
            o.put("endTime", fmtHuman(endMs));
            o.put("startTime", fmtHuman(tripStartMs));
            o.put("parts", partIndex);
            o.put("filteredLines", filteredBase + (noise == null ? 0 : noise.droppedLines()));
            o.put("keptLines", keptBase + (noise == null ? 0 : noise.writtenLines()));
            o.put("appVersion", app.onepve.geely2022.BuildConfig.VERSION_NAME);
            writeJsonSynced(markerFile(dir), o);
        } catch (Throwable t) {
            AppLogger.diag(MODULE, "行程日志：完成标记写入失败（不影响日志本体）：" + t.getMessage());
        }
    }

    /** 对历史文件夹补收尾：补标记、补结束时刻、summary 改「已结束」。 */
    private static void finalizeDir(File dir, String finalizedBy, String reason) {
        try {
            compressAllLogsInDir(dir);   // 上次没压完的明文分段，收尾时一并补压
            JSONObject sum = readSummary(dir);
            long startMs = sum.optLong("startMs", 0L);
            long endMs = sum.optLong("doorOpenMs", 0);
            if (endMs <= 0) {
                endMs = sum.optLong("engineOffMs", 0);
            }
            if (endMs <= 0) {
                endMs = dirLastModified(dir);
            }
            if (endMs <= 0) {
                endMs = System.currentTimeMillis();
            }
            // 结果必须在下面「补开门时刻」之前判：补写会把 doorOpenMs 填成结束时刻，判完就不准了
            // 收尾时已经判过的（summary 里带 result）直接沿用，不再按补过的 doorOpenMs 重算
            int result = sum.optInt("result", -1);
            if (result < 0) {
                result = resultOf(sum);
            }
            if (!hasMarker(dir)) {
                JSONObject mk = new JSONObject();
                mk.put("done", true);
                mk.put("finalizedBy", finalizedBy);
                mk.put("reason", reason == null ? "" : reason);
                mk.put("endMs", endMs);
                mk.put("endTime", fmtHuman(endMs));
                mk.put("startTime", fmtHuman(sum.optLong("startMs", 0)));
                mk.put("parts", sum.optInt("parts", 0));
                mk.put("appVersion", app.onepve.geely2022.BuildConfig.VERSION_NAME);
                writeJsonSynced(new File(dir, MARKER_NAME), mk);
            }
            sum.put("state", "未点火".equals(finalizedBy) ? "未点火" : "已结束");
            sum.put("finalizedBy", finalizedBy);
            sum.put("result", result);
            if (sum.optLong("doorOpenMs", 0) <= 0) {
                sum.put("doorOpenMs", endMs);
                sum.put("doorOpenTime", fmtHuman(endMs));
            }
            writeJson(new File(dir, "summary.json"), sum);
            // 每一趟都进唤醒记录（表格显示的就是这些），纯唤醒不进行程列表
            WakeLogStore.record(startMs > 0L ? startMs : endMs, endMs, result, dir.getName());
            WakeLogStore.pruneExpired();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 这一趟的结果：点火（或熄火过）= 上车出发；开过门 / 点过屏幕 / 拍过打包 = 上车用车机；
     * 一件都没有 = 纯钥匙唤醒（人没上车）。
     */
    private static int resultOf(JSONObject sum) {
        if (sum.optBoolean("ignited", false) || sum.optLong("ignitionMs", 0L) > 0L
                || sum.optLong("engineOffMs", 0L) > 0L) {
            return WakeLogStore.RESULT_DRIVE;
        }
        if (sum.optLong("doorOpenMs", 0L) > 0L || sum.optLong("userActiveMs", 0L) > 0L
                || sum.optBoolean("packed", false)) {
            return WakeLogStore.RESULT_TEST;
        }
        return WakeLogStore.RESULT_NONE;
    }

    // ==========================================================================
    // 写入
    // ==========================================================================

    /**
     * 从 "MM-dd HH:mm:ss.SSS" 形式的行首取时间戳；解析不出来返回 0。
     */
    private static long parseLineStampMs(String line) {
        if (line == null || line.isEmpty()) return 0L;
        Matcher m = P_LINE_TS.matcher(line);
        if (!m.find()) return 0L;
        try {
            Calendar c = Calendar.getInstance();
            c.set(Calendar.MONTH, Integer.parseInt(m.group(1)) - 1);
            c.set(Calendar.DAY_OF_MONTH, Integer.parseInt(m.group(2)));
            c.set(Calendar.HOUR_OF_DAY, Integer.parseInt(m.group(3)));
            c.set(Calendar.MINUTE, Integer.parseInt(m.group(4)));
            c.set(Calendar.SECOND, Integer.parseInt(m.group(5)));
            c.set(Calendar.MILLISECOND, Integer.parseInt(m.group(6)));
            return c.getTimeInMillis();
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 同上，但年份显式指定：日志行首没有年份，修补旧行程时要分别按默认时钟年份和真实年份解析。 */
    private static long parseLineStampMs(String line, int year) {
        if (line == null || line.isEmpty()) return 0L;
        Matcher m = P_LINE_TS.matcher(line);
        if (!m.find()) return 0L;
        try {
            Calendar c = Calendar.getInstance();
            c.clear();
            c.set(year, Integer.parseInt(m.group(1)) - 1, Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)),
                    Integer.parseInt(m.group(5)));
            c.set(Calendar.MILLISECOND, Integer.parseInt(m.group(6)));
            return c.getTimeInMillis();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static String formatStamp(long ms) {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(ms));
    }

    /**
     * 读分段文件尾部最后一行的日志时间，作为「续写回填」的栅栏。
     * 只读最后 8KB，不碰大文件。
     */
    private static long lastStampOf(File f) {
        if (f == null || !f.exists() || f.length() <= 0) return 0L;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            int chunk = (int) Math.min(len, 8192L);
            byte[] buf = new byte[chunk];
            raf.seek(len - chunk);
            raf.readFully(buf);
            String[] lines = new String(buf, "UTF-8").split("\n");
            for (int i = lines.length - 1; i >= 0; i--) {
                long st = parseLineStampMs(lines[i]);
                if (st > 0L) return st;
            }
        } catch (Throwable ignored) {
        } finally {
            if (raf != null) {
                try { raf.close(); } catch (Throwable ignored) {}
            }
        }
        return 0L;
    }

    // ==========================================================================
    // 车机对时修正
    // ==========================================================================

    /**
     * 车机刚上电时系统时钟还没对上（实测默认是 2010-01-01 08:00，日志里显示 01-01 08:00），
     * 等网络/GPS 对时后才跳到真实时间。发现时钟已经对上、而本条行程还是按默认时钟记的，
     * 就用单调时钟倒推真实开始时刻，并把文件夹名、summary、完成标记一起改正。
     * 已经按默认时钟记下的旧行程，按日志里「默认时钟 → 真实时间」的跳变点补算。
     */
    private static void syncClockIfNeeded() {
        if (tripDir == null || tripStartMs <= 0L || tripStartMs >= MIN_VALID_MS) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now < MIN_VALID_MS) {
            return;   // 时钟还没对上，再等等
        }
        long corrected = 0L;
        if (tripStartElapsedMs > 0L) {
            long elapsed = SystemClock.elapsedRealtime() - tripStartElapsedMs;
            if (elapsed >= 0L && elapsed < 24L * 3600_000L) {
                corrected = now - elapsed;
            }
        }
        if (corrected < MIN_VALID_MS) {
            corrected = repairStartFromLogs(tripDir, tripStartMs);
        }
        if (corrected < MIN_VALID_MS) {
            corrected = now;   // 实在算不出来，至少别让行程停在默认时钟上
        }
        applyCorrectedStart(corrected);
    }

    /** 把本条行程的所有时刻整体平移到真实时间，并改正文件夹名 / summary / 完成标记。 */
    private static void applyCorrectedStart(long correctedMs) {
        long delta = correctedMs - tripStartMs;
        if (delta <= 0L) {
            return;
        }
        long oldStart = tripStartMs;
        tripStartMs = correctedMs;
        if (ignitionMs > 0L) ignitionMs += delta;
        if (engineOffMs > 0L) engineOffMs += delta;
        if (doorOpenMs > 0L) doorOpenMs += delta;
        if (pendingDoorOpenMs > 0L) pendingDoorOpenMs += delta;
        fixMarkerClock(delta);
        writeSummary();
        AppLogger.diag(MODULE, "行程日志：车机对时后把行程开始时间从默认时钟 " + fmtHuman(oldStart)
                + " 修正为 " + fmtHuman(tripStartMs));
    }

    /** 完成标记里的开始时间（以及默认时钟记下的结束时间）一起改对。 */
    private static void fixMarkerClock(long delta) {
        if (tripDir == null || !hasMarker(tripDir)) {
            return;
        }
        try {
            File mkFile = markerFile(tripDir);
            JSONObject mk = readJsonFile(mkFile);
            if (mk == null || mk.length() == 0) {
                return;
            }
            mk.put("startTime", fmtHuman(tripStartMs));
            long endMs = mk.optLong("endMs", 0L);
            if (endMs > 0L && endMs < MIN_VALID_MS) {
                mk.put("endMs", endMs + delta);
                mk.put("endTime", fmtHuman(endMs + delta));
            }
            writeJsonSynced(mkFile, mk);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 从行程自己的日志里找「默认时钟 → 真实时间」的跳变点，倒推这条行程的真实开始时刻。
     * 只用来修补已经按默认时钟记下的行程；找不到跳变返回 0。
     */
    private static long repairStartFromLogs(File dir, long rawStartMs) {
        if (dir == null || rawStartMs <= 0L) {
            return 0L;
        }
        File f = firstPartFile(dir);
        if (f == null) {
            return 0L;
        }
        BufferedReader r = null;
        try {
            java.io.InputStream in = new FileInputStream(f);
            if (f.getName().endsWith(".gz")) {
                in = new GZIPInputStream(in);
            }
            r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            Calendar rawCal = Calendar.getInstance();
            rawCal.setTimeInMillis(rawStartMs);
            int rawYear = rawCal.get(Calendar.YEAR);
            int realYear = Calendar.getInstance().get(Calendar.YEAR);
            long prevRaw = 0L;
            String line;
            int scanned = 0;
            while ((line = r.readLine()) != null && scanned < 5000) {
                long raw = parseLineStampMs(line, rawYear);
                if (raw <= 0L) {
                    continue;
                }
                scanned++;
                if (prevRaw > 0L && raw - prevRaw > 60_000L) {
                    // 这一行的日期已经不是默认时钟那一天了：按真实年份解析它
                    long real = parseLineStampMs(line, realYear);
                    if (real > System.currentTimeMillis() + 86_400_000L) {
                        real = parseLineStampMs(line, realYear - 1);   // 跨年：日志是去年写的
                    }
                    long elapsed = prevRaw - rawStartMs;
                    if (real > 0L && elapsed >= 0L && elapsed < 24L * 3600_000L) {
                        return real - elapsed;
                    }
                    return 0L;
                }
                prevRaw = raw;
            }
        } catch (Throwable ignored) {
        } finally {
            if (r != null) {
                try { r.close(); } catch (Throwable ignored) {}
            }
        }
        return 0L;
    }

    /** 按分段号取第一条能读的分段（part_000.log 优先，其次 .log.gz）。 */
    private static File firstPartFile(File dir) {
        if (dir == null) {
            return null;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return null;
        }
        File best = null;
        int bestIdx = Integer.MAX_VALUE;
        boolean bestGz = true;
        for (File f : files) {
            String n = f.getName();
            if (!n.startsWith("part_")) {
                continue;
            }
            boolean gz = n.endsWith(".log.gz");
            if (!gz && !n.endsWith(".log")) {
                continue;
            }
            int idx = parsePartIndex(n);
            if (idx < bestIdx || (idx == bestIdx && bestGz && !gz)) {
                best = f;
                bestIdx = idx;
                bestGz = gz;
            }
        }
        return best;
    }

    /** 历史行程：开始时刻还是默认时钟的，按日志跳变换算成真实时间并改文件夹名 / summary / 标记。 */
    private static void repairInvalidTime(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        if (tripDir != null && dir.getAbsolutePath().equals(tripDir.getAbsolutePath())) {
            return;   // 当前这条由 syncClockIfNeeded 管
        }
        try {
            JSONObject sum = readSummary(dir);
            long startMs = sum.optLong("startMs", 0L);
            if (startMs <= 0L) {
                startMs = folderStartMs(dir.getName());   // summary 里没写开始时刻：按文件夹名里的开始时间算
            }
            if (startMs <= 0L || startMs >= MIN_VALID_MS) {
                return;
            }
            long corrected = repairStartFromLogs(dir, startMs);
            if (corrected < MIN_VALID_MS) {
                return;
            }
            long delta = corrected - startMs;
            sum.put("startMs", corrected);
            sum.put("startTime", fmtHuman(corrected));
            shiftTimeField(sum, "ignitionMs", "ignitionTime", delta);
            shiftTimeField(sum, "engineOffMs", "engineOffTime", delta);
            shiftTimeField(sum, "doorOpenMs", "doorOpenTime", delta);
            writeJson(new File(dir, "summary.json"), sum);
            File mkFile = markerFile(dir);
            if (mkFile != null && mkFile.isFile() && mkFile.length() > 0) {
                JSONObject mk = readJsonFile(mkFile);
                if (mk != null && mk.length() > 0) {
                    mk.put("startTime", fmtHuman(corrected));
                    long endMs = mk.optLong("endMs", 0L);
                    if (endMs > 0L && endMs < MIN_VALID_MS) {
                        mk.put("endMs", endMs + delta);
                        mk.put("endTime", fmtHuman(endMs + delta));
                    }
                    try {
                        writeJsonSynced(mkFile, mk);
                    } catch (Throwable ignored) {
                    }
                }
            }
            AppLogger.diag(MODULE, "行程日志：按日志里的对时跳变修正历史行程开始时间 "
                    + fmtHuman(startMs) + " → " + fmtHuman(corrected) + "（槽位 " + dir.getName() + "）");
        } catch (Throwable ignored) {
        }
    }

    /** 文件夹名开头的 yyyyMMdd_HHmmss（起始时刻）；解析不出来返回 0。 */
    private static long folderStartMs(String name) {
        if (name == null || name.length() < 15) {
            return 0L;
        }
        try {
            Date d = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(name.substring(0, 15));
            return d == null ? 0L : d.getTime();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static void shiftTimeField(JSONObject o, String msKey, String textKey, long delta) {
        long v = o.optLong(msKey, 0L);
        if (v > 0L && v < MIN_VALID_MS) {
            try {
                o.put(msKey, v + delta);
                o.put(textKey, fmtHuman(v + delta));
            } catch (Throwable ignored) {
            }
        }
    }

    /** 把所有历史行程里时间还是默认时钟的修一遍（改名会改列表顺序，调用方要重新列目录）。 */
    private static void repairAllInvalidTimes() {
        try {
            File root = tripRoot();
            File[] dirs = root == null ? null : root.listFiles();
            if (dirs == null) {
                return;
            }
            for (File d : dirs) {
                if (d.isDirectory() && !d.getName().startsWith(".")) {
                    repairInvalidTime(d);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 读线程逐行调用。isBackfill=true 表示 logcat 回放的历史段：
     * 只接受第一次（开机至今的历史录像），后续通道重建回放一律不再重复灌入。
     */
    public static synchronized void appendLine(String line, boolean isBackfill) {
        if (tripDir == null || closed || writeFailed || line == null) {
            return;
        }
        if (tripStartMs > 0L && tripStartMs < MIN_VALID_MS) {
            syncClockIfNeeded();
        }
        long stampMs = parseLineStampMs(line);
        boolean noticeStart = false;
        if (isBackfill) {
            if (backfillAccepted) {
                return;
            }
            // 续写行程：按栅栏去重，只补比"上次已写盘最后一行"更新的回放行，
            // 这样升级那十几秒能补回来，又不会把已经写过的内容重复灌一遍。
            if (backfillFenceMs > 0L && stampMs > 0L && stampMs <= backfillFenceMs) {
                return;
            }
            noticeStart = backfillFenceMs > 0L && !backfillNoticeOpen;
        } else {
            backfillAccepted = true;
            if (backfillNoticeOpen) {
                backfillNoticeOpen = false;
                pending.append("—— 断档回填结束，以下是实时记录 ——\n");
                pendingLines++;
            }
        }
        String kept = noise == null ? line : noise.filter(line);
        if (kept == null) {
            return;
        }
        if (noticeStart) {
            backfillNoticeOpen = true;
            pending.append("—— 助手升级断档回填开始（上次写到 ").append(formatStamp(backfillFenceMs)).append("）——\n");
            pendingLines++;
        }
        if (kept.indexOf('\n') >= 0) {
            for (String seg : kept.split("\n")) {
                pending.append(seg).append('\n');
                pendingLines++;
            }
        } else {
            pending.append(kept).append('\n');
            pendingLines++;
        }
        if (finaleMode) {
            // 收尾阶段：每 4 条刷一次，尽量不丢熄火/开门之后的后台动作
            if (pendingLines >= FINALE_FLUSH_LINES) {
                flushNow();
            }
            return;
        }
        long now = System.currentTimeMillis();
        if (pending.length() >= FLUSH_BYTES || (pendingLines > 0 && now - lastFlushMs >= FLUSH_INTERVAL_MS)) {
            flushNow();
        }
    }

    private static void flushNow() {
        if (writer == null) {
            // 句柄丢了（改名/切段后没打开成功）：先补开，攒着的内容不能丢
            if (pending.length() > 0 && tripDir != null && !closed) {
                if (partFile == null || !openWriter(partFile, true)) {
                    openNextPart();
                }
            }
            if (writer == null) {
                lastFlushMs = System.currentTimeMillis();
                return;
            }
        }
        if (noise != null) {
            String markers = noise.drainMarkers();
            if (markers != null) {
                pending.append(markers);
                pendingLines++;
            }
        }
        if (pending.length() == 0) {
            lastFlushMs = System.currentTimeMillis();
            return;
        }
        try {
            String block = pending.toString();
            writer.write(block);
            writer.flush();
            partBytes += block.getBytes("UTF-8").length;
            pending.setLength(0);
            pendingLines = 0;
            lastFlushMs = System.currentTimeMillis();
            if (partBytes >= PART_MAX_BYTES) {
                rotate();
            }
        } catch (Throwable t) {
            writeFailed = true;
            AppLogger.diag(MODULE, "行程日志写盘失败，本次行程停止落盘：" + t.getMessage());
        }
    }

    private static void rotate() {
        File finished = partFile;
        closeWriter();
        if (finished != null) {
            enqueueCompress(finished);
        }
        openNextPart();
    }

    // --------------------------------------------------------------------------
    // 分段压缩：内容一字不动，只是把 .log 压成 .log.gz，省 80% 左右体积
    // --------------------------------------------------------------------------

    private static void enqueueCompress(File log) {
        if (log == null || !log.isFile() || log.getName().endsWith(".gz")) {
            return;
        }
        String name = log.getName();
        if (!name.startsWith("part_") || !name.endsWith(".log")) {
            return;
        }
        synchronized (COMPRESS_LOCK) {
            if (!compressQueue.contains(log)) {
                compressQueue.add(log);
            }
        }
    }

    /** 刷盘线程每 5 秒消化最多 2 个分段，避免压缩把 CPU 吃满影响写日志。 */
    private static void drainCompressQueue() {
        for (int i = 0; i < 2; i++) {
            File log;
            synchronized (COMPRESS_LOCK) {
                if (compressQueue.isEmpty()) {
                    return;
                }
                log = compressQueue.remove(0);
            }
            gzipFile(log);
        }
    }

    /** 把一个分段压成同名 .gz，成功后删掉原文件；任何一步失败都保留原文件，数据优先。 */
    private static boolean gzipFile(File log) {
        if (log == null || !log.isFile() || log.getName().endsWith(".gz")) {
            return false;
        }
        File gz = new File(log.getParentFile(), log.getName() + ".gz");
        try {
            if (gz.exists() && gz.length() > 0) {
                // 已经压过一份：原文件是重复的，直接删掉
                log.delete();
                return true;
            }
            byte[] buf = new byte[64 * 1024];
            FileInputStream in = new FileInputStream(log);
            GZIPOutputStream out = new GZIPOutputStream(new FileOutputStream(gz));
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                out.finish();
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            if (gz.length() > 0 && log.length() > gz.length()) {
                log.delete();
                return true;
            }
            // 压出来反而更大（几乎不可能）：留原文件
            gz.delete();
            return false;
        } catch (Throwable t) {
            AppLogger.diag(MODULE, "行程日志：分段压缩失败，保留原文 " + log.getName() + "：" + t.getMessage());
            return false;
        }
    }

    /** 行程结束时把这条行程里剩下的明文分段全部压掉（通常只剩最后一段）。 */
    private static void compressAllLogsInDir(File dir) {
        if (dir == null) {
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            String n = f.getName();
            if (n.startsWith("part_") && n.endsWith(".log")) {
                gzipFile(f);
            }
        }
    }

    private static boolean openNextPart() {
        if (tripDir == null) {
            return false;
        }
        partIndex++;
        partFile = new File(tripDir, String.format(Locale.US, "part_%03d.log", partIndex));
        partBytes = 0;
        boolean ok = openWriter(partFile, false);
        if (!ok) {
            AppLogger.diag(MODULE, "行程日志：新建分段失败 " + partFile.getName());
        }
        return ok;
    }

    private static boolean openWriter(File file, boolean append) {
        try {
            writer = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(file, append), "UTF-8"), 64 * 1024);
            return true;
        } catch (Throwable t) {
            writeFailed = true;
            AppLogger.diag(MODULE, "行程日志：打开文件失败 " + (file == null ? "?" : file.getName())
                    + "：" + t.getMessage());
            return false;
        }
    }

    private static void closeWriter() {
        if (writer != null) {
            try {
                writer.flush();
            } catch (Throwable ignored) {
            }
            try {
                writer.close();
            } catch (Throwable ignored) {
            }
            writer = null;
        }
    }

    /** 定时刷盘：日志安静时也要把攒着的内容落盘，避免突然断电丢一大段。 */
    private static void startTicker() {
        if (tickThread != null && tickThread.isAlive()) {
            return;
        }
        tickThread = new HandlerThread("TripLogFlusher");
        tickThread.start();
        tickHandler = new Handler(tickThread.getLooper());
        tickHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                // 压缩放在锁外做：gzip 几十兆要一两秒，不能卡住日志读取线程
                drainCompressQueue();
                synchronized (TripLogRecorder.class) {
                    // 收尾关闭时只是这一轮不刷盘，绝不能 return 掉自己：
                    // 一旦 return，下一次 start() 看到线程还活着就不会重新排队，刷盘就此永久停摆。
                    if (!closed && tripDir != null) {
                        syncClockIfNeeded();
                        long now = System.currentTimeMillis();
                        if (pendingLines > 0 && (finaleMode || now - lastFlushMs >= FLUSH_INTERVAL_MS)) {
                            flushNow();
                        }
                    }
                }
                if (tickHandler != null) {
                    tickHandler.postDelayed(this, 5_000L);
                }
            }
        }, 5_000L);
    }

    private static void stopTicker() {
        try {
            if (tickHandler != null) {
                tickHandler.removeCallbacksAndMessages(null);
            }
            if (tickThread != null) {
                tickThread.quitSafely();
            }
        } catch (Throwable ignored) {
        }
        tickHandler = null;
        tickThread = null;
    }

    // ==========================================================================
    // summary.json
    // ==========================================================================

    private static JSONObject readSummary(File dir) {
        return readJsonFile(dir == null ? null : new File(dir, "summary.json"));
    }

    private static JSONObject readJsonFile(File f) {
        if (f == null || !f.isFile()) {
            return new JSONObject();
        }
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line);
            }
            r.close();
            return new JSONObject(sb.toString());
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    private static void writeSummary() {
        if (tripDir == null) {
            return;
        }
        try {
            JSONObject old = readSummary(tripDir);
            JSONObject o = new JSONObject();
            o.put("folder", tripDir.getName());
            o.put("seq", seqNo);
            o.put("startMs", tripStartMs);
            o.put("startTime", fmtHuman(tripStartMs));
            o.put("ignitionMs", ignitionMs);
            o.put("ignitionTime", ignitionMs > 0 ? fmtHuman(ignitionMs) : "");
            o.put("engineOffMs", engineOffMs);
            o.put("engineOffTime", engineOffMs > 0 ? fmtHuman(engineOffMs) : "");
            o.put("doorOpenMs", doorOpenMs);
            o.put("doorOpenTime", doorOpenMs > 0 ? fmtHuman(doorOpenMs) : "");
            o.put("userActiveMs", userActiveMs);
            o.put("userActiveTime", userActiveMs > 0 ? fmtHuman(userActiveMs) : "");
            o.put("cutMode", isDoorCut() ? CUT_DOOR : CUT_ENGINE);
            o.put("midStops", midStops);
            o.put("midStopMs", midStopMs);
            o.put("ignited", ignited);
            o.put("done", hasMarker(tripDir));
            o.put("state", stateText());
            if (resultDecided >= 0) {
                o.put("result", resultDecided);
            }
            o.put("parts", partIndex);
            o.put("filteredLines", filteredBase + (noise == null ? 0 : noise.droppedLines()));
            o.put("keptLines", keptBase + (noise == null ? 0 : noise.writtenLines()));
            o.put("freeBytes", freeBytesAtStart);
            o.put("appVersion", app.onepve.geely2022.BuildConfig.VERSION_NAME);
            // 打包/上传留下的记录不能被每次刷 summary 冲掉
            for (String k : new String[]{"packed", "uploaded", "zipName", "code"}) {
                if (old.has(k)) {
                    o.put(k, old.get(k));
                }
            }
            writeJson(new File(tripDir, "summary.json"), o);
        } catch (Throwable ignored) {
        }
    }

    /** 界面状态标签（5 种）：未点火 / 进行中 / 已熄火 / 收尾中 / 已结束。 */
    private static String stateText() {
        if (closed) {
            return ignited ? "已结束" : "未点火";
        }
        if (!ignited) {
            return "未点火";
        }
        if (finaleMode) {
            return "收尾中";
        }
        if (engineOffMs > 0L) {
            return "已熄火";
        }
        return "进行中";
    }

    private static void writeJson(File file, JSONObject o) {
        try {
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            FileOutputStream fo = new FileOutputStream(tmp, false);
            fo.write(o.toString(2).getBytes("UTF-8"));
            fo.flush();
            fo.close();
            if (file.exists()) {
                file.delete();
            }
            tmp.renameTo(file);
        } catch (Throwable ignored) {
        }
    }

    /** 完成标记专用：先写临时文件再 fsync 改名，断电也不会留半截。 */
    private static void writeJsonSynced(File file, JSONObject o) throws Exception {
        if (file == null) {
            return;
        }
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        FileOutputStream fo = new FileOutputStream(tmp, false);
        try {
            fo.write(o.toString(2).getBytes("UTF-8"));
            fo.flush();
            try {
                fo.getFD().sync();
            } catch (Throwable ignored) {
            }
        } finally {
            try {
                fo.close();
            } catch (Throwable ignored) {
            }
        }
        if (file.exists()) {
            file.delete();
        }
        tmp.renameTo(file);
    }

    private static String fmtHuman(long ms) {
        return ms > 0 ? fmt(HUMAN_FMT, ms) : "";
    }

    /** SimpleDateFormat 不是线程安全的：门线程、电源广播线程、WebView 线程都会用到，统一加锁。 */
    private static String fmt(SimpleDateFormat f, long ms) {
        synchronized (f) {
            return f.format(new Date(ms));
        }
    }

    // ==========================================================================
    // 列表 / 压缩 / 删除
    // ==========================================================================

    /** 行程列表（只在点开「行程」弹窗时调用一次，用完即丢）。 */
    /** 快照包的尾巴：行程日志_20261221_1731_截至1806.zip（同一趟只留最新一份）。 */
    private static final String SNAP_TAG = "_截至";
    /** 已上传记录（压缩包名 → 识别码），跟着行程目录活，打包删源后靠它显示「已上传」和「查看识别码」。 */
    private static final String LEDGER_NAME = "uploaded.json";

    public static synchronized String listAsJson() {
        JSONArray arr = new JSONArray();
        try {
            syncClockIfNeeded();
            repairAllInvalidTimes();   // 旧行程里时间还是默认时钟的，顺手修对（只改 summary 里的时间，不动槽位名）
            File root = tripRoot();
            File[] dirs = root == null ? null : root.listFiles();
            List<JSONObject> items = new ArrayList<>();
            List<Long> keys = new ArrayList<>();
            if (dirs != null) {
                for (File d : dirs) {
                    if (d.isDirectory() && !d.getName().startsWith(".")) {
                        JSONObject o = describe(d);
                        if (o == null) {
                            continue;
                        }
                        items.add(o);
                        keys.add(o.optLong("startMs", 0L));
                    }
                }
            }
            // 打包后源文件夹已删、只剩 Download 里的压缩包：照样列出来，车主才看得到、才能上传
            File dl = StorageOps.getAppDownloadDir();
            File[] zips = dl == null ? null : dl.listFiles(new FilenameFilter() {
                @Override
                public boolean accept(File d, String n) {
                    return n.startsWith(ZIP_PREFIX) && n.endsWith(".zip");
                }
            });
            if (zips != null) {
                for (File z : zips) {
                    long zStart = zipStartMs(z.getName());
                    if (zStart <= 0L) {
                        continue;
                    }
                    String base = zipBaseName(zStart);
                    boolean snap = z.getName().contains(SNAP_TAG);
                    boolean merged = false;
                    for (int i = 0; i < items.size(); i++) {
                        JSONObject o = items.get(i);
                        if (base.equals(zipBaseName(o.optLong("startMs", 0L)))) {
                            merged = true;
                            if (snap) {
                                o.put("snapshotZipName", z.getName());
                                o.put("snapshotZipPath", z.getAbsolutePath());
                                o.put("snapshotZipSizeText", StorageOps.formatFileSize(z.length()));
                            } else {
                                o.put("zipName", z.getName());
                                o.put("zipPath", z.getAbsolutePath());
                                o.put("zipExists", true);
                                o.put("zipSizeText", StorageOps.formatFileSize(z.length()));
                            }
                            break;
                        }
                    }
                    if (!merged && !snap) {
                        items.add(describeZip(z, zStart));
                        keys.add(zStart);
                    }
                }
            }
            // 按开始时间倒序（新的在最上面）
            for (int i = 0; i < items.size(); i++) {
                for (int j = i + 1; j < items.size(); j++) {
                    if (keys.get(j) > keys.get(i)) {
                        long tk = keys.get(i);
                        keys.set(i, keys.get(j));
                        keys.set(j, tk);
                        JSONObject to = items.get(i);
                        items.set(i, items.get(j));
                        items.set(j, to);
                    }
                }
            }
            for (JSONObject o : items) {
                arr.put(o);
            }
        } catch (Throwable ignored) {
        }
        return arr.toString();
    }

    private static String zipBaseName(long startMs) {
        return ZIP_PREFIX + fmt(ZIP_FMT, startMs);
    }

    /** 从压缩包名里取出开始时刻（行程日志_yyyyMMdd_HHmm[_截至HHmm].zip），解析不出返回 0。 */
    private static long zipStartMs(String zipName) {
        try {
            if (zipName == null || !zipName.startsWith(ZIP_PREFIX)) {
                return 0L;
            }
            String rest = zipName.substring(ZIP_PREFIX.length());
            if (rest.length() < 13) {
                return 0L;
            }
            Date d = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).parse(rest.substring(0, 13));
            return d == null ? 0L : d.getTime();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static JSONObject readLedger() {
        File root = tripRoot();
        if (root == null) {
            return new JSONObject();
        }
        return readJsonFile(new File(root, LEDGER_NAME));
    }

    /** 上传成功后记一笔（压缩包名 → 识别码），源目录还在的话顺手把 summary 也标上。 */
    public static synchronized void recordUploaded(String zipName, String code) {
        try {
            if (zipName == null || zipName.isEmpty()) {
                return;
            }
            File root = tripRoot();
            if (root == null) {
                return;
            }
            JSONObject ledger = readLedger();
            JSONObject rec = new JSONObject();
            rec.put("code", code == null ? "" : code);
            rec.put("time", System.currentTimeMillis());
            ledger.put(zipName, rec);
            writeJson(new File(root, LEDGER_NAME), ledger);
            long startMs = zipStartMs(zipName);
            if (startMs > 0L) {
                String base = zipBaseName(startMs);
                File[] dirs = root.listFiles();
                if (dirs != null) {
                    for (File d : dirs) {
                        if (!d.isDirectory() || d.getName().startsWith(".")) {
                            continue;
                        }
                        JSONObject sum = readSummary(d);
                        long s = sum.optLong("startMs", 0L);
                        if (s > 0L && base.equals(zipBaseName(s))) {
                            sum.put("uploaded", true);
                            sum.put("code", code == null ? "" : code);
                            sum.put("zipName", zipName);
                            sum.put("packed", true);
                            writeJson(new File(d, "summary.json"), sum);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject describe(File d) {
        JSONObject o = new JSONObject();
        try {
            JSONObject sum = readSummary(d);
            String name = d.getName();
            long startMs = sum.optLong("startMs", 0);
            if (startMs <= 0L && isLegacyDirName(name)) {
                startMs = folderStartMs(name);
            }
            long endMs = sum.optLong("doorOpenMs", 0);
            long size = StorageOps.getDirSizeBytes(d);
            int parts = 0;
            File[] files = d.listFiles();
            if (files != null) {
                for (File f : files) {
                    String fn = f.getName();
                    if (fn.startsWith("part_") && (fn.endsWith(".log") || fn.endsWith(".gz"))) {
                        parts++;
                    }
                }
            }
            boolean running = (tripDir != null && !closed && tripDir.getAbsolutePath().equals(d.getAbsolutePath()));
            o.put("name", name);
            o.put("seq", sum.optInt("seq", 0));
            o.put("legacy", isLegacyDirName(name));
            o.put("running", running);
            o.put("ignited", sum.optBoolean("ignited", false));
            o.put("done", hasMarker(d));
            o.put("startMs", startMs);
            o.put("startTime", startMs > 0L ? fmt(HUMAN_FMT, startMs) : name);
            o.put("endTime", endMs > 0 ? fmtHuman(endMs) : "");
            long spanMs = (endMs > 0 ? endMs : System.currentTimeMillis()) - (startMs > 0 ? startMs : System.currentTimeMillis());
            o.put("durationText", formatDuration(spanMs));
            o.put("cutMode", sum.optString("cutMode", CUT_DOOR));
            o.put("midStops", sum.optInt("midStops", 0));
            o.put("midStopMs", sum.optLong("midStopMs", 0L));
            o.put("sizeBytes", size);
            o.put("sizeText", StorageOps.formatFileSize(size));
            o.put("parts", parts);
            // 纯唤醒（钥匙叫醒、人没上车）不进这张行程表：它只出现在唤醒日志里
            if (!running && isWelcomeTrip(d, sum)) {
                return null;
            }
            String state;
            if (running) {
                state = stateText();
            } else if (zipping && name.equals(zipDirName)) {
                state = "打包中";
            } else {
                state = sum.optString("state", "已结束");
                if ("预行程".equals(state) || "行程中".equals(state) || "收尾中".equals(state) || "已记完".equals(state)) {
                    state = "已结束";
                }
            }
            o.put("stateText", state);
            long freeBytes = sum.optLong("freeBytes", -1L);
            o.put("freeBytes", freeBytes);
            o.put("freeText", freeBytes > 0L ? StorageOps.formatFreeSpace(freeBytes) : "");
            String zipName = sum.optString("zipName", "");
            if (zipName.isEmpty() && startMs > 0L) {
                zipName = zipBaseName(startMs) + ".zip";
            }
            File dl = StorageOps.getAppDownloadDir();
            File zip = dl == null ? null : new File(dl, zipName);
            o.put("zipName", zipName);
            o.put("zipPath", zip == null ? "" : zip.getAbsolutePath());
            o.put("zipExists", zip != null && zipName.length() > 0 && zip.exists());
            o.put("zipSizeText", zip != null && zip.exists() ? StorageOps.formatFileSize(zip.length()) : "");
            o.put("zipping", zipping && name.equals(zipDirName));
            o.put("uploaded", sum.optBoolean("uploaded", false));
            o.put("code", sum.optString("code", ""));
            // 已上传的那份如果是「进行中快照」，界面要继续给「打包并上传」补完整版；传完完整版就收起
            String upZipName = sum.optString("zipName", "");
            o.put("uploadedSnapshot", sum.optBoolean("uploaded", false) && upZipName.contains(SNAP_TAG));
            // 当前快照包（进行中打包出来的那一份）
            if (dl != null && startMs > 0L) {
                final String snapPrefix = zipBaseName(startMs) + SNAP_TAG;
                File[] zs = dl.listFiles(new FilenameFilter() {
                    @Override
                    public boolean accept(File dir, String n) {
                        return n.startsWith(snapPrefix) && n.endsWith(".zip");
                    }
                });
                if (zs != null && zs.length > 0) {
                    File z = zs[0];
                    o.put("snapshotZipName", z.getName());
                    o.put("snapshotZipPath", z.getAbsolutePath());
                    o.put("snapshotZipSizeText", StorageOps.formatFileSize(z.length()));
                }
            }
        } catch (Throwable ignored) {
        }
        return o;
    }

    /** 打包后的行程（源文件夹已删、只剩 Download 里的压缩包）的列表项。 */
    private static JSONObject describeZip(File zip, long startMs) {
        JSONObject o = new JSONObject();
        try {
            o.put("name", "zip:" + zip.getName());
            o.put("zipped", true);
            o.put("running", false);
            o.put("ignited", true);
            o.put("done", true);
            o.put("stateText", "已打包");
            long size = zip.length();
            o.put("sizeBytes", size);
            o.put("sizeText", StorageOps.formatFileSize(size));
            o.put("parts", 0);
            o.put("zipName", zip.getName());
            o.put("zipPath", zip.getAbsolutePath());
            o.put("zipExists", true);
            o.put("zipSizeText", StorageOps.formatFileSize(size));
            o.put("zipping", false);
            o.put("startMs", startMs);
            o.put("startTime", startMs > 0L ? fmt(HUMAN_FMT, startMs) : zip.getName());
            o.put("endTime", "");
            o.put("durationText", "—");
            JSONObject rec = readLedger().optJSONObject(zip.getName());
            o.put("uploaded", rec != null);
            o.put("code", rec == null ? "" : rec.optString("code", ""));
            o.put("uploadedSnapshot", false);
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static String formatDuration(long ms) {
        if (ms <= 0) {
            return "—";
        }
        long totalMin = ms / 60_000L;
        long h = totalMin / 60;
        long m = totalMin % 60;
        if (h > 0) {
            return h + " 小时 " + m + " 分";
        }
        return m + " 分钟";
    }

    /** 中断正在进行的打包（界面上的「中断打包」）。 */
    public static void cancelZip() {
        zipCancelled = true;
    }

    /** 当前可写空间（字节）与总容量，界面底栏显示「可写空间 xx GB」。 */
    public static String freeSpaceJson() {
        JSONObject o = new JSONObject();
        try {
            long free = StorageOps.getFreeBytes();
            o.put("freeBytes", free);
            o.put("freeText", free > 0L ? StorageOps.formatFreeSpace(free) : "");
            o.put("slotCount", SLOT_COUNT);
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    /** 启动后台打包：脱敏后压成 zip 放 Download 根目录，成功后自动删除源文件夹。 */
    public static synchronized String startZip(final String dirName, ZipListener listener) {
        zipListener = listener;
        if (zipping) {
            return "{\"started\":false,\"message\":\"正在打包上一趟，稍等一下\"}";
        }
        final File root = tripRoot();
        final File dir = safeChild(root, dirName);
        if (dir == null || !dir.isDirectory()) {
            return "{\"started\":false,\"message\":\"行程不存在\"}";
        }
        final boolean isRunning = tripDir != null && !closed && tripDir.getAbsolutePath().equals(dir.getAbsolutePath());
        // 进行中的这一趟（人在车上熄火了还没走）：走「快照打包」——
        // 先刷盘再复制一份当前文件，源文件夹不动、行程继续记到断电。
        final File snapDir;
        if (isRunning) {
            flushNow();
            snapDir = makeSnapshot(dir);
            if (snapDir == null) {
                return "{\"started\":false,\"message\":\"复制当前日志失败，稍后再试\"}";
            }
        } else {
            snapDir = null;
        }
        final File zipSource = snapDir != null ? snapDir : dir;
        final boolean keepSource = snapDir != null;
        zipping = true;
        zipDirName = dirName;
        zipPercent = 0;
        zipMessage = "马上开始打包";
        new Thread(new Runnable() {
            @Override
            public void run() {
                JSONObject res = new JSONObject();
                try {
                    res = doZip(dir, snapDir, dirName, keepSource);
                } catch (Throwable t) {
                    try {
                        res.put("success", false);
                        res.put("message", "打包失败：" + t.getMessage());
                    } catch (Throwable ignored) {
                    }
                }
                if (keepSource) {
                    deleteRecursive(zipSource);
                }
                zipping = false;
                zipFileName = null;
                zipCancelled = false;
                zipPercent = 100;
                zipMessage = res.optString("message", "");
                ZipListener l = zipListener;
                if (l != null) {
                    l.onFinished(res);
                }
            }
        }, "TripLogZip").start();
        return "{\"started\":true}";
    }

    /** 复制当前行程文件到隐藏快照目录（listAsJson 跳过 "." 开头目录，不会出现在列表里）。 */
    private static File makeSnapshot(File dir) {
        try {
            File root = tripRoot();
            if (root == null) return null;
            File snap = new File(root, ".snap_" + dir.getName());
            deleteRecursive(snap);
            if (!snap.mkdirs()) return null;
            File[] files = dir.listFiles();
            final String openName = partFile == null ? null : partFile.getName();
            if (files != null) {
                for (File f : files) {
                    if (!f.isFile()) continue;
                    // 【1.0.116 提速】只复制「正在写的那个分段」和几百字节的元数据；
                    // 已经封盘的分段打包时直接读原目录，不再整目录复制 50MB+（那一步本身就要好几秒）。
                    boolean small = "summary.json".equals(f.getName())
                            || "stats.json".equals(f.getName())
                            || "噪音折叠汇总.txt".equals(f.getName())
                            || MARKER_NAME.equals(f.getName());
                    if (!small && (openName == null || !openName.equals(f.getName()))) {
                        continue;
                    }
                    File dst = new File(snap, f.getName());
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
                    try {
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        out.flush();
                    } finally {
                        try { in.close(); } catch (Throwable ignored) {}
                        try { out.close(); } catch (Throwable ignored) {}
                    }
                }
            }
            return snap;
        } catch (Throwable t) {
            AppLogger.diag(MODULE, "行程日志：快照复制失败：" + t.getMessage());
            return null;
        }
    }

    private static JSONObject doZip(File dir, File snapDir, String tripName, boolean keepSource) throws Exception {
        final long tZip = System.currentTimeMillis();
        JSONObject res = new JSONObject();
        // 快照打包时 snapDir 里只有「正在写的分段 + 元数据」，同名覆盖原目录的同名文件；
        // 其余已封盘分段直接读原目录（不复制），这是 1.0.116 打包提速的关键一步。
        Map<String, File> byName = new LinkedHashMap<String, File>();
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile()) {
                    byName.put(f.getName(), f);
                }
            }
        }
        if (snapDir != null) {
            File[] snapFiles = snapDir.listFiles();
            if (snapFiles != null) {
                for (File f : snapFiles) {
                    if (f.isFile()) {
                        byName.put(f.getName(), f);
                    }
                }
            }
        }
        List<File> ordered = new ArrayList<>(byName.values());
        Collections.sort(ordered, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        long total = 0;
        for (File f : ordered) {
            total += f.length();
        }
        // 压缩包名用行程的「真实开始时间」：完整包 行程日志_20261221_1731.zip；
        // 快照包 行程日志_20261221_1731_截至1806.zip（同一趟只留最新一份）。
        JSONObject sum = readSummary(dir);
        long startMs = sum.optLong("startMs", 0L);
        if (startMs <= 0L && isLegacyDirName(tripName)) {
            startMs = folderStartMs(tripName);
        }
        if (startMs <= 0L) {
            startMs = System.currentTimeMillis();
        }
        long snapAt = sum.optLong("doorOpenMs", 0L) > 0L ? sum.optLong("doorOpenMs", 0L) : System.currentTimeMillis();
        final String zipName = keepSource
                ? zipBaseName(startMs) + SNAP_TAG + fmt(new SimpleDateFormat("HHmm", Locale.US), snapAt) + ".zip"
                : zipBaseName(startMs) + ".zip";
        File zip = new File(StorageOps.getAppDownloadDir(), zipName);
        zipFileName = zipName;
        zipCancelled = false;
        if (keepSource) {
            // 快照包同名覆盖：先把这一趟更早的快照删掉
            final String snapPrefix = zipBaseName(startMs) + SNAP_TAG;
            File[] olds = StorageOps.getAppDownloadDir().listFiles(new FilenameFilter() {
                @Override
                public boolean accept(File d, String n) {
                    return n.startsWith(snapPrefix) && n.endsWith(".zip") && !n.equals(zipName);
                }
            });
            if (olds != null) {
                for (File o : olds) {
                    o.delete();
                }
            }
        }
        if (zip.exists() && !zip.delete()) {
            res.put("success", false);
            res.put("message", "旧的压缩包删不掉，过一会儿再试");
            return res;
        }
        JSONObject stats = LogArchive.newTripStats();
        ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zip));
        // 【1.0.116】文本日志压缩比本来就高，用最快档：车机上压缩耗时大概降到 1/3，
        // 代价是包略大（实测 52MB → 7.0MB 变成 8.6MB 左右）。嫌包大就把这行改回默认档。
        zos.setLevel(Deflater.BEST_SPEED);
        long done = 0;
        try {
            for (File f : ordered) {
                // 分段可能是明文 .log，也可能是写满后压过的 .log.gz：
                // 压过的在这里解开、脱敏后按原名写回 zip，车主拿到的仍是可直接看的文本文档
                String entryName = f.getName();
                boolean gz = entryName.endsWith(".gz");
                if (gz) {
                    entryName = entryName.substring(0, entryName.length() - 3);
                }
                zos.putNextEntry(new ZipEntry(entryName));
                java.io.InputStream rawIn = new FileInputStream(f);
                if (gz) {
                    rawIn = new GZIPInputStream(rawIn);
                }
                BufferedReader r = new BufferedReader(new InputStreamReader(rawIn, "UTF-8"), 32 * 1024);
                String line;
                StringBuilder chunk = new StringBuilder(32 * 1024);
                int sinceTick = 0;
                while ((line = r.readLine()) != null) {
                    // 【1.0.116 提速】先判噪音折叠：折叠判定只看标签关键字，与脱敏结果无关；
                    // 被折掉的行整条丢弃、不写进包，所以先折后脱敏不会漏隐私，却能省掉几百行的十几道脱敏正则。
                    if (LogArchive.foldNoiseLogLine(line)) {
                        done += line.length() + 1;
                        continue;
                    }
                    // 写进包里的每一行（含每类噪音保留的前 3 条样本）仍然全部过脱敏：
                    // 车架号/手机号/位置/通讯录一律抹掉。
                    String clean = LogArchive.desensitizeLogLine(line);
                    LogArchive.addTripStatLine(stats, clean);
                    chunk.append(clean).append('\n');
                    done += line.length() + 1;
                    sinceTick++;
                    if (sinceTick >= 2000) {
                        sinceTick = 0;
                        zos.write(chunk.toString().getBytes("UTF-8"));
                        chunk.setLength(0);
                        reportZipProgress(total <= 0 ? 90 : (int) (done * 100 / total));
                        if (zipCancelled) {
                            throw new InterruptedException("cancelled");
                        }
                    }
                }
                r.close();
                if (chunk.length() > 0) {
                    zos.write(chunk.toString().getBytes("UTF-8"));
                }
                zos.closeEntry();
                reportZipProgress(total <= 0 ? 90 : (int) (done * 100 / total));
            }
            // 统计摘要（原来抓车机日志里的那套统计，现在跟着行程包一起走）
            try {
                stats.put("folder", tripName);
                stats.put("startTime", fmtHuman(startMs));
                stats.put("endTime", fmtHuman(snapAt));
                stats.put("snapshot", keepSource);
                stats.put("freeBytes", sum.optLong("freeBytes", -1L));
                stats.put("foldedLines", LogArchive.noiseFoldedTotal());
                JSONObject byTag = stats.optJSONObject("byTag");
                if (byTag != null && byTag.length() > 0) {
                    List<String> tags = new ArrayList<>();
                    for (java.util.Iterator<String> it = byTag.keys(); it.hasNext(); ) {
                        tags.add(it.next());
                    }
                    Collections.sort(tags, new Comparator<String>() {
                        @Override
                        public int compare(String a, String b) {
                            return byTag.optInt(b) - byTag.optInt(a);
                        }
                    });
                    JSONObject top = new JSONObject();
                    for (int i = 0; i < tags.size() && i < 40; i++) {
                        top.put(tags.get(i), byTag.optInt(tags.get(i)));
                    }
                    stats.put("byTag", top);
                    stats.put("tagCount", tags.size());
                }
                ZipEntry se = new ZipEntry("stats.json");
                zos.putNextEntry(se);
                zos.write(stats.toString(2).getBytes("UTF-8"));
                zos.closeEntry();
            } catch (Throwable ignored) {
            }
            String foldSummary = LogArchive.noiseFoldSummary();
            if (!foldSummary.isEmpty()) {
                ZipEntry se = new ZipEntry("噪音折叠汇总.txt");
                zos.putNextEntry(se);
                zos.write(foldSummary.getBytes("UTF-8"));
                zos.closeEntry();
            }
            zos.finish();
        } catch (InterruptedException ie) {
            zip.delete();
            zipCancelled = false;
            res.put("success", false);
            res.put("cancelled", true);
            res.put("message", "已中断打包，半截的压缩包已删掉");
            reportZipProgress(0);
            return res;
        } finally {
            try {
                zos.close();
            } catch (Throwable ignored) {
            }
        }
        reportZipProgress(96);
        zipMessage = "正在写入 Download";
        // 只有压缩包确实写出来了，才允许删源文件夹；空包、写失败一律保留原文件等车主重试
        if (!zip.exists() || zip.length() <= 0) {
            res.put("success", false);
            res.put("message", "压缩包没写成功，原文件我先留着，稍后再试一次");
            return res;
        }
        long costMs = System.currentTimeMillis() - tZip;
        AppLogger.diag(MODULE, "行程日志：打包完成 " + StorageOps.formatFileSize(total) + " → "
                + StorageOps.formatFileSize(zip.length()) + "，用时 " + (costMs / 100) / 10.0 + " 秒" + (keepSource ? "（快照）" : ""));
        if (keepSource) {
            // 快照打包：源文件夹（正在记的那一趟）不动，压缩包每次覆盖成最新一份
            pruneOldZips();
            res.put("success", true);
            res.put("snapshot", true);
            res.put("file", zip.getAbsolutePath());
            res.put("fileName", zip.getName());
            res.put("sizeText", StorageOps.formatFileSize(zip.length()));
            res.put("message", "已打包当前进度：" + zip.getName() + "（" + StorageOps.formatFileSize(zip.length())
                    + "），这一趟还在继续记，记完再打包会换成完整版");
            reportZipProgress(100);
            return res;
        }
        deleteRecursive(dir);
        pruneOldZips();
        res.put("success", true);
        res.put("snapshot", false);
        res.put("file", zip.getAbsolutePath());
        res.put("fileName", zip.getName());
        res.put("sizeText", StorageOps.formatFileSize(zip.length()));
        res.put("message", "已打包：" + zip.getName() + "（" + StorageOps.formatFileSize(zip.length()) + "），车机里的原文件已经删掉");
        reportZipProgress(100);
        return res;
    }

    private static void reportZipProgress(int percent) {
        zipPercent = Math.max(0, Math.min(99, percent));
        zipMessage = "正在打包 " + zipPercent + "%";
        ZipListener l = zipListener;
        if (l != null) {
            l.onProgress(zipPercent, zipMessage);
        }
    }

    /** 删除整条行程（含所有分段、summary 与完成标记），以及它对应的压缩包/快照包。 */
    public static synchronized String deleteTrip(String dirName) {
        JSONObject res = new JSONObject();
        try {
            // 列表里只剩压缩包的条目：名字是 zip:<压缩包名>
            if (dirName != null && dirName.startsWith("zip:")) {
                File z = new File(StorageOps.getAppDownloadDir(), dirName.substring(4));
                boolean ok = z.isFile() && z.delete();
                res.put("success", ok);
                res.put("message", ok ? "已经删掉这个压缩包" : "压缩包没删掉，再试一次");
                return res.toString();
            }
            File dir = safeChild(tripRoot(), dirName);
            boolean dirExists = dir != null && dir.isDirectory();
            if (!dirExists) {
                res.put("success", false);
                res.put("message", "这条行程找不到了");
                return res.toString();
            }
            if (tripDir != null && !closed && tripDir.getAbsolutePath().equals(dir.getAbsolutePath())) {
                res.put("success", false);
                res.put("message", "这一趟还在记，等它记完再删");
                return res.toString();
            }
            if (zipping && dirName.equals(zipDirName)) {
                res.put("success", false);
                res.put("message", "正在打包，等打包完再删");
                return res.toString();
            }
            boolean ok = true;
            // 先读 summary 拿开始时刻（删完目录就读不到了），再删目录、再删对应压缩包
            long startMs = -1L;
            JSONObject sum = readSummary(dir);
            if (sum.optLong("startMs", 0L) > 0L) {
                startMs = sum.optLong("startMs", 0L);
            } else if (isLegacyDirName(dirName)) {
                startMs = folderStartMs(dirName);
            }
            ok = deleteRecursive(dir);
            if (startMs > 0L) {
                final String prefix = zipBaseName(startMs);
                File[] zs = StorageOps.getAppDownloadDir().listFiles(new FilenameFilter() {
                    @Override
                    public boolean accept(File d, String n) {
                        return (n.startsWith(prefix + ".zip") || n.startsWith(prefix + SNAP_TAG)) && n.endsWith(".zip");
                    }
                });
                if (zs != null) {
                    for (File z : zs) {
                        ok = z.delete() && ok;
                    }
                }
            }
            res.put("success", ok);
            res.put("message", ok ? "已经删掉这一趟的日志" : "没删干净，再试一次");
        } catch (Throwable t) {
            try {
                res.put("success", false);
                res.put("message", "删除失败：" + t.getMessage());
            } catch (Throwable ignored) {
            }
        }
        return res.toString();
    }

    /**
     * 一键清空（调试用）：把车机里的行程日志一次删干净——行程目录、打包好的压缩包、遗留的快照目录。
     * 正在记的这一趟（含它的快照包）不动；正在打包/正在写的那一份不碰。
     */
    public static synchronized String clearAllTripLogs() {
        JSONObject res = new JSONObject();
        int tripCount = 0;
        int zipCount = 0;
        boolean keptRunning = false;
        try {
            File root = tripRoot();
            File[] list = root == null ? null : root.listFiles();
            final String runningPrefix = (tripDir != null && !closed && tripStartMs > 0L)
                    ? zipBaseName(tripStartMs) + SNAP_TAG : null;
            if (list != null) {
                for (File d : list) {
                    if (!d.isDirectory()) {
                        continue;
                    }
                    String name = d.getName();
                    if (name.startsWith(".")) {
                        // 隐藏快照目录：正在记的那一趟的快照留着，其余都是打包残留，一并清掉
                        if (tripDir != null && !closed && name.equals(".snap_" + tripDir.getName())) {
                            continue;
                        }
                        deleteRecursive(d);
                        continue;
                    }
                    if (tripDir != null && !closed && tripDir.getAbsolutePath().equals(d.getAbsolutePath())) {
                        keptRunning = true;
                        continue;
                    }
                    if (zipping && name.equals(zipDirName)) {
                        keptRunning = true;
                        continue;
                    }
                    long startMs = readSummary(d).optLong("startMs", 0L);
                    if (startMs <= 0L && isLegacyDirName(name)) {
                        startMs = folderStartMs(name);
                    }
                    if (startMs > 0L) {
                        zipCount += deleteTripZips(zipBaseName(startMs), null);
                    }
                    if (deleteRecursive(d)) {
                        tripCount++;
                    }
                }
            }
            // 列表里只剩压缩包的条目（源目录早就删了）也一并清掉
            zipCount += deleteTripZips(null, runningPrefix);
            AppLogger.diag(MODULE, "行程日志：一键清空，删掉 " + tripCount + " 趟、"
                    + zipCount + " 个压缩包" + (keptRunning ? "（正在记的这一趟留着）" : ""));
            res.put("success", true);
            res.put("trips", tripCount);
            res.put("zips", zipCount);
            res.put("kept", keptRunning);
            res.put("message", "已清空 " + tripCount + " 趟行程"
                    + (zipCount > 0 ? "、" + zipCount + " 个压缩包" : "")
                    + (keptRunning ? "，正在记的这一趟没动" : ""));
        } catch (Throwable t) {
            try {
                res.put("success", false);
                res.put("message", "清空失败：" + t.getMessage());
            } catch (Throwable ignored) {
            }
        }
        return res.toString();
    }

    /**
     * 删 Download 里的行程压缩包。prefix 非空只删这一趟的；prefix 为空删全部，
     * 但跳过 keepPrefix 开头的（正在记那一趟的快照）和正在写的那个文件。
     */
    private static int deleteTripZips(String prefix, final String keepPrefix) {
        int n = 0;
        File dl = StorageOps.getAppDownloadDir();
        File[] zs = dl == null ? null : dl.listFiles(new FilenameFilter() {
            @Override
            public boolean accept(File d, String name) {
                if (!name.startsWith(ZIP_PREFIX) || !name.endsWith(".zip")) {
                    return false;
                }
                if (zipping && name.equals(zipFileName)) {
                    return false;
                }
                if (prefix != null) {
                    return name.startsWith(prefix);
                }
                return keepPrefix == null || !name.startsWith(keepPrefix);
            }
        });
        if (zs != null) {
            for (File z : zs) {
                if (z.delete()) {
                    n++;
                }
            }
        }
        return n;
    }

    /** 防止路径穿越：只允许行程根目录下的一级子目录名。 */
    private static File safeChild(File root, String name) {
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\")
                || name.contains("..") || name.startsWith(".")) {
            return null;
        }
        return new File(root, name);
    }

    /** 压缩包单独滚动：Download 里只留最近 5 个「行程日志_*.zip」，和行程目录各清各的。 */
    private static void pruneOldZips() {
        try {
            File[] zips = StorageOps.getAppDownloadDir().listFiles(new FilenameFilter() {
                @Override
                public boolean accept(File d, String n) {
                    return n.startsWith(ZIP_PREFIX) && n.endsWith(".zip");
                }
            });
            if (zips == null) {
                return;
            }
            List<File> list = new ArrayList<>();
            for (File z : zips) {
                list.add(z);
            }
            Collections.sort(list, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    // 文件名带开始时刻，按名字倒序就是新的在前；同一时刻再按修改时间兜底
                    int c = b.getName().compareTo(a.getName());
                    return c != 0 ? c : Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (int i = KEEP_ZIPS; i < list.size(); i++) {
                File old = list.get(i);
                if (zipping && old.getName().equals(zipFileName)) {
                    continue;
                }
                if (old.delete()) {
                    AppLogger.diag(MODULE, "压缩包超过 " + KEEP_ZIPS + " 个，已自动清掉最旧的：" + old.getName());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) {
            return true;
        }
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursive(c);
                }
            }
        }
        return f.delete();
    }
}