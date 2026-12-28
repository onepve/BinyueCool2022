<template>
  <ModalWrapper
    :show="store.modals.log"
    title="运行日志"
    maxWidthClass="max-w-[1500px]"
    maxHeightClass="h-[88vh]"
    bodyClass="px-4 pb-4 pt-3 flex flex-col h-full overflow-hidden"
    :body-scroll="false"
    @close="closeAll"
  >
    <!-- 标题右侧：列表页放两个页签，打包/上传页放返回按钮。全部挤在标题这一排，不另起一行 -->
    <template #header-after-title>
      <div v-if="page === 'list'" class="flex items-center space-x-2">
        <button
          @click="switchTab('realtime')"
          class="h-[52px] px-5 rounded-xl border-2 font-black text-[15.5px] cursor-pointer shadow-sm whitespace-nowrap"
          :class="tab === 'realtime'
            ? 'bg-car-accent-bg border-transparent text-car-accent'
            : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
        >实时日志</button>
        <button
          @click="switchTab('trips')"
          class="h-[52px] px-5 rounded-xl border-2 font-black text-[15.5px] cursor-pointer shadow-sm whitespace-nowrap"
          :class="tab === 'trips'
            ? 'bg-car-accent-bg border-transparent text-car-accent'
            : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
        >行车日志</button>
        <button
          @click="switchTab('wake')"
          class="h-[52px] px-5 rounded-xl border-2 font-black text-[15.5px] cursor-pointer shadow-sm whitespace-nowrap"
          :class="tab === 'wake'
            ? 'bg-car-accent-bg border-transparent text-car-accent'
            : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
        >唤醒日志</button>
      </div>
      <button
        v-else
        @click="backToList"
        :disabled="zip.active || up.phase === 'uploading'"
        class="h-[52px] px-5 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[15.5px] cursor-pointer shadow-sm whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
      >← 返回行程列表</button>
    </template>

    <!-- 右上角同一排：实时页放 Wi-Fi / 最新置顶，行程页放刷新，与「关闭」并排 -->
    <template #header-actions>
      <template v-if="page === 'list' && tab === 'realtime'">
        <button
          @click="toggleWifiState"
          class="h-[52px] px-4 rounded-xl border-2 font-black text-[15px] cursor-pointer flex items-center shadow-sm whitespace-nowrap"
          :class="isWifiOn
            ? 'bg-emerald-500/15 border-emerald-500/60 text-emerald-400'
            : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
          :title="isWifiOn ? 'Wi-Fi 开启中（手机可扫码连车机取走日志）' : '点击开启车机 Wi-Fi（便于手机连接车机局域网取走日志）'"
        >
          <span class="mr-1">{{ isWifiOn ? '📶' : '📵' }}</span>
          <span>{{ isWifiOn ? 'Wi-Fi 已开' : '打开 Wi-Fi' }}</span>
        </button>
        <!-- active-state:button 开关按钮：最新日志自动置顶 开/关 -->
        <button
          @click="toggleAutoScroll"
          class="h-[52px] px-4 rounded-xl border-2 font-black text-[15px] cursor-pointer flex items-center shadow-sm whitespace-nowrap"
          :class="autoScroll
            ? 'bg-car-item border-car-border text-car-accent'
            : 'bg-car-card border-car-border text-car-sub hover:text-car-text'"
        >
          <span class="mr-1">{{ autoScroll ? '●' : '○' }}</span>
          <span>{{ autoScroll ? '最新置顶' : '置顶暂停' }}</span>
        </button>
      </template>
      <template v-else-if="page === 'list' && tab === 'trips'">
        <!-- active-state:button 选项按钮：一趟怎么算完（开主驾门 / 发动机熄火），默认开主驾门（2026-12-28 车主定） -->
        <span class="text-[13px] font-black text-car-sub whitespace-nowrap">一趟怎么算完：</span>
        <button
          @click="setCutMode('door')"
          :disabled="toggling"
          class="h-[52px] px-4 rounded-xl border-2 font-black text-[15px] cursor-pointer shadow-sm whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
          :class="cutMode === 'door'
            ? 'bg-car-accent-bg text-car-accent border-2 border-transparent'
            : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
          title="熄火后不下车（加油、在车里等人）再点火，还算同一趟；熄火后开主驾门才记完"
        >开主驾门</button>
        <button
          @click="setCutMode('engine')"
          :disabled="toggling"
          class="h-[52px] px-4 rounded-xl border-2 font-black text-[15px] cursor-pointer shadow-sm whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
          :class="cutMode === 'engine'
            ? 'bg-car-accent-bg text-car-accent border-2 border-transparent'
            : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
          title="挂 P 挡熄火就算一趟完，再点火另起一趟；等红灯自动启停不算"
        >发动机熄火</button>
        <!-- active-state:button 开关按钮：记录行程日志 开/关，默认关 -->
        <button
          @click="toggleEnabled"
          :disabled="toggling"
          class="h-[52px] px-4 rounded-xl border-2 font-black text-[15px] cursor-pointer flex items-center shadow-sm whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
          :class="enabled
            ? 'bg-emerald-500/15 border-emerald-500/60 text-emerald-400'
            : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
          :title="enabled ? '正在记录行程日志，点一下关闭' : '点一下开始记录行程日志（默认关闭，要用时自己点开）'"
        >
          <span class="mr-1">{{ enabled ? '●' : '○' }}</span>
          <span>记录行程日志</span>
        </button>
        <button
          @click="askClearAll"
          :disabled="loadingTrips || zip.active || up.phase === 'uploading' || clearing || !trips.length"
          class="h-[52px] px-4 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:text-rose-400 hover:border-rose-500 font-black text-[15px] cursor-pointer shadow-sm whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
          title="调试用：一次把所有行程清空，正在记的这一趟不清"
        >一键清空</button>
        <button
          @click="refreshTrips()"
          :disabled="loadingTrips || zip.active || up.phase === 'uploading'"
          class="h-[52px] px-5 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[15px] cursor-pointer shadow-sm whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
        >刷新</button>
      </template>
      <template v-else-if="page === 'list' && tab === 'wake'">
        <button
          @click="askClearWakes"
          :disabled="loadingWakes || !wakes.length || zip.active || up.phase === 'uploading'"
          class="h-[52px] px-4 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:text-rose-400 hover:border-rose-500 font-black text-[15px] cursor-pointer shadow-sm whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
          title="只清这张唤醒表，日志目录不动"
        >一键清空</button>
        <button
          @click="refreshWakes"
          :disabled="loadingWakes || zip.active || up.phase === 'uploading'"
          class="h-[52px] px-5 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[15px] cursor-pointer shadow-sm whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
        >刷新</button>
      </template>
    </template>

    <!-- ========== 页签 1：实时日志（只读，看当前在做什么） ========== -->
    <div v-if="tab === 'realtime' && page === 'list'" class="flex flex-col space-y-3 flex-1 min-h-0">
      <pre
        ref="logContainer"
        class="flex-1 min-h-0 overflow-y-auto rounded-2xl p-5 font-mono text-[14.5px] font-semibold leading-[1.75] select-text whitespace-pre-wrap shadow-inner"
        :class="[
          store.isNight
            ? 'bg-car-card border-2 border-car-border text-car-log'
            : 'bg-car-item border-2 border-car-border text-car-log shadow-sm'
        ]"
      >{{ logContent || '暂无日志记录...' }}</pre>

      <div class="shrink-0 flex items-center justify-between text-[13px] text-car-sub font-bold leading-snug">
        <span class="min-w-0">这里只是看看车机现在在做什么（只读，不占存储）。行程日志会自动完整留档，打包上传前自动抹掉通讯录、手机号、车架号这些私人信息。</span>
        <span class="ml-4 shrink-0 whitespace-nowrap">最新日志在最上面，3 秒刷新</span>
      </div>
    </div>

    <!-- ========== 页签 2：行程日志 ========== -->
    <div v-else-if="tab === 'trips' && page === 'list'" class="flex flex-col flex-1 min-h-0 space-y-3">
      <div v-if="loadingTrips" class="py-8 text-center text-[16.5px] font-black text-car-sub">正在读取行程…</div>

      <div v-else-if="trips.length === 0" class="py-8 text-center text-[16.5px] font-black text-car-sub">
        {{ enabled ? '还没有记过。下一趟上车解锁就会开始记。' : '现在是关着的，所以没有记录。' }}
      </div>

      <div v-else class="flex-1 min-h-0 overflow-y-auto pr-1">
        <div class="grid grid-cols-2 gap-3 items-start">
          <div v-for="(col, ci) in gridTrips" :key="ci" class="flex flex-col space-y-3 min-w-0">
            <div
              v-for="row in col"
              :key="row.t.name"
              class="bg-car-card border-2 border-car-border rounded-xl px-4 py-3 flex items-center justify-between"
            >
              <div class="flex items-center space-x-3 min-w-0">
                <!-- 顺序号：① = 最上面最新一趟，往下顺排；用带圈数字，不再套圆形底色，避免圈套圈 -->
                <span
                  class="w-9 shrink-0 text-center text-[23px] font-black leading-none"
                  :class="row.no === 1 ? 'text-car-accent' : 'text-car-text'"
                >{{ circledNo(row.no) }}</span>
                <div class="flex flex-col space-y-1 min-w-0">
                <div class="flex items-center space-x-2 min-w-0">
                  <span class="text-[16px] font-black text-car-text truncate">{{ timeRange(row.t) }}</span>
                  <span class="text-[12px] px-2 py-0.5 rounded-full border font-black whitespace-nowrap shrink-0" :class="stateClass(row.t)">{{ row.t.stateText }}</span>
                </div>
                <div class="text-[13px] text-car-sub font-bold truncate">
                  <template v-if="row.t.zipped">压缩包 {{ row.t.zipSizeText || row.t.sizeText }}</template>
                  <template v-else>
                    {{ row.t.durationText }} · {{ row.t.sizeText }}
                    <span v-if="row.t.midStops > 0"> · 中途熄火 {{ row.t.midStops }} 次</span>
                    <span v-if="row.t.zipExists" class="text-emerald-400"> · 已打包好</span>
                    <span v-else-if="row.t.snapshotZipPath" class="text-emerald-400"> · 已有当前快照</span>
                  </template>
                </div>
                <div v-if="row.t.uploaded && row.t.code" class="text-[12.5px] text-emerald-400 font-black truncate">
                  已上传云端 · 识别码 {{ row.t.code }}
                </div>
                </div>
              </div>

              <div class="flex items-center space-x-2 shrink-0 ml-3">
                <button
                  v-if="showZipAndUpload(row.t)"
                  @click="askZipAndUpload(row.t)"
                  :disabled="zip.active || up.phase === 'uploading'"
                  class="h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap"
                  :class="(zip.active || up.phase === 'uploading')
                    ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                    : 'bg-car-item border-car-border text-car-accent cursor-pointer'"
                >打包并上传</button>
                <button
                  v-if="showZipOnly(row.t)"
                  @click="askZip(row.t)"
                  :disabled="zip.active || up.phase === 'uploading'"
                  class="h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap"
                  :class="(zip.active || up.phase === 'uploading')
                    ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                    : 'bg-car-item border-car-border text-car-accent cursor-pointer'"
                >只打包</button>
                <button
                  v-if="showUpload(row.t)"
                  @click="askUpload(row.t)"
                  :disabled="!!up.phase || zip.active"
                  class="h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap"
                  :class="(up.phase || zip.active)
                    ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                    : 'bg-car-item border-car-border text-car-accent cursor-pointer'"
                >上传</button>
                <button
                  v-if="row.t.uploaded && row.t.code"
                  @click="viewCode(row.t)"
                  :disabled="zip.active || up.phase === 'uploading'"
                  class="h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap bg-emerald-500/15 border-emerald-500/50 text-emerald-400 cursor-pointer"
                >识别码</button>
                <button
                  @click="askDelete(row.t)"
                  :disabled="row.t.running || zip.active || !!up.phase"
                  class="h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap"
                  :class="(row.t.running || zip.active || up.phase)
                    ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                    : 'bg-car-item border-car-border text-car-text hover:text-rose-400 hover:border-rose-500 cursor-pointer'"
                >删除</button>
              </div>
            </div>
          </div>
        </div>
      </div>

      <div class="shrink-0 flex items-start justify-between text-[13px] text-car-sub font-bold leading-snug">
        <div class="min-w-0 space-y-1">
          <div class="text-car-text truncate">{{ tripStateText }}</div>
          <div>车机最多存 10 趟，存满会自动删掉最旧的一趟（打包过或上传过的先删）。「打包并上传」：抹掉隐私信息后压缩上传，给一个识别码，云端存 30 天；「只打包」：只存到车机的 Download 文件夹，不上传。上传成功后这一趟只剩「识别码」，打包和上传按钮会自动收起。时间、大小每 3 秒自动刷新。</div>
        </div>
        <span class="ml-4 shrink-0 whitespace-nowrap text-car-text">剩余空间 {{ freeText || '读取中' }}</span>
      </div>
    </div>

    <!-- ========== 页签 3：唤醒日志（车钥匙叫醒的每一次：时间 / 持续 / 结果） ========== -->
    <div v-else-if="tab === 'wake' && page === 'list'" class="flex flex-col flex-1 min-h-0">
      <div v-if="loadingWakes" class="py-8 text-center text-[16.5px] font-black text-car-sub">正在读取唤醒记录…</div>

      <div v-else-if="wakes.length === 0" class="py-8 text-center text-[16.5px] font-black text-car-sub">
        {{ enabled ? '这几天还没有唤醒记录。' : '现在是关着的，所以没有记录。' }}
      </div>

      <div v-else class="flex-1 min-h-0 flex flex-col">
        <div class="flex-1 min-h-0 overflow-y-auto rounded-2xl border-2 border-car-border bg-car-card">
          <div class="grid grid-cols-[minmax(0,1.75fr)_minmax(0,0.75fr)_minmax(0,1.9fr)] sticky top-0 z-10 bg-car-item border-b-2 border-car-border">
            <div class="px-5 py-2.5 text-[13.5px] font-black text-car-sub">时间</div>
            <div class="px-5 py-2.5 text-[13.5px] font-black text-car-sub">持续</div>
            <div class="px-5 py-2.5 text-[13.5px] font-black text-car-sub">结果</div>
          </div>
          <div
            v-for="w in wakes"
            :key="w.startMs"
            class="grid grid-cols-[minmax(0,1.75fr)_minmax(0,0.75fr)_minmax(0,1.9fr)] items-center border-b border-car-border last:border-b-0"
          >
            <div class="px-5 py-2.5 text-[15.5px] font-black text-car-text whitespace-nowrap">{{ w.startTime }}<span class="text-car-sub font-bold mx-1.5">→</span>{{ endShort(w) }}</div>
            <div class="px-5 py-2.5 text-[15px] font-bold text-car-sub whitespace-nowrap">{{ durText(w.durationMs) }}</div>
            <div class="px-5 py-2.5 text-[15px] font-black" :style="{ color: wakeColor(w.result) }">{{ wakeText(w.result) }}</div>
          </div>
        </div>

        <!-- 底部一整条横排：左边打包最近一次迎宾，右边两行说明，中间不留空 -->
        <div class="shrink-0 mt-3 flex items-center justify-between space-x-4">
          <div class="flex items-center space-x-3 rounded-xl border-2 border-car-border bg-car-item px-4 py-2 min-w-0">
            <span class="text-[14px] font-black text-car-accent whitespace-nowrap">最近一次迎宾</span>
            <span v-if="lastWake" class="text-[13.5px] font-bold text-car-text truncate">{{ lastWake.startTime }}<span class="text-car-sub font-bold mx-1">→</span>{{ endShort(lastWake) }} · {{ durText(lastWake.durationMs) }}</span>
            <span v-else class="text-[13.5px] font-bold text-car-sub whitespace-nowrap">这几天没有</span>
            <button
              @click="packLastWake"
              :disabled="!lastWake || zip.active || up.phase === 'uploading'"
              class="h-[50px] px-5 rounded-lg border-2 font-black text-[14px] whitespace-nowrap bg-car-item border-car-border text-car-accent cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed"
            >打包并上传</button>
          </div>
          <div class="text-right text-[13px] text-car-sub font-bold leading-snug shrink-0">
            <div>共 {{ wakes.length }} 次唤醒 · 留最近 7 天，到期自动清掉最老的</div>
            <div>表格只记时间与结果，日志内容在实时日志里</div>
          </div>
        </div>
      </div>
    </div>

    <!-- ========== 页内整页：打包进度 / 打包结果 ========== -->
    <div v-else-if="page === 'zip'" class="flex flex-col flex-1 min-h-0">
      <!-- 打包中 -->
      <div v-if="zip.active" class="flex-1 flex flex-col items-center justify-center space-y-4">
        <div class="w-14 h-14 border-4 border-car-accent border-t-car-accent rounded-full animate-spin"></div>
        <div class="text-[19px] font-black text-car-text">正在打包这一趟…</div>
        <div class="text-[14px] text-car-sub font-bold">{{ zip.msg || (pendingAutoUpload ? '抹去私人信息 → 压缩 → 接着自动上传' : '抹去私人信息 → 压缩 → 写入 Download') }}</div>
        <div class="w-full max-w-[560px] h-4 bg-car-item border border-car-border rounded-full overflow-hidden p-0.5">
          <div class="h-full bg-car-accent rounded-full" :style="{ width: zip.percent + '%' }"></div>
        </div>
        <div class="text-[15px] font-mono font-black text-car-accent">{{ zip.percent }}%</div>
        <div class="text-[13px] text-car-sub font-bold">{{ zipTitle }}</div>
        <button
          @click="cancelZip"
          class="h-[50px] px-6 rounded-xl bg-car-item border-2 border-car-border hover:border-rose-500/50 text-car-sub hover:text-rose-400 font-black text-[15px] cursor-pointer whitespace-nowrap"
        >中断打包</button>
      </div>

      <!-- 打包成功 -->
      <div v-else-if="zip.result && zip.result.success" class="flex-1 min-h-0 flex flex-col items-center justify-center space-y-3">
        <div class="w-14 h-14 rounded-full bg-emerald-500/20 text-emerald-400 flex items-center justify-center text-[30px] font-black">✓</div>
        <div class="text-[20px] font-black text-car-text">打包好了</div>
        <div class="px-6 py-4 rounded-2xl bg-car-item border-2 border-car-border text-[14.5px] font-bold text-car-text space-y-1.5 text-center">
          <div>文件名：<span class="font-mono text-car-accent">{{ zip.result.fileName }}</span></div>
          <div>大小：<span class="font-mono text-car-accent">{{ zip.result.sizeText }}</span></div>
          <div>存放位置：<span class="font-mono text-car-sub">/sdcard/Download/{{ zip.result.fileName }}</span></div>
        </div>
        <div class="text-[13.5px] text-car-sub font-bold text-center max-w-[640px]">
          {{ zip.result.snapshot
            ? '这一趟还在继续记，原始日志没有动；记完再打包会换成完整版。'
            : '车机里的原始日志已经删掉，只留这个压缩包（Download 里最多留最近 5 个）。' }}
        </div>
        <div class="flex items-center space-x-4 pt-2">
          <button
            @click="openQr"
            class="h-[54px] px-6 rounded-2xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[16px] cursor-pointer shadow-sm whitespace-nowrap"
          >📱 手机扫码取走</button>
          <button
            @click="backToList"
            class="h-[54px] px-6 rounded-2xl bg-car-item border-2 border-car-border text-car-sub hover:text-car-text font-black text-[16px] cursor-pointer shadow-sm whitespace-nowrap"
          >先放车机里</button>
          <button
            @click="uploadZipResult"
            class="h-[54px] px-8 rounded-2xl bg-car-solid hover:opacity-90 text-white font-black text-[16.5px] cursor-pointer shadow-lg whitespace-nowrap"
          >立即上传到云端</button>
        </div>
      </div>

      <!-- 打包失败 -->
      <div v-else class="flex-1 flex flex-col items-center justify-center space-y-4">
        <div class="w-14 h-14 rounded-full bg-rose-500/20 text-rose-400 flex items-center justify-center text-[30px] font-black">✕</div>
        <div class="text-[19px] font-black text-car-text">这次没打成</div>
        <div class="text-[14px] text-rose-400 font-bold max-w-[560px] text-center">{{ (zip.result && zip.result.message) || '打包失败，原始日志还在，可以再试一次' }}</div>
        <button
          @click="backToList"
          class="h-[54px] px-8 rounded-2xl bg-car-solid text-white font-black text-[16px] cursor-pointer whitespace-nowrap"
        >返回行程列表</button>
      </div>
    </div>

    <!-- ========== 页内整页：上传确认 / 上传中 / 上传失败 ========== -->
    <div v-else-if="page === 'upload' && up.phase !== 'success'" class="flex flex-col flex-1 min-h-0">
      <!-- 确认 -->
      <div v-if="up.phase === 'confirm'" class="flex-1 min-h-0 flex flex-col items-center justify-center space-y-4">
        <div class="px-6 py-4 rounded-2xl bg-car-item border-2 border-car-border text-[14.5px] font-bold text-car-text space-y-1.5 text-center">
          <div>文件：<span class="font-mono text-car-accent">{{ pending.name }}</span></div>
          <div>大小：<span class="font-mono text-car-accent">{{ pending.sizeText }}</span></div>
        </div>
        <div class="grid grid-cols-3 gap-3 w-full max-w-[900px]">
          <div class="p-3.5 rounded-2xl border border-sky-500/40 bg-sky-500/10 text-sky-600 dk-sky-300 text-[12.5px] leading-relaxed">
            <div class="font-black text-[14px] mb-1">⏳ 云端留 30 天</div>
            满 30 天自动彻底销毁；凭 6 位识别码或车架后 6 位在 log.onepve.com 自主查阅。
          </div>
          <div class="p-3.5 rounded-2xl border border-emerald-500/40 bg-emerald-500/10 text-emerald-600 dk-emerald-300 text-[12.5px] leading-relaxed">
            <div class="font-black text-[14px] mb-1">🛡️ 私人信息已抹掉</div>
            打包时已抹掉通讯录、手机号、车架号、位置；车架只留后 6 位用于区分车辆。
          </div>
          <div class="p-3.5 rounded-2xl border border-car-border bg-car-item text-car-sub text-[12.5px] leading-relaxed">
            <div class="font-black text-[14px] mb-1 text-car-text">📦 车机里还留着</div>
            压缩包留在 Download，不会因为上传而删掉。
          </div>
        </div>
        <div class="flex items-center space-x-4 pt-2">
          <button
            @click="confirmUpload"
            class="h-[54px] px-8 rounded-2xl bg-car-solid hover:opacity-90 text-white font-black text-[16.5px] cursor-pointer shadow-lg whitespace-nowrap"
          >立即上传到云端</button>
          <button
            @click="backToList"
            class="h-[54px] px-6 rounded-2xl bg-car-item border-2 border-car-border hover:border-car-border-light text-car-sub hover:text-car-text font-black text-[16px] cursor-pointer shadow-sm whitespace-nowrap"
          >再想想</button>
        </div>
      </div>

      <!-- 上传中 -->
      <div v-else-if="up.phase === 'uploading'" class="flex-1 flex flex-col items-center justify-center text-center space-y-5">
        <div class="w-14 h-14 border-4 border-car-accent border-t-car-accent rounded-full animate-spin"></div>
        <div class="text-[20px] font-black text-car-text">正在安全传输至云端...</div>
        <div class="text-[14px] text-car-sub font-mono font-bold">{{ up.step || '正在建立云端安全通道...' }}</div>
        <div class="w-full max-w-[560px] bg-car-item border border-car-border rounded-full h-4 overflow-hidden p-0.5 shadow-inner">
          <div class="bg-gradient-to-r from-sky-500 to-car-accent h-full rounded-full" :style="{ width: up.percent + '%' }"></div>
        </div>
        <div class="flex items-center justify-between w-full max-w-[560px] text-[13px] font-mono font-bold text-car-sub px-1">
          <span>{{ up.kb || '准备连接...' }}</span>
          <span class="text-car-accent font-black">{{ up.percent }}%</span>
        </div>
        <button
          @click="cancelUpload"
          class="h-[50px] px-6 rounded-xl bg-car-item border-2 border-car-border hover:border-rose-500/50 text-car-sub hover:text-rose-400 font-black text-[15px] cursor-pointer whitespace-nowrap"
        >中断上传</button>
      </div>

      <!-- 失败 -->
      <div v-else class="flex-1 flex flex-col items-center justify-center space-y-3">
        <div class="w-16 h-16 rounded-full bg-rose-500/20 text-rose-400 flex items-center justify-center text-3xl font-black">✕</div>
        <div class="text-[20px] font-black text-car-text">上传暂时受阻</div>
        <div class="text-[14px] text-rose-400 font-bold max-w-[560px] text-center">{{ up.err || '上传遇到未知错误，检查下车机网络再试' }}</div>
        <div class="flex items-center space-x-4 pt-2">
          <button
            @click="backToList"
            class="h-[54px] px-6 rounded-2xl bg-car-item border-2 border-car-border text-car-sub font-black text-[15.5px] cursor-pointer whitespace-nowrap"
          >关闭</button>
          <button
            @click="retryUpload"
            class="h-[54px] px-8 rounded-2xl bg-car-solid text-white font-black text-[16px] cursor-pointer whitespace-nowrap"
          >重试上传</button>
        </div>
      </div>
    </div>

    <!-- ========== 上传成功 / 查看识别码（同一块版面） ========== -->
    <div v-if="showSuccess" class="flex flex-col flex-1 min-h-0 space-y-3">
      <div class="flex-1 min-h-0 overflow-y-auto">
        <div class="grid grid-cols-2 gap-4 w-full">
          <!-- 左列：识别码与指引 -->
          <div class="flex flex-col justify-between p-5 rounded-2xl bg-car-item border border-emerald-500/40">
            <div>
              <div class="flex items-center space-x-2 mb-2">
                <span class="w-7 h-7 rounded-full bg-emerald-500/20 text-emerald-400 flex items-center justify-center text-[16px] font-black">✓</span>
                <span class="text-[17px] font-black text-car-text">{{ page === 'code' ? '这份已经上传过云端' : '行程日志已安全送达云端' }}</span>
              </div>
              <div class="text-[12.5px] text-car-sub mb-3">
                {{ successInfo.title }} <span v-if="successInfo.sizeText">· {{ successInfo.sizeText }}</span> · 30天全自动彻底物理销毁
              </div>
              <div class="p-4 rounded-xl bg-car-card border border-car-border text-center mb-3">
                <div class="text-[12px] font-bold text-car-sub tracking-wider mb-0.5">专属日志识别码</div>
                <div class="text-[34px] font-mono font-black text-emerald-400 tracking-[0.18em]">{{ successInfo.code }}</div>
                <div class="text-[12px] text-car-sub mt-2 pt-2 border-t border-car-border">
                  <span v-if="successInfo.vin6">车架后6位: <strong class="text-car-text font-mono tracking-[0.1em]">{{ successInfo.vin6 }}</strong><span class="mx-1 text-car-border">·</span></span>
                  自助下载: <strong class="text-sky-400 font-mono">log.onepve.com</strong>
                </div>
              </div>
              <div class="space-y-1.5 text-[12.5px] text-car-sub leading-relaxed">
                <p>• <strong>如何排查</strong>：记下识别码 <strong class="text-emerald-400">{{ successInfo.code }}</strong>，联系作者并描述故障现象。</p>
                <p>• <strong>自助查阅</strong>：手机/电脑浏览器打开 <strong class="text-sky-400">log.onepve.com</strong>，输入车架后6位或识别码即可查看和下载。</p>
                <p>• <strong>静默机制</strong>：未联系作者说明具体诉求的日志将静止留存，30天后自动焚毁。</p>
              </div>
            </div>
            <div class="text-[12px] text-car-sub mt-3 pt-2.5 border-t border-car-border">
              车友交流 QQ 群：<span class="font-mono text-car-text font-bold">564654011</span>
            </div>
          </div>

          <!-- 右列：微信赞赏码 -->
          <div class="flex flex-col items-center justify-between p-4 rounded-2xl bg-car-item border border-car-border">
            <div class="w-full flex items-center justify-between mb-2 px-1">
              <span class="text-[15px] font-black text-car-text flex items-center">
                <span class="mr-1.5 text-amber-400">☕</span> 赞赏支持与排错加速
              </span>
              <span class="text-[11.5px] text-amber-500 bg-amber-500/15 px-2 py-0.5 rounded-full border border-amber-500/30 font-bold">赞赏备注需求</span>
            </div>
            <div class="p-2.5 bg-[var(--bg-modal)] rounded-xl shadow-md my-1">
              <img :src="rewardQrImg" alt="微信赞赏码" class="w-36 h-36 object-contain rounded-lg block" />
            </div>
            <div class="w-full text-center space-y-1 mt-2">
              <div class="text-[12.5px] font-bold text-car-accent">微信扫码赞赏 · 备注您的识别码与车型</div>
              <p class="text-[11.5px] text-car-sub leading-normal px-2">
                可扫码赞赏作者以<strong>加速在现有功能上排查修复车型不适配 Bug</strong>（请在备注中留下识别码与诉求）；部分车型若受<strong>硬件物理隔离或原厂协议限制确实不支持</strong>，客观上无法实现修复，敬请车友理解。
              </p>
            </div>
          </div>
        </div>
      </div>
      <div class="shrink-0 flex items-center justify-end">
        <button
          @click="closeSuccess"
          class="h-[54px] px-10 rounded-2xl bg-car-solid text-white font-black text-[16.5px] cursor-pointer hover:opacity-90 shadow-md whitespace-nowrap"
        >{{ page === 'upload' ? `我已知晓并关闭（${closeCountdown}s 后自动关闭）` : '我已知晓并关闭' }}</button>
      </div>
    </div>
  </ModalWrapper>
</template>

<script setup>
import { ref, computed, watch, nextTick, onUnmounted } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import rewardQrImg from '../../assets/img_reward_code.webp';
import { store, bridge, closeModal, showToast, openModal } from '../../store';
import { addLogUploadListener, installLogUploadDispatch } from '../../utils/logUploadDispatch';

/* ================= 页签与页面切换 ================= */
const tab = ref('realtime');       // realtime | trips
const page = ref('list');          // list | zip | upload | code

function switchTab(next) {
  if (zip.active || up.phase === 'uploading') return;
  tab.value = next;
  if (next === 'realtime') {
    stopTripsPolling();
    startPolling();
  } else if (next === 'wake') {
    stopPolling();
    stopTripsPolling();
    refreshWakes();
  } else {
    stopPolling();
    refreshTrips();
    startTripsPolling();
  }
}

function backToList() {
  if (zip.active || up.phase === 'uploading') return;
  page.value = 'list';
  zip.result = null;
  up.phase = '';
  refreshTrips();
}

function closeAll() {
  stopPolling();
  stopTripsPolling();
  stopCloseCountdown();
  closeModal('log');
}

/* ================= 实时日志（只读） ================= */
const logContent = ref('正在加载运行日志...');
const logContainer = ref(null);
const autoScroll = ref(true);
let pollTimer = null;
let openDeferTimer = null;

function fetchLogs(isManual = false) {
  try {
    const logs = bridge.call('getRecentLogs', 300);
    let next = '';
    if (logs && logs.trim()) {
      const lines = logs.trim().split('\n');
      lines.reverse();
      next = lines.join('\n');
    } else {
      next = '[系统启动 · 暂未产生异常日志]\n$ 服务正常常驻中...';
    }
    if (next !== logContent.value) {
      logContent.value = next;
    }
  } catch (e) {
    logContent.value = '读取日志失败: ' + e;
  }

  if (autoScroll.value || isManual) {
    nextTick(() => {
      if (logContainer.value) {
        logContainer.value.scrollTop = 0;
      }
    });
  }
}

function startPolling() {
  stopPolling();
  // 先让画面出来，重活延后一拍（同步 bridge.call 会卡住弹窗首帧）
  openDeferTimer = setTimeout(() => {
    openDeferTimer = null;
    checkWifiState();
    fetchLogs();
  }, 80);
  pollTimer = setInterval(() => {
    fetchLogs();
  }, 3000);
}

function stopPolling() {
  if (openDeferTimer) {
    clearTimeout(openDeferTimer);
    openDeferTimer = null;
  }
  if (pollTimer) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

function toggleAutoScroll() {
  autoScroll.value = !autoScroll.value;
  if (autoScroll.value) {
    nextTick(() => {
      if (logContainer.value) {
        logContainer.value.scrollTop = 0;
      }
    });
    showToast('最新日志自动置顶已开启');
  } else {
    showToast('最新日志自动置顶已暂停');
  }
}

const isWifiOn = ref(false);

function checkWifiState() {
  try {
    const res = bridge.call('isWifiEnabled');
    if (res !== undefined && res !== null) {
      isWifiOn.value = (res === true || res === 'true');
      return;
    }
    const raw = bridge.call('getConnectivityStatus');
    if (raw) {
      const data = typeof raw === 'string' ? JSON.parse(raw) : raw;
      if (data && data.wifi_enabled !== undefined) {
        isWifiOn.value = !!data.wifi_enabled;
      }
    }
  } catch (e) {}
}

function toggleWifiState() {
  const target = !isWifiOn.value;
  try {
    bridge.call('toggleWifi', target);
    isWifiOn.value = target;
    setTimeout(checkWifiState, 600);
    setTimeout(checkWifiState, 1500);
  } catch (e) {
    showToast('切换 Wi-Fi 失败: ' + e);
  }
}

/* ================= 行程日志列表 ================= */
const trips = ref([]);
const loadingTrips = ref(false);
const enabled = ref(false);
const recording = ref(false);
const ignited = ref(false);
const cutMode = ref('door');
const toggling = ref(false);
const freeText = ref('');

/** 两列按「左列一竖排 1~5、右列 6~10」排（列优先）：竖着扫一列就是时间从新到旧，不跳号。
 *  先填满左列 5 个再排右列；趟数不足 5 时全部留在左列，右边空着——
 *  以前按「对半分」切（half=ceil(n/2)），7 趟会变成左 4 右 3，左列还没排到底右边就起来了。
 *  注意：两列必须各自一个竖排容器（模板里左右两个 div），不能只靠给同一个 grid 排顺序——
 *  趟数不足 5 时 grid 会把第 2 条自动换到右列，变成「左一右二」。 */
const TRIPS_PER_COLUMN = 5;
const gridTrips = computed(() => {
  const list = trips.value || [];
  const left = list.slice(0, TRIPS_PER_COLUMN).map((t, i) => ({ t, no: i + 1 }));
  const right = list.slice(TRIPS_PER_COLUMN).map((t, i) => ({ t, no: TRIPS_PER_COLUMN + i + 1 }));
  return [left, right];
});

const tripStateText = computed(() => {
  if (enabled.value && recording.value) {
    if (!ignited.value) return '正在记这一趟：点着火之后才算正式开始';
    return cutMode.value === 'engine'
      ? '正在记这一趟：挂 P 挡熄火就算记完，再点火另起一趟'
      : '正在记这一趟：熄火后开主驾门就算记完，中途熄火（加油、等人）再点火还接在这一趟里';
  }
  if (enabled.value) return '已经打开：下一趟上车解锁就开始记';
  if (recording.value) return '已经关掉：这一趟还会记完，下一趟起不再记';
  return '关着：不记、不占地方。打开后下一趟上车解锁开始记';
});

function parse(raw, fallback) {
  try {
    const v = JSON.parse(raw || 'null');
    return v === null ? fallback : v;
  } catch (e) {
    return fallback;
  }
}

function loadTripState() {
  try {
    const st = parse(bridge.call('getTripLogEnabled'), {});
    enabled.value = !!st.enabled;
    recording.value = !!st.recording;
    ignited.value = !!st.ignited;
    cutMode.value = st.cutMode === 'engine' ? 'engine' : 'door';
  } catch (e) {}
}

/** 拉一次行程列表。silent=true 给定时刷新用：不闪「正在读取行程…」、失败也不弹提示，
 *  免得每 3 秒把列表刷成加载中、或者网络抖动时刷屏报错。 */
function refreshTrips(silent = false) {
  if (!silent) loadingTrips.value = true;
  loadTripState();
  try {
    trips.value = parse(bridge.call('listTripLogs'), []);
  } catch (e) {
    if (!silent) {
      trips.value = [];
      showToast('没读到行程列表，再试一次', 'error');
    }
  } finally {
    if (!silent) loadingTrips.value = false;
  }
  try {
    const fs = parse(bridge.call('getTripFreeSpace'), {});
    freeText.value = fs.freeText || '';
  } catch (e) {
    if (!silent) freeText.value = '';
  }
}

/* 行车日志页自动刷新：页面开着就每 3 秒拉一次，时间/大小/剩余空间自己跟着变，
   不用再靠切页签回来才刷新。只在列表页、且没在打包/上传/清空时拉。 */
const TRIPS_POLL_MS = 3000;
let tripsTimer = null;

function tripsPollingAllowed() {
  return !!store.modals.log && tab.value === 'trips' && page.value === 'list'
    && !zip.active && !up.phase && !clearing.value;
}

function startTripsPolling() {
  stopTripsPolling();
  tripsTimer = setInterval(() => {
    if (tripsPollingAllowed()) refreshTrips(true);
  }, TRIPS_POLL_MS);
}

function stopTripsPolling() {
  if (tripsTimer) {
    clearInterval(tripsTimer);
    tripsTimer = null;
  }
}

function toggleEnabled() {
  if (toggling.value) return;
  toggling.value = true;
  try {
    const st = parse(bridge.call('setTripLogEnabled', !enabled.value), {});
    enabled.value = !!st.enabled;
    recording.value = !!st.recording;
    ignited.value = !!st.ignited;
    showToast(st.toast || (enabled.value ? '行程日志已打开' : '行程日志已关闭'), enabled.value ? 'success' : 'info');
  } catch (e) {
    showToast('开关没拨成功，再试一次', 'error');
  } finally {
    toggling.value = false;
    refreshTrips();
  }
}

/** 切「一趟怎么算完」：开主驾门（默认）｜发动机熄火。 */
function setCutMode(mode) {
  if (toggling.value || cutMode.value === mode) return;
  toggling.value = true;
  try {
    const st = parse(bridge.call('setTripLogCutMode', mode), {});
    cutMode.value = st.cutMode === 'engine' ? 'engine' : 'door';
    showToast(st.toast || (cutMode.value === 'engine' ? '已改成按发动机熄火切分' : '已改成按开主驾门切分'), 'success');
  } catch (e) {
    showToast('选项没切成功，再试一次', 'error');
  } finally {
    toggling.value = false;
    refreshTrips();
  }
}

/** 带圈数字：1~20 用 ①~⑳，再多退回 (n) —— 行程列表最多 10 个槽位 + 已打包的压缩包。 */
function circledNo(n) {
  return n >= 1 && n <= 20 ? String.fromCharCode(0x2460 + n - 1) : `(${n})`;
}

function timeRange(t) {
  const start = (t.startTime || '').slice(5, 16);
  const end = (t.endTime || '').slice(5, 16);
  if (end) return `${start} → ${end.slice(6)}`;
  if (t.zipped) return start;
  return t.running ? `${start} →` : start;
}

function stateClass(t) {
  if (t.running) return 'bg-car-accent-bg border-car-accent text-car-accent';
  if (t.uploaded) return 'bg-emerald-500/15 border-emerald-500/50 text-emerald-400';
  return 'bg-car-item border-car-border text-car-sub';
}

function hasZip(t) {
  return !!(t.zipExists || t.snapshotZipPath);
}
// 行内按钮按状态只给一条正路：没打包 → 打包并上传（+只打包）；已打包没上传 → 上传；已上传 → 只留「识别码」。
// 只有传的是「进行中快照」时，才继续给「打包并上传」补一份完整版。
function showZipAndUpload(t) {
  if (t.zipped) return false;
  if (t.uploaded) return !!t.uploadedSnapshot;
  return !hasZip(t);
}
function showZipOnly(t) {
  return !t.zipped && !t.uploaded && !hasZip(t);
}
function showUpload(t) {
  return !t.zipped && !t.uploaded && hasZip(t);
}

function zipTargetOf(t) {
  if (t.zipExists) {
    return { path: t.zipPath, name: t.zipName, sizeText: t.zipSizeText || t.sizeText };
  }
  return { path: t.snapshotZipPath, name: t.snapshotZipName, sizeText: t.snapshotZipSizeText || t.sizeText };
}

function askDelete(t) {
  if (t.running) return;
  openModal('confirm', {
    title: t.zipped ? '删除这个压缩包' : '删除这一趟的日志',
    desc: t.zipped
      ? `会把 ${t.startTime || t.name} 这一趟的压缩包删掉（云端已经传过的那份不受影响），删了找不回来。`
      : `会把 ${t.startTime || t.name} 这一趟的日志和对应的压缩包全删掉，删了找不回来。`,
    tip: t.zipped ? '云端留 30 天，识别码还在的话不用留本地。' : '想留底就先点「打包」，打包完再删。',
    isDanger: true,
    confirmText: '确认删除',
    onConfirm: () => {
      let res = { success: false, message: '没删掉' };
      try {
        res = parse(bridge.call('deleteTripLog', t.name), { success: false, message: '没删掉' });
      } catch (e) {}
      showToast(res.success ? '✓ 已经删掉这一趟' : ('❌ ' + (res.message || '没删掉')));
      refreshTrips();
    }
  });
}

/* 一键清空：调试时不用一条条删（正在记的这一趟后端会留着） */
const clearing = ref(false);
function askClearAll() {
  if (clearing.value) return;
  const rows = trips.value || [];
  if (!rows.length) {
    showToast('列表本来就是空的');
    return;
  }
  openModal('confirm', {
    title: '一键清空所有行程',
    desc: `会把车机上这 ${rows.length} 条行程日志一起删掉，打包好的压缩包也一起删，删了找不回来。`,
    tip: '正在记的这一趟不动。云端已经传过的那份不受影响，识别码还在的话能再下载。',
    isDanger: true,
    confirmText: '确认清空',
    onConfirm: () => {
      clearing.value = true;
      let res = { success: false, message: '没清掉' };
      try {
        res = parse(bridge.call('clearTripLogs'), { success: false, message: '没清掉' });
      } catch (e) {}
      clearing.value = false;
      showToast(res.success ? ('✓ ' + (res.message || '已经清空')) : ('❌ ' + (res.message || '没清掉')));
      refreshTrips();
    }
  });
}

/* ================= 唤醒日志（钥匙叫醒的每一次） ================= */
const wakes = ref([]);
const loadingWakes = ref(false);
/** 唤醒表固定看最近 7 天，不做天数切换（列表可以上下拖） */
const WAKE_DAYS = 7;

/** 最近一次「没上车」的唤醒：打包并上传就拍它 */
const lastWake = computed(() => (wakes.value || []).find((w) => w.result === 0) || null);

function refreshWakes() {
  loadingWakes.value = true;
  loadTripState();
  try {
    const res = parse(bridge.call('listWakeLogs', WAKE_DAYS), {});
    wakes.value = Array.isArray(res.items) ? res.items : [];
  } catch (e) {
    wakes.value = [];
    showToast('没读到唤醒记录，再试一次', 'error');
  } finally {
    loadingWakes.value = false;
  }
}

/** 结束时刻只取「时:分:秒」：月日跟开始时间在同一行已经有了，不重复写 */
function endShort(w) {
  const t = w && w.endTime ? String(w.endTime) : '';
  return t.length >= 8 ? t.slice(-8) : t;
}

/** 「1 分 48 秒」这种口语写法，8 秒以下直接给秒数 */
function durText(ms) {
  const total = Math.max(0, Math.round((ms || 0) / 1000));
  if (total < 60) return `${total} 秒`;
  const m = Math.floor(total / 60);
  const s = total % 60;
  if (m < 60) return s ? `${m} 分 ${s} 秒` : `${m} 分`;
  const h = Math.floor(m / 60);
  return `${h} 小时 ${m % 60} 分`;
}

/** 三种结果用主题自带的状态色（白天变深、夜里变亮），一处都不写死 */
function wakeColor(result) {
  if (result === 2) return 'var(--status-ok-fg)';
  if (result === 1) return 'var(--status-warn-fg)';
  return 'var(--text-sub)';
}

function wakeText(result) {
  if (result === 2) return '上车 · 已点火';
  if (result === 1) return '上车 · 用车机（未点火）';
  return '没上车（无人操作）';
}

/** 只清这张表，日志目录一个都不动 */
const clearingWakes = ref(false);
function askClearWakes() {
  if (clearingWakes.value) return;
  if (!wakes.value.length) {
    showToast('这张表本来就是空的');
    return;
  }
  openModal('confirm', {
    title: '一键清空唤醒记录',
    desc: `会把这张表里的 ${wakes.value.length} 条唤醒记录清掉，日志目录不动，删了找不回来。`,
    tip: '行程日志与已打包的压缩包都不受影响。',
    isDanger: true,
    confirmText: '确认清空',
    onConfirm: () => {
      clearingWakes.value = true;
      let res = { success: false, message: '没清掉' };
      try {
        res = parse(bridge.call('clearWakeLogs'), { success: false, message: '没清掉' });
      } catch (e) {}
      clearingWakes.value = false;
      showToast(res.success ? ('✓ ' + (res.message || '已经清空')) : ('❌ ' + (res.message || '没清掉')));
      refreshWakes();
    }
  });
}

/** 打包并上传最近一次迎宾（纯唤醒）那一趟：打完自动接着上传 */
function packLastWake() {
  const w = lastWake.value;
  if (!w) {
    showToast('这几天没有纯唤醒的记录，没东西可打包');
    return;
  }
  pendingAutoUpload.value = true;
  zip.value = {
    active: true, percent: 0,
    msg: '马上开始打包，打完自动上传',
    targetName: w.dir || '', targetStart: w.startTime || '', targetRunning: false, result: null
  };
  page.value = 'zip';
  try {
    const res = parse(bridge.call('zipLastWake'), {});
    if (res && res.started === false) {
      pendingAutoUpload.value = false;
      zip.value.active = false;
      zip.value.result = { success: false, message: res.message || '打包没启动起来' };
      showToast('❌ ' + (res.message || '打包没启动起来'), 'error');
    }
  } catch (e) {
    pendingAutoUpload.value = false;
    zip.value.active = false;
    zip.value.result = { success: false, message: '打包没起来：' + e };
    showToast('打包没起来', 'error');
  }
}

/* ================= 打包 ================= */
const zip = ref({ active: false, percent: 0, msg: '', targetName: '', targetStart: '', targetRunning: false, result: null });
const zipTitle = computed(() => {
  const z = zip.value;
  if (!z.targetStart) return '打包行程日志';
  return `${z.targetRunning ? '打包当前进度' : '打包完整行程'} · ${z.targetStart}`;
});

// 打包并上传：一次点完，打完自动接着上传，中途只给进度
const pendingAutoUpload = ref(false);

function askZipAndUpload(t) {
  pendingAutoUpload.value = true;
  askZip(t);
}

function askZip(t) {
  const running = !!t.running;
  zip.value = { active: true, percent: 0, msg: pendingAutoUpload.value ? '马上开始打包，打完自动上传' : '马上开始打包', targetName: t.name, targetStart: t.startTime || t.name, targetRunning: running, result: null };
  page.value = 'zip';
  try {
    bridge.call('zipTripLog', t.name);
  } catch (e) {
    zip.value.active = false;
    zip.value.result = { success: false, message: '打包没起来：' + e };
    pendingAutoUpload.value = false;
  }
}

function cancelZip() {
  try {
    bridge.call('cancelTripZip');
  } catch (e) {}
}

window.onTripZipProgress = (percent, message) => {
  if (page.value !== 'zip') return;
  zip.value.active = true;
  zip.value.percent = Math.min(100, Math.max(0, percent || 0));
  if (message) zip.value.msg = message;
};

window.onTripZipFinished = (res) => {
  const auto = pendingAutoUpload.value;
  pendingAutoUpload.value = false;
  zip.value.active = false;
  zip.value.percent = res && res.success ? 100 : 0;
  zip.value.result = res || { success: false, message: '打包失败' };
  if (!(res && res.success)) {
    if (page.value !== 'zip') page.value = 'zip';
    showToast('❌ ' + ((res && res.message) || '打包失败'), 'error');
    refreshTrips();
    return;
  }
  refreshTrips();
  refreshWakes();
  if (auto) {
    // 打完直接进上传，不再问第二遍
    startUpload({ path: zip.value.result.file, name: zip.value.result.fileName, sizeText: zip.value.result.sizeText || '' }, `${zip.value.targetStart} 这一趟`);
    confirmUpload();
  }
};

function openQr() {
  openModal('qrCode');
}

function uploadZipResult() {
  const r = zip.value.result;
  if (!r || !r.success) return;
  startUpload({ path: r.file, name: r.fileName, sizeText: r.sizeText || '' }, `${zip.value.targetStart} 这一趟`);
}

/* ================= 上传 ================= */
const up = ref({ phase: '', percent: 0, step: '', kb: '', err: '' });
const pending = ref({ path: '', name: '', sizeText: '', title: '' });
const successInfo = ref({ code: '', vin6: '', title: '', sizeText: '' });
const closeCountdown = ref(20);
let closeTimer = null;
let localCode = '';
let uploadOwned = false;

const showSuccess = computed(() =>
  (page.value === 'upload' && up.value.phase === 'success') || page.value === 'code'
);

function askUpload(t) {
  const z = zipTargetOf(t);
  if (!z.path) return;
  startUpload(z, `${t.startTime || t.name} 这一趟`);
}

function startUpload(target, title) {
  pending.value = { path: target.path, name: target.name, sizeText: target.sizeText || '', title: title || '' };
  up.value = { phase: 'confirm', percent: 0, step: '', kb: '', err: '' };
  page.value = 'upload';
}

function confirmUpload() {
  up.value.phase = 'uploading';
  up.value.percent = 0;
  up.value.step = '正在建立云端安全通道...';
  up.value.kb = '准备连接...';
  localCode = String(Math.floor(100000 + Math.random() * 900000));
  uploadOwned = true;
  try {
    bridge.call('uploadDiagnosticLog', pending.value.path, localCode);
  } catch (e) {
    uploadOwned = false;
    up.value.phase = 'error';
    up.value.err = '上传日志失败: ' + e;
  }
}

function retryUpload() {
  confirmUpload();
}

function cancelUpload() {
  uploadOwned = false;
  up.value.phase = '';
  page.value = 'list';
  showToast('已中断上传：压缩包还在车机 Download 里，随时可以再传');
  refreshTrips();
}

addLogUploadListener({
  onProgress: (percent, upKb, totKb, text) => {
    if (!uploadOwned || up.value.phase !== 'uploading') return;
    up.value.percent = Math.min(100, Math.max(0, percent));
    if (totKb > 0) up.value.kb = `${upKb} KB / ${totKb} KB`;
    if (text) up.value.step = text;
  },
  onFinished: (res) => {
    if (!uploadOwned) return;
    uploadOwned = false;
    if (res && res.success) {
      const code = res.code || localCode;
      successInfo.value = {
        code,
        vin6: res.vin6 || '',
        title: pending.value.title,
        sizeText: pending.value.sizeText
      };
      up.value.phase = 'success';
      startCloseCountdown();
      refreshTrips();
    } else {
      up.value.phase = 'error';
      up.value.err = (res && res.message) || '上传遇到未知错误，请检查车机网络连接';
    }
  }
});
installLogUploadDispatch();

function startCloseCountdown() {
  stopCloseCountdown();
  closeCountdown.value = 20;
  closeTimer = setInterval(() => {
    if (closeCountdown.value > 1) {
      closeCountdown.value--;
    } else {
      stopCloseCountdown();
      closeSuccess();
    }
  }, 1000);
}

function stopCloseCountdown() {
  if (closeTimer) {
    clearInterval(closeTimer);
    closeTimer = null;
  }
}

function closeSuccess() {
  stopCloseCountdown();
  if (page.value === 'code') {
    page.value = 'list';
    refreshTrips();
    return;
  }
  up.value.phase = '';
  page.value = 'list';
  refreshTrips();
}

function viewCode(t) {
  successInfo.value = { code: t.code, vin6: '', title: t.startTime || t.name, sizeText: t.zipSizeText || t.sizeText || '' };
  page.value = 'code';
}

/* ================= 弹窗开关 ================= */
watch(() => store.modals.log, (v) => {
  if (!v) {
    stopPolling();
    stopTripsPolling();
    stopCloseCountdown();
    return;
  }
  stopTripsPolling();
  tab.value = v === 'trips' ? 'trips' : (v === 'wake' ? 'wake' : 'realtime');
  page.value = 'list';
  zip.value.result = null;
  up.value.phase = '';
  if (tab.value === 'realtime') {
    startPolling();
  } else if (tab.value === 'wake') {
    refreshWakes();
  } else {
    refreshTrips();
    startTripsPolling();
  }
});

onUnmounted(() => {
  stopCloseCountdown();
  stopPolling();
  stopTripsPolling();
});
</script>