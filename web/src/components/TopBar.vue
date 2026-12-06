<template>
  <header class="h-[64px] min-h-[64px] px-5 flex items-center justify-between z-20 select-none transition-colors">
    <!-- 品牌、版本与车型标签 (固定为缤越 COOL 2022) -->
    <div class="flex items-center space-x-2">
      <span class="text-[20px] font-black text-car-text tracking-wide">缤越COOL</span>
      <span class="text-[12px] px-2 py-0.5 rounded bg-car-item text-car-text font-extrabold border border-car-border">v{{ displayVersion }}</span>
      <span
        class="text-[12px] px-2.5 py-0.5 rounded-full font-black border transition-all inline-flex items-center shadow-sm select-none"
        :class="badgeStyleClass"
        :title="'本软件专为吉利缤越 COOL 2022 款打造'"
      >
        <span>缤越COOL</span>
      </span>
    </div>

    <!-- 中部状态指示器 (微胶囊流) -->
    <div class="flex items-center space-x-2">
      <div 
        v-for="pill in statusPills" 
        :key="pill.text"
        @click="pill.onClick"
        class="inline-flex items-center px-3 py-1.5 rounded-full bg-car-item border border-car-border text-[13.5px] font-extrabold text-car-text cursor-pointer hover:border-car-border-light transition-all shadow-sm"
      >
        <StatusDot class="mr-2" size="sm" :color="pill.dot ? pill.dot.color : 'accent'" :pulse="pill.dot ? !!pill.dot.pulse : false" />
        <span>{{ pill.text }}</span>
      </div>
    </div>

    <!-- 右侧全局操作 (精简纯净：日夜图标切换 + 设置 + 退出) -->
    <div class="flex items-center space-x-2.5">
      <!-- 日夜模式图标切换按钮 (太阳/月亮纯 SVG 图标，告别生硬文字) -->
      <button 
        @click="toggleTheme"
        :title="store.isNight ? '当前为夜间模式，点击切换为日间高对比' : '当前为日间模式，点击切换为夜间护眼'"
        class="h-[44px] w-[52px] rounded-xl bg-car-item border border-car-border flex items-center justify-center cursor-pointer hover:border-car-border-light transition-all shadow-sm"
      >
        <!-- 夜间深色：展示精致金月亮 -->
        <svg v-if="store.isNight" class="w-5 h-5 text-amber-400" viewBox="0 0 24 24" fill="currentColor" stroke="none">
          <path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z"></path>
        </svg>
        <!-- 日间浅色：展示温暖金太阳 -->
        <svg v-else class="w-5 h-5 text-amber-600" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.3" stroke-linecap="round" stroke-linejoin="round">
          <circle cx="12" cy="12" r="5" fill="currentColor" class="text-amber-500"></circle>
          <line x1="12" y1="1" x2="12" y2="3"></line>
          <line x1="12" y1="21" x2="12" y2="23"></line>
          <line x1="4.22" y1="4.22" x2="5.64" y2="5.64"></line>
          <line x1="18.36" y1="18.36" x2="19.78" y2="19.78"></line>
          <line x1="1" y1="12" x2="3" y2="12"></line>
          <line x1="21" y1="12" x2="23" y2="12"></line>
          <line x1="4.22" y1="19.78" x2="5.64" y2="18.36"></line>
          <line x1="18.36" y1="5.64" x2="19.78" y2="4.22"></line>
        </svg>
      </button>

      <!-- 使用说明按键 (移至右上角) -->
      <button 
        @click="openModal('blogGuide')"
        class="h-[44px] px-4 rounded-xl bg-car-item border border-car-border text-car-text font-black text-[15.5px] cursor-pointer hover:border-car-border-light transition-all shadow-sm whitespace-nowrap"
      >
        使用说明
      </button>

      <!-- 退出按键 -->
      <button 
        @click="exitApp"
        class="h-[44px] px-4 rounded-xl bg-car-item border border-car-border text-car-text font-black text-[15.5px] cursor-pointer hover:border-car-border-light hover:text-rose-400 transition-all shadow-sm flex items-center whitespace-nowrap"
      >
        <span class="mr-1 text-[13px] opacity-70">✕</span>退出
      </button>
    </div>
  </header>
</template>

<script setup>
import { ref, computed, watch, onMounted, onUnmounted } from 'vue';
import { store, bridge, openModal, showToast, navigateTo } from '../store';
import { getDaysToAdjustment } from '../utils/oilPriceData';
import { quickToggleDayNight } from '../theme/themes';
import StatusDot from './StatusDot.vue';

let topBarTimer = null;

const displayVersion = computed(() => {
  return store.deviceInfo.version || __APP_VERSION__;
});

const badgeStyleClass = computed(() => {
  // 严格继承全局 v2.0 动态主题调色盘 (accent 强调色)，彻底告别固定蓝
  return 'bg-car-card border-car-accent text-car-accent';
});

const isBeta = computed(() => {
  const ver = (store.deviceInfo.version || '').toLowerCase();
  return ver.includes('beta');
});

const statusPills = computed(() => {
  const vis = store.capsuleVisibility || {};
  let v = null;
  if (store.batteryVoltage && store.batteryVoltage > 0) {
    v = store.batteryVoltage;
  } else if (store.deviceInfo.real_battery_volt && store.deviceInfo.real_battery_volt > 0) {
    v = store.deviceInfo.real_battery_volt;
  } else if (store.deviceInfo.battery_volt && store.deviceInfo.battery_volt > 0) {
    v = store.deviceInfo.battery_volt / 10.0;
  }

  let batteryText = '电瓶: 采集中...';
  let dot = { color: 'warn', pulse: true };

  // 车规 12V 蓄电池有效区间校验 (严格限制在 9.0V ~ 16.5V，低于 9V 坚决视为未就绪，杜绝 4.2V 等假数据污染)
  if (v && v >= 9.0 && v <= 16.5) {
    const voltStr = v.toFixed(1);
    const isCharging = v >= 13.4;
    let batteryStatus = '健康充沛';
    dot = { color: 'ok', pulse: false };
    if (isCharging) {
      batteryStatus = '充能中';
      dot = { color: 'ok', pulse: true };
    } else if (v < 11.5) {
      batteryStatus = '重度亏电';
      dot = { color: 'err', pulse: true };
    } else if (v < 11.8) {
      batteryStatus = '低电警戒';
      dot = { color: 'warn', pulse: false };
    }
    batteryText = `电瓶: ${voltStr}V (${batteryStatus})`;
  }

  const pills = [];

  // 0. 后台下载动态指示胶囊 (优先级最高，有下载时置顶显示在最前)
  const downloadingCount = Object.keys(store.downloadProgress || {}).filter(k => store.downloadProgress[k]?.status === 'downloading').length;
  if (downloadingCount > 0) {
    let topDownloadName = '正在下载';
    let topPercent = 0;
    for (const [id, item] of Object.entries(store.downloadProgress)) {
      if (item?.status === 'downloading') {
        topPercent = item.percent || 0;
        topDownloadName = item.name || '应用安装包';
        break;
      }
    }
    const label = downloadingCount > 1 
      ? `下载中(${downloadingCount}): ${topPercent}%` 
      : `${topDownloadName}: ${topPercent}%`;
    pills.push({
      id: 'downloading',
      text: label,
      dot: { color: 'accent', pulse: true },
      onClick: () => {
        navigateTo('store');
      }
    });
  }

  // 1. 电瓶胶囊
  if (vis.battery !== false) {
    pills.push({ 
      id: 'battery',
      text: batteryText, 
      dot,
      onClick: () => openModal('battery') 
    });
  }

  // 2. 油价胶囊
  if (vis.oilPrice !== false) {
    pills.push({
      id: 'oilPrice',
      text: (() => {
        if (!store.oilPrice.nextAdjustment || !store.oilPrice.nextAdjustment.date) {
          return '油价: 获取中...';
        }
        const prov = store.oilPrice.selectedProvince || '北京';
        const p = store.oilPrice.regionalPrices[prov] || store.oilPrice.regionalPrices['北京'];
        if (!p) return '油价: 获取中...';
        const fuelType = store.fuelLedger?.config?.default_fuel_type || '92#';
        let price = p.p92;
        let typeLabel = '92#';
        if (fuelType.includes('95')) {
          price = p.p95 || price;
          typeLabel = '95#';
        } else if (fuelType.includes('98')) {
          price = p.p98 || price;
          typeLabel = '98#';
        } else if (fuelType.includes('0#') || fuelType.includes('柴')) {
          price = p.p0 || price;
          typeLabel = '0#柴油';
        }
        if (!price) return '油价: 获取中...';
        const priceStr = price.toFixed(2);
        const days = getDaysToAdjustment(store.oilPrice.nextAdjustment.date);
        return `油价: ${prov} ${typeLabel} ¥${priceStr} (${days.days}天后调价)`;
      })(),
      dot: { color: 'accent' },
      onClick: () => openModal('oilPrice')
    });
  }

  // 3. 暗码胶囊
  if (vis.secretCode !== false) {
    pills.push({ 
      id: 'secretCode',
      text: `暗码(+10): ${store.dynamicCode}`, 
      dot: { color: 'accent' },
      onClick: () => openModal('dialer') 
    });
  }

  // 5. 白名单胶囊（只读状态 + 点击跳转说明面板；不提供关闭入口）
  if (vis.whitelist !== false) {
    pills.push({ 
      id: 'whitelist',
      text: `白名单: ${store.deviceInfo.whitelist ? '已放行' : '未放行'}`, 
      dot: { color: store.deviceInfo.whitelist ? 'ok' : 'warn' },
      onClick: () => handleWhitelistCapsuleClick() 
    });
  }

  // 6. IP/网络胶囊
  if (vis.ip !== false) {
    pills.push({ 
      id: 'ip',
      text: (() => {
        const ip = store.deviceInfo.car_ip || store.deviceInfo.ip || '';
        const isWifi = store.deviceInfo.is_wifi || (ip && (ip.startsWith('192.168.') || ip.startsWith('10.') || ip.startsWith('172.')));
        const isCellular = store.deviceInfo.is_cellular || (ip && !ip.startsWith('127.') && !isWifi);
        if (isWifi && ip && !ip.startsWith('127.')) return `IP: ${ip}`;
        if (isCellular) return 'SIM: 流量在线';
        return '网络: 未连热点';
      })(), 
      dotClass: (() => {
        const ip = store.deviceInfo.car_ip || store.deviceInfo.ip || '';
        const isWifi = store.deviceInfo.is_wifi || (ip && (ip.startsWith('192.168.') || ip.startsWith('10.') || ip.startsWith('172.')));
        const isCellular = store.deviceInfo.is_cellular || (ip && !ip.startsWith('127.') && !isWifi);
        if (isWifi && ip && !ip.startsWith('127.')) return { color: 'ok' };
        if (isCellular) return { color: 'info' };
        return { color: 'off' };
      })(),
      onClick: () => openModal('qrCode') 
    });
  }

  return pills;
});

function handleWhitelistCapsuleClick() {
  // 白名单必须常开：点击胶囊只做「跳转到白名单说明面板」，绝不做放行/关闭切换
  navigateTo('store');
  store.installTab = 'channels';
  store.focusWhitelistPanel = Date.now();
  if (store.deviceInfo.whitelist !== true) {
    showToast('白名单尚未放行，请在本页点【确认放行】', 'info');
  }
}

function autoPollDeviceInfo() {
  try {
    const raw = bridge.call('getDeviceInfo');
    if (raw) {
      const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw;
      // 性能铁律：只写真正变化的字段。
      // 原来的 Object.assign 会把所有键重新赋值，嵌套对象直接换新引用，
      // 于是每 4 秒全站依赖 deviceInfo 的组件都要重渲染一遍，车机上表现为周期性顿挫。
      for (const k in parsed) {
        const next = parsed[k];
        const cur = store.deviceInfo[k];
        if (next !== null && typeof next === 'object') {
          if (JSON.stringify(cur) !== JSON.stringify(next)) store.deviceInfo[k] = next;
        } else if (cur !== next) {
          store.deviceInfo[k] = next;
        }
      }
      if (parsed.ip) {
        store.deviceInfo.ip = parsed.ip;
        store.deviceInfo.car_ip = parsed.ip;
      }
      if (parsed.real_battery_volt && parsed.real_battery_volt >= 9.0 && parsed.real_battery_volt <= 16.5) {
        store.batteryVoltage = parsed.real_battery_volt;
      }
    }
  } catch (e) {}
}

onMounted(() => {
  autoPollDeviceInfo();
  // 实时网络切换主动广播回调：连接/断开热点毫秒级响应
  window.onNetworkChanged = (net) => {
    if (net) {
      if (net.ip) {
        store.deviceInfo.ip = net.ip;
        store.deviceInfo.car_ip = net.ip;
      }
      if (typeof net.isWifiOrLan === 'boolean') store.deviceInfo.is_wifi = net.isWifiOrLan;
      if (typeof net.isCellular === 'boolean') store.deviceInfo.is_cellular = net.isCellular;
      if (net.typeName) store.deviceInfo.net_type = net.typeName;
    }
  };
  // 4 秒自适应心跳：Java 侧已对白名单/包状态做零 shell 缓存，轮询本身不再卡顿
  topBarTimer = setInterval(autoPollDeviceInfo, 6000);
});

onUnmounted(() => {
  if (topBarTimer) {
    clearInterval(topBarTimer);
    topBarTimer = null;
  }
});


function toggleTheme() {
  quickToggleDayNight();
  showToast(store.isNight ? '已切换为夜间护眼模式' : '已切换为日间高对比模式');
}

function openAbout() {
  openModal('about');
}

function exitApp() {
  bridge.call('exitApp');
}
</script>
