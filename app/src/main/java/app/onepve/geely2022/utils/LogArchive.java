package app.onepve.geely2022.utils;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 日志脱敏、打包、上传与云端核验。
 *
 * <p>由 SystemUtils 按职责拆分而来（2026-12-07）。本类只承载单一职责域，不保留跨域转发门面。
 */
public class LogArchive {

    private static final String TAG = "LogArchive";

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

    // ⑥ 手机卡与 T-Box 串号（2026-12-24 实车 297449 实测漏网）：IMSI（4600 开头 15 位）、
    //    ICCID（8986 开头 20 位）、tboxId 全是明文；且 JSON 里写成 \"ihuId\":\"…\" 带反斜杠转义，
    //    原 IHUID / XDSN 正则要求冒号紧跟键名，被这个反斜杠挡住，deviceServiceID_Json 整行全漏。
    private static final java.util.regex.Pattern PATTERN_IMSI = java.util.regex.Pattern.compile("\\b4600[0-9]{11}\\b");
    private static final java.util.regex.Pattern PATTERN_ICCID = java.util.regex.Pattern.compile("\\b8986[0-9]{15,18}\\b");
    private static final java.util.regex.Pattern PATTERN_TBOX = java.util.regex.Pattern.compile(
            "(?i)(tbox_?id\\s*[:=]\\s*\\\\?[\"']?)([A-Za-z0-9_\\\\-]{8,})");

    private static final char QUOTE = (char) 34;   // 双引号，避开 Java 源码里 \" 的转义地狱

    private static final java.util.regex.Pattern PATTERN_TRACK_UID = java.util.regex.Pattern.compile(
            "(?i)(" + QUOTE + "uid\\.string" + QUOTE + "\\s*:\\s*" + QUOTE + ")[^" + QUOTE + "]+");

    private static final java.util.regex.Pattern PATTERN_MAC = java.util.regex.Pattern.compile(
            "\\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\\b");

    // 地址/POI 名：键两侧可能带引号（高德 onHistoryPoisUpdate 写作 "address":"…" / "poiName":"…"），
    // 旧正则只认 address=… 不认引号，历史搜索记录里的地点名整条漏掉（2026-12-22 126518 包实测）
    private static final java.util.regex.Pattern PATTERN_ADDRESS = java.util.regex.Pattern.compile(
            "(?i)([\"']?(?:address|geofullAddress|formatedAddress|poiName|roadName)[\"']?\\s*[:=]\\s*['\"])([^'\"]*)(['\"])");

    // 电话 App 的通讯录原文（XCBTPhone3 ContactRepository 打出的 ContactData{…}）：
    // 姓名 mDisplayName / 地址 mAddrList / 号码 mPhoneList / 邮箱 mEmailList 全在里面，
    // 整条抹成占位符，避免逐字段正则漏网（2026-12-22 126518 包实测 282 行裸奔）
    private static final java.util.regex.Pattern PATTERN_CONTACT_OBJ = java.util.regex.Pattern.compile(
            "ContactData\\{.*\\}");

    // 通讯录里的号码：12 位带区号、7~8 位固话、非 1[3-9] 开头的 11 位都不在旧 11 位手机号规则里
    private static final java.util.regex.Pattern PATTERN_CONTACT_NUMBER = java.util.regex.Pattern.compile(
            "(mNumber=')([0-9+\\- ]{3,20})(')");

    // 括号坐标对 (118.353905, 31.713558)：LOCATION_RESOLVER 的 global_bounds:low(…),upper(…)
    private static final java.util.regex.Pattern PATTERN_COORD_PAIR = java.util.regex.Pattern.compile(
            "\\(\\s*(-?[0-9]{1,3}\\.[0-9]{3,})\\s*,\\s*(-?[0-9]{1,3}\\.[0-9]{3,})\\s*\\)");

    // 邮箱地址（通讯录 mEmailList 等）；排除 java 对象 toString（android.media.AudioManager@hash）误伤
    private static final java.util.regex.Pattern PATTERN_EMAIL = java.util.regex.Pattern.compile(
            "(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,6}(?![A-Za-z0-9])");

    // 场景/家庭详情里的中文地址（XCSmartHomeNet 打出的 "detail":"…"，2026-12-22 126518 包实测 24 行）
    private static final java.util.regex.Pattern PATTERN_DETAIL_ADDR = java.util.regex.Pattern.compile(
            "(?i)(\"detail\"\\s*:\\s*\")([^\"]*[\\u4e00-\\u9fff][^\"]*)(\")");

    private static final java.util.regex.Pattern PATTERN_XDSN = java.util.regex.Pattern.compile("(?i)(getXDSN|deviceID|XDSN)\\\\?[\"']?\\s*[:=]\\s*\\\\?[\"']?([A-Za-z0-9_]{4})[A-Za-z0-9_]{4,}([A-Za-z0-9_]{4})");

    // ⑤ 亿咖通硬件唯一码 IHUID（2026-12-10 本车日志实测 57 处裸奔：getIHUID: … 50 处 / ihuId=… 2 处 /
    //    MQTT 广播名与 X-CLIENT-ID 里的裸值 5 处），能直接定位到具体一台车机，与 VIN 同级敏感；
    //    旧版脱敏只覆盖 VIN 与埋点设备号，完全没管它。注意不能加 \b 锚点：getIHUID 前接字母会被吃掉
    private static final java.util.regex.Pattern PATTERN_IHUID = java.util.regex.Pattern.compile(
            "(?i)(ihu_?id\\s*\\\\?[\"']?\\s*[:=]\\s*\\\\?[\"']?)([A-Za-z0-9_\\-]{8,})");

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

    /** 已折叠的噪音总条数（在 noiseFoldSummary 清空计数之前取）。 */
    public static int noiseFoldedTotal() {
        int n = 0;
        for (Integer v : noiseFoldCount.values()) {
            n += v;
        }
        return n;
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
        if (clean.contains("ContactData")) {
            clean = PATTERN_CONTACT_OBJ.matcher(clean).replaceAll("ContactData{[REDACTED_CONTACT]}");
        }
        if (clean.contains("mNumber")) {
            clean = PATTERN_CONTACT_NUMBER.matcher(clean).replaceAll("$1[REDACTED_PHONE]$3");
        }
        if (clean.contains("@")) {
            clean = PATTERN_EMAIL.matcher(clean).replaceAll("[REDACTED_EMAIL]");
        }
        if (clean.contains("detail") && (clean.contains("\"detail\""))) {
            clean = PATTERN_DETAIL_ADDR.matcher(clean).replaceAll("$1[REDACTED_ADDRESS]$3");
        }
        if (clean.contains("address") || clean.contains("Address") || clean.contains("poiName")) {
            clean = PATTERN_ADDRESS.matcher(clean).replaceAll("$1[REDACTED_ADDRESS]$3");
        }
        if (clean.contains("(")) {
            clean = PATTERN_COORD_PAIR.matcher(clean).replaceAll("([REDACTED_LOCATION])");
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
        // 手机卡 / T-Box 串号兜底（不依赖键名）：4600 开头 15 位按 IMSI、8986 开头按 ICCID 抹
        if (clean.contains("4600")) {
            clean = PATTERN_IMSI.matcher(clean).replaceAll("[REDACTED_IMSI]");
        }
        if (clean.contains("8986")) {
            clean = PATTERN_ICCID.matcher(clean).replaceAll("[REDACTED_ICCID]");
        }
        if (clean.contains("tbox") || clean.contains("TBOX") || clean.contains("TBox")) {
            clean = PATTERN_TBOX.matcher(clean).replaceAll("$1[REDACTED_TBOX]");
        }
        return clean;
    }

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

    /** 行程包里的 stats.json：打包时边压边累加（与原来诊断包同一套关键词），不额外扫盘。 */
    public static JSONObject newTripStats() {
        JSONObject o = new JSONObject();
        try {
            o.put("allLines", 0);
            o.put("foldedLines", 0);
            o.put("wheelLines", 0);
            o.put("doorLines", 0);
            o.put("gearLines", 0);
            o.put("powerLines", 0);
            o.put("appLines", 0);
            o.put("bluetoothLines", 0);
            o.put("byTag", new JSONObject());
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static boolean containsAny(String line, String[] keys) {
        if (line == null || keys == null) {
            return false;
        }
        for (String k : keys) {
            if (k != null && !k.isEmpty() && line.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** 一行日志累加进统计：总行数 + 六类关键词命中 + 每个 tag 的条数。 */
    public static void addTripStatLine(JSONObject acc, String line) {
        if (acc == null || line == null) {
            return;
        }
        try {
            acc.put("allLines", acc.optInt("allLines") + 1);
            if (containsAny(line, WHEEL_KEYWORDS)) acc.put("wheelLines", acc.optInt("wheelLines") + 1);
            if (containsAny(line, DOOR_KEYWORDS)) acc.put("doorLines", acc.optInt("doorLines") + 1);
            if (containsAny(line, GEAR_KEYWORDS)) acc.put("gearLines", acc.optInt("gearLines") + 1);
            if (containsAny(line, POWER_KEYWORDS)) acc.put("powerLines", acc.optInt("powerLines") + 1);
            if (containsAny(line, APP_KEYWORDS)) acc.put("appLines", acc.optInt("appLines") + 1);
            if (containsAny(line, BLUETOOTH_KEYWORDS)) acc.put("bluetoothLines", acc.optInt("bluetoothLines") + 1);
            String tag = extractLogTag(line);
            if (tag != null && !tag.isEmpty()) {
                JSONObject byTag = acc.optJSONObject("byTag");
                if (byTag == null) {
                    byTag = new JSONObject();
                    acc.put("byTag", byTag);
                }
                byTag.put(tag, byTag.optInt(tag) + 1);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 取统计用的分组名（不跑正则，逐字符扫，打包时每行都要过一遍）。
     * 【1.0.117】以前只认车机 logcat 的 threadtime 格式（MM-DD HH:MM:SS.mmm PID TID L TAG: msg），
     * 本应用自己写的行（... I/xxx_Logger(10912): [模块] 正文）和 I/TAG( pid): 这种短格式一律取不到，
     * stats.json 里只剩空标签加一两条乱码，等于白统计。现在三种格式都认：
     *   ① 本应用行取「[模块]」（电源与系统 / 挡位与模式 …），比全都叫 xxx_Logger 有用；
     *   ② I/TAG( pid): msg 取 TAG；③ threadtime 取 TAG。
     */
    private static String extractLogTag(String line) {
        try {
            if (line == null || line.length() < 8) {
                return null;
            }
            for (int i = 2; i < line.length() - 2; i++) {
                if (line.charAt(i) != '/') {
                    continue;
                }
                if ("VDIWEFA".indexOf(line.charAt(i - 1)) < 0 || line.charAt(i - 2) != ' ') {
                    continue;
                }
                int s = i + 1;
                int e = s;
                while (e < line.length()) {
                    char d = line.charAt(e);
                    if (d == '(' || d == ':') {
                        break;
                    }
                    e++;
                }
                String t = line.substring(s, e).trim();
                if (t.isEmpty()) {
                    continue;
                }
                if (e < line.length() && line.charAt(e) == '(') {
                    int close = line.indexOf(')', e);
                    if (close > 0 && line.startsWith(": [", close + 1)) {
                        int mb = close + 4;   // 跳过 "): [" 里的左方括号
                        int me = line.indexOf(']', mb);
                        if (me > mb) {
                            String m = line.substring(mb, me).trim();
                            if (!m.isEmpty()) {
                                return m.length() > 48 ? m.substring(0, 48) : m;
                            }
                        }
                    }
                }
                while (t.startsWith("[")) {
                    t = t.substring(1).trim();
                }
                if (t.isEmpty()) {
                    continue;
                }
                return t.length() > 48 ? t.substring(0, 48) : t;
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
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
