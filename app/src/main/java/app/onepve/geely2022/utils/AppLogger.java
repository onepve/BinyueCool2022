package app.onepve.geely2022.utils;

import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import app.onepve.geely2022.utils.StorageOps;

/**
 * 缤越COOL持久化运行日志系统
 * 1. 日志内存环形缓冲区上限 500 行，零磁盘 I/O 写入损耗保护闪存
 * 2. 8 大领域业务采集开关细分控制，抑制日志风暴
 * 3. 车辆迎宾、系统启动、屏幕采集作为基础自检信息硬性常驻首部，不受开关过滤
 * 4. 支持在工具箱内快速查看近 500 行日志、实时刷新与一键清空、ZIP 打包导出
 */
public class AppLogger {

    private static final String TAG = "BinyueCool2022_Logger";
    private static final String LOG_FILENAME = "geely2022.log";
    private static final int MAX_BACKUP_COUNT = 2; // 最多保留 2 个历史切片
    private static final long LOG_DEDUP_MILLIS = 1000L; // 相同模块相同消息 1s 内不重复写盘
    private static final int MAX_MEMORY_LOGS = 500; // 内存环形缓冲区上限（零磁盘写入保护闪存）
    private static final java.util.LinkedList<String> memoryLogs = new java.util.LinkedList<>();

    private static final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA);
    private static final java.util.Map<String, Long> lastLogTime = new java.util.HashMap<>();

    private static android.content.Context appContext = null;
    private static final String PREFS_LOG_SWITCHES = "log_module_switches";

    // 9 大领域核心业务采集开关
    private static final java.util.List<String> KNOWN_MODULES = java.util.Arrays.asList(
            "车身联动", "挡位与模式", "车门与尾门", "方控按键",
            "音频与蓝牙", "专车语音", "屏保与主题", "电源与系统", "行程油耗");

    private static final java.util.Map<String, Boolean> DEFAULT_MODULE_STATES = new java.util.HashMap<>();
    static {
        // 日志按需采集哲学：默认全关，按需开启（开机零日志、零磁盘 I/O 磨损、零日志风暴）
        DEFAULT_MODULE_STATES.put("车身联动", false);
        DEFAULT_MODULE_STATES.put("挡位与模式", false);
        DEFAULT_MODULE_STATES.put("车门与尾门", false);
        DEFAULT_MODULE_STATES.put("方控按键", false);
        DEFAULT_MODULE_STATES.put("音频与蓝牙", false);
        DEFAULT_MODULE_STATES.put("专车语音", false);
        DEFAULT_MODULE_STATES.put("屏保与主题", false);
        // 【2026-12-07 D 步】电源与系统升为开机自检基线，必须常驻（开机记录不受开关过滤）
        DEFAULT_MODULE_STATES.put("电源与系统", true);
        DEFAULT_MODULE_STATES.put("行程油耗", false);
    }

    // 旧标签智能收敛映射表：杜绝散落的 40+ 标签脱离开关管控
    // 【2026-12-07 D 步】旧标签映射表已整体删除。
    // 全仓 383 处调用点已全部改用 9 大规范分类名，不再需要运行时兜底映射。
    // 映射表原本是为「散乱标签脱离开关管控」兜底，现在标签已收敛，映射表即死代码。

    /**
     * 判断是否为每次开机自检必显的基准模块（不受任何开关控制，永久记录）
     * 【2026-12-07 D 步】标签已收敛为 9 大规范分类，开机自启相关记录统一归入
     * 「电源与系统」。本车型专用版不存在跨车型自启兼容问题，无需再为旧标签单独常驻；
     * 但「电源与系统」本身必须常驻，否则开机记录会被开关过滤掉。
     */
    public static boolean isSystemBaseline(String module) {
        if (module == null) return false;
        return "电源与系统".equals(module.trim());
    }

    /**
     * 【2026-12-07 D 步】分类名规范化：只接受 9 大规范分类，其余一律归入「电源与系统」。
     * 调用点已全部改用规范名，此处仅为防御——防止将来有人手写散乱标签脱离开关管控。
     */
    public static String normalizeModule(String module) {
        if (module == null || module.trim().isEmpty()) return "电源与系统";
        String trimmed = module.trim();
        return KNOWN_MODULES.contains(trimmed) ? trimmed : "电源与系统";
    }

    public static void init(android.content.Context ctx) {
        if (ctx != null) appContext = ctx.getApplicationContext();
    }

    /** 是否已拿到上下文（服务先于界面启动时可能还没有） */
    public static boolean isInitialized() {
        return appContext != null;
    }

    public static boolean isModuleEnabled(String module) {
        if (isSystemBaseline(module)) return true;
        String norm = normalizeModule(module);
        if (isSystemBaseline(norm)) return true;
        if (appContext == null) {
            Boolean def = DEFAULT_MODULE_STATES.get(norm);
            return def != null && def;
        }
        Boolean def = DEFAULT_MODULE_STATES.get(norm);
        try {
            // 冷启动关键：服务先于界面启动时往往处于锁定引导阶段，
            // 此时直读 CE 存储会抛 IllegalStateException，日志开关判定一崩，
            // 整个启动取证就全丢了 —— 车主看到的是「开机没自启」，实际是自启了但没留下痕迹。
            // 统一走可处理 Direct Boot 的读取入口。
            android.content.SharedPreferences prefs =
                    app.onepve.geely2022.utils.PrefUtils.getAppPreferences(appContext);
            if (prefs == null) return def != null && def;
            if (prefs.contains(norm)) {
                return prefs.getBoolean(norm, def != null && def);
            }
            // 【v1.8.36 补回】本版把八个记录开关的存放位置从 log_module_switches 换到了统一设置，
            // 但没有搬旧值：老车主升级后，之前开过的开关全成孤儿，八项一起回落默认关闭，
            // 应用自己的日志从此一条不写。这里做只读兜底——新位置没有就回老位置取，
            // 不写任何东西（避免在读取路径上产生副作用）；车主一旦重新拨动开关，
            // setModuleEnabled 会把值写进新位置，此后新位置优先。
            try {
                android.content.SharedPreferences legacy =
                        appContext.getSharedPreferences(PREFS_LOG_SWITCHES, android.content.Context.MODE_PRIVATE);
                if (legacy != null && legacy.contains(norm)) {
                    return legacy.getBoolean(norm, def != null && def);
                }
            } catch (Throwable ignored) {
                // Direct Boot 未解锁时读 CE 存储会抛异常，回落默认值即可
            }
            return def != null && def;
        } catch (Throwable t) {
            return def != null && def;
        }
    }

    public static void setModuleEnabled(String module, boolean enabled) {
        if (appContext == null) return;
        String norm = normalizeModule(module);
        // 开机自检基线常驻：不允许通过接口关闭，否则开机记录丢失，问题无法排查
        if (!enabled && isSystemBaseline(norm)) return;
        android.content.SharedPreferences prefs = app.onepve.geely2022.utils.PrefUtils.getAppPreferences(appContext);
        if (prefs == null) return;
        prefs.edit().putBoolean(norm, enabled).apply();
    }

    public static String getAllModuleSwitchesJson() {
        try {
            org.json.JSONObject obj = new org.json.JSONObject();
            for (String m : KNOWN_MODULES) {
                obj.put(m, isModuleEnabled(m));
            }
            return obj.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    public static File getLogFile() {
        File downloadDir = StorageOps.getAppDownloadDir();
        return new File(downloadDir, LOG_FILENAME);
    }

    public static String getLogFilePath() {
        return getLogFile().getAbsolutePath();
    }

    public static void i(String module, String message) {
        writeLog("INFO", module, message, null);
    }

    public static void w(String module, String message) {
        writeLog("WARN", module, message, null);
    }

    public static void e(String module, String message) {
        writeLog("ERROR", module, message, null);
    }

    public static void e(String module, String message, Throwable tr) {
        writeLog("ERROR", module, message, tr);
    }

    /**
     * 诊断通道日志（通道自愈/断流取证专用）
     *
     * 与 i/w/e 的根本区别：**只输出到系统 logcat，绝不进 guard.log 内存日志**。
     * 1. 不受 8 大领域开关管控 —— 开关全关也能在系统 logcat 里查到通道健康轨迹；
     * 2. 不占内存环形缓冲区 —— 诊断通道自身永远不会刷屏，也永远不会把真实业务日志挤出 500 行窗口。
     * 抓包导出的 all.log / app.log 天然包含本通道内容，排查时照旧能看到。
     */
    public static void diag(String module, String message) {
        String norm = module == null ? "系统启动" : module.trim();
        Log.i(TAG, "[" + norm + "] " + message);
    }

    /**
     * 核心操作打点记录
     */
    public static void action(final String module, final String actionName, final boolean success, final String details) {
        String statusStr = success ? "成功 [PASS]" : "失败 [FAIL]";
        String fullMsg = actionName + " -> " + statusStr + (details != null && !details.isEmpty() ? " (" + details + ")" : "");
        writeLog(success ? "INFO" : "ERROR", module, fullMsg, null);
    }

    /**
     * 【2026-12-07 B 步】把开机相对耗时格式化成 T+HH:MM:SS.mmm
     * 主排序键：单调递增，不受车机 RTC 校时影响，冷启动取证永远可信。
     */
    static String formatUptime(long elapsedMs) {
        long ms = elapsedMs % 1000;
        long totalSec = elapsedMs / 1000;
        long sec = totalSec % 60;
        long min = (totalSec / 60) % 60;
        long hour = totalSec / 3600;
        return String.format(Locale.CHINA, "T+%02d:%02d:%02d.%03d", hour, min, sec, ms);
    }

    /**
     * 【2026-12-07 B 步】判定墙上时间是否明显未校时。
     * 实测冷启动日志里时间是 2010-01-01（出厂时间），年份低于 2020 一律视为未校时。
     */
    static boolean isClockUnsynced(long wallTimeMs) {
        java.util.Calendar cal = java.util.Calendar.getInstance(Locale.CHINA);
        cal.setTimeInMillis(wallTimeMs);
        return cal.get(java.util.Calendar.YEAR) < 2020;
    }

    private static void writeLog(final String level, final String rawModule, final String message, final Throwable tr) {
        final long time = System.currentTimeMillis();
        final String module = normalizeModule(rawModule);

        // 高频模块被用户关闭时：不再写文件，也不再输出 logcat（ERROR 与 系统基准自检始终保留）
        final boolean fileEnabled = "ERROR".equals(level) || isSystemBaseline(module) || isModuleEnabled(module);

        // 抑制日志风暴：同一模块+消息 1s 内只写一次（异常/ERROR 不受限）
        String dedupKey = level + "|" + module + "|" + message;
        synchronized (lastLogTime) {
            Long last = lastLogTime.get(dedupKey);
            if (last != null && (time - last) < LOG_DEDUP_MILLIS && !"ERROR".equals(level)) {
                return;
            }
            // 防去重表无限膨胀（含变量值的消息会不断产生新 key，长年运行会持续吃内存拖慢全机）
            if (lastLogTime.size() > 500) {
                lastLogTime.clear();
            }
            lastLogTime.put(dedupKey, time);
        }

        // 同时在系统 Logcat 输出（高频模块关闭时仅保留 ERROR；守护线程已过滤本应用标签，避免回环）
        String logcatMsg = "[" + module + "] " + message;
        if ("ERROR".equals(level)) {
            if (tr != null) Log.e(TAG, logcatMsg, tr);
            else Log.e(TAG, logcatMsg);
        } else if (fileEnabled) {
            if ("WARN".equals(level)) {
                Log.w(TAG, logcatMsg);
            } else {
                Log.i(TAG, logcatMsg);
            }
        }

        if (!fileEnabled) return;

        // 纯内存写入：极速入队，零磁盘 I/O 损耗，彻底保护车机闪存芯片
        // 【2026-12-07 守护日志整理 B 步】时间戳改双轨制。
        // 实测日志 939660 的 guard.log 里 42 行有 17 行是「2010-01-01」：
        // 车机冷启动时 RTC 尚未同步，new Date() 拿到的是出厂时间，时间轴从 2010 直接跳到 2026，
        // 排查启动耗时会被彻底误导。
        // 现在主键改为「开机相对耗时」（elapsedRealtime，单调递增，永不受校时影响），
        // 墙上时间降为辅助列；年份明显不对时标注「未校时」。
        String timeStr;
        synchronized (dateFormat) {
            timeStr = dateFormat.format(new Date(time));
        }
        final long elapsedMs = android.os.SystemClock.elapsedRealtime();
        final String uptimeStr = formatUptime(elapsedMs);
        final boolean clockUnsynced = isClockUnsynced(time);
        final String wallStr = clockUnsynced ? timeStr + " 未校时" : timeStr;

        StringBuilder sb = new StringBuilder(160);
        sb.append('[').append(uptimeStr).append(" | ").append(wallStr).append("] ")
                .append('[').append(level).append("] ")
                .append('[').append(module).append("] ")
                .append(message);

        if (tr != null) {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            tr.printStackTrace(pw);
            sb.append('\n').append(sw.toString());
        }
        String entry = sb.toString();

        synchronized (memoryLogs) {
            if (memoryLogs.size() >= MAX_MEMORY_LOGS) {
                memoryLogs.removeFirst();
            }
            memoryLogs.addLast(entry);
        }
    }

    // 【2026-12-07 守护日志整理 C 步】启动摘要区
    // 实测 guard.log 42 行里 28 行是「启动取证」（占 67%），onResume 同事件重复 4 次，
    // 最关键的「硬件就绪 ready=false」淹没在第 34 行没人看得到。
    // 现在摘要区固定预留 20 行、永不被运行期日志冲掉，启动结论一行说清。
    private static final int MAX_SUMMARY_LOGS = 20;
    private static final java.util.LinkedList<String> summaryLogs = new java.util.LinkedList<>();
    // 同事件去重：60 秒内同一事件只更新计数，不新增行
    private static final long EVENT_DEDUP_MILLIS = 60_000L;
    private static final java.util.Map<String, long[]> eventTracker = new java.util.HashMap<>();

    /**
     * 【C 步】写入启动摘要（固定预留区，永不被运行期日志冲掉）
     * 用于：版本、车型、PID、就绪判定、失败原因等一眼要看到的结论。
     */
    public static void summary(String module, String message) {
        String entry = buildEntry("INFO", normalizeModule(module), message);
        synchronized (summaryLogs) {
            if (summaryLogs.size() >= MAX_SUMMARY_LOGS) {
                summaryLogs.removeFirst();
            }
            summaryLogs.addLast(entry);
        }
        Log.i(TAG, "[" + normalizeModule(module) + "] " + message);
    }

    /**
     * 【C 步】写入启动结论（每次启动只写一条，异常自动升为 WARN/ERROR 并置顶）
     * 解决「最重要的异常淹没在噪音里」：ready=false 时升为 ERROR 并插到摘要区首行。
     */
    public static void bootConclusion(boolean ok, String message) {
        String entry = buildEntry(ok ? "INFO" : "ERROR", "系统启动", "启动结论 | " + message);
        synchronized (summaryLogs) {
            if (summaryLogs.size() >= MAX_SUMMARY_LOGS) {
                summaryLogs.removeFirst();
            }
            if (ok) {
                summaryLogs.addLast(entry);
            } else {
                summaryLogs.addFirst(entry); // 异常置顶
            }
        }
        if (ok) Log.i(TAG, "[系统启动] 启动结论 | " + message);
        else Log.e(TAG, "[系统启动] 启动结论 | " + message);
    }

    /**
     * 【C 步】同事件去重写入：60 秒内同一 key 只更新计数，不新增行
     * 实测 onResume 被记 4 次占 4 行，零新信息。
     */
    public static void eventOnce(String module, String eventKey, String message) {
        final long now = android.os.SystemClock.elapsedRealtime();
        final String key = normalizeModule(module) + "|" + eventKey;
        long[] st;
        synchronized (eventTracker) {
            st = eventTracker.get(key);
            if (st != null && (now - st[0]) < EVENT_DEDUP_MILLIS) {
                st[1]++; // 计数 +1，不新增行
                st[2] = now; // 更新末次时间
                return;
            }
            if (eventTracker.size() > 200) eventTracker.clear();
            eventTracker.put(key, new long[]{now, 1L, now});
        }
        writeLog("INFO", module, message, null);
    }

    /** 构造一行日志条目（与 writeLog 同格式，供摘要区复用） */
    private static String buildEntry(String level, String module, String message) {
        final long time = System.currentTimeMillis();
        String timeStr;
        synchronized (dateFormat) {
            timeStr = dateFormat.format(new Date(time));
        }
        final long elapsedMs = android.os.SystemClock.elapsedRealtime();
        final boolean unsynced = isClockUnsynced(time);
        final String wallStr = unsynced ? timeStr + " 未校时" : timeStr;
        return "[" + formatUptime(elapsedMs) + " | " + wallStr + "] "
                + "[" + level + "] [" + module + "] " + message;
    }

    /**
     * 将当前内存守护日志直接打包压缩为 ZIP，并在完成时物理清理历史碎片
     */
    public static org.json.JSONObject exportGuardLogZip(android.content.Context context) {
        org.json.JSONObject result = new org.json.JSONObject();
        try {
            File downloadDir = StorageOps.getAppDownloadDir();
            if (!downloadDir.exists()) downloadDir.mkdirs();
            String timeStamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(new Date());
            File zipFile = new File(downloadDir, "Geely_Log_Guard_" + timeStamp + ".zip");
            if (zipFile.exists()) zipFile.delete();

            // 【C 步】导出三段拆分：摘要 / 明细，原先全部混在一起看不得
            StringBuilder sb = new StringBuilder(memoryLogs.size() * 128);
            sb.append("=== 守护日志格式 v2 (2026-12-07) ===\n");
            sb.append("时间轴主键为开机相对耗时 T+HH:MM:SS.mmm，竖线后为墙上时间（冷启动未校时会标注）\n\n");
            sb.append("────────── 【摘要区：启动结论，固定保留 20 行】 ──────────\n");
            synchronized (summaryLogs) {
                if (summaryLogs.isEmpty()) {
                    sb.append("（本次开机无启动摘要记录）\n");
                } else {
                    for (String l : summaryLogs) {
                        sb.append(l).append('\n');
                    }
                }
            }
            sb.append("\n────────── 【明细区：运行期日志，上限 500 行】 ──────────\n");
            synchronized (memoryLogs) {
                for (String l : memoryLogs) {
                    sb.append(l).append('\n');
                }
            }
            if (sb.length() == 0) {
                sb.append("暂无守护日志记录（开机运行至今零磁盘写入）。\n");
            }

            byte[] logBytes = sb.toString().getBytes("UTF-8");
            try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(new FileOutputStream(zipFile))) {
                java.util.zip.ZipEntry entry = new java.util.zip.ZipEntry("guard.log");
                zos.putNextEntry(entry);
                zos.write(logBytes);
                zos.closeEntry();
            }

            // 清理可能残留的历史未压缩 log 文件，保持磁盘纯净
            try {
                File oldLog = getLogFile();
                if (oldLog.exists()) oldLog.delete();
            } catch (Exception ignored) {}

            result.put("success", true);
            result.put("path", zipFile.getAbsolutePath());
            result.put("filename", zipFile.getName());
            result.put("size", zipFile.length());
            result.put("message", "守护日志已导出: " + zipFile.getName());
        } catch (Exception e) {
            try {
                result.put("success", false);
                result.put("message", "导出守护日志异常: " + e.getMessage());
            } catch (Exception ignored) {}
        }
        return result;
    }

    /**
     * 读取最近的 N 行守护日志（直接从纯内存环形缓冲区读取，0 磁盘 I/O 损耗）
     */
    public static String readRecentLogs(int maxLines) {
        synchronized (memoryLogs) {
            if (memoryLogs.isEmpty()) {
                return "暂无守护日志记录（开机至今纯内存运行，零磁盘写入）。";
            }
            int start = Math.max(0, memoryLogs.size() - maxLines);
            StringBuilder sb = new StringBuilder(memoryLogs.size() * 128);
            for (int i = start; i < memoryLogs.size(); i++) {
                sb.append(memoryLogs.get(i)).append('\n');
            }
            return sb.toString();
        }
    }

    /**
     * 清空当前内存守护日志
     */
    public static boolean clearLog() {
        synchronized (memoryLogs) {
            memoryLogs.clear();
        }
        try {
            File file = getLogFile();
            if (file.exists()) {
                file.delete();
            }
            File dir = file.getParentFile();
            if (dir != null && dir.exists()) {
                for (int i = 1; i <= MAX_BACKUP_COUNT; i++) {
                    File bk = new File(dir, LOG_FILENAME + "." + i);
                    if (bk.exists()) bk.delete();
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 获取日志内存缓冲状态字符串
     */
    public static String getLogFileSizeStr() {
        synchronized (memoryLogs) {
            return "内存缓冲 (" + memoryLogs.size() + " 行)";
        }
    }
}
