<template>
  <ModalWrapper
    :show="!!store.modals.tripLog"
    title="行程日志"
    :badge="`共 ${trips.length} 趟`"
    maxWidthClass="max-w-[1080px]"
    bodyClass="p-6 space-y-4"
    @close="closeModal('tripLog')"
  >
    <!-- 刷新挪到标题栏、关闭按钮左边：底部那行留给说明文字，按钮不会再被长文字挤成上下两个字 -->
    <template #header-actions>
      <button
        @click="refresh"
        :disabled="loading || zipping"
        class="h-[56px] px-6 rounded-2xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[16px] cursor-pointer shadow-sm whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
      >
        刷新
      </button>
    </template>
    <div class="flex flex-col space-y-4">
      <!-- 行程日志总开关：默认关，车主自己打开之后才记录（一行搞定，不占竖向空间） -->
      <div class="flex items-center justify-between bg-car-item border-2 border-car-border rounded-xl px-5 py-3">
        <div class="flex items-center space-x-4 min-w-0">
          <span class="text-[17px] font-black text-car-text shrink-0">记录行程日志</span>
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
          {{ enabled ? '● 已打开' : '○ 已关闭' }}
        </button>
      </div>

      <div v-if="loading" class="py-8 text-center text-[16.5px] font-black text-car-sub">正在读取行程…</div>

      <div v-else-if="trips.length === 0" class="py-8 text-center text-[16.5px] font-black text-car-sub">
        {{ enabled ? '还没有记过。下一趟点着火就会开始记。' : '现在是关着的，所以没有记录。' }}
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
              <template v-if="t.zipped">
                压缩包 {{ t.zipSizeText || t.sizeText }}<span v-if="t.durationText"> · 开了 {{ t.durationText }}</span>
              </template>
              <template v-else>
                {{ t.durationText }} · {{ t.sizeText }} · 共 {{ t.parts }} 个文件
                <span v-if="t.zipExists" class="text-emerald-400"> · {{ t.running ? '已有当前快照' : '已打包好' }}</span>
              </template>
            </div>
            <div v-if="uploadCodes[t.name]" class="text-[12.5px] text-emerald-400 font-black truncate">
              已上传云端 · 识别码 {{ uploadCodes[t.name] }}
            </div>
          </div>

          <div class="flex items-center space-x-2 shrink-0 ml-3">
            <button
              v-if="!t.zipped"
              @click="askZip(t)"
              :disabled="zipping || (t.running && !t.ignited)"
              class="min-h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap"
              :class="(zipping || (t.running && !t.ignited))
                ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                : 'bg-car-item border-car-accent text-car-accent cursor-pointer'"
            >
              {{ t.running ? '打包当前' : '打包' }}
            </button>
            <button
              v-if="t.zipExists"
              @click="askUpload(t)"
              :disabled="!!uploadingName || zipping"
              class="min-h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap"
              :class="(uploadingName || zipping)
                ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                : 'bg-car-item border-car-accent text-car-accent cursor-pointer'"
            >
              上传云端
            </button>
            <button
              @click="askDelete(t)"
              :disabled="t.running || zipping || !!uploadingName"
              class="min-h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap"
              :class="(t.running || zipping || uploadingName)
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
          <span class="text-[14px] font-black text-car-accent truncate">正在打包这一趟…</span>
          <span class="text-[14px] font-black text-car-sub shrink-0 ml-3">{{ zipPercent }}%</span>
        </div>
        <div class="h-1.5 w-full bg-car-border rounded-full overflow-hidden">
          <div class="h-full bg-car-accent" :style="{ width: zipPercent + '%' }"></div>
        </div>
      </div>

      <!-- 上传进度：同样单行 + 细条，和打包进度长一个样 -->
      <div v-if="uploadingName" class="bg-car-item border-2 border-car-accent rounded-xl px-4 py-2.5">
        <div class="flex items-center justify-between mb-1.5">
          <span class="text-[14px] font-black text-car-accent truncate">正在上传压缩包到云端… {{ uploadStepText }}</span>
          <span class="text-[14px] font-black text-car-sub shrink-0 ml-3">{{ uploadPercent }}%</span>
        </div>
        <div class="h-1.5 w-full bg-car-border rounded-full overflow-hidden">
          <div class="h-full bg-car-accent" :style="{ width: uploadPercent + '%' }"></div>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="flex items-center justify-between w-full">
        <div class="text-[13.5px] text-car-sub font-bold">
          导航、蓝牙、WiFi、摄像头这些反复刷屏的内容只留一两条，其余折成一行「已折叠 N 条」，不影响查问题也不占地方。一段写满 20MB 会自动压小存好。点「打包」会生成一个压缩包放进 Download（最多留最近 5 个，旧的自动清掉）；点「上传云端」直接把压缩包传上去，出 6 位识别码，云端留 30 天。
        </div>
      </div>
    </template>
  </ModalWrapper>
</template>

<script setup>
import { ref, computed, watch } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import { store, bridge, closeModal, showToast, openModal } from '../../store';
import { addLogUploadListener, installLogUploadDispatch } from '../../utils/logUploadDispatch';

const trips = ref([]);
const loading = ref(false);
const enabled = ref(false);
const toggling = ref(false);
const zipping = ref(false);
const zipPercent = ref(0);
const zipMessage = ref('');
const zipName = ref('');

// 行程压缩包上传：和诊断日志走同一条云端通道、同一个 6 位识别码
const uploadingName = ref('');
const uploadPercent = ref(0);
const uploadStepText = ref('');
const uploadCodes = ref({});   // { 行程名: 识别码 }，来自本地历史，刷新列表时重读
const TRIP_UPLOAD_HISTORY_KEY = 'geely_trip_upload_history';

function loadUploadCodes() {
  try {
    const raw = localStorage.getItem(TRIP_UPLOAD_HISTORY_KEY);
    uploadCodes.value = raw ? (JSON.parse(raw) || {}) : {};
  } catch (e) {
    uploadCodes.value = {};
  }
}

function recordUploadCode(name, code) {
  if (!name || !code) return;
  try {
    const history = { ...(uploadCodes.value || {}) };
    history[name] = code;
    uploadCodes.value = history;
    localStorage.setItem(TRIP_UPLOAD_HISTORY_KEY, JSON.stringify(history));
  } catch (e) {}
}

function parse(raw) {
  try {
    return JSON.parse(raw || '[]');
  } catch (e) {
    return [];
  }
}

function refresh() {
  loading.value = true;
  loadUploadCodes();
  try {
    trips.value = parse(bridge.call('listTripLogs'));
  } catch (e) {
    trips.value = [];
    showToast('没读到行程列表，再试一次', 'error');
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
      ? '正在记这一趟：熄火后开主驾门就算记完，一直记到车机断电'
      : '正在记这一趟：点着火之后才算正式开始';
  }
  if (enabled.value) {
    return '已经打开：下一趟点着火就开始记';
  }
  if (recording.value) {
    return '已经关掉：这一趟还会记完，下一趟起不再记';
  }
  return '关着：不记、不占地方。打开后下一趟点着火开始记';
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
    showToast('开关没拨成功，再试一次', 'error');
  } finally {
    toggling.value = false;
    refresh();
  }
}

watch(() => store.modals.tripLog, (open) => {
  if (open) {
    // 只有点开「行程」才读一次目录，关掉不再刷新
    loadState();
    loadUploadCodes();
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
  if (t.zipped) {
    return start;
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
  if (t.running && !t.ignited) return;
  const running = !!t.running;
  openModal('confirm', {
    title: running ? '打包这一趟当前的进度' : '打包这一趟的日志',
    desc: running
      ? `会把 ${t.startTime || t.name} 这一趟到现在的日志里车架号、手机号这类私人信息先抹掉，再打成一个压缩包放进 Download，手机扫快传二维码就能取走。\n\n这一趟还在继续记，原始日志不会删；之后记完再打包会换成完整版（约 ${t.sizeText}）。`
      : `会把 ${t.startTime || t.name} 这一趟的日志里车架号、手机号这类私人信息先抹掉，再打成一个压缩包放进 Download，手机扫快传二维码就能取走。\n\n打包好之后车机里这份原始文件会自动删掉，只留压缩包（约 ${t.sizeText}）。`,
    tip: '大概要几十秒到一两分钟，这期间别关这个窗口。',
    confirmText: '开始打包',
    onConfirm: () => {
      zipping.value = true;
      zipPercent.value = 0;
      zipName.value = t.name;
      zipMessage.value = '马上开始打包';
      bridge.call('zipTripLog', t.name);
    }
  });
}

function askDelete(t) {
  if (t.running) return;
  openModal('confirm', {
    title: t.zipped ? '删除这个压缩包' : '删除这一趟的日志',
    desc: t.zipped
      ? `会把 ${t.startTime || t.name} 这一趟的压缩包删掉（云端已经传过的那份不受影响），删了找不回来。`
      : `会把 ${t.startTime || t.name} 这一趟的日志文件全删掉，删了找不回来。`,
    tip: t.zipped ? '云端留 30 天，识别码还在的话不用留本地。' : '想留底就先点「打包」，打包完再删。',
    isDanger: true,
    confirmText: '确认删除',
    onConfirm: () => {
      let res = { success: false, message: '没删掉' };
      try {
        res = JSON.parse(bridge.call('deleteTripLog', t.name) || '{}');
      } catch (e) {
        res = { success: false, message: '没删掉' };
      }
      showToast(res.success ? '✓ 已经删掉这一趟' : ('❌ ' + (res.message || '没删掉')));
      refresh();
    }
  });
}

function askUpload(t) {
  if (!t.zipExists || uploadingName.value) return;
  openModal('confirm', {
    title: '上传压缩包到云端',
    desc: `会把 ${t.startTime || t.name} 这一趟的压缩包（${t.zipSizeText || t.sizeText}）传到云端日志，传完出一个 6 位识别码，凭识别码就能取回。云端只留 30 天，到期自动销毁。\n\n压缩包里的车架号、手机号这类私人信息打包时已经抹掉了；本地压缩包不会自动删，还按最近 5 个滚动保留。`,
    tip: '大概要几十秒到一两分钟，这期间别关这个窗口。',
    confirmText: '开始上传',
    onConfirm: () => startUpload(t)
  });
}

let tripUploadOwned = false;
let localTripCode = '';

function startUpload(t) {
  uploadingName.value = t.name;
  uploadPercent.value = 0;
  uploadStepText.value = '正在建立云端安全通道...';
  localTripCode = String(Math.floor(100000 + Math.random() * 900000));
  tripUploadOwned = true;
  try {
    bridge.call('uploadDiagnosticLog', t.zipPath, localTripCode);
  } catch (e) {
    tripUploadOwned = false;
    uploadingName.value = '';
    showToast('❌ 上传没起来：' + e, 'error');
  }
}

addLogUploadListener({
  onProgress: (percent, upKb, totKb, text) => {
    if (!tripUploadOwned) return;
    uploadPercent.value = Math.min(100, Math.max(0, percent));
    if (text) uploadStepText.value = text;
  },
  onFinished: (res) => {
    if (!tripUploadOwned) return;
    tripUploadOwned = false;
    const name = uploadingName.value;
    uploadingName.value = '';
    uploadPercent.value = 0;
    uploadStepText.value = '';
    if (res && res.success) {
      const code = res.code || localTripCode;
      recordUploadCode(name, code);
      showToast('✓ 已上传云端，识别码 ' + code, 'success');
    } else {
      showToast('❌ ' + ((res && res.message) || '上传失败，检查下车机网络再试'), 'error');
    }
  }
});
installLogUploadDispatch();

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
    showToast('✓ ' + (res.message || '打包好了'), 'success');
  } else if (res) {
    showToast('❌ ' + (res.message || '打包失败'), 'error');
  }
  refresh();
};
</script>