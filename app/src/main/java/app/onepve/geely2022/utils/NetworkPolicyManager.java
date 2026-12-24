package app.onepve.geely2022.utils;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.net.NetworkInterface;
import app.onepve.geely2022.utils.PrivilegedExec;

/**
 * 车载网络与外设连接策略中枢 (Wi-Fi / 热点 / 蓝牙三合一)
 * 支持手动瞬时控制、开机自启策略（保持现状/默认开/默认关）、以及后台硬件就绪自检探针 (Hardware Ready Probe)。
 */
public class NetworkPolicyManager {

    private static final String PREF_NAME = "toolbox_settings";

    // 自启策略常量：0=保持现状(默认), 1=默认开启, 2=默认关闭
    public static final int POLICY_KEEP = 0;
    public static final int POLICY_DEFAULT_ON = 1;
    public static final int POLICY_DEFAULT_OFF = 2;

    public static final String KEY_POLICY_WIFI = "net_policy_wifi";
    public static final String KEY_POLICY_HOTSPOT = "net_policy_hotspot";
    public static final String KEY_POLICY_BLUETOOTH = "net_policy_bluetooth";

    private static final java.util.concurrent.atomic.AtomicBoolean sBootWorkerRunning =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    // ──────────────────────────────────────────────────────────────────────────
    // 1. 策略配置读写
    // ──────────────────────────────────────────────────────────────────────────

    public static int getPolicy(Context ctx, String type) {
        if (ctx == null || type == null) return POLICY_KEEP;
        SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        switch (type.toLowerCase()) {
            case "wifi":
                return sp.getInt(KEY_POLICY_WIFI, POLICY_KEEP);
            case "hotspot":
                return sp.getInt(KEY_POLICY_HOTSPOT, POLICY_KEEP);
            case "bluetooth":
            case "bt":
                return sp.getInt(KEY_POLICY_BLUETOOTH, POLICY_KEEP);
            default:
                return POLICY_KEEP;
        }
    }

    public static void setPolicy(Context ctx, String type, int policy) {
        if (ctx == null || type == null) return;
        if (policy < POLICY_KEEP || policy > POLICY_DEFAULT_OFF) policy = POLICY_KEEP;
        SharedPreferences.Editor ed = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit();
        switch (type.toLowerCase()) {
            case "wifi":
                ed.putInt(KEY_POLICY_WIFI, policy);
                break;
            case "hotspot":
                ed.putInt(KEY_POLICY_HOTSPOT, policy);
                break;
            case "bluetooth":
            case "bt":
                ed.putInt(KEY_POLICY_BLUETOOTH, policy);
                break;
        }
        ed.apply();
        AppLogger.i("电源与系统", "已更新开机连接策略: type=" + type + ", policy=" + policy);
    }

    // ──────────────────────────────────────────────────────────────────────────
    // 2. 硬件当前状态探测
    // ──────────────────────────────────────────────────────────────────────────

    public static boolean isWifiEnabled(Context ctx) {
        if (ctx == null) return false;
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            return wm != null && wm.isWifiEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isBluetoothEnabled() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            return adapter != null && adapter.isEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isHotspotEnabled(Context ctx) {
        if (ctx == null) return false;
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                Method method = wm.getClass().getDeclaredMethod("isWifiApEnabled");
                method.setAccessible(true);
                return (Boolean) method.invoke(wm);
            }
        } catch (Throwable t) {
            try {
                WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    Method method = wm.getClass().getDeclaredMethod("getWifiApState");
                    method.setAccessible(true);
                    int state = (Integer) method.invoke(wm);
                    return state == 13; // 13: WIFI_AP_STATE_ENABLED
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    // ──────────────────────────────────────────────────────────────────────────
    // 3. 硬件瞬时即时控制 (双通道保障)
    // ──────────────────────────────────────────────────────────────────────────

    /**
     * 瞬时切换 Wi-Fi。
     * 【2026-12-07 M14】原实现先调 WifiManager.setWifiEnabled() 然后无条件 return true：
     * 该 API 从 Android 10（API 29）起对普通应用是彻底空实现（静默无效、不抛异常），
     * 所以这里会「返回成功但 Wi-Fi 纹丝不动」，前端开关看着像生效了，其实是假成功。
     * 现在按 SDK 分两条路走，最后一律回读真实状态再返回，绝不谎报。
     */
    public static boolean setWifiEnabled(Context ctx, boolean enable) {
        if (ctx == null) return false;
        boolean attempted = false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            try {
                WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    wm.setWifiEnabled(enable);   // 仅 Android 9 及以下有效
                    attempted = true;
                }
            } catch (Throwable t) {
                AppLogger.w("电源与系统", "WifiManager 切换失败，改走系统命令: " + t.getMessage());
            }
        }
        if (!attempted) {
            // Android 10+：setWifiEnabled 是空实现，只能走车机 root 通道
            PrivilegedExec.executeWithTimeout(ctx, "svc wifi " + (enable ? "enable" : "disable"), 600);
        }
        // 一律回读真实状态：没切成功就如实返回 false，由前端展示「车机拒绝切换」
        boolean actual = isWifiEnabled(ctx);
        AppLogger.i("电源与系统", "主动切换 Wi-Fi -> " + enable + "，实际状态=" + actual);
        return actual == enable;
    }

    /**
     * 瞬时切换蓝牙。
     * 【2026-12-07 M14】同 setWifiEnabled：BluetoothAdapter.enable()/disable() 从 Android 13 起
     * 对普通应用是空实现，且这里没有先判适配器是否为 null 就 return true，属于假成功。
     * 现在一律回读真实状态再返回。
     */
    public static boolean setBluetoothEnabled(Context ctx, boolean enable) {
        BluetoothAdapter adapter = null;
        try {
            adapter = BluetoothAdapter.getDefaultAdapter();
        } catch (Throwable ignored) {}
        if (adapter != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                if (enable) adapter.enable();
                else adapter.disable();
            } catch (Throwable t) {
                AppLogger.w("电源与系统", "蓝牙适配器切换失败，改走系统命令: " + t.getMessage());
            }
        } else {
            // Android 13+ / 无适配器：只能走车机 root 通道
            PrivilegedExec.executeWithTimeout(ctx, "service call bluetooth_manager " + (enable ? "6" : "8"), 600);
        }
        boolean actual = isBluetoothEnabled();
        AppLogger.i("电源与系统", "尝试" + (enable ? "打开" : "关闭") + "蓝牙，实际状态=" + (actual ? "已打开" : "未打开"));
        return actual == enable;
    }

    public static boolean setHotspotEnabled(Context ctx, boolean enable) {
        if (ctx == null) return false;
        AppLogger.i("电源与系统", "主动切换热点分享 -> " + enable);
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (enable) {
                Class<?> callbackClass = Class.forName("android.net.ConnectivityManager$OnStartTetheringCallback");
                Method method = cm.getClass().getDeclaredMethod("startTethering", int.class, boolean.class, callbackClass);
                method.setAccessible(true);
                method.invoke(cm, 0, false, null); // 0: TETHERING_WIFI
                return true;
            } else {
                Method method = cm.getClass().getDeclaredMethod("stopTethering", int.class);
                method.setAccessible(true);
                method.invoke(cm, 0);
                return true;
            }
        } catch (Throwable t) {
            if (enable) {
                String res = PrivilegedExec.executeWithTimeout(ctx, "cmd connectivity start-tethering wifi", 600);
                if (res == null || res.contains("Error")) {
                    PrivilegedExec.executeWithTimeout(ctx, "svc wifi setWifiApEnabled true", 600);
                }
            } else {
                String res = PrivilegedExec.executeWithTimeout(ctx, "cmd connectivity stop-tethering wifi", 600);
                if (res == null || res.contains("Error")) {
                    PrivilegedExec.executeWithTimeout(ctx, "svc wifi setWifiApEnabled false", 600);
                }
            }
        }
        return isHotspotEnabled(ctx);
    }

    // ──────────────────────────────────────────────────────────────────────────
    // 4. 全景状态打包为 JSON (供 JSBridge 同步拉取)
    // ──────────────────────────────────────────────────────────────────────────

    public static JSONObject getFullStatusJson(Context ctx) {
        JSONObject obj = new JSONObject();
        try {
            boolean wifiCur = isWifiEnabled(ctx);
            boolean apCur = isHotspotEnabled(ctx);
            boolean btCur = isBluetoothEnabled();

            int wifiPol = getPolicy(ctx, "wifi");
            int apPol = getPolicy(ctx, "hotspot");
            int btPol = getPolicy(ctx, "bluetooth");

            obj.put("wifi_enabled", wifiCur);
            obj.put("hotspot_enabled", apCur);
            obj.put("bluetooth_enabled", btCur);

            obj.put("wifi_policy", wifiPol);
            obj.put("hotspot_policy", apPol);
            obj.put("bluetooth_policy", btPol);

            // 获取当前连接的 Wi-Fi SSID
            String wifiSsid = "未连接外部网络";
            if (wifiCur && ctx != null) {
                try {
                    WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        android.net.wifi.WifiInfo info = wm.getConnectionInfo();
                        if (info != null && info.getNetworkId() != -1) {
                            String s = info.getSSID();
                            if (s != null && !s.isEmpty() && !"<unknown ssid>".equals(s)) {
                                wifiSsid = s.replace("\"", "");
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            obj.put("wifi_ssid", wifiSsid);

            // 获取当前连接的蓝牙设备名 (A2DP已连接时获取)
            String btDeviceName = "未连接设备";
            if (btCur) {
                try {
                    BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
                    if (ba != null && ba.getProfileConnectionState(11) == 2) {
                        java.util.Set<android.bluetooth.BluetoothDevice> bonded = ba.getBondedDevices();
                        if (bonded != null) {
                            for (android.bluetooth.BluetoothDevice dev : bonded) {
                                btDeviceName = dev.getName();
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            obj.put("bluetooth_device_name", btDeviceName);
        } catch (Exception ignored) {}
        return obj;
    }

    /**
     * 【2026-12-07 L10】判断是否存在可用的局域网网卡。
     * 原实现硬编码 NetworkInterface.getByName("wlan0") / "tbox0"，换车型或网卡改名即永久判定「未就绪」。
     * 现在遍历全部网卡：只要有任一「非回环、已启用、带 IPv4 地址」的网卡就算就绪。
     */
    private static boolean hasUsableLanInterface() {
        try {
            java.util.Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            if (nis == null) return false;
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (ni == null || !ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    java.net.InetAddress addr = addrs.nextElement();
                    if (addr instanceof java.net.Inet4Address && !addr.isLoopbackAddress()) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    // ──────────────────────────────────────────────────────────────────────────
    // 5. 开机后台硬件就绪自检探针与错峰执行守护 (Hardware Ready Probe Worker)
    // ──────────────────────────────────────────────────────────────────────────

    public static void runBootPolicyWorkerAsync(final Context context) {
        if (context == null) return;
        // 【2026-12-07 L10】原实现是 `if (sBootWorkerRunning) return; sBootWorkerRunning = true;`，
        // 读写之间没有原子性：MainActivity 与 VehicleAutomationService 在开机阶段几乎同时调用，
        // 两个线程都能穿过检查各自起一个 worker，策略被执行两遍（Wi-Fi/蓝牙被反复开关）。
        // 改用 compareAndSet 原子抢占。
        if (!sBootWorkerRunning.compareAndSet(false, true)) return;

        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    long startTime = System.currentTimeMillis();
                    long maxTimeoutMs = 25000; // 最长 25 秒安全兜底

                    // 【2026-12-07 M15】原判定是 hasWlan && hasBtReady：
                    // 无蓝牙适配器的车机（低配/拆了蓝牙模块）上 BluetoothAdapter.getDefaultAdapter() 恒为 null，
                    // hasBtReady 永远 false，整个探针必然空转满 25 秒才往下走。
                    // 现在把「有没有蓝牙适配器」和「蓝牙状态是否稳定」分开判定：
                    // 没有适配器 = 蓝牙这条路本来就无事可做，直接算就绪。
                    boolean isHardwareReady = false;
                    while (System.currentTimeMillis() - startTime < maxTimeoutMs) {
                        try {
                            boolean hasWlan = hasUsableLanInterface();
                            BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
                            boolean hasBtAdapter = (bt != null);
                            boolean btStable = !hasBtAdapter
                                    || (bt.getState() != BluetoothAdapter.STATE_TURNING_ON
                                        && bt.getState() != BluetoothAdapter.STATE_TURNING_OFF);

                            if (hasWlan && btStable) {
                                isHardwareReady = true;
                                break;
                            }
                        } catch (Throwable ignored) {}

                        try {
                            Thread.sleep(500);
                        } catch (InterruptedException e) {
                            break;
                        }
                    }

                    long elapsed = System.currentTimeMillis() - startTime;
                    // 【保留】硬件就绪判定是启动成败的关键结论，失败自动升 ERROR 并置顶摘要区
                    AppLogger.bootConclusion(isHardwareReady, "硬件就绪探针 ready=" + isHardwareReady + " | 耗时=" + elapsed + "ms");

                    // 2. 依次按用户策略安全生效 (脱离冷启动脆弱期)
                    int wifiPolicy = getPolicy(context, "wifi");
                    if (wifiPolicy == POLICY_DEFAULT_ON && !isWifiEnabled(context)) {
                        setWifiEnabled(context, true);
                    } else if (wifiPolicy == POLICY_DEFAULT_OFF && isWifiEnabled(context)) {
                        setWifiEnabled(context, false);
                    }

                    int btPolicy = getPolicy(context, "bluetooth");
                    if (btPolicy == POLICY_DEFAULT_ON && !isBluetoothEnabled()) {
                        setBluetoothEnabled(context, true);
                    } else if (btPolicy == POLICY_DEFAULT_OFF && isBluetoothEnabled()) {
                        setBluetoothEnabled(context, false);
                    }

                    // 热点由原厂设置管控，开机策略仅管理 Wi-Fi 与蓝牙

                    AppLogger.i("电源与系统", "开机网络与外设连接策略执行完成，线程退出");
                } catch (Throwable t) {
                    AppLogger.w("电源与系统", "开机策略执行异常: " + t.getMessage());
                } finally {
                    sBootWorkerRunning.set(false);
                }
            }
        }, "NetworkPolicyBootWorker");

        worker.setDaemon(true);
        worker.start();
    }
}
