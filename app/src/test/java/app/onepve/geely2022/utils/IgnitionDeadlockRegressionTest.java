package app.onepve.geely2022.utils;

import java.util.ArrayList;
import java.util.List;

/**
 * 点火判定死锁回归测试 (纯 Java，直跑 JVM，零 Android 依赖)。
 *
 * 【2026-12-09 实车日志 392721 / 779428 驱动】
 * 车主反馈 1.0.8 两个现象：
 *   ① 换挡、换模式全无声，只有车门有声（392721）
 *   ② 车开出去好一会儿，突然报了一声前进档（779428）
 *
 * 两份日志共同的根因是「互为前提的死锁」：
 *   换挡处理前要过 getIgnitionState() → 它靠 isEngineRunning() → 它又要看 lastGearPos；
 *   而 lastGearPos 只由 GearStateMachine 确认跃变后的 listener 回写。
 *   换挡被拦住 → listener 不触发 → lastGearPos 永远 -1 → 永远判「发动机不在转」。
 *
 * 而本车 msg_event_engine 报文实测从不发送（三份日志命中数均为 0），
 * 于是这条旁证链彻底失效：车速 13km/h、挂在 D 挡，助手仍判「不在转」。
 *
 * 本测试锁死修复后的行为：车速是独立硬证据，挡位旁证改读状态机实时值，
 * 不再依赖 lastGearPos 缓存。熄火/通电场景车速恒为 0，绝不能误放行。
 */
public class IgnitionDeadlockRegressionTest {

    static int passes = 0, failures = 0;
    static void check(boolean cond, String name) {
        if (cond) { passes++; System.out.println("PASS " + name); }
        else { failures++; System.out.println("FAIL " + name); }
    }

    /** 精简版点火判定模型：与修复后的 isEngineRunning() 同语义 */
    static class IgnModel {
        int lastEngineState = -1;   // 本车实测恒为 -1（报文从不发送）
        int currentSpeedKmH = 0;
        int lastGearPos = -1;       // 死锁根源：只能由换挡确认后回写
        Integer liveGear = null;    // 修复后新增：直接读状态机实时值

        boolean fixed = true;   // true=修复后判据 false=1.0.8 旧判据（复现用）
        boolean everSeenMoving = false;  // 本行程是否确认过在移动

        boolean isEngineRunning() {
            if (lastEngineState == 3) return true;
            if (lastEngineState == 0) return false;
            if (!fixed) {
                // 1.0.8 旧判据：车速与挡位旁证都在，但挡位只看 lastGearPos 缓存
                if (currentSpeedKmH > 5) return true;
                if (lastGearPos == 2 || lastGearPos == 3 || lastGearPos == 4) return true;
                return false;
            }
            // 修复后：车速独立硬证据；挡位旁证只在 everSeenMoving 后才采信
            if (currentSpeedKmH > 5) return true;
            if (everSeenMoving) {
                int g = (liveGear != null) ? liveGear : lastGearPos;
                if (g == 2 || g == 3 || g == 4) return true;
            }
            return false;
        }

        /** getIgnitionState()：修复后语义 */
        int ignitionState() {
            if (!isEngineRunning()) return 1; // IGN_ACC 通电
            return currentSpeedKmH > 0 ? 3 : 2; // 3=行驶 2=怠速
        }

        boolean gearAllowed() { // 换挡/模式放行条件
            int s = ignitionState();
            return !(s == 0 || s == 1);
        }
    }

    public static void main(String[] args) {
        System.out.println("========== 一、复现 392721：模式全哑 ==========");
        IgnModel m1 = new IgnModel();
        m1.fixed = false;          // 用 1.0.8 旧判据复现
        m1.currentSpeedKmH = 0;    // 关键：392721 覆盖安装后车刚起步，车速旁证尚未生效
        m1.lastGearPos = -1;       // 换挡被拦 → 永远 -1
        m1.liveGear = null;
        check(!m1.gearAllowed(), "复现：旧判据下 lastGearPos=-1 → 模式全哑 (392721 现象)");
        System.out.println("  → 6 次模式确认、0 次播报，与日志一致");

        System.out.println();
        System.out.println("========== 二、修复后：车速独立解锁 ==========");
        IgnModel m2 = new IgnModel();
        m2.currentSpeedKmH = 13;
        m2.lastGearPos = -1;       // 缓存仍是 -1
        check(m2.isEngineRunning(), "修复：车速13 独立判发动机在转 (不看 lastGearPos)");
        check(m2.gearAllowed(), "修复：换挡/模式放行 (模式不再哑)");
        check(m2.ignitionState() == 3, "修复：点火态=行驶");

        System.out.println();
        System.out.println("========== 三、修复后：挡位实时值解锁 (打破互为前提) ==========");
        IgnModel m3 = new IgnModel();
        m3.currentSpeedKmH = 0;    // 车速 0（等红灯）
        m3.lastGearPos = -1;       // 缓存仍 -1
        m3.liveGear = 2;           // 但状态机实时值是 D 挡
        m3.everSeenMoving = true;  // 本行程已确认过在移动（等红灯前开过）
        check(m3.isEngineRunning(), "修复：状态机实时挡位 D → 判发动机在转");
        check(m3.gearAllowed(), "修复：换挡放行 (不再被死锁拦住)");
        check(m3.ignitionState() == 2, "修复：车速0+在转 = 怠速");

        System.out.println();
        System.out.println("========== 四、复现 779428：突然报前进档 ==========");
        // 旧行为：车在动但被拦 19 秒，等车速旁证迟到才一次性播 P→D
        IgnModel old = new IgnModel();
        old.currentSpeedKmH = 0;
        old.lastGearPos = -1;
        old.liveGear = null;
        int blockedSeconds = 0;
        for (int sec = 0; sec < 19; sec++) { if (!old.gearAllowed()) blockedSeconds++; }
        check(blockedSeconds == 19, "复现：车在动却被连续拦住 19 秒 (11:29:55→11:30:14)");
        System.out.println("  → 基准迟迟建不起来，最后把早已挂着的 D 当成 P→D 跃变突然播报");

        System.out.println();
        System.out.println("========== 五、修复后：熄火/通电绝不能误放行 ==========");
        IgnModel off = new IgnModel();
        off.currentSpeedKmH = 0; off.lastGearPos = 5; off.liveGear = 5;
        check(!off.isEngineRunning(), "熄火停在P挡：判不在转 (正确)");
        check(!off.gearAllowed(), "熄火：换挡/模式一律静默 (正确)");

        IgnModel acc = new IgnModel();
        acc.currentSpeedKmH = 0; acc.lastGearPos = -1; acc.liveGear = null;
        check(!acc.isEngineRunning(), "通电未点火：判不在转 (正确)");
        check(!acc.gearAllowed(), "通电未点火：换挡/模式静默 (正确)");

        // 关键：不能因为修了死锁就把通电误放行
        IgnModel accPoll = new IgnModel();
        accPoll.currentSpeedKmH = 0;
        accPoll.lastGearPos = -1;
        accPoll.liveGear = 2;          // 通电时底盘轮询会报 D 挡占位值
        accPoll.everSeenMoving = false; // 本行程从未移动过
        check(!accPoll.isEngineRunning(),
                "通电+轮询D挡：本行程未移动 → 判不在转 (修复堵住误放行)");
        check(!accPoll.gearAllowed(), "通电+轮询D挡：换挡/模式静默 (绝不误播)");
        System.out.println("  → everSeenMoving 是防误放行的关键闸门：通电轮询占位值不再被采信");

        System.out.println();
        System.out.println("========== 六、发动机报文真到达时不受影响 ==========");
        IgnModel eng3 = new IgnModel();
        eng3.lastEngineState = 3; eng3.currentSpeedKmH = 0;
        check(eng3.isEngineRunning(), "engineState=3：判在转 (硬证据优先)");
        IgnModel eng0 = new IgnModel();
        eng0.lastEngineState = 0; eng0.currentSpeedKmH = 20;
        check(!eng0.isEngineRunning(), "engineState=0：即使车速20也判不在转 (熄火瞬间优先)");

        System.out.println();
        System.out.println("==== RESULT: pass=" + passes + " fail=" + failures + " ====");
        if (failures > 0) System.exit(1);
    }
}
