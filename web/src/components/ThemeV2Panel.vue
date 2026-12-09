<template>
  <div class="flex flex-col space-y-4">
    <FeatureCard
      title="主题"
      desc="缤越 COOL 2022 标准双模外观：白天漫反射温润防眩目，夜间黑晶超清冷光字。"
      helpTitle="【功能指南】主题与外观"
      helpText="1. 昼夜自适应：&#10;支持跟随车机大灯/时间自动切换，也可随时强制锁定白天高透或黑夜黑晶模式。&#10;&#10;2. 6套质感配色：&#10;包含晴空蓝、极光青、暖阳金、翡翠绿，以及专属女性向落樱粉、香芋紫，纯自绘抗暴晒不掉帧。"
    >
      <div class="w-full flex flex-col space-y-4">
        <!-- 昼夜模式切换三档 -->
        <div class="grid grid-cols-1 gap-3.5">
          <div class="flex items-center justify-between p-3 rounded-2xl bg-car-item border border-car-border">
            <div class="flex flex-col">
              <span class="text-[15.5px] font-black text-car-text">昼夜切换逻辑</span>
              <span class="text-[12px] font-medium text-car-sub">跟随信号翻转或锁定</span>
            </div>
            <div class="flex items-center space-x-1.5">
              <button
                v-for="m in MODES"
                :key="m"
                @click="onSetMode(m)"
                :class="[
                  'px-3.5 py-1.5 rounded-lg border text-[13px] font-black cursor-pointer transition-all',
                  store.theme.mode === m
                    ? 'bg-car-accent-bg border-2 border-transparent text-car-accent shadow-sm'
                    : 'bg-car-card border-car-border text-car-sub hover:text-car-text'
                ]"
              >
                {{ MODE_LABELS[m] }}
              </button>
            </div>
          </div>

        </div>

        <!-- 6 套新版皮肤矩阵卡片 (2列 x 3行，垂直拉大撑满整屏，方便大拇指点按) -->
        <div class="grid grid-cols-2 gap-3.5">
          <div
            v-for="(info, key) in V2_THEME_INFO"
            :key="key"
            @click="onSetPalette(key)"
            :class="[
              'p-4 rounded-2xl border-2 cursor-pointer transition-all flex flex-col justify-between space-y-2.5 min-h-[96px]',
              store.theme.palette === key
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border hover:border-car-border-light'
            ]"
          >
            <div class="flex items-center justify-between">
              <div class="flex items-center space-x-2.5">
                <span class="w-4 h-4 rounded-full border border-black/20 shadow-xs shrink-0" :style="{ background: info.accent }"></span>
                <span class="text-[17px] font-black text-car-text tracking-wide">{{ info.name }}</span>
              </div>
              <span
                :class="[
                  'text-[12px] px-2.5 py-0.5 rounded-lg font-extrabold border',
                  store.theme.palette === key
                    ? 'bg-car-accent-bg border-2 border-transparent text-car-accent'
                    : 'bg-car-card border-car-border text-car-sub'
                ]"
              >
                {{ store.theme.palette === key ? '当前使用中' : info.tag }}
              </span>
            </div>

            <div class="text-[13.5px] font-bold text-car-sub leading-snug">
              {{ info.desc }}
            </div>
          </div>
        </div>
      </div>
    </FeatureCard>
  </div>
</template>

<script setup>
import { store } from '../store';
import FeatureCard from './FeatureCard.vue';
import {
  MODES, MODE_LABELS,
  V2_THEME_INFO,
  setMode, setPalette, resolvedMode
} from '../theme/themes';

function onSetMode(m) {
  setMode(m);
}

function onSetPalette(p) {
  setPalette(p);
}

</script>
