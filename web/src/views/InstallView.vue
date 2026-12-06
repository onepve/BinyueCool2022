<template>
  <div class="flex flex-col space-y-4">
    <SubTabs v-if="!initialTab && installTabs.length > 1" :tabs="installTabs" v-model="activeTab" />

    <!-- 特权安装通道：左列传包与主题三卡，右列白名单规范，一屏收尽 -->
    <div v-if="activeTab === 'channels'" class="grid grid-cols-[1.62fr_1fr] gap-4 items-stretch">

      <!-- 左列：三卡紧凑均分 -->
      <div class="flex flex-col space-y-2.5 min-w-0">

        <!-- 卡 1 车载原生文件管理（整卡点击） -->
        <div
          @click="openFileManager"
          class="rounded-3xl border-2 border-car-border p-3.5 shadow-2xl transition-all bg-car-card flex flex-col justify-between cursor-pointer hover:border-car-accent active:scale-[0.99] group flex-1 min-w-0"
        >
          <div class="flex items-center justify-between pb-1.5 border-b border-car-border">
            <div class="flex items-center space-x-2.5 min-w-0">
              <div class="text-[19px] font-black text-car-text tracking-wide group-hover:text-car-accent transition-colors whitespace-nowrap">
                车载原生文件管理
              </div>
              <HelpDot
                @click="openHelpModal('【功能指南】车载原生文件管理与安全安装规范', '1. 正规安装通道：\n把软件安装包放进车机 Download 文件夹后，点这里的卡片打开车机自带的原生文件管理，在里面点安装，系统就会正常放行。\n\n2. 为什么不用电脑工具强装：\n用电脑上的装机工具强行静默安装，容易导致软件闪退或白屏，通过原生文件管理点击安装才是最稳最正确的做法。', '传到车机的安装包，统一在原生文件管理里点击安装。')"
                title="查看本功能详细说明与核心原理"
              />
            </div>
            <span class="text-[12px] font-extrabold px-2.5 py-1 rounded-xl bg-car-item border border-car-border text-car-accent flex items-center space-x-1.5 whitespace-nowrap">
              <span>点击直接打开</span>
              <span class="text-[13px]">➔</span>
            </span>
          </div>
          <div class="text-[12.5px] text-car-sub font-bold leading-snug mt-1.5">
            勿用电脑工具强装，安装包放 <code class="px-1 rounded bg-car-item text-car-accent font-mono">Download</code> 后点此在原生文件管理里安装最稳。
          </div>
          <div class="mt-3 pt-3 border-t border-car-border flex items-center justify-between">
            <div class="flex items-center text-[13px] text-car-accent font-black min-w-0">
              <StatusDot class="mr-2" size="sm" color="ok" :glow-px="6" />
              <span class="truncate">已就绪 · 支持原厂安全安装放行</span>
            </div>
            <button
              @click.stop="openModal('cleanDownload')"
              class="h-[52px] px-5 bg-car-item border border-car-border hover:border-car-border-light text-car-sub hover:text-car-text font-black text-[13.5px] rounded-xl cursor-pointer shadow-sm transition-all whitespace-nowrap"
            >
              清理下载目录
            </button>
          </div>
        </div>

        <!-- 卡 2 局域网无线快传（整卡点击扫码） -->
        <div
          @click="showQrCode"
          class="rounded-3xl border-2 border-car-border p-3.5 shadow-2xl transition-all bg-car-card flex flex-col justify-between cursor-pointer hover:border-car-accent active:scale-[0.99] group flex-1 min-w-0"
        >
          <div class="flex items-center justify-between pb-1.5 border-b border-car-border">
            <div class="flex items-center space-x-2.5 min-w-0">
              <div class="text-[19px] font-black text-car-text tracking-wide group-hover:text-car-accent transition-colors whitespace-nowrap">
                局域网无线快传
              </div>
              <HelpDot
                @click="openHelpModal('【功能指南】手机无线局域网极速推包', '1. 手机免插线传包：\n请用手机开启热点，并让车机连接手机热点，再扫描屏幕二维码推包。\n\n2. 注意：\n车机自身开启的热点仅供手机上网使用，受原厂系统防火墙隔离，手机无法反向访问助手网页后台。\n\n3. 传完直接安装：\n传好的安装包会自动存在车机 Download 文件夹，接着点旁边的原生文件管理就能直接安装。', '手机开热点供车机连接，速度最快且最稳定。')"
                title="查看本功能详细说明与核心原理"
              />
            </div>
            <span class="text-[12px] font-extrabold px-2.5 py-1 rounded-xl bg-car-item border border-car-border text-car-accent flex items-center space-x-1.5 whitespace-nowrap">
              <span>点击扫码推包</span>
              <span class="text-[13px]">➔</span>
            </span>
          </div>
          <div class="text-[12.5px] text-car-sub font-bold leading-snug mt-1.5">
            手机开热点供车机连接，扫码即可把 APK 秒传到车机 Download 目录。
          </div>
          <div class="mt-3 pt-3 border-t border-car-border flex items-center justify-between">
            <div class="flex items-center text-[13px] text-car-sub font-mono font-bold min-w-0">
              <span class="whitespace-nowrap min-w-0 truncate">局域网 IP: {{ store.deviceInfo.car_ip ? store.deviceInfo.car_ip + ':8888' : '未连接热点' }}</span>
            </div>
            <span class="text-[13.5px] font-black text-car-accent group-hover:underline whitespace-nowrap">
              打开无线快传码 ➔
            </span>
          </div>
        </div>

        <!-- 卡 3 卡兔子主题通道（专家模式） -->
        <div
          @click="store.settings.expert_rabbit ? openRabbitGuideModal() : confirmUnlockExpert()"
          class="rounded-3xl border-2 border-car-border p-3.5 shadow-2xl transition-all bg-car-card flex flex-col justify-between cursor-pointer hover:border-car-accent active:scale-[0.99] group flex-1 min-w-0"
        >
          <div class="flex items-center justify-between pb-1.5 border-b border-car-border">
            <div class="flex items-center space-x-2.5 min-w-0">
              <div class="text-[19px] font-black text-car-text tracking-wide group-hover:text-car-accent transition-colors whitespace-nowrap">
                卡兔子主题通道
              </div>
              <HelpDot
                @click="openHelpModal('【功能指南】卡兔子主题通道 (专家模式)', '1. 主题替换高阶通道：\n用于通过原厂时钟屏保等主题方式注入第三方软件的高级功能。\n\n2. 使用建议：\n平时常规安装高德或音乐，优先使用上方的原生文件管理；仅在特殊玩法时按需使用。', '普通车主安装软件使用常规通道即可。')"
                title="查看本功能详细说明与核心原理"
              />
            </div>
            <span class="bg-car-item border-car-border text-car-text inline-flex items-center space-x-1.5 px-2.5 py-1 rounded-xl border border-car-border">
              <StatusDot size="sm" :color="store.settings.expert_rabbit ? 'accent' : 'ok'" />
              <span>{{ store.settings.expert_rabbit ? '专家模式已激活' : '专家模式安全锁定中' }}</span>
            </span>
          </div>
          <div class="text-[12.5px] text-car-sub font-bold leading-snug mt-1.5">
            {{ store.settings.expert_rabbit ? '已解除签名限制，可向原厂时钟屏保注入第三方应用。' : '解除地图与音乐签名限制，突破特定机型白名单。' }}
          </div>
          <div class="mt-3 pt-3 border-t border-car-border flex items-center justify-between">
            <span class="text-[12.5px] text-car-sub font-bold min-w-0 truncate">
              {{ store.settings.expert_rabbit ? '点击直接打开主题替换向导' : '点击按提示安全解锁专家模式' }}
            </span>
            <button
              @click.stop="confirmUnlockExpert"
              class="h-[50px] px-4 rounded-xl border font-black text-[13px] cursor-pointer transition-all shadow-sm flex items-center justify-center whitespace-nowrap"
              :class="store.settings.expert_rabbit ? 'bg-car-item border-car-border text-car-sub hover:text-car-text' : 'bg-car-item border-car-accent text-car-accent'"
            >
              {{ store.settings.expert_rabbit ? '恢复锁定' : '解锁专家模式' }}
            </button>
          </div>
        </div>
      </div>

      <!-- 右列：车载应用管理规范与白名单须知（精简单行，字号收小） -->
      <div ref="whitelistPanelRef" class="rounded-3xl border-2 border-car-border p-4 shadow-2xl bg-car-card flex flex-col min-w-0">
        <div class="flex flex-col space-y-1.5">
          <div class="flex items-center space-x-2 pb-1.5 border-b border-car-border">
            <span class="text-car-accent font-black text-[13px]">◆</span>
            <div class="text-[17px] font-black text-car-text tracking-wide">
              车载应用管理规范与白名单须知
            </div>
          </div>

          <div class="bg-car-item border border-car-border rounded-xl px-3 py-2 text-[13px] text-car-sub font-bold leading-relaxed">
            <span class="text-car-accent font-black">【1】</span>原厂商店运行会重置白名单，请先用甲壳虫等 ADB 工具把商店冻结。
          </div>

          <div class="bg-car-item border border-car-border rounded-xl px-3 py-2 text-[13px] text-car-sub font-bold leading-relaxed">
            <span class="text-car-accent font-black">【2】</span>安装包放 Download 目录，用原生文件管理点装最稳。
          </div>

          <div class="bg-car-item border border-car-border rounded-xl px-3 py-2 text-[13px] text-car-sub font-bold leading-relaxed">
            <span class="text-car-accent font-black">【3】</span>传包、直装、清理，全部在本页完成，无需外接电脑。
          </div>
        </div>

        <div class="flex-1 flex flex-col justify-evenly mt-2 min-h-0 min-w-0">
          <!-- 安装白名单放行（单向：只放行，不关闭） -->
          <div class="mt-2.5 pt-3 border-t border-car-border flex items-center justify-between">
            <div class="flex flex-col space-y-0.5 pr-2 min-w-0">
              <div class="flex items-center space-x-1.5">
                <StatusDot size="sm" :color="store.deviceInfo.whitelist ? 'ok' : 'warn'" />
                <span class="text-[14.5px] font-black text-car-text">第三方安装白名单</span>
              </div>
              <div class="text-[12.5px] text-car-sub font-bold leading-tight">
                {{ store.deviceInfo.whitelist ? '已放行，可自由安装第三方软件' : '未放行，第三方软件可能装不上' }}
              </div>
            </div>
            <button
              v-if="!store.deviceInfo.whitelist"
              @click.stop="confirmEnableWhitelist"
              class="h-[50px] px-3.5 rounded-xl border border-car-accent bg-car-item text-car-accent font-black text-[13px] cursor-pointer transition-all shadow-sm flex items-center justify-center whitespace-nowrap"
            >
              确认放行
            </button>
            <span v-else class="text-[12.5px] font-black text-car-accent whitespace-nowrap">已放行</span>
          </div>

          <!-- ADB 授权通道（白名单放行与按键抓取依赖此通道） -->
          <div class="mt-2.5 pt-3 border-t border-car-border flex items-center justify-between">
            <div class="flex flex-col space-y-0.5 pr-2 min-w-0">
              <div class="flex items-center space-x-1.5">
                <StatusDot size="sm" :color="store.deviceInfo.adb_master_switch === false ? 'sub' : 'ok'" />
                <span class="text-[14.5px] font-black text-car-text">ADB 授权通道</span>
              </div>
              <div class="text-[12.5px] text-car-sub font-bold leading-tight">
                {{ store.deviceInfo.adb_master_switch === false ? '已关闭，白名单与按键抓取不可用' : '已开启，供白名单放行与按键抓取使用' }}
              </div>
            </div>
            <button
              @click.stop="confirmToggleAdbSwitch"
              class="h-[50px] px-3.5 rounded-xl border font-black text-[13px] cursor-pointer transition-all shadow-sm flex items-center justify-center whitespace-nowrap"
              :class="store.deviceInfo.adb_master_switch === false ? 'bg-car-item border-car-border text-car-sub hover:text-car-text' : 'bg-car-item border-car-border text-car-accent'"
            >
              {{ store.deviceInfo.adb_master_switch === false ? '已关闭' : '已开启' }}
            </button>
          </div>

          <!-- 白名单常驻锁定确认条 -->
          <div class="mt-2.5 pt-3 border-t border-car-border flex items-center justify-between">
            <div class="flex flex-col space-y-0.5 pr-2 min-w-0">
              <div class="flex items-center space-x-1.5">
                <StatusDot size="sm" :color="store.settings.whitelist_permanent_lock ? 'ok' : 'sub'" />
                <span class="text-[14.5px] font-black text-car-text">商店已用 ADB 冻结 · 永久锁定白名单</span>
              </div>
              <div class="text-[12.5px] text-car-sub font-bold leading-tight">
                {{ store.settings.whitelist_permanent_lock ? '已确认，启动 0ms 免检直通' : '用 ADB 冻结商店后再确认锁定' }}
              </div>
            </div>
            <button
              @click.stop="confirmTogglePermanentLock"
              class="h-[50px] px-3.5 rounded-xl border font-black text-[13px] cursor-pointer transition-all shadow-sm flex items-center justify-center whitespace-nowrap"
              :class="store.settings.whitelist_permanent_lock ? 'bg-car-item border-car-border text-car-accent' : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
            >
              {{ store.settings.whitelist_permanent_lock ? '已锁定' : '确认锁定' }}
            </button>
          </div>

          <div class="mt-2.5 pt-4 border-t border-car-border flex items-center justify-between text-[11.5px] text-car-sub">
            <span>本地沙盒运行 · 无联网泄露风险</span>
            <span class="font-mono text-car-accent font-bold">GeelyOS HMI Safe Guard</span>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import SubTabs from '../components/SubTabs.vue';
import FeatureCard from '../components/FeatureCard.vue';
import StatusDot from '../components/StatusDot.vue';
import HelpDot from '../components/HelpDot.vue';
import { ref, watch, nextTick } from 'vue';
import { store, bridge, openModal, showToast } from '../store';
import { playTouchFeedback } from '../utils/sound';

const props = defineProps({
  initialTab: { type: String, default: '' }
});

const activeTab = ref(props.initialTab || 'channels');

// 顶栏白名单胶囊跳转过来时，自动把说明面板滚进视野，避免停在半截看不到白名单放行状态
const whitelistPanelRef = ref(null);
watch(() => store.focusWhitelistPanel, async (v) => {
  if (!v) return;
  await nextTick();
  const el = whitelistPanelRef.value;
  if (el && typeof el.scrollIntoView === 'function') {
    el.scrollIntoView({ behavior: 'smooth', block: 'center' });
  }
}, { immediate: false });
const installTabs = [
  { id: 'channels', name: '特权安装通道', tag: '文件/快传/主题/白名单' }
];

function openHelpModal(title, desc, tip) {
  openModal('confirm', {
    title,
    desc,
    tip: tip || '注：本功能带有独立状态防抖与安全保护，可按需随时开关。',
    showCancel: false,
    confirmText: '我知道了'
  });
}

function confirmTogglePermanentLock() {
  playTouchFeedback();
  if (store.deviceInfo.adb_master_switch === false) {
    showToast('系统特权通道未开启，该功能暂不可用');
    return;
  }
  const current = !!store.settings.whitelist_permanent_lock;
  if (!current) {
    openModal('confirm', {
      title: '【白名单永久放行】确认已用 ADB 冻结原厂商店？',
      desc: '您确认已用甲壳虫等 ADB 工具把吉利应用商店冻结（禁用）。开启后，助手将把白名单永久锁定为放行，下次开机或调出界面时跳过重复自检，0 毫秒直装！',
      tip: '【重要提示】原厂商店若仍在后台运行，会重置白名单导致放行失效，请先用 ADB 工具冻结它。',
      isDanger: false,
      confirmText: '确认已冻结并锁定',
      cancelText: '取消',
      onConfirm: () => {
        bridge.call('setWhitelistPermanentLock', true);
        store.settings.whitelist_permanent_lock = true;
        store.deviceInfo.whitelist = true;
        showToast('已开启白名单永久锁定！启动免检直通', 'success');
      }
    });
  } else {
    openModal('confirm', {
      title: '解除白名单永久锁定？',
      desc: '解除后将恢复为开机与启动自动探测模式，每次打开应用时将重新探测系统白名单状态。',
      tip: '日常使用建议始终保持锁定状态。',
      isDanger: true,
      confirmText: '确认解除锁定',
      cancelText: '取消',
      onConfirm: () => {
        bridge.call('setWhitelistPermanentLock', false);
        store.settings.whitelist_permanent_lock = false;
        showToast('已恢复为自动探测模式');
      }
    });
  }
}

function confirmEnableWhitelist() {
  playTouchFeedback();
  if (store.deviceInfo.adb_master_switch === false) {
    showToast('系统特权通道未开启，该功能暂不可用');
    return;
  }
  if (store.deviceInfo.whitelist) {
    // 白名单只放行不关闭，已放行时再点不产生任何动作
    showToast('白名单已处于放行状态', 'info');
    return;
  }
  openModal('confirm', {
    title: '确认放行第三方安装白名单',
    desc: '系统将写入 sys.jsbd.apk_verify=1 属性，解除系统原生对第三方软件签名的限制。放行后请配合整车冷重启确保生效。',
    tip: '白名单放行后请保持常开，本车不提供关闭入口。',
    confirmText: '确认放行',
    onConfirm: () => {
      bridge.call('enableWhitelistOnly');
      store.deviceInfo.whitelist = true;
      showToast('第三方安装白名单已放行', 'success');
    }
  });
}

function confirmToggleAdbSwitch() {
  playTouchFeedback();
  const next = store.deviceInfo.adb_master_switch === false;
  openModal('confirm', {
    title: next ? '开启 ADB 授权通道' : '关闭 ADB 授权通道',
    desc: next
      ? '开启后，助手才能通过本机 ADB 通道写入白名单属性（sys.jsbd.apk_verify=1）并执行方向盘按键码抓取。'
      : '关闭后，白名单放行与方向盘按键码抓取都将无法执行，已放行状态不会回退。确认关闭？',
    tip: '本车型无需借助 ADB 做任何外部操作，此处仅控制上述两项功能是否可用。',
    isDanger: !next,
    confirmText: next ? '确认开启' : '确认关闭',
    onConfirm: () => {
      bridge.call('setAdbMasterSwitchEnabled', next);
      store.deviceInfo.adb_master_switch = next;
      showToast(next ? 'ADB 授权通道已开启' : 'ADB 授权通道已关闭', 'success');
    }
  });
}

function confirmUnlockExpert() {
  playTouchFeedback();
  if (store.settings.expert_rabbit) {
    store.settings.expert_rabbit = false;
    bridge.call('setSetting', 'expert_rabbit', false);
    showToast('已恢复安全锁定防护');
    return;
  }

  try {
    bridge.call('prepareThemeAssets');
  } catch (e) {}

  openModal('confirm', {
    title: '【风险提示】解锁专家模式',
    desc: '专家模式会解除安装安全限制，允许向车机屏保主题注入第三方应用；设置不当可能导致屏保黑屏或闪退。执行前请务必车辆停稳并挂入 P 挡，严禁行驶途中操作。是否确认解锁？',
    tip: '【安全建议】普通车友建议使用精选推荐应用，稳定省心；解锁后可随时在此一键恢复锁定。',
    isDanger: true,
    countdown: 5,
    confirmText: '已停稳，确认解锁',
    onConfirm: () => {
      store.settings.expert_rabbit = true;
      bridge.call('setSetting', 'expert_rabbit', true);
      showToast('专家模式已成功激活！高级注入工具箱已解锁', 'success');
    }
  });
}

function openRabbitGuideModal() {
  playTouchFeedback();
  store.modals.rabbitInstall = true;
}

function openFileManager() {
  playTouchFeedback();
  bridge.call('openFileManager');
  showToast('正在打开车机原生文件管理...');
}

function showQrCode() {
  playTouchFeedback();
  openModal('qrCode');
}
</script>
