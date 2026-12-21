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
              @click="openMusicPicker"
 class="min-h-[50px] px-4 rounded-xl border border-car-border bg-car-card hover:border-car-border-light text-car-text font-black text-[14px] cursor-pointer flex items-center space-x-1.5 shadow-sm whitespace-nowrap disabled:opacity-50"
              :disabled="mediaScanning"
            >
              <span>选择音源</span>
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
            <span
              class="px-1.5 py-0.5 text-[10.5px] rounded bg-car-card border font-black shrink-0"
              :class="item.source === 'manual' ? 'border-car-accent text-car-accent' : 'border-car-border text-car-sub'"
            >{{ item.source === 'manual' ? '手动' : '自带' }}</span>
          </button>
        </div>
        <div v-if="mediaAppsList.length > 8" class="text-[12.5px] font-bold text-car-sub -mt-1">
          还有 {{ mediaAppsList.length - 8 }} 个音源，点「选择音源」可看全部
        </div>

        <!-- 底部提示 -->
        <div class="pt-3 border-t border-car-border flex items-center justify-between text-car-sub">
          <div class="text-[12.5px] font-bold">
            播放规则：行车车速达标或方向盘切歌时优先播放首选音源；音源不够用就点「选择音源」自己加（自带的是自动扫到的，手动加的不受扫描规则限制），先后顺序点「调整优先级」。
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
import { ref, computed, onMounted, onBeforeUnmount } from 'vue';
import FeatureCard from '../components/FeatureCard.vue';
import HelpDot from '../components/HelpDot.vue';
import { store, bridge, openModal, showToast } from '../store';
import { BLUETOOTH_PKG, isSystemShellPkg, readHiddenList, readManualList } from '../utils/musicSources';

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

// 卡片上最多摆 8 个（两排），再多的在「选择音源」里看
const topMediaApps = computed(() => mediaAppsList.value.slice(0, 8));

function openMusicPicker() {
  openModal('appSelect', { keyTarget: 'music_picker' });
}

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

// 自带音源原始列表（AppCatalog 自动扫描那套规则的结果），单独缓存一份，别和排好序的清单混在一起
function getAutoMusicRaw(force) {
  if (!force) {
    try {
      const raw = localStorage.getItem('geely_auto_music_apps_raw_v2');
      if (raw) {
        const arr = JSON.parse(raw);
        if (Array.isArray(arr)) return arr;
      }
    } catch (e) {}
  }
  try {
    const raw = bridge.call('getInstalledMusicAppsJson');
    const arr = raw ? (typeof raw === 'string' ? JSON.parse(raw) : raw) : [];
    if (Array.isArray(arr)) {
      try { localStorage.setItem('geely_auto_music_apps_raw_v2', JSON.stringify(arr)); } catch (e) {}
      return arr;
    }
  } catch (e) {}
  return [];
}

function loadMediaApps(force = false) {
  mediaScanning.value = true;
  try {
    const rawAuto = getAutoMusicRaw(force);
    const autoAll = rawAuto.map(item => ({
      name: item.name || item.appName || item.pkg || item.packageName,
      pkg: item.pkg || item.packageName,
      source: 'auto',
      isBluetooth: false
    })).filter(item => item.pkg && item.pkg !== BLUETOOTH_PKG && !isSystemShellPkg(item.pkg));

    const hidden = new Set(readHiddenList());
    const manualList = readManualList().map(m => ({ name: m.name || m.pkg, pkg: m.pkg, source: 'manual', isBluetooth: false }));
    const manualPkgs = new Set(manualList.map(m => m.pkg));

    // 自带音源：去掉车主手动取消勾选的
    const autoItems = autoAll.filter(a => !hidden.has(a.pkg));

    // 官方主流车机音乐应用标准识别顺位 (QQ音乐 -> 网易云 -> 汽水 -> 酷我 -> 酷狗)
    const OFFICIAL_MUSIC_SPECS = [
      { name: 'QQ音乐', pkgs: ['com.tencent.qqmusiccar', 'com.tencent.qqmusic'], defaultPkg: 'com.tencent.qqmusiccar' },
      { name: '网易云音乐', pkgs: ['com.netease.cloudmusiccar', 'com.netease.cloudmusic', 'com.netease.cloudmusic.iot'], defaultPkg: 'com.netease.cloudmusiccar' },
      { name: '汽水音乐', pkgs: ['com.qishi.music'], defaultPkg: 'com.qishi.music' },
      { name: '酷我音乐', pkgs: ['cn.kuwo.kwmusiccar', 'cn.kuwo.player'], defaultPkg: 'cn.kuwo.kwmusiccar' },
      { name: '酷狗音乐', pkgs: ['com.kugou.androidCar', 'com.kugou.android'], defaultPkg: 'com.kugou.androidCar' },
    ];
    const detectedOfficial = [];
    for (const spec of OFFICIAL_MUSIC_SPECS) {
      const found = autoItems.find(app => spec.pkgs.includes(app.pkg));
      if (found && !detectedOfficial.some(x => x.pkg === found.pkg)) {
        detectedOfficial.push({ name: found.name || spec.name, pkg: found.pkg, source: 'auto', isBluetooth: false });
      }
    }
    const otherAuto = autoItems.filter(app => !detectedOfficial.some(x => x.pkg === app.pkg));
    const autoMusic = [...detectedOfficial, ...otherAuto];

    const bluetoothItem = { name: '手机蓝牙', pkg: BLUETOOTH_PKG, isBluetooth: true, source: 'auto' };

    // 默认顺序：扫到的第 1 个音乐排第 1，手机蓝牙排第 2，其余音乐排后面；手动添加的接在最后
    let defaultOrder = [];
    if (autoMusic.length > 0) {
      defaultOrder = [autoMusic[0], bluetoothItem, ...autoMusic.slice(1)];
    } else {
      defaultOrder = [bluetoothItem];
    }
    for (const m of manualList) {
      if (!defaultOrder.some(x => x.pkg === m.pkg)) defaultOrder.push(m);
    }
    // 车主自己勾过的（哪怕也在自带里）标成「手动」
    for (const item of defaultOrder) {
      if (manualPkgs.has(item.pkg)) item.source = 'manual';
    }

    const savedOrder = getSavedMusicOrder();
    let orderedList = [];
    if (savedOrder && savedOrder.length > 0) {
      // 车主保存过顺序：严格照他保存的来，新冒出来的音源追加到末尾
      const map = new Map(defaultOrder.map(i => [i.pkg, i]));
      for (const pkg of savedOrder) {
        if (map.has(pkg)) {
          orderedList.push(map.get(pkg));
          map.delete(pkg);
        }
      }
      for (const item of map.values()) orderedList.push(item);
    } else {
      orderedList = defaultOrder;
      // 默认把第 1 个音源设为当前首选（若当前未配置过）
      if (!store.vehicleAuto.vehicle_speed_autoplay_pkg && orderedList.length > 0) {
        const first = orderedList[0];
        store.vehicleAuto.vehicle_speed_autoplay_pkg = first.pkg;
        try {
          bridge.call('setWheelControlStringSetting', 'vehicle_speed_autoplay_pkg', first.pkg);
          localStorage.setItem('vehicle_speed_autoplay_app_name', first.name);
        } catch (e) {}
      }
    }

    mediaAppsList.value = orderedList;
    _globalMediaAppsCache = orderedList;
    try {
      localStorage.setItem('geely_cached_media_apps_list', JSON.stringify(orderedList));
    } catch (e) {}

    // 当前首选被移出清单了：自动落到清单第一位，并提示一声
    const primary = store.vehicleAuto.vehicle_speed_autoplay_pkg;
    if (primary && orderedList.length > 0 && !orderedList.some(i => i.pkg === primary)) {
      const next = orderedList[0];
      store.vehicleAuto.vehicle_speed_autoplay_pkg = next.pkg;
      try {
        bridge.call('setWheelControlStringSetting', 'vehicle_speed_autoplay_pkg', next.pkg);
        localStorage.setItem('vehicle_speed_autoplay_app_name', next.name);
      } catch (e) {}
      showToast(`原来首选的音源已移出清单，已自动换成「${next.name}」`);
    }
  } catch (e) {
    mediaAppsList.value = [{ name: '手机蓝牙', pkg: BLUETOOTH_PKG, isBluetooth: true, source: 'auto' }];
  } finally {
    mediaScanning.value = false;
  }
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


function showAudioHelp() {
  openModal('confirm', {
    title: '【功能指南】车载音源优先级与智能调度',
    desc: '1. 首选音源锁定：支持将 QQ音乐、网易云音乐、酷狗等任意音乐软件指定为默认首选播放器。\\n\\n2. 智能顺序调度：当车速达标或方控切歌时，助手会按照您设定的优先级顺序依次尝试唤醒播放。\\n\\n3. 独立通道互不干扰：车门迎宾播报与车载语音采用独立通道，音源切换互不冲突。',
    tip: '点击右上角「调整优先级」可自由拖拽调整各音乐软件的先后顺序。',
    showCancel: false,
    confirmText: '我知道了'
  });
}

// 在「选择音源」里勾选/取消后，回来重新拼一遍清单
function onSourcesUpdated() {
  loadMediaApps(false);
}

onMounted(() => {
  window.addEventListener('music-sources-updated', onSourcesUpdated);
  // 2. 异步分片调度：延后 30ms 执行，彻底不阻断组件首帧挂载与绘制。
  //    有本地缓存就不重扫 —— 扫描是全量应用查询，老车机上很贵。
  setTimeout(() => {
    if (!_globalMediaAppsCache || _globalMediaAppsCache.length <= 1) {
      loadMediaApps();
    }
  }, 30);

});

onBeforeUnmount(() => {
  window.removeEventListener('music-sources-updated', onSourcesUpdated);
  if (window.onSystemVolumeChanged) {
    delete window.onSystemVolumeChanged;
  }
});
</script>
