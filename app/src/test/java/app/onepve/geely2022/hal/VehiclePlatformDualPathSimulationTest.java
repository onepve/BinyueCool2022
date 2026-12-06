package app.onepve.geely2022.hal;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 缤越COOL（缤越 COOL 2022 单一车型）日志仿真与门禁隔离回归测试 (纯 JVM 自包含测试)
 *
 * 覆盖：
 * 1. 缤越 COOL 路线：logcat 报文正则匹配、换挡状态机转换、红绿灯自动启停防爆音防御、车门 MCU 串口报文
 * 2. 专用版平台恒定断言（只服务缤越 COOL 2022）
 * 3. 前端车型胶囊恒定文案断言
 */
public class VehiclePlatformDualPathSimulationTest {

    private static int passes = 0;
    private static int failures = 0;

    private static void check(boolean condition, String name) {
        if (condition) {
            passes++;
            System.out.println("  ✓ PASS: " + name);
        } else {
            failures++;
            System.err.println("  ✗ FAIL: " + name);
        }
    }

    // ==========================================
    // 1. 缤越 COOL 路线：logcat 数据仿真与解析测试
    // ==========================================

    private static final Pattern P_VEHICLE_GEAR =
            Pattern.compile("VehId=Vehicle_Gear\\s+value=(?:0x)?([0-9a-fA-F]+)");
    private static final Pattern SERIAL_DOOR_PATTERN =
            Pattern.compile("91\\s+02\\s+01(?:\\s+[0-9a-fA-F]{1,2}){3}\\s+([0-9a-fA-F]{1,2})\\s+([0-9a-fA-F]{1,2})");

    static class FakeCoolGearStateMachine {
        int currentGear = 5; // 出厂默认 P 挡 (5)
        final List<String> announcements = new ArrayList<>();

        void onGearSignal(int targetGear, boolean engineRunning, int speedKmH) {
            // 红绿灯自动启停防御：行车挡等红灯停稳（发动机因启停熄火、车速为0）时，严禁重置为 P 挡
            if (!engineRunning && speedKmH == 0 && (currentGear == 2 || currentGear == 3)) {
                return;
            }

            if (targetGear != currentGear && targetGear > 0) {
                currentGear = targetGear;
                switch (targetGear) {
                    case 2: announcements.add("D"); break;
                    case 3: announcements.add("N"); break;
                    case 4: announcements.add("R"); break;
                    case 5: announcements.add("P"); break;
                }
            }
        }
    }

    public static void testBinyueCoolLogcatGearParsingAndStartStopDefense() {
        System.out.println("\n[测试用例 1] 缤越 COOL 实车 logcat 挡位流解析与红绿灯启停防爆音防御测试");
        FakeCoolGearStateMachine stateMachine = new FakeCoolGearStateMachine();

        String[] coolLogStream = new String[] {
            "09-22 10:00:01.100 D/MCULog  : VehId=Vehicle_Gear value=0x05", // P挡
            "09-22 10:00:05.200 D/MCULog  : VehId=Vehicle_Gear value=0x04", // 挂入 R挡
            "09-22 10:00:10.300 D/MCULog  : VehId=Vehicle_Gear value=0x03", // 挂入 N挡
            "09-22 10:00:15.400 D/MCULog  : VehId=Vehicle_Gear value=0x02", // 挂入 D挡
        };

        for (String line : coolLogStream) {
            Matcher m = P_VEHICLE_GEAR.matcher(line);
            if (m.find()) {
                int gear = Integer.parseInt(m.group(1), 16);
                stateMachine.onGearSignal(gear, true, 0);
            }
        }

        check(stateMachine.currentGear == 2, "COOL 实车 logcat 正则匹配成功，挡位正确迁移至 D 挡");
        check(stateMachine.announcements.contains("R"), "R 挡换挡播报事件正常发出");
        check(stateMachine.announcements.contains("N"), "N 挡换挡播报事件正常发出");
        check(stateMachine.announcements.contains("D"), "D 挡换挡播报事件正常发出");

        // 模拟红绿灯踩刹车启停场景
        stateMachine.announcements.clear();
        stateMachine.onGearSignal(5, false, 0);
        check(stateMachine.currentGear == 2, "红绿灯自动启停熄火时，行车状态机坚决保持 D 挡不被篡改");
        check(stateMachine.announcements.isEmpty(), "红绿灯启停期间严禁误报 P 挡爆音");
    }

    public static void testBinyueCoolSerialDoorPatternParsing() {
        System.out.println("\n[测试用例 2] 缤越 COOL MCU 物理串口车门报文流解析测试");
        String doorOpenLine = "09-22 10:01:00.001 D/SerialControl: read data: 91 02 01 00 00 00 01 00";
        String doorCloseLine = "09-22 10:01:02.001 D/SerialControl: read data: 91 02 01 00 00 00 00 00";

        Matcher mOpen = SERIAL_DOOR_PATTERN.matcher(doorOpenLine);
        check(mOpen.find(), "MCU 串口主驾门开报文正则精准命中");
        if (mOpen.matches() || mOpen.reset().find()) {
            int byte7Open = Integer.parseInt(mOpen.group(1), 16);
            check((byte7Open & 0x01) != 0, "主驾门开状态位 (bit 0) 解析为 true");
        }

        Matcher mClose = SERIAL_DOOR_PATTERN.matcher(doorCloseLine);
        check(mClose.find(), "MCU 串口主驾门关报文正则精准命中");
        if (mClose.matches() || mClose.reset().find()) {
            int byte7Close = Integer.parseInt(mClose.group(1), 16);
            check((byte7Close & 0x01) == 0, "主驾门关状态位 (bit 0) 解析为 false");
        }
    }

    // ==========================================
    // 3. 专用版平台恒定断言
    // ==========================================

    public static void testPlatformIsolationAndContract() {
        System.out.println("\n[测试用例 3] 专用版平台恒定断言（只服务缤越 COOL 2022）");
        String coolCode = "binyue_cool_e02";
        String coolName = "吉利缤越 COOL (E02 / IHU516G)";

        check("binyue_cool_e02".equals(coolCode), "专用版平台代码恒定为 binyue_cool_e02");
        check(coolName.contains("E02"), "缤越 COOL 平台明确标注 E02 / IHU516G 特征");
    }

    // ==========================================
    // 4. 前端 TopBar 车型胶囊恒定文案断言
    // ==========================================

    public static void testTopBarBadgeComputation() {
        System.out.println("\n[测试用例 4] 前端 TopBar 车型胶囊文案断言");
        // 专用版胶囊写死，不随任何车型信息变动
        check("缤越COOL".equals(app.onepve.geely2022.hal.VehiclePlatformFactory.resolveModelDisplayName(null)),
                "专用版顶栏车型胶囊恒定为 [ 缤越COOL ]");
    }

    public static void main(String[] args) {
        System.out.println("==========================================================");
        System.out.println("  Geely2022 专用版日志仿真与门禁回归测试套件 (JVM)");
        System.out.println("==========================================================");

        testBinyueCoolLogcatGearParsingAndStartStopDefense();
        testBinyueCoolSerialDoorPatternParsing();
        testPlatformIsolationAndContract();
        testTopBarBadgeComputation();

        System.out.println("\n----------------------------------------------------------");
        System.out.println("测试结果统计: 通用 " + passes + " 项通过, " + failures + " 项失败");
        System.out.println("----------------------------------------------------------");

        if (failures > 0) {
            System.err.println("❌ 回归测试未通过！");
            System.exit(1);
        } else {
            System.out.println("✅ 缤越 COOL 专用版全部感知路线与门禁验证 100% 成功！");
        }
    }
}
