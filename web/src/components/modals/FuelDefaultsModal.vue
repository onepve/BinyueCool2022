<template>
  <ModalWrapper
    :show="store.modals.fuelDefaults"
    title="加油台账设置"
    badge="默认值"
    maxWidthClass="max-w-[760px]"
    @close="closeModal('fuelDefaults')"
  >
    <div class="flex flex-col space-y-4">
      <div class="bg-car-card border-2 border-car-border rounded-2xl p-5 flex flex-col space-y-3">
        <div class="flex flex-col text-left">
          <span class="text-[18px] font-black text-car-text">默认优惠方式</span>
          <span class="text-[14px] text-car-sub font-bold leading-relaxed">
            以后每记一笔都先按这里选的算；某一笔要换，在记账页直接点「满减 / 折扣」就行。
          </span>
        </div>
        <div class="grid grid-cols-2 gap-3">
          <button
            type="button"
            @click="setDefault('coupon')"
            :class="[
              'min-h-[76px] rounded-2xl border-2 text-[19px] font-black cursor-pointer select-none',
              mode === 'coupon'
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent'
                : 'bg-car-item border-car-border border-l-[5px] border-l-car-border text-car-text hover:border-car-accent'
            ]"
          >满减</button>
          <button
            type="button"
            @click="setDefault('discount')"
            :class="[
              'min-h-[76px] rounded-2xl border-2 text-[19px] font-black cursor-pointer select-none',
              mode === 'discount'
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent'
                : 'bg-car-item border-car-border border-l-[5px] border-l-car-border text-car-text hover:border-car-accent'
            ]"
          >折扣</button>
        </div>
      </div>
    </div>
  </ModalWrapper>
</template>

<script setup>
import { ref } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import { store, closeModal } from '../../store';

const KEY = 'fuel_discount_default';
const read = () => {
  try { return localStorage.getItem(KEY) === 'discount' ? 'discount' : 'coupon'; } catch (e) { return 'coupon'; }
};
const mode = ref(read());

function setDefault(m) {
  mode.value = m;
  try { localStorage.setItem(KEY, m); } catch (e) { /* 忽略 */ }
}
</script>
