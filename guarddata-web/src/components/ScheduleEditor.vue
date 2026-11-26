<script setup lang="ts">
/**
 * 执行计划编辑器：什么时候跑、跑哪一天的分区。
 *
 * ## 为什么不是让人直接填 cron
 *
 * 六段 cron（`0 0 6 * * *`）大多数人不熟，而**填错不会报错**——
 * 一个 `0 0 6 * *` 的五段表达式会让检查**永不触发**，而界面上一切正常。
 * 这是本项目最忌讳的失败形态（看起来健康）。
 *
 * 所以：常用节奏用下拉（每天 / 每周 / 每月 / 每小时），
 * cron 由选择生成；只有"自定义"时才让人直接写，并且**实时校验**。
 *
 * ## 业务时间偏移为什么要单列
 *
 * 「06:00 执行」与「检查哪一天的数据」是两件事：
 * 早上 6 点跑，业务上查的通常是**昨天**的分区（今天还没产出）。
 * 混成一个概念的话，人会以为改执行时间也改了检查范围。
 */
import { computed } from 'vue'
import type { ScheduleValue } from './schedule'

export type { ScheduleValue } from './schedule'

const props = defineProps<{
  modelValue: ScheduleValue
  /** 只读模式：接入向导的确认页可能想只展示 */
  readonly?: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [v: ScheduleValue]
}>()

/** 常用节奏。值是一个"生成 cron 的函数"的参数，不是 cron 本身。 */
type Preset = 'HOURLY' | 'DAILY' | 'WEEKLY' | 'MONTHLY' | 'CUSTOM'

interface PresetDef {
  value: Preset
  label: string
  hint: string
}

const PRESETS: PresetDef[] = [
  { value: 'HOURLY', label: '每小时', hint: '整点执行' },
  { value: 'DAILY', label: '每天', hint: '常用：每天早上跑昨天的数据' },
  { value: 'WEEKLY', label: '每周', hint: '周一执行，查上周' },
  { value: 'MONTHLY', label: '每月', hint: '每月 1 日执行，查上月' },
  { value: 'CUSTOM', label: '自定义', hint: '直接写 6 段 cron' },
]

/** 当前 cron 是从哪个预设来的（反推）。反推不出来就是 CUSTOM。 */
function inferPreset(cron: string): Preset {
  const parts = cron.trim().split(/\s+/)
  if (parts.length !== 6) return 'CUSTOM'
  const [sec, min, hour, dom, mon, dow] = parts
  // 每天 HH:mm
  if (sec === '0' && dom === '*' && mon === '*' && dow === '*'
      && /^\d+$/.test(min) && /^\d+$/.test(hour)) return 'DAILY'
  // 每小时第 0 分
  if (sec === '0' && min === '0' && hour === '*' && dom === '*' && mon === '*' && dow === '*') {
    return 'HOURLY'
  }
  // 每周一 HH:mm
  if (sec === '0' && dom === '*' && mon === '*' && dow === 'MON'
      && /^\d+$/.test(min) && /^\d+$/.test(hour)) return 'WEEKLY'
  // 每月 1 日 HH:mm
  if (sec === '0' && dom === '1' && mon === '*' && dow === '*'
      && /^\d+$/.test(min) && /^\d+$/.test(hour)) return 'MONTHLY'
  return 'CUSTOM'
}

const preset = computed(() => inferPreset(props.modelValue.cron))

/** 从 cron 里拆出时分，供预设编辑用。拆不出来给 06:00。 */
const timeOfDay = computed(() => {
  const p = props.modelValue.cron.trim().split(/\s+/)
  if (p.length === 6 && /^\d+$/.test(p[1]!) && /^\d+$/.test(p[2]!)) {
    return `${String(p[2]).padStart(2, '0')}:${String(p[1]).padStart(2, '0')}`
  }
  return '06:00'
})

/** 变更时统一 emit。 */
function emitSchedule(cron: string, windowOffset = props.modelValue.windowOffset) {
  emit('update:modelValue', { ...props.modelValue, cron, windowOffset })
}

/** 切换预设：用当前时分生成对应 cron。 */
function changePreset(p: Preset) {
  if (p === 'CUSTOM') {
    // 切到自定义时保留当前 cron 作为起点——从零开始写更容易出错
    return
  }
  const [hh, mm] = timeOfDay.value.split(':').map(Number)
  const cron = buildCron(p, hh!, mm!)
  emitSchedule(cron)
}

function buildCron(p: Preset, hh: number, mm: number): string {
  switch (p) {
    case 'HOURLY':
      return '0 0 * * * *'
    case 'DAILY':
      return `0 ${mm} ${hh} * * *`
    case 'WEEKLY':
      return `0 ${mm} ${hh} * * MON`
    case 'MONTHLY':
      return `0 ${mm} ${hh} 1 * *`
    default:
      return props.modelValue.cron
  }
}

/** 改时分：只有预设不是 CUSTOM / HOURLY 时才生效。 */
function changeTime(v: string) {
  if (preset.value === 'CUSTOM' || preset.value === 'HOURLY') return
  const [hh, mm] = v.split(':').map(Number)
  emitSchedule(buildCron(preset.value, hh!, mm!))
}

/**
 * cron 校验。
 *
 * <p>六段：秒 分 时 日 月 周。**五段不报错但永不触发**——所以这里必须拦。
 */
const cronError = computed<string | null>(() => {
  const parts = props.modelValue.cron.trim().split(/\s+/)
  if (parts.length !== 6) {
    return `必须是 6 段（秒 分 时 日 月 周），当前 ${parts.length} 段。`
      + '五段式的 cron 不会报错，但检查永远不会触发'
  }
  const ranges = [[0, 59], [0, 59], [0, 23], [1, 31], [1, 12], [0, 7]]
  for (let i = 0; i < 6; i++) {
    const p = parts[i]!
    // 允许 * ? - , / 与数字
    if (!/^[\d*?,/\-]+$/.test(p)) {
      return `第 ${i + 1} 段「${p}」含有非法字符`
    }
    // 纯数字时检查范围
    if (/^\d+$/.test(p)) {
      const n = Number(p)
      const [lo, hi] = ranges[i]!
      if (n < lo! || n > hi!) {
        return `第 ${i + 1} 段「${p}」超出范围 ${lo}–${hi}`
      }
    }
  }
  return null
})

/** 给人看的说明。 */
const humanized = computed(() => {
  if (cronError.value) return null
  const [sec, min, hour, dom, mon, dow] = props.modelValue.cron.trim().split(/\s+/)
  if (sec !== '0') return `每 ${sec} 秒的第 ${min} 分`
  if (hour === '*' && min === '0') return '每小时整点'
  if (dom === '*' && mon === '*' && dow === '*') {
    return `每天 ${hour}:${String(min).padStart(2, '0')}`
  }
  if (dom === '*' && mon === '*' && dow === 'MON') {
    return `每周一 ${hour}:${String(min).padStart(2, '0')}`
  }
  if (dom === '1' && mon === '*' && dow === '*') {
    return `每月 1 日 ${hour}:${String(min).padStart(2, '0')}`
  }
  return null
})

const OFFSETS = [
  { value: 0, label: '当天' },
  { value: -1, label: '前一天（推荐）' },
  { value: -7, label: '前一周' },
]

// readonly 时不允许改
const editable = computed(() => !props.readonly)
</script>

<template>
  <div class="sched">
    <div class="sched__row">
      <label class="sched__field">
        <span class="sched__label">频率</span>
        <select
          :value="preset"
          class="input"
          :disabled="!editable"
          @change="changePreset(($event.target as HTMLSelectElement).value as Preset)"
        >
          <option v-for="p in PRESETS" :key="p.value" :value="p.value">{{ p.label }}</option>
        </select>
      </label>

      <label
        v-if="preset !== 'CUSTOM' && preset !== 'HOURLY'"
        class="sched__field"
      >
        <span class="sched__label">时间</span>
        <input
          :value="timeOfDay"
          type="time"
          class="input mono"
          :disabled="!editable"
          @change="changeTime(($event.target as HTMLInputElement).value)"
        />
      </label>

      <label class="sched__field">
        <span class="sched__label">检查哪一天的数据</span>
        <select
          :value="modelValue.windowOffset"
          class="input"
          :disabled="!editable"
          @change="emitSchedule(modelValue.cron,
                    Number(($event.target as HTMLSelectElement).value))"
        >
          <option v-for="o in OFFSETS" :key="o.value" :value="o.value">{{ o.label }}</option>
        </select>
      </label>
    </div>

    <!-- 自定义：直接编辑 cron。预设模式下也显示，让人能看到生成了什么 -->
    <label class="sched__field sched__field--wide">
      <span class="sched__label">
        cron 表达式
        <span class="sched__hint">6 段：秒 分 时 日 月 周</span>
      </span>
      <input
        :value="modelValue.cron"
        class="input mono"
        :disabled="!editable || preset !== 'CUSTOM'"
        :class="{ 'input--bad': cronError }"
        @input="emitSchedule(($event.target as HTMLInputElement).value)"
      />
    </label>

    <p v-if="cronError" class="sched__error">{{ cronError }}</p>
    <p v-else-if="humanized" class="sched__ok">
      {{ humanized }}（{{ modelValue.timezone }}）
    </p>
  </div>
</template>

<style scoped>
.sched {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.sched__row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-3);
}

.sched__field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 150px;
}

.sched__field--wide {
  flex: 1;
  min-width: 260px;
}

.sched__label {
  display: flex;
  align-items: baseline;
  gap: 6px;
  font-size: var(--text-xs);
  color: var(--ink-soft);
}

.sched__hint {
  color: var(--ink-faint);
  font-size: 0.625rem;
}

.sched__error {
  font-size: var(--text-xs);
  color: var(--danger-ink);
  line-height: 1.6;
}

.sched__ok {
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

/* 校验失败时输入框描边变红：只有出错的字段该被标出来 */
.input--bad {
  border-color: var(--danger);
}
</style>
