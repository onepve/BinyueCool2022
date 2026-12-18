package app.onepve.geely2022.utils;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 行程日志噪音折叠（只作用于助手自己写的行程日志，整车的 all.log 一律不经过这里）。
 *
 * 【2026-12-18 车主定】噪音按来源分两组处理，内容按「一句话一个模板」去重：
 *  · 静音组（相机 AVM、传感器心跳、导航定位、WiFi、蓝牙、系统框架类）：同一模板只留 1 条；
 *  · 重复组（车控 MCU 原始帧、设置项日志）：同一模板只留 2 条（这类要留线索，不能只留一条）；
 *  · 其余一律原样写（我们自己的日志、崩溃、异常堆栈、auditd 之外的杂项）。
 * 折叠掉的行不静默消失：同一频道每到 500 条或换频道时补一行「[已折叠 N 条] 频道名」，
 * 分析时看得到折了多少、什么时候折的。
 */
public final class TripNoiseFilter {

    private static final int KEEP = 0;
    private static final int FOLD1 = 1;   // 同一模板只留 1 条
    private static final int FOLD2 = 2;   // 同一模板只留 2 条

    /** 每个频道最多记多少个模板，超了就不再折叠（宁可多写，不能因为内存涨爆） */
    private static final int MAX_KEYS_PER_TAG = 300;
    private static final int MAX_KEYS_TOTAL = 6000;

    /** 同一频道折叠满这么多条就补一行标记，免得标记长时间不落地 */
    private static final int MARKER_EVERY = 500;

    /** 折掉不到这么多条就不写标记（一两条没必要占一行） */
    private static final int MARKER_MIN = 10;

    /** 静音组：重复的心跳、状态帧，对排查没用 */
    private static final String[] MUTE_TAGS = {
            // 相机 / 环视
            "litecamera", "avm", "mdp", "mtkomxvdec", "omxnodeinstance",
            // 传感器心跳
            "sensorimpl", "sensormodule",
            // 导航 / 定位
            "ecarxnaviimpl", "inavigationimpl", "gnsslocationprovider", "gnssstatuslistenerhelper",
            "ecarxautofactorgps", "gpsoperation", "mnl2hal", "amap",
            // WiFi
            "wifi", "wpa", "netstats_wifi",
            // 蓝牙（含 goc 原生层连接日志）
            "xcbt", "bluetooth", "avrcp", "a2dp", "hfp", "btcontext", "goc",
            // 系统框架
            "windowmanager", "chatty", "mapper", "ashmem", "surface", "displayutil",
            "vdo_log", "permissionutils", "lyre", "mediarouter", "flowui"
    };

    /** 重复组：要留线索的车控信号与设置项，同一模板留 2 条 */
    private static final String[] DEDUP_TAGS = {
            "automotive.vehicle", "car.hal", "serialcontrol", "vehicleemulator", "vehiclemodule",
            "property.service", "deviceimpl", "comfortmodule", "carsettinglogs", "auditd"
    };

    /** 无论什么都没必要折的频道（我们自己的日志、崩溃报告） */
    private static final String[] NEVER_TAGS = {
            "binyuecool", "onepve", "tripnoise", "crashreport", "system.err", "anr"
    };

    private final Map<String, Map<String, Integer>> seen = new HashMap<>();
    private final Map<String, Integer> pendingFold = new LinkedHashMap<>();
    private int totalKeys;
    private long droppedLines;
    private long writtenLines;

    // ------------------------------------------------------------------
    // 外部接口
    // ------------------------------------------------------------------

    /** 返回要写进日志的文本（可能含多行：先标记、后原文）；null 表示这一行被折掉且暂无标记。 */
    public String filter(String line) {
        if (line == null || line.length() == 0) {
            return null;
        }
        String tag;
        String msg;
        char sev;
        try {
            int s1 = line.indexOf(' ');
            if (s1 <= 0) {
                return line;                        // 不是标准格式，原样保留
            }
            int s2 = line.indexOf(' ', s1 + 1);
            if (s2 <= 0) {
                return line;
            }
            int sevEnd = line.indexOf('/', s2 + 1);
            if (sevEnd <= 0 || sevEnd > s2 + 3) {
                return line;
            }
            sev = line.charAt(s2 + 1);
            int lparen = line.indexOf('(', sevEnd);
            int rparen = lparen > 0 ? line.indexOf(')', lparen) : -1;
            if (lparen <= 0 || rparen <= 0) {
                return line;
            }
            tag = line.substring(sevEnd + 1, lparen).trim();
            msg = line.substring(rparen + 1).trim();
            if (msg.startsWith(":")) {
                msg = msg.substring(1).trim();
            }
        } catch (Throwable t) {
            return line;
        }
        if (tag.length() == 0) {
            return line;
        }
        String lower = tag.toLowerCase(Locale.US);
        int policy = policyOf(lower);
        if (policy == KEEP || sev == 'F') {
            writtenLines++;
            return line;                            // 致命错误永远原样保留
        }
        if (msg.indexOf("FATAL EXCEPTION") >= 0 || msg.indexOf("ANR in ") >= 0) {
            writtenLines++;
            return line;
        }

        String key = template(msg);
        Map<String, Integer> keys = seen.get(lower);
        if (keys == null) {
            if (totalKeys >= MAX_KEYS_TOTAL) {
                writtenLines++;
                return line;                        // 全局模板预算用光，退回原样写
            }
            keys = new HashMap<>();
            seen.put(lower, keys);
            totalKeys++;
        }
        Integer c = keys.get(key);
        if (c == null) {
            if (keys.size() >= MAX_KEYS_PER_TAG) {
                writtenLines++;
                return line;
            }
            keys.put(key, 1);
            writtenLines++;
            return prependMarker(tag, line);
        }
        int now = c + 1;
        keys.put(key, now);
        if (now <= policy) {
            writtenLines++;
            return prependMarker(tag, line);
        }
        // 折掉
        droppedLines++;
        Integer p = pendingFold.get(tag);
        int total = (p == null ? 0 : p) + 1;
        if (total >= MARKER_EVERY) {
            pendingFold.remove(tag);
            return "[已折叠 " + total + " 条] " + tag + "\n";
        }
        pendingFold.put(tag, total);
        return null;
    }

    /** 收尾/切段时把还挂着的折叠标记全部吐出来，保证每条行程都能看到折了多少。 */
    public String drainMarkers() {
        if (pendingFold.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : pendingFold.entrySet()) {
            if (e.getValue() < MARKER_MIN) {
                continue;
            }
            sb.append("[已折叠 ").append(e.getValue()).append(" 条] ").append(e.getKey()).append('\n');
        }
        pendingFold.clear();
        return sb.length() == 0 ? null : sb.toString();
    }

    public long droppedLines() {
        return droppedLines;
    }

    public long writtenLines() {
        return writtenLines;
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private String prependMarker(String tag, String line) {
        Integer n = pendingFold.get(tag);
        if (n == null || n < MARKER_MIN) {
            return line;                 // 数量太少不单独占一行，继续攒
        }
        pendingFold.remove(tag);
        return "[已折叠 " + n + " 条] " + tag + "\n" + line;
    }

    private static int policyOf(String lowerTag) {
        for (String k : NEVER_TAGS) {
            if (lowerTag.contains(k)) {
                return KEEP;
            }
        }
        for (String k : MUTE_TAGS) {
            if (lowerTag.contains(k)) {
                return FOLD1;
            }
        }
        for (String k : DEDUP_TAGS) {
            if (lowerTag.contains(k)) {
                return FOLD2;
            }
        }
        return KEEP;
    }

    /**
     * 把一行内容压成「模板」用于判断是不是同一句话：
     * 长数字、浮点、十六进制地址都抹成 #，空白归一化。
     * 只抹长的数字，像 "state 1" / "state 2" 这种单位数必须保住，否则连接和断开会被当成同一句。
     */
    private static String template(String msg) {
        StringBuilder sb = new StringBuilder(msg.length());
        int i = 0;
        int n = msg.length();
        while (i < n) {
            char c = msg.charAt(i);
            if (c == '0' && i + 1 < n && (msg.charAt(i + 1) == 'x' || msg.charAt(i + 1) == 'X')) {
                int j = i + 2;
                while (j < n && isHex(msg.charAt(j))) {
                    j++;
                }
                if (j > i + 2) {
                    sb.append("#");
                    i = j;
                    continue;
                }
            }
            if (isDigit(c)) {
                int j = i;
                while (j < n && (isDigit(msg.charAt(j)) || msg.charAt(j) == '.')) {
                    j++;
                }
                int digits = j - i;
                boolean frac = msg.substring(i, j).indexOf('.') >= 0;
                if (digits >= 3 || frac) {
                    sb.append("#");
                    i = j;
                    continue;
                }
                sb.append(msg, i, j);
                i = j;
                continue;
            }
            if (c == ' ' || c == '\t') {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') {
                    sb.append(' ');
                }
                i++;
                continue;
            }
            sb.append(c);
            i++;
            if (sb.length() >= 140) {
                break;
            }
        }
        return sb.toString();
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHex(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }
}