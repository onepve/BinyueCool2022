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
 * 运行环境探针：网络状态、热点 IP 选取、客户端标识与动态暗码。
 *
 * <p>由 SystemUtils 按职责拆分而来（2026-12-07）。本类只承载单一职责域，不保留跨域转发门面。
 */
public class RuntimeEnv {

    private static final String TAG = "RuntimeEnv";

    public static final String APP_USER_AGENT = "Mozilla/5.0 (Linux; Android 9; IHU516G) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/100.0.0.0 Mobile Safari/537.36 Geely2022";

    public static String getAppUserAgent() {
        return APP_USER_AGENT;
    }

    /**
     * Accurate CPU usage using /proc/stat timeslice delta.
     * Prevents false 99% readings caused by kernel drivers in D-state.
     */
    public static class NetStatus {
        // 【2026-12-07】初值原为 "127.0.0.1"，导致 getNetworkStatus() 里
        //   「status.ip == null」（263 行）与「status.ip != null」（284 行）两处判断恒假，
        //   车机热点分支与蜂窝分支实际不可达，且「无 Wi-Fi」时永远返回 127.0.0.1 误导车主。
        //   改为 null 表示「尚未检测到任何可用 IP」。
        public String ip = null;
        public String ifaceName = "";
        public boolean isWifiOrLan = false;
        public boolean isCellular = false;
        public String typeName = "未连接网络";
        public String message = "车机未连接局域网 Wi-Fi，手机无法直接连接快传网页";

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("ip", ip == null ? "" : ip);
                obj.put("ifaceName", ifaceName);
                obj.put("isWifiOrLan", isWifiOrLan);
                obj.put("isCellular", isCellular);
                obj.put("typeName", typeName);
                obj.put("message", message);
            } catch (Exception ignored) {
            }
            return obj;
        }
    }

    public static NetStatus getNetworkStatus() {
        NetStatus status = new NetStatus();
        String fallbackCellularIp = null;
        String fallbackCellularIface = null;
        String fallbackHotspotIp = null; // 车机自身热点 (ap0)

        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) {
                while (interfaces.hasMoreElements()) {
                    NetworkInterface iface = interfaces.nextElement();
                    try {
                        if (iface.isLoopback()) continue;
                    } catch (Exception ignored) {}

                    String name = iface.getName().toLowerCase();
                    // 彻底过滤车联网 TBox 内部专用网卡与虚拟网卡，防止 192.168.225.xx 误导车主
                    if (name.contains("tbox") || name.startsWith("dummy") || name.contains("sit") || name.contains("p2p")) continue;

                    Enumeration<InetAddress> addresses = iface.getInetAddresses();
                    while (addresses.hasMoreElements()) {
                        InetAddress addr = addresses.nextElement();
                        if (!addr.isLoopbackAddress() && addr instanceof Inet4Address) {
                            String host = addr.getHostAddress();
                            if (host == null || host.startsWith("127.")) continue;
                            // 排除车联 TBox 内部私有网段 (192.168.225.x)
                            if (host.startsWith("192.168.225.")) continue;

                            // 1. 优先：Wi-Fi 局域网 / 手机热点客户端 / 有线网络 (wlan0, eth0, rndis)
                            if (name.contains("wlan") || name.contains("rndis") || name.contains("eth")) {
                                status.ip = host;
                                status.ifaceName = name;
                                status.isWifiOrLan = true;
                                status.isCellular = false;
                                status.typeName = name.contains("wlan") ? "Wi-Fi / 手机热点" : "有线/USB 局域网";
                                status.message = "🟢 局域网已就绪，手机连接同一网络后可访问 http://" + host + ":8888";
                                return status;
                            }

                            // 2. 车机自身热点模式 (ap0 / softap)
                            if (name.contains("ap") || name.contains("softap")) {
                                fallbackHotspotIp = host;
                                continue;
                            }

                            // 3. 其它局域网候选
                            if (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172.")) {
                                if (status.ip == null) {
                                    status.ip = host;
                                    status.ifaceName = name;
                                    status.isWifiOrLan = true;
                                    status.isCellular = false;
                                    status.typeName = "局域网";
                                    status.message = "🟢 局域网已就绪，手机连接同一网络后可访问 http://" + host + ":8888";
                                }
                            } else {
                                // 4. 蜂窝网络候选
                                if (fallbackCellularIp == null) {
                                    fallbackCellularIp = host;
                                    fallbackCellularIface = name;
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}

        if (status.ip != null) {
            return status;
        }

        // 5. 如果仅检测到车机自身开启了车载热点 (ap0)：
        if (fallbackHotspotIp != null) {
            status.ip = fallbackHotspotIp;
            status.ifaceName = "ap0";
            status.isWifiOrLan = false; // 标为 false，防止误导为可直接反向连入
            status.isCellular = false;
            status.typeName = "车机热点 (仅供上网)";
            status.message = "⚠️ 当前为车机热点模式。受车载系统防火墙隔离保护，手机无法反向访问助手后台；若需使用网页后台或无线快传，请用手机开启热点，并让车机连接手机 Wi-Fi";
            return status;
        }

        // 6. 蜂窝 SIM 流量
        if (fallbackCellularIp != null) {
            status.ip = fallbackCellularIp;
            status.ifaceName = fallbackCellularIface != null ? fallbackCellularIface : "cellular";
            status.isWifiOrLan = false;
            status.isCellular = true;
            status.typeName = "车机内置 SIM 流量";
            status.message = "⚠️ 当前为车机内置 SIM 移动网络 (" + fallbackCellularIp + ")，手机无法跨公网直连！请开启手机热点供车机连接";
            return status;
        }

        return status;
    }

    public static String getCarIpAddress() {
        return getNetworkStatus().ip;
    }

    /**
     * 【2026-12-07 新增】为 WebServer 挑选「允许绑定」的局域网 IP。
     *
     * 背景：WebServer 原用 new ServerSocket(PORT) 绑定 0.0.0.0（全部网卡），
     * 会把端口同时暴露在车联网 TBox 内部网卡与蜂窝网络上，违反「严禁外网暴露端口」。
     * 现改为只绑定到本方法返回的局域网 IP。
     *
     * 车主确认的两种合法使用场景：
     *   ① 手机开热点，车机连上去 → 走 wlan0
     *   ② 车机开热点，手机连车机 → 走 ap0/softap
     *
     * 优先级：wlan0 > ap0/softap > eth0/rndis。
     * 绝不返回：回环、tbox*（车联网内部）、dummy/sit/p2p（虚拟网卡）、192.168.225.x（TBox 私有网段）。
     *
     * @return 可绑定的局域网 IP；一个都没有时返回 null（调用方必须拒绝绑定，不得降级绑全网卡）
     */
    public static String pickBindableLanIp() {
        String hotspotIp = null;   // ap0/softap：车机自身热点
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return null;
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                try {
                    if (iface.isLoopback() || !iface.isUp()) continue;
                } catch (Exception ignored) {}

                String name = iface.getName().toLowerCase(Locale.ROOT);
                // 车联网 TBox 内部网卡与虚拟网卡：一律不绑
                if (name.contains("tbox") || name.startsWith("dummy")
                        || name.contains("sit") || name.contains("p2p")) continue;
                // 【2026-12-07】车主明确：只有两种热点拓扑成立才允许绑定。
                //   有线 eth0 / USB rndis 不是热点场景，绑定它等于在车主不知情时
                //   把 8888 端口挂到整个有线局域网，一律排除。
                boolean isWlanClient = name.contains("wlan");
                // 车机热点接口名精确匹配：ap0 / ap1 / softap0
                // 不能用 contains("ap")——apt、nap、wap 等都会误命中。
                boolean isCarHotspot = name.matches("ap\\d+") || name.startsWith("softap");
                if (!isWlanClient && !isCarHotspot) continue;

                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr.isLoopbackAddress() || !(addr instanceof Inet4Address)) continue;
                    String host = addr.getHostAddress();
                    if (host == null || host.startsWith("127.")) continue;
                    // TBox 内部私有网段：一律不绑
                    if (host.startsWith("192.168.225.")) continue;

                    if (isWlanClient) {
                        return host;                       // 场景①：手机开热点，车机连上去
                    }
                    if (hotspotIp == null) hotspotIp = host;   // 场景②：车机开热点，手机连车机
                }
            }
        } catch (Exception ignored) {}
        // 【2026-12-07】两种热点都不成立时返回 null，WebServer 绝不降级绑 0.0.0.0
        return hotspotIp;
    }

    public static String calculateDynamicCode(int offset) {
        // 100% 对齐吉利车机 XCBTPhone3.apk 原厂固件源码逻辑：
        // 底层基于 SimpleDateFormat("MMddhh")，日期与 12 小时制小时必须严格补齐 2 位！
        Calendar cal = Calendar.getInstance();
        int month = cal.get(Calendar.MONTH) + 1;
        int day = cal.get(Calendar.DAY_OF_MONTH);
        int hour24 = cal.get(Calendar.HOUR_OF_DAY);

        int hour12 = hour24 % 12;
        if (hour12 == 0) {
            hour12 = 12;
        }

        int mVal = month + offset;
        String dayStr = (day < 10) ? ("0" + day) : String.valueOf(day);
        String hourStr = (hour12 < 10) ? ("0" + hour12) : String.valueOf(hour12);

        return "#*" + mVal + dayStr + hourStr;
    }

    /** 缤越COOL / 银河OS E02 专属推荐暗码算法（月份+10） */
    public static String calculateDynamicCode() {
        return calculateDynamicCode(10);
    }
}
