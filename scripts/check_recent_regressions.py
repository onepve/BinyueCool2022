#!/usr/bin/env python3
"""Scoped source contracts for recent regressions; no hardware claims.
Every contract is mutation-tested by replacing the protected method/region.
"""
import re
from pathlib import Path
from check_button_focus import has_touch_focus_guard

JAVA = 'app/src/main/java/app/onepve/geely2022/'


def clean(source):
    pattern = r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*.*?\*/'
    return re.sub(pattern, lambda m: '' if m[0].startswith(('//', '/*')) else m[0], source, flags=re.S)


def region(source, marker):
    start = source.index(marker)
    opening = source.index('{', start)
    depth = 0
    # Skip braces inside Java/JS strings.
    for token in re.finditer(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|[{}]', source[opening:]):
        if token[0] == '{':
            depth += 1
        elif token[0] == '}':
            depth -= 1
            if depth == 0:
                return source[opening + 1:opening + token.start()]
    raise ValueError('Unclosed region: ' + marker)


# id, path, method/block marker, required regexes, forbidden regexes
CONTRACTS = [
 ('webserver-options-preflight', JAVA+'server/WebServer.java', 'private void handleOptions(OutputStream out)',
  # 【2026-12-07 修订】原契约要求返回 Access-Control-Allow-Origin: *，
  # 该通配头会让同网段任意网页跨域调用 /api/push_cmd 拿到车机 shell（零交互 CSRF）。
  # 车主决定全修，已删除全部 CORS 头：手机页与车机界面均用相对路径（同源），不需要跨域。
  # 契约改为：必须保持 204 且不得再出现任何 Access-Control-* 头。
  [r'HTTP/1\.1 204 No Content'], [r'Access-Control-Allow-Origin', r'Access-Control-Allow-Methods', r'Access-Control-Allow-Headers']),
 ('webserver-incomplete-data-check', JAVA+'server/WebServer.java', 'private void handleApiUploadChunk(InputStream in, int length, Map<String, String> headers, String queryString, OutputStream out)',
  [r'totalWritten\s*<\s*length', r'incomplete_data'], []),
 ('screen-not-poweroff', JAVA+'services/VehicleAutomationService.java', 'private void registerPowerStateReceiver()',
  [r'boolean realPowerOff\s*=[^;]+;', r'else if\s*\(screenOff\)'], [r'boolean realPowerOff\s*=[^;]*ACTION_SCREEN_OFF']),
 ('screen-no-reset', JAVA+'services/VehicleAutomationService.java', 'else if (screenOff)', [], [r'lastPowerMode\s*=',r'resetState\(',r'voicePlayer.play\(']),
 # 【2026-12-07 实车日志 624206/298033/114812/114268 修正】
 # 电压判据已移除（方向与判断相反）；SensorModule KEY_STATE 已废弃：
 # 该信号与 FaceIdService 裸值是两套编码，混用产生 key=14/10/15 这类不存在的档位。
 # 真源为 ECarXPowerManagerService 的 MSG_EVENT_ENGINE（engineState）与
 # MSG_EVENT_CARKEY（iNewCanKey），四份实车日志全部命中。
 #
 # 【2026-12-07 二次修正（114268）】钥匙档位 2 不等于点火成功：
 # 实测 21:24:30 iNewCanKey=2 是「不踩刹车点亮仪表屏」，发动机根本没启动，期间零条发动机报文。
 # 因此钥匙档位必须彻底退出「发动机是否运转」判定，它只用于区分熄火/通电。
 # 严禁再出现 lastKeyState == 2 即判发动机在转，也严禁 lastPowerMode 凭空置 1。
 ('engine-state', JAVA+'services/VehicleAutomationService.java', 'public boolean isEngineRunning()',
  # 【2026-12-09 实车日志 398233 变更】车速阈值从 >5 放宽为 >0：
  # 398233 证明覆盖安装重启后钥匙/发动机报文全为 -1，旧阈值把已点火判成通电，挡位与模式语音全哑。
  # 通电时车速恒为 0，所以 >0 即可作为「车在动=已点火」的硬证据。
  # 同时新增点火锁存：确认点火后保持，直到收到明确熄火证据才解除。
  [r'lastEngineState == 3', r'lastEngineState == 0', r'currentSpeedKmH > 0', r'ignitionLatched'],
  [r'latestBatteryVoltage', r'P_KEY_STATE', r'peps_powermode',
   r'if\s*\(lastKeyState == 2\) return true',
   r'if\s*\(lastKeyState == 1\) return false']),
 # 点火四态必须存在，且档位/模式两条入口都按四态把关，熄火与通电一律静默。
 ('ignition-four-state', JAVA+'services/VehicleAutomationService.java', 'public int getIgnitionState()',
  [r'IGN_OFF', r'IGN_ACC', r'IGN_IDLE', r'IGN_DRIVE', r'isEngineRunning\(\)'],
  []),
 ('gear-gated-by-ignition', JAVA+'services/VehicleAutomationService.java', 'public void handleGearSignal',
  [r'getIgnitionState\(\)', r'ign == IGN_OFF \|\| ign == IGN_ACC', r'syncBaselineSilently\(5\)'],
  []),
 ('mode-gated-by-ignition', JAVA+'services/VehicleAutomationService.java', 'private boolean isDrivingModeAllowed()',
  # 【2026-12-17 日志 817850】模式语音只认硬证据：光「怠速/行驶」不够（等级 1 挡位旁证也会让
  # isEngineRunning() 返回 true、ign 报成怠速），必须再校验 发动机报文=3 / 车速>0 / 等级 2 锁存。
  [r'getIgnitionState\(\)', r'ign == IGN_IDLE \|\| ign == IGN_DRIVE',
   r'lastEngineState == 3', r'currentSpeedKmH > 0', r'ignitionLatchLevel >= 2',
   # 【2026-12-18 日志 601984】点亮仪表屏（钥匙档位=2，发动机未启动）原厂旋钮真实生效，
   # 只放行这一档且要求 发动机报文明确=0；钥匙=1/0/-1 仍静默。
   r'lastKeyRawByte == 2 && lastEngineState == 0', r'仪表屏点亮档'],
  [r'lastKeyState == 2\) return true',
   r'ign == IGN_IDLE \|\| ign == IGN_DRIVE\)\s*return true']),
 # 钥匙 ON 不得直接标记点火就绪：必须发动机真源确认在转。
 ('key-on-not-ignition', JAVA+'services/VehicleAutomationService.java', 'private void handlePowerState',
  [r'if \(isEngineRunning\(\)\)', r'仅通电，未点火'],
  []),
 # 启动兜底严禁凭空捏造电源模式。
 ('no-fake-power-on-boot', JAVA+'services/VehicleAutomationService.java', 'private void reloadPreferences',
  [], [r'if \(lastPowerMode < 0\) lastPowerMode = 1']),
 ('media-playing-no-audio-fallback', JAVA+'services/VehicleAutomationService.java', 'public boolean isAnyMediaPlaying()',
  [r'MEDIA_SESSION_SERVICE',r'STATE_PLAYING'], [r'isMusicActive']),
 ('idle-clamp', JAVA+'utils/IdleScreensaverManager.java', 'public static int clampSeconds(int v)',
  [r'if\s*\(v == NEVER_SECONDS\) return NEVER_SECONDS',r'MIN_SECONDS',r'MAX_SECONDS'], []),
 ('idle-never-A', JAVA+'utils/IdleScreensaverManager.java', 'private static void doTick()',
  [r'if\s*\(getSeconds\(ctx\) == NEVER_SECONDS\)\s*\{[^}]*return;'], []),
 ('idle-never-B', JAVA+'utils/IdleScreensaverManager.java', 'private static void registerScreenOffReceiver(Context ctx)',
  [r'if\s*\(getSeconds\(context\) == NEVER_SECONDS\) return;'], []),
 ('idle-native-entry', JAVA+'utils/IdleScreensaverManager.java', 'private static synchronized String triggerScreensaver',
  [r'new Intent\(ACTION_SCREENSAVER\)',r'addCategory\(CATEGORY_SCREENSAVER\)',r'setPackage\(PKG_SCREENSAVER\)',r'ctx.startService\(i\)'], [r'Somnambulator',r'startActivity\(']),
 ('idle-manual', JAVA+'utils/IdleScreensaverManager.java', 'public static String triggerNow', [r'triggerScreensaver\('], [r'NEVER_SECONDS']),
 ('idle-timeout', JAVA+'utils/IdleScreensaverManager.java', 'private static long readIdleMs', [r'executeWithTimeout\(',r'3000L'], [r'executePrivileged\(']),
 ('idle-service', JAVA+'services/VehicleAutomationService.java', 'public static void syncState',
  [r'boolean shouldRun\s*=[^;]*IdleScreensaverManager.KEY_ENABLED'], []),
 ('idle-ui-adjust', 'web/src/views/FloatingView.vue', 'function adjustSeconds(delta)', [r'ssSeconds\.value\s*\+\s*delta', r'saveSeconds\(\)'], []),
 ('theme-install-flag', 'web/src/components/modals/AppDetailModal.vue', 'const isMapApp = computed',
  [r'if\s*\(typeof app.value.need_theme_install === .boolean.\)\s*\{\s*return app.value.need_theme_install;'], [r'category\s*===\s*.navigation.']),
 # 卡兔子主题高阶通道：必须收纳于【整车应用管理】独立卡片并通过三重安全确认，严禁在商城下载弹窗开设旁路入口
 ('rabbit-theme-entry-isolated', 'web/src/views/InstallView.vue', 'function openRabbitGuideModal',
  [r'store\.modals\.rabbitInstall\s*=\s*true'], []),
 ('appselect-gesture-channel', 'web/src/components/modals/AppSelectModal.vue', 'function selectApp(app)',
  [r"setWheelGestureAction", r"lastIndexOf\('_'\)"], [r'setWheelControlStringSetting[^;]*wheel_action_']),
 ('pkg-query-no-shell', JAVA+'utils/AppCatalog.java', 'public static int getAppDetailedState',
  [r'getApplicationEnabledSetting\(',r'disabledPkgsCache',r'warmDisabledPackagesCache\(\)'], [r'executeShell\(',r'Runtime.getRuntime\(',r'new ProcessBuilder']),
 ('whitelist-cache', JAVA+'utils/SystemGuard.java', 'public static boolean isApkVerifyWhitelistEnabled()',
  [r'WHITELIST_TTL_MS',r'refreshWhitelistAsync\(\)'], [r'executeShell\(']),
 ('adb-cached', JAVA+'utils/PrivilegedExec.java', 'public static String executePrivileged',
  [r'isAdbPortOpenCached\(\)', r'executeShell\(cmd\)'], [r'execProcess\("su"', r'\bsu\b']),
  # 【2026-12-24 车主授权清理】execProcess 全仓零调用，已整段删除，超时契约随之作废；
# 现存进程执行只走 executeShell / executePrivileged，超时保护在 Runtime.waitFor(timeout) 上。
('foreground-breaker', JAVA+'utils/ForegroundAppDetector.java', 'private static String queryByDumpsys',
  [r'System.currentTimeMillis\(\) < dumpsysPausedUntil',r'dumpsysFailStreak >= 3',r'executeWithTimeout\('], []),
 ('device-info-worker', JAVA+'MainActivity.java', 'public void pushDeviceInfoToWeb()',
  [r'DEVICE_INFO_EXECUTOR.execute\(',r'if\s*\(deviceInfoPushing\) return',r'mainHandler.post\('], []),
 ('wheel-cache', JAVA+'utils/SteeringWheelKeyManager.java', 'public int parseKeyFromLine',
  [r'wheelMasterCached', r'0x37', r'0x2d'], [r'prefs.get', r'getSharedPreferences\(', r'syntheticFallbackDisabled']),
 ('wheel-screen-off', JAVA+'utils/SteeringWheelKeyManager.java', 'private void turnScreenOff',
  [r'Somnambulator', r'context.startActivity\(intent\)'], []),
 ('wheel-media-dispatch', JAVA+'utils/SteeringWheelKeyManager.java', 'private void sendMediaKeyEvent(int keyCode, int targetSource)',
  [r'resolveTargetMediaPackage', r'isIgnoredMediaPackage', r'getInstalledMediaPackages', r'ACTION_MEDIA_BUTTON'], [r'String\[\]\s+targetPkgs\s*=\s*\{\s*"com\.tencent\.qqmusiccar"']),
 ('vehicle-hal-platform', JAVA+'hal/VehiclePlatformFactory.java', 'public class VehiclePlatformFactory',
  [r'new\s+BinyueCoolPlatform\(\)'], [r'GenericAospPlatform', r'BinyueLPlatform', r'EmgrandLPlatform', r'BinruiCoolPlatform', r'detectPlatform']),
  # 【2026-12-18 车主授权改动】ChannelAudioTester（160 行）全仓零调用，已整体删除，契约作废。
 ('ecarx-no-wrong-key', JAVA+'services/VehicleAutomationService.java', 'private void registerEcarxKeyReceiver',
  [r'KEY_MUTE',r'KEY_PREV',r'KEY_NEXT'], [r'mappedKey\s*=\s*SteeringWheelKeyManager.KEY_OK']),
 ('gear-reset-quiet', JAVA+'utils/GearStateMachine.java', 'public synchronized void resetState()', [r'if\s*\(changed\)\s*\{\s*AppLogger.i\('], []),
 ('mode-reset-quiet', JAVA+'utils/DriveModeManager.java', 'public synchronized void resetState()', [r'if\s*\(changed\)\s*\{\s*AppLogger.i\('], []),
 ('door-reset-quiet', JAVA+'utils/DoorStateManager.java', 'public synchronized void resetState()', [r'if\s*\(changed\)\s*\{\s*AppLogger.i\('], []),
 # 【2026-12-10】原「通道增益」三契约整体作废：增益链（applyVolumeOffsetBeforePlay /
 # VoiceGainResolver）无任何消费方，已连同空实现一并物理删除，不留空壳。
 # 仍然有效、必须锁死的是「每声效独立输出通道」：播放侧传文件名、配置端存裸 key，
 # 归一化一旦被改回原始的直读裸字符串，通道选择就会永久失效。
 ('voice-item-channel-key-normalize', JAVA+'utils/VehicleVoicePlayer.java', 'private static String normalizeVoiceKey',
  [r'\.mp3', r'\.wav', r'\.ogg', r'endsWith', r'substring'], []),
 ('voice-item-channel-lookup', JAVA+'utils/VehicleVoicePlayer.java', 'public static AudioAttributes getVoiceAudioAttributes',
  [r'normalizeVoiceKey\(voiceType\)', r'voice_item_channel_', r'voice_audio_channel',
   r'USAGE_NOTIFICATION_EVENT', r'USAGE_ASSISTANCE_NAVIGATION_GUIDANCE', r'USAGE_MEDIA'],
  [r'STREAM_NOTIFICATION']),
 ('eas-bluetooth-duck-guard', JAVA+'utils/EasMediaBridge.java', 'public synchronized void activateBluetoothChannel',
  [r'requestDuckingFocusWhenFrozen', r'sendKeepSourceBroadcastWhenFrozen', r'updateCurrentSourceType'], [r'am\.abandonAudioFocus', r'dummyListener', r'isAutoWakeSuppressed']),
 ('eas-bluetooth-anti-duck', JAVA+'utils/EasMediaBridge.java', 'public synchronized void requestDuckingFocusWhenFrozen',
  [r'AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK', r'requestAudioFocus'], [r'abandonBluetoothFocus']),
 ('eas-bluetooth-keep-source', JAVA+'utils/EasMediaBridge.java', 'public void sendKeepSourceBroadcastWhenFrozen()',
  [r'ECARX_WIDGET_BLUETOOTH_PLAY', r'com\.ecarx\.multimedia'], []),
 # 【2026-12-07】原契约锁定 SensorModule KEY_STATE 低字节 0x03=OFF。该信号已整体废弃，
 # 改为 ECarXPowerManagerService 的 iNewCanKey：0=OFF 1=ACC 2=ON 4=点火过渡。
 # 必须保证：档位解析逐字锚定字段名；未知档位明确不认；绝不把英文字母当十六进制数字。
 ('cool-power-off-0x03-lock', JAVA+'services/VehicleAutomationService.java', 'private int parsePowerStateLine(String line)',
  [r'P_CAN_KEY', r'P_ENGINE_STATE', r'key == 0', r'key == 2 \|\| key == 4'],
  [r'P_KEY_STATE', r'peps_powermode', r'funvalue', r'funcvalue']),
 ('eas-a2dp-stream-resume', JAVA+'utils/EasMediaBridge.java', 'private void registerA2dpReceiver',
  [r'a2dpStreaming', r'activateBluetoothChannel', r'connectBtMediaBrowser'], [r'pauseBluetoothSinkWhenFrozen']),
 ('eas-bluetooth-streaming-guard', JAVA+'utils/EasMediaBridge.java', 'public synchronized void activateBluetoothChannel',
  [r'requestDuckingFocusWhenFrozen', r'sendKeepSourceBroadcastWhenFrozen'], [r'isAutoWakeSuppressed', r'dummyListener']),
 ('eas-bluetooth-voice-bypass-focus', JAVA+'utils/VehicleVoicePlayer.java', 'private void requestAudioFocus',
  [r'isBluetoothChannelActive', r'bypassing requestAudioFocus'], []),
 ('eas-bluetooth-pause-sink', JAVA+'utils/EasMediaBridge.java', 'public void pauseBluetoothSinkWhenFrozen()',
  [r'btMediaController\.getTransportControls\(\)\.pause\(\)', r'mc\.getTransportControls\(\)\.pause\(\)'], []),
 ('wheel-bluetooth-exclusive-dispatch', JAVA+'utils/SteeringWheelKeyManager.java', 'private void sendMediaKeyEvent(int keyCode, int targetSource)',
  [r'com\.android\.bluetooth', r'dispatchedToBt', r'mc\.getTransportControls\(\)'], []),
  # 【2026-12-07 车主明确授权拆除】原断言锁死 suppressOriginalMultimedia 里的
  #   `am force-stop com.ecarx.multimedia`。车主已用 ADB 工具冻结原厂多媒体，助手不再
  #   需要管理多媒体；且该命令走 executePrivileged，会在 ADB 总开关关闭时回落普通
  #   shell 绕过门禁。车主指示「保持代码无冗余」，故整条契约删除。
  #   保留的普通广播 sendBroadcast(ecarx.intent.action.STOP) 无需特权，不受影响。
 ('music-cold-start-service', JAVA+'services/VehicleAutomationService.java', 'public void wakeUpTargetMediaService(final String pkg)',
  [r'tryStartComponentService', r'MediaBrowserService'], []),
 ('speed-autoplay-dynamic-pkg', JAVA+'services/VehicleAutomationService.java', 'private void triggerMusicAutoplay(final String pkg, final boolean fullscreen)',
  [r'wakeUpTargetMediaService', r'ACTION_MEDIA_BUTTON'], []),
 ('speed-autoplay-call-guard', JAVA+'services/VehicleAutomationService.java', 'private void triggerMusicAutoplay(final String pkg, final boolean fullscreen)',
  [r'isInPhoneCall'], []),
]



def ui_border_density_contract(files):
    """界面线条密度门禁（用户实车反馈「线条太多、点亮态一圈金边刺眼」后锁死）。

    三组铁律，任一被改回即视为回归：
      1. 全栈禁用 Tailwind ring-*（Chromium 68 多重 box-shadow 会浮错位鬼影）。
      2. 点亮/选中一律只给一道局部标记（左侧竖条或实底胶囊），
         严禁把整张卡片或整个 tab 染成一圈金边。
      3. 卡片内部不再画小方框套娃：托盘/格子用底色分层。
    """
    out = []
    web = [(k, v) for k, v in files.items() if k.startswith('web/src/')]
    all_web = '\n'.join(v for _, v in web)

    # 1) ring-* 全栈清除
    if re.search(r'\bring-(?:inset|offset-\d+|\d+|\[\d+px\])', all_web):
        out.append('ui-no-ring-shadow')

    def of(path):
        return files.get(path, '')

    # 2) 侧边栏大导航：选中用左侧竖条，不得整圈金边
    side = of('web/src/components/Sidebar.vue')
    if 'border-l-car-accent' not in side or 'border-l-[6px]' not in side:
        out.append('ui-nav-selected-left-bar')
    if re.search(r"currentNav === item\.id\s*\?\s*'[^']*border-car-accent", side):
        out.append('ui-nav-selected-left-bar')

    # 3) 顶部分段 tab：托盘不画框，选中用实底胶囊
    sub = of('web/src/components/SubTabs.vue')
    if re.search(r'p-1\.5 rounded-2xl bg-car-item border', sub):
        out.append('ui-subtabs-tray-no-frame')
    if re.search(r"modelValue === tab\.id\s*\?\s*'[^']*border-car-accent", sub):
        out.append('ui-subtabs-selected-no-ring')

    # 4) 语音分组卡：外层大卡永不铺金光，格子选中只给左条
    voice = of('web/src/components/VoiceGroupCard.vue')
    if re.search(r"anyActive\s*\?\s*'bg-car-item border-car-accent", voice):
        out.append('ui-voicegroup-card-no-gold-frame')
    # 同一文件里有两处（零件格子 / 模式二选一）带同样文案的状态类，
    # 必须按宽度锚定，否则改回其中一处仍能被另一处掩盖。
    if not re.search(r"item\.active\s*\?\s*'bg-car-item border-solid border-l-\[4px\] border-l-car-accent'", voice):
        out.append('ui-voicegroup-item-left-bar')
    if not re.search(r"m\.active\s*\?\s*'bg-car-item border-solid border-l-\[5px\] border-l-car-accent'", voice):
        out.append('ui-voicegroup-mode-left-bar')

    # 5) 通用功能卡：激活态不得整圈金边，必须左侧竖条
    feat = of('web/src/components/FeatureCard.vue')
    if re.search(r"active\s*\?\s*'border-car-accent'", feat):
        out.append('ui-featurecard-no-gold-frame')
    if 'w-[4px] bg-car-accent' not in feat:
        out.append('ui-featurecard-no-gold-frame')

    # 5.5) 「车载声音」页二级 Tab 只许 4 个且名称固定（v1.8.33.12 合并后锁死）。
    #      换挡与驾驶模式合并、尾门与引擎盖合并、报文观察收进卡脚，是车主明确确认的拓扑。
    #      有人凭「看起来挤」把 Tab 拆回去，就是又要把车门卡挤到屏幕外，必须拦。
    body = of('web/src/views/BodyView.vue')
    tab_block = re.search(r'const voiceTabs = computed\(\(\) => \[(.*?)\]\);', body, re.S)
    if not tab_block:
        out.append('ui-body-voicetabs-missing')
    else:
        block = tab_block.group(1)
        names = re.findall(r"name:\s*['\"]([^'\"]+)['\"]", block)
        statics = [n for n in names if '{' not in n and '$' not in n]
        ids = re.findall(r"id:\s*'([^']+)'", block)
        if len(ids) != 5:
            out.append('ui-body-voicetabs-count')
        for must in ('换挡与驾驶模式', '尾门与引擎盖'):
            if must not in block:
                out.append('ui-body-voicetabs-merged-name')
        # 语音主题包 Tab 已随语音主题能力整体下线，绝不允许回潮
        for gone in ("id: 'mode'", "id: 'trunk'", "id: 'hood'", "id: 'packs'"):
            if gone in block:
                out.append('ui-body-voicetabs-split-back')
        # 合并后的目标页签必须有对应面板，否则点了空白
        for need in ("activeTab === 'gear'", "activeTab === 'body'"):
            if need not in body:
                out.append('ui-body-panel-missing')
        # 报文观察必须收进引擎盖卡的卡脚，不得再独立成 FeatureCard 大卡
        if 'name="footer"' not in body and '#footer' not in body:
            out.append('ui-body-frame-learning-not-in-card')

        # 5.6) 车门页必须一屏装下（v1.8.33.13）：二选一卡不渲染标题行，否则白占 54px
        #      把后排两扇门挤到屏幕外。车主已明确「那六个字可以去掉」。
        vgc = of('web/src/components/VoiceGroupCard.vue')
        if 'v-if="!modePickable"' not in vgc:
            out.append('ui-vgc-modecard-no-header')

    # 6) 严禁对 var(--x) 主题色写透明度变体（bg-car-card/60、border-car-border/60 等）。
    #    Tailwind 只有在颜色是 rgb 三元组时才能拼出 rgb(var(--x) / .6)；本项目颜色全部是
    #    'var(--bg-card)' 字符串，这类类名在产物里根本没有 CSS 规则，元素直接回退到
    #    preflight 的 #e5e7eb —— 昼夜两档都会冒出一批刺眼的冷灰硬线，且改主题色也永远不跟随。
    #    需要层次就用实体 token（bg-car-item / bg-car-card）或左竖条，不要写斜杠。
    if re.search(r'\b(?:bg|text|border|from|to|via)-car-[a-z-]+/\d+', all_web):
        out.append('ui-no-token-opacity-slash')

    return out


def evaluate(files):
    failures = []
    for ident, path, marker, required, forbidden in CONTRACTS:
        try:
            body = region(clean(files[path]), marker)
            if not all(re.search(p, body, re.S) for p in required) or any(re.search(p, body, re.S) for p in forbidden):
                failures.append(ident)
        except (KeyError, ValueError):
            failures.append(ident)
    for path in ('web/src/App.vue', 'app/src/main/assets/toolbox_ui.html'):
        if not has_touch_focus_guard(files.get(path, '')):
            failures.append('button-focus:' + path)
    all_java = '\n'.join(clean(v) for k,v in files.items() if k.endswith('.java'))
    if re.search(r'\b(?:CarGearHALMonitor|CarPropertyKeyMonitor)\b', all_java):
        failures.append('retired-hal-listeners')
    # 方向盘未回正提醒 + EPB 未拉起提醒: 用户判定"不重要且不稳定"，已整体删除 (含状态机/服务/桥接/前端/语音资源)。
    # 严禁任何形式复活 —— 出现即视为回归，不接受注释规避。
    all_web = '\n'.join(v for k, v in files.items() if k.startswith('web/src/'))
    retired_safety_guard_pattern = r'SafetySensorStateMachine|checkSteerAngleOnPark|checkEpbNotEngagedOnPDoorOpen|voice_enable_steer_angle_guard|voice_steer_angle_threshold_deg|voice_enable_epb_guard|steer_angle_guard\.mp3|epb_alarm\.mp3|SafetyGuardVoiceSection'
    if re.search(retired_safety_guard_pattern, all_java) or re.search(retired_safety_guard_pattern, all_web):
        failures.append('retired-safety-guard-card')
    # 商城下载弹窗严禁泄露卡兔子主题通道入口（商城仅负责纯粹下载，卡兔子入口严格收敛于 InstallView 独立卡片与三重确认）
    appdetail = files.get('web/src/components/modals/AppDetailModal.vue', '')
    if re.search(r'canUseRabbitTheme|openRabbitGuide|卡兔子主题安装向导|注入兔子时钟', appdetail):
        failures.append('rabbit-theme-no-store-bypass')
    # ---- 切换流畅度契约（车主反馈「很钝、整个画面需要重新自绘画一样」「虚框一闪」）----
    # 根因：亮度调节把 filter:brightness() 挂在 documentElement 上，等于给整个
    # 1760x670 视口套一层离屏缓冲，任何像素变化都要整屏重新离屏绘制 + 亮度重采样。
    # 实测切主题一次：布局 23 次 / 样式重算 35 次；改成合成层遮罩后降到 3 次，耗时降 2/3。
    # 2026-12-09 车主决定彻底拔除亮度调节功能：整页 filter 与全屏遮罩层一律禁止回归。
    # 遮罩层 z-index 顶到 2147483000 盖在所有弹窗之上，每次开弹窗都要多叠一层全屏混合，
    # 正是车主说的「从出现界面到切换、消失，全程卡顿」的一部分。
    themes_js = clean(files.get('web/src/theme/themes.js', ''))
    if re.search(r'documentElement\.style\.filter\s*=|root\.style\.filter\s*=', themes_js):
        failures.append('theme-root-filter-banned')
    if re.search(r'applyDim|tb-dim-layer|function\s+applyDim\s*\(', themes_js):
        failures.append('theme-dim-layer-banned')
    for _k in ('getDayBrightness', 'setDayBrightness', 'getNightBrightness', 'setNightBrightness'):
        if _k in themes_js:
            failures.append('theme-brightness-api-banned')
    panel_vue = clean(files.get('web/src/components/ThemeV2Panel.vue', ''))
    if re.search(r'stepBrightness|currentBrightnessLabel|brightnessPercent|sliderRef', panel_vue):
        failures.append('theme-brightness-ui-banned')

    # 2026-12-09 车主决定：弹窗过渡动画全部去掉。
    # 全屏遮罩 1920×720 做 0.2s 透明度渐变，每帧整屏重新混合，车机掉帧。
    # 视频逐帧实测开合只用 1~2 帧、中间无过渡帧，说明动画被压成硬切却仍付掉帧代价。
    # 遮罩渐变与卡片缩放动画一律禁止回归（现有 20 个弹窗共用这一个组件）。
    mw = clean(files.get('web/src/components/modals/ModalWrapper.vue', ''))
    if re.search(r'modal-backdrop-fade|modalCardIn|modalCardOut|@keyframes\s+modalCard', mw):
        failures.append('modal-transition-banned')
    if re.search(r'<transition\b', mw):
        failures.append('modal-transition-wrapper-banned')

    # 2026-12-09 车主决定：所有二级弹窗、二级菜单、三级菜单做成白板 —— 点一下立刻出来，
    # 不要任何过渡动画。全项目 transition-all / transition-colors / transition-transform
    # 一律删除，只留进度条的宽度过渡（那是有用信息，不是装饰）。
    #
    # 放行：进度条的宽度过渡（进度走到哪是有用信息，不是装饰动画）。
    # 按内容识别而非绝对行号 —— 行号会因上方增删代码而错位，导致进度条被误拦。
    PROGRESS_FILES = {
        'web/src/components/modals/UpdateModal.vue',
        'web/src/components/modals/RabbitProgressModal.vue',
        'web/src/components/modals/AppDetailModal.vue',
        'web/src/components/modals/WheelKeyLearningModal.vue',
        'web/src/components/modals/LogModal.vue',
    }
    banned_cls = re.compile(r'\btransition-(?:all|colors|transform|opacity|shadow)\b|\btransition-\[[^\]]+\]')
    for path, text in files.items():
        if not path.startswith('web/src/') or not path.endswith('.vue'):
            continue
        lines = text.split('\n')
        for lineno, line in enumerate(lines, 1):
            stripped = line.strip()
            if stripped.startswith(('//', '*', '<!--')):
                continue
            if not banned_cls.search(line):
                continue
            # 进度条放行：该文件内、且上下文出现 h-full（宽度由 :style width 驱动）
            if path in PROGRESS_FILES:
                ctx = '\n'.join(lines[max(0, lineno - 4):lineno + 4])
                if re.search(r'\bh-full\b', ctx) and re.search(r'width\s*:', ctx):
                    continue
            failures.append(f'ui-transition-banned:{path}:{lineno}')
    # animate-* 是真实状态指示（转圈/同步中/按键捕获），不属装饰动画，保留
    # <transition> 包裹全局禁止：Vue 会多等一帧才移除元素
    for path, text in files.items():
        if path.startswith('web/src/') and path.endswith('.vue'):
            if re.search(r'<transition\b', text):
                failures.append(f'ui-transition-wrapper-banned:{path}')
    # 换肤瞬间必须闸住逐属性过渡：上百张卡片与按钮底座同时补间 box-shadow/border-color，
    # 中间那几帧就是车主说的「很虚的框框，然后突然又消失」。
    # （卡片本体的 .18s 过渡已于 1.0.21 删除，此闸现在守的是按钮底座等处将来新增的过渡。）
    if not re.search(r'NO_TRANSITION_CLASS|tb-no-transition', themes_js):
        failures.append('theme-switch-no-transition-gate-missing')
    app_vue = files.get('web/src/App.vue', '')
    if not re.search(r'\.tb-no-transition', app_vue):
        failures.append('theme-switch-no-transition-css-missing')
    # 启动分段打点：旧日志只有「界面启动完成」一个总耗时，无法定位卡在哪一段
    main_act = files.get(JAVA+'MainActivity.java', '')
    for seg in ('启动第 1 步', '启动第 2 步', '启动第 3 步', '启动第 4 步'):
        if seg not in main_act:
            failures.append('boot-segment-timing-missing:' + seg)
            break
    # 2026-12-24 日志 297449：手机卡号 / T-Box 串号原来裸奔，JSON 里带 \\" 转义的 ihuId/xdsn 也没抹掉
    log_archive = files.get(JAVA+'utils/LogArchive.java', '')
    for token in ('PATTERN_IMSI', 'PATTERN_ICCID', 'PATTERN_TBOX', '[REDACTED_IMSI]', '[REDACTED_ICCID]'):
        if token not in log_archive:
            failures.append('privacy-imsi-iccid-redact-missing:' + token)
    if '\\\\?[\\"\']?' not in log_archive:
        failures.append('privacy-json-escaped-key-redact-missing')
    # 297449 实测：ADB 命令没拿到退出标记时直接返回失败，导致「放行系统安装校验」误报；
    # 必须作废连接后重跑一次，且报错文案不能再咬定「授权通道没连上」
    adb = files.get(JAVA+'utils/AdbClient.java', '')
    if '未取得命令退出码' not in adb or 'firstError = new Exception(first.error)' not in adb:
        failures.append('adb-missing-exit-marker-retry-missing')
    # 2026-12-24 车主定案：本车 ROM 没有 android.car 方控回调类，HAL 兜底/学习通道整段删除，不许复活
    for fname, ftext in files.items():
        if 'HwKeyInputChannel' in ftext or 'activateWheelHalFallback' in ftext or 'HW_KEY_INPUT 车规属性通道' in ftext:
            failures.append('wheel-hal-channel-resurrected:' + fname)
            break
    sysguard = files.get(JAVA+'utils/SystemGuard.java', '')
    if 'ADB 授权通道没连上' in sysguard:
        failures.append('sysguard-adb-wrong-message-back')
    # 2026-12-28 1.0.137 实车：白名单早就生效也照写、重连撞上慢鉴权 5 秒超时刷报错；
    #   必须做到：握手/鉴权单独放宽超时、已放行就跳过不再发 ADB、失败后台自动重试
    if 'HANDSHAKE_TIMEOUT_MS' not in adb or 'setSoTimeout(HANDSHAKE_TIMEOUT_MS)' not in adb:
        failures.append('adb-handshake-timeout-relax-missing')
    if 'isWhitelistAllSet()' not in sysguard or 'scheduleWhitelistRetry(' not in sysguard:
        failures.append('whitelist-skip-if-set-and-retry-missing')

    logger = clean(files.get(JAVA+'utils/AppLogger.java', ''))
    if not re.search(r'if\s*\(lastLogTime\.size\(\) > 500\)\s*\{\s*lastLogTime\.clear\(\);', logger):
        failures.append('log-dedup-bounded')
    # 发布说明必须按真实版本改动生成，严禁在发布脚本里硬编码固定文案
    # (历史缺陷: changelog 写死远古版本号，每次发版都带出过期更新内容)
    publisher = files.get('scripts/publish_r2.py', '')
    if not re.search(r'build_changelog\(', publisher):
        failures.append('changelog-from-vcs')
    if re.search(r'【正式版\s*v\d+\.\d+\.\d+】', publisher):
        failures.append('changelog-no-hardcoded-version')
    builder = files.get('scripts/changelog_builder.py', '')
    if not re.search(r'def build_changelog\(', builder) or not re.search(r'def read_override\(', builder):
        failures.append('changelog-builder-contract')
    # 更新说明标题必须是纯中文版本号；直接把 Tag（binyue-cool-beta-vX.Y.Z.N）塞进标题会被拦截
    if 'def display_version(' not in builder or 'display_version(tag_name)' not in builder:
        failures.append('changelog-chinese-version-header')
    # 车机 WebView 是 Chromium 66：flex 容器的 gap 属性完全不生效（Chrome 84 才支持 flex gap）。
    # 同一个 class 串里 flex 与 gap-x-/gap-y- 并存 = 排版静默失效，必须改用 space-x/space-y 或 margin。
    for rel in files:
        if not (rel.startswith('web/src/') and rel.endswith('.vue')):
            continue
        for m in re.finditer(r'class=\"([^\"]*)\"', files[rel]):
            cls = m.group(1)
            if re.search(r'(^|\s)flex(\s|$)', cls) and 'grid' not in cls and re.search(r'(^|\s)gap-[xy]-', cls):
                failures.append('flex-gap-unsupported:' + rel)
                break
    floating_vue = files.get('web/src/views/FloatingView.vue', '')
    if re.search(r'<HelpDot\s+@click\.stop', floating_vue):
        failures.append('helpdot-no-click-stop')
    if not re.search(r'<HelpDot\s+@click="openFloatingHelp"', floating_vue) or not re.search(r'<HelpDot\s+@click="openScreensaverHelp"', floating_vue):
        failures.append('helpdot-click-bound')
    # 车主 2026-12-10 定案：「屏保测试」按钮随 11 连击隐藏入口一并删除（屏保本身有开关与延时设置，
    # 闲置到点自己会启动）。本门禁随之反转为「按钮不得复现」，防止以后又被加回来。
    if re.search(r'屏保测试|立即测试屏保效果|testScreensaver|isTesterUnlocked', floating_vue):
        failures.append('screensaver-test-button-removed')
    mweb = files.get('app/src/main/assets/mobile_web.html', '')
    if re.search(r'accept=[\'"][^\'"]*apk[^\'"]*[\'"]', mweb):
        failures.append('mobile-web-unrestricted-transfer')
    if not re.search(r'retry\s*<\s*3', mweb) or not re.search(r'wakeLock', mweb):
        failures.append('mobile-web-transfer-reliability')
    if not re.search(r'\.card-title\s*\{[^}]*flex-wrap:\s*wrap', mweb):
        failures.append('mobile-web-card-title-wrap')
    ci_health = files.get('scripts/ci_health_check.py', '')
    if not re.search(r'CHECK_STORE_ASSETS', ci_health):
        failures.append('ci-store-probe-decoupled')
    if re.search(r'failures\.append\(\(url,\s*str\(err\)\)\)\s*\n\s*if failures:\s*\n\s*passed\s*=\s*False', ci_health):
        failures.append('ci-store-probe-non-blocking')
    # 日志脱敏必须覆盖真实世界写法（2026-11-12 430884 包实测 287 行残留明文坐标/设备号）：
    #   Location[gps 31.72,118.35]、lat=/lng= 简写、埋点 JSON 的 "latitude":、ecarx_device_id/distinct_id/pcode、MAC。
    # 只留 latitude=/longitude= 一种写法等于没脱敏 —— 车主隐私一旦上传不可撤回。
    utils_src = files.get(JAVA+'utils/LogArchive.java', '')
    for pat in (r'PATTERN_LOCATION_OBJ', r'PATTERN_LATLNG_SHORT', r'PATTERN_DEVICE_FINGERPRINT',
                r'PATTERN_MAC', r'PATTERN_IMEI', r'PATTERN_TRACK_UID', r'redactGpsCoord\('):
        if not re.search(pat, utils_src):
            failures.append('log-desensitize-coverage:' + pat)
    # 重新抓取日志时必须立刻作废旧包的「已上传」状态，并禁止在上传按钮上继续点开旧弹窗
    # 【2026-12-22】日志体系收敛：一个弹窗「运行日志」两页签（实时日志 / 行程日志），
    # 抓车机日志与诊断导出整条链路已删，行程打包/上传走 TripLogRecorder。
    logmodal = files.get('web/src/components/modals/LogModal.vue', '')
    for pat in (r"zipTripLog", r"uploadDiagnosticLog", r"getTripLogEnabled", r"listTripLogs", r"cancelTripZip"):
        if not re.search(pat, logmodal):
            failures.append('logmodal-missing:' + pat)
    for pat in (r"getDiagnosticLogMetadata", r"dumpFullSystemLogcat", r"openUploadConfirm", r"exportFullLogs"):
        if re.search(pat, logmodal):
            failures.append('logmodal-dead-diagnostic-ref:' + pat)
    if 'web/src/components/modals/TripLogModal.vue' in files:
        failures.append('triplogmodal-must-be-merged-into-logmodal')
    trip_src = files.get(JAVA+'utils/TripLogRecorder.java', '')
    for pat in (r"SLOT_COUNT\s*=\s*10", r"MIN_FREE_BYTES", r"pickSlot", r"cancelZip"):
        if not re.search(pat, trip_src):
            failures.append('triplog-missing:' + pat)
    # 【2026-12-22 车主定】专用版（自用）行程日志默认关闭，要用时自己点开；开关一下线就不必留
    if not re.search(r"KEY_ENABLED,\s*false", trip_src):
        failures.append('triplog-default-must-be-off')
    if re.search(r"KEY_ENABLED,\s*true", trip_src):
        failures.append('triplog-default-on-regressed')
    # 【2026-12-22 车主定】实时日志纯内存自动顶掉旧的，实时页的「清空」按钮与桥接整条删掉
    # 【2026-12-22 车主加】行程日志页要一个「一键清空」调试按钮（正在记的这一趟不清），
    # 所以这里只锁实时日志那条通道；行程的清空统一走 clearTripLogs。
    if 'clearRunLog' in logmodal or '清空实时' in logmodal:
        failures.append('logmodal-realtime-clear-should-be-removed')
    if not re.search(r'askClearAll', logmodal) or not re.search(r'clearTripLogs', logmodal):
        failures.append('logmodal-missing:clearTripLogs')
    # 【2026-12-28 车主定】一趟怎么算完：两个选项「开主驾门」（默认）｜「发动机熄火」，
    # 摆在「记录行程日志」开关左边。按开主驾门：熄火后不下车（加油、等人）再点火仍算同一趟；
    # 按发动机熄火：挂 P 挡熄火就算完，必须排除等红灯自动启停（挡位不在 P），否则一个红灯切一趟。
    if not re.search(r'KEY_CUT_MODE\s*=\s*"trip_log_cut_mode"', trip_src):
        failures.append('triplog-cut-mode-key-missing')
    if not re.search(r'CUT_ENGINE\.equals\(sp\.getString\(KEY_CUT_MODE,\s*CUT_DOOR\)\)', trip_src):
        failures.append('triplog-cut-mode-default-must-be-door')
    if 'isDoorCut()' not in trip_src or 'markEngineOff(String reason, boolean autoStop)' not in trip_src:
        failures.append('triplog-cut-mode-door-autostop-missing')
    if 'markEngineOff(reason, isAutoStopGear())' not in files.get(JAVA + 'services/VehicleAutomationService.java', ''):
        failures.append('triplog-cut-mode-autostop-not-wired-in-service')
    if 'setTripLogCutMode' not in logmodal or "setCutMode('door')" not in logmodal or "setCutMode('engine')" not in logmodal:
        failures.append('logmodal-cut-mode-buttons-missing')
    if '>开主驾门</button>' not in logmodal or '>发动机熄火</button>' not in logmodal:
        failures.append('logmodal-cut-mode-labels-wrong')
    # 【2026-12-28 车主定】行程列表按列排：左列①-⑤（最新→较旧），右列⑥-⑩；严禁按行横排（1,2 / 3,4）
    if ('TRIPS_PER_COLUMN = 5' not in logmodal or 'list.slice(0, TRIPS_PER_COLUMN)' not in logmodal
            or 'list.slice(TRIPS_PER_COLUMN)' not in logmodal):
        failures.append('trips-grid-column-order-must-be-1to5-left-6to10-right')
    if logmodal.find("setCutMode('door')") > logmodal.find('toggleEnabled'):
        failures.append('logmodal-cut-mode-buttons-must-sit-left-of-switch')
    # 【2026-12-24 车主定】实时日志是给人看的，界面不许出现 T+（车主不懂）；
    # 但代码层必须原样保留 T+ 取证时间轴（冷启动墙钟从 2010 跳变，只有它是可信主键）。
    # 所以锁两条：核心 formatUptime 与原始拼接仍在；展示路径必须走剥离方法。
    al_src = files.get(JAVA+'utils/AppLogger.java', '')
    ma_src = files.get(JAVA+'MainActivity.java', '')
    if 'formatUptime' not in al_src or '"T+%02d:%02d:%02d.%03d"' not in al_src:
        failures.append('log-uptime-core-should-be-kept')
    if 'stripUptimeForDisplay' not in al_src or 'readRecentLogsForDisplay' not in al_src:
        failures.append('log-display-strip-missing:AppLogger')
    if 'return AppLogger.readRecentLogsForDisplay(' not in ma_src:
        failures.append('log-display-strip-not-wired:MainActivity')
    # 【2026-12-24 车主定】行程行内按钮按状态只留一条正路：已上传成功只显示「识别码」，
    # 不许再同时出现「打包并上传」「上传」（车主点过打包并上传＝已自动传完，重复按钮会误导）。
    if 'showZipAndUpload(row.t)' not in logmodal or 'showUpload(row.t)' not in logmodal or 'showZipOnly(row.t)' not in logmodal:
        failures.append('trip-row-buttons-state-gate-missing')
    if 'v-if="!row.t.zipped"' in logmodal:
        failures.append('trip-row-buttons-old-zipped-condition-regressed')
    if 'uploadedSnapshot' not in trip_src:
        failures.append('triplog-uploaded-snapshot-flag-missing')
    # 【2026-12-24 车主定】唤醒日志结果列只写「上车 · 已点火」，不许再带「出发」两个字
    if "上车 · 已点火'" not in logmodal:
        failures.append('wake-text-ignited-missing')
    if '已点火出发' in logmodal or '已点火出发' in files.get('app/src/main/assets/toolbox_ui.html', ''):
        failures.append('wake-text-ignited-chufa-should-be-removed')
    # 【2026-12-24 车主定】纯唤醒判结果必须赶在把 doorOpenMs 补成结束时刻之前，
    # 否则补完再判会把纯唤醒一律判成「用车机」，纯唤醒又混回行程列表（1.0.131 漏的根因）。
    _trip_close = trip_src.find('resultDecided = resultOf(snap)')
    _trip_pad = trip_src.find('doorOpenMs = endMs')
    if 'resultDecided' not in trip_src or _trip_close < 0:
        failures.append('triplog-result-decided-missing')
    elif _trip_pad >= 0 and _trip_close > _trip_pad:
        failures.append('triplog-result-decided-after-pad')
    if 'int result = sum.optInt("result", -1)' not in trip_src:
        failures.append('triplog-finalize-keeps-decided-result')
    for pat in (r"renameCurrentStartStamp", r"KEEP_TRIPS\b", r"pruneOldTrips"):
        if re.search(pat, trip_src):
            failures.append('triplog-dead-ref:' + pat)
    # 【2026-12-22 车主定】可写空间满 1 GB 按 GB 显示（「36.5 GB」），不满 1 GB 才退回 MB。
    so_src = files.get(JAVA+'utils/StorageOps.java', '')
    tl_src = files.get(JAVA+'utils/TripLogRecorder.java', '')
    if 'formatFreeSpace' not in so_src or '%.1f GB' not in so_src:
        failures.append('free-space-gb-format-missing')
    if 'formatFreeSpace(free' not in tl_src:
        failures.append('free-space-gb-not-wired:TripLogRecorder')
    # 【2026-12-22 车主定】运行日志弹窗加宽到 1500（1080 时行程时间被截成「→ 1…」）；
    # 行程卡片左侧带圈顺序号（列优先：左列 1~5、右列 6~10），① 高亮最新。
    lm_src = files.get('web/src/components/modals/LogModal.vue', '')
    for tok in ("max-w-[1500px]", "gridTrips", "circledNo", "0x2460"):
        if tok not in lm_src:
            failures.append('log-modal-width-or-number-missing:' + tok)
    # 【2026-12-22 126518 包实测】脱敏漏网 5 类：通讯录 ContactData 整条、mNumber 非 11 位手机号、
    # 带引号 JSON 的 address/poiName（高德历史 POI）、"detail" 中文地址、括号坐标对、邮箱。
    # 每条都补了规则，这里锁住防回退。
    la_src = files.get(JAVA+'utils/LogArchive.java', '')
    for pat in ("PATTERN_CONTACT_OBJ", "PATTERN_CONTACT_NUMBER", "PATTERN_COORD_PAIR",
                "PATTERN_EMAIL", "PATTERN_DETAIL_ADDR", "roadName"):
        if pat not in la_src:
            failures.append('desensitize-rule-missing:' + pat)
    # 【2026-12-22 车主定】前导静音 300ms 截到 100ms（实测 126518 包 0.33s 前导占延迟六成）
    vb_src = files.get('scripts/voice_build.py', '')
    if 'default=0.10' not in vb_src:
        failures.append('voice-lead-should-be-0.10')
    # 【2026-12-22 126518 包实测】四窗全开到位跨度 526ms > 固定合并窗 400ms，
    # 「车窗全都打开了」永远不触发；合并窗必须滑动（每次新到位重置）+ 总封顶 1.2s。
    wsm_src = files.get(JAVA+'utils/WindowStateManager.java', '')
    for tok in ("COALESCE_MAX_MS", "pendingFirstAt", "removeCallbacks(flushRunnable)"):
        if tok not in wsm_src:
            failures.append('window-coalesce-sliding-missing:' + tok)
    # 【2026-12-30 车主定】车窗播报开、关不对称：开 > 5% 就播「已打开」；
    # 关必须完全关死（开度回到 0）才播「已关好」，停在 5% 以内不算。首值只当基线，
    # 没中间帧直接跳端点（解锁整车自检）不播。
    for tok in ("OPEN_THRESHOLD = 5", "hasBaseline", "sawMid", "lastChangeAt", "undetermined"):
        if tok not in wsm_src:
            failures.append('window-open-threshold-missing:' + tok)
    if "val == 0 && openState[idx]" not in wsm_src:
        failures.append('window-close-must-require-fully-closed')
    if "armed[idx] = true" in wsm_src:
        failures.append('window-endpoint-only-rule-resurrected')
    # 车身信号轨迹必须是「状态变了才记」：430884 包实测 112 条同值心跳把真实开关门挤出了 260 条上限
    recorder = files.get(JAVA+'utils/KeySignalRecorder.java', '')
    try:
        rec_body = region(recorder, 'public static void record(String channel, String value)')
    except ValueError:
        rec_body = ''
        failures.append('signal-recorder-missing')
    if re.search(r'(now\s*-\s*lastAt)\s*<\s*DEDUP_MS', rec_body):
        failures.append('signal-recorder-time-window-dedup-regressed')
    if not re.search(r'last\.equals\(value\)\)\s*\{\s*\n\s*LAST_AT\.put', rec_body):
        failures.append('signal-recorder-change-only-dedup')
    failures.extend(log_slice_contract(utils_src))
    failures.extend(ui_border_density_contract(files))
    failures.extend(dropdown_mutex_contract(files))
    failures.extend(fuel_input_replace_contract(files))
    # 车主 2026-12-10 定案：「关于」页 11 连击隐藏入口及其解锁的两个功能整体删除
    #（方控双击/长按是从未实现的空壳、屏保测试按钮另有开关与延时设置）。禁止任何形式复现。
    about_vue = files.get('web/src/components/modals/AboutModal.vue', '')
    gesture_js = files.get('web/src/composables/useWheelGesture.js', '')
    for pat in (r'handleVersionClick', r'geely_tester_unlocked', r'内测特权', r'versionClickCount'):
        if re.search(pat, about_vue):
            failures.append('about-hidden-unlock-removed:' + pat)
    for pat in (r'gestureList', r"id: 'double'", r"id: 'long'", r'isTesterUnlocked'):
        if re.search(pat, gesture_js):
            failures.append('wheel-gesture-single-only:' + pat)
    return failures


def log_slice_keywords(src, var):
    """取出某一路关键词常量的实际关键词（剔除注释）。

    【2026-12-07】原实现从 filterLogByKeywords(...) 调用里取关键词；切片文件已精简掉，
    关键词收敛为 WHEEL_KEYWORDS / DOOR_KEYWORDS / GEAR_KEYWORDS / BLUETOOTH_KEYWORDS 常量，
    统计口径与原切片完全一致，校验规则不变。
    """
    alias = {'bt': 'BLUETOOTH'}   # btFile 历史简写 → 常量名 BLUETOOTH_KEYWORDS
    const = alias.get(var.replace('File', ''), var.replace('File', '').upper()) + '_KEYWORDS'
    m = re.search(const + r'\s*=\s*\{(.*?)\};', src, re.S)
    if not m:
        return None
    body = re.sub(r'//[^\n]*', '', m.group(1))
    return re.findall(r'"([^"]*)"', body)


def log_slice_contract(utils_src):
    """各功能域关键词必须「真值零漏召回 + 不掺噪音」，用 430884 真实包校准过的口径。

    关键词用于在 all.log 里统计各域命中行数（摘要）与排查时现场筛选。漏召回比多几行更致命；
    但宽词（裸 gear / SCO）会把雷达音频、auditd 的 scontext 一起灌进来，让真正的开关门/换挡被淹掉。
    """
    out = []
    rules = {
        # var: (必须包含, 必须不含, 缺失标签)
        'wheelFile': (['onKeyEvent', 'keycode', 'keyCode', 'EcarxVolumeKeyPolicy', 'XCInputService',
                       'AdaptAPI.InputImpl'], [], 'log-slice-wheel-chain'),
        'doorFile': (['91 02 01'], [], 'log-slice-door-serial-frame'),
        'gearFile': (['mGearState', 'gear_position', 'GEAR_'], ['"gear"', '"DRIVEINFO"', '"AvmStateManger"'],
                     'log-slice-gear-precise'),
        'btFile': (['BluetoothSCO', 'SCO_AUDIO_STATE'], ['"SCO"', '"HFP"'], 'log-slice-bt-sco-precise'),
    }
    for var, (need, forbid, label) in rules.items():
        kws = log_slice_keywords(utils_src, var)
        if kws is None:
            out.append(label + ':missing')
            continue
        joined = '|'.join(kws)
        for token in need:
            if token not in kws:
                # GEAR_ 这类前缀锚点用子串判定
                if token.endswith('_') and any(t.startswith(token) for t in kws):
                    continue
                out.append(label + ':need-' + token)
        for token in forbid:
            bare = token.strip('"')
            if bare in kws:
                out.append(label + ':bare-' + bare)
    return out


def dropdown_mutex_contract(files):
    """下拉面板同屏互斥 + 点开即显（v1.8.33.17）。

    实车与 headless 都复现过两个问题：
    1) 方控页能同时展开 2~3 个下拉，面板叠在屏幕上；
    2) 每个下拉点开都「愣一下」，因为面板挂着 0.15s 动画 + 50px 大模糊阴影，
       车机 GPU 每次都要重算中间帧。

    这里锁三件事：两个下拉组件必须走同一把互斥锁、开面板前必须先 claim、
    且面板不得再挂 transition 动画与 shadow-2xl。
    """
    out = []
    mutex = files.get('web/src/utils/dropdownMutex.js', '')
    if not mutex:
        return ['dropdown-mutex-missing']
    for fn in ('export function claimExclusive', 'export function releaseExclusive'):
        if fn not in mutex:
            out.append('dropdown-mutex-need-' + fn.split()[-1])

    for comp, label in (('web/src/components/ActionSelect.vue', 'action-select'),
                        ('web/src/components/CustomKeyActionSelect.vue', 'custom-key-select')):
        src = files.get(comp, '')
        if not src:
            out.append('dropdown-comp-missing:' + label)
            continue
        body = re.sub(r'//[^\n]*', '', src)
        if "from '../utils/dropdownMutex'" not in src:
            out.append('dropdown-not-using-shared-mutex:' + label)
        if not re.search(r'claimExclusive\(closeFromPeer\)', body):
            out.append('dropdown-no-claim-before-open:' + label)
        if not re.search(r'releaseExclusive\(closeFromPeer\)', body):
            out.append('dropdown-no-release-on-close:' + label)
        # 点开即显：不许再有 transition 包装与入场动画
        if re.search(r'<transition\b', body):
            out.append('dropdown-transition-revived:' + label)
        if re.search(r'drop-enter|drop-leave', body):
            out.append('dropdown-anim-css-revived:' + label)
        # 车机带不动 50px 模糊
        if re.search(r'shadow-2xl', body):
            out.append('dropdown-heavy-shadow-revived:' + label)
    return out


def fuel_input_replace_contract(files):
    """加油台账小键盘：点选格子后第一下按键必须整格覆盖，不能往旧值后面追加。

    车主实测：自动记账估出 222 元，手动校准想改成 200，结果被拼成 222200，
    升数跟着算成 28670 升。这里锁住 replaceNext 机制与各分支的 curOf 取值。
    """
    out = []
    src = files.get('web/src/components/modals/FuelRecordForm.vue', '')
    if not src:
        return ['fuel-form-missing']
    body = re.sub(r'//[^\n]*', '', src)
    if 'const replaceNext = ref(true)' not in body:
        out.append('fuel-replace-flag-missing')
    if not re.search(r'const fresh = replaceNext\.value;\s*\n\s*replaceNext\.value = false;', body):
        out.append('fuel-replace-flag-not-consumed')
    if 'const curOf = (v) => (fresh ? \'\' :' not in body:
        out.append('fuel-replace-cur-helper-missing')
    # 四个输入分支（折扣/优惠/里程/金额）都必须走 curOf，不许再直接 String(r.x)
    for token in ('curOf(r.discount)', 'curOf(r.coupon)', 'curOf(r.odo)', 'curOf(r[f])'):
        if token not in body:
            out.append('fuel-replace-branch-not-wrapped:' + token)
    # 点选格子/换记录/快填之后都要把标记复位成「覆盖」
    if body.count('replaceNext.value = true') < 4:
        out.append('fuel-replace-reset-missing')
    return out


def load(root):
    root = Path(root)
    paths = {c[1] for c in CONTRACTS} | {'web/src/App.vue', 'web/src/views/FloatingView.vue', 'app/src/main/assets/toolbox_ui.html', 'app/src/main/assets/mobile_web.html', JAVA+'utils/AppLogger.java', 'scripts/publish_r2.py', 'scripts/changelog_builder.py', 'scripts/ci_health_check.py', 'scripts/voice_build.py'}
    paths.update(str(p.relative_to(root)) for p in (root/JAVA).rglob('*.java'))
    paths.update(str(p.relative_to(root)) for p in (root/'web/src').rglob('*.vue'))
    paths.update(str(p.relative_to(root)) for p in (root/'web/src').rglob('*.js'))
    return {p:(root/p).read_text() for p in paths if (root/p).exists()}


if __name__ == '__main__':
    import sys
    root = Path(__file__).resolve().parents[1]
    failures = evaluate(load(root))
    for failure in failures:
        print('[FAIL] regression:', failure)
    if not failures:
        print('[PASS] recent regression source contracts')
    sys.exit(bool(failures))