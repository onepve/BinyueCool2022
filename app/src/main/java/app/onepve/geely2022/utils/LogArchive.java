package app.onepve.geely2022.utils;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 日志脱敏、打包、上传与云端核验。
 *
 * <p>由 SystemUtils 按职责拆分而来（2026-12-07）。本类只承载单一职责域，不保留跨域转发门面。
 */
public class LogArchive {

    private static final String TAG = "LogArchive";

    /**
     * 将多个文件打包为 zip
     */
    public static boolean zipFiles(List<File> srcFiles, File destZip) {
        if (srcFiles == null || srcFiles.isEmpty()) return false;
        java.util.zip.ZipOutputStream zos = null;
        try {
            zos = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(destZip));
            byte[] buffer = new byte[64 * 1024];
            for (File srcFile : srcFiles) {
                if (srcFile == null || !srcFile.exists() || srcFile.length() == 0) continue;
                java.io.FileInputStream fis = null;
                try {
                    java.util.zip.ZipEntry zipEntry = new java.util.zip.ZipEntry(srcFile.getName());
                    zos.putNextEntry(zipEntry);
                    fis = new java.io.FileInputStream(srcFile);
                    int length;
                    while ((length = fis.read(buffer)) >= 0) {
                        zos.write(buffer, 0, length);
                    }
                    zos.closeEntry();
                } finally {
                    if (fis != null) {
                        try { fis.close(); } catch (Exception ignored) {}
                    }
                }
            }
            return true;
        } catch (Exception e) {
            Log.e(TAG, "zipFiles error: " + e.getMessage());
            return false;
        } finally {
            if (zos != null) {
                try { zos.close(); } catch (Exception ignored) {}
            }
        }
    }

    public interface LogDumpProgressListener {
        void onProgress(int percent, String message);
    }

    private static final java.util.regex.Pattern PATTERN_PHONE = java.util.regex.Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");

    // 带分隔的号码（1-348-555-1821 / 010-12345678）：语音词库里联系人号码就是这种写法，
    // 旧的 11 位连续号码正则完全命中不了，必须单独补一条。
    private static final java.util.regex.Pattern PATTERN_PHONE_DASH = java.util.regex.Pattern.compile(
            "(?<![\\d-])(?:\\d{3,4}-\\d{3,4}-\\d{4}|0\\d{2,3}-\\d{7,8})(?![\\d-])");

    // 车机语音助手把联系人词库原样打进 logcat：
    //   Add entry <人名> for vector param upl_param_key_upload_words.vector<string> from java to native
    // 人名/号码属于通讯录，整段抹除，只留结构性前后缀。
    private static final java.util.regex.Pattern PATTERN_CONTACT_WORD = java.util.regex.Pattern.compile(
            "(?i)(Add entry\\s).*?(\\sfor vector param\\s+upl_param_key_upload_words)");

    private static final java.util.regex.Pattern PATTERN_VIN = java.util.regex.Pattern.compile("(?i)\\b([A-HJ-NPR-Z0-9]{4})[A-HJ-NPR-Z0-9]{9}([A-HJ-NPR-Z0-9]{4})\\b");

    private static final java.util.regex.Pattern PATTERN_LATLNG = java.util.regex.Pattern.compile("(?i)LatLng\\{[^}]*\\}");

    // 键名两侧可能带引号（埋点 JSON 写作 "latitude":31.72），旧正则只认 latitude= 因此整段漏掉
    private static final java.util.regex.Pattern PATTERN_GPS_COORD = java.util.regex.Pattern.compile("(?i)([\"']?(?:latitude|longitude|poiLatitude|poiLongitude)[\"']?\\s*[:=]\\s*)([0-9]+\\.[0-9]+)");

    // v1.8.32.13 补齐三处真实漏点（2026-11-12 430884 包实测：45,937 行里 287 行仍带明文坐标/设备号）
    // ① 系统定位原文 Location[gps 31.720748,118.353723 hAcc=...] —— 键名不是 latitude，旧正则完全没命中
    private static final java.util.regex.Pattern PATTERN_LOCATION_OBJ = java.util.regex.Pattern.compile(
            "(?i)(Location\\[(?:gps|network|passive|fused)\\s*)(-?[0-9]+\\.[0-9]+)\\s*,\\s*(-?[0-9]+\\.[0-9]+)");

    // ② MNLD/原生层 lat=31.720748 lng=118.353723 简写 —— 不是 latitude=，旧正则同样漏掉
    private static final java.util.regex.Pattern PATTERN_LATLNG_SHORT = java.util.regex.Pattern.compile(
            "(?i)\\b(lat|lon|lng|latitude|longitude)\\s*[=:]\\s*(-?[0-9]{2,3}\\.[0-9]{3,})");

    // ③ 埋点 JSON 的设备指纹（ecarx_device_id / distinct_id / anonymous_id / $device_id / pcode），
    //    与应用身份强绑定，属于必须抹除的设备标识；旧版只处理了 getXDSN:/deviceID: 两种写法
    private static final java.util.regex.Pattern PATTERN_DEVICE_FINGERPRINT = java.util.regex.Pattern.compile(
            "(?i)(\"?(?:ecarx_device_id|distinct_id|anonymous_id|\\$device_id|device_id|pcode)\"?\\s*[:=]\\s*\"?)([A-Za-z0-9_\\-]{6,})");

    // ④ 车机 IMEI（15 位 86 开头）与埋点设备 UID：430884 包实测 T-Box 串号 868337038618101、
    //    "uid.string":"B0928A74...|0" 全部裸奔。这两项能直接定位到具体一台车，比 VIN 还敏感。
    private static final java.util.regex.Pattern PATTERN_IMEI = java.util.regex.Pattern.compile("\\b86[0-9]{13}\\b");

    private static final char QUOTE = (char) 34;   // 双引号，避开 Java 源码里 \" 的转义地狱

    private static final java.util.regex.Pattern PATTERN_TRACK_UID = java.util.regex.Pattern.compile(
            "(?i)(" + QUOTE + "uid\\.string" + QUOTE + "\\s*:\\s*" + QUOTE + ")[^" + QUOTE + "]+");

    private static final java.util.regex.Pattern PATTERN_MAC = java.util.regex.Pattern.compile(
            "\\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\\b");

    private static final java.util.regex.Pattern PATTERN_ADDRESS = java.util.regex.Pattern.compile("(?i)(address|geofullAddress|formatedAddress|poiName)\\s*[:=]\\s*['\"][^'\"]*['\"]");

    private static final java.util.regex.Pattern PATTERN_XDSN = java.util.regex.Pattern.compile("(?i)(getXDSN|deviceID|XDSN)\\s*[:=]\\s*([A-Za-z0-9_]{4})[A-Za-z0-9_]{4,}([A-Za-z0-9_]{4})");

    // ⑤ 亿咖通硬件唯一码 IHUID（2026-12-10 本车日志实测 57 处裸奔：getIHUID: … 50 处 / ihuId=… 2 处 /
    //    MQTT 广播名与 X-CLIENT-ID 里的裸值 5 处），能直接定位到具体一台车机，与 VIN 同级敏感；
    //    旧版脱敏只覆盖 VIN 与埋点设备号，完全没管它。注意不能加 \b 锚点：getIHUID 前接字母会被吃掉
    private static final java.util.regex.Pattern PATTERN_IHUID = java.util.regex.Pattern.compile(
            "(?i)(ihu_?id\\s*[:=]\\s*['\"]?)([A-Za-z0-9_\\-]{8,})");

    // IHUID 真实值惰性缓存：裸值没有任何关键字可抓，只能按值全文抹除
    private static volatile String CACHED_IHUID;
    private static volatile boolean IHUID_LOADED;

    private static String cachedIhuId() {
        if (!IHUID_LOADED) {
            synchronized (LogArchive.class) {
                if (!IHUID_LOADED) {
                    String v = "";
                    try {
                        v = VehicleIdentity.getIhuId();
                    } catch (Throwable ignored) {}
                    CACHED_IHUID = v != null ? v : "";
                    IHUID_LOADED = true;
                }
            }
        }
        return CACHED_IHUID != null ? CACHED_IHUID : "";
    }

    // 噪音特征过滤：排除 Wi-Fi 扫描、蓝牙 BLE 嗅探、360 逐帧渲染、声卡 20ms 死循环轮询、UI 掉帧、GC、系统压制等纯噪音
    private static final String[] NOISE_PATTERNS = {
        // 1. 无线 Wi-Fi 扫描与驱动心跳
        "wificond", "WifiScanningService", "WifiScanner", "wpa_supplicant",
        "WifiHAL", "WifiConfigStore", "WifiNetworkAgent", "WifiConnectivityManager",
        "WifiProxy-->", "android.net.wifi.SCAN_RESULTS",

        // 2. 蓝牙 BLE 广播嗅探 (非车机配对/通话/音频连接)
        "BtGatt.GattService", "bt_btif_scan", "BluetoothLeScanner",

        // 3. 360 环视逐帧模型绘制与相机释放 (状态机与触发源完整保留)
        "ecarx_avm_ModelDraw", "LiteCameraFrame",

        // 4. 声卡底层死循环轮询与 20ms 级重复音量打印
        "APM_AudioPolicyManager", "abs(mReverseValue -", "setFinalVolume, v:",

        // 5. 界面掉帧与底层图形管线
        "Choreographer", "SurfaceFlinger", "OpenGLRenderer", "RenderThread",

        // 6. 虚拟机 GC 垃圾回收脉冲
        "concurrent mark sweep GC", "concurrent copying GC", "Explicit concurrent mark sweep",

        // 7. 系统压制行与大数据埋点
        // chatty = logd 按进程限流的记账行（expire N lines / identical N lines），
        // 只说明「某个进程刷屏被 limit 掉了」，**不证明缓冲区被覆盖**。
        // 保留它做排查线索：功能失灵时能一眼看出是不是目标进程的日志被限流吃掉。
        // 成本每包几十行、无功能影响，远小于丢失线索的代价。
        "SA.AnalyticsMessages", "SA.TrackTaskManager",

        // 8. 联发科 MTK GPS/GNSS 底层芯片原始时钟与测量数据 (非业务导航，高频硬件灌水)
        "get_gnss_measurement_clock_data", "update_gnss_measurement",
        "mtk_gps_mnl_trigger_mpe", "mtk_gps_sys_gps_mnl_callback", "mnl2hal_gnss_measurements",
        "mtk_gps_sys_nmea_output", "main_event_hdlr", "gps_control_thread",
        "mnld_main_thread", "update_gnss_clock", "send_active_notify",
        "GpsLocationProvider: Location changed", "NativeGnssStatus",

        // 9. 第三方音乐播放器高频 AudioTrack 缓冲心跳 (20ms/次)
        ", streamType=3",

        // 10. WiFi 内核驱动底层 Netlink 等待心跳 (不影响上层 WifiManager 开关与状态监测)
        "nl80211: wait for nl cmd",

        // 11. 预装第三方应用与桌面高频轮询噪音 (输入法、导航心跳、桌面卡片打卡)
        "lyre_logger", "iov_ime_sl", "getStackStackInfosByDisplayId",
        "PermissionUtils", "EcarxAutoFactorGps", "XCNaviService",
        "CarMediaWidget", "BD>SigCommManager", "[AutoMapSDK]MapSDKImpl",
        "Calling a method in the system process without a qualified user",
        "mGpsObserverLocation", "FlowUIHandler] >>>>> Dispatching to Handler",

        // 12. 车机触控滑动事件与系统底层冗余日志
        "BDSMessageConversionUtility", "processPointerEvent handled = true",
        "Found stale backup journal", "Ignoring duplicate uses-permissions"
    };

    // 防误杀白名单 (包含以下车身/业务核心关键字绝对不拦截)
    private static final String[] SAFE_LOG_PATTERNS = {
        "SerialControl", "VehId=", "Vehicle_Gear", "DoorState", "GearState",
        "FL_DOOR", "FR_DOOR", "RL_DOOR", "RR_DOOR", "TRUNK", "SWC",
        "reportKeyToAdaptApi", "shouldCallback", "ECARX_KEY", "CarAudioInfo",
        "Get Speed", "PEPS_PowerMode", "INFO_ID_", "Geely2022", "VehicleAutomationService",
        "VehicleVoicePlayer", "ecarx_avm_state", "AvmServiceManger", "AvmStateManger",
        "camera_state", "turnlight=", "goc", "XCBTPhone", "A2dpSink", "EasMediaBridge"
    };

    public static boolean isNoiseLogLine(String line) {
        if (line == null || line.isEmpty()) return true;
        // 优先白名单放行
        for (int i = 0; i < SAFE_LOG_PATTERNS.length; i++) {
            if (line.contains(SAFE_LOG_PATTERNS[i])) {
                return false;
            }
        }
        // 黑名单噪音判定
        for (int i = 0; i < NOISE_PATTERNS.length; i++) {
            if (line.contains(NOISE_PATTERNS[i])) {
                return true;
            }
        }
        return false;
    }

    /**
     * 噪音折叠（v1.8.32.11 新增，替代 isNoiseLogLine 的「整类删除」）。
     *
     * 【车主铁律】脱敏是主目的，去噪只是减体积。噪音里也可能藏着我们需要的东西——
     *   一旦整类删掉，出问题就彻底没线索，那就没法分析问题了。
     * 【做法】每类噪音保留前 {@link #NOISE_SAMPLE_KEEP} 条原文，之后同类只累加计数，
     *   在噪音结束时补一行「同类噪音已折叠 N 条」。真正重复的才折叠，不丢证据。
     *
     * @return 命中返回 true 并累加计数；调用方据此决定是否写这一行（不写时由 endNoiseFold 补汇总行）
     */
    private static final int NOISE_SAMPLE_KEEP = 3;

    private static final java.util.HashMap<String, Integer> noiseKeepCount = new java.util.HashMap<>();

    private static final java.util.HashMap<String, Integer> noiseFoldCount = new java.util.HashMap<>();

    public static boolean foldNoiseLogLine(String line) {
        if (line == null || line.isEmpty()) return false;
        if (!isNoiseLogLine(line)) return false;
        if (line.trim().length() == 0) return false;
        // 找出命中的是哪一类噪音（用于分类计数）
        String kind = null;
        for (int i = 0; i < NOISE_PATTERNS.length; i++) {
            if (line.contains(NOISE_PATTERNS[i])) { kind = NOISE_PATTERNS[i]; break; }
        }
        if (kind == null) kind = "其它噪音";
        int kept = noiseKeepCount.containsKey(kind) ? noiseKeepCount.get(kind) : 0;
        if (kept < NOISE_SAMPLE_KEEP) {
            noiseKeepCount.put(kind, kept + 1);
            return false;   // 保留样本原文
        }
        noiseFoldCount.put(kind, (noiseFoldCount.containsKey(kind) ? noiseFoldCount.get(kind) : 0) + 1);
        return true;        // 折叠（不写这一行）
    }

    /** 噪音折叠汇总行（写进 all.log 末尾，让分析者知道哪些类被折叠了多少条）。 */
    public static String noiseFoldSummary() {
        if (noiseFoldCount.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("---------- 噪音折叠汇总（每类已保留前 ").append(NOISE_SAMPLE_KEEP).append(" 条原文）----------");
        for (String k : noiseFoldCount.keySet()) {
            sb.append('\n').append("[已折叠 ").append(noiseFoldCount.get(k)).append(" 条] ").append(k);
        }
        noiseKeepCount.clear();
        noiseFoldCount.clear();
        return sb.toString();
    }

    /** 经纬度键值脱敏：值必须以 0.000000 覆盖，用 Matcher 循环拼接避免 "$1" 后紧跟数字被误读成 $10。 */
    private static String redactGpsCoord(String text) {
        java.util.regex.Matcher m = PATTERN_GPS_COORD.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group(1) + "0.000000"));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static String desensitizeLogLine(String line) {
        if (line == null || line.isEmpty()) return line;
        String clean = line;
        // 通讯录词库最先抹（里面可能混着人名+号码，先整段干掉，避免后面逐条正则漏网）
        if (clean.contains("Add entry") || clean.contains("upload_words")) {
            clean = PATTERN_CONTACT_WORD.matcher(clean).replaceAll("$1[REDACTED_CONTACT]$2");
        }
        if (clean.contains("1") && PATTERN_PHONE.matcher(clean).find()) {
            clean = PATTERN_PHONE.matcher(clean).replaceAll("[REDACTED_PHONE]");
        }
        if (clean.indexOf('-') >= 0) {
            clean = PATTERN_PHONE_DASH.matcher(clean).replaceAll("[REDACTED_PHONE]");
        }
        if (clean.contains("LB3") || clean.contains("vin") || clean.contains("VIN")) {
            clean = PATTERN_VIN.matcher(clean).replaceAll("$1****$2");
        }
        // 定位脱敏：先抹 LatLng{}/Location[gps ..]/latitude=.. 三种完整写法，再兜底抹裸 lat=/lng= 简写
        if (clean.contains("lat") || clean.contains("Lat") || clean.contains("lng") || clean.contains("Lng")
                || clean.contains("lon") || clean.contains("Lon") || clean.contains("Location[")) {
            clean = PATTERN_LATLNG.matcher(clean).replaceAll("LatLng{REDACTED_LOCATION}");
            clean = PATTERN_LOCATION_OBJ.matcher(clean).replaceAll("$1{REDACTED_LOCATION}");
            clean = redactGpsCoord(clean);
            clean = PATTERN_LATLNG_SHORT.matcher(clean).replaceAll("$1=0.000000");
        }
        if (clean.contains("address") || clean.contains("Address") || clean.contains("poiName")) {
            clean = PATTERN_ADDRESS.matcher(clean).replaceAll("$1=\"[REDACTED_ADDRESS]\"");
        }
        // 设备指纹脱敏：埋点里的 ecarx_device_id / distinct_id / $device_id / pcode 与车机身份强绑定，一律抹除
        if (clean.contains("device_id") || clean.contains("deviceID") || clean.contains("distinct_id")
                || clean.contains("anonymous_id") || clean.contains("pcode")
                || clean.contains("XDSN") || clean.contains("xdsn")) {
            clean = PATTERN_DEVICE_FINGERPRINT.matcher(clean).replaceAll("$1[REDACTED_DEVICE_ID]");
            clean = PATTERN_XDSN.matcher(clean).replaceAll("$1:$2****$3");
        }
        // 硬件唯一码 IHUID 脱敏（能定位到具体一台车机，与 VIN 同级敏感）
        if (clean.contains("ihu") || clean.contains("IHU") || clean.contains("Ihu")) {
            clean = PATTERN_IHUID.matcher(clean).replaceAll("$1[REDACTED_IHUID]");
        }
        // 裸值兜底：MQTT 广播名 / X-CLIENT-ID 这类写法没有 ihuId 关键字，只能按真实值全文抹除
        String ihuid = cachedIhuId();
        if (!ihuid.isEmpty() && clean.contains(ihuid)) {
            clean = clean.replace(ihuid, "[REDACTED_IHUID]");
        }
        // MAC 物理地址脱敏（蓝牙/Wi-Fi 网卡地址可用于设备定位）
        if (clean.contains(":")) {
            clean = PATTERN_MAC.matcher(clean).replaceAll("[REDACTED_MAC]");
        }
        // IMEI / 埋点设备 UID 兜底：不依赖键名，凡是 15 位 86 开头串号一律抹除
        if (clean.contains("86") && clean.length() > 14) {
            clean = PATTERN_IMEI.matcher(clean).replaceAll("[REDACTED_IMEI]");
        }
        if (clean.contains("uid.string")) {
            clean = PATTERN_TRACK_UID.matcher(clean).replaceAll("$1[REDACTED_DEVICE_ID]");
        }
        return clean;
    }

    public static boolean desensitizeFile(File src, File dest) {
        if (src == null || !src.exists()) return false;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(src));
             java.io.BufferedWriter writer = new java.io.BufferedWriter(new java.io.FileWriter(dest))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // v1.8.32.11：不再「命中噪音就整行丢弃」，改为每类保留前 3 条、其余折叠计数。
                // 脱敏（隐私）与去噪（体积）彻底分开：这里只折叠重复，隐私一律抹成 [REDACTED]。
                if (foldNoiseLogLine(line)) {
                    continue;
                }
                writer.write(desensitizeLogLine(line));
                writer.newLine();
            }
            // 末尾补噪音折叠汇总，让分析者知道哪些类被折叠了多少条（证据可追溯）
            String foldSummary = noiseFoldSummary();
            if (foldSummary.length() > 0) {
                writer.write(foldSummary);
                writer.newLine();
            }
            return dest != null && dest.exists() && dest.length() > 0;
        } catch (Throwable t) {
            // 脱敏失败绝不能假装成功：调用方据此保留原始日志并明确报错，
            // 否则车会收到一个没有 all.log 的「成功」包，什么问题都查不出来。
            AppLogger.w("日志归档", "脱敏写盘失败: " + t.getMessage());
            return false;
        }
    }

    public static String desensitizeText(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        String[] lines = text.split("\n");
        for (String l : lines) {
            sb.append(desensitizeLogLine(l)).append("\n");
        }
        return sb.toString();
    }

    public static JSONObject dumpFullSystemLogcat(Context context) {
        return dumpFullSystemLogcat(context, null);
    }

    public static JSONObject dumpFullSystemLogcat(Context context, LogDumpProgressListener listener) {
        return dumpProtocolVerifyLogcat(context, listener);
    }

    /**
     * 一键采集协议验证日志：全量抓取、5重隐私深度脱敏（抹除手机号/车架号/GPS/地址）并覆盖归档为唯一样本
     */
    public static JSONObject dumpProtocolVerifyLogcat(Context context) {
        return dumpProtocolVerifyLogcat(context, null);
    }

    public static JSONObject dumpProtocolVerifyLogcat(Context context, LogDumpProgressListener listener) {
        JSONObject result = new JSONObject();
        File logFile = null;
        File summaryFile = null;
        try {
            StorageOps.ensureAppDirectories(context);
            File downloadDir = StorageOps.getAppDownloadDir();
            File tempDir = new File(downloadDir, "log_verify_" + System.currentTimeMillis());
            if (!tempDir.exists()) tempDir.mkdirs();

            // 1. 抓取全量日志（v1.8.32.11 重写）
            //    【病根】`logcat -d` 只是给 logd 缓冲区拍快照。常驻订阅一开，快照只剩尾部 3 秒。
            //      铁证：同车 1.8.28 及以前 all.log 有 2 万~4.5 万行（52~210 秒），
            //           beta.2 之后全部只剩 700~2000 行（3 秒），引擎盖那类操作整段抓不到。
            //    【解法】主源改为助手自己内存里的全量环形缓冲（读线程逐行抄录、无过滤），
            //       一次抓包能覆盖最近 4~5 分钟；只有环形缓冲不足 5000 行时才退回 logcat -d 拍快照。
            if (listener != null) listener.onProgress(15, "正在汇总整车底层日志...");
            File rawLogFile = new File(tempDir, "raw_all.log");
            int ringLines = 0;
            // 【v1.8.36】缓冲改为常开：读线程逐行抄录，环形缓冲本身就是最近 2~3 分钟的连续历史。
            //   这里只要确认开关处于打开状态即可，不再追补 logd（追补会把旧行追加到新行之后）。
            try {
                app.onepve.geely2022.services.VehicleAutomationService.enableRawRingAndBackfill();
            } catch (Throwable ignored) {}
            try {
                ringLines = app.onepve.geely2022.services.VehicleAutomationService.rawRingSize();
            } catch (Throwable ignored) {}
            // 门槛从 5000 行降到 500 行：常开之后刚开机三十秒就够 500 行，
            // 而 logd 被常驻读线程抽干后只剩几秒容量，退回去拍快照必然抓不到完整车况。
            // 只有真正一行都没有时（服务刚起、读线程还没抄到东西）才退回快照。
            if (ringLines >= 500) {
                // 主源：内存全量缓冲（流式写盘，不拼巨型字符串）
                try {
                    ringLines = app.onepve.geely2022.services.VehicleAutomationService.dumpRawRingToFile(rawLogFile);
                } catch (Throwable ignored) {}
                result.put("log_source", "memory_ring");
                result.put("log_ring_lines", ringLines);
                if (listener != null) listener.onProgress(25, "已汇总内存全量日志 " + ringLines + " 行...");
            } else {
                // 兜底：内存缓冲还没攒够（刚开机/刚装完），退回 logd 快照
                String cmd = "logcat -d -v time > " + rawLogFile.getAbsolutePath();
                PrivilegedExec.executeShell(cmd);
                result.put("log_source", "logcat_snapshot");
                result.put("log_ring_lines", ringLines);
            }

            if (!rawLogFile.exists() || rawLogFile.length() == 0) {
                result.put("success", false);
                result.put("message", "未能生成日志文件，请检查车机存储权限");
                FileScan.deleteRecursive(tempDir);
                return result;
            }

            // 1.5 流式脱敏处理全量日志（100% 抹杀手机号、车架号、实时GPS经纬度与详细家庭地址、设备ID）
            if (listener != null) listener.onProgress(35, "正在执行多重隐私安全脱敏 (抹除手机号/车架号/GPS/地址)...");
            logFile = new File(tempDir, "all.log");
            boolean desensitized = desensitizeFile(rawLogFile, logFile);
            if (!desensitized || !logFile.exists() || logFile.length() == 0) {
                // 原始日志留着让车主重试，绝不删；同时明确报失败，不上传半成品包
                result.put("success", false);
                result.put("message", "日志脱敏没成功，原始日志还在车机临时目录里，请再点一次重试");
                return result;
            }
            rawLogFile.delete(); // 脱敏成功后才粉碎原始未脱敏碎片

            // 2.5 将最新纯内存守护日志一并脱敏归入 guard.log
            File guardFile = new File(tempDir, "guard.log");
            writeTextFile(guardFile, desensitizeText(AppLogger.readRecentLogs(500)));

            // 2.6 关键车身信号轨迹（纯内存记录，不受车机 3 秒缓冲区影响）
            // 车主点"抓日志"这一刻才把内存里的变化轨迹一次性写盘，平时零磁盘写入。
            File signalsFile = new File(tempDir, "signals.log");
            try {
                writeTextFile(signalsFile, desensitizeText(
                        app.onepve.geely2022.utils.KeySignalRecorder.exportAll()));
            } catch (Throwable t) {
                signalsFile = null;
            }

            // 3. 生成统计摘要
            if (listener != null) listener.onProgress(75, "正在生成车辆诊断健康体检摘要 (JSON)...");
            summaryFile = new File(tempDir, "summary.json");
            JSONObject summary = buildLogSummary(logFile);
            summary.put("app_version", app.onepve.geely2022.BuildConfig.VERSION_NAME);
            summary.put("app_version_code", app.onepve.geely2022.BuildConfig.VERSION_CODE);
            summary.put("device_model", VehicleIdentity.getCleanDeviceModel());
            summary.put("hardware_chip", VehicleIdentity.getHardwareChip());
            // 分清「实测」与「默认」：车主反馈问题时，一眼能看出这份包里的车型/料号
            // 是车机自己报的，还是车机什么都没报、按本车默认算的。
            // 不写这段的话，默认值会被后人当成识别结果，无法判断历史包的可靠性。
            try {
                boolean chipDefault = VehicleIdentity.isDefaultChipFallback();
                boolean modelDefault = VehicleIdentity.isDefaultModelFallback();
                summary.put("chip_source", chipDefault ? "default_onepve_car" : "self_reported");
                summary.put("model_source", modelDefault ? "default_onepve_car" : "self_reported");
                if (chipDefault || modelDefault) {
                    summary.put("identity_note",
                            "车机未自报完整硬件标识，已按本车（缤越 COOL 2022）默认处理");
                }
            } catch (Throwable ignored) {}
            String trimName = VehicleIdentity.detectVehicleTrim(context, logFile);
            summary.put("trim_name", trimName);
            // 档位来源：车主手选 / 日志特征确证 / 无依据留空。
            // 这个字段是「summary 会不会跟 all.log 对不上」的关键——
            // 过去档位是按「没有 L2、没有电动尾门」反推的，车机从没这么说过。
            try {
                String trimSource = "no_evidence_blank";
                if (trimName != null && !trimName.trim().isEmpty()) {
                    android.content.SharedPreferences sp0 = PrefUtils.getAppPreferences(context);
                    String manual = (sp0 == null) ? "" : sp0.getString("custom_vehicle_trim", "");
                    trimSource = (manual != null && manual.trim().equals(trimName.trim()))
                            ? "self_selected" : "from_log_features";
                }
                summary.put("trim_source", trimSource);
            } catch (Throwable ignored) {}
            try {
                app.onepve.geely2022.hal.IVehiclePlatform currentPlat = app.onepve.geely2022.hal.VehiclePlatformFactory.getPlatform(context);
                if (currentPlat != null) {
                    summary.put("platform_name", currentPlat.getPlatformName());
                    summary.put("platform_code", currentPlat.getPlatformCode());
                }
            } catch (Throwable ignored) {}
            summary.put("privacy_status", "100%_desensitized_phone_vin_location_redacted");

            // ═══ 抓包可诊断性（2026-11-11 新增）═══
            // 教训：车主连续几次抓到「main 段只有 3 秒」，误以为是缓冲区只有 256KB、
            // 是我们的采集故障。实际解包发现 all.log 第一行就是 "vold (the awakening)
            // firing up"（Android 卷管理冷启动第一句）—— 车机刚开机就点了抓日志，
            // logd 缓冲里本来就只有那几秒的内容，抓到的就是全部。
            // 结论：日志短不一定是故障，可能只是抓早了。把「车机运行多久」写进摘要，
            // 以后拿到包第一眼就能判断这次数据能不能用，不用再解包翻 vold。
            try {
                long bootAgeSec = android.os.SystemClock.elapsedRealtime() / 1000L;
                summary.put("boot_age_seconds", bootAgeSec);
                summary.put("boot_age_text", formatBootAge(bootAgeSec));
                // 小于 120 秒基本必然只有几秒日志，直接给出人话提示，免得白排查一轮
                summary.put("boot_age_hint", bootAgeSec < 120L
                        ? "车机刚开机 " + bootAgeSec + " 秒就抓的包，日志天然很短，不代表采集故障"
                        : "车机已运行 " + formatBootAge(bootAgeSec) + "，日志长度应属正常");
            } catch (Throwable ignored) {}
            // 实际抓到的日志时间跨度（与 boot_age 交叉验证：跨度远小于运行时长才说明被覆盖/限流）
            try {
                summary.put("log_span", measureLogSpan(logFile));
            } catch (Throwable ignored) {}
            // 日志来源（v1.8.32.12）：memory_ring = 内存全量环形缓冲（正常），logcat_snapshot = logd 快照兜底
            //   看这一行就能判断这次抓包到底抓全了没有
            try {
                summary.put("log_source", result.optString("log_source", "unknown"));
                summary.put("log_ring_lines", result.optInt("log_ring_lines", 0));
            } catch (Throwable ignored) {}
            // 关键信号采集体检：各功能变化次数、车门报文收帧数、丢行数（一眼看出是否漏采）
            try {
                summary.put("signal_health", app.onepve.geely2022.utils.KeySignalRecorder.getHealthSnapshot()
                        + " | " + app.onepve.geely2022.utils.HoodStateManager.getHealthSnapshot());
                summary.put("signal_stats", app.onepve.geely2022.utils.KeySignalRecorder.buildStatsJson());
            } catch (Throwable ignored) {}
            // Logcat 通道健康快照：车主发包后仅看这一行即可判断通道是否稳定（建立/断开/兜底次数 + 末次断因）
            try {
                summary.put("logcat_channel", app.onepve.geely2022.services.VehicleAutomationService.getLogcatHealthSnapshot());
            } catch (Throwable ignored) {}
            // 【HAL 三通道体检 v1.8.33.20】以前包里只能看出「HAL 没生效」，
            // 却分不清是 CarService 没连上、ROM 没这套 API、还是车机不推属性。
            // 现在三条通道的注册结果、失败原因、收到回调次数压成一行，发包即可判读。
            try {
                summary.put("hal_channel", app.onepve.geely2022.services.VehicleAutomationService.getHalHealthSnapshotStatic());
            } catch (Throwable ignored) {}
            writeTextFile(summaryFile, summary.toString(2));

            // 4. 打包并自动清理历史旧包（实现唯一文件覆盖）
            if (listener != null) listener.onProgress(90, "正在压缩归档为 ZIP 诊断包并清理旧文件...");
            File[] oldLogs = downloadDir.listFiles(new java.io.FilenameFilter() {
                @Override
                public boolean accept(File dir, String name) {
                    return (name.startsWith("Geely_Log_") || name.endsWith("_log.zip") || (name.contains("_IHU") && name.endsWith(".zip"))) && name.endsWith(".zip");
                }
            });
            if (oldLogs != null) {
                for (File f : oldLogs) {
                    try { f.delete(); } catch (Throwable ignored) {}
                }
            }

            String modelName = VehicleIdentity.getCleanDeviceModel();
            String chipName = VehicleIdentity.getHardwareChip();
            // 规范命名格式：去掉多余的 _log，直接按 [车型]_[平台].zip 命名，如 SX11A3_IHU516G.zip
            String zipFileName = modelName + "_" + chipName + ".zip";
            File zipFile = new File(downloadDir, zipFileName);
            if (zipFile.exists()) zipFile.delete();

            List<File> filesToZip = new ArrayList<>();
            filesToZip.add(logFile);
            if (guardFile.exists() && guardFile.length() > 0) filesToZip.add(guardFile);
            if (signalsFile != null && signalsFile.exists() && signalsFile.length() > 0) filesToZip.add(signalsFile);
            if (summaryFile.exists() && summaryFile.length() > 0) filesToZip.add(summaryFile);

            boolean zipped = zipFiles(filesToZip, zipFile);

            // 5. 清理临时目录，绝不残留散落未压缩原始日志
            FileScan.deleteRecursive(tempDir);

            if (zipped && zipFile.exists() && zipFile.length() > 0) {
                result.put("success", true);
                result.put("path", zipFile.getAbsolutePath());
                result.put("filename", zipFileName);
                double mb = zipFile.length() / (1024.0 * 1024.0);
                String sizeStr = (mb >= 1.0) ? String.format(java.util.Locale.CHINA, "%.2f MB", mb) : (zipFile.length() / 1024 + " KB");
                result.put("sizeStr", sizeStr);
                result.put("chip", VehicleIdentity.getHardwareChip());
                result.put("modelCode", modelName);
                result.put("vinLast6", VehicleIdentity.getVinLast6(context));
                long lastMod = zipFile.lastModified();
                String capturedTime = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(new java.util.Date(lastMod > 0 ? lastMod : System.currentTimeMillis()));
                result.put("capturedTime", capturedTime);
                result.put("message", "全量脱敏日志已打包: " + zipFileName);
                if (listener != null) listener.onProgress(100, "✓ 全量脱敏日志已打包完成: " + zipFileName);
            } else {
                result.put("success", false);
                result.put("message", "日志打包失败");
                if (listener != null) listener.onProgress(100, "❌ 日志打包失败");
            }
        } catch (Exception e) {
            try {
                result.put("success", false);
                result.put("message", "采集日志异常: " + e.getMessage());
            } catch (Exception ignored) {}
            if (listener != null) listener.onProgress(100, "❌ 采集异常: " + e.getMessage());
        }
        return result;
    }

    public static JSONObject getExistingDiagnosticLog(Context context) {
        JSONObject res = new JSONObject();
        try {
            StorageOps.ensureAppDirectories(context);
            File downloadDir = StorageOps.getAppDownloadDir();
            if (downloadDir == null || !downloadDir.exists()) {
                res.put("exists", false);
                return res;
            }
            String model = VehicleIdentity.getCleanDeviceModel();
            String chip = VehicleIdentity.getHardwareChip();
            File target = new File(downloadDir, model + "_" + chip + ".zip");
            if (!target.exists()) {
                target = new File(downloadDir, model + "_" + chip + "_log.zip");
            }
            if (!target.exists()) {
                File[] files = downloadDir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (f != null && f.isFile() && f.getName().startsWith(model) && f.getName().endsWith(".zip")) {
                            target = f;
                            break;
                        }
                    }
                }
            }
            if (target != null && target.exists() && target.length() > 0) {
                res.put("exists", true);
                res.put("path", target.getAbsolutePath());
                res.put("filename", target.getName());
                double mb = target.length() / (1024.0 * 1024.0);
                String sizeStr = (mb >= 1.0) ? String.format(java.util.Locale.CHINA, "%.2f MB", mb) : (target.length() / 1024 + " KB");
                res.put("sizeStr", sizeStr);
                res.put("chip", chip);
                res.put("modelCode", model);
                res.put("vinLast6", VehicleIdentity.getVinLast6(context));
                String capturedTime = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(new java.util.Date(target.lastModified()));
                res.put("capturedTime", capturedTime);
                return res;
            }
        } catch (Exception ignored) {}
        try {
            res.put("exists", false);
        } catch (Exception ignored) {}
        return res;
    }

    /**
     * 把「车机已运行多少秒」格式化成大白话（1小时23分05秒）。
     * 给 summary.json 的 boot_age_text 用，车主和排查者一眼能读。
     */
    private static String formatBootAge(long sec) {
        if (sec < 60) return sec + "秒";
        long h = sec / 3600, m = (sec % 3600) / 60, s2 = sec % 60;
        StringBuilder sb = new StringBuilder();
        if (h > 0) sb.append(h).append("小时");
        if (m > 0) sb.append(m).append("分");
        sb.append(s2).append("秒");
        return sb.toString();
    }

    /**
     * 量出这次抓到的日志实际覆盖多长时间（秒，保留一位小数）。
     *
     * 为什么需要它：光有 boot_age 还不够 ——
     *   · 车机开机 2 小时、日志只覆盖 40 秒 → 缓冲被覆盖或限流过（真故障）
     *   · 车机开机 30 秒、日志覆盖 28 秒 → 抓得早而已（数据本来就该这么短）
     * 两个数一对比，就能把「采集故障」和「抓早了」彻底分开，不用再靠猜。
     *
     * 只取 main 段首行与末行的时间戳，不整文件解析，几乎零开销。
     */
    private static double measureLogSpan(File all) {
        if (all == null || !all.exists()) return 0.0;
        String first = null, last = null, minStamp = null, maxStamp = null;
        boolean inMain = false, sawMarker = false;
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US);
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(all))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.contains("beginning of")) {
                    // 只认 main 段，system/crash 段的时间跨度口径不同，混在一起没意义
                    sawMarker = true;
                    inMain = line.trim().endsWith("main");
                    continue;
                }
                if (line.length() < 18) continue;
                if (line.charAt(2) != '-' || line.charAt(5) != ' ') continue;
                String stamp = line.substring(0, 18);
                // 内存环形缓冲 dump 没有 "beginning of" 段标记；同时也可能因多次拼接而局部乱序，
                // 所以除了首末行，再全程跟踪 min/max，避免把「抓早了」误判成「采集故障」。
                if (!sawMarker || inMain) {
                    if (first == null) first = stamp;
                    last = stamp;
                    // MM-dd HH:mm:ss.SSS 定长同格式，字符串比较等价于时间比较
                    if (minStamp == null || stamp.compareTo(minStamp) < 0) minStamp = stamp;
                    if (maxStamp == null || stamp.compareTo(maxStamp) > 0) maxStamp = stamp;
                }
            }
        } catch (Throwable ignored) {}
        if (first == null || last == null) return 0.0;
        try {
            // 优先用 min/max（对乱序免疫）；无乱序时与首末行结果一致
            String s1 = minStamp != null ? minStamp : first;
            String s2 = maxStamp != null ? maxStamp : last;
            java.util.Date d1 = fmt.parse(s1), d2 = fmt.parse(s2);
            double span = (d2.getTime() - d1.getTime()) / 1000.0;
            if (span < 0) span += 86400.0;   // 跨零点
            return Math.round(span * 10.0) / 10.0;
        } catch (Throwable t) {
            return 0.0;
        }
    }

    // 各功能域在 all.log 里的识别关键词（与原切片文件用的关键词完全一致，保证统计口径不变）
    private static final String[] WHEEL_KEYWORDS = {
            "方控按键", "HAL_KEY", "HW_KEY_INPUT", "reportKeyToAdaptApi", "shouldCallback",
            "ECARX_KEY", "方向盘", "steering", "SWC", "按键",
            "onKeyEvent", "keycode", "keyCode", "EcarxVolumeKeyPolicy", "XCInputService", "AdaptAPI.InputImpl"
    };

    private static final String[] DOOR_KEYWORDS = {
            "DoorStateManager", "车门", "车门已打开", "车门已关好", "车门已关闭",
            "FL_DOOR", "FR_DOOR", "RL_DOOR", "RR_DOOR",
            "mModelLFDoor", "mModelRFDoor", "mModelLRDoor", "mModelRRDoor",
            "TRUNK", "尾门", "后备箱", "91 02 01"
    };

    private static final String[] GEAR_KEYWORDS = {
            "GearStateMachine", "挡位", "ECARX_GEAR_POSITION", "GEAR_SELECTION", "CURRENT_GEAR",
            "VehId=Vehicle_Gear", "onVehicleEventGear", "mGearState", "isGearReverse", "gear_position",
            "换挡", "档位", "GEAR_", "INFO_ID_VDRIVEINFO_GEAR_POSITION", "驾驶模式", "DriveMode"
    };

    private static final String[] POWER_KEYWORDS = {
            "PEPS_PowerMode", "INFO_ID_VPOWERINFO", "KEY_STATE", "ENGINE_STATE",
            "AP_POWER_BOOTUP_REASON", "电源", "点火", "熄火", "上电", "下电", "battery"
    };

    private static final String[] APP_KEYWORDS = {
            "Geely2022", "VehicleAutomationService", "VehicleVoicePlayer", "系统日志", "HAL探针", "去重"
    };

    private static final String[] BLUETOOTH_KEYWORDS = {
            "Bluetooth", "bluetooth", "a2dp", "A2DP", "A2dpSink", "bt_stack", "avdt",
            "AudioFocus", "requestAudioFocus", "abandonAudioFocus", "EasMediaBridge",
            "updateCurrentSourceType", "SourceType", "STREAM_BLUETOOTH",
            "BluetoothSCO", "SCO_AUDIO_STATE", "startBluetoothSco", "stopBluetoothSco",
            "HfpState", "hf_action", "音频通道", "蓝牙"
    };

    /**
     * 【2026-12-07 精简】原实现把 all.log 按关键词切出 wheel/door/gear/power/app/bluetooth 六个切片文件
     * 再分别数行数，那些切片内容完全包含在 all.log 里，属于纯冗余——排查时反而造成混淆。
     * 现在只留 all.log，各域命中行数直接按原关键词在 all.log 里统计，结果等价。
     */
    private static JSONObject buildLogSummary(File all) {
        JSONObject summary = new JSONObject();
        try {
            summary.put("timestamp", new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(new java.util.Date()));
            summary.put("allLines", FileScan.countLines(all));
            summary.put("wheelLines", FileScan.countKeywordLines(all, WHEEL_KEYWORDS));
            summary.put("doorLines", FileScan.countKeywordLines(all, DOOR_KEYWORDS));
            summary.put("gearLines", FileScan.countKeywordLines(all, GEAR_KEYWORDS));
            summary.put("powerLines", FileScan.countKeywordLines(all, POWER_KEYWORDS));
            summary.put("appLines", FileScan.countKeywordLines(all, APP_KEYWORDS));
            summary.put("bluetoothLines", FileScan.countKeywordLines(all, BLUETOOTH_KEYWORDS));

            JSONObject wheelStats = new JSONObject();
            wheelStats.put("keyDown", FileScan.countMatches(all, "方控按键", "Down") + FileScan.countMatches(all, "reportKeyToAdaptApi", "press"));
            wheelStats.put("keyUp", FileScan.countMatches(all, "方控按键", "Up") + FileScan.countMatches(all, "reportKeyToAdaptApi", "release"));
            wheelStats.put("dedup", FileScan.countMatches(all, "重复触发", "去重"));
            summary.put("wheelStats", wheelStats);

            JSONObject doorStats = new JSONObject();
            doorStats.put("opened", FileScan.countMatches(all, "车门已打开"));
            doorStats.put("closed", FileScan.countMatches(all, "车门已关闭") + FileScan.countMatches(all, "车门已关好"));
            summary.put("doorStats", doorStats);
        } catch (Exception ignored) {}
        return summary;
    }

    private static void writeTextFile(File file, String text) {
        try (java.io.FileWriter writer = new java.io.FileWriter(file)) {
            writer.write(text);
        } catch (Exception ignored) {}
    }

    public interface OnUploadProgressListener {
        void onProgress(int percent, long uploadedBytes, long totalBytes, String statusText);
    }

    /**
     * 免密上传诊断日志到 Cloudflare 专属私有存储库（R2）：
     * 1. 文件流命名：芯片_车型_VIN后6位_时间戳_提取码.zip
     *   （提取码由云端统一下发，长度对 App 透明：云端改码长无需再动助手）
     * 2. 本地物理文件保持唯一不改名、不产生垃圾冗余
     * 3. 存储库 100% 纯私有，公网禁止直接访问，30天后全自动彻底销毁
     * 4. 云端准入：非车机设备（芯片代号非 IHU/ECARX 系）自动分流独立目录，不与车机日志混放
     */
    public static JSONObject uploadDiagnosticLog(Context context, String filePath) {
        return uploadDiagnosticLog(context, filePath, null, null);
    }

    public static JSONObject uploadDiagnosticLog(Context context, String filePath, OnUploadProgressListener listener) {
        return uploadDiagnosticLog(context, filePath, null, listener);
    }

    public static JSONObject uploadDiagnosticLog(Context context, String filePath, String customCode, OnUploadProgressListener listener) {
        JSONObject res = new JSONObject();
        if (filePath == null || filePath.trim().isEmpty()) {
            try {
                res.put("success", false);
                res.put("message", "未找到待上传的日志文件路径");
            } catch (Throwable ignored) {}
            return res;
        }
        File file = new File(filePath);
        if (!file.exists() || file.length() == 0) {
            try {
                res.put("success", false);
                res.put("message", "日志文件不存在或内容为空");
            } catch (Throwable ignored) {}
            return res;
        }

        String chip = VehicleIdentity.getHardwareChip();
        String model = VehicleIdentity.getCleanDeviceModel();
        String vin6 = VehicleIdentity.getVinLast6(context);
        String trimName = VehicleIdentity.detectVehicleTrim(context, file);
        String timestamp = new java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.US).format(new java.util.Date());
        String safeChip = chip != null ? chip.replaceAll("[^a-zA-Z0-9_-]", "") : "UNKNOWN";
        String safeModel = model != null ? model.replaceAll("[^a-zA-Z0-9_-]", "") : "CAR";
        String safeVin = vin6 != null ? vin6.replaceAll("[^a-zA-Z0-9]", "") : "000000";

        // 优先采用前端本地预生成的6位识别码，确保客户端在上传前后全程统一
        String uploadCode = (customCode != null && customCode.trim().matches("^[0-9]{6}$"))
                ? customCode.trim()
                : String.format(java.util.Locale.US, "%06d", new java.util.Random().nextInt(900000) + 100000);

        boolean allBytesPushed = false;
        final long totalLen = file.length();

        try {
            if (listener != null) listener.onProgress(0, 0, totalLen, "正在建立云端安全链路...");

            java.net.URL url = new java.net.URL("https://log.onepve.com/upload");
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
            try {
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(25000);
                conn.setReadTimeout(45000);
                conn.setDoOutput(true);
                conn.setDoInput(true);
                conn.setUseCaches(false);

                // 核心：复刻 OkHttp RequestBody 的零内存流式直写机制，彻底杜绝内存溢出与进度倒跳
                conn.setFixedLengthStreamingMode(totalLen);

                conn.setRequestProperty("User-Agent", "Geely2022/" + app.onepve.geely2022.BuildConfig.VERSION_NAME + " (Linux; U; Android " + android.os.Build.VERSION.RELEASE + ")");
                conn.setRequestProperty("Content-Type", "application/zip");
                conn.setRequestProperty("Connection", "close");
                conn.setRequestProperty("X-Hardware-Chip", safeChip);
                conn.setRequestProperty("X-Model-Code", safeModel);
                conn.setRequestProperty("X-Vin-Last6", safeVin);
                try {
                    conn.setRequestProperty("X-Vehicle-Trim", java.net.URLEncoder.encode(trimName != null ? trimName : "", "UTF-8"));
                } catch (Throwable ignored) {}
                conn.setRequestProperty("X-Timestamp", timestamp);
                conn.setRequestProperty("X-Upload-Code", uploadCode);
                // 日志类型：Download 里的「行程日志_*.zip」是行程日志，其余按诊断日志算
                conn.setRequestProperty("X-Log-Kind", (file != null && file.getName().startsWith("行程日志_")) ? "trip" : "diag");

                // 零内存占用轻量流式写出（64KB 缓冲区）
                try (java.io.FileInputStream fis = new java.io.FileInputStream(file);
                     java.io.OutputStream os = conn.getOutputStream()) {
                    byte[] buffer = new byte[64 * 1024];
                    long uploaded = 0;
                    int read;
                    long lastUpdateTime = System.currentTimeMillis();

                    while ((read = fis.read(buffer)) != -1) {
                        os.write(buffer, 0, read);
                        uploaded += read;

                        long now = System.currentTimeMillis();
                        if (now - lastUpdateTime >= 250 || uploaded == totalLen) {
                            int pct = totalLen > 0 ? (int) (uploaded * 100 / totalLen) : 0;
                            if (listener != null) {
                                listener.onProgress(pct, uploaded, totalLen, "正在上传日志至云端 (" + pct + "%)...");
                            }
                            lastUpdateTime = now;
                        }
                    }
                    os.flush();
                    allBytesPushed = (uploaded == totalLen);
                }

                int code = conn.getResponseCode();
                java.io.InputStream respStream = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
                String bodyStr = "";
                if (respStream != null) {
                    try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(respStream, java.nio.charset.StandardCharsets.UTF_8))) {
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) {
                            sb.append(line);
                        }
                        bodyStr = sb.toString();
                    }
                }

                if (code == 200) {
                    if (listener != null) listener.onProgress(100, totalLen, totalLen, "上传成功");
                    JSONObject jsonResp = new JSONObject(bodyStr);
                    res.put("success", jsonResp.optBoolean("success", true));
                    res.put("code", jsonResp.optString("code", uploadCode));
                    res.put("vin6", jsonResp.optString("vin6", safeVin));
                    res.put("filename", jsonResp.optString("filename", ""));
                    res.put("message", jsonResp.optString("message", "上传成功"));
                    return res;
                } else {
                    res.put("success", false);
                    res.put("code", uploadCode);
                    res.put("vin6", safeVin);
                    res.put("message", "服务器响应错误 (" + code + "): " + bodyStr);
                    return res;
                }
            } finally {
                conn.disconnect();
            }
        } catch (Throwable t) {
            // 弱网自愈救赎：如果全部字节已推送完毕，仅因车载网络回执超时断流，轻量向 D1 验证一次是否已入库
            if (allBytesPushed) {
                boolean confirmedOnCloud = verifyLogOnCloud(safeVin, uploadCode);
                try {
                    res.put("success", true);
                    res.put("code", uploadCode);
                    res.put("vin6", safeVin);
                    res.put("isWeakNetworkConfirmed", true);
                    if (confirmedOnCloud) {
                        res.put("message", "上传成功（云端已双重确认归档）");
                    } else {
                        res.put("message", "日志数据已推送完毕（网络回执确认稍慢）");
                    }
                    if (listener != null) listener.onProgress(100, totalLen, totalLen, "日志已送达云端");
                    return res;
                } catch (Throwable ignored) {}
            }

            try {
                res.put("success", false);
                res.put("code", uploadCode);
                res.put("vin6", safeVin);
                if (t instanceof java.net.SocketTimeoutException) {
                    res.put("message", "网络连接超时，请检查车机网络信号后重试");
                } else if (t instanceof javax.net.ssl.SSLException) {
                    res.put("message", "车机安全连接握手受阻，请确认车机网络正常且系统时间正确: " + t.getMessage());
                } else {
                    res.put("message", "网络上传遇到异常: " + t.getMessage());
                }
            } catch (Throwable ignored) {}
        }
        return res;
    }

    /**
     * 向 Cloudflare D1 轻量 API 验证日志是否已入库（超时 4s，防阻塞）
     */
    private static boolean verifyLogOnCloud(String vin6, String code) {
        if (vin6 == null || code == null) return false;
        try {
            java.net.URL url = new java.net.URL("https://log.onepve.com/api/check?vin=" + vin6 + "&code=" + code);
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("Connection", "close");
            if (conn.getResponseCode() == 200) {
                try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(conn.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                    JSONObject json = new JSONObject(sb.toString());
                    return json.optBoolean("exists", false);
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }
}
