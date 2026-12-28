#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
发版版本单调性门禁 (Release Version Monotonicity Gate · 防降级)
=====================================================================

背景（2026-11-03 真实事故）：
    已发布正式版 1.8.20 (versionCode 1082099) 后，误打测试版 Tag `beta-v1.8.20.1`，
    按公式算出 versionCode 仅 1082001 < 1082099。车机端判定逻辑为
    `remoteCode > currentCode` 才提示更新，于是点「检查更新」永远提示
    「已是最新」；即便强装也会被 Android 拒绝 (INSTALL_FAILED_VERSION_DOWNGRADE)。
    根因：原 Gate 17 只校验「build.gradle ↔ Tag 公式一致」，却没校验
    「Tag 算出的号 ↔ 线上已发版本」的单调性，降级包一路绿灯发出。

【2026-12-10 车主定案】测试版发版通道已整体删除，本库自用、每次只发正式版。
    本门禁随之由双通道收敛为单通道，只校验正式版：

        候选 versionCode <  线上正式版 → 硬失败（正式版降级，车机收不到更新）；
        候选 versionCode == 线上正式版 → 仅告警放行（同号 re-tag 重发属合法运维场景）；
        候选 versionCode >  线上正式版 → 放行。

    任何 binyue-cool-beta-* / beta-v* / 裸 v* 前缀一律拒收，
    杜绝测试 Tag 与老库（缤越助手）Tag 命名空间串入本库。

设计原则：
    * 纯函数 evaluate() 与网络/IO 解耦，--self-test 可离线证明逻辑正确（含本次事故场景）。
    * 线上元数据拉取 fail-closed：网络异常且无显式豁免时拒绝发版，绝不让门禁被 CDN 抖动绕过。
    * 404（线上尚无元数据，如首次发版）视为「无基线」合法放行，不算网络错误。

用法：
    python3 scripts/check_release_version_gate.py --tag binyue-cool-v1.0.16
    python3 scripts/check_release_version_gate.py --self-test

退出码：0 = 放行；1 = 拦截发版；2 = 无法核验（fail-closed）。
"""

import argparse
import json
import os
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request

REPO_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
R2_BASE = "https://dl.onepve.com/BinyueCool2022/"
OFFICIAL_META = "version.json"
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

# 显式豁免开关：仅在 CDN 确证故障、需紧急发版时人工置 1（默认 fail-closed）
NET_FALLBACK_ENV = "ALLOW_RELEASE_GATE_NET_FALLBACK"


# ----------------------------------------------------------------------
# IPv4-only 猴子补丁：宿主机若有本地 IPv6 但无公网 IPv6 路由，urllib 请求带
# AAAA 记录的域名（dl.onepve.com）会卡死在 IPv6 握手超时 60s（curl 不受影响）。
# ----------------------------------------------------------------------
_orig_getaddrinfo = socket.getaddrinfo


def _ipv4_only_getaddrinfo(*args, **kwargs):
    return [r for r in _orig_getaddrinfo(*args, **kwargs) if r[0] == socket.AF_INET]


socket.getaddrinfo = _ipv4_only_getaddrinfo


# ----------------------------------------------------------------------
# Tag 解析与 versionCode 推导（与 .github/workflows/ci.yml 注入公式 100% 同源）
# 专用版自有产品线从 1.0.0 从头起算
# 公式：(MAJ*100000 + MIN*1000 + PATCH) * 100 + 99 ；只发正式版，序号恒为 99
# 【2026-12-28】修订号位从 2 位放宽到 3 位：1.0.138 的修订号已超过 100，
#   老公式下 1.1.0 算出的号（1010099）反而小于 1.0.138（1013899），会被拦成降级。
# 【2026-12-28 号段规则】版本名三段每段 0~99，满 99 进位：
#   1.1.0 → 1.1.1 → … → 1.1.99 → 1.2.0 → 1.2.1 → … → 1.99.99 → 2.0.0，如此循环。
#   versionCode 仍按 100000/1000 三位号段换算，保证 1.1.0（10100099）大于历史 1.0.138（10013899）。
# ----------------------------------------------------------------------
def derive(tag):
    """从 Tag 名推导 (versionName, versionCode)。非法 Tag 抛 ValueError。"""
    tag = tag.strip()
    if not tag:
        raise ValueError("Tag 名为空")

    if not tag.startswith("binyue-cool-v"):
        if tag.startswith("binyue-cool-beta-"):
            raise ValueError(
                f"测试版发版通道已于 2026-12-10 整体删除，禁止打 {tag} 这类 Tag；"
                f"本库自用、每次只发正式版，请改用 binyue-cool-vX.Y.Z"
            )
        raise ValueError(f"正式版 Tag 必须以 binyue-cool-v 开头（如 binyue-cool-v1.0.16），当前: {tag}")

    ver = tag[len("binyue-cool-v"):]
    parts = ver.split(".")
    if len(parts) != 3:
        raise ValueError(f"正式版 Tag 必须为三段号 binyue-cool-vX.Y.Z（如 binyue-cool-v1.0.16），当前: {tag}")
    try:
        maj, mino, patch = (int(p) for p in parts)
    except ValueError:
        raise ValueError(f"正式版 Tag 号段含非数字: {tag}")
    if maj < 0 or mino < 0 or patch < 0:
        raise ValueError(f"正式版 Tag 号段不能为负: {tag}")
    if maj > 99 or mino > 99 or patch > 99:
        raise ValueError(
            f"版本名每段最多 99（1.1.99 之后要进位成 1.2.0，1.99.99 之后进位成 2.0.0）: {tag}"
        )

    vname = f"{maj}.{mino}.{patch}"
    vcode = (maj * 100000 + mino * 1000 + patch) * 100 + 99
    return vname, vcode


def bump(ver):
    """按号段规则取下一个版本号：1.1.0 → 1.1.1 … 1.1.99 → 1.2.0；次版本满 99 再进位到主版本。"""
    v = ver.strip()
    if v.startswith("binyue-cool-v"):
        v = v[len("binyue-cool-v"):]
    parts = v.split(".")
    if len(parts) != 3 or not all(p.isdigit() for p in parts):
        raise ValueError(f"不是三段正式版号（如 1.1.0）: {ver}")
    maj, mino, patch = (int(p) for p in parts)
    patch += 1
    if patch > 99:
        patch = 0
        mino += 1
        if mino > 99:
            mino = 0
            maj += 1
    return f"{maj}.{mino}.{patch}"


# ----------------------------------------------------------------------
# 纯函数门禁逻辑（可离线单测，与网络解耦）
# ----------------------------------------------------------------------
def evaluate(cand_code, official_code):
    """
    返回 (ok: bool, hard: list[str], warn: list[str])。
      official_code 为线上已发正式版 versionCode，None 表示线上尚无基线。
      ok=False 时必须拦截发版。
    """
    hard, warn = [], []

    if official_code is not None:
        if cand_code < official_code:
            hard.append(
                f"降级拦截：候选 versionCode {cand_code} < 线上正式版 {official_code}"
                f"（车机将判定『已是最新』收不到更新，且 Android 拒绝降级覆盖安装）"
            )
        elif cand_code == official_code:
            warn.append(
                f"候选 versionCode {cand_code} == 线上正式版 {official_code}"
                f"（同号重发，仅 re-tag 场景合法；如为迭代发版请递进号段）"
            )

    return (len(hard) == 0), hard, warn


# ----------------------------------------------------------------------
# 线上元数据拉取（fail-closed）
# ----------------------------------------------------------------------
def fetch_online_code(meta_name, retries=3, timeout=15):
    """
    拉取线上 version.json 的 version_code。
      返回 int（有基线）或 None（404 首次发版，合法无基线）。
      网络/解析异常 → 抛 RuntimeError（由 main 决定 fail-closed）。
    """
    url = f"{R2_BASE}{meta_name}?t={int(time.time())}"
    last_err = None
    for attempt in range(1, retries + 1):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8")
            data = json.loads(raw)
            code = data.get("version_code")
            if code is None:
                raise RuntimeError(f"{meta_name} 缺少 version_code 字段")
            return int(code)
        except urllib.error.HTTPError as e:
            if e.code == 404:
                # 线上尚无元数据（如首次发版）→ 无基线，合法放行
                return None
            last_err = e
        except Exception as e:  # noqa: BLE001 - 网络/JSON 异常统一重试
            last_err = e
        if attempt < retries:
            time.sleep(2 * attempt)  # 退避 2s / 4s
    raise RuntimeError(f"拉取 {meta_name} 失败（已重试 {retries} 次）：{last_err}")


def latest_release_tag():
    """取仓库里最大的正式 Tag（按 versionCode 比，不看字典序）。取不到返回空串。"""
    try:
        out = subprocess.check_output(
            ["git", "-C", REPO_DIR, "tag", "-l", "binyue-cool-v*"], text=True, timeout=15
        )
    except Exception:
        return ""
    best = None
    for t in out.split():
        try:
            _, code = derive(t)
        except ValueError:
            continue
        if best is None or code > best[1]:
            best = (t, code)
    return best[0] if best else ""


def main():
    ap = argparse.ArgumentParser(description="发版版本单调性门禁（防降级 · 仅正式版）")
    ap.add_argument("--tag", help="候选发版 Tag（如 binyue-cool-v1.0.16）")
    ap.add_argument("--self-test", action="store_true", help="离线自测门禁逻辑（含本次事故场景）")
    ap.add_argument(
        "--next", nargs="?", const="AUTO", metavar="当前版本",
        help="按号段规则打印下一个版本号（1.1.0 → 1.1.1 … 1.1.99 → 1.2.0）；不传值则用仓库最新正式 Tag",
    )
    args = ap.parse_args()

    if args.self_test:
        return run_self_test()

    if args.next:
        cur = args.next
        if cur == "AUTO":
            cur = latest_release_tag()
            if not cur:
                print("!! [FAIL] 没找到正式 Tag，请直接传当前版本号，例如 --next 1.1.0")
                return 2
        try:
            nxt = bump(cur)
            nv, nc = derive("binyue-cool-v" + nxt)
        except ValueError as e:
            print(f"!! [FAIL] 取下一版失败：{e}")
            return 1
        print(f"当前 {cur} → 下一个 binyue-cool-v{nxt}（versionName {nv}，versionCode {nc}）")
        return 0

    if not args.tag:
        # 兼容 CI：从 GITHUB_REF 取 Tag
        ref = os.environ.get("GITHUB_REF", "")
        if ref.startswith("refs/tags/"):
            args.tag = ref[len("refs/tags/"):]
    if not args.tag:
        print("!! [FAIL] 未提供 --tag，且 GITHUB_REF 非 Tag 引用，无法核验。")
        return 2

    # 1. 推导候选版本
    try:
        vname, vcode = derive(args.tag)
    except ValueError as e:
        print(f"!! [FAIL] Tag 解析失败：{e}")
        return 1

    print("=" * 60)
    print(">> 发版版本单调性门禁 (Anti-Downgrade · 仅正式版)")
    print("=" * 60)
    print(f"  候选 Tag        : {args.tag}")
    print(f"  候选 versionName: {vname}")
    print(f"  候选 versionCode: {vcode}")

    # 2. 拉取线上基线（fail-closed）
    try:
        official_code = fetch_online_code(OFFICIAL_META)
    except RuntimeError as e:
        allow = os.environ.get(NET_FALLBACK_ENV, "").strip() in ("1", "true", "yes")
        print(f"!! [ERROR] 无法核验线上版本：{e}")
        if allow:
            print(f">> [WARN] 已设置 {NET_FALLBACK_ENV}=1，紧急豁免放行（请人工确认号段递进）。")
            return 0
        print(
            ">> fail-closed：线上基线不可读时拒绝发版，绝不让门禁被 CDN 抖动绕过。\n"
            f"   如确证 CDN 故障需紧急发版，可置环境变量 {NET_FALLBACK_ENV}=1 人工豁免。"
        )
        return 2

    print(f"  线上正式版 code : {official_code if official_code is not None else '（无基线）'}")
    print("-" * 60)

    # 3. 评估
    ok, hard, warn = evaluate(vcode, official_code)
    for w in warn:
        print(f"  [WARN] {w}")
    if ok:
        print("  [PASS] 版本单调性校验通过：候选号不低于线上基线，车机可正常检测更新。")
        print("=" * 60)
        return 0
    for h in hard:
        print(f"  [FAIL] {h}")
    print("-" * 60)
    print(">> 发版已阻断。修复指引：")
    print("   正式版 versionCode 必须严格大于线上正式版；请递进号段后重打 Tag。")
    print("   取号请用：python3 ~/.hermes/skills/onepve/geely-release-ops/scripts/tag_release.py --dry-run")
    print("=" * 60)
    return 1


# ----------------------------------------------------------------------
# 离线自测：用纯函数 evaluate() 复现并证明能抓住本次事故
# ----------------------------------------------------------------------
def run_self_test():
    print("=" * 60)
    print(">> 门禁逻辑离线自测 (--self-test)")
    print("=" * 60)

    # 先验证 derive() 公式与 CI 注入完全同源
    derive_cases = [
        # 新体系：从头起算，1.0.0 正式版 = 10000099（号段 100000/1000 换算）
        ("binyue-cool-v1.0.0", "1.0.0", 10000099),
        ("binyue-cool-v1.0.1", "1.0.1", 10000199),
        ("binyue-cool-v1.0.15", "1.0.15", 10001599),
        ("binyue-cool-v1.0.16", "1.0.16", 10001699),
        ("binyue-cool-v1.1.0", "1.1.0", 10100099),
        ("binyue-cool-v1.1.1", "1.1.1", 10100199),
        ("binyue-cool-v1.1.99", "1.1.99", 10109999),
        ("binyue-cool-v1.2.0", "1.2.0", 10200099),
    ]
    for tag, exp_name, exp_code in derive_cases:
        n, c = derive(tag)
        assert (n, c) == (exp_name, exp_code), f"derive({tag}) 公式漂移: {(n, c)}"
    print(f"  [PASS] derive() 公式与 CI 注入同源（{len(derive_cases)} 例）")

    # 号段规则：每段 0~99，满 99 进位（1.1.0 → 1.1.1 … 1.1.99 → 1.2.0 … 1.99.99 → 2.0.0）
    bump_cases = [
        ("1.1.0", "1.1.1"),
        ("1.1.1", "1.1.2"),
        ("1.1.98", "1.1.99"),
        ("1.1.99", "1.2.0"),
        ("1.2.0", "1.2.1"),
        ("1.2.99", "1.3.0"),
        ("1.99.99", "2.0.0"),
        ("2.0.0", "2.0.1"),
    ]
    for cur, exp in bump_cases:
        got = bump(cur)
        assert got == exp, f"bump({cur}) 期望 {exp} 实际 {got}"
        assert derive("binyue-cool-v" + got)[1] > derive("binyue-cool-v" + cur)[1], f"进位后号没变大: {cur} → {got}"
    print(f"  [PASS] 号段进位规则正确（{len(bump_cases)} 例，含 1.1.99 → 1.2.0 与 1.99.99 → 2.0.0）")

    # 硬约束：测试 Tag 与老库前缀必须被拒，杜绝两库互串与已删通道死灰复燃
    rejected = 0
    for bad in (
        "binyue-cool-beta-v1.0.16.1",  # 本库测试通道，已整体删除
        "beta-v1.8.21.1",              # 老库测试通道前缀
        "v1.8.21",                     # 老库正式版前缀
        "binyue-cool-v1.0.16.1",       # 四段号，非正式版格式
        "binyue-cool-v1.0",            # 两段号
        "binyue-cool-v1.0.x",          # 含非数字
        "binyue-cool-v",               # 空号段
        "binyue-cool-v1.1.100",        # 修订号超过 99，必须先进位成 1.2.0
        "binyue-cool-v1.100.0",        # 次版本超过 99，必须先进位成 2.0.0
        "binyue-cool-v1.0.138",        # 旧号段遗留（历史上发过，但新规则下不再允许）
    ):
        try:
            derive(bad)
        except ValueError:
            print(f"  [PASS] 已拒收: {bad}")
            rejected += 1
        else:
            raise AssertionError(f"非法 Tag {bad} 未被拒收，命名空间未隔离")
    print(f"  [PASS] 非法/已删通道 Tag 全部拒收（{rejected} 例）")

    # evaluate() 场景：(候选code, 线上正式, 期望ok, 备注)
    ARGS_V100 = 10000099
    ARGS_V101 = 10000199
    ARGS_V101B1 = 10000101  # 事故同构：测试序号算出的号
    cases = [
        # ★ 事故同构：号低于线上正式版基线 → 必须拦截（无论当初打的是测试还是正式 Tag）
        (ARGS_V101B1, ARGS_V101, False, "候选号低于线上正式版基线（2026-11-03 事故同构）"),
        (ARGS_V100, ARGS_V101, False, "正式版降级"),
        (ARGS_V100, ARGS_V100, True, "正式版同号 re-tag（告警放行）"),
        (ARGS_V101, ARGS_V100, True, "正式版正常递增"),
        (ARGS_V101, None, True, "首次发版无基线"),
    ]
    for code, off, exp_ok, note in cases:
        ok, hard, warn = evaluate(code, off)
        assert ok == exp_ok, f"场景『{note}』判定错误: 期望 ok={exp_ok}, 实际 ok={ok}, hard={hard}"
        flag = "放行" if ok else "拦截"
        print(f"  [PASS] {flag} · {note} (cand={code}, off={off})")

    total = len(derive_cases) + len(bump_cases) + rejected + len(cases)
    print("-" * 60)
    print(f"  [SUCCESS] 全部 {total} 项自测通过，门禁逻辑正确（含事故复现）。")
    print("=" * 60)
    return 0


if __name__ == "__main__":
    sys.exit(main())
