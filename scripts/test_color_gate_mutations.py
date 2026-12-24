#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
颜色类门禁的变异测试：把 1.0.120 修过的每一个坑重新注入，必须全部被拦下。
任何一条「注入后仍然 PASS」都说明门禁是纸糊的。
"""
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GATE = ROOT / "scripts/check_color_token_contract.py"
PALETTE = ROOT / "web/src/theme/palette.js"
LOG_MODAL = ROOT / "web/src/components/modals/LogModal.vue"
RABBIT = ROOT / "web/src/components/modals/RabbitProgressModal.vue"
FUEL_VIEW = ROOT / "web/src/views/FuelView.vue"
FUEL_RECORD = ROOT / "web/src/components/modals/FuelRecordModal.vue"

CASES = []


def case(name, path, old, new, expect_keyword):
    CASES.append((name, path, old, new, expect_keyword))


# 1) 颜色类名写错（浏览器不报错，颜色直接不生效）
case("未定义颜色类复活",
     FUEL_VIEW,
     "text-[var(--status-warn-fg)]",
     "text-car-warn",
     "未定义的颜色类")

case("hover 未定义色类复活",
     FUEL_RECORD,
     "hover:border-car-accent",
     "hover:border-car-accent-light",
     "未定义的颜色类")

# 2) 亮蓝实底按钮复活（1.0.120 的「打包并上传」刺眼真凶）
case("亮蓝实底按钮复活",
     LOG_MODAL,
     "bg-car-solid hover:opacity-90 text-white",
     "bg-car-accent hover:opacity-90 text-white",
     "bg-car-accent 当实底")

# 3) 实底按钮配深色字（夜间看不见）
case("实底配深色字",
     LOG_MODAL,
     "bg-car-solid text-white font-black text-[16px]",
     "bg-car-solid text-car-card font-black text-[16px]",
     "text-car-card")

# 4) 实底按钮丢白字（白天深字压蓝底）
case("实底丢白字",
     LOG_MODAL,
     "bg-car-solid text-white font-black text-[16px]",
     "bg-car-solid font-black text-[16px]",
     "没配 text-white")

# 4b) 一排素底按钮里单独冒出一个实心异形（「打包并上传」那种）
case("行内实心异形复活",
     LOG_MODAL,
     "bg-car-item border-car-border text-car-accent cursor-pointer",
     "bg-car-solid border-transparent text-white cursor-pointer",
     "实心")

# 5) 亮色底配白字（白字压亮黄看不清也晃眼）
case("亮底白字复活",
     RABBIT,
     "bg-amber-700 text-white",
     "bg-yellow-500 text-white",
     "亮色底")

# 6) 夜间实底改回亮蓝（白字对比只有 2.1）
case("夜间实底改回亮蓝",
     PALETTE,
     "'--accent-solid': '#0369a1'",
     "'--accent-solid': '#38bdf8'",
     "白字对比")

# 7) 夜间正文改回纯白（整屏刺白）
case("夜间正文改回纯白",
     PALETTE,
     "'--text-main': '#dce4ee'",
     "'--text-main': '#f8fafc'",
     "超过上限")

# 8) 夜间次要文字调回亮黄
case("夜间次要文字调回亮黄",
     PALETTE,
     "'--text-sub': '#b8a57e'",
     "'--text-sub': '#fde68a'",
     "超过上限")

# 9) 实时日志字色 token 被删（缺必需 token）
case("日志字色 token 被删",
     PALETTE,
     "      '--text-log': '#b7c5d8',\n",
     "",
     "缺少必需 token")

# 10) 昼夜 token 不对称（白天漏了日志色）
case("昼夜 token 不对称",
     PALETTE,
     "      '--text-log': '#0f172a',\n",
     "",
     "不对称")

# 11) 日志字色改回正文色（夜间又变成刺白）
case("日志字色退回正文色",
     LOG_MODAL,
     "text-car-log",
     "text-car-text",
     "text-car-text")


def run_gate():
    r = subprocess.run([sys.executable, str(GATE)],
                       cwd=str(ROOT), capture_output=True, text=True)
    return r.returncode, r.stdout + r.stderr


def main():
    print("=" * 70)
    print(">> 颜色类门禁 · 变异测试（每个坑重新注入，必须被拦下）")
    print("=" * 70)

    rc, out = run_gate()
    if rc != 0:
        print("[FAIL] 基线未通过，无法进行变异测试：")
        print(out)
        return 1
    print("[PASS] 基线全绿，开始注入变异\n")

    results = []
    for name, path, old, new, keyword in CASES:
        backup = path.read_text(encoding="utf-8")
        if old not in backup:
            results.append((name, "SKIP", "锚点未找到: %r" % old[:40]))
            continue
        try:
            path.write_text(backup.replace(old, new, 1), encoding="utf-8")
            rc, out = run_gate()
            caught = rc != 0
            has_kw = keyword in out
            if caught and has_kw:
                results.append((name, "PASS", "已拦下，命中关键词「%s」" % keyword))
            elif caught:
                results.append((name, "WARN", "已拦下但未命中关键词「%s」" % keyword))
            else:
                results.append((name, "FAIL", "注入后门禁仍然通过 —— 防线是纸糊的！"))
        finally:
            path.write_text(backup, encoding="utf-8")

    print("-" * 70)
    bad = 0
    for name, st, detail in results:
        print("  [%s] %-22s %s" % (st, name, detail))
        if st in ("FAIL", "SKIP"):
            bad += 1
    print("-" * 70)

    rc, out = run_gate()
    if rc != 0:
        print("[FAIL] 还原后基线不绿，文件可能被污染：")
        print(out)
        return 1
    print("[PASS] 全部文件已还原，基线重新全绿。")

    if bad:
        print("\n!! 变异测试有 %d 项未达标。" % bad)
        return 1
    print("\n[PASS] 变异测试 %d/%d 全部通过：每个已修过的颜色坑都会被门禁拦住。"
          % (len(results), len(CASES)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
