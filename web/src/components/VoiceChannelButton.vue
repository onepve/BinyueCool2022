<template>
  <button
    type="button"
    @click.stop="cycle"
 :class="['w-full px-3 rounded-xl bg-car-card text-car-sub hover:text-car-text font-black cursor-pointer active:scale-95', large ? 'h-[64px] text-[15px]' : 'h-[50px] text-[13px]']"
  >
    通道：{{ label }}
  </button>
</template>

<script setup>
// ============================================================================
// VoiceChannelButton — 单项声效输出通道切换
// 直接长在卡片上，点一下循环切：普通媒体 → 导航引导 → 系统提示，按钮上写着当前通道。
// 原先这套选择藏在一个二级弹窗里，弹窗一开还要扫磁盘目录；
// 语音主题与自定义音频下线后已无目录可扫，现在只读 store 里已有的 channel_<key>，零磁盘开销。
// ============================================================================
import { computed } from 'vue';
import { store, bridge, showToast } from '../store';
import { playTouchFeedback } from '../utils/sound';

const props = defineProps({
  voiceKey: { type: String, required: true },
  // 大号模式：仅车窗页的宽松卡片用（按钮 50 → 64px，字号 13 → 15px）
  large: { type: Boolean, default: false }
});

const ORDER = ['music', 'nav', 'notification'];
const LABELS = { music: '普通媒体', nav: '导航引导', notification: '系统提示' };

// 与原生读取口径一致：单项没单独设过就跟随全局语音通道
const current = computed(
  () => store.vehicleAuto[`channel_${props.voiceKey}`] || store.vehicleAuto.voice_audio_channel || 'music'
);
const label = computed(() => LABELS[current.value] || LABELS.music);

function cycle() {
  playTouchFeedback();
  const next = ORDER[(ORDER.indexOf(current.value) + 1) % ORDER.length];
  store.vehicleAuto[`channel_${props.voiceKey}`] = next;
  bridge.call('setVoiceItemChannel', props.voiceKey, next);
  // 切通道的唯一目的就是听效果：写完通道立刻用新通道播一遍。
  // 两者都排进同一个原生主线程队列，先写后播，读到的必定是新通道。
  bridge.call('testVehicleVoice', props.voiceKey);
  showToast(`已切至${LABELS[next]}通道`);
}
</script>
