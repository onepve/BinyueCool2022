<template>
  <ModalWrapper 
    :show="store.modals.log" 
    title="运行记录与问题排查"
    :badge="autoScroll ? '● 最新置顶轮转 (1.5s)' : '○ 自动置顶已暂停'"
    maxWidthClass="max-w-[1080px]"
    maxHeightClass="h-[88vh]"
    bodyClass="p-4 flex flex-col h-full overflow-hidden"
    :body-scroll="false"
    @close="closeModal('log')"
  >
    <!-- Wi-Fi 开关挪到标题栏右侧（徽标左边那块空位）：它只是排查时才用的辅助开关，
         原来塞在底部操作栏里，Wi-Fi 一开启文字变长，就把右边的「行程」「关闭」挤成竖排两个字。 -->
    <template #header-actions>
      <button
        @click="toggleWifiState"
        class="h-[56px] px-5 rounded-2xl border-2 font-black text-[16px] cursor-pointer flex items-center shadow-sm"
        :class="isWifiOn
          ? 'bg-emerald-500/15 border-emerald-500/60 text-emerald-400'
          : 'bg-car-item border-car-border text-car-sub hover:text-car-text'"
        :title="isWifiOn ? 'Wi-Fi 开启中 (手机可扫码连车机下载日志；排查时可点击关闭以防日志污染)' : '点击开启车机 Wi-Fi (便于手机连接车机局域网下载日志)'"
      >
        <span class="mr-1.5">{{ isWifiOn ? '📶' : '📵' }}</span>
        <span class="whitespace-nowrap">{{ isWifiOn ? 'Wi-Fi: 已开启' : '打开 Wi-Fi' }}</span>
      </button>
    </template>
    <div class="flex flex-col space-y-3 flex-1 min-h-0">
      <!-- 【单滚动条铁律 v1.8.33.15】
           旧版这里会冒出两条并排的竖滚动槽：外层弹窗正文自己 overflow-y-auto（内容 653px、
           可视 475px，超了 178px）+ 内层日志屏 h-[480px] 自己再来一条，两条挨在一起非常脏。
           现在：外层改为「不滚、只让位」（bodyClass 传 h-full overflow-hidden），
           高度全部交给日志屏 flex-1 吃掉、只留它一条滚动条，屏幕右下角永远只有一道槽。 -->
      <!-- 模块日志开关：用户可独立控制高频模块写入，默认全关以避免日志风暴卡死界面 -->
      <div class="bg-car-item border border-car-border rounded-xl p-3 shadow-sm shrink-0">
        <div class="text-[13.5px] text-car-sub font-bold mb-2 flex items-center justify-between">
          <span>9 个分类的日志采集开关（默认全关，「电源与系统」常驻不可关）</span>
          <div class="flex items-center space-x-2">
            <button
              @click="setAllModules(false)"
 class="text-[12px] px-2.5 py-1 rounded-md bg-car-card border border-car-border text-car-sub hover:text-car-text font-bold cursor-pointer"
            >
              一键全关
            </button>
            <button
              @click="setAllModules(true)"
 class="text-[12px] px-2.5 py-1 rounded-md bg-car-card border border-car-border text-car-sub hover:text-car-text font-bold cursor-pointer"
            >
              一键全开
            </button>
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

      <!-- 核心日志控制台输出屏 (独立平滑滚动，全量接入当前主题系统，消除生硬底色) -->
      <pre 
        ref="logContainer"
 class="flex-1 min-h-0 overflow-y-auto rounded-2xl p-5 font-mono text-[14.5px] font-semibold leading-[1.75] select-text whitespace-pre-wrap shadow-inner "
        :class="[
          store.isNight 
            ? 'bg-car-card border-2 border-car-border text-car-text'
            : 'bg-car-item border-2 border-car-border text-car-text shadow-sm'
        ]"
      >{{ logContent || '暂无日志记录...' }}</pre>

      <!-- 全量脱敏日志导出实时进度胶囊 -->
      <div 
        v-if="isExporting || exportFinished" 
 class="mt-3 p-3.5 bg-car-item border rounded-2xl shadow-sm"
        :class="exportFinished ? 'border-emerald-500' : 'border-car-accent'"
      >
        <div class="flex items-center justify-between text-[14px] font-bold mb-2">
          <span class="flex items-center" :class="exportFinished ? 'text-emerald-400' : 'text-car-accent'">
            <StatusDot v-if="isExporting" class="mr-2.5" size="sm" color="accent" :glow="false" pulse />
            <span v-else class="mr-2">✓</span>
            {{ exportStepText }}
          </span>
          <span class="font-mono font-black" :class="exportFinished ? 'text-emerald-400' : 'text-car-text'">
            {{ exportPercent }}%
          </span>
        </div>
        <div class="w-full h-3 bg-car-card rounded-full overflow-hidden p-0.5 border border-car-border">
          <div 
            class="h-full rounded-full transition-all duration-300 ease-out"
            :style="{
              width: exportPercent + '%',
              backgroundColor: exportFinished ? 'var(--status-ok)' : 'var(--accent-gold)',
              boxShadow: exportFinished ? '0 0 10px var(--status-ok)' : '0 0 10px var(--status-warn)'
            }"
          ></div>
        </div>
        <div v-if="exportFinished && exportFileName" class="mt-2 text-[12.5px] text-car-sub font-mono flex items-center justify-between">
          <span>存储路径: /sdcard/Download/{{ exportFileName }} ({{ exportSizeStr }})</span>
          <span class="text-emerald-400 font-bold">已覆盖唯一样本 · 5重深度脱敏</span>
        </div>
      </div>
    </div>

    <!-- 诊断日志上传确认与结果弹窗 (全量接入车机主题系统，使用 ModalWrapper 标准高实底与主题色) -->
    <ModalWrapper
      :show="showUploadModal"
      title="诊断日志已准备就绪"
      :badge="uploadStatus === 'success' ? '上传成功' : (uploadStatus === 'uploading' ? '正在上传' : (isPausedCountdown ? '自动上传已暂停' : `仅保留30天 · ${uploadCountdown}s后自动上传`))"
      maxWidthClass="max-w-[1100px]"
      zIndexClass="z-[9999]"
      :showCloseButton="true"
      :closeOnBackdrop="uploadStatus !== 'uploading'"
      @close="cancelUpload"
    >
      <!-- 阶段 1：确认与安全说明（左右两列排开，单页尽收眼底） -->
      <div 
        v-if="uploadStatus === 'confirm'" 
        class="flex flex-col space-y-3.5 py-1"
        @click="pauseCountdown"
      >
        <div class="flex items-center justify-between bg-car-item rounded-2xl px-5 py-2.5 border border-car-border text-[13.5px] font-bold font-mono text-car-text">
          <div class="flex items-center space-x-4">
            <span class="text-car-sub">车型平台：<strong class="text-car-accent">{{ logMeta.modelCode || '车辆信息读取中' }}（{{ logMeta.chip || '主机代号未识别' }}）</strong></span>
            <span class="text-car-sub">大小：<strong class="text-car-accent">{{ logMeta.sizeStr || exportSizeStr || '约 500 KB' }}</strong></span>
            <span class="text-car-sub">抓取时间：<strong class="text-car-accent">{{ logMeta.capturedTime || '刚刚抓取' }}</strong></span>
          </div>
          <div class="flex items-center space-x-3">
            <span v-if="logMeta.isUploaded" class="text-[12px] font-bold text-emerald-400 bg-emerald-500/15 px-3 py-1 rounded-full border border-emerald-500/30 flex items-center space-x-1">
              <span>✓ 本日志已上传 (识别码: {{ logMeta.uploadedCode }})</span>
            </span>
            <span v-else class="text-[12px] font-bold text-amber-400 bg-amber-500/15 px-3 py-1 rounded-full border border-amber-500/30">
              ● 待上传云端
            </span>
            <span v-if="isPausedCountdown" class="text-[12px] font-normal text-amber-500 bg-amber-500/15 px-2.5 py-0.5 rounded-full border border-amber-500/30">
              已暂停自动上传
            </span>
          </div>
        </div>

        <!-- 已上传友好提示横幅，避免重复上传 -->
        <div v-if="logMeta.isUploaded" class="px-4 py-2.5 rounded-2xl bg-emerald-500/10 border border-emerald-500/30 text-emerald-400 text-[13px] font-bold flex items-center justify-between">
          <div class="flex items-center space-x-2">
            <span>✓</span>
            <span>该份日志已成功上传至云端（车机识别码: <strong class="underline">{{ logMeta.uploadedCode }}</strong>），作者可直接调阅分析，无需重复上传。</span>
          </div>
          <span class="text-[12px] text-car-sub">如遇新问题请重新点击下方抓取</span>
        </div>

        <!-- 左右并列 2 列栅格，全一屏完整展示杜绝滚动 -->
        <div class="grid grid-cols-2 gap-3.5 text-[13px] leading-relaxed select-none">
          <!-- 左列 1：排查提示 -->
          <div class="p-3.5 rounded-2xl border border-amber-500/40 bg-amber-500/10 text-amber-500 dk-amber-300 flex flex-col justify-between">
            <div>
              <div class="font-black text-[14.5px] mb-1 flex items-center">
                <span class="mr-1.5">💡</span>【排查提示：先复现，再抓取】
              </div>
              <p class="text-[12.5px] leading-relaxed">
                如果某个功能异常（如方控不灵、倒车没反应），请务必先将异常操作真实按一遍，确保车机已经记录下当时的按键与信号，这样开发者才能帮您对症下药排查！
              </p>
            </div>
          </div>

          <!-- 右列 1：隐私安全承诺 -->
          <div class="p-3.5 rounded-2xl border border-emerald-500/40 bg-emerald-500/10 text-emerald-600 dk-emerald-300 flex flex-col justify-between">
            <div>
              <div class="font-black text-[14.5px] mb-1 flex items-center">
                <span class="mr-1.5" style="color: var(--text-main);">🛡️</span>【隐私安全承诺：不取任何车主个人信息】
              </div>
              <p class="text-[12.5px] leading-relaxed">
                本工具箱在本地已完成 5 重脱敏过滤，日志中：<br>
                • 自动抹除手机号、导航历史记录、家庭/公司等真实位置与轨迹；<br>
                • 隐藏完整车架号（仅留末尾6位用于区分不同车辆，绝不关联个人身份）；<br>
                • 仅记录按键键码、挡位与车身信号，纯用于技术排查，绝无泄露风险。
              </p>
            </div>
          </div>

          <!-- 左列 2：存放规则 -->
          <div class="p-3.5 rounded-2xl border border-sky-500/40 bg-sky-500/10 text-sky-600 dk-sky-300 flex flex-col justify-between">
            <div>
              <div class="font-black text-[14.5px] mb-1 flex items-center">
                <span class="mr-1.5">⏳</span>【存放规则：30天自动销毁 · 支持自主查阅】
              </div>
              <p class="text-[12.5px] leading-relaxed">
                • 日志已由车机完成脱敏，加密存储至云端，满 30 天后全自动彻底物理销毁；<br>
                • 车主可在手机或电脑浏览器访问 <strong class="text-sky-400 font-mono">log.onepve.com</strong>，输入车架后6位或随机码随时自主查阅与下载。
              </p>
            </div>
          </div>

          <!-- 右列 2：适配须知 -->
          <div class="p-3.5 rounded-2xl border border-car-border bg-car-item text-car-sub flex flex-col justify-between">
            <div>
              <div class="font-bold text-[14px] mb-1 flex items-center text-car-text">
                <span class="mr-1.5">📢</span>【适配须知：部分车型可能存在物理限制】
              </div>
              <p class="text-[12.5px] leading-relaxed">
                因不同车型的硬件总线和原厂安全协议各不相同，部分功能若受硬件物理隔离，助手可能确实无法实现修复或兼容，敬请各位车友理解。
              </p>
            </div>
          </div>
        </div>
      </div>

      <!-- 阶段 2：上传中 (清晰步骤与流式进度条 + 可随时中断的关闭按钮) -->
      <div v-else-if="uploadStatus === 'uploading'" class="py-8 flex flex-col items-center justify-center text-center space-y-5 select-none w-full max-w-[500px] mx-auto">
        <div class="w-14 h-14 border-4 border-car-accent border-t-car-accent rounded-full animate-spin"></div>
        <div class="space-y-1">
          <div class="text-[20px] font-black text-car-text">正在安全传输至云端...</div>
          <div class="text-[14px] text-car-sub font-mono font-medium">{{ uploadStepText }}</div>
        </div>

        <!-- 动态流式进度条 -->
        <div class="w-full bg-car-item border border-car-border rounded-full h-4 overflow-hidden p-0.5 shadow-inner">
          <div 
            class="bg-gradient-to-r from-sky-500 to-car-accent h-full rounded-full transition-all duration-200 ease-out"
            :style="{ width: `${uploadPercent}%` }"
          ></div>
        </div>
        <div class="flex items-center justify-between w-full text-[13px] font-mono font-bold text-car-sub px-1">
          <span>{{ uploadedKbStr || '准备建立连接...' }}</span>
          <span class="text-car-accent font-black">{{ uploadPercent }}%</span>
        </div>

        <!-- 取消/中断上传按钮 -->
        <button
          @click="promptCancelUpload"
 class="mt-2 px-6 min-h-[50px] h-[50px] rounded-xl bg-car-item border-2 border-car-border hover:border-red-500/50 text-car-sub hover:text-red-400 font-black text-[14px] cursor-pointer flex items-center justify-center space-x-2"
        >
          <span>中断上传并暂存车机</span>
        </button>
      </div>

      <!-- 阶段 3：上传成功，展示云端生成的车机日志识别码与新车型适配赞赏支持 -->
      <div v-else-if="uploadStatus === 'success'" class="py-3 flex flex-col items-center select-none w-full">
        <!-- 左右两列排开：左侧日志识别码与指引，右侧赞赏码与车型适配支持 -->
        <div class="grid grid-cols-2 gap-4 w-full">
          <!-- 左列：识别码与联系指引 -->
          <div class="flex flex-col justify-between p-5 rounded-2xl bg-car-item border border-emerald-500/40">
            <div>
              <div class="flex items-center space-x-2 mb-2">
                <span class="w-7 h-7 rounded-full bg-emerald-500/20 text-emerald-400 flex items-center justify-center text-[16px] font-black">✓</span>
                <span class="text-[17px] font-black text-car-text">日志已安全送达云端</span>
              </div>
              <div class="text-[12.5px] text-car-sub mb-3">
                车型平台: <strong class="text-car-accent font-mono">{{ logMeta.modelCode }}</strong> · 30天全自动彻底物理销毁
              </div>

              <div class="p-4 rounded-xl bg-car-card border border-car-border text-center mb-3">
                <div class="text-[12px] font-bold text-car-sub uppercase tracking-wider mb-0.5">专属车机日志识别码</div>
                <div class="text-[34px] font-mono font-black text-emerald-400 tracking-[0.18em]">
                  {{ extractedCode }}
                </div>
                <div class="text-[12px] text-car-sub mt-2 pt-2 border-t border-car-border">
                  车架后6位: <strong class="text-car-text font-mono tracking-[0.1em]">{{ logMeta.vinLast6 }}</strong>
                  <span class="mx-1 text-car-border">·</span>
                  自助下载: <strong class="text-sky-400 font-mono">log.onepve.com</strong>
                </div>
              </div>

              <div class="space-y-1.5 text-[12.5px] text-car-sub leading-relaxed">
                <p>• <strong>如何排查</strong>：请记下识别码 <strong class="text-emerald-400">{{ extractedCode }}</strong> 与车架后6位 <strong class="text-car-text">{{ logMeta.vinLast6 }}</strong>，联系作者并详细描述您的故障现象。</p>
                <p>• <strong>自助查阅</strong>：手机/电脑浏览器打开 <strong class="text-sky-400">log.onepve.com</strong>，输入车架后6位即可查看和下载您上传过的全部日志。</p>
                <p>• <strong>静默机制</strong>：未联系作者说明具体诉求的日志将静止留存，30天后自动焚毁。</p>
              </div>
            </div>

            <div class="text-[12px] text-car-sub mt-3 pt-2.5 border-t border-car-border">
              车友交流 QQ 群：<span class="font-mono text-car-text font-bold">564654011</span>
            </div>
          </div>

          <!-- 右列：微信赞赏码与车型适配加速支持 -->
          <div class="flex flex-col items-center justify-between p-4 rounded-2xl bg-car-item border border-car-border">
            <div class="w-full flex items-center justify-between mb-2 px-1">
              <span class="text-[15px] font-black text-car-text flex items-center">
                <span class="mr-1.5 text-amber-400">☕</span> 赞赏支持与排错加速
              </span>
              <span class="text-[11.5px] text-amber-500 bg-amber-500/15 px-2 py-0.5 rounded-full border border-amber-500/30 font-bold">
                赞赏备注需求
              </span>
            </div>

            <!-- 微信赞赏二维码 -->
            <div class="p-2.5 bg-[var(--bg-modal)] rounded-xl shadow-md my-1">
              <img 
                :src="rewardQrImg" 
                alt="微信赞赏码" 
                class="w-36 h-36 object-contain rounded-lg block"
              />
            </div>

            <div class="w-full text-center space-y-1 mt-2">
              <div class="text-[12.5px] font-bold text-car-accent">
                微信扫码赞赏 · 备注您的识别码与车型
              </div>
              <p class="text-[11.5px] text-car-sub leading-normal px-2">
                可扫码赞赏作者以<strong>加速在现有功能上排查修复车型不适配 Bug</strong>（请在备注中留下识别码与诉求）；同时说明：部分车型若受<strong>硬件物理隔离或原厂协议限制确实不支持</strong>，则客观上无法实现修复，敬请车友理解。
              </p>
            </div>
          </div>
        </div>
      </div>

      <!-- 阶段 4：上传失败 -->
      <div v-else-if="uploadStatus === 'error'" class="py-6 flex flex-col items-center text-center">
        <div class="w-16 h-16 rounded-full bg-rose-500/20 text-rose-400 flex items-center justify-center text-3xl font-black mb-3">
          ✕
        </div>
        <h3 class="text-[20px] font-black text-car-text mb-2">上传暂时受阻</h3>
        <p class="text-[14px] text-rose-400 mb-2 max-w-[500px]">{{ uploadErrorMsg }}</p>
      </div>

      <!-- 底部操作按钮插槽 (全量继承主题样式与基线) -->
      <template #footer>
        <template v-if="uploadStatus === 'confirm'">
          <!-- 【2026-12-09 车主实测反馈修正】两个按钮左右对调：
               原顺序是「放弃上传」在左、「立即上传」在右，但车主开车时只有左手边够得着，
               左手边放的是「放弃」——正在上传日志时被左手误触就白抓了。
               现改为「立即上传」靠左（左手顺手点的主操作），「放弃上传」靠右（远离左手、防误触）。 -->
          <div class="flex items-center justify-between w-full">
            <button 
              @click="confirmUpload"
 class="min-h-[54px] px-8 rounded-2xl bg-car-accent hover:opacity-90 text-white font-black text-[16.5px] cursor-pointer shadow-lg flex items-center space-x-2"
            >
              <span>{{ logMeta.isUploaded ? '重新上传该日志' : '立即上传并获取识别码' }}</span>
              <span v-if="!isPausedCountdown" class="px-2 py-0.5 rounded-full text-[13px] font-mono" style="background-color: rgba(255, 255, 255, 0.2);">
                {{ uploadCountdown }}s
              </span>
            </button>

            <button 
              @click="cancelUpload"
class="min-h-[54px] px-6 rounded-2xl bg-car-item border-2 border-car-border hover:border-car-border-light text-car-sub hover:text-car-text font-black text-[16px] cursor-pointer shadow-sm flex items-center"
            >
              <span>放弃上传</span>
            </button>
          </div>
        </template>

        <template v-else-if="uploadStatus === 'success'">
          <div class="flex items-center justify-end w-full">
            <button 
              @click="closeUploadModal"
              class="min-h-[54px] px-10 rounded-2xl bg-car-accent text-white font-black text-[16.5px] cursor-pointer hover:opacity-90 shadow-md whitespace-nowrap"
            >
              我已知晓并关闭（{{ closeCountdown }}s 后自动关闭）
            </button>
          </div>
        </template>

        <template v-else-if="uploadStatus === 'error'">
          <div class="flex items-center justify-end space-x-4 w-full">
            <button 
              @click="closeUploadModal"
              class="min-h-[54px] px-6 rounded-2xl bg-car-item border-2 border-car-border text-car-sub font-black text-[15.5px] cursor-pointer hover:border-car-border-light"
            >
              关闭
            </button>
            <button 
              @click="confirmUpload"
              class="min-h-[54px] px-8 rounded-2xl bg-car-accent text-white font-black text-[16px] cursor-pointer"
            >
              重试上传
            </button>
          </div>
        </template>
      </template>
    </ModalWrapper>

    <!-- 底部固定常驻操作栏 (shrink-0 物理吸底，绝不随内容滚动丢失) -->
    <template #footer>
      <div class="flex items-center justify-between w-full">
        <div class="flex items-center space-x-3 shrink-0">
          <!-- active-state:button 「最新置顶」是开/关状态开关，不是多选一选项卡：
               同屏只有它一个，整圈醒目才对；改左侧条会看不出是开还是关。 -->
          <button 
            @click="toggleAutoScroll"
            :class="[
 'min-h-[50px] px-5 rounded-xl border-2 font-black text-[15.5px] cursor-pointer shadow-sm flex items-center',
              autoScroll 
                ? 'bg-car-item border-car-accent text-car-accent' 
                : 'bg-car-card border-car-border text-car-sub hover:text-car-text'
            ]"
          >
            <span class="mr-1.5">{{ autoScroll ? '●' : '○' }}</span>
            {{ autoScroll ? '最新置顶: 开启' : '最新置顶: 暂停' }}
          </button>
          <!-- active-state:button 导出是动作按钮（可点 / 导出中禁用），不是选项卡：
               两个分支都是主题色整圈，只是禁用时降透明度，属于按钮状态。 -->
          <button 
            @click="exportFullLogs"
            :disabled="isExporting"
 class="min-h-[50px] px-5 rounded-xl border-2 font-black text-[15.5px] flex items-center shadow-sm"
            :class="[
              isExporting 
                ? 'bg-car-item border-car-accent text-car-accent opacity-80 cursor-wait' 
                : 'bg-car-item border-car-accent text-car-accent hover:border-car-accent cursor-pointer'
            ]"
          >
            <span>{{ isExporting ? `正在打包 (${exportPercent}%)` : '抓取全量诊断日志 (ZIP)' }}</span>
          </button>
          <button 
            v-if="logMeta.path || exportFileName"
            @click="openUploadConfirm"
            :disabled="isExporting"
 class="min-h-[50px] px-5 rounded-xl border-2 font-black text-[15.5px] shadow-sm flex items-center space-x-1.5"
            :class="isExporting
              ? 'bg-car-item border-car-border text-car-sub opacity-60 cursor-not-allowed'
              : (logMeta.isUploaded 
                ? 'bg-emerald-500/15 border-emerald-500/50 text-emerald-400 hover:text-emerald-300 cursor-pointer' 
                : 'bg-car-accent-bg border-car-accent text-car-accent hover:opacity-90 cursor-pointer')"
          >
            <span>{{ isExporting ? '☁️ 抓取中，暂不可上传' : (logMeta.isUploaded ? '☁️ 日志已上传' : '☁️ 一键上传分析') }}</span>
          </button>
          <button 
            @click="clearLogs"
 class="min-h-[50px] px-5 rounded-xl bg-car-item border-2 border-car-border hover:border-rose-500/40 text-car-text hover:text-rose-400 font-black text-[15.5px] cursor-pointer shadow-sm flex items-center"
          >
            清空
          </button>
        </div>

        <div class="flex items-center space-x-4">
          <button
            @click="openModal('tripLog')"
            title="按趟查看完整长日志（打包带走 / 删除整趟）"
            class="min-h-[50px] px-6 bg-car-item border-2 border-car-border text-car-text font-black text-[16.5px] rounded-xl cursor-pointer hover:border-car-border-light shadow-sm whitespace-nowrap"
          >
            行程
          </button>
        </div>
      </div>
    </template>
  </ModalWrapper>
</template>

<script setup>
import { ref, watch, nextTick, onUnmounted } from 'vue';
import ModalWrapper from './ModalWrapper.vue';
import rewardQrImg from '../../assets/img_reward_code.webp';
import StatusDot from '../StatusDot.vue';
import { store, bridge, closeModal, showToast, openModal } from '../../store';
import { addLogUploadListener, installLogUploadDispatch } from '../../utils/logUploadDispatch';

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
// 开机自检基线分类：常驻开启，不可关闭（否则开机记录丢失，问题无法排查）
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
    if (item.locked) return;   // 常驻基线不参与批量开关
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
      // 倒序排列：最新产生的日志行始终置顶显示在最上方第一行
      const lines = logs.trim().split('\n');
      lines.reverse();
      next = lines.join('\n');
    } else {
      next = '[系统启动 · 暂未产生异常日志]\n$ 服务正常常驻中...';
    }
    // 性能铁律：日志内容未变化时坚决不写回响应式数据，避免 1.5 秒一次无意义重排
    if (next !== logContent.value) {
      logContent.value = next;
    }
  } catch (e) {
    logContent.value = '读取日志失败: ' + e;
  }

  if (autoScroll.value || isManual) {
    nextTick(() => {
      if (logContainer.value) {
        logContainer.value.scrollTop = 0; // 始终保持顶部查看最新日志
      }
    });
  }
}

function startPolling() {
  stopPolling();
  // 车机铁律：bridge.call 是同步的 @JavascriptInterface，JS 线程会被它整段阻塞。
  // 打开瞬间同步连读（模块开关 + WiFi + 诊断包元数据 + 300 行日志）会让弹窗卡半秒才出来，
  // 实测 1.0.17 出现 426ms / 首帧 513ms。所以这里先让画面出来，重活延后一拍，
  // 做法与二维码、应用选择三个弹窗的延后扫描一致。轮询间隔不变（3 秒）。
  openDeferTimer = setTimeout(() => {
    openDeferTimer = null;
    loadModuleSwitches();
    checkWifiState();
    checkExistingLog();
    fetchLogs();
  }, 80);
  pollTimer = setInterval(() => {
    fetchLogs();
  }, 3000); // 车机铁律：日志读取要走 JSBridge 同步读文件，1.5 秒一次在弱机上会持续抢主线程；
            // 3 秒一次体感无差（日志本来就是刷屏慢投递），主线程压力直接减半。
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

const isExporting = ref(false);
const exportPercent = ref(0);
const exportStepText = ref('');
const exportFinished = ref(false);
const exportFileName = ref('');
const exportSizeStr = ref('');

// 云端免密上传与 20s 倒计时相关状态
const logMeta = ref({
  chip: '',
  modelCode: '',
  vinLast6: '000000',
  path: '',
  filename: '',
  sizeStr: '',
  capturedTime: '',
  isUploaded: false,
  uploadedCode: ''
});

function syncUploadedState(filename, capturedTime) {
  if (!filename) return;
  try {
    const raw = localStorage.getItem('geely_log_upload_history');
    if (raw) {
      const history = JSON.parse(raw);
      if (history && history[filename]) {
        const item = history[filename];
        if (!capturedTime || item.capturedTime === capturedTime) {
          logMeta.value.isUploaded = true;
          logMeta.value.uploadedCode = item.code || '';
          return;
        }
      }
    }
  } catch (e) {}
  logMeta.value.isUploaded = false;
  logMeta.value.uploadedCode = '';
}

function recordUploadedState(filename, capturedTime, code) {
  if (!filename) return;
  try {
    let history = {};
    const raw = localStorage.getItem('geely_log_upload_history');
    if (raw) {
      history = JSON.parse(raw) || {};
    }
    history[filename] = {
      capturedTime: capturedTime || '',
      code: code || '',
      time: Date.now()
    };
    localStorage.setItem('geely_log_upload_history', JSON.stringify(history));
  } catch (e) {}
}

function checkExistingLog() {
  try {
    const raw = bridge.call('getDiagnosticLogMetadata');
    if (raw) {
      const res = typeof raw === 'string' ? JSON.parse(raw) : raw;
      if (res && res.exists && res.path) {
        logMeta.value.chip = res.chip || '';
        logMeta.value.modelCode = res.modelCode || '';
        logMeta.value.vinLast6 = res.vinLast6 || '000000';
        logMeta.value.path = res.path;
        logMeta.value.filename = res.filename || '';
        logMeta.value.sizeStr = res.sizeStr || '';
        logMeta.value.capturedTime = res.capturedTime || '';
        exportFileName.value = res.filename || '';
        exportSizeStr.value = res.sizeStr || '';
        syncUploadedState(res.filename, res.capturedTime);
      }
    }
  } catch (e) {}
}
const showUploadModal = ref(false);
const uploadStatus = ref('confirm'); // 'confirm' | 'uploading' | 'success' | 'error'
const uploadCountdown = ref(20);
const isPausedCountdown = ref(false);
let countdownTimer = null;
const closeCountdown = ref(20);
let closeCountdownTimer = null;
const extractedCode = ref('');
const localUploadCode = ref('');
const uploadErrorMsg = ref('');
const uploadPercent = ref(0);
const uploadStepText = ref('正在准备连接云端...');
const uploadedKbStr = ref('');

function startCountdown() {
  stopCountdown();
  uploadCountdown.value = 20;
  isPausedCountdown.value = false;
  countdownTimer = setInterval(() => {
    if (uploadCountdown.value > 1) {
      uploadCountdown.value--;
    } else {
      // 【2026-12-18 车主定】倒计时归零是「自动上传」，不是「放弃上传」：
      // 抓取诊断日志后 20 秒没人动，就自动把已脱敏的日志传到云端并出识别码；
      // 真要不上传，点「放弃上传」或关掉弹窗即可。
      stopCountdown();
      if (!logMeta.value.isUploaded) confirmUpload();
    }
  }, 1000);
}

function pauseCountdown() {
  if (!isPausedCountdown.value && countdownTimer) {
    stopCountdown();
    isPausedCountdown.value = true;
    showToast('💡 已暂停自动上传，您可以从容查阅说明');
  }
}

function stopCountdown() {
  if (countdownTimer) {
    clearInterval(countdownTimer);
    countdownTimer = null;
  }
}

// 【2026-12-21 车主定】上传成功后「我已知晓并关闭」也倒计时 20 秒自动关闭，不用人守着点
function startCloseCountdown() {
  stopCloseCountdown();
  closeCountdown.value = 20;
  closeCountdownTimer = setInterval(() => {
    if (closeCountdown.value > 1) {
      closeCountdown.value--;
    } else {
      stopCloseCountdown();
      closeUploadModal();
    }
  }, 1000);
}

function stopCloseCountdown() {
  if (closeCountdownTimer) {
    clearInterval(closeCountdownTimer);
    closeCountdownTimer = null;
  }
}

function openUploadConfirm() {
  uploadStatus.value = 'confirm';
  showUploadModal.value = true;
  startCountdown();
}

function promptCancelUpload() {
  if (confirm('正在安全传输至云端，是否确认中断上传？\n（日志已安全保存在车机内部存储，您可以随时再次发起上传）')) {
    cancelUpload();
  }
}

function cancelUpload() {
  stopCountdown();
  stopCloseCountdown();
  showUploadModal.value = false;
  isPausedCountdown.value = false;
  showToast('已放弃上传：日志已保存在车机，可随时再次发起上传');
}

function closeUploadModal() {
  stopCountdown();
  stopCloseCountdown();
  showUploadModal.value = false;
  uploadStatus.value = 'confirm';
  isPausedCountdown.value = false;
}

function confirmUpload() {
  stopCountdown();
  logUploadOwned = true;
  uploadStatus.value = 'uploading';
  uploadPercent.value = 0;
  uploadStepText.value = '正在建立云端安全通道...';
  uploadedKbStr.value = '准备连接...';
  // 本地先行生成 6 位随机识别码：即使弱网回执超时，车机屏幕也能立刻展示双码
  localUploadCode.value = String(Math.floor(100000 + Math.random() * 900000));
  extractedCode.value = localUploadCode.value;
  const targetPath = logMeta.value.path || ('/sdcard/Download/' + (exportFileName.value || 'Geely_Log.zip'));
  try {
    bridge.call('uploadDiagnosticLog', targetPath, localUploadCode.value);
  } catch (e) {
    uploadStatus.value = 'error';
    uploadErrorMsg.value = '上传日志失败: ' + e;
  }
}

// 接收底层上传流式进度
// 【2026-12-21】上传回调统一由 logUploadDispatch 分发（行程日志弹窗也要用同一套回调），
// 这里只处理「本界面发起的那次上传」，别把行程压缩包的上传进度当成诊断日志的。
let logUploadOwned = false;
addLogUploadListener({
  onProgress: (percent, upKb, totKb, text) => {
    if (!logUploadOwned) return;
    uploadStatus.value = 'uploading';
    uploadPercent.value = Math.min(100, Math.max(0, percent));
    if (totKb > 0) {
      uploadedKbStr.value = `${upKb} KB / ${totKb} KB`;
    }
    if (text) {
      uploadStepText.value = text;
    }
  },
  onFinished: (res) => {
    if (!logUploadOwned) return;
    logUploadOwned = false;
    if (res && res.success) {
      uploadStatus.value = 'success';
      extractedCode.value = res.code || localUploadCode.value || '88888888';
      logMeta.value.isUploaded = true;
      logMeta.value.uploadedCode = extractedCode.value;
      logMeta.value.vinLast6 = res.vin6 || logMeta.value.vinLast6 || '000000';
      recordUploadedState(logMeta.value.filename, logMeta.value.capturedTime, extractedCode.value);
      startCloseCountdown();
    } else {
      uploadStatus.value = 'error';
      uploadErrorMsg.value = (res && res.message) || '上传遇到未知错误，请检查车机网络连接';
    }
  }
});
installLogUploadDispatch();

function exportFullLogs() {
  if (isExporting.value) return;
  isExporting.value = true;
  exportPercent.value = 5;
  exportStepText.value = '正在准备全量采集与脱敏环境...';
  exportFinished.value = false;
  exportFileName.value = '';
  exportSizeStr.value = '';
  // 抓取一发起就作废旧包的上传状态：此刻车机里正在生成新包，旧包的「已上传」标签
  // 与新包毫无关系，继续显示会误导车主以为新日志已经传过（上传按钮同步置灰禁止点击）。
  logMeta.value.isUploaded = false;
  logMeta.value.uploadedCode = '';
  try {
    bridge.call('dumpFullSystemLogcat');
  } catch (e) {
    showToast('发起全量日志采集失败: ' + e);
    isExporting.value = false;
    checkExistingLog(); // 采集没起来就把上一份包的「已上传」状态还原，别让车主失去上传入口
  }
}

// 接收全局进度与完成回调
window.onLogDumpProgress = (percent, message) => {
  isExporting.value = true;
  exportPercent.value = percent;
  exportStepText.value = message;
};

window.onLogcatDumpFinished = (res) => {
  isExporting.value = false;
  exportFinished.value = true;
  exportPercent.value = 100;
  if (res && res.success) {
    exportFileName.value = res.filename || 'Geely_Log.zip';
    exportSizeStr.value = res.sizeStr || '';
    exportStepText.value = '✓ ' + (res.message || '全量脱敏日志打包完成');
    
    // 更新元数据
    const capturedTime = res.capturedTime || new Date().toLocaleString();
    logMeta.value = {
      chip: res.chip || '',
      modelCode: res.modelCode || '',
      vinLast6: res.vinLast6 || '000000',
      path: res.path || ('/sdcard/Download/' + exportFileName.value),
      filename: exportFileName.value,
      sizeStr: exportSizeStr.value,
      capturedTime: capturedTime,
      isUploaded: false,
      uploadedCode: ''
    };
    syncUploadedState(exportFileName.value, capturedTime);

    // 延迟 400ms 弹出润色后的上传确认与 20s 倒计时弹窗
    setTimeout(() => {
      openUploadConfirm();
    }, 400);
  } else {
    exportStepText.value = '❌ ' + ((res && res.message) || '日志打包失败');
  }
  setTimeout(() => {
    exportFinished.value = false;
  }, 6000);
};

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

watch(() => store.modals.log, (show) => {
  if (show) {
    // WiFi 状态已在 startPolling 的延后批次里读，这里不再单独读一遍（原来一次打开读两遍）
    startPolling();
  } else {
    stopPolling();
  }
});

onUnmounted(() => {
  stopCloseCountdown();
  stopPolling();
  stopCountdown();
});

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
</script>
