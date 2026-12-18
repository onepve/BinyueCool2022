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
static class AppLogger {static void diag(String t,String m){}}
static String TAG="test";
int lastPowerMode=1; int currentSpeedKmH=0; int lastKeyState=0; int lastEngineState=-1; int lastGearPos=5; int lastKeyRawByte=-1;
boolean ignitionLatched=false; int ignitionLatchLevel=0;
void latchIgnition(int level,String reason){if(!ignitionLatched||level>ignitionLatchLevel){ignitionLatched=true;ignitionLatchLevel=level;}}
void clearIgnitionLatch(String reason){if(ignitionLatched){ignitionLatched=false;ignitionLatchLevel=0;}}
%s
boolean isEngineRunning(){%s}
public int getIgnitionState(){%s}
private boolean isDrivingModeAllowed(){%s}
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
 t.clearIgnitionLatch("测试复位");
 // 【2026-12-09 实测更正】挡位不能当「在动」的证据：日志 722815 实测车速全程为 0 时挡位仍有 N×13/D×12/R×9（原地拨挡把）。
 // isEngineRunning() 现只认两个真源：发动机报文 + 车速。挡位旁证已彻底移除。
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=2;eq(false,t.isEngineRunning()); // 车速0+无发动机报文：挂在D挡也不认在转（原地拨挡把）
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=3;eq(false,t.isEngineRunning()); // 同理 N 挡也不认
 t.lastEngineState=-1;t.currentSpeedKmH=13;t.lastKeyState=0;t.lastGearPos=-1;eq(true,t.isEngineRunning()); // 【779428】车速>0 独立硬证据，不依赖 lastGearPos
 // 【2026-12-09 实车日志 398233 变更】车速阈值从 >5 放宽为 >0：通电时车速恒为 0，
 // 398233 证明覆盖安装重启后钥匙/发动机报文全为 -1，旧阈值把已点火判成通电，挡位与模式语音全哑。
 // 注意：上一条车速 13 已把点火锁存置位（锁存按设计保持），测阈值前必须先解除，
 // 否则「车速 0 不算行驶」会被锁存保持推翻 —— 那正是锁存的预期行为，不是 bug。
 t.clearIgnitionLatch("测试复位");
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=-1;eq(false,t.isEngineRunning()); // 阈值边界：恰好 0 不算行驶
 t.clearIgnitionLatch("测试复位");
 t.lastEngineState=-1;t.currentSpeedKmH=1;t.lastKeyState=0;t.lastGearPos=-1;eq(true,t.isEngineRunning()); // 阈值边界：1 即行驶
 t.clearIgnitionLatch("测试复位");
 t.lastEngineState=3;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=5;eq(true,t.isEngineRunning()); // 发动机报文=3 明确运转（原地怠速）→ 在转
 t.clearIgnitionLatch("测试复位");
 t.lastEngineState=0;t.currentSpeedKmH=20;t.lastKeyState=0;t.lastGearPos=2;eq(false,t.isEngineRunning()); // 发动机明确停转优先于车速异常值，绝不误放行
 t.clearIgnitionLatch("测试复位");
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=-1;t.lastGearPos=-1;eq(false,t.isEngineRunning());// 全无信号 → fail-closed，绝不凭空判点火
 // 【2026-12-09 实车日志 398233 新增】点火锁存：确认点火后保持，直到明确熄火才解除。
 t.ignitionLatched=false;t.ignitionLatchLevel=0;
 // 【398233 现场】覆盖安装重启后钥匙/发动机报文全为 -1、车速 0、挡位 P → 旧版判通电，语音全哑
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=-1;t.lastGearPos=5;eq(false,t.isEngineRunning());
 t.latchIgnition(1,"收到非P挡位");eq(true,t.ignitionLatched);eq(1,t.ignitionLatchLevel);// 挂上非P挡 → 解锁（等级1仅挡位）
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=-1;t.lastGearPos=2;eq(true,t.isEngineRunning());// 锁存保持 → 后续挂挡有声音
 t.latchIgnition(2,"车速>0");eq(2,t.ignitionLatchLevel);// 拿到硬证据 → 等级提升，模式语音也放行
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=-1;t.lastGearPos=2;eq(true,t.isEngineRunning());// 等级2保持
 t.clearIgnitionLatch("钥匙OFF 确认熄火");eq(false,t.ignitionLatched);eq(0,t.ignitionLatchLevel);// 明确熄火 → 锁存解除
 t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastGearPos=5;eq(false,t.isEngineRunning());// 熄火后回到静默，绝不误播
 // 点火四态：必须能区分「通电」与「怠速」
 eq(0,IGN_OFF);eq(1,IGN_ACC);eq(2,IGN_IDLE);eq(3,IGN_DRIVE);
 // 【2026-12-17 实车日志 817850 · 只收紧模式语音，挡位语音不动】
 // 等级 1（收到非 P 挡旁证）只放行挡位语音，绝不放行模式语音：
 // 817850 通电未点火时假 N 挡触发等级 1 → getIgnitionState 报「怠速」→ 模式每 26 秒乱播「智能」。
 t.clearIgnitionLatch("测试复位");t.lastEngineState=-1;t.currentSpeedKmH=0;t.lastKeyState=1;t.lastGearPos=5;
 t.latchIgnition(1,"收到非P挡位");
 eq(true,t.isEngineRunning());// 挡位语音照旧放行（等级 1 旁证仍有效）
 eq(false,t.isDrivingModeAllowed());// 【核心】等级 1 旁证绝不放行模式
 t.lastEngineState=3;eq(true,t.isDrivingModeAllowed());// 发动机报文=3 → 硬证据，模式放行
 t.clearIgnitionLatch("测试复位");t.lastEngineState=-1;t.currentSpeedKmH=10;eq(true,t.isDrivingModeAllowed());// 车速>0 → 硬证据，模式放行
 t.clearIgnitionLatch("测试复位");t.currentSpeedKmH=0;t.lastKeyState=2;t.latchIgnition(2,"车速>0");
 eq(true,t.isDrivingModeAllowed());// 等级 2 锁存保持（覆盖安装重启错过点火报文）→ 模式放行
 t.lastEngineState=0;eq(false,t.isDrivingModeAllowed());// 发动机明确停转 → 锁存解除，模式静默
 // 【2026-12-18 实车日志 601984】点亮仪表屏（钥匙=2，发动机未启动）→ 原厂旋钮真实生效，模式放行
 t.clearIgnitionLatch("测试复位");t.lastEngineState=0;t.currentSpeedKmH=0;t.lastKeyState=2;t.lastKeyRawByte=2;
 eq(true,t.isDrivingModeAllowed());// 钥匙=2 + 发动机报文=0 → 仪表屏点亮档，模式放行
 t.lastKeyRawByte=1;eq(false,t.isDrivingModeAllowed());// 钥匙=1 只通主机（旋钮无反应）→ 静默
 t.lastKeyRawByte=0;eq(false,t.isDrivingModeAllowed());// 钥匙=0 熄火 → 静默
 t.lastKeyRawByte=-1;eq(false,t.isDrivingModeAllowed());// 钥匙未知（覆盖安装重启，817850 现场）→ 静默
 t.lastKeyRawByte=2;t.lastEngineState=-1;eq(false,t.isDrivingModeAllowed());// 发动机报文未知 → 静默
 t.lastEngineState=255;eq(false,t.isDrivingModeAllowed());// 熄火瞬间 255 → 静默
 t.clearIgnitionLatch("测试复位");
 System.out.println("PASS production Java: idle formats/clamp, ignition 4-state (通电≠点火), engine truth-source only, mode hard-evidence gate");
}
}
''' % (constants, methods, region(service,'public boolean isEngineRunning()'),
      region(service,'public int getIgnitionState()'), region(service,'private boolean isDrivingModeAllowed()'))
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
