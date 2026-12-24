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
 * 判定口径（一条规则，2026-12-22 定案）：
 *   1. 首个读到的值只当基线，不播报（开机/解锁时车窗本来就在原位）。
 *   2. 只有「先见过中间开度（1~99）、再到 0 或 100」才认定是一次真实动作并播报。
 *      中间开度 = 真的在动；直接跳到端点、没有中间帧的（解锁整车自检）只更新基线不播。
 *   3. 到达端点那一帧就是物理到位，不再等稳定时间，立刻进合并窗。
 *   4. 合并窗 0.4s 滑动、总封顶 1.2s：每来一扇新到位就重新计 0.4s，四窗同向到位 → 播
 *      「全部车窗已打开/已关好」；否则逐条排队播报（每条独立开关，播完一句再播下一句，不互相打断）。
 *      2026-12-22 126518 包实测：一键全开四窗到位跨度 526ms（主驾 38.645 → 左后 39.171），
 *      固定 0.4s 会把第一扇单独播掉，「车窗全都打开了」永远不触发；全关那次跨度 389ms 才碰巧合并。
 *      滑动后单独动一扇窗的延迟仍是 0.4s；人手分两次按（误差 1~2s）仍不合并，逐条播。
 *   5. 同一扇窗同一结果 3s 内不重复播报。
 *   6. 排队最多 4 条，超过 10s 未播出的过期作废。
 *   7. 车窗播报默认全部关闭：总开关 voice_gate_window 是唯一闸门（拦截不回写子项），
 *      车主在车身页「车窗」页签里打开总开关并点开对应开关才生效。
 */
public class WindowStateManager {

    private static final String TAG = "WindowStateManager";

    /** 与数组下标一一对应：0=主驾 1=副驾 2=左后 3=右后 */
    private static final String[] POS = {"fl", "fr", "rl", "rr"};
    private static final String[] NAMES = {"主驾车窗", "副驾车窗", "左后车窗", "右后车窗"};

    private static final long COALESCE_MS = 400;
    /** 合并窗总封顶：四窗到位再慢也不超过这个总等待，防一直拖。 */
    private static final long COALESCE_MAX_MS = 1200;
    private static final long QUEUE_TTL_MS = 10000;
    private static final long DUP_GUARD_MS = 3000;
    private static final long DRAIN_TICK_MS = 100;
    private static final long MIN_SUBMIT_GAP_MS = 200;
    private static final int QUEUE_MAX = 4;

    private static final Pattern P_CHANGE = Pattern.compile(
            "INFO_ID_WINDOW_(FL|FR|RL|RR)\\)\\s*funcValue\\(([\\d.]+)\\)");
    private static final Pattern P_READ = Pattern.compile(
            "INFO_ID_WINDOW_(FL|FR|RL|RR)\\b.*?return\\s+funValue\\((0x[0-9a-fA-F]+)\\)");

    private final Context context;
    private final VehicleVoicePlayer player;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final int[] lastVal = {-1, -1, -1, -1};
    // 「离开过端点」标记：读到中间开度(1~99)置 true，到达端点播报后清掉。
    // 首次读到的值只当基线；没有中间开度的直接跳端点（解锁整车自检）不播。
    private final boolean[] armed = {false, false, false, false};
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
    /** 本批第一条到位事件的时刻，用于给滑动合并窗封顶。 */
    private long pendingFirstAt = 0;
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
            // 值没变：不重复处理
            return;
        }
        lastVal[idx] = val;

        // 中间开度：窗真的在动，记「离开过端点」
        if (val > 0 && val < 100) {
            armed[idx] = true;
            return;
        }

        // 到达端点（0 或 100）：只有本次动作见过中间开度才播；否则只当基线更新（解锁自检）
        if (!armed[idx]) {
            AppLogger.diag("车窗播报", "初始状态 " + NAMES[idx] + "=" + val + "，没有中间状态，不播");
            return;
        }
        armed[idx] = false;
        onReached(idx, val == 100, now);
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
            AppLogger.diag("车窗播报", "跳过 " + NAMES[idx] + (open ? "已打开" : "已关好") + "（开关关着）");
            return;
        }
        lastAnnounceAt[idx] = now;
        lastAnnounceTarget[idx] = target;

        pending.add(new Ev(idx, open, now));
        AppLogger.diag("车窗播报", NAMES[idx] + (open ? "已打开" : "已关好") + "，准备播报");
        if (!flushScheduled) {
            flushScheduled = true;
            pendingFirstAt = now;
            handler.postDelayed(flushRunnable, COALESCE_MS);
        } else {
            // 滑动合并窗：每来一扇新到位的窗就把 0.4s 重新计时，总等待封顶 1.2s
            long remain = COALESCE_MAX_MS - (now - pendingFirstAt);
            if (remain > 0) {
                handler.removeCallbacks(flushRunnable);
                handler.postDelayed(flushRunnable, Math.min(COALESCE_MS, remain));
            }
        }
    }

    private final Runnable flushRunnable = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            // 还有窗在动（已离开端点、未到位）就再等 100ms：一键全开四窗先后到位，中途可能空 0.7s
            // 以上（126518 包 11:49 轮次 01.086 → 01.809 空 723ms），提前 flush 会拆成两批各 2 条，
            // 照样凑不出「车窗全都打开了」。总等待仍封顶 COALESCE_MAX_MS。
            if (pending.size() < 4 && pendingFirstAt > 0 && now - pendingFirstAt < COALESCE_MAX_MS) {
                boolean moving = false;
                for (int i = 0; i < 4; i++) {
                    if (armed[i]) { moving = true; break; }
                }
                if (moving) {
                    handler.postDelayed(this, 100);
                    return;
                }
            }
            flushScheduled = false;
            pendingFirstAt = 0;
            if (pending.isEmpty()) return;
            List<Ev> batch = new ArrayList<>(pending);
            pending.clear();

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
                AppLogger.diag("车窗播报", "排太久作废：" + label(queue.get(i)));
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
        AppLogger.diag("车窗播报", "开始播报 " + text + "（" + file + "）");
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
        pendingFirstAt = 0;
    }
}
