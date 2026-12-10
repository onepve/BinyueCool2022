// 点击到弹窗首帧耗时打点（纯观测，不改变任何界面行为）
//
// 【为什么加】车主反馈点二级菜单/关于弹窗仍有一小段延迟，而现有日志里
// 既没有点击事件、也没有弹窗出现事件，量不出到底慢在哪一步。
// 本模块只做三件事：记住最近一次点击的时刻、在弹窗出现后量首帧、把数字写进助手日志。
// 不改弹窗渲染方式、不加延迟、不改任何业务逻辑。

import { bridge } from '../store';

// 一次点击只归属一个弹窗，超过这个间隔就认为不是本次点击触发的，不上报
const MAX_ATTRIBUTION_MS = 3000;

let lastClickAt = 0;
let lastClickText = '';

if (typeof document !== 'undefined') {
  // 捕获阶段监听：先于业务处理函数拿到点击时刻
  document.addEventListener('click', (e) => {
    lastClickAt = performance.now();
    let text = '';
    try {
      const el = e.target && e.target.closest
        ? e.target.closest('button,[role="button"],a')
        : null;
      if (el) text = (el.textContent || '').trim().replace(/\s+/g, ' ').slice(0, 20);
    } catch (err) {}
    lastClickText = text;
  }, true);
}

/**
 * 弹窗已置为显示时调用：量出「点击 → 弹窗出现 → 首帧 → 画面稳定」三段耗时并写日志
 * @param {string} label 弹窗标题，用于在日志里区分是哪一个
 */
export function markModalShown(label) {
  if (!lastClickAt) return;
  const t0 = lastClickAt;
  lastClickAt = 0;
  const tShown = performance.now();
  if (tShown - t0 > MAX_ATTRIBUTION_MS) return;

  requestAnimationFrame(() => {
    const tFirstFrame = performance.now();
    requestAnimationFrame(() => {
      const tStable = performance.now();
      try {
        bridge.call(
          'logUiTiming',
          String(label || '弹窗'),
          '点击「' + lastClickText + '」 出现 ' + Math.round(tShown - t0) +
          'ms 首帧 ' + Math.round(tFirstFrame - t0) +
          'ms 稳定 ' + Math.round(tStable - t0) + 'ms'
        );
      } catch (err) {}
    });
  });
}
