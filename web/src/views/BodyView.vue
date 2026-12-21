<template>
  <div class="flex flex-col space-y-3">
    <!-- 顶部车规二级分段胶囊：一页全景掌控（按功能小类扁平拆分直达） -->
    <SubTabs :tabs="voiceTabs" v-model="activeTab" />

    <!-- Tab 1: 换挡语音 — 顶部全车语音总闸 + 1 张分组卡（卡头=换挡总开关，卡内四挡各自独立） -->
    <div v-if="mountedTabs.gear" v-show="activeTab === 'gear'" class="flex flex-col space-y-4">
      <!-- 全车语音播报总闸：唯一入口，置于 Tab1 顶部便于一键静音；
           只放 Tab1，绝不做成全 Tab 常驻（否则会把功能卡片挤到屏幕外） -->
      <div
        @click="toggleVoiceMasterSwitch"
        :class="[
 'rounded-3xl border-2 px-5 py-3 flex items-center justify-between cursor-pointer select-none active:scale-[0.995]',
          store.vehicleAuto.voice_master_switch
            ? 'bg-car-item border-car-border border-solid border-l-[5px] border-l-car-accent shadow-md'
            : 'bg-car-card border-car-border shadow-sm'
        ]"
      >
        <div class="flex items-center space-x-3 min-w-0">
          <span class="text-[20px] font-black text-car-text tracking-wide truncate">全车语音播报</span>
          <span class="text-[12.5px] px-2.5 py-1 rounded-lg font-extrabold border bg-car-card border-car-border text-car-sub shrink-0">
            总开关
          </span>
          <span class="text-[13.5px] font-bold text-car-sub truncate">
            {{ store.vehicleAuto.voice_master_switch ? '挡位 / 模式 / 车门 / 车窗 / 尾门 / 前盖 全部会播报' : '已全部静音，点此处恢复播报' }}
          </span>
        </div>
        <div class="flex items-center space-x-2.5 shrink-0">
          <span
            :class="[
              'text-[15px] font-black',
              store.vehicleAuto.voice_master_switch ? 'text-car-accent' : 'text-car-sub'
            ]"
          >
            {{ store.vehicleAuto.voice_master_switch ? '已开启' : '已静音' }}
          </span>
          <span
            :class="[
              'w-3 h-3 rounded-full',
              store.vehicleAuto.voice_master_switch ? 'bg-car-accent' : 'bg-car-sub'
            ]"
          ></span>
        </div>
      </div>

      <VoiceGroupCard
        title="换挡播报"
        tag="D / R / P / N"
        :cols="4"
        :items="gearItems"
        @masterToggle="toggleGearAll"
        @toggleItem="toggleItemByVoiceKey"
      />

      <!-- 驾驶模式紧跟换挡语音下方（v1.8.33.12 合并）：两者都是「车在动才播」的即时提示，
           合并后同一页面一眼看全，少点一次页签。互不覆盖：各自有独立闸门与独立四格。 -->
      <VoiceGroupCard
        title="驾驶模式播报"
        tag="智能 / 舒适 / 经济 / 运动"
        :cols="4"
        :items="modeItems"
        @masterToggle="toggleModeAll"
        @toggleItem="toggleItemByVoiceKey"
      />
    </div>

    <!-- Tab 2: 车门语音 — 模式卡(二选一) + 门卡 -->
    <div v-if="mountedTabs.door" v-show="activeTab === 'door'" class="flex flex-col space-y-[24px]">
      <!-- 第一层：选播报方式，二选一，不套娃 -->
      <VoiceGroupCard
        title="车门播报方式"
        compact
        :mode-pickable="true"
        :modes="doorModes"
        @pickMode="onPickDoorMode"
      />

      <!-- 第二层：极简合并 → 一张卡管全车 -->
      <VoiceGroupCard
        v-if="store.vehicleAuto.voice_door_mode_universal === true"
        title="全车车门"
        tag="任意车门"
        compact
        :cols="2"
        :items="doorUniversalItems"
        @masterToggle="toggleDoorUniversalAll"
        @toggleItem="toggleItemByVoiceKey"
      />

      <!-- 第二层：独立分门 → 一扇门一张卡，卡头=该门总开关 -->
      <div v-else class="grid grid-cols-2 gap-4 items-stretch">
        <VoiceGroupCard
          v-for="d in doorPairDefs"
          :key="d.pos"
          :title="d.title"
          :tag="d.tag"
          compact
          :cols="2"
          :items="doorItemsOf(d.pos)"
          @masterToggle="toggleDoorAll(d.pos)"
          @toggleItem="toggleItemByVoiceKey"
          />
      </div>
    </div>

    <!-- Tab 2.5: 车窗播报 —— 3 列 × 2 行六张等大卡：
         左列是组级控制（上：车窗语音播报总开关，下：全部车窗合并句），
         中列 = 主驾 / 左后，右列 = 副驾 / 右后。每张窗卡两格：打开 / 关好。 -->
    <div v-if="mountedTabs.window" v-show="activeTab === 'window'" class="grid grid-cols-3 gap-4 items-stretch">
      <!-- 车窗语音总开关：只拦车窗这一组，不回写任何子项 -->
      <div
        :class="[
          'rounded-3xl border-2 flex flex-col bg-car-card border-car-border shadow-sm',
          windowGateOn ? 'border-l-[5px] border-l-car-accent' : ''
        ]"
      >
        <div class="flex items-center justify-between px-4 py-1.5">
          <div class="flex items-center space-x-2.5 min-w-0">
            <span class="text-[20px] font-black text-car-text tracking-wide truncate">车窗语音播报</span>
            <span class="px-2.5 py-0.5 text-[12.5px] font-black rounded-full bg-car-accent-bg text-car-accent shrink-0">
              总开关
            </span>
          </div>
          <div class="flex items-center space-x-2 shrink-0">
            <span :class="['w-3 h-3 rounded-full', windowGateOn ? 'bg-car-accent' : 'bg-car-sub']"></span>
            <span :class="['text-[16px] font-black', windowGateOn ? 'text-car-text' : 'text-car-sub']">
              {{ windowGateOn ? '已开启' : '已关闭' }}
            </span>
          </div>
        </div>
        <div class="px-4 pb-1.5 flex-1 min-w-0 flex">
          <div class="rounded-2xl p-3.5 bg-car-item flex-1 min-w-0 flex flex-col justify-between">
            <div class="text-[12.5px] text-car-sub font-bold leading-snug mb-2">
              四个车窗和「全部车窗」的总闸门，关掉后车窗播报全部静音，各窗设置原样保留。
            </div>
            <div
              @click="toggleWindowGate"
              :class="[
                'h-[50px] rounded-xl flex items-center justify-center cursor-pointer select-none active:scale-[0.98] text-[16px] font-black',
                windowGateOn
                  ? 'bg-car-accent-bg text-car-accent'
                  : 'bg-car-card border border-car-border text-car-text'
              ]"
            >
              {{ windowGateOn ? '点此关闭车窗播报' : '点此打开车窗播报' }}
            </div>
          </div>
        </div>
      </div>

      <VoiceGroupCard
        v-for="w in [windowDefs[0], windowDefs[1]]"
        :key="w.pos"
        :title="w.title"
        :tag="w.tag"
        compact
        :cols="2"
        :items="windowItemsOf(w.pos)"
        @masterToggle="toggleWindowPair(w.pos)"
        @toggleItem="toggleItemByVoiceKey"
      />

      <VoiceGroupCard
        title="全部车窗"
        tag="四窗同时开关"
        compact
        :cols="2"
        :items="windowAllItems"
        @masterToggle="toggleWindowAllPair"
        @toggleItem="toggleItemByVoiceKey"
      />

      <VoiceGroupCard
        v-for="w in [windowDefs[2], windowDefs[3]]"
        :key="w.pos"
        :title="w.title"
        :tag="w.tag"
        compact
        :cols="2"
        :items="windowItemsOf(w.pos)"
        @masterToggle="toggleWindowPair(w.pos)"
        @toggleItem="toggleItemByVoiceKey"
      />
    </div>

    <!-- Tab 3: 尾门与引擎盖（v1.8.33.12 合并）——两张卡上下排列，报文观察收成引擎盖卡内小按钮 -->
    <div v-if="mountedTabs.body" v-show="activeTab === 'body'" class="flex flex-col space-y-4">
      <VoiceGroupCard
        title="电动尾门"
        tag="后备箱"
        :cols="2"
        :items="trunkItems"
        @masterToggle="toggleTrunkAll"
        @toggleItem="toggleItemByVoiceKey"
      />

      <VoiceGroupCard
        title="前引擎盖"
        tag="掀盖 / 扣盖"
        :cols="2"
        :items="hoodItems"
        @masterToggle="toggleHoodAll"
        @toggleItem="toggleItemByVoiceKey"
      >
        <!-- 报文学习观察：从独立大卡收成卡内一枚小按钮。
             它只是给开发者看的诊断入口，不该和播报开关平起平坐占一整张大卡。 -->
        <template #footer>
          <div class="flex items-center space-x-3">
            <div class="flex flex-col min-w-0">
              <span class="text-[13.5px] font-black text-car-text">报文学习观察</span>
              <span class="text-[12px] text-car-sub font-bold truncate">边开关车门 / 引擎盖 / 尾门边看实时数值，不改变车上任何设置</span>
            </div>
            <button
              type="button"
              @click.stop="openModal('frameLearning', { ts: Date.now() })"
 class="shrink-0 h-[50px] px-5 rounded-xl bg-car-item border-2 border-car-accent text-car-text font-black text-[14px] cursor-pointer active:scale-95 "
            >
              开始观察
            </button>
          </div>
        </template>
      </VoiceGroupCard>
    </div>

    <!-- Tab 4: 音乐音源优先级与回退调度 -->
    <div v-if="mountedTabs.media" v-show="activeTab === 'media'" class="flex flex-col space-y-4">
      <AudioView :active="activeTab === 'media'" />
    </div>

  </div>
</template>

<script setup>
// ============================================================================
// BodyView — 车载声音与智能播报控制中枢
// 架构全景压平：四个页签（换挡与驾驶模式 / 车门 / 尾门与引擎盖 / 音源），首屏卡片整卡即开关
// ============================================================================
import { ref, computed, onMounted, onBeforeUnmount, watch } from 'vue';
import { store, bridge, showToast, openModal } from '../store';
import SubTabs from '../components/SubTabs.vue';
import VoiceGroupCard from '../components/VoiceGroupCard.vue';
import AudioView from './AudioView.vue';
import { useConfigModal } from '../composables/useConfigModal';

const activeTab = ref('gear');
// 页签面板懒挂载 + 常驻：首次进入才创建节点，之后只切显示。
// 老车机上每次切换都整块销毁重建上百个元素，是切页签慢的头号原因。
const mountedTabs = ref({ gear: true, door: false, window: false, body: false, media: false });
watch(activeTab, (key) => { if (key) mountedTabs.value[key] = true; });
const voiceTabs = computed(() => [
  { id: 'gear', name: '换挡与驾驶模式' },
  { id: 'door', name: store.vehicleAuto.voice_door_mode_universal === true ? '车门合并播报' : '车门分门播报' },
  { id: 'window', name: '车窗' },
  { id: 'body', name: '尾门与引擎盖' },
  { id: 'media', name: '音乐音源优先级' }
]);

const { toggleSetting, setSetting, testVoice } = useConfigModal();

function onPickDoorMode(id) {
  const isUniversal = id === 'universal';
  if (store.vehicleAuto.voice_door_mode_universal === isUniversal) return;
  setDoorMode(isUniversal);
  // 两种播报方式听起来完全不同，切换后立刻各播一条代表语音，
  // 车主不用真的去开关门就能确认自己选对了。
  testVoice(isUniversal ? 'door_open' : 'door_fl');
}
function setDoorMode(isUniversal) {
  if (store.vehicleAuto.voice_door_mode_universal === isUniversal) return;
  setSetting('voice_door_mode_universal', isUniversal, isUniversal ? '车门语音已切换为: 极简合并播报' : '车门语音已切换为: 独立分门播报');
}


// 六个组闸门开关统一走 setGroupAll（换挡 / 驾驶模式 / 车门合并 / 车门分门 / 尾门 / 引擎盖），
// 只翻闸门、不回写子项。旧的实现把组内每个键逐个写成同一个值，会把车主调好的
// 「只播 D 挡、不播 N 挡」一键抹成全开/全关 —— 已随本次清理彻底移除。
function toggleVoiceMasterSwitch() {
  const next = !store.vehicleAuto.voice_master_switch;
  const ok = bridge.call('setVehicleAutomationSetting', 'voice_master_switch', next);
  if (ok !== true) {
    store.vehicleAuto.voice_master_switch = !next;
    showToast('语音播报总开关保存失败，请重试', 'error');
    return;
  }
  store.vehicleAuto.voice_master_switch = next;
  showToast(next ? '全车语音播报总开关: 已开启 (正常播报)' : '全车语音播报总开关: 已关闭 (全车静音)');
}


// ============================================================================
// v1.8.32.17 语音分组卡数据源
// 关键：voiceKey = 喂给后端 testVehicleVoice 的语音名（gear_p / door_fl …）
//       settingKey = 开关设置名（voice_enable_gear_p …）
// 上一版把 settingKey 错当 voiceKey 传，后端匹配不到就静默不播 —— 试听失效根因。
// ============================================================================

/** 语音名 → 开关设置名 的通用推断（door_open → voice_enable_door_open） */
function settingKeyOf(voiceKey) {
  return 'voice_enable_' + voiceKey;
}

/** 通用：按语音名切换独立开关 */
const VOICE_KEY_SETTING_MAP = {
  door_open: 'voice_enable_door_universal_open',
  door_close: 'voice_enable_door_universal_close'
};
function toggleItemByVoiceKey(voiceKey) {
  const key = VOICE_KEY_SETTING_MAP[voiceKey] || settingKeyOf(voiceKey);
  // 打开开关时立刻试听一遍：车主点开就是为了确认这条语音的内容和通道。
  // 保存失败会回滚并报错，此时绝不播 —— 否则车主听到声音却没开成。
  if (toggleSetting(key) && store.vehicleAuto[key]) {
    // 车窗：总开关还关着就顺手打开，否则点了开也听不到播报
    if (voiceKey.indexOf('window_') === 0) ensureWindowGateOn();
    testVoice(voiceKey);
  }
}

/**
 * 组总开关 —— 只做「拦截」，绝不改写组内每一项。
 *
 * 曾经的错误实现：把组内 N 个键逐个写成同一个值，导致车主辛苦调好的
 * 「只播 D 挡、不播 N 挡」一键变成全开/全关，设置不可挽回。
 *
 * 正确语义：组开关 = 一道闸门。开着时各子项按自己的值播报；关掉时整组静音，
 * 但每个子项记住的值原封不动，重新打开就恢复原样。
 *
 * 由于车机侧 method body 被门禁哈希锁死，无法新增后端键，这里用
 * 「组闸门键 × 子项」的与运算在前端算出生效态，闸门键单独持久化。
 */
/** 读组闸门（默认开启，绝不因为缺字段就判成关闭） */
function gateOn(gateKey) {
  const v = store.vehicleAuto[gateKey];
  return v === undefined || v === null ? true : !!v;
}

/** 子项生效态 = 组闸门 且 子项自己 */
function effOn(gateKey, itemKey) {
  return gateOn(gateKey) && !!store.vehicleAuto[itemKey];
}

/** 组总开关：只翻闸门，子项一个都不碰 */
function setGroupAll(gateKey, next) {
  const ok = bridge.call('setVehicleAutomationSetting', gateKey, next);
  if (ok !== true) {
    showToast('本组播报开关保存失败，请重试', 'error');
    return;
  }
  store.vehicleAuto[gateKey] = next;
  showToast(next ? '本组播报已恢复，各按键保持原有设置' : '本组播报已整体静音，各按键设置已保留');
}

// ---------- 换挡播报 ----------
const gearItems = computed(() => [
  { voiceKey: 'gear_p', settingKey: 'voice_enable_gear_p', label: '驻车挡 P', line: '已驻车', active: effOn('voice_gate_gear', 'voice_enable_gear_p'), rawOn: !!store.vehicleAuto.voice_enable_gear_p },
  { voiceKey: 'gear_d', settingKey: 'voice_enable_gear_d', label: '前进挡 D', line: '前进挡', active: effOn('voice_gate_gear', 'voice_enable_gear_d'), rawOn: !!store.vehicleAuto.voice_enable_gear_d },
  { voiceKey: 'gear_n', settingKey: 'voice_enable_gear_n', label: '空挡 N', line: '空挡', active: effOn('voice_gate_gear', 'voice_enable_gear_n'), rawOn: !!store.vehicleAuto.voice_enable_gear_n },
  { voiceKey: 'gear_r', settingKey: 'voice_enable_gear_r', label: '倒车挡 R', line: '倒车挡', active: effOn('voice_gate_gear', 'voice_enable_gear_r'), rawOn: !!store.vehicleAuto.voice_enable_gear_r }
]);
function toggleGearAll() { setGroupAll('voice_gate_gear', !gateOn('voice_gate_gear')); }

// ---------- 驾驶模式 ----------
const modeItems = computed(() => [
  { voiceKey: 'mode_smart', settingKey: 'voice_enable_mode_smart', label: '智能', line: '智能', active: effOn('voice_gate_mode', 'voice_enable_mode_smart'), rawOn: !!store.vehicleAuto.voice_enable_mode_smart },
  { voiceKey: 'mode_comfort', settingKey: 'voice_enable_mode_comfort', label: '舒适', line: '舒适', active: effOn('voice_gate_mode', 'voice_enable_mode_comfort'), rawOn: !!store.vehicleAuto.voice_enable_mode_comfort },
  { voiceKey: 'mode_eco', settingKey: 'voice_enable_mode_eco', label: '经济', line: '经济', active: effOn('voice_gate_mode', 'voice_enable_mode_eco'), rawOn: !!store.vehicleAuto.voice_enable_mode_eco },
  { voiceKey: 'mode_sport', settingKey: 'voice_enable_mode_sport', label: '运动', line: '运动', active: effOn('voice_gate_mode', 'voice_enable_mode_sport'), rawOn: !!store.vehicleAuto.voice_enable_mode_sport }
]);
function toggleModeAll() { setGroupAll('voice_gate_mode', !gateOn('voice_gate_mode')); }

// ---------- 车门：模式二选一 ----------
const doorModes = computed(() => [
  {
    id: 'universal',
    name: '极简合并播报',
    desc: '任意车门开关统一播报，不区分哪扇门，清爽干脆',
    active: store.vehicleAuto.voice_door_mode_universal === true
  },
  {
    id: 'separate',
    name: '独立分门播报',
    desc: '主驾、副驾、左后、右后各自识别，方位一眼对上',
    active: store.vehicleAuto.voice_door_mode_universal !== true
  }
]);

// ---------- 车门：极简合并 ----------
// 后端 DoorStateManager 极简合并实际读 voice_enable_door_universal_open / _close，
// 不是 voice_enable_door_open —— 后者改了不生效，是本次对账查出的真 bug。
const doorUniversalItems = computed(() => [
  { voiceKey: 'door_open', settingKey: 'voice_enable_door_universal_open', label: '开门播报', line: '车门已打开', active: effOn('voice_gate_door_universal', 'voice_enable_door_universal_open') },
  { voiceKey: 'door_close', settingKey: 'voice_enable_door_universal_close', label: '关门播报', line: '车门已关闭', active: effOn('voice_gate_door_universal', 'voice_enable_door_universal_close') }
]);
function toggleDoorUniversalAll() { setGroupAll('voice_gate_door_universal', !gateOn('voice_gate_door_universal')); }

// ---------- 车门：独立分门 ----------
const doorPairDefs = [
  { pos: 'fl', title: '主驾驶门', tag: '左前' },
  { pos: 'fr', title: '副驾驶门', tag: '右前' },
  { pos: 'rl', title: '左后侧门', tag: '左后' },
  { pos: 'rr', title: '右后侧门', tag: '右后' }
];
const DOOR_META = {
  fl: { openLine: '主驾车门已打开', closeLine: '主驾车门已关闭' },
  fr: { openLine: '副驾车门已打开', closeLine: '副驾车门已关闭' },
  rl: { openLine: '左后侧门已打开', closeLine: '左后侧门已关闭' },
  rr: { openLine: '右后侧门已打开', closeLine: '右后侧门已关闭' }
};
function doorItemsOf(pos) {
  const m = DOOR_META[pos];
  const ok = 'voice_enable_door_' + pos;
  const ck = ok + '_close';
  return [
    { voiceKey: 'door_' + pos, settingKey: ok, label: '开门', line: m.openLine, active: effOn('voice_gate_door_' + pos, ok) },
    { voiceKey: 'door_' + pos + '_close', settingKey: ck, label: '关门', line: m.closeLine, active: effOn('voice_gate_door_' + pos, ck) }
  ];
}
function toggleDoorAll(pos) {
  const gate = 'voice_gate_door_' + pos;
  setGroupAll(gate, !gateOn(gate));
}

// ---------- 车窗播报 ----------
// 车窗语音总开关 voice_gate_window 是唯一闸门（默认关闭，只拦截、不回写子项）。
// 四张窗卡每张两格（打开 / 关好）＝ 8 个开关；点卡头 = 该窗两格一起开 / 一起关（直接写这两个键）。
// 打开任何车窗开关时若总开关还是关的，顺手把总开关打开，免得点了没声音。
const windowDefs = [
  { pos: 'fl', title: '主驾车窗', tag: '左前' },
  { pos: 'fr', title: '副驾车窗', tag: '右前' },
  { pos: 'rl', title: '左后车窗', tag: '左后' },
  { pos: 'rr', title: '右后车窗', tag: '右后' }
];
const WINDOW_META = {
  fl: { openLine: '主驾车窗已打开', closeLine: '主驾车窗已关好' },
  fr: { openLine: '副驾车窗已打开', closeLine: '副驾车窗已关好' },
  rl: { openLine: '左后车窗已打开', closeLine: '左后车窗已关好' },
  rr: { openLine: '右后车窗已打开', closeLine: '右后车窗已关好' }
};
const windowGateOn = computed(() => store.vehicleAuto.voice_gate_window === true);
function windowItemOn(key) {
  return windowGateOn.value && !!store.vehicleAuto[key];
}
function ensureWindowGateOn() {
  if (!windowGateOn.value) setSetting('voice_gate_window', true, '车窗语音播报总开关: 已开启');
}
function toggleWindowGate() {
  const next = !windowGateOn.value;
  const ok = bridge.call('setVehicleAutomationSetting', 'voice_gate_window', next);
  if (ok !== true) {
    showToast('车窗语音总开关保存失败，请重试', 'error');
    return;
  }
  store.vehicleAuto.voice_gate_window = next;
  showToast(next ? '车窗语音播报总开关: 已开启' : '车窗语音播报总开关: 已关闭（各窗设置已保留）');
}
function windowItemsOf(pos) {
  const m = WINDOW_META[pos];
  const ok = 'voice_enable_window_' + pos;
  const ck = ok + '_close';
  return [
    { voiceKey: 'window_' + pos, settingKey: ok, label: '打开', line: m.openLine, active: windowItemOn(ok) },
    { voiceKey: 'window_' + pos + '_close', settingKey: ck, label: '关好', line: m.closeLine, active: windowItemOn(ck) }
  ];
}
function setWindowPair(keys, next) {
  for (const k of keys) {
    const ok = bridge.call('setVehicleAutomationSetting', k, next);
    if (ok === true) store.vehicleAuto[k] = next;
  }
  if (next) ensureWindowGateOn();
  showToast(next ? '这两个开关已一起打开' : '这两个开关已一起关闭');
}
function toggleWindowPair(pos) {
  const ok = 'voice_enable_window_' + pos;
  const ck = ok + '_close';
  const next = !(store.vehicleAuto[ok] && store.vehicleAuto[ck]);
  setWindowPair([ok, ck], next);
  if (next) testVoice('window_' + pos);
}
const windowAllItems = computed(() => [
  { voiceKey: 'window_all_open', settingKey: 'voice_enable_window_all_open', label: '全部打开', line: '车窗全都打开了', active: windowItemOn('voice_enable_window_all_open') },
  { voiceKey: 'window_all_close', settingKey: 'voice_enable_window_all_close', label: '全部关好', line: '车窗全都关好了', active: windowItemOn('voice_enable_window_all_close') }
]);
function toggleWindowAllPair() {
  const keys = ['voice_enable_window_all_open', 'voice_enable_window_all_close'];
  const next = !(store.vehicleAuto[keys[0]] && store.vehicleAuto[keys[1]]);
  setWindowPair(keys, next);
  if (next) testVoice('window_all_open');
}

// ---------- 电动尾门 ----------
const trunkItems = computed(() => [
  { voiceKey: 'trunk_open', settingKey: 'voice_enable_trunk_open', label: '尾门打开', line: '后备箱已打开', active: effOn('voice_gate_trunk', 'voice_enable_trunk_open'), rawOn: !!store.vehicleAuto.voice_enable_trunk_open },
  { voiceKey: 'trunk_close', settingKey: 'voice_enable_trunk_close', label: '尾门关闭', line: '后备箱已关闭', active: effOn('voice_gate_trunk', 'voice_enable_trunk_close'), rawOn: !!store.vehicleAuto.voice_enable_trunk_close }
]);
function toggleTrunkAll() { setGroupAll('voice_gate_trunk', !gateOn('voice_gate_trunk')); }

// ---------- 前引擎盖 ----------
const hoodItems = computed(() => [
  { voiceKey: 'hood_open', settingKey: 'voice_enable_hood_open', label: '引擎盖打开', line: '引擎盖已打开', active: effOn('voice_gate_hood', 'voice_enable_hood_open'), rawOn: !!store.vehicleAuto.voice_enable_hood_open },
  { voiceKey: 'hood_close', settingKey: 'voice_enable_hood_close', label: '引擎盖关闭', line: '引擎盖已关闭', active: effOn('voice_gate_hood', 'voice_enable_hood_close'), rawOn: !!store.vehicleAuto.voice_enable_hood_close }
]);
function toggleHoodAll() { setGroupAll('voice_gate_hood', !gateOn('voice_gate_hood')); }

let gotoMediaHandler = null;
let prefetchHandle = null;

function cancelPrefetch() {
  if (prefetchHandle === null) return;
  if (window.cancelIdleCallback) window.cancelIdleCallback(prefetchHandle);
  else window.clearTimeout(prefetchHandle);
  prefetchHandle = null;
}

onMounted(() => {
  // 「车速达标」卡片的「唤醒歌曲设置」快捷跳转入口：切到大类后自动定位音乐音源优先级标签
  gotoMediaHandler = () => { activeTab.value = 'media'; };
  window.addEventListener('toolbox-goto-media-priority', gotoMediaHandler);

  // 空闲预挂载：先把画面给出来，其余页签在浏览器空闲时逐个建好。
  // 一次只挂一个、每次重新排空闲，绝不抢用户正在进行的操作。
  const pending = ['door', 'body', 'media'];
  const schedule = (fn) => (window.requestIdleCallback
    ? window.requestIdleCallback(fn, { timeout: 1500 })
    : window.setTimeout(fn, 800));
  const step = () => {
    prefetchHandle = null;
    const next = pending.shift();
    if (!next) return;
    mountedTabs.value[next] = true;
    prefetchHandle = schedule(step);
  };
  prefetchHandle = schedule(step);
});

onBeforeUnmount(() => {
  if (gotoMediaHandler) window.removeEventListener('toolbox-goto-media-priority', gotoMediaHandler);
  cancelPrefetch();
});
</script>
