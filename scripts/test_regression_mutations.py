#!/usr/bin/env python3
"""Mutation coverage: each source contract must reject a removed repair."""
from pathlib import Path
import json
from check_recent_regressions import CONTRACTS, JAVA, clean, evaluate, load, region

root=Path(__file__).resolve().parents[1]
files=load(root)
failures=evaluate(files)
if failures:
    raise AssertionError('Baseline failed: '+str(failures))
results=[]
for ident,path,marker,required,forbidden in CONTRACTS:
    # 纯禁止型契约（无必选项）无法用「清空方法体」验证：
    # 通用变异注入的 poison 不构成该契约的违规，会被误判为逃逸。
    # 这类契约由下方专用变异逐条覆盖。
    if not required:
        continue
    mutated=dict(files)
    src=clean(files[path])
    start=src.index(marker)
    opening=src.index('{',start)
    body=region(src,marker)
    poison=''
    if not required:
        poison='lastPowerMode = 0;'
    mutated[path]=src[:opening+1]+poison+src[opening+1+len(body):]
    caught=ident in evaluate(mutated)
    results.append({'id':ident,'caught':caught})
for path in ('web/src/App.vue','app/src/main/assets/toolbox_ui.html'):
    mutated=dict(files);mutated[path]='<style>button {color:white}</style>'
    results.append({'id':'button-focus:'+path,'caught':'button-focus:'+path in evaluate(mutated)})
# 纯禁止型契约专用变异：把被禁止的那行改回去，必须被拦下。
# 通用循环对无必选项的契约无法验证（清空方法体不构成违规），故在此逐条覆盖。
# 1) screen-no-reset：息屏分支里回退掉「不改电源模式/不重置/不播报」的铁律
_m=dict(files)
_svc=clean(files[JAVA+'services/VehicleAutomationService.java'])
_anchor='voiceMasterSwitch = prefs.getBoolean("voice_master_switch", true);'
assert _anchor in _svc, '变异锚点缺失'
_m[JAVA+'services/VehicleAutomationService.java']=_svc.replace(
    _anchor,
    'if (lastPowerMode < 0) lastPowerMode = 1;\n        '+_anchor, 1)
results.append({'id':'no-fake-power-on-boot',
                'caught':'no-fake-power-on-boot' in evaluate(_m)})
# 2) screen-no-reset：把息屏分支改成会重置状态机并播报
_m2=dict(files)
_src2=clean(files[JAVA+'services/VehicleAutomationService.java'])
_s2=_src2.index('else if (screenOff)')
_o2=_src2.index('{',_s2)
_m2[JAVA+'services/VehicleAutomationService.java']=(
    _src2[:_o2+1]+'\n            lastPowerMode = 0; resetAllStateMachines(); voicePlayer.play("x");\n'
    +_src2[_o2+1:])
results.append({'id':'screen-no-reset',
                'caught':'screen-no-reset' in evaluate(_m2)})
# 换肤/切页签流畅度：把三条修复分别回退，必须被拦下
# 亮度调节已彻底拔除：把三种回归写法分别塞回去，必须全部被拦下
_m=dict(files); _m['web/src/theme/themes.js']=files['web/src/theme/themes.js'].replace(
    'function loadSaved()','function loadSaved(){document.documentElement.style.filter="brightness(0.88)";')
results.append({'id':'theme-root-filter-banned','caught':'theme-root-filter-banned' in evaluate(_m)})
_m=dict(files); _m['web/src/theme/themes.js']=files['web/src/theme/themes.js'].replace(
    'function loadSaved()','function applyDim(b){return b;}\nfunction loadSaved()')
results.append({'id':'theme-dim-layer-banned','caught':'theme-dim-layer-banned' in evaluate(_m)})
_m=dict(files); _m['web/src/theme/themes.js']=files['web/src/theme/themes.js'].replace(
    'function loadSaved()','export function getDayBrightness(){return 1.0;}\nfunction loadSaved()')
results.append({'id':'theme-brightness-api-banned','caught':'theme-brightness-api-banned' in evaluate(_m)})
_m=dict(files); _m['web/src/components/ThemeV2Panel.vue']=files['web/src/components/ThemeV2Panel.vue'].replace(
    'function onSetMode(m)','function stepBrightness(d){return d;}\nfunction onSetMode(m)')
results.append({'id':'theme-brightness-ui-banned','caught':'theme-brightness-ui-banned' in evaluate(_m)})
# 弹窗动画已彻底拔除：把两种回归写法塞回去，必须都被拦下
_m=dict(files); _m['web/src/components/modals/ModalWrapper.vue']=files['web/src/components/modals/ModalWrapper.vue'].replace(
    '<style scoped>','<style scoped>\n@keyframes modalCardIn{from{opacity:0}}')
results.append({'id':'modal-transition-banned','caught':'modal-transition-banned' in evaluate(_m)})
_m=dict(files); _m['web/src/components/modals/ModalWrapper.vue']=files['web/src/components/modals/ModalWrapper.vue'].replace(
    '<Teleport to="body">','<Teleport to="body"><transition name="x">')
results.append({'id':'modal-transition-wrapper-banned','caught':'modal-transition-wrapper-banned' in evaluate(_m)})
# 全项目白板化：往任意界面塞回 transition-all / transition-colors / <transition> 都要被拦下
for _rel in ('web/src/views/BodyView.vue', 'web/src/components/modals/AboutModal.vue'):
    # 注入必须留空格，否则拼成 transition-allflex，正则词边界失效、变异误逃
    _m=dict(files); _m[_rel]=files[_rel].replace('class="', 'class=" transition-all ', 1)
    results.append({'id':'ui-transition-banned:'+_rel,
                    'caught':any(f.startswith('ui-transition-banned:'+_rel) for f in evaluate(_m))})
_m=dict(files); _m['web/src/components/modals/AboutModal.vue']=files['web/src/components/modals/AboutModal.vue'].replace(
    '<div ', '<transition name="x"><div ', 1)
results.append({'id':'ui-transition-wrapper-banned','caught':any('ui-transition-wrapper-banned' in f for f in evaluate(_m))})
_m=dict(files)
_src=files['web/src/theme/themes.js'].replace('NO_TRANSITION_CLASS','NOOP_CLASS').replace('tb-no-transition','tb-gone')
_m['web/src/theme/themes.js']=_src
results.append({'id':'theme-switch-no-transition-gate-missing','caught':'theme-switch-no-transition-gate-missing' in evaluate(_m)})
_m=dict(files); _m['web/src/App.vue']=files['web/src/App.vue'].replace('.tb-no-transition','.tb-removed-gate')
results.append({'id':'theme-switch-no-transition-css-missing','caught':'theme-switch-no-transition-css-missing' in evaluate(_m)})
_m=dict(files); _m['web/src/components/SubTabs.vue']=files['web/src/components/SubTabs.vue'].replace('suppressTransitionsBriefly','voidFn')
results.append({'id':'subtabs-no-transition-gate-missing','caught':'subtabs-no-transition-gate-missing' in evaluate(_m)})
# 【2026-12-07】日志分类收敛后「启动耗时」已归入「电源与系统」，锚点改为只动正文「段2」，
# 与分类名解耦，确保该变异仍能被门禁咬住（否则门禁静默失效）
_m=dict(files); _m[JAVA+'MainActivity.java']=files[JAVA+'MainActivity.java'].replace('段2 启动画面与主题应用','seg2 启动画面与主题应用')
results.append({'id':'boot-segment-timing-missing:段2','caught':'boot-segment-timing-missing:段2' in evaluate(_m)})

mutated=dict(files);mutated[JAVA+'utils/AppLogger.java']=files[JAVA+'utils/AppLogger.java'].replace('lastLogTime.clear();','')
results.append({'id':'log-dedup-bounded','caught':'log-dedup-bounded' in evaluate(mutated)})
mutated=dict(files);mutated[JAVA+'utils/CarGearHALMonitor.java']='class CarGearHALMonitor {}'
results.append({'id':'retired-hal-listeners','caught':'retired-hal-listeners' in evaluate(mutated)})
# 方向盘未回正 / EPB 未拉起提醒已整体删除：任何形式复活 (Java 或前端) 必须被拦截
mutated=dict(files);mutated[JAVA+'utils/SafetySensorStateMachine.java']='class SafetySensorStateMachine {}'
results.append({'id':'retired-safety-guard-card/java','caught':'retired-safety-guard-card' in evaluate(mutated)})
mutated=dict(files);mutated['web/src/components/SafetyGuardVoiceSection.vue']='<template><div>voice_enable_steer_angle_guard</div></template>'
results.append({'id':'retired-safety-guard-card/web','caught':'retired-safety-guard-card' in evaluate(mutated)})
# 卡兔子主题按钮：仅需受「专家模式」约束，不再限制应用类型（用户知晓风险，自主选包）
mutated=dict(files);mutated['web/src/components/modals/AppDetailModal.vue']=files['web/src/components/modals/AppDetailModal.vue'] + '\nconst canUseRabbitTheme = true;\n'
results.append({'id':'rabbit-theme-no-store-bypass','caught':'rabbit-theme-no-store-bypass' in evaluate(mutated)})
# 发布说明：回退成硬编码固定文案必须被拦截
mutated=dict(files);mutated['scripts/publish_r2.py']=files['scripts/publish_r2.py'].replace('build_changelog(','hardcoded_changelog(')
results.append({'id':'changelog-from-vcs','caught':'changelog-from-vcs' in evaluate(mutated)})
mutated=dict(files)
mutated['scripts/publish_r2.py']=files['scripts/publish_r2.py']+'\nHARDCODED = "【正式版 v1.7.26】"\n'
results.append({'id':'changelog-no-hardcoded-version','caught':'changelog-no-hardcoded-version' in evaluate(mutated)})
mutated=dict(files);mutated['scripts/changelog_builder.py']=files['scripts/changelog_builder.py'].replace('display_version(tag_name)','tag_name')
results.append({'id':'changelog-chinese-version-header','caught':'changelog-chinese-version-header' in evaluate(mutated)})
mutated=dict(files);mutated['scripts/changelog_builder.py']=files['scripts/changelog_builder.py'].replace('def read_override(','def read_override_removed(')
results.append({'id':'changelog-builder-contract','caught':'changelog-builder-contract' in evaluate(mutated)})
mutated=dict(files);mutated['app/src/main/assets/mobile_web.html']=files['app/src/main/assets/mobile_web.html'].replace('id="file-input"', 'id="file-input" accept=".apk"')
results.append({'id':'mobile-web-unrestricted-transfer','caught':'mobile-web-unrestricted-transfer' in evaluate(mutated)})
mutated=dict(files);mutated['app/src/main/assets/mobile_web.html']=files['app/src/main/assets/mobile_web.html'].replace('retry < 3', 'retry < 0')
results.append({'id':'mobile-web-transfer-reliability','caught':'mobile-web-transfer-reliability' in evaluate(mutated)})
# CI 商店外链探测解耦：回退为无条件必跑或阻断 CI 必须被拦截
mutated=dict(files);mutated['scripts/ci_health_check.py']=files['scripts/ci_health_check.py'].replace('CHECK_STORE_ASSETS', 'CHECK_STORE_REMOVED')
results.append({'id':'ci-store-probe-decoupled','caught':'ci-store-probe-decoupled' in evaluate(mutated)})
mutated=dict(files);mutated['scripts/ci_health_check.py']=files['scripts/ci_health_check.py'].replace(
    'print(f"  [WARN] {len(failures)} asset links had issues during verification (non-blocking).")',
    'failures.append((url, str(err)))\n    if failures:\n        passed = False'
)
results.append({'id':'ci-store-probe-non-blocking','caught':'ci-store-probe-non-blocking' in evaluate(mutated)})

# 11 连击隐藏入口与方控双击/长按、屏保测试按钮均已被车主定案删除：把任一处改回去必须被拦下。
_m=dict(files); _m['web/src/components/modals/AboutModal.vue']=files['web/src/components/modals/AboutModal.vue'].replace(
 'const displayVersion = computed(',
 'function handleVersionClick(){ localStorage.setItem("geely_tester_unlocked","true"); }\nconst displayVersion = computed(',1)
results.append({'id':'about-hidden-unlock-removed',
                'caught':any(f.startswith('about-hidden-unlock-removed') for f in evaluate(_m))})
_m=dict(files); _m['web/src/composables/useWheelGesture.js']=files['web/src/composables/useWheelGesture.js'].replace(
 'function isCustomApp(',
 "const gestureList = [{id:'single'},{id:'double'},{id:'long'}];\nfunction isCustomApp(",1)
results.append({'id':'wheel-gesture-single-only',
                'caught':any(f.startswith('wheel-gesture-single-only') for f in evaluate(_m))})
_m=dict(files); _m['web/src/views/FloatingView.vue']=files['web/src/views/FloatingView.vue'].replace(
 'grid-cols-3">','grid-cols-3"><button><span>屏保测试</span></button>',1)
results.append({'id':'screensaver-test-button-removed',
                'caught':'screensaver-test-button-removed' in evaluate(_m)})
print(json.dumps(results,ensure_ascii=False,indent=2))
assert all(r['caught'] for r in results), 'Some mutations escaped'
print(f'PASS {len(results)}/{len(results)} targeted mutations rejected')
