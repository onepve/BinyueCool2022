package app.onepve.geely2022.utils;

import android.util.Log;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 缤越COOL运行日志（纯内存环形缓冲）
 * 1. 上限 500 行，零磁盘写入，不磨闪存
 * 2. 所有分类固定全记（2026-12-22 取消分类采集开关，行程日志要保证完整）
 * 3. 工具箱内实时查看最近 500 行，3 秒刷新
 */
public class AppLogger {

    private static final String TAG = "BinyueCool2022_Logger";
    private static final long LOG_DEDUP_MILLIS = 1000L; // 相同模块相同消息 1s 内不重复写盘
    private static final int MAX_MEMORY_LOGS = 500; // 内存环形缓冲区上限（零磁盘写入保护闪存）
    private static final java.util.LinkedList<String> memoryLogs = new java.util.LinkedList<>();

    private static final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA);
    private static final java.util.Map<String, Long> lastLogTime = new java.util.HashMap<>();

    private static android.content.Context appContext = null;

    // 9 大领域核心业务采集开关
    private static final java.util.List<String> KNOWN_MODULES = java.util.Arrays.asList(
            "车身联动", "挡位与模式", "车门与尾门", "方控按键",
            "音频与蓝牙", "专车语音", "屏保与主题", "电源与系统", "行程油耗");

    // 旧标签智能收敛映射表：杜绝散落的 40+ 标签脱离开关管控
    // 【2026-12-07 D 步】旧标签映射表已整体删除。
    // 全仓 383 处调用点已全部改用 9 大规范分类名，不再需要运行时兜底映射。
    // 映射表原本是为「散乱标签脱离开关管控」兜底，现在标签已收敛，映射表即死代码。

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

    /**
     * 【2026-12-22 车主决定】九大分类全部常驻记录，开关整体下线。
     * 原因：行程日志是从这条日志流逐行抄的，任何一个分类被关掉，那一趟行程就永久缺那几类，
     * 车主拿着残缺的行程根本没法定位问题；开关留在界面上只会让人忘了开、白记一趟。
     */
    public static boolean isModuleEnabled(String module) {
        return true;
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
        // 全部类别常驻落盘（见 isModuleEnabled 注释）：行程日志必须完整，不再按开关过滤
        final boolean fileEnabled = true;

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
     * 【2026-12-24 车主定】界面展示专用：去掉行首的 T+ 开机相对耗时，只留可读的日期时间。
     *
     * T+ 是排查用的可信时间轴主键（冷启动 RTC 未校时时墙钟会从 2010 跳变），
     * 内存环形缓冲区与导出/落盘一律保留原格式，只在这里做展示层剥离，
     * 不删 formatUptime、不改 writeLog 拼接，避免破坏取证口径。
     * 一行 `[T+00:12:33.456 | 2026-12-24 10:00:00.123] [INFO] [模块] 消息`
     * 展示为 `[2026-12-24 10:00:00.123] [INFO] [模块] 消息`。
     */
    static String stripUptimeForDisplay(String logs) {
        if (logs == null || logs.isEmpty()) return logs;
        StringBuilder out = new StringBuilder(logs.length());
        int from = 0;
        while (from < logs.length()) {
            int nl = logs.indexOf('\n', from);
            if (nl < 0) nl = logs.length();
            String line = logs.substring(from, nl);
            if (line.startsWith("[T+")) {
                int sep = line.indexOf(" | ", 3);
                if (sep > 0 && sep < 40) {
                    line = "[" + line.substring(sep + 3);
                }
            }
            out.append(line);
            if (nl < logs.length()) out.append('\n');
            from = nl + 1;
        }
        return out.toString();
    }

    /** 界面展示用：原始日志去掉 T+ 前缀后返回（数据层仍保留 T+）。 */
    public static String readRecentLogsForDisplay(int maxLines) {
        return stripUptimeForDisplay(readRecentLogs(maxLines));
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
}
