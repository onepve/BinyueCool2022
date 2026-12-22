<template>
  <ModalWrapper
    :show="store.modals.log"
    title="运行日志"
    :badge="badgeText"
    maxWidthClass="max-w-[1080px]"
    maxHeightClass="h-[88vh]"
    bodyClass="p-4 flex flex-col h-full overflow-hidden"
    :body-scroll="false"
    @close="closeAll"
  >
    <!-- Wi-Fi 开关只在「实时日志」页显示（打包/上传行程不需要它） -->
    <template #header-actions>
      <button
        v-if="tab === 'realtime' && page === 'list'"
        @click="toggleWifiState"
        class="h-[56px] px-5 rounded-2xl border-2 font-black text-[16px] cursor-pointer flex items-center shadow-sm"
        :class="isWifiOn
          ? 'bg-emerald-500/15 border-emerald-500/60 text-emerald-400'
          : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
        :title="isWifiOn ? 'Wi-Fi 开启中（手机可扫码连车机取走日志）' : '点击开启车机 Wi-Fi（便于手机连接车机局域网取走日志）'"
      >
        <span class="mr-1.5">{{ isWifiOn ? '📶' : '📵' }}</span>
        <span class="whitespace-nowrap">{{ isWifiOn ? 'Wi-Fi: 已开启' : '打开 Wi-Fi' }}</span>
      </button>
    </template>

    <!-- 页签行：一个弹窗两个页签，不叠第二层弹窗 -->
    <div v-if="page === 'list'" class="flex items-center justify-between shrink-0 mb-3">
      <div class="flex items-center space-x-3">
        <button
          @click="switchTab('realtime')"
          class="min-h-[50px] px-6 rounded-xl border-2 font-black text-[16px] cursor-pointer shadow-sm whitespace-nowrap"
          :class="tab === 'realtime'
            ? 'bg-car-accent-bg border-transparent text-car-accent'
            : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
        >实时日志</button>
        <button
          @click="switchTab('trips')"
          class="min-h-[50px] px-6 rounded-xl border-2 font-black text-[16px] cursor-pointer shadow-sm whitespace-nowrap"
          :class="tab === 'trips'
            ? 'bg-car-accent-bg border-transparent text-car-accent'
            : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
        >行程日志</button>
      </div>
      <button
        v-if="tab === 'trips'"
        @click="refreshTrips"
        :disabled="loadingTrips || zip.active || up.phase === 'uploading'"
        class="min-h-[50px] px-6 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[15.5px] cursor-pointer shadow-sm whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
      >刷新</button>
    </div>

    <!-- ========== 页签 1：实时日志（只读，看当前在做什么） ========== -->
    <div v-if="tab === 'realtime' && page === 'list'" class="flex flex-col space-y-3 flex-1 min-h-0">
      <div class="bg-car-item border border-car-border rounded-xl p-3 shadow-sm shrink-0">
        <div class="text-[13.5px] text-car-sub font-bold mb-2 flex items-center justify-between">
          <span>9 个分类的日志采集开关（「电源与系统」常驻不可关）</span>
          <div class="flex items-center space-x-2">
            <button
              @click="setAllModules(false)"
              class="text-[12px] px-2.5 py-1 rounded-md bg-car-card border border-car-border text-car-sub hover:text-car-text font-bold cursor-pointer"
            >一键全关</button>
            <button
              @click="setAllModules(true)"
              class="text-[12px] px-2.5 py-1 rounded-md bg-car-card border border-car-border text-car-sub hover:text-car-text font-bold cursor-pointer"
            >一键全开</button>
          </div>
        </div>
        <div class="flex flex-wrap -mb-2">
          <button
            v-for="item in moduleSwitches"
            :key="item.key"
            @click="toggleModule(item.key)"
            :disabled="item.locked"
            :title="item.locked ? '开机自检记录，常驻开启，不可关闭' : ''"
            :class="[
              'mr-2 mb-2 px-3 py-1.5 rounded-lg border-2 text-[13px] font-black',
              item.locked ? 'cursor-not-allowed opacity-90' : 'cursor-pointer',
              item.enabled
                ? 'bg-emerald-500/15 border-emerald-500/60 text-emerald-400'
                : 'bg-car-card border-car-border text-car-sub hover:border-car-border-light'
            ]"
          >
            {{ item.enabled ? '●' : '○' }} {{ item.label }}{{ item.locked ? ' ·常驻' : '' }}
          </button>
        </div>
      </div>

      <pre
        ref="logContainer"
        class="flex-1 min-h-0 overflow-y-auto rounded-2xl p-5 font-mono text-[14.5px] font-semibold leading-[1.75] select-text whitespace-pre-wrap shadow-inner"
        :class="[
          store.isNight
            ? 'bg-car-card border-2 border-car-border text-car-text'
            : 'bg-car-item border-2 border-car-border text-car-text shadow-sm'
        ]"
      >{{ logContent || '暂无日志记录...' }}</pre>

      <div class="shrink-0 text-[13px] text-car-sub font-bold leading-snug">
        这里只是看看车机现在在做什么（只读，不占存储）。行程日志会自动完整留档，打包上传前自动抹掉通讯录、手机号、车架号这些私人信息。
      </div>
    </div>

    <!-- ========== 页签 2：行程日志 ========== -->
    <div v-else-if="tab === 'trips' && page === 'list'" class="flex flex-col flex-1 min-h-0 space-y-3">
      <div class="flex items-center justify-between bg-car-item border-2 border-car-border rounded-xl px-5 py-3 shrink-0">
        <div class="flex items-center space-x-4 min-w-0">
          <span class="text-[17px] font-black text-car-text shrink-0">记录行程日志</span>
          <span class="text-[13.5px] text-car-sub font-bold truncate">{{ tripStateText }}</span>
        </div>
        <button
          @click="toggleEnabled"
          :disabled="toggling"
          class="min-h-[50px] px-6 rounded-xl border-2 font-black text-[15.5px] shadow-sm shrink-0 ml-4 cursor-pointer whitespace-nowrap"
          :class="enabled
            ? 'bg-emerald-500/15 border-emerald-500/60 text-emerald-400'
            : 'bg-car-card border-car-border text-car-sub hover:border-car-border-light'"
        >{{ enabled ? '● 已打开' : '○ 已关闭' }}</button>
      </div>

      <div v-if="loadingTrips" class="py-8 text-center text-[16.5px] font-black text-car-sub">正在读取行程…</div>

      <div v-else-if="trips.length === 0" class="py-8 text-center text-[16.5px] font-black text-car-sub">
        {{ enabled ? '还没有记过。下一趟上车解锁就会开始记。' : '现在是关着的，所以没有记录。' }}
      </div>

      <div v-else class="flex-1 min-h-0 overflow-y-auto pr-1">
        <div class="grid grid-cols-2 gap-3">
          <div
            v-for="t in trips"
            :key="t.name"
            class="bg-car-card border-2 border-car-border rounded-xl px-4 py-3 flex items-center justify-between"
          >
            <div class="flex flex-col space-y-1 min-w-0">
              <div class="flex items-center space-x-2">
                <span class="text-[16px] font-black text-car-text whitespace-nowrap">{{ timeRange(t) }}</span>
                <span class="text-[12px] px-2 py-0.5 rounded-full border font-black whitespace-nowrap" :class="stateClass(t)">{{ t.stateText }}</span>
              </div>
              <div class="text-[13px] text-car-sub font-bold truncate">
                <template v-if="t.zipped">压缩包 {{ t.zipSizeText || t.sizeText }}</template>
                <template v-else>
                  {{ t.durationText }} · {{ t.sizeText }}
                  <span v-if="t.zipExists" class="text-emerald-400"> · 已打包好</span>
                  <span v-else-if="t.snapshotZipPath" class="text-emerald-400"> · 已有当前快照</span>
                </template>
              </div>
              <div v-if="t.uploaded && t.code" class="text-[12.5px] text-emerald-400 font-black truncate">
                已上传云端 · 识别码 {{ t.code }}
              </div>
            </div>

            <div class="flex items-center space-x-2 shrink-0 ml-3">
              <button
                v-if="!t.zipped && !(t.zipExists && !t.running)"
                @click="askZip(t)"
                :disabled="zip.active || up.phase === 'uploading'"
                class="min-h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap"
                :class="(zip.active || up.phase === 'uploading')
                  ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                  : 'bg-car-item border-car-border text-car-accent cursor-pointer'"
              >{{ t.running ? '打包当前' : '打包' }}</button>
              <button
                v-if="hasZip(t)"
                @click="askUpload(t)"
                :disabled="!!up.phase || zip.active"
                class="min-h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap"
                :class="(up.phase || zip.active)
                  ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                  : 'bg-car-item border-car-border text-car-accent cursor-pointer'"
              >上传</button>
              <button
                v-if="t.uploaded && t.code"
                @click="viewCode(t)"
                :disabled="zip.active || up.phase === 'uploading'"
                class="min-h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap bg-emerald-500/15 border-emerald-500/50 text-emerald-400 cursor-pointer"
              >识别码</button>
              <button
                @click="askDelete(t)"
                :disabled="t.running || zip.active || !!up.phase"
                class="min-h-[50px] px-4 rounded-lg border-2 font-black text-[14.5px] flex items-center shadow-sm whitespace-nowrap"
                :class="(t.running || zip.active || up.phase)
                  ? 'bg-car-item border-car-border text-car-sub opacity-50 cursor-not-allowed'
                  : 'bg-car-item border-car-border text-car-text hover:text-rose-400 hover:border-rose-500 cursor-pointer'"
              >删除</button>
            </div>
          </div>
        </div>
      </div>

      <div class="shrink-0 text-[13px] text-car-sub font-bold leading-snug">
        最多留 10 趟，满了自动回收最旧的（先回收已打包/已上传的）。
        <span class="text-car-text">可写空间 {{ freeText || '读取中' }}</span>
      </div>
    </div>

    <!-- ========== 页内整页：打包进度 / 打包结果 ========== -->
    <div v-else-if="page === 'zip'" class="flex flex-col flex-1 min-h-0 space-y-4">
      <div class="flex items-center space-x-4 shrink-0">
        <button
          @click="backToList"
          :disabled="zip.active"
          class="min-h-[50px] px-5 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[15.5px] cursor-pointer whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
        >← 返回行程列表</button>
        <span class="text-[17px] font-black text-car-text truncate">{{ zipTitle }}</span>
      </div>

      <!-- 打包中 -->
      <div v-if="zip.active" class="flex-1 flex flex-col items-center justify-center space-y-5">
        <div class="w-14 h-14 border-4 border-car-accent border-t-car-accent rounded-full animate-spin"></div>
        <div class="text-[19px] font-black text-car-text">正在打包这一趟…</div>
        <div class="text-[14px] text-car-sub font-bold">{{ zip.msg || '抹去私人信息 → 压缩 → 写入 Download' }}</div>
        <div class="w-full max-w-[560px] h-4 bg-car-item border border-car-border rounded-full overflow-hidden p-0.5">
          <div class="h-full bg-car-accent rounded-full" :style="{ width: zip.percent + '%' }"></div>
        </div>
        <div class="text-[15px] font-mono font-black text-car-accent">{{ zip.percent }}%</div>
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
      </div>

      <!-- 打包失败 -->
      <div v-else class="flex-1 flex flex-col items-center justify-center space-y-4">
        <div class="w-14 h-14 rounded-full bg-rose-500/20 text-rose-400 flex items-center justify-center text-[30px] font-black">✕</div>
        <div class="text-[19px] font-black text-car-text">这次没打成</div>
        <div class="text-[14px] text-rose-400 font-bold max-w-[560px] text-center">{{ zip.result && zip.result.message || '打包失败，原始日志还在，可以再试一次' }}</div>
      </div>
    </div>

    <!-- ========== 页内整页：上传确认 / 上传中 / 上传失败 ========== -->
    <div v-else-if="page === 'upload' && up.phase !== 'success'" class="flex flex-col flex-1 min-h-0 space-y-4">
      <div class="flex items-center space-x-4 shrink-0">
        <button
          @click="backToList"
          :disabled="up.phase === 'uploading'"
          class="min-h-[50px] px-5 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[15.5px] cursor-pointer whitespace-nowrap disabled:opacity-50 disabled:cursor-not-allowed"
        >← 返回行程列表</button>
        <span class="text-[17px] font-black text-car-text truncate">上传行程日志到云端</span>
      </div>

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
      </div>

      <!-- 失败 -->
      <div v-else class="flex-1 flex flex-col items-center justify-center space-y-3">
        <div class="w-16 h-16 rounded-full bg-rose-500/20 text-rose-400 flex items-center justify-center text-3xl font-black">✕</div>
        <div class="text-[20px] font-black text-car-text">上传暂时受阻</div>
        <div class="text-[14px] text-rose-400 font-bold max-w-[560px] text-center">{{ up.err || '上传遇到未知错误，检查下车机网络再试' }}</div>
      </div>
    </div>

    <!-- ========== 上传成功 / 查看识别码（同一块版面） ========== -->
    <div v-if="showSuccess" class="flex flex-col flex-1 min-h-0 space-y-3">
      <div class="flex items-center space-x-4 shrink-0">
        <button
          @click="closeSuccess"
          class="min-h-[50px] px-5 rounded-xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[15.5px] cursor-pointer whitespace-nowrap"
        >← 返回行程列表</button>
        <span class="text-[17px] font-black text-car-text truncate">{{ page === 'code' ? '行程日志识别码' : '行程日志已送达' }}</span>
      </div>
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
    </div>

    <!-- 底部固定操作栏：按状态换按钮，一次点击直达 -->
    <template #footer>
      <!-- 实时日志 -->
      <div v-if="page === 'list' && tab === 'realtime'" class="flex items-center justify-between w-full">
        <div class="flex items-center space-x-3 shrink-0">
          <!-- active-state:button 开关按钮：最新日志自动置顶 开/关 -->
          <button
            @click="toggleAutoScroll"
            :class="[
              'min-h-[50px] px-5 rounded-xl border-2 font-black text-[15.5px] cursor-pointer shadow-sm flex items-center whitespace-nowrap',
              autoScroll ? 'bg-car-item border-car-accent text-car-accent' : 'bg-car-card border-car-border text-car-sub hover:text-car-text'
            ]"
          >
            <span class="mr-1.5">{{ autoScroll ? '●' : '○' }}</span>
            {{ autoScroll ? '最新置顶: 开启' : '最新置顶: 暂停' }}
          </button>
          <button
            @click="clearLogs"
            class="min-h-[50px] px-5 rounded-xl bg-car-item border-2 border-car-border hover:border-rose-500/40 text-car-text hover:text-rose-400 font-black text-[15.5px] cursor-pointer shadow-sm flex items-center whitespace-nowrap"
          >清空</button>
        </div>
        <div class="text-[13px] text-car-sub font-bold">最新日志显示在最上面，3 秒刷新一次</div>
      </div>

      <!-- 行程列表：底部只留提示，无按钮 -->
      <div v-else-if="page === 'list' && tab === 'trips'" class="flex items-center justify-between w-full">
        <div class="text-[13px] text-car-sub font-bold">点「打包」生成压缩包放进 Download；点「上传」出 6 位识别码，云端留 30 天。</div>
        <div class="text-[13.5px] text-car-text font-black whitespace-nowrap ml-4">可写空间 {{ freeText || '读取中' }}</div>
      </div>

      <!-- 打包中 -->
      <div v-else-if="page === 'zip' && zip.active" class="flex items-center justify-end w-full">
        <button
          @click="cancelZip"
          class="min-h-[50px] px-6 rounded-xl bg-car-item border-2 border-car-border hover:border-rose-500/50 text-car-sub hover:text-rose-400 font-black text-[15px] cursor-pointer whitespace-nowrap"
        >中断打包</button>
      </div>

      <!-- 打包成功 -->
      <div v-else-if="page === 'zip' && zip.result && zip.result.success" class="flex items-center justify-between w-full">
        <button
          @click="openQr"
          class="min-h-[54px] px-6 rounded-2xl bg-car-item border-2 border-car-border text-car-text hover:border-car-border-light font-black text-[16px] cursor-pointer shadow-sm whitespace-nowrap"
        >📱 手机扫码取走</button>
        <div class="flex items-center space-x-3">
          <button
            @click="backToList"
            class="min-h-[54px] px-6 rounded-2xl bg-car-item border-2 border-car-border text-car-sub hover:text-car-text font-black text-[16px] cursor-pointer shadow-sm whitespace-nowrap"
          >先放车机里</button>
          <button
            @click="uploadZipResult"
            class="min-h-[54px] px-8 rounded-2xl bg-car-accent hover:opacity-90 text-white font-black text-[16.5px] cursor-pointer shadow-lg whitespace-nowrap"
          >立即上传到云端</button>
        </div>
      </div>

      <!-- 打包失败 -->
      <div v-else-if="page === 'zip'" class="flex items-center justify-end w-full">
        <button
          @click="backToList"
          class="min-h-[54px] px-8 rounded-2xl bg-car-accent text-white font-black text-[16px] cursor-pointer whitespace-nowrap"
        >返回行程列表</button>
      </div>

      <!-- 上传确认 -->
      <div v-else-if="page === 'upload' && up.phase === 'confirm'" class="flex items-center justify-between w-full">
        <button
          @click="confirmUpload"
          class="min-h-[54px] px-8 rounded-2xl bg-car-accent hover:opacity-90 text-white font-black text-[16.5px] cursor-pointer shadow-lg whitespace-nowrap"
        >立即上传到云端</button>
        <button
          @click="backToList"
          class="min-h-[54px] px-6 rounded-2xl bg-car-item border-2 border-car-border hover:border-car-border-light text-car-sub hover:text-car-text font-black text-[16px] cursor-pointer shadow-sm whitespace-nowrap"
        >再想想</button>
      </div>

      <!-- 上传中 -->
      <div v-else-if="page === 'upload' && up.phase === 'uploading'" class="flex items-center justify-end w-full">
        <button
          @click="cancelUpload"
          class="min-h-[50px] px-6 rounded-xl bg-car-item border-2 border-car-border hover:border-rose-500/50 text-car-sub hover:text-rose-400 font-black text-[15px] cursor-pointer whitespace-nowrap"
        >中断上传</button>
      </div>

      <!-- 上传失败 -->
      <div v-else-if="page === 'upload' && up.phase === 'error'" class="flex items-center justify-end space-x-4 w-full">
        <button
          @click="backToList"
          class="min-h-[54px] px-6 rounded-2xl bg-car-item border-2 border-car-border text-car-sub font-black text-[15.5px] cursor-pointer whitespace-nowrap"
        >关闭</button>
        <button
          @click="retryUpload"
          class="min-h-[54px] px-8 rounded-2xl bg-car-accent text-white font-black text-[16px] cursor-pointer whitespace-nowrap"
        >重试上传</button>
      </div>

      <!-- 上传成功 / 查看识别码 -->
      <div v-else-if="showSuccess" class="flex items-center justify-end w-full">
        <button
          @click="closeSuccess"
          class="min-h-[54px] px-10 rounded-2xl bg-car-accent text-white font-black text-[16.5px] cursor-pointer hover:opacity-90 shadow-md whitespace-nowrap"
        >{{ page === 'upload' ? `我已知晓并关闭（${closeCountdown}s 后自动关闭）` : '我已知晓并关闭' }}</button>
      </div>
    </template>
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
    startPolling();
  } else {
    stopPolling();
    refreshTrips();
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
  stopCloseCountdown();
  closeModal('log');
}

/* ================= 实时日志（只读） ================= */
const logContent = ref('正在加载运行日志...');
const logContainer = ref(null);
const autoScroll = ref(true);
let pollTimer = null;
let openDeferTimer = null;

const MODULE_LABELS = {
  '车身联动': '车身联动',
  '挡位与模式': '挡位与模式',
  '车门与尾门': '车门与尾门',
  '方控按键': '方控按键',
  '音频与蓝牙': '音频与蓝牙',
  '专车语音': '专车语音',
  '屏保与主题': '屏保与主题',
  '电源与系统': '电源与系统',
  '行程油耗': '行程油耗'
};
const moduleSwitches = ref([]);
const LOCKED_MODULES = ['电源与系统'];

function loadModuleSwitches() {
  try {
    const raw = bridge.call('getLogModuleSwitches');
    const obj = typeof raw === 'string' ? JSON.parse(raw) : (raw || {});
    moduleSwitches.value = Object.keys(MODULE_LABELS).map(key => ({
      key,
      label: MODULE_LABELS[key],
      enabled: LOCKED_MODULES.includes(key) ? true : !!obj[key],
      locked: LOCKED_MODULES.includes(key)
    }));
  } catch (e) {
    moduleSwitches.value = Object.keys(MODULE_LABELS).map(key => ({
      key,
      label: MODULE_LABELS[key],
      enabled: LOCKED_MODULES.includes(key),
      locked: LOCKED_MODULES.includes(key)
    }));
  }
}

function setAllModules(enabled) {
  let changed = 0;
  moduleSwitches.value.forEach(item => {
    if (item.locked) return;
    item.enabled = enabled;
    bridge.call('setLogModuleSwitch', item.key, enabled);
    changed++;
  });
  showToast(`${changed} 个分类日志已全部${enabled ? '开启' : '关闭'}（开机自检记录常驻）`);
  fetchLogs(true);
}

function toggleModule(key) {
  const item = moduleSwitches.value.find(m => m.key === key);
  if (!item) return;
  if (item.locked) {
    showToast('开机自检记录常驻开启，不可关闭');
    return;
  }
  item.enabled = !item.enabled;
  bridge.call('setLogModuleSwitch', key, item.enabled);
  showToast(`${item.label} 日志已${item.enabled ? '开启' : '关闭'}`);
  fetchLogs(true);
}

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
    loadModuleSwitches();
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

function clearLogs() {
  openModal('confirm', {
    title: '清空运行日志',
    desc: '即将清空车机内存里保留的最近日志（约 500 行），清空后不影响后续新日志写入。是否确认清空？',
    isDanger: false,
    onConfirm: () => {
      bridge.call('clearRunLog');
      logContent.value = '[日志已清空]';
      showToast('运行记录已清空');
    }
  });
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
const enabled = ref(true);
const recording = ref(false);
const ignited = ref(false);
const toggling = ref(false);
const freeText = ref('');

const badgeText = computed(() => {
  if (page.value === 'list' && tab.value === 'realtime') {
    return autoScroll.value ? '● 最新置顶轮转' : '○ 自动置顶已暂停';
  }
  if (page.value === 'list' && tab.value === 'trips') {
    return `共 ${trips.value.length} 趟`;
  }
  return '行程日志';
});

const tripStateText = computed(() => {
  if (enabled.value && recording.value) {
    return ignited.value
      ? '正在记这一趟：熄火后开主驾门就算记完，一直记到车机断电'
      : '正在记这一趟：点着火之后才算正式开始';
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
  } catch (e) {}
}

function refreshTrips() {
  loadingTrips.value = true;
  loadTripState();
  try {
    trips.value = parse(bridge.call('listTripLogs'), []);
  } catch (e) {
    trips.value = [];
    showToast('没读到行程列表，再试一次', 'error');
  } finally {
    loadingTrips.value = false;
  }
  try {
    const fs = parse(bridge.call('getTripFreeSpace'), {});
    freeText.value = fs.freeText || '';
  } catch (e) {
    freeText.value = '';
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

function timeRange(t) {
  const start = (t.startTime || '').slice(5, 16);
  const end = (t.endTime || '').slice(5, 16);
  if (end) return `${start} → ${end.slice(6)}`;
  if (t.zipped) return start;
  return t.running ? `${start} → 进行中` : start;
}

function stateClass(t) {
  if (t.running) return 'bg-car-accent-bg border-car-accent text-car-accent';
  if (t.uploaded) return 'bg-emerald-500/15 border-emerald-500/50 text-emerald-400';
  return 'bg-car-item border-car-border text-car-sub';
}

function hasZip(t) {
  return !!(t.zipExists || t.snapshotZipPath);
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

/* ================= 打包 ================= */
const zip = ref({ active: false, percent: 0, msg: '', targetName: '', targetStart: '', targetRunning: false, result: null });
const zipTitle = computed(() => {
  const z = zip.value;
  if (!z.targetStart) return '打包行程日志';
  return `${z.targetRunning ? '打包当前进度' : '打包完整行程'} · ${z.targetStart}`;
});

function askZip(t) {
  const running = !!t.running;
  const target = { name: t.name, start: t.startTime || t.name, running, sizeText: t.sizeText };
  zip.value = { active: true, percent: 0, msg: '马上开始打包', targetName: target.name, targetStart: target.start, targetRunning: running, result: null };
  page.value = 'zip';
  try {
    bridge.call('zipTripLog', t.name);
  } catch (e) {
    zip.value.active = false;
    zip.value.result = { success: false, message: '打包没起来：' + e };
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
  if (page.value !== 'zip') {
    refreshTrips();
    return;
  }
  zip.value.active = false;
  zip.value.percent = res && res.success ? 100 : 0;
  zip.value.result = res || { success: false, message: '打包失败' };
  if (!(res && res.success)) {
    showToast('❌ ' + ((res && res.message) || '打包失败'), 'error');
  }
  refreshTrips();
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
    stopCloseCountdown();
    return;
  }
  tab.value = v === 'trips' ? 'trips' : 'realtime';
  page.value = 'list';
  zip.value.result = null;
  up.value.phase = '';
  if (tab.value === 'realtime') {
    startPolling();
  } else {
    refreshTrips();
  }
});

onUnmounted(() => {
  stopCloseCountdown();
  stopPolling();
});
</script>
