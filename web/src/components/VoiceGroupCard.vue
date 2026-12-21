<template>
  <!--
    ==========================================================================
    VoiceGroupCard — 语音分组卡（v1.8.32.17）
    一套视觉，两种用途，彻底消灭「卡片套卡片」：

    用法 A · 部件分组（挡位 / 驾驶模式 / 尾门 / 引擎盖）
      1 张大卡 = 该部件的总开关，卡内 N 格并排各管一件事。
      点卡片头 → 该部件全部一起开 / 一起关。这里翻的是该部件的组闸门 voice_gate_*，
      组闸门只做播放拦截、绝不回写卡内各格的子项设置。
      （卡片本身没有 masterKey 这个 prop，由调用方各自绑定自己的组闸门。）

    用法 B · 模式二选一（车门）
      twoModes 为真时，卡内不是零件格子，而是两张大按钮：极简合并 / 独立分门。
      点哪张就切到哪个模式，当前生效的那张亮起。

    交互契约：
    - 格内按钮全部 @click.stop，绝不误触外层总开关或被外层吞掉
    - 触控高度一律 >= 50px（车规门禁硬性要求）
    ==========================================================================
  -->
  <!-- 大卡只做「容器」，永远不铺整圈金光：金色是珍贵强调色，只分配给卡内真正被选中的那一格。
       原来 anyActive 时整张大卡变金边，内层格子也是金边，同一条边界亮两层，夜里一片金光反而没有焦点。 -->
  <div
    :class="[
 'rounded-3xl border-2 flex flex-col overflow-hidden bg-car-card border-car-border shadow-sm'
    ]"
  >
    <!-- 卡片头 = 总开关。
         模式二选一（车门播报方式）时整行不渲染：下面两枚胶囊本身就写着「极简合并播报 /
         独立分门播报」，各自还带生效状态，再顶一行「车门播报方式」纯属重复，白占 54px
         把四扇门挤到屏幕外。 -->
    <div
      v-if="!modePickable"
      @click="onMasterToggle()"
 :class="['flex items-center justify-between cursor-pointer select-none active:scale-[0.995]', roomy ? 'px-5 py-2.5' : (compact ? 'px-4 py-1.5' : 'px-5 py-4')]"
    >
      <div class="flex items-center space-x-2.5 min-w-0">
        <span :class="['font-black text-car-text tracking-wide truncate', roomy ? 'text-[22px]' : 'text-[20px]']">{{ title }}</span>
        <span
          v-if="tag"
          :class="['px-2.5 py-0.5 font-black rounded-full bg-car-accent-bg text-car-accent shrink-0', roomy ? 'text-[13.5px]' : 'text-[12.5px]']"
        >
          {{ tag }}
        </span>
      </div>
      <div class="flex items-center space-x-2 shrink-0">
        <StatusDot size="md" :color="anyActive ? 'ok' : 'off'" :glow-px="anyActive ? 8 : 0" />
        <span :class="['font-black', roomy ? 'text-[17px]' : 'text-[16px]', anyActive ? 'text-car-text' : 'text-car-sub']">
          {{ headerText }}
        </span>
      </div>
    </div>

    <!-- 卡身：模式二选一 —— 横向并列两枚大胶囊（v1.8.33.13 压扁）
         原来上下堆两行说明文字，整张卡吃掉 136px，把四扇门挤到屏幕外。
         现在选择项本身就是按钮：左圆点 + 名字 + 一行不换行的短说明，一眼选完。 -->
    <div v-if="modePickable" :class="['grid grid-cols-2 gap-3 items-stretch', compact ? 'px-4 pt-1.5 pb-1.5' : 'px-5 pt-2 pb-2']">
      <div
        v-for="m in modes"
        :key="m.id"
        @click.stop="emit('pickMode', m.id)"
        :class="[
 'rounded-2xl px-4 h-[64px] flex items-center justify-between cursor-pointer select-none active:scale-[0.985]',
          m.active ? 'bg-car-item border-solid border-l-[5px] border-l-car-accent' : 'bg-car-item'
        ]"
      >
        <div class="flex flex-col min-w-0">
          <span class="text-[16.5px] font-black text-car-text truncate">{{ m.name }}</span>
          <span class="text-[12.5px] text-car-sub font-bold truncate">{{ m.desc }}</span>
        </div>
        <div class="flex items-center space-x-1.5 shrink-0 ml-2">
          <StatusDot size="sm" :color="m.active ? 'ok' : 'off'" :glow-px="m.active ? 6 : 0" />
          <span :class="['text-[12.5px] font-black', m.active ? 'text-car-text' : 'text-car-sub']">
            {{ m.active ? '生效中' : '未选' }}
          </span>
        </div>
      </div>
    </div>

    <!-- 卡身：零件格子 -->
    <div v-else :class="[roomy ? 'px-5 pb-4 grow min-h-0' : (compact ? 'px-4 pb-1.5' : 'px-5 pb-5'), cols === 1 ? '' : ('grid gap-3' + (compact ? ' gap-2' : ''))]"
         :style="cols === 1 ? '' : `grid-template-columns: repeat(${cols}, minmax(0, 1fr));` + (roomy ? ' grid-template-rows: minmax(0, 1fr);' : '')">
      <div
        v-for="item in items"
        :key="item.voiceKey"
        :class="[
 'rounded-2xl flex flex-col justify-between ',
          roomy ? 'p-4 cursor-pointer select-none active:scale-[0.99]' : 'p-3.5',
          item.active ? 'bg-car-item border-solid border-l-[4px] border-l-car-accent' : 'bg-car-item opacity-85'
        ]"
        @click="roomy && emit('toggleItem', item.voiceKey)"
      >
        <!-- 格头：名称 + 独立开关小圆点 -->
        <div :class="['flex items-center justify-between cursor-pointer select-none active:scale-[0.98]', roomy ? 'mb-0' : 'mb-2']"
             @click.stop="emit('toggleItem', item.voiceKey)">
          <span :class="['font-black text-car-text', roomy ? 'text-[18px]' : 'text-[15.5px]']">{{ item.label }}</span>
          <div class="flex items-center space-x-1.5 shrink-0">
            <StatusDot size="sm" :color="item.active ? 'ok' : 'off'" :glow-px="item.active ? 5 : 0" />
            <span :class="['font-black', roomy ? 'text-[13.5px]' : 'text-[12.5px]', item.active ? 'text-car-text' : 'text-car-sub']">
              {{ item.active ? '已开启' : '已关闭' }}
            </span>
          </div>
        </div>

        <!-- 车窗页（roomy）：不显示台词小字，整格就是开关，点格子任意位置切换 -->
        <div v-if="!roomy" :class="['text-car-sub font-bold leading-snug mb-2', 'text-[12.5px]']">{{ item.line }}</div>

        <!-- 试听已并入两个动作：打开开关时自动播一遍、切通道时用新通道播一遍。
             单独一个试听按钮等于让车主多点一次，这里不再保留。 -->
        <VoiceChannelButton :voice-key="item.voiceKey" :large="roomy" />
      </div>
    </div>

    <!-- 卡脚（可选）：给调用方塞「诊断入口」这类小按钮。
         单独一行、与格子区隔开，避免被误认为某一格的附属按钮。 -->
    <div v-if="$slots.footer" class="px-5 pb-4">
      <div class="pt-3 border-t border-car-border">
        <slot name="footer" />
      </div>
    </div>
  </div>
</template>

<script setup>
// ============================================================================
// VoiceGroupCard — 语音分组卡
// voiceKey：喂给后端 testVehicleVoice 的语音名（gear_p / door_fl …）
// settingKey：可选的独立开关设置名（voice_enable_gear_p …），不传则以 voiceKey 推断
// ============================================================================
import StatusDot from './StatusDot.vue';
import VoiceChannelButton from './VoiceChannelButton.vue';
import { computed } from 'vue';
import { playTouchFeedback } from '../utils/sound';

const props = defineProps({
  title: { type: String, required: true },
  tag: { type: String, default: '' },
  // items: [{ voiceKey, settingKey, label, line, active }]
  items: { type: Array, default: () => [] },
  cols: { type: Number, default: 4 },
  // 模式二选一（车门专用）
  modes: { type: Array, default: () => [] },
  modePickable: { type: Boolean, default: false },
  // 紧凑模式：仅车门页使用（模式卡 + 四扇门卡同屏，需省出竖直空间给卡间距）
  compact: { type: Boolean, default: false },
  // 宽松模式：仅车窗页使用（两排卡撑满整屏剩余高度，卡内字号/按钮同步放大）
  roomy: { type: Boolean, default: false }
});

const emit = defineEmits(['masterToggle', 'toggleItem', 'pickMode']);

const anyActive = computed(() => props.items.some((i) => !!i.active));

const headerText = computed(() => {
  const n = props.items.filter((i) => !!i.active).length;
  if (n === 0) return '全部已关闭';
  if (n === props.items.length) return '全部已开启';
  return `${n}/${props.items.length} 已开启`;
});

function onMasterToggle() {
  playTouchFeedback();
  emit('masterToggle');
}
</script>
