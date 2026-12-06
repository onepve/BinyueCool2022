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

    // 8 大领域核心业务采集开关
    private static final java.util.List<String> KNOWN_MODULES = java.util.Arrays.asList(
            "车身联动", "挡位与模式", "车门与尾门", "方控按键",
            "音频与蓝牙", "专车语音", "屏保与主题", "电源与系统");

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
        DEFAULT_MODULE_STATES.put("电源与系统", false);
    }

    // 旧标签智能收敛映射表：杜绝散落的 40+ 标签脱离开关管控
    private static final java.util.Map<String, String> MODULE_MAPPING = new java.util.HashMap<>();
    static {
        // 车身联动
        MODULE_MAPPING.put("安全守护", "车身联动");
        MODULE_MAPPING.put("车身状态", "车身联动");

        // 挡位与模式
        MODULE_MAPPING.put("挡位状态", "挡位与模式");
        MODULE_MAPPING.put("驾驶模式", "挡位与模式");

        // 车门与尾门
        MODULE_MAPPING.put("车门状态", "车门与尾门");

        // 方控按键
        MODULE_MAPPING.put("方控设置", "方控按键");

        // 音频与蓝牙
        MODULE_MAPPING.put("蓝牙音频", "音频与蓝牙");
        MODULE_MAPPING.put("音频通道", "音频与蓝牙");
        MODULE_MAPPING.put("音频路由", "音频与蓝牙");
        MODULE_MAPPING.put("声音设置", "音频与蓝牙");

        // 专车语音
        MODULE_MAPPING.put("语音播报", "专车语音");
        MODULE_MAPPING.put("语音资产", "专车语音");

        // 屏保与主题 (纠正原先屏保跑到电源状态的错位)
        MODULE_MAPPING.put("车机屏保", "屏保与主题");
        MODULE_MAPPING.put("兔子主题", "屏保与主题");
        MODULE_MAPPING.put("车机主题", "屏保与主题");
        MODULE_MAPPING.put("开机自愈", "屏保与主题");

        // 电源与系统
        MODULE_MAPPING.put("电源状态", "电源与系统");
        MODULE_MAPPING.put("系统电源", "电源与系统");
        MODULE_MAPPING.put("开机守护", "电源与系统");
        MODULE_MAPPING.put("更新守护", "电源与系统");
        MODULE_MAPPING.put("更新下载", "电源与系统");
        MODULE_MAPPING.put("应用管理", "电源与系统");
        MODULE_MAPPING.put("应用冻结", "电源与系统");
        MODULE_MAPPING.put("应用安装", "电源与系统");
        MODULE_MAPPING.put("应用商店", "电源与系统");
        MODULE_MAPPING.put("应用权限", "电源与系统");
        MODULE_MAPPING.put("应用启动", "电源与系统");
        MODULE_MAPPING.put("应用监听", "电源与系统");
        MODULE_MAPPING.put("安装自愈", "电源与系统");
        MODULE_MAPPING.put("白名单", "电源与系统");
        MODULE_MAPPING.put("防覆写锁", "电源与系统");
        MODULE_MAPPING.put("系统导航", "电源与系统");
        MODULE_MAPPING.put("系统状态", "电源与系统");
        MODULE_MAPPING.put("系统设置", "电源与系统");
        MODULE_MAPPING.put("系统退出", "电源与系统");
        MODULE_MAPPING.put("悬浮胶囊", "电源与系统");
        MODULE_MAPPING.put("座舱自动化", "电源与系统");
        MODULE_MAPPING.put("系统日志", "电源与系统");
    }

    /**
     * 判断是否为每次开机自检必显的基准模块（不受任何开关控制，永久记录）
     */
    public static boolean isSystemBaseline(String module) {
        // 冷启动取证必须无条件常驻：车主反馈「开机没自启」时，
        // 唯一能回答这个问题的就是开机那几行记录。
        // 原先「自启判定」「开机守护」被折进「电源与系统」，而该模块默认关闭，
        // 结果是自启了也没留下任何痕迹，问题永远查不清。这几类归入基础自检，不受开关过滤。
        if (module == null) return false;
        String norm = module.trim();
        if ("车辆迎宾".equals(norm) || "系统启动".equals(norm) || "屏幕采集".equals(norm)) return true;
        // 开机/自启/解锁相关的取证标签一律常驻
        return norm.startsWith("开机") || norm.startsWith("自启") || norm.startsWith("解锁");
    }

    public static String normalizeModule(String module) {
        if (module == null || module.trim().isEmpty()) return "系统启动";
        String trimmed = module.trim();
        if (isSystemBaseline(trimmed)) return trimmed;
        if (KNOWN_MODULES.contains(trimmed)) return trimmed;
        String mapped = MODULE_MAPPING.get(trimmed);
        return mapped != null ? mapped : "电源与系统";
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
        File downloadDir = SystemUtils.getAppDownloadDir();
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
        String timeStr;
        synchronized (dateFormat) {
            timeStr = dateFormat.format(new Date(time));
        }

        StringBuilder sb = new StringBuilder(128);
        sb.append('[').append(timeStr).append("] ")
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

    /**
     * 将当前内存守护日志直接打包压缩为 ZIP，并在完成时物理清理历史碎片
     */
    public static org.json.JSONObject exportGuardLogZip(android.content.Context context) {
        org.json.JSONObject result = new org.json.JSONObject();
        try {
            File downloadDir = SystemUtils.getAppDownloadDir();
            if (!downloadDir.exists()) downloadDir.mkdirs();
            String timeStamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(new Date());
            File zipFile = new File(downloadDir, "Geely_Log_Guard_" + timeStamp + ".zip");
            if (zipFile.exists()) zipFile.delete();

            StringBuilder sb = new StringBuilder(memoryLogs.size() * 128);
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
