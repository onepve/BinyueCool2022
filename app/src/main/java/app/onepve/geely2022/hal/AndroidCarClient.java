package app.onepve.geely2022.hal;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * 纯反射连接 Android Automotive 原生 Car API (免编译期隐藏 API 强依赖)
 * 原厂车机属性桥接（专用版只服务缤越 COOL 2022 / SX11 / E02）
 */
public class AndroidCarClient {
    private static final String TAG = "AndroidCarClient";
    private static volatile AndroidCarClient sInstance;

    public static final int CURRENT_GEAR = 289408001;        // 0x11400401 (VehicleProperty.CURRENT_GEAR)
    public static final int IGNITION_STATE = 289408009;      // 0x11400409 (VehicleProperty.IGNITION_STATE)
    public static final int PERF_VEHICLE_SPEED = 291504647;  // 0x11600207 (VehicleProperty.PERF_VEHICLE_SPEED)
    public static final int BATTERY_VOLTAGE = 557875206;     // 0x21400426 (BODY_BATTERY_U_BATT_INFO)
    public static final int DOOR_POS = 641736873;           // 0x26400B09 (DOOR_POS)
    public static final int TRUNK_POS = 557850643;          // 0x21400213 (BODY_DOOR_TRUNK_DOOR_POS)

    // 车门 Area ID 掩码
    public static final int AREA_DOOR_ROW_1_LEFT = 1;   // 主驾门
    public static final int AREA_DOOR_ROW_1_RIGHT = 4;  // 副驾门
    public static final int AREA_DOOR_ROW_2_LEFT = 16;  // 左后门
    public static final int AREA_DOOR_ROW_2_RIGHT = 64; // 右后门

    private Object mCar;
    private Object mCarPropertyManager;
    private Method mGetPropertyMethod;
    private Method mGetIntPropertyMethod;
    private Method mGetFloatPropertyMethod;
    private Method mCarDisconnectMethod;
    private volatile boolean mConnected = false;
    private OnCarConnectListener mListener;
    /** 连接所处阶段，供上层取证日志回答「卡在哪一步」 */
    private volatile String mConnectStage = "未开始";

    public String getConnectStage() {
        if (mConnected) return "已连上";
        return mConnectStage;
    }

    public interface OnCarConnectListener {
        void onCarConnected();
        void onCarDisconnected();
    }

    private AndroidCarClient() {}

    public static AndroidCarClient getInstance() {
        if (sInstance == null) {
            synchronized (AndroidCarClient.class) {
                if (sInstance == null) {
                    sInstance = new AndroidCarClient();
                }
            }
        }
        return sInstance;
    }

    public synchronized void connect(Context context, OnCarConnectListener listener) {
        if (this.mConnected) {
            if (listener != null) listener.onCarConnected();
            return;
        }
        this.mListener = listener;
        // ── 【连接可诊断 v1.8.33.20】──
        // 历史坑（443825）：整个日志包里 "CarPropertyManager successfully initialized"
        // 与 "Car API connection failed" 各 0 条 —— 连"到底有没有发起连接"都看不出来。
        this.mConnectStage = "发起连接";
        Log.i(TAG, "CarService 连接开始（stage=" + mConnectStage + "）");
        final Context appContext = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    mConnectStage = "反射 android.car.Car";
                    Class<?> carClass = Class.forName("android.car.Car");
                    Class<?> serviceConnClass = null;
                    try {
                        serviceConnClass = Class.forName("android.car.Car$CarServiceLifecycleListener");
                    } catch (ClassNotFoundException e) {
                        Log.i(TAG, "本车 ROM 无 CarServiceLifecycleListener，走旧版 ServiceConnection 兼容通道");
                    }

                    if (serviceConnClass != null) {
                        // Android 11+ 新版 createCar API
                        Object proxyListener = Proxy.newProxyInstance(
                                serviceConnClass.getClassLoader(),
                                new Class<?>[]{serviceConnClass},
                                new InvocationHandler() {
                                    @Override
                                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                                        if ("onLifecycleChanged".equals(method.getName()) && args != null && args.length >= 2) {
                                            boolean ready = (Boolean) args[1];
                                            if (ready) {
                                                AndroidCarClient.this.mCar = args[0];
                                                AndroidCarClient.this.initPropertyManager();
                                            } else {
                                                AndroidCarClient.this.handleDisconnected();
                                            }
                                        }
                                        return null;
                                    }
                                }
                        );
                        mConnectStage = "调用 createCar（新版生命周期回调）";
                        Method createCarMethod = carClass.getMethod("createCar", Context.class, android.os.Handler.class, Long.TYPE, serviceConnClass);
                        createCarMethod.invoke(null, appContext, null, 0L, proxyListener);
                        return;
                    }

                    // 旧版 ServiceConnection 方式兼容
                    mConnectStage = "调用 createCar（旧版 ServiceConnection）";
                    ServiceConnection connection = new ServiceConnection() {
                        @Override
                        public void onServiceConnected(ComponentName name, IBinder service) {
                            AndroidCarClient.this.initPropertyManager();
                        }

                        @Override
                        public void onServiceDisconnected(ComponentName name) {
                            AndroidCarClient.this.handleDisconnected();
                        }
                    };

                    try {
                        Method createCar = carClass.getMethod("createCar", Context.class, ServiceConnection.class);
                        AndroidCarClient.this.mCar = createCar.invoke(null, appContext, connection);
                        Method connectMethod = carClass.getMethod("connect");
                        connectMethod.invoke(AndroidCarClient.this.mCar);
                    } catch (NoSuchMethodException e) {
                        Constructor<?> constructor = carClass.getConstructor(Context.class, ServiceConnection.class, android.os.Handler.class);
                        AndroidCarClient.this.mCar = constructor.newInstance(appContext, connection, null);
                        Method connectMethod = carClass.getMethod("connect");
                        connectMethod.invoke(AndroidCarClient.this.mCar);
                    }
                } catch (Throwable t) {
                    Throwable cause = (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null)
                            ? t.getCause() : t;
                    mConnectStage = "连接失败：" + cause.getClass().getSimpleName()
                            + (cause.getMessage() != null ? "：" + cause.getMessage() : "");
                    // 以前这里只打 getMessage()，InvocationTargetException 的消息是 null，
                    // 于是日志里只有一行 "Car API connection failed: null"，等于没记。
                    Log.w(TAG, "Car API 连接失败（stage=" + mConnectStage + "）", cause);
                    if (cause instanceof ClassNotFoundException) {
                        Log.w(TAG, "诊断：本车 ROM 无 android.car.Car 类，CarService 通道整体不可用");
                    }
                }
            }
        }, "CarClientConnect").start();
    }

    /* package */ synchronized void initPropertyManager() {
        try {
            if (this.mCar == null) {
                mConnectStage = "initPropertyManager 时 mCar=null";
                Log.w(TAG, "initPropertyManager 跳过：" + mConnectStage);
                return;
            }
            mConnectStage = "取 CarPropertyManager";
            Class<?> carClass = this.mCar.getClass();
            // 断开方法必须在连上时就反射拿好：Car 对象一断就失效，届时再反射必然扑空，
            // 旧连接会残留在系统里，重连时传感器回调被重复注册。
            try {
                this.mCarDisconnectMethod = carClass.getMethod("disconnect");
            } catch (NoSuchMethodException e) {
                this.mCarDisconnectMethod = null;
                Log.w(TAG, "本车 ROM 的 Car 无 disconnect 方法，disconnect() 将只清理本地引用");
            }
            Method getCarManager = carClass.getMethod("getCarManager", String.class);
            this.mCarPropertyManager = getCarManager.invoke(this.mCar, "property");
            if (this.mCarPropertyManager != null) {
                Class<?> mgrClass = this.mCarPropertyManager.getClass();
                try {
                    this.mGetIntPropertyMethod = mgrClass.getMethod("getIntProperty", Integer.TYPE, Integer.TYPE);
                } catch (NoSuchMethodException e) {
                    Log.w(TAG, "CarPropertyManager 无 getIntProperty 方法，整型属性将走 getProperty 兜底");
                }
                try {
                    this.mGetFloatPropertyMethod = mgrClass.getMethod("getFloatProperty", Integer.TYPE, Integer.TYPE);
                } catch (NoSuchMethodException e) {
                    Log.w(TAG, "CarPropertyManager 无 getFloatProperty 方法，浮点属性将走 getProperty 兜底");
                }
                try {
                    this.mGetPropertyMethod = mgrClass.getMethod("getProperty", Integer.TYPE, Integer.TYPE);
                } catch (NoSuchMethodException e) {
                    Log.w(TAG, "CarPropertyManager 无 getProperty 方法，该属性通道整体不可用");
                }
                this.mConnected = true;
                mConnectStage = "已连上";
                Log.i(TAG, "CarPropertyManager successfully initialized（getInt=" + (mGetIntPropertyMethod != null)
                        + " getFloat=" + (mGetFloatPropertyMethod != null)
                        + " getProperty=" + (mGetPropertyMethod != null) + "）");
                if (this.mListener != null) {
                    this.mListener.onCarConnected();
                }
            } else {
                mConnectStage = "CarService 返回的 property manager 为 null";
                Log.w(TAG, "Car API 已返回但 property manager 为 null：" + mConnectStage);
            }
        } catch (Throwable t) {
            Throwable cause = (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null)
                    ? t.getCause() : t;
            mConnectStage = "初始化属性管理器失败：" + cause.getClass().getSimpleName();
            Log.e(TAG, "Failed to init PropertyManager（stage=" + mConnectStage + "）", cause);
        }
    }

    /* package */ synchronized void handleDisconnected() {
        this.mConnected = false;
        this.mCarPropertyManager = null;
        this.mCar = null;
        this.mCarDisconnectMethod = null;
        this.mGetIntPropertyMethod = null;
        this.mGetFloatPropertyMethod = null;
        this.mGetPropertyMethod = null;
        mConnectStage = "CarService 断开";
        Log.w(TAG, "CarService 断开，属性通道失效");
        if (this.mListener != null) {
            this.mListener.onCarDisconnected();
        }
    }

    public boolean isConnected() {
        return this.mConnected && this.mCarPropertyManager != null;
    }

    /**
     * 暴露底层 CarPropertyManager 引用（仅供 HW_KEY_INPUT 方控按键学习通道反射注册回调使用）。
     * 调用方持有后自行通过 HwKeyInputChannel 注册/注销，未连接时返回 null。
     */
    public Object getCarPropertyManagerRef() {
        return isConnected() ? this.mCarPropertyManager : null;
    }

    public int getIntProperty(int propId, int areaId, int defaultValue) {
        if (!isConnected()) return defaultValue;
        try {
            if (this.mGetIntPropertyMethod != null) {
                return (Integer) this.mGetIntPropertyMethod.invoke(this.mCarPropertyManager, propId, areaId);
            }
            if (this.mGetPropertyMethod != null) {
                Object carPropValue = this.mGetPropertyMethod.invoke(this.mCarPropertyManager, propId, areaId);
                if (carPropValue != null) {
                    Method getValue = carPropValue.getClass().getMethod("getValue");
                    Object val = getValue.invoke(carPropValue);
                    if (val instanceof Integer) {
                        return (Integer) val;
                    }
                }
            }
        } catch (Throwable t) {
            // 反射读属性失败是常态（该车型没这个属性），但必须留痕，否则「按键没反应/门状态不更新」无从查起
            Log.w(TAG, "读取整型属性失败 propId=" + propId + " areaId=" + areaId + ": " + t.getMessage());
        }
        return defaultValue;
    }

    public float getFloatProperty(int propId, int areaId, float defaultValue) {
        if (!isConnected()) return defaultValue;
        try {
            if (this.mGetFloatPropertyMethod != null) {
                return (Float) this.mGetFloatPropertyMethod.invoke(this.mCarPropertyManager, propId, areaId);
            }
            if (this.mGetPropertyMethod != null) {
                Object carPropValue = this.mGetPropertyMethod.invoke(this.mCarPropertyManager, propId, areaId);
                if (carPropValue != null) {
                    Method getValue = carPropValue.getClass().getMethod("getValue");
                    Object val = getValue.invoke(carPropValue);
                    if (val instanceof Float) {
                        return (Float) val;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "读取浮点属性失败 propId=" + propId + " areaId=" + areaId + ": " + t.getMessage());
        }
        return defaultValue;
    }

    public synchronized void disconnect() {
        try {
            if (this.mCar != null && this.mCarDisconnectMethod != null) {
                this.mCarDisconnectMethod.invoke(this.mCar);
            } else if (this.mCar != null) {
                Log.w(TAG, "disconnect() 无可用断开方法，仅清理本地连接引用");
            }
        } catch (Throwable t) {
            Log.w(TAG, "断开 CarService 失败，仅清理本地连接引用: " + t.getMessage());
        }
        this.mConnected = false;
        this.mCar = null;
        this.mCarPropertyManager = null;
        this.mCarDisconnectMethod = null;
        this.mGetIntPropertyMethod = null;
        this.mGetFloatPropertyMethod = null;
        this.mGetPropertyMethod = null;
        mConnectStage = "已主动断开";
    }

    public static boolean triggerAvm(Context context) {
        if (context == null) return false;
        try {
            Intent intent = new Intent("com.jsbd.avm.OPEN");
            intent.setPackage("com.ecarx.parking");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Direct intent triggerAvm failed: " + t.getMessage());
            try {
                Intent serviceIntent = new Intent();
                serviceIntent.setComponent(new ComponentName("com.ecarx.parking", "com.ecarx.parking.AvmEnterService"));
                context.startService(serviceIntent);
                return true;
            } catch (Throwable t2) {
                Log.w(TAG, "Service triggerAvm fallback failed: " + t2.getMessage());
                return false;
            }
        }
    }
}
