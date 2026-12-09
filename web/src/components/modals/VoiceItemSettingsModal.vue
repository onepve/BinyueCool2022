<template>
  <ModalWrapper 
    :show="!!store.modals.voiceItemSettings" 
    :title="`${targetItem?.title || '声效'} · 专车声效个性化设置`" 
    badge="声效配置"
    maxWidthClass="max-w-[1020px]"
    zIndexClass="z-[9999]"
    @close="closeModal('voiceItemSettings')"
  >
    <div v-if="targetItem" class="flex flex-col space-y-4">
      <!-- 车规双子舱 (左：当前生效音源 / 右：本声效输出通道 · 左右并排极致精简) -->
      <div class="flex space-x-4 items-stretch">
        <!-- 左舱: 当前生效音源 -->
        <div class="flex-1 min-w-0 bg-car-item border border-car-border rounded-2xl p-4 flex flex-col justify-between shadow-sm">
          <div class="flex flex-col space-y-1">
            <div class="flex items-center min-w-0">
              <span class="w-2.5 h-2.5 rounded-full bg-car-accent mr-2.5 shrink-0 shadow-[0_0_8px_var(--accent-gold)]"></span>
              <span class="text-[16px] font-black text-car-text truncate">当前音源：{{ activeVoiceTypeLabel }}</span>
            </div>
            <span class="text-[13px] text-car-sub font-bold truncate pl-5">{{ activeVoiceDesc }}</span>
          </div>


        </div>

        <!-- 右舱: 本声效输出通道 (独立声道 · 契约保留) -->
        <div class="flex-1 min-w-0 bg-car-item border border-car-border rounded-2xl p-4 flex flex-col justify-between shadow-sm">
          <div class="flex items-center justify-between">
            <div class="flex items-center space-x-2 min-w-0 pr-2">
              <span class="w-2.5 h-2.5 rounded-full bg-car-accent shadow-sm shrink-0"></span>
              <span class="text-[16px] font-black text-car-text whitespace-nowrap">本声效输出通道</span>
            </div>
            <div class="flex space-x-1.5 shrink-0">
              <button
                v-for="ch in channelOptions"
                :key="ch.value"
                @click="setItemChannel(ch.value)"
                class="px-3 h-[50px] rounded-xl border-2 font-black text-[13.5px] cursor-pointer transition-colors shadow-sm whitespace-nowrap"
                :class="itemChannel === ch.value ? 'bg-car-accent-bg text-car-accent border-2 border-transparent shadow-sm' : 'bg-car-card text-car-sub border-2 border-transparent hover:text-car-text'"
              >
                {{ ch.label }}
              </button>
            </div>
          </div>
          <div class="text-[12.5px] text-car-sub font-bold truncate pt-2">
            {{ channelHint }}
          </div>
        </div>
      </div>

      <!-- 自定义本地音频文件 (车规免打字点选 · 自动隔离生命周期) -->
      <div class="bg-car-item border border-car-border rounded-2xl p-4 flex flex-col shadow-sm space-y-3">
        <div class="flex items-center justify-between">
          <div class="flex items-center space-x-2">
            <span class="w-2.5 h-2.5 rounded-full bg-car-accent shadow-sm shrink-0"></span>
            <span class="text-[17px] font-black text-car-text">绑定自定义本地音频</span>
          </div>
          <div class="flex items-center space-x-2">
            <button
              @click="loadDownloadAudioFiles"
              class="h-[50px] px-3.5 rounded-xl bg-car-card border border-car-border text-car-sub hover:text-car-text text-[13.5px] font-bold cursor-pointer transition-colors"
            >
              刷新列表
            </button>
            <button
              @click="openModal('qrCode')"
              class="h-[50px] px-3.5 rounded-xl bg-car-card border border-car-accent text-car-accent text-[13.5px] font-bold cursor-pointer transition-colors"
            >
              手机扫码快传 ➔
            </button>
          </div>
        </div>

        <!-- 当前已绑定自定义提示条 -->
        <div v-if="customFilePath" class="p-3 rounded-xl bg-car-card border border-car-accent flex items-center justify-between shadow-sm">
          <div class="flex items-center space-x-2 min-w-0 pr-3">
            <span class="text-[13px] text-car-accent font-black shrink-0">已绑定音频:</span>
            <span class="text-[13.5px] text-car-text font-bold truncate">{{ customFileName || customFilePath }}</span>
          </div>
          <div class="flex items-center space-x-2 shrink-0">
            <button
              @click="testCurrentAudio"
              class="h-[50px] px-3.5 rounded-xl bg-car-item border border-car-border text-car-text text-[13.5px] font-black cursor-pointer hover:border-car-border-light shadow-sm"
            >
              试听当前
            </button>
            <button
              @click="resetToDefault"
              class="h-[50px] px-3.5 rounded-xl bg-car-item border border-car-border text-car-sub hover:text-car-accent text-[13.5px] font-bold cursor-pointer shadow-sm"
            >
              解绑还原
            </button>
          </div>
        </div>

        <!-- 专属目录素材池列表 (方案 A: 双列卡片网格，充分利用横屏视野) -->
        <div class="flex flex-col space-y-2">
          <div class="text-[13px] text-car-sub font-bold flex items-center justify-between">
            <span>专属目录素材池 (共 {{ downloadAudioFiles.length }} 个文件 · 白名单保护不误删)：</span>
            <span class="font-mono text-[12px] text-car-sub font-bold">解绑后随时可找回</span>
          </div>

          <!-- 空状态 -->
          <div v-if="downloadAudioFiles.length === 0" class="py-6 px-4 rounded-2xl bg-car-card border border-car-border flex flex-col items-center justify-center space-y-2 text-center">
            <span class="text-[14px] font-black text-car-text">专属目录 (/sdcard/Download/车载语音自定义) 暂无音频</span>
            <span class="text-[12.5px] text-car-sub">点击右上角「手机扫码快传」秒传至车机，享受永久白名单保护</span>
          </div>

          <!-- 方案 A: 双列网格平铺 (一屏开阔展示多个，宽屏操作从容顺滑) -->
          <div v-else class="max-h-[250px] overflow-y-auto pr-1">
            <div class="grid grid-cols-2 gap-3">
              <div
                v-for="f in downloadAudioFiles"
                :key="f.name"
                class="p-3 rounded-2xl bg-car-card border border-car-border flex flex-col justify-between space-y-2.5 shadow-sm hover:border-car-border-light transition-colors"
              >
                <!-- 上半部: 文件名与详情 -->
                <div class="flex flex-col min-w-0 space-y-1">
                  <div class="flex items-center space-x-1.5 min-w-0">
                    <span class="text-[14.5px] font-black text-car-text truncate flex-1 min-w-0" :title="f.name">
                      {{ f.name }}
                    </span>
                    <span 
                      v-if="f.dir === '车载语音自定义'" 
                      class="px-1.5 py-0.5 rounded bg-car-item border border-car-accent text-car-accent text-[11px] font-bold shrink-0"
                    >
                      受保护
                    </span>
                  </div>
                  <div class="flex items-center space-x-2 text-[12px] text-car-sub font-mono">
                    <span>{{ f.size }}</span>
                    <span>•</span>
                    <span>{{ f.time }}</span>
                  </div>
                </div>

                <!-- 下半部: 双按键等宽对称 (试听 + 设为本声效) -->
                <div class="flex items-center space-x-2">
                  <button
                    @click="testDownloadAudio(f.path)"
                    class="flex-1 h-[50px] rounded-xl bg-car-item border border-car-border text-car-text font-bold text-[14px] cursor-pointer hover:border-car-border-light shadow-sm flex items-center justify-center whitespace-nowrap"
                  >
                    试听
                  </button>
                  <button
                    @click="importAndBindDownloadAudio(f.name)"
                    class="flex-1 h-[50px] rounded-xl bg-car-item border-2 border-car-accent text-car-accent font-black text-[14px] cursor-pointer hover:border-car-accent shadow-sm flex items-center justify-center whitespace-nowrap"
                  >
                    设为本声效
                  </button>
                </div>
              </div>
            </div>
          </div>
        </div>

        <!-- 快速从已安装语音包中点选混搭 -->
        <div v-if="installedThemes.length > 0" class="flex flex-col space-y-2 pt-4 border-t border-car-border">
          <span class="text-[13px] text-car-sub font-bold">或从已导入音效包混搭选择：</span>
          <div class="flex flex-wrap space-x-2">
            <button
              v-for="t in installedThemes"
              :key="t.name"
              @click="selectThemeSound(t.name)"
              class="h-[50px] px-3.5 rounded-xl bg-car-card border border-car-border text-car-text text-[13.5px] font-bold hover:border-car-accent cursor-pointer shadow-sm transition-colors"
            >
              {{ t.name }}
            </button>
          </div>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="flex items-center justify-between w-full">
        <button 
          @click="resetToDefault"
          class="h-[56px] px-6 rounded-2xl bg-car-item border-2 border-car-border text-car-text hover:text-car-accent font-black text-[17px] cursor-pointer hover:border-car-border-light shadow-sm transition-colors flex items-center"
        >
          恢复出厂原声
        </button>
        <button 
          @click="closeModal('voiceItemSettings')"
          class="h-[56px] px-10 bg-car-item border-2 border-car-accent text-car-text font-black text-[18.5px] rounded-2xl cursor-pointer hover:border-car-accent shadow-md"
        >
          完成并关闭
        </button>
      </div>
    </template>
  </ModalWrapper>
</template>

<script setup>
import { ref, computed, watch } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import { store, bridge, closeModal, showToast } from '../../store';

const targetItem = computed(() => store.modals.voiceItemSettings);
const customFilePath = ref('');
const customFileName = ref('');
const downloadAudioFiles = ref([]);
const loadingDownload = ref(false);
const installedThemes = ref([]);
const itemChannel = ref('music');

function loadDownloadAudioFiles() {
  loadingDownload.value = true;
  try {
    const res = bridge.call('scanAudioFilesInDownload');
    downloadAudioFiles.value = JSON.parse(res || '[]');
  } catch (e) {
    console.error('scanAudioFilesInDownload error:', e);
    downloadAudioFiles.value = [];
  } finally {
    loadingDownload.value = false;
  }
}

function testDownloadAudio(path) {
  if (!path) return;
  showToast('正在试听下载目录音频...');
  bridge.call('playCustomAudioPath', path);
}

function importAndBindDownloadAudio(fileName) {
  if (!targetItem.value) return;
  const key = targetItem.value.key;
  showToast(`正在安全导入「${fileName}」...`);
  try {
    const raw = bridge.call('importCustomVoiceFile', key, fileName);
    const res = JSON.parse(raw || '{}');
    if (res.success && res.path) {
      customFilePath.value = res.path;
      customFileName.value = res.originalName || fileName;
      localStorage.setItem(`geely_voice_file_${key}`, res.path);
      localStorage.setItem(`geely_voice_name_${key}`, customFileName.value);
      showToast(`已成功将「${fileName}」绑定为本声效！`);
    } else {
      showToast(`导入绑定失败: ${res.error || '未知原因'}`, 'error');
    }
  } catch (e) {
    showToast(`导入异常: ${e.message}`, 'error');
  }
}

const channelOptions = [
  { value: 'music', label: '普通媒体' },
  { value: 'nav', label: '导航引导' },
  { value: 'notification', label: '系统提示' }
];



const channelHint = computed(() => {
  if (itemChannel.value === 'nav') return '跟随导航音量，与媒体音量独立调节';
  if (itemChannel.value === 'notification') return '跟随系统警报/雷达音量，不受媒体静音影响';
  return '跟随车机主媒体音量 (听歌通道)，默认推荐';
});

function setItemChannel(ch) {
  if (!targetItem.value) return;
  itemChannel.value = ch;
  store.vehicleAuto[`channel_${targetItem.value.key}`] = ch;
  bridge.call('setVoiceItemChannel', targetItem.value.key, ch);
  showToast(ch === 'music' ? '已恢复普通媒体声道' : `已切至${ch === 'nav' ? '导航引导' : '系统提示'}声道`);
}

// v1.7.49: 已全面升级车规级满电平输出，增益接口下线保持空实现防报错与门禁对齐
function setVoiceItemOffset() {}

function loadInstalledThemes() {
  try {
    const raw = bridge.call('getVoiceThemesJson');
    if (raw) {
      const data = typeof raw === 'string' ? JSON.parse(raw) : raw;
      installedThemes.value = data.themes || [];
    }
  } catch (e) {
    installedThemes.value = [];
  }
}

const VOICE_ALIAS_MAP = {
    door_fl: ['主驾车门开启', '主驾开门', '主驾驶开门', '主驾门开', '通用开门', '开门', '车门开启'],
    door_fl_close: ['主驾开门关闭', '主驾车门关闭', '主驾关门', '主驾驶关门', '关门', '车门关闭'],
    door_fr: ['副驾车门开启', '副驾开门', '副驾驶开门', '副驾门开'],
    door_fr_close: ['副驾车门关闭', '副驾关门', '副驾驶关门'],
    door_rl: ['左后车门开启', '左后开门', '左后门开'],
    door_rl_close: ['左后车门关闭', '左后关门'],
    door_rr: ['右后车门开启', '右后开门', '右后门开'],
    door_rr_close: ['右后车门关闭', '右后关门'],
    door_open: ['主驾车门开启', '开门', '车门开启', '车门打开', '主驾开门'],
    door_close: ['主驾车门关闭', '主驾开门关闭', '关门', '车门关闭'],
    gear_p: ['P挡', '动力已锁止【P】', '挂入P挡', '驻车挡'],
    gear_d: ['D挡', '前进挡【D】', '挂入D挡', '前进挡'],
    gear_r: ['R挡', '倒车挡注意安全【R】', '挂入R挡', '倒车挡', '倒挡'],
    gear_n: ['N挡', '当前空挡，注意溜车【N】', '挂入N挡', '空挡'],
    mode_comfort: ['舒适模式', '舒适'],
    mode_sport: ['运动模式', '运动'],
    mode_eco: ['经济模式', '经济'],
    mode_smart: ['智能模式', '智能'],
    start: ['车辆已启动系统自检正常【启动】', '启动', '点火', '欢迎乘坐量子号飞船【启动】'],
    stop: ['车辆已熄火下次再见【熄火】', '熄火', '下电'],
    trunk_open: ['后备箱开启', '尾门开启'],
    trunk_close: ['后备箱关闭', '尾门关闭']
  };

function selectThemeSound(themeName) {
  if (!targetItem.value) return;
  const th = installedThemes.value.find(t => t.name === themeName);
  const baseKey = targetItem.value.key;
  const soundFile = targetItem.value.soundFile || (baseKey + '.mp3');
  let finalName = soundFile;

  if (th && th.audioFiles && th.audioFiles.length > 0) {
    const exact = th.audioFiles.find(f => f.toLowerCase() === soundFile.toLowerCase());
    if (exact) {
      finalName = exact;
    } else {
      const aliases = VOICE_ALIAS_MAP[baseKey] || [];
      let found = null;
      for (const alias of aliases) {
        found = th.audioFiles.find(f => {
          const base = f.includes('.') ? f.substring(0, f.lastIndexOf('.')) : f;
          return base === alias;
        });
        if (found) break;
      }
      if (!found) {
        for (const alias of aliases) {
          found = th.audioFiles.find(f => {
            const base = f.includes('.') ? f.substring(0, f.lastIndexOf('.')) : f;
            return base.includes(alias);
          });
          if (found) break;
        }
      }
      if (found) finalName = found;
    }
  }

  customFilePath.value = `/sdcard/GeelyPilot/voices/${themeName}/${finalName}`;
  saveAudioFilePath();
  showToast(`已快捷绑定【${themeName}】的 ${finalName}`);
}

watch(() => store.modals.voiceItemSettings, (item) => {
  if (item && item.key) {
    customFilePath.value = localStorage.getItem(`geely_voice_file_${item.key}`) || '';
    customFileName.value = localStorage.getItem(`geely_voice_name_${item.key}`) || '';
    itemChannel.value = store.vehicleAuto[`channel_${item.key}`] || 'music';
    // 【2026-12-07 二级弹窗缓慢修复】
    // 病根：这两个都是同步阻塞的磁盘遍历 ——
    //   scanAudioFilesInDownload 要列 Download 目录并对每个文件格式化大小与时间；
    //   getVoiceThemesJson 要遍历语音主题目录，还要逐个 listFiles() 进去数音频。
    // 原来在 watch 里同步连调，车机闪存上就是几百毫秒卡顿，车主看到的是
    // 「点完换声音，顿一下界面才慢慢出来」。
    // 改法：弹窗先出界面，扫描延后再做。
    //
    // 【2026-12-09 车主实测仍卡，再调一次】
    // 原来延 60ms，正好压在弹窗出现动画的中段，扫描一跑动画就断帧。
    // 现在弹窗已无过渡动画，扫描改为分两拍：先扫主题，再扫下载目录文件，
    // 两拍错开不挤在同一帧，车主点下去立刻有完整画面。
    setTimeout(() => {
      if (!store.modals.voiceItemSettings) return;   // 弹窗已关就别白扫
      loadInstalledThemes();
      setTimeout(() => {
        if (!store.modals.voiceItemSettings) return;
        loadDownloadAudioFiles();
      }, 80);
    }, 120);
  } else {
    customFilePath.value = '';
    customFileName.value = '';
    itemChannel.value = 'music';
  }
});

const activeVoiceTypeLabel = computed(() => {
  if (customFilePath.value.trim()) return '自定义本地音频';

  return '出厂官方原声 (晓晓)';
});

const activeVoiceDesc = computed(() => {
  if (customFilePath.value.trim()) {
    return customFileName.value ? `已绑定: ${customFileName.value}` : customFilePath.value.trim();
  }

  return '官方精调晓晓知性女声 · 舒缓温润';
});

function testCurrentAudio() {
  if (targetItem.value) {
    bridge.call('testVehicleVoice', targetItem.value.key);
  }
}

function testAudioFile() {
  if (!customFilePath.value.trim()) {
    showToast('请先输入音频文件路径', 'warn');
    return;
  }
  showToast('正在试听音频文件...');
  bridge.call('playCustomAudioPath', customFilePath.value.trim());
}

function saveAudioFilePath() {
  if (!targetItem.value) return;
  const key = targetItem.value.key;
  const path = customFilePath.value.trim();
  localStorage.setItem(`geely_voice_file_${key}`, path);
  const soundFile = targetItem.value.soundFile || (key + '.mp3');
  // 双键兼容：带 .mp3 与不带后缀双写，保证底层所有查找逻辑均可直接命中
  bridge.call('setVehicleAutomationStringSetting', `custom_voice_${soundFile}`, path);
  bridge.call('setVehicleAutomationStringSetting', `custom_voice_${key}`, path);
  if (key === 'door_fl') {
    bridge.call('setVehicleAutomationStringSetting', 'custom_voice_door_open.mp3', path);
    bridge.call('setVehicleAutomationStringSetting', 'custom_voice_door_open', path);
  } else if (key === 'door_open') {
    bridge.call('setVehicleAutomationStringSetting', 'custom_voice_door_fl.mp3', path);
    bridge.call('setVehicleAutomationStringSetting', 'custom_voice_door_fl', path);
  }
  showToast('自定义音频文件已成功绑定并生效');
}

function resetToDefault() {
  if (!targetItem.value) return;
  const key = targetItem.value.key;
  customFilePath.value = '';
  customFileName.value = '';
  localStorage.removeItem(`geely_voice_text_${key}`);
  localStorage.removeItem(`geely_voice_file_${key}`);
  localStorage.removeItem(`geely_voice_name_${key}`);
  bridge.call('resetCustomVoice', key);
  bridge.call('setVehicleAutomationStringSetting', `custom_voice_${targetItem.value.soundFile || key + '.mp3'}`, '');
  bridge.call('setVehicleAutomationStringSetting', `custom_voice_${key}`, '');
  bridge.call('setVehicleAutomationStringSetting', `custom_voice_name_${key}`, '');
  if (key === 'door_fl') {
    bridge.call('setVehicleAutomationStringSetting', 'custom_voice_door_open.mp3', '');
    bridge.call('setVehicleAutomationStringSetting', 'custom_voice_door_open', '');
    bridge.call('setVehicleAutomationStringSetting', 'custom_voice_name_door_open', '');
  }
  showToast('已恢复为出厂默认晓晓温婉知性原声');
}
</script>
