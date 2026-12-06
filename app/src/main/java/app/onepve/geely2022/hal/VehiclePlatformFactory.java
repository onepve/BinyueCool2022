package app.onepve.geely2022.hal;

import android.content.Context;
import android.util.Log;

import app.onepve.geely2022.hal.platform.BinyueCoolPlatform;

/**
 * 车载硬件平台工厂 · 缤越COOL
 *
 * <p>本软件专为吉利缤越 COOL 2022 款（SX11 / E02 板族）打造，平台恒定，
 * 不再做任何车型识别、分支判定或兜底切换。专用版只有这一个平台实现。</p>
 */
public class VehiclePlatformFactory {
    private static final String TAG = "VehiclePlatformFactory";
    private static final IVehiclePlatform PLATFORM = new BinyueCoolPlatform();

    /**
     * 恒返回缤越 COOL 基准平台（专用版写死，不随车机自报信息变动）
     */
    public static IVehiclePlatform getPlatform(Context context) {
        Log.i(TAG, "Dedicated edition: using built-in Binyue COOL platform");
        return PLATFORM;
    }

    /**
     * 车型显示名：专用版恒定，不解析车机自报代号
     */
    public static String resolveModelDisplayName(String modelCode) {
        return "缤越COOL";
    }
}
