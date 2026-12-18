<template>
  <ModalWrapper
    :show="!!store.modals.tripLog"
    title="行程日志"
    :badge="`共 ${trips.length} 条`"
    maxWidthClass="max-w-[1020px]"
    @close="closeModal('tripLog')"
  >
    <div class="flex flex-col space-y-4">
      <!-- 行程日志总开关：默认关，车主自己打开之后才记录 -->
      <div class="flex items-center justify-between bg-car-item border-2 border-car-border rounded-2xl px-5 py-4">
        <div class="flex flex-col space-y-1 min-w-0 pr-4">
          <span class="text-[17.5px] font-black text-car-text">行程日志记录</span>
          <span class="text-[13.5px] text-car-sub font-bold leading-relaxed">
            <template v-if="enabled">
              已开启：钥匙唤醒后自动建文件夹记录（含迎宾），点火转正，主驾开门标记结束，一直写到车机断电；只保留最近 5 条。
            </template>
            <template v-else>
              现在是关闭状态，不记录、不占空间。打开后从此开始记录，钥匙唤醒就会自动记。
            </template>
          </span>
        </div>
        <button
          @click="toggleEnabled"
          :disabled="toggling"
          class="min-h-[54px] px-7 rounded-xl border-2 font-black text-[16.5px] shadow-sm shrink-0 cursor-pointer"
          :class="enabled
            ? 'bg-emerald-500/15 border-emerald-500/60 text-emerald-400'
            : 'bg-car-card border-car-border text-car-sub hover:border-car-border-light'"
        >
          {{ enabled ? '● 已开启' : '○ 已关闭' }}
        </button>
      </div>

      <div v-if="loading" class="py-10 text-center text-[17px] font-black text-car-sub">正在读取行程…</div>

      <div v-else-if="trips.length === 0" class="py-10 text-center text-[17px] font-black text-car-sub">
        {{ enabled ? '还没有行程日志。钥匙唤醒后助手会自动开始记录。' : '行程日志现在是关闭状态，所以还没有记录。' }}
      </div>

      <div v-else class="flex flex-col space-y-3">
        <div
          v-for="t in trips"
          :key="t.name"
          class="bg-car-card border-2 border-car-border rounded-2xl px-5 py-4 flex items-center justify-between"
        >
          <div class="flex flex-col space-y-1.5 min-w-0">
            <div class="flex items-center space-x-3">
              <span class="text-[18.5px] font-black text-car-text truncate">{{ timeRange(t) }}</span>
              <span
                class="text-[13px] px-2.5 py-1 rounded-full border font-black whitespace-nowrap"
                :class="stateClass(t)"
              >{{ t.stateText }}</span>
            </div>
            <div class="text-[14.5px] text-car-sub font-bold">
              {{ t.durationText }} · {{ t.sizeText }} · {{ t.parts }} 段
              <span v-if="t.zipExists" class="text-emerald-400"> · 已有压缩包</span>
            </div>
          </div>

          <div class="flex items-center space-x-3 shrink-0 ml-5">
            <button
              @click="askZip(t)"
              :disabled="t.running || zipping"
              class="min-h-[52px] px-6 rounded-xl border-2 font-black text-[15.5px] flex items-center shadow-sm"
              :class="(t.running || zipping)
                ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                : 'bg-car-item border-car-accent text-car-accent hover:border-car-accent cursor-pointer'"
            >
              压缩
            </button>
            <button
              @click="askDelete(t)"
              :disabled="t.running || zipping"
              class="min-h-[52px] px-6 rounded-xl border-2 font-black text-[15.5px] flex items-center shadow-sm"
              :class="(t.running || zipping)
                ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                : 'bg-car-item border-car-border text-car-text hover:text-rose-400 hover:border-rose-500 cursor-pointer'"
            >
              删除
            </button>
          </div>
        </div>
      </div>

      <div v-if="zipping" class="bg-car-item border-2 border-car-accent rounded-2xl px-5 py-4">
        <div class="flex items-center justify-between mb-2">
          <span class="text-[15.5px] font-black text-car-accent">正在打包：{{ zipName }}</span>
          <span class="text-[15px] font-black text-car-sub">{{ zipPercent }}%</span>
        </div>
        <div class="h-2.5 w-full bg-car-border rounded-full overflow-hidden">
          <div class="h-full bg-car-accent" :style="{ width: zipPercent + '%' }"></div>
        </div>
        <div class="mt-2 text-[13.5px] text-car-sub font-bold">{{ zipMessage }}</div>
      </div>
    </div>

    <template #footer>
      <div class="flex items-center justify-between w-full">
        <div class="text-[14px] text-car-sub font-bold">
          压缩包放在 Download 根目录，手机扫快传二维码下载后发给助手分析。
        </div>
        <button
          @click="refresh"
          :disabled="loading || zipping"
          class="min-h-[50px] px-6 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[15.5px] cursor-pointer shadow-sm mr-4"
        >
          刷新列表
        </button>
      </div>
    </template>
  </ModalWrapper>
</template>

<script setup>
import { ref, watch } from 'vue';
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

function loadState() {
  try {
    const st = JSON.parse(bridge.call('getTripLogEnabled') || '{}');
    enabled.value = !!st.enabled;
  } catch (e) {
    enabled.value = false;
  }
}

function toggleEnabled() {
  if (toggling.value) return;
  if (enabled.value) {
    openModal('confirm', {
      title: '关闭行程日志记录',
      desc: '关闭后立刻停止记录：当前这趟行程就地收尾保存（如果一直没点火，则整段丢弃不占空间），之后钥匙唤醒也不再自动记录。',
      tip: '已经保存的行程不会被删，仍然可以压缩或删除。',
      isDanger: true,
      confirmText: '确认关闭',
      onConfirm: () => applyEnabled(false)
    });
    return;
  }
  applyEnabled(true);
}

function applyEnabled(next) {
  toggling.value = true;
  try {
    const st = JSON.parse(bridge.call('setTripLogEnabled', next) || '{}');
    enabled.value = !!st.enabled;
    showToast(enabled.value ? '✓ 行程日志已开启，从此开始记录' : '行程日志已关闭', enabled.value ? 'success' : 'info');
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