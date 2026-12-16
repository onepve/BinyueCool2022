<template>
  <div
    @click="handleClick"
 class="flex items-center justify-between px-3.5 min-h-[84px] rounded-2xl border-2 border-transparent cursor-pointer font-black text-[20px] tracking-wide bg-car-item text-car-text"
    title="点击查看关于与赞助作者信息"
  >
    <div class="flex items-center space-x-2.5 truncate">
      <span class="truncate">关于软件</span>
    </div>
    <span class="text-[20px] font-extrabold text-car-sub shrink-0">赞助作者</span>
  </div>
</template>

<script setup>
import { openModal } from '../store';
import { playTouchFeedback } from '../utils/sound';

const handleClick = () => {
  playTouchFeedback();
  openModal('about');
};
</script>
