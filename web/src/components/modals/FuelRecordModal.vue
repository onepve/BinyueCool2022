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
      <template #header-actions>
        <button
          type="button"
          @click="emit('delete-record')"
          :disabled="saving"
          class="min-h-[50px] px-4 rounded-xl border-2 border-rose-500/40 bg-rose-500/10 text-rose-400 font-black text-[14px] hover:bg-rose-500/20 active:scale-95 cursor-pointer whitespace-nowrap shadow-sm disabled:opacity-50 disabled:cursor-not-allowed"
        >删除记录</button>
      </template>

      <FuelRecordForm
        v-if="editingRecord"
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
      <FuelRecordForm
        v-if="newRecord"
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
import ModalWrapper from './ModalWrapper.vue';
import FuelRecordForm from './FuelRecordForm.vue';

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
