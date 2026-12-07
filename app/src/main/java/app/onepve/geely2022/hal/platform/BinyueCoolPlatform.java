package app.onepve.geely2022.hal.platform;

import app.onepve.geely2022.hal.IVehiclePlatform;

/**
 * 吉利缤越 COOL (亿咖通 E02 / SX11 板族) 原厂硬件平台适配器
 *
 * <p>本平台覆盖 SX11-E02 整板族：主机代号 IHU516G、IHU535G 等同族料号
 * 共用同一套挡位映射、音频策略与油箱容积，仅显示名随实车料号变化。</p>
 */
public class BinyueCoolPlatform implements IVehiclePlatform {
    public static final String PLATFORM_CODE = "binyue_cool_e02";

    private String cachedPlatformName;

    @Override
    public String getPlatformCode() {
        return PLATFORM_CODE;
    }

    @Override
    public synchronized String getPlatformName() {
        // 显示名跟随实车自报料号，避免同族新车机被写成固定的 IHU516G。
        // 「自报」与「默认」必须分开显示：车机没自报料号而按本车兜底时，
        // 平台名不写具体料号（否则车主会以为车机真的是 516，把误判当实测）。
        if (cachedPlatformName == null) {
            String chip = app.onepve.geely2022.utils.VehicleIdentity.getHardwareChip();
            boolean isDefault = app.onepve.geely2022.utils.VehicleIdentity.isDefaultChipFallback();
            if (chip == null || chip.isEmpty() || chip.startsWith("UNKNOWN")) {
                chip = "E02";
            }
            cachedPlatformName = isDefault
                    ? "吉利缤越 COOL (E02 平台)"
                    : "吉利缤越 COOL (E02 / " + chip + ")";
        }
        return cachedPlatformName;
    }

    @Override
    public double getDefaultFuelCapacityLiters() {
        return 45.0; // 吉利缤越 COOL 官方标称容积 45L
    }
}
