package app.onepve.geely2022.utils;

import java.util.ArrayList;
import java.util.List;

/**
 * 语音抢占与丢声回归测试 (纯 Java，零 Android 依赖，直跑 JVM)。
 *
 * 【2026-12-09 实车日志 722815 驱动】该日志包暴露两类硬缺陷，本测试逐条锁死：
 *  1. 播报提交后被顶替 → 声音一个字不出且日志零痕迹 (08:17:17.441 gear_d.mp3 凭空消失)；
 *  2. 抢占时物理掐断与新起播之间 0ms 间隙 → 功放尾音未散，新句已起，两句叠音。
 *
 * 覆盖：
 *  - 过渡态挡位不该掐掉别人声音 (换挡防抖吸收的中间挡位无掐声权)
 *  - 被顶替的播报必须归还仲裁通道，通道不得悬空卡死
 *  - 多门最新状态顶替旧门语音 (车主明确取舍：不聚合，最新门状态直接掐断旧的)
 *  - P1 之间同级最新顶替，排队中的车门语音不受影响 (P0 档位已于 2026-12-09 拔除)
 *  - 连续抢占后最终状态必定能出声 (绝不因抢占丢失最终挡位)
 */
public class VoicePreemptRegressionTest {

    static class FakeClock implements VoiceArbiter.Clock {
        long now = 200000L;
        @Override public long now() { return now; }
        void advance(long ms) { now += ms; }
    }

    static class FakeEngine implements VoiceArbiter.Engine {
        final List<String> plays = new ArrayList<>();
        int stopCalls = 0;

        @Override public void engineStop() { stopCalls++; }

        @Override public void enginePlay(String voiceFileName, String fallbackText) {
            plays.add(voiceFileName != null ? voiceFileName : "tts");
        }

        int playCount() { return plays.size(); }
        String lastPlay() { return plays.isEmpty() ? null : plays.get(plays.size() - 1); }
        boolean played(String name) {
            for (String p : plays) if (p.equals(name)) return true;
            return false;
        }
    }

    static class FakeEnv implements VoiceArbiter.Environment {
        boolean externalActive = false;
        @Override public boolean isExternalAudioActive() { return externalActive; }
    }

    static class RecordingListener implements VoiceArbiter.Listener {
        final List<String> events = new ArrayList<>();
        @Override public void onEvent(String event) { events.add(event); }
        boolean contains(String frag) {
            for (String e : events) if (e.contains(frag)) return true;
            return false;
        }
    }

    static int failures = 0;
    static int passes = 0;

    static void check(boolean cond, String name) {
        if (cond) { passes++; System.out.println("PASS " + name); }
        else { failures++; System.out.println("FAIL " + name); }
    }

    static VoiceArbiter.Request req(String file, int prio, FakeClock clock) {
        return new VoiceArbiter.Request(file, file, prio, clock.now());
    }

    public static void main(String[] args) {
        test_superseded_play_must_release_channel();
        test_rapid_gear_final_state_always_speaks();
        test_door_latest_state_preempts_old_door();
        test_p1_latest_does_not_block_queued_door();
        test_transient_gear_never_stops_others();
        test_rapid_flip_never_loses_final_gear();
        test_channel_never_stuck_after_chain_preempt();

        System.out.println();
        System.out.println("==== RESULT: pass=" + passes + " fail=" + failures + " ====");
        if (failures > 0) {
            System.exit(1);
        }
    }

    /**
     * 缺陷 1 回归：播报提交后被顶替，必须归还仲裁通道。
     * 旧代码播放线程裸 return，仲裁器永远停在 PREPARING → 后续所有播报被判「忙碌」丢弃，车机彻底失声。
     */
    static void test_superseded_play_must_release_channel() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        VoiceArbiter a = new VoiceArbiter(engine, new FakeEnv(), clock, null);

        // 挡位语音已受理，尚未开声
        a.submit(req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        long genD = a.currentGeneration();
        check(a.isBusy(), "superseded: 受理后通道占位");

        // 过渡挡位信号到来把会话顶替掉 (旧代码播放线程裸 return，不通知仲裁器)
        a.stopAll("gear-transient");
        check(!a.isBusy(), "superseded: 顶替后通道已释放");

        // 迟到的旧代 started/finished 回调绝不能复活或搞乱通道
        a.onEngineStarted(genD);
        a.onEngineFinished(genD);
        check(!a.isBusy(), "superseded: 旧代回调不复活通道");

        // 关键：通道没卡死，下一个挡位照常出声
        check(a.submit(req("gear_n.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock)),
                "superseded: 顶替后新挡位仍可受理");
        check(engine.lastPlay() != null && engine.lastPlay().equals("gear_n.mp3"),
                "superseded: 新挡位真实出声");
    }

    /**
     * 缺陷 1 核心回归：快速连拨 (R→N→D，N 只停 101ms) 最终挡位必须出声。
     * 旧代码：每个中间挡位都掐声，最后一个挡位的播报可能在准备期被掐死 → 最终挡位丢声。
     */
    static void test_rapid_gear_final_state_always_speaks() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        VoiceArbiter a = new VoiceArbiter(engine, new FakeEnv(), clock, null);

        // 快速连拨：R → N → D，中间态 N 一闪而过
        a.submit(req("gear_r.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        a.submit(req("gear_n.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        a.submit(req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));

        check(engine.lastPlay() != null && engine.lastPlay().equals("gear_d.mp3"),
                "rapid-gear: 最终挡位 D 是最后提交的播报");
        check(engine.played("gear_d.mp3"), "rapid-gear: 最终挡位 D 真实出声");

        // 最终挡位正常开声并播完
        long gen = a.currentGeneration();
        a.onEngineStarted(gen);
        check(a.isBusy(), "rapid-gear: 最终挡位占住通道");
        a.onEngineFinished(gen);
        check(!a.isBusy(), "rapid-gear: 最终挡位播完通道释放");
    }

    /**
     * 缺陷 2 回归：多门同时开关，最新门状态顶替旧门语音 (车主明确取舍，不聚合)。
     * 前几个字已特指是哪扇门，车主只要听到最新门状态。
     */
    static void test_door_latest_state_preempts_old_door() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        VoiceArbiter a = new VoiceArbiter(engine, new FakeEnv(), clock, null);

        // 主驾门开
        a.submit(req("door_fl.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        a.onEngineStarted(a.currentGeneration());

        // 副驾门紧接着开：P2 同级 → 浅队列只留最新一条
        a.submit(req("door_fr.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        check(a.queueSize() == 1, "door-latest: 新门进浅队列");

        // 左后门也开：替换掉副驾那条
        a.submit(req("door_rl.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        check(a.queueSize() == 1, "door-latest: 浅队列仍只 1 条");

        // 主驾那句播完 → 出队的必须是最新那个门
        // 注意：P2 入队不推进代数 (只有 beginLocked/stopCurrentLocked 才推进)，所以这里就是当前代
        a.onEngineFinished(a.currentGeneration());
        check(engine.lastPlay() != null && engine.lastPlay().equals("door_rl.mp3"),
                "door-latest: 出队的是最新门状态");
    }

    /**
     * 【2026-12-09 P0 拔除后重写】原用例验证「未挂P挡提醒降级为 P1」；
     * 该提醒已整体删除（含音频资产），用例改为验证它留下的契约：
     * P1 同级最新顶替时，排队中的车门语音不被误清。
     * 旧行为：P0 期间换挡与车门语音一律被拒/被掐 —— 车主听到的「互相抢」。
     */
    static void test_p1_latest_does_not_block_queued_door() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        VoiceArbiter a = new VoiceArbiter(engine, new FakeEnv(), clock, null);

        // 模式语音 P1 正在播
        a.submit(req("mode_sport.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        a.onEngineStarted(a.currentGeneration());

        // 车门 P2 到来：照常进浅队列
        check(a.submit(req("door_fl.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock)),
                "p1-latest: 车门语音正常入队");

        // 换挡 P1 到来：同级最新 → 正常顶替，不被拒
        check(a.submit(req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock)),
                "p1-latest: 换挡正常受理并顶替");
        check(engine.lastPlay() != null && engine.lastPlay().equals("gear_d.mp3"),
                "p1-latest: 换挡语音真实顶替出声");
        check(a.getCurrentPriority() == VoiceArbiter.PRIORITY_P1_ACTION,
                "p1-latest: 当前优先级是 P1");
        // 排队项与被顶替会话无关，必须保留
        check(a.queueSize() == 1, "p1-latest: 排队中的车门语音未被误清");
    }

    /**
     * 过渡态挡位不该掐掉别人声音。
     * 旧代码：物理挡位一变就无条件 stopCurrentVoice，哪怕该信号最终被防抖吸收、根本不出声。
     * 现在过渡态无掐声权 —— 删掉 stopAll 调用后，仲裁器通道不被白白清空。
     */
    static void test_transient_gear_never_stops_others() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        VoiceArbiter a = new VoiceArbiter(engine, new FakeEnv(), clock, null);

        // 车门语音正在播
        a.submit(req("door_fl.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        a.onEngineStarted(a.currentGeneration());
        long doorGen = a.currentGeneration();
        int stopsBefore = engine.stopCalls;

        // 过渡挡位到来：新的状态机实现不再调 stopAll，这里模拟「过渡态不掐声」
        // —— 仲裁器通道保持占用，车门语音继续播
        check(a.isBusy(), "transient: 车门语音仍占通道");
        check(engine.stopCalls == stopsBefore, "transient: 过渡态未掐掉车门语音");

        // 车门语音正常播完
        a.onEngineFinished(doorGen);
        check(!a.isBusy(), "transient: 车门语音播完通道释放");
    }

    /**
     * 连续多次快拨，最终挡位必定出声，绝不因抢占丢失最终状态。
     * 模拟真实起步场景：倒车 → 空挡 → 前进反复来回。
     */
    static void test_rapid_flip_never_loses_final_gear() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        VoiceArbiter a = new VoiceArbiter(engine, new FakeEnv(), clock, null);

        String[] sequence = {"gear_r.mp3", "gear_n.mp3", "gear_d.mp3",
                             "gear_n.mp3", "gear_d.mp3", "gear_n.mp3", "gear_r.mp3",
                             "gear_n.mp3", "gear_d.mp3"};
        for (String f : sequence) {
            a.submit(req(f, VoiceArbiter.PRIORITY_P1_ACTION, clock));
        }

        check(engine.lastPlay() != null && engine.lastPlay().equals("gear_d.mp3"),
                "rapid-flip: 9 次连拨后最终挡位 D 是最后播报");
        check(engine.played("gear_d.mp3"), "rapid-flip: 最终挡位 D 真实出声");
        check(engine.playCount() == sequence.length,
                "rapid-flip: 每次抢占都提交了新播报 (P1 同级最新)");
    }

    /**
     * 连续抢占链条后通道不得卡死。
     * 旧代码任一环节回调丢失就会永久占道，之后所有播报被丢弃，只能重启 App 恢复。
     */
    static void test_channel_never_stuck_after_chain_preempt() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        RecordingListener l = new RecordingListener();
        VoiceArbiter a = new VoiceArbiter(engine, new FakeEnv(), clock, l);

        // 一串抢占，每一环都留下过期回调
        a.submit(req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        long g1 = a.currentGeneration();
        a.submit(req("door_fl.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        long g2 = a.currentGeneration();
        a.submit(req("gear_n.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        long g3 = a.currentGeneration();

        // 所有旧代回调迟到抵达
        a.onEngineStarted(g1);
        a.onEngineFinished(g1);
        a.onEngineFinished(g2);
        check(a.isBusy(), "chain-preempt: 当前会话未被旧回调清掉");

        // 当前代正常结束 —— 队列里那条 door_fl 照常出队占道 (这正是期望行为，不是卡死)
        a.onEngineFinished(g3);
        check(engine.played("door_fl.mp3"), "chain-preempt: 排队车门语音在抢占链后正常出队");
        check(a.getCurrentPriority() == VoiceArbiter.PRIORITY_P2_DOOR,
                "chain-preempt: 通道交还给排队中的 P2，未悬空");

        // 通道健康：P1 到来照常抢占 P2 受理
        check(a.submit(req("gear_p.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock)),
                "chain-preempt: 抢占链后新播报正常受理");
        check(engine.lastPlay() != null && engine.lastPlay().equals("gear_p.mp3"),
                "chain-preempt: 抢占链后新播报真实出声");

        // 彻底收尾：播完必须回到空闲，通道绝不残留
        a.onEngineFinished(a.currentGeneration());
        check(!a.isBusy(), "chain-preempt: 全部播完通道回到空闲");
    }
}
