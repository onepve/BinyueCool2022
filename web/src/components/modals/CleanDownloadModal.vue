<template>
  <ModalWrapper
    :show="store.modals.cleanDownload"
    title="车载下载目录清理"
    badge="存储空间优化"
    maxWidthClass="max-w-[880px]"
    @close="closeModal('cleanDownload')"
  >
    <div class="flex flex-col space-y-3.5">
      <!-- 选项 1：彻底全量清空 -->
      <div
        @click="confirmClean(1)"
 class="bg-car-card border-2 border-car-border rounded-2xl p-5 flex items-center justify-between cursor-pointer hover:border-car-border-light hover:bg-car-item shadow-sm group"
      >
        <div class="flex-1 min-w-0 pr-6 flex flex-col space-y-1">
          <div class="flex items-center space-x-2.5">
            <span class="text-[19px] font-black text-car-text">彻底全量清空</span>
            <span class="px-2.5 py-0.5 rounded-md bg-amber-500/15 border border-amber-500/30 text-amber-400 text-[12.5px] font-black">强力排障</span>
          </div>
          <span class="text-[14.5px] text-car-sub font-bold leading-relaxed">
            删光 Download 目录下的全部文件与所有子文件夹，包括照片、录音、日志导出和加油台账备份，删了无法恢复。只在存储极度告急、准备彻底重置时用。
          </span>
        </div>
        <button class="h-[52px] px-6 bg-car-card border-2 border-car-border text-car-text font-black text-[16px] rounded-xl group-hover:border-car-border-light shrink-0 pointer-events-none">
          全量清空
        </button>
      </div>

      <!-- 选项 2：智能安全清理 -->
      <div
        @click="confirmClean(2)"
 class="bg-car-card border-2 border-car-accent rounded-2xl p-5 flex items-center justify-between cursor-pointer hover:border-car-accent hover:bg-car-item shadow-md group"
      >
        <div class="flex-1 min-w-0 pr-6 flex flex-col space-y-1">
          <div class="flex items-center space-x-2.5">
            <span class="text-[19px] font-black text-car-text group-hover:text-car-accent">智能清理安装包</span>
            <span class="px-2.5 py-0.5 rounded-md bg-car-item border border-car-accent text-car-accent text-[12.5px] font-black">官方推荐</span>
          </div>
          <span class="text-[14.5px] text-car-sub font-bold leading-relaxed">
            只删安装包（*.apk 和手机快传留下的半截 *.apk.1）。照片、录音、日志导出、加油台账备份、所有文件夹都不动。
          </span>
        </div>
        <button class="h-[52px] px-6 bg-car-item border-2 border-car-accent text-car-text font-black text-[16px] rounded-xl group-hover:border-car-accent shrink-0 pointer-events-none">
          安全清理
        </button>
      </div>

      <!-- 选项 3：仅清理散落普通文件 -->
      <div
        @click="confirmClean(3)"
 class="bg-car-card border-2 border-car-border rounded-2xl p-5 flex items-center justify-between cursor-pointer hover:border-car-border-light hover:bg-car-item shadow-sm group"
      >
        <div class="flex-1 min-w-0 pr-6 flex flex-col space-y-1">
          <div class="flex items-center space-x-2.5">
            <span class="text-[19px] font-black text-car-text">仅清理根目录安装包</span>
            <span class="px-2.5 py-0.5 rounded-md bg-car-item border border-car-border text-car-sub text-[12.5px] font-black">保留所有文件夹</span>
          </div>
          <span class="text-[14.5px] text-car-sub font-bold leading-relaxed">
            只删 Download 最外面一层散落的安装包；下面的所有文件夹及里面任何东西都不碰。
          </span>
        </div>
        <button class="h-[52px] px-6 bg-car-card border-2 border-car-border text-car-text font-black text-[16px] rounded-xl group-hover:border-car-border-light shrink-0 pointer-events-none">
          仅清安装包
        </button>
      </div>
    </div>

    <template #footer>
      <div class="flex items-center justify-between w-full">
        <button
          @click="openFileManager"
 class="h-[52px] px-6 rounded-xl bg-car-item border border-car-border text-car-sub hover:text-car-text font-bold text-[15.5px] cursor-pointer hover:border-car-border-light"
        >
          查看 Download 目录
        </button>
        <button
          @click="closeModal('cleanDownload')"
          class="h-[52px] px-8 rounded-xl bg-car-item border-2 border-car-border text-car-text font-black text-[17px] cursor-pointer hover:border-car-border-light shadow-sm"
        >
          关闭
        </button>
      </div>
    </template>
  </ModalWrapper>
</template>

<script setup>
// ============================================================================
// CleanDownloadModal — 下载目录清理
// 只管「点哪个按钮清哪一类」，不统计占用大小。
// 原来顶部有一块「N 项 · 约 X MB」看板，为了显示它每次打开弹窗都要把整个
// Download 目录递归遍历一遍数文件、算字节数，车机闪存上就是一次几百毫秒的卡顿。
// 车主不需要这个数字，直接删掉，弹窗打开不再碰磁盘。
// ============================================================================
import ModalWrapper from './ModalWrapper.vue';
import { store, bridge, closeModal, openModal, showToast } from '../../store';

function openFileManager() {
  closeModal('cleanDownload');
  bridge.call('openFileManager');
}

function confirmClean(mode) {
  let title = '确认安全清理';
  let desc = '即将删除 Download 里的安装包（含半截 .apk.1）。照片、录音、日志导出、加油台账备份和所有文件夹都会保留。';
  let isDanger = false;

  if (mode === 1) {
    title = '【高危确认】彻底全量清空 Download 目录';
    desc = '即将清空 /sdcard/Download/ 下的全部文件与所有子文件夹，包括照片、录音、日志导出和加油台账备份。删了找不回来，请确认。';
    isDanger = true;
  } else if (mode === 3) {
    title = '确认仅清理根目录安装包';
    desc = '即将只删除 /sdcard/Download/ 最外面一层散落的安装包，所有子文件夹及里面的内容完全保留。';
    isDanger = false;
  }

  openModal('confirm', {
    title,
    desc,
    isDanger,
    confirmText: '确认立即执行清理',
    onConfirm: () => {
      showToast('正在执行下载目录清理...');
      bridge.call('cleanDownloadDirectory', mode);
    }
  });
}
</script>
