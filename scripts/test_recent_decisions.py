#!/usr/bin/env python3
"""Execute production Java decision methods and JS installation predicate."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from check_recent_regressions import JAVA, clean, region

ROOT = Path(__file__).resolve().parents[1]
def read(path):
    return clean((ROOT/path).read_text())
idle = read(JAVA+'utils/IdleScreensaverManager.java')
voice = read(JAVA+'utils/VehicleVoicePlayer.java')
service = read(JAVA+'services/VehicleAutomationService.java')
constants = '\n'.join(re.findall(r'(?:public|private) static final (?:int|Pattern) [A-Z_]+\s*=.*?;', idle, re.S))
ttl_match = re.search(r'private static final long PENDING_TTL_MS\s*=\s*\d+L;', voice)
ttl_decl = ttl_match.group(0) if ttl_match else 'static final long PENDING_TTL_MS=8000;'
methods = '\n'.join(signature+' {'+region(idle, signature)+'}' for signature in [
    'static long parseIdleMs(String dump, long nowWallMs, long nowUptimeMs)',
    'private static long saneIdle(long idle)', 'private static long parseDurationMs(String value)',
    'public static int clampSeconds(int v)'])
java = '''import java.util.*; import java.util.regex.*; import java.text.*;
public class DecisionTest {
%s
static String lastRawValue="";
static final int IGN_OFF=0,IGN_ACC=1,IGN_IDLE=2,IGN_DRIVE=3;
static class TextUtils {static boolean isEmpty(String s){return s==null||s.isEmpty();}}
static class Log {static void i(String t,String m){}}
static String TAG="test";
int lastPowerMode=1; int currentSpeedKmH=0; int lastKeyState=0; int lastEngineState=-1; int lastGearPos=5;
// 【2026-12-09 实车日志 392721/779428 新增】本行程是否确认过在移动；挡位旁证只在它为 true 时采信。
boolean everSeenMoving=false; GearStateMachine gearStateMachine=null;
static class GearStateMachine { int getCurrentGear(){return 5;} }
%s
boolean isEngineRunning(){%s}
static void eq(Object want,Object got){if(!want.equals(got))throw new AssertionError(want+" != "+got);}
public static void main(String[] args)throws Exception{
 int[][] clamps={{-1,-1},{0,3},{2,3},{3,3},{30,30},{600,600},{601,600}};
 for(int[] c:clamps)eq(c[1],clampSeconds(c[0]));
 eq(3,MIN_SECONDS);eq(600,MAX_SECONDS);eq(30,DEFAULT_SECONDS);eq(-1,NEVER_SECONDS);
 long now=System.currentTimeMillis(), uptime=1000000L;
 String[][] dumps={{"100000 (1234 ms ago)","1234"},{"900000","100000"},{"+0h 3m 12s 345ms","192345"},{"1970-01-01 00:00:00","-1"},{"garbage","-1"},{"100000 (999999999 ms ago)","-1"},{"100000 (-1 ms ago)","0"}};
 for(String[] d:dumps)eq(Long.parseLong(d[1]),parseIdleMs("mLastUserActivityTime="+d[0],now,uptime));
 for(String fmt:new String[]{"yyyy-MM-dd HH:mm:ss.SSS","MM-dd HH:mm:ss.SSS"})
   eq(5000L,parseIdleMs("mLastUserActivityTime="+new SimpleDateFormat(fmt).format(new Date(now-5000)),now,uptime));
 eq(-1L,parseIdleMs(null,now,uptime));
 DecisionTest t=new DecisionTest();
 // 【2026-12-07 实车日志 624206/298033/114812/114268 修正】
 // 电压判据已移除；SensorModule KEY_STATE 已废弃（与 FaceIdService 裸值是两套编码）。
 // 真源为 engineState（发动机）+ iNewCanKey（钥匙档位）。
 //
 // 【2026-12-07 二次修正（114268）】钥匙档位 2 不等于点火成功：
 // 实测 21:24:30 iNewCanKey=2 是「不踩刹车点亮仪表屏」，发动机根本没启动，期间零条发动机报文。
 // 因此钥匙档位彻底退出发动机运转判定；无发动机信号且无行驶旁证时，一律判「不在转」。
 t.lastEngineState=0;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=5;eq(false,t.isEngineRunning()); // 发动机停转+钥匙OFF → 熄火
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=5;eq(false,t.isEngineRunning());// 无发动机信号+钥匙OFF → 熄火
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=1;t.lastGearPos=5;eq(false,t.isEngineRunning());// 钥匙ACC → 只通电，未点火
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=2;t.lastGearPos=5;eq(false,t.isEngineRunning());// 【核心】钥匙ON但不踩刹车点亮仪表屏 → 通电，绝不能判点火
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=4;t.lastGearPos=5;eq(false,t.isEngineRunning());// 点火过渡瞬间，发动机报文未到 → 仍不认
 t.lastEngineState=3;t.currentSpeedKmH=0;t.lastKeyState=2;t.lastGearPos=5;eq(true,t.isEngineRunning()); // 【核心】发动机运转+车速0 → 怠速，点火成功
 t.lastEngineState=3;t.currentSpeedKmH=0;t.lastKeyState=1;t.lastGearPos=5;eq(true,t.isEngineRunning()); // 钥匙仅ACC但发动机在转 → 必为点火态
 t.lastEngineState=0;t.currentSpeedKmH=0;t.lastKeyState=2;t.lastGearPos=5;eq(false,t.isEngineRunning());// 钥匙ON但发动机明确停转 → 不是点火态
 t.lastEngineState=-1;t.currentSpeedKmH=10;t.lastKeyState=0;t.lastGearPos=5;eq(true,t.isEngineRunning());// 车速>5 是行驶的绝对证据，绝不误判熄火
 // 发动机明确报停转(0/255) 时以发动机真源为准，车速不推翻它：
 // 熄火瞬间车速仍可能残留非零值，若被车速推翻会把熄火判成行驶，导致换挡/模式继续乱报。
 // 只有发动机信号缺失(-1) 时才用车速作行驶旁证。
 t.lastEngineState=0;t.currentSpeedKmH=10;t.lastKeyState=0;t.lastGearPos=5;eq(false,t.isEngineRunning());// 发动机明确停转 → 以真源为准，车速不推翻
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=2;t.everSeenMoving=true;eq(true,t.isEngineRunning()); // 本行程已移动过+挂在D挡 → 必然在转
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=2;t.everSeenMoving=false;eq(false,t.isEngineRunning()); // 【392721 修正】本行程从未移动：通电轮询D挡占位值绝不采信
 t.lastEngineState=-1;t.currentSpeedKmH=13;t.lastKeyState=0;t.lastGearPos=-1;t.everSeenMoving=false;eq(true,t.isEngineRunning()); // 【779428 修正】车速>5 独立硬证据，不依赖 lastGearPos（破死锁）
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=-1;t.everSeenMoving=true;t.gearStateMachine=new GearStateMachine();eq(false,t.isEngineRunning()); // 状态机实时值=5(P挡) → 不在转
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=-1;t.everSeenMoving=true;t.gearStateMachine=null;t.lastGearPos=3;eq(true,t.isEngineRunning()); // 状态机为空时回落 lastGearPos=N挡 → 在转
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=-1;t.lastGearPos=-1;eq(false,t.isEngineRunning());// 全无信号 → fail-closed，绝不凭空判点火
 // 点火四态：必须能区分「通电」与「怠速」
 eq(0,IGN_OFF);eq(1,IGN_ACC);eq(2,IGN_IDLE);eq(3,IGN_DRIVE);
 System.out.println("PASS production Java: idle formats/clamp, ignition 4-state (通电≠点火), engine truth-source only");
}
}
''' % (constants, methods, region(service,'public boolean isEngineRunning()'))
java_bin = str(Path(os.environ['JAVA_HOME'])/'bin/java') if os.environ.get('JAVA_HOME') else shutil.which('java')
if not java_bin:
    raise RuntimeError('JDK required')
with tempfile.TemporaryDirectory(prefix='geely-decisions-') as directory:
    p=Path(directory)/'DecisionTest.java';p.write_text(java)
    subprocess.run([java_bin,str(p)],check=True,timeout=45)
app = read('web/src/components/modals/AppDetailModal.vue')
body = region(app,'const isMapApp = computed')
js = 'const classify = value => {const app={value};'+body+'};\n'
js += '''for(const [value,expected] of [[null,false],[{name:'高德地图',need_theme_install:false},false],[{name:'工具',need_theme_install:true},true],[{filename:'AutoMap_8.5.apk'},true],[{name:'QQ音乐'},false]]) {if(classify(value)!==expected)throw Error(JSON.stringify(value));} console.log('PASS production JS: explicit true/false and legacy fallback');'''
subprocess.run(['node','--input-type=module','-e',js],check=True,timeout=15)
