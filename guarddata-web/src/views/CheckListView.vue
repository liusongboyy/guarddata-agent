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
import { deleteCheck, listChecks, listTables, runCheck } from '../api/guard'
import { errorMessage } from '../api/http'
import type { Check, GuardTable, RunResult } from '../api/types'
import { formatTime, verdictStyle } from '../api/verdict'
import AsyncBlock from '../components/AsyncBlock.vue'
import CheckForm from '../components/CheckForm.vue'
import PageHeader from '../components/PageHeader.vue'
import Pagination from '../components/Pagination.vue'
import SearchBar from '../components/SearchBar.vue'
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

// ── 搜索与分页 ──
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

/** 表的显示名：优先中文注释，其次 label，最后物理名。 */
function tableTitle(t: GuardTable): string {
  return t.label || t.comment || t.tableName
}
</script>

<template>
  <PageHeader
    title="检查"
    description="每条检查是一个指标加一个判定方式。「立即执行」会真的查询一次业务库并产生指标点与判定——它不是保存，也不是连通性测试。"
  >
    <template #actions>
      <button class="btn btn-quiet" type="button" @click="openCreate" :disabled="!selectedTable">
        新增检查
      </button>
      <RouterLink :to="{ name: 'onboard' }" class="btn btn-primary">
        接入新表
      </RouterLink>
    </template>
  </PageHeader>

  <p v-if="notice" class="note note-danger">{{ notice }}</p>

  <div class="layout">
    <!-- 左：表清单 -->
    <aside class="tables" aria-labelledby="tables-heading">
      <div class="tables__head">
        <h2 id="tables-heading" class="tables__title">接入的表</h2>
        <span class="tables__count mono">{{ tables.length }}</span>
      </div>

      <AsyncBlock :loading="tablesLoading" :error="tablesError" @retry="loadTables">
        <ul v-if="tables.length > 0" class="tables__list">
          <li v-for="t in tables" :key="t.id">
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
              <span class="table-item__foot">
                <span class="state" :class="t.checkCount > 0 ? 'state-on' : 'state-off'">
                  {{ t.checkCount }} 条检查
                </span>
                <span v-if="t.snapshot" class="tag tag-warn">快照表</span>
              </span>
            </button>
          </li>
        </ul>

        <div v-else class="tables__empty">
          <p>还没有接入的表</p>
          <p class="tables__empty-hint">
            表接入向导在下一个版本提供。当前需要通过 SQL 建好
            <code>gd_table</code> 与 <code>gd_check</code>。
          </p>
        </div>
      </AsyncBlock>
    </aside>

    <!-- 右：选中表的检查 -->
    <section class="check-panel" aria-labelledby="checks-heading">
      <template v-if="selectedTable">
        <div class="check-panel__head">
          <div>
            <h2 id="checks-heading" class="check-panel__title">{{ tableTitle(selectedTable) }}</h2>
            <p class="check-panel__meta mono">
              {{ selectedTable.schemaName ? selectedTable.schemaName + '.' : ''
              }}{{ selectedTable.tableName }}
              <template v-if="selectedTable.timeColumn">
                · 时间列 <b>{{ selectedTable.timeColumn }}</b>
              </template>
              <template v-else>
                · <span class="check-panel__warn">未声明时间列</span>
              </template>
            </p>
          </div>
        </div>

        <CheckForm
          v-if="formState && selectedTable"
          :table="selectedTable"
          :editing="formState === 'new' ? null : formState"
          @saved="onSaved"
          @cancel="formState = null"
        />

        <SearchBar
          v-if="checks.length > 0"
          v-model="query"
          placeholder="搜索检查名、列名、指标或口径…"
          :filtered="filteredChecks.length"
          :total="checks.length"
        />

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

                <button
                  class="btn btn-quiet btn-sm"
                  type="button"
                  @click="openEdit(c)"
                >
                  编辑
                </button>
                <button
                  class="btn btn-danger btn-sm"
                  type="button"
                  @click="removeCheck(c)"
                >
                  删除
                </button>
                <button
                  class="btn btn-primary btn-sm"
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
.layout {
  display: grid;
  grid-template-columns: 268px minmax(0, 1fr);
  gap: var(--space-4);
  align-items: start;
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

.tables__list {
  list-style: none;
  margin: 0;
  padding: var(--space-2);
  max-height: calc(100dvh - 260px);
  overflow-y: auto;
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

/* ── 执行结果 ── */

.run {
  margin-top: var(--space-3);
  padding: var(--space-3);
  border-radius: var(--radius);
  background: var(--surface-sunk);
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
