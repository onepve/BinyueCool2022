<template>
  <ModalWrapper 
    :show="store.modals.about" 
    title="关于与版本信息" 
    :badge="isBeta ? 'Beta' : '正式版'"
    maxWidthClass="max-w-[960px]"
    @close="closeModal('about')"
  >
    <template #header-actions>
      <!-- 实车屏幕参数紧凑徽章 (纯粹展示非点击按钮，置于右上角关闭按钮左侧) -->
      <div class="h-[48px] px-3 rounded-xl bg-car-item border border-car-border flex items-center space-x-1.5 text-[13px] text-car-sub shadow-sm select-none">
        <span class="font-bold text-car-text">实车屏幕:</span>
        <span class="font-mono font-bold text-car-text">{{ screenInfo.size }}</span>
        <span class="text-car-border">|</span>
        <span class="font-mono font-bold text-car-text">{{ screenInfo.dpi }}</span>
      </div>
    </template>

    <div class="flex flex-col space-y-3.5">
      <!-- 品牌、版本与 5 连击彩蛋区域 (极简精致，高度缩减，释放视口空间) -->
      <div class="py-3.5 px-5 rounded-2xl bg-car-item border-2 border-car-border flex flex-col items-center justify-center text-center shadow-md relative">
        <div class="flex items-center space-x-3 mb-1">
          <span class="text-[25px] font-black text-car-text">缤越COOL (BinyueCool2022)</span>
          <span 
            @click="handleVersionClick"
            class="text-[14px] px-3 py-1 rounded-full bg-car-card text-car-text font-black border border-car-border cursor-pointer hover:border-car-border-light transition-all shadow-sm select-none"
          >
            v{{ displayVersion }}
          </span>
          <span 
            v-if="isBeta"
            class="text-[11px] px-2.5 py-0.5 rounded-full bg-amber-500/20 text-amber-400 border border-amber-500/40 font-black tracking-wider shadow-sm flex items-center"
          >
            <StatusDot size="xxs" color="warnSoft" class="mr-1.5" :glow="false" pulse />
            BETA
          </span>
        </div>

        <span class="text-[14px] text-car-sub font-bold">
          吉利缤越 COOL 2022 款专车打造，只在本车型开发与实测
        </span>
      </div>

      <!-- 内测特权卡片 (仅在测试通道激活时展示，切回正式通道自动隐藏) -->
      <div v-if="isTester && useBetaChannel" class="p-5 rounded-2xl bg-car-card border border-car-border flex flex-col space-y-3">
        <div class="flex items-center justify-between">
          <div class="flex flex-col">
            <span class="text-[16.5px] font-black text-car-text flex items-center">
              开发者与内测特权身份
            </span>
            <span class="text-[13.5px] text-car-sub font-bold mt-0.5">
              已激活内测特权：支持在测试通道 (Beta) 与正式通道 (Release) 之间自由切换
            </span>
          </div>

          <!-- 通道切换大按钮 -->
          <button 
            @click="toggleBetaChannel"
            :class="[
              'h-[52px] px-5 rounded-xl border-2 font-black text-[15.5px] cursor-pointer transition-all shadow-sm flex items-center',
              useBetaChannel 
                ? 'bg-amber-500/20 border-amber-500 text-amber-400' 
                : 'bg-car-item border-car-border text-car-sub'
            ]"
          >
            <span>{{ useBetaChannel ? '测试通道 (Beta)' : '正式通道 (Release)' }}</span>
          </button>
        </div>

        <!-- 测试通道说明与独立检查按钮 -->
        <div v-if="useBetaChannel" class="pt-3 border-t border-car-border flex items-center justify-between">
          <span class="text-[13.5px] text-amber-300 font-bold">
            当前处于测试通道：将优先接收前沿功能实验固件包与内测修复。
          </span>
          <button 
            @click="checkBetaUpdateManually"
            class="h-[52px] px-6 rounded-2xl bg-car-item border-2 border-car-accent text-car-text font-black text-[16px] cursor-pointer hover:bg-car-card transition-all shrink-0"
          >
            检查测试通道更新
          </button>
        </div>
      </div>

      <!-- 永久免费承诺与安全免责底线 (原开屏说明完整常驻收纳) -->
      <div class="grid grid-cols-1 md:grid-cols-2 gap-3.5">
        <div class="p-4 rounded-2xl bg-car-card border border-car-border flex flex-col justify-between">
          <div class="flex items-center space-x-2 text-[16px] font-black text-car-text">
            <span class="text-emerald-400" style="color: var(--text-main);">🛡️</span>
            <span>永久承诺 · 纯净免费</span>
          </div>
          <div class="text-[13.5px] text-car-sub font-bold leading-relaxed mt-2">
            吉利缤越 COOL 2022 款专车打造，完全免费使用，承诺 <b class="text-car-text">0 广告、0 诱导充值、0 功能锁死</b>。
          </div>
        </div>
        <div class="p-4 rounded-2xl bg-car-card border border-car-border flex flex-col justify-between">
          <div class="flex items-center space-x-2 text-[16px] font-black text-car-text">
            <span class="text-amber-400" style="color: var(--text-main);">⚠️</span>
            <span>安全与免责底线</span>
          </div>
          <div class="text-[13.5px] text-car-sub font-bold leading-relaxed mt-2">
            各项功能直接与车辆系统联动。请务必在 <b class="text-car-accent">安全停车（P 挡）</b> 下配置，行车途中严禁分心操作屏幕。
          </div>
        </div>
      </div>

      <!-- 赞赏与车友交流支持 -->
      <div class="p-5 rounded-2xl bg-car-card border border-car-border flex items-center justify-between">
        <div class="flex items-center space-x-5">
          <div class="p-2 bg-[var(--bg-modal)] rounded-2xl shadow-md border border-car-border shrink-0">
            <img :src="rewardQrImg" alt="微信赞赏码" class="w-24 h-24 rounded-lg object-contain block" />
          </div>
          <div class="flex flex-col space-y-1">
            <span class="text-[17px] font-black text-car-text flex items-center">
              微信扫码赞赏支持与车友交流
            </span>
            <span class="text-[13.5px] text-car-sub font-bold">
              业余个人开发与长期维护不易，若缤越COOL对您有帮助，欢迎微信扫码赞赏支持！
            </span>
            <div class="flex items-center space-x-4 pt-1 text-[13.5px] text-car-sub">
              <span>作者: <b class="text-car-text">迷失</b></span>
              <span>车友交流 QQ 群: <b class="text-car-accent font-mono font-black text-[14.5px]">564654011</b></span>
            </div>
          </div>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="flex items-center justify-between w-full">
        <!-- 左侧单行操作按钮组 (靠主驾侧方便盲操点击，顺序原样保持：强制重新下载 + 检查版本更新) -->
        <div class="flex items-center space-x-2.5">
          <button 
            @click="forceDownloadCurrent"
            class="min-h-[54px] px-5 bg-car-item border-2 border-car-border rounded-xl text-car-sub hover:text-car-text font-black text-[15.5px] cursor-pointer hover:border-car-border-light shadow-sm"
          >
            强制重新下载
          </button>
          <button 
            @click="checkUpdate"
            class="min-h-[54px] px-6 bg-car-item border-2 border-car-accent rounded-xl text-car-text font-black text-[16.5px] cursor-pointer hover:border-car-accent shadow-md"
          >
            检查版本更新
          </button>
        </div>

        <!-- 右侧操作项：自动检查更新胶囊开关 (车规标准 54px 高度对齐) -->
        <!-- active-state:button 这是「开/关」状态开关，不是多选一选项卡：
             同屏只有它一个，整圈醒目才是对的，若改成左侧条反而看不出开关状态。 -->
        <button 
          @click="toggleAutoCheckUpdate"
          :class="[
            'h-[54px] px-4 rounded-xl border-2 font-black text-[15px] cursor-pointer transition-all shadow-sm flex items-center space-x-2 select-none',
            autoCheckUpdateEnabled 
              ? 'bg-car-item border-car-accent text-car-accent' 
              : 'bg-car-card border-car-border text-car-sub hover:border-car-border-light'
          ]"
          title="点击切换是否自动检测更新"
        >
          <!-- 铁律：StatusDot 的色名只有 ok/warn/err/info/off/offDim/accent/sub/border，
               以前这里传 'success'/'neutral' 属于不存在的键，查表回退成默认的绿色，
               所以关掉之后胶囊依然是绿的。必须用真实存在的语义名。 -->
          <StatusDot size="xs" :color="autoCheckUpdateEnabled ? 'ok' : 'off'" class="mr-0.5" :glow="autoCheckUpdateEnabled" />
          <span>自动检查更新: <b>{{ autoCheckUpdateEnabled ? '开启' : '关闭' }}</b></span>
        </button>
      </div>
    </template>
  </ModalWrapper>
</template>

<script setup>
import { ref, computed, watch } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import StatusDot from '../StatusDot.vue';
import rewardQrImg from '../../assets/img_reward_code.webp';
import { store, bridge, closeModal, openModal, showToast } from '../../store';

const autoCheckUpdateEnabled = ref(localStorage.getItem('geely_auto_check_update') !== 'false');
const isTester = ref(localStorage.getItem('geely_tester_unlocked') === 'true');
const useBetaChannel = ref(localStorage.getItem('geely_use_beta_channel') === 'true');

let versionClickCount = 0;
let lastVersionClickTime = 0;

const displayVersion = computed(() => store.deviceInfo.version || __APP_VERSION__);
const isBeta = computed(() => {
  const ver = (store.deviceInfo.version || '').toLowerCase();
  return ver.includes('beta');
});

// 真实屏幕参数：屏幕参数是固定值 —— 每次车机上电 Java 侧只采集一次（2026-09-18 用户定案），
// 弹窗响应式跟进显示 + localStorage 缓存秒显（重启也能立刻显示上次参数），严禁反复轮询
const SCREEN_CACHE_KEY = 'geely_screen_info_cache';
const screenInfo = ref({
  size: '读取中...',
  dpi: '读取中...',
  appBounds: '读取中...',
  wm: ''
});

function applyScreenInfo(di) {
  if (!di || !(di.screen_size || di.screen_real_size)) return false;
  const next = {
    size: di.screen_size && di.screen_size !== '未知'
      ? di.screen_size
      : (di.screen_real_size || '未知'),
    dpi: di.screen_density || (di.screen_density_dpi ? di.screen_density_dpi + ' dpi' : '未知'),
    appBounds: di.screen_app_bounds || '未知',
    wm: di.screen_wm || ''
  };
  screenInfo.value = next;
  try { localStorage.setItem(SCREEN_CACHE_KEY, JSON.stringify(next)); } catch (e) {}
  return true;
}

applyScreenInfo(store.deviceInfo || {});
if (screenInfo.value.size === '读取中...') {
  // 启动采集尚未到达或失败：先回显上次上电的缓存（参数固定，直接秒显）
  try {
    const cached = JSON.parse(localStorage.getItem(SCREEN_CACHE_KEY) || 'null');
    if (cached && cached.size) screenInfo.value = cached;
  } catch (e) {}
  // 首次运行且无任何缓存：兜底拉取一次（仍遵循「只抓一次」原则）
  if (!localStorage.getItem(SCREEN_CACHE_KEY)) {
    try {
      const raw = bridge.call('getDeviceInfo');
      if (raw) applyScreenInfo(typeof raw === 'string' ? JSON.parse(raw) : raw);
    } catch (e) {}
  }
}
watch(
  () => [store.deviceInfo.screen_size, store.deviceInfo.screen_real_size, store.deviceInfo.screen_density, store.deviceInfo.screen_app_bounds],
  () => { applyScreenInfo(store.deviceInfo || {}); }
);

function handleVersionClick() {
  const now = Date.now();
  if (now - lastVersionClickTime > 2000) {
    versionClickCount = 0;
  }
  lastVersionClickTime = now;
  versionClickCount++;

  const REMAIN_THRESHOLD = 5;
  const NEED_TOTAL = 11;
  if (versionClickCount >= NEED_TOTAL) {
    versionClickCount = 0;
    isTester.value = true;
    store.isTester = true;
    localStorage.setItem('geely_tester_unlocked', 'true');
    useBetaChannel.value = true;
    localStorage.setItem('geely_use_beta_channel', 'true');
    showToast('👑 恭喜解锁内测特权！已开启高级定制手势与测试通道', 'success');
  } else if (versionClickCount >= NEED_TOTAL - REMAIN_THRESHOLD) {
    const left = NEED_TOTAL - versionClickCount;
    showToast(`再点击 ${left} 次解锁内测特权`);
  }
}

function toggleBetaChannel() {
  if (useBetaChannel.value) {
    useBetaChannel.value = false;
    isTester.value = false;
    store.isTester = false;
    localStorage.setItem('geely_use_beta_channel', 'false');
    localStorage.setItem('geely_tester_unlocked', 'false');
    showToast('已恢复为【正式通道 (Release)】，特权身份已锁定隐藏');
  } else {
    useBetaChannel.value = true;
    localStorage.setItem('geely_use_beta_channel', 'true');
    showToast('已切换至【测试通道 (Beta)】');
  }
}

function checkBetaUpdateManually() {
  window._manualCheckUpdateActive = true;
  setTimeout(() => { window._manualCheckUpdateActive = false; }, 15000);
  showToast('正在向测试通道检索最新实验包...');
  try {
    bridge.call('checkBetaUpdate');
  } catch (e) {}
}

function checkUpdate() {
  window._manualCheckUpdateActive = true;
  setTimeout(() => { window._manualCheckUpdateActive = false; }, 15000);
  showToast('正在检查最新版本...');
  try {
    if (useBetaChannel.value) {
      bridge.call('checkBetaUpdate');
    } else {
      bridge.call('checkUpdate');
    }
  } catch (e) {}
}

function forceDownloadCurrent() {
  showToast('正在获取云端完整安装包...');
  try {
    bridge.call('forceCheckUpdate', useBetaChannel.value);
  } catch (e) {}
}

function toggleAutoCheckUpdate() {
  autoCheckUpdateEnabled.value = !autoCheckUpdateEnabled.value;
  localStorage.setItem('geely_auto_check_update', String(autoCheckUpdateEnabled.value));
  showToast(autoCheckUpdateEnabled.value ? '已开启【自动检测更新】' : '已关闭【自动检测更新】');
}

function openReward() {
  openModal('reward');
}

function handleGuideAction() {
  closeModal('about');
  if (isBeta.value) {
    try {
      window.dispatchEvent(new CustomEvent('open-geek-install-guide'));
    } catch (e) {}
  } else {
    openModal('blogGuide');
  }
}
</script>
