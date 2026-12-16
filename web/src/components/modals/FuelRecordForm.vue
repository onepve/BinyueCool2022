<template>
  <div class="flex flex-col min-h-0 flex-1">
    <!-- ================= 主页面：两个金额 + 优惠 + 里程表 + 升数单价 + 小键盘 ================= -->
    <div v-show="page === 'main'" class="grid grid-cols-12 gap-4 p-6">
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
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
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
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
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
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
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
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
              : 'bg-car-card border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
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
              class="min-h-[60px] px-4 rounded-xl border-2 border-car-border bg-car-item text-car-sub hover:text-car-text hover:border-car-accent text-[16px] font-bold cursor-pointer"
            >⟳ 刷新</button>
            <button
              type="button"
              @click.stop="applyCurrentOdo"
              class="min-h-[60px] px-5 rounded-xl border-2 border-car-accent bg-car-accent-bg text-car-accent text-[16px] font-black cursor-pointer shadow-sm"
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
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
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
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
                : 'bg-car-card border-car-border border-l-[5px] border-l-car-border hover:border-car-border-light'
            ]"
          >
            <div class="flex flex-col text-left">
              <span class="text-[13px] font-black text-car-sub">单价</span>
              <span class="text-[11px] text-car-sub font-bold">{{ record.province || '' }} 限价</span>
            </div>
            <span
              class="text-[22px] font-mono font-black"
              :class="activeField === 'price' ? 'text-car-accent' : 'text-car-text'"
            >¥{{ fmtPrice(record.price) }}</span>
          </div>
        </div>

        <!-- 更多设置入口 -->
        <button
          type="button"
          @click="page = 'more'"
          class="min-h-[72px] px-4 rounded-2xl border-2 border-car-border bg-car-card hover:border-car-accent flex items-center justify-between cursor-pointer"
        >
          <span class="text-[15px] font-black text-car-text shrink-0">更多设置</span>
          <span class="text-[12.5px] text-car-sub font-bold truncate mx-3">{{ moreSummary }}</span>
          <span class="text-[18px] text-car-accent font-black shrink-0">›</span>
        </button>

        <div class="text-[12px] text-car-sub font-bold px-1">
          提示：双击金额框可清空 · 优惠方式默认按「更多设置」里选的方式
        </div>
      </div>

      <!-- 右：数字小键盘 -->
      <div class="col-span-5 flex flex-col space-y-3">
        <div class="flex items-center justify-between px-1 text-[12.5px] font-bold text-car-sub">
          <span>当前修改：<b class="text-car-accent text-[14px]">{{ fieldLabel }}</b></span>
        </div>

        <div class="grid grid-cols-4 gap-2">
          <button
            v-for="k in ['1', '2', '3']"
            :key="k"
            type="button"
            @click="onInputKey(k)"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-hover hover:border-car-accent text-car-text font-mono text-[27px] font-black flex items-center justify-center cursor-pointer active:scale-95"
          >{{ k }}</button>
          <button
            type="button"
            @click="onBackspace"
            class="min-h-[72px] rounded-xl border-2 border-rose-500/40 bg-rose-500/10 text-rose-400 font-black text-[18px] flex items-center justify-center cursor-pointer active:scale-95"
          >⌫ 退格</button>

          <button
            v-for="k in ['4', '5', '6']"
            :key="k"
            type="button"
            @click="onInputKey(k)"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-hover hover:border-car-accent text-car-text font-mono text-[27px] font-black flex items-center justify-center cursor-pointer active:scale-95"
          >{{ k }}</button>
          <button
            type="button"
            @click="onClearCurrent"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-hover text-car-sub hover:text-car-text text-[17px] font-bold flex items-center justify-center cursor-pointer active:scale-95"
          >清空</button>

          <button
            v-for="k in ['7', '8', '9']"
            :key="k"
            type="button"
            @click="onInputKey(k)"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-hover hover:border-car-accent text-car-text font-mono text-[27px] font-black flex items-center justify-center cursor-pointer active:scale-95"
          >{{ k }}</button>
          <button
            type="button"
            @click="onNextField"
            class="min-h-[72px] rounded-xl border-2 border-car-accent bg-car-accent-bg text-car-accent text-[17px] font-black flex items-center justify-center cursor-pointer active:scale-95"
          >下项 ➔</button>

          <button
            type="button"
            @click="onInputKey('.')"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-hover hover:border-car-accent text-car-text font-mono text-[27px] font-black flex items-center justify-center cursor-pointer active:scale-95"
          >.</button>
          <button
            type="button"
            @click="onInputKey('0')"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-hover hover:border-car-accent text-car-text font-mono text-[27px] font-black flex items-center justify-center cursor-pointer active:scale-95"
          >0</button>
          <button
            type="button"
            @click="onInputKey('00')"
            class="min-h-[72px] rounded-xl border-2 border-car-border bg-car-hover hover:border-car-accent text-car-text font-mono text-[21px] font-black flex items-center justify-center cursor-pointer active:scale-95"
          >00</button>
          <button
            type="button"
            @click="page = 'more'"
            class="min-h-[72px] rounded-xl bg-car-accent-bg border-2 border-transparent text-car-accent text-[18px] font-black flex items-center justify-center cursor-pointer active:scale-95"
          >更多 ➔</button>
        </div>

        <div class="flex space-x-3 pt-1">
          <button
            type="button"
            @click="emit('cancel')"
            class="flex-1 min-h-[72px] rounded-2xl border-2 border-car-border bg-car-hover text-car-sub hover:text-car-text text-[19px] font-black cursor-pointer"
          >取消</button>
          <button
            type="button"
            @click="emit('save')"
            :disabled="saving"
            class="flex-[2] min-h-[72px] rounded-2xl bg-car-solid text-white text-[20px] font-black cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed"
          >保存入账</button>
        </div>
      </div>
    </div>

    <!-- ================= 更多设置入口：六个大按钮，点进去各是一个独立小窗口 ================= -->
    <div v-show="page === 'more'" class="p-4 flex flex-col space-y-3">
      <div class="grid grid-cols-2 gap-3">
        <button
          type="button"
          @click="page = 'station'"
          class="min-h-[112px] px-5 rounded-2xl border-2 border-car-border bg-car-card hover:border-car-accent flex items-center justify-between cursor-pointer"
        >
          <span class="flex flex-col text-left space-y-1">
            <span class="text-[14px] font-black text-car-sub">加油站</span>
            <span class="text-[21px] font-black" :class="record.gas_station ? 'text-car-text' : 'text-car-sub'">{{ record.gas_station || '未选油站' }}</span>
          </span>
          <span class="text-[26px] text-car-accent font-black shrink-0">›</span>
        </button>

        <button
          type="button"
          @click="page = 'fueltype'"
          class="min-h-[112px] px-5 rounded-2xl border-2 border-car-border bg-car-card hover:border-car-accent flex items-center justify-between cursor-pointer"
        >
          <span class="flex flex-col text-left space-y-1">
            <span class="text-[14px] font-black text-car-sub">油品</span>
            <span class="text-[21px] font-black text-car-text font-mono">{{ record.fuel_type || '92#' }}</span>
          </span>
          <span class="text-[26px] text-car-accent font-black shrink-0">›</span>
        </button>

        <button
          type="button"
          @click="page = 'full'"
          class="min-h-[112px] px-5 rounded-2xl border-2 border-car-border bg-car-card hover:border-car-accent flex items-center justify-between cursor-pointer"
        >
          <span class="flex flex-col text-left space-y-1">
            <span class="text-[14px] font-black text-car-sub">是否加满</span>
            <span class="text-[21px] font-black text-car-text">{{ record.is_full ? '已加满' : '没加满' }}</span>
          </span>
          <span class="text-[26px] text-car-accent font-black shrink-0">›</span>
        </button>

        <button
          type="button"
          @click="page = 'remark'"
          class="min-h-[112px] px-5 rounded-2xl border-2 border-car-border bg-car-card hover:border-car-accent flex items-center justify-between cursor-pointer"
        >
          <span class="flex flex-col text-left space-y-1">
            <span class="text-[14px] font-black text-car-sub">备注标签</span>
            <span class="text-[21px] font-black text-car-text">已选 {{ selectedCount }} 个</span>
          </span>
          <span class="text-[26px] text-car-accent font-black shrink-0">›</span>
        </button>

        <button
          type="button"
          @click="page = 'province'"
          class="min-h-[112px] px-5 rounded-2xl border-2 border-car-border bg-car-card hover:border-car-accent flex items-center justify-between cursor-pointer"
        >
          <span class="flex flex-col text-left space-y-1">
            <span class="text-[14px] font-black text-car-sub">油价省份</span>
            <span class="text-[21px] font-black text-car-text">{{ record.province || '未选' }}</span>
          </span>
          <span class="text-[26px] text-car-accent font-black shrink-0">›</span>
        </button>

        <button
          type="button"
          @click="page = 'defdiscount'"
          class="min-h-[112px] px-5 rounded-2xl border-2 border-car-border bg-car-card hover:border-car-accent flex items-center justify-between cursor-pointer"
        >
          <span class="flex flex-col text-left space-y-1">
            <span class="text-[14px] font-black text-car-sub">默认优惠方式</span>
            <span class="text-[21px] font-black text-car-text">{{ defaultDiscountMode === 'discount' ? '折扣' : '满减' }}</span>
          </span>
          <span class="text-[26px] text-car-accent font-black shrink-0">›</span>
        </button>
      </div>

      <div class="sticky bottom-0 flex space-x-4 pt-2 pb-1" style="background: var(--bg-modal)">
        <button
          type="button"
          @click="page = 'main'"
          class="flex-1 min-h-[72px] rounded-2xl border-2 border-car-border bg-car-item text-car-text text-[19px] font-black cursor-pointer"
        >返回金额</button>
        <button
          type="button"
          @click="emit('save')"
          :disabled="saving"
          class="flex-[2] min-h-[72px] rounded-2xl bg-car-solid text-white text-[20px] font-black cursor-pointer disabled:opacity-50"
        >保存入账</button>
      </div>
    </div>

    <!-- ================= 加油站窗口 ================= -->
    <div v-show="page === 'station'" class="p-4 flex flex-col space-y-3">
      <div class="flex items-center justify-between">
        <span class="text-[20px] font-black text-car-text">加油站</span>
        <span class="text-[15px] font-black" :class="record.gas_station ? 'text-car-accent' : 'text-car-sub'">{{ record.gas_station || '未选油站' }}</span>
      </div>
      <div class="grid grid-cols-3 gap-3">
        <button
          v-for="st in STATIONS"
          :key="st.name"
          type="button"
          @click="toggleStation(st.name); page = 'more'"
          :class="[
            'min-h-[100px] px-3 rounded-2xl border-2 text-[19px] font-bold flex items-center justify-center space-x-2 cursor-pointer select-none',
            record.gas_station === st.name
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent font-black shadow-md'
              : 'border-car-border border-l-[5px] border-l-car-border bg-car-card text-car-text hover:border-car-accent'
          ]"
        >
          <img v-if="st.icon" :src="st.icon" alt="" class="w-7 h-7 object-contain rounded bg-car-item p-0.5 shrink-0" />
          <span>{{ st.name }}</span>
        </button>
      </div>
      <span class="text-[13px] text-car-sub font-bold">默认不选；点已选中的可取消</span>
      <div class="sticky bottom-0 pt-2 pb-1" style="background: var(--bg-modal)">
        <button
          type="button"
          @click="page = 'more'"
          class="w-full min-h-[72px] rounded-2xl border-2 border-car-border bg-car-item text-car-text text-[19px] font-black cursor-pointer"
        >返回</button>
      </div>
    </div>

    <!-- ================= 油品窗口 ================= -->
    <div v-show="page === 'fueltype'" class="p-4 flex flex-col space-y-3">
      <span class="text-[20px] font-black text-car-text">油品</span>
      <div class="grid grid-cols-2 gap-3">
        <button
          v-for="f in FUEL_TYPES"
          :key="f"
          type="button"
          @click="pickFuelType(f); page = 'more'"
          :class="[
            'min-h-[104px] rounded-2xl border-2 font-mono text-[24px] font-black cursor-pointer select-none',
            record.fuel_type === f
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md'
              : 'border-car-border border-l-[5px] border-l-car-border bg-car-card text-car-text hover:border-car-accent'
          ]"
        >{{ f }}</button>
      </div>
      <div class="sticky bottom-0 pt-2 pb-1" style="background: var(--bg-modal)">
        <button
          type="button"
          @click="page = 'more'"
          class="w-full min-h-[72px] rounded-2xl border-2 border-car-border bg-car-item text-car-text text-[19px] font-black cursor-pointer"
        >返回</button>
      </div>
    </div>

    <!-- ================= 是否加满窗口 ================= -->
    <div v-show="page === 'full'" class="p-4 flex flex-col space-y-3">
      <span class="text-[20px] font-black text-car-text">这次加满了吗</span>
      <div class="grid grid-cols-2 gap-3">
        <button
          type="button"
          @click="record.is_full = true; page = 'more'"
          :class="[
            'min-h-[104px] rounded-2xl border-2 text-[22px] font-black cursor-pointer select-none',
            record.is_full
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md'
              : 'border-car-border border-l-[5px] border-l-car-border bg-car-card text-car-text hover:border-car-accent'
          ]"
        >已加满</button>
        <button
          type="button"
          @click="record.is_full = false; page = 'more'"
          :class="[
            'min-h-[104px] rounded-2xl border-2 text-[22px] font-black cursor-pointer select-none',
            !record.is_full
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md'
              : 'border-car-border border-l-[5px] border-l-car-border bg-car-card text-car-text hover:border-car-accent'
          ]"
        >没加满</button>
      </div>
      <span class="text-[13px] text-car-sub font-bold">加满那次才能用来算百公里油耗</span>
      <div class="sticky bottom-0 pt-2 pb-1" style="background: var(--bg-modal)">
        <button
          type="button"
          @click="page = 'more'"
          class="w-full min-h-[72px] rounded-2xl border-2 border-car-border bg-car-item text-car-text text-[19px] font-black cursor-pointer"
        >返回</button>
      </div>
    </div>

    <!-- ================= 油价省份窗口 ================= -->
    <div v-show="page === 'province'" class="p-4 flex flex-col space-y-3">
      <div class="flex items-center justify-between">
        <span class="text-[20px] font-black text-car-text">油价省份</span>
        <span class="text-[15px] font-black text-car-accent">{{ record.province || '未选' }}</span>
      </div>
      <div class="grid grid-cols-6 gap-2 overflow-y-auto max-h-[460px] pr-1">
        <button
          v-for="p in allProvinceNames"
          :key="p"
          type="button"
          @click="pickProvince(p); page = 'more'"
          :class="[
            'min-h-[68px] rounded-xl border-2 text-[18px] font-black cursor-pointer select-none',
            record.province === p
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md'
              : 'border-car-border border-l-[5px] border-l-car-border bg-car-card text-car-text hover:border-car-accent'
          ]"
        >{{ p }}</button>
      </div>
      <div class="sticky bottom-0 pt-2 pb-1" style="background: var(--bg-modal)">
        <button
          type="button"
          @click="page = 'more'"
          class="w-full min-h-[72px] rounded-2xl border-2 border-car-border bg-car-item text-car-text text-[19px] font-black cursor-pointer"
        >返回</button>
      </div>
    </div>

    <!-- ================= 默认优惠方式窗口 ================= -->
    <div v-show="page === 'defdiscount'" class="p-4 flex flex-col space-y-3">
      <span class="text-[20px] font-black text-car-text">默认优惠方式</span>
      <span class="text-[14px] text-car-sub font-bold">每次新记账都按这里选的来，记账时仍可临时切换</span>
      <div class="grid grid-cols-2 gap-3">
        <button
          type="button"
          @click="setDefaultMode('coupon'); page = 'more'"
          :class="[
            'min-h-[104px] rounded-2xl border-2 text-[22px] font-black cursor-pointer select-none',
            defaultDiscountMode === 'coupon'
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md'
              : 'border-car-border border-l-[5px] border-l-car-border bg-car-card text-car-text hover:border-car-accent'
          ]"
        >满减</button>
        <button
          type="button"
          @click="setDefaultMode('discount'); page = 'more'"
          :class="[
            'min-h-[104px] rounded-2xl border-2 text-[22px] font-black cursor-pointer select-none',
            defaultDiscountMode === 'discount'
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent shadow-md'
              : 'border-car-border border-l-[5px] border-l-car-border bg-car-card text-car-text hover:border-car-accent'
          ]"
        >折扣</button>
      </div>
      <div class="sticky bottom-0 pt-2 pb-1" style="background: var(--bg-modal)">
        <button
          type="button"
          @click="page = 'more'"
          class="w-full min-h-[72px] rounded-2xl border-2 border-car-border bg-car-item text-car-text text-[19px] font-black cursor-pointer"
        >返回</button>
      </div>
    </div>

    <!-- ================= 备注标签窗口（常用 8 个） ================= -->
    <div v-show="page === 'remark'" class="p-4 flex flex-col space-y-3">
      <div class="flex items-center justify-between">
        <span class="text-[20px] font-black text-car-text">备注标签</span>
        <span class="text-[14px] text-car-sub font-bold">已选 {{ selectedCount }} 个</span>
      </div>
      <div class="grid grid-cols-4 gap-2.5">
        <button
          v-for="tag in NOTE_COMMON"
          :key="tag"
          type="button"
          @click="toggleNoteTag(tag)"
          :class="[
            'min-h-[76px] rounded-xl border-2 text-[18px] font-bold cursor-pointer select-none',
            isTagSelected(tag)
              ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent font-black shadow-md'
              : 'border-car-border border-l-[5px] border-l-car-border bg-car-card text-car-text hover:border-car-accent'
          ]"
        >{{ isTagSelected(tag) ? '✓ ' + tag : tag }}</button>
      </div>
      <button
        type="button"
        @click="page = 'tags'"
        class="min-h-[76px] px-5 rounded-2xl border-2 border-car-border bg-car-card hover:border-car-accent flex items-center justify-between cursor-pointer"
      >
        <span class="text-[18px] font-black text-car-accent">更多标签</span>
        <span class="text-[14px] text-car-sub font-bold">4 组 32 个，点进来看 ›</span>
      </button>
      <div class="sticky bottom-0 flex space-x-4 pt-2 pb-1" style="background: var(--bg-modal)">
        <button
          type="button"
          @click="onClearNote"
          class="flex-1 min-h-[72px] rounded-2xl border-2 border-car-border bg-car-item text-car-text text-[19px] font-black cursor-pointer"
        >清空</button>
        <button
          type="button"
          @click="page = 'more'"
          class="flex-[2] min-h-[72px] rounded-2xl bg-car-solid text-white text-[20px] font-black cursor-pointer"
        >完成，返回</button>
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
              'min-h-[58px] rounded-xl border-2 text-[15px] font-bold cursor-pointer select-none whitespace-nowrap',
              isTagSelected(tag)
                ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent text-car-accent font-black shadow-md'
                : 'border-car-border border-l-[5px] border-l-car-border bg-car-item text-car-text hover:border-car-accent'
            ]"
          >{{ isTagSelected(tag) ? '✓ ' + tag : tag }}</button>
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
          @click="page = 'remark'"
          class="flex-[2] min-h-[72px] rounded-2xl bg-car-solid text-white text-[20px] font-black cursor-pointer"
        >完成，返回</button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, watch } from 'vue';
import brandSinopec from '../../assets/brand_sinopec.png';
import brandPetroChina from '../../assets/brand_petrochina.png';

const props = defineProps({
  record: { type: Object, default: () => ({}) },
  mode: { type: String, default: 'new' },
  currentOdo: { type: [Number, String], default: 0 },
  allProvinceNames: { type: Array, default: () => [] },
  saving: { type: Boolean, default: false }
});

const emit = defineEmits(['refresh-odo', 'save', 'cancel', 'province-change', 'fuel-type-change']);

const STATIONS = [
  { name: '中国石化', icon: brandSinopec },
  { name: '中国石油', icon: brandPetroChina },
  { name: '中国海油' },
  { name: '壳牌/外资' },
  { name: '民营油站' },
  { name: '其他加油站' }
];

const FUEL_TYPES = ['92#', '95#', '98#', '0# 柴油'];

// 常用 8 个标签（一行 4 个，两行排满）
const NOTE_COMMON = ['日常通勤', '高速长途', '免费洗车', '加玻璃水', '周末特惠', '油价上涨前', '跳枪加满', '借车还车'];

// 全屏标签库：4 组共 32 个
const NOTE_CATEGORIES = [
  { title: '🚗 出行场景', tags: ['日常通勤', '高速长途', '自驾出游', '节假日自驾', '早晚高峰', '满载出行', '接送孩子', '夜间出行'] },
  { title: '🏷️ 优惠立减', tags: ['周末特惠', '会员折扣', '银行立减', '直降优惠', '积分抵扣', '油卡充值', '支付立减', '会员日'] },
  { title: '🧰 便民养护', tags: ['免费洗车', '加玻璃水', '抽奖赠品', '加油宝', '检查胎压', '顺道加油', '免费充气', '便利店购物'] },
  { title: '⛽ 加油时机', tags: ['油价上涨前', '跳枪加满', '亮灯补油', '临时补油', '节前加满', '借车还车', '油价下调前', '长途前加满'] }
];

const page = ref('main');
const activeField = ref('total_amount');
const discountMode = ref('coupon');
// 默认优惠方式：由车主在「更多设置」里手动定，不再记上次的选择
const DISCOUNT_DEFAULT_KEY = 'fuel_discount_default';
const readDefaultMode = () => {
  try { return localStorage.getItem(DISCOUNT_DEFAULT_KEY) === 'discount' ? 'discount' : 'coupon'; } catch (e) { return 'coupon'; }
};
const defaultDiscountMode = ref(readDefaultMode());
const showProvince = ref(false);

const num = (v) => { const n = parseFloat(v); return isNaN(n) ? 0 : n; };
const round1 = (v) => Math.round(v * 10) / 10;
const round2 = (v) => Math.round(v * 100) / 100;
const fmt = (v) => {
  if (typeof v === 'string' && v.endsWith('.')) return v;
  const n = num(v);
  return Number.isInteger(n) ? String(n) : String(round2(n));
};
const fmtPrice = (v) => num(v).toFixed(2);

// 每次换一条记录（打开弹窗）重置到主页面
watch(() => props.record, (r) => {
  if (!r) return;
  page.value = 'main';
  activeField.value = 'total_amount';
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

const selectedCount = computed(() => {
  const s = String(props.record.note || '').trim();
  return s ? s.split(/\s+/).filter(Boolean).length : 0;
});

const moreSummary = computed(() => {
  const r = props.record;
  return `${r.gas_station || '未选油站'} · ${r.fuel_type || '92#'} · ${r.is_full ? '已加满' : '没加满'} · 备注 ${selectedCount.value} 个`;
});

// ---------------- 金额联动：谁最后被改谁是因，优惠永远是结果 ----------------
function sync(field) {
  const r = props.record;
  const price = num(r.price);

  if (field === 'liters') {
    const l = num(r.liters);
    if (price > 0 && l > 0) r.total_amount = round1(l * price);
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

function setDefaultMode(m) {
  defaultDiscountMode.value = m;
  try { localStorage.setItem(DISCOUNT_DEFAULT_KEY, m); } catch (e) { /* 忽略 */ }
}

function onInputKey(char) {
  const r = props.record;
  const f = activeField.value;

  if (f === 'discount') {
    let cur = String(r.discount !== undefined && r.discount !== null ? r.discount : '');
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
    r.discount = next.endsWith('.') ? next : v;
    sync('discount');
    return;
  }

  if (f === 'coupon') {
    let cur = String(r.coupon !== undefined && r.coupon !== null ? r.coupon : '');
    if (cur === '0') cur = '';
    if (char === '.' && cur.includes('.')) return;
    const next = cur + char;
    r.coupon = next.endsWith('.') ? next : (parseFloat(next) || 0);
    sync('coupon');
    return;
  }

  if (f === 'odo') {
    let cur = String(r.odo || '');
    if (cur === '0') cur = '';
    r.odo = parseInt(cur + char, 10) || 0;
    return;
  }

  if (['total_amount', 'actual_paid', 'liters', 'price'].includes(f)) {
    let cur = String(r[f] !== undefined && r[f] !== null ? r[f] : '');
    if (cur === '0') cur = '';
    if (char === '.' && cur.includes('.')) return;
    const next = cur + char;
    r[f] = next.endsWith('.') ? next : (parseFloat(next) || 0);
    sync(f);
  }
}

function onBackspace() {
  const r = props.record;
  const f = activeField.value;

  if (f === 'discount') {
    let cur = String(r.discount !== undefined && r.discount !== null ? r.discount : '');
    if (cur.length <= 1) r.discount = 10;
    else {
      const next = cur.slice(0, -1);
      r.discount = next.endsWith('.') ? next : (parseFloat(next) || 10);
    }
    sync('discount');
    return;
  }

  if (f === 'coupon') {
    let cur = String(r.coupon !== undefined && r.coupon !== null ? r.coupon : '');
    if (cur.length <= 1) r.coupon = 0;
    else {
      const next = cur.slice(0, -1);
      r.coupon = next.endsWith('.') ? next : (parseFloat(next) || 0);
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
      r[f] = next.endsWith('.') ? next : (parseFloat(next) || 0);
    }
    sync(f);
  }
}

function onClearCurrent() {
  const r = props.record;
  const f = activeField.value;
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

function onNextField() {
  const fields = ['total_amount', 'actual_paid', 'liters', 'price', 'odo'];
  const idx = fields.indexOf(activeField.value);
  activeField.value = fields[(idx + 1) % fields.length];
}

function applyCurrentOdo() {
  const o = Math.round(Number(props.currentOdo) || 0);
  if (o > 0) props.record.odo = o;
}

// ---------------- 备注标签 ----------------
function isTagSelected(tag) {
  const note = String(props.record.note || '').trim();
  if (!note) return false;
  return note.split(/\s+/).includes(tag);
}

function toggleNoteTag(tag) {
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
  const r = props.record;
  r.gas_station = r.gas_station === name ? '' : name;
}

function pickFuelType(f) {
  props.record.fuel_type = f;
  emit('fuel-type-change');
}

function pickProvince(p) {
  props.record.province = p;
  emit('province-change');
}
</script>
