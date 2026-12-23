#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
门禁：专用版安全契约（车机本地安全底线，防止日后被「顺手清理」改掉）

背景：
  2026-12-23 代码质量审计时逐条核过安全面，发现下面几条「代码里做对了、
  但没有任何门禁盯着」的地方。一旦有人重构时改回老写法，CI 一句话都不会说，
  而代价是车机内网被同网段网页直调、或外源商城描述注入到带桥的 WebView。
  故把这几条固化成门禁。

锁定规则：
  S1 8888 只许绑局域网地址：禁 "0.0.0.0"，禁不带地址的裸 ServerSocket(PORT)。
     理由：裸绑会同时暴露在移动数据与其它网段上，端口本身无鉴权。
     车主 2026-12-23 定：8888 不做鉴权、也不加「连接需确认」开关——安全边界
     就是车机自己开的热点，没连上热点的设备根本到不了这个端口。所以这条
     绑定规则就是全部的边界，必须守住；一旦绑成 0.0.0.0 边界就没了。
  S2 全仓禁 CORS 通配头：同网段任意网页可跨域直调 /api/push_cmd（零交互 CSRF）。
  S3 外源数据禁裸用 v-html：商城描述来自 R2 的 apps.json，直渲染等于把
     <script>/onerror 送进带 ToolboxBridge 的 WebView。必须经 safeHtml() 转义。
  S4 源码禁明文密钥字面量：私钥块、AWS AK、sk- 令牌、长 Bearer 令牌。
  S5 WebView 只加载随包 asset 页：桥只对 file:///android_asset/ 开放，
     禁 loadUrl(http/https) —— 否则等于把车机桥交给外部页面。
  S6 未鉴权的推送端点双保险：WebServer 侧查 ADB 授权总闸，
     车机侧（onAdbCommandPushed）执行前再查一次。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA = os.path.join(ROOT, "app/src/main/java/app/onepve/geely2022")
WEB = os.path.join(ROOT, "web/src")
SERVER = os.path.join(JAVA, "server/WebServer.java")
MAIN = os.path.join(JAVA, "MainActivity.java")

FAILS = []


def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()


def region(src, head, stop_pat=r"\n    (?:public|private|protected|static)\s"):
    """截取从 head 起到下一个成员声明前的整段，找不到返回 None。"""
    i = src.find(head)
    if i < 0:
        return None
    m = re.search(stop_pat, src[i + len(head):])
    return src[i:] if not m else src[i:i + len(head) + m.start()]


def strip_comments(java_txt):
    """去掉 // 行注释与 /* */ 块注释，只看真代码（注释里提到老写法不算违规）。"""
    txt = re.sub(r"/\*.*?\*/", "", java_txt, flags=re.S)
    return re.sub(r"//[^\n]*", "", txt)


def walk(base, exts):
    for dp, _, fns in os.walk(base):
        if "node_modules" in dp or "/build/" in dp or "/dist/" in dp:
            continue
        for fn in fns:
            if fn.endswith(exts):
                yield os.path.join(dp, fn)


# ── S1 8888 只绑局域网地址 ───────────────────────────────────────────────
srv = strip_comments(read(SERVER))
if '"0.0.0.0"' in srv:
    FAILS.append("S1 8888 端口出现 0.0.0.0 裸绑（会暴露到移动数据与其它网段）")
if not re.search(r"InetAddress\.getByName\(", srv):
    FAILS.append("S1 8888 绑定未指定具体网卡地址（必须 InetAddress.getByName(局域网 IP)）")
if re.search(r"new\s+(?:java\.net\.)?ServerSocket\(\s*PORT\s*\)", srv):
    FAILS.append("S1 出现不带地址的裸 ServerSocket(PORT) 绑定")

# ── S2 禁 CORS 通配头 ───────────────────────────────────────────────────
for f in list(walk(os.path.join(ROOT, "app/src/main/java"), (".java",))) + list(walk(WEB, (".js", ".vue"))):
    txt = read(f)
    if f.endswith(".java"):
        txt = strip_comments(txt)
    if "Access-Control-Allow-Origin" in txt:
        FAILS.append("S2 %s 出现 CORS 响应头（同网段网页可跨域直调推送端点）"
                     % os.path.relpath(f, ROOT))

# ── S3 外源数据禁裸用 v-html ────────────────────────────────────────────
for f in walk(WEB, (".vue",)):
    for n, line in enumerate(read(f).splitlines(), 1):
        for attr in re.finditer(r'v-html\s*=\s*"([^"]*)"', line):
            if "safeHtml(" not in attr.group(1):
                FAILS.append("S3 %s:%d v-html 直接渲染外源内容（须经 safeHtml() 转义）"
                             % (os.path.relpath(f, ROOT), n))

# ── S4 禁明文密钥字面量 ─────────────────────────────────────────────────
SECRET_PATTERNS = [
    (r"-----BEGIN [A-Z ]*PRIVATE KEY-----", "私钥块"),
    (r"\bAKIA[0-9A-Z]{16}\b", "AWS AccessKeyId"),
    (r"\bsk-[A-Za-z0-9]{16,}\b", "sk- 令牌"),
    (r"Bearer\s+[A-Za-z0-9._\-]{24,}", "Bearer 令牌"),
]
scan_targets = list(walk(os.path.join(ROOT, "app/src/main/java"), (".java",))) \
    + list(walk(WEB, (".js", ".vue"))) \
    + [os.path.join(ROOT, "app/build.gradle"), os.path.join(ROOT, "build.gradle")]
for f in scan_targets:
    if not os.path.exists(f):
        continue
    txt = read(f)
    for pat, label in SECRET_PATTERNS:
        if re.search(pat, txt):
            FAILS.append("S4 %s 出现明文%s（凭据只许放本机密码库/私有配置）"
                         % (os.path.relpath(f, ROOT), label))

# ── S5 WebView 只加载随包 asset 页 ──────────────────────────────────────
main = read(MAIN)
loads = re.findall(r"loadUrl\(\s*([^)]*)\)", main)
if not loads:
    FAILS.append("S5 MainActivity 找不到 loadUrl，WebView 加载路径无法核验")
for arg in loads:
    if "file:///android_asset/" not in arg:
        FAILS.append("S5 loadUrl 目标不是随包 asset 页：%s（车机桥只许交给随包内容）" % arg.strip())
if "addJavascriptInterface" in main and "file:///android_asset/toolbox_ui.html" not in main:
    FAILS.append("S5 注入 JS 桥但未加载随包 toolbox_ui.html")

# ── S6 推送端点双保险 ──────────────────────────────────────────────────
push = region(srv, "private void handleApiPushCmd(")
if push is None:
    FAILS.append("S6 WebServer 找不到 handleApiPushCmd（推送端点被改名/删除，须人工复核）")
elif "isAdbMasterSwitchEnabled(" not in push:
    FAILS.append("S6 handleApiPushCmd 未校验 ADB 授权总闸（未鉴权端点会直接下发指令）")
exec_region = region(main, "public void onAdbCommandPushed(")
if exec_region is None:
    FAILS.append("S6 MainActivity 找不到 onAdbCommandPushed（执行入口被改名/删除，须人工复核）")
elif "isAdbMasterSwitchEnabled(" not in exec_region:
    FAILS.append("S6 onAdbCommandPushed 执行前未二次校验 ADB 授权总闸")

# ── 汇总 ───────────────────────────────────────────────────────────────
print("=" * 65)
print(">> 专用版安全契约门禁 (Security Contracts Gate)")
print("=" * 65)
if FAILS:
    print("\n[FAIL] 🚨 检测到 %d 项安全契约被破坏：" % len(FAILS))
    for i, msg in enumerate(FAILS, 1):
        print("  %d. %s" % (i, msg))
    print("\n🚫 门禁阻断原因：这几条是车机本地安全底线，改它之前必须向车主说明"
          "改动理由与破坏性影响，经明确授权后按范围放开。")
    sys.exit(1)

print("\n[PASS] ✅ 全部 6 条安全契约均在线：")
print("  S1 8888 只绑局域网地址（无 0.0.0.0 裸绑）")
print("  S2 全仓无 CORS 通配头")
print("  S3 外源内容渲染无裸 v-html")
print("  S4 源码无明文密钥/令牌")
print("  S5 车机桥只对随包 asset 页开放")
print("  S6 推送端点双保险（HTTP 侧总闸 + 车机侧执行前复核）")