<template>
  <div>
    <!-- 编辑/校准加油台账 -->
    <ModalWrapper
      :show="showEditModal"
      title="编辑与校对加油台账"
      badge="车载工作台"
      maxWidthClass="max-w-[1360px]"
      maxHeightClass="max-h-[94vh]"
      bodyClass="p-0"
      :bodyScroll="false"
      zIndexClass="z-[9990]"
      @close="emit('close-edit')"
    >
      <template #header-after-title>
        <span
          v-if="editFormRef && editFormRef.headerLabel"
          class="text-[13px] px-3 py-1.5 rounded-full border border-car-border bg-car-item text-car-sub font-bold whitespace-nowrap"
        >当前修改：<b class="text-car-accent text-[14px]">{{ editFormRef.headerLabel }}</b></span>
      </template>
      <template #header-actions>
        <template v-if="editFormRef && editFormRef.page === 'more'">
          <button
            type="button"
            @click="editFormRef.backToMain()"
            class="min-h-[56px] px-5 rounded-xl border-2 border-car-border bg-car-item text-car-text hover:border-car-accent text-[17px] font-black cursor-pointer whitespace-nowrap"
          >返回金额</button>
          <button
            type="button"
            @click="emit('save-edit')"
            :disabled="saving"
            class="min-h-[56px] px-6 rounded-xl border-2 border-car-accent bg-car-accent-bg text-car-accent hover:border-car-accent-light text-[17px] font-black cursor-pointer whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
          >保存入账</button>
        </template>
        <button
          type="button"
          @click="emit('delete-record')"
          :disabled="saving"
          class="min-h-[60px] px-5 rounded-xl border-2 border-rose-500/40 bg-rose-500/10 text-rose-400 font-black text-[16px] hover:bg-rose-500/20 active:scale-95 cursor-pointer whitespace-nowrap shadow-sm disabled:opacity-50 disabled:cursor-not-allowed"
        >删除记录</button>
      </template>

      <FuelRecordForm
        v-if="editingRecord"
        ref="editFormRef"
        :record="editingRecord"
        mode="edit"
        :currentOdo="currentOdo"
        :allProvinceNames="allProvinceNames"
        :saving="saving"
        @refresh-odo="emit('refresh-odo')"
        @save="emit('save-edit')"
        @cancel="emit('close-edit')"
        @province-change="emit('edit-province-change')"
        @fuel-type-change="emit('edit-fuel-type-change')"
      />
    </ModalWrapper>

    <!-- 手动补录一笔 -->
    <ModalWrapper
      :show="showAddModal"
      title="手动补录一笔加油台账"
      badge="车载工作台"
      maxWidthClass="max-w-[1360px]"
      maxHeightClass="max-h-[94vh]"
      bodyClass="p-0"
      :bodyScroll="false"
      zIndexClass="z-[9990]"
      @close="emit('close-add')"
    >
      <template #header-after-title>
        <span
          v-if="addFormRef && addFormRef.headerLabel"
          class="text-[13px] px-3 py-1.5 rounded-full border border-car-border bg-car-item text-car-sub font-bold whitespace-nowrap"
        >当前修改：<b class="text-car-accent text-[14px]">{{ addFormRef.headerLabel }}</b></span>
      </template>
      <template #header-actions>
        <template v-if="addFormRef && addFormRef.page === 'more'">
          <button
            type="button"
            @click="addFormRef.backToMain()"
            class="min-h-[56px] px-5 rounded-xl border-2 border-car-border bg-car-item text-car-text hover:border-car-accent text-[17px] font-black cursor-pointer whitespace-nowrap"
          >返回金额</button>
          <button
            type="button"
            @click="emit('save-new')"
            :disabled="saving"
            class="min-h-[56px] px-6 rounded-xl border-2 border-car-accent bg-car-accent-bg text-car-accent hover:border-car-accent-light text-[17px] font-black cursor-pointer whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
          >保存入账</button>
        </template>
      </template>
      <FuelRecordForm
        v-if="newRecord"
        ref="addFormRef"
        :record="newRecord"
        mode="new"
        :currentOdo="currentOdo"
        :allProvinceNames="allProvinceNames"
        :saving="saving"
        @refresh-odo="emit('refresh-odo')"
        @save="emit('save-new')"
        @cancel="emit('close-add')"
        @province-change="emit('new-province-change')"
        @fuel-type-change="emit('new-fuel-type-change')"
      />
    </ModalWrapper>
  </div>
</template>

<script setup>
import { ref } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import FuelRecordForm from './FuelRecordForm.vue';

const editFormRef = ref(null);
const addFormRef = ref(null);

defineProps({
  showEditModal: Boolean,
  editingRecord: {
    type: Object,
    default: () => ({})
  },
  showAddModal: Boolean,
  newRecord: {
    type: Object,
    default: () => ({})
  },
  currentOdo: {
    type: [Number, String],
    default: 0
  },
  allProvinceNames: {
    type: Array,
    default: () => []
  },
  // 保存/删除落盘期间锁死按钮，杜绝连点两次产生两条重复加油记录
  saving: {
    type: Boolean,
    default: false
  }
});

const emit = defineEmits([
  'close-edit',
  'save-edit',
  'delete-record',
  'edit-fuel-type-change',
  'edit-province-change',
  'close-add',
  'save-new',
  'new-fuel-type-change',
  'new-province-change',
  'refresh-odo'
]);
</script>
