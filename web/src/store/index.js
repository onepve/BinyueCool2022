import { reactive } from 'vue';
import { syncOilPrices } from '../utils/oilPriceData';

// 安全调用 JSBridge
export const bridge = {
  call(method, ...args) {
    if (window.ToolboxBridge && typeof window.ToolboxBridge[method] === 'function') {
      try {
        return window.ToolboxBridge[method](...args);
      } catch (e) {
        console.error(`JSBridge ${method} error:`, e);
      }
    } else {
      console.warn(`ToolboxBridge.${method} not found in this environment.`);
    }
    return null;
  }
};

export function normalizeNav(id) {
  if (!id) return 'link';
  if (id === 'wheel') return 'link';
  if (id === 'audio') return 'body';
  if (id === 'install') return 'store';
  if (id === 'floating') return 'system';
  const validNavs = ['link', 'body', 'fuel', 'store', 'system'];
  return validNavs.includes(id) ? id : 'link';
}

function getInitialStartupNav() {
  try {
    const nativeVal = bridge.call('getStartupNav');
    if (nativeVal && typeof nativeVal === 'string' && nativeVal.trim()) {
      return nativeVal.trim();
    }
  } catch (e) {}
  try {
    const lsVal = localStorage.getItem('geely_startup_nav');
    if (lsVal) return lsVal;
  } catch (e) {}
  return 'link';
}

function getInitialLastActiveNav() {
  try {
    const nativeVal = bridge.call('getLastActiveNav');
    if (nativeVal && typeof nativeVal === 'string' && nativeVal.trim()) {
      return nativeVal.trim();
    }
  } catch (e) {}
  try {
    const lsVal = localStorage.getItem('geely_last_active_nav');
    if (lsVal) return lsVal;
  } catch (e) {}
  return 'link';
}

function getInitialCapsuleVisibility() {
  const defaults = {
    oilPrice: true,
    secretCode: true,
    whitelist: true,
    ip: true
  };
  try {
    const raw = localStorage.getItem('geely_capsule_visibility');
    if (raw) {
      const parsed = JSON.parse(raw);
      if (parsed && typeof parsed === 'object') {
        const merged = Object.assign(defaults, parsed);
        delete merged.store;
        return merged;
      }
    }
  } catch (e) {}
  return defaults;
}

// 全局响应式状态
export const store = reactive({
  capsuleVisibility: getInitialCapsuleVisibility(),
  currentNav: (() => {
    const startup = getInitialStartupNav();
    if (startup === 'remember') {
      const last = getInitialLastActiveNav();
      return normalizeNav(last);
    }
    return normalizeNav(startup);
  })(),
  // 应用生态二级分段当前 Tab（store/channels），供顶栏胶囊跳转定位使用
  installTab: 'store',
  // 白名单面板聚焦信号（时间戳），变化时安装页高亮该面板
  focusWhitelistPanel: 0,
  isNight: true,
  // 液态玻璃主题：6 套配色，mode=auto(跟随时间)/day/night
  theme: {
    palette: 'sky_ocean',
    mode: 'night'
  },
  toast: { show: false, msg: '', kind: 'info' },
  rabbitProgress: {
    show: false,
    mode: 'export',       // 'inject' | 'export'
    step: 0,              // 0..4
    stepMsg: '',
    progress: 0,          // 0..100
    done: false,
    error: false,
    errorMsg: '',
    apkLabel: '',
    apkPkg: '',
    nameMode: 'standard', // 'standard' | 'left' | 'right'
    nameLang: 'cn',       // 'cn' | 'pkg'
    outputName: '',
    showNaming: false,
    showOverwrite: false,
    themeCenterLaunched: false
  },
  
  // 顶栏状态
  isTester: (() => {
    try {
      return localStorage.getItem('geely_tester_unlocked') === 'true';
    } catch (e) {
      return false;
    }
  })(),
  deviceInfo: {
    whitelist: true,
    multimedia_frozen: false,
    car_ip: '127.0.0.1',
    adb_master_switch: true,
    platform_code: '',
    platform_name: '',
    trim_name: '',
    custom_vehicle_trim: '',
    is_car_device: true,
    fuel_percent: -1,
    fuel_liters: -1
  },
  doors: {
    fl: -1,
    fr: -1,
    rl: -1,
    rr: -1,
    trunk: -1
  },
  dynamicCode: '#*190110',

  // 座舱联动设置
  vehicleAuto: {
    voice_master_switch: true, // 座舱车身语音总开关 (全车总闸，优先判定)
    wheel_master_switch: true, // 方向盘方控接管总开关 (独立生效，放行米小江)
    wheel_mapping_mode: 'preset', // 'preset' (标准卡片) | 'custom_list' (自定义列表)
    wheel_custom_mapping_list: '[]', // 模式 B 独立存储 JSON
    voice_audio_channel: 'music', // 'music' | 'nav' | 'notification'
    wheel_control_mode: 'takeover', // 方控维度：出厂默认助手接管
    media_control_mode: 'takeover', // 蓝牙维度：出厂默认助手接管
    wheel_action_mute: 'default',
    wheel_action_mode: 'open_360',
    wheel_action_ok: 'default',
    voice_enable_gear_d: true,
    voice_enable_gear_r: true,
    voice_enable_gear_p: true,
    voice_enable_gear_n: true,
    voice_enable_mode_smart: true,
    voice_enable_mode_comfort: true,
    voice_enable_mode_eco: true,
    voice_enable_mode_sport: true,
    voice_door_mode_universal: false, // 车门语音模式 (出厂默认详细分门播报)
    // 极简合并播报两个键：原生 DoorStateManager 实际读这两个，写别的键不生效。
    // 必须显式声明，否则 App.vue 的 Object.assign 补键后不响应式，开关点了没反应。
    voice_enable_door_universal_open: true,
    voice_enable_door_universal_close: true,
    voice_enable_door_fl: true,
    voice_enable_door_fl_close: true,
    voice_enable_door_fl_enter: true,
    voice_enable_door_fl_ready: true,
    voice_enable_door_fl_exit: true,
    voice_enable_door_fl_leave: true,
    voice_enable_door_fr: true,
    voice_enable_door_fr_close: true,
    voice_enable_door_fr_enter: true,
    voice_enable_door_fr_ready: true,
    voice_enable_door_fr_exit: true,
    voice_enable_door_fr_leave: true,
    voice_enable_door_rl: true,
    voice_enable_door_rl_close: true,
    voice_enable_door_rr: true,
    voice_enable_door_rr_close: true,
    voice_enable_trunk_open: true,
    voice_enable_trunk_close: true,
    // 引擎盖两个键：原生 HoodStateManager 实际读这两个，必须显式声明才响应式
    voice_enable_hood_open: true,
    voice_enable_hood_close: true,
    // 组闸门：组总开关只做拦截、绝不回写子项。BodyView 的 setGroupAll 用
    // store.vehicleAuto[gateKey] 动态写闸门，闸门键必须显式声明才响应式，
    // 否则车主点组总开关后界面不跟着变（与电瓶电压同类的非响应式缺陷）。
    voice_gate_gear: true,
    voice_gate_mode: true,
    voice_gate_trunk: true,
    voice_gate_hood: true,
    voice_gate_door_universal: true,
    voice_gate_door_fl: true,
    voice_gate_door_fr: true,
    voice_gate_door_rl: true,
    voice_gate_door_rr: true,
    vehicle_gear_d_360_enabled: true,
    vehicle_turn_signal_360_enabled: false,
    vehicle_turn_signal_360_auto_exit: true,
    vehicle_speed_custom_action_enabled: false,
    vehicle_speed_custom_action_threshold: 40,
    vehicle_speed_custom_action_target: 'pkg' + ':com.autonavi.amapauto',
    vehicle_headlight_nav_night_enabled: false,
  },

  // 车载网络与外设连接策略中枢
  networkDevice: {
    wifi_enabled: false,
    hotspot_enabled: false,
    bluetooth_enabled: false,
    wifi_policy: 0,       // 0: 保持现状, 1: 默认开启, 2: 默认关闭
    hotspot_policy: 0,
    bluetooth_policy: 0,
    wifi_ssid: '未连接外部网络',
    bluetooth_device_name: '未连接设备'
  },

  // 云端应用与下载
  apps: [],
  downloadProgress: {},

  // 7 大二级弹窗管理
  modals: {
    about: false,
    deepTools: false,
    qrCode: false,
    blogGuide: false,
    dialer: false,
    appDetail: null,
    rabbitInstall: null,
    confirm: null,
    update: false,
    reward: false,
    welcomeDonate: false,
    log: false,
    voiceItemSettings: null,
    otaCapture: false,
    appSelect: null,
    wheelKeyLearning: null,
    // 报文学习观察（v1.8.32.13）：实时看车身报文数值
    frameLearning: null,
    cleanDownload: false,
    voiceThemeImport: false,
    // 加油台账导入弹窗（车主 2026-11-11：批量清空改为导出/导入）
    fuelBackupImport: false,
    oilPrice: false
  },
  
  // 全国实时油价与调价窗口状态
  fuelLedger: {
    current_odo: 0,
    config: {
      tank_capacity: 45.0,
      default_fuel_type: (() => {
        try {
          const saved = localStorage.getItem('fuel_default_type');
          if (saved && saved.trim()) return saved.trim();
        } catch (e) {}
        return '92#';
      })(),
      default_province: '浙江',
      car_id: '',
      plate_number: '',
      bind_token: '',
      cloud_sync_enabled: false
    },
    records: [],
    stats: {
      is_calculable: false,
      avg_consumption: 0,
      cost_per_km: 0,
      total_spend: 0,
      total_liters: 0,
      total_records: 0,
      status_desc: '尚未出账'
    },
    monthly_stats: [],
    current_year: '',
    yearly_stats: [],
    isLoaded: false
  },
  oilPrice: {
    selectedProvince: (() => {
      try {
        if (typeof window !== 'undefined' && window.AndroidBridge && window.AndroidBridge.getOilSelectedProvince) {
          const p = window.AndroidBridge.getOilSelectedProvince();
          if (p && p.trim()) return p.trim();
        }
      } catch (e) {}
      try {
        const saved = localStorage.getItem('geely_oil_selected_province');
        if (saved) return saved;
        const raw = localStorage.getItem('geely_oil_fav_provinces');
        if (raw) {
          const list = JSON.parse(raw);
          if (Array.isArray(list) && list.length > 0) return list[0];
        }
        return '北京';
      } catch (e) {
        return '北京';
      }
    })(),
    favProvinces: (() => {
      try {
        if (typeof window !== 'undefined' && window.AndroidBridge && window.AndroidBridge.getOilFavProvinces) {
          const raw = window.AndroidBridge.getOilFavProvinces();
          if (raw) {
            const list = JSON.parse(raw);
            if (Array.isArray(list) && list.length > 0) return list;
          }
        }
      } catch (e) {}
      try {
        const raw = localStorage.getItem('geely_oil_fav_provinces');
        if (raw) {
          const list = JSON.parse(raw);
          if (Array.isArray(list) && list.length > 0) {
            return list;
          }
        }
      } catch (e) {}
      return ['北京'];
    })(),
    nextAdjustment: (() => {
      try {
        const cached = localStorage.getItem('geely_oil_cached_data');
        if (cached) {
          const parsed = JSON.parse(cached);
          if (parsed && parsed.nextAdjustment) return parsed.nextAdjustment;
        }
      } catch (e) {}
      return null;
    })(),
    regionalPrices: (() => {
      try {
        const cached = localStorage.getItem('geely_oil_cached_data');
        if (cached) {
          const parsed = JSON.parse(cached);
          if (parsed && parsed.regionalPrices) return parsed.regionalPrices;
        }
      } catch (e) {}
      return {};
    })(),
    isSyncing: false,
    lastSyncTime: (() => {
      try {
        return parseInt(localStorage.getItem('geely_oil_last_sync_time') || '0', 10);
      } catch (e) {
        return 0;
      }
    })()
  },

  // 系统设置持久态
  settings: {
    autostart: true,
    floating_pill: false,
    floating_mode: 'name', // 'name' | 'code'
    expert_rabbit: false,
    whitelist_permanent_lock: false,
    startup_nav: getInitialStartupNav(),
    last_active_nav: getInitialLastActiveNav()
  }
});

export function openModal(modalName, payload = null) {
  if (modalName in store.modals) {
    store.modals[modalName] = payload !== null ? payload : true;
  }
}

export function closeModal(modalName) {
  if (modalName in store.modals) {
    store.modals[modalName] = typeof store.modals[modalName] === 'boolean' ? false : null;
  }
  if (modalName === 'oilPrice') {
    if (store.oilPrice.favProvinces && store.oilPrice.favProvinces.length > 0) {
      if (!store.oilPrice.favProvinces.includes(store.oilPrice.selectedProvince)) {
        setOilSelectedProvince(store.oilPrice.favProvinces[0]);
      }
    }
  }
}

// durationMs 默认 2200（普通一句话提示）。长文案告警（如受限指引）需要传 10000，
// 让车主有时间看完多步操作指引再消失。
export function showToast(msg, kind = 'info', durationMs = 2200) {
  store.toast.msg = msg;
  store.toast.kind = kind;
  store.toast.show = true;
  clearTimeout(showToast._t);
  showToast._t = setTimeout(() => {
    store.toast.show = false;
  }, durationMs);
}
if (typeof window !== 'undefined') {
  window.showToast = showToast;
  window.updateRabbitProgress = function(obj) {
    if (typeof obj === 'object' && obj !== null) {
      Object.keys(obj).forEach(function(k) {
        store.rabbitProgress[k] = obj[k];
      });
    }
  };
}

export function initOilPersistentSettings() {
  try {
    const rawFavs = bridge.call('getOilFavProvinces');
    if (rawFavs) {
      const list = JSON.parse(rawFavs);
      if (Array.isArray(list) && list.length > 0) {
        store.oilPrice.favProvinces = list;
        try { localStorage.setItem('geely_oil_fav_provinces', rawFavs); } catch (e) {}
      }
    }
  } catch (e) {}
  try {
    const sel = bridge.call('getOilSelectedProvince');
    if (sel && sel.trim()) {
      store.oilPrice.selectedProvince = sel.trim();
      try { localStorage.setItem('geely_oil_selected_province', sel.trim()); } catch (e) {}
    }
  } catch (e) {}
  if (store.oilPrice.favProvinces && store.oilPrice.favProvinces.length > 0) {
    if (!store.oilPrice.favProvinces.includes(store.oilPrice.selectedProvince)) {
      setOilSelectedProvince(store.oilPrice.favProvinces[0]);
    }
  }
}

export function setOilSelectedProvince(prov) {
  if (!prov) return;
  store.oilPrice.selectedProvince = prov;
  try {
    bridge.call('setOilSelectedProvince', prov);
  } catch (e) {}
  try {
    localStorage.setItem('geely_oil_selected_province', prov);
  } catch (e) {}
}

export function toggleOilFavProvince(prov) {
  if (!prov) return;
  const list = [...store.oilPrice.favProvinces];
  const idx = list.indexOf(prov);
  if (idx >= 0) {
    if (list.length <= 1) {
      showToast('至少保留 1 个常用省份', 'warn');
      return;
    }
    list.splice(idx, 1);
    showToast(`已将 ${prov} 移出常用省份`, 'info');
    // 取消收藏项若为当前预览地区，则自动切至剩余常用省份第一位
    if (store.oilPrice.selectedProvince === prov && list.length > 0) {
      setOilSelectedProvince(list[0]);
    }
  } else {
    if (list.length >= 4) {
      showToast('常用省份最多收藏 4 个', 'warn');
      return;
    }
    list.push(prov);
    showToast(`已将 ${prov} 设为常用省份`, 'success');
  }
  store.oilPrice.favProvinces = list;
  try {
    bridge.call('setOilFavProvinces', JSON.stringify(list));
  } catch (e) {}
  try {
    localStorage.setItem('geely_oil_fav_provinces', JSON.stringify(list));
  } catch (e) {}
}

export function setStartupNav(navId) {
  store.settings.startup_nav = navId;
  try {
    localStorage.setItem('geely_startup_nav', navId);
  } catch (e) {}
  try {
    bridge.call('setStartupNav', navId);
  } catch (e) {}
  showToast('已更新启动首屏落地页', 'success');
}

/**
 * 全局唯一的大区切换入口（总闸）。
 * 侧栏、顶栏快捷、页面内跳转一律调用本函数，禁止再直接写 store.currentNav。
 * 职责：① 归一化 nav id ② 变化时才记录落地页（含 JSBridge 延迟写，不抢当前帧）。
 * 严禁在这里给 <html> 打任何「全局关过渡」的类：通配符 class 会让整棵文档样式重算，
 * 实测一加一撤就吃掉车机 700ms（详见 App.vue 同名铁律注释）。
 */
export function navigateTo(navId) {
  if (!navId) return false;
  const normalized = normalizeNav(navId);
  const changed = store.currentNav !== normalized;
  store.currentNav = normalized;
  if (changed) recordActiveNav(normalized);
  return changed;
}

export function recordActiveNav(navId) {
  if (!navId || navId === 'floating') return;
  const normalized = normalizeNav(navId);
  store.settings.last_active_nav = normalized;
  // 铁律：切换大区必须「点下就亮」。
  // localStorage 同步写 + JSBridge 跨进程调用都放到下一帧之后，
  // 否则点击瞬间主线程被占住，高亮会明显滞后、感觉切换很慢。
  const flush = () => {
    try {
      localStorage.setItem('geely_last_active_nav', normalized);
    } catch (e) {}
    try {
      bridge.call('setLastActiveNav', normalized);
    } catch (e) {}
  };
  if (typeof requestAnimationFrame === 'function') {
    requestAnimationFrame(() => setTimeout(flush, 0));
  } else {
    setTimeout(flush, 0);
  }
}

export async function refreshOilPrices(force = false) {
  if (store.oilPrice.isSyncing) return;
  store.oilPrice.isSyncing = true;
  try {
    const res = await syncOilPrices(force);
    if (res.success && res.data) {
      if (res.data.regionalPrices) {
        Object.assign(store.oilPrice.regionalPrices, res.data.regionalPrices);
      }
      if (res.data.nextAdjustment) {
        // 【2026-12-06 修复】原来是 Object.assign(store.oilPrice.nextAdjustment, ...)，
        // 但首次安装/清缓存时 nextAdjustment 的初值是 null，Object.assign(null, {...})
        // 会抛 TypeError: Cannot convert undefined or null to object，异常被下面的 catch 吞掉，
        // 结果：油价永远停在「同步中」，且每次刷新都重复崩一次（网络其实是通的）。
        // 改为先兜底成空对象再合并，保证首次安装也能正常显示调价日。
        store.oilPrice.nextAdjustment = Object.assign({}, store.oilPrice.nextAdjustment || {}, res.data.nextAdjustment);
      }
      store.oilPrice.lastSyncTime = Date.now();
      if (force) {
        showToast('已同步最新全国油价与调价预测', 'success');
      }
    } else if (force) {
      showToast('网络离线，当前呈现本地权威发改委限价', 'info');
    }
  } catch (e) {
    if (force) showToast('同步请求超时，已保留现有数据', 'warn');
  } finally {
    store.oilPrice.isSyncing = false;
  }
}

// 全局注册本机特权通道状态同步（仅白名单链路使用）
if (typeof window !== 'undefined') {
  window.onAdbMasterSwitchChanged = (enabled) => {
    store.deviceInfo.adb_master_switch = !!enabled;
  };
  // 手机端远程唤起方向盘按键码抓取面板
  window.openDeepToolsModal = () => {
    store.modals.deepTools = true;
  };
  window.openQrCodeModal = () => {
    store.modals.qrCode = true;
  };
}

// 已安装媒体应用全局本地持久化缓存 (杜绝每次切页同步扫描卡死主线程)
export function getInstalledMusicAppsCached(forceRefresh = false) {
  if (!forceRefresh && store._cachedMusicApps && store._cachedMusicApps.length > 0) {
    return store._cachedMusicApps;
  }
  if (!forceRefresh) {
    try {
      const local = localStorage.getItem('geely_cached_media_apps_list');
      if (local) {
        const parsed = JSON.parse(local);
        if (Array.isArray(parsed) && parsed.length > 0) {
          store._cachedMusicApps = parsed;
          return parsed;
        }
      }
    } catch (e) {}
  }
  try {
    const raw = bridge.call('getInstalledMusicAppsJson');
    if (raw) {
      const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw;
      if (Array.isArray(parsed)) {
        store._cachedMusicApps = parsed;
        try {
          localStorage.setItem('geely_cached_media_apps_list', JSON.stringify(parsed));
        } catch (e) {}
        return parsed;
      }
    }
  } catch (e) {}
  return store._cachedMusicApps || [];
}

export function updateInstalledMusicAppsCache(list) {
  if (Array.isArray(list)) {
    store._cachedMusicApps = list;
    try {
      localStorage.setItem('geely_cached_media_apps_list', JSON.stringify(list));
    } catch (e) {}
  }
}

// ──────────────────────────────────────────────────────────────────────────
// 车载网络与外设连接策略中枢控制与同步
// ──────────────────────────────────────────────────────────────────────────

export function initNetworkDeviceStatus() {
  try {
    const raw = bridge.call('getNetworkDeviceStatus');
    if (raw) {
      const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw;
      Object.assign(store.networkDevice, parsed);
    }
  } catch (e) {}
}

export function setNetworkBootPolicy(type, policy) {
  store.networkDevice[`${type}_policy`] = policy;
  bridge.call('setNetworkBootPolicy', type, policy);
}

export function toggleNetworkDeviceDirect(type, enable) {
  store.networkDevice[`${type}_enabled`] = enable;
  bridge.call('setNetworkDeviceDirect', type, enable);
}

export function openDeviceSettings(type) {
  const nameMap = { wifi: 'Wi-Fi', hotspot: '热点分享', bluetooth: '蓝牙' };
  showToast(`正在打开原厂系统 ${nameMap[type] || '连接'} 设置...`);
  if (type === 'wifi') bridge.call('openWifiSettings');
  else if (type === 'hotspot') bridge.call('openHotspotSettings');
  else if (type === 'bluetooth' || type === 'bt') bridge.call('openBluetoothSettings');
}

if (typeof window !== 'undefined') {
  window.onNetworkDeviceStatusChanged = (data) => {
    if (!data) return;
    try {
      const parsed = typeof data === 'string' ? JSON.parse(data) : data;
      Object.assign(store.networkDevice, parsed);
    } catch (e) {}
  };
  window.onFuelDataChanged = () => {
    try {
      loadFuelData();
    } catch (e) {}
  };
}

export function loadFuelData() {
  try {
    const raw = bridge.call('getFuelData');
    if (raw) {
      const data = typeof raw === 'string' ? JSON.parse(raw) : raw;
      if (data.config) {
        Object.assign(store.fuelLedger.config, data.config);
        // 若从后端读取的车牌为空，先尝试通过原生专享接口 getPlateNumber 获取
        if (!store.fuelLedger.config.plate_number) {
          try {
            const nativePlate = bridge.call('getPlateNumber');
            if (nativePlate && nativePlate.trim()) {
              store.fuelLedger.config.plate_number = nativePlate.trim();
            }
          } catch (e) {}
        }
        // 依然为空则尝试从前端 localStorage 本地持久化兜底恢复
        if (!store.fuelLedger.config.plate_number) {
          try {
            const localPlate = localStorage.getItem('fuel_plate_number');
            if (localPlate && localPlate.trim()) {
              store.fuelLedger.config.plate_number = localPlate.trim();
              bridge.call('savePlateNumber', localPlate.trim());
              bridge.call('saveFuelConfig', JSON.stringify(store.fuelLedger.config));
            }
          } catch (e) {}
        } else {
          // 同步缓存到 localStorage
          try {
            localStorage.setItem('fuel_plate_number', store.fuelLedger.config.plate_number);
          } catch (e) {}
        }
        // 默认油号兜底与本地持久化同步
        if (!store.fuelLedger.config.default_fuel_type) {
          try {
            const localType = localStorage.getItem('fuel_default_type');
            if (localType && localType.trim()) {
              store.fuelLedger.config.default_fuel_type = localType.trim();
              bridge.call('saveFuelConfig', JSON.stringify(store.fuelLedger.config));
            } else {
              store.fuelLedger.config.default_fuel_type = '92#';
            }
          } catch (e) {}
        } else {
          try {
            localStorage.setItem('fuel_default_type', store.fuelLedger.config.default_fuel_type);
          } catch (e) {}
        }
      }
      if (data.current_odo !== undefined) store.fuelLedger.current_odo = data.current_odo;
      if (typeof data.is_car_device === 'boolean') store.deviceInfo.is_car_device = data.is_car_device;
      if (data.fuel_percent !== undefined && data.fuel_percent !== null) store.deviceInfo.fuel_percent = data.fuel_percent;
      if (data.fuel_liters !== undefined && data.fuel_liters !== null) store.deviceInfo.fuel_liters = data.fuel_liters;
      if (data.current_year) store.fuelLedger.current_year = data.current_year;
      if (Array.isArray(data.yearly_stats)) store.fuelLedger.yearly_stats = data.yearly_stats;
      if (Array.isArray(data.records)) store.fuelLedger.records = data.records;
      if (data.stats) Object.assign(store.fuelLedger.stats, data.stats);
      if (Array.isArray(data.monthly_stats)) store.fuelLedger.monthly_stats = data.monthly_stats;
      store.fuelLedger.isLoaded = true;
    }
  } catch (e) {
    console.error('loadFuelData error', e);
  }
}

/**
 * 写接口统一收口：原生返回 true 才算真的写进车机，false / null（桥不存在）一律算失败。
 * 失败时不刷新界面、不报成功——否则车主会看到"已保存"但数据根本没落盘。
 */
function assertWriteOk(ok, failMsg) {
  if (ok === true) return true;
  showToast(failMsg, 'error');
  return false;
}

export function addFuelRecord(record) {
  try {
    const ok = bridge.call('addFuelRecord', JSON.stringify(record));
    if (!assertWriteOk(ok, '加油记录保存失败，请重试')) return false;
    loadFuelData();
    return true;
  } catch (e) {
    console.error('addFuelRecord error', e);
    showToast('加油记录保存失败，请重试', 'error');
    return false;
  }
}

export function updateFuelRecord(record) {
  try {
    const ok = bridge.call('updateFuelRecord', JSON.stringify(record));
    if (!assertWriteOk(ok, '加油记录修改失败，请重试')) return false;
    loadFuelData();
    return true;
  } catch (e) {
    console.error('updateFuelRecord error', e);
    showToast('加油记录修改失败，请重试', 'error');
    return false;
  }
}

export function deleteFuelRecord(id) {
  try {
    const ok = bridge.call('deleteFuelRecord', String(id));
    if (!assertWriteOk(ok, '该笔记录删除失败，请重试')) return false;
    loadFuelData();
    showToast('该笔记录已删除', 'info');
    return true;
  } catch (e) {
    console.error('deleteFuelRecord error', e);
    showToast('该笔记录删除失败，请重试', 'error');
    return false;
  }
}

// ═══ 加油台账导出 / 导入（替代已移除的批量清空，车主 2026-11-11）═══
// 导出的是一份明文 JSON 完整快照，落在 /sdcard/Download/，用户可用记事本或
// Excel 直接打开，也能手机快传 / U 盘拷走长期保存。数据内无车牌号、手机号。

/** 导出一份完整台账备份，返回 {ok,file,path,records,size,msg} */
export function exportFuelBackup() {
  try {
    const raw = bridge.call('exportFuelBackup');
    return typeof raw === 'string' ? JSON.parse(raw) : raw;
  } catch (e) {
    console.error('exportFuelBackup error', e);
    return { ok: false, msg: '导出失败' };
  }
}

/** 扫描 Download 目录下所有备份，返回 [{name,size,time,records}]，最新在最前 */
export function scanFuelBackups() {
  try {
    const raw = bridge.call('scanFuelBackups');
    const data = typeof raw === 'string' ? JSON.parse(raw) : raw;
    return Array.isArray(data?.list) ? data.list : [];
  } catch (e) {
    console.error('scanFuelBackups error', e);
    return [];
  }
}

/** 从指定备份文件恢复台账（整体替换，导入前自动留保险备份） */
export function importFuelBackup(fileName) {
  try {
    const raw = bridge.call('importFuelBackup', String(fileName));
    const data = typeof raw === 'string' ? JSON.parse(raw) : raw;
    if (data?.ok) loadFuelData();
    return data || { ok: false, msg: '导入失败' };
  } catch (e) {
    console.error('importFuelBackup error', e);
    return { ok: false, msg: '导入失败' };
  }
}

export function clearFuelRecords() {
  try {
    const ok = bridge.call('clearFuelRecords');
    if (!assertWriteOk(ok, '加油台账清空失败，请重试')) return false;
    loadFuelData();
    showToast('加油台账记录已清空', 'success');
    return true;
  } catch (e) {
    console.error('clearFuelRecords error', e);
    showToast('加油台账清空失败，请重试', 'error');
    return false;
  }
}

export function clearMonthlyRecords(month) {
  try {
    const ok = bridge.call('clearMonthlyRecords', String(month));
    if (!assertWriteOk(ok, `【${month}】月度台账清空失败，请重试`)) return false;
    loadFuelData();
    showToast(`已清空【${month}】月度台账记录`, 'success');
    return true;
  } catch (e) {
    console.error('clearMonthlyRecords error', e);
    showToast(`【${month}】月度台账清空失败，请重试`, 'error');
    return false;
  }
}

export function clearYearlyArchive(year) {
  try {
    const ok = bridge.call('clearYearlyArchive', String(year));
    if (!assertWriteOk(ok, `【${year}】年度归档清空失败，请重试`)) return false;
    loadFuelData();
    showToast(`已清空【${year}】年度历史归档`, 'success');
    return true;
  } catch (e) {
    console.error('clearYearlyArchive error', e);
    showToast(`【${year}】年度归档清空失败，请重试`, 'error');
    return false;
  }
}

export function saveMonthlyAdjustment(month, totalPaid, totalLiters) {
  try {
    const ok = bridge.call('saveMonthlyAdjustment', String(month), Number(totalPaid), Number(totalLiters));
    if (!assertWriteOk(ok, `【${month}】月度总额校准失败，请重试`)) return false;
    loadFuelData();
    showToast(`已校准【${month}】月度总额`, 'success');
    return true;
  } catch (e) {
    console.error('saveMonthlyAdjustment error', e);
    showToast(`【${month}】月度总额校准失败，请重试`, 'error');
    return false;
  }
}

export function saveFuelConfig(cfg) {
  try {
    const ok = bridge.call('saveFuelConfig', JSON.stringify(cfg));
    return ok === true;
  } catch (e) {
    console.error('saveFuelConfig error', e);
    return false;
  }
}

export function setDefaultFuelType(type) {
  if (!type) return;
  const cleanType = type.trim();
  if (!store.fuelLedger.config) {
    store.fuelLedger.config = {};
  }
  store.fuelLedger.config.default_fuel_type = cleanType;
  try {
    localStorage.setItem('fuel_default_type', cleanType);
  } catch (e) {}
  try {
    saveFuelConfig(store.fuelLedger.config);
  } catch (e) {}
}

// 历史行程数据清理由 clearFuelRecords 统一接管，保持接口纯粹性
