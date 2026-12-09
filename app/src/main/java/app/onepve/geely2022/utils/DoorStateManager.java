package app.onepve.geely2022.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.util.Map;
import java.util.HashMap;

import app.onepve.geely2022.services.VehicleAutomationService;

/**
 * 四门物理门控独立状态机 (DoorStateManager)
 * 彻底解耦四门逻辑，独立维护每扇门的物理状态与乘员上下车感知状态机！
 * 基于 v1.7.47 稳定基线打造，四门各自独立的开门/关门播报音效。
 * 
 * 权威输入源:
 * 1. SerialControl_v2_0: 91 02 01 00 04 00 [b6] [b7] ... (b6 为四门状态位图)
 * 2. MCULog: FL_DOOR_STS / FR_DOOR_STS / RL_DOOR_STS / RR_DOOR_STS Open/Close 容灾
 */
public class DoorStateManager {
    private static final String TAG = "DoorStateManager";

    public interface DoorStateListener {
        void onDoorStateChanged(int fl, int fr, int rl, int rr);
    }

    private final Context context;
    private VehicleVoicePlayer voicePlayer;
    private DoorStateListener listener;

    // 四门独立物理状态 (0=关, 1=开)
    private int currentFL = 0;
    private int currentFR = 0;
    private int currentRL = 0;
    private int currentRR = 0;
    private boolean isBaselineEstablished = false;

    // 四门独立硬件防抖时间戳 (800ms 硬件机械防抖滤波，彻底滤除微动开关反弹与颠簸抖动)
    private static final long DOOR_PHYSICAL_DEBOUNCE_MS = 800;
    private long lastTimeFL = 0;
    private long lastTimeFR = 0;
    private long lastTimeRL = 0;
    private long lastTimeRR = 0;

    // 四门独立乘员上下车感知状态机 (true=该座位乘员已就坐/车内态, false=未就坐/车外态)
    private boolean isDriverInside = true;  // 主驾驶员 (点火默认已就坐)
    private boolean isFRInside = false;     // 副驾驶乘员
    private boolean isRLInside = false;     // 左后座乘员
    private boolean isRRInside = false;     // 右后座乘员

    // 四门正在进行的动作意图 (1=登车中 ENTERING, 2=离车中 EXITING)
    private final Map<String, Integer> doorActionIntent = new HashMap<>();
    private static final int INTENT_NONE = 0;

    // 同门同动作语音防抖 (1500ms)，防止多源报文串扰导致重复播报
    private final Map<String, Long> lastVoiceTime = new HashMap<>();
    private static final long DOOR_VOICE_DEBOUNCE_MS = 1500;

    public DoorStateManager(Context context, VehicleVoicePlayer voicePlayer) {
        this.context = context.getApplicationContext();
        this.voicePlayer = voicePlayer;
        if (this.context != null) {
            SharedPreferences prefs = this.context.getSharedPreferences("toolbox_settings", Context.MODE_PRIVATE);
            PrefUtils.sanitizeDoorPreferences(prefs);
        }
    }

    public void setListener(DoorStateListener listener) {
        this.listener = listener;
    }

    public void setVoicePlayer(VehicleVoicePlayer voicePlayer) {
        this.voicePlayer = voicePlayer;
    }

    public int getFL() { return currentFL == -1 ? 0 : currentFL; }
    public int getFR() { return currentFR == -1 ? 0 : currentFR; }
    public int getRL() { return currentRL == -1 ? 0 : currentRL; }
    public int getRR() { return currentRR == -1 ? 0 : currentRR; }

    /**
     * 熄火休眠/下电复位：重置所有车门乘员状态机
     * 幂等静默：仅在状态真正发生变化时才写日志，严禁被 MCU 心跳无限刷屏。
     */
    public synchronized void resetState() {
        boolean changed = (isDriverInside || isFRInside || isRLInside || isRRInside || !doorActionIntent.isEmpty());
        isDriverInside = false;
        isFRInside = false;
        isRLInside = false;
        isRRInside = false;
        doorActionIntent.clear();
        // 【2026-12-07 实车日志 377465 修正】原实现连 isBaselineEstablished 一起清成 false，
        // 导致熄火后第一帧车门报文又走「四门物理基准静默建立」——熄火不是开机，基准不该重建，
        // 实测熄火后 1 秒出现幽灵基准日志。基准一旦建立即常驻，只有真正的冷启动才重新建立。
        // 铁律：绝对不清除 lastVoiceTime 和 lastTimeFL/FR/RL/RR 硬件物理防抖！
        // 彻底杜绝点火熄火电源模式跳变时防抖被清空导致连续连报！
        if (changed) {
            AppLogger.i("车门与尾门", "熄火休眠复位: 四门乘员感知状态机重置归位");
        }
    }

    /** 点火通电基准吸收：车主点火上电瞬间对齐基准，杜绝点火连环补报开门关门旧账 */
    public synchronized void establishCurrentAsBaseline() {
        long now = System.currentTimeMillis();
        lastTimeFL = now;
        lastTimeFR = now;
        lastTimeRL = now;
        lastTimeRR = now;
        isBaselineEstablished = true;
        isDriverInside = true;
        AppLogger.i("车门与尾门", "点火通电基准吸收对齐: FL=" + currentFL + ", FR=" + currentFR + ", RL=" + currentRL + ", RR=" + currentRR);
    }

    /** 车辆点火/上电/运行中：主驾一定在车内，避免"车门已打开"被误判为上车 */
    public synchronized void markDriverInside() {
        if (!isDriverInside) {
            isDriverInside = true;
            doorActionIntent.put("FL", INTENT_NONE);
            AppLogger.i("车门与尾门", "点火/上电确认 -> 主驾已就坐基准建立");
        }
    }

    /** 冷启动/解锁唤醒：主驾可能即将登车，把主驾座椅先置为'车外'，这样开门会播报"车门已打开" */
    public synchronized void markDriverMayEnter() {
        isDriverInside = false;
        doorActionIntent.put("FL", INTENT_NONE);
        AppLogger.i("车门与尾门", "冷启动/解锁 -> 主驾待登车基准建立");
    }

    /**
     * 更新四门物理状态 (由串口 b6 整体更新，或 MCULog 单门更新)
     */
    public synchronized void updateDoors(int fl, int fr, int rl, int rr, boolean voiceMasterSwitch, SharedPreferences prefs) {
        long now = System.currentTimeMillis();
        boolean universalMode = PrefUtils.getBoolean(prefs, "voice_door_mode_universal", false);

        // 1. 行车途中守护：若车速大于0，证明车辆处于行驶状态，主驾必然就坐且四门全关，杜绝行车误报
        if (VehicleAutomationService.currentSpeedKmH > 0) {
            isDriverInside = true;
            currentFL = 0;
            currentFR = 0;
            currentRL = 0;
            currentRR = 0;
            isBaselineEstablished = true;
            return;
        }

        // 2. 开机/首包物理基准静默建立（记录当前真实物理电平，首包绝对不发声，杜绝点火后补报旧账）
        if (!isBaselineEstablished) {
            currentFL = (fl >= 0) ? fl : 0;
            currentFR = (fr >= 0) ? fr : 0;
            currentRL = (rl >= 0) ? rl : 0;
            currentRR = (rr >= 0) ? rr : 0;
            lastTimeFL = now;
            lastTimeFR = now;
            lastTimeRL = now;
            lastTimeRR = now;
            isBaselineEstablished = true;
            AppLogger.i("车门与尾门", "四门物理基准静默建立: FL=" + currentFL + ", FR=" + currentFR + ", RL=" + currentRL + ", RR=" + currentRR);
            if (listener != null) {
                listener.onDoorStateChanged(currentFL, currentFR, currentRL, currentRR);
            }
            return;
        }

        boolean changed = false;

        // 2. 主驾驶门 (FL) 独立状态判定
        if (fl >= 0 && fl != currentFL && (now - lastTimeFL > DOOR_PHYSICAL_DEBOUNCE_MS)) {
            // 【2026-12-09 修正】原实现先赋 lastTimeFL=now 再算 (now - lastTimeFL)，差值恒为 0，
            // 「防抖窗口已过=0ms」这条日志永远是假的，排查多门抖动时会被误导。改为先取差值再赋值。
            long sinceLastFL = now - lastTimeFL;
            lastTimeFL = now;
            changed = true;
            AppLogger.i("车门与尾门", "FL 状态跃变: " + currentFL + " -> " + fl + " | 防抖窗口已过=" + sinceLastFL + "ms");
            handleDoorTransition("FL", "主驾", fl, currentFL, universalMode, voiceMasterSwitch, prefs);
            currentFL = fl;
        }

        // 3. 副驾驶门 (FR) 独立状态判定
        if (fr >= 0 && fr != currentFR && (now - lastTimeFR > DOOR_PHYSICAL_DEBOUNCE_MS)) {
            long sinceLastFR = now - lastTimeFR;
            lastTimeFR = now;
            changed = true;
            AppLogger.i("车门与尾门", "FR 状态跃变: " + currentFR + " -> " + fr + " | 防抖窗口已过=" + sinceLastFR + "ms");
            handleDoorTransition("FR", "副驾", fr, currentFR, universalMode, voiceMasterSwitch, prefs);
            currentFR = fr;
        }

        // 4. 左后座门 (RL) 独立状态判定
        if (rl >= 0 && rl != currentRL && (now - lastTimeRL > DOOR_PHYSICAL_DEBOUNCE_MS)) {
            long sinceLastRL = now - lastTimeRL;
            lastTimeRL = now;
            changed = true;
            AppLogger.i("车门与尾门", "RL 状态跃变: " + currentRL + " -> " + rl + " | 防抖窗口已过=" + sinceLastRL + "ms");
            handleDoorTransition("RL", "左后", rl, currentRL, universalMode, voiceMasterSwitch, prefs);
            currentRL = rl;
        }

        // 5. 右后座门 (RR) 独立状态判定
        if (rr >= 0 && rr != currentRR && (now - lastTimeRR > DOOR_PHYSICAL_DEBOUNCE_MS)) {
            long sinceLastRR = now - lastTimeRR;
            lastTimeRR = now;
            changed = true;
            AppLogger.i("车门与尾门", "RR 状态跃变: " + currentRR + " -> " + rr + " | 防抖窗口已过=" + sinceLastRR + "ms");
            handleDoorTransition("RR", "右后", rr, currentRR, universalMode, voiceMasterSwitch, prefs);
            currentRR = rr;
        }

        if (changed && listener != null) {
            listener.onDoorStateChanged(currentFL, currentFR, currentRL, currentRR);
        }
    }

    /**
     * 单门状态跃变处理 (0ms 瞬发响应，打断旧声音)
     *
     * 【2026-12-09 车主明确取舍】多门同时开关时不做聚合播报，采用「最新门状态直接掐断旧的」：
     * 分门语音开头几个字就已特指是哪扇门，被新门掐断不影响判断；车主只要听到最新门状态。
     * 因此本方法保留「开声前掐掉旧门语音」，但掐声动作已挪到 1.5s 重复抑制判断之后 ——
     * 被抑制的重复信号自己不发声，也就不该白掐掉别人的声音（原来顺序写反了）。
     */
    private void handleDoorTransition(String doorCode, String doorName, int newSts, int oldSts, boolean universalMode, boolean voiceMasterSwitch, SharedPreferences prefs) {
        long now = System.currentTimeMillis();

        String voiceKey = doorCode + "_" + newSts;
        Long last = lastVoiceTime.get(voiceKey);
        if (last != null && (now - last) < DOOR_VOICE_DEBOUNCE_MS) {
            AppLogger.i("车门与尾门", "同门同动作 1.5s 内重复触发，已抑制: " + doorName + (newSts == 1 ? "开" : "关"));
            return;
        }

        // 确认本门要出声了，才掐掉上一句旧门语音 —— 手拨即静，干脆立断
        if (voicePlayer != null) {
            voicePlayer.stopCurrentVoice();
        }
        lastVoiceTime.put(voiceKey, now);

        // 1. 行车中门开判定 (挂入前进挡、倒车挡或车速大于0) -> 最高优先级紧急报警
        boolean isDriving = (VehicleAutomationService.lastGearPos == 2 || VehicleAutomationService.lastGearPos == 4 || VehicleAutomationService.currentSpeedKmH > 0);

        if (newSts == 1) { // ============ 【开门动作】 ============
            if (isDriving) {
                AppLogger.w("车门与尾门", "【安全提示】行车中 " + doorName + "车门打开！触发安全提醒");
                if (voiceMasterSwitch && voicePlayer != null) {
                    voicePlayer.play("door_open.mp3", doorName + "车门未关好");
                }
                return;
            }

            AppLogger.i("车门与尾门", doorName + "车门已打开 | 即将触发迎宾音");

            if (universalMode) {
                boolean enableOpen = PrefUtils.getBoolean(prefs, "voice_enable_door_universal_open", true);
                if (voiceMasterSwitch && enableOpen && voicePlayer != null) {
                    voicePlayer.play("door_open.mp3", "车门已打开");
                }
            } else {
                String openKey = "voice_enable_door_" + doorCode.toLowerCase();
                boolean enableOpen = PrefUtils.getBoolean(prefs, openKey, true);
                if (voiceMasterSwitch && enableOpen && voicePlayer != null) {
                    // v1.8.32.13：分门语音统一成「<位置>车门已打开」的固定句，
                    // 与音频文件台词逐字一致，副驾不再播「欢迎乘车」这种带感情色彩的多余描述。
                    String soundFile = "door_fl.mp3";
                    String text = "主驾车门已打开";
                    if ("FR".equals(doorCode)) {
                        soundFile = "door_fr.mp3";
                        text = "副驾车门已打开";
                    } else if ("RL".equals(doorCode)) {
                        soundFile = "door_rl.mp3";
                        text = "左后侧门已打开";
                    } else if ("RR".equals(doorCode)) {
                        soundFile = "door_rr.mp3";
                        text = "右后侧门已打开";
                    }
                    voicePlayer.play(soundFile, text);
                }
            }
        } else { // ============ 【关门动作】 ============
            AppLogger.i("车门与尾门", doorName + "车门已关闭");

            if (universalMode) {
                boolean enableClose = PrefUtils.getBoolean(prefs, "voice_enable_door_universal_close", true);
                if (voiceMasterSwitch && enableClose && voicePlayer != null) {
                    voicePlayer.play("door_close.mp3", "车门已关好");
                }
            } else {
                // 独立分门模式
                String closeKey = "voice_enable_door_" + doorCode.toLowerCase() + "_close";
                boolean enableClose = PrefUtils.getBoolean(prefs, closeKey, true);
                if (voiceMasterSwitch && enableClose && voicePlayer != null) {
                    // v1.8.32.13：与开门句对称，统一成「<位置>车门已关闭」。
                    String soundFile = "door_fl_close.mp3";
                    String text = "主驾车门已关闭";

                    if ("FR".equals(doorCode)) {
                        soundFile = "door_fr_close.mp3";
                        text = "副驾车门已关闭";
                    } else if ("RL".equals(doorCode)) {
                        soundFile = "door_rl_close.mp3";
                        text = "左后侧门已关闭";
                    } else if ("RR".equals(doorCode)) {
                        soundFile = "door_rr_close.mp3";
                        text = "右后侧门已关闭";
                    }
                    voicePlayer.play(soundFile, text);
                }
            }
        }
    }

    public int getCurrentRL() { return currentRL; }
    public int getCurrentRR() { return currentRR; }
    public boolean isAnyDoorOpen() {
        return currentFL == 1 || currentFR == 1 || currentRL == 1 || currentRR == 1;
    }
}
