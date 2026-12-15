package app.onepve.geely2022.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import app.onepve.geely2022.services.VehicleAutomationService;

/**
 * 车辆换挡独立状态机 (GearStateMachine)
 * 纯粹聚焦于 AVM 物理挡位信号，播报采用「P 挡静默，换出激活，换回播报」策略
 *
 * 权威输入源 (唯一真源):
 * VehId=Vehicle_Gear value=0xNN (CAN 报文，低 4 位=物理挡位 2=D, 3=N, 4=R, 5=P, 6/7=S)
 *
 * 【2026-12-07 更正】原注释声明的「MCULog:GearPosition: x 毫秒直出」在实车日志中并不存在
 * （三份实车包 grep MCULog 共命中 0 条挡位行，仓库内也零解析路径），属误导性死注释，已删除。
 * 挡位只有 VehId=Vehicle_Gear 一条来源，请勿再向本文件添加第二信号源注释。
 *
 * 【2026-12-15 日志 358742 补充】VehicleAutomationService 在快速通道里另补了一路
 * 车机 VehicleManager/InteractiveServiceImpl 的 onDrivingStatusChanged driveMode:X档 作为补充信源
 * （实车 14 次换挡 14 次全报、3~120ms 到手；Vehicle_Gear 快速连拨时会缺帧且晚到 1~4 秒）。
 * 该解析与旧帧拦截都在 VehicleAutomationService 完成，本状态机仍只吃 gear 整数，不关心来源。
 *
 * 【L4 更正】原类注释声称本类内置「有人感知状态机」，并把 isGearVoiceArmed 描述成播报开关。
 * 实测该字段只被赋值与打日志，从未参与任何播报判定；P 挡播报的真实判据是防抖任务内
 * 「从非 P 挡切回 P 挡(prevGear != 5)」。本字段保留为诊断留痕（门禁契约要求 updateGear 内含该标记），
 * 但注释不再声称它控制播报，避免误导后续维护者以为改它能静音。
 * 若将来真要接入判定，必须先用实车验证 P->D 直挂场景不会因此变哑巴。
 */
public class GearStateMachine {
    private static final String TAG = "GearStateMachine";

    public interface GearStateListener {
        void onGearChanged(int gear);
    }

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private VehicleVoicePlayer voicePlayer;
    private GearStateListener listener;

    private int lastGearPos = -1;
    private int isGearVoiceArmed = 0; // 0=P挡静默休眠态, 1=车主激活态。【L4 更正】本字段目前只做诊断留痕，不参与播报判定，见类注释
    private long bootInitTimeMs = System.currentTimeMillis(); // 开机/重置时间戳，用于冷启动自检毛刺吸收
    private Runnable pendingGearTask = null;
    private int pendingTargetGear = -1; // 防抖期目标挡位：同目标心跳不重置计时器
    // 换挡稳定收敛窗口：物理挡位必须连续稳定满 120ms 才算「确认跃变」并播报。
    // 【2026-12-09 实车日志 722815 实测回放定值】本值曾被放宽到 300ms，实测回放后改回 120ms：
    //   · 日志里 13ms 的 N、101ms 的 N 这类极短过渡态本就播不出来（旧代码物理挡位一变即掐声，
    //     短命态撑不到播报），300ms 窗口对它们毫无额外收益；
    //   · 日志里其余 N 挡都停了 660~1150ms，远超 300ms —— 实测两窗口播报序列完全相同
    //     (各 3 次 N、共 7 条)，证明「播报错乱」的根因不是窗口太短，
    //     而是换挡模块两处无条件掐声 (已删) 与被顶替播报零留痕 (已修)；
    //   · 300ms 让端到端播报从最坏 206ms 涨到 386ms —— 起步场景里车已经在动声音才出，
    //     正是车主说的「车开走了才播」。车主拍板取回 120ms。
    // 保留 120ms 的实际作用：过滤 CAN 报文瞬态毛刺，避免单次抖动误播。
    private static final long GEAR_DEBOUNCE_MS = 120;

    public static int normalizeGear(int rawGear) {
        int low = rawGear & 0x0F;
        if (rawGear > 0x0F && low >= 2 && low <= 7) {
            // 吉利 E02 复合高位报文 (如 0x12 舒适模式D挡 -> low=2, 0x15 P挡 -> low=5)
            if (low == 6 || low == 7) return 6;
            return low;
        }
        switch (rawGear) {
            case 2:
            case 17: // 0x11 D挡
            case 18: // 0x12 D挡 (低4位=2, 舒适模式D挡)
                return 2;
            case 3:
            case 19: // 0x13 N挡 (低4位=3)
                return 3;
            case 4:
            case 20: // 0x14 R挡 (低4位=4)
                return 4;
            case 5:
            case 21: // 0x15 P挡 (低4位=5)
                return 5;
            case 6:
            case 7:
            case 22: // 0x16 S挡
                return 6;
            default:
                // 【L3 修正】未知值原样返回 rawGear 会让首包基准与 getGear() 拿到未归一化的脏值。
                // 这里统一返回 -1（未知），由 updateGear 的合法性检查直接拦掉，语义清晰。
                if (low >= 2 && low <= 7) return (low == 7 ? 6 : low);
                return -1;
        }
    }

    public GearStateMachine(Context context, VehicleVoicePlayer voicePlayer) {
        this.context = context.getApplicationContext();
        this.voicePlayer = voicePlayer;
    }

    public void setListener(GearStateListener listener) {
        this.listener = listener;
    }

    public void setVoicePlayer(VehicleVoicePlayer voicePlayer) {
        this.voicePlayer = voicePlayer;
    }

    // 安全兜底版挡位查询：无信号(-1)时默认当P挡(5)处理，专供业务安全判断使用（P挡+零车速等11处调用）
    public int getGear() { return lastGearPos == -1 ? 5 : lastGearPos; }

    /**
     * 车辆熄火/断电/休眠复位：状态机重置归零，下一次点火绝对静默
     * ⚠️ 幂等静默铁律：本方法被 MCU 心跳周期性触发，仅在「状态真正发生变化」时才写一条日志，
     * 严禁熄火后每个心跳都刷同一条 —— 否则守护日志会被单条消息无限刷屏（车主明确要求）。
     */
    public synchronized void resetState() {
        if (pendingGearTask != null) {
            mainHandler.removeCallbacks(pendingGearTask);
            pendingGearTask = null;
        }
        boolean changed = (lastGearPos != -1 || isGearVoiceArmed != 0);
        lastGearPos = -1;
        isGearVoiceArmed = 0;
        bootInitTimeMs = System.currentTimeMillis();
        if (changed) {
            AppLogger.i("挡位与模式", "熄火休眠: 换挡状态机重置归零 (armed=0, lastGear=-1)");
        }
    }

    // 原始真值版挡位查询：无信号时如实返回-1，不做假设。车型适配层(IVehicleSensorAdapter)专用，各车型平台实现此方法
    public synchronized int getCurrentGear() {
        return lastGearPos;
    }

    /**
     * 静默同步挡位缓存（专供熄火/下电期间的周期性挡位心跳使用）。
     * 【2026-12-07 实车日志 377465 修正】熄火后底盘仍会以 500ms 轮询上报 P 挡，
     * 此时状态机已被 resetState() 归零（lastGearPos=-1）；若走 updateGear() 会重新触发
     * 「开机基准初始化」——熄火不是开机，基准不该重建，实测熄火后 20ms 出现幽灵基准日志。
     * 本方法只同步缓存值，绝不写日志、绝不触发 listener、绝不动武装位。
     */
    public synchronized void syncBaselineSilently(int rawGear) {
        if (rawGear <= 0) return;
        int gear = normalizeGear(rawGear);
        if (gear < 2 || gear > 7) return;
        // 熄火期间保持静默：武装位恒为 0，挡位缓存只作记录，不参与任何播报判定
        lastGearPos = gear;
        isGearVoiceArmed = 0;
    }

    public synchronized void updateGear(int rawGear, final boolean voiceMasterSwitch, final SharedPreferences prefs) {
        if (rawGear <= 0) return;
        final int gear = normalizeGear(rawGear);
        // 严格挡位合法性检查：仅允许 2(D)、3(N)、4(R)、5(P)、6/7(S) 真实物理挡位，拦截 1 等非标诊断脏数据
        if (gear < 2 || gear > 7) return;

        // 1. 开机首包基准处理：车辆熄火后硬件强制锁 P 挡 (5)
        if (lastGearPos == -1) {
            // 开机冷启动：无论首包收到的是物理 P 挡还是当前静止状态，统一静默确立基准，开机绝对不误播任何挡位声音！
            lastGearPos = (gear >= 2 && gear <= 7) ? gear : 5;
            isGearVoiceArmed = (lastGearPos == 5) ? 0 : 1;
            AppLogger.i("挡位与模式", "开机基准初始化: 确立当前基准为【" + getGearName(lastGearPos) + "】(静默建立基准，开机绝不误播，armed=" + isGearVoiceArmed + ")");
            if (listener != null) {
                listener.onGearChanged(lastGearPos);
            }
            return;
        }

        // 物理跳变回落防抖铁律：
        // 若当前有正在倒计时的防抖任务（例如毛刺 5->2），若信号瞬间又跳回当前稳定挡位 (5)，
        // 必须立即撤销该未到期的毛刺防抖任务并清空 pendingTargetGear，彻底吸收瞬态毛刺，杜绝误播！
        if (gear == lastGearPos) {
            if (pendingGearTask != null) {
                mainHandler.removeCallbacks(pendingGearTask);
                pendingGearTask = null;
                pendingTargetGear = -1;
                AppLogger.i("挡位与模式", "瞬态自检毛刺已吸收: 挡位已恢复为当前稳定挡位 " + getGearName(lastGearPos) + "，撤销未到期防抖任务");
            }
            return;
        }

        // 防抖核心铁律：同目标挡位的 CAN 心跳直接忽略，绝不重置计时器
        // 否则心跳间隔<160ms 时防抖任务永远无法到期，首次换挡永久无声
        if (gear == pendingTargetGear && pendingGearTask != null) {
            return; // 同目标，让已投递的防抖任务自然到期
        }

        // 【2026-12-09 实车日志 722815 修正】此处原有的「物理挡位一变就立刻掐灭全场语音」已删除。
        // 实测这就是快速换挡丢声的元凶：08:17:17.419 已确认 N→D 并提交播放 gear_d.mp3，
        // 08:17:17.456 物理挡位闪过 N（只停了 13ms 的过渡态），这一行立刻把还在准备中的
        // gear_d 掐掉，播放线程发现会话已过期直接 return —— 一声响都没出，且日志零痕迹。
        // 中间过渡挡位根本不该有掐声权：它随时可能被防抖吸收，掐了却不播，纯属白白牺牲别人。
        // 现在只保留「确认跃变后、真正开声前」那一次掐声（见下方防抖任务内），
        // 过渡态一律不掐 —— 快速连拨时旧挡位声音最多多留 300ms，换来「只播最终稳定挡位、绝不丢声」。

        // 目标挡位变了（如快速连切 P->N->D），才取消旧任务重新计时
        if (pendingGearTask != null) {
            mainHandler.removeCallbacks(pendingGearTask);
            pendingGearTask = null;
        }
        pendingTargetGear = gear;

        final int prevGear = lastGearPos;
        pendingGearTask = new Runnable() {
            @Override
            public void run() {
                synchronized (GearStateMachine.this) {
                    pendingGearTask = null;
                    pendingTargetGear = -1;
                    if (gear == lastGearPos) return;

                    AppLogger.i("挡位与模式", "挡位确认跃变: " + getGearName(lastGearPos) + " -> " + getGearName(gear) + ", armed=" + isGearVoiceArmed);

                    // 1. 换出 P 挡真正进入行车/运行挡 (D挡2, N挡3, R挡4, S挡6/7)，才允许武装状态机
                    if (gear == 2 || gear == 3 || gear == 4 || gear == 6 || gear == 7) {
                        isGearVoiceArmed = 1;
                    }

                    // 2. 播报判定 (干脆利落短句，绝不排队延时)
                    // 组闸门：车主关掉「换挡播报」整组时，本组一律不播，
                    // 但每个挡位各自的设置值原封不动保留，重新打开即恢复。
                    // 【2026-12-09 修正】此处原有的无条件 stopCurrentVoice() 已删除，两个原因：
                    //   ① 它会把正在播的更高优先级语音一并掐掉；删掉后由仲裁器按优先级裁决，
                    //      高优先级照常压制换挡（2026-12-09 起最高级为 P1，P0 档位已拔除）。
                    //   ② 它发生在「确认要播」之前：若该挡位语音被车主单独关掉，掐了却不播，
                    //      表现为「没换挡，声音莫名断了」。现在只有真要出声才提交给仲裁器，
                    //      抢占由仲裁器完成（P1 打断 P2/P3、同级 P1 只留最新）。
                    boolean gearGate = prefs.getBoolean("voice_gate_gear", true);
                    if (voiceMasterSwitch && gearGate) {
                        boolean enableD = prefs.contains("voice_enable_gear_d") ? prefs.getBoolean("voice_enable_gear_d", true) : prefs.getBoolean("enable_gear_d", true);
                        boolean enableR = prefs.contains("voice_enable_gear_r") ? prefs.getBoolean("voice_enable_gear_r", true) : prefs.getBoolean("enable_gear_r", true);
                        boolean enableN = prefs.contains("voice_enable_gear_n") ? prefs.getBoolean("voice_enable_gear_n", true) : prefs.getBoolean("enable_gear_n", true);
                        boolean enableS = prefs.contains("voice_enable_gear_s") ? prefs.getBoolean("voice_enable_gear_s", true) : prefs.getBoolean("enable_gear_s", true);
                        boolean enableP = prefs.contains("voice_enable_gear_p") ? prefs.getBoolean("voice_enable_gear_p", true) : prefs.getBoolean("enable_gear_p", true);

                        if (gear == 2) { // D 挡
                            if (enableD && voicePlayer != null) {
                                voicePlayer.play("gear_d.mp3", "前进档");
                            }
                        } else if (gear == 4) { // R 挡
                            if (enableR && voicePlayer != null) {
                                voicePlayer.play("gear_r.mp3", "倒车档");
                            }
                        } else if (gear == 3) { // N 挡
                            if (enableN && voicePlayer != null) {
                                voicePlayer.play("gear_n.mp3", "空档");
                            }
                        } else if (gear == 6 || gear == 7) { // S 挡
                            if (enableS && voicePlayer != null) {
                                voicePlayer.play("gear_s.mp3", "运动档");
                            }
                        } else if (gear == 5) { // P 挡
                            // 核心铁律：只要是从非 P 挡切换回 P 挡（prevGear != 5），100% 灵敏播报驻车挡！
                            // 彻底消除按 P 键偶尔哑巴无声的顽疾！
                            if (prevGear != 5) {
                                if (enableP && voicePlayer != null) {
                                    voicePlayer.play("gear_p.mp3", "已驻车");
                                }
                            }
                            isGearVoiceArmed = 0; // 归零！进入休眠态
                        }
                    }

                    lastGearPos = gear;
                    if (listener != null) {
                        listener.onGearChanged(lastGearPos);
                    }
                }
            }
        };

        // 动态防抖策略：
        // 【L2 修正】原注释声称「所有挡位严格 0ms 瞬发」，但 debounceTime 恒等于 GEAR_DEBOUNCE_MS(120ms)，
        // 下面的 0ms 分支永远不可达，属死代码与误导性注释，已删除。
        // 实际行为就是恒定 120ms 防抖窗口：用于过滤快速拨挡的中间过渡态，避免破音掐断。
        mainHandler.postDelayed(pendingGearTask, GEAR_DEBOUNCE_MS);
    }

    private String getGearName(int gear) {
        switch (normalizeGear(gear)) {
            case 2: return "D挡(前进)";
            case 3: return "N挡(空挡)";
            case 4: return "R挡(倒车)";
            case 5: return "P挡(驻车)";
            case 6:
            case 7: return "S挡(运动)";
            default: return "挡位(" + gear + ")";
        }
    }
}
