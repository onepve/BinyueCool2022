import { store, bridge, showToast, openModal } from '../store';

// 方控按键手势映射共享逻辑（WheelView 与 WheelGestureCard 共用，单一真源）
// 专用版固定为缤越 COOL 平台（原厂支持 VR 360 循环态退出）
function isBinyueCoolModel() {
  return true;
}

// 动作统一定义表：下拉选择器、名称展示、切歌键三方共用，杜绝手写数组顺序混乱
const ACTION_DEFS = {
  default: { name: '保持原厂默认', sub: '不拦截原厂动作' },
  next_track: { name: '下一曲', sub: '切歌 (官方调度)' },
  prev_track: { name: '上一曲', sub: '切歌 (官方调度)' },
  open_navi: { name: '打开高德地图', sub: '一键秒切导航' },
  open_media_source: { name: '唤起当前音乐', sub: '切出正在播放的App' },
  open_360: { name: '360 全景', sub: '一键秒开全景影像' },
  play_pause: { name: '播放 / 暂停', sub: '媒体暂停或继续' },
  mute_toggle: { name: '静音切换', sub: '音乐声道静音/恢复' },
  screen_off: { name: '息屏屏保', sub: '唤起内部息屏屏保' }
};

// 各键下拉选项（统一顺序：原厂/切歌 → 高德 → 360 → 播放暂停 → 静音 → 息屏，彻底消除顺序不一致）
function getActionOptions(keyName) {
  const isCool = isBinyueCoolModel();
  const open360Def = {
    name: '360 全景',
    sub: isCool ? '未开则开·已开则退' : '一键秒开全景影像'
  };

  const tail = [
    { action: 'open_navi', ...ACTION_DEFS.open_navi },
    { action: 'open_media_source', ...ACTION_DEFS.open_media_source },
    { action: 'open_360', ...open360Def },
    { action: 'play_pause', ...ACTION_DEFS.play_pause },
    { action: 'mute_toggle', ...ACTION_DEFS.mute_toggle },
    { action: 'screen_off', ...ACTION_DEFS.screen_off }
  ];
  if (keyName === 'next') {
    return [
      { action: 'default', ...ACTION_DEFS.default },
      { action: 'next_track', ...ACTION_DEFS.next_track },
      ...tail
    ];
  }
  if (keyName === 'prev') {
    return [
      { action: 'default', ...ACTION_DEFS.default },
      { action: 'prev_track', ...ACTION_DEFS.prev_track },
      ...tail
    ];
  }
  return [{ action: 'default', ...ACTION_DEFS.default }, ...tail];
}

export function useWheelGesture() {
  // 【2026-12-10】方控只保留单击：原「双击 / 长按」手势选项随 11 连击隐藏入口一并删除
  //（底层从未实现双击/长按判定，按键按下即执行单击动作，界面配了也不会生效）。

  function isCustomApp(actionVal) {
    return typeof actionVal === 'string' && actionVal.startsWith('app:');
  }

  function getCustomAppName(target) {
    return localStorage.getItem(`wheel_action_${target}_app_name`) || '';
  }

  function openAppSelectModal(target) {
    openModal('appSelect', { keyTarget: target });
  }

  function getActionName(act) {
    const map = {
      default: '原厂默认',
      open_media_source: '唤起当前音乐',
      open_360: '360 全景',
      open_navi: '高德地图',
      play_pause: '播放/暂停',
      next_track: '下一曲',
      prev_track: '上一曲',
      mute_toggle: '静音切换',
      screen_off: '息屏屏保'
    };
    if (isCustomApp(act)) return '自定义App';
    return map[act] || act;
  }

  function getGestureAction(key, gesture) {
    const pKey = `wheel_action_${key}_${gesture}`;
    if (store.vehicleAuto[pKey]) return store.vehicleAuto[pKey];
    if (gesture === 'single') {
      if (store.vehicleAuto[`wheel_action_${key}`]) return store.vehicleAuto[`wheel_action_${key}`];
      if (key === 'mode') return 'open_360';
      if (key === 'custom') return 'default';
      if (key === 'ok') return 'play_pause';
      if (key === 'next') return 'next_track';
      if (key === 'prev') return 'prev_track';
    }
    return 'default';
  }

  function setGestureAction(key, gesture, act) {
    const pKey = `wheel_action_${key}_${gesture}`;
    store.vehicleAuto[pKey] = act;
    if (gesture === 'single') {
      store.vehicleAuto[`wheel_action_${key}`] = act;
    }
    bridge.call('setWheelGestureAction', key, gesture, act);
    showToast(`已映射 [单击] -> ${getActionName(act)}`);
  }

  return {
    isCustomApp,
    getCustomAppName,
    openAppSelectModal,
    getActionName,
    getGestureAction,
    setGestureAction,
    getActionOptions,
    ACTION_DEFS
  };
}
