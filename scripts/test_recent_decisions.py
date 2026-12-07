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
int lastPowerMode=1; int currentSpeedKmH=0; int lastKeyState=0;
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
 // 【2026-12-07 实车日志 791364/377465 修正】原断言全部围绕电压判据编写，现已移除：
 //   冷启动瞬间起动机把电压拉到 9V 以下会误判熄火；熄火后发电机浮充保持 13V 以上会误判点火。
 //   两份日志中 engine_state 报文出现 0 次，lastEngineState 恒为 -1，属死判据。
 // 新判据：钥匙位 + 车速，不含任何电压输入。
 t.lastPowerMode=1;t.currentSpeedKmH=0;t.lastKeyState=0;eq(false,t.isEngineRunning()); // 钥匙明确 OFF → 熄火
 t.lastPowerMode=1;t.currentSpeedKmH=0;t.lastKeyState=2;eq(true,t.isEngineRunning());  // 钥匙 ON → 点火就绪
 t.lastPowerMode=1;t.currentSpeedKmH=0;t.lastKeyState=1;eq(false,t.isEngineRunning()); // 钥匙 ACC → 只通电听歌，引擎未启动
 t.lastPowerMode=-1;t.currentSpeedKmH=0;t.lastKeyState=-1;eq(true,t.isEngineRunning());// 无任何信号 → 保守视为运行中，绝不误判熄火
 t.lastPowerMode=-1;t.currentSpeedKmH=10;t.lastKeyState=-1;eq(true,t.isEngineRunning());// 车速>5 是行驶的绝对证据
 t.lastPowerMode=0;t.currentSpeedKmH=10;t.lastKeyState=0;eq(true,t.isEngineRunning()); // 即使钥匙报文异常，有车速就绝不判熄火
 t.lastPowerMode=0;t.currentSpeedKmH=0;t.lastKeyState=0;eq(false,t.isEngineRunning()); // 车速0 且钥匙 OFF → 熄火
 // 怠速场景（实测 791364：点火后驻车怠速 148 条车速报文取值全为 0，钥匙位稳定 ON）
 t.lastPowerMode=-1;t.currentSpeedKmH=0;t.lastKeyState=2;eq(true,t.isEngineRunning()); // 怠速：车速0 但钥匙 ON → 必须是点火态
 System.out.println("PASS production Java: idle formats/clamp, engine decisions (key+speed, no voltage)");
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
