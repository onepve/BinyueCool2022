<template>
  <div class="flex flex-col space-y-4">
    <!-- 1. 整车多媒体音源与智能回退调度 (卡片容器防堆叠 · 移除顶层文本行) -->
    <FeatureCard>
      <div class="flex flex-col space-y-4">
        <!-- 顶栏状态与控制 -->
        <div class="bg-car-item border border-car-border rounded-2xl p-4 flex items-center justify-between shadow-sm">
          <div class="flex items-center space-x-3 min-w-0 pr-4">
            <span class="w-3.5 h-3.5 rounded-full bg-car-accent shadow-[0_0_8px_var(--accent-gold)] shrink-0"></span>
            <div class="flex items-center space-x-2">
              <span class="text-[17px] font-black text-car-text shrink-0">当前首选音源：</span>
              <span class="text-[18px] font-black text-car-accent truncate">{{ primaryMediaName }}</span>
              <span class="px-2 py-0.5 text-[11.5px] font-black rounded-full bg-car-card border border-car-border text-car-sub shrink-0">
                按顺序自动播放
              </span>
              <HelpDot size="sm" @click="showAudioHelp" />
            </div>
          </div>

          <div class="flex items-center space-x-2.5 shrink-0">
            <button 
              @click="openReorderModal"
 class="min-h-[50px] px-4 rounded-xl border border-car-border bg-car-card hover:border-car-border-light text-car-text font-black text-[14px] cursor-pointer flex items-center space-x-1.5 shadow-sm whitespace-nowrap"
            >
              <span>调整优先级</span>
            </button>
            <button 
              @click="rescanMediaApps"
 class="min-h-[50px] px-4 rounded-xl border border-car-border bg-car-card hover:border-car-border-light text-car-text font-black text-[14px] cursor-pointer flex items-center space-x-1.5 shadow-sm whitespace-nowrap disabled:opacity-50"
              :disabled="mediaScanning"
            >
              <span>{{ mediaScanning ? '扫描中...' : '刷新应用' }}</span>
            </button>
          </div>
        </div>

        <!-- 4 联等宽横向音源胶囊按键 -->
        <div class="grid grid-cols-2 md:grid-cols-4 gap-3 items-stretch">
          <button 
            v-for="(item, index) in topMediaApps" 
            :key="item.pkg"
            @click="setAsPrimary(item)"
            :class="[
 'h-[52px] px-3 rounded-2xl font-black text-[14px] cursor-pointer border-2 flex items-center justify-center space-x-1.5 shadow-sm whitespace-nowrap min-w-0',
              item.pkg === currentPrimaryPkg
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md'
                : 'bg-car-card border-car-border text-car-sub hover:text-car-text hover:border-car-border-light'
            ]"
          >
            <span 
              v-if="item.pkg === currentPrimaryPkg" 
              class="px-1.5 py-0.5 text-[10.5px] rounded bg-car-card border border-car-accent text-car-accent font-black shrink-0"
            >
              首选
            </span>
            <span class="truncate">{{ item.name }}</span>
          </button>
        </div>

        <!-- 底部提示 -->
        <div class="pt-3 border-t border-car-border flex items-center justify-between text-car-sub">
          <div class="text-[12.5px] font-bold">
            播放规则：行车车速达标或方向盘切歌时优先播放首选音源；若需调整音源先后顺序，请点击右上角「调整优先级」。
          </div>
        </div>
      </div>
    </FeatureCard>

    <!-- 调整排序模态框 (管理全部已安装播放器与完整优先级回退链) -->
    <div 
      v-if="showReorderModal" 
 class="fixed top-0 left-0 right-0 bottom-0 z-50 flex items-center justify-center p-4"
      style="background: rgba(0, 0, 0, 0.22);"
      @click.self="closeReorderModal"
    >
      <div 
        class="w-full max-w-2xl bg-car-card border-2 border-car-accent rounded-3xl p-6 shadow-modal-deep flex flex-col space-y-4 text-car-text max-h-[85vh] overflow-y-auto"
        style="background: var(--bg-modal, rgba(16, 23, 38, 0.98));"
      >
        <!-- 弹窗顶栏 -->
        <div class="flex items-center justify-between pb-3 border-b border-car-border">
          <div class="flex items-center space-x-3">
            <span class="w-3.5 h-3.5 rounded-full bg-car-accent shadow-[0_0_8px_var(--accent-gold)]"></span>
            <span class="text-[20px] font-black tracking-wide">多媒体音源优先级排序</span>
            <span class="px-2.5 py-0.5 text-[12px] font-black rounded-full bg-car-item border border-car-accent text-car-accent">
              按顺序自动播放
            </span>
          </div>
          <button 
            @click="closeReorderModal" 
 class="w-[50px] h-[50px] min-h-[50px] rounded-xl bg-car-item border border-car-border flex items-center justify-center hover:bg-car-card text-car-sub hover:text-car-text text-2xl font-bold cursor-pointer "
          >
            ×
          </button>
        </div>

        <div class="text-[13.5px] text-car-sub font-bold">
          按下方顺序依次尝试播放；排在最上方的应用将作为默认首选。
        </div>

        <!-- 应用排序列表 -->
        <div class="space-y-2.5 max-h-[50vh] overflow-y-auto pr-1">
          <div 
            v-for="(item, index) in mediaAppsList" 
            :key="item.pkg"
            class="p-3.5 rounded-2xl bg-car-item border border-car-border flex items-center justify-between shadow-sm"
          >
            <div class="flex items-center space-x-3 min-w-0">
              <span class="w-8 h-8 rounded-lg bg-car-card border border-car-border flex items-center justify-center text-[13px] font-mono font-black text-car-accent shrink-0">
                {{ index + 1 }}
              </span>
              <div class="flex flex-col min-w-0">
                <span class="text-[15.5px] font-black text-car-text truncate">{{ item.name }}</span>
                <span class="text-[11.5px] font-mono text-car-sub truncate">{{ item.pkg }}</span>
              </div>
            </div>

            <div class="flex items-center space-x-2 shrink-0">
              <button 
                @click="movePriority(index, -1)"
                :disabled="index === 0"
 class="h-[50px] min-h-[50px] px-3.5 rounded-xl border border-car-border bg-car-card text-car-text font-black text-[13px] disabled:opacity-30 disabled:cursor-not-allowed hover:border-car-accent cursor-pointer shadow-sm"
              >
                ↑ 上移
              </button>
              <button 
                @click="movePriority(index, 1)"
                :disabled="index === mediaAppsList.length - 1"
 class="h-[50px] min-h-[50px] px-3.5 rounded-xl border border-car-border bg-car-card text-car-text font-black text-[13px] disabled:opacity-30 disabled:cursor-not-allowed hover:border-car-accent cursor-pointer shadow-sm"
              >
                ↓ 下移
              </button>
              <button 
                v-if="index !== 0"
                @click="pinToTop(item)"
 class="h-[50px] min-h-[50px] px-3.5 rounded-xl border border-car-border bg-car-card hover:border-car-accent text-car-accent font-black text-[13px] cursor-pointer shadow-sm"
              >
                置顶首选
              </button>
            </div>
          </div>
        </div>

        <!-- 底部确定按钮 -->
        <div class="pt-3 border-t border-car-border flex justify-end">
          <button 
            @click="closeReorderModal" 
 class="h-[50px] min-h-[50px] px-6 rounded-xl bg-car-accent text-car-card font-black text-[15px] cursor-pointer shadow-md hover:opacity-90 active:scale-95"
          >
            完成排序并保存
          </button>
        </div>
      </div>
    </div>

  </div>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount, watch } from 'vue';
import FeatureCard from '../components/FeatureCard.vue';
import HelpDot from '../components/HelpDot.vue';
import { store, bridge, openModal, showToast, getInstalledMusicAppsCached } from '../store';

// 本页挂在 BodyView 的页签面板里，面板常驻但可能处于隐藏状态。
// 昂贵的蓝牙/WiFi 轮询只在页签真正可见时才跑，隐藏时一律停表。
const props = defineProps({
  active: { type: Boolean, default: true }
});

function showBluetoothCoexistHelp() {
  openModal('confirm', {
    title: '【使用说明】车载音乐与手机蓝牙语音共存机制',
    desc: '1. 为什么播完微信语音后，车机自带音乐不会自动继续唱？\n・设备声音独立：车机自带音乐（如车机 QQ音乐/网易云）与手机微信分别运行在车机和手机两个不同设备上。\n・手机微信播放语音时，手机蓝牙声音会接入车机喇叭，车机自带音乐会被系统自动暂停；但微信播完后，手机并不会通知车机已结束，车机无法得知何时恢复播放。\n\n2. 为什么语音播完后突然唱起了手机里的歌？\n・手机系统优先机制：如果您的手机后台驻留了音乐软件（哪怕处于暂停状态），手机微信放完语音后，手机系统会自动判定优先唤醒手机自带的音乐继续播放，并通过蓝牙传给车机播放，而绝不会自动切回车机之前放的歌。\n・若您当前只想听车机自带音乐，建议将手机后台的音乐 App 彻底划掉关闭。\n\n3. 听完手机语音后，如何继续听车机自带音乐？\n・听完微信/导航语音后，若想继续听车机自带音乐，只需随手按一下方向盘上的切歌/播放键，或在车机屏幕上轻触一下播放即可继续。\n\n4. 如何获得「语音播完自动无缝续播」的体验？\n・推荐使用手机蓝牙播放音乐：直接在手机上听歌 + 听微信语音，手机系统即可原生实现语音播完秒级恢复音乐。',
    tip: '听完手机语音想继续听车机音乐，随手按一下方向盘切歌键即可继续播放。',
    showCancel: false,
    confirmText: '我知道了'
  });
}

// ================= 多媒体音源管理与优先级调度 =================
const showReorderModal = ref(false);
const isReordering = ref(false);
const mediaScanning = ref(false);

// 模块级极速缓存：切页时 0 毫秒瞬间恢复，彻底告别白屏与卡顿等待
let _globalMediaAppsCache = null;
try {
  const local = localStorage.getItem('geely_cached_media_apps_list');
  if (local) {
    const parsed = JSON.parse(local);
    if (Array.isArray(parsed) && parsed.length > 0) {
      _globalMediaAppsCache = parsed;
    }
  }
} catch (e) {}

const mediaAppsList = ref(_globalMediaAppsCache || [
  { name: '手机蓝牙', pkg: 'com.android.bluetooth', isBluetooth: true }
]);

const currentPrimaryPkg = computed(() => {
  return store.vehicleAuto.vehicle_speed_autoplay_pkg || 'com.android.bluetooth';
});

const topMediaApps = computed(() => {
  const list = [...mediaAppsList.value];
  if (list.length >= 4) {
    return list.slice(0, 4);
  }
  const defaults = [
    { name: 'QQ音乐车机版', pkg: 'com.tencent.qqmusiccar', isBluetooth: false },
    { name: '网易云音乐车机版', pkg: 'com.netease.cloudmusiccar', isBluetooth: false },
    { name: '汽水音乐', pkg: 'com.qishi.music', isBluetooth: false }
  ];
  for (const def of defaults) {
    if (list.length >= 4) break;
    if (!list.some(x => x.pkg === def.pkg)) {
      list.push(def);
    }
  }
  return list.slice(0, 4);
});

function openReorderModal() {
  showReorderModal.value = true;
}

function closeReorderModal() {
  showReorderModal.value = false;
  showToast('多媒体排序已更新生效');
}

const primaryMediaName = computed(() => {
  const target = mediaAppsList.value.find(item => item.pkg === currentPrimaryPkg.value);
  if (target) return target.name;
  if (currentPrimaryPkg.value === 'com.android.bluetooth') return '手机蓝牙';
  if (currentPrimaryPkg.value === 'com.tencent.qqmusiccar') return 'QQ音乐车机版';
  if (currentPrimaryPkg.value === 'com.netease.cloudmusiccar') return '网易云音乐车机版';
  return currentPrimaryPkg.value || '手机蓝牙';
});

function getSavedMusicOrder() {
  try {
    const raw = localStorage.getItem('preferred_music_apps_order');
    if (raw) return JSON.parse(raw);
  } catch (e) {}
  return [];
}

function saveCurrentOrder(order) {
  localStorage.setItem('preferred_music_apps_order', JSON.stringify(order));
  try {
    bridge.call('setWheelControlStringSetting', 'preferred_music_apps_order', JSON.stringify(order));
  } catch (e) {}
  window.dispatchEvent(new CustomEvent('music-order-updated'));
}

// 官方主流车机音乐应用标准识别顺位 (QQ音乐 -> 网易云 -> 汽水 -> 酷我 -> 酷狗)
const OFFICIAL_MUSIC_SPECS = [
  { name: 'QQ音乐', pkgs: ['com.tencent.qqmusiccar', 'com.tencent.qqmusic'], defaultPkg: 'com.tencent.qqmusiccar' },
  { name: '网易云音乐', pkgs: ['com.netease.cloudmusiccar', 'com.netease.cloudmusic', 'com.netease.cloudmusic.iot'], defaultPkg: 'com.netease.cloudmusiccar' },
  { name: '汽水音乐', pkgs: ['com.qishi.music'], defaultPkg: 'com.qishi.music' },
  { name: '酷我音乐', pkgs: ['cn.kuwo.kwmusiccar', 'cn.kuwo.player'], defaultPkg: 'cn.kuwo.kwmusiccar' },
  { name: '酷狗音乐', pkgs: ['com.kugou.androidCar', 'com.kugou.android'], defaultPkg: 'com.kugou.androidCar' },
];

function loadMediaApps(force = false) {
  mediaScanning.value = true;
  try {
    let parsed = getInstalledMusicAppsCached(force);
    let installedList = [];
    if (parsed) {
      const isSystemBlacklist = (p) => {
        if (!p) return true;
        const low = p.toLowerCase().trim();
        return low === 'android' || 
               (low.startsWith('com.android.') && low !== 'com.android.bluetooth') ||
               low.startsWith('com.google.') ||
               low.includes('launcher') || 
               low.includes('settings') || 
               low.includes('inputmethod');
      };
      installedList = parsed.map(item => ({
        name: item.name || item.appName || item.pkg,
        pkg: item.pkg || item.packageName,
        isBluetooth: false
      })).filter(item => item.pkg && item.pkg !== 'com.android.bluetooth' && !isSystemBlacklist(item.pkg));
    }

    const savedOrder = getSavedMusicOrder();
    const bluetoothItem = { name: '手机蓝牙', pkg: 'com.android.bluetooth', isBluetooth: true };
    let orderedList = [];

    if (savedOrder && savedOrder.length > 0) {
      // 1. 若车主之前已手动调整并保存过顺序，严格遵从车主保存的历史偏好
      const map = new Map();
      map.set(bluetoothItem.pkg, bluetoothItem);
      for (const item of installedList) {
        map.set(item.pkg, item);
      }
      for (const pkg of savedOrder) {
        if (map.has(pkg)) {
          orderedList.push(map.get(pkg));
          map.delete(pkg);
        }
      }
      // 将新装但不在历史排序里的应用追加到末尾
      for (const item of map.values()) {
        orderedList.push(item);
      }
    } else {
      // 2. 首次使用/无自定义顺序：按车主规则智能全仓扫描排序
      // 步骤 A: 优先按官方顺位 (QQ音乐 -> 网易云 -> 汽水 -> 酷我 -> 酷狗) 匹配已装应用
      const detectedOfficial = [];
      for (const spec of OFFICIAL_MUSIC_SPECS) {
        const found = installedList.find(app => spec.pkgs.includes(app.pkg));
        if (found) {
          detectedOfficial.push({
            name: found.name || spec.name,
            pkg: found.pkg,
            isBluetooth: false
          });
        }
      }
      // 步骤 B: 收集其他未在官方顺位里的第三方媒体播放器
      const otherApps = installedList.filter(app => !detectedOfficial.some(x => x.pkg === app.pkg));

      const allDetectedMusic = [...detectedOfficial, ...otherApps];

      if (allDetectedMusic.length > 0) {
        // 扫到音乐应用：第 1 个音乐排在第 1 位作为默认首选，手机蓝牙排在第 2 位，其余音乐排在后面
        orderedList.push(allDetectedMusic[0]);
        orderedList.push(bluetoothItem);
        orderedList.push(...allDetectedMusic.slice(1));

        // 默认将扫到的第 1 个音乐置为激活首选（若当前未配置过）
        if (!store.vehicleAuto.vehicle_speed_autoplay_pkg) {
          store.vehicleAuto.vehicle_speed_autoplay_pkg = allDetectedMusic[0].pkg;
          try {
            bridge.call('setWheelControlStringSetting', 'vehicle_speed_autoplay_pkg', allDetectedMusic[0].pkg);
            localStorage.setItem('vehicle_speed_autoplay_app_name', allDetectedMusic[0].name);
          } catch (e) {}
        }
      } else {
        // 完全没有扫到音乐应用（毛坯车机）：手机蓝牙排第一位作为默认首选
        orderedList.push(bluetoothItem);
        if (!store.vehicleAuto.vehicle_speed_autoplay_pkg) {
          store.vehicleAuto.vehicle_speed_autoplay_pkg = bluetoothItem.pkg;
          try {
            bridge.call('setWheelControlStringSetting', 'vehicle_speed_autoplay_pkg', bluetoothItem.pkg);
            localStorage.setItem('vehicle_speed_autoplay_app_name', bluetoothItem.name);
          } catch (e) {}
        }
      }
    }

    mediaAppsList.value = orderedList;
    _globalMediaAppsCache = orderedList;
    try {
      localStorage.setItem('geely_cached_media_apps_list', JSON.stringify(orderedList));
    } catch (e) {}
  } catch (e) {
    mediaAppsList.value = [{ name: '手机蓝牙', pkg: 'com.android.bluetooth', isBluetooth: true }];
  } finally {
    mediaScanning.value = false;
  }
}

function rescanMediaApps() {
  mediaScanning.value = true;
  try {
    bridge.call('refreshInstalledApps');
  } catch (e) {}
  showToast('正在扫描车机已安装的音乐软件...');
  setTimeout(() => {
    loadMediaApps(true);
    showToast('媒体应用列表与音源已更新');
  }, 400);
}

function toggleReordering() {
  isReordering.value = !isReordering.value;
  if (!isReordering.value) {
    showToast('多媒体音源优先级已保存生效');
  }
}

function movePriority(index, delta) {
  const targetIndex = index + delta;
  if (targetIndex < 0 || targetIndex >= mediaAppsList.value.length) return;
  const list = [...mediaAppsList.value];
  const temp = list[index];
  list[index] = list[targetIndex];
  list[targetIndex] = temp;
  mediaAppsList.value = list;

  const newOrder = list.map(item => item.pkg);
  saveCurrentOrder(newOrder);

  // 第一项自动同步为整车首选
  if (list.length > 0) {
    const first = list[0];
    store.vehicleAuto.vehicle_speed_autoplay_pkg = first.pkg;
    try {
      bridge.call('setWheelControlStringSetting', 'vehicle_speed_autoplay_pkg', first.pkg);
      localStorage.setItem('vehicle_speed_autoplay_app_name', first.name);
    } catch (e) {}
  }
}

function setAsPrimary(item) {
  store.vehicleAuto.vehicle_speed_autoplay_pkg = item.pkg;
  try {
    bridge.call('setWheelControlStringSetting', 'vehicle_speed_autoplay_pkg', item.pkg);
    localStorage.setItem('vehicle_speed_autoplay_app_name', item.name);
  } catch (e) {}
  showToast(`已将「${item.name}」设为当前首选音源`);
}

function pinToTop(item) {
  const list = mediaAppsList.value.filter(a => a.pkg !== item.pkg);
  list.unshift(item);
  mediaAppsList.value = list;

  const newOrder = list.map(a => a.pkg);
  saveCurrentOrder(newOrder);

  store.vehicleAuto.vehicle_speed_autoplay_pkg = item.pkg;
  try {
    bridge.call('setWheelControlStringSetting', 'vehicle_speed_autoplay_pkg', item.pkg);
    localStorage.setItem('vehicle_speed_autoplay_app_name', item.name);
  } catch (e) {}
  showToast(`已将「${item.name}」置顶并设为首选音源`);
}

const connStatus = ref({
  bluetooth_enabled: false,
  bluetooth_connected: false,
  bluetooth_device_name: '未连接设备',
  wifi_enabled: false,
  wifi_connected: false,
  wifi_ssid: '未连接热点',
  car_ip: '127.0.0.1',
  eas_channel_active: false
});

function refreshConnectivity() {
  try {
    const raw = bridge.call('getConnectivityStatus');
    if (raw) {
      connStatus.value = typeof raw === 'string' ? JSON.parse(raw) : raw;
    }
  } catch (e) {}
}

function toggleBluetooth() {
  const next = !connStatus.value.bluetooth_enabled;
  connStatus.value.bluetooth_enabled = next;
  bridge.call('toggleBluetooth', next);
  setTimeout(refreshConnectivity, 1500);
}

// 原厂系统设置页入口：Java 侧已改为 UI 线程直启（不再卡 JS 线程）+ 显式指定唯一组件
// （消除系统「应用选择器」）+ 900ms 连点防抖。此处再加一道前端闸门：
// 旧版正是「点了没反应 → 车主再点一次 → 两个窗口叠出来」，闸门期间给即时反馈，
// 让车主不必、也无法重复点击。
let settingsLaunchLockUntil = 0;
function launchSystemSettingsPage(kind) {
  const now = Date.now();
  if (now < settingsLaunchLockUntil) return;   // 闸门内重复点击直接吞掉
  settingsLaunchLockUntil = now + 900;
  bridge.call(kind === 'bluetooth' ? 'openBluetoothSettings' : 'openWifiSettings');
  showToast(kind === 'bluetooth' ? '正在打开系统蓝牙设置...' : '正在打开系统 Wi-Fi 设置...');
}

function openBluetoothSettings() {
  launchSystemSettingsPage('bluetooth');
}

function toggleWifi() {
  const next = !connStatus.value.wifi_enabled;
  connStatus.value.wifi_enabled = next;
  bridge.call('toggleWifi', next);
  setTimeout(refreshConnectivity, 1500);
}

function openWifiSettings() {
  launchSystemSettingsPage('wifi');
}

function forceActivateBluetooth() {
  bridge.call('forceActivateBluetoothChannel');
  refreshConnectivity();
}

function testBluetoothAudio() {
  bridge.call('testBluetoothAudio');
}

// 切页首帧优先：桥调用一律延后到首帧绘制之后执行。
// getConnectivityStatus（内部 5+ 次蓝牙/WiFi binder IPC，含昂贵的 getBondedDevices）
// 是同步 JSBridge，写在 onMounted 里会阻塞「本页首次绘制」，
// 车主观感就是「点一下语音，要等一小会才切过去」。延后一帧后画面先出、数据随后到。
function afterFirstPaint(fn) {
  if (typeof requestAnimationFrame === 'function') {
    requestAnimationFrame(() => setTimeout(fn, 0));
  } else {
    setTimeout(fn, 0);
  }
}

// 轮询句柄必须持有：漏清就会多留一条同步跨端轮询（越用越卡的实测铁证）。
let connectivityTimer = null;

function stopConnectivityPolling() {
  if (connectivityTimer) {
    clearInterval(connectivityTimer);
    connectivityTimer = null;
  }
}

function startConnectivityPolling() {
  stopConnectivityPolling();
  // 连接状态变化很慢，10 秒一次足够；间隔拉长是为了让昂贵的 binder IPC
  // 少打断车主正在进行的操作。
  connectivityTimer = setInterval(refreshConnectivity, 10000);
}

function showAudioHelp() {
  openModal('confirm', {
    title: '【功能指南】车载音源优先级与智能调度',
    desc: '1. 首选音源锁定：支持将 QQ音乐、网易云音乐、酷狗等任意音乐软件指定为默认首选播放器。\\n\\n2. 智能顺序调度：当车速达标或方控切歌时，助手会按照您设定的优先级顺序依次尝试唤醒播放。\\n\\n3. 独立通道互不干扰：车门迎宾播报与车载语音采用独立通道，音源切换互不冲突。',
    tip: '点击右上角「调整优先级」可自由拖拽调整各音乐软件的先后顺序。',
    showCancel: false,
    confirmText: '我知道了'
  });
}

onMounted(() => {
  // 2. 异步分片调度：延后 30ms 执行，彻底不阻断组件首帧挂载与绘制。
  //    有本地缓存就不重扫 —— 扫描是全量应用查询，老车机上很贵。
  setTimeout(() => {
    if (!_globalMediaAppsCache || _globalMediaAppsCache.length <= 1) {
      loadMediaApps();
    }
  }, 30);

  // 3. 蓝牙/WiFi 连接状态是昂贵 Binder IPC，进一步错峰延后 100ms
  setTimeout(() => {
    refreshConnectivity();
    if (props.active) startConnectivityPolling();
  }, 100);
});

watch(() => props.active, (on) => {
  if (on) {
    refreshConnectivity();
    startConnectivityPolling();
  } else {
    stopConnectivityPolling();
  }
});

onBeforeUnmount(() => {
  stopConnectivityPolling();
  if (window.onSystemVolumeChanged) {
    delete window.onSystemVolumeChanged;
  }
});
</script>
