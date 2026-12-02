<script setup lang="ts">
/**
 * 检查页：先选表，再看这张表的检查。
 *
 * ## 为什么是「选表」而不是「输入表 id」
 *
 * 上一版要求人输入表 id。那不是"不够方便"，是**页面根本不能用**：
 * 人不知道有哪些表，更不知道 id 是几——除了直接查数据库的人，
 * 没人能从这个空白表单里填出正确的值。
 *
 * 现在：左边列出所有接入的表（带注释与检查数），点一个看它的检查。
 *
 * ## 「手工触发」在做什么
 *
 * 它会**真的去查一次业务库**，按当前配置算一遍指标点并给出判定。
 * 这不是"测试连通性"，也不是"保存配置"——它会产生一条指标点
 * （或一条异常）。按钮上写"立即执行"而不是"触发"，
 * 副标题写明它会查库，避免人以为这是个无副作用的操作。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { deleteCheck, getCheckSeries, listChecks, listTables, removeTable, runCheck } from '../api/guard'
import { errorMessage } from '../api/http'
import type { Check, GuardTable, MetricSeries, RunResult } from '../api/types'
import { formatTime, verdictStyle } from '../api/verdict'
import AsyncBlock from '../components/AsyncBlock.vue'
import BaselineChart from '../components/BaselineChart.vue'
import CheckForm from '../components/CheckForm.vue'
import Modal from '../components/Modal.vue'
import Pagination from '../components/Pagination.vue'
import StatusBadge from '../components/StatusBadge.vue'

// ── 表清单 ──
const tables = ref<GuardTable[]>([])
const tablesLoading = ref(true)
const tablesError = ref<unknown>(null)
const selectedId = ref<number | null>(null)

// ── 选中表的检查 ──
const checks = ref<Check[]>([])
const checksLoading = ref(false)
const checksError = ref<unknown>(null)

const busyId = ref<number | null>(null)
const notice = ref('')
const lastRuns = ref<Record<number, RunResult>>({})
/** 表单状态：null=不显示；'new'=新建；Check=编辑 */
const formState = ref<'new' | Check | null>(null)

/**
 * 表单组件的引用。
 *
 * 保存按钮在 Modal 的 footer 槽里，拿不到 form 的 submit 事件，
 * 所以通过 ref 调子组件的 save()。
 */
const checkFormRef = ref<{
  save: () => Promise<void>
  busy: boolean
  /** 试跑在表单内部触发（按钮在指标配置里），父组件只需透出忙碌态 */
  trying: boolean
} | null>(null)

/** 弹窗底部按钮的忙碌态：跟随子组件，避免两处状态不一致。 */
const formBusy = computed(() => checkFormRef.value?.busy ?? false)

async function submitForm() {
  await checkFormRef.value?.save()
}

/**
 * 基线视图：当前展开走势的那条检查。
 *
 * 一次只展开一条——同一页画多条折线会让纵轴量程无法调和
 * （行数上万、空值率 0~1，放一起两者都成直线）。
 */
const seriesOpen = ref<Check | null>(null)
const seriesData = ref<MetricSeries | null>(null)
const seriesLoading = ref(false)
const seriesError = ref<unknown>(null)
const seriesDays = ref(30)

async function openSeries(c: Check) {
  if (seriesOpen.value?.id === c.id) {
    // 再点一次收起
    seriesOpen.value = null
    seriesData.value = null
    return
  }
  seriesOpen.value = c
  seriesData.value = null
  seriesError.value = null
  seriesLoading.value = true
  try {
    seriesData.value = await getCheckSeries(c.id, seriesDays.value)
  } catch (e) {
    seriesError.value = e
  } finally {
    seriesLoading.value = false
  }
}

async function changeSeriesDays(d: number) {
  seriesDays.value = d
  if (seriesOpen.value) {
    seriesLoading.value = true
    seriesError.value = null
    try {
      seriesData.value = await getCheckSeries(seriesOpen.value.id, d)
    } catch (e) {
      seriesError.value = e
    } finally {
      seriesLoading.value = false
    }
  }
}

// ── 表清单的搜索与分页 ──
//
// 与右侧的检查列表**各自独立**：两个搜索框共用一份状态会让"我搜的是表还是检查"
// 变成要靠上下文猜的事，而猜错的表现是"搜了没结果"。
const tableQuery = ref('')
const tablePage = ref(1)
const TABLE_PAGE_SIZE = 8

/**
 * 数据源分组。
 *
 * <p>多库实例时"有哪些表"这个问题必须先回答"哪个库"，否则 20 张表平铺
 * 在一起看不出它们属于哪个集群。分组标签显示数据源名与类型。
 *
 * <p>**按数据源 id 分组而不是按名字**：两个库可以同名（不同环境）。
 */
interface DatasourceGroup {
  id: number
  name: string
  type: string
  count: number
}

const datasourceGroups = computed<DatasourceGroup[]>(() => {
  const m = new Map<number, DatasourceGroup>()
  for (const t of tables.value) {
    let g = m.get(t.datasourceId)
    if (!g) {
      g = {
        id: t.datasourceId,
        name: t.datasourceName ?? `数据源 #${t.datasourceId}（已移除）`,
        type: t.datasourceType ?? '',
        count: 0,
      }
      m.set(t.datasourceId, g)
    }
    g.count++
  }
  return [...m.values()].sort((a, b) => a.name.localeCompare(b.name, 'zh'))
})

/** 当前筛选的数据源；null = 全部 */
const datasourceFilter = ref<number | null>(null)

const filteredTables = computed<GuardTable[]>(() => {
  const q = tableQuery.value.trim().toLowerCase()
  return tables.value.filter((t) => {
    if (datasourceFilter.value != null && t.datasourceId !== datasourceFilter.value) {
      return false
    }
    if (!q) return true
    return tableTitle(t).toLowerCase().includes(q)
      || t.tableName.toLowerCase().includes(q)
      || (t.schemaName ?? '').toLowerCase().includes(q)
      || (t.datasourceName ?? '').toLowerCase().includes(q)
  })
})

const pagedTables = computed<GuardTable[]>(() => {
  const start = (tablePage.value - 1) * TABLE_PAGE_SIZE
  return filteredTables.value.slice(start, start + TABLE_PAGE_SIZE)
})

// 搜索或切数据源都回第一页：留在第 3 页而结果只有 1 页时会显示空白
watch(tableQuery, () => { tablePage.value = 1 })
watch(datasourceFilter, () => { tablePage.value = 1 })

// ── 检查列表的搜索与分页 ──
const query = ref('')
const page = ref(1)
const PAGE_SIZE = 10

/** 搜索：名称、列名、指标类型、口径。 */
const filteredChecks = computed<Check[]>(() => {
  const q = query.value.trim().toLowerCase()
  if (!q) return checks.value
  return checks.value.filter((c) => {
    let metric = ''
    try {
      metric = (JSON.parse(c.metricJson) as { type?: string }).type ?? ''
    } catch {
      // 配置损坏的检查仍可被搜索命中（按名称）
    }
    return c.name.toLowerCase().includes(q)
      || (c.columnName ?? '').toLowerCase().includes(q)
      || metric.toLowerCase().includes(q)
      || c.caliber.toLowerCase().includes(q)
  })
})

const pagedChecks = computed<Check[]>(() => {
  const start = (page.value - 1) * PAGE_SIZE
  return filteredChecks.value.slice(start, start + PAGE_SIZE)
})

/** 切换表时回第一页并清搜索。 */
function resetPaging() {
  page.value = 1
  query.value = ''
}

watch(query, () => { page.value = 1 })

const selectedTable = computed(
  () => tables.value.find((t) => t.id === selectedId.value) ?? null,
)

async function loadTables() {
  tablesLoading.value = true
  tablesError.value = null
  try {
    tables.value = await listTables()
    // 自动选中**检查最多的那张表**：人打开页面想看的是"有什么在跑"，
    // 而不是先做一次选择。选检查最多的而不是第一张——
    // 第一张可能是接入时顺手建的、根本没有检查
    if (selectedId.value == null && tables.value.length > 0) {
      const target = [...tables.value]
          .sort((a, b) => b.checkCount - a.checkCount || a.id - b.id)[0]
      await selectTable(target.id)
    }
  } catch (e) {
    tablesError.value = e
  } finally {
    tablesLoading.value = false
  }
}

/**
 * 移除接入。
 *
 * 写「移除接入」而不是「删除」：删的是接入登记，不是业务库里的表。
 * 有检查/异常/事件时后端会拒绝并说明原因——这里把原话显示出来，
 * 而不是把它包成一句「操作失败」。
 */
async function removeTableEntry(t: GuardTable) {
  const name = tableTitle(t)
  if (!window.confirm(
    `移除「${name}」的接入？\n\n`
    + '这只会移除本系统的接入登记与列快照，不会改动业务库里的表。\n'
    + '若它还有检查、异常或事件，后端会拒绝并告诉你还差什么。')) {
    return
  }
  notice.value = ''
  try {
    await removeTable(t.id)
    // 移除了当前选中的表：清掉右侧，避免停在一个已不存在的表上
    if (selectedId.value === t.id) {
      selectedId.value = null
      checks.value = []
    }
    await loadTables()
  } catch (e) {
    notice.value = errorMessage(e)
  }
}

async function selectTable(id: number) {
  selectedId.value = id
  resetPaging()
  checksLoading.value = true
  checksError.value = null
  checks.value = []
  try {
    checks.value = await listChecks(id)
  } catch (e) {
    checksError.value = e
  } finally {
    checksLoading.value = false
  }
}

onMounted(loadTables)

async function run(c: Check) {
  busyId.value = c.id
  notice.value = ''
  try {
    const r = await runCheck(c.id)
    lastRuns.value = { ...lastRuns.value, [c.id]: r }
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    busyId.value = null
  }
}

function lastRun(c: Check): RunResult | undefined {
  return lastRuns.value[c.id]
}

/** 从 metric_json 取类型。列表要显示"这条检查测什么"。 */
function openCreate() {
  if (!selectedTable.value) return
  formState.value = 'new'
}

function openEdit(c: Check) {
  formState.value = c
}

async function onSaved() {
  formState.value = null
  await selectTable(selectedId.value!)
}

async function removeCheck(c: Check) {
  if (!window.confirm(`删除检查「${c.name}」？\n\n有执行记录的检查不能删——应改为停用，停用会保留历史指标点。`)) {
    return
  }
  notice.value = ''
  try {
    await deleteCheck(c.id)
    await selectTable(selectedId.value!)
  } catch (e) {
    notice.value = errorMessage(e)
  }
}

function metricType(c: Check): string {
  try {
    const j = JSON.parse(c.metricJson) as { type?: string }
    return j.type ?? '—'
  } catch {
    return '配置损坏'
  }
}

/**
 * 全部接入表上的检查总数。
 *
 * 用每张表的 {@code checkCount} 相加——那是后端一次查询里算好的，
 * 不必再发请求。侧栏上已经显示了这个数，但那是**单表**的；
 * 这块要说的是"整个监控铺开了多少"。
 */
const totalCheckCount = computed(
  () => tables.value.reduce((sum, t) => sum + (t.checkCount ?? 0), 0))

/** 本次会话里执行过的检查数（按 checkId 去重）。 */
const runCount = computed(() => Object.keys(lastRuns.value).length)

/** 表的显示名：优先中文注释，其次 label，最后物理名。 */
function tableTitle(t: GuardTable): string {
  return t.label || t.comment || t.tableName
}
</script>

<template>
  <!--
    页头与 iam-platform 的「用户」页同构：标题与说明在左，动作在右。
    「接入新表」是主操作（这一步才开始产生检查），所以用 btn-primary。
  -->
  <header class="page-head">
    <div class="page-head__text">
      <h1 class="page-title">检查</h1>
      <p class="sub">
        每条检查是一个指标加一个判定方式。「立即执行」会真的查询一次业务库
        并产生指标点与判定——它不是保存，也不是连通性测试。
      </p>
    </div>
    <div class="page-head__actions">
      <button class="act" type="button" @click="openCreate" :disabled="!selectedTable">
        新增检查
      </button>
      <RouterLink :to="{ name: 'onboard' }" class="act act-primary">
        接入新表
      </RouterLink>
    </div>
  </header>

  <p v-if="notice" class="note note-danger">{{ notice }}</p>

  <!--
    概览四格：与「用户」页的 stats 同构。
    这四个数回答的是「监控铺开了多少、跑得怎么样」，
    而右侧的检查卡片回答「具体这一条怎么判」。
  -->
  <div class="stats">
    <div class="stat">
      <span class="stat-label">接入的表</span>
      <b class="stat-value">{{ tables.length }}</b>
      <span class="stat-meta">{{ datasourceGroups.length }} 个数据源</span>
    </div>
    <div class="stat">
      <span class="stat-label">检查总数</span>
      <b class="stat-value">{{ totalCheckCount }}</b>
      <span class="stat-meta">跨全部接入表</span>
    </div>
    <div class="stat">
      <span class="stat-label">当前表检查</span>
      <b class="stat-value">{{ checks.length }}</b>
      <!--
        meta 用固定短文案，表名放 title。
        原来直接把表名放这里——它是四格里最长的一串，而四格是等宽的，
        长文案会把那一格撑出视觉参差（溢出 even 会被截断成一串省略号）。
        表名在右侧检查区的工具栏里已经有了，这里不必重复。
      -->
      <span
        class="stat-meta"
        :title="selectedTable ? tableTitle(selectedTable) : undefined"
      >{{ selectedTable ? '当前选中表' : '未选择' }}</span>
    </div>
    <div class="stat">
      <span class="stat-label">本次已执行</span>
      <b class="stat-value">{{ runCount }}</b>
      <span class="stat-meta muted">点「立即执行」后计数</span>
    </div>
  </div>

  <div class="layout">
    <!-- 左：表清单 -->
    <aside class="tables" aria-labelledby="tables-heading">
      <div class="tables__head">
        <h2 id="tables-heading" class="tables__title">接入的表</h2>
        <!--
          搜索时显示「筛出 / 总数」而不是只显示筛出的数：
          只显示"3"会让人以为表少了，而它其实是"从 20 张里筛出 3 张"
        -->
        <span class="tables__count mono">
          {{ tableQuery && filteredTables.length !== tables.length
            ? `${filteredTables.length} / ${tables.length}` : tables.length }}
        </span>
      </div>

      <AsyncBlock :loading="tablesLoading" :error="tablesError" @retry="loadTables">
        <!--
          表一多就翻不动：20 张表时侧栏要滚很久，而"找那张订单表"是每天都做的事。
          搜索框放在列表正上方，与右侧检查列表的搜索同一位置语义。
        -->
        <label v-if="tables.length > 1" class="tables__search">
          <svg class="tables__search-icon" viewBox="0 0 16 16" aria-hidden="true">
            <circle cx="7" cy="7" r="4.5" fill="none" stroke="currentColor" stroke-width="1.5" />
            <path d="m10.5 10.5 3 3" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
          </svg>
          <input
            v-model="tableQuery"
            class="tables__search-input"
            type="search"
            placeholder="搜索表名或库名…"
            aria-label="搜索接入的表"
          />
          <button
            v-if="tableQuery"
            type="button"
            class="tables__search-clear"
            aria-label="清空搜索"
            @click="tableQuery = ''"
          >
            ×
          </button>
        </label>

        <!--
          数据源下拉筛选。
          
          之前是横向标签带，但库多时会挤成一行要横滚，而"筛选"是一个
          **离散选择**——下拉最贴合这个语义，也天然容纳长库名。
          只有一个库时整条隐藏（一个选项的筛选器只是噪音）。
        -->
        <div v-if="datasourceGroups.length > 1" class="ds-select-wrap">
          <svg class="ds-select__icon" viewBox="0 0 16 16" aria-hidden="true">
            <ellipse cx="8" cy="4" rx="5.5" ry="2.2" fill="none" stroke="currentColor" stroke-width="1.4" />
            <path d="M2.5 4v8c0 1.2 2.5 2.2 5.5 2.2s5.5-1 5.5-2.2V4"
                  fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" />
          </svg>
          <select
            v-model="datasourceFilter"
            class="ds-select"
            aria-label="按数据库筛选"
          >
            <option :value="null">全部数据库（{{ tables.length }} 张表）</option>
            <option v-for="g in datasourceGroups" :key="g.id" :value="g.id">
              {{ g.name }}{{ g.type ? ` · ${g.type}` : '' }}（{{ g.count }} 张）
            </option>
          </select>
          <svg class="ds-select__caret" viewBox="0 0 12 12" aria-hidden="true">
            <path d="M2.5 4.5 6 8l3.5-3.5" fill="none" stroke="currentColor"
                  stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
        </div>

        <ul v-if="filteredTables.length > 0" class="tables__list">
          <!--
            整行是一个 button（选中态与键盘可达性都靠它），
            移除按钮**不能嵌在里面**——button 套 button 是非法 HTML，
            浏览器会把内层挤出去。
            所以外层是 div.row-wrap，里面放"选择按钮 + 移除按钮"。
          -->
          <li v-for="t in pagedTables" :key="t.id" class="row-wrap">
            <button
              type="button"
              class="table-item"
              :class="{ 'table-item--on': selectedId === t.id }"
              :aria-current="selectedId === t.id ? 'true' : undefined"
              @click="selectTable(t.id)"
            >
              <span class="table-item__name">{{ tableTitle(t) }}</span>
              <span class="table-item__meta">
                <span class="mono">{{ t.tableName }}</span>
                <span v-if="t.schemaName" class="faint">· {{ t.schemaName }}</span>
              </span>
              <!-- 数据源标签只在「全部」视图下显示：已按某个源筛选时它是重复信息 -->
              <span v-if="datasourceFilter === null && datasourceGroups.length > 1"
                    class="table-item__ds mono">
                {{ t.datasourceName ?? `#${t.datasourceId}` }}
              </span>
              <span class="table-item__foot">
                <span class="state" :class="t.checkCount > 0 ? 'state-on' : 'state-off'">
                  {{ t.checkCount }} 条检查
                </span>
                <span v-if="t.snapshot" class="tag tag-warn">快照表</span>
              </span>
            </button>

            <!--
              移除按钮常驻但**很轻**（悬停才明显）：它是破坏性动作，
              不该与"选中这张表"竞争注意力。
              aria-label 带上表名——否则读屏软件只会念一串"移除"。
            -->
            <button
              type="button"
              class="table-item__remove"
              :aria-label="`移除「${tableTitle(t)}」的接入`"
              title="移除接入（不会改动业务库里的表）"
              @click.stop="removeTableEntry(t)"
            >
              移除
            </button>
          </li>
        </ul>

        <!-- 有表但搜不出来：说清是搜索没命中，而不是"没有表" -->
        <div v-else-if="tables.length > 0" class="tables__empty">
          <p>没有匹配「{{ tableQuery }}」的表</p>
          <p class="tables__empty-hint">
            <button type="button" class="tables__link" @click="tableQuery = ''">
              清空搜索
            </button>
            可以看到全部 {{ tables.length }} 张。
          </p>
        </div>

        <div v-else class="tables__empty">
          <p>还没有接入的表</p>
          <p class="tables__empty-hint">
            用「接入新表」把库里的表接进来，系统会先画像再推荐检查。
          </p>
          <RouterLink :to="{ name: 'onboard' }" class="btn btn-primary btn-sm">
            去接入
          </RouterLink>
        </div>
      </AsyncBlock>

      <div v-if="filteredTables.length > TABLE_PAGE_SIZE" class="tables__pager">
        <Pagination
          compact
          :page="tablePage"
          :size="TABLE_PAGE_SIZE"
          :total="filteredTables.length"
          :disabled="tablesLoading"
          @update:page="(p) => (tablePage = p)"
        />
      </div>
    </aside>

    <!-- 右：选中表的检查 -->
    <section class="check-panel" aria-labelledby="checks-heading">
      <template v-if="selectedTable">
        <!--
          检查区做成 table-card：标题、搜索、计数都在工具栏里，
          与「用户」页的 table-card 同构。多张卡片平铺时，工具栏给了
          它们一个共同的"表头"，而不是各自浮在空白里。
        -->
        <div class="check-card">
          <div class="toolbar">
            <h2 id="checks-heading" class="card-title">{{ tableTitle(selectedTable) }}</h2>
            <span class="mono table-ref">
              {{ selectedTable.schemaName ? selectedTable.schemaName + '.' : ''
              }}{{ selectedTable.tableName }}
            </span>
            <template v-if="selectedTable.timeColumn">
              <span class="toolbar-sep" aria-hidden="true">·</span>
              <span class="toolbar-meta">时间列 <b class="mono">{{ selectedTable.timeColumn }}</b></span>
            </template>
            <template v-else>
              <span class="toolbar-sep" aria-hidden="true">·</span>
              <span class="toolbar-warn">未声明时间列</span>
            </template>

            <span class="toolbar__spacer" />

            <label v-if="checks.length > 0" class="toolbar-search">
              <svg viewBox="0 0 16 16" aria-hidden="true">
                <circle cx="7" cy="7" r="4.5" fill="none" stroke="currentColor" stroke-width="1.5" />
                <path d="m10.5 10.5 3 3" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
              </svg>
              <input
                v-model="query"
                type="search"
                placeholder="搜索检查名、列名、指标…"
                aria-label="搜索检查"
              />
              <button
                v-if="query"
                type="button"
                class="toolbar-search__clear"
                aria-label="清空搜索"
                @click="query = ''"
              >×</button>
            </label>

            <span class="count">{{ filteredChecks.length }} / {{ checks.length }} 条</span>
          </div>
        </div>

        <!--
          检查表单做成弹窗。
          
          内联时它会插在工具栏与卡片列表之间，把列表顶下去——
          保存完页面跳一下，而人在填表时看不到自己要对照的那几条检查。
          弹窗把「正在编辑」与「已有列表」分成两层，列表留在背景里可对照。
        -->
        <Modal
          :open="formState !== null"
          :title="formState === 'new' ? '新增检查' : `编辑检查：${(formState as Check)?.name ?? ''}`"
          max-width="820px"
          @close="formState = null"
        >
          <CheckForm
            v-if="formState && selectedTable"
            ref="checkFormRef"
            :table="selectedTable"
            :editing="formState === 'new' ? null : formState"
            @saved="onSaved"
            @cancel="formState = null"
          />
          <template #footer>
            <div class="modal-foot">
              <button
                class="act"
                type="button"
                :disabled="formBusy"
                @click="formState = null"
              >取消</button>
              <button
                class="act act-primary"
                type="button"
                :disabled="formBusy"
                @click="submitForm"
              >{{ formBusy ? '保存中…' : (formState === 'new' ? '创建检查' : '保存') }}</button>
            </div>
          </template>
        </Modal>


        <AsyncBlock
          :loading="checksLoading"
          :error="checksError"
          @retry="selectTable(selectedTable.id)"
        >
          <div v-if="filteredChecks.length > 0" class="cards">
            <article v-for="c in pagedChecks" :key="c.id" class="card check-card">
              <header class="check-card__head">
                <h3 class="check-card__name">{{ c.name }}</h3>
                <span class="tag mono">{{ metricType(c) }}</span>
                <span v-if="c.columnName" class="tag mono">{{ c.columnName }}</span>
                <span v-if="!c.enabled" class="state state-off">已停用</span>
                <StatusBadge
                  v-if="lastRun(c)"
                  :style="verdictStyle(lastRun(c)!.status)"
                  size="sm"
                  dot
                />
                <span class="check-card__spacer" />

                <!--
                  与 iam-platform 表格操作列同一语汇：无边框文字按钮，
                  悬停才出色。删除用 act-danger（悬停才显危险色）。
                  「立即执行」稍有分量（加粗）——它是这张卡片的主操作，
                  但它会真查业务库，所以不用实心按钮：那会让人以为
                  点下去没有副作用。
                -->
                <button
                  class="act"
                  type="button"
                  :class="{ 'act-on': seriesOpen?.id === c.id }"
                  :aria-expanded="seriesOpen?.id === c.id"
                  @click="openSeries(c)"
                >
                  {{ seriesOpen?.id === c.id ? '收起走势' : '走势' }}
                </button>
                <button class="act" type="button" @click="openEdit(c)">编辑</button>
                <button class="act act-danger" type="button" @click="removeCheck(c)">删除</button>
                <button
                  class="act act-run"
                  type="button"
                  :disabled="busyId === c.id || !c.enabled"
                  :title="c.enabled
                    ? '立即查询一次业务库并给出判定'
                    : '检查已停用，不能执行'"
                  @click="run(c)"
                >
                  {{ busyId === c.id ? '执行中…' : '立即执行' }}
                </button>
              </header>

              <p class="check-card__caliber">{{ c.caliber }}</p>

              <dl class="meta check-card__meta">
                <div>
                  <dt>指标</dt>
                  <dd class="mono">{{ metricType(c) }}</dd>
                </div>
                <div>
                  <dt>范围</dt>
                  <dd>{{ c.kind }}{{ c.columnName ? ` · ${c.columnName}` : ' · 整表' }}</dd>
                </div>
                <div>
                  <dt>来源</dt>
                  <dd>{{ c.source === 'SUGGESTED' ? '系统建议' : '手工配置' }}</dd>
                </div>
              </dl>

              <!-- 执行结果 -->
              <div v-if="lastRun(c)" class="run">
                <!--
                  积累基线的进度要显式给出。

                  验收 A7 要求 UI 明确显示「积累基线中 (3/7)」——只说
                  「积累基线」而不给分母，用户不知道还要等多久，
                  会以为监控坏了或者这条检查根本没生效。
                  数据来自基线自身的说明（BaselineCalculator 会写 N/目标）。
                -->
                <p v-if="lastRun(c)!.status === 'OBSERVING'" class="run__observing">
                  <span class="run__observing-label">积累基线中</span>
                  <span class="run__observing-detail">{{ lastRun(c)!.baselineDesc }}</span>
                </p>

                <div class="run__facts">
                  <div class="run__fact">
                    <span class="run__label">采集值</span>
                    <span class="run__value mono">{{ lastRun(c)!.value ?? '—' }}</span>
                  </div>
                  <div class="run__fact">
                    <span class="run__label">基线</span>
                    <span class="run__value">{{ lastRun(c)!.baselineDesc }}</span>
                  </div>
                  <div class="run__fact">
                    <span class="run__label">业务时间</span>
                    <span class="run__value mono">{{ formatTime(lastRun(c)!.ts) }}</span>
                  </div>
                  <div class="run__fact">
                    <span class="run__label">指标点</span>
                    <span class="run__value">
                      {{ lastRun(c)!.metricPointWritten ? '已写入' : '未写入（该状态不判定）' }}
                    </span>
                  </div>
                </div>

                <p class="run__why">
                  <b>判定依据</b>{{ lastRun(c)!.triggeredBy }}
                </p>

                <p v-if="lastRun(c)!.anomalyId != null" class="run__anomaly">
                  已产生异常 #{{ lastRun(c)!.anomalyId }}，可在「事件」页处理。
                </p>

                <details class="run__sql">
                  <summary>这次实际执行的 SQL</summary>
                  <pre>{{ lastRun(c)!.sql }}</pre>
                </details>
              </div>

              <!--
                基线视图。放在执行结果之后：先看到"这一次的结果"，
                再问"那过去是什么样"——两段是同一个问题的两级。
              -->
              <div v-if="seriesOpen?.id === c.id" class="series">
                <div class="series__head">
                  <span class="series__title">指标走势</span>
                  <div class="seg">
                    <button
                      v-for="d in [7, 30, 90]"
                      :key="d"
                      type="button"
                      class="seg__item"
                      :class="{ 'seg__item--on': seriesDays === d }"
                      :disabled="seriesLoading"
                      @click="changeSeriesDays(d)"
                    >{{ d }} 天</button>
                  </div>
                  <span class="series__spacer" />
                </div>

                <AsyncBlock
                  :loading="seriesLoading"
                  :error="seriesError"
                  @retry="openSeries(c)"
                >
                  <BaselineChart v-if="seriesData" :series="seriesData" />
                  <p v-else-if="!seriesLoading" class="series__empty">
                    这条检查还没有指标点。点「立即执行」跑一次，或等调度器按计划执行。
                  </p>
                </AsyncBlock>
              </div>
            </article>
          </div>

          <div v-else-if="checks.length > 0" class="empty">
            <p class="empty__title">没有匹配「{{ query }}」的检查</p>
            <p class="empty__hint">清空搜索词可以看到全部 {{ checks.length }} 条检查。</p>
          </div>

          <div v-else class="empty">
            <p class="empty__title">这张表还没有检查</p>
            <p class="empty__hint">
              检查由接入向导根据画像自动推导（行数、空值率、唯一值数、延迟）。
              也可以用右上角的「新增检查」手工加一条——比如自定义表达式、
              或给已有指标配环比/同比。
            </p>
            <button class="btn btn-primary" type="button" @click="openCreate">
              新增检查
            </button>
          </div>

          <Pagination
            v-if="filteredChecks.length > PAGE_SIZE"
            :page="page"
            :size="PAGE_SIZE"
            :total="filteredChecks.length"
            @update:page="(p) => (page = p)"
          />
        </AsyncBlock>
      </template>

      <div v-else-if="!tablesLoading" class="empty">
        <p class="empty__title">从左边选一张表</p>
        <p class="empty__hint">
          检查按表组织——排查问题时的思路是「订单表怎么了」，
          而不是「所有检查怎么了」。
        </p>
      </div>
    </section>
  </div>
</template>

<style scoped>
/* ═══════════ 页头 ═══════════
 * 与 iam-platform 的「用户」页同构：标题与说明在左，动作在右。
 */
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  margin-bottom: var(--space-5);
}

.page-head__text {
  min-width: 0;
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

.page-head__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
  flex: none;
}

/*
 * 动作按钮：与 iam-platform 表格操作列的 .act 同一语汇。
 * 这一页的主内容是数据，带边框的按钮并排会让页头比内容还重。
 */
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

/* 卡片里的次主操作：字重略高，但仍无底色——它没有副作用 */
.act-on {
  background: var(--accent-soft);
  color: var(--ink);
}

.act-run {
  font-weight: 650;
  color: var(--ink);
}

.act-danger {
  color: var(--ink-soft);
}

.act-danger:hover:not(:disabled) {
  background: var(--danger-soft);
  color: var(--danger-ink);
}

.act-primary:hover:not(:disabled) {
  background: var(--ink);
  color: var(--paper);
  opacity: 0.86;
}

/* ── 概览四格 ── */
.stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: var(--space-5);
}

@media (max-width: 780px) {
  .stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.stat {
  display: flex;
  flex-direction: column;
  gap: 5px;
  /*
   * min-width: 0 是必须的。
   * grid 子项默认 min-width: auto —— 内容比轨道宽时会把轨道撑开，
   * 于是四格不再等宽，而 `.stat-meta` 的 ellipsis 也永远不会触发
   * （它没有可截断的宽度）。这是"某一格宽度不对"的常见成因。
   */
  min-width: 0;
  padding: 16px 18px;
  background: var(--surface);
  border-radius: var(--radius);
  box-shadow: var(--shadow-sm);
}

.stat-label {
  font-size: 0.6875rem;
  color: var(--ink-soft);
}

.stat-value {
  font-family: var(--font-mono);
  font-size: 1.5rem;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 700;
  line-height: 1;
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
}

.stat-meta {
  font-size: 0.625rem;
  color: var(--ink-faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stat-meta.muted {
  color: var(--ink-faint);
}

@media (max-width: 720px) {
  .page-head {
    flex-direction: column;
  }

  .page-head__actions {
    width: 100%;
  }
}

/*
 * 两栏比例。
 *
 * 之前是 `268px + 1fr`：左栏固定窄，而检查卡片很宽，于是右栏大片留白、
 * 左侧表名却被截断——两个区域的信息密度严重不匹配。
 *
 * 改成 `minmax(260px, 320px) + 1fr`，并在宽屏下**让左栏随内容伸到 320px**：
 * 表名与数据源标签需要那点宽度，而右栏仍是弹性的。
 *
 * 更根本的问题是**两个区域的量级不同**：表是"少数几个、点一下"，
 * 检查是"十几个、要读内容"。所以左栏不该与右栏平分视觉权重——
 * 它现在是贴着内容的卡片，而不是占满高度的面板（见 .tables 的 max-height）。
 */
.layout {
  display: grid;
  grid-template-columns: minmax(260px, 320px) minmax(0, 1fr);
  gap: var(--space-4);
  align-items: start;
}

/* 中等宽度：左栏收到下限，把空间让给检查卡片 */
@media (max-width: 1180px) {
  .layout {
    grid-template-columns: 260px minmax(0, 1fr);
  }
}

@media (max-width: 900px) {
  .layout {
    grid-template-columns: 1fr;
  }
}

.create-hint {
  display: flex;
  align-items: flex-start;
  gap: var(--space-3);
  margin-bottom: var(--space-4);
}

.create-hint__body {
  flex: 1;
  min-width: 0;
}

.create-hint__title {
  font-weight: 650;
  margin-bottom: var(--space-1);
}

.create-hint__text {
  font-size: var(--text-sm);
  line-height: 1.65;
  color: var(--ink-soft);
}

.create-hint__sql {
  margin-top: var(--space-3);
  font-size: var(--text-xs);
  line-height: 1.6;
}

.create-hint__note {
  margin-top: var(--space-2);
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

.create-hint__close {
  flex: none;
  width: 22px;
  height: 22px;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-faint);
  font-size: 16px;
  line-height: 1;
}

.create-hint__close:hover {
  background: var(--surface-sunk);
  color: var(--ink);
}

/* ── 左栏 ── */

.tables {
  border-radius: var(--radius-lg);
  background: var(--surface);
  box-shadow: var(--shadow-sm);
  overflow: hidden;
  min-width: 0;
  /* 贴内容高度，不拉满整列：表少的时候一整块空面板很占视觉 */
  position: sticky;
  top: var(--space-4);
}

.tables__head {
  display: flex;
  align-items: baseline;
  gap: var(--space-2);
  padding: var(--space-3) var(--space-4);
  border-bottom: 1px solid var(--line);
}

.tables__title {
  font-size: var(--text-sm);
  font-weight: 650;
}

.tables__count {
  margin-left: auto;
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

/*
 * 表清单的搜索框。
 *
 * 侧栏比右侧窄，用的是紧凑版：高度 32px、图标小一号、无外描边
 * （用底色区分，与顶栏导航的分段控件同一手法）。
 */
.tables__search {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: var(--space-2) var(--space-2) 0;
  padding: 0 8px;
  height: 32px;
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
  transition: box-shadow var(--duration-fast) var(--ease-out);
}

.tables__search:focus-within {
  box-shadow: var(--focus-ring);
}

.tables__search-icon {
  flex: none;
  width: 13px;
  height: 13px;
  color: var(--ink-faint);
}

.tables__search-input {
  flex: 1;
  min-width: 0;
  border: none;
  background: transparent;
  color: var(--ink);
  font-size: var(--text-sm);
  outline: none;
}

.tables__search-input::placeholder {
  color: var(--ink-faint);
}

/* 去掉浏览器自带的清除按钮：我们有自己的 ×，两个并存会挤 */
.tables__search-input::-webkit-search-cancel-button {
  display: none;
}

.tables__search-clear {
  flex: none;
  width: 18px;
  height: 18px;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-faint);
  font-size: 14px;
  line-height: 1;
  cursor: pointer;
}

.tables__search-clear:hover {
  color: var(--ink);
  background: var(--line);
}

.tables__list {
  list-style: none;
  margin: 0;
  padding: var(--space-2);
  max-height: calc(100dvh - 300px);
  overflow-y: auto;
}

/* ── 数据源下拉筛选 ── */
.ds-select-wrap {
  position: relative;
  display: flex;
  align-items: center;
  margin: var(--space-2) var(--space-2) 0;
}

.ds-select__icon {
  position: absolute;
  left: 9px;
  width: 13px;
  height: 13px;
  color: var(--ink-faint);
  pointer-events: none;
}

/*
 * 原生 select 保留（键盘、读屏、移动端的原生选择器都免费），
 * 只去掉系统外观再自己画图标与箭头。
 * 用 appearance: none 是唯一可靠的方式：各浏览器对 select 的
 * 默认样式覆盖方式不一致，只改 border/background 会留下系统箭头。
 */
.ds-select {
  width: 100%;
  height: 32px;
  padding: 0 26px 0 28px;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font-size: var(--text-sm);
  font-family: inherit;
  appearance: none;
  -webkit-appearance: none;
  cursor: pointer;
  text-overflow: ellipsis;
  transition:
    border-color var(--duration-fast) var(--ease-out),
    box-shadow var(--duration-fast) var(--ease-out);
}

.ds-select:hover {
  border-color: var(--line-strong);
}

.ds-select:focus-visible {
  outline: none;
  box-shadow: var(--focus-ring);
  border-color: var(--ink);
}

.ds-select__caret {
  position: absolute;
  right: 9px;
  width: 12px;
  height: 12px;
  color: var(--ink-faint);
  pointer-events: none;
}

/* 行容器：相对定位，让移除按钮浮在右上 */
.row-wrap {
  position: relative;
}

/* 移除按钮：常驻但极轻，悬停整行时才明显 */
.table-item__remove {
  position: absolute;
  top: 8px;
  right: 8px;
  padding: 2px 7px;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink-faint);
  font-size: 0.6875rem;
  opacity: 0;
  cursor: pointer;
  transition:
    opacity var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out),
    border-color var(--duration-fast) var(--ease-out);
}

.row-wrap:hover .table-item__remove,
.table-item__remove:focus-visible {
  opacity: 1;
}

.table-item__remove:hover {
  color: var(--danger-ink);
  border-color: var(--danger-soft);
  background: var(--danger-soft);
}

/* 键盘用户不依赖悬停：焦点在行内任何元素上时也显示 */
.row-wrap:focus-within .table-item__remove {
  opacity: 1;
}

/* 表项里的数据源标签：极轻，只在"全部"视图下起定位作用 */
.table-item__ds {
  display: block;
  margin-top: 1px;
  font-size: 0.6875rem;
  color: var(--ink-faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 分页是列表的附属：细上边线让它与列表分开，但不抢视线 */
.tables__pager {
  margin-top: var(--space-2);
  padding: var(--space-2) var(--space-3);
  border-top: 1px solid var(--line);
}

.tables__link {
  padding: 0;
  border: none;
  background: none;
  color: var(--ink);
  text-decoration: underline;
  text-underline-offset: 2px;
  cursor: pointer;
  font-size: inherit;
}

.table-item {
  display: flex;
  flex-direction: column;
  gap: 3px;
  width: 100%;
  padding: var(--space-2) var(--space-3);
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  text-align: left;
  transition: background-color var(--duration-fast) var(--ease-out);
}

.table-item:hover {
  background: var(--surface-sunk);
}

.table-item--on {
  background: var(--accent-soft);
}

.table-item__name {
  font-size: var(--text-sm);
  font-weight: 600;
  color: var(--ink);
  /* 给右上角的移除按钮让位：不避让时长表名会被按钮压住最后几个字 */
  padding-right: 46px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.table-item__meta {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.table-item__foot {
  display: flex;
  align-items: center;
  gap: var(--space-1);
  margin-top: 2px;
}

.tables__empty {
  padding: var(--space-5) var(--space-4);
  text-align: center;
  font-size: var(--text-sm);
}

.tables__empty-hint {
  margin-top: var(--space-2);
  font-size: var(--text-xs);
  color: var(--ink-faint);
  line-height: 1.6;
}

/* ── 右栏 ── */

/* 类名不能用 .checks —— chatdata 的 global.css 里那个类
   是"勾选项组"（display:flex），撞上之后右栏的子元素会并排。 */
.check-panel {
  /* 网格子项的默认 min-width 是 auto，内容宽时会撑破列宽 */
  min-width: 0;
}

/* ── 检查区的工具栏（与「用户」页的 table-card 同构） ── */
/* 弹窗底部：右对齐的两个按钮 */
.modal-foot {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: 2px;
}

.check-card {
  margin-bottom: var(--space-3);
  background: var(--surface);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
  overflow: hidden;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
  padding: 13px 16px;
}

.card-title {
  font-size: var(--text-sm);
  font-weight: 650;
  color: var(--ink);
}

/* 物理表名是一个「坐标」：等宽 + 浅底，与详情页的 crumb 同一手法 */
.table-ref {
  padding: 1px 6px;
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
  font-size: 0.6875rem;
  color: var(--ink-soft);
}

.toolbar-sep {
  color: var(--ink-faint);
  font-size: 0.6875rem;
}

.toolbar-meta {
  font-size: var(--text-xs);
  color: var(--ink-soft);
}

.toolbar-warn {
  font-size: var(--text-xs);
  color: var(--ink);
  font-weight: 600;
}

.toolbar__spacer {
  flex: 1;
}

/* 工具栏内的紧凑搜索：高度 30px，与计数同居一行 */
.toolbar-search {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 210px;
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

.count {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.check-panel__head {
  margin-bottom: var(--space-3);
}

.check-panel__title {
  font-family: var(--font-display);
  font-size: var(--text-xl);
  font-weight: 750;
  letter-spacing: -0.02em;
}

.check-panel__meta {
  margin-top: var(--space-1);
  font-size: var(--text-sm);
  color: var(--ink-soft);
}

.check-panel__warn {
  color: var(--warn-ink);
}

/* ── 检查卡片 ── */

.cards {
  display: grid;
  gap: var(--space-3);
}

/* 弹窗底部：右对齐的两个按钮 */
.modal-foot {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: 2px;
}

.check-card {
  padding: var(--space-4);
}

.check-card__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}

.check-card__name {
  font-size: var(--text-base);
  font-weight: 650;
}

.check-card__spacer {
  flex: 1;
}

.check-card__caliber {
  margin-top: var(--space-2);
  font-size: var(--text-sm);
  color: var(--ink-soft);
  line-height: 1.6;
}

.check-card__meta {
  margin-top: var(--space-3);
}

/* ── 基线视图 ── */
.series {
  margin-top: var(--space-3);
  padding-top: var(--space-3);
  border-top: 1px solid var(--line);
}

.series__head {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin-bottom: var(--space-3);
}

.series__title {
  font-size: var(--text-xs);
  font-weight: 650;
  letter-spacing: var(--track-label);
  color: var(--ink-soft);
}

.series__spacer {
  flex: 1;
}

/* 时段切换：与事件页的状态筛选同一套分段控件观感 */
.seg {
  display: flex;
  gap: 2px;
  padding: 2px;
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
}

.seg__item {
  padding: 3px 9px;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-soft);
  font-size: 11px;
  font-weight: 550;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.seg__item:hover:not(:disabled) {
  color: var(--ink);
}

.seg__item:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.seg__item--on {
  background: var(--surface);
  color: var(--ink);
  font-weight: 650;
  box-shadow: var(--shadow-sm);
}

.series__empty {
  padding: var(--space-4);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius);
  font-size: var(--text-sm);
  color: var(--ink-faint);
  text-align: center;
}

/* ── 执行结果 ── */

.run {
  margin-top: var(--space-3);
  padding: var(--space-3);
  border-radius: var(--radius);
  background: var(--surface-sunk);
}

/*
  积累基线中的横幅。

  用中性蓝（--observe 一族）而不是琥珀：这不是警告，
  是"还在等数据"这一中间态。用警告色会让人以为有问题。
*/
.run__observing {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  border-left: 3px solid var(--observe);
  background: var(--observe-soft);
}

.run__observing-label {
  font-size: var(--text-sm);
  font-weight: 600;
  color: var(--observe-ink);
}

.run__observing-detail {
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

.run__facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: var(--space-3);
}

.run__fact {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}

.run__label {
  font-size: var(--text-xs);
  letter-spacing: var(--track-label);
  color: var(--ink-faint);
}

.run__value {
  font-size: var(--text-sm);
  color: var(--ink);
  overflow-wrap: anywhere;
}

.run__why {
  margin-top: var(--space-3);
  font-size: var(--text-sm);
  color: var(--ink-soft);
}

.run__why b {
  margin-right: var(--space-2);
  color: var(--ink);
  font-weight: 600;
}

.run__anomaly {
  margin-top: var(--space-2);
  font-size: var(--text-sm);
  color: var(--fail-ink);
}

.run__sql {
  margin-top: var(--space-3);
}

.run__sql summary {
  font-size: var(--text-xs);
  color: var(--ink-soft);
  cursor: pointer;
}

.run__sql pre {
  margin-top: var(--space-2);
  max-height: 200px;
}

/* ── 空态 ── */

.empty {
  padding: var(--space-6) var(--space-5);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius-lg);
  text-align: center;
  background: var(--surface);
}

.empty__title {
  font-weight: 650;
  margin-bottom: var(--space-2);
}

.empty__hint {
  font-size: var(--text-sm);
  color: var(--ink-soft);
  max-width: 52ch;
  margin: 0 auto;
  line-height: 1.65;
}
</style>
