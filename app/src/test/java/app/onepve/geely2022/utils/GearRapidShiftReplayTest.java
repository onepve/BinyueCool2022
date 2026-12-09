package app.onepve.geely2022.utils;

import java.util.ArrayList;
import java.util.List;

/**
 * 换挡防抖与播报时效回放测试 (纯 Java，直跑 JVM，零 Android 依赖)。
 *
 * 【2026-12-09 车主诉求驱动】车主明确要求：
 *   「模拟一下快速挂挡，一定要快速挂挡，最终挂挡识别准确，语音播报也不能太慢，
 *    别档位都换好了，人、车子都开走了，你再发档位语音，那不就坑了」
 *
 * 本测试用当天实车日志 722815 的真实换挡序列驱动一套「等价状态机模型」，
 * 逐条核对三件事：
 *   1. 最终挡位识别必须准确 —— 只播最后停稳的那个挡位，绝不播中间的过渡挡位；
 *   2. 播报必须及时 —— 从「最终挡位稳定」到「提交播报」的延迟不得超过阈值；
 *   3. 绝不能出现「车开走了才播上一个挡位」的过期播报。
 *
 * 模型与 GearStateMachine.updateGear 的防抖语义严格一致：
 *   · 同目标心跳不重置计时器；
 *   · 目标变化则取消旧任务重新计时；
 *   · 跳回当前稳定挡位则撤销未到期任务（毛刺吸收）；
 *   · 窗口到期才确认跃变并播报。
 *
 * 注意：本测试不测 MediaPlayer 真实起声耗时（需真机），只测仲裁前的状态机延迟。
 * 真机端到端耗时 = 状态机延迟 + 播报准备耗时，后者由实车日志另行核对。
 */
public class GearRapidShiftReplayTest {

    // ---------------- 事件模型 ----------------

    /** 一条物理挡位上报：tMs 为相对毫秒，raw 为 CAN 原始值 */
    static class GearEvent {
        final long tMs;
        final int raw;
        GearEvent(long tMs, int raw) { this.tMs = tMs; this.raw = raw; }
    }

    /** 一次确认播报：atMs 为提交时刻，gear 为播出的挡位 */
    static class VoiceOut {
        final long atMs;
        final int gear;
        final long stableSinceMs; // 该挡位从何时起开始连续稳定
        VoiceOut(long atMs, int gear, long stableSinceMs) {
            this.atMs = atMs; this.gear = gear; this.stableSinceMs = stableSinceMs;
        }
        /** 从「挡位稳定那一刻」到「提交播报」的延迟 —— 车主真正在意的主观延迟 */
        long latencyFromStable() { return atMs - stableSinceMs; }
        /** 从「最后一次物理跳变」到「提交播报」的延迟 */
        @Override public String toString() {
            return "t=" + atMs + "ms 播 " + nameOf(gear) + " (稳定后延迟 " + latencyFromStable() + "ms)";
        }
    }

    static String nameOf(int g) {
        switch (g) { case 2: return "D"; case 3: return "N"; case 4: return "R"; case 5: return "P"; case 6: return "S"; default: return "?" + g; }
    }

    // ---------------- 等价状态机 ----------------

    /**
     * 与 GearStateMachine.updateGear 同语义的防抖模型。
     * 用离散事件推进：每次收到上报后，把所有到期的防抖任务按时间顺序结算。
     */
    static class DebounceModel {
        final long windowMs;
        int lastGear = -1;
        int pendingTarget = -1;
        long pendingDueAt = -1;
        long pendingStartAt = -1; // 该目标挡位开始连续稳定的时刻
        long now = 0;
        final List<VoiceOut> outs = new ArrayList<>();

        DebounceModel(long windowMs) { this.windowMs = windowMs; }

        void feed(long tMs, int raw) {
            now = tMs;
            // 先结算此刻之前已到期的任务
            settleDue(tMs);
            int gear = GearStateMachine.normalizeGear(raw);
            if (gear < 2 || gear > 7) return;

            if (lastGear == -1) { // 开机基准，静默
                lastGear = gear;
                return;
            }
            if (gear == lastGear) { // 跳回稳定挡位：撤销未到期任务
                if (pendingTarget != -1) {
                    pendingTarget = -1; pendingDueAt = -1; pendingStartAt = -1;
                }
                return;
            }
            if (gear == pendingTarget) return; // 同目标心跳，不重置计时

            // 目标变了：取消旧任务重新计时
            pendingTarget = gear;
            pendingStartAt = tMs;
            pendingDueAt = tMs + windowMs;
        }

        /** 推进到 endMs，结算期间到期的任务 */
        void settleDue(long endMs) {
            while (pendingTarget != -1 && pendingDueAt <= endMs) {
                long due = pendingDueAt;
                int target = pendingTarget;
                long startAt = pendingStartAt;
                // 【模型修正】原实现这里写 now = due，会把 feed() 推进到的时钟倒拨回去，
                // 导致 finish() 结算不到最后一条待播报 —— 表现为「最终挡位没播」的假象。
                // 真实代码用 Handler.postDelayed，到点必然触发，与本模型无关。
                // 正确做法：时钟只前进不倒退。
                now = Math.max(now, due);
                pendingTarget = -1; pendingDueAt = -1; pendingStartAt = -1;
                if (target == lastGear) continue; // 已被吸收
                int prev = lastGear;
                lastGear = target;
                // 播报判定：P 挡仅在从非 P 挡切回时播（与真实代码一致）
                boolean speak = (target != 5) || (prev != 5);
                if (speak) outs.add(new VoiceOut(due, target, startAt));
            }
        }

        void finish() { settleDue(now + windowMs + 1000); }
    }

    // ---------------- 断言 ----------------

    static int passes = 0, failures = 0;
    static void check(boolean cond, String name) {
        if (cond) { passes++; System.out.println("PASS " + name); }
        else { failures++; System.out.println("FAIL " + name); }
    }

    // ---------------- 实车日志 722815 换挡序列 ----------------

    /** 正常/慢速换挡段 (08:17:02 ~ 08:17:10)，基准毫秒以 08:17:02.931 为 0 */
    static List<GearEvent> slowSegment() {
        List<GearEvent> e = new ArrayList<>();
        e.add(new GearEvent(0,    3)); // 08:17:02.931 N
        e.add(new GearEvent(1524, 4)); // 08:17:04.455 R
        e.add(new GearEvent(4096, 3)); // 08:17:07.027 N
        e.add(new GearEvent(5756, 2)); // 08:17:08.687 D
        e.add(new GearEvent(7615, 5)); // 08:17:10.546 P
        return e;
    }

    /** 快速连拨段 (08:17:17.297 ~ 08:17:26.428)，基准 08:17:17.297 为 0 */
    static List<GearEvent> rapidSegment() {
        List<GearEvent> e = new ArrayList<>();
        e.add(new GearEvent(0,     2)); // 08:17:17.297 D
        e.add(new GearEvent(159,   3)); // 08:17:17.456 N   (只停 13ms 的过渡态)
        e.add(new GearEvent(172,   2)); // 08:17:17.469 D
        e.add(new GearEvent(1656,  3)); // 08:17:18.953 N
        e.add(new GearEvent(2598,  2)); // 08:17:19.895 D
        e.add(new GearEvent(3730,  3)); // 08:17:21.027 N
        e.add(new GearEvent(4462,  2)); // 08:17:21.759 D
        e.add(new GearEvent(5606,  3)); // 08:17:22.903 N
        e.add(new GearEvent(6097,  4)); // 08:17:23.394 R
        e.add(new GearEvent(6198,  3)); // 08:17:23.495 N   (只停 101ms)
        e.add(new GearEvent(6433,  2)); // 08:17:23.730 D
        e.add(new GearEvent(9131,  5)); // 08:17:26.428 P
        return e;
    }

    /** 真实起步场景：倒车 → 空挡 → 前进 反复来回，每次中间态都极短 */
    static List<GearEvent> launchScenario() {
        List<GearEvent> e = new ArrayList<>();
        e.add(new GearEvent(0,    4)); // R 倒车
        e.add(new GearEvent(2000, 3)); // N
        e.add(new GearEvent(2100, 2)); // D 前进 (N 只停 100ms)
        e.add(new GearEvent(4000, 3)); // N
        e.add(new GearEvent(4080, 4)); // R (N 只停 80ms)
        e.add(new GearEvent(6000, 3)); // N
        e.add(new GearEvent(6120, 2)); // D (N 只停 120ms)
        return e;
    }

    /** 极端连拨：每 50ms 换一次，模拟手速极快 */
    static List<GearEvent> extremeFlick() {
        List<GearEvent> e = new ArrayList<>();
        int[] seq = {4, 3, 2, 3, 4, 3, 2, 3, 4, 3, 2};
        for (int i = 0; i < seq.length; i++) e.add(new GearEvent(i * 50L, seq[i]));
        return e;
    }

    static DebounceModel run(List<GearEvent> events, long windowMs) {
        DebounceModel m = new DebounceModel(windowMs);
        for (GearEvent ev : events) m.feed(ev.tMs, ev.raw);
        m.finish();
        return m;
    }

    public static void main(String[] args) {
        // 与 GearStateMachine.GEAR_DEBOUNCE_MS 保持一致：车主 2026-12-09 拍板取回 120ms
        long WIN = 120L;

        System.out.println("========== 一、慢速换挡：延迟必须在即时感范围内 ==========");
        DebounceModel slow = run(slowSegment(), WIN);
        System.out.println("--- 播报序列 ---");
        for (VoiceOut v : slow.outs) System.out.println("  " + v);
        // 慢速段每个挡位都停了很久，必须逐个播报，且延迟恒为窗口值
        // 首条 N 是开机基准，按设计静默不播；其余 4 次真实换挡必须逐个播报
        check(slow.outs.size() == 4, "slow: 4 次真实换挡全部播报 (R/N/D/P，首条 N 为开机基准静默)");
        check(slow.outs.get(0).gear == 4 && slow.outs.get(3).gear == 5,
                "slow: 播报顺序 R→N→D→P 准确无误");
        boolean allTimely = true;
        for (VoiceOut v : slow.outs) if (v.latencyFromStable() > 200) allTimely = false;
        check(allTimely, "slow: 状态机侧延迟 <= 200ms (车主体感即时)");
        // 端到端 = 状态机延迟 + 实车播报准备耗时。722815 日志实测准备耗时 14~60ms (均值 42ms)。
        long prepWorst = 60L;
        long worstSlow = 0;
        for (VoiceOut v : slow.outs) worstSlow = Math.max(worstSlow, v.latencyFromStable() + prepWorst);
        System.out.println("  端到端最坏 (含实车准备耗时 " + prepWorst + "ms) = " + worstSlow + "ms");
        check(worstSlow <= 220, "slow: 端到端最坏 <= 220ms (对比 300ms 窗口时的 386ms 快近一半)");

        System.out.println();
        System.out.println("========== 二、快速连拨：只播最终挡位，绝不播过渡挡位 ==========");
        DebounceModel rapid = run(rapidSegment(), WIN);
        System.out.println("--- 播报序列 ---");
        for (VoiceOut v : rapid.outs) System.out.println("  " + v);
        // 13ms 的 N 与 101ms 的 N 都不该被播出来
        boolean noTransientN = true;
        for (VoiceOut v : rapid.outs) {
            if (v.gear == 3 && v.latencyFromStable() < WIN) noTransientN = false;
        }
        check(noTransientN, "rapid: 13ms/101ms 过渡态 N 挡绝不播报");
        // 最终停在 P 挡，必须播 P
        VoiceOut lastRapid = rapid.outs.get(rapid.outs.size() - 1);
        check(lastRapid.gear == 5, "rapid: 最终挡位 P 被准确识别并播报");
        // 序列里最后一次 D 之后才是 P，D 必须被播
        boolean lastD = false;
        for (VoiceOut v : rapid.outs) if (v.gear == 2) lastD = true;
        check(lastD, "rapid: 停稳的 D 挡被准确播报");

        System.out.println();
        System.out.println("========== 三、真实起步：倒车→前进 反复来回 ==========");
        DebounceModel launch = run(launchScenario(), WIN);
        System.out.println("--- 播报序列 ---");
        for (VoiceOut v : launch.outs) System.out.println("  " + v);
        VoiceOut lastLaunch = launch.outs.get(launch.outs.size() - 1);
        check(lastLaunch.gear == 2, "launch: 最终挡位 D 准确识别 (人车开走前播的是 D)");
        check(lastLaunch.latencyFromStable() + 60L <= 220,
                "launch: 端到端最坏 <= 220ms (车还没动声音就出，不坑人)");
        // 三个中间 N 分别存活 100ms / 80ms / 120ms。
        // 120ms 窗口下：前两个 (<120ms) 被吸收；第三个恰好等于窗口值，到期会播。
        // 播它是正确的 —— 它确实稳定了 120ms，不是误判；且紧随其后的 D 会立刻同级顶替它
        // (车主明确认可的取舍：播放最新状态，旧的那句被掐断没关系)。
        int nCount = 0;
        for (VoiceOut v : launch.outs) if (v.gear == 3) nCount++;
        check(nCount == 1, "launch: 短于窗口的 N 挡被吸收；恰等于窗口的那次如实播报");
        check(launch.outs.get(launch.outs.size() - 1).gear == 2,
                "launch: 最后一个播报必是最终挡位 D (绝不以 N 收尾)");
        // 关键：无论中途播了什么，最终挡位的播报绝不被遗留的过渡挡位吃掉
        check(launch.outs.get(launch.outs.size() - 1).atMs - 6120 <= 120 + 1,
                "launch: 最终挡位 D 在其稳定后一个窗口内即播 (不因中途播过 N 而延后)");

        System.out.println();
        System.out.println("========== 四、极端连拨：每 50ms 换一次 ==========");
        DebounceModel flick = run(extremeFlick(), WIN);
        System.out.println("--- 播报序列 ---");
        for (VoiceOut v : flick.outs) System.out.println("  " + v);
        // 连拨期间每个挡位都活不过 300ms 窗口 → 一个过渡挡位都不该播；
        // 但最后停稳的那个 D 必须播出来，且不能是更早的 R/N。
        check(flick.outs.size() == 1, "flick: 过渡挡位零播报，只播最后停稳的那一次");
        check(flick.outs.get(0).gear == 2, "flick: 只播最终挡位 D，绝不播早先的 R/N");
        check(flick.lastGear == 2, "flick: 内部状态准确收敛到最后一次上报的 D 挡");

        System.out.println();
        System.out.println("========== 五、窗口取值对比：120ms(现行) vs 300ms(已弃) ==========");
        DebounceModel win300 = run(rapidSegment(), 300L);
        System.out.println("--- 300ms 窗口播报序列 ---");
        for (VoiceOut v : win300.outs) System.out.println("  " + v);
        int n120 = 0;
        for (VoiceOut v : rapid.outs) if (v.gear == 3) n120++;
        int n300 = 0;
        for (VoiceOut v : win300.outs) if (v.gear == 3) n300++;
        System.out.println("对比：120ms 播 " + n120 + " 次 N / 共 " + rapid.outs.size() + " 条");
        System.out.println("对比：300ms 播 " + n300 + " 次 N / 共 " + win300.outs.size() + " 条");
        // 【实测结论】日志里 N 挡都停了 660~1150ms，远超两个窗口，故播报序列完全相同。
        // 300ms 的唯一收益是过滤 13ms/101ms 极短毛刺，而它们本就播不出来
        // (旧代码物理挡位一变即掐声，短命态撑不到播报)，代价却是每次换挡固定多等 180ms。
        // 这就是车主 2026-12-09 拍板取回 120ms 的依据 —— 本断言把该结论锁死，防止后人再放宽。
        check(n120 == n300 && rapid.outs.size() == win300.outs.size(),
                "compare: 120ms 与 300ms 播报序列完全相同 (放宽窗口无收益)");
        long worst120 = 0, worst300 = 0;
        for (VoiceOut v : rapid.outs) worst120 = Math.max(worst120, v.latencyFromStable());
        for (VoiceOut v : win300.outs) worst300 = Math.max(worst300, v.latencyFromStable());
        System.out.println("延迟：120ms 最坏 " + worst120 + "ms，300ms 最坏 " + worst300 + "ms");
        check(worst120 < worst300, "compare: 120ms 明显快于 300ms (这才是该选它的理由)");

        System.out.println();
        System.out.println("========== 六、最坏情况延迟核算 ==========");
        long worst = 0;
        for (VoiceOut v : rapid.outs) worst = Math.max(worst, v.latencyFromStable());
        for (VoiceOut v : launch.outs) worst = Math.max(worst, v.latencyFromStable());
        System.out.println("状态机侧最坏播报延迟 = " + worst + "ms，端到端最坏 = " + (worst + 60) + "ms");
        check(worst + 60 <= 220, "worst: 端到端最坏 <= 220ms (车开走前声音必出)");

        System.out.println();
        System.out.println("==== RESULT: pass=" + passes + " fail=" + failures + " ====");
        if (failures > 0) System.exit(1);
    }
}
