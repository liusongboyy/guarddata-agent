<script setup lang="ts">
/**
 * 新建 / 编辑检查。
 *
 * ## 三类指标，三种输入
 *
 * - **内置指标**（行数 / 空值率 / 唯一值数 / 延迟）：只需选列
 * - **自定义表达式**：人写 SQL 聚合片段 + 过滤条件
 * - **结构变更 / 枚举值**：比对而不是聚合，只需选列
 *
 * ## 环比/同比是判定方式，不是指标类型
 *
 * 它是一个**附加的判定**：同一个指标可以既看动态基线又看环比。
 * 所以它是独立的一块，不在指标类型里。
 */
import { computed, reactive, ref, watch } from 'vue'
import { createCheck, updateCheck } from '../api/guard'
import { errorMessage } from '../api/http'
import type {
  Check,
  CheckSaveRequest,
  DirectionName,
  GuardTable,
  MetricTypeName,
  PeriodCompareName,
} from '../api/types'

const props = defineProps<{
  table: GuardTable
  /** 编辑时传；新建为 null */
  editing: Check | null
}>()

const emit = defineEmits<{
  saved: []
  cancel: []
}>()

const busy = ref(false)
const notice = ref('')

/** 指标类型 → 人话。顺序即下拉顺序：常用的在前。 */
const METRIC_TYPES: { value: MetricTypeName; label: string; hint: string }[] = [
  { value: 'ROW_COUNT', label: '表行数', hint: '一个分区内的行数' },
  { value: 'NULL_RATE', label: '空值率', hint: '某列的 NULL 占比' },
  { value: 'DISTINCT_COUNT', label: '唯一值数', hint: '某列的去重值个数' },
  { value: 'FRESHNESS', label: '数据延迟', hint: '时间列最大值与目标分区的距离' },
  { value: 'EXPRESSION', label: '自定义表达式', hint: '人写 SQL 聚合片段，可做均值/比率/人均等' },
  { value: 'ENUM_SET', label: '枚举值集合', hint: '某列的取值集合发生变化' },
  { value: 'SCHEMA_CHANGE', label: '结构变更', hint: '列名/类型/顺序发生变化' },
]

const form = reactive({
  name: '',
  metricType: 'ROW_COUNT' as MetricTypeName,
  columnName: '' as string,
  expression: '',
  filter: '',
  caliber: '',
  direction: 'TWO_SIDED' as DirectionName,
  fixedUpper: '' as string,
  fixedLower: '' as string,
  periodCompare: '' as '' | PeriodCompareName,
  periodChangeThreshold: '30' as string,
  /** 自定义参照偏移天数。空 = 用预设（环比 1、同比 7） */
  periodOffsetDays: '' as string,
})

/** 需要选列的指标类型。 */
const needsColumn = computed(() =>
  ['NULL_RATE', 'DISTINCT_COUNT', 'ENUM_SET'].includes(form.metricType))

const isExpression = computed(() => form.metricType === 'EXPRESSION')

/** 指标类型选择后自动填一个默认名，人可以改。 */
watch(() => form.metricType, (t) => {
  if (props.editing) return
  const label = METRIC_TYPES.find((m) => m.value === t)?.label ?? ''
  form.name = label
})

// 编辑态回填
watch(() => props.editing, (c) => {
  if (!c) return
  try {
    const metric = JSON.parse(c.metricJson) as { type?: string; expr?: string; filter?: string }
    const detect = JSON.parse(c.detectJson) as {
      direction?: string; fixedUpper?: number
      periodCompare?: string; periodChangeThreshold?: number
      periodOffsetDays?: number; fixedLower?: number
    }
    form.name = c.name
    form.metricType = (metric.type ?? 'ROW_COUNT') as MetricTypeName
    form.columnName = c.columnName ?? ''
    form.expression = metric.expr ?? ''
    form.filter = metric.filter ?? ''
    form.caliber = c.caliber
    form.direction = (detect.direction ?? 'TWO_SIDED') as DirectionName
    form.fixedUpper = detect.fixedUpper == null ? '' : String(detect.fixedUpper)
    form.fixedLower = detect.fixedLower == null ? '' : String(detect.fixedLower)
    form.periodCompare = (detect.periodCompare ?? '') as '' | PeriodCompareName
    form.periodOffsetDays = detect.periodOffsetDays == null
      ? '' : String(detect.periodOffsetDays)
    form.periodChangeThreshold = String(
      detect.periodChangeThreshold == null ? 30 : detect.periodChangeThreshold * 100)
  } catch {
    // 配置损坏时留空表单，让人重填而不是带错值保存
    notice.value = '原配置无法解析，已清空表单'
  }
}, { immediate: true })

function buildRequest(): CheckSaveRequest {
  return {
    tableId: props.table.id,
    name: form.name.trim(),
    columnName: needsColumn.value ? form.columnName : null,
    metricType: form.metricType,
    expression: isExpression.value ? form.expression.trim() : null,
    filter: isExpression.value && form.filter.trim() ? form.filter.trim() : null,
    periodCompare: form.periodCompare === '' ? null : form.periodCompare,
    periodChangeThreshold: form.periodCompare === ''
      ? null : Number(form.periodChangeThreshold) / 100,
    fixedUpper: form.fixedUpper.trim() === '' ? null : Number(form.fixedUpper),
    fixedLower: form.fixedLower.trim() === '' ? null : Number(form.fixedLower),
    periodOffsetDays: form.periodCompare !== '' && form.periodOffsetDays.trim() !== ''
      ? Number(form.periodOffsetDays) : null,
    direction: form.direction,
    caliber: form.caliber.trim(),
  }
}

/** 切换比较方式时清空自定义天数，让它回落到该方式的预设值。 */
watch(() => form.periodCompare, () => {
  form.periodOffsetDays = ''
})

/** 当前生效的参照天数（用于输入框的提示文案）。 */
const effectiveOffset = computed(() => {
  if (form.periodOffsetDays.trim() !== '') {
    return Number(form.periodOffsetDays)
  }
  return form.periodCompare === 'YOY' ? 7 : 1
})

async function save() {
  busy.value = true
  notice.value = ''
  try {
    const req = buildRequest()
    if (props.editing) {
      await updateCheck(props.editing.id, req)
    } else {
      await createCheck(req)
    }
    emit('saved')
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <form class="check-form" @submit.prevent="save">
    <h3 class="check-form__title">
      {{ editing ? `编辑检查：${editing.name}` : '新增检查' }}
    </h3>

    <p v-if="notice" class="note note-danger">{{ notice }}</p>

    <div class="grid">
      <label class="field">
        <span class="label">指标类型</span>
        <select v-model="form.metricType" class="input">
          <option v-for="m in METRIC_TYPES" :key="m.value" :value="m.value">
            {{ m.label }}
          </option>
        </select>
        <span class="field-note">
          {{ METRIC_TYPES.find((m) => m.value === form.metricType)?.hint }}
        </span>
      </label>

      <label class="field">
        <span class="label">检查名</span>
        <input v-model="form.name" class="input" placeholder="如：订单金额-人均" />
      </label>

      <!-- 列选择 -->
      <label v-if="needsColumn" class="field">
        <span class="label">列</span>
        <input
          v-model="form.columnName"
          class="input mono"
          placeholder="列名，如 region"
        />
        <span class="field-note">必须是这张表里真实存在的列名</span>
      </label>

      <!-- 自定义表达式 -->
      <template v-if="isExpression">
        <label class="field field--wide">
          <span class="label">SQL 表达式</span>
          <textarea
            v-model="form.expression"
            class="input mono"
            rows="3"
            placeholder="SUM(amount) / COUNT(DISTINCT user_id)"
          />
          <span class="field-note">
            只允许聚合表达式；只能引用本表；<b>不能写时间条件</b>（系统按计划注入）。
          </span>
        </label>

        <label class="field field--wide">
          <span class="label">过滤条件（可选）</span>
          <input
            v-model="form.filter"
            class="input mono"
            placeholder="status = 'PAID' AND region = '华东'"
          />
          <span class="field-note">
            附加在系统的 WHERE 之后。同样不能出现时间列。
          </span>
        </label>
      </template>

      <!-- 判定方向 -->
      <label class="field">
        <span class="label">关心哪一侧</span>
        <select v-model="form.direction" class="input">
          <option value="TWO_SIDED">两侧都关心</option>
          <option value="UPPER">只关心上涨</option>
          <option value="LOWER">只关心下跌</option>
        </select>
      </label>

      <label class="field">
        <span class="label">固定上限（可选）</span>
        <input
          v-model="form.fixedUpper"
          class="input mono"
          placeholder="超过即判异常"
        />
        <span class="field-note">
          业务硬约束：超过就直接报异常，<b>不看历史基线</b>。
          例：空值率填 0（必须为 0）、错误率填 0.01（不超过 1%）。
        </span>
      </label>

      <label class="field">
        <span class="label">固定下限（可选）</span>
        <input
          v-model="form.fixedLower"
          class="input mono"
          placeholder="低于即判异常"
        />
        <span class="field-note">
          同理，低于就报异常。例：行数填 1（不能为 0）、
          唯一值数填 100（至少 100 个）。
        </span>
      </label>

      <!-- 环比 / 同比 -->
      <label class="field">
        <span class="label">期间比较</span>
        <select v-model="form.periodCompare" class="input">
          <option value="">不做期间比较</option>
          <option value="MOM">环比（与上一期比）</option>
          <option value="YOY">同比（与上周同一天比）</option>
        </select>
        <span class="field-note">
          环比适合无明显周内节奏的指标；有周内节奏时用同比。
        </span>
      </label>

      <label v-if="form.periodCompare" class="field">
        <span class="label">参照日期（几 天前）</span>
        <input
          v-model="form.periodOffsetDays"
          class="input mono"
          inputmode="numeric"
          :placeholder="form.periodCompare === 'YOY' ? '7' : '1'"
        />
        <span class="field-note">
          留空则用预设（环比 1 天、同比 7 天）。
          可填 2（避开周末）、30（月趋势）、364（去年同周）等，范围 1–3650。
          当前：<b>{{ effectiveOffset }} 天前</b>
        </span>
      </label>

      <label v-if="form.periodCompare" class="field">
        <span class="label">变化阈值（%）</span>
        <input
          v-model="form.periodChangeThreshold"
          class="input mono"
          inputmode="decimal"
          placeholder="30"
        />
        <span class="field-note">超过这个百分比触发。30 = 变化超过三成</span>
      </label>

      <label class="field field--wide">
        <span class="label">
          口径
          <span class="required">必填</span>
        </span>
        <textarea
          v-model="form.caliber"
          class="input"
          rows="2"
          placeholder="这个指标在取数时的确切算法：时间范围、过滤条件、排除项"
        />
        <span class="field-note">
          本产品与问数各自维护建模，口径分叉必须可见而不是静默。
        </span>
      </label>
    </div>

    <div class="actions">
      <button class="btn btn-primary" type="submit" :disabled="busy">
        {{ busy ? '保存中…' : (editing ? '保存' : '创建检查') }}
      </button>
      <button class="btn btn-quiet" type="button" :disabled="busy" @click="emit('cancel')">
        取消
      </button>
    </div>
  </form>
</template>

<style scoped>
.check-form {
  padding: var(--space-4);
  border-radius: var(--radius-lg);
  background: var(--surface);
  box-shadow: var(--shadow-sm);
  margin-bottom: var(--space-3);
}

.check-form__title {
  font-size: var(--text-base);
  font-weight: 650;
  margin-bottom: var(--space-3);
}

.grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}

@media (max-width: 720px) {
  .grid { grid-template-columns: 1fr; }
}

.field {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.field--wide {
  grid-column: 1 / -1;
}

.label {
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-soft);
}

.required {
  color: var(--danger);
  margin-left: 4px;
}

textarea.input {
  resize: vertical;
  font-family: var(--font-mono);
  line-height: 1.55;
}

.actions {
  display: flex;
  gap: var(--space-2);
  margin-top: var(--space-4);
  padding-top: var(--space-3);
  border-top: 1px solid var(--line);
}
</style>
