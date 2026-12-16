<template>
  <ModalWrapper
    :show="store.modals.fuelCloud"
    title="加油台账云备份"
    badge="行程油耗"
    maxWidthClass="max-w-[880px]"
    @close="closeModal('fuelCloud')"
  >
    <div class="flex flex-col space-y-5">
      <!-- 读不到完整车架号：直接说明为什么不能用，不给半残的入口 -->
      <div
        v-if="!store.fuelCloud.vinOk"
        class="bg-car-item border border-car-border rounded-2xl p-6 flex flex-col space-y-2"
      >
        <span class="text-[18px] font-black text-car-text">这台车机暂时用不了云备份</span>
        <span class="text-[14.5px] text-car-sub font-bold leading-relaxed">
          云备份要靠完整车架号认出是同一辆车，这台车机现在读不到。可以用「导出备份」把台账存到 U 盘或手机里。
        </span>
      </div>

      <template v-else>
        <!-- 状态条 -->
        <div class="bg-car-item border border-car-border rounded-2xl p-5 flex items-center justify-between shadow-sm">
          <div class="flex items-center space-x-3.5">
            <span
              class="w-3.5 h-3.5 rounded-full shrink-0"
              :class="(store.fuelCloud.configured && store.fuelCloud.enabled) ? 'bg-car-accent' : 'bg-car-sub'"
            ></span>
            <div class="flex flex-col">
              <span class="text-[17.5px] font-black text-car-text">{{ statusTitle }}</span>
              <span class="text-[14px] text-car-sub font-bold mt-0.5">
                <template v-if="store.fuelCloud.legacy">
                  云端是旧版备份，请重设一次口令，台账会自动按新格式重新上传
                </template>
                <template v-else-if="store.fuelCloud.configured && store.fuelCloud.enabled">
                  记一笔、改一笔、删一笔之后都会自动同步
                  <template v-if="store.fuelCloud.lastSync"> · 上次同步 {{ store.fuelCloud.lastSync }}</template>
                </template>
                <template v-else-if="store.fuelCloud.configured">
                  云端备份还在（{{ store.fuelCloud.cloudUpdatedAt || '时间未知' }}），重新开启即可继续自动同步
                </template>
                <template v-else-if="store.fuelCloud.cloudExists">
                  云端有一份备份（{{ store.fuelCloud.cloudUpdatedAt || '时间未知' }}），输入口令即可找回
                </template>
                <template v-else>开启后，车机恢复出厂也不用怕丢台账</template>
              </span>
            </div>
          </div>
          <button
            @click="onRefresh"
            :disabled="store.fuelCloud.busy"
            class="h-[52px] px-6 rounded-2xl bg-car-card border-2 border-car-border text-car-text font-black text-[16px] cursor-pointer hover:border-car-border-light shadow-sm shrink-0 disabled:opacity-50"
          >
            {{ store.fuelCloud.busyKind === 'check' ? '查询中…' : '刷新' }}
          </button>
        </div>

        <!-- 已开启：三个动作 -->
        <div v-if="store.fuelCloud.configured && store.fuelCloud.enabled" class="grid grid-cols-3 gap-3">
          <button
            @click="onUploadNow"
            :disabled="store.fuelCloud.busy"
            class="min-h-[64px] px-4 rounded-2xl bg-car-card border-2 border-car-accent text-car-accent font-black text-[16px] cursor-pointer hover:bg-car-accent hover:text-car-text shadow-sm disabled:opacity-50"
          >
            {{ store.fuelCloud.busyKind === 'upload' ? '备份中…' : '立即备份' }}
          </button>
          <button
            @click="toggleRestore"
            :disabled="store.fuelCloud.busy"
            class="min-h-[64px] px-4 rounded-2xl bg-car-card border-2 border-car-border text-car-text font-black text-[16px] cursor-pointer hover:border-car-border-light shadow-sm disabled:opacity-50"
          >
            从云端恢复
          </button>
          <button
            @click="onDisable"
            :disabled="store.fuelCloud.busy"
            class="min-h-[64px] px-4 rounded-2xl bg-car-card border-2 border-car-border text-car-sub font-black text-[16px] cursor-pointer hover:text-car-text shadow-sm disabled:opacity-50"
          >
            关闭云备份
          </button>
        </div>

        <!-- 已关闭：重新开启 + 删除云端备份（并排，防误删要二次确认） -->
        <div v-else-if="store.fuelCloud.configured && !store.fuelCloud.enabled && !store.fuelCloud.legacy" class="grid grid-cols-2 gap-3">
          <button
            @click="onUploadNow"
            :disabled="store.fuelCloud.busy"
            class="min-h-[64px] px-4 rounded-2xl bg-car-card border-2 border-car-accent text-car-accent font-black text-[16px] cursor-pointer hover:bg-car-accent hover:text-car-text shadow-sm disabled:opacity-50"
          >
            {{ store.fuelCloud.busyKind === 'upload' ? '开启中…' : '重新开启云备份' }}
          </button>
          <button
            @click="onDeleteCloud"
            :disabled="store.fuelCloud.busy"
            class="min-h-[64px] px-4 rounded-2xl bg-car-card border-2 border-rose-500/50 text-rose-400 font-black text-[16px] cursor-pointer hover:bg-rose-500/15 shadow-sm disabled:opacity-50"
          >
            {{ store.fuelCloud.busyKind === 'delete' ? '删除中…' : '删除云端备份' }}
          </button>
        </div>

        <!-- 口令卡片：查看 / 重设 -->
        <div
          v-if="store.fuelCloud.configured && !store.fuelCloud.legacy"
          class="bg-car-item border border-car-border rounded-2xl p-4 flex items-center justify-between"
        >
          <div class="flex items-center space-x-3">
            <span class="text-[14px] font-black text-car-sub">备份口令</span>
            <span class="text-[20px] font-mono font-black text-car-text tracking-widest">{{ passShown ? shownPass : '••••' }}</span>
            <button
              @click="togglePass"
              class="min-h-[50px] px-3 rounded-xl border border-car-border bg-car-card text-car-sub hover:text-car-text hover:border-car-accent text-[13px] font-bold cursor-pointer"
            >{{ passShown ? '隐藏' : '显示' }}</button>
          </div>
          <button
            @click="toggleRekey"
            class="min-h-[50px] px-4 rounded-xl border-2 border-car-border bg-car-card text-car-text hover:border-car-accent text-[14px] font-black cursor-pointer"
          >重设口令</button>
        </div>

        <!-- 重设口令面板 -->
        <div
          v-if="showRekey"
          class="bg-car-card border-2 border-car-border rounded-2xl p-5 flex flex-col space-y-4"
        >
          <div class="flex flex-col space-y-1.5">
            <span class="text-[16px] font-black text-car-text">重设备份口令</span>
            <span class="text-[14px] text-car-sub font-bold leading-relaxed">
              只换下载口令，云端那份台账不动，也不用重新上传。
            </span>
          </div>
          <div class="grid grid-cols-2 gap-3">
            <div class="flex flex-col space-y-1.5">
              <span class="text-[13.5px] text-car-sub font-bold">新口令（4～8 位）</span>
              <input
                v-model="newPass1"
                type="password"
                maxlength="8"
                placeholder="4～8 位"
                class="h-[52px] px-4 rounded-xl bg-car-item border-2 border-car-border text-car-text font-bold text-[16px] focus:border-car-accent outline-none"
              />
            </div>
            <div class="flex flex-col space-y-1.5">
              <span class="text-[13.5px] text-car-sub font-bold">再输一遍确认</span>
              <input
                v-model="newPass2"
                type="password"
                maxlength="8"
                placeholder="请再输一遍"
                class="h-[52px] px-4 rounded-xl bg-car-item border-2 border-car-border text-car-text font-bold text-[16px] focus:border-car-accent outline-none"
              />
            </div>
          </div>
          <button
            @click="onRekey"
            :disabled="store.fuelCloud.busy"
            class="min-h-[56px] w-full rounded-2xl bg-car-card border-2 border-car-accent text-car-accent font-black text-[16px] cursor-pointer hover:bg-car-accent hover:text-car-text shadow-sm disabled:opacity-50"
          >
            {{ store.fuelCloud.busyKind === 'rekey' ? '重设中…' : '确认重设口令' }}
          </button>
        </div>

        <!-- 还没设置口令（或旧版需升级）：开启面板 -->
        <div v-if="!store.fuelCloud.configured || store.fuelCloud.legacy" class="bg-car-item border border-car-border rounded-2xl p-5 flex flex-col space-y-4">
          <div class="flex flex-col space-y-2">
            <span class="text-[16px] font-black text-car-text">{{ store.fuelCloud.legacy ? '升级云备份：请设一个新口令' : '开启前请先看清楚' }}</span>
            <span class="text-[14px] text-car-sub font-bold leading-relaxed">
              账本会先在这台车机上加密，再传到云端。服务器上存的是一堆乱码，谁也看不懂您的加油记录。
            </span>
            <span class="text-[14px] text-car-sub font-bold leading-relaxed">
              口令只是下载时用的一把门钥匙，4～8 位就行，不用搞得太复杂；本机会存一份，忘了可以点「显示」看一眼。
            </span>
            <span class="text-[14px] text-car-sub font-bold leading-relaxed">
              换车也不用愁：在日志网页用旧车架号和口令把台账解密下载，拷到新车上导入就行。
            </span>
          </div>

          <div class="grid grid-cols-2 gap-3">
            <div class="flex flex-col space-y-1.5">
              <span class="text-[13.5px] text-car-sub font-bold">设置备份口令（4～8 位）</span>
              <input
                v-model="pass1"
                type="password"
                maxlength="8"
                placeholder="4～8 位"
                class="h-[52px] px-4 rounded-xl bg-car-card border-2 border-car-border text-car-text font-bold text-[16px] focus:border-car-accent outline-none"
              />
            </div>
            <div class="flex flex-col space-y-1.5">
              <span class="text-[13.5px] text-car-sub font-bold">再输一遍确认</span>
              <input
                v-model="pass2"
                type="password"
                maxlength="8"
                placeholder="请再输一遍"
                class="h-[52px] px-4 rounded-xl bg-car-card border-2 border-car-border text-car-text font-bold text-[16px] focus:border-car-accent outline-none"
              />
            </div>
          </div>

          <button
            @click="onSetup"
            :disabled="store.fuelCloud.busy"
            class="min-h-[60px] w-full rounded-2xl bg-car-card border-2 border-car-accent text-car-accent font-black text-[17px] cursor-pointer hover:bg-car-accent hover:text-car-text shadow-sm disabled:opacity-50"
          >
            {{ store.fuelCloud.busyKind === 'setup' ? '正在开启…' : '我已了解，开启云备份' }}
          </button>
        </div>

        <!-- 恢复面板 -->
        <div
          v-if="showRestore"
          class="bg-car-card border-2 border-car-border rounded-2xl p-5 flex flex-col space-y-4"
        >
          <div class="flex flex-col space-y-1.5">
            <span class="text-[16px] font-black text-car-text">从云端找回台账</span>
            <span class="text-[14px] text-car-sub font-bold leading-relaxed">
              恢复会用云端那份台账替换这台车机现在的台账。替换前助手会自动把现在的记录导出一份放到 Download 目录，导错了还能找回来。
            </span>
          </div>
          <div class="flex items-end space-x-3">
            <div class="flex-1 flex flex-col space-y-1.5">
              <span class="text-[13.5px] text-car-sub font-bold">备份口令</span>
              <input
                v-model="restorePass"
                type="password"
                maxlength="8"
                placeholder="请输入 4～8 位备份口令"
                class="h-[52px] px-4 rounded-xl bg-car-item border-2 border-car-border text-car-text font-bold text-[16px] focus:border-car-accent outline-none"
              />
            </div>
            <button
              @click="onRestore"
              :disabled="store.fuelCloud.busy"
              class="h-[52px] px-6 rounded-2xl bg-car-card border-2 border-car-accent text-car-accent font-black text-[16px] cursor-pointer hover:bg-car-accent hover:text-car-text shadow-sm shrink-0 disabled:opacity-50"
            >
              {{ store.fuelCloud.busyKind === 'restore' ? '恢复中…' : '开始恢复' }}
            </button>
          </div>
          <span class="text-[13px] text-car-sub font-bold leading-relaxed">
            想不起口令：如果本机还开着云备份，关掉这个面板点「显示」就能看到；如果车机恢复出厂了，口令想不起来就只能请本机重设后重新上传。
            口令连错 5 次会被锁定 1 小时。
          </span>
        </div>
      </template>
    </div>

    <template #footer>
      <div class="flex items-center justify-end w-full">
        <button
          type="button"
          @click="closeModal('fuelCloud')"
          class="min-h-[56px] px-7 rounded-2xl bg-car-item border-2 border-car-border text-car-sub font-black text-[16px] hover:text-car-text cursor-pointer"
        >
          关闭
        </button>
      </div>
    </template>
  </ModalWrapper>
</template>

<script setup>
import { ref, computed, watch, onMounted } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import {
  store,
  closeModal,
  openModal,
  showToast,
  refreshFuelCloudStatus,
  checkFuelCloud,
  setupFuelCloud,
  uploadFuelCloud,
  restoreFuelCloud,
  disableFuelCloud,
  revealFuelCloudPass,
  changeFuelCloudPass,
  deleteFuelCloud
} from '../../store';

const pass1 = ref('');
const pass2 = ref('');
const restorePass = ref('');
const newPass1 = ref('');
const newPass2 = ref('');
const showRestore = ref(false);
const showRekey = ref(false);
const passShown = ref(false);
const shownPass = ref('');

const statusTitle = computed(() => {
  if (store.fuelCloud.legacy) return '云备份需要升级';
  if (store.fuelCloud.configured && store.fuelCloud.enabled) return '云备份已开启';
  if (store.fuelCloud.configured) return '云备份已关闭';
  return '云备份还没开启';
});

function passOk(p) {
  return typeof p === 'string' && p.length >= 4 && p.length <= 8;
}

function refreshAll() {
  refreshFuelCloudStatus();
  checkFuelCloud();
}

watch(
  () => store.modals.fuelCloud,
  (shown) => {
    if (shown) {
      pass1.value = '';
      pass2.value = '';
      restorePass.value = '';
      newPass1.value = '';
      newPass2.value = '';
      passShown.value = false;
      showRekey.value = false;
      // 云端有备份但本机没口令 → 是重装过的车，直接把恢复面板摊开
      showRestore.value = store.fuelCloud.cloudExists && !store.fuelCloud.configured;
      refreshAll();
    }
  }
);

onMounted(() => {
  if (store.modals.fuelCloud) refreshAll();
});

function onRefresh() {
  refreshAll();
}

function toggleRestore() {
  showRestore.value = !showRestore.value;
}

function toggleRekey() {
  showRekey.value = !showRekey.value;
  newPass1.value = '';
  newPass2.value = '';
}

function togglePass() {
  if (passShown.value) {
    passShown.value = false;
    return;
  }
  const p = revealFuelCloudPass();
  if (!p) {
    showToast('本机没有存着口令', 'info');
    return;
  }
  shownPass.value = p;
  passShown.value = true;
}

function onSetup() {
  if (!passOk(pass1.value)) {
    showToast('备份口令要 4～8 位', 'danger');
    return;
  }
  if (pass1.value !== pass2.value) {
    showToast('两遍口令不一样，请重新输入', 'danger');
    return;
  }
  const ok = setupFuelCloud(pass1.value);
  if (!ok) showToast('上一个操作还没完成，请稍等', 'info');
  else {
    pass1.value = '';
    pass2.value = '';
  }
}

function onRekey() {
  if (!passOk(newPass1.value)) {
    showToast('新口令要 4～8 位', 'danger');
    return;
  }
  if (newPass1.value !== newPass2.value) {
    showToast('两遍口令不一样，请重新输入', 'danger');
    return;
  }
  const ok = changeFuelCloudPass(newPass1.value);
  if (!ok) showToast('上一个操作还没完成，请稍等', 'info');
  else {
    newPass1.value = '';
    newPass2.value = '';
    showRekey.value = false;
    passShown.value = false;
  }
}

function onUploadNow() {
  if (!uploadFuelCloud()) showToast('上一个操作还没完成，请稍等', 'info');
}

function onRestore() {
  if (!passOk(restorePass.value)) {
    showToast('备份口令要 4～8 位', 'danger');
    return;
  }
  const pass = restorePass.value;
  // 覆盖本地数据不可逆，必须二次确认
  openModal('confirm', {
    title: '确认从云端恢复台账？',
    desc: '会用云端那份备份替换这台车机现在的全部加油记录。\n替换前助手会自动把现在的记录导出一份放到 Download 目录。',
    confirmText: '确定恢复',
    isDanger: true,
    onConfirm: () => {
      if (!restoreFuelCloud(pass)) showToast('上一个操作还没完成，请稍等', 'info');
      else restorePass.value = '';
    }
  });
}

function onDisable() {
  openModal('confirm', {
    title: '确认关闭云备份？',
    desc: '关闭后这台车机不再自动同步台账。\n云端已经存的那份备份不会删掉，换台车机或重装助手时仍然可以用口令找回。',
    confirmText: '关闭云备份',
    isDanger: false,
    onConfirm: () => {
      disableFuelCloud();
      showRestore.value = false;
    }
  });
}

function onDeleteCloud() {
  openModal('confirm', {
    title: '确认删除云端备份？',
    desc: '会把这台车在云端的备份彻底删掉，删了之后换车机、重装助手都找不回来了。\n车机上现有的台账不受影响。',
    confirmText: '确认删除',
    isDanger: true,
    onConfirm: () => {
      // 二次询问：删了就找不回来，必须再点一次
      openModal('confirm', {
        title: '最后确认：删除云端备份？',
        desc: '删除后云端不留任何副本，无法恢复。确定要删吗？',
        confirmText: '删除，不再保留',
        isDanger: true,
        onConfirm: () => {
          const p = revealFuelCloudPass();
          if (!deleteFuelCloud(p)) showToast('上一个操作还没完成，请稍等', 'info');
        }
      });
    }
  });
}
</script>
