<template>
  <Teleport to="body">
    <div 
      v-if="show" 
      :class="['fixed top-0 left-0 w-screen h-screen flex items-center justify-center p-6 select-none', zIndexClass || 'z-50']"
      style="position: fixed; top: 0; left: 0; right: 0; bottom: 0; width: 100vw; height: 100vh; background-color: rgba(0, 0, 0, 0.65);"
      @click.self="handleBackdropClick"
    >
      <div 
        :class="[
          'tb-modal-surface rounded-3xl overflow-hidden flex flex-col w-full shadow-2xl modal-card-anim',
          'border border-car-border',
          maxWidthClass || 'max-w-[1000px]',
          maxHeightClass || 'max-h-[90vh]'
        ]"
      >
        <!-- 弹窗标题栏 (车规加高 80px：标题左区独占可自动换行完整显示，徽标+关闭按钮右区成组永不挤压错位) -->
        <div :class="['min-h-[80px] px-8 py-4 border-b border-car-border flex items-center justify-between shrink-0 tb-modal-surface', headerClass]">
          <div class="flex-1 min-w-0 flex items-center space-x-4">
            <div class="text-[25px] font-black text-car-text tracking-wide leading-[1.3] shrink-0">{{ title }}</div>
            <slot name="header-after-title" />
          </div>
          <div class="shrink-0 ml-5 flex items-center space-x-3">
            <slot name="header-actions" />
            <span v-if="badge" class="text-[13.5px] px-3 py-1.5 rounded-full border border-car-border bg-car-item text-car-sub font-black whitespace-nowrap">
              {{ badge }}
            </span>
            <button 
              v-if="showCloseButton !== false"
              @click="close"
 class="h-[56px] px-6 rounded-2xl bg-car-item border-2 border-car-border text-car-sub hover:text-car-text font-black text-[18px] cursor-pointer hover:border-car-border-light shadow-sm"
            >
              关闭
            </button>
          </div>
        </div>

        <!-- 弹窗主体内容 (独立平滑滚动，实体隔离彻底杜绝 Android 9 gap 塌陷与透视穿帮)
             【单滚动条铁律 v1.8.33.15】bodyScroll=false 时正文不滚、只让位，
             把滚动权交给内容自己（如守护日志屏），避免内层外层两条竖滚动槽并排。 -->
        <div :class="['flex-1 tb-modal-surface', bodyScroll === false ? 'overflow-hidden flex flex-col min-h-0' : 'overflow-y-auto', bodyClass || 'p-8 space-y-6']">
          <slot />
        </div>

        <!-- 底部可选操作栏 (车规加高 84px) -->
        <div v-if="$slots.footer" :class="['px-8 py-5 border-t border-car-border tb-modal-surface shrink-0 flex items-center justify-end space-x-4', footerClass]">
          <slot name="footer" />
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup>
import { watch } from 'vue';
import { playTouchFeedback } from '../../utils/sound';
import { markModalShown } from '../../utils/uiTiming';

const props = defineProps({
  show: Boolean,
  title: String,
  badge: String,
  maxWidthClass: String,
  maxHeightClass: String,
  bodyClass: String,
  headerClass: String,
  footerClass: String,
  zIndexClass: String,
  // 正文是否可滚（默认滚）。守护日志这类「内容自己滚」的弹窗传 false，
  // 关掉正文滚动，杜绝内外两条竖滚动槽并排。
  bodyScroll: {
    type: Boolean,
    default: true
  },
  showCloseButton: {
    type: Boolean,
    default: true
  },
  closeOnBackdrop: {
    type: Boolean,
    default: true
  }
});

const emit = defineEmits(['close']);

// 【点击打点】弹窗一置为显示就量「点击→出现→首帧→稳定」耗时并写进助手日志。
// 纯观测：不改渲染、不加延迟，用来定位车主反馈的「点完要等一下才弹出」。
watch(() => props.show, (v) => {
  if (v) markModalShown(props.title || '弹窗');
});

function close() {
  playTouchFeedback();
  emit('close');
}

function handleBackdropClick() {
  if (props.closeOnBackdrop) {
    close();
  }
}
</script>

<style scoped>
/* 弹窗专用实底（二级/三级弹窗铁律）：
   弹窗是叠在页面内容之上的独立层，必须用 --bg-modal（96% 高实度）而不是 --bg-card。
   --bg-card 是「贴在实底页面上的玻璃卡」，夜间仅 13% 实度，用在弹窗上会让背后
   页面内容直接透上来，车主观感就是「弹窗过于透明、字看不清」。 */
.tb-modal-surface {
  background: var(--bg-modal, rgba(20, 27, 43, 0.96));
}

/* 【2026-12-09 车主决定：弹窗过渡动画全部去掉】
   病根：全屏遮罩 1920×720 做 0.2 秒透明度渐变，每一帧都要整屏重新混合一次，
   车机 GPU 吃不住就掉帧。车主实测反馈「弹窗出现和消失的时候卡」，且所有
   弹窗都一样卡 —— 因为这层动画是现有 20 个弹窗共用的。

   视频逐帧实测：弹窗开合都只用 1~2 帧就完成，中间没有任何过渡帧，说明车机
   把 0.2 秒动画压成了硬切，却仍然付出掉帧代价。动画没能顺滑播完，反而成了
   卡顿来源。

   改法：遮罩渐变与卡片缩放动画一并删除，弹窗直接出现、直接消失。
   不再有整屏逐帧混合，也不再有弹窗本体的缩放重算。 */
</style>
