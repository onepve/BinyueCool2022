<template>
  <ModalWrapper 
    :show="!!store.modals.appDetail" 
    :title="app?.name || '软件详情'" 
    :badge="app?.badgeText || '应用详情'"
    maxWidthClass="max-w-[1040px]"
    @close="closeModal('appDetail')"
  >
    <div v-if="app" class="flex flex-col space-y-5">
      <!-- 基础元数据徽标栏 -->
      <div class="flex items-center flex-wrap">
        <span class="text-[13.5px] px-3 py-1 rounded-md bg-car-item border border-car-border text-car-text font-mono font-bold mr-2.5 mb-2.5">
          包名: {{ app.package_name }}
        </span>
        <span class="text-[13.5px] px-3 py-1 rounded-md bg-car-item border border-car-border text-car-text font-bold mr-2.5 mb-2.5">
          体积: {{ app.size }}
        </span>
        <span class="text-[13.5px] px-3 py-1 rounded-md bg-car-item border border-car-border text-car-text font-bold mr-2.5 mb-2.5">
          架构: arm64-v8a (纯64位)
        </span>
        <span class="text-[13.5px] px-3 py-1 rounded-md bg-car-item border border-car-border text-car-text font-bold mr-2.5 mb-2.5">
          编译发布: {{ app.updated_at }}
        </span>
      </div>




      <!-- 详细特性说明卡片 -->
      <div class="bg-car-item border border-car-border rounded-2xl p-5 flex flex-col space-y-2">
        <span class="text-[18px] font-black text-car-text">功能特性与适配说明</span>
        <div class="text-[16.5px] text-car-sub font-semibold leading-relaxed" v-html="app.description || app.desc"></div>
      </div>

      <!-- 动态全宽下载进度条 (下载中/暂停/完成动态展开) -->
      <div v-if="currentTask" class="bg-car-item border-2 border-car-accent rounded-2xl p-4 flex flex-col space-y-2.5 shadow-md">
        <div class="flex items-center justify-between text-[15px] font-bold text-car-text">
          <div class="flex items-center space-x-2">
            <StatusDot size="sm" :color="currentTask.status === 'paused' ? 'warnSoft' : (currentTask.status === 'completed' ? 'okBright' : 'accent')" :pulse="currentTask.status !== 'paused' && currentTask.status !== 'completed'" :glow="false" />
            <span>{{ taskStatusTitle }}</span>
          </div>
          <span class="font-mono text-car-accent font-black text-[16px]">{{ currentTask.percent || 0 }}%</span>
        </div>
        <div class="h-3 w-full bg-car-card rounded-full overflow-hidden border border-car-border">
          <div 
            class="h-full transition-all duration-200"
            :class="[currentTask.status === 'paused' ? 'bg-amber-400' : (currentTask.status === 'completed' ? 'bg-emerald-500' : 'bg-car-accent')]"
            :style="{ width: (currentTask.percent || 0) + '%' }"
          ></div>
        </div>
        <div class="flex items-center justify-between pt-0.5">
          <span class="text-[13.5px] text-car-sub font-bold">
            {{ currentTask.status === 'completed' ? '✅ 安装包已下载就绪，可随时点击下方按钮进行安装' : (currentTask.status === 'paused' ? '⏸️ 当前下载已暂停，点击下方按钮可继续或取消' : `⚡ 正在高速下载中 (实时速度: ${currentTask.speed || '正在连接...'})`) }}
          </span>
          <span class="text-[13px] font-mono text-car-accent font-black">
            {{ currentTask.status === 'completed' ? '100%' : `${currentTask.percent || 0}%` }}
          </span>
        </div>
      </div>
    </div>

    <!-- 底部 66px 巨型车规大触控操作栏 (操作按钮全覆盖) -->
    <template #footer>
      <div class="flex items-center justify-between w-full">
        <!-- 左上：原生文件管理器常驻入口
             车主更习惯「先开文件管理器、再自己点装」这条路：
             不管当前是下载中、暂停、已下载还是未下载，这个按钮都固定在手边，
             下载完的包都在 /sdcard/Download/，点开就能手动装。 -->
        <button
          @click="handleOpenFileManager"
          class="min-h-[66px] px-7 bg-car-card border-2 border-car-border hover:border-car-border-light text-car-sub hover:text-car-text rounded-2xl font-black text-[18px] cursor-pointer shadow-sm transition-all flex items-center space-x-2.5"
        >
          <span class="text-[20px] leading-none">📁</span>
          <span>打开文件管理器</span>
        </button>

        <!-- 右侧核心操作按钮流 (商城专职下载与安装，卡兔子高阶玩法统一在应用管理卡片闭环) -->
        <div class="flex items-center space-x-3">
          <!-- 1. 正在下载中：提供大尺寸暂停与取消按钮 -->
          <template v-if="currentTask?.status === 'downloading'">
            <button 
              @click="pauseDownload"
              class="min-h-[66px] px-8 bg-car-item border-2 border-amber-500/60 text-amber-400 hover:border-amber-400 rounded-2xl font-black text-[19px] cursor-pointer shadow-md transition-all flex items-center"
            >
               暂停下载
            </button>
            <button 
              @click="cancelDownload"
              class="min-h-[66px] px-8 bg-car-item border-2 border-rose-500/60 text-rose-400 hover:border-rose-400 rounded-2xl font-black text-[19px] cursor-pointer shadow-md transition-all flex items-center"
            >
               取消下载
            </button>
          </template>

          <!-- 2. 暂停中：提供大尺寸继续与取消按钮 -->
          <template v-else-if="currentTask?.status === 'paused'">
            <button 
              @click="resumeDownload"
              class="min-h-[66px] px-8 bg-car-item border-2 border-car-accent text-car-text hover:border-car-accent rounded-2xl font-black text-[19px] cursor-pointer shadow-md transition-all flex items-center"
            >
               继续下载
            </button>
            <button 
              @click="cancelDownload"
              class="min-h-[66px] px-8 bg-car-item border-2 border-rose-500/60 text-rose-400 hover:border-rose-400 rounded-2xl font-black text-[19px] cursor-pointer shadow-md transition-all flex items-center"
            >
               取消下载
            </button>
          </template>

          <!-- 3. 下载完成：提供直接覆盖安装与重新下载按钮 -->
          <template v-else-if="currentTask?.status === 'completed'">
            <button 
              @click="handleInstallDownloaded"
              :class="[
                'min-h-[66px] rounded-2xl font-black transition-all flex items-center cursor-pointer shadow-lg',
                isMapApp
                  ? 'px-6 bg-car-item border border-car-border text-car-text hover:border-car-border-light text-[17px]'
                  : 'px-10 bg-car-item border-2 border-emerald-500 text-emerald-400 hover:border-emerald-400 text-[20px]'
              ]"
            >
               {{ isMapApp ? '尝试直接覆盖安装' : '立即安装应用' }}
            </button>
            <button 
              @click="handleInstallAction"
              class="min-h-[66px] px-6 bg-car-card border border-car-border text-car-sub hover:text-car-text rounded-2xl font-bold text-[16px] cursor-pointer shadow-sm transition-all"
            >
              重新下载
            </button>
          </template>

          <!-- 4. 初始未下载：原有的立即下载安装 -->
          <template v-else>
            <button 
              @click="handleInstallAction"
              class="min-h-[66px] px-10 bg-car-item border-2 border-car-accent rounded-2xl text-car-text font-black text-[21px] cursor-pointer hover:border-car-accent shadow-lg transition-all"
            >
              {{ actionButtonText }}
            </button>
          </template>
        </div>
      </div>
    </template>
  </ModalWrapper>
</template>

<script setup>
import { computed } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import StatusDot from '../StatusDot.vue';
import { store, bridge, closeModal, showToast } from '../../store';

const app = computed(() => store.modals.appDetail);
const currentTask = computed(() => {
  if (!app.value) return null;
  return store.downloadProgress[app.value.id] || null;
});

const taskStatusTitle = computed(() => {
  if (!currentTask.value) return '';
  if (currentTask.value.status === 'paused') return '下载已暂停';
  if (currentTask.value.status === 'completed') return '下载完成 (100%)';
  return `正在极速下载中 (${currentTask.value.speed || '正在连接'})...`;
});

const isMapApp = computed(() => {
  if (!app.value) return false;
  // 权威来源：apps.json 的 need_theme_install 字段（云端控制，不再硬编码 category/包名/文件名）
  if (typeof app.value.need_theme_install === 'boolean') {
    return app.value.need_theme_install;
  }
  // 兜底：本地 CLOUD_APPS 无该字段时，回退到包名/文件名硬编码判断
  const pkg = (app.value.package_name || '').toLowerCase();
  const name = (app.value.name || '').toLowerCase();
  const filename = (app.value.filename || '').toLowerCase();
  return pkg.includes('autonavi') || filename.startsWith('automap') || name.includes('高德') || name.includes('地图');
});

// 地图类应用判定（与云端 category=navigation 对齐）：用于区分「直装版/卡主题版」说明框
const isMapCategory = computed(() => {
  if (!app.value) return false;
  return app.value.category === 'navigation' || /高德|地图/.test(app.value.name || '');
});

const actionButtonText = computed(() => {
  if (!app.value) return '立即下载安装';
  return app.value.statusText || '立即下载安装';
});

function handleInstallAction() {
  if (!app.value) return;
  const url = app.value.download_url || app.value.url;
  store.downloadProgress[app.value.id] = {
    status: 'downloading',
    percent: 0,
    speed: '0 KB/s',
    name: app.value.name
  };
  bridge.call('downloadApp', app.value.id, url, app.value.filename);
  showToast(`已开始后台下载: ${app.value.name}，可随时关闭页面`);
}

function pauseDownload() {
  if (!app.value) return;
  bridge.call('pauseDownload', app.value.id);
  if (store.downloadProgress[app.value.id]) {
    store.downloadProgress[app.value.id].status = 'paused';
  }
  showToast('已下发暂停指令');
}

function resumeDownload() {
  if (!app.value) return;
  const url = app.value.download_url || app.value.url;
  bridge.call('downloadApp', app.value.id, url, app.value.filename);
  if (store.downloadProgress[app.value.id]) {
    store.downloadProgress[app.value.id].status = 'downloading';
    store.downloadProgress[app.value.id].name = app.value.name;
  }
  showToast('正在继续后台下载...');
}

function cancelDownload() {
  if (!app.value) return;
  bridge.call('cancelDownload', app.value.id);
  delete store.downloadProgress[app.value.id];
  showToast('已取消下载任务');
}

function handleInstallDownloaded() {
  if (!app.value) return;
  const filename = currentTask.value?.savedFileName || app.value.filename;
  bridge.call('installDownloadedApk', filename);
  showToast(`正在调起系统安装: ${filename}`);
}

// 手装兜底通道：直接拉起车机原生文件管理器，下载好的包都在 /sdcard/Download/
function handleOpenFileManager() {
  bridge.call('openFileManager');
  showToast('正在打开车机原生文件管理...');
}
</script>
