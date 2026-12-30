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
 * 判定口径（2026-12-30 车主定案：开按开度阈值、关只认完全关死）：
 *   1. 首个读到的值：落在端点（0/100）只当基线，不播报（开机/解锁时车窗本来就在原位）；
 *      正好读到途中（开机时这扇窗正在动）就先不定状态，看下一帧的上行/下行补一次播报。
 *   2. 开、关不对称（车主原话「超过 5% 就播报」只针对开；「关表示关好了，肯定是关到底才叫关好」）：
 *      - 开：开度超过 5% 就算「已打开」→ 播「X窗已打开」，开一道缝也有提示，不再等开到 100；
 *      - 关：必须完全关死（开度回到 0）才算「已关好」→ 播「X窗已关好」，降到 5% 以内但没关到底不算。
 *   3. 防误报：状态翻转那一帧若直接落在端点（0/100）、且之前没出现过中间开度（1~99），
 *      只更新状态不播报——解锁整车自检会把四窗一起报成端点，这种没有中间帧的跳变不算动作。
 *   4. 合并窗 0.4s 滑动、总封顶 1.2s：本批已排到两扇以上、且还有窗在动（最近 300ms 内有新开度）
 *      就每 100ms 再等一拍，凑齐四窗同向 → 播「车窗全都打开了/车窗全都关好了」，否则逐条排队播报。
 *      四窗一起动时 5% 阈值几乎同时越过（到达端点的错开 0.5~0.8s 在 5% 处只剩几十毫秒），
 *      原来「全开凑不齐合并句」的问题因此不再出现；单窗不在这里等，仍是 0.4s 逐条播。
 *   5. 同一扇窗同一结果 3s 内不重复播报；同一批里同一扇窗先开后关（手一抬一放）只留最后一条。
 *   6. 排队最多 4 条，超过 10s 未播出的过期作废。
 *   7. 车窗播报默认全部关闭：总开关 voice_gate_window 是唯一闸门（拦截不回写子项），
 *      车主在车身页「车窗」页签里打开总开关并点开对应开关才生效。
 */
public class WindowStateManager {

    private static final String TAG = "WindowStateManager";

    /** 与数组下标一一对应：0=主驾 1=副驾 2=左后 3=右后 */
    private static final String[] POS = {"fl", "fr", "rl", "rr"};
    private static final String[] NAMES = {"主驾车窗", "副驾车窗", "左后车窗", "右后车窗"};

    /** 开度阈值：超过这个数算「已打开」；关侧不设阈值，必须回到 0（完全关死）才播。 */
    private static final int OPEN_THRESHOLD = 5;

    private static final long COALESCE_MS = 400;
    /** 合并窗总封顶：四窗翻转再慢也不超过这个总等待，防一直拖。 */
    private static final long COALESCE_MAX_MS = 1200;
    private static final long QUEUE_TTL_MS = 10000;
    private static final long DUP_GUARD_MS = 3000;
    private static final long DRAIN_TICK_MS = 100;
    private static final long MIN_SUBMIT_GAP_MS = 200;
    /** 最近这么久之内收到过新开度，就算这扇窗还在动。 */
    private static final long MOVING_WINDOW_MS = 300;
    private static final int QUEUE_MAX = 4;

    private static final Pattern P_CHANGE = Pattern.compile(
            "INFO_ID_WINDOW_(FL|FR|RL|RR)\\)\\s*funcValue\\(([\\d.]+)\\)");
    private static final Pattern P_READ = Pattern.compile(
            "INFO_ID_WINDOW_(FL|FR|RL|RR)\\b.*?return\\s+funValue\\((0x[0-9a-fA-F]+)\\)");

    private final Context context;
    private final VehicleVoicePlayer player;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final int[] lastVal = {-1, -1, -1, -1};
    /** 当前状态：true=已打开（开度 > 5%），false=已关好（开度 ≤ 5%）。 */
    private final boolean[] openState = {false, false, false, false};
    /** 是否已拿到首个读数：首个读数只当基线，不播报。 */
    private final boolean[] hasBaseline = {false, false, false, false};
    /** 见过中间开度（1~99）：证明这扇窗真的在动，用来挡「解锁自检直接跳端点」的误播。 */
    private final boolean[] sawMid = {false, false, false, false};
    /** 开机第一帧正好读到中途（不在端点）：状态先不定，等下一帧看是上行还是下行。 */
    private final boolean[] undetermined = {false, false, false, false};
    private final int[] baseVal = {0, 0, 0, 0};
    /** 最近一次收到新开度的时刻，判断这扇窗还在不在动。 */
    private final long[] lastChangeAt = {0, 0, 0, 0};
    private final long[] lastAnnounceAt = {0, 0, 0, 0};
    private final int[] lastAnnounceTarget = {-1, -1, -1, -1};

    private static class Ev {
        final int idx;
        final boolean open; // true=已打开 false=已关好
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
    /** 本批第一条事件的时刻，用于给滑动合并窗封顶。 */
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
        lastChangeAt[idx] = now;

        boolean isOpen = val > OPEN_THRESHOLD;

        // 首个读数：落在端点就是确定状态；正好在途中（开机时这扇窗正在动）先只记方向，
        // 下一帧按上行/下行补一次播报（否则开着窗启动会漏掉这一下）
        if (!hasBaseline[idx]) {
            hasBaseline[idx] = true;
            if (val == 0 || val == 100) {
                openState[idx] = isOpen;
                AppLogger.diag("车窗播报", "初始状态 " + NAMES[idx] + "=" + val + "，不播");
                return;
            }
            undetermined[idx] = true;
            baseVal[idx] = val;
            sawMid[idx] = true;
            AppLogger.diag("车窗播报", "开机时 " + NAMES[idx] + " 正在途中=" + val + "，看下一帧方向");
            return;
        }
        if (undetermined[idx]) {
            undetermined[idx] = false;
            boolean rising = val > baseVal[idx];
            openState[idx] = isOpen;
            // 上行且已经越过 5% → 播「已打开」；下行且已经关到底（0）→ 播「已关好」
            if ((rising && isOpen) || (!rising && val == 0)) {
                sawMid[idx] = false;
                onFlip(idx, isOpen, now);
            }
            return;
        }

        // 中间开度：这扇窗真的在动
        if (val > 0 && val < 100) {
            sawMid[idx] = true;
        }

        // 开、关不对称（车主 2026-12-30 定）：
        //   开：开度越过 5% 就算打开 → 播「已打开」（开一道缝也有提示）
        //   关：必须完全关死（开度回到 0）才算关好 → 播「已关好」，停在半路不算
        boolean fireOpen;
        if (isOpen && !openState[idx]) {
            openState[idx] = true;
            fireOpen = true;
        } else if (val == 0 && openState[idx]) {
            openState[idx] = false;
            fireOpen = false;
        } else {
            return;
        }

        // 防误报：翻转那一帧直接落在端点上、且这之前没见过中间开度（解锁整车自检），只记状态不播
        if ((val == 0 || val == 100) && !sawMid[idx]) {
            AppLogger.diag("车窗播报", "初始状态 " + NAMES[idx] + "=" + val + "，没有中间状态，不播");
            return;
        }
        sawMid[idx] = false;
        onFlip(idx, fireOpen, now);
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

    private void onFlip(int idx, boolean open, long now) {
        int target = open ? 1 : 0;
        if (lastAnnounceTarget[idx] == target && now - lastAnnounceAt[idx] < DUP_GUARD_MS) return;
        if (!itemEnabled(idx, open)) {
            AppLogger.diag("车窗播报", "跳过 " + NAMES[idx] + (open ? "已打开" : "已关好") + "（开关关着）");
            return;
        }
        lastAnnounceAt[idx] = now;
        lastAnnounceTarget[idx] = target;

        // 本批里同一扇窗先开后关（手一抬一放）只留最后一条，不连播两句
        for (int i = pending.size() - 1; i >= 0; i--) {
            if (pending.get(i).idx == idx) pending.remove(i);
        }
        pending.add(new Ev(idx, open, now));
        AppLogger.diag("车窗播报", NAMES[idx] + (open ? "已打开" : "已关好") + "，准备播报");
        if (!flushScheduled) {
            flushScheduled = true;
            pendingFirstAt = now;
            handler.postDelayed(flushRunnable, COALESCE_MS);
        } else {
            // 滑动合并窗：每来一扇新翻转的窗就把 0.4s 重新计时，总等待封顶 1.2s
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
            // 已排到两扇以上、或还有别的窗在动（最近 300ms 内有新开度、又不在这批里），就再等 100ms：
            // 四窗一起动时 5% 阈值可能先后越过（126518 包 11:49 轮次首末隔 723ms），提前 flush 会拆批。
            // 只动一扇窗时不在这里等（没有同伴可等），仍是 0.4s 播；总等待封顶 COALESCE_MAX_MS。
            if (pendingFirstAt > 0 && now - pendingFirstAt < COALESCE_MAX_MS) {
                boolean movingOther = false;
                for (int i = 0; i < 4; i++) {
                    if (lastChangeAt[i] <= 0 || now - lastChangeAt[i] > MOVING_WINDOW_MS) continue;
                    boolean inPending = false;
                    for (Ev e : pending) {
                        if (e.idx == i) { inPending = true; break; }
                    }
                    if (!inPending) { movingOther = true; break; }
                }
                if (pending.size() >= 2 || movingOther) {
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
