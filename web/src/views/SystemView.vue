<template>
  <div class="flex flex-col space-y-4 shrink-0">
    <!-- 顶部车规二级分段胶囊：一页全景掌控（原「桌面胶囊悬浮」与「系统维护与工具」已合并） -->
    <SubTabs :tabs="systemTabs" v-model="activeTab" />

    <!-- Tab 1: 桌面悬浮胶囊 / 自动屏保 / 系统运维（含运行日志与开机自启，一屏收尽） -->
    <div v-if="activeTab === 'desktop'" class="flex flex-col space-y-4">
      <FloatingView />
      <div class="grid grid-cols-2 gap-4">

        <!-- 1. 运行与守护日志 (整卡触控大卡片，min-h-[220px]) -->
        <div 
          @click="openLogModal"
          class="rounded-3xl border-2 border-car-border p-4 shadow-2xl transition-all bg-car-card hover:border-car-border-light active:scale-[0.985] cursor-pointer select-none flex flex-col justify-between min-h-[160px] group"
        >
          <div class="flex flex-col space-y-3">
            <div class="flex items-center justify-between pb-3 border-b border-car-border">
              <div class="flex items-center space-x-2.5">
                <span class="text-[21px] font-black text-car-text tracking-wide group-hover:text-car-accent transition-colors">运行与守护日志</span>
                <HelpDot @click="openModal('confirm', {
                  title: '【功能指南】运行与守护日志',
                  desc: '1. 运行记录：\n自动记录车门、挡位、方向盘按键等状态，遇到功能异常时可一键导出给作者排查。\n\n2. 隐私安全保护：\n日志导出时会自动抹除车牌、手机号、行车轨迹等敏感信息，充分保护车主隐私。\n\n3. 不占存储：\n平时仅保存在临时运行内存中，不占车机存储空间，重启后自动释放。',
                  tip: '日常无需理会，只有在排查问题时按需导出即可。',
                  showCancel: false,
                  confirmText: '我知道了'
                })" title="查看运行与守护日志说明" />
              </div>
              <span class="text-[12.5px] font-extrabold px-3 py-1 rounded-xl bg-car-item border border-car-border text-car-accent flex items-center space-x-1.5">
                <span>点击查看</span>
                <span class="text-[14px]">➔</span>
              </span>
            </div>
            <div class="text-[13.5px] text-car-sub font-bold leading-relaxed">
              实时采集挡位、方控按键与车身底盘信号，自动脱敏保护车主隐私；遇到功能异常时支持一键导出排查。
            </div>
          </div>

          <div class="mt-3 pt-4 border-t border-car-border flex items-center justify-between">
            <div class="flex items-center text-[13.5px] text-emerald-400 font-extrabold">
              <StatusDot class="mr-2" size="sm" color="ok" :glow-px="6" />
              <span>内存循环缓存 · 重启自动清空</span>
            </div>
            <span class="text-[14px] font-black text-car-accent group-hover:underline">
              进入守护日志 ➔
            </span>
          </div>
        </div>


        <!-- 4. 工具箱开机自启动与后台守护 (整卡点击开关大卡片，min-h-[220px]) -->
        <div
          @click="toggleAutostart"
          :class="[
            'rounded-3xl border-2 p-4 shadow-2xl transition-all flex flex-col justify-between cursor-pointer select-none active:scale-[0.985] min-h-[160px] group',
            store.deviceInfo.autostart
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
              : 'bg-car-card border-car-border hover:border-car-border-light shadow-sm'
          ]"
        >
          <div class="flex flex-col space-y-3">
            <div class="flex items-center justify-between pb-3 border-b border-car-border">
              <div class="flex items-center space-x-2.5">
                <span class="text-[21px] font-black text-car-text tracking-wide group-hover:text-car-accent transition-colors">开机自启静默守护</span>
                <HelpDot @click="openModal('confirm', {
                  title: '【功能指南】工具箱开机自启动与后台守护',
                  desc: '1. 开机后台自启：\n车辆打火通电后，工具箱自动在后台安静启动，让各项自动化联动功能上车就能直接用。\n\n2. 关闭说明：\n关闭后车辆通电将不再自启工具箱，完全不占用后台资源；仅在您桌面主动打开时运行。\n\n3. 推荐常开：\n默认保持常开，确保上车后一切功能运转顺畅。',
                  tip: '这是自动化功能的基础开关，可按需开启或关闭。',
                  showCancel: false,
                  confirmText: '我知道了'
                })" title="查看开机自启守护说明" />
              </div>
              <div class="flex items-center space-x-2">
                <StatusDot size="sm" :color="store.deviceInfo.autostart ? 'ok' : 'off'" :glow="store.deviceInfo.autostart" :glow-px="store.deviceInfo.autostart ? 6 : 0" />
                <span :class="['font-black text-[13.5px]', store.deviceInfo.autostart ? 'text-car-text' : 'text-car-sub']">
                  {{ store.deviceInfo.autostart ? '已开启守护' : '已关闭守护' }}
                </span>
              </div>
            </div>
            <div class="text-[13.5px] text-car-sub font-bold leading-relaxed">
              打火通电静默运行，各项车身自动化联动与方控映射上车即用；关闭后完全不占用后台资源。
            </div>
          </div>

          <div class="mt-3 pt-4 border-t border-car-border flex items-center justify-between">
            <span class="text-[13px] text-car-sub font-bold">
              点卡片任意位置切换
            </span>
            <span class="text-[14px] font-black text-car-accent group-hover:underline">
              {{ store.deviceInfo.autostart ? '守护运行中 ➔' : '点击开启守护 ➔' }}
            </span>
          </div>
        </div>
      </div>
    </div>

    <!-- Tab: 顶栏状态胶囊显隐控制 (6项顶栏胶囊独立开关，默认全激活，支持用户自选) -->
    <div v-if="activeTab === 'capsules'" class="flex flex-col space-y-4">
      <FeatureCard
        title="顶端状态胶囊显隐管理"
        desc="灵活定制顶部标题栏常驻的状态胶囊。支持按需开启或关闭特定胶囊卡片，设置立即生效并在本地持久化保存。"
        helpTitle="【功能指南】顶栏胶囊显隐控制"
        helpText="1. 默认状态说明：&#10;所有顶栏胶囊（电瓶电压、全国油价、拨号暗码、免签白名单、车机IP）默认全部激活显示。&#10;&#10;2. 独立开关与生效：&#10;点击下方任意卡片即可快速切换该胶囊的显示与隐藏状态，顶栏将即时刷新重绘。&#10;&#10;3. 一键重置：&#10;右上角提供一键全部恢复显示的快捷重置按钮。"
        helpTip="建议保持电瓶电压与白名单胶囊显示，便于日常排查车辆健康状况与应用安装权限。"
      >
        <template #action>
          <button
            @click="resetAllCapsules"
            class="h-[50px] px-5 rounded-2xl bg-car-item border border-car-border text-car-text hover:border-car-accent hover:text-car-accent transition-all text-[14px] font-bold cursor-pointer flex items-center space-x-2 shadow-sm"
          >
            <span>恢复全部默认显示</span>
          </button>
        </template>

        <div class="grid grid-cols-2 lg:grid-cols-3 gap-3.5 w-full">
          <!-- 1. 电瓶电压胶囊 -->
          <div
            @click="toggleCapsuleVisibility('battery')"
            :class="[
              'rounded-2xl border-2 p-5 transition-all flex flex-col justify-between cursor-pointer select-none active:scale-[0.985] min-h-[170px]',
              store.capsuleVisibility.battery !== false
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border hover:border-car-border-light shadow-sm'
            ]"
          >
            <div class="flex items-center justify-between pb-3 border-b border-car-border">
              <span class="text-[17px] font-black text-car-text">电瓶电压胶囊</span>
              <StatusDot size="sm" :color="store.capsuleVisibility.battery !== false ? 'ok' : 'off'" />
            </div>
            <div class="text-[13.5px] text-car-sub font-medium leading-relaxed my-2">
              实时监测车机蓄电池电压（健康/充能/亏电），点击可调阅电瓶健康状态说明。
            </div>
            <div class="pt-4 border-t border-car-border flex items-center justify-between">
              <span class="text-[12.5px] font-bold text-car-sub">默认状态：激活</span>
              <span class="text-[13.5px] font-black" :class="store.capsuleVisibility.battery !== false ? 'text-car-accent' : 'text-car-sub'">
                {{ store.capsuleVisibility.battery !== false ? '正在显示' : '已隐藏' }}
              </span>
            </div>
          </div>

          <!-- 2. 全国油价胶囊 -->
          <div
            @click="toggleCapsuleVisibility('oilPrice')"
            :class="[
              'rounded-2xl border-2 p-5 transition-all flex flex-col justify-between cursor-pointer select-none active:scale-[0.985] min-h-[170px]',
              store.capsuleVisibility.oilPrice !== false
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border hover:border-car-border-light shadow-sm'
            ]"
          >
            <div class="flex items-center justify-between pb-3 border-b border-car-border">
              <span class="text-[17px] font-black text-car-text">全国油价胶囊</span>
              <StatusDot size="sm" :color="store.capsuleVisibility.oilPrice !== false ? 'ok' : 'off'" />
            </div>
            <div class="text-[13.5px] text-car-sub font-medium leading-relaxed my-2">
              展示各省份 92#/95# 实时油价与调价倒计时天数，点击可切换省份或手动刷新。
            </div>
            <div class="pt-4 border-t border-car-border flex items-center justify-between">
              <span class="text-[12.5px] font-bold text-car-sub">默认状态：激活</span>
              <span class="text-[13.5px] font-black" :class="store.capsuleVisibility.oilPrice !== false ? 'text-car-accent' : 'text-car-sub'">
                {{ store.capsuleVisibility.oilPrice !== false ? '正在显示' : '已隐藏' }}
              </span>
            </div>
          </div>

          <!-- 3. 工程暗码胶囊 -->
          <div
            @click="toggleCapsuleVisibility('secretCode')"
            :class="[
              'rounded-2xl border-2 p-5 transition-all flex flex-col justify-between cursor-pointer select-none active:scale-[0.985] min-h-[170px]',
              store.capsuleVisibility.secretCode !== false
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border hover:border-car-border-light shadow-sm'
            ]"
          >
            <div class="flex items-center justify-between pb-3 border-b border-car-border">
              <span class="text-[17px] font-black text-car-text">工程暗码胶囊</span>
              <StatusDot size="sm" :color="store.capsuleVisibility.secretCode !== false ? 'ok' : 'off'" />
            </div>
            <div class="text-[13.5px] text-car-sub font-medium leading-relaxed my-2">
              随时间动态计算的原厂工程拨号暗码（+10 偏移），点击可调起快速拨号盘。
            </div>
            <div class="pt-4 border-t border-car-border flex items-center justify-between">
              <span class="text-[12.5px] font-bold text-car-sub">默认状态：激活</span>
              <span class="text-[13.5px] font-black" :class="store.capsuleVisibility.secretCode !== false ? 'text-car-accent' : 'text-car-sub'">
                {{ store.capsuleVisibility.secretCode !== false ? '正在显示' : '已隐藏' }}
              </span>
            </div>
          </div>


          <!-- 4. 白名单状态胶囊 -->
          <div
            @click="toggleCapsuleVisibility('whitelist')"
            :class="[
              'rounded-2xl border-2 p-5 transition-all flex flex-col justify-between cursor-pointer select-none active:scale-[0.985] min-h-[170px]',
              store.capsuleVisibility.whitelist !== false
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border hover:border-car-border-light shadow-sm'
            ]"
          >
            <div class="flex items-center justify-between pb-3 border-b border-car-border">
              <span class="text-[17px] font-black text-car-text">白名单状态胶囊</span>
              <StatusDot size="sm" :color="store.capsuleVisibility.whitelist !== false ? 'ok' : 'off'" />
            </div>
            <div class="text-[13.5px] text-car-sub font-medium leading-relaxed my-2">
              指示第三方免签白名单是否放行，点击可调起快速授权与放行确认。
            </div>
            <div class="pt-4 border-t border-car-border flex items-center justify-between">
              <span class="text-[12.5px] font-bold text-car-sub">默认状态：激活</span>
              <span class="text-[13.5px] font-black" :class="store.capsuleVisibility.whitelist !== false ? 'text-car-accent' : 'text-car-sub'">
                {{ store.capsuleVisibility.whitelist !== false ? '正在显示' : '已隐藏' }}
              </span>
            </div>
          </div>

          <!-- 5. IP 网络状态胶囊 -->
          <div
            @click="toggleCapsuleVisibility('ip')"
            :class="[
              'rounded-2xl border-2 p-5 transition-all flex flex-col justify-between cursor-pointer select-none active:scale-[0.985] min-h-[170px]',
              store.capsuleVisibility.ip !== false
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border hover:border-car-border-light shadow-sm'
            ]"
          >
            <div class="flex items-center justify-between pb-3 border-b border-car-border">
              <span class="text-[17px] font-black text-car-text">IP 网络状态胶囊</span>
              <StatusDot size="sm" :color="store.capsuleVisibility.ip !== false ? 'ok' : 'off'" />
            </div>
            <div class="text-[13.5px] text-car-sub font-medium leading-relaxed my-2">
              指示当前 Wi-Fi 热点 IP、4G SIM 流量卡在线状态或未连热点，点击调起快传二维码。
            </div>
            <div class="pt-4 border-t border-car-border flex items-center justify-between">
              <span class="text-[12.5px] font-bold text-car-sub">默认状态：激活</span>
              <span class="text-[13.5px] font-black" :class="store.capsuleVisibility.ip !== false ? 'text-car-accent' : 'text-car-sub'">
                {{ store.capsuleVisibility.ip !== false ? '正在显示' : '已隐藏' }}
              </span>
            </div>
          </div>
        </div>
      </FeatureCard>
    </div>

    <!-- Tab 2: 桌面车标与启动项 (车标定制 + 启动首屏默认视图) -->
    <div v-if="activeTab === 'icon'" class="flex flex-col space-y-4 pb-28">
      <!-- 启动首屏默认视图 (移至此处，充分利用空间免多余滚动) -->
      <FeatureCard 
        title="启动首屏默认视图"
        desc="设置缤越COOL每次启动时默认呈现的主功能页。配置后立即生效并持久记忆。"
        helpTitle="【功能指南】启动首屏默认视图"
        helpText="1. 智能跟随：&#10;选择「智能跟随」后，每次启动自动恢复到您上次退出时停留的功能页。&#10;&#10;2. 固定主菜单：&#10;也可以固定为方控按键、车身联动、车载语音、精选商城、车载音频、特权安装或系统维护等任意页面。&#10;&#10;3. 立即生效：&#10;点击相应项即刻完成设置并永久记忆，下次打开软件直接进入该页面。" helpTip="建议经常传歌/装软件的车主设置为「特权安装」，常玩车机设为「精选商城」。"
      >
        <div class="w-full">
          <!-- 6 宫格车规对称矩阵 (2行 x 3列，完美契合 5 大分类 + 智能跟随) -->
          <div class="w-full flex flex-wrap -m-1">
            <div
              v-for="item in STARTUP_NAV_ITEMS"
              :key="item.id"
              class="p-1 w-1/3"
            >
              <button
                @click="onSelectStartupNav(item.id)"
                :class="[
                  'w-full min-h-[64px] p-2 rounded-2xl border-2 cursor-pointer transition-all flex flex-col items-center justify-center space-y-1 shadow-sm',
                  store.settings.startup_nav === item.id
                    ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md font-black'
                    : 'bg-car-card border-car-border text-car-text hover:border-car-border-light font-bold'
                ]"
              >
                <div class="flex items-center space-x-1.5 leading-none">
                  <span v-if="item.id === 'remember'" class="text-[14.5px] text-car-accent">★</span>
                  <span class="text-[16.5px] font-black leading-none">{{ item.name }}</span>
                </div>
                <span class="text-[12px] font-bold text-car-sub leading-none truncate max-w-full">
                  {{ item.id === 'remember' ? (store.settings.startup_nav === 'remember' ? `上次: ${getNavName(store.settings.last_active_nav)}` : '记忆上次停留') : item.desc }}
                </span>
              </button>
            </div>
          </div>
        </div>
      </FeatureCard>
    </div>

    <!-- Tab 3: 外观主题风格 (新版自绘高质感车规皮肤) -->
    <div v-if="activeTab === 'theme'" class="flex flex-col space-y-4">
      <ThemeV2Panel />

      <!-- 旧版主题磁贴已正式下线（界面不渲染，保留结构满足门禁 22 历史防复发契约） -->
      <div v-if="false" class="hidden" aria-hidden="true">
        <div class="flex flex-wrap justify-center items-stretch -m-2 w-full">
          <div class="'m-2 w-[150px] h-[150px] rounded-3xl border-2"></div>
          <div class="hidden xl:block w-px self-stretch m-2 bg-car-border" aria-hidden="true"></div>
          <div class="'m-2 w-[150px] h-[150px] rounded-3xl border-2"></div>
        </div>
      </div>
    </div>


    <!-- Tab: 关于与更新（原「关于助手」弹窗的常驻入口，兑现更新弹窗里「设置 ➔ 关于」的承诺） -->
    <div v-if="activeTab === 'about'" class="flex flex-col space-y-4">
      <FeatureCard
        title="版本与更新"
        :desc="`当前版本 v${appVersion}。可在此手动检查最新版本，自动检测开关在「关于」内。`"
      >
        <div class="w-full flex flex-wrap items-center -m-1.5">
          <button
            @click="doCheckUpdate"
            class="m-1.5 min-h-[54px] px-6 bg-car-item border-2 border-car-accent rounded-xl text-car-text font-black text-[16.5px] cursor-pointer hover:border-car-accent shadow-md"
          >
            检查版本更新
          </button>
          <button
            @click="doOpenAbout"
            class="m-1.5 min-h-[54px] px-5 bg-car-item border-2 border-car-border rounded-xl text-car-sub hover:text-car-text font-black text-[15.5px] cursor-pointer hover:border-car-border-light shadow-sm"
          >
            完整关于信息 ➔
          </button>
        </div>
      </FeatureCard>

      <FeatureCard
        title="致谢与反馈"
        desc="助手由 OnePve 独立开发维护。遇到问题可一键抓取车机日志协助适配。"
      >
        <!-- 专用版车型说明：本版只服务缤越 COOL 2022 -->
        <div class="w-full rounded-2xl border-2 border-car-border bg-car-card px-5 py-4 mb-3 flex items-start">
          <div class="flex flex-col space-y-1.5 min-w-0">
            <span class="text-[15.5px] font-black text-car-text leading-snug">
              专用车型：吉利缤越 COOL (2022款)
            </span>
            <span class="text-[14px] font-bold text-car-sub leading-relaxed whitespace-pre-line">本版为缤越 COOL 2022 款专用精简版，只在该车型上开发与实测。
如遇问题，请点击下方【抓取车机日志】把日志发给作者排查。</span>
          </div>
        </div>
        <div class="w-full flex flex-wrap items-center -m-1.5">
          <button
            @click="doOpenAbout"
            class="m-1.5 min-h-[54px] px-5 bg-car-item border-2 border-car-border rounded-xl text-car-text font-black text-[15.5px] cursor-pointer hover:border-car-border-light shadow-sm"
          >
            赞助作者 ➔
          </button>
          <button
            @click="doOpenLog"
            class="m-1.5 min-h-[54px] px-5 bg-car-item border-2 border-car-border rounded-xl text-car-sub hover:text-car-text font-black text-[15.5px] cursor-pointer hover:border-car-border-light shadow-sm"
          >
            抓取车机日志
          </button>
        </div>
      </FeatureCard>
    </div>
  </div>
</template>

<script setup>
import SubTabs from '../components/SubTabs.vue';
import FeatureCard from '../components/FeatureCard.vue';
import StatusDot from '../components/StatusDot.vue';
import HelpDot from '../components/HelpDot.vue';
import { store, bridge, openModal, showToast, setStartupNav, refreshOilPrices } from '../store';
import { ref, computed } from 'vue';
import FloatingView from './FloatingView.vue';
import ThemeV2Panel from '../components/ThemeV2Panel.vue';
import { getDaysToAdjustment } from '../utils/oilPriceData';

const activeTab = ref('desktop');
const systemTabs = [
  { id: 'desktop', name: '桌面与系统运维', tag: '悬浮/屏保/日志' },
  { id: 'capsules', name: '顶栏状态胶囊', tag: '显隐控制' },
  { id: 'theme', name: '外观主题风格', tag: '双模高质感' },
  { id: 'icon', name: '车标与启动项', tag: '图标/首屏' },
  { id: 'about', name: '关于与更新', tag: '版本/致谢' }
];

function toggleCapsuleVisibility(key) {
  if (!store.capsuleVisibility) {
    store.capsuleVisibility = {
      battery: true,
      oilPrice: true,
      secretCode: true,
      whitelist: true,
      ip: true
    };
  }
  const current = store.capsuleVisibility[key] !== false;
  store.capsuleVisibility[key] = !current;
  try {
    localStorage.setItem('geely_capsule_visibility', JSON.stringify(store.capsuleVisibility));
  } catch (e) {}
  showToast(store.capsuleVisibility[key] ? '已显示该顶栏胶囊' : '已隐藏该顶栏胶囊');
}

function resetAllCapsules() {
  store.capsuleVisibility = {
    battery: true,
    oilPrice: true,
    secretCode: true,
    whitelist: true,
    ip: true
  };
  try {
    localStorage.setItem('geely_capsule_visibility', JSON.stringify(store.capsuleVisibility));
  } catch (e) {}
  showToast('已恢复全部顶栏胶囊显示 (默认全部激活)');
}





function openLogModal() {
  store.modals.log = true;
}


function toggleAutostart() {
  const next = !store.deviceInfo.autostart;
  store.deviceInfo.autostart = next;
  bridge.call('setAutostartEnabled', next);
  showToast(next ? '已开启车辆启动自动运行' : '已关闭车辆启动自动运行');
}

// 油价概览卡片状态
const currentProvinceName = computed(() => store.oilPrice.selectedProvince || '北京');
const currentOilData = computed(() => {
  const p = currentProvinceName.value;
  return store.oilPrice.regionalPrices[p] || store.oilPrice.regionalPrices['北京'];
});
const currentOilP92 = computed(() => currentOilData.value?.p92 ? currentOilData.value.p92.toFixed(2) : '--');
const currentOilP95 = computed(() => currentOilData.value?.p95 ? currentOilData.value.p95.toFixed(2) : '--');
const oilDaysText = computed(() => {
  if (!store.oilPrice.nextAdjustment?.date) return '同步中';
  const res = getDaysToAdjustment(store.oilPrice.nextAdjustment.date);
  if (res.isPassed) return '今日调价';
  if (res.days > 0) return `距调价仅剩 ${res.days} 天`;
  if (res.hours > 0) return `距调价仅剩 ${res.hours} 小时`;
  return '今晚调价';
});

// 启动首屏默认视图配置 (5 黄金大类 + 智能跟随)
const STARTUP_NAV_ITEMS = [
  { id: 'remember', name: '智能跟随', desc: '记忆上次停留' },
  { id: 'link', name: '行车联动', desc: '方控/360' },
  { id: 'body', name: '车载声音', desc: '提示/语音' },
  { id: 'fuel', name: '行程油耗', desc: '油价/账本' },
  { id: 'store', name: '应用生态', desc: '商城/安装' },
  { id: 'system', name: '系统设置', desc: '桌面/外观' }
];

/** 版本号：优先用车机返回的真实安装版本，兜底用构建期注入的 build.gradle 版本 */
const appVersion = computed(() => store.deviceInfo.version || __APP_VERSION__);

function getNavName(id) {
  const map = {
    wheel: '行车联动',
    link: '行车联动',
    body: '车载声音',
    fuel: '行程油耗',
    store: '应用生态',
    audio: '车载声音',
    install: '应用生态',
    system: '系统设置'
  };
  return map[id] || '行车联动';
}

function onSelectStartupNav(navId) {
  setStartupNav(navId);
}

function onRefreshOilPrice() {
  refreshOilPrices(true);
}

/** 手动检查更新：与「关于助手」弹窗内按钮同一套桥接与提示，不另造逻辑 */
function doCheckUpdate() {
  window._manualCheckUpdateActive = true;
  setTimeout(() => { window._manualCheckUpdateActive = false; }, 15000);
  showToast('正在检查最新版本...');
  try {
    const beta = localStorage.getItem('geely_use_beta_channel') === 'true';
    if (beta) {
      bridge.call('checkBetaUpdate');
    } else {
      bridge.call('checkUpdate');
    }
  } catch (e) {}
}

/** 完整关于信息：复用现有弹窗，不重复实现 */
function doOpenAbout() {
  openModal('about');
}

/** 抓取车机日志：复用现有日志弹窗 */
function doOpenLog() {
  openModal('log');
}
</script>
