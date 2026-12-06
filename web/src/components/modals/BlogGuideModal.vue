<template>
  <ModalWrapper 
    :show="store.modals.blogGuide" 
    title="缤越COOL说明 · 官方图文指引" 
    badge="onepve.com"
    maxWidthClass="max-w-[720px]"
    @close="closeModal('blogGuide')"
  >
    <div class="flex flex-col items-center text-center py-2 space-y-5">
      <!-- 顶部提示说明 -->
      <div class="text-[15.5px] text-car-sub font-bold leading-relaxed px-4">
        车机屏幕不便长篇阅读，推荐使用手机扫码查阅图文详解。<br/>
        包含缤越 COOL 双联屏原厂白名单解密、高德车机版飞屏与方控按键定制全攻略。
      </div>

      <!-- 二维码展示卡片 (车规深色语义卡片，独立白底衬垫保证扫码对比度) -->
      <div class="p-5 bg-car-item rounded-3xl border-2 border-car-border flex flex-col items-center justify-center shadow-lg">
        <div class="p-3 bg-[var(--bg-modal)] rounded-2xl shadow-inner">
          <canvas ref="canvasRef" width="220" height="220" class="rounded-xl"></canvas>
        </div>
      </div>

      <!-- 操作流程提示 -->
      <div class="text-[16px] text-car-text font-black">
        📱 打开手机微信 / 浏览器扫一扫 ➔ 边看教程边在车机操作
      </div>
    </div>
  </ModalWrapper>
</template>

<script setup>
import { ref, watch, nextTick } from 'vue';
import QRCode from 'qrcode';
import ModalWrapper from './ModalWrapper.vue';
import { store, closeModal } from '../../store';

const canvasRef = ref(null);
const blogUrl = 'https://onepve.com/geely-toolbox/';

function renderQrCode() {
  if (!canvasRef.value) return;
  QRCode.toCanvas(canvasRef.value, blogUrl, {
    width: 220,
    margin: 1,
    color: {
      dark: '#000000',
      light: '#FFFFFF'
    }
  }, (err) => {
    if (err) console.error('QR code render error:', err);
  });
}

watch(() => store.modals.blogGuide, (show) => {
  if (show) {
    nextTick(() => {
      renderQrCode();
      setTimeout(renderQrCode, 150);
    });
  }
});
</script>
