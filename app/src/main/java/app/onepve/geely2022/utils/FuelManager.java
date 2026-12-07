package app.onepve.geely2022.utils;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import app.onepve.geely2022.utils.PrivilegedExec;

/**
 * 燃油管家核心数据中枢 (FuelManager)
 * 物理存储路径: /sdcard/GeelyPilot/fuel/ (与 voices 平级，卸载绝不丢数据)
 * 包含:
 * 1. fuel_config.json: 基础参数、标称容积、常用油品、配对码
 * 2. fuel_records.json: 加油流水与能耗台账
 * 3. 油耗统计引擎：跳枪法 + 油位差值法 + 多次加油累计法 (后两条不需要加满)
 */
public class FuelManager {

    private static final String TAG = "FuelManager";
    private static final String DIR_NAME = "GeelyPilot/fuel";
    private static final String FILE_CONFIG = "fuel_config.json";
    private static final String FILE_RECORDS = "fuel_records.json";

    private static final String FILE_STATE = "fuel_state.json";
    private static final String FILE_VEHICLE_KEY = "vehicle_identity.key";

    // 车机端防卡顿性能与轻量化门禁限制:
    // 本地扩容保留最新 120 条精细流水记录 (覆盖家用车 3~5 年周期)，超出自动归档至对应月份基底
    public static final int MAX_LOCAL_RECORDS = 120;

    private static final Object LOCK = new Object();

    /**
     * 获取持久化目录: /sdcard/GeelyPilot/fuel
     */
    public static File getFuelDir() {
        File dir = new File(Environment.getExternalStorageDirectory(), DIR_NAME);
        if (!dir.exists() && !dir.mkdirs()) {
            // 目录建不出来时绝不返回「看起来能用」的路径：后续写盘必然失败，
            // 调用方拿到 null 就该明确中止，而不是把失败当成功。
            Log.e(TAG, "外部燃油目录创建失败: " + dir.getAbsolutePath());
            return null;
        }
        return dir;
    }

    /**
     * 获取应用内部私有持久化目录 (绝无读写权限问题，开机即可用)
     */
    public static File getInternalFuelDir(Context context) {
        if (context == null) return null;
        File dir = new File(context.getFilesDir(), "fuel");
        if (!dir.exists() && !dir.mkdirs()) {
            Log.e(TAG, "内部燃油目录创建失败: " + dir.getAbsolutePath());
            return null;
        }
        return dir;
    }

    /** 外部燃油目录下的文件；目录不可用时返回 null，由调用方自行中止 */
    private static File fuelFile(String name) {
        File dir = getFuelDir();
        return dir == null ? null : new File(dir, name);
    }

    /**
     * 读取持久化车牌号 (多层级互为镜像嗅探，确保关机开机绝对不丢)
     */
    public static String getPlateNumber(Context context) {
        if (context == null) return "";
        synchronized (LOCK) {
            // 1. 优先从专属单文件 plate.txt (应用私有目录) 读取 (最稳，开机即在)
            try {
                File internalDir = getInternalFuelDir(context);
                if (internalDir != null) {
                    File pFile = new File(internalDir, "plate.txt");
                    if (pFile.exists() && pFile.length() > 0) {
                        String p = readFileContent(pFile).trim();
                        if (!p.isEmpty()) return p;
                    }
                }
            } catch (Throwable ignored) {}

            // 2. 从专属单文件 plate.txt (外部共享存储) 读取
            try {
                File extDir = getFuelDir();
                if (extDir != null) {
                    File pFile = new File(extDir, "plate.txt");
                    if (pFile.exists() && pFile.length() > 0) {
                        String p = readFileContent(pFile).trim();
                        if (!p.isEmpty()) return p;
                    }
                }
            } catch (Throwable ignored) {}

            // 3. 从 SharedPreferences (CE) 读取
            try {
                android.content.SharedPreferences sp = PrefUtils.getAppPreferences(context);
                if (sp != null) {
                    String p = sp.getString("fuel_plate_number", "");
                    if (p != null && !p.trim().isEmpty()) return p.trim();
                }
            } catch (Throwable ignored) {}

            // 4. 从 Direct Boot (DE) 读取 (防开机锁定时未解密)
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                    android.content.SharedPreferences deSp = context.createDeviceProtectedStorageContext().getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                    if (deSp != null) {
                        String p = deSp.getString("fuel_plate_number", "");
                        if (p != null && !p.trim().isEmpty()) return p.trim();
                    }
                }
            } catch (Throwable ignored) {}

            // 5. 从内部私有 fuel_config.json 读取
            try {
                File internalDir = getInternalFuelDir(context);
                if (internalDir != null) {
                    File intConfigFile = new File(internalDir, FILE_CONFIG);
                    if (intConfigFile.exists() && intConfigFile.length() > 0) {
                        JSONObject cfg = new JSONObject(readFileContent(intConfigFile));
                        String p = cfg.optString("plate_number", "").trim();
                        if (!p.isEmpty()) return p;
                    }
                }
            } catch (Throwable ignored) {}

            // 6. 从外部共享 fuel_config.json 读取
            try {
                File extConfigFile = fuelFile(FILE_CONFIG);
                if (extConfigFile != null && extConfigFile.exists() && extConfigFile.length() > 0) {
                    JSONObject cfg = new JSONObject(readFileContent(extConfigFile));
                    String p = cfg.optString("plate_number", "").trim();
                    if (!p.isEmpty()) return p;
                }
            } catch (Throwable ignored) {}

            return "";
        }
    }

    /**
     * 强力车牌专属持久化：多重加固（commit同步落盘 + 独立plate.txt文件 + CE/DE SharedPreferences）
     */
    public static boolean setPlateNumber(Context context, String plate) {
        if (context == null) return false;
        String p = (plate == null) ? "" : plate.trim();
        if (p.isEmpty()) return false; // 严禁空字符串抹除已有车牌
        synchronized (LOCK) {
            try {
                // 六路写盘只要有一路真正落盘就算成功；全失败必须报失败，绝不能骗车主「已保存」
                int okCount = 0;
                StringBuilder failReason = new StringBuilder();

                // 1. 独立写入私有目录 plate.txt 单文件 (绝无权限问题，开机秒读)
                try {
                    File internalDir = getInternalFuelDir(context);
                    if (internalDir != null) {
                        writeFileContent(new File(internalDir, "plate.txt"), p);
                        okCount++;
                    } else {
                        failReason.append("内部目录不可用；");
                    }
                } catch (Throwable t) {
                    failReason.append("内部 plate.txt 失败；");
                }

                // 2. 独立写入外部共享目录 plate.txt 单文件
                try {
                    File extDir = getFuelDir();
                    if (extDir != null) {
                        writeFileContent(new File(extDir, "plate.txt"), p);
                        okCount++;
                    } else {
                        failReason.append("外部目录不可用；");
                    }
                } catch (Throwable t) {
                    failReason.append("外部 plate.txt 失败；");
                }

                // 3. commit 同步强制刷入磁盘 (CE 存储，不用异步 apply 杜绝断电丢失)
                try {
                    android.content.SharedPreferences sp = PrefUtils.getAppPreferences(context);
                    if (sp != null && sp.edit().putString("fuel_plate_number", p).commit()) {
                        okCount++;
                    } else {
                        failReason.append("CE 存储失败；");
                    }
                } catch (Throwable t) {
                    failReason.append("CE 存储异常；");
                }

                // 4. commit 同步强制刷入 Direct Boot (DE 存储)
                try {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                        android.content.SharedPreferences deSp = context.createDeviceProtectedStorageContext().getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
                        if (deSp != null && deSp.edit().putString("fuel_plate_number", p).commit()) {
                            okCount++;
                        } else {
                            failReason.append("DE 存储失败；");
                        }
                    }
                } catch (Throwable t) {
                    failReason.append("DE 存储异常；");
                }

                // 5. 更新内部私有存储 fuel_config.json
                JSONObject cfg = getConfig(context);
                cfg.put("plate_number", p);
                try {
                    File internalDir = getInternalFuelDir(context);
                    if (internalDir != null) {
                        writeFileContent(new File(internalDir, FILE_CONFIG), cfg.toString(2));
                        okCount++;
                    }
                } catch (Throwable t) {
                    failReason.append("内部配置失败；");
                }

                // 6. 同步更新外部共享存储 fuel_config.json
                try {
                    File extConfigFile = fuelFile(FILE_CONFIG);
                    if (extConfigFile != null) {
                        writeFileContent(extConfigFile, cfg.toString(2));
                        okCount++;
                    }
                } catch (Throwable t) {
                    failReason.append("外部配置失败；");
                }

                if (okCount == 0) {
                    Log.e(TAG, "车牌号六路落盘全部失败，车牌未保存: " + failReason);
                    return false;
                }
                AppLogger.i("行程油耗", "已完成车牌号多重加固物理落盘持久化: " + p + "（成功 " + okCount + " 路）");
                return true;
            } catch (Throwable t) {
                Log.e(TAG, "setPlateNumber error: " + t.getMessage());
                return false;
            }
        }
    }

    /**
     * 读取燃油配置 (若无则自动生成初始默认配置)
     */
    public static JSONObject getConfig(Context context) {
        synchronized (LOCK) {
            String reliablePlate = getPlateNumber(context);
            File configFile = fuelFile(FILE_CONFIG);
            if (configFile != null && configFile.exists() && configFile.length() > 0) {
                try {
                    String content = readFileContent(configFile);
                    JSONObject cfg = new JSONObject(content);
                    // 车牌持久化保护：若配置文件中的车牌为空或不匹配，以高可信车牌回补对齐
                    if (!reliablePlate.isEmpty()) {
                        cfg.put("plate_number", reliablePlate);
                    }
                    // 确保爱车识别码与出厂硬件身份同步对齐 (防重置/刷机防漂移)
                    String persistentCarId = getHardwareCarIdentity(context);
                    if (!persistentCarId.isEmpty() && (!cfg.has("car_id") || cfg.optString("car_id", "").startsWith("COOL_"))) {
                        cfg.put("car_id", persistentCarId);
                        saveConfig(context, cfg);
                    }
                    return cfg;
                } catch (Throwable t) {
                    Log.w(TAG, "读取 fuel_config.json 异常，尝试从内部私有文件恢复: " + t.getMessage());
                }
            }

            // 外部文件不可用时，尝试从内部私有存储恢复
            try {
                File internalDir = getInternalFuelDir(context);
                if (internalDir != null) {
                    File intConfigFile = new File(internalDir, FILE_CONFIG);
                    if (intConfigFile.exists() && intConfigFile.length() > 0) {
                        JSONObject intCfg = new JSONObject(readFileContent(intConfigFile));
                        if (!reliablePlate.isEmpty()) {
                            intCfg.put("plate_number", reliablePlate);
                        }
                        return intCfg;
                    }
                }
            } catch (Throwable ignored) {}

            // 默认初始配置
            JSONObject def = new JSONObject();
            try {
                double defCap = app.onepve.geely2022.hal.VehiclePlatformFactory.getPlatform(context).getDefaultFuelCapacityLiters();
                def.put("tank_capacity", defCap);        // 按照当前实车底层 HAL 自动识别车型标称容积
                def.put("default_fuel_type", "92#");     // 默认 92# 汽油
                def.put("default_province", "浙江");     // 默认发改委省份
                def.put("refuel_threshold_l", 4.0);      // 加油检测跃变阈值 (4.0L)
                def.put("car_id", getHardwareCarIdentity(context)); // 原车出厂芯片/总线硬件唯一指纹
                def.put("plate_number", reliablePlate);  // 车牌号 (多重加固保障)
                def.put("bind_token", UUID.randomUUID().toString().substring(0, 8));
                def.put("cloud_sync_enabled", false);
                saveConfig(context, def);
            } catch (Throwable ignored) {}
            return def;
        }
    }

    /**
     * 获取原车不可变硬件身份指纹 (防 Root、防刷机双清漂移)
     * 优先级:
     * 1. 外部共享存储已持久化烙印 (vehicle_identity.key)
     * 2. 原车出厂 SoC 芯片序列号 (ro.boot.serialno / ro.serialno / Build.SERIAL)
     * 3. 亿咖通专车硬件标识 (ro.boot.ecarx_projectinfo / XDSN)
     * 4. Android 硬件唯一 ID (Settings.Secure.ANDROID_ID)
     */
    public static String getHardwareCarIdentity(Context context) {
        // 1. 检查 /sdcard/GeelyPilot/fuel/vehicle_identity.key 物理持久烙印
        try {
            File keyFile = fuelFile(FILE_VEHICLE_KEY);
            if (keyFile != null && keyFile.exists() && keyFile.length() > 0) {
                String savedKey = readFileContent(keyFile).trim();
                if (!savedKey.isEmpty() && !isKnownDummyId(savedKey)) {
                    return savedKey;
                }
            }
        } catch (Throwable ignored) {}

        String identity = "";

        // 2. 读取原车出厂硬件芯片序列号 (不受刷系统、改 system 分区影响)
        identity = getSystemProperty("ro.boot.serialno");
        if (identity.isEmpty() || isKnownDummyId(identity)) {
            identity = getSystemProperty("ro.serialno");
        }
        if (identity.isEmpty() || isKnownDummyId(identity)) {
            try {
                if (Build.SERIAL != null && !Build.SERIAL.isEmpty() && !isKnownDummyId(Build.SERIAL)) {
                    identity = Build.SERIAL;
                }
            } catch (Throwable ignored) {}
        }

        // 3. 读取吉利亿咖通车规硬件标识 (优先从 IHUID / DeviceService 中抓取真正唯一的出厂码)
        if (identity.isEmpty() || isKnownDummyId(identity)) {
            String ihuid = getSystemProperty("ro.ecarx.ihuid");
            if (ihuid.isEmpty() || isKnownDummyId(ihuid)) {
                ihuid = getSystemProperty("persist.sys.ecarx.ihuid");
            }
            if (!ihuid.isEmpty() && !isKnownDummyId(ihuid)) {
                identity = "ECARX_" + ihuid;
            }
        }
        if (identity.isEmpty() || isKnownDummyId(identity)) {
            String ecarxInfo = getSystemProperty("ro.boot.ecarx_projectinfo");
            if (!ecarxInfo.isEmpty() && !isKnownDummyId(ecarxInfo)) {
                identity = "ECARX_" + ecarxInfo.replace(" ", "_");
            }
        }

        // 4. 回退至硬件级 ANDROID_ID
        if (identity.isEmpty() || isKnownDummyId(identity)) {
            try {
                if (context != null) {
                    String aid = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
                    if (aid != null && !aid.trim().isEmpty() && !isKnownDummyId(aid)) {
                        identity = aid.toUpperCase(Locale.US);
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 5. 兜底随机码 (基于 AndroidId / UUID)
        if (identity.isEmpty() || isKnownDummyId(identity)) {
            identity = "GEELY_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.US);
        }

        // 规范化前缀标识
        String finalId = identity.replaceAll("[^A-Za-z0-9_\\-]", "");
        if (!finalId.startsWith("GEELY_") && !finalId.startsWith("ECARX_")) {
            finalId = "GEELY_" + finalId;
        }

        // 写入外部共享持久文件做物理烙印，即使后续被双清也能跨环境恢复识别
        try {
            File keyFile = fuelFile(FILE_VEHICLE_KEY);
            if (keyFile != null) writeFileContent(keyFile, finalId);
        } catch (Throwable ignored) {}

        return finalId;
    }

    /**
     * 判断是否为车规芯片/Android通用占位测试序列号 (如 0123456789ABCDEF、unknown 等)
     */
    private static boolean isKnownDummyId(String val) {
        if (val == null) return true;
        String s = val.trim();
        if (s.isEmpty() || "unknown".equalsIgnoreCase(s) || "null".equalsIgnoreCase(s)) return true;
        String clean = s.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.US);
        return clean.startsWith("0123456789ABCDE") || clean.equals("0123456789") || clean.equals("1234567890");
    }

    /**
     * 安全反射读取系统属性
     */
    private static String getSystemProperty(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method m = sp.getMethod("get", String.class, String.class);
            String val = (String) m.invoke(null, key, "");
            return val != null ? val.trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 读取断电前保存的最后液位快照 (fuel_state.json)
     */
    public static JSONObject getLastFuelState(Context context) {
        synchronized (LOCK) {
            try {
                File stateFile = fuelFile(FILE_STATE);
                if (stateFile != null && stateFile.exists() && stateFile.length() > 0) {
                    String content = readFileContent(stateFile);
                    return new JSONObject(content);
                }
            } catch (Throwable t) {
                Log.w(TAG, "读取 fuel_state.json 异常: " + t.getMessage());
            }
            return new JSONObject();
        }
    }

    /**
     * 保持更新液位与总里程瞬态状态 (在熄火断电或行车打点时落盘)
     */
    public static void saveLastFuelState(Context context, double oilLiters, double odoKm) {
        synchronized (LOCK) {
            try {
                JSONObject state = new JSONObject();
                state.put("oil", oilLiters);
                state.put("odo", odoKm);
                state.put("timestamp", System.currentTimeMillis());
                File stateFile = fuelFile(FILE_STATE);
                if (stateFile == null) {
                    Log.w(TAG, "保存 fuel_state.json 跳过：外部燃油目录不可用");
                    return;
                }
                writeFileContent(stateFile, state.toString(2));
            } catch (Throwable t) {
                Log.w(TAG, "保存 fuel_state.json 异常: " + t.getMessage());
            }
        }
    }

    /**
     * 主动从 logcat 缓存中极速反查最近一次打印的仪表总里程报文
     */
    public static double fetchLatestOdoFromLogcat() {
        try {
            String out = PrivilegedExec.executeShell("logcat -d -v time | grep -iE 'INFO_ID_IPKINFO_TOTAL_ODO|0x00100700' | tail -n 5");
            if (out != null && !out.isEmpty()) {
                String[] lines = out.split("\n");
                for (int i = lines.length - 1; i >= 0; i--) {
                    String line = lines[i];
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:INFO_ID_IPKINFO_TOTAL_ODO|0x00100700).*?(?:(?:funValue|funcValue)\\((?:0x)?([0-9a-fA-F]+)\\)|[:=]\\s*([0-9.]+))", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(line);
                    if (m.find()) {
                        String hexStr = m.group(1);
                        String decStr = m.group(2);
                        double odo = 0.0;
                        if (hexStr != null && !hexStr.isEmpty()) {
                            long raw = Long.parseLong(hexStr, 16);
                            odo = raw / 10.0;
                        } else if (decStr != null && !decStr.isEmpty()) {
                            odo = Double.parseDouble(decStr);
                        }
                        if (odo > 0 && odo < 2000000) {
                            return Math.round(odo * 10.0) / 10.0;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "fetchLatestOdoFromLogcat error: " + t.getMessage());
        }
        return -1.0;
    }

    /**
     * 主动从 logcat 缓存中极速反查最近一次打印的仪表油位报文 (点火开机瞬态回溯，杜绝白等慢广播)
     */
    public static int fetchLatestFuelFromLogcat() {
        try {
            String out = PrivilegedExec.executeShell("logcat -d -v time | grep -iE 'INFO_ID_REMAINING_OIL|RemainingOil|0x11600407|mModelFuel' | tail -n 5");
            if (out != null && !out.isEmpty()) {
                String[] lines = out.split("\n");
                for (int i = lines.length - 1; i >= 0; i--) {
                    String line = lines[i];
                    // 1. 匹配 SensorModule 格式 (funValue / funcValue / hex)
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:INFO_ID_REMAINING_OIL|RemainingOil|remaining_oil|0x11600407).*?(?:(?:funValue|funcValue)\\((?:0x)?([0-9a-fA-F]+)\\)|[:=]\\s*([0-9.]+))", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(line);
                    if (m.find()) {
                        String hexStr = m.group(1);
                        String decStr = m.group(2);
                        int val = -1;
                        if (hexStr != null && !hexStr.isEmpty()) {
                            val = (int) Long.parseLong(hexStr, 16);
                        } else if (decStr != null && !decStr.isEmpty()) {
                            val = (int) Double.parseDouble(decStr);
                        }
                        // 熄火断电时传感器离线常发 0 值，过滤无效 0 避免跳动
                        if (val > 0 && val <= 100) return val;
                        if (val > 100 && val <= 1000) return Math.min(100, val / 10);
                    }
                    // 2. 匹配 ecarx_core_server mModelFuel 格式
                    if (line.contains("mModelFuel")) {
                        int eqIdx = line.indexOf("=", line.indexOf("mModelFuel"));
                        if (eqIdx != -1) {
                            String sub = line.substring(eqIdx + 1).trim();
                            StringBuilder num = new StringBuilder();
                            for (int j = 0; j < sub.length(); j++) {
                                char c = sub.charAt(j);
                                if (Character.isDigit(c)) num.append(c);
                                else if (num.length() > 0) break;
                            }
                            if (num.length() > 0) {
                                int v = Integer.parseInt(num.toString());
                                if (v > 0 && v <= 100) return v;
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "fetchLatestFuelFromLogcat error: " + t.getMessage());
        }
        return -1;
    }

    /**
     * 保存燃油配置
     *
     * 两路存储（内部私有 + 外部共享）至少一路真正落盘成功才算成功；
     * 两路全失败必须返回 false，让调用方中止，而不是照样报「已持久化」。
     */
    public static boolean saveConfig(Context context, JSONObject config) {
        synchronized (LOCK) {
            try {
                if (config == null) return false;
                // 车牌防抹除核心防护：若传入的车牌非空，触发多重固化；若传入为空但本地已有车牌，强制回填防护
                String p = config.optString("plate_number", "").trim();
                if (!p.isEmpty()) {
                    setPlateNumber(context, p);
                } else {
                    String reliable = getPlateNumber(context);
                    if (!reliable.isEmpty()) {
                        config.put("plate_number", reliable);
                    }
                }
                String payload = config.toString(2);
                boolean anyOk = false;
                StringBuilder failReason = new StringBuilder();

                // 1. 同步写入内部私有存储 (绝无权限问题，开机即读)
                try {
                    File internalDir = getInternalFuelDir(context);
                    if (internalDir == null) {
                        failReason.append("内部目录不可用；");
                    } else {
                        writeFileContent(new File(internalDir, FILE_CONFIG), payload);
                        anyOk = true;
                    }
                } catch (Throwable t) {
                    failReason.append("内部存储写入失败: ").append(t.getMessage()).append("；");
                }

                // 2. 同步写入外部共享存储
                try {
                    File configFile = fuelFile(FILE_CONFIG);
                    if (configFile == null) {
                        failReason.append("外部目录不可用；");
                    } else {
                        writeFileContent(configFile, payload);
                        anyOk = true;
                    }
                } catch (Throwable t) {
                    failReason.append("外部存储写入失败: ").append(t.getMessage()).append("；");
                }

                if (!anyOk) {
                    Log.e(TAG, "保存 fuel_config.json 失败（两路存储均未落盘）: " + failReason);
                    return false;
                }
                AppLogger.i("行程油耗", "已持久化更新 fuel_config.json 至多重存储");
                return true;
            } catch (Throwable t) {
                Log.e(TAG, "保存 fuel_config.json 失败: " + t.getMessage());
                return false;
            }
        }
    }

    /**
     * 台账文件是否损坏（供写入链路在动手术前先判断，绝不把「坏了」当成「空的」）
     */
    private static boolean isRecordsCorrupted() {
        File recordsFile = fuelFile(FILE_RECORDS);
        if (recordsFile == null || !recordsFile.exists() || recordsFile.length() == 0) return false;
        try {
            new JSONArray(readFileContent(recordsFile));
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 获取所有加油历史记录 (降序排列，最新记录排最前)
     *
     * 「文件不存在」与「文件存在但解析失败」必须分开：前者是真空账本，
     * 后者是数据已经坏了 —— 那种情况下任何写入都会把仅存的原始内容彻底覆盖，
     * 所以这里会把损坏状态记下来，供所有写入入口中止并报错。
     */
    public static JSONArray getRecords(Context context) {
        synchronized (LOCK) {
            File recordsFile = fuelFile(FILE_RECORDS);
            if (recordsFile != null && recordsFile.exists() && recordsFile.length() > 0) {
                try {
                    String content = readFileContent(recordsFile);
                    JSONArray arr = new JSONArray(content);
                    if (migrateReviewNotes(arr)) {
                        // 旧版本把「待核对」写进备注，车主核对保存后文案永远不消失。
                        // 这里一次性迁移成独立标记 needs_review，备注只留干净标签。
                        if (!saveRecordsInternal(arr)) {
                            Log.w(TAG, "备注迁移回写失败，下次读取会再迁移一次（幂等，不丢数据）");
                        }
                    }
                    return arr;
                } catch (Throwable t) {
                    Log.e(TAG, "读取 fuel_records.json 失败，台账文件可能已损坏: " + t.getMessage());
                }
            }
            return new JSONArray();
        }
    }

    /**
     * 旧台账「待核对」文案迁移：备注里的核对提示 → 独立 needs_review 标记。
     * 返回 true 表示有改动、需要回写。
     */
    private static boolean migrateReviewNotes(JSONArray arr) {
        boolean changed = false;
        try {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null) continue;
                String note = r.optString("note", "");
                boolean hasPendingText = note.contains("待车主核对") || note.contains("待核对");
                boolean verified = r.optBoolean("verified", false);
                if (!hasPendingText) continue;
                String cleaned = note.replace("【智能感知自动记账·待车主核对】", "⚡自动记账")
                        .replace("待车主核对", "")
                        .replace("待核对", "")
                        .replace("【】", "")
                        .trim();
                if (cleaned.isEmpty()) cleaned = "⚡自动记账";
                r.put("note", cleaned);
                r.put("needs_review", !verified);
                changed = true;
            }
        } catch (Throwable ignored) {}
        return changed;
    }

    /**
     * 保存所有记录
     */
    private static boolean saveRecordsInternal(JSONArray records) {
        try {
            File recordsFile = fuelFile(FILE_RECORDS);
            if (recordsFile == null) {
                Log.e(TAG, "持久化 fuel_records.json 失败：外部燃油目录不可用");
                return false;
            }
            writeFileContent(recordsFile, records.toString(2));
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "持久化 fuel_records.json 失败: " + t.getMessage());
            return false;
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    //  加油台账 导出 / 导入 / 扫描（车主 2026-11-11 要求）
    //
    //  背景：记油页原本有「清空全部记录」按钮，车主指出加油记录全是逐条
    //  手动添加的，误触全删不可恢复、损失远大于便利，要求移除。但移除后
    //  用户就没有任何「把台账带走 / 留底」的办法了 —— 而本地只保留最近
    //  120 条（MAX_LOCAL_RECORDS），超出自动归档进 yearly_archives。
    //  所以把那个位置改成「导出备份 + 导入恢复」，从「危险按钮」变成
    //  「资产按钮」，这才是用户真正需要的。
    //
    //  设计取向（车主确认 A/A/A）：
    //   ① 导入采用整体替换，且替换前强制自动导出当前数据做保险
    //   ② 文件落 /sdcard/Download/，与语音包同一套路，能手机快传 / U 盘拷走
    //   ③ 纯明文 JSON 不加密、不加封，用户自己能用记事本或 Excel 打开看；
    //      数据里本就无车牌号 / 手机号 / VIN，加密反而让用户失去长期可读性
    // ═══════════════════════════════════════════════════════════════════

    /** 备份文件命名前缀，扫描时据此识别，避免误把别的 json 当台账 */
    private static final String BACKUP_PREFIX = "Geely2022_加油台账_";
    // 【兼容】改名前的导出备份（GeelyPilot_加油台账_*.json）继续可识别，
    // 车主此前导出的台账文件不至于变成「不是有效备份」而打不开；新导出一律用新前缀。
    private static final String LEGACY_BACKUP_PREFIX = "GeelyPilot_加油台账_";

    /** 是否为台账备份文件名（新前缀或改名前的旧前缀都认） */
    private static boolean isBackupName(String n) {
        if (n == null || !n.endsWith(".json")) return false;
        return n.startsWith(BACKUP_PREFIX) || n.startsWith(LEGACY_BACKUP_PREFIX);
    }
    /** 备份格式版本，日后字段结构若有调整靠它做兼容判断 */
    private static final int BACKUP_FORMAT_VERSION = 1;

    /** 备份文件落地目录：/sdcard/Download/（与语音包同心智模型，用户好找） */
    private static File getBackupDir() {
        File dir = new File(Environment.getExternalStorageDirectory(), "Download");
        if (!dir.exists() && !dir.mkdirs()) {
            Log.e(TAG, "备份目录创建失败: " + dir.getAbsolutePath());
            return null;
        }
        return dir;
    }

    /**
     * 导出一份完整台账备份到 Download 目录。
     *
     * 备份内容刻意做成「完整状态快照」而不是增量：流水 + 参数配置（内含
     * yearly_archives 往年归档与 monthly_bases 月度校准基底）。导入时整体
     * 替换即可，不会出现新旧数据混在一起、还要逐条核对的情况。
     *
     * @return {"ok":true,"file":"文件名","path":"绝对路径","records":N,"size":"12.3 KB"}
     */
    public static String exportBackup(Context context) {
        JSONObject ret = new JSONObject();
        synchronized (LOCK) {
            try {
                JSONObject root = new JSONObject();
                root.put("format", "Geely2022FuelBackup");
                root.put("format_version", BACKUP_FORMAT_VERSION);
                root.put("exported_at", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));

                JSONObject config = getConfig(context);
                JSONArray records = getRecords(context);
                // 归档与校准基底都在 config 里，一并带走才算完整家底
                root.put("config", config != null ? config : new JSONObject());
                root.put("records", records != null ? records : new JSONArray());
                root.put("record_count", records != null ? records.length() : 0);

                String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                String fileName = BACKUP_PREFIX + stamp + ".json";
                File backupDir = getBackupDir();
                if (backupDir == null) {
                    ret.put("ok", false);
                    ret.put("msg", "Download 目录不可用，请检查存储空间");
                    return ret.toString();
                }
                File out = new File(backupDir, fileName);
                writeFileContent(out, root.toString(2));

                if (!out.exists() || out.length() <= 0) {
                    ret.put("ok", false);
                    ret.put("msg", "写入 Download 失败，请检查存储空间");
                    return ret.toString();
                }
                // 导出后必须回读校验：写了一半被截断的文件绝不能报「导出成功」，
                // 否则车主拿到的正是一份导不回来的假备份。
                try {
                    JSONObject verify = new JSONObject(readFileContent(out));
                    JSONArray verifyRecords = verify.optJSONArray("records");
                    int expectCount = root.optInt("record_count", -1);
                    if (verifyRecords == null || verifyRecords.length() != expectCount) {
                        ret.put("ok", false);
                        ret.put("msg", "导出文件回读校验不通过，已作废，请重试");
                        return ret.toString();
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "导出备份回读校验失败: " + t.getMessage());
                    ret.put("ok", false);
                    ret.put("msg", "导出文件回读校验失败，已作废，请重试");
                    return ret.toString();
                }
                AppLogger.i("行程油耗", "台账已导出备份: " + fileName
                        + " (" + root.optInt("record_count") + " 笔)");
                ret.put("ok", true);
                ret.put("file", fileName);
                ret.put("path", out.getAbsolutePath());
                ret.put("records", root.optInt("record_count"));
                ret.put("size", String.format(Locale.US, "%.1f KB", out.length() / 1024.0));
                return ret.toString();
            } catch (Throwable t) {
                Log.e(TAG, "exportBackup 失败: " + t.getMessage());
                try {
                    ret.put("ok", false);
                    ret.put("msg", "导出失败: " + t.getMessage());
                } catch (Throwable ignored) {}
                return ret.toString();
            }
        }
    }

    /**
     * 扫描 Download 目录下所有台账备份，按时间倒序（最新在最前）。
     *
     * @return {"ok":true,"list":[{"name":..,"size":"12.3 KB","time":..,"records":N}]}
     */
    public static String scanBackups() {
        JSONObject ret = new JSONObject();
        JSONArray list = new JSONArray();
        try {
            File dir = getBackupDir();
            File[] files = dir == null ? null : dir.listFiles();
            if (files != null) {
                // 先按文件名（含时间戳）倒序，最新备份排前面
                java.util.Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
                SimpleDateFormat df = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
                for (File f : files) {
                    if (!f.isFile()) continue;
                    String n = f.getName();
                    if (!isBackupName(n)) continue;
                    JSONObject o = new JSONObject();
                    o.put("name", n);
                    o.put("size", String.format(Locale.US, "%.1f KB", f.length() / 1024.0));
                    o.put("time", df.format(new Date(f.lastModified())));
                    // 顺手读出笔数，让用户在列表上就能认出哪份是哪份
                    o.put("records", peekBackupRecordCount(f));
                    list.put(o);
                }
            }
            ret.put("ok", true);
            ret.put("list", list);
            ret.put("dir", "/sdcard/Download/");
            return ret.toString();
        } catch (Throwable t) {
            Log.e(TAG, "scanBackups 失败: " + t.getMessage());
            try {
                ret.put("ok", false);
                ret.put("list", list);
                ret.put("msg", t.getMessage());
            } catch (Throwable ignored) {}
            return ret.toString();
        }
    }

    /**
     * 轻量读一眼备份里的笔数，只解析外层字段，不整份反序列化。
     *
     * @return 笔数；-1 表示文件损坏（与「真的是空备份」严格区分，界面据此提示「文件损坏」）
     */
    private static int peekBackupRecordCount(File f) {
        try {
            String txt = readFileContent(f);
            if (txt == null || txt.isEmpty()) return -1;
            JSONObject o = new JSONObject(txt);
            int c = o.optInt("record_count", -1);
            if (c >= 0) return c;
            JSONArray arr = o.optJSONArray("records");
            return arr != null ? arr.length() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 导入备份的流水逐条 schema 白名单校验。
     *
     * @return null 表示全部合规；否则返回给车主看的第一条违规原因
     */
    private static String validateImportedRecords(JSONArray records) {
        java.util.Set<Long> seenIds = new java.util.HashSet<>();
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        sdf.setLenient(false);
        for (int i = 0; i < records.length(); i++) {
            Object raw = records.opt(i);
            if (!(raw instanceof JSONObject)) {
                return "第 " + (i + 1) + " 笔不是有效的记录对象";
            }
            JSONObject r = (JSONObject) raw;
            long id = r.optLong("id", 0);
            if (id <= 0) {
                return "第 " + (i + 1) + " 笔缺少有效的编号";
            }
            if (!seenIds.add(id)) {
                return "第 " + (i + 1) + " 笔编号重复";
            }
            String date = r.optString("date", "");
            if (date.isEmpty()) {
                return "第 " + (i + 1) + " 笔缺少加油时间";
            }
            try {
                if (sdf.parse(date) == null) {
                    return "第 " + (i + 1) + " 笔的加油时间格式不对";
                }
            } catch (Throwable t) {
                return "第 " + (i + 1) + " 笔的加油时间格式不对";
            }
            if (!isSaneNumber(r, "liters", 0.0, 500.0)) {
                return "第 " + (i + 1) + " 笔的加油升数不合理";
            }
            if (!isSaneNumber(r, "actual_paid", 0.0, 100000.0)) {
                return "第 " + (i + 1) + " 笔的加油金额不合理";
            }
        }
        return null;
    }

    /** 字段存在时必须是有限数值且落在 [min, max] 区间内；不存在视为 0 放行 */
    private static boolean isSaneNumber(JSONObject o, String key, double min, double max) {
        if (!o.has(key) || o.isNull(key)) return true;
        Object v = o.opt(key);
        if (!(v instanceof Number)) return false;
        double d = ((Number) v).doubleValue();
        if (Double.isNaN(d) || Double.isInfinite(d)) return false;
        return d >= min && d <= max;
    }

    /**
     * 导入备份的 config 结构校验（重点是归档与校准基底，结构坏了统计页会崩）
     *
     * @return null 表示合规；否则返回给车主看的原因
     */
    private static String validateImportedConfig(JSONObject config) {
        if (config == null) return null;
        Object basesRaw = config.opt("monthly_bases");
        if (basesRaw != null && !config.isNull("monthly_bases")) {
            if (!(basesRaw instanceof JSONObject)) return "月度校准基底结构不对";
            JSONObject bases = (JSONObject) basesRaw;
            java.util.Iterator<String> it = bases.keys();
            while (it.hasNext()) {
                String mKey = it.next();
                Object b = bases.opt(mKey);
                if (!(b instanceof JSONObject)) return "月度校准基底「" + mKey + "」结构不对";
                if (!isSaneNumber((JSONObject) b, "base_paid", -1000000.0, 1000000.0)
                        || !isSaneNumber((JSONObject) b, "base_liters", -1000000.0, 1000000.0)) {
                    return "月度校准基底「" + mKey + "」的金额或升数不合理";
                }
            }
        }
        Object archivesRaw = config.opt("yearly_archives");
        if (archivesRaw != null && !config.isNull("yearly_archives")) {
            if (!(archivesRaw instanceof JSONObject)) return "年度归档结构不对";
            JSONObject archives = (JSONObject) archivesRaw;
            java.util.Iterator<String> it = archives.keys();
            while (it.hasNext()) {
                String y = it.next();
                Object a = archives.opt(y);
                if (!(a instanceof JSONObject)) return "年度归档「" + y + "」结构不对";
                if (!isSaneNumber((JSONObject) a, "total_paid", 0.0, 10000000.0)
                        || !isSaneNumber((JSONObject) a, "total_liters", 0.0, 1000000.0)) {
                    return "年度归档「" + y + "」的金额或升数不合理";
                }
            }
        }
        if (!isSaneNumber(config, "tank_capacity", 1.0, 300.0)) {
            return "油箱容积不合理";
        }
        return null;
    }

    /**
     * 从备份文件恢复台账（整体替换，车主确认方案 A）。
     *
     * 安全设计：替换前**强制**把当前数据自动导出成一个 rescure 备份，
     * 万一导错了文件、或导入后发现不对，还能在 Download 里找回上一份。
     * 这一步失败就整体中止，绝不出现「旧的already被清、新的还没写进去」的空窗。
     *
     * @return {"ok":true,"records":N,"safety":"保险备份名"}
     */
    public static String importBackup(Context context, String fileName) {
        JSONObject ret = new JSONObject();
        synchronized (LOCK) {
            File backupFile = null;
            try {
                if (fileName == null || fileName.trim().isEmpty()) {
                    ret.put("ok", false);
                    ret.put("msg", "未指定备份文件");
                    return ret.toString();
                }
                // 防目录穿越：只认 Download 目录下的普通文件名
                String safeName = new File(fileName).getName();
                if (!isBackupName(safeName)) {
                    ret.put("ok", false);
                    ret.put("msg", "不是有效的台账备份文件");
                    return ret.toString();
                }
                File backupDir = getBackupDir();
                if (backupDir == null) {
                    ret.put("ok", false);
                    ret.put("msg", "Download 目录不可用，请检查存储空间");
                    return ret.toString();
                }
                backupFile = new File(backupDir, safeName);
                if (!backupFile.exists() || !backupFile.isFile()) {
                    ret.put("ok", false);
                    ret.put("msg", "备份文件不存在，请重新扫描");
                    return ret.toString();
                }

                String txt = readFileContent(backupFile);
                if (txt == null || txt.trim().isEmpty()) {
                    ret.put("ok", false);
                    ret.put("msg", "备份文件是空的，无法导入");
                    return ret.toString();
                }
                JSONObject root = new JSONObject(txt);

                // 格式校验：宁可拒绝，也不能把别的 json 当台账写进去把数据搞坏
                if (!"Geely2022FuelBackup".equals(root.optString("format", ""))) {
                    ret.put("ok", false);
                    ret.put("msg", "这不是加油台账备份文件");
                    return ret.toString();
                }
                int ver = root.optInt("format_version", 0);
                if (ver > BACKUP_FORMAT_VERSION) {
                    ret.put("ok", false);
                    ret.put("msg", "备份来自更新版本的助手（v" + ver + "），请先升级后再导入");
                    return ret.toString();
                }
                JSONArray inRecords = root.optJSONArray("records");
                JSONObject inConfig = root.optJSONObject("config");
                if (inRecords == null) {
                    ret.put("ok", false);
                    ret.put("msg", "备份里没有加油流水数据");
                    return ret.toString();
                }
                // 逐条 schema 白名单校验：手改过的或别的 json 改个 format 字段绝不能放进来，
                // 否则统计页会出现负数、巨额金额甚至 NaN。
                String badReason = validateImportedRecords(inRecords);
                if (badReason != null) {
                    ret.put("ok", false);
                    ret.put("msg", "备份内容有问题，已拒绝导入：" + badReason);
                    return ret.toString();
                }
                int declaredCount = root.optInt("record_count", -1);
                if (declaredCount >= 0 && declaredCount != inRecords.length()) {
                    ret.put("ok", false);
                    ret.put("msg", "备份声称有 " + declaredCount + " 笔但实际是 " + inRecords.length() + " 笔，文件可能被改过，已拒绝导入");
                    return ret.toString();
                }
                String badConfig = validateImportedConfig(inConfig);
                if (badConfig != null) {
                    ret.put("ok", false);
                    ret.put("msg", "备份里的参数配置有问题，已拒绝导入：" + badConfig);
                    return ret.toString();
                }

                // ① 先做保险备份（失败即中止，不留空窗）
                String safetyName = "";
                try {
                    JSONObject safety = new JSONObject(exportBackup(context));
                    if (!safety.optBoolean("ok", false)) {
                        ret.put("ok", false);
                        ret.put("msg", "无法生成导入前保险备份，已中止导入（当前数据完好未动）");
                        return ret.toString();
                    }
                    safetyName = safety.optString("file", "");
                } catch (Throwable t) {
                    ret.put("ok", false);
                    ret.put("msg", "生成保险备份异常，已中止导入（当前数据完好未动）");
                    return ret.toString();
                }

                // ② 整体替换：先写流水，再写配置（config 内含归档与校准基底）
                JSONArray prevRecords = getRecords(context);
                if (!saveRecordsInternal(inRecords)) {
                    ret.put("ok", false);
                    ret.put("msg", "写入流水失败，当前数据未变，请重试");
                    return ret.toString();
                }
                if (inConfig != null) {
                    // 配置写失败必须回滚流水：否则流水是新的、归档基底还是旧的，
                    // 统计页就出现「流水与年度归档对不上」的分裂状态。
                    if (!saveConfig(context, inConfig)) {
                        Log.e(TAG, "导入时写配置失败，回滚流水到导入前状态");
                        if (!saveRecordsInternal(prevRecords)) {
                            Log.e(TAG, "导入回滚流水失败，当前台账可能不完整，请用保险备份恢复");
                        }
                        ret.put("ok", false);
                        ret.put("msg", "写入参数配置失败，已回滚到导入前状态，请重试");
                        return ret.toString();
                    }
                }

                AppLogger.i("行程油耗", "台账已从备份导入: " + safeName
                        + " (" + inRecords.length() + " 笔)，导入前保险备份: " + safetyName);
                ret.put("ok", true);
                ret.put("records", inRecords.length());
                ret.put("safety", safetyName);
                return ret.toString();
            } catch (Throwable t) {
                Log.e(TAG, "importBackup 失败: " + t.getMessage());
                try {
                    ret.put("ok", false);
                    ret.put("msg", "导入失败: " + t.getMessage());
                } catch (Throwable ignored) {}
                return ret.toString();
            }
        }
    }

    /**
     * 将溢出淘汰的记录归档至月度历史基底 (防止超限滚动导致月度总额缩水)
     *
     * @return true 表示基底已真正落盘；false 表示归档失败，调用方必须中止本次新增，
     *         否则那笔旧记录会「从流水里消失、也没进基底」，等于静默丢钱。
     */
    public static boolean archiveToMonthlyBase(Context context, String monthKey, double paid, double liters) {
        synchronized (LOCK) {
            try {
                JSONObject cfg = getConfig(context);
                JSONObject bases = cfg.optJSONObject("monthly_bases");
                if (bases == null) bases = new JSONObject();
                JSONObject mBase = bases.optJSONObject(monthKey);
                if (mBase == null) mBase = new JSONObject();
                // 金额以「分」、升数以「毫升」整数累加，避免逐年浮点漂移
                long paidCents = mBase.optLong("base_paid_cents", Math.round(mBase.optDouble("base_paid", 0.0) * 100.0))
                        + Math.round(paid * 100.0);
                long litersMl = mBase.optLong("base_liters_ml", Math.round(mBase.optDouble("base_liters", 0.0) * 1000.0))
                        + Math.round(liters * 1000.0);
                mBase.put("base_paid_cents", paidCents);
                mBase.put("base_liters_ml", litersMl);
                mBase.put("base_paid", paidCents / 100.0);
                mBase.put("base_liters", Math.round(litersMl / 100.0) / 10.0);
                mBase.put("base_count", mBase.optInt("base_count", 0) + 1);
                bases.put(monthKey, mBase);
                cfg.put("monthly_bases", bases);
                if (!saveConfig(context, cfg)) {
                    Log.e(TAG, "归档月度基底失败（配置未落盘）: " + monthKey);
                    return false;
                }
                return true;
            } catch (Throwable t) {
                Log.e(TAG, "归档月度基底异常: " + t.getMessage());
                return false;
            }
        }
    }

    /**
     * 新增一条加油记录 (自动执行 MAX_LOCAL_RECORDS = 120 轻量化滑动窗口滚动淘汰，多余的最旧记录自动固化至月度基底)
     *
     * 写入顺序刻意做成「先流水、后基底」：流水落盘失败就整笔中止，基底还没动过；
     * 反过来先固化基底再写流水，一旦流水写失败，同一笔加油会被基底和流水各记一次，金额翻倍。
     * 流水写成功后若基底固化失败，则把刚写入的流水回滚回原样，绝不留下半笔账。
     */
    public static boolean addRecord(Context context, JSONObject record) {
        synchronized (LOCK) {
            try {
                // 台账文件已损坏时一律中止：此刻写任何东西都会把仅存的原始内容彻底覆盖
                if (isRecordsCorrupted()) {
                    Log.e(TAG, "台账文件已损坏，拒绝新增记录以免覆盖历史数据");
                    return false;
                }
                if (!record.has("id") || record.optLong("id", 0) <= 0) {
                    record.put("id", System.currentTimeMillis());
                }
                if (!record.has("date")) {
                    SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());
                    record.put("date", sdf.format(new Date()));
                }
                // 手填记录也自动带上当时油位，让「油位差值法」同样能作用于手工记账
                // 加完油后的当前油位即 fuel_after；fuel_before 用「当前油位 − 本次升数」反推。
                if (!record.has("fuel_after") || record.optDouble("fuel_after", 0.0) <= 0) {
                    double nowOil = app.onepve.geely2022.services.VehicleAutomationService.currentRemainingOilLiters;
                    if (nowOil > 0.5 && nowOil <= 80.0) {
                        record.put("fuel_after", Math.round(nowOil * 10.0) / 10.0);
                        if (!record.has("fuel_before") || record.optDouble("fuel_before", 0.0) <= 0) {
                            double estBefore = nowOil - record.optDouble("liters", 0.0);
                            if (estBefore > 0) record.put("fuel_before", Math.round(estBefore * 10.0) / 10.0);
                        }
                    }
                }
                JSONArray current = getRecords(context);
                JSONArray updated = new JSONArray();
                // 被滑动窗口挤出去的旧记录，先攒着，等流水真正落盘后再固化进基底
                java.util.List<JSONObject> overflow = new java.util.ArrayList<>();
                // 新记录插在最前
                updated.put(record);
                for (int i = 0; i < current.length(); i++) {
                    JSONObject item = current.getJSONObject(i);
                    // 车机本地滑动窗口截断淘汰：保留最新 120 条，多余的最旧记录自动固化到月度历史基底
                    if (updated.length() >= MAX_LOCAL_RECORDS) {
                        overflow.add(item);
                    } else {
                        updated.put(item);
                    }
                }
                // ① 先写流水：失败即整笔中止，基底分文未动
                if (!saveRecordsInternal(updated)) {
                    Log.e(TAG, "写入加油流水失败，本次记账已中止，历史数据未被改动");
                    return false;
                }
                // ② 再固化淘汰记录：失败则把流水回滚，避免旧记录既不在流水也没进基底
                for (JSONObject item : overflow) {
                    String d = item.optString("date", "");
                    String mKey = d.length() >= 7 ? d.substring(0, 7) : "近期";
                    if (!archiveToMonthlyBase(context, mKey, item.optDouble("actual_paid", 0.0), item.optDouble("liters", 0.0))) {
                        Log.e(TAG, "淘汰记录归档失败，已回滚本次记账，原台账保持不变");
                        saveRecordsInternal(current);
                        return false;
                    }
                }
                AppLogger.i("行程油耗", "成功记录一笔加油台账: " + record.optDouble("liters") + "L (¥" + record.optDouble("actual_paid") + ")，当前本地保留: " + updated.length() + "/" + MAX_LOCAL_RECORDS);
                return true;
            } catch (Throwable t) {
                Log.e(TAG, "新增加油台账失败: " + t.getMessage());
                return false;
            }
        }
    }

    /**
     * 更新修改一条加油记录
     */
    public static boolean updateRecord(Context context, JSONObject updatedRecord) {
        synchronized (LOCK) {
            try {
                long targetId = updatedRecord.optLong("id", 0);
                if (targetId <= 0) return false;
                if (isRecordsCorrupted()) {
                    Log.e(TAG, "台账文件已损坏，拒绝修改记录以免覆盖历史数据");
                    return false;
                }

                JSONArray current = getRecords(context);
                JSONArray updated = new JSONArray();
                boolean found = false;

                for (int i = 0; i < current.length(); i++) {
                    JSONObject item = current.getJSONObject(i);
                    if (item.optLong("id", 0) == targetId) {
                        updated.put(updatedRecord);
                        found = true;
                    } else {
                        updated.put(item);
                    }
                }
                if (!found) return false;
                boolean ok = saveRecordsInternal(updated);
                if (ok) {
                    AppLogger.i("行程油耗", "成功编辑修改加油台账: ID=" + targetId);
                }
                return ok;
            } catch (Throwable t) {
                Log.e(TAG, "更新加油台账失败: " + t.getMessage());
                return false;
            }
        }
    }

    /**
     * 删除指定 ID 的加油记录
     */
    public static boolean deleteRecord(Context context, long recordId) {
        synchronized (LOCK) {
            try {
                if (isRecordsCorrupted()) {
                    Log.e(TAG, "台账文件已损坏，拒绝删除记录以免覆盖历史数据");
                    return false;
                }
                JSONArray current = getRecords(context);
                JSONArray updated = new JSONArray();
                boolean found = false;

                for (int i = 0; i < current.length(); i++) {
                    JSONObject item = current.getJSONObject(i);
                    if (item.optLong("id", 0) == recordId) {
                        found = true;
                    } else {
                        updated.put(item);
                    }
                }
                if (!found) return false;
                boolean ok = saveRecordsInternal(updated);
                if (ok) {
                    AppLogger.i("行程油耗", "已删除加油记录: ID=" + recordId);
                }
                return ok;
            } catch (Throwable t) {
                Log.e(TAG, "删除加油记录失败: " + t.getMessage());
                return false;
            }
        }
    }

    /**
     * 清空指定月份的加油流水记录及对应月度基底
     */
    public static boolean clearMonthlyRecords(Context context, String month) {
        if (month == null || month.trim().isEmpty()) {
            return false;
        }
        synchronized (LOCK) {
            try {
                JSONArray current = getRecords(context);
                JSONArray updated = new JSONArray();
                int removedCount = 0;
                for (int i = 0; i < current.length(); i++) {
                    JSONObject item = current.getJSONObject(i);
                    String d = item.optString("date", "");
                    if (d.startsWith(month)) {
                        removedCount++;
                    } else {
                        updated.put(item);
                    }
                }
                // 清理 monthly_bases 中该月份的基底
                JSONObject cfg = getConfig(context);
                if (cfg.has("monthly_bases")) {
                    JSONObject bases = cfg.optJSONObject("monthly_bases");
                    if (bases != null && bases.has(month)) {
                        bases.remove(month);
                        // 基底清理失败就中止：否则流水清了、基底还留着，统计页会出现「没记录却有金额」
                        if (!saveConfig(context, cfg)) {
                            Log.e(TAG, "清理 " + month + " 月度基底失败，已中止清空，流水保持不变");
                            return false;
                        }
                    }
                }
                boolean ok = saveRecordsInternal(updated);
                if (ok) {
                    AppLogger.i("行程油耗", "已清空 " + month + " 月度台账流水，共移除 " + removedCount + " 笔记录");
                }
                return ok;
            } catch (Throwable t) {
                Log.e(TAG, "clearMonthlyRecords error: " + t.getMessage());
                return false;
            }
        }
    }

    /**
     * 清空指定年份的历史归档
     */
    public static boolean clearYearlyArchive(Context context, String year) {
        if (year == null || year.trim().isEmpty()) return false;
        synchronized (LOCK) {
            try {
                JSONObject cfg = getConfig(context);
                JSONObject archives = cfg.optJSONObject("yearly_archives");
                if (archives != null && archives.has(year)) {
                    archives.remove(year);
                    cfg.put("yearly_archives", archives);
                    if (!saveConfig(context, cfg)) {
                        Log.e(TAG, "清空【" + year + "】年度归档失败：配置未落盘，归档数据仍在");
                        return false;
                    }
                    AppLogger.i("行程油耗", "已清空【" + year + "】年度历史归档");
                    return true;
                }
                return false;
            } catch (Throwable t) {
                Log.e(TAG, "清空年度归档失败: " + t.getMessage());
                return false;
            }
        }
    }

    /**
     * 手动校对/修正指定月份的总金额与总升数
     */
    public static boolean saveMonthlyAdjustment(Context context, String month, double totalPaid, double totalLiters) {
        if (month == null || month.trim().isEmpty()) return false;
        synchronized (LOCK) {
            try {
                // 计算该月份在当前 records 中的流水小计
                JSONArray current = getRecords(context);
                double currentPaid = 0.0;
                double currentLiters = 0.0;
                for (int i = 0; i < current.length(); i++) {
                    JSONObject item = current.getJSONObject(i);
                    String d = item.optString("date", "");
                    if (d.startsWith(month)) {
                        currentPaid += item.optDouble("actual_paid", 0.0);
                        currentLiters += item.optDouble("liters", 0.0);
                    }
                }

                // 差额补入基底（允许为负：车主把总额改小了也必须真正生效，否则等于没保存）
                double diffPaid = Math.round((totalPaid - currentPaid) * 100.0) / 100.0;
                double diffLiters = Math.round((totalLiters - currentLiters) * 10.0) / 10.0;

                JSONObject cfg = getConfig(context);
                JSONObject bases = cfg.optJSONObject("monthly_bases");
                if (bases == null) bases = new JSONObject();
                JSONObject mBase = bases.optJSONObject(month);
                if (mBase == null) mBase = new JSONObject();

                mBase.put("base_paid", diffPaid);
                mBase.put("base_liters", diffLiters);
                // 校准直接改写基底，同步把整数累加口径也重算一遍，避免与旧口径打架
                mBase.put("base_paid_cents", Math.round(diffPaid * 100.0));
                mBase.put("base_liters_ml", Math.round(diffLiters * 1000.0));
                bases.put(month, mBase);
                cfg.put("monthly_bases", bases);
                if (!saveConfig(context, cfg)) {
                    Log.e(TAG, "月度校准保存失败：配置未落盘，校准未生效");
                    return false;
                }
                AppLogger.i("行程油耗", "已手动校准 " + month + " 月度总额为: ¥" + totalPaid + ", " + totalLiters + "L");
                return true;
            } catch (Throwable t) {
                Log.e(TAG, "saveMonthlyAdjustment error: " + t.getMessage());
                return false;
            }
        }
    }

    /**
     * 清空全部加油记录与月度基底
     */
    public static boolean clearRecords(Context context) {
        synchronized (LOCK) {
            try {
                // 基底清不掉就整体中止：流水空了基底还在，统计页会冒出「没记录却有金额」
                JSONObject cfg = getConfig(context);
                if (cfg.has("monthly_bases")) {
                    cfg.remove("monthly_bases");
                    if (!saveConfig(context, cfg)) {
                        Log.e(TAG, "清空月度基底失败，已中止清空，流水与基底均保持不变");
                        return false;
                    }
                }
            } catch (Throwable t) {
                Log.e(TAG, "清空月度基底异常，已中止清空: " + t.getMessage());
                return false;
            }
            boolean ok = saveRecordsInternal(new JSONArray());
            if (ok) {
                AppLogger.i("行程油耗", "已清空所有加油流水台账及历史基底");
            }
            return ok;
        }
    }

    /**
     * 油耗统计引擎：跳枪法 / 油位差值法 / 多次加油累计法（后两条不需要加满）
     */
    public static JSONObject calculateStats(JSONArray records) {
        JSONObject stats = new JSONObject();
        try {
            int len = records.length();
            // 金额按分、升数按毫升整数累加，避免长期浮点漂移（只在输出那一刻换算）
            long totalPaidCents = 0L;
            long totalOriginalCents = 0L;
            long totalSavedCents = 0L;
            long totalLitersMl = 0L;
            int fullCount = 0;

            for (int i = 0; i < len; i++) {
                JSONObject r = records.getJSONObject(i);
                double paid = r.optDouble("actual_paid", r.optDouble("amount", 0.0));
                double coupon = r.optDouble("coupon", 0.0);
                double l = r.optDouble("liters", 0.0);
                long paidCents = Math.round(paid * 100.0);
                long couponCents = Math.round(coupon * 100.0);
                totalPaidCents += paidCents;
                totalSavedCents += couponCents;
                totalOriginalCents += paidCents + couponCents;
                totalLitersMl += Math.round(l * 1000.0);
                if (r.optBoolean("is_full", false)) {
                    fullCount++;
                }
            }

            stats.put("total_records", len);
            stats.put("total_spend", totalPaidCents / 100.0);
            stats.put("total_original", totalOriginalCents / 100.0);
            stats.put("total_saved", totalSavedCents / 100.0);
            stats.put("total_liters", Math.round(totalLitersMl / 100.0) / 10.0);
            stats.put("full_count", fullCount);

            // ------------------- 油耗核算引擎（三条路径） -------------------
            // 说明：跳枪法要求「两次加满」，对「每次只加 200 元、从不加满」的车主完全失效，
            //      因此新增两条不依赖加满的算法，任一条出结果即可出账。
            java.util.List<JSONObject> sorted = new java.util.ArrayList<>();
            for (int i = 0; i < len; i++) {
                JSONObject r0 = records.getJSONObject(i);
                if (r0.optDouble("odo", 0.0) > 0) sorted.add(r0);
            }
            java.util.Collections.sort(sorted, (a, b) -> Double.compare(a.optDouble("odo", 0.0), b.optDouble("odo", 0.0)));

            boolean solved = false;

            // 【算法一】加满跳枪法：两次加满之间的里程差与期间加油量（能加满时最准）
            if (fullCount >= 2 && sorted.size() >= 2) {
                double sumWeightedConsumption = 0.0;
                double sumDistance = 0.0;
                double sumPaidInWindow = 0.0;
                int lastFullIdx = -1;
                for (int i = 0; i < sorted.size(); i++) {
                    JSONObject r = sorted.get(i);
                    if (r.optBoolean("is_full", false)) {
                        if (lastFullIdx != -1) {
                            double startOdo = sorted.get(lastFullIdx).optDouble("odo", 0.0);
                            double endOdo = r.optDouble("odo", 0.0);
                            double dist = endOdo - startOdo;
                            if (dist > 5.0) {
                                // 统计两区间之间的耗油量 (包含本次加满的加油量)
                                double consumedLiters = 0.0;
                                for (int k = lastFullIdx + 1; k <= i; k++) {
                                    consumedLiters += sorted.get(k).optDouble("liters", 0.0);
                                }
                                sumWeightedConsumption += consumedLiters * 100.0;
                                sumDistance += dist;
                                for (int k = lastFullIdx + 1; k <= i; k++) {
                                    JSONObject kr = sorted.get(k);
                                    sumPaidInWindow += kr.optDouble("actual_paid", kr.optDouble("amount", 0.0));
                                }
                            }
                        }
                        lastFullIdx = i;
                    }
                }
                if (sumDistance > 10.0) {
                    double avg = sumWeightedConsumption / sumDistance;
                    if (avg >= 2.0 && avg <= 25.0) {
                        solved = true;
                        stats.put("is_calculable", true);
                        stats.put("avg_consumption", Math.round(avg * 100.0) / 100.0);
                        stats.put("total_distance", Math.round(sumDistance * 10.0) / 10.0);
                        stats.put("cost_per_km", Math.round((sumPaidInWindow / sumDistance) * 100.0) / 100.0);
                        stats.put("calc_method", "jump_gun");
                        stats.put("status_desc", "两次加满实测（最准）");
                    }
                }
            }

            // 【算法二】油位差值法（不需要加满）
            //   上一笔加油后的油位 − 本次加油前的油位 = 这段路真实烧掉的油
            if (!solved) {
                double obWeighted = 0.0;
                double obDist = 0.0;
                double obPaid = 0.0;
                for (int i = 1; i < sorted.size(); i++) {
                    JSONObject prev = sorted.get(i - 1);
                    JSONObject cur = sorted.get(i);
                    double afterPrev = prev.optDouble("fuel_after", 0.0);
                    double beforeCur = cur.optDouble("fuel_before", 0.0);
                    double dist = cur.optDouble("odo", 0.0) - prev.optDouble("odo", 0.0);
                    if (afterPrev <= 0 || beforeCur <= 0) continue;
                    // 同一条记录里「加完油后的油位」必须高于「加油前油位」，否则是脏数据，整段跳过
                    if (cur.optDouble("fuel_after", 0.0) > 0
                            && cur.optDouble("fuel_after", 0.0) <= beforeCur) continue;
                    if (dist < 30.0 || dist > 2000.0) continue;
                    double burned = afterPrev - beforeCur;
                    if (burned <= 0.5 || burned > 80.0) continue;
                    double cons = burned / dist * 100.0;
                    if (cons < 2.0 || cons > 25.0) continue;
                    obWeighted += cons * dist;
                    obDist += dist;
                    obPaid += cur.optDouble("actual_paid", cur.optDouble("amount", 0.0));
                }
                if (obDist >= 100.0) {
                    double avg = obWeighted / obDist;
                    solved = true;
                    stats.put("is_calculable", true);
                    stats.put("avg_consumption", Math.round(avg * 100.0) / 100.0);
                    stats.put("total_distance", Math.round(obDist * 10.0) / 10.0);
                    stats.put("cost_per_km", Math.round((obPaid / obDist) * 100.0) / 100.0);
                    stats.put("calc_method", "oil_balance");
                    stats.put("status_desc", "油位差值实测（不用加满）");
                }
            }

            // 【算法三】多次加油累计法（不需要加满）
            //   跳过第一笔加油量，其余加油量累计 ÷ 首尾里程差；
            //   跑得越远，首尾油位差被摊得越薄，误差越小，日常加 200 元完全够用。
            if (!solved && sorted.size() >= 2) {
                double firstOdo = sorted.get(0).optDouble("odo", 0.0);
                double lastOdo = sorted.get(sorted.size() - 1).optDouble("odo", 0.0);
                double dist = lastOdo - firstOdo;
                double litersWindow = 0.0;
                double paidWindow = 0.0;
                int fills = 0;
                for (int i = 1; i < sorted.size(); i++) {
                    JSONObject r = sorted.get(i);
                    double l = r.optDouble("liters", 0.0);
                    if (l <= 0) continue;
                    litersWindow += l;
                    paidWindow += r.optDouble("actual_paid", r.optDouble("amount", 0.0));
                    fills++;
                }
                if (dist >= 150.0 && fills >= 1 && litersWindow > 0) {
                    double avg = litersWindow / dist * 100.0;
                    if (avg >= 2.0 && avg <= 25.0) {
                        solved = true;
                        stats.put("is_calculable", true);
                        stats.put("avg_consumption", Math.round(avg * 100.0) / 100.0);
                        stats.put("total_distance", Math.round(dist * 10.0) / 10.0);
                        stats.put("cost_per_km", Math.round((paidWindow / dist) * 100.0) / 100.0);
                        stats.put("calc_method", "cumulative");
                        stats.put("status_desc", "按 " + fills + " 次加油累计估算（不用加满）");
                    }
                }
            }

            if (!solved) {
                stats.put("is_calculable", false);
                stats.put("avg_consumption", 0.0);
                stats.put("cost_per_km", 0.0);
                stats.put("calc_method", "pending");
                if (len <= 0) {
                    stats.put("status_desc", "先记一笔加油");
                } else if (sorted.size() < 2) {
                    stats.put("status_desc", "再记 1 次加油就能估算（不用加满）");
                } else {
                    stats.put("status_desc", "再开一段路就能估算（不用加满）");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "统计油耗异常: " + t.getMessage());
        }
        return stats;
    }

    /**
     * 按月份聚合统计加油与花费清单 (包含本地明细与历史归档基底，车机零负担秒算)
     */
    public static JSONArray calculateMonthlyStats(Context context, JSONArray records) {
        JSONArray monthlyList = new JSONArray();
        try {
            JSONObject bases = null;
            if (context != null) {
                JSONObject cfg = getConfig(context);
                bases = cfg.optJSONObject("monthly_bases");
            }

            // 使用有序 Map 按月份逆序聚合 (最新月份排在前)
            java.util.Map<String, JSONObject> map = new java.util.LinkedHashMap<>();

            // 1. 先注入已归档/手动校准的月度基底
            if (bases != null) {
                java.util.Iterator<String> keys = bases.keys();
                while (keys.hasNext()) {
                    String mKey = keys.next();
                    JSONObject b = bases.optJSONObject(mKey);
                    if (b != null) {
                        JSONObject mObj = new JSONObject();
                        mObj.put("month", mKey);
                        mObj.put("count", b.optInt("base_count", 0));
                        long basePaidCents = b.optLong("base_paid_cents", Math.round(b.optDouble("base_paid", 0.0) * 100.0));
                        long baseLitersMl = b.optLong("base_liters_ml", Math.round(b.optDouble("base_liters", 0.0) * 1000.0));
                        mObj.put("paid_cents", basePaidCents);
                        mObj.put("liters_ml", baseLitersMl);
                        mObj.put("total_paid", basePaidCents / 100.0);
                        mObj.put("total_liters", Math.round(baseLitersMl / 100.0) / 10.0);
                        mObj.put("archived_count", b.optInt("base_count", 0));
                        map.put(mKey, mObj);
                    }
                }
            }

            // 2. 累加当前未淘汰的本地精细明细
            int len = records != null ? records.length() : 0;
            for (int i = 0; i < len; i++) {
                JSONObject r = records.getJSONObject(i);
                String dateStr = r.optString("date", "");
                String monthKey = "近期";
                if (dateStr.length() >= 7) {
                    monthKey = dateStr.substring(0, 7); // "2026-10"
                }

                JSONObject mObj = map.get(monthKey);
                if (mObj == null) {
                    mObj = new JSONObject();
                    mObj.put("month", monthKey);
                    mObj.put("count", 0);
                    mObj.put("total_paid", 0.0);
                    mObj.put("total_liters", 0.0);
                    map.put(monthKey, mObj);
                }

                int c = mObj.optInt("count", 0) + 1;
                double p = r.optDouble("actual_paid", r.optDouble("amount", 0.0));
                double coup = r.optDouble("coupon", 0.0);
                double l = r.optDouble("liters", 0.0);
                // 金额按分、升数按毫升整数累加，只在输出那一刻换算，避免长期浮点漂移
                long paidCents = mObj.optLong("paid_cents", Math.round(mObj.optDouble("total_paid", 0.0) * 100.0))
                        + Math.round(p * 100.0);
                long savedCents = mObj.optLong("saved_cents", Math.round(mObj.optDouble("total_saved", 0.0) * 100.0))
                        + Math.round(coup * 100.0);
                long originalCents = mObj.optLong("original_cents", Math.round(mObj.optDouble("total_original", 0.0) * 100.0))
                        + Math.round((p + coup) * 100.0);
                long litersMl = mObj.optLong("liters_ml", Math.round(mObj.optDouble("total_liters", 0.0) * 1000.0))
                        + Math.round(l * 1000.0);

                mObj.put("count", c);
                mObj.put("paid_cents", paidCents);
                mObj.put("saved_cents", savedCents);
                mObj.put("original_cents", originalCents);
                mObj.put("liters_ml", litersMl);
                mObj.put("total_paid", paidCents / 100.0);
                mObj.put("total_saved", savedCents / 100.0);
                mObj.put("total_original", originalCents / 100.0);
                mObj.put("total_liters", Math.round(litersMl / 100.0) / 10.0);
            }

            // 按月份降序排序 (最新月份排最前)
            java.util.List<java.util.Map.Entry<String, JSONObject>> entryList = new java.util.ArrayList<>(map.entrySet());
            java.util.Collections.sort(entryList, (a, b) -> b.getKey().compareTo(a.getKey()));

            for (java.util.Map.Entry<String, JSONObject> entry : entryList) {
                monthlyList.put(entry.getValue());
            }
        } catch (Throwable t) {
            Log.w(TAG, "聚合月度账单异常: " + t.getMessage());
        }
        return monthlyList;
    }

    public static JSONArray calculateMonthlyStats(JSONArray records) {
        return calculateMonthlyStats(null, records);
    }

    /**
     * 跨年自动归纳压缩：
     * 自动扫描并提取非当年的往年明细流水，将其卷叠压实为年度历史归档 (写入 fuel_config.json 的 yearly_archives)，
     * 同时从 fuel_records.json 中安全移除往年单笔小票，为本年度腾出完整的明细记录槽位。
     */
    public static void compactPastYears(Context context) {
        synchronized (LOCK) {
            try {
                String currentYear = new SimpleDateFormat("yyyy", Locale.getDefault()).format(new Date());
                File recordsFile = fuelFile(FILE_RECORDS);
                if (recordsFile == null || !recordsFile.exists() || recordsFile.length() == 0) return;

                String content = readFileContent(recordsFile);
                if (content == null || content.isEmpty()) return;
                JSONArray current = new JSONArray(content);
                if (current.length() == 0) return;

                boolean hasPastYearRecords = false;
                for (int i = 0; i < current.length(); i++) {
                    JSONObject r = current.optJSONObject(i);
                    if (r != null) {
                        String d = r.optString("date", "");
                        if (d.length() >= 4) {
                            String y = d.substring(0, 4);
                            if (y.compareTo(currentYear) < 0) {
                                hasPastYearRecords = true;
                                break;
                            }
                        }
                    }
                }

                if (!hasPastYearRecords) return;

                JSONObject cfg = getConfig(context);
                JSONObject yearlyArchives = cfg.optJSONObject("yearly_archives");
                if (yearlyArchives == null) yearlyArchives = new JSONObject();

                JSONArray keepRecords = new JSONArray();
                int archivedCount = 0;

                for (int i = 0; i < current.length(); i++) {
                    JSONObject r = current.optJSONObject(i);
                    if (r == null) continue;
                    String d = r.optString("date", "");
                    String y = d.length() >= 4 ? d.substring(0, 4) : currentYear;

                    if (y.compareTo(currentYear) < 0) {
                        // 属于往年记录，归入对应年份归档
                        JSONObject yArchive = yearlyArchives.optJSONObject(y);
                        if (yArchive == null) {
                            yArchive = new JSONObject();
                            yArchive.put("year", y);
                            yArchive.put("total_paid", 0.0);
                            yArchive.put("total_liters", 0.0);
                            yArchive.put("count", 0);
                            yArchive.put("full_count", 0);
                            yArchive.put("months", new JSONObject());
                        }

                        double paid = r.optDouble("actual_paid", r.optDouble("amount", 0.0));
                        double liters = r.optDouble("liters", 0.0);
                        double odo = r.optDouble("odo", 0.0);
                        boolean isFull = r.optBoolean("is_full", false);

                        // 金额按「分」、升数按「毫升」做整数累加，只在落盘那一刻换算回小数，
                        // 避免逐年滚雪球式的浮点舍入漂移（分/升级误差会被记录数放大）。
                        long paidCents = yArchive.optLong("total_paid_cents", Math.round(yArchive.optDouble("total_paid", 0.0) * 100.0))
                                + Math.round(paid * 100.0);
                        long litersMl = yArchive.optLong("total_liters_ml", Math.round(yArchive.optDouble("total_liters", 0.0) * 1000.0))
                                + Math.round(liters * 1000.0);
                        int cnt = yArchive.optInt("count", 0) + 1;
                        int fullCnt = yArchive.optInt("full_count", 0) + (isFull ? 1 : 0);

                        double minOdo = yArchive.optDouble("min_odo", -1.0);
                        double maxOdo = yArchive.optDouble("max_odo", -1.0);
                        if (odo > 0) {
                            if (minOdo <= 0 || odo < minOdo) minOdo = odo;
                            if (maxOdo <= 0 || odo > maxOdo) maxOdo = odo;
                        }

                        yArchive.put("total_paid_cents", paidCents);
                        yArchive.put("total_liters_ml", litersMl);
                        yArchive.put("total_paid", paidCents / 100.0);
                        yArchive.put("total_liters", Math.round(litersMl / 100.0) / 10.0);
                        yArchive.put("count", cnt);
                        yArchive.put("full_count", fullCnt);
                        if (minOdo > 0) yArchive.put("min_odo", minOdo);
                        if (maxOdo > 0) yArchive.put("max_odo", maxOdo);

                        // 按月份归纳
                        String monthKey = d.length() >= 7 ? d.substring(0, 7) : (y + "-01");
                        JSONObject months = yArchive.optJSONObject("months");
                        if (months == null) months = new JSONObject();
                        JSONObject mData = months.optJSONObject(monthKey);
                        if (mData == null) {
                            mData = new JSONObject();
                            mData.put("month", monthKey);
                            mData.put("paid_cents", 0L);
                            mData.put("liters_ml", 0L);
                            mData.put("paid", 0.0);
                            mData.put("liters", 0.0);
                            mData.put("count", 0);
                        }
                        long mPaidCents = mData.optLong("paid_cents", Math.round(mData.optDouble("paid", 0.0) * 100.0))
                                + Math.round(paid * 100.0);
                        long mLitersMl = mData.optLong("liters_ml", Math.round(mData.optDouble("liters", 0.0) * 1000.0))
                                + Math.round(liters * 1000.0);
                        mData.put("paid_cents", mPaidCents);
                        mData.put("liters_ml", mLitersMl);
                        mData.put("paid", mPaidCents / 100.0);
                        mData.put("liters", Math.round(mLitersMl / 100.0) / 10.0);
                        mData.put("count", mData.optInt("count", 0) + 1);
                        months.put(monthKey, mData);
                        yArchive.put("months", months);

                        yearlyArchives.put(y, yArchive);
                        archivedCount++;
                    } else {
                        keepRecords.put(r);
                    }
                }

                // 检查并合并 monthly_bases 中历史往年碎片
                if (cfg.has("monthly_bases")) {
                    JSONObject bases = cfg.optJSONObject("monthly_bases");
                    if (bases != null) {
                        java.util.List<String> toRemove = new java.util.ArrayList<>();
                        java.util.Iterator<String> it = bases.keys();
                        while (it.hasNext()) {
                            String mKey = it.next();
                            if (mKey.length() >= 4) {
                                String y = mKey.substring(0, 4);
                                if (y.compareTo(currentYear) < 0) {
                                    JSONObject b = bases.optJSONObject(mKey);
                                    if (b != null) {
                                        JSONObject yArchive = yearlyArchives.optJSONObject(y);
                                        if (yArchive == null) {
                                            yArchive = new JSONObject();
                                            yArchive.put("year", y);
                                            yArchive.put("total_paid", 0.0);
                                            yArchive.put("total_liters", 0.0);
                                            yArchive.put("count", 0);
                                            yArchive.put("full_count", 0);
                                            yArchive.put("months", new JSONObject());
                                        }
                                        double bPaid = b.optDouble("base_paid", 0.0);
                                        double bLit = b.optDouble("base_liters", 0.0);
                                        int bCnt = b.optInt("base_count", 0);

                                        long bPaidCents = yArchive.optLong("total_paid_cents", Math.round(yArchive.optDouble("total_paid", 0.0) * 100.0))
                                                + b.optLong("base_paid_cents", Math.round(bPaid * 100.0));
                                        long bLitersMl = yArchive.optLong("total_liters_ml", Math.round(yArchive.optDouble("total_liters", 0.0) * 1000.0))
                                                + b.optLong("base_liters_ml", Math.round(bLit * 1000.0));
                                        yArchive.put("total_paid_cents", bPaidCents);
                                        yArchive.put("total_liters_ml", bLitersMl);
                                        yArchive.put("total_paid", bPaidCents / 100.0);
                                        yArchive.put("total_liters", Math.round(bLitersMl / 100.0) / 10.0);
                                        yArchive.put("count", yArchive.optInt("count", 0) + bCnt);

                                        JSONObject months = yArchive.optJSONObject("months");
                                        if (months == null) months = new JSONObject();
                                        JSONObject mData = months.optJSONObject(mKey);
                                        if (mData == null) {
                                            mData = new JSONObject();
                                            mData.put("month", mKey);
                                            mData.put("paid_cents", 0L);
                                            mData.put("liters_ml", 0L);
                                            mData.put("paid", 0.0);
                                            mData.put("liters", 0.0);
                                            mData.put("count", 0);
                                        }
                                        long mbPaidCents = mData.optLong("paid_cents", Math.round(mData.optDouble("paid", 0.0) * 100.0))
                                                + b.optLong("base_paid_cents", Math.round(bPaid * 100.0));
                                        long mbLitersMl = mData.optLong("liters_ml", Math.round(mData.optDouble("liters", 0.0) * 1000.0))
                                                + b.optLong("base_liters_ml", Math.round(bLit * 1000.0));
                                        mData.put("paid_cents", mbPaidCents);
                                        mData.put("liters_ml", mbLitersMl);
                                        mData.put("paid", mbPaidCents / 100.0);
                                        mData.put("liters", Math.round(mbLitersMl / 100.0) / 10.0);
                                        mData.put("count", mData.optInt("count", 0) + bCnt);
                                        months.put(mKey, mData);
                                        yArchive.put("months", months);
                                        yearlyArchives.put(y, yArchive);
                                    }
                                    toRemove.add(mKey);
                                }
                            }
                        }
                        for (String rk : toRemove) {
                            bases.remove(rk);
                        }
                        cfg.put("monthly_bases", bases);
                    }
                }

                if (archivedCount > 0) {
                    cfg.put("yearly_archives", yearlyArchives);
                    saveConfig(context, cfg);
                    saveRecordsInternal(keepRecords);
                    AppLogger.i("行程油耗", "跨年归纳完成: 自动将 " + archivedCount + " 笔往年流水归档为年度记录，已清空并释放槽位。");
                }
            } catch (Throwable t) {
                Log.w(TAG, "跨年油耗归纳异常: " + t.getMessage());
            }
        }
    }

    /**
     * 获取往年年度归档统计列表 (按年份降序排列)
     */
    public static JSONArray getYearlyStats(Context context) {
        JSONArray res = new JSONArray();
        try {
            compactPastYears(context);
            JSONObject cfg = getConfig(context);
            JSONObject yearlyArchives = cfg.optJSONObject("yearly_archives");
            if (yearlyArchives == null || yearlyArchives.length() == 0) {
                return res;
            }

            java.util.List<String> years = new java.util.ArrayList<>();
            java.util.Iterator<String> it = yearlyArchives.keys();
            while (it.hasNext()) {
                years.add(it.next());
            }
            java.util.Collections.sort(years, (a, b) -> b.compareTo(a));

            for (String y : years) {
                JSONObject raw = yearlyArchives.optJSONObject(y);
                if (raw == null) continue;
                JSONObject item = new JSONObject();
                item.put("year", y);
                item.put("total_paid", raw.optDouble("total_paid", 0.0));
                item.put("total_liters", raw.optDouble("total_liters", 0.0));
                item.put("count", raw.optInt("count", 0));
                item.put("full_count", raw.optInt("full_count", 0));

                double minOdo = raw.optDouble("min_odo", 0.0);
                double maxOdo = raw.optDouble("max_odo", 0.0);
                double dist = (maxOdo > minOdo && minOdo > 0) ? (maxOdo - minOdo) : 0.0;
                item.put("distance", Math.round(dist * 10.0) / 10.0);

                // 组装月份列表 (按月份降序)
                JSONObject monthsObj = raw.optJSONObject("months");
                JSONArray monthsList = new JSONArray();
                if (monthsObj != null) {
                    java.util.List<String> mKeys = new java.util.ArrayList<>();
                    java.util.Iterator<String> mIt = monthsObj.keys();
                    while (mIt.hasNext()) mKeys.add(mIt.next());
                    java.util.Collections.sort(mKeys, (a, b) -> b.compareTo(a));

                    for (String mk : mKeys) {
                        JSONObject mData = monthsObj.optJSONObject(mk);
                        if (mData != null) {
                            JSONObject mOut = new JSONObject();
                            mOut.put("month", mk);
                            String shortMonth = mk.length() >= 7 ? mk.substring(5) + "月" : mk;
                            if (shortMonth.startsWith("0")) shortMonth = shortMonth.substring(1);
                            mOut.put("month_short", shortMonth);
                            mOut.put("paid", mData.optDouble("paid", 0.0));
                            mOut.put("liters", mData.optDouble("liters", 0.0));
                            mOut.put("count", mData.optInt("count", 0));
                            monthsList.put(mOut);
                        }
                    }
                }
                item.put("months", monthsList);
                res.put(item);
            }
        } catch (Throwable t) {
            Log.w(TAG, "获取年度归档统计异常: " + t.getMessage());
        }
        return res;
    }

    /**
     * 组装前台所需完整数据 (包含配置、流水记录列表、统计数据)
     */
    public static String getFullDataJson(Context context) {
        try {
            compactPastYears(context);
            String currentYear = new SimpleDateFormat("yyyy", Locale.getDefault()).format(new Date());

            JSONObject root = new JSONObject();
            JSONObject config = getConfig(context);
            JSONArray records = getRecords(context);
            JSONObject stats = calculateStats(records);

            root.put("config", config);
            root.put("records", records);
            root.put("stats", stats);
            root.put("monthly_stats", calculateMonthlyStats(context, records));
            root.put("current_year", currentYear);
            root.put("yearly_stats", getYearlyStats(context));

            double curOdo = app.onepve.geely2022.services.VehicleAutomationService.currentTotalOdoKm;
            if (curOdo <= 0) {
                // 主动从车端 logcat 历史缓存中速抓一次最近的真实里程
                curOdo = fetchLatestOdoFromLogcat();
                if (curOdo > 0) {
                    app.onepve.geely2022.services.VehicleAutomationService.currentTotalOdoKm = curOdo;
                }
            }
            if (curOdo <= 0) {
                curOdo = getLastFuelState(context).optDouble("odo", 0.0);
            }
            if (curOdo <= 0 && records != null) {
                for (int i = 0; i < records.length(); i++) {
                    JSONObject r = records.optJSONObject(i);
                    if (r != null) {
                        double recOdo = r.optDouble("odo", 0.0);
                        if (recOdo > curOdo) {
                            curOdo = recOdo;
                        }
                    }
                }
            }
            root.put("current_odo", curOdo > 0 ? Math.round(curOdo * 10.0) / 10.0 : 0.0);

            // 附带底盘最新燃油状态，若内存暂无则主动抓取 logcat 报文与历史瞬态快照
            int curFuelPct = app.onepve.geely2022.services.VehicleAutomationService.currentFuelPercent;
            float curFuelLit = app.onepve.geely2022.services.VehicleAutomationService.currentFuelLiters;
            if (curFuelPct < 0) {
                int logFuel = fetchLatestFuelFromLogcat();
                if (logFuel >= 0) {
                    curFuelPct = logFuel;
                    curFuelLit = (45.0f * curFuelPct) / 100.0f;
                    app.onepve.geely2022.services.VehicleAutomationService.currentFuelPercent = curFuelPct;
                    app.onepve.geely2022.services.VehicleAutomationService.currentFuelLiters = curFuelLit;
                } else {
                    JSONObject lastFuel = getLastFuelState(context);
                    double savedOil = lastFuel.optDouble("oil", -1.0);
                    if (savedOil >= 0) {
                        curFuelLit = (float) savedOil;
                        curFuelPct = Math.min(100, (int) Math.round((savedOil / 45.0) * 100.0));
                        app.onepve.geely2022.services.VehicleAutomationService.currentFuelPercent = curFuelPct;
                        app.onepve.geely2022.services.VehicleAutomationService.currentFuelLiters = curFuelLit;
                    }
                }
            }
            root.put("fuel_percent", curFuelPct);
            root.put("fuel_liters", (double) curFuelLit);
            root.put("is_car_device", app.onepve.geely2022.MainActivity.isCarDevice(context));


            return root.toString();
        } catch (Throwable t) {
            Log.e(TAG, "组装燃油管家完整数据失败: " + t.getMessage());
            return "{\"config\":{},\"records\":[],\"stats\":{}}";
        }
    }

    /**
     * 辅助工具: 读取文件内容
     */
    private static String readFileContent(File f) throws Exception {
        FileInputStream fis = new FileInputStream(f);
        BufferedReader br = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) {
            sb.append(line).append("\n");
        }
        br.close();
        fis.close();
        return sb.toString().trim();
    }

    /**
     * 辅助工具: 原子写入文件内容 (临时文件 + 刷盘 + 改名替换)
     *
     * 绝不允许「原地截断重写」：那样一旦写到一半车机掉电或进程被杀，
     * 目标文件就被截成空或半截 JSON，整个油耗台账当场报废。
     * 这里先把完整内容写进 .tmp 并 fsync，确认落盘后再用 rename 原子替换目标，
     * 任何时刻掉电，目标文件要么是旧的完整版、要么是新的完整版。
     */
    private static void writeFileContent(File f, String content) throws Exception {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new java.io.IOException("无法创建目录: " + parent.getAbsolutePath());
        }
        File tmp = new File(f.getAbsolutePath() + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp, false);
        try {
            OutputStreamWriter osw = new OutputStreamWriter(fos, StandardCharsets.UTF_8);
            osw.write(content);
            osw.flush();
            fos.getFD().sync();
            osw.close();
        } catch (Throwable t) {
            try { fos.close(); } catch (Throwable ignored) {}
            // 失败时把半截临时文件清掉，绝不留在目录里冒充数据
            if (tmp.exists() && !tmp.delete()) {
                Log.w(TAG, "临时文件清理失败: " + tmp.getAbsolutePath());
            }
            throw t;
        }
        if (!tmp.renameTo(f)) {
            // 个别存储介质上 rename 覆盖会失败，退回「先删旧再改名」并保留旧版备份
            File bak = new File(f.getAbsolutePath() + ".bak");
            if (f.exists() && f.renameTo(bak)) {
                if (!tmp.renameTo(f)) {
                    if (bak.exists() && !bak.renameTo(f)) {
                        Log.e(TAG, "原子替换失败且旧版回滚失败: " + f.getAbsolutePath());
                    }
                    if (tmp.exists() && !tmp.delete()) {
                        Log.w(TAG, "临时文件清理失败: " + tmp.getAbsolutePath());
                    }
                    throw new java.io.IOException("原子替换失败: " + f.getAbsolutePath());
                }
                if (bak.exists() && !bak.delete()) {
                    Log.w(TAG, "旧版备份清理失败: " + bak.getAbsolutePath());
                }
            } else {
                if (tmp.exists() && !tmp.delete()) {
                    Log.w(TAG, "临时文件清理失败: " + tmp.getAbsolutePath());
                }
                throw new java.io.IOException("原子替换失败: " + f.getAbsolutePath());
            }
        }
    }
}
