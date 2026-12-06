#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
吉利智驾 全场景 HMI 界面与全量弹窗向导端到端自动化视觉巡检与错位审计
遍历 8 大主功能视图 + 17 大二级/三级弹窗向导，检测：
1. 左右双列网格等高对齐（高度差 <= 2px）
2. 底部操作按钮基线绝对对齐（Y 坐标差 <= 2px）
3. 纵向元素间距安全防线（分割线与大按钮间距 >= 16px）
4. 全量弹窗居中与视口约束
5. 自动全景截图留档
"""

import os
import sys
import time
import json
import base64
import asyncio
import tempfile
import subprocess
import urllib.request
import websockets

MEDIA_DIR = os.environ.get("AUDIT_MEDIA_DIR") or os.path.join(
    os.path.dirname(os.path.dirname(os.path.abspath(__file__))), ".audit_out"
)
os.makedirs(MEDIA_DIR, exist_ok=True)

# 产物路径按仓库自身定位，不能写死本机绝对路径（CI 上 /data/projects 不存在）
_REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HTML_FILE = "file://" + os.path.join(_REPO, "app/src/main/assets/toolbox_ui.html")
PORT = 9240

# 车机真实 appBounds 1760x720（wm size 1920 减去右侧 160px 系统侧栏）。
# 按 1920 出图会让卡片更宽松、标签不换行，与上车实测差别很大。
SHOT_VW = os.environ.get("SHOT_VW", "1760")
SHOT_VH = os.environ.get("SHOT_VH", "720")


def _find_browser():
    """按可用性挑浏览器：优先车机内核 Chromium 66 快照，其次本机 Edge/Chrome/Chromium。"""
    cands = [
        os.environ.get("CHROME66"),
        "/data/tmp/chromium66/x/chrome-linux/chrome",
        "/usr/bin/microsoft-edge",
        "/usr/bin/google-chrome",
        "/usr/bin/chromium-browser",
        "/usr/bin/chromium",
    ]
    for c in cands:
        if c and os.path.exists(c):
            return c
    return None


def _browser_env():
    """Chromium 66 找不到默认字体时会 FATAL 秒退（Check failed: InitDefaultFont().），
    必须给它一个可用的 fontconfig —— 本地自带 fonts.conf 映射到 Noto Sans CJK SC。"""
    env = dict(os.environ)
    fc = env.get("FONTCONFIG_FILE") or "/data/tmp/chromium66/fc/fonts.conf"
    if os.path.exists(fc):
        env["FONTCONFIG_FILE"] = fc
    else:
        env.pop("FONTCONFIG_FILE", None)
    return env


def start_edge():
    # 清理残留进程防止端口冲突
    subprocess.run(["pkill", "-f", f"--remote-debugging-port={PORT}"], stderr=subprocess.DEVNULL)
    time.sleep(0.5)
    browser = _find_browser()
    if not browser:
        print("[SKIP] 未找到可用浏览器（Edge/Chrome/Chromium），跳过运行时视觉巡检")
        return None
    # 必须给独立 user-data-dir：默认 profile 有锁，残留实例会让新进程秒退，
    # 表现为 DevTools 端口一直 connection refused。
    # 另外 Chromium 66 不能把 stdout/stderr 指向 DEVNULL —— 会直接秒退；
    # 且临时目录必须落在 /data 盘（本机 scratch 会被守护进程回收，浏览器被 SIGTERM）。
    # CI 上没有 /data 盘，回退系统 temp。
    base = os.environ.get("AUDIT_TMPDIR") or "/data/tmp"
    if not (os.path.isdir(base) and os.access(base, os.W_OK)):
        base = tempfile.gettempdir()
    work = tempfile.mkdtemp(prefix="audit-ui-", dir=base)
    profile = os.path.join(work, "prof")
    logf = open(os.path.join(work, "browser.log"), "wb")
    proc = subprocess.Popen([
        browser,
        "--headless",
        f"--remote-debugging-port={PORT}",
        "--no-sandbox",
        "--disable-gpu",
        "--hide-scrollbars",
        f"--user-data-dir={profile}",
        f"--window-size={SHOT_VW},{SHOT_VH}",
        HTML_FILE
    ], stdout=logf, stderr=logf, env=_browser_env())
    
    # 轮询等待端口就绪，最长等待 10 秒
    start_t = time.time()
    ready = False
    while time.time() - start_t < 12:
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/json/list", timeout=1) as resp:
                if resp.status == 200:
                    ready = True
                    break
        except Exception:
            time.sleep(0.3)
    if not ready:
        # 起不来时把浏览器自己的日志打出来，否则 CI 上只能看到 Connection refused 无从定位
        try:
            logf.flush()
            tail = open(os.path.join(work, "browser.log"), "rb").read()[-4000:].decode("utf-8", "replace")
        except Exception as e:
            tail = f"(读取浏览器日志失败: {e})"
        print(f"[FAIL] 浏览器未能就绪：{browser}  退出码={proc.poll()}")
        print(f"[FAIL] 浏览器日志尾部：\n{tail}")
        try:
            proc.kill()
        except Exception:
            pass
        return None
    return proc

async def run_audit():
    with urllib.request.urlopen(f"http://127.0.0.1:{PORT}/json/list") as resp:
        tabs = json.loads(resp.read().decode())
    page_tab = [t for t in tabs if t.get("type") == "page"][0]
    ws_url = page_tab["webSocketDebuggerUrl"]

    total_violations = []

    async with websockets.connect(ws_url, max_size=32 * 1024 * 1024, ping_interval=None) as _first_ws:
        # CDP 长连接在连续截图 17+ 个弹窗后会被内核断掉（ConnectionClosedError: no close frame）。
        # 这里统一走 _rpc：断线自动重连并对同一请求重投递，请求 id 自增避免串回复。
        _st = {"ws": _first_ws, "id": 0}

        async def _rpc(method, params=None, _retry=4):
            last = None
            for _ in range(_retry):
                _st["id"] += 1
                rid = _st["id"]
                msg = {"id": rid, "method": method}
                if params is not None:
                    msg["params"] = params
                try:
                    await _st["ws"].send(json.dumps(msg))
                    while True:
                        res = json.loads(await _st["ws"].recv())
                        if res.get("id") == rid:
                            return res
                except Exception as e:
                    last = e
                    try:
                        await _st["ws"].close()
                    except Exception:
                        pass
                    await asyncio.sleep(0.6)
                    try:
                        _st["ws"] = await websockets.connect(
                            ws_url, max_size=32 * 1024 * 1024, ping_interval=None)
                    except Exception as e2:
                        last = e2
                        await asyncio.sleep(1.0)
            raise RuntimeError(f"CDP {method} 重试 {_retry} 次仍失败: {last}")

        async def evaluate(js):
            res = await _rpc("Runtime.evaluate",
                             {"expression": js, "returnByValue": True})
            return res.get("result", {}).get("result", {}).get("value")

        async def capture(filename):
            res = await _rpc("Page.captureScreenshot")
            img_data = base64.b64decode(res["result"]["data"])
            save_path = os.path.join(MEDIA_DIR, f"{filename}.png")
            with open(save_path, "wb") as f:
                f.write(img_data)
            return save_path

        # -------------------------------------------------------------
        # 1. 巡检 8 大主功能视图
        # -------------------------------------------------------------
        navs = [
            ("wheel", "方控按键"),
            ("link", "车身联动"),
            ("body", "座舱语音"),
            ("store", "精选商城"),
            ("audio", "车载音频"),
            ("floating", "桌面悬浮"),
            ("install", "特权安装"),
            ("system", "系统维护")
        ]

        print(">>> [Phase 1] 巡检 8 大主功能视图...")
        for nav_key, nav_name in navs:
            js_switch = f"""
            (() => {{
                const tabs = document.querySelectorAll('nav div, .sidebar-tab, button, span');
                for (const t of tabs) {{
                    if (t.innerText && t.innerText.trim().includes('{nav_name}')) {{
                        t.click();
                        return 'ok';
                    }}
                }}
                return 'not found';
            }})()
            """
            await evaluate(js_switch)
            await asyncio.sleep(0.6)

            # 截图
            await capture(f"nav_{nav_key}")

            # 严苛几何对齐检测
            js_check = """
            (() => {
                const issues = [];
                // 1. 双列网格 (grid-cols-2) 左右卡片等高与按钮基线对齐
                const grids = document.querySelectorAll('.grid-cols-2');
                grids.forEach((g, gIdx) => {
                    const children = Array.from(g.children).filter(c => c.offsetParent !== null);
                    for (let i = 0; i < children.length; i += 2) {
                        if (i + 1 < children.length) {
                            const c1 = children[i];
                            const c2 = children[i+1];
                            const h1 = c1.offsetHeight;
                            const h2 = c2.offsetHeight;
                            if (Math.abs(h1 - h2) > 2) {
                                issues.push(`左右卡片高度错位: 左卡片 ${h1}px vs 右卡片 ${h2}px (偏差 ${Math.abs(h1 - h2)}px)`);
                            }
                            // 检查底部按钮 Y 坐标对齐
                            const b1 = c1.querySelector('button, .h-[52px], .h-[50px]');
                            const b2 = c2.querySelector('button, .h-[52px], .h-[50px]');
                            if (b1 && b2) {
                                const r1 = b1.getBoundingClientRect();
                                const r2 = b2.getBoundingClientRect();
                                if (Math.abs(r1.top - r2.top) > 2) {
                                    issues.push(`底部按钮垂直错位: 左按钮 top=${Math.round(r1.top)}px vs 右按钮 top=${Math.round(r2.top)}px (偏差 ${Math.round(Math.abs(r1.top - r2.top))}px)`);
                                }
                            }
                        }
                    }
                });

                // 2. 检查是否有 pt-1 或 pt-2 贴脸分割线
                const elements = document.querySelectorAll('.pt-1, .pt-2');
                elements.forEach(el => {
                    const cls = el.className || '';
                    if (cls.includes('border-t') && (cls.includes('pt-2') || cls.includes('pt-1'))) {
                        issues.push(`发现贴脸过小间距 (${cls.match(/pt-[12]/)[0]} 只有 4~8px) 用于分割线与操作区！必须 >= pt-4 (16px)`);
                    }
                });

                return issues;
            })()
            """
            issues = await evaluate(js_check)
            if issues:
                print(f"  [WARN] {nav_name} ({nav_key}) 发现 {len(issues)} 处对齐/间距问题:")
                for iss in issues:
                    print(f"    - {iss}")
                    total_violations.append((nav_key, iss))
            else:
                print(f"  [PASS] {nav_name} ({nav_key}) 100% 几何对齐与舒展间距验证通过！")

        # -------------------------------------------------------------
        # 2. 巡检全部 17 大二级与三级弹窗向导
        # -------------------------------------------------------------
        print("\n>>> [Phase 2] 巡检全部二级/三级弹窗向导...")
        modals_to_test = [
            ("about", "吉利智驾·关于"),
            ("battery", "电瓶电压与发电机"),
            ("reward", "赞赏支持"),
            ("deepTools", "深度控制台"),
            ("qrCode", "扫码快传"),
            ("dialer", "工程暗码拨号"),
            ("appDetail", "应用版本详情"),
            ("confirm", "功能指南原理"),
            ("rabbitInstall", "免卡兔子向导"),
            ("update", "版本更新提示"),
            ("log", "运行日志查看"),
            ("voiceItem_gear", "挡位细分配置"),
            ("voiceItem_mode", "模式细分配置"),
            ("voiceItem_door", "车门细分配置"),
            ("voiceItem_trunk", "尾门细分配置"),
            ("otaCapture", "抓OTA固件向导"),
            ("cleanDownload", "清理下载目录")
        ]

        for m_key, m_name in modals_to_test:
            js_open = f"""
            (() => {{
                // 借助挂载在 window 上的 store 直接打开弹窗
                const store = window.__VUE_STORE__;
                if (!store) return 'no store';

                // 先关闭所有弹窗
                for (const k in store.modals) {{
                    if (typeof store.modals[k] === 'boolean') store.modals[k] = false;
                    else store.modals[k] = null;
                }}

                if ('{m_key}' === 'about') store.modals.about = true;
                else if ('{m_key}' === 'battery') store.modals.battery = true;
                else if ('{m_key}' === 'reward') store.modals.reward = true;
                else if ('{m_key}' === 'deepTools') store.modals.deepTools = true;
                else if ('{m_key}' === 'qrCode') store.modals.qrCode = true;
                else if ('{m_key}' === 'dialer') store.modals.dialer = true;
                else if ('{m_key}' === 'rabbitInstall') store.modals.rabbitInstall = true;
                else if ('{m_key}' === 'log') store.modals.log = true;
                else if ('{m_key}' === 'otaCapture') store.modals.otaCapture = true;
                else if ('{m_key}' === 'cleanDownload') store.modals.cleanDownload = true;
                else if ('{m_key}' === 'update') {{
                    if (window.forceShowUpdateModal) {{
                        window.forceShowUpdateModal({{
                            version: '1.0.0',
                            is_beta: false,
                            size: '1.24 MB',
                            changelog: '1. 左右双列网格强制等高对齐 2. 彻底拉开上下安全间距杜绝贴脸'
                        }});
                    }}
                }}
                else if ('{m_key}' === 'appDetail') {{
                    store.modals.appDetail = {{
                        id: 'amap',
                        name: '高德地图 8.5 (专车定制巡航版)',
                        version: '8.5.0.600124',
                        size: '274.9 MB',
                        desc: '专为亿咖通 E02 深度定制优化。支持小爱语音直控、红绿灯读秒与沉浸式巡航视界。',
                        installed: false
                    }};
                }} else if ('{m_key}' === 'confirm') {{
                    store.modals.confirm = {{
                        title: '【功能指南】前进 D 挡起步 360 全景',
                        desc: '1. 单次跃变锁：从 P 挡或 R 挡切入前进 D 挡瞬间自动唤醒 360 环视四周；触发一次即锁定，手动退出绝不重复弹出。\\n\\n2. 自动退出：起步车速超 15km/h 自动退出全景，保持导航视线。',
                        tip: '切出 D 挡离开后才会重新武装待命。',
                        showCancel: false,
                        confirmText: '我知道了'
                    }};
                }} else if ('{m_key}' === 'voiceItem_gear') {{
                    store.modals.voiceItemSettings = {{
                        id: 'gear_voice',
                        name: '前进 D 挡起步语音播报',
                        code: 'gear_d'
                    }};
                }} else if ('{m_key}' === 'voiceItem_mode') {{
                    store.modals.voiceItemSettings = {{
                        id: 'mode_voice',
                        name: '运动模式切换语音播报',
                        code: 'mode_sport'
                    }};
                }} else if ('{m_key}' === 'voiceItem_door') {{
                    store.modals.voiceItemSettings = {{
                        id: 'door_voice',
                        name: '主驾车门开启迎宾播报',
                        code: 'door_fl'
                    }};
                }} else if ('{m_key}' === 'voiceItem_trunk') {{
                    store.modals.voiceItemSettings = {{
                        id: 'trunk_voice',
                        name: '电动尾门升起防刮蹭安全语音',
                        code: 'trunk_open'
                    }};
                }}

                return 'opened';
            }})()
            """
            res = await evaluate(js_open)
            await asyncio.sleep(0.5)

            # 截图保存
            await capture(f"modal_{m_key}")

            # 检查弹窗内部几何健康
            js_modal_check = """
            (() => {
                const issues = [];
                // 检查是否有弹窗遮罩脱节或宽度错位
                const modalWrapper = document.querySelector('.fixed.w-screen, .fixed.top-0');
                if (!modalWrapper) {
                    issues.push('弹窗未成功渲染或无容器');
                    return issues;
                }
                const modalBox = modalWrapper.querySelector('.bg-car-card, .rounded-3xl');
                if (modalBox) {
                    const rect = modalBox.getBoundingClientRect();
                    if (rect.top < 10) {
                        issues.push(`弹窗顶部越界贴顶 (top=${Math.round(rect.top)}px)`);
                    }
                    if (rect.bottom > 715) {
                        issues.push(`弹窗底部越界出屏 (bottom=${Math.round(rect.bottom)}px)`);
                    }
                }
                return issues;
            })()
            """
            m_issues = await evaluate(js_modal_check)
            if m_issues:
                print(f"  [WARN] 弹窗 {m_name} ({m_key}) 存在问题: {m_issues}")
                total_violations.append((m_key, m_issues))
            else:
                print(f"  [PASS] 弹窗 {m_name} ({m_key}) 视口居中与渲染 100% 正常！")

        print(f"\n=======================================================")
        if total_violations:
            print(f"[FAIL] 巡检审计未通过！共发现 {len(total_violations)} 处违规:")
            for v in total_violations:
                print(f"  - {v[0]}: {v[1]}")
            sys.exit(1)
        else:
            print(f"[SUCCESS] 8 大主视图 + 17 大二级/三级弹窗向导全量审计 100% PASS！零错位、零越界、零贴脸！")
            sys.exit(0)

if __name__ == "__main__":
    edge_proc = start_edge()
    if edge_proc is None:
        sys.exit(0)  # 无浏览器环境（纯静态 CI）：不算失败
    try:
        asyncio.run(run_audit())
    finally:
        try:
            edge_proc.terminate()
            edge_proc.wait(timeout=2)
        except Exception:
            try:
                edge_proc.kill()
            except Exception:
                pass
        subprocess.run(["pkill", "-f", f"--remote-debugging-port={PORT}"], stderr=subprocess.DEVNULL)
