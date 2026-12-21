package app.onepve.geely2022.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 车窗播报（四窗独立 + 全部车窗合并句）。
 *
 * 信号来源：BCM 0x21030300 的 INFO_ID_WINDOW_FL/FR/RL/RR，funcValue 0~100
 * （0 = 全关，100 = 全开，约 100ms 一帧）。
 *
 * 判定口径：
 *   1. 首个读到的值只当基线，不播报（开机时车窗可能本来就是开着的）。
 *   2. 值发生变化即视为「在动」；到达 100（开）或 0（关）后稳定 0.5s 才算到位。
 *   3. 第一个到位后等 0.8s 合并窗：窗内四窗同向到位 → 播「全部车窗已打开/已关好」；
 *      否则逐条排队播报（每条独立开关，播完一句再播下一句，不互相打断）。
 *   4. 同一扇窗同一结果 3s 内不重复播报。
 *   5. 排队最多 4 条，超过 10s 未播出的过期作废。
 *   6. 车窗播报默认全部关闭：总开关 voice_gate_window 是唯一闸门（拦截不回写子项），
 *      车主在车身页「车窗」页签里打开总开关并点开对应开关才生效。
 */
public class WindowStateManager {

    private static final String TAG = "WindowStateManager";

    /** 与数组下标一一对应：0=主驾 1=副驾 2=左后 3=右后 */
    private static final String[] POS = {"fl", "fr", "rl", "rr"};
    private static final String[] NAMES = {"主驾车窗", "副驾车窗", "左后车窗", "右后车窗"};

    private static final long SETTLE_MS = 500;
    private static final long COALESCE_MS = 800;
    private static final long QUEUE_TTL_MS = 10000;
    private static final long DUP_GUARD_MS = 3000;
    private static final long DRAIN_TICK_MS = 250;
    private static final long MIN_SUBMIT_GAP_MS = 400;
    private static final int QUEUE_MAX = 4;

    private static final Pattern P_CHANGE = Pattern.compile(
            "INFO_ID_WINDOW_(FL|FR|RL|RR)\\)\\s*funcValue\\(([\\d.]+)\\)");
    private static final Pattern P_READ = Pattern.compile(
            "INFO_ID_WINDOW_(FL|FR|RL|RR)\\b.*?return\\s+funValue\\((0x[0-9a-fA-F]+)\\)");

    private final Context context;
    private final VehicleVoicePlayer player;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final int[] lastVal = {-1, -1, -1, -1};
    private final long[] lastChangeAt = {0, 0, 0, 0};
    private final boolean[] settlePending = {false, false, false, false};
    private final long[] lastAnnounceAt = {0, 0, 0, 0};
    private final int[] lastAnnounceTarget = {-1, -1, -1, -1};

    private static class Ev {
        final int idx;
        final boolean open; // true=打开(100) false=关好(0)
        final long ts;
        Ev(int idx, boolean open, long ts) {
            this.idx = idx;
            this.open = open;
            this.ts = ts;
        }
    }

    private final List<Ev> pending = new ArrayList<>();
    private final List<Ev> queue = new ArrayList<>();
    private boolean flushScheduled = false;
    private boolean drainScheduled = false;
    private long lastSubmitAt = 0;

    public WindowStateManager(Context context, VehicleVoicePlayer player) {
        this.context = context;
        this.player = player;
    }

    private SharedPreferences prefs() {
        return PrefUtils.getAppPreferences(context);
    }

    /** 服务里每读到一行 logcat 就喂进来（调用方已做关键字过滤）。 */
    public void onLogLine(String line) {
        if (line == null) return;
        try {
            int idx = -1;
            int val = -1;
            Matcher m = P_CHANGE.matcher(line);
            if (m.find()) {
                idx = posIndex(m.group(1));
                val = Math.round(Float.parseFloat(m.group(2)));
            } else {
                m = P_READ.matcher(line);
                if (m.find()) {
                    idx = posIndex(m.group(1));
                    val = (int) Long.parseLong(m.group(2).substring(2), 16);
                }
            }
            if (idx < 0 || val < 0) return;
            if (val > 100) val = 100;
            handleValue(idx, val);
        } catch (Throwable t) {
            Log.w(TAG, "onLogLine parse error: " + t);
        }
    }

    private static int posIndex(String pos) {
        for (int i = 0; i < POS.length; i++) {
            if (POS[i].equalsIgnoreCase(pos)) return i;
        }
        return -1;
    }

    private void handleValue(final int idx, int val) {
        long now = System.currentTimeMillis();
        if (lastVal[idx] == val) {
            // 值没变：不重复调度到位检查
            return;
        }
        lastVal[idx] = val;
        lastChangeAt[idx] = now;

        if (val == 0 || val == 100) {
            if (settlePending[idx]) return;
            settlePending[idx] = true;
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    settlePending[idx] = false;
                    long t = System.currentTimeMillis();
                    if (lastVal[idx] != 0 && lastVal[idx] != 100) return;
                    if (t - lastChangeAt[idx] < SETTLE_MS - 30) return;
                    boolean open = lastVal[idx] == 100;
                    onReached(idx, open, t);
                }
            }, SETTLE_MS);
        }
    }

    private boolean itemEnabled(int idx, boolean open) {
        try {
            SharedPreferences p = prefs();
            if (!p.getBoolean("voice_master_switch", true)) return false;
            if (!p.getBoolean("voice_gate_window", false)) return false;
            String key = "voice_enable_window_" + POS[idx] + (open ? "" : "_close");
            return p.getBoolean(key, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean allEnabled(boolean open) {
        try {
            SharedPreferences p = prefs();
            if (!p.getBoolean("voice_master_switch", true)) return false;
            if (!p.getBoolean("voice_gate_window", false)) return false;
            String key = open ? "voice_enable_window_all_open" : "voice_enable_window_all_close";
            return p.getBoolean(key, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private void onReached(int idx, boolean open, long now) {
        int target = open ? 100 : 0;
        if (lastAnnounceTarget[idx] == target && now - lastAnnounceAt[idx] < DUP_GUARD_MS) return;
        if (!itemEnabled(idx, open)) {
            AppLogger.diag("车窗播报", "skip " + POS[idx] + (open ? "_open" : "_close") + " 开关关闭");
            return;
        }
        lastAnnounceAt[idx] = now;
        lastAnnounceTarget[idx] = target;

        pending.add(new Ev(idx, open, now));
        AppLogger.diag("车窗播报", "reached " + POS[idx] + (open ? "_open" : "_close"));
        if (!flushScheduled) {
            flushScheduled = true;
            handler.postDelayed(flushRunnable, COALESCE_MS);
        }
    }

    private final Runnable flushRunnable = new Runnable() {
        @Override
        public void run() {
            flushScheduled = false;
            if (pending.isEmpty()) return;
            List<Ev> batch = new ArrayList<>(pending);
            pending.clear();
            long now = System.currentTimeMillis();

            // 四窗同向 → 合并成「车窗全都打开了 / 车窗全都关好了」
            if (batch.size() == 4) {
                boolean open0 = batch.get(0).open;
                boolean same = true;
                boolean[] seen = new boolean[4];
                for (Ev e : batch) {
                    if (e.open != open0) { same = false; break; }
                    seen[e.idx] = true;
                }
                for (boolean s : seen) if (!s) same = false;
                if (same) {
                    if (allEnabled(open0)) {
                        enqueue(-1, open0, now);
                        drain();
                        return;
                    }
                    // 全部车窗合并句被关掉 → 退回逐条播
                }
            }
            for (Ev e : batch) enqueue(e.idx, e.open, now);
            drain();
        }
    };

    private void enqueue(int idx, boolean open, long now) {
        // 同一条已在队列里就不重复加
        for (Ev e : queue) {
            if (e.idx == idx && e.open == open) return;
        }
        queue.add(new Ev(idx, open, now));
        while (queue.size() > QUEUE_MAX) queue.remove(0);
    }

    private void drain() {
        if (queue.isEmpty()) return;
        long now = System.currentTimeMillis();
        // 过期作废
        for (int i = queue.size() - 1; i >= 0; i--) {
            if (now - queue.get(i).ts > QUEUE_TTL_MS) {
                AppLogger.diag("车窗播报", "expired " + label(queue.get(i)));
                queue.remove(i);
            }
        }
        if (queue.isEmpty()) return;
        if (now - lastSubmitAt < MIN_SUBMIT_GAP_MS || player.isVoiceChannelBusy()) {
            scheduleDrain();
            return;
        }
        Ev e = queue.remove(0);
        lastSubmitAt = now;
        submit(e);
        if (!queue.isEmpty()) scheduleDrain();
    }

    private void scheduleDrain() {
        if (drainScheduled) return;
        drainScheduled = true;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                drainScheduled = false;
                drain();
            }
        }, DRAIN_TICK_MS);
    }

    private void submit(Ev e) {
        String file;
        String text;
        if (e.idx < 0) {
            file = e.open ? "window_all_open.mp3" : "window_all_close.mp3";
            text = e.open ? "车窗全都打开了" : "车窗全都关好了";
        } else {
            file = "window_" + POS[e.idx] + (e.open ? "_open" : "_close") + ".mp3";
            text = NAMES[e.idx] + (e.open ? "已打开" : "已关好");
        }
        AppLogger.diag("车窗播报", "play " + file);
        player.play(file, text, VoiceArbiter.PRIORITY_P2_DOOR);
    }

    private String label(Ev e) {
        return e.idx < 0 ? ("all_" + (e.open ? "open" : "close"))
                : (POS[e.idx] + (e.open ? "_open" : "_close"));
    }

    /** 服务销毁时清空排队与定时任务。 */
    public void release() {
        handler.removeCallbacksAndMessages(null);
        pending.clear();
        queue.clear();
        flushScheduled = false;
        drainScheduled = false;
    }
}
