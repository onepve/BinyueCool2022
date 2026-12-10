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
    private static boolean platformLogged = false;

    /**
     * 恒返回缤越 COOL 基准平台（专用版写死，不随车机自报信息变动）
     *
     * 【日志降噪】本方法会被油量报文解析等高频路径每秒调用一次，
     * 原先每次都写一条日志，62 秒就能刷出 70 条同文噪音。
     * 现改为整个进程生命周期内只打一次；返回值与调用次数完全不变。
     */
    public static IVehiclePlatform getPlatform(Context context) {
        if (!platformLogged) {
            platformLogged = true;
            Log.i(TAG, "Dedicated edition: using built-in Binyue COOL platform");
        }
        return PLATFORM;
    }
}
