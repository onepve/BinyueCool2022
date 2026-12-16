<template>
  <ModalWrapper
    :show="store.modals.fuelDefaults"
    title="加油台账设置"
    badge="默认值 · 备份"
    maxWidthClass="max-w-[1000px]"
    @close="close"
  >
    <!-- 主页：四项默认值 + 备份与恢复 -->
    <div v-if="page === 'main'" class="grid grid-cols-2 gap-3">
      <!-- 左列：钱相关的默认值 + 备份与恢复 -->
      <div class="flex flex-col space-y-3">
        <!-- 默认优惠方式 -->
        <div class="bg-car-card border-2 border-car-border rounded-2xl p-3 flex flex-col space-y-2">
          <div class="flex items-center justify-between">
            <span class="text-[16px] font-black text-car-text">默认优惠方式</span>
            <span class="text-[13px] text-car-sub font-bold">每笔先按它算，单笔可改</span>
          </div>
          <div class="grid grid-cols-2 gap-2">
            <button
              type="button"
              @click="setDiscount('coupon')"
              :class="[
                'min-h-[60px] rounded-xl border-2 text-[17px] font-black cursor-pointer select-none',
                discount === 'coupon'
                  ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent'
                  : 'bg-car-item border-car-border border-l-[5px] border-l-car-border text-car-text hover:border-car-accent'
              ]"
            >满减</button>
            <button
              type="button"
              @click="setDiscount('discount')"
              :class="[
                'min-h-[60px] rounded-xl border-2 text-[17px] font-black cursor-pointer select-none',
                discount === 'discount'
                  ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent'
                  : 'bg-car-item border-car-border border-l-[5px] border-l-car-border text-car-text hover:border-car-accent'
              ]"
            >折扣</button>
          </div>
        </div>

        <!-- 默认加油金额 -->
        <div class="bg-car-card border-2 border-car-border rounded-2xl p-3 flex flex-col space-y-2">
          <div class="flex items-center justify-between">
            <span class="text-[16px] font-black text-car-text">默认加油金额</span>
            <span class="text-[13px] text-car-sub font-bold">不填就按 200 元算</span>
          </div>
          <div class="flex items-center space-x-2">
            <span class="text-[18px] font-black text-car-sub shrink-0">¥</span>
            <input
              v-model="amountText"
              @input="saveAmount"
              type="number"
              inputmode="decimal"
              placeholder="例如 200"
              class="min-h-[60px] flex-1 min-w-0 w-full rounded-xl border-2 border-car-border bg-car-item px-4 text-[18px] font-black text-car-text outline-none focus:border-car-accent"
            />
            <span class="text-[16px] font-black text-car-sub shrink-0">元</span>
          </div>
        </div>

        <!-- 油价默认值 -->
        <div class="bg-car-card border-2 border-car-border rounded-2xl p-3 flex flex-col space-y-2">
          <div class="flex items-center justify-between">
            <span class="text-[16px] font-black text-car-text">油价默认值</span>
            <span class="text-[13px] text-car-sub font-bold">每笔先按它算，单笔可改</span>
          </div>
          <div class="grid grid-cols-2 gap-2">
            <button
              type="button"
              @click="setPriceMode('calendar')"
              :class="[
                'min-h-[60px] rounded-xl border-2 text-[17px] font-black cursor-pointer select-none',
                priceMode === 'calendar'
                  ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent'
                  : 'bg-car-item border-car-border border-l-[5px] border-l-car-border text-car-text hover:border-car-accent'
              ]"
            >跟随台账日历</button>
            <button
              type="button"
              @click="setPriceMode('manual')"
              :class="[
                'min-h-[60px] rounded-xl border-2 text-[17px] font-black cursor-pointer select-none',
                priceMode === 'manual'
                  ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent'
                  : 'bg-car-item border-car-border border-l-[5px] border-l-car-border text-car-text hover:border-car-accent'
              ]"
            >手动设置</button>
          </div>
          <div v-if="priceMode === 'manual'" class="flex items-center space-x-2">
            <span class="text-[18px] font-black text-car-sub shrink-0">¥</span>
            <input
              v-model="manualPriceText"
              @input="saveManualPrice"
              type="number"
              inputmode="decimal"
              placeholder="例如 7.5"
              class="min-h-[60px] flex-1 min-w-0 w-full rounded-xl border-2 border-car-border bg-car-item px-4 text-[18px] font-black text-car-text outline-none focus:border-car-accent"
            />
            <span class="text-[16px] font-black text-car-sub shrink-0 whitespace-nowrap">元/升</span>
          </div>
        </div>

        <!-- 备份与恢复 -->
        <div class="bg-car-card border-2 border-car-border rounded-2xl p-3 flex flex-col space-y-2">
          <span class="text-[16px] font-black text-car-text">加油台账备份与恢复</span>
          <div class="grid grid-cols-3 gap-2">
            <button
              type="button"
              @click="onExport"
              class="min-h-[60px] rounded-xl border-2 border-car-accent bg-car-item text-car-accent hover:border-car-accent-light text-[16px] font-black cursor-pointer whitespace-nowrap"
            >手动备份</button>
            <button
              type="button"
              @click="goBackup('fuelBackupImport')"
              class="min-h-[60px] rounded-xl border-2 border-car-border bg-car-item text-car-sub hover:text-car-text text-[16px] font-black cursor-pointer whitespace-nowrap"
            >手动恢复</button>
            <button
              type="button"
              @click="goBackup('fuelCloud')"
              class="min-h-[60px] rounded-xl border-2 border-car-border bg-car-item text-car-sub hover:text-car-text text-[16px] font-black cursor-pointer whitespace-nowrap"
            >云备份</button>
          </div>
        </div>
      </div>

      <!-- 右列：默认加油站 + 默认备注 -->
      <div class="flex flex-col space-y-3">
        <!-- 默认加油站 -->
        <div class="bg-car-card border-2 border-car-border rounded-2xl p-3 flex flex-col space-y-2">
          <div class="flex items-center justify-between">
            <span class="text-[16px] font-black text-car-text">默认加油站</span>
            <span class="text-[13px] text-car-sub font-bold">选中就是默认，再点一次取消</span>
          </div>
          <div class="grid grid-cols-4 gap-2">
            <button
              v-for="st in STATIONS"
              :key="st.name"
              type="button"
              @click="setStation(st.name)"
              :class="[
                'min-h-[60px] px-1.5 rounded-xl border-2 text-[15px] font-bold flex items-center justify-center space-x-1 cursor-pointer select-none',
                station === st.name
                  ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent font-black'
                  : 'border-car-border border-l-[5px] border-l-car-border bg-car-item text-car-text hover:border-car-accent'
              ]"
            >
              <img v-if="st.icon" :src="st.icon" alt="" class="w-4 h-4 object-contain rounded bg-car-item p-0.5 shrink-0" />
              <span class="truncate">{{ st.name }}</span>
            </button>
          </div>
        </div>

        <!-- 默认备注 -->
        <div class="bg-car-card border-2 border-car-border rounded-2xl p-3 flex flex-col space-y-2">
          <div class="flex items-center justify-between">
            <span class="text-[16px] font-black text-car-text">默认备注 <span class="text-[13px] text-car-accent">已选 {{ notes.length }} 个</span></span>
            <button
              type="button"
              @click="page = 'tags'"
              class="h-[50px] px-4 rounded-lg border-2 border-car-border bg-car-item hover:border-car-accent text-[15px] font-black text-car-accent cursor-pointer select-none"
            >更多标签 ›</button>
          </div>
          <div class="grid grid-cols-4 gap-2">
            <button
              v-for="tag in NOTE_QUICK"
              :key="tag"
              type="button"
              @click="toggleNote(tag)"
              :class="[
                'min-h-[60px] px-1 rounded-xl border-2 text-[16px] font-bold cursor-pointer select-none whitespace-nowrap',
                notes.includes(tag)
                  ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent font-black'
                  : 'border-car-border border-l-[5px] border-l-car-border bg-car-item text-car-text hover:border-car-accent'
              ]"
            >{{ notes.includes(tag) ? tag : tag }}</button>
          </div>
        </div>
      </div>
    </div>

    <!-- 标签库：给默认备注挑标签（与记账页同一份 32 个标签） -->
    <div v-else class="flex flex-col space-y-3">
      <div class="flex items-center justify-between">
        <span class="text-[16px] font-black text-car-text">更多标签 <span class="text-[13px] text-car-accent">已选 {{ notes.length }} 个</span></span>
        <div class="flex items-center space-x-2">
          <button
            type="button"
            @click="notes = []; saveNotes()"
            class="h-[50px] px-4 rounded-lg border-2 border-car-border bg-car-item hover:border-car-accent text-[15px] font-black text-car-sub cursor-pointer select-none"
          >清空</button>
          <button
            type="button"
            @click="page = 'main'"
            class="h-[50px] px-4 rounded-lg border-2 border-car-accent bg-car-item hover:border-car-accent-light text-[15px] font-black text-car-accent cursor-pointer select-none"
          >完成，返回</button>
        </div>
      </div>
      <div v-for="cat in NOTE_CATEGORIES" :key="cat.title" class="flex flex-col space-y-1.5">
        <span class="text-[13px] font-black text-car-sub">{{ cat.title }}</span>
        <div class="grid grid-cols-8 gap-1.5">
          <button
            v-for="tag in cat.tags"
            :key="tag"
            type="button"
            @click="toggleNote(tag)"
            :class="[
              'min-h-[58px] px-3 rounded-lg border-2 text-[15px] font-bold cursor-pointer select-none truncate',
              notes.includes(tag)
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent font-black'
                : 'border-car-border border-l-[5px] border-l-car-border bg-car-item text-car-text hover:border-car-accent'
            ]"
          >{{ notes.includes(tag) ? tag : tag }}</button>
        </div>
      </div>
    </div>
  </ModalWrapper>
</template>

<script setup>
import { ref } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import { store, closeModal, openModal, showToast, exportFuelBackup } from '../../store';
import { STATIONS, NOTE_QUICK, NOTE_CATEGORIES, DEFAULT_KEYS, readDefaultDiscount, readDefaultStation, readDefaultAmount, readDefaultNotes, readDefaultPriceMode, readDefaultManualPrice } from '../../data/fuelPresets.js';

const page = ref('main');
const discount = ref(readDefaultDiscount());
const station = ref(readDefaultStation());
const amountText = ref(readDefaultAmount() ? String(readDefaultAmount()) : '');
const notes = ref(readDefaultNotes());
const priceMode = ref(readDefaultPriceMode());
const manualPriceText = ref(readDefaultManualPrice() ? String(readDefaultManualPrice()) : '');

function close() {
  page.value = 'main';
  closeModal('fuelDefaults');
}

function setDiscount(m) {
  discount.value = m;
  try { localStorage.setItem(DEFAULT_KEYS.discount, m); } catch (e) { /* 忽略 */ }
}

function setStation(name) {
  // 点已选中的站＝取消默认，不另设「不默认」按钮
  const next = station.value === name ? '' : name;
  station.value = next;
  try {
    if (next) localStorage.setItem(DEFAULT_KEYS.station, next);
    else localStorage.removeItem(DEFAULT_KEYS.station);
  } catch (e) { /* 忽略 */ }
}

function saveAmount() {
  try {
    const n = Number(amountText.value);
    if (n > 0) localStorage.setItem(DEFAULT_KEYS.amount, String(n));
    else localStorage.removeItem(DEFAULT_KEYS.amount);
  } catch (e) { /* 忽略 */ }
}

function setPriceMode(m) {
  priceMode.value = m;
  try { localStorage.setItem(DEFAULT_KEYS.price_mode, m); } catch (e) { /* 忽略 */ }
}

function saveManualPrice() {
  try {
    const n = Number(manualPriceText.value);
    if (n > 0) localStorage.setItem(DEFAULT_KEYS.price_manual, String(n));
    else localStorage.removeItem(DEFAULT_KEYS.price_manual);
  } catch (e) { /* 忽略 */ }
}

function saveNotes() {
  try { localStorage.setItem(DEFAULT_KEYS.notes, JSON.stringify(notes.value)); } catch (e) { /* 忽略 */ }
}

function toggleNote(tag) {
  const i = notes.value.indexOf(tag);
  if (i >= 0) notes.value.splice(i, 1);
  else notes.value.push(tag);
  saveNotes();
}

function onExport() {
  const res = exportFuelBackup();
  if (res && res.ok) showToast(`已导出 ${res.records} 笔记录（${res.size}）到 Download 目录`, 'success');
  else showToast((res && res.msg) || '导出失败，请检查存储空间', 'danger');
}

function goBackup(name) {
  close();
  openModal(name);
}
</script>
