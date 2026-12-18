<template>
  <ModalWrapper
    :show="!!store.modals.tripLog"
    title="行程日志"
    :badge="`共 ${trips.length} 条`"
    maxWidthClass="max-w-[1080px]"
    bodyClass="p-6 space-y-4"
    @close="closeModal('tripLog')"
  >
    <div class="flex flex-col space-y-4">
      <!-- 行程日志总开关：默认关，车主自己打开之后才记录（一行搞定，不占竖向空间） -->
      <div class="flex items-center justify-between bg-car-item border-2 border-car-border rounded-xl px-5 py-3">
        <div class="flex items-center space-x-4 min-w-0">
          <span class="text-[17px] font-black text-car-text shrink-0">行程日志记录</span>
          <span class="text-[13.5px] text-car-sub font-bold truncate">
            {{ stateText }}
          </span>
        </div>
        <button
          @click="toggleEnabled"
          :disabled="toggling"
          class="min-h-[50px] px-6 rounded-xl border-2 font-black text-[15.5px] shadow-sm shrink-0 ml-4 cursor-pointer"
          :class="enabled
            ? 'bg-emerald-500/15 border-emerald-500/60 text-emerald-400'
            : 'bg-car-card border-car-border text-car-sub hover:border-car-border-light'"
        >
          {{ enabled ? '● 已开启' : '○ 已关闭' }}
        </button>
      </div>

      <div v-if="loading" class="py-8 text-center text-[16.5px] font-black text-car-sub">正在读取行程…</div>

      <div v-else-if="trips.length === 0" class="py-8 text-center text-[16.5px] font-black text-car-sub">
        {{ enabled ? '还没有行程日志。钥匙唤醒后助手会自动开始记录。' : '行程日志现在是关闭状态，所以还没有记录。' }}
      </div>

      <!-- 最多 5 条，两列铺开一屏放完，不需要上下拖动 -->
      <div v-else class="grid gap-3" :class="trips.length === 1 ? 'grid-cols-1' : 'grid-cols-2'">
        <div
          v-for="t in trips"
          :key="t.name"
          class="bg-car-card border-2 border-car-border rounded-xl px-4 py-3 flex items-center justify-between"
        >
          <div class="flex flex-col space-y-1 min-w-0">
            <div class="flex items-center space-x-2">
              <span class="text-[16.5px] font-black text-car-text whitespace-nowrap">{{ timeRange(t) }}</span>
              <span
                class="text-[12px] px-2 py-0.5 rounded-full border font-black whitespace-nowrap"
                :class="stateClass(t)"
              >{{ t.stateText }}</span>
            </div>
            <div class="text-[13.5px] text-car-sub font-bold truncate">
              {{ t.durationText }} · {{ t.sizeText }} · {{ t.parts }} 段
              <span v-if="t.zipExists" class="text-emerald-400"> · 已打包</span>
            </div>
          </div>

          <div class="flex items-center space-x-2 shrink-0 ml-3">
            <button
              @click="askZip(t)"
              :disabled="t.running || zipping"
              class="min-h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm"
              :class="(t.running || zipping)
                ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                : 'bg-car-item border-car-accent text-car-accent cursor-pointer'"
            >
              压缩
            </button>
            <button
              @click="askDelete(t)"
              :disabled="t.running || zipping"
              class="min-h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm"
              :class="(t.running || zipping)
                ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                : 'bg-car-item border-car-border text-car-text hover:text-rose-400 hover:border-rose-500 cursor-pointer'"
            >
              删除
            </button>
          </div>
        </div>
      </div>

      <!-- 打包进度：单行 + 细条，出现时也不把列表顶出屏幕 -->
      <div v-if="zipping" class="bg-car-item border-2 border-car-accent rounded-xl px-4 py-2.5">
        <div class="flex items-center justify-between mb-1.5">
          <span class="text-[14px] font-black text-car-accent truncate">正在打包：{{ zipName }}</span>
          <span class="text-[14px] font-black text-car-sub shrink-0 ml-3">{{ zipPercent }}%</span>
        </div>
        <div class="h-1.5 w-full bg-car-border rounded-full overflow-hidden">
          <div class="h-full bg-car-accent" :style="{ width: zipPercent + '%' }"></div>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="flex items-center justify-between w-full">
        <div class="text-[13.5px] text-car-sub font-bold">
          导航、WiFi、蓝牙、摄像头这类重复刷屏的噪音只留一两条，其余折成一行「已折叠 N 条」；分段写满 20MB 自动压缩存放。点「压缩」生成的压缩包放在 Download 根目录，手机扫码下载后发给助手分析。
        </div>
        <button
          @click="refresh"
          :disabled="loading || zipping"
          class="min-h-[50px] px-5 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[15px] cursor-pointer shadow-sm mr-4"
        >
          刷新列表
        </button>
      </div>
    </template>
  </ModalWrapper>
</template>

<script setup>
import { ref, computed, watch } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import { store, bridge, closeModal, showToast, openModal } from '../../store';

const trips = ref([]);
const loading = ref(false);
const enabled = ref(false);
const toggling = ref(false);
const zipping = ref(false);
const zipPercent = ref(0);
const zipMessage = ref('');
const zipName = ref('');

function parse(raw) {
  try {
    return JSON.parse(raw || '[]');
  } catch (e) {
    return [];
  }
}

function refresh() {
  loading.value = true;
  try {
    trips.value = parse(bridge.call('listTripLogs'));
  } catch (e) {
    trips.value = [];
    showToast('读取行程列表失败', 'error');
  } finally {
    loading.value = false;
  }
}

// 开关只管「行程开始那一刻」，拨动不打断当前这一条；因此界面上要说清现在到底在记什么
const recording = ref(false);
const ignited = ref(false);

const stateText = computed(() => {
  if (enabled.value && recording.value) {
    return ignited.value
      ? '已开启 · 正在记这一条（已点火，算正式行程）：熄火+开主驾门标记完成，记到车机断电'
      : '已开启 · 正在记这一条（还没点火，点火后转正式行程）';
  }
  if (enabled.value) {
    return '已开启 · 本条已结束，下次上车点火时开始记新的一条';
  }
  if (recording.value) {
    return '已关闭 · 这一条还在记，记到它自己结束为止（下一条行程起不再记）';
  }
  return '关闭中：不记录、不占空间。打开后从下一趟行程开始记';
});

function loadState() {
  try {
    const st = JSON.parse(bridge.call('getTripLogEnabled') || '{}');
    enabled.value = !!st.enabled;
    recording.value = !!st.recording;
    ignited.value = !!st.ignited;
  } catch (e) {
    enabled.value = false;
    recording.value = false;
    ignited.value = false;
  }
}

function toggleEnabled() {
  if (toggling.value) return;
  applyEnabled(!enabled.value);
}

function applyEnabled(next) {
  toggling.value = true;
  try {
    const st = JSON.parse(bridge.call('setTripLogEnabled', next) || '{}');
    enabled.value = !!st.enabled;
    recording.value = !!st.recording;
    ignited.value = !!st.ignited;
    showToast(st.toast || (enabled.value ? '行程日志已打开' : '行程日志已关闭'), enabled.value ? 'success' : 'info');
  } catch (e) {
    showToast('切换失败，请重试', 'error');
  } finally {
    toggling.value = false;
    refresh();
  }
}

watch(() => store.modals.tripLog, (open) => {
  if (open) {
    // 只有点开「行程」才读一次目录，关掉不再刷新
    loadState();
    refresh();
    const prog = parse(bridge.call('getTripZipProgress')) || {};
    zipping.value = !!prog.zipping;
    zipPercent.value = prog.percent || 0;
    zipMessage.value = prog.message || '';
    zipName.value = prog.name || '';
  }
});

function timeRange(t) {
  const start = (t.startTime || '').slice(5, 16); // 12-18 11:39
  const end = (t.endTime || '').slice(5, 16);
  if (end) {
    return `${start} → ${end.slice(6)}`;
  }
  return `${start} → 进行中`;
}

function stateClass(t) {
  if (t.running) {
    return 'bg-car-accent-bg border-car-accent text-car-accent';
  }
  return 'bg-car-item border-car-border text-car-sub';
}

function askZip(t) {
  if (t.running) return;
  openModal('confirm', {
    title: '打包这条行程日志',
    desc: `即将把 ${t.startTime || t.name} 这一整条行程的日志脱敏后打包成压缩包，放到 Download 根目录，手机扫快传二维码下载。\n\n打包成功后车机里的源文件夹会自动删除，只保留压缩包（约 ${t.sizeText}）。`,
    tip: '打包过程需要几十秒到一两分钟，期间不要关闭本窗口。',
    confirmText: '开始打包',
    onConfirm: () => {
      zipping.value = true;
      zipPercent.value = 0;
      zipName.value = t.name;
      zipMessage.value = '准备打包';
      bridge.call('zipTripLog', t.name);
    }
  });
}

function askDelete(t) {
  if (t.running) return;
  openModal('confirm', {
    title: '删除整条行程日志',
    desc: `即将删除 ${t.startTime || t.name} 这一整条行程的全部日志（含所有分段文件和摘要），删除后不可恢复。`,
    tip: '若还想留档，先点「压缩」生成压缩包再删。',
    isDanger: true,
    confirmText: '确认删除',
    onConfirm: () => {
      let res = { success: false, message: '删除失败' };
      try {
        res = JSON.parse(bridge.call('deleteTripLog', t.name) || '{}');
      } catch (e) {
        res = { success: false, message: '删除失败' };
      }
      showToast(res.success ? '✓ 已删除整条行程日志' : ('❌ ' + (res.message || '删除失败')));
      refresh();
    }
  });
}

window.onTripZipProgress = (percent, message) => {
  zipping.value = true;
  zipPercent.value = percent;
  zipMessage.value = message || '';
};

window.onTripZipFinished = (res) => {
  zipping.value = false;
  zipPercent.value = 0;
  zipMessage.value = '';
  if (res && res.success) {
    showToast('✓ ' + (res.message || '打包完成'), 'success');
  } else if (res) {
    showToast('❌ ' + (res.message || '打包失败'), 'error');
  }
  refresh();
};
</script>