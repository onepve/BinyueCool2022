<template>
  <div class="flex flex-col space-y-4">
    <!-- 顶部车规二级分段胶囊：商城 + 特权安装通道（已删除整车应用管理） -->
    <SubTabs :tabs="appTabs" v-model="activeTab" />

    <!-- Tab 1: 专车精选商城 -->
    <div v-if="activeTab === 'store'" class="flex flex-col space-y-4">
      <StoreView />
    </div>

    <!-- Tab 2: 特权安装通道（文件快传 + 主题通道 + 白名单规范，一页收尽） -->
    <div v-else class="flex flex-col space-y-4">
      <InstallView initial-tab="channels" />
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue';
import SubTabs from '../components/SubTabs.vue';
import StoreView from './StoreView.vue';
import InstallView from './InstallView.vue';
import { store } from '../store';

// 二级分段绑定 store.installTab；旧值 manage 一律归到特权安装通道，防止历史状态留下空白页
const activeTab = computed({
  get: () => (store.installTab === 'store' ? 'store' : 'channels'),
  set: (v) => { store.installTab = v; }
});
const appTabs = [
  { id: 'store', name: '专车精选商城', tag: '生态应用' },
  { id: 'channels', name: '特权安装通道', tag: '文件/快传/主题/白名单' }
];
</script>
