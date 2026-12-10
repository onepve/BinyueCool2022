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
 * 车型、芯片、车架号识别。专用版只服务本车；车机自报别的车时如实识别，绝不冒充本车。
 *
 * <p>由 SystemUtils 按职责拆分而来（2026-12-07）。本类只承载单一职责域，不保留跨域转发门面。
 */
public class VehicleIdentity {

    private static final String TAG = "VehicleIdentity";

    public static String getSystemProp(String key, String def) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("get", String.class, String.class);
            String val = (String) m.invoke(null, key, def);
            if (val != null && !val.trim().isEmpty()) {
                return val.trim();
            }
        } catch (Throwable ignored) {}
        try {
            String val = PrivilegedExec.executeShell("getprop " + key);
            if (val != null && !val.trim().isEmpty()) {
                return val.trim();
            }
        } catch (Throwable ignored) {}
        return def;
    }

    /** 主机代号规范格式：IHU 前缀 + 3~4 位数字 + 可选 G 后缀（如 IHU516G / IHU535G / IHU8155） */
    private static final java.util.regex.Pattern CHIP_CODE_PATTERN =
            java.util.regex.Pattern.compile("IHU\\s*([0-9]{3,4})G?", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * 本机默认料号：缤越 COOL 2022（SX11 / E02 板族）。
     *
     * <p>本软件是专为这台车开发的，所以「什么都读不到」时按本车处理，
     * 专车功能（挡位仲裁、方控、车门、电压）照常生效 —— 这是「默认自己人」。
     * 注意与铁律的区别：车机报了别的料号就绝不覆盖，绝不拿本值顶替别人的识别结果。</p>
     */
    public static final String DEFAULT_CHIP_CODE = "IHU516G";

    /**
     * 车机是否自报了「不是本车」的身份（任何别的料号、别的车型代号、或裸报 ECARX）。
     * 专用版平台恒定为本车；此判定只用于芯片/型号显示，避免把别的车机误报成 IHU516G。
     */
    public static boolean reportsNonDefaultVehicle() {
        try {
            // 注意：必须用「车机自报的原始型号」，不能用 getCleanDeviceModel()
            // —— 后者在什么都没读到时会给回本车默认值 SX11A3，
            // 拿它来判断「是不是别的车」会永远判成「本车」，兜底边界就失效了。
            String rawModel = readRawDeviceModel();
            String fingerprint = (getSystemProp("ro.boot.ecarx_projectinfo", "") + " "
                    + rawModel + " " + getSystemProp("ro.product.name", "") + " "
                    + getSystemProp("ro.product.device", "") + " "
                    + getSystemProp("ro.board.platform", "")).toUpperCase(java.util.Locale.US);

            // 任何料号，只要不是本车板族的 516/535，就算「别人」
            java.util.regex.Matcher m = CHIP_CODE_PATTERN.matcher(fingerprint);
            while (m.find()) {
                String digits = m.group(1);
                if (!"516".equals(digits) && !"535".equals(digits)) return true;
            }
            // 本车车型代号优先：命中 SX11 即认定是本车，不再往下判
            if (fingerprint.contains("SX11")) return false;
            // 【2026-12-07 专用版精简】原实现枚举 SS13/FE6A/BINRUI/COOLRAY 等 15 个别人车型代号，
            // 那是给「别人装了本软件」准备的兼容名单。专用版只服务本车，无需维护别人的代号清单；
            // 判定「不是本车」只需两条硬边界：非本车料号（上面已判）、裸报 ECARX 主板（下面已判）。
            // 裸报 ECARX 主板属性（无具体料号）→ 不视为本车，回落通用
            String platform = getSystemProp("ro.board.platform", "").toUpperCase(java.util.Locale.US)
                    .replaceAll("[^A-Z0-9]", "");
            if ("ECARXP".equals(platform) || "ECARX".equals(platform)) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    /** 读取车机自报的原始型号（为空就返回空，绝不填充本车默认值） */
    private static String readRawDeviceModel() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("get", String.class, String.class);
            String model = (String) m.invoke(null, "ro.product.model", "");
            if (model == null || model.trim().isEmpty()) {
                model = PrivilegedExec.executeShell("getprop ro.product.model");
            }
            if (model == null) return "";
            return model.trim().replaceAll("[^a-zA-Z0-9_-]", "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 是否走了本车默认兜底：既读不到任何料号，也没自报别的车。
     * 用于上报/归档时把「实测」与「默认」区分开。
     */
    public static boolean isDefaultChipFallback() {
        // 车机自报了料号就一定不是「默认」；没自报、且也没报别的车，才算按本车兜底。
        return DEFAULT_CHIP_CODE.equals(getHardwareChip())
                && extractChipCode(getSystemProp("ro.boot.ecarx_projectinfo", "")) == null
                && extractChipCode(readRawDeviceModel()) == null
                && !reportsNonDefaultVehicle();
    }

    /**
     * 从任意硬件指纹串中抽取主机代号（如 "ecarx/IHU535G/IHU535G:9/..." → "IHU535G"）。
     *
     * <p>核心准则：主机代号以车机自报为准，不依赖人工预注册名单。
     * 遇到名单外的新型号料号，首次上报即可正确归类，不必等公开资料补齐。
     * 公开资料层只用于「车机没自报型号时」的车型代号换算。</p>
     *
     * @param raw 任意硬件指纹串（项目属性 / 整机型号 / ROM 标识）
     * @return 规范代号；无法抽取时返回 null
     */
    public static String extractChipCode(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        java.util.regex.Matcher m = CHIP_CODE_PATTERN.matcher(raw);
        if (!m.find()) return null;
        String digits = m.group(1);
        // 8155 为高通座舱平台代号，历史命名不带 G 后缀，保持兼容
        if ("8155".equals(digits)) return "IHU8155";
        return "IHU" + digits + "G";
    }

    public static String getHardwareChip() {
        // 1. 原厂出厂房属性最权威，命中即用
        String fromProject = extractChipCode(getSystemProp("ro.boot.ecarx_projectinfo", ""));
        if (fromProject != null) return fromProject;

        // 2. 整机型号直读：车机自报型号就是权威代号，覆盖名单外新型号（如 IHU535G）
        String model = getCleanDeviceModel().toUpperCase(java.util.Locale.US);
        String fromModel = extractChipCode(model);
        if (fromModel != null) return fromModel;

        // 3. 本车车型代号兜底（专用版只认本车；别人的料号如实报未知，绝不冒充本车料号）
        if (model.contains("SX11") || model.contains("516")) return "IHU516G";

        // 4. 主板平台属性
        String platform = getSystemProp("ro.board.platform", "");
        if (!platform.isEmpty()) {
            String clean = platform.toUpperCase().replaceAll("[^A-Z0-9]", "");
            String fromBoard = extractChipCode(clean);
            if (fromBoard != null) return fromBoard;
            if ("ECARXP".equals(clean) || "ECARX".equals(clean)) {
                // 亿咖通核心板裸报：本车按本车料号算，别人的车如实报未知，
                // 绝不把 516 当成所有亿咖通车机的料号（那是冒充）。
                return reportsNonDefaultVehicle() ? "UNKNOWN_CHIP" : DEFAULT_CHIP_CODE;
            }
            return clean;
        }
        // 兜底：本软件是专为缤越 COOL（SX11 / E02 板族）做的，取不到任何料号时
        // 就按本车算 —— 这是「默认自己人」，不是「冒充别人」。
        // 与铁律的边界：车机自报了「别的车」（别的料号 / 别的车型代号 / 裸报 ECARX），
        // 就如实报未知，绝不拿 516 去顶替别人的识别结果。
        return reportsNonDefaultVehicle() ? "UNKNOWN_CHIP" : DEFAULT_CHIP_CODE;
    }

    /** 亿咖通硬件唯一码 IHUID；读不到或为出厂占位符时返回空串（调用方据此决定是否值级脱敏） */
    public static String getIhuId() {
        String ihuid = getSystemProp("ro.ecarx.ihuid", "");
        if (ihuid.isEmpty() || isDummyVinOrSn(ihuid)) {
            ihuid = getSystemProp("persist.sys.ecarx.ihuid", "");
        }
        if (ihuid.isEmpty() || isDummyVinOrSn(ihuid)) return "";
        String clean = ihuid.replaceAll("[^a-zA-Z0-9_\\-]", "");
        return clean.length() >= 8 ? clean : "";
    }

    /**
     * 只取真实完整车架号（标准 17 位），云备份地址专用。
     *
     * 与 getVinLast6 的区别：绝不拿 IHUID、芯片序列号等兜底值顶替。
     * 云端备份地址是「车架号 + 盐」的哈希，一旦用兜底值，不同的车会算出
     * 同一个地址、互相覆盖备份，所以读不到就返回空串，调用方必须据此禁用云备份。
     */
    public static String getFullVin(Context context) {
        String vin = getSystemProp("ro.ecarx.vin", "");
        if (!isRealVin(vin)) vin = getSystemProp("persist.sys.vin", "");
        if (!isRealVin(vin)) vin = getSystemProp("ro.vin", "");
        if (!isRealVin(vin)) vin = getSystemProp("persist.sys.ecarx.vin", "");
        if (!isRealVin(vin)) {
            try {
                Class<?> devClass = Class.forName("com.ecarx.xui.adaptapi.device.Device");
                Object devObj = devClass.getMethod("create", Context.class).invoke(null, context);
                if (devObj != null) {
                    Object res = devObj.getClass().getMethod("getVin").invoke(devObj);
                    if (res instanceof String && isRealVin((String) res)) vin = (String) res;
                }
            } catch (Throwable ignored) {}
        }
        return isRealVin(vin) ? vin.trim().toUpperCase(java.util.Locale.US) : "";
    }

    /** 是否为真实完整车架号：17 位、只用 VIN 合法字符（不含 I/O/Q）、且不是出厂占位符 */
    private static boolean isRealVin(String v) {
        if (v == null) return false;
        String s = v.trim().toUpperCase(java.util.Locale.US);
        if (isDummyVinOrSn(s)) return false;
        return s.matches("^[A-HJ-NPR-Z0-9]{17}$");
    }

    public static String getVinLast6() {
        return getVinLast6(null);
    }

    public static String getVinLast6(Context context) {
        // 1. 优先从吉利亿咖通车架号系统属性抓取真实 VIN
        String vin = getSystemProp("ro.ecarx.vin", "");
        if (vin.isEmpty() || isDummyVinOrSn(vin)) vin = getSystemProp("persist.sys.vin", "");
        if (vin.isEmpty() || isDummyVinOrSn(vin)) vin = getSystemProp("ro.vin", "");
        if (vin.isEmpty() || isDummyVinOrSn(vin)) vin = getSystemProp("persist.sys.ecarx.vin", "");

        // 2. 尝试通过反射亿咖通 AdaptAPI Device 接口抓取底层真实 VIN
        if (vin.isEmpty() || isDummyVinOrSn(vin)) {
            try {
                Class<?> devClass = Class.forName("com.ecarx.xui.adaptapi.device.Device");
                java.lang.reflect.Method createMethod = devClass.getMethod("create", Context.class);
                Object devObj = createMethod.invoke(null, context);
                if (devObj != null) {
                    java.lang.reflect.Method getVinMethod = devObj.getClass().getMethod("getVin");
                    Object res = getVinMethod.invoke(devObj);
                    if (res instanceof String) {
                        String realVin = (String) res;
                        if (!realVin.isEmpty() && !isDummyVinOrSn(realVin)) {
                            vin = realVin;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 3. 尝试从吉利硬件出厂唯一标识 IHUID 提取
        if (vin.isEmpty() || isDummyVinOrSn(vin)) {
            String ihuid = getSystemProp("ro.ecarx.ihuid", "");
            if (ihuid.isEmpty() || isDummyVinOrSn(ihuid)) {
                ihuid = getSystemProp("persist.sys.ecarx.ihuid", "");
            }
            if (!ihuid.isEmpty() && !isDummyVinOrSn(ihuid)) {
                vin = ihuid;
            }
        }

        // 4. 尝试从芯片通用序列号提取 (严格剔除 0123456789ABCDEF 等芯片出厂通用占位符)
        if (vin.isEmpty() || isDummyVinOrSn(vin)) {
            String sn = getSystemProp("ro.boot.serialno", "");
            if (sn.isEmpty() || isDummyVinOrSn(sn)) sn = getSystemProp("ro.serialno", "");
            if (sn.isEmpty() || isDummyVinOrSn(sn)) {
                try {
                    sn = android.os.Build.SERIAL;
                } catch (Throwable ignored) {}
            }
            if (!sn.isEmpty() && !isDummyVinOrSn(sn)) {
                vin = sn;
            }
        }

        // 5. 格式化提取后 6 位
        String clean = (vin != null) ? vin.replaceAll("[^a-zA-Z0-9]", "") : "";
        if (clean.length() >= 6) {
            return clean.substring(clean.length() - 6).toUpperCase(java.util.Locale.US);
        } else if (clean.length() > 0) {
            return String.format(java.util.Locale.US, "%6s", clean).replace(' ', '0').toUpperCase(java.util.Locale.US);
        }
        return "000000";
    }

    /**
     * 判断是否为车规芯片/Android通用测试占位序列号 (如 0123456789ABCDEF、unknown、000000 等)
     */
    private static boolean isDummyVinOrSn(String val) {
        if (val == null) return true;
        String s = val.trim();
        if (s.isEmpty() || "unknown".equalsIgnoreCase(s) || "null".equalsIgnoreCase(s)) return true;
        String clean = s.replaceAll("[^a-zA-Z0-9]", "").toUpperCase(java.util.Locale.US);
        return clean.contains("0123456789ABCDEF")
                || clean.equals("ABCDEF")
                || clean.endsWith("ABCDEF")
                || clean.equals("0123456789")
                || clean.equals("1234567890")
                || clean.equals("000000");
    }

    /** 本机默认设备型号：缤越 COOL 2022（SX11-A3）。仅在车机连型号都读不到时使用。 */
    public static final String DEFAULT_DEVICE_MODEL = "SX11A3";

    /** 是否为本车默认型号（车机没自报型号，走了专车兜底，而非真读到了 SX11A3） */
    public static boolean isDefaultModelFallback() {
        return DEFAULT_DEVICE_MODEL.equals(getCleanDeviceModel()) && !hasSelfReportedModel();
    }

    /** 车机是否真的自报了设备型号（区分「实测」与「默认兜底」） */
    private static boolean hasSelfReportedModel() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("get", String.class, String.class);
            String model = (String) m.invoke(null, "ro.product.model", "");
            if (model == null || model.trim().isEmpty()) {
                model = PrivilegedExec.executeShell("getprop ro.product.model");
            }
            return model != null && !model.trim().replaceAll("[^a-zA-Z0-9_-]", "").isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getCleanDeviceModel() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("get", String.class, String.class);
            String model = (String) m.invoke(null, "ro.product.model", "");
            if (model == null || model.trim().isEmpty()) {
                model = PrivilegedExec.executeShell("getprop ro.product.model");
            }
            if (model != null) {
                model = model.trim().replaceAll("[^a-zA-Z0-9_-]", "");
            }
            if (model != null && !model.isEmpty()) {
                return model;
            }
        } catch (Throwable ignored) {}
        // 兜底：本软件专为缤越 COOL 开发，车机连型号都读不到时按本车处理，
        // 保证日志包命名、上传归档路径、诊断包都能正常生成。
        // 注意：这里只兜「一个字都读不到」的空值；车机报了什么就原样返回什么，
        // 绝不拿本车型号顶替别的车型。区分「实测」还是「默认」用 isDefaultModelFallback()。
        return DEFAULT_DEVICE_MODEL;
    }

    /**
     * 车型档位特征探测（专为缤越 COOL 2022 及亿咖通方案）：
     * 低配：热擎版（9.98万，标配360、小天窗、手动座椅、定速巡航、无电动尾门）
     * 中配：激擎版（10.98万，标配 L2 领航辅助、全景天窗+电动遮阳帘、电动尾门、主驾电动座椅、540°透明底盘）
     * 顶配：Battle版（11.98万，在中配基础上独占 APA 自动泊车、RPA 遥控泊车、循迹倒车、前6驻车雷达/12雷达、BSD盲区监测、原厂内置DVR行车记录仪）
     */
    public static String getVehicleTrimName(Context context) {
        if (context == null) return "";
        try {
            // 0. 支持用户手动覆盖或持久化偏好
            android.content.SharedPreferences sp = PrefUtils.getAppPreferences(context);
            if (sp != null) {
                String manualTrim = sp.getString("custom_vehicle_trim", "");
                if (manualTrim != null && !manualTrim.trim().isEmpty()) {
                    return manualTrim.trim();
                }
            }

            String model = getCleanDeviceModel().toUpperCase(java.util.Locale.US);
            boolean isBinyueCool = model.contains("SX11") || model.contains("COOL");
            if (!isBinyueCool) {
                return "";
            }

            // 如果车主未手动指定，且没有对应日志支撑，严禁凭空瞎猜配置
            // 专用版顶栏车型胶囊恒定，不再按版型区分
            return "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String detectVehicleTrim(Context context, File allLog) {
        // 0. 支持手动指定覆盖优先
        if (context != null) {
            android.content.SharedPreferences sp = PrefUtils.getAppPreferences(context);
            if (sp != null) {
                String manualTrim = sp.getString("custom_vehicle_trim", "");
                if (manualTrim != null && !manualTrim.trim().isEmpty()) {
                    return manualTrim.trim();
                }
            }
        }

        String baseTrim = getVehicleTrimName(context);
        String model = getCleanDeviceModel().toUpperCase(java.util.Locale.US);
        boolean isBinyueCool = model.contains("SX11") || model.contains("COOL");
        if (!isBinyueCool) {
            return baseTrim;
        }

        if (allLog != null && allLog.exists()) {
            // 若传入的是已打包的 ZIP 诊断归档，直接提取读取 summary.json 中已分析的权威结果
            if (allLog.getName().endsWith(".zip")) {
                try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(allLog)) {
                    java.util.zip.ZipEntry entry = zf.getEntry("summary.json");
                    if (entry != null) {
                        try (java.io.InputStream is = zf.getInputStream(entry);
                             java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(is, "UTF-8"))) {
                            StringBuilder sb = new StringBuilder();
                            String l;
                            while ((l = br.readLine()) != null) sb.append(l);
                            org.json.JSONObject sj = new org.json.JSONObject(sb.toString());
                            String t = sj.optString("trim_name", "");
                            if (t != null && !t.trim().isEmpty()) {
                                return t.trim();
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            } else {
                // 顶配独占硬件特征：APA 自动泊车、循迹倒车、前泊车雷达或盲区监测 (BSD/DOW)
                boolean hasBattleExclusive = FileScan.countMatches(allLog, "APA_") > 0
                        || FileScan.countMatches(allLog, "AutoParking") > 0
                        || FileScan.countMatches(allLog, "RPA_") > 0
                        || FileScan.countMatches(allLog, "TRACKING_REVERSE") > 0
                        || FileScan.countMatches(allLog, "INFO_ID_BLIND_SPOT_MONITORING_SWITCH) return funValue(0x00000001)") > 0;
                if (hasBattleExclusive) {
                    return "Battle";
                }

                // 激擎与 Battle 共有的核心硬件特征：
                // 1. L2 级驾驶辅助（FCS 前向碰撞系统、ALAD 领航辅助、SLIF 交通标识识别）
                // 2. 电动后备箱 (POWERTAILGATE)
                // 3. 全景天窗电动遮阳帘 (INFO_ID_WINDOW_ROLLSHADE，必须剔除 notavailable 不支持状态)
                boolean hasL2Traffic = FileScan.countMatches(allLog, "ADAS_FCS_ALAD") > 0
                        || FileScan.countMatches(allLog, "ADAS_FRS_ALOD") > 0
                        || FileScan.countMatches(allLog, "ALAD_SWITCH") > 0
                        || FileScan.countMatches(allLog, "INFO_ID_ADAS_FCS_ALAD") > 0;
                boolean hasTailgate = FileScan.countAvailableMatches(allLog, "POWERTAILGATE") > 0;
                boolean hasRollshade = FileScan.countAvailableMatches(allLog, "INFO_ID_WINDOW_ROLLSHADE") > 0;

                // 只有确证「有」才向上判档；三条特征全无时，「没查到」绝不等于「低配」。
                // 反面教材：缤越 COOL 冠军版的实车配置不含 L2、电动尾门、电动遮阳帘，
                // 旧逻辑却把它直接推定成热擎，把车主自己的车说错了一个档，属于凭空臆测。
                if (hasL2Traffic || hasTailgate || hasRollshade) {
                    return "激擎";
                }
                // 特征不足以下结论时，如实返回空，由车主在卡片里自行选定，绝不替车主猜
                return "";
            }
        }

        if ("热擎".equals(baseTrim) || "热擎版".equals(baseTrim)) return "热擎";
        if ("冠军".equals(baseTrim) || "冠军版".equals(baseTrim)) return "冠军版";
        if ("Battle".equals(baseTrim) || "Battle版".equals(baseTrim)) return "Battle";
        // 没有任何依据时绝不替车主猜档位：过去这里默认 return "激擎"，
        // 结果冠军版车主在没提供日志的情况下被认成「激擎」，凭空高一个档。
        return "";
    }
}
