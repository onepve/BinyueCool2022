package app.onepve.geely2022.hal;

/**
 * 车载硬件抽象层平台契约（Vehicle HAL Platform Contract）
 * 专用版只有缤越 COOL 2022 款这一个平台实现
 */
public interface IVehiclePlatform {
    /** 平台唯一标识代号，本版恒为 "binyue_cool_e02" */
    String getPlatformCode();

    /** 平台友好显示名称 */
    String getPlatformName();

    /** 获取当前车型的官方标称油箱容积 (Liters) */
    double getDefaultFuelCapacityLiters();
}
