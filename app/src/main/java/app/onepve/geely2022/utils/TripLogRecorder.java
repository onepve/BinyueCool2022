package app.onepve.geely2022.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 【2026-12-18 车主定】行程日志落盘（完整保留，不脱敏、不折叠、不设总量上限）。
 *
 * 一次行程的生命周期：
 *   钥匙唤醒 → 助手自启 = 预行程（立刻建文件夹，迎宾日志一并写入）
 *   → 点火（怠速/行驶）= 预行程转正，同一文件夹继续写
 *   → 熄火 = 继续写（人还在车上测试）
 *   → 打开主驾驶车门 = 标记「行程结束」时刻，文件夹改名补结束时间，进入收尾阶段（每 4 条刷一次盘）
 *   → 车机断电/服务销毁 = 关文件、写最终 summary；预行程期间从未点火则整个文件夹丢弃
 *
 * 硬边界：本类只新增独立日志文件，绝不触碰 all.log 的内存环形缓冲、采集与导出脱敏链路。
 */
public final class TripLogRecorder {

    private static final String MODULE = "电源与系统";
    private static final String ROOT_NAME = "行程日志";
    private static final String ZIP_PREFIX = "行程日志_";

    /** 单个分段上限：20MB 满就切下一个 part。车主定「分段小一点」，不设总量上限。 */
    private static final long PART_MAX_BYTES = 20L * 1024 * 1024;
    /** 正常阶段（预行程 + 行车）：攒够 4MB 或 20 秒刷一次盘，省闪存。 */
    private static final long FLUSH_BYTES = 4L * 1024 * 1024;
    private static final long FLUSH_INTERVAL_MS = 20_000L;
    /** 收尾阶段（主驾开门之后）：每 4 条刷一次盘，几乎是实时的。 */
    private static final int FINALE_FLUSH_LINES = 4;
    /** 只按行程条数滚动：保留最近 5 条。 */
    private static final int KEEP_TRIPS = 5;
    /** 重启续写判定：最后一次落盘在 5 分钟内视为同一次行程，继续往下写。 */
    private static final long RESUME_WINDOW_MS = 5L * 60_000L;

    private static final SimpleDateFormat FOLDER_FMT = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
    private static final SimpleDateFormat HMS_FMT = new SimpleDateFormat("HHmmss", Locale.US);
    private static final SimpleDateFormat HUMAN_FMT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    /** 开关默认关：车主在「行程」弹窗里打开之后才开始记录（2026-12-18 车主定）。 */
    private static final String KEY_ENABLED = "trip_log_enabled";
    private static Context appContext;

    private static File tripDir;            // 当前行程文件夹
    private static File partFile;           // 当前分段文件
    private static BufferedWriter writer;
    private static long partBytes;
    private static int partIndex;
    private static final StringBuilder pending = new StringBuilder(256 * 1024);
    private static int pendingLines;
    private static long lastFlushMs;
    private static boolean finaleMode;      // 主驾开门之后
    private static boolean ignited;         // 是否已点火（预行程转正）
    private static boolean closed = true;   // 是否已收尾关闭
    private static boolean writeFailed;
    private static boolean backfillAccepted; // 历史缓冲只抄一次，避免通道重建时重复灌入
    private static String startStamp;       // yyyyMMdd_HHmmss
    private static long tripStartMs;
    private static long ignitionMs;
    private static long engineOffMs;
    private static long doorOpenMs;

    private static HandlerThread tickThread;
    private static Handler tickHandler;

    // 打包（压缩）状态：由后台线程更新，界面轮询/回调读取
    private static volatile boolean zipping;
    private static volatile String zipDirName;
    private static volatile int zipPercent;
    private static volatile String zipMessage;

    /** 打包回调：由 MainActivity 注册，用于把进度与结果送进 WebView。 */
    public interface ZipListener {
        void onProgress(int percent, String message);
        void onFinished(JSONObject result);
    }
    private static volatile ZipListener zipListener;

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

    public static File currentDir() {
        return tripDir;
    }

    public static boolean isFinalePhase() {
        return finaleMode;
    }

    // ==========================================================================
    // 生命周期
    // ==========================================================================

    /** 服务启动（钥匙唤醒后助手自启）时调用：开预行程或续写上次未收尾的行程。 */
    public static synchronized void startPreTrip(Context context) {
        if (context != null) {
            appContext = context.getApplicationContext();
        }
        if (!closed) {
            return;
        }
        if (!isEnabled()) {
            return;
        }
        try {
            File root = tripRoot();

            // 先处理上一段没有正常收尾的文件夹：最近 5 分钟内还写过 → 续写；否则收成「已结束」。
            File candidate = findResumeCandidate(root);
            if (candidate != null) {
                if (withinResumeWindow(dirLastModified(candidate))) {
                    resumeTrip(candidate);
                    return;
                }
                finalizeStale(candidate);
            }

            closeStaleMarkers(root);

            startStamp = fmt(FOLDER_FMT, System.currentTimeMillis());
            tripStartMs = System.currentTimeMillis();
            tripDir = new File(root, startStamp);
            if (!tripDir.exists() && !tripDir.mkdirs()) {
                return;
            }
            partIndex = 0;
            partBytes = 0;
            ignited = false;
            finaleMode = false;
            doorOpenMs = 0;
            ignitionMs = 0;
            engineOffMs = 0;
            writeFailed = false;
            closed = false;
            backfillAccepted = false;
            openNextPart();
            lastFlushMs = System.currentTimeMillis();
            writeSummary();
            startTicker();
            AppLogger.diag(MODULE, "行程日志已开预行程：" + tripDir.getName() + "（点火后转正，主驾开门标记结束，断电收尾）");
        } catch (Throwable t) {
            closed = true;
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

    /**
     * 找最近一段没写完的行程文件夹（名字不带结束时间尾巴），用于重启续写。
     * 已经带 "-结束时刻" 的是正式收尾过的，不再续。
     */
    private static File findResumeCandidate(File root) {
        File[] dirs = root == null ? null : root.listFiles();
        if (dirs == null || dirs.length == 0) {
            return null;
        }
        List<File> list = new ArrayList<>();
        for (File d : dirs) {
            if (d.isDirectory() && !d.getName().contains("-")) {
                list.add(d);
            }
        }
        if (list.isEmpty()) {
            return null;
        }
        Collections.sort(list, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return b.getName().compareTo(a.getName());
            }
        });
        return list.get(0);
    }

    /**
     * 上次断电时文件夹已改名（带结束时刻）但 summary 没来得及改状态的：
     * 补一个「已结束」，避免列表里一直显示「收尾中」。
     */
    private static void closeStaleMarkers(File root) {
        File[] dirs = root == null ? null : root.listFiles();
        if (dirs == null) {
            return;
        }
        for (File d : dirs) {
            if (!d.isDirectory() || !d.getName().contains("-")) {
                continue;
            }
            JSONObject sum = readSummary(d);
            if ("已结束".equals(sum.optString("state", ""))) {
                continue;
            }
            try {
                sum.put("state", "已结束");
                sum.put("finalizedBy", "下次开机补齐");
                writeJson(new File(d, "summary.json"), sum);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 续写：同一个文件夹往下接分段，不在新开一条行程。 */
    private static void resumeTrip(File dir) {
        JSONObject sum = readSummary(dir);
        tripDir = dir;
        startStamp = dir.getName();
        tripStartMs = sum.optLong("startMs", dirLastModified(dir));
        ignitionMs = sum.optLong("ignitionMs", 0);
        engineOffMs = sum.optLong("engineOffMs", 0);
        doorOpenMs = sum.optLong("doorOpenMs", 0);
        ignited = sum.optBoolean("ignited", ignitionMs > 0);
        finaleMode = false;
        writeFailed = false;
        closed = false;
        backfillAccepted = true;
        // 找到最大分段号，按追加方式续写
        partIndex = 0;
        File lastPart = null;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                String n = f.getName();
                if (n.startsWith("part_") && n.endsWith(".log")) {
                    int idx = parsePartIndex(n);
                    if (idx > partIndex) {
                        partIndex = idx;
                        lastPart = f;
                    }
                }
            }
        }
        if (lastPart == null) {
            openNextPart();
        } else {
            partFile = lastPart;
            partBytes = lastPart.length();
            if (!openWriter(lastPart, true)) {
                openNextPart();
            }
        }
        lastFlushMs = System.currentTimeMillis();
        writeSummary();
        startTicker();
        AppLogger.diag(MODULE, "行程日志续写上次未收尾的行程：" + dir.getName() + "（点火态=" + (ignited ? "已点火" : "未点火") + "）");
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

    /**
     * 断电前没来得及收尾的文件夹：
     * 没点火的预行程（只是上车测试）直接丢弃；已点火的补一个「已结束」，留在列表里可供压缩/删除。
     */
    private static void finalizeStale(File dir) {
        JSONObject sum = readSummary(dir);
        if (!sum.optBoolean("ignited", false)) {
            deleteRecursive(dir);
            AppLogger.diag(MODULE, "行程日志：上次未点火的预行程已丢弃（" + dir.getName() + "）");
            return;
        }
        try {
            sum.put("state", "已结束");
            sum.put("finalizedBy", "下次开机补齐");
            File end = new File(dir.getParentFile(), dir.getName() + "-" + fmt(HMS_FMT, System.currentTimeMillis()));
            if (dir.renameTo(end)) {
                dir = end;
            }
            writeJson(new File(dir, "summary.json"), sum);
        } catch (Throwable ignored) {
        }
    }

    // ==========================================================================
    // 开关（默认关）
    // ==========================================================================

    public static boolean isEnabled() {
        if (appContext == null) {
            return false;
        }
        try {
            SharedPreferences prefs = PrefUtils.getAppPreferences(appContext);
            return prefs.getBoolean(KEY_ENABLED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 车主在「行程」弹窗里拨开关：
     * 打开＝立刻从现在开始记（此刻之前的日志补不回来，开机那一刻的由下次唤醒自然覆盖）；
     * 关闭＝当前这趟就地收尾（已点火的保留成一条行程，未点火的预行程丢弃），之后不再写。
     */
    public static synchronized String setEnabled(boolean enabled) {
        try {
            if (appContext != null) {
                PrefUtils.getAppPreferences(appContext).edit().putBoolean(KEY_ENABLED, enabled).apply();
            }
        } catch (Throwable ignored) {
        }
        if (enabled) {
            if (closed) {
                startPreTrip(null);
                AppLogger.diag(MODULE, "行程日志已手动开启（从此刻开始记录）");
            }
        } else {
            if (!closed) {
                shutdown("车主关闭行程日志");
                AppLogger.diag(MODULE, "行程日志已手动关闭，当前这趟就地收尾");
            }
        }
        JSONObject o = new JSONObject();
        try {
            o.put("enabled", isEnabled());
            o.put("recording", !closed && tripDir != null);
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    public static String enabledStateJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("enabled", isEnabled());
            o.put("recording", !closed && tripDir != null);
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    /** 点火（怠速/行驶）＝预行程转正。 */
    public static synchronized void markIgnition(String reason) {
        if (tripDir == null || closed) {
            return;
        }
        if (ignited) {
            return;
        }
        ignited = true;
        ignitionMs = System.currentTimeMillis();
        writeSummary();
        AppLogger.diag(MODULE, "行程日志：预行程转正式行程（点火，原因=" + reason + "）");
    }

    /** 熄火：只记时刻，日志继续写。 */
    public static synchronized void markEngineOff(String reason) {
        if (tripDir == null || closed) {
            return;
        }
        engineOffMs = System.currentTimeMillis();
        writeSummary();
        AppLogger.diag(MODULE, "行程日志：记录熄火时刻（原因=" + reason + "），日志继续写到车机断电");
    }

    /**
     * 打开主驾驶车门＝行程结束：记时刻、文件夹改名补结束时间、切到收尾的快速刷盘节奏。
     * 未点火的预行程（只是上车测试）不在此收尾，等锁车/断电时整个丢掉。
     */
    public static synchronized void markTripEnd(String reason) {
        if (tripDir == null || closed || finaleMode) {
            return;
        }
        if (!ignited) {
            return;
        }
        finaleMode = true;
        doorOpenMs = System.currentTimeMillis();
        flushNow();
        String newName = startStamp + "-" + fmt(HMS_FMT, System.currentTimeMillis());
        File renamed = new File(tripDir.getParentFile(), newName);
        if (tripDir.renameTo(renamed)) {
            tripDir = renamed;
        }
        writeSummary();
        AppLogger.diag(MODULE, "行程日志：主驾门开启＝行程结束（原因=" + reason + "），进入收尾阶段继续写到车机断电，文件夹=" + tripDir.getName());
    }

    /** 车机断电/服务销毁：收尾关文件。预行程从未点火则整个文件夹丢弃。 */
    public static synchronized void shutdown(String reason) {
        if (tripDir == null || closed) {
            return;
        }
        try {
            flushNow();
        } catch (Throwable ignored) {
        }
        closeWriter();
        closed = true;
        File finished = tripDir;
        boolean wasIgnited = ignited;
        boolean wasFinale = finaleMode;
        try {
            if (!wasIgnited) {
                deleteRecursive(finished);
                AppLogger.diag(MODULE, "行程日志：预行程全程未点火（" + reason + "），整段丢弃，不进行程列表");
            } else {
                if (!wasFinale) {
                    // 没等到主驾开门就断电：结束时刻按断电时刻补，文件夹改名
                    doorOpenMs = System.currentTimeMillis();
                    String newName = startStamp + "-" + fmt(HMS_FMT, System.currentTimeMillis());
                    File renamed = new File(finished.getParentFile(), newName);
                    if (finished.renameTo(renamed)) {
                        finished = renamed;
                        tripDir = renamed;
                    }
                }
                writeSummary();
                AppLogger.diag(MODULE, "行程日志：行程收尾完成（" + reason + "），文件夹=" + finished.getName()
                        + "，分段=" + partIndex + "，大小=" + StorageOps.formatFileSize(StorageOps.getDirSizeBytes(finished)));
            }
        } catch (Throwable ignored) {
        }
        tripDir = null;
        partFile = null;
        stopTicker();
        pruneOldTrips();
    }

    // ==========================================================================
    // 写入
    // ==========================================================================

    /**
     * 读线程逐行调用。isBackfill=true 表示 logcat 回放的历史段：
     * 只接受第一次（开机至今的历史录像），后续通道重建回放一律不再重复灌入。
     */
    public static synchronized void appendLine(String line, boolean isBackfill) {
        if (tripDir == null || closed || writeFailed || line == null) {
            return;
        }
        if (isBackfill) {
            if (backfillAccepted) {
                return;
            }
        } else {
            backfillAccepted = true;
        }
        pending.append(line).append('\n');
        pendingLines++;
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
        if (writer == null || pending.length() == 0) {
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
        closeWriter();
        openNextPart();
    }

    private static void openNextPart() {
        partIndex++;
        partFile = new File(tripDir, String.format(Locale.US, "part_%03d.log", partIndex));
        partBytes = 0;
        openWriter(partFile, false);
    }

    private static boolean openWriter(File file, boolean append) {
        try {
            writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file, append), "UTF-8"), 64 * 1024);
            return true;
        } catch (Throwable t) {
            writeFailed = true;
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
                synchronized (TripLogRecorder.class) {
                    if (closed || tripDir == null) {
                        return;
                    }
                    long now = System.currentTimeMillis();
                    if (pendingLines > 0 && (finaleMode || now - lastFlushMs >= FLUSH_INTERVAL_MS)) {
                        flushNow();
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
        File f = new File(dir, "summary.json");
        if (!f.exists()) {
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
            JSONObject o = new JSONObject();
            o.put("folder", tripDir.getName());
            o.put("startMs", tripStartMs);
            o.put("startTime", fmtHuman(tripStartMs));
            o.put("ignitionMs", ignitionMs);
            o.put("ignitionTime", ignitionMs > 0 ? fmtHuman(ignitionMs) : "");
            o.put("engineOffMs", engineOffMs);
            o.put("engineOffTime", engineOffMs > 0 ? fmtHuman(engineOffMs) : "");
            o.put("doorOpenMs", doorOpenMs);
            o.put("doorOpenTime", doorOpenMs > 0 ? fmtHuman(doorOpenMs) : "");
            o.put("ignited", ignited);
            o.put("state", closed ? "已结束" : (finaleMode ? "收尾中" : (ignited ? "行程中" : "预行程")));
            o.put("parts", partIndex);
            o.put("appVersion", app.onepve.geely2022.BuildConfig.VERSION_NAME);
            writeJson(new File(tripDir, "summary.json"), o);
        } catch (Throwable ignored) {
        }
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
    public static String listAsJson() {
        JSONArray arr = new JSONArray();
        try {
            File root = tripRoot();
            File[] dirs = root.listFiles();
            if (dirs != null) {
                List<File> list = new ArrayList<>();
                for (File d : dirs) {
                    if (d.isDirectory()) {
                        list.add(d);
                    }
                }
                Collections.sort(list, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return b.getName().compareTo(a.getName());
                    }
                });
                for (File d : list) {
                    arr.put(describe(d));
                }
            }
        } catch (Throwable ignored) {
        }
        return arr.toString();
    }

    private static JSONObject describe(File d) {
        JSONObject o = new JSONObject();
        try {
            JSONObject sum = readSummary(d);
            String name = d.getName();
            long startMs = sum.optLong("startMs", 0);
            long endMs = sum.optLong("doorOpenMs", 0);
            long size = StorageOps.getDirSizeBytes(d);
            int parts = 0;
            File[] files = d.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.getName().startsWith("part_") && f.getName().endsWith(".log")) {
                        parts++;
                    }
                }
            }
            boolean running = (tripDir != null && !closed && tripDir.getAbsolutePath().equals(d.getAbsolutePath()));
            o.put("name", name);
            o.put("running", running);
            o.put("ignited", sum.optBoolean("ignited", false));
            o.put("startTime", sum.optString("startTime", name));
            o.put("endTime", endMs > 0 ? fmtHuman(endMs) : "");
            long spanMs = (endMs > 0 ? endMs : System.currentTimeMillis()) - (startMs > 0 ? startMs : System.currentTimeMillis());
            o.put("durationText", formatDuration(spanMs));
            o.put("sizeBytes", size);
            o.put("sizeText", StorageOps.formatFileSize(size));
            o.put("parts", parts);
            String state;
            if (running) {
                state = finaleMode ? "收尾中" : (ignited ? "进行中" : "预行程");
            } else {
                state = sum.optString("state", "已结束");
            }
            o.put("stateText", state);
            o.put("zipName", ZIP_PREFIX + name + ".zip");
            File zip = new File(StorageOps.getAppDownloadDir(), ZIP_PREFIX + name + ".zip");
            o.put("zipExists", zip.exists());
            o.put("zipping", zipping && name.equals(zipDirName));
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

    /** 打包进度（界面轮询用）。 */
    public static String progressJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("zipping", zipping);
            o.put("name", zipDirName == null ? "" : zipDirName);
            o.put("percent", zipPercent);
            o.put("message", zipMessage == null ? "" : zipMessage);
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    /** 启动后台打包：脱敏后压成 zip 放 Download 根目录，成功后自动删除源文件夹。 */
    public static synchronized String startZip(final String dirName, ZipListener listener) {
        zipListener = listener;
        if (zipping) {
            return "{\"started\":false,\"message\":\"正在打包上一条行程，请稍候\"}";
        }
        final File root = tripRoot();
        final File dir = safeChild(root, dirName);
        if (dir == null || !dir.isDirectory()) {
            return "{\"started\":false,\"message\":\"行程不存在\"}";
        }
        if (tripDir != null && !closed && tripDir.getAbsolutePath().equals(dir.getAbsolutePath())) {
            return "{\"started\":false,\"message\":\"这条行程还在写，等结束后再打包\"}";
        }
        zipping = true;
        zipDirName = dirName;
        zipPercent = 0;
        zipMessage = "准备打包";
        new Thread(new Runnable() {
            @Override
            public void run() {
                JSONObject res = new JSONObject();
                try {
                    res = doZip(dir);
                } catch (Throwable t) {
                    try {
                        res.put("success", false);
                        res.put("message", "打包失败：" + t.getMessage());
                    } catch (Throwable ignored) {
                    }
                }
                zipping = false;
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

    private static JSONObject doZip(File dir) throws Exception {
        JSONObject res = new JSONObject();
        File[] files = dir.listFiles();
        List<File> ordered = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                if (f.isFile()) {
                    ordered.add(f);
                }
            }
        }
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
        File zip = new File(StorageOps.getAppDownloadDir(), ZIP_PREFIX + dir.getName() + ".zip");
        if (zip.exists() && !zip.delete()) {
            res.put("success", false);
            res.put("message", "旧压缩包删不掉，请稍后重试");
            return res;
        }
        ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zip));
        long done = 0;
        try {
            for (File f : ordered) {
                zos.putNextEntry(new ZipEntry(f.getName()));
                BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"), 32 * 1024);
                String line;
                StringBuilder chunk = new StringBuilder(32 * 1024);
                int sinceTick = 0;
                while ((line = r.readLine()) != null) {
                    // 与上传包同一套脱敏规则：车架号/手机号/位置一律抹掉
                    chunk.append(LogArchive.desensitizeLogLine(line)).append('\n');
                    done += line.length() + 1;
                    sinceTick++;
                    if (sinceTick >= 2000) {
                        sinceTick = 0;
                        zos.write(chunk.toString().getBytes("UTF-8"));
                        chunk.setLength(0);
                        reportZipProgress(total <= 0 ? 90 : (int) (done * 100 / total));
                    }
                }
                r.close();
                if (chunk.length() > 0) {
                    zos.write(chunk.toString().getBytes("UTF-8"));
                }
                zos.closeEntry();
                reportZipProgress(total <= 0 ? 90 : (int) (done * 100 / total));
            }
            zos.finish();
        } finally {
            try {
                zos.close();
            } catch (Throwable ignored) {
            }
        }
        reportZipProgress(96);
        zipMessage = "清理源文件";
        deleteRecursive(dir);
        pruneOldTrips();
        res.put("success", true);
        res.put("message", "已打包：" + zip.getName() + "（" + StorageOps.formatFileSize(zip.length()) + "），源文件夹已删除");
        res.put("file", zip.getAbsolutePath());
        res.put("sizeText", StorageOps.formatFileSize(zip.length()));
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

    /** 删除整条行程（含所有分段与 summary）。 */
    public static synchronized String deleteTrip(String dirName) {
        JSONObject res = new JSONObject();
        try {
            File dir = safeChild(tripRoot(), dirName);
            if (dir == null || !dir.isDirectory()) {
                res.put("success", false);
                res.put("message", "行程不存在");
                return res.toString();
            }
            if (tripDir != null && !closed && tripDir.getAbsolutePath().equals(dir.getAbsolutePath())) {
                res.put("success", false);
                res.put("message", "这条行程还在写，结束后才能删");
                return res.toString();
            }
            boolean ok = deleteRecursive(dir);
            File zip = new File(StorageOps.getAppDownloadDir(), ZIP_PREFIX + dirName + ".zip");
            if (zip.exists()) {
                zip.delete();
            }
            pruneOldTrips();
            res.put("success", ok);
            res.put("message", ok ? "已删除整条行程日志" : "删除不完整，请重试");
        } catch (Throwable t) {
            try {
                res.put("success", false);
                res.put("message", "删除失败：" + t.getMessage());
            } catch (Throwable ignored) {
            }
        }
        return res.toString();
    }

    /** 防止路径穿越：只允许行程根目录下的一级子目录名。 */
    private static File safeChild(File root, String name) {
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("..")) {
            return null;
        }
        return new File(root, name);
    }

    /** 只按行程条数滚动：保留最近 5 条，连同对应压缩包一起清掉。 */
    private static void pruneOldTrips() {
        try {
            File root = tripRoot();
            File[] dirs = root.listFiles();
            if (dirs == null) {
                return;
            }
            List<File> list = new ArrayList<>();
            for (File d : dirs) {
                if (d.isDirectory()) {
                    list.add(d);
                }
            }
            Collections.sort(list, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return b.getName().compareTo(a.getName());
                }
            });
            for (int i = KEEP_TRIPS; i < list.size(); i++) {
                File old = list.get(i);
                if (tripDir != null && tripDir.getAbsolutePath().equals(old.getAbsolutePath())) {
                    continue;
                }
                deleteRecursive(old);
                File zip = new File(StorageOps.getAppDownloadDir(), ZIP_PREFIX + old.getName() + ".zip");
                if (zip.exists()) {
                    zip.delete();
                }
                AppLogger.diag(MODULE, "行程日志超过 " + KEEP_TRIPS + " 条，已自动清掉最旧的：" + old.getName());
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