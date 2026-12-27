<template>
  <div class="flex flex-col min-h-0 flex-1">
    <!-- ================= 主页面：两个金额 + 优惠 + 里程表 + 升数单价 + 小键盘 ================= -->
    <div v-show="page === 'main'" class="flex flex-col">
    <div class="grid grid-cols-12 gap-4 p-6">
      <!-- 左：字段区 -->
      <div class="col-span-7 flex flex-col space-y-3">
        <!-- 两个金额 -->
        <div class="grid grid-cols-2 gap-3">
          <div
            @click="activeField = 'total_amount'"
            @dblclick="onDoubleClear('total_amount')"
            :class="[
              'min-h-[104px] px-4 py-2 rounded-2xl border-2 flex flex-col justify-center cursor-pointer select-none',
              activeField === 'total_amount'
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent'
                : 'bg-car-item border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
            ]"
          >
            <span class="text-[14px] font-black text-car-sub">打算加</span>
            <span
              class="text-[30px] font-mono font-black leading-tight"
              :class="activeField === 'total_amount' ? 'text-car-accent' : 'text-car-text'"
            >¥{{ fmt(record.total_amount) }}</span>
            <span class="text-[11.5px] text-car-sub font-bold">打算加多少钱的油</span>
          </div>

          <div
            @click="activeField = 'actual_paid'"
            @dblclick="onDoubleClear('actual_paid')"
            :class="[
              'min-h-[104px] px-4 py-2 rounded-2xl border-2 flex flex-col justify-center cursor-pointer select-none',
              activeField === 'actual_paid'
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent'
                : 'bg-car-item border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
            ]"
          >
            <span class="text-[14px] font-black text-car-sub">实付</span>
            <span
              class="text-[30px] font-mono font-black leading-tight"
              :class="activeField === 'actual_paid' ? 'text-car-accent' : 'text-car-text'"
            >¥{{ fmt(record.actual_paid) }}</span>
            <span class="text-[11.5px] text-car-sub font-bold">实际付了多少钱</span>
          </div>
        </div>

        <!-- 优惠方式 + 优惠结果 -->
        <div class="flex items-stretch space-x-3">
          <div class="flex rounded-2xl border-2 border-car-border overflow-hidden shrink-0 bg-car-card">
            <button
              type="button"
              @click="setMode('coupon')"
              :class="[
                'w-[104px] min-h-[76px] text-[18px] font-black cursor-pointer',
                discountMode === 'coupon'
                  ? 'bg-car-accent-bg text-car-accent'
                  : 'bg-car-card text-car-sub hover:text-car-text'
              ]"
            >满减</button>
            <button
              type="button"
              @click="setMode('discount')"
              :class="[
                'w-[104px] min-h-[76px] text-[18px] font-black cursor-pointer',
                discountMode === 'discount'
                  ? 'bg-car-accent-bg text-car-accent'
                  : 'bg-car-card text-car-sub hover:text-car-text'
              ]"
            >折扣</button>
          </div>

          <div
            @click="activeField = discountMode === 'coupon' ? 'coupon' : 'discount'"
            @dblclick="onDoubleClear(discountMode === 'coupon' ? 'coupon' : 'discount')"
            :class="[
              'flex-1 min-h-[64px] px-4 rounded-2xl border-2 flex items-center justify-between cursor-pointer select-none',
              activeField === (discountMode === 'coupon' ? 'coupon' : 'discount')
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent'
                : 'bg-car-item border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
            ]"
          >
            <div class="flex flex-col text-left">
              <span class="text-[14px] font-black text-car-sub">优惠</span>
              <span class="text-[11.5px] text-car-sub font-bold">
                {{ discountMode === 'coupon' ? '打算加 − 实付，自动算出' : '实付 ÷ 打算加，自动换算' }}
              </span>
            </div>
            <span
              class="text-[24px] font-mono font-black"
              :class="activeField === (discountMode === 'coupon' ? 'coupon' : 'discount') ? 'text-car-accent' : 'text-car-text'"
            >{{ discountMode === 'coupon' ? '¥' + fmt(record.coupon) : fmt(record.discount) + ' 折' }}</span>
          </div>
        </div>

        <!-- 里程表（整行就是输入框，不再套一层边框） -->
        <div
          @click="activeField = 'odo'"
          :class="[
            'min-h-[80px] px-4 py-2 rounded-2xl border-2 flex items-center justify-between cursor-pointer select-none',
            activeField === 'odo'
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent'
              : 'bg-car-item border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
          ]"
        >
          <div class="flex items-center space-x-3">
            <span class="text-[15px]">📟</span>
            <span class="text-[15px] font-black text-car-sub shrink-0">里程表</span>
            <template v-if="record.odo">
              <span class="text-[28px] font-mono font-black" :class="activeField === 'odo' ? 'text-car-accent' : 'text-car-text'">{{ record.odo }}</span>
              <span class="text-[15px] font-bold text-car-sub">km</span>
            </template>
            <span v-else class="text-[17px] text-car-sub font-bold">点这里输入里程数</span>
            <span v-if="activeField === 'odo'" class="text-[22px] font-black text-car-accent leading-none">|</span>
          </div>
          <div class="flex items-center space-x-2">
            <button
              type="button"
              @click.stop="emit('refresh-odo')"
              class="min-h-[60px] px-4 rounded-xl border-2 border-car-border bg-car-item text-car-sub hover:text-car-text hover:border-car-accent text-[18px] font-bold cursor-pointer"
            >⟳ 刷新</button>
            <button
              type="button"
              @click.stop="applyCurrentOdo"
              class="min-h-[60px] px-5 rounded-xl border-2 border-car-accent bg-car-accent-bg text-car-accent text-[18px] font-black cursor-pointer shadow-sm"
            >带入实车{{ currentOdo > 0 ? ' (' + Math.round(currentOdo) + 'km)' : '' }}</button>
          </div>
        </div>

        <!-- 升数 / 单价 -->
        <div class="grid grid-cols-2 gap-3">
          <div
            @click="activeField = 'liters'"
            @dblclick="onDoubleClear('liters')"
            :class="[
              'min-h-[70px] px-4 rounded-2xl border-2 flex items-center justify-between cursor-pointer select-none',
              activeField === 'liters'
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent'
                : 'bg-car-item border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
            ]"
          >
            <div class="flex flex-col text-left">
              <span class="text-[13px] font-black text-car-sub">升数</span>
              <span class="text-[11px] text-car-sub font-bold">按打算加的金额折算</span>
            </div>
            <span
              class="text-[22px] font-mono font-black"
              :class="activeField === 'liters' ? 'text-car-accent' : 'text-car-text'"
            >{{ fmt(record.liters) }} L</span>
          </div>

          <div
            @click="activeField = 'price'"
            @dblclick="onDoubleClear('price')"
            :class="[
              'min-h-[70px] px-4 rounded-2xl border-2 flex items-center justify-between cursor-pointer select-none',
              activeField === 'price'
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent'
                : 'bg-car-item border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
            ]"
          >
            <div class="flex flex-col text-left">
              <span class="text-[13px] font-black text-car-sub">单价</span>
              <span class="text-[11px] text-car-sub font-bold">{{ priceSourceLabel }}</span>
            </div>
            <span
              class="text-[22px] font-mono font-black"
              :class="activeField === 'price' ? 'text-car-accent' : 'text-car-text'"
            >¥{{ fmtPrice(record.price) }}</span>
          </div>
        </div>

        <!-- 更多设置入口 + 本次是否加满 -->
        <div class="flex items-stretch space-x-3">
          <button
            type="button"
            @click="page = 'more'"
            class="min-h-[72px] px-6 rounded-2xl border-2 border-car-border bg-car-item hover:border-car-accent flex items-center justify-center space-x-2 cursor-pointer shrink-0"
          >
            <span class="text-[16px] font-black text-car-text">更多设置</span>
            <span class="text-[18px] text-car-accent font-black">›</span>
          </button>
          <button
            type="button"
            @click="record.is_full = true"
            :class="[
              'flex-1 min-h-[72px] rounded-2xl border-2 text-[17px] font-black cursor-pointer select-none',
              record.is_full
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent'
                : 'bg-car-item border-car-border border-l-[5px] border-l-car-border text-car-text hover:border-car-accent'
            ]"
          >已加满</button>
          <button
            type="button"
            @click="record.is_full = false"
            :class="[
              'flex-1 min-h-[72px] rounded-2xl border-2 text-[17px] font-black cursor-pointer select-none',
              !record.is_full
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent'
                : 'bg-car-item border-car-border border-l-[5px] border-l-car-border text-car-text hover:border-car-accent'
            ]"
          >没加满</button>
        </div>

      </div>

      <!-- 右：数字小键盘 -->
      <div class="col-span-5 flex flex-col space-y-3">

        <div class="flex-1 min-h-0">
          <div class="grid grid-cols-4 grid-rows-4 gap-2 h-full">
          <button
            v-for="k in ['1', '2', '3']"
            :key="k"
            type="button"
            @click="onInputKey(k)"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-item hover:border-car-accent shadow-md text-car-text font-mono text-[36px] font-black flex items-center justify-center cursor-pointer kp-key active:scale-95"
          >{{ k }}</button>
          <button
            type="button"
            @click="onBackspace"
            class="min-h-[72px] rounded-xl border-2 border-rose-500/40 bg-rose-500/10 text-rose-400 font-black text-[20px] flex items-center justify-center cursor-pointer kp-key active:scale-95"
          >⌫ 退格</button>

          <button
            v-for="k in ['4', '5', '6']"
            :key="k"
            type="button"
            @click="onInputKey(k)"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-item hover:border-car-accent shadow-md text-car-text font-mono text-[36px] font-black flex items-center justify-center cursor-pointer kp-key active:scale-95"
          >{{ k }}</button>
          <button
            type="button"
            @click="onClearCurrent"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-item text-car-sub shadow-md hover:text-car-text text-[20px] font-bold flex items-center justify-center cursor-pointer kp-key active:scale-95"
          >清空</button>

          <button
            v-for="k in ['7', '8', '9']"
            :key="k"
            type="button"
            @click="onInputKey(k)"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-item hover:border-car-accent shadow-md text-car-text font-mono text-[36px] font-black flex items-center justify-center cursor-pointer kp-key active:scale-95"
          >{{ k }}</button>
          <button
            type="button"
            @click="quickAmount(200)"
            class="min-h-[72px] rounded-xl border-2 border-car-accent bg-car-accent-bg text-car-accent font-mono text-[30px] font-black flex items-center justify-center cursor-pointer kp-key active:scale-95 shadow-md"
          >200</button>

          <button
            type="button"
            @click="onInputKey('.')"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-item hover:border-car-accent shadow-md text-car-text font-mono text-[36px] font-black flex items-center justify-center cursor-pointer kp-key active:scale-95"
          >.</button>
          <button
            type="button"
            @click="onInputKey('0')"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-item hover:border-car-accent shadow-md text-car-text font-mono text-[36px] font-black flex items-center justify-center cursor-pointer kp-key active:scale-95"
          >0</button>
          <button
            type="button"
            @click="onInputKey('00')"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-item hover:border-car-accent shadow-md text-car-text font-mono text-[28px] font-black flex items-center justify-center cursor-pointer kp-key active:scale-95"
          >00</button>
          <button
            type="button"
            @click="quickAmount(300)"
            class="min-h-[72px] rounded-xl border-2 border-car-accent bg-car-accent-bg text-car-accent font-mono text-[30px] font-black flex items-center justify-center cursor-pointer kp-key active:scale-95 shadow-md"
          >300</button>
          </div>
        </div>

        <div class="flex space-x-3 pt-1">
          <button
            type="button"
            @click="emit('cancel')"
            class="flex-1 min-h-[72px] rounded-2xl border-2 border-car-border bg-car-item text-car-sub shadow-md hover:text-car-text text-[19px] font-black cursor-pointer"
          >取消</button>
          <button
            type="button"
            @click="emit('save')"
            :disabled="saving"
            class="flex-[2] min-h-[72px] rounded-2xl border-2 border-car-accent bg-car-accent-bg text-car-accent hover:border-car-accent text-[20px] font-black cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed"
          >保存入账</button>
        </div>
      </div>
    </div>

    <div class="text-[12px] text-car-sub font-bold px-6 pb-4 -mt-2">
      提示：点格子后直接按数字＝整格覆盖（要补位就按退格）· 双击金额框可清空 · 默认优惠方式在台账页的「设置」里改
    </div>
    </div>

    <!-- ================= 更多设置：全部就地可选，不跳转 ================= -->
    <div v-show="page === 'more'" class="p-3 flex flex-col space-y-2">
      <div class="grid grid-cols-2 gap-3">
        <div class="flex flex-col space-y-3">
        <!-- 1 加油站 -->
        <div class="p-3 rounded-2xl bg-car-card border-2 border-car-border flex flex-col space-y-2">
          <div class="flex items-center justify-between">
            <span class="text-[14px] font-black text-car-sub">加油站</span>
            <span class="text-[13px] font-black" :class="record.gas_station ? 'text-car-accent' : 'text-car-sub'">{{ record.gas_station || '未选油站' }}</span>
          </div>
          <div class="grid grid-cols-3 gap-2">
            <button
              v-for="st in STATIONS"
              :key="st.name"
              type="button"
              @click="toggleStation(st.name)"
              :class="[
                'min-h-[64px] px-2 rounded-xl border-2 text-[17px] font-bold flex items-center justify-center space-x-1.5 cursor-pointer select-none',
                record.gas_station === st.name
                  ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent font-black shadow-md'
                  : 'border-car-border border-l-[5px] border-l-car-border bg-car-item text-car-text hover:border-car-accent shadow-md'
              ]"
            >
              <img v-if="st.icon" :src="st.icon" alt="" class="w-5 h-5 object-contain rounded bg-car-item p-0.5 shrink-0" />
              <span class="truncate">{{ st.name }}</span>
            </button>
          </div>
        </div>
        <!-- 油品：和加油站同宽 -->
        <div class="p-3 rounded-2xl bg-car-card border-2 border-car-border flex flex-col space-y-2">
          <div class="flex items-center justify-between">
            <span class="text-[14px] font-black text-car-sub">油品</span>
            <span class="text-[13px] font-black" :class="record.fuel_type ? 'text-car-accent' : 'text-car-sub'">{{ record.fuel_type || '未选油品' }}</span>
          </div>
          <div class="grid grid-cols-4 gap-2">
            <button
              v-for="f in FUEL_TYPES"
              :key="f"
              type="button"
              @click="pickFuelType(f)"
              :class="[
                'min-h-[64px] px-1 rounded-xl border-2 font-mono text-[17px] font-black cursor-pointer select-none',
                record.fuel_type === f
                  ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md'
                  : 'border-car-border border-l-[5px] border-l-car-border bg-car-item text-car-text hover:border-car-accent shadow-md'
              ]"
            >{{ f }}</button>
          </div>
        </div>
        </div>

        <!-- 2 备注（右边整列，常用 12 个 + 更多标签） -->
        <div class="p-3 rounded-2xl bg-car-card border-2 border-car-border flex flex-col space-y-2 h-full">
          <div class="flex items-center justify-between">
            <span class="text-[14px] font-black text-car-sub">备注 <span class="text-[13px] text-car-accent">已选 {{ selectedCount }} 个</span></span>
            <button
              type="button"
              @click="page = 'tags'"
              class="h-[50px] px-4 rounded-lg border-2 border-car-border bg-car-item hover:border-car-accent text-[15px] font-black text-car-accent cursor-pointer select-none"
            >更多标签 ›</button>
          </div>
          <div class="flex-1">
          <div class="grid grid-cols-4 gap-2 h-full auto-rows-fr">
            <button
              v-for="tag in NOTE_QUICK"
              :key="tag"
              type="button"
              @click="toggleNoteTag(tag)"
              :class="[
                'min-h-[64px] rounded-xl border-2 text-[17px] font-bold cursor-pointer select-none',
                isTagSelected(tag)
                  ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent font-black shadow-md'
                  : 'border-car-border border-l-[5px] border-l-car-border bg-car-item text-car-text hover:border-car-accent shadow-md'
              ]"
            >{{ isTagSelected(tag) ? tag : tag }}</button>
          </div>
          </div>
        </div>
      </div>

      <!-- 油价省份：整行铺开，31 个省两行显示全 -->
      <div class="p-2.5 rounded-2xl bg-car-card border-2 border-car-border flex flex-col space-y-1.5">
        <div class="flex items-center justify-between">
          <span class="text-[14px] font-black text-car-sub">油价省份</span>
          <span class="text-[13px] font-black text-car-accent">{{ record.price_source === 'default' ? '默认价' : (record.province || '未选') }}</span>
        </div>
        <div class="grid grid-cols-[repeat(16,minmax(0,1fr))] gap-1.5">
          <button
            v-for="p in allProvinceNames"
            :key="p"
            type="button"
            @click="pickProvince(p)"
            :class="[
              'min-h-[60px] rounded-lg border-2 text-[15px] font-black cursor-pointer select-none',
              record.province === p
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md'
                : 'border-car-border border-l-[5px] border-l-car-border bg-car-item text-car-text hover:border-car-accent shadow-md'
            ]"
          >{{ p }}</button>
          <button
            type="button"
            @click="pickDefaultPrice"
            :class="[
              'min-h-[60px] rounded-lg border-2 text-[15px] font-black cursor-pointer select-none',
              record.price_source === 'default'
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md'
                : 'border-car-border border-l-[5px] border-l-car-border bg-car-item text-car-text hover:border-car-accent shadow-md'
            ]"
          >默认</button>
        </div>
      </div>
    </div>

    <!-- ================= 全屏标签库 ================= -->
    <div v-show="page === 'tags'" class="p-4 flex flex-col space-y-2">
      <div class="flex items-center justify-between">
        <span class="text-[20px] font-black text-car-text">更多标签</span>
        <span class="text-[13px] text-car-sub font-bold">已选 {{ selectedCount }} 个</span>
      </div>

      <div
        v-for="cat in NOTE_CATEGORIES"
        :key="cat.title"
        class="px-3 py-2 rounded-2xl bg-car-card border-2 border-car-border flex flex-col space-y-1.5"
      >
        <span class="text-[12px] font-black text-car-sub">{{ cat.title }}</span>
        <div class="grid grid-cols-8 gap-1.5">
          <button
            v-for="tag in cat.tags"
            :key="tag"
            type="button"
            @click="toggleNoteTag(tag)"
            :class="[
              'min-h-[62px] rounded-xl border-2 text-[16px] font-bold cursor-pointer select-none whitespace-nowrap',
              isTagSelected(tag)
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent font-black shadow-md'
                : 'border-car-border border-l-[5px] border-l-car-border bg-car-item text-car-text hover:border-car-accent'
            ]"
          >{{ isTagSelected(tag) ? tag : tag }}</button>
        </div>
      </div>

      <div class="sticky bottom-0 flex space-x-4 pt-2 pb-1" style="background: var(--bg-modal)">
        <button
          type="button"
          @click="onClearNote"
          class="flex-1 min-h-[72px] rounded-2xl border-2 border-car-border bg-car-item text-car-text text-[19px] font-black cursor-pointer"
        >清空</button>
        <button
          type="button"
          @click="page = 'more'"
          class="flex-[2] min-h-[72px] rounded-2xl border-2 border-car-accent bg-car-accent-bg text-car-accent hover:border-car-accent text-[20px] font-black cursor-pointer"
        >完成，返回</button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, watch } from 'vue';
import { STATIONS, FUEL_TYPES, NOTE_COMMON, NOTE_QUICK, NOTE_CATEGORIES, readDefaultDiscount, readDefaultManualPrice } from '../../data/fuelPresets.js';
import { fmtOilPrice } from '../../utils/priceFormat.js';

const props = defineProps({
  record: { type: Object, default: () => ({}) },
  mode: { type: String, default: 'new' },
  currentOdo: { type: [Number, String], default: 0 },
  allProvinceNames: { type: Array, default: () => [] },
  saving: { type: Boolean, default: false }
});

const emit = defineEmits(['refresh-odo', 'save', 'cancel', 'province-change', 'fuel-type-change']);

const page = ref('main');
const activeField = ref('total_amount');
// 刚点选格子/刚打开弹窗时，第一下按数字整格覆盖旧值，之后才是往后补位
const replaceNext = ref(true);
const moreField = ref('加油站');
const discountMode = ref('coupon');
// 默认优惠方式：由车主在「设置」里手动定，与设置弹窗共用同一份读写
const readDefaultMode = () => readDefaultDiscount();
const showProvince = ref(false);

const num = (v) => { const n = parseFloat(v); return isNaN(n) ? 0 : n; };
const round1 = (v) => Math.round(v * 10) / 10;
const round2 = (v) => Math.round(v * 100) / 100;
const round3 = (v) => Math.round(v * 1000) / 1000;
const fmt = (v) => {
  // 正在输入的小数中间态（"8." / "8.0"）原样显示，不能被规整成 8 或 8.00
  if (typeof v === 'string') return v;
  const n = num(v);
  return Number.isInteger(n) ? String(n) : String(round2(n));
};
const fmtPrice = (v) => (typeof v === 'string' ? v : fmtOilPrice(num(v)) || '0.00');
// 输入小数时，中间串（末尾是点，或小数点后只有 0）必须原样留在字段里，
// 否则 "8.0" 会被 parseFloat 成 8，再按一下 8 就拼成了 88。
const isPartialDecimal = (s) => s.endsWith('.') || /\.0+$/.test(s);
const typedValue = (s) => (isPartialDecimal(s) ? s : (parseFloat(s) || 0));

// 每次换一条记录（打开弹窗）重置到主页面
watch(() => props.record, (r) => {
  if (!r) return;
  page.value = 'main';
  activeField.value = 'total_amount';
  replaceNext.value = true;
  showProvince.value = false;
  const d = Number(r.discount || 10);
  const c = Number(r.coupon || 0);
  if (d < 10 && d > 0 && !c) {
    discountMode.value = 'discount';
  } else if (d < 10 && d > 0) {
    discountMode.value = 'coupon';
  } else {
    discountMode.value = readDefaultMode();
  }
}, { immediate: true });

// 离开正在输入的格子时，把 "8." / "8.0" 这类中间串收成数字（保存/切换都不再留字符串）
watch(activeField, () => {
  replaceNext.value = true;
  const r = props.record;
  for (const k of ['total_amount', 'actual_paid', 'coupon', 'discount', 'liters', 'price']) {
    if (typeof r[k] === 'string') r[k] = parseFloat(r[k]) || 0;
  }
});

const fieldLabel = computed(() => {
  const map = {
    total_amount: '打算加',
    actual_paid: '实付',
    coupon: '优惠金额',
    discount: '折扣',
    liters: '升数',
    price: '单价',
    odo: '里程表'
  };
  return map[activeField.value] || '';
});

// 顶部「当前修改」跟着所在页面走：金额页显示正在改的金额字段，更多设置页显示正在改哪一项
const headerLabel = computed(() => {
  if (page.value === 'more') return moreField.value;
  if (page.value === 'tags') return '备注';
  return fieldLabel.value;
});

const selectedCount = computed(() => {
  const s = String(props.record.note || '').trim();
  return s ? s.split(/\s+/).filter(Boolean).length : 0;
});


// ---------------- 金额联动：谁最后被改谁是因，优惠永远是结果 ----------------
function sync(field) {
  const r = props.record;
  const price = num(r.price);

  if (field === 'liters') {
    // 改升数 → 打算加的金额不动，单价按 金额 ÷ 升数 反推（200 元 / 24.75 升 = 8.08）
    const l = num(r.liters);
    const t = num(r.total_amount) || (num(r.actual_paid) + num(r.coupon));
    if (l > 0 && t > 0) r.price = round3(t / l);
  } else if (field === 'price') {
    const t = num(r.total_amount);
    if (price > 0 && t > 0) r.liters = round2(t / price);
  }

  const total = num(r.total_amount);

  if (discountMode.value === 'coupon') {
    r.discount = 10;
    if (field === 'coupon') {
      r.actual_paid = round1(Math.max(0, total - num(r.coupon)));
    } else {
      r.coupon = round1(Math.max(0, total - num(r.actual_paid)));
    }
  } else {
    r.coupon = 0;
    if (field === 'discount') {
      r.actual_paid = round1(Math.max(0, total * num(r.discount) / 10));
    } else {
      r.discount = total > 0 ? round1(Math.min(10, num(r.actual_paid) / total * 10)) : 10;
    }
  }

  // 实付不可能比打算加还多：把「打算加」改小时，实付跟着压到同一数值，
  // 免得出现「打算加 200、实付还是 222」这种对不上的账
  if (total > 0 && num(r.actual_paid) > total) {
    r.actual_paid = round1(total);
    if (discountMode.value === 'coupon') r.coupon = 0;
    else r.discount = 10;
  }

  if ((field === 'total_amount' || field === 'coupon' || field === 'discount') && price > 0 && total > 0) {
    r.liters = round2(total / price);
  }
}

function setMode(m) {
  if (discountMode.value === m) return;
  const r = props.record;
  const total = num(r.total_amount);
  const paid = num(r.actual_paid);
  discountMode.value = m;
  if (m === 'coupon') {
    r.discount = 10;
    r.coupon = round1(Math.max(0, total - paid));
  } else {
    r.coupon = 0;
    r.discount = total > 0 ? round1(Math.min(10, Math.max(0, paid / total * 10))) : 10;
  }
  if (activeField.value === 'coupon' || activeField.value === 'discount') {
    activeField.value = m === 'coupon' ? 'coupon' : 'discount';
  }
}

function onInputKey(char) {
  const r = props.record;
  const f = activeField.value;
  // 刚点选这个格子（或刚打开弹窗）后的第一下按键＝整格覆盖旧值，再按才是往后补位。
  // 否则「原来是 222，想改成 200」会被拼成 222200，升数跟着算错。
  const fresh = replaceNext.value;
  replaceNext.value = false;
  const curOf = (v) => (fresh ? '' : String(v !== undefined && v !== null ? v : ''));

  if (f === 'discount') {
    let cur = curOf(r.discount);
    if (cur === '10' || cur === '0') cur = '';
    if (char === '.' && cur.includes('.')) return;
    let next = cur + char;
    let v = parseFloat(next) || 0;
    // 直接按两位整数（如 95、92、88）自动识别为 9.5、9.2、8.8 折
    if (next.length === 2 && !next.includes('.') && v >= 11 && v <= 99) {
      next = (v / 10).toFixed(1);
      v = parseFloat(next);
    }
    if (v > 10) { next = '10'; v = 10; }
    r.discount = isPartialDecimal(next) ? next : v;
    sync('discount');
    return;
  }

  if (f === 'coupon') {
    let cur = curOf(r.coupon);
    if (cur === '0') cur = '';
    if (char === '.' && cur.includes('.')) return;
    if (char === '.' && cur === '') cur = '0';
    const next = cur + char;
    r.coupon = typedValue(next);
    sync('coupon');
    return;
  }

  if (f === 'odo') {
    let cur = curOf(r.odo);
    if (cur === '0') cur = '';
    r.odo = parseInt(cur + char, 10) || 0;
    return;
  }

  if (['total_amount', 'actual_paid', 'liters', 'price'].includes(f)) {
    let cur = curOf(r[f]);
    if (cur === '0') cur = '';
    if (char === '.' && cur.includes('.')) return;
    if (char === '.' && cur === '') cur = '0';
    const next = cur + char;
    // 油价有的地方是三位小数（如 7.585），单价最多允许三位小数，第四位按不进去
    if (f === 'price' && char !== '.') {
      const dot = next.indexOf('.');
      if (dot >= 0 && next.length - dot - 1 > 3) return;
    }
    r[f] = typedValue(next);
    sync(f);
  }
}

function onBackspace() {
  const r = props.record;
  const f = activeField.value;
  // 退格后改成「接着补位」，不再整格覆盖
  replaceNext.value = false;

  if (f === 'discount') {
    let cur = String(r.discount !== undefined && r.discount !== null ? r.discount : '');
    if (cur.length <= 1) r.discount = 10;
    else {
      const next = cur.slice(0, -1);
      r.discount = isPartialDecimal(next) ? next : (parseFloat(next) || 10);
    }
    sync('discount');
    return;
  }

  if (f === 'coupon') {
    let cur = String(r.coupon !== undefined && r.coupon !== null ? r.coupon : '');
    if (cur.length <= 1) r.coupon = 0;
    else {
      const next = cur.slice(0, -1);
      r.coupon = typedValue(next);
    }
    sync('coupon');
    return;
  }

  if (f === 'odo') {
    const cur = String(r.odo || '');
    r.odo = cur.length <= 1 ? 0 : (parseInt(cur.slice(0, -1), 10) || 0);
    return;
  }

  if (['total_amount', 'actual_paid', 'liters', 'price'].includes(f)) {
    const cur = String(r[f] !== undefined && r[f] !== null ? r[f] : '');
    if (cur.length <= 1) r[f] = 0;
    else {
      const next = cur.slice(0, -1);
      r[f] = typedValue(next);
    }
    sync(f);
  }
}

function onClearCurrent() {
  const r = props.record;
  const f = activeField.value;
  replaceNext.value = false;
  if (f === 'discount') { r.discount = 10; sync('discount'); return; }
  if (f === 'coupon') { r.coupon = 0; sync('coupon'); return; }
  if (f === 'odo') { r.odo = 0; return; }
  if (['total_amount', 'actual_paid', 'liters', 'price'].includes(f)) {
    r[f] = 0;
    sync(f);
  }
}

function onDoubleClear(field) {
  const r = props.record;
  activeField.value = field;
  if (field === 'discount') r.discount = 10;
  else if (field === 'coupon') r.coupon = 0;
  else r[field] = 0;
  sync(field);
}

// 常见金额快填：填到当前选中的编辑框；填「打算加」时实付还空着就一并按原价填上，优惠重算
function quickAmount(v) {
  const r = props.record;
  const f = activeField.value;
  if (f === 'discount') return; // 折扣是折数，整百金额不适用
  replaceNext.value = true; // 快填之后再按数字，一样整格覆盖
  if (f === 'total_amount') {
    r.total_amount = v;
    if (!num(r.actual_paid)) r.actual_paid = v;
    sync('total_amount');
    return;
  }
  if (['actual_paid', 'coupon', 'liters', 'price', 'odo'].includes(f)) {
    r[f] = v;
    sync(f);
    return;
  }
  r.total_amount = v;
  if (!num(r.actual_paid)) r.actual_paid = v;
  sync('total_amount');
}

function applyCurrentOdo() {
  const o = Math.round(Number(props.currentOdo) || 0);
  if (o > 0) {
    props.record.odo = o;
    replaceNext.value = true;
  }
}

// ---------------- 备注标签 ----------------
function isTagSelected(tag) {
  const note = String(props.record.note || '').trim();
  if (!note) return false;
  return note.split(/\s+/).includes(tag);
}

function toggleNoteTag(tag) {
  moreField.value = '备注';
  const r = props.record;
  let parts = String(r.note || '').trim() ? String(r.note).trim().split(/\s+/) : [];
  if (parts.includes(tag)) parts = parts.filter(t => t !== tag);
  else parts.push(tag);
  r.note = parts.join(' ');
}

function onClearNote() {
  props.record.note = '';
}

// ---------------- 油站 / 油品 / 省份 ----------------
function toggleStation(name) {
  moreField.value = '加油站';
  const r = props.record;
  r.gas_station = r.gas_station === name ? '' : name;
}

function pickFuelType(f) {
  moreField.value = '油品';
  props.record.fuel_type = f;
  emit('fuel-type-change');
}

// 单价来源：默认=设置里的手动固定油价；省份=该省发改委实时限价
const priceSourceLabel = computed(() => {
  if (props.record.price_source === 'default') return '默认价格';
  return `${props.record.province || ''} 限价`;
});

function pickDefaultPrice() {
  moreField.value = '默认油价';
  const mp = readDefaultManualPrice();
  props.record.price_source = 'default';
  if (mp > 0) props.record.price = mp;
}

function pickProvince(p) {
  moreField.value = '省份';
  props.record.province = p;
  props.record.price_source = 'calendar';
  emit('province-change');
}

function backToMain() {
  page.value = 'main';
}

defineExpose({ fieldLabel, headerLabel, page, backToMain });
</script>

<style scoped>
.kp-key {
  background-image: linear-gradient(180deg, var(--glass-highlight), transparent 48%);
  box-shadow: 0 3px 0 0 var(--glass-shadow-soft), 0 10px 16px -6px var(--glass-shadow);
}
.kp-key:active {
  background-image: linear-gradient(180deg, transparent, transparent);
  box-shadow: 0 1px 0 0 var(--glass-shadow-soft), 0 4px 8px -4px var(--glass-shadow);
}
</style>
