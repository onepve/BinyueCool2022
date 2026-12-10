package app.onepve.geely2022.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

/**
 * 驾驶模式独立判定器 (DriveModeManager)
 * 模式枚举: MODE_COMFORT=1, MODE_SPORT=2, MODE_ECO=3, MODE_SMART=4
 * 
 * 权威输入源:
 * 1. AdaptAPI 9 位常量 (100% 绝对权威，零错位):
 *    - 570491138 -> 舒适模式 (MODE_COMFORT)
 *    - 570491139 -> 运动模式 (MODE_SPORT)
 *    - 570491137 -> 经济模式 (MODE_ECO)
 *    - 570491158 -> 智能模式 (MODE_SMART)
 * 2. ComfortModule 上报: DM_FUNC_DRIVE_MODE_SELECT value=X
 * 3. MCU SwitchMode & TargetMode
 */
public class DriveModeManager {
    private static final String TAG = "DriveModeManager";

    public static final int MODE_COMFORT = 1;
    public static final int MODE_SPORT = 2;
    public static final int MODE_ECO = 3;
    public static final int MODE_SMART = 4;

    public interface DriveModeListener {
        void onDriveModeChanged(int mode);
    }

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private VehicleVoicePlayer voicePlayer;
    private DriveModeListener listener;

    // 核心车规铁律：吉利原厂底盘每次熄火/点火必定无条件强制回归【智能模式(MODE_SMART)】！
    // 初始基准直接锁定 MODE_SMART，杜绝使用 -1 导致开机后车主第一次旋转旋钮被当成开机对齐而吞音！
    private int lastDriveMode = MODE_SMART;
    private boolean isSmartModeArmed = false; // 智能模式闭锁标志：默认锁定(false)，切到其他模式时武装(true)，切回智能并播报一次后立即恢复锁定值(false)，彻底杜绝驻车循环播报
    private Runnable pendingModeTask = null;
    private int pendingTargetMode = -1; // 防抖期目标模式：同目标信号不重置计时器
    private static final long MODE_DEBOUNCE_MS = 160; // 模式切换防抖滤波窗口 (160ms 滤除旋钮极速滑动过渡态)

    public DriveModeManager(Context context, VehicleVoicePlayer voicePlayer) {
        this.context = context.getApplicationContext();
        this.voicePlayer = voicePlayer;
    }

    public void setListener(DriveModeListener listener) {
        this.listener = listener;
        if (listener != null) {
            listener.onDriveModeChanged(lastDriveMode);
        }
    }

    public void setVoicePlayer(VehicleVoicePlayer voicePlayer) {
        this.voicePlayer = voicePlayer;
    }

    // 预留接口：当前全库零调用，保留供未来车型适配时外部查询当前驾驶模式使用
    public int getDriveMode() { return lastDriveMode; }

    /**
     * 车辆熄火/断电/休眠复位：驾驶模式状态机重置归位为出厂默认【智能模式】
     * ⚠️ 幂等静默：仅在状态真正发生变化时才写日志，严禁被 MCU 心跳无限刷屏。
     */
    public synchronized void resetState() {
        if (pendingModeTask != null) {
            mainHandler.removeCallbacks(pendingModeTask);
            pendingModeTask = null;
        }
        pendingTargetMode = -1;
        boolean changed = (lastDriveMode != MODE_SMART || isSmartModeArmed);
        lastDriveMode = MODE_SMART;
        isSmartModeArmed = false;
        if (changed) {
            AppLogger.i("挡位与模式", "熄火休眠复位: 重置归位基准为出厂默认【智能模式】(lastMode=MODE_SMART, smartArmed=false)");
        }
    }

    public synchronized void updateDriveMode(int mode, final boolean voiceMasterSwitch, final SharedPreferences prefs) {
        if (mode <= 0) return;

        // 1. 同模式信号重复接收，静默放行（开机阶段底层汇报默认智能模式，直接静默放行，零误报）
        if (mode == lastDriveMode) {
            return;
        }

        // 防抖核心铁律：同目标模式信号直接忽略，不重置计时器
        if (mode == pendingTargetMode && pendingModeTask != null) {
            return;
        }
        if (pendingModeTask != null) {
            mainHandler.removeCallbacks(pendingModeTask);
            pendingModeTask = null;
        }
        pendingTargetMode = mode;

        // 模式切换瞬间，立刻掐灭上一句旧声音。
        // 【M2 修正】必须放在去重判断之后：原来放在前面，160ms 防抖窗口内的同目标信号
        // 会把其它模块（挡位、车门）的语音白白掐断，而该信号本身不会产生任何新播报，
        // 表现为「没换模式，声音莫名断了」。
        if (voicePlayer != null) {
            voicePlayer.stopCurrentVoice();
        }

        final int targetMode = mode;
        pendingModeTask = new Runnable() {
            @Override
            public void run() {
                synchronized (DriveModeManager.this) {
                    pendingModeTask = null;
                    pendingTargetMode = -1;
                    if (targetMode == lastDriveMode) return;

                    AppLogger.i("挡位与模式", "模式确认切换: " + getModeName(lastDriveMode) + " -> " + getModeName(targetMode) + ", smartArmed=" + isSmartModeArmed);

                    // 【M3 修正】智能模式武装/归零是状态机自己的事，绝不能被语音总开关包住。
                    // 原来整段都在 if (voiceMasterSwitch) 里面：车主关过一次语音（或行车中
                    // isDrivingModeAllowed 拒绝传 false）期间，模式基准照常更新但 armed 一直停在
                    // false，之后重新打开语音再切回智能模式就永远走静默分支，表现为
                    // 「关过一次语音后，智能模式再也不播了」。
                    // 现在武装与归零在开关之外无条件执行，语音开关只管到底播不播。
                    boolean smartArmedAtEntry = isSmartModeArmed;

                    // 播报判定 (默认全开，支持双别名兼容)
                    // 组闸门：只做拦截，绝不回写子项。车主关掉整组后，每个子项的设置值原封不动，
                    // 重新打开即恢复原样（与 GearStateMachine 的 voice_gate_gear 同一套语义）。
                    boolean modeGate = prefs.getBoolean("voice_gate_mode", true);
                    if (voiceMasterSwitch && modeGate) {
                        boolean enableComfort = prefs.contains("voice_enable_mode_comfort") ? prefs.getBoolean("voice_enable_mode_comfort", true) : prefs.getBoolean("enable_mode_comfort", true);
                        boolean enableSport = prefs.contains("voice_enable_mode_sport") ? prefs.getBoolean("voice_enable_mode_sport", true) : prefs.getBoolean("enable_mode_sport", true);
                        boolean enableEco = prefs.contains("voice_enable_mode_eco") ? prefs.getBoolean("voice_enable_mode_eco", true) : prefs.getBoolean("enable_mode_eco", true);
                        boolean enableSmart = prefs.contains("voice_enable_mode_smart") ? prefs.getBoolean("voice_enable_mode_smart", true) : prefs.getBoolean("enable_mode_smart", true);

                        switch (targetMode) {
                            case MODE_COMFORT:
                                if (enableComfort && voicePlayer != null) {
                                    voicePlayer.play("mode_comfort.mp3", "舒适");
                                }
                                break;
                            case MODE_SPORT:
                                if (enableSport && voicePlayer != null) {
                                    voicePlayer.play("mode_sport.mp3", "运动");
                                }
                                break;
                            case MODE_ECO:
                                if (enableEco && voicePlayer != null) {
                                    voicePlayer.play("mode_eco.mp3", "经济");
                                }
                                break;
                            case MODE_SMART:
                                if (smartArmedAtEntry) {
                                    if (enableSmart && voicePlayer != null) {
                                        voicePlayer.play("mode_smart.mp3", "智能");
                                    }
                                    AppLogger.i("挡位与模式", "切回智能模式并播报一次，立即闭锁为锁定值(false)，防止驻车循环误报");
                                } else {
                                    AppLogger.i("挡位与模式", "智能模式处于锁定状态 (未从其他模式主动切回)，保持绝对静默");
                                }
                                break;
                        }
                    }

                    // 状态机自身的武装/归零：与语音开关无关，保证重新打开语音后仍能正常播报。
                    if (targetMode == MODE_SMART) {
                        isSmartModeArmed = false; // 立即重置为锁定值！在再次切到其他模式前绝不重复播报
                    } else {
                        // 主动旋到舒适/运动/经济：武装智能模式，允许后续切回智能时播报一次
                        isSmartModeArmed = true;
                    }

                    lastDriveMode = targetMode;
                    if (listener != null) {
                        listener.onDriveModeChanged(lastDriveMode);
                    }
                }
            }
        };

        // 立即投递 160ms 防抖确认，确保旋钮旋转到位后干脆播报，绝不被中间态掐断
        mainHandler.postDelayed(pendingModeTask, MODE_DEBOUNCE_MS);
    }

    private String getModeName(int mode) {
        switch (mode) {
            case MODE_COMFORT: return "舒适模式";
            case MODE_SPORT: return "运动模式";
            case MODE_ECO: return "经济模式";
            case MODE_SMART: return "智能模式";
            default: return "模式(" + mode + ")";
        }
    }
}
