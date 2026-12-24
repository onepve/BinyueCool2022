package app.onepve.geely2022.utils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 唤醒记录：车钥匙把车叫醒的每一次都留一条，只存「开始 / 结束 / 结果」三样，
 * 不存日志正文（正文在行程日志的目录里，要打包就去那条目录拍）。
 *
 * <p>结果只有三种，判定看这一趟到底有没有人真用车机：
 * <ul>
 *   <li>{@link #RESULT_NONE} 没上车（疑似被钥匙唤醒后无其他操作）—— 门没开、屏没点、没点火、没打包；</li>
 *   <li>{@link #RESULT_TEST} 上车 · 用车机（未点火）—— 开过门或点过屏幕或拍过打包，就是没点火；</li>
 *   <li>{@link #RESULT_DRIVE} 上车 · 已点火出发。</li>
 * </ul>
 *
 * <p>硬边界：本类只读写自己那一个 JSON 文件，绝不碰 all.log、也不改行程目录结构。
 */
public final class WakeLogStore {

    /** 结果：没上车。 */
    public static final int RESULT_NONE = 0;
    /** 结果：上车但没点火（用车机）。 */
    public static final int RESULT_TEST = 1;
    /** 结果：上车并点火出发。 */
    public static final int RESULT_DRIVE = 2;

    private static final String FILE_NAME = "唤醒记录.json";
    /** 最多留 500 条（7 天里很难超过，多的按时间滚掉最旧的）。 */
    private static final int MAX_ENTRIES = 500;
    /** 存储口径固定 7 天：界面上的「3 天」只是过滤显示，不动存下来的数据。 */
    public static final long KEEP_MS = 7L * 24L * 3600_000L;

    private WakeLogStore() {
    }

    private static File storeFile() {
        return new File(StorageOps.getAppDownloadDir(), FILE_NAME);
    }

    /** 记一条唤醒。dirName 可以是空的（目录已经被清掉时）。 */
    public static synchronized void record(long startMs, long endMs, int result, String dirName) {
        try {
            if (startMs <= 0L) {
                return;
            }
            if (endMs <= startMs) {
                endMs = startMs;
            }
            JSONArray list = readAll();
            // 同一趟重复收尾（开机补写 + 断电补写）只留一条，新的覆盖旧的
            JSONArray out = new JSONArray();
            boolean replaced = false;
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                if (o.optLong("startMs", 0L) == startMs) {
                    if (!replaced) {
                        out.put(build(startMs, endMs, result, dirName));
                        replaced = true;
                    }
                    continue;
                }
                out.put(o);
            }
            if (!replaced) {
                out.put(build(startMs, endMs, result, dirName));
            }
            writeAll(prune(out));
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject build(long startMs, long endMs, int result, String dirName) throws Exception {
        JSONObject o = new JSONObject();
        o.put("startMs", startMs);
        o.put("endMs", endMs);
        o.put("result", result);
        o.put("dir", dirName == null ? "" : dirName);
        return o;
    }

    /** 按天过滤成界面要的形状；days<=0 当 7 天。 */
    public static synchronized String listJson(int days) {
        try {
            int d = days <= 0 ? 7 : days;
            long since = System.currentTimeMillis() - d * 24L * 3600_000L;
            JSONArray all = prune(readAll());
            JSONArray items = new JSONArray();
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                long end = o.optLong("endMs", 0L);
                if (end < since) {
                    continue;
                }
                try {
                    JSONObject it = new JSONObject();
                    long start = o.optLong("startMs", 0L);
                    it.put("startMs", start);
                    it.put("endMs", end);
                    it.put("durationMs", Math.max(0L, end - start));
                    it.put("startTime", fmt(start));
                    it.put("endTime", fmt(end));
                    it.put("result", o.optInt("result", RESULT_NONE));
                    it.put("dir", o.optString("dir", ""));
                    items.put(it);
                } catch (Throwable ignored) {
                }
            }
            JSONObject res = new JSONObject();
            res.put("days", d);
            res.put("total", items.length());
            res.put("items", items);
            res.put("lastWake", lastWakeIn(items));
            return res.toString();
        } catch (Throwable t) {
            return "{\"days\":7,\"total\":0,\"items\":[],\"lastWake\":null}";
        }
    }

    /** 最近一次「没上车」的唤醒（打包并上传按钮就拍它）。 */
    private static JSONObject lastWakeIn(JSONArray items) {
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o != null && o.optInt("result", -1) == RESULT_NONE) {
                return o;
            }
        }
        return null;
    }

    /** 最近一次纯唤醒的目录名（目录已被滚动清掉就返回空串）。 */
    public static synchronized String lastWakeDir() {
        try {
            JSONArray all = prune(readAll());
            File root = TripLogRecorder.tripRoot();
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.optJSONObject(i);
                if (o == null || o.optInt("result", -1) != RESULT_NONE) {
                    continue;
                }
                String dir = o.optString("dir", "");
                if (dir.isEmpty()) {
                    continue;
                }
                if (new File(root, dir).isDirectory()) {
                    return dir;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 一键清空：只清这张表，日志目录原样留着。 */
    public static synchronized String clear() {
        try {
            File f = storeFile();
            if (f.exists() && !f.delete()) {
                writeAll(new JSONArray());
            }
            return "{\"success\":true,\"message\":\"唤醒记录已清空\"}";
        } catch (Throwable t) {
            return "{\"success\":false,\"message\":\"没清掉\"}";
        }
    }

    /** 每趟收尾后顺手清一遍：超过 7 天的条目滚掉。 */
    static synchronized void pruneExpired() {
        try {
            JSONArray all = readAll();
            JSONArray kept = prune(all);
            if (kept.length() != all.length()) {
                writeAll(kept);
            }
        } catch (Throwable ignored) {
        }
    }

    private static JSONArray prune(JSONArray list) {
        long since = System.currentTimeMillis() - KEEP_MS;
        List<JSONObject> kept = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) {
                continue;
            }
            if (o.optLong("endMs", 0L) < since) {
                continue;
            }
            kept.add(o);
        }
        Collections.sort(kept, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return Long.compare(b.optLong("endMs", 0L), a.optLong("endMs", 0L));
            }
        });
        JSONArray out = new JSONArray();
        for (int i = 0; i < kept.size() && i < MAX_ENTRIES; i++) {
            out.put(kept.get(i));
        }
        return out;
    }

    private static JSONArray readAll() {
        File f = storeFile();
        if (!f.isFile() || f.length() <= 0) {
            return new JSONArray();
        }
        try {
            byte[] buf = new byte[(int) Math.min(f.length(), 512L * 1024L)];
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            try {
                raf.readFully(buf);
            } finally {
                raf.close();
            }
            String text = new String(buf, "UTF-8").trim();
            if (text.isEmpty()) {
                return new JSONArray();
            }
            return new JSONArray(text);
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    private static void writeAll(JSONArray arr) {
        File f = storeFile();
        FileOutputStream out = null;
        try {
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                return;
            }
            out = new FileOutputStream(f, false);
            out.write(arr.toString().getBytes("UTF-8"));
            out.flush();
        } catch (Throwable ignored) {
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String fmt(long ms) {
        if (ms <= 0L) {
            return "";
        }
        try {
            return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(ms));
        } catch (Throwable t) {
            return "";
        }
    }
}