// ============================================================================
// useConfigModal — 车辆自动化配置共用逻辑
// 抽取自原先四份 100% 克隆的 script 段：开关切换 / 语音试听 / 直设参数。
// 那四个二级配置弹窗自 1.0.19 起已无打开入口并整体删除，现在只剩 BodyView.vue 一处调用。
// ============================================================================
import { store, bridge, showToast } from '../store';

export function useConfigModal() {

  /**
   * 布尔开关切换：同步 store + 通知原生 + toast 反馈。
   * 原生返回 false（写 prefs 失败）时把开关拨回原值并报错，
   * 否则车主看到「已开启」但重启车机后又变回去。
   */
  function toggleSetting(key) {
    const prev = store.vehicleAuto[key];
    const next = !prev;
    store.vehicleAuto[key] = next;
    const ok = bridge.call('setVehicleAutomationSetting', key, next);
    if (ok !== true) {
      store.vehicleAuto[key] = prev;
      showToast('设置保存失败，请重试', 'error');
      return false;
    }
    showToast('设置已更新: ' + (next ? '已开启' : '已关闭'));
    return true;
  }

  /**
   * 非布尔参数直设（如车门语音模式），toast 文案由调用方给定。
   * 原生写失败时回滚 store 并报错，不报成功。
   */
  function setSetting(key, value, toast) {
    const prev = store.vehicleAuto[key];
    store.vehicleAuto[key] = value;
    const ok = bridge.call('setVehicleAutomationSetting', key, value);
    if (ok !== true) {
      store.vehicleAuto[key] = prev;
      showToast('设置保存失败，请重试', 'error');
      return false;
    }
    if (toast) showToast(toast);
    return true;
  }

  /** 按语音类型播一遍该声效的音频。
   *  独立试听按钮已删除：现在由「打开功能开关」「切换输出通道」「切换车门播报方式」自动触发。 */
  function testVoice(type) {
    bridge.call('testVehicleVoice', type);
  }

  return { toggleSetting, setSetting, testVoice };
}
