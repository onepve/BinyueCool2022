#!/usr/bin/env python3
"""卡片级与按钮级原子契约门禁 (Card & Button Contract Gate)

严格落实车主定案铁律：
1. 每一个功能卡片、每一个按钮对应的底层业务逻辑必须全部纳入独立门禁；
2. 修 bug 时严格禁止连带修改其他功能卡片或按钮的代码；
3. 如果修某个 bug 必须调整其他卡片且被门禁拦截，必须向车主详细说明改动理由与破坏性影响并经明确确认授权后方可按范围放开！
"""

import os
import re
import sys
import hashlib

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
JAVA_BASE = os.path.join(BASE_DIR, "app/src/main/java/app/onepve/geely2022")
ASSETS_BASE = os.path.join(BASE_DIR, "app/src/main/assets")
WEB_BASE = os.path.join(BASE_DIR, "web/src")

def clean_code(source: str) -> str:
    pattern = r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*.*?\*/'
    return re.sub(pattern, lambda m: '' if m.group(0).startswith(('//', '/*')) else m.group(0), source, flags=re.S)

def extract_region(source: str, marker: str, is_vue: bool = False) -> str:
    if marker not in source:
        raise ValueError(f"Marker not found: {marker}")
    if is_vue:
        start = source.index(marker)
        left = max(0, start - 600)
        right = min(len(source), start + 2500)
        return source[left:right]
    start = source.index(marker)
    opening = source.find('{', start)
    if opening == -1:
        return source[start:start+10000]
    depth = 0
    for token in re.finditer(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|[{}]', source[opening:]):
        if token.group(0) == '{':
            depth += 1
        elif token.group(0) == '}':
            depth -= 1
            if depth == 0:
                return source[opening + 1:opening + token.start()]
    return source[opening + 1:opening + 10000]

# 卡片级与按钮级全量原子契约定义
# 格式: (卡片名称, 按钮/功能名称, 文件路径, 函数/代码块Marker, 必须包含正则列表, 严禁包含正则列表)
CARD_BUTTON_CONTRACTS = [
    # ==========================================
    # 1. 【车身联动卡片】(Door & Body Linkage)
    # ==========================================
    (
        "车身联动卡片", "车速达标行程闭锁完整逻辑硬哈希锁死 (processVehicleSpeedAutomation)",
        os.path.join(JAVA_BASE, "services/VehicleAutomationService.java"),
        "private void processVehicleSpeedAutomation",
        [r"speedAutoplayTriggeredInTrip = true;", r"isEngineRunning\(\)"],
        [],
        "defe6c2ba46341bd55dc0aebf79027ae4c1131b9901d8914f4e80eb787885734"
    ),
    (
        "车身联动卡片", "音乐唤醒与方向盘下一曲派发完整实现硬哈希锁死 (triggerMusicAutoplay)",
        os.path.join(JAVA_BASE, "services/VehicleAutomationService.java"),
        "private void triggerMusicAutoplay",
        [r"sendMediaKeyEventPublic\(KeyEvent\.KEYCODE_MEDIA_NEXT\)", r"sendExplicitMediaButtonToPackage"],
        [],
        "667d4d3a52c8376079af93bf719b7c9329e0f3069d0d81e35a45da162852c989",
    ),
    (
        "车身联动卡片", "主驾车门开关联动 (door_fl)",
        os.path.join(JAVA_BASE, "utils/DoorStateManager.java"),
        "public synchronized void updateDoors",
        [r'handleDoorTransition\("FL"', r'currentFL'],
        []
    ),
    (
        "车身联动卡片", "副驾车门开关联动 (door_fr)",
        os.path.join(JAVA_BASE, "utils/DoorStateManager.java"),
        "public synchronized void updateDoors",
        [r'handleDoorTransition\("FR"', r'currentFR'],
        []
    ),
    (
        "车身联动卡片", "后排车门开关联动 (door_rl / door_rr)",
        os.path.join(JAVA_BASE, "utils/DoorStateManager.java"),
        "public synchronized void updateDoors",
        [r'handleDoorTransition\("RL"', r'handleDoorTransition\("RR"'],
        []
    ),
    (
        "车身联动卡片", "通用车门与独立分门模式仲裁",
        os.path.join(JAVA_BASE, "utils/DoorStateManager.java"),
        "public synchronized void updateDoors",
        [r"universalMode", r"voice_door_mode_universal"],
        []
    ),

    # ==========================================
    # 2. 【挡位安全卡片】(Gear Safety Management)
    # ==========================================
    (
        "挡位安全卡片", "P挡驻车锁止安全联动 (gear_p)",
        os.path.join(JAVA_BASE, "utils/GearStateMachine.java"),
        "public synchronized void updateGear",
        [r"isGearVoiceArmed", r"5", r"gear_p"],
        []
    ),
    (
        "挡位安全卡片", "R挡倒车优先联动 (gear_r)",
        os.path.join(JAVA_BASE, "utils/GearStateMachine.java"),
        "public synchronized void updateGear",
        [r"4", r"gear_r"],
        []
    ),
    (
        "挡位安全卡片", "D挡前进挡联动 (gear_d)",
        os.path.join(JAVA_BASE, "utils/GearStateMachine.java"),
        "public synchronized void updateGear",
        [r"2", r"gear_d"],
        []
    ),
    (
        "挡位安全卡片", "N挡空挡防溜车联动 (gear_n)",
        os.path.join(JAVA_BASE, "utils/GearStateMachine.java"),
        "public synchronized void updateGear",
        [r"3", r"gear_n"],
        []
    ),
    (
        "挡位安全卡片", "换挡防抖与瞬态切歌掐灭保护",
        os.path.join(JAVA_BASE, "utils/GearStateMachine.java"),
        "public synchronized void updateGear",
        [r"GEAR_DEBOUNCE_MS", r"pendingTargetGear"],
        []
    ),

    # ==========================================
    # 3. 【驾驶模式卡片】(4 大专车驾驶模式)
    # ==========================================
    (
        "驾驶模式卡片", "舒适模式 (Comfort) 独立旋钮响应",
        os.path.join(JAVA_BASE, "utils/DriveModeManager.java"),
        "public synchronized void updateDriveMode",
        [r"MODE_COMFORT", r"mode_comfort"],
        []
    ),
    (
        "驾驶模式卡片", "经济模式 (Eco) 独立旋钮响应",
        os.path.join(JAVA_BASE, "utils/DriveModeManager.java"),
        "public synchronized void updateDriveMode",
        [r"MODE_ECO", r"mode_eco"],
        []
    ),
    (
        "驾驶模式卡片", "运动模式 (Sport) 独立旋钮响应",
        os.path.join(JAVA_BASE, "utils/DriveModeManager.java"),
        "public synchronized void updateDriveMode",
        [r"MODE_SPORT", r"mode_sport"],
        []
    ),
    (
        "驾驶模式卡片", "智能模式 (Smart) 专车模式锁定 (严禁雪地/越野)",
        os.path.join(JAVA_BASE, "utils/DriveModeManager.java"),
        "public synchronized void updateDriveMode",
        [r"MODE_SMART", r"mode_smart"],
        [r"雪地模式", r"越野模式", r"泥地模式", r"沙地模式"]
    ),

    # ==========================================
    # 4. 【多媒体接管卡片】(蓝牙音频 / A2DP)
    # ==========================================
    (
        "多媒体接管卡片", "2号蓝牙物理通道硬选通广播 (SOURCE_TYPE_BLUETOOTH=2)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "public synchronized void activateBluetoothChannel",
        [r"SOURCE_TYPE_BLUETOOTH", r"updateCurrentSourceType", r"sendKeepSourceBroadcastWhenFrozen"],
        [r"isAutoWakeSuppressed", r"dummyListener"]
    ),
    (
        "多媒体接管卡片", "常驻 MAY_DUCK 蓝牙闪避焦点守护 (经车主授权对齐 1.7.47 正式版，保障多媒体冻结后硬件声卡选通)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "public synchronized void requestDuckingFocusWhenFrozen",
        [r"AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK", r"requestAudioFocus"],
        [r"abandonBluetoothFocus"],
        "393b17b25bc40c459e4c8144f1698f5d0fdbf9fed6551a3e056320ec638cabe7"
    ),
    (
        "多媒体接管卡片", "原厂部件蓝牙声道保持广播 (ECARX_WIDGET_BLUETOOTH_PLAY)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "public void sendKeepSourceBroadcastWhenFrozen",
        [r"ECARX_WIDGET_BLUETOOTH_PLAY", r"com\.ecarx\.multimedia"],
        [],
        "3d950febe82a984fdf1d6313aed817b121683c327c844b58a6a5e0fd0bc9781f"
    ),
    (
        "多媒体接管卡片", "微信语音推流防误杀与静默守护 (A2DP Streaming 保护与免抢播)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "private void registerA2dpReceiver",
        [r"a2dpStreaming", r"activateBluetoothChannel", r"connectBtMediaBrowser"],
        [r"pauseBluetoothSinkWhenFrozen"]
    ),
    (
        "多媒体接管卡片", "底层 A2dpMediaBrowserService 直连通道锁死",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "private synchronized void connectBtMediaBrowser",
        [r"A2dpMediaBrowserService", r"com\.android\.bluetooth"],
        [],
        "b3f493348f72f461c25cb8336b70f72a21f20669b95def25df469fdd88c2710d"
    ),
    (
        "多媒体接管卡片", "国科 GOC 驱动解静音唤醒锁死 (wakeBluetoothAudioSink)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "public void wakeBluetoothSinkWhenFrozen",
        [r"requestDuckingFocusWhenFrozen\(\)", r"btMediaController\.getTransportControls\(\)\.play\(\)", r"mc\.getTransportControls\(\)\.play\(\)"],
        [],
        "f716c321e840eff4faa0d75e6792d90b208f1c0b573e482b2b112525e9527cea"
    ),
    (
        "多媒体接管卡片", "微信推流绝不抢占压低焦点硬哈希刚性锁死 (requestDuckingFocusForIncomingVoice)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "public synchronized void ensureNoDuckingFocus",
        [r"if \(voiceDuckingFocusRequest != null\)", r"abandonDuckingFocus\(\)"],
        [r"AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK", r"USAGE_ASSISTANCE_NAVIGATION_GUIDANCE"],
        "0f0643d52480221a38cd5bdc20a191b2ad5fdb3084289e30b71ee420415d4740"
    ),
    (
        "多媒体接管卡片", "微信语音放音残留压低焦点释放 (abandonDuckingFocus)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "public synchronized void abandonDuckingFocus",
        [r"abandonAudioFocusRequest"],
        [],
        "0d655b739f6b2956aed537981cfc953801487abf6d6d60863de18b721d3abde3"
    ),
    (
        "多媒体接管卡片", "微信语音推流广播监听与通道守护锁死 (A2DP / AVRCP)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "private void registerA2dpReceiver",
        [r"ensureNoDuckingFocus", r"abandonDuckingFocus", r"wakeBluetoothSinkWhenFrozen"],
        [],
        "08a8b5bd85d8d230800935a96089cc9f83b13db15d13615b39cdde9e6ecfea5c"
    ),
    (
        "多媒体接管卡片", "推流停止即时掐灭手机排队播放锁死 (pauseBluetoothAudioSink)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "public void pauseBluetoothSinkWhenFrozen",
        [r"btMediaController\.getTransportControls\(\)\.pause\(\)", r"mc\.getTransportControls\(\)\.pause\(\)"],
        [],
        "85b060a2d416e5e7406fded251c8868a40cf606123924edc09c8f7620fa3d1d3"
    ),
    (
        "多媒体接管卡片", "微信音频平滑压低与自动恢复音量锁死 (duckMediaVolume)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "public synchronized void duckMediaVolume",
        [r"setStreamVolume", r"STREAM_MUSIC"],
        []
    ),
    (
        "多媒体接管卡片", "微信语音音量智能动态补偿锁死 (syncVoiceCompensationConfig)",
        os.path.join(JAVA_BASE, "utils/EasMediaBridge.java"),
        "public synchronized void syncVoiceCompensationConfig",
        [r"voiceCompensationEnabled", r"voiceCompensationOffset"],
        []
    ),
    (
        "多媒体接管卡片", "微信播放前静音/暂停状态机守卫锁死 (严禁误自启音乐)",
        os.path.join(JAVA_BASE, "services/VehicleAutomationService.java"),
        "public boolean isAnyMediaPlaying",
        [r"com\.android\.bluetooth", r"STATE_PLAYING"],
        []
    ),

    # ==========================================
    # 5. 【多媒体接管卡片】(音乐拉活与安全续播)
    # ==========================================
    (
        "多媒体接管卡片", "冷启动特权服务拉活 (QQ音乐等底层唤醒)",
        os.path.join(JAVA_BASE, "services/VehicleAutomationService.java"),
        "public void wakeUpTargetMediaService",
        [r"tryStartComponentService", r"MediaBrowserService"],
        []
    ),
    (
        "多媒体接管卡片", "微信语音中断后延时安全续播 (防抢占)",
        os.path.join(JAVA_BASE, "services/VehicleAutomationService.java"),
        "private void triggerMusicAutoplay",
        [r"isInPhoneCall", r"wakeUpTargetMediaService"],
        []
    ),

    # ==========================================
    # 6. 【电源管理卡片】(点火与下电熄火)
    # ==========================================
    # 【2026-12-07 车主明确授权改动】原契约锁定 SensorModule KEY_STATE 低字节 0x03=OFF。
    #   实车日志 624206/298033/114812/114268 证实：该信号与 FaceIdService 裸值是两套编码，
    #   混用后日志出现 key=14/10/15 这类不存在的档位；真源是 ECarXPowerManagerService 的
    #   MSG_EVENT_CARKEY（iNewCanKey：0=OFF 1=ACC 2=ON 4=点火过渡）与
    #   MSG_EVENT_ENGINE（engineState：0=停转 1=启动中 3=运转 255=熄火瞬间）。
    #   改动影响：熄火/点火判定改由 iNewCanKey + engineState 完成，语义不变、精度更高，
    #   且彻底消除脏档位；未知档位明确不认（fail-closed）。
    (
        "电源管理卡片", "吉利缤越COOL钥匙OFF熄火断电判定 (iNewCanKey=0)",
        os.path.join(JAVA_BASE, "services/VehicleAutomationService.java"),
        "private int parsePowerStateLine",
        [r"P_CAN_KEY", r"key == 0", r"return 0"],
        [r"P_KEY_STATE", r"peps_powermode", r"funvalue", r"funcvalue"]
    ),
    (
        "电源管理卡片", "熄火重置状态机 (换挡与模式归零休眠)",
        os.path.join(JAVA_BASE, "services/VehicleAutomationService.java"),
        "private void resetAllStateMachines",
        [r"gearStateMachine\.resetState", r"driveModeManager\.resetState"],
        []
    ),

    # ==========================================
    # 7. 【方向盘自定义卡片】(方控按键)
    # ==========================================
    # 【2026-12-07 车主明确授权拆除】原契约「360影像压制原厂多媒体」锁死
    #   `am force-stop com.ecarx.multimedia`。车主已用甲壳虫冻结原厂多媒体，
    #   助手不再需要管理多媒体；且该命令走 executePrivileged，会在 ADB 总开关
    #   关闭时回落普通 shell 绕过门禁。车主指示「保持代码无冗余」，故整条契约删除。
    #   （同一断言在 check_recent_regressions.py 里也已按同理由拆除）
    #   保留的普通广播 sendBroadcast(ecarx.intent.action.STOP) 无需特权，不受影响。
    (
        "方向盘自定义卡片", "首选蓝牙MediaSession独占直发锁死 (方控切歌/播放直通)",
        os.path.join(JAVA_BASE, "utils/SteeringWheelKeyManager.java"),
        "private void sendMediaKeyEvent(int keyCode, int targetSource)",
        [r"com\.android\.bluetooth", r"dispatchedToBt", r"mc\.getTransportControls\(\)"],
        []
    ),

    # ==========================================
    # 8. 【语音包定制卡片】(Theme & Sound)
    # ==========================================
    (
        "语音包定制卡片", "车规级前置 ≥280ms 静音说明规范",
        os.path.join(ASSETS_BASE, "voice_readme.txt"),
        "【核心升级特性】",
        [r"280", r"静音", r"ffmpeg"],
        []
    ),
    (
        "语音包定制卡片", "中英文命名双向对照指南",
        os.path.join(ASSETS_BASE, "voice_readme.txt"),
        "【核心升级特性】",
        [r"gear_p\.mp3", r"mode_smart\.mp3", r"door_fl\.mp3"],
        []
    ),
    (
        "语音包定制卡片", "底盘模式中文别名探测 (智能模式专车锁定)",
        os.path.join(JAVA_BASE, "utils/VehicleVoicePlayer.java"),
        "private static String[] getChineseAliases",
        [r"drive_mode_smart", r"智能模式"],
        [r"雪地模式"]
    ),
    (
        "语音包定制卡片", "车载蓝牙活跃免打断硬件混音锁死 (防 Ducking 忽大忽小与 AVRCP 掐断)",
        os.path.join(JAVA_BASE, "utils/VehicleVoicePlayer.java"),
        "private void requestAudioFocus",
        [r"isBluetoothChannelActive", r"bypassing requestAudioFocus"],
        []
    ),

    # ==========================================
    # 9. 【车身联动卡片】(转向灯联动 360 与自适应退出)
    # ==========================================
    (
        "车身联动卡片", "转向灯回正自动退出 360 底层状态机锁死",
        os.path.join(JAVA_BASE, "services/VehicleAutomationService.java"),
        "private void handleTurnSignalState",
        [r"vehicle_turn_signal_360_auto_exit", r"close360Camera"],
        []
    ),
    (
        "车身联动卡片", "转向灯回正按键车规级双行架构锁死 (dual 换行排版)",
        os.path.join(WEB_BASE, "views/LinkView.vue"),
        "toggleTurnSignal360AutoExit",
        [r'variant="dual"', r'回正自动退出', r'回正持续保持'],
        []
    ),

    # ==========================================
    # 10. 【系统底座与体验】(昼夜无感适配与避峰引擎)
    # ==========================================
    (
        "系统底座", "昼夜深色模式平滑切换防重建锁死 (uiMode 无感通知)",
        os.path.join(JAVA_BASE, "MainActivity.java"),
        "public void onConfigurationChanged",
        [r"UI_MODE_NIGHT_MASK", r"onSystemNightModeChanged"],
        []
    ),
    (
        "系统底座", "商城更新后台静默与手动点击彻底隔离 (杜绝静默弹窗打扰)",
        os.path.join(JAVA_BASE, "MainActivity.java"),
        "public void refreshCloudApps()",
        [r"fetchCloudAppsAsync\(false\)"],
        [r"fetchCloudAppsAsync\(true\)"]
    ),
    (
        "系统底座", "行车巡航 6 分钟避峰单次静默同步引擎锁死",
        os.path.join(WEB_BASE, "App.vue"),
        "CRUISING_SYNC_DELAY",
        [r"6\s*\*\s*60\s*\*\s*1000", r"refreshCloudApps", r"refreshOilPrices\(false\)"],
        []
    )
]

def main():
    print("=" * 65)
    print(">> 卡片级与按钮级原子契约门禁核验 (Card & Button Contract Gate)")
    print("=" * 65)
    
    failures = []
    
    for item in CARD_BUTTON_CONTRACTS:
        card = item[0]
        button = item[1]
        file_path = item[2]
        marker = item[3]
        required_patterns = item[4]
        forbidden_patterns = item[5]
        expected_hash = item[6] if len(item) > 6 else None

        if not os.path.exists(file_path):
            failures.append((card, button, f"文件不存在: {file_path}"))
            continue
            
        with open(file_path, "r", encoding="utf-8") as f:
            content = f.read()
            
        clean = clean_code(content) if file_path.endswith(".java") else content
        
        try:
            target_region = extract_region(clean, marker, is_vue=file_path.endswith(".vue"))
        except Exception as e:
            failures.append((card, button, f"方法签名已被破坏或删除: {e}"))
            continue
            
        for req in required_patterns:
            if not re.search(req, target_region):
                failures.append((card, button, f"缺少关键必选契约逻辑: `{req}`"))
                
        for forb in forbidden_patterns:
            if re.search(forb, target_region):
                failures.append((card, button, f"命中严禁包含的违规逻辑: `{forb}`"))

        if expected_hash:
            norm_region = re.sub(r'\s+', ' ', target_region).strip()
            actual_hash = hashlib.sha256(norm_region.encode('utf-8')).hexdigest()
            if actual_hash != expected_hash:
                failures.append((card, button, f"整段完整实现代码哈希不匹配 (期望: {expected_hash[:8]}..., 实际: {actual_hash[:8]}...)，严禁任何细微篡改！"))
                
    if failures:
        print(f"\n[FAIL] 🚨 检测到 {len(failures)} 项卡片/按钮独立原子契约被破坏：")
        for i, (card, btn, reason) in enumerate(failures, 1):
            print(f"  {i}. 【{card}】 -> 【{btn}】: {reason}")
        print("\n🚫 门禁阻断原因：修 bug 严禁顺带改坏已验证卡片或按钮的逻辑！")
        print("💡 如确需修改，必须停下来向车主汇报改动理由与破坏性影响，经车主明确授权后方可按范围放开！\n")
        sys.exit(1)
        
    print(f"\n[PASS] ✅ 全部 {len(CARD_BUTTON_CONTRACTS)} 项卡片与按钮独立原子契约均 100% 锁死且校验全绿！")
    print("       (车身联动、挡位安全、4大模式、蓝牙音频、音乐续播、熄火休眠、方控自定义、语音规范)\n")
    sys.exit(0)

if __name__ == "__main__":
    main()
