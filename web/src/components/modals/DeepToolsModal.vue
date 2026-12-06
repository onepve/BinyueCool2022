<template>
  <ModalWrapper 
    :show="store.modals.deepTools" 
    title="方向盘按键码抓取"
    badge="调试工具"
    maxWidthClass="max-w-[1080px]"
    @close="closeModal('deepTools')"
  >
    <!-- 顶部说明卡 -->
    <div class="flex items-center justify-between bg-car-item border border-car-border rounded-3xl p-5 shadow-sm mb-5">
      <div class="flex items-center space-x-3.5">
        <StatusDot size="lg" :color="isCapturingKeys ? 'ok' : 'off'" :glow-px="isCapturingKeys ? 10 : 0" />
        <div class="flex flex-col">
          <div class="flex items-center space-x-2">
            <span class="text-[19px] font-black text-car-text">
              {{ isCapturingKeys ? '正在实时监听按键' : '按键监听已停止' }}
            </span>
            <span 
              :class="[
                'px-2 py-0.5 text-[11.5px] font-black rounded-full border',
                isCapturingKeys 
                  ? 'bg-emerald-500/15 border-emerald-500/50 text-emerald-400' 
                  : 'bg-car-card border-car-border text-car-sub'
              ]"
            >
              {{ isCapturingKeys ? '监听中' : '空闲' }}
            </span>
          </div>
          <span class="text-[13px] font-bold text-car-sub mt-0.5">
            {{ isCapturingKeys ? '请按下方向盘任意按键，下方将实时打印节点与十六进制键值' : '点击右侧按钮开始抓取方向盘按键码' }}
          </span>
        </div>
      </div>
      <div class="flex items-center space-x-3">
        <button 
          @click="toggleKeyEventCapture"
          :class="[
            'min-h-[56px] px-6 rounded-2xl border-2 font-black text-[15.5px] shadow-sm transition-all flex items-center justify-center cursor-pointer',
            isCapturingKeys
              ? 'bg-rose-500/20 border-rose-500 text-rose-400 animate-pulse'
              : 'bg-car-card border-car-accent text-car-accent hover:border-car-accent'
          ]"
        >
          <span :class="['w-2.5 h-2.5 rounded-full mr-2 shrink-0', isCapturingKeys ? 'bg-rose-500 animate-ping' : 'bg-car-accent']"></span>
          {{ isCapturingKeys ? '停止抓取' : '开始抓取按键码' }}
        </button>
        <button 
          @click="clearOutput"
          class="min-h-[56px] px-6 rounded-2xl bg-car-item border border-car-border text-car-sub hover:text-car-text font-bold text-[15.5px] cursor-pointer hover:border-car-border-light"
        >
          清屏
        </button>
      </div>
    </div>

    <!-- 实时抓取输出屏 -->
    <pre 
      ref="termContainer"
      :class="[
        'min-h-[300px] max-h-[420px] overflow-y-auto border-2 border-car-border rounded-2xl p-5 font-mono text-[15px] leading-relaxed select-text whitespace-pre-wrap shadow-inner transition-all',
        store.isNight ? 'bg-[var(--term-bg)] text-emerald-400' : 'bg-car-item text-emerald-700'
      ]"
    >{{ outputText || '等待开始抓取…\n\n点击上方【开始抓取按键码】，然后按下方向盘上的任意按键，这里会实时打印：\n  · /dev/input 事件节点\n  · 事件类型与十六进制键值（按下 / 抬起）' }}</pre>
  </ModalWrapper>
</template>

<script setup>
import { ref, watch, onMounted, nextTick } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import StatusDot from '../StatusDot.vue';
import { store, bridge, closeModal, showToast } from '../../store';

const isCapturingKeys = ref(false);
const outputText = ref('');
const termContainer = ref(null);

function scrollTop() {
  nextTick(() => {
    if (termContainer.value) termContainer.value.scrollTop = 0;
  });
}

function toggleKeyEventCapture() {
  if (isCapturingKeys.value) {
    stopKeyEventCapture();
  } else {
    startKeyEventCapture();
  }
}

function startKeyEventCapture() {
  if (store.deviceInfo.adb_master_switch === false) {
    showToast('系统特权通道未开启，该功能暂不可用');
    return;
  }
  try {
    const success = bridge.call('startKeyEventCapture');
    if (success) {
      isCapturingKeys.value = true;
      const tip = `[按键实时监听已启动 · 请按下方向盘任意按键]\n[说明: 屏幕将实时置顶打印捕获到的 /dev/input 节点与十六进制键值，再次点击按钮可立即停止]\n────────────────────────────────────────────────────────────\n`;
      outputText.value = tip + outputText.value;
      showToast('按键监听已开启，请按下方向盘按键');
      scrollTop();
    } else {
      showToast('启动按键监听失败，请稍后重试');
    }
  } catch (e) {
    showToast(`启动按键监听异常: ${e}`);
  }
}

function stopKeyEventCapture() {
  try {
    bridge.call('stopKeyEventCapture');
  } catch (e) {}
  isCapturingKeys.value = false;
  const tip = `[按键监听已主动停止]\n────────────────────────────────────────────────────────────\n`;
  outputText.value = tip + outputText.value;
  showToast('按键监听已停止');
  scrollTop();
}

function clearOutput() {
  outputText.value = '';
}

// 接收 Java 异步流式按键事件回调
window.onKeyEventCaptured = (line) => {
  if (!line || !line.trim()) return;
  const now = new Date();
  const timeStr = now.toTimeString().split(' ')[0] + '.' + String(now.getMilliseconds()).padStart(3, '0');
  const logLine = `[${timeStr}] ${line.trim()}\n`;
  outputText.value = logLine + outputText.value;
  scrollTop();
};

window.onKeyEventCaptureCompleted = (success, error) => {
  isCapturingKeys.value = false;
};

watch(() => store.modals.deepTools, (show) => {
  if (!show && isCapturingKeys.value) {
    stopKeyEventCapture();
  }
});
</script>
