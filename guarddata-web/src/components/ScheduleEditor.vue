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
import { computed, ref, watch } from 'vue'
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

/**
 * 当前 cron 是从哪个预设来的（反推）。反推不出来就是 CUSTOM。
 *
 * <p><b>先把 `?` 归一成 `*`。</b>Quartz 风格里「日 周」用 `?` 表示"不指定"，
 * 与 `*` 在只关心其中一个是等价的。不归一的话，一条 `0 30 6 * * ?`
 * （很正常的天天 06:30）会被判成「自定义」，人打开编辑器会以为自己
 * 配了什么特殊计划。
 */
function inferPreset(cron: string): Preset {
  const parts = cron.trim().split(/\s+/).map((p) => (p === '?' ? '*' : p))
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

/**
 * 用户显式选过的预设。
 *
 * <p><b>为什么不能只靠反推</b>：反推是"从 cron 猜它像哪个预设"，
 * 而「自定义」不是一个能反推出来的状态——选它之后 cron 没变，
 * 反推结果仍是原来的预设，于是输入框永远 disabled，
 * 用户根本没法改成自定义。
 *
 * <p>所以用一个本地覆盖：用户点过预设就用它，没点过就按 cron 反推。
 * 外部把 cron 换成别的值时（比如换了检查），覆盖要失效——
 * 否则会显示上次选的预设而 cron 已经变了。
 */
/**
 * 用户显式选了「自定义…」。
 *
 * <p><b>为什么必须有这个状态，不能只靠反推</b>：反推是"从 windowOffset
 * 猜它像哪个预设"。而「自定义」不是一个能反推出来的值——它的 offset
 * 可能与某个预设相同。
 *
 * <p>实测踩到的具体情形：当前是「前一天」(-1)，用户选「自定义…」，
 * 我们把 offset 设成 -1（保留原来的 1 天作为起点），于是反推立刻
 * 判回「前一天」，**输入框根本不出现**——用户看到的是"选了没反应"。
 *
 * <p>所以用一个本地标志：选过自定义就显示输入框，直到选回某个预设。
 */
const customSelected = ref(false)

const presetOverride = ref<Preset | null>(null)

const preset = computed<Preset>(
  () => presetOverride.value ?? inferPreset(props.modelValue.cron))

/**
 * 上一次我们自己 emit 出去的 cron。
 *
 * <h2>为什么需要它</h2>
 *
 * <p>用户在自定义输入框里打字时，每敲一个字符都会 emit 一次新的 cron，
 * 而 {@code props.modelValue.cron} 随之变化。如果"cron 变了就清覆盖"，
 * 那么**第一个字符就把预设打回 DAILY，输入框立刻 disabled**——
 * 用户看到的是"自定义输入框只能输入一个字符"。
 *
 * <p>所以只清"不是我们自己发出的那次变更"。外部换了一条检查时
 * cron 与这个记录不同，才清。
 */
const lastEmitted = ref<string | null>(null)

watch(() => props.modelValue.cron, (next) => {
  // 自己刚发的：不清覆盖，那是用户在输入
  if (lastEmitted.value === next) {
    return
  }
  // 外部换了一条检查：清覆盖，回到反推
  presetOverride.value = null
  customSelected.value = false
})

/** 从 cron 里拆出时分，供预设编辑用。拆不出来给 06:00。 */
const timeOfDay = computed(() => {
  const p = props.modelValue.cron.trim().split(/\s+/)
  if (p.length === 6 && /^\d+$/.test(p[1]!) && /^\d+$/.test(p[2]!)) {
    return `${String(p[2]).padStart(2, '0')}:${String(p[1]).padStart(2, '0')}`
  }
  return '06:00'
})

/**
 * 手填 cron 时**原样 emit，不归一化**。
 *
 * <h2>为什么不把 `?` 换成 `*`</h2>
 *
 * <p>试过归一化（让库里只存一种写法）。但它有一个直接的坏处：
 * 用户输入 `0 0 6 * * ?`，输入框里会变成 `0 0 6 * * *`——
 * **自己打进去的字符被系统改掉了**，而没有任何提示。
 *
 * <p>两种写法都合法（Spring 接受 `*`，Quartz 接受 `?`，后端
 * `toQuartzCron` 会做转换），所以没必要纠正用户。存什么就显示什么，
 * 下一次读回来还能看到原文。
 *
 * <p>反推预设时会先把 `?` 归一成 `*`（见 {@code inferPreset}），
 * 所以两种写法都能正确显示成「每天」。
 */
function emitNormalized(raw: string) {
  emitSchedule(raw)
}

/** 变更时统一 emit。记录一下，好让 watch 区分"自己发的"与"外部改的"。 */
function emitSchedule(cron: string, windowOffset = props.modelValue.windowOffset) {
  lastEmitted.value = cron
  emit('update:modelValue', { ...props.modelValue, cron, windowOffset })
}

/** 切换预设：用当前时分生成对应 cron。 */
function changePreset(p: Preset) {
  // **必须记住用户的选择。** 只改 cron 的话，「自定义」这个状态无法表达——
  // 它的 cron 可能与某个预设相同，反推会把界面打回那个预设
  presetOverride.value = p

  if (p === 'CUSTOM') {
    // 切到自定义时保留当前 cron 作为起点——从零开始写更容易出错
    return
  }
  const [hh, mm] = timeOfDay.value.split(':').map(Number)
  emitSchedule(buildCron(p, hh!, mm!))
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
/**
 * 各段允许的英文缩写。
 *
 * <p><b>为什么不只允许数字。</b>cron 的「周」段用 {@code MON} / {@code SUN}
 * 是标准写法，Quartz 与 Spring 都接受——而本项目自己生成「每周」时
 * 用的就是 {@code MON}。只校验数字的话，**默认生成的表达式通不过自己的校验**。
 *
 * <p>「月」段同理（{@code JAN}–{@code DEC}）。
 */
const WEEKDAY_NAMES = ['SUN', 'MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT']
const MONTH_NAMES = ['JAN', 'FEB', 'MAR', 'APR', 'MAY', 'JUN',
  'JUL', 'AUG', 'SEP', 'OCT', 'NOV', 'DEC']

/** 第 i 段允许出现的名字（0 基）。空数组表示只允许数字。 */
function namesFor(index: number): string[] {
  if (index === 4) return MONTH_NAMES
  if (index === 5) return WEEKDAY_NAMES
  return []
}

/**
 * 校验一段。
 *
 * <p>允许的形态：{@code *} {@code ?} 单个值、范围 {@code a-b}、
 * 列表 {@code a,b}、步长 {@code a/n}。
 * 值可以是数字，也可以是该段允许的英文缩写。
 */
function checkSegment(p: string, index: number): string | null {
  if (p === '*' || p === '?') return null

  const allowedNames = namesFor(index)
  // 拆成「单个项」的列表，每项再拆步长
  const items = p.split(',')
  for (const item of items) {
    const [rangePart] = item.split('/')
    if (!rangePart) return `「${item}」格式不对`

    for (const v of rangePart.split('-')) {
      if (!v) return `「${item}」格式不对`
      if (/^\d+$/.test(v)) {
        continue   // 数字，范围在后面单独检查
      }
      // 英文缩写：必须在允许列表里
      const up = v.toUpperCase()
      if (!allowedNames.includes(up)) {
        const hint = allowedNames.length
          ? `（可用：${allowedNames.join(' ')}）`
          : '（本段只能是数字）'
        return `「${v}」不是本段允许的取值${hint}`
      }
    }
  }
  return null
}

const cronError = computed<string | null>(() => {
  const parts = props.modelValue.cron.trim().split(/\s+/)
  if (parts.length !== 6) {
    return `必须是 6 段（秒 分 时 日 月 周），当前 ${parts.length} 段。`
      + '五段式的 cron 不会报错，但检查永远不会触发'
  }
  const ranges = [[0, 59], [0, 59], [0, 23], [1, 31], [1, 12], [0, 7]]
  for (let i = 0; i < 6; i++) {
    const p = parts[i]!
    // 允许 * ? - , / 与数字与英文缩写
    if (!/^[\dA-Za-z*?,/\-]+$/.test(p)) {
      return `第 ${i + 1} 段「${p}」含有非法字符`
    }
    const segErr = checkSegment(p, i)
    if (segErr) {
      return `第 ${i + 1} 段${segErr}`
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

/** 英文星期缩写 → 中文。 */
const WEEKDAY_ZH: Record<string, string> = {
  SUN: '周日', MON: '周一', TUE: '周二', WED: '周三',
  THU: '周四', FRI: '周五', SAT: '周六',
}

/**
 * 「周」段的数字写法 → 中文。
 *
 * <h2>这里只按 Spring 的编号解释，并且要提示口径差异</h2>
 *
 * <p>两个 cron 方言对数字星期日的编号**不一致**：
 * Spring 是 {@code 0=周日 … 6=周六, 7 也当周日}；
 * Quartz 是 {@code 1=周日 … 7=周六}。
 *
 * <p>本项目库里存的是 Spring 写法，执行前由后端的 {@code toQuartzCron}
 * 转成 Quartz 写法——而它**不改写数字**。于是「周」段写数字时，
 * 同一条表达式在两边的含义会错开一天。这正是本项目最忌讳的
 * 「看起来正常但结果是错的」，所以数字写法必须明确提示。
 */
const WEEKDAY_ZH_BY_NUM = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

/** 把「周」段翻成人话；认不出来返回 null（不猜）。 */
function weekdayZh(v: string): string | null {
  const byName = WEEKDAY_ZH[v.toUpperCase()]
  if (byName) return byName
  if (/^\d+$/.test(v)) {
    return WEEKDAY_ZH_BY_NUM[Number(v) % 7] ?? null
  }
  return null
}

/** 给人看的说明。认不出来的形态返回 null（只展示 cron 原文，不编造）。 */
const humanized = computed(() => {
  if (cronError.value) return null
  const [sec, min, hour, dom, mon, dow] = props.modelValue.cron.trim().split(/\s+/)
  const hm = `${String(hour).padStart(2, '0')}:${String(min).padStart(2, '0')}`
  if (sec !== '0') return `每 ${sec} 秒的第 ${min} 分`
  if (hour === '*' && min === '0') return '每小时整点'
  if (dom === '*' && mon === '*' && dow === '*') return `每天 ${hm}`
  // 「日」用了 ? 表示"不指定、由周决定"，等价于 *
  if ((dom === '*' || dom === '?') && mon === '*') {
    const zh = weekdayZh(dow!)
    if (zh) return `每${zh} ${hm}`
  }
  if (dom === '1' && mon === '*' && (dow === '*' || dow === '?')) return `每月 1 日 ${hm}`
  return null
})

/**
 * 数字写星期时的口径警告。
 *
 * <p>不拦（Spring 自己接受数字），但必须让人看见——见 {@link weekdayZh}
 * 的说明：同一个数字在 Spring 与 Quartz 下差一天。
 */
const weekdayNumericWarning = computed<string | null>(() => {
  const parts = props.modelValue.cron.trim().split(/\s+/)
  const dow = parts[5]
  // `*` 与 `?` 不是数字写法；`1-5` 这类范围同样是数字，一并提示
  if (!dow || dow === '*' || dow === '?') return null
  if (!/\d/.test(dow)) return null
  return `「周」段用了数字（${dow}）。数字星期日在 Spring 里是 0、在 Quartz 里是 1，`
    + '两边差一天。建议改用 SUN/MON/TUE… 这类缩写，语义不会有歧义'
})

/**
 * 业务时间偏移的预设。
 *
 * <p>只给负数是刻意的：检查未来分区永远读到 0 行，而那会显示成
 * 「数据没进来」——一个看起来像真问题的假告警。
 */
const OFFSETS = [
  { value: 0, label: '当天' },
  { value: -1, label: '前一天（推荐）' },
  { value: -2, label: '前两天' },
  { value: -7, label: '前一周' },
  { value: -30, label: '前 30 天' },
]

/** 「自定义」的哨兵值。选它时显示天数输入框。 */
const CUSTOM_OFFSET = 9999


/** 当前选中的偏移。自定义时是哨兵值。 */
const offsetPreset = computed(() =>
  customSelected.value || !OFFSETS.some((o) => o.value === props.modelValue.windowOffset)
    ? CUSTOM_OFFSET : props.modelValue.windowOffset)

/**
 * 换了一条检查时退出自定义态。
 *
 * <p>用 cron 而不是 windowOffset 作为信号：编辑另一条检查时 cron 几乎
 * 一定不同，而 windowOffset 很可能相同（都配「前一天」）。
 * 用 offset 判会让"换了一条检查但偏移一样"时标志残留。
 */


/** 自定义天数（正数，界面显示"前几天"，存储为负数）。 */
const customDays = computed(() =>
  props.modelValue.windowOffset < 0 ? Math.abs(props.modelValue.windowOffset) : 0)

function changeOffset(v: number) {
  if (v === CUSTOM_OFFSET) {
    // **先置标志，再 emit。** 反推在 emit 之后会立刻重算，
    // 而那正是"选了没反应"的成因
    customSelected.value = true
    // 切到自定义时保留当前绝对值作为起点——从 0 开始更容易填错
    emitSchedule(props.modelValue.cron, -Math.max(1, props.modelValue.windowOffset === 0
      ? 1 : Math.abs(props.modelValue.windowOffset)))
    return
  }
  // 选回预设：退出自定义态
  customSelected.value = false
  emitSchedule(props.modelValue.cron, v)
}

function changeCustomDays(raw: string) {
  const n = Number(raw)
  if (!Number.isFinite(n) || n < 1) return
  // 上限 365：再往前基本是"查历史"，而那不是监控该做的事
  emitSchedule(props.modelValue.cron, -Math.min(365, Math.round(n)))
}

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
          :value="offsetPreset"
          class="input"
          :disabled="!editable"
          @change="changeOffset(Number(($event.target as HTMLSelectElement).value))"
        >
          <option v-for="o in OFFSETS" :key="o.value" :value="o.value">{{ o.label }}</option>
          <option :value="CUSTOM_OFFSET">自定义…</option>
        </select>
      </label>

      <!-- 自定义天数：只在选了「自定义…」时出现 -->
      <label v-if="offsetPreset === CUSTOM_OFFSET" class="sched__field sched__field--narrow">
        <span class="sched__label">往前几天</span>
        <span class="sched__days">
          <input
            :value="customDays"
            type="number"
            min="1"
            max="365"
            class="input mono"
            :disabled="!editable"
            @input="changeCustomDays(($event.target as HTMLInputElement).value)"
          />
          <span class="sched__unit">天前</span>
        </span>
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
        @input="emitNormalized(($event.target as HTMLInputElement).value)"
      />
    </label>

    <p v-if="cronError" class="sched__error">{{ cronError }}</p>
    <template v-else>
      <p v-if="humanized" class="sched__ok">
        {{ humanized }}（{{ modelValue.timezone }}）
      </p>
      <p v-else class="sched__hint">
        能识别的节奏：每小时整点 / 每天 / 每周某天 / 每月 1 日。
        其余写法照原样保存，但上面的摘要给不出人话解释
      </p>
      <p v-if="weekdayNumericWarning" class="sched__warn">
        {{ weekdayNumericWarning }}
      </p>
    </template>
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

.sched__field--narrow {
  min-width: 120px;
}

.sched__days {
  display: flex;
  align-items: center;
  gap: 6px;
}

.sched__days .input {
  width: 72px;
}

.sched__unit {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  white-space: nowrap;
}

.sched__error {
  font-size: var(--text-xs);
  color: var(--danger-ink);
  line-height: 1.6;
}

.sched__warn {
  font-size: var(--text-xs);
  color: var(--warn-ink);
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
