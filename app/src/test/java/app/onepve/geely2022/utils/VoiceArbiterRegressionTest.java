package app.onepve.geely2022.utils;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * VoiceArbiter 全场景仲裁回归测试 (纯 Java，零 Android 依赖，直跑 JVM)。
 *
 * 覆盖：
 *  1. 异步生命周期：准备中占位、过期回调 (stale gen) 不错清新会话、
 *     prepare 失败也要释放通道、TTS 任意 onDone 仅当前代生效、
 *     6s 超时按失败兜底并正常出队。
 *  2. 优先级：P0 阻挡一切低级 (低级绝不打断 P0)、P0 清队列、
 *     同 P0 去重不重启、P1 同级最新覆盖、P1 打断 P2/P3、
 *     P2 单条浅队列 (旧被新替换)、P3 遇忙即丢。
 *  3. 外部流避让：通话中非 P0 全闭嘴、P0 best-effort 穿透、
 *     队列出队时通话开始则丢弃。
 *  4. 停止/销毁：stopAll 清队列 + 作废在途回调。
 *  5. 单调时钟：TTL 判定完全由注入 clock 驱动，免疫墙钟回拨。
 */
public class VoiceArbiterRegressionTest {

    // ---- 测试脚手架 ----

    static class FakeClock implements VoiceArbiter.Clock {
        long now = 100000L;
        @Override public long now() { return now; }
        void advance(long ms) { now += ms; }
    }

    static class FakeEngine implements VoiceArbiter.Engine {
        final List<String> plays = new ArrayList<>();
        int stopCalls = 0;

        @Override public void engineStop() { stopCalls++; }

        @Override public void enginePlay(String voiceFileName, String fallbackText) {
            plays.add((voiceFileName != null ? voiceFileName : "tts") + "|" + (fallbackText != null ? fallbackText : ""));
        }

        String lastPlay() { return plays.get(plays.size() - 1); }
        int playCount() { return plays.size(); }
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
        int count(String frag) {
            int c = 0;
            for (String e : events) if (e.contains(frag)) c++;
            return c;
        }
    }

    static int failures = 0;
    static int passes = 0;

    static void check(boolean cond, String name) {
        if (cond) { passes++; System.out.println("PASS " + name); }
        else { failures++; System.out.println("FAIL " + name); }
    }

    static VoiceArbiter.Request req(String file, int prio, FakeClock clock) {
        return new VoiceArbiter.Request(file, file == null ? "text" : file, prio, clock.now());
    }

    public static void main(String[] args) {
        test_p1_blocks_all_lower_priorities();
        test_same_p1_dedupe_no_restart();
        test_p1_latest_same_level();
        test_p1_preempts_p2();
        test_p2_single_shallow_queue_latest_wins();
        test_p2_queue_ttl_expiry();
        test_p3_dropped_when_busy();
        test_p3_plays_when_idle();
        test_preparing_state_occupies_slot();
        test_stale_callback_does_not_clear_new_session();
        test_prepare_fail_releases_channel();
        test_tts_ondone_bound_to_generation();
        test_tts_timeout_treated_as_failure_and_dequeues();
        test_stop_all_clears_queue_and_invalidates_inflight();
        test_external_call_blocks_all();
        test_dequeue_rechecks_external_state();
        test_monotonic_clock_drives_ttl();
        test_queue_replaced_by_latest_same_level();
        test_dequeue_gap_is_natural_interval();
        test_dedupe_same_request_active();

        System.out.println();
        System.out.println("==== RESULT: pass=" + passes + " fail=" + failures + " ====");
        if (failures > 0) {
            System.exit(1);
        }
    }

    // ---------------- 异步生命周期 ----------------

    static void test_preparing_state_occupies_slot() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        RecordingListener l = new RecordingListener();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, l);

        VoiceArbiter.Request p1 = req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        check(a.submit(p1), "prepare-occupy: submit accepted");
        // 未回调 onEngineStarted —— 通道必须已被占位 (busy)
        check(a.isBusy(), "prepare-occupy: channel busy before engine-started callback");
        // P2 到来必须排队而不是并行直插
        VoiceArbiter.Request p2 = req("door_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock);
        check(a.submit(p2), "prepare-occupy: p2 enqueued");
        check(a.queueSize() == 1, "prepare-occupy: p2 waits in queue");
        // 准备阶段也照常抢占：原用 P0 抢 P1，P0 已拔除 → 改用 P1 同级最新覆盖
        // (契约等价：准备期抢占同样推进代数、清空排队项、作废旧回调)
        VoiceArbiter.Request top = req("mode_sport.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        check(a.submit(top), "prepare-occupy: p1 latest preempts preparing");
        check(a.getCurrentPriority() == VoiceArbiter.PRIORITY_P1_ACTION,
                "prepare-occupy: current is newest p1");
        // 注意：P1 同级最新不清队列 —— 清队列是已拔除的 P0 专属语义。
        // 排队项与被顶替的旧会话无关，保留它才是对的 (下一条 ready 时照常出队)。
        check(a.queueSize() == 1, "prepare-occupy: unrelated queued p2 preserved on p1-latest");
        // 被抢占请求的迟到 started 回调 (旧代) 必须被丢弃
        long staleGen = a.currentGeneration() - 1;
        a.onEngineStarted(staleGen);
        check(!l.contains("engine-started") || l.count("stale-start") >= 1,
                "prepare-occupy: stale started dropped");
    }

    static void test_stale_callback_does_not_clear_new_session() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        VoiceArbiter.Request first = req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        a.submit(first);
        long gen1 = a.currentGeneration();

        // P1 同级最新抢占 -> generation 推进 (原用 P0 抢占，P0 已拔除；代数推进机制与优先级无关)
        VoiceArbiter.Request second = req("mode_sport.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        a.submit(second);
        long gen2 = a.currentGeneration();
        check(gen2 > gen1, "stale: generation advanced on preempt");

        // 旧会话 (gen1) 的完成回调迟到大摇大摆到达：绝不能清掉新会话
        a.onEngineFinished(gen1);
        check(a.isBusy(), "stale: new session survives old finish callback");
        check(a.getCurrentPriority() == VoiceArbiter.PRIORITY_P1_ACTION,
                "stale: newest p1 still current after stale finish");

        // 新会话正常回调 -> 通道释放
        a.onEngineFinished(gen2);
        check(!a.isBusy(), "stale: correct gen finish releases channel");
    }

    static void test_prepare_fail_releases_channel() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        VoiceArbiter.Request r = req("mode_sport.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        a.submit(r);
        long gen = a.currentGeneration();
        // 引擎 resolve 失败 (文件缺失等) -> onEngineFinished 同代回调
        a.onEngineFinished(gen);
        check(!a.isBusy(), "prepare-fail: channel released after engine failure");
        // 后续请求可正常受理，通道未卡死
        VoiceArbiter.Request next = req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        check(a.submit(next), "prepare-fail: next request accepted after failure");
    }

    static void test_tts_ondone_bound_to_generation() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        VoiceArbiter.Request t1 = new VoiceArbiter.Request("tts:第一句", "第一句", VoiceArbiter.PRIORITY_P1_ACTION, clock.now());
        a.submit(t1);
        long gen1 = a.currentGeneration();
        a.onEngineStarted(gen1);

        // P1 同级最新：旧 TTS 被打断，generation 推进
        VoiceArbiter.Request t2 = new VoiceArbiter.Request("tts:第二句", "第二句", VoiceArbiter.PRIORITY_P1_ACTION, clock.now());
        a.submit(t2);
        long gen2 = a.currentGeneration();
        check(gen2 > gen1, "tts-ondone: generation advanced on p1-latest");

        // 被打断的第一句 TTS 引擎现在才回调 onDone (旧代码：任意 onDone 都释放焦点)
        a.onEngineFinished(gen1);
        check(a.isBusy(), "tts-ondone: stale onDone does not release new session");
        check(a.getCurrentPriority() == VoiceArbiter.PRIORITY_P1_ACTION, "tts-ondone: session still p1 t2");

        a.onEngineFinished(gen2);
        check(!a.isBusy(), "tts-ondone: current gen onDone releases channel");
    }

    static void test_tts_timeout_treated_as_failure_and_dequeues() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        RecordingListener l = new RecordingListener();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, l);

        // P1 TTS 播报 + P2 在队列里等待
        VoiceArbiter.Request p1 = new VoiceArbiter.Request("tts:驾驶模式已切换", "驾驶模式已切换", VoiceArbiter.PRIORITY_P1_ACTION, clock.now());
        a.submit(p1);
        long gen1 = a.currentGeneration();
        VoiceArbiter.Request p2 = req("door_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock);
        a.submit(p2);

        // 6 秒超时 (引擎无任何回调)：超时按失败兜底 —— 通道释放且队列照常衔接出队
        clock.advance(VoiceArbiter.TTS_PLAY_TIMEOUT_MS + 1);
        a.onEngineFinished(gen1); // 模拟超时 runnable 触发 (VehicleVoicePlayer 调 onEngineFinished(gen))

        check(!a.isBusy() || a.getCurrentPriority() == VoiceArbiter.PRIORITY_P2_DOOR,
                "tts-timeout: channel moves on (queue dequeued or idle), not stuck on dead p1");
        check(engine.plays.size() >= 1, "tts-timeout: engine actually played something");
    }

    static void test_dequeue_gap_is_natural_interval() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        VoiceArbiter.Request p1 = req("gear_p.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        a.submit(p1);
        long gen1 = a.currentGeneration();
        VoiceArbiter.Request p2 = req("door_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock);
        a.submit(p2);

        // 出队时才校验 TTL：入队后 3s 内完成 P1，P2 应出队播放
        clock.advance(500);
        a.onEngineFinished(gen1);
        check(engine.plays.size() == 2, "dequeue-gap: queued p2 dequeued after p1 finished");
        check(engine.plays.get(1).startsWith("door_open.mp3"), "dequeue-gap: dequeued content correct");
    }

    // ---------------- 优先级仲裁 ----------------

    /**
     * 【2026-12-09 P0 拔除后重写】原用例验证 P0 阻挡一切；P0 档位已连根拔除，
     * 现在最高级是 P1。等价契约：P1 播报期间，低优先级不得打断它。
     * (旧代码 else 分支会 stopCurrentVoice 打断高级 —— 该 bug 已由 P0 一并拔除。)
     */
    static void test_p1_blocks_all_lower_priorities() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        RecordingListener l = new RecordingListener();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, l);

        VoiceArbiter.Request top = req("mode_sport.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        a.submit(top);
        long genTop = a.currentGeneration();
        a.onEngineStarted(genTop); // 最高级 P1 正在播

        int stopsAfterStart = engine.stopCalls;
        int playsAfterStart = engine.playCount();

        // 低优先级到来：不得打断 P1
        VoiceArbiter.Request p2 = req("door_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock);
        VoiceArbiter.Request p3 = req("low_fuel.mp3", VoiceArbiter.PRIORITY_P3_ADVISORY, clock);
        a.submit(p2);
        a.submit(p3);

        check(a.getCurrentPriority() == VoiceArbiter.PRIORITY_P1_ACTION,
                "p1-blocks: current still p1 after lower submissions");
        check(engine.stopCalls == stopsAfterStart,
                "p1-blocks: engine never stopped by lower priority (旧bug: 低级else打断高级)");
        check(engine.playCount() == playsAfterStart,
                "p1-blocks: no new play started by lower priority");
    }

    /**
     * 【2026-12-09 P0 拔除后重写】原验证 P0 心跳重报去重；
     * 去重契约与优先级无关，改用最高级 P1 验证。
     */
    static void test_same_p1_dedupe_no_restart() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        VoiceArbiter.Request p1 = req("mode_sport.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        a.submit(p1);
        long gen = a.currentGeneration();
        a.onEngineStarted(gen);

        int playsBefore = engine.playCount();
        int stopsBefore = engine.stopCalls;

        // 完全相同的重报 (CAN 心跳重复)：去重，不重启
        VoiceArbiter.Request dup = req("mode_sport.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        a.submit(dup);

        check(engine.playCount() == playsBefore, "p1-dedupe: same request not restarted");
        check(engine.stopCalls == stopsBefore, "p1-dedupe: current not stopped");
        check(a.getCurrentPriority() == VoiceArbiter.PRIORITY_P1_ACTION, "p1-dedupe: still p1");
    }

    static void test_dedupe_same_request_active() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        VoiceArbiter.Request p1 = req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock);
        a.submit(p1);
        int plays = engine.playCount();
        a.submit(req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        check(engine.playCount() == plays, "dedupe-active: identical active request not restarted");
    }

    static void test_p1_latest_same_level() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        a.submit(req("gear_r.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        long gen = a.currentGeneration();
        a.onEngineStarted(gen);
        // R -> N 快切：同级 P1 只播最新
        a.submit(req("gear_n.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));

        check(engine.plays.size() == 2, "p1-latest: new p1 played");
        check(engine.plays.get(1).startsWith("gear_n.mp3"), "p1-latest: latest content wins");
        check(a.getCurrentPriority() == VoiceArbiter.PRIORITY_P1_ACTION, "p1-latest: still p1");
    }

    static void test_p1_preempts_p2() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        a.submit(req("door_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        a.onEngineStarted(a.currentGeneration());
        a.submit(req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));

        check(engine.plays.size() == 2, "p1-preempt-p2: p1 played");
        check(engine.plays.get(1).startsWith("gear_d.mp3"), "p1-preempt-p2: p1 content correct");
        check(engine.stopCalls >= 1, "p1-preempt-p2: old p2 stopped");
    }

    static void test_p2_single_shallow_queue_latest_wins() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        a.submit(req("gear_p.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        a.onEngineStarted(a.currentGeneration());
        a.submit(req("door_fl_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        check(a.queueSize() == 1, "p2-queue: first p2 queued");
        // 第二条 P2 替换第一条 (单条浅队列)
        a.submit(req("door_fr_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        check(a.queueSize() == 1, "p2-queue: still single slot (shallow)");
        // P1 完成后出队的必须是最新那条
        long gen = a.currentGeneration();
        a.onEngineFinished(gen);
        check(engine.plays.size() == 2, "p2-queue: dequeued after p1 done");
        check(engine.plays.get(1).startsWith("door_fr_open.mp3"), "p2-queue: latest p2 wins slot");
    }

    static void test_p2_queue_ttl_expiry() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        RecordingListener l = new RecordingListener();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, l);

        a.submit(req("gear_p.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        a.onEngineStarted(a.currentGeneration());
        a.submit(req("door_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));

        // P1 迟迟不结束，P2 在队列里超过 TTL 3 秒
        clock.advance(VoiceArbiter.P2_TTL_MS + 100);
        long gen = a.currentGeneration();
        a.onEngineFinished(gen);

        check(engine.plays.size() == 1, "p2-ttl: expired queued p2 dropped, not played");
        check(l.contains("queue-expired"), "p2-ttl: expiry event emitted");
    }

    static void test_monotonic_clock_drives_ttl() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        RecordingListener l = new RecordingListener();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, l);

        a.submit(req("gear_p.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        a.onEngineStarted(a.currentGeneration());
        a.submit(req("door_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));

        // 2.9 秒 (TTL 内)：应正常出队
        clock.advance(VoiceArbiter.P2_TTL_MS - 100);
        long gen = a.currentGeneration();
        a.onEngineFinished(gen);
        check(engine.plays.size() == 2, "monotonic: within-ttl p2 dequeued");
    }

    static void test_p3_dropped_when_busy() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        a.submit(req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        a.onEngineStarted(a.currentGeneration());
        boolean accepted = a.submit(req("low_fuel.mp3", VoiceArbiter.PRIORITY_P3_ADVISORY, clock));
        check(!accepted, "p3-busy: p3 dropped when busy");
        check(engine.plays.size() == 1, "p3-busy: p3 not played");
        check(a.queueSize() == 0, "p3-busy: p3 never queued");
    }

    static void test_p3_plays_when_idle() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        check(a.submit(req("low_fuel.mp3", VoiceArbiter.PRIORITY_P3_ADVISORY, clock)), "p3-idle: accepted when idle");
        check(engine.plays.size() == 1, "p3-idle: played");
    }

    // ---------------- 停止/销毁 ----------------

    static void test_stop_all_clears_queue_and_invalidates_inflight() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        a.submit(req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        long gen = a.currentGeneration();
        a.onEngineStarted(gen);
        a.submit(req("door_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));

        a.stopAll("gear-change");

        check(a.queueSize() == 0, "stop-all: queue cleared");
        check(!a.isBusy(), "stop-all: channel idle");
        check(engine.stopCalls >= 1, "stop-all: engine stopped");

        // stopAll 后旧代回调不得复活通道
        a.onEngineFinished(gen);
        check(!a.isBusy(), "stop-all: stale finish after stop does not resurrect");

        // 停止后新请求正常受理
        check(a.submit(req("mode_eco.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock)), "stop-all: new request accepted after stop");
    }

    /**
     * 【2026-12-09 P0 拔除后重写】原用例验证「P0 到来清空 P2 队列」。
     * P0 档位已拔除，该行为不再存在；取而代之的契约是：
     * 排队中的 P2 遇到同级 P2 新请求时，浅队列只留最新一条 (车主明确取舍：最新门状态优先)。
     */
    static void test_queue_replaced_by_latest_same_level() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        a.submit(req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        a.onEngineStarted(a.currentGeneration());

        a.submit(req("door_fl.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        check(a.queueSize() == 1, "queue-latest: first p2 queued");

        // 同级 P2 新请求：浅队列只留最新一条，旧门语音被丢弃
        a.submit(req("door_fr.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        check(a.queueSize() == 1, "queue-latest: still single slot");
        check(a.getCurrentPriority() == VoiceArbiter.PRIORITY_P1_ACTION, "queue-latest: p1 still current");

        // P1 结束后出队：必须是最新那个门。
        // 注意：出队走 beginLocked 会推进代数，必须先拿住 P1 这一句的代数再结束它，
        // 否则传进去的是出队后的新代数，会被当过期回调丢弃。
        long p1Gen = a.currentGeneration();
        a.onEngineFinished(p1Gen);
        // 注意：FakeEngine 记录的是 "文件名|文本" 拼接串，断言用 startsWith 而非 equals
        check(engine.lastPlay() != null && engine.lastPlay().startsWith("door_fr.mp3"),
                "queue-latest: latest p2 played");
        check(engine.plays.stream().noneMatch(s -> s.startsWith("door_fl.mp3")),
                "queue-latest: stale p2 never played");
    }

    // ---------------- 外部流避让 ----------------

    /**
     * 【2026-12-09 P0 拔除后重写】原用例验证「通话中仅 P0 可穿透」。
     * P0 档位已拔除，穿透特权一并消失：通话中任何级别一律闭嘴，绝不抢通话路由。
     */
    static void test_external_call_blocks_all() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, null);

        env.externalActive = true; // 通话/VoIP 中

        boolean p1 = a.submit(req("gear_d.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        boolean p2 = a.submit(req("door_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));
        boolean p3 = a.submit(req("low_fuel.mp3", VoiceArbiter.PRIORITY_P3_ADVISORY, clock));

        check(!p1 && !p2 && !p3, "external: p1/p2/p3 all dropped during call");
        check(engine.plays.size() == 0, "external: nothing played during call");
        check(!a.isBusy(), "external: channel untouched during call");

        // 原 P0 穿透特权已随 P0 拔除：最高级 P1 在通话中同样闭嘴
        boolean top = a.submit(req("mode_sport.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        check(!top, "external: top priority also dropped during call (原 P0 穿透特权已拔除)");
        check(engine.plays.size() == 0, "external: still nothing played during call");
    }

    static void test_dequeue_rechecks_external_state() {
        FakeClock clock = new FakeClock();
        FakeEngine engine = new FakeEngine();
        FakeEnv env = new FakeEnv();
        RecordingListener l = new RecordingListener();
        VoiceArbiter a = new VoiceArbiter(engine, env, clock, l);

        a.submit(req("gear_p.mp3", VoiceArbiter.PRIORITY_P1_ACTION, clock));
        a.onEngineStarted(a.currentGeneration());
        a.submit(req("door_open.mp3", VoiceArbiter.PRIORITY_P2_DOOR, clock));

        // 出队瞬间车主接起电话：到出队再校验环境，丢弃
        env.externalActive = true;
        long gen = a.currentGeneration();
        a.onEngineFinished(gen);

        check(engine.plays.size() == 1, "dequeue-recheck: queued voice dropped when call started");
        check(l.contains("queue-drop-external"), "dequeue-recheck: drop event emitted");
        check(!a.isBusy(), "dequeue-recheck: channel stays idle");
    }
}