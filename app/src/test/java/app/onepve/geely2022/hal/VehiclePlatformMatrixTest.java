package app.onepve.geely2022.hal;

import app.onepve.geely2022.hal.baselines.BinyueCool2022BaselineTest;

/**
 * CI 车型基线门禁验证入口 · 缤越COOL
 *
 * <p>专用版只服务缤越 COOL 2022 一款车，故只保留本车黄金基线回归；
 * 其余车型的基线测试与平台实现已在专用版中整体剔除。</p>
 */
public class VehiclePlatformMatrixTest {

    public static void main(String[] args) {
        System.out.println("==================================================");
        System.out.println("  [HAL CI] 缤越COOL · 缤越 COOL 2022 基线门禁验证");
        System.out.println("==================================================");

        int totalFailures = 0;

        // 缤越 COOL 2022 核心黄金基线回归（专用版唯一车型）
        totalFailures += BinyueCool2022BaselineTest.runBaselineChecks();

        if (totalFailures > 0) {
            System.err.println("\n[CI GATE CRITICAL] 缤越 COOL 基线门禁失败，存在 " + totalFailures + " 个基准未通过！阻断交付！");
            System.exit(1);
        } else {
            System.out.println("\n[CI GATE PASSED] 缤越 COOL 2022 核心基线全部通过，无退化！");
        }
    }
}
