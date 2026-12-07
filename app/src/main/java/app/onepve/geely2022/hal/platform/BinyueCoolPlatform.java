package app.onepve.geely2022.hal.platform;

import android.content.Context;
import android.util.Log;

import app.onepve.geely2022.hal.IVehicleKeyAdapter;
import app.onepve.geely2022.hal.IVehiclePlatform;
import app.onepve.geely2022.hal.IVehicleSensorAdapter;
import app.onepve.geely2022.utils.GearStateMachine;
import app.onepve.geely2022.utils.SteeringWheelKeyManager;
import app.onepve.geely2022.utils.VehicleIdentity;

/**
 * 吉利缤越 COOL (亿咖通 E02 / SX11 板族) 原厂硬件平台适配器
 *
 * <p>本平台覆盖 SX11-E02 整板族：主机代号 IHU516G、IHU535G 等同族料号
 * 共用同一套挡位映射、音频策略与油箱容积，仅显示名随实车料号变化。</p>
 */
public class BinyueCoolPlatform implements IVehiclePlatform {
    private static final String TAG = "BinyueCoolPlatform";
    public static final String PLATFORM_CODE = "binyue_cool_e02";

    private IVehicleKeyAdapter keyAdapter;
    private IVehicleSensorAdapter sensorAdapter;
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

    @Override
    public AudioDecodeStrategy getAudioDecodeStrategy() {
        return AudioDecodeStrategy.HARD_FIRST_WITH_SOFT_FALLBACK;
    }

    @Override
    public synchronized IVehicleKeyAdapter getKeyAdapter(Context context) {
        if (keyAdapter == null) {
            keyAdapter = new BinyueKeyAdapterImpl(context);
        }
        return keyAdapter;
    }

    @Override
    public synchronized IVehicleSensorAdapter getSensorAdapter(Context context) {
        if (sensorAdapter == null) {
            sensorAdapter = new BinyueSensorAdapterImpl(context);
        }
        return sensorAdapter;
    }

    /** 缤越 COOL 专有方控按键桥接实现 */
    private static class BinyueKeyAdapterImpl implements IVehicleKeyAdapter {
        private final Context context;
        private SteeringWheelKeyManager keyManager;

        BinyueKeyAdapterImpl(Context context) {
            this.context = context.getApplicationContext();
        }

        @Override
        public void startListening(Context context, OnVehicleKeyListener listener) {
            Log.i(TAG, "BinyueKeyAdapter started listening via SteeringWheelKeyManager");
            this.keyManager = new SteeringWheelKeyManager(context);
        }

        @Override
        public void stopListening() {
            Log.i(TAG, "BinyueKeyAdapter stopped listening");
            this.keyManager = null;
        }

        @Override
        public boolean supportsHardwareInterception() {
            return true;
        }

        @Override
        public void setInterceptionEnabled(boolean enabled) {
            // 原厂 MediaKeyReceiver 不可由第三方应用停用（本机实测：无系统权限必然失败、ADB 超时也不生效），
            // 该档位仅刷新热路径缓存，绝不触碰原厂组件。
            if (keyManager != null) {
                keyManager.refreshRuntimeCache();
            }
        }
    }

    /** 缤越 COOL 专有车身信号与挡位桥接实现 */
    private static class BinyueSensorAdapterImpl implements IVehicleSensorAdapter {
        private final Context context;
        private GearStateMachine gearStateMachine;

        BinyueSensorAdapterImpl(Context context) {
            this.context = context.getApplicationContext();
        }

        @Override
        public void startListening(Context context, final OnVehicleSensorListener listener) {
            Log.i(TAG, "BinyueSensorAdapter started listening");
            this.gearStateMachine = new GearStateMachine(context, null);
            this.gearStateMachine.setListener(new GearStateMachine.GearStateListener() {
                @Override
                public void onGearChanged(int gear) {
                    if (listener != null) {
                        // 统一 HAL 挡位映射: 0=P, 1=R, 2=N, 3=D
                        int halGear = 0;
                        if (gear == 4) halGear = 1;      // R
                        else if (gear == 3) halGear = 2; // N
                        else if (gear == 2) halGear = 3; // D
                        else if (gear == 5) halGear = 0; // P
                        listener.onGearChanged(halGear);
                    }
                }
            });
        }

        @Override
        public void stopListening() {
            Log.i(TAG, "BinyueSensorAdapter stopped listening");
            this.gearStateMachine = null;
        }

        @Override
        public int getCurrentGear() {
            if (gearStateMachine != null) {
                int g = gearStateMachine.getGear();
                if (g == 4) return 1; // R
                if (g == 3) return 2; // N
                if (g == 2) return 3; // D
                if (g == 5) return 0; // P
            }
            return 0;
        }

        @Override
        public float getCurrentSpeed() {
            return 0.0f;
        }
    }
}
