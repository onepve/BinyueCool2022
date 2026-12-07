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
static class TextUtils {static boolean isEmpty(String s){return s==null||s.isEmpty();}}
static class Log {static void i(String t,String m){}}
static String TAG="test";
int lastPowerMode=1; int currentSpeedKmH=0; int lastKeyState=0; int lastEngineState=-1;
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
 // 电压判据已移除；SensorModule KEY_STATE 本轮废弃（与 FaceIdService 裸值是两套编码，
 // 混用产生 key=14/10/15 脏档位）。真源改为 engineState（发动机）+ iNewCanKey（钥匙档位）。
 // 新判据顺序：车速>5 → 发动机真源 → 钥匙档位 → 车速>0 → 电源模式 → 保守运行。
 t.lastPowerMode=1;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastEngineState=-1;eq(false,t.isEngineRunning()); // 钥匙明确 OFF → 熄火
 t.lastPowerMode=1;t.currentSpeedKmH=0;t.lastKeyState=2;t.lastEngineState=-1;eq(true,t.isEngineRunning());  // 钥匙 ON → 点火就绪
 t.lastPowerMode=1;t.currentSpeedKmH=0;t.lastKeyState=1;t.lastEngineState=-1;eq(false,t.isEngineRunning()); // 钥匙 ACC → 只通电听歌，引擎未启动
 t.lastPowerMode=-1;t.currentSpeedKmH=0;t.lastKeyState=-1;t.lastEngineState=-1;eq(true,t.isEngineRunning());// 无任何信号 → 保守视为运行中，绝不误判熄火
 t.lastPowerMode=-1;t.currentSpeedKmH=10;t.lastKeyState=-1;t.lastEngineState=-1;eq(true,t.isEngineRunning());// 车速>5 是行驶的绝对证据
 t.lastPowerMode=0;t.currentSpeedKmH=10;t.lastKeyState=0;t.lastEngineState=0;eq(true,t.isEngineRunning()); // 即使电源报文异常，有车速就绝不判熄火
 t.lastPowerMode=0;t.currentSpeedKmH=0;t.lastKeyState=0;t.lastEngineState=-1;eq(false,t.isEngineRunning()); // 车速0 且钥匙 OFF → 熄火
 // 发动机真源优先：engineState=3 是发动机在转的最硬证据（实测 114268：engineState=1→3）
 t.lastPowerMode=0;t.currentSpeedKmH=0;t.lastKeyState=1;t.lastEngineState=3;eq(true,t.isEngineRunning());  // 钥匙仅 ACC 但发动机在转 → 必须是点火态
 t.lastPowerMode=1;t.currentSpeedKmH=0;t.lastKeyState=2;t.lastEngineState=0;eq(false,t.isEngineRunning()); // 钥匙 ON 但发动机明确停转 → 不是点火态
 // 怠速场景（实测：点火后驻车怠速车速全为 0，钥匙档位稳定 ON）
 t.lastPowerMode=-1;t.currentSpeedKmH=0;t.lastKeyState=2;t.lastEngineState=-1;eq(true,t.isEngineRunning()); // 怠速：车速0 但钥匙 ON → 必须是点火态
 System.out.println("PASS production Java: idle formats/clamp, engine decisions (engineState+key+speed, no voltage)");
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
