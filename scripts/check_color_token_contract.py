#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""颜色类门禁（配色 token / 高亮按钮 / 夜间亮度对比度）

锁定的是 1.0.120 那一类「看着难受」的问题，不只是修一次就算完：

1. car-* 颜色类必须真实存在。
   写错名字（例如 bg-car-accent-light、text-car-warn）浏览器不会报错，
   只会当这个类不存在 —— 背景/文字颜色直接不生效（选中态没高亮、提示没颜色）。
   真源只有两处：web/tailwind.config.js 的 colors，以及 web/src/App.vue 里自己写的 CSS 类。

2. 实心高亮按钮只许用 bg-car-solid（夜间是深一档的同色底，白字对比 ≥ 4.5）。
   bg-car-accent 只能做描边 / 文字 / 小圆点 / 进度条，不许当大块实底
   （夜间它是亮蓝，白字对比只有 2.1，就是「刺眼炫目」的根源）；
   实底按钮也不许配 text-car-card（夜间卡底色是深色，深字压在深底上看不见）。

3. 原生 Tailwind 亮色底（200~500 档）不许配 text-white —— 白字压亮黄/亮绿看不清也晃眼，
   要用主题 token（bg-car-solid）或 600 以上的深色档。

4. palette.js 配色真源：每套主题 night / day 两块必须齐全、token 名一一对称、必需 token 不许缺；
   夜间亮度与对比度有硬红线（实底不能太亮、正文/次要/日志字不能刺白、白字对实底对比度达标）。
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TAILWIND = ROOT / "web" / "tailwind.config.js"
PALETTE = ROOT / "web" / "src" / "theme" / "palette.js"
APP = ROOT / "web" / "src" / "App.vue"
SRC = ROOT / "web" / "src"

violations = []


def fail(msg):
    violations.append(msg)


def read(p):
    return p.read_text(encoding="utf-8")


def blank_comments(s):
    """把注释替换成等长空白（保留换行），这样报错行号和原文件对得上。"""
    def repl(m):
        return re.sub(r"[^\n]", " ", m.group(0))
    s = re.sub(r"/\*.*?\*/", repl, s, flags=re.S)
    s = re.sub(r"<!--.*?-->", repl, s, flags=re.S)
    s = re.sub(r"(?m)^(\s*)//.*$", lambda m: m.group(1) + " " * (len(m.group(0)) - len(m.group(1))), s)
    return s


# ----------------------------------------------------------------------
# 1. car-* 颜色类必须真实存在
# ----------------------------------------------------------------------
tailwind_src = read(TAILWIND)
color_keys = set(re.findall(r"'(car-[a-z-]+)'\s*:\s*'var\(", tailwind_src))
if not color_keys:
    fail("tailwind.config.js 里解析不到任何 car-* 颜色 token —— 配色真源断了？")

style_src = "".join(re.findall(r"<style[^>]*>(.*?)</style>", read(APP), re.S))
css_car = set()
for cls in re.findall(r"\.([A-Za-z][\w-]*)", style_src):
    idx = cls.find("car-")
    if idx >= 0:
        css_car.add(cls[idx:])

allowed_car = color_keys | css_car

CAR_TOK = re.compile(r"(?<![A-Za-z0-9])car-[a-z][a-z-]*")
for f in sorted(SRC.rglob("*")):
    if f.suffix not in (".vue", ".js"):
        continue
    text = blank_comments(read(f))
    seen = set()
    for m in CAR_TOK.finditer(text):
        tok = m.group(0).rstrip("-")
        if tok in allowed_car or tok in seen:
            continue
        seen.add(tok)
        line = text.count("\n", 0, m.start()) + 1
        fail("未定义的颜色类「%s」（%s:%d）—— tailwind.config.js 与 App.vue 里都没有这个名字，"
             "浏览器会当它不存在，背景/文字颜色不生效。" % (tok, f.relative_to(ROOT), line))

# ----------------------------------------------------------------------
# 2. 高亮按钮：实底只许 bg-car-solid；bg-car-accent 不许当实底
# ----------------------------------------------------------------------
CLASS_ATTR = re.compile(r':?class="([^"]*)"')
SOLID_ACCENT = re.compile(r"(?<![\w:-])bg-car-accent(?![-a-z/])")
SOLID_TOKEN = re.compile(r"(?<![\w:-])bg-car-solid(?![-a-z/])")
TEXT_COLOR = re.compile(r"(?<![\w-])text-(?:white|car-[a-z-]+|\[[^\]]+\])")
BRIGHT_BG = re.compile(
    r"(?<![\w-])bg-(?!car-)"
    r"(?:amber|yellow|emerald|green|sky|blue|red|rose|pink|violet|purple|cyan|teal|orange|indigo|lime|fuchsia|slate|gray|zinc|neutral|stone)"
    r"-(?:100|200|300|400|500)\b"
)

for f in sorted(SRC.rglob("*.vue")):
    text = blank_comments(read(f))
    for m in CLASS_ATTR.finditer(text):
        seg = m.group(1)
        line = text.count("\n", 0, m.start()) + 1
        where = "%s:%d" % (f.relative_to(ROOT), line)
        if SOLID_ACCENT.search(seg) and TEXT_COLOR.search(seg):
            fail("%s 用 bg-car-accent 当实底又配了文字色 —— 夜间它是亮蓝底，刺眼且白字对比只有 2.1；"
                 "实心高亮按钮一律改 bg-car-solid + text-white。" % where)
        if SOLID_TOKEN.search(seg):
            if "text-car-card" in seg:
                fail("%s bg-car-solid 配了 text-car-card —— 夜间卡底色是深色，深字压在深底上看不见；改 text-white。" % where)
            elif "text-white" not in seg:
                fail("%s 用了 bg-car-solid 但没配 text-white —— 实底按钮必须是白字（白天正文是深色字，压在蓝底上看不清）。" % where)
        if "text-white" in seg and BRIGHT_BG.search(seg):
            fail("%s 亮色底（200~500 档）配了 text-white —— 白字压亮底看不清也晃眼；改 bg-car-solid 或 600 以上深色档。" % where)
        if SOLID_TOKEN.search(seg) and "h-[50px]" in seg and "px-4" in seg:
            fail("%s 行内小按钮（h-50px + px-4）用了实心 bg-car-solid —— 列表/行里的小操作按钮一律素底"
                 "（bg-car-item + border-car-border + 强调色文字），不许单独搞实心异形。" % where)

# 2b. 同一排同款按钮里，不许单独冒出一个实心异形
#     判据：按钮尺寸签名一致（高度/内边距/圆角相同）就算同一排；
#     一排里只要既有素底 bg-car-item 又有实心 bg-car-solid，实心那个就是异形。
BUTTON_BLOCK = re.compile(r"<button\b(.*?)</button>", re.S)
SIZE_TOKEN = re.compile(r"(?:h-\[[^\]]+\]|w-full|px-\d+|rounded-[a-z0-9]+)")
for f in sorted(SRC.rglob("*.vue")):
    text = blank_comments(read(f))
    groups = {}
    for m in BUTTON_BLOCK.finditer(text):
        block = m.group(1)
        seg = " ".join(re.findall(r':?class="([^"]*)"', block))
        sig = tuple(SIZE_TOKEN.findall(seg))
        if len(sig) < 2:
            continue
        line = text.count("\n", 0, m.start()) + 1
        groups.setdefault(sig, []).append((line, seg))
    for sig, items in groups.items():
        solids = [it for it in items if SOLID_TOKEN.search(it[1])]
        ghosts = [it for it in items if "bg-car-item" in it[1]]
        if solids and ghosts:
            fail("%s:%d 一排同款按钮里单独一个用了实心 bg-car-solid（旁边还有 %d 个素底 bg-car-item）—— "
                 "不许搞独立异形的实心按钮，改成和旁边一样的 bg-car-item + border-car-border + 强调色文字。"
                 % (f.relative_to(ROOT), solids[0][0], len(ghosts)))

# 实时日志字色（--text-log）必须真的被用上：一旦有人把日志区改回 text-car-text，
# 夜间就又变回一整屏刺白 —— 这里同时卡「token 有没有人用」和「日志容器用的是不是它」。
log_modal = read(SRC / "components" / "modals" / "LogModal.vue")
log_box = re.search(r'ref="logContainer".*?>', log_modal, re.S)
if log_box:
    box_cls = log_box.group(0)
    if "text-car-log" not in box_cls:
        fail("LogModal.vue 的实时日志容器没有用 text-car-log —— 夜间会变回刺白字，改回 text-car-log。")
    if re.search(r"text-(?:car-text|white|car-card)(?![\w-])", box_cls):
        fail("LogModal.vue 的实时日志容器用了正文色/白字（text-car-text / text-white）—— 夜间一整屏刺白，"
             "必须用 text-car-log。")
if "car-log" not in color_keys:
    fail("tailwind.config.js 里没有 car-log（实时日志字色）token。")

# ----------------------------------------------------------------------
# 3. palette.js 配色真源：昼夜对称 + 必需 token + 亮度/对比度红线
# ----------------------------------------------------------------------
def block_at(src, open_idx):
    depth = 0
    for i in range(open_idx, len(src)):
        if src[i] == "{":
            depth += 1
        elif src[i] == "}":
            depth -= 1
            if depth == 0:
                return src[open_idx + 1:i]
    raise ValueError("大括号不配对")


def parse_color(v):
    v = v.strip()
    m = re.match(r"^#([0-9a-fA-F]{6})$", v)
    if m:
        h = m.group(1)
        return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), 1.0)
    m = re.match(r"^rgba?\(([^)]*)\)$", v)
    if m:
        p = [float(x) for x in m.group(1).split(",")]
        if len(p) == 3:
            p.append(1.0)
        return (p[0], p[1], p[2], p[3])
    return None


def over(fg, bg):
    r, g, b, a = fg
    R, G, B, _ = bg
    return (r * a + R * (1 - a), g * a + G * (1 - a), b * a + B * (1 - a), 1.0)


def lin(c):
    c = c / 255.0
    return c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4


def lum(c):
    r, g, b, _ = c
    return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)


def contrast(a, b):
    la, lb = lum(a), lum(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)


WHITE = (255.0, 255.0, 255.0, 1.0)

REQUIRED_TOKENS = [
    "--bg-main", "--bg-card", "--bg-item", "--bg-modal",
    "--text-main", "--text-sub", "--text-log",
    "--accent-gold", "--accent-solid", "--accent-gold-bg", "--accent-gold-text",
    "--status-ok-fg", "--status-warn-fg", "--status-err-fg",
]

# 夜间红线（数值来自 1.0.120 校准后的六套配色，留了一点余量）
NIGHT_MAX_LUM = {
    "--text-main": 0.80,    # 旧值 #f8fafc 是 0.95（整屏刺白）
    "--text-sub": 0.45,     # 旧值暖阳琥珀 #fde68a 是 0.78（亮黄刺眼）
    "--text-log": 0.60,     # 实时日志正文，柔和的浅灰蓝
    "--accent-solid": 0.20,  # 实底按钮不能是亮蓝（旧值 #38bdf8 是 0.44）
}
NIGHT_MIN_CONTRAST = [
    ("--text-main", "--bg-main", 9.0),
    ("--text-sub", "--bg-main", 6.0),
    ("--text-log", "--bg-card", 7.0),
]
DAY_MIN_CONTRAST = [
    ("--text-main", "--bg-main", 7.0),
    ("--text-sub", "--bg-main", 4.5),
    ("--text-log", "--bg-main", 4.5),
]

pal_src = blank_comments(read(PALETTE))
m_themes = re.search(r"export const THEMES\s*=\s*\{", pal_src)
if not m_themes:
    fail("palette.js 里找不到 export const THEMES —— 配色真源结构变了，门禁需要同步。")
    themes = {}
else:
    themes_body = block_at(pal_src, pal_src.index("{", m_themes.start()))
    themes = {}
    pos = 0
    while pos < len(themes_body):
        m = re.match(r"\s*'?([a-z_]+)'?\s*:\s*\{", themes_body[pos:])
        if not m:
            pos += 1
            continue
        open_idx = pos + m.end() - 1
        blk = block_at(themes_body, open_idx)
        themes[m.group(1)] = blk
        pos = open_idx + 1 + len(blk) + 1

if len(themes) < 2:
    fail("palette.js 里只解析到 %d 套主题，解析失败或主题被删。" % len(themes))

for name, blk in themes.items():
    blocks = {}
    for mode in ("night", "day"):
        mm = re.search(r"%s\s*:\s*\{" % mode, blk)
        if not mm:
            fail("配色 %s 缺少 %s 块。" % (name, mode))
            continue
        body = block_at(blk, blk.index("{", mm.start()))
        blocks[mode] = dict(re.findall(r"'(--[a-z0-9-]+)'\s*:\s*'([^']*)'", body))
    if len(blocks) != 2:
        continue

    nk, dk = set(blocks["night"]), set(blocks["day"])
    if nk != dk:
        only_n = sorted(nk - dk)
        only_d = sorted(dk - nk)
        fail("配色 %s 昼夜 token 不对称：只在夜间有 %s；只在白天有 %s。" % (name, only_n, only_d))
    for mode in ("night", "day"):
        miss = [t for t in REQUIRED_TOKENS if t not in blocks[mode]]
        if miss:
            fail("配色 %s 的 %s 缺少必需 token：%s。" % (name, mode, "、".join(miss)))

    colors = {}
    for mode in ("night", "day"):
        for k, v in blocks[mode].items():
            c = parse_color(v)
            if c is None:
                fail("配色 %s %s 的 %s 值「%s」既不是 #rrggbb 也不是 rgba()。" % (name, mode, k, v))
            colors[(mode, k)] = c

    def col(mode, k):
        return colors.get((mode, k))

    for mode in ("night", "day"):
        solid = col(mode, "--accent-solid")
        if solid:
            cr = contrast(WHITE, solid)
            if cr < 4.5:
                fail("配色 %s %s 的实底按钮 --accent-solid=%s 白字对比只有 %.2f（需 ≥4.5），字看不清。"
                     % (name, mode, blocks[mode]["--accent-solid"], cr))
        bg_main = col(mode, "--bg-main")
        bg_card = col(mode, "--bg-card")
        if bg_main and bg_card:
            bg_card = over(bg_card, bg_main)
        pairs = NIGHT_MIN_CONTRAST if mode == "night" else DAY_MIN_CONTRAST
        for fg_k, bg_k, need in pairs:
            fg = col(mode, fg_k)
            bg = col(mode, bg_k)
            if not fg or not bg:
                continue
            if bg_k == "--bg-card" and bg_main:
                bg = over(bg, bg_main)
            cr = contrast(fg, bg)
            if cr < need:
                fail("配色 %s %s 的 %s 对 %s 对比度 %.2f（需 ≥%.1f），夜间/白天读起来吃力。"
                     % (name, mode, fg_k, bg_k, cr, need))

    for k, cap in NIGHT_MAX_LUM.items():
        c = col("night", k)
        if c and lum(c) > cap:
            fail("配色 %s 夜间 %s=%s 亮度 %.2f 超过上限 %.2f —— 夜间太刺眼。"
                 % (name, k, blocks["night"][k], lum(c), cap))


def main():
    if violations:
        for v in violations:
            print("  [FAIL] " + v)
        print("\n[FAIL] 颜色类门禁未通过：%d 项。修完再提交。" % len(violations))
        return 1
    print("[PASS] 颜色类门禁通过：car-* 类名 %d 个全部有定义；%d 套配色 × 昼夜 %d 块 token 齐全、"
          "亮度与对比度全部达标。" % (len(allowed_car), len(themes), len(themes) * 2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
