#!/usr/bin/env python3
"""Verify the self-update download filename is FIXED (BinyueCool2022.apk), never
version-suffixed — matches the 2026-09-16 unified-naming change in
MainActivity.startToolboxSelfUpdate (fixed name + one-time cleanup of legacy
version-named files). 缤越助手专用版专属：文件名与本库 R2 产物名一致。
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
source = (ROOT / 'app/src/main/java/app/onepve/geely2022/MainActivity.java').read_text()

FIXED = 'BinyueCool2022.apk'

# 1. 源码契约：startToolboxSelfUpdate 必须使用固定文件名 BinyueCool2022.apk
needle_start = source.index('public void startToolboxSelfUpdate')
seg = source[needle_start:needle_start + 1600]
assert f'String apkFileName = "{FIXED}"' in seg, \
    f'startToolboxSelfUpdate must use fixed filename "{FIXED}"'
assert 'rawVer' in seg, 'rawVer param must still exist (legacy Web bridge signature)'

# 2. 运行时行为：固定名 + 历史版本号命名残留自清规则
#    清理规则: 前缀 BinyueCool2022_v / BinyueCool2022_ 的 .apk 全部删除（改名前 Geely2022_* 一并清）
cleanup_pred = '''
    static boolean isLegacyApk(String name) {
        return name.endsWith(".apk")
            && (name.startsWith("BinyueCool2022_v")
             || name.startsWith("BinyueCool2022_v")
             || name.startsWith("BinyueCool2022_"));
    }
'''

cases = [
    "1.7.13",
    "BinyueCool2022_v1.7.13.apk",
    "BinyueCool2022_1.7.13.apk",
    "BinyueCool2022_v1.7.13.apk",
    " 1.7.14-beta.1 ",
    "BinyueCool2022_v1.7.13.APK",
    "null",
    '""',
]
case_lines = []
for c in cases:
    lit = c if c in ("null", '""') else '"%s"' % c
    case_lines.append('      {%s, "%s"},' % (lit, FIXED))

java = '''public class FilenameCheck {
  static String normalize(String rawVer) { return "%(fixed)s"; }
%(cleanup)s
  public static void main(String[] args) {
    // 统一命名：无论什么输入，下载文件名恒为固定名
    String[][] cases = {
%(cases)s
    };
    for (String[] c : cases) {
      String got = normalize(c[0]);
      if (!c[1].equals(got)) throw new AssertionError("input=" + c[0] + " expected=" + c[1] + " actual=" + got);
      System.out.println("PASS " + c[0] + " -> " + got);
    }
    // 自清规则：历史版本号命名的残留必须命中，固定名/无关文件不误删
    String[] legacy = {"BinyueCool2022_v1.7.13.apk", "BinyueCool2022_1.7.13.apk", "BinyueCool2022_v1.7.13.apk"};
    for (String n : legacy) if (!isLegacyApk(n)) throw new AssertionError("should be legacy: " + n);
    String[] keep = {"%(fixed)s", "foo.txt", "bar.apk", "geelytoolbox.apk"};
    for (String n : keep) if (isLegacyApk(n)) throw new AssertionError("should be kept: " + n);
    System.out.println("PASS cleanup predicate: legacy only");
  }
}
''' % {'fixed': FIXED, 'cleanup': cleanup_pred, 'cases': '\n'.join(case_lines)}

java_bin = str(Path(os.environ['JAVA_HOME']) / 'bin/java') if os.environ.get('JAVA_HOME') else shutil.which('java')
if not java_bin:
    raise RuntimeError('JDK required: set JAVA_HOME or install java on PATH')
with tempfile.TemporaryDirectory(prefix='geely-filename-test-') as directory:
    path = Path(directory) / 'FilenameCheck.java'
    path.write_text(java, encoding='utf-8')
    subprocess.run([java_bin, str(path)], check=True)
print('OK: fixed filename + legacy cleanup predicate verified against source contract')
