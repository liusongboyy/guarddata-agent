<script setup lang="ts">
/**
 * 表接入向导。
 *
 * ## 三步，共用一次画像
 *
 * 1. 选数据源 + 选表（或填已接入过的表名）
 * 2. 画像预览：确认时间列 + 勾选建议检查 + 勾选维度候选
 * 3. 落库
 *
 * ADR-0005 要求「候选识别与建议检查推导在同一次画像里完成，不额外扫表」——
 * 所以第 2 步的三块内容来自**一个**接口调用。
 *
 * ## 画像会真扫一次业务库
 *
 * 按钮上写明。这不是无副作用的操作，人点之前该知道。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import {
  commitOnboard,
  listDatasources,
  listOnboardTables,
  previewOnboard,
} from '../api/guard'
import { errorMessage } from '../api/http'
import type {
  CheckDraft,
  ColumnView,
  Datasource,
  MetaTable,
  OnboardPreview,
  SuggestedCheck,
} from '../api/types'
import AsyncBlock from '../components/AsyncBlock.vue'

const router = useRouter()

// ── 步骤 ──
const step = ref<1 | 2>(1)

// ── 步骤 1：选表 ──
const datasources = ref<Datasource[]>([])
const datasourceId = ref<number | null>(null)
const tables = ref<MetaTable[]>([])
const tablesLoading = ref(false)
const tablesError = ref<unknown>(null)
const pickedTable = ref<MetaTable | null>(null)
const tableQuery = ref('')

// 快照表（无时间列）需要显式声明
const snapshot = ref(false)

/**
 * 画像读哪一天的前 7 天。
 *
 * 留空由后端用昨天。**数据往往滞后**（T+1 甚至更久），
 * 而写死"昨天"会让画像读到 0 行——那时维度候选全空，
 * 行为上看起来像"画像成功了"。
 */
const previewDay = ref('')

// ── ES 索引模式 ──
//
// ES 的"表"通常是一串按时间滚动的索引（sk_traffic_pos_day_20250801 …）。
// 只接入一个具体索引，监控就永远只在看那一天。
const esKind = ref<'' | 'WILDCARD' | 'DATED'>('')
const esTemplate = ref('')
const esDateFormat = ref('yyyyMMdd')

/** 当前数据源是不是 ES。 */
const isElasticsearch = computed(() =>
  datasources.value.find((d) => d.id === datasourceId.value)?.dbType === 'ELASTICSEARCH')

/** 选表后给一个通配符建议（人可改）。 */
watch(pickedTable, (t: MetaTable | null) => {
  if (!t || !isElasticsearch.value) {
    esKind.value = ''
    esTemplate.value = ''
    return
  }
  // 建议：剥掉末尾日期段补 *
  esKind.value = 'WILDCARD'
  esTemplate.value = suggestWildcard(t.name)
})

/**
 * 剥掉索引名末尾的日期段，补 *。
 *
 * **这只是建议**：名字本身带数字时会剥过头（filebeat-6.8.6-2026.09.02
 * 会变成 filebeat-*）。所以界面上必须让人看到并改写。
 */
function suggestWildcard(name: string): string {
  let end = name.length
  while (end > 0) {
    const c = name[end - 1]
    if (/\d/.test(c)) { end--; continue }
    if (/[_\-.]/.test(c) && end >= 2 && /\d/.test(name[end - 2])) { end--; continue }
    break
  }
  const prefix = name.slice(0, end)
  if (!prefix) return name + '*'
  return /[_\-.]$/.test(prefix) ? prefix + '*' : prefix + '_*'
}

// ── 步骤 2：画像 ──
const preview = ref<OnboardPreview | null>(null)
const previewLoading = ref(false)
const previewError = ref<unknown>(null)
const timeColumn = ref<string | null>(null)
const selectedChecks = ref<boolean[]>([])
const selectedDims = ref<boolean[]>([])
const busy = ref(false)
const notice = ref('')

const filteredTables = computed(() => {
  const q = tableQuery.value.trim().toLowerCase()
  if (!q) return tables.value
  return tables.value.filter((t) =>
    t.name.toLowerCase().includes(q) || (t.comment ?? '').toLowerCase().includes(q))
})

const cron = computed(() => '0 0 6 * * *')

onMounted(async () => {
  try {
    datasources.value = await listDatasources()
    const first = datasources.value.find((d) => d.enabled)
    if (first) {
      datasourceId.value = first.id
      await loadTables()
    }
  } catch (e) {
    notice.value = errorMessage(e)
  }
})

async function loadTables() {
  if (datasourceId.value == null) return
  tablesLoading.value = true
  tablesError.value = null
  pickedTable.value = null
  try {
    tables.value = await listOnboardTables(datasourceId.value)
  } catch (e) {
    tablesError.value = e
  } finally {
    tablesLoading.value = false
  }
}

function pickTable(t: MetaTable) {
  pickedTable.value = t
  snapshot.value = false
}

async function runPreview() {
  if (datasourceId.value == null || !pickedTable.value) return
  previewLoading.value = true
  previewError.value = null
  preview.value = null
  notice.value = ''
  try {
    const p = await previewOnboard({
      datasourceId: datasourceId.value,
      schema: pickedTable.value.schema,
      table: pickedTable.value.name,
      // 快照表按全表画像；有时间列时先用第一个候选
      timeColumn: snapshot.value ? null : (timeColumn.value ?? undefined),
      targetDay: previewDay.value || null,
    })
    preview.value = p
    // 默认时间列：候选里的第一个
    timeColumn.value = p.timeColumnCandidates[0]?.name ?? null
    // 默认勾选：建议检查全选（它们是系统推导的，人只需要删）
    selectedChecks.value = p.suggestedChecks.map(() => true)
    // 维度候选按 defaultSelected
    selectedDims.value = p.dimensionCandidates.map((d) => d.defaultSelected)
    step.value = 2
  } catch (e) {
    previewError.value = e
  } finally {
    previewLoading.value = false
  }
}

/** 切换时间列后要重画像——各列的去重数依赖分区。 */
async function onTimeColumnChange() {
  if (!preview.value) return
  await runPreview()
}

function toggleAllChecks(on: boolean) {
  selectedChecks.value = selectedChecks.value.map(() => on)
}

function toggleAllDims(on: boolean) {
  selectedDims.value = selectedDims.value.map(() => on)
}

const checkedCount = computed(
  () => selectedChecks.value.filter(Boolean).length)

const dimCount = computed(() => selectedDims.value.filter(Boolean).length)

function toDraft(s: SuggestedCheck): CheckDraft {
  return {
    name: s.name,
    columnName: s.columnName,
    metricJson: JSON.stringify({
      type: s.metricType,
      ...(s.unit ? { unit: s.unit } : {}),
    }),
    detectJson: JSON.stringify({ mode: 'AUTO' }),
    caliber: s.caliber,
    scheduleJson: JSON.stringify({
      cron: cron.value,
      timezone: 'Asia/Shanghai',
      windowOffset: -1,
    }),
  }
}

async function submit() {
  if (!preview.value || datasourceId.value == null) return
  if (!snapshot.value && !timeColumn.value) {
    notice.value = '请选择时间列，或勾选「没有时间列的纯快照表」'
    return
  }
  busy.value = true
  notice.value = ''
  try {
    const columns: ColumnView[] = preview.value.columns.map((c) => {
      const dimIdx = preview.value!.dimensionCandidates.findIndex(
        (d) => d.column === c.name)
      return {
        ...c,
        dimensionCandidate: dimIdx >= 0,
        dimensionRank: dimIdx >= 0 ? preview.value!.dimensionCandidates[dimIdx].rank : null,
        dimensionSelected: dimIdx >= 0 ? selectedDims.value[dimIdx] : false,
      }
    })

    await commitOnboard({
      datasourceId: datasourceId.value,
      schema: preview.value.schema,
      table: preview.value.table,
      label: pickedTable.value?.comment || null,
      comment: pickedTable.value?.comment || null,
      timeColumn: snapshot.value ? null : timeColumn.value,
      snapshot: snapshot.value,
      partitionMode: snapshot.value ? 'NONE' : 'RANGE',
      primaryKey: preview.value.columns.find((c) => c.primaryKey)?.name ?? null,
      columns,
      checks: preview.value.suggestedChecks
        .filter((_, i) => selectedChecks.value[i])
        .map(toDraft),
      // ES 的索引模式：保存后每次检查靠它定位索引
      esIndexKind: isElasticsearch.value && esKind.value ? esKind.value : null,
      esIndexTemplate: isElasticsearch.value && esTemplate.value ? esTemplate.value : null,
      esDateFormat: isElasticsearch.value && esKind.value === 'DATED'
        ? esDateFormat.value : null,
    })
    void router.push({ name: 'checks' })
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}

function back() {
  step.value = 1
  preview.value = null
  previewError.value = null
}

function fmtRatio(v: number): string {
  return `${(v * 100).toFixed(1)}%`
}
</script>

<template>
  <!--
    页头与 iam-platform 的「用户」页同构：标题与说明在左，动作为右。
    「返回」放在这里而不是页面底部——它是离开这一页的动作，
    与事件详情页的返回同一位置。
  -->
  <header class="page-head">
    <div class="page-head__text">
      <RouterLink :to="{ name: 'checks' }" class="back-link">
        <svg viewBox="0 0 16 16" aria-hidden="true">
          <path d="M9.5 3.5 5 8l4.5 4.5" fill="none" stroke="currentColor"
                stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" />
        </svg>
        检查
      </RouterLink>
      <h1 class="page-title">接入新表</h1>
      <p class="sub">
        选一张表，系统画像后给出建议检查与维度候选。确认即可开始监控。
      </p>
    </div>
  </header>

  <p v-if="notice" class="note note-danger">{{ notice }}</p>

  <!--
    步骤条。用连线把两步串起来：
    "现在在哪、还剩几步" 是这个页面唯一需要先回答的问题——
    接入有副作用（会产生检查与指标点），人需要知道自己还差多少才落地。
  -->
  <ol class="steps" aria-label="接入步骤">
    <li class="step" :class="{ 'step--on': step === 1, 'step--done': step === 2 }">
      <span class="step__num">
        <svg v-if="step === 2" viewBox="0 0 16 16" aria-hidden="true">
          <path d="m3.5 8.5 3 3 6-7" fill="none" stroke="currentColor"
                stroke-width="2" stroke-linecap="round" stroke-linejoin="round" />
        </svg>
        <template v-else>1</template>
      </span>
      <span class="step__text">
        <b class="step__label">选表</b>
        <span class="step__hint">接哪个库的哪张表</span>
      </span>
    </li>
    <li class="step-line" aria-hidden="true" />
    <li class="step" :class="{ 'step--on': step === 2 }">
      <span class="step__num">2</span>
      <span class="step__text">
        <b class="step__label">确认配置</b>
        <span class="step__hint">时间列、检查、维度</span>
      </span>
    </li>
  </ol>

  <!-- ── 步骤 1 ── -->
  <section v-if="step === 1" class="table-card">
    <div class="toolbar">
      <h2 class="card-title">选择数据源与表</h2>
      <span class="toolbar-meta">画像只读，不会写入业务库</span>
    </div>

    <div class="card-body">
      <div class="field">
        <span class="label">数据源</span>
        <select v-model="datasourceId" class="input" @change="loadTables">
          <option v-for="d in datasources" :key="d.id" :value="d.id">
            {{ d.name }}（{{ d.dbType }}）
          </option>
        </select>
      </div>

      <div class="field-row">
        <label class="field">
          <span class="label">画像日期</span>
          <input v-model="previewDay" class="input mono" type="date" :disabled="snapshot" />
        </label>
        <label class="check snapshot-check">
          <input v-model="snapshot" type="checkbox" />
          <span>
            没有时间列的纯快照表
            <em class="snapshot-check__warn">（每次检查全表扫描）</em>
          </span>
        </label>
      </div>

      <p class="field-note">
        画像会读这一天往前 <b>7 天</b>的数据。留空用昨天。
        <b>数据有滞后时一定要改这里</b>——否则画像读到 0 行，
        维度候选会是空的，而页面上看起来"画像成功了"。
      </p>

      <AsyncBlock :loading="tablesLoading" :error="tablesError" @retry="loadTables">
        <div class="table-picker">
          <div class="table-picker__head">
            <span class="label">选择表</span>
            <label class="toolbar-search">
              <svg viewBox="0 0 16 16" aria-hidden="true">
                <circle cx="7" cy="7" r="4.5" fill="none" stroke="currentColor" stroke-width="1.5" />
                <path d="m10.5 10.5 3 3" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
              </svg>
              <input
                v-model="tableQuery"
                type="search"
                placeholder="按表名或注释筛选…"
                aria-label="筛选表"
              />
              <button
                v-if="tableQuery"
                type="button"
                class="toolbar-search__clear"
                aria-label="清空筛选"
                @click="tableQuery = ''"
              >×</button>
            </label>
            <span class="count">{{ filteredTables.length }} 张</span>
          </div>

          <ul v-if="filteredTables.length > 0" class="table-list">
            <li v-for="t in filteredTables" :key="`${t.schema}.${t.name}`">
              <button
                type="button"
                class="table-row"
                :class="{ 'table-row--on': pickedTable?.name === t.name }"
                @click="pickTable(t)"
              >
                <span class="table-row__name mono">{{ t.name }}</span>
                <span v-if="t.schema" class="table-row__schema faint">{{ t.schema }}</span>
                <span class="table-row__comment">{{ t.comment || '（无注释）' }}</span>
                <span v-if="pickedTable?.name === t.name" class="table-row__tick" aria-hidden="true">✓</span>
              </button>
            </li>
          </ul>

          <p v-else class="table-picker__empty">
            没有可接入的表。可能是全部已接入，或该账号看不到任何表。
          </p>
        </div>
      </AsyncBlock>
    </div>

    <div class="actions">
      <span class="actions__hint">
        画像会查询一次业务库（近 7 天），不落库。
      </span>
      <div class="actions__btns">
        <RouterLink :to="{ name: 'checks' }" class="act">取消</RouterLink>
        <button
          class="act act-primary"
          type="button"
          :disabled="!pickedTable || previewLoading"
          @click="runPreview"
        >
          {{ previewLoading ? '画像中…（会查询一次业务库）' : '画像并预览' }}
        </button>
      </div>
    </div>
  </section>

  <!-- ── 步骤 2 ── -->
  <template v-else>
    <AsyncBlock :loading="previewLoading" :error="previewError" @retry="runPreview">
      <div v-if="preview" class="stack">
        <!-- 时间列 -->
        <section class="table-card">
          <div class="toolbar">
            <h2 class="card-title">时间列</h2>
            <span class="toolbar-meta">用于分区裁剪。不声明会让每次检查全表扫描。</span>
          </div>
        <div class="card-body">

          <p v-if="snapshot" class="note note-warn">
            已声明为快照表：每次检查都会全表扫描。确认这张表确实没有时间列。
          </p>
          <div v-else class="time-options">
            <label
              v-for="c in preview.timeColumnCandidates"
              :key="c.name"
              class="check"
              :class="{ 'check--on': timeColumn === c.name }"
            >
              <input
                v-model="timeColumn"
                type="radio"
                :value="c.name"
                @change="onTimeColumnChange"
              />
              <span class="mono">{{ c.name }}</span>
              <span class="faint tiny">{{ c.dataType }}</span>
            </label>
            <p v-if="preview.timeColumnCandidates.length === 0" class="note note-warn">
              没有识别出时间列。如果表里有日期字段，请先确认它的类型是 date/datetime；
              若确实没有，勾选上一步的「纯快照表」。
            </p>
          </div>
        
        </div>
      </section>

        <!-- 建议检查 -->
        <section class="table-card">
          <div class="toolbar">
            <h2 class="card-title">建议检查</h2>
            <span class="toolbar-meta">系统按画像推导，取消不合适的即可。</span>
            <span class="toolbar__spacer" />
            <span class="count">{{ checkedCount }} / {{ preview.suggestedChecks.length }}</span>
            <button class="act act-sm" type="button" @click="toggleAllChecks(true)">全选</button>
            <button class="act act-sm" type="button" @click="toggleAllChecks(false)">全不选</button>
          </div>
        <div class="card-body">

          <ul class="pick-list">
            <li v-for="(c, i) in preview.suggestedChecks" :key="c.name">
              <label class="pick" :class="{ 'pick--on': selectedChecks[i] }">
                <input v-model="selectedChecks[i]" type="checkbox" />
                <span class="pick__body">
                  <span class="pick__name">{{ c.name }}</span>
                  <span class="pick__why">{{ c.caliber }}</span>
                  <span class="pick__tags">
                    <span class="tag mono">{{ c.metricType }}</span>
                    <span v-if="c.columnName" class="tag mono">{{ c.columnName }}</span>
                  </span>
                </span>
              </label>
            </li>
          </ul>
        
        </div>
      </section>

        <!-- 维度候选 -->
        <section class="table-card">
          <div class="toolbar">
            <h2 class="card-title">分析维度</h2>
            <span class="toolbar-meta">归因时按这些维度下钻。留空则该表只能做数据层排查。</span>
            <span class="toolbar__spacer" />
            <span class="count">{{ dimCount }} / {{ preview.dimensionCandidates.length }}</span>
            <button class="act act-sm" type="button" @click="toggleAllDims(true)">全选</button>
            <button class="act act-sm" type="button" @click="toggleAllDims(false)">全不选</button>
          </div>
        <div class="card-body">

          <ul v-if="preview.dimensionCandidates.length > 0" class="pick-list">
            <li v-for="(d, i) in preview.dimensionCandidates" :key="d.column">
              <label class="pick" :class="{ 'pick--on': selectedDims[i] }">
                <input v-model="selectedDims[i]" type="checkbox" />
                <span class="pick__body">
                  <span class="pick__name mono">{{ d.column }}</span>
                  <span class="pick__why">{{ d.reason }}</span>
                  <span class="pick__tags">
                    <span class="tag">基数 {{ d.cardinality }}</span>
                    <span class="tag">不重复 {{ fmtRatio(d.distinctRatio) }}</span>
                  </span>
                </span>
              </label>
            </li>
          </ul>
          <p v-else class="note note-warn">
            这张表没有符合条件的维度候选（基数 2–50、非主键、非大对象）。
            不选维度也能接入，但出异常时只能给出「数据没进来」这类数据层结论，
            无法定位到具体切片。
          </p>
        
        </div>
      </section>

        <!-- ES 索引模式 -->
        <section v-if="isElasticsearch" class="table-card">
          <div class="toolbar">
            <h2 class="card-title">索引模式</h2>
            <span class="toolbar-meta">
              ES 的表通常是一串按时间滚动的索引。选通配符可以一次覆盖全部。
            </span>
          </div>
        <div class="card-body">

          <div class="field">
            <span class="label">模式</span>
            <select v-model="esKind" class="input">
              <option value="WILDCARD">通配符（推荐）——索引里有时间列时用</option>
              <option value="DATED">按日期展开——索引里没有时间列时用</option>
            </select>
          </div>

          <label v-if="esKind" class="field">
            <span class="label">
              {{ esKind === 'WILDCARD' ? '索引通配符' : '索引模板' }}
            </span>
            <input
              v-model="esTemplate"
              class="input mono"
              :placeholder="esKind === 'WILDCARD'
                ? 'sk_traffic_pos_day_*'
                : 'sk_traffic_pos_day_{date}'"
            />
            <span class="field-note">
              <template v-if="esKind === 'WILDCARD'">
                用一个 <code>*</code> 覆盖所有分片。检查时会原样使用，
                靠上面的时间列做过滤——<b>不怕日期算错</b>。
              </template>
              <template v-else>
                用 <code>{date}</code> 占位。检查时按业务时间填进去。
              </template>
              <b>建议值仅供参考</b>：索引名本身带数字时会被剥过头
              （如 filebeat-6.8.6-2026.09.02），请核对后再保存。
            </span>
          </label>

          <label v-if="esKind === 'DATED'" class="field">
            <span class="label">日期格式</span>
            <select v-model="esDateFormat" class="input">
              <option value="yyyyMMdd">yyyyMMdd（如 20250801）</option>
              <option value="yyyyww">yyyyww（ISO 年周，如 202520）</option>
              <option value="yyyy_MM_dd">yyyy_MM_dd（如 2026_09_01）</option>
              <option value="yyyy.MM.dd">yyyy.MM.dd（如 2026.09.02）</option>
            </select>
            <span class="field-note">
              年周用 ISO 周制：跨年周（12-29 ~ 01-04）会归到下一年。
              用日历年算会得到不存在的索引，而那时返回 0 行、不报错。
            </span>
          </label>
        
        </div>
      </section>

        <!-- 计划 -->
        <section class="table-card">
          <div class="toolbar">
            <h2 class="card-title">执行计划</h2>
          </div>
        <div class="card-body">
          <dl class="meta">
            <div>
              <dt>时间</dt>
              <dd class="mono">每天 06:00（Asia/Shanghai）</dd>
            </div>
            <div>
              <dt>业务时间</dt>
              <dd>检查前一天的分区</dd>
            </div>
            <div>
              <dt>cron</dt>
              <dd class="mono">{{ cron }}</dd>
            </div>
          </dl>
          <p class="field-note">
            cron 是 6 段（秒 分 时 日 月 周），不是 Unix 的 5 段。
          </p>
        
        </div>
      </section>

        <div class="actions">
          <span class="actions__hint">
            接入后会在「检查」页出现 {{ checkedCount }} 条检查，默认每天 06:00 执行。
          </span>
          <div class="actions__btns">
            <button class="act" type="button" :disabled="busy" @click="back">
              返回重选
            </button>
            <button class="act act-primary" type="button" :disabled="busy" @click="submit">
              {{ busy ? '接入中…' : `接入并创建 ${checkedCount} 条检查` }}
            </button>
          </div>
        </div>
      </div>
    </AsyncBlock>
  </template>
</template>

<style scoped>
/* ═══════════ 页头 ═══════════ */
.page-head {
  margin-bottom: var(--space-5);
}

.page-title {
  font-family: var(--font-display);
  font-size: var(--text-2xl);
  font-weight: 750;
  letter-spacing: -0.02em;
  line-height: 1.2;
}

.sub {
  max-width: 68ch;
  margin-top: var(--space-2);
  font-size: var(--text-sm);
  line-height: 1.65;
  color: var(--ink-soft);
}

.back-link {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  margin-bottom: var(--space-2);
  margin-left: -4px;
  padding: 3px 7px 3px 3px;
  border-radius: var(--radius-sm);
  color: var(--ink-soft);
  font-size: var(--text-xs);
  text-decoration: none;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.back-link svg {
  width: 14px;
  height: 14px;
}

.back-link:hover {
  background: var(--surface-sunk);
  color: var(--ink);
}

/* ── 步骤条 ──
 * 两步之间有连线：接入有副作用（会产生检查与指标点），
 * 人需要一眼看出"还剩几步才落地"。
 * 圆点用近黑实心表示当前步，完成后换成勾——不引入新颜色。
 */
.steps {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  list-style: none;
  margin: 0 0 var(--space-5);
  padding: 0;
}

.step {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  padding: 9px 16px 9px 10px;
  border-radius: var(--radius);
  background: var(--surface);
  box-shadow: var(--shadow-sm);
}

.step__num {
  display: grid;
  place-items: center;
  width: 24px;
  height: 24px;
  flex: none;
  border-radius: 50%;
  background: var(--surface-sunk);
  color: var(--ink-faint);
  font-family: var(--font-mono);
  font-size: 12px;
  font-weight: 700;
}

.step__num svg {
  width: 14px;
  height: 14px;
}

.step__text {
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.step__label {
  font-size: var(--text-sm);
  font-weight: 650;
  color: var(--ink-faint);
}

.step__hint {
  font-size: 0.625rem;
  color: var(--ink-faint);
}

/* 当前步：圆点近黑实心，文字转主色 */
.step--on .step__num {
  background: var(--ink);
  color: var(--paper);
}

.step--on .step__label {
  color: var(--ink);
}

.step--on .step__hint {
  color: var(--ink-soft);
}

/* 已完成：圆点显示勾，文字回到次要色（它不是当前焦点了） */
.step--done .step__num {
  background: var(--ok);
  color: #fff;
}

.step--done .step__label {
  color: var(--ink-soft);
}

.step-line {
  flex: 1;
  height: 1px;
  background: var(--line);
}

/* ── 卡片：与 iam-platform 的 table-card 同构 ── */
.table-card {
  margin-bottom: var(--space-3);
  background: var(--surface);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
  overflow: hidden;
}

/*
 * 卡片正文统一内边距。
 *
 * 不用 `.table-card > .field` 这类选择器逐个子元素打补丁：
 * 那样每加一种子元素就要记得补一条，漏了就是贴着卡片边缘。
 * 内容一律包进 .card-body，内边距只写一次。
 */
.card-body {
  padding: var(--space-4) var(--space-4) 0;
}

.card-body > :last-child {
  margin-bottom: 0;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
  padding: 13px 16px;
  border-bottom: 1px solid var(--line);
}

.card-title {
  font-size: var(--text-sm);
  font-weight: 650;
  color: var(--ink);
}

.toolbar-meta {
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

.toolbar__spacer {
  flex: 1;
}

.count {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  font-variant-numeric: tabular-nums;
}

/* ── 表单行 ── */
.field-row {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: var(--space-4);
  margin-bottom: var(--space-2);
}

.field-row > .field {
  flex: 0 1 220px;
  margin-bottom: 0 !important;
}

.field-row > .snapshot-check {
  margin-bottom: 6px;
}

/* ── 表选择 ── */
.snapshot-check {
  margin-bottom: var(--space-3);
}

.snapshot-check__warn {
  color: var(--warn-ink);
  font-style: normal;
  font-size: var(--text-xs);
}

.table-picker__head {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-2);
}

/* 卡片里的紧凑搜索框：与工具栏里的同一观感 */
.toolbar-search {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 260px;
  height: 30px;
  padding: 0 8px;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
  transition: box-shadow var(--duration-fast) var(--ease-out);
}

.toolbar-search:focus-within {
  box-shadow: var(--focus-ring);
}

.toolbar-search svg {
  flex: none;
  width: 12px;
  height: 12px;
  color: var(--ink-faint);
}

.toolbar-search input {
  flex: 1;
  min-width: 0;
  border: none;
  background: transparent;
  color: var(--ink);
  font-size: var(--text-xs);
  font-family: inherit;
  outline: none;
}

.toolbar-search input::-webkit-search-cancel-button {
  display: none;
}

.toolbar-search__clear {
  flex: none;
  width: 16px;
  height: 16px;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-faint);
  font-size: 13px;
  line-height: 1;
  cursor: pointer;
}

.toolbar-search__clear:hover {
  color: var(--ink);
}

/* 选中行右侧的对勾：比只靠底色更明确（尤其色觉障碍者） */
.table-row__tick {
  margin-left: auto;
  flex: none;
  color: var(--ink);
  font-weight: 700;
}

.table-picker__count {
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

.table-list {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 380px;
  overflow-y: auto;
  border: 1px solid var(--line);
  border-radius: var(--radius);
}

.table-row {
  display: flex;
  align-items: baseline;
  gap: var(--space-2);
  width: 100%;
  padding: var(--space-2) var(--space-3);
  border: none;
  border-bottom: 1px solid var(--line);
  background: transparent;
  text-align: left;
  transition: background-color var(--duration-fast) var(--ease-out);
}

.table-list li:last-child .table-row {
  border-bottom: none;
}

.table-row:hover {
  background: var(--surface-sunk);
}

.table-row--on {
  background: var(--accent-soft);
}

.table-row__name {
  font-size: var(--text-sm);
  font-weight: 600;
}

.table-row__schema {
  font-size: var(--text-xs);
}

.table-row__comment {
  flex: 1;
  min-width: 0;
  font-size: var(--text-xs);
  color: var(--ink-soft);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.table-picker__empty {
  padding: var(--space-5);
  text-align: center;
  font-size: var(--text-sm);
  color: var(--ink-faint);
}

/* ── 勾选列表 ── */
.pick-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: var(--space-2);
}

.pick {
  display: flex;
  align-items: flex-start;
  gap: var(--space-2);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius);
  cursor: pointer;
  transition:
    border-color var(--duration-fast) var(--ease-out),
    background-color var(--duration-fast) var(--ease-out);
}

.pick:hover {
  border-color: var(--line-strong);
}

.pick--on {
  border-color: color-mix(in srgb, var(--accent) 34%, var(--line));
  background: var(--accent-soft);
}

.pick input {
  margin-top: 3px;
  accent-color: var(--ink);
}

.pick__body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.pick__name {
  font-size: var(--text-sm);
  font-weight: 600;
}

.pick__why {
  font-size: var(--text-xs);
  color: var(--ink-soft);
  line-height: 1.55;
}

.pick__tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1);
  margin-top: 2px;
}

.time-options {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.time-options .check {
  cursor: pointer;
}

.time-options .check--on {
  border-color: color-mix(in srgb, var(--accent) 34%, var(--line));
  background: var(--accent-soft);
}

/* ── 底部动作 ── */
/* ── 底部操作区 ──
 * 左侧一句话说明"点下去会发生什么"，按钮在右。
 * 接入是一个有副作用的动作，按钮旁边写清代价比写"确定"有用。
 */
.actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3);
  margin-top: var(--space-4);
  padding: 14px 16px;
  border-radius: var(--radius-lg);
  background: var(--surface);
  box-shadow: var(--shadow-sm);
}

.actions__hint {
  flex: 1;
  min-width: 200px;
  font-size: var(--text-xs);
  line-height: 1.55;
  color: var(--ink-faint);
}

.actions__btns {
  display: flex;
  align-items: center;
  gap: 2px;
  flex: none;
}

/* ── 动作按钮：与 iam-platform 表格操作列的 .act 同一语汇 ── */
.act {
  display: inline-flex;
  align-items: center;
  padding: 6px 11px;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-soft);
  font-size: var(--text-sm);
  font-family: inherit;
  font-weight: 550;
  white-space: nowrap;
  text-decoration: none;
  cursor: pointer;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out),
    opacity var(--duration-fast) var(--ease-out);
}

.act:hover:not(:disabled) {
  background: var(--accent-soft);
  color: var(--ink);
}

.act:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.act-primary {
  background: var(--ink);
  color: var(--paper);
}

.act-primary:hover:not(:disabled) {
  background: var(--ink);
  color: var(--paper);
  opacity: 0.86;
}

/* 工具栏里的小按钮（全选 / 全不选） */
.act-sm {
  padding: 3px 8px;
  font-size: var(--text-xs);
}
</style>
