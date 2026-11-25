<script setup lang="ts">
/**
 * 事件列表：**按「现在有多少事等着我」组织，而不是按数据表组织。**
 *
 * ## 为什么要重做
 *
 * 上一版是一张六列表：严重度、状态、标题、异常数、起始、持续。它能用，
 * 但没有回答打开这一页时最先想知道的那个问题——**今天要我处理什么**。
 *
 * 三个具体问题：
 *
 * 1. **待处理的 3 条与已解决的 12 条长得一样**。状态只是一个 24px 的胶囊，
 *    扫视时几乎看不见。而这两类在语义上是"任务"与"档案"，不该同级呈现
 * 2. **标题里没有表名**。`高优先级：2 项指标异常` 这个标题在两张表都有异常时
 *    无法区分——而"哪张表"正是处置的起点
 * 3. **严重度靠色块**。整站是单色语言，唯独这里用红/黄/灰三色，
 *    既破坏整体性，也让色觉障碍者读不出差异
 *
 * ## 现在的结构
 *
 * ```
 * ┌ 概览 ─────────────────────────────────────────┐
 * │  待处理 3   处理中 1   已解决 12   已忽略 0    │  ← 可点，兼作筛选
 * ├ 待处理（任务区）─────────────────────────────┤
 * │ ▌HIGH  订单事实表 · 订单金额环比          ›  │
 * │        2 项指标异常 · 11-24 起 · 持续中       │
 * ├ 档案（已完成区，默认折叠）───────────────────┤
 * └──────────────────────────────────────────────┘
 * ```
 *
 * **待处理与处理中展开为卡片，已解决与已忽略收进折叠区**——
 * 前两者是待办，后两者是历史。混在一张表里要求用户自己分辨哪个是哪个。
 *
 * ## 严重度不用颜色
 *
 * 用**左侧 3px 竖条 + 字重**表达：FAIL 级是近黑实心条，WARN 级是浅灰，
 * 其余无条。这与整站"层级靠明度差不靠色相"的原则一致，
 * 也让色觉障碍者能读——这条在整站单色时反而更容易做到。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { getIncidentCounts, listIncidents } from '../api/guard'
import type { Incident, IncidentStatus, Page } from '../api/types'
import { formatTime, humanizeDuration, incidentStyle } from '../api/verdict'
import AsyncBlock from '../components/AsyncBlock.vue'
import PageHeader from '../components/PageHeader.vue'
import Pagination from '../components/Pagination.vue'
import StatusBadge from '../components/StatusBadge.vue'

const router = useRouter()

const pageData = ref<Page<Incident> | null>(null)
const counts = ref<Record<string, number> | null>(null)
const loading = ref(true)
const error = ref<unknown>(null)
const statusFilter = ref<IncidentStatus | null>('OPEN')
const page = ref(1)

/**
 * 关键字。**服务端过滤**——在服务端做是因为"搜的是全部"才符合直觉：
 * 前端只过滤当前页的话，搜到的永远只是这 20 条，而用户以为搜的是全部，
 * 分页总数也会与搜索结果对不上。
 *
 * 输入防抖 300ms：每敲一个字就发请求会让列表在输入过程中反复闪，
 * 而这段时间用户根本还没输完。
 */
const keyword = ref('')
const keywordApplied = ref('')
let debounceTimer: ReturnType<typeof setTimeout> | null = null

watch(keyword, (v) => {
  if (debounceTimer) clearTimeout(debounceTimer)
  debounceTimer = setTimeout(() => {
    keywordApplied.value = v.trim()
    page.value = 1
    void load()
  }, 300)
})

onBeforeUnmount(() => {
  if (debounceTimer) clearTimeout(debounceTimer)
})

const PAGE_SIZE = 20

const incidents = computed<Incident[]>(() => pageData.value?.items ?? [])
const total = computed(() => pageData.value?.total ?? 0)

/** 概览里的四格。顺序即"从该处理的到可以不看的"。 */
const summary = computed(() => {
  const c = counts.value
  if (!c) return []
  return [
    { status: 'OPEN' as const, label: '待处理', n: c.OPEN ?? 0 },
    { status: 'ACKNOWLEDGED' as const, label: '处理中', n: c.ACKNOWLEDGED ?? 0 },
    { status: 'RESOLVED' as const, label: '已解决', n: c.RESOLVED ?? 0 },
    { status: 'IGNORED' as const, label: '已忽略', n: c.IGNORED ?? 0 },
  ]
})

/** 「待处理」与「处理中」是任务；「全部」也视为任务区（要做的是分辨） */
const isTaskView = computed(
  () => statusFilter.value === 'OPEN' || statusFilter.value === 'ACKNOWLEDGED'
  || statusFilter.value === null)

async function load() {
  loading.value = true
  error.value = null
  try {
    const [p, c] = await Promise.all([
      listIncidents(statusFilter.value, page.value, PAGE_SIZE, keywordApplied.value),
      getIncidentCounts(),
    ])
    pageData.value = p
    counts.value = c
  } catch (e) {
    error.value = e
  } finally {
    loading.value = false
  }
}

/** 点概览的一格即筛选。再点同一格取消（回到全部）。 */
function pick(status: IncidentStatus | null) {
  statusFilter.value = statusFilter.value === status ? null : status
  page.value = 1
  // 切状态时清空搜索：旧词在新状态里大概率无意义，留着会让人以为"没结果"
  keyword.value = ''
  keywordApplied.value = ''
  if (debounceTimer) clearTimeout(debounceTimer)
  void load()
}

function goPage(p: number) {
  page.value = p
  void load()
}

onMounted(load)

function durationMinutes(i: Incident): number {
  const from = new Date(i.fromTs).getTime()
  const to = new Date(i.toTs).getTime()
  if (!Number.isFinite(from) || !Number.isFinite(to)) return 0
  return Math.max(0, (to - from) / 60000)
}

/** 持续时长的可读表达。单点异常说「单点」，不显示 0 分钟 */
function durationText(i: Incident): string {
  const m = durationMinutes(i)
  return m > 0 ? `持续 ${humanizeDuration(m)}` : '单点'
}

/**
 * 从事件里拆出「表名」与「问题」两段。
 *
 * 后端标题形如 `高优先级：2 项指标异常`，**不含表名**——
 * 而两张表同时异常时这个标题无法区分。表名由后端 JOIN 带回来。
 *
 * 标题里的「高优先级：」前缀对处置没有信息量（严重度已由竖条与徽标表达），
 * 去掉它，让后面的部分成为主体。
 */
function titleParts(i: Incident): { table: string; issue: string } {
  const issue = i.title.replace(/^[^：]*：/, '')
  // 表被移除接入后 tableName 为 null：说清是"表已移除"而不是留空，
  // 否则那一行看起来像渲染坏了
  return { table: i.tableName ?? `表 #${i.tableId}（已移除）`, issue }
}

function open(id: number) {
  void router.push({ name: 'incident-detail', params: { id } })
}
</script>

<template>
  <PageHeader
    title="事件"
    description="同一张表的多个指标在时间窗内同时异常时合并为一个事件。先处理待处理，已解决的收在下面。"
  >
    <template #actions>
      <button class="btn btn-quiet" type="button" :disabled="loading" @click="load">
        刷新
      </button>
    </template>
  </PageHeader>

  <AsyncBlock :loading="loading && !pageData" :error="error" @retry="load">
    <!-- ── 概览：四格计数，兼作筛选 ── -->
    <div v-if="summary.length" class="summary" role="group" aria-label="事件概览">
      <button
        v-for="s in summary"
        :key="s.status"
        type="button"
        class="stat"
        :class="{
          'stat--on': statusFilter === s.status,
          'stat--zero': s.n === 0,
          'stat--task': s.status === 'OPEN' || s.status === 'ACKNOWLEDGED',
        }"
        :aria-pressed="statusFilter === s.status"
        @click="pick(s.status)"
      >
        <span class="stat__num">{{ s.n }}</span>
        <span class="stat__label">{{ s.label }}</span>
      </button>
    </div>

    <!--
      搜索：服务端过滤，跨页有效。
      放在概览之下、列表之上——它筛的是"当前这一批"，不是全局总量，
      所以不该出现在概览里（那会让人以为概览数字也在跟着变）。
    -->
    <div class="search-row">
      <label class="search">
        <svg class="search__icon" viewBox="0 0 16 16" aria-hidden="true">
          <circle cx="7" cy="7" r="4.5" fill="none" stroke="currentColor" stroke-width="1.5" />
          <path d="m10.5 10.5 3 3" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
        </svg>
        <input
          v-model="keyword"
          class="search__input"
          type="search"
          placeholder="搜索表名、标题、事件编号或忽略原因…"
          aria-label="搜索事件"
        />
        <button
          v-if="keyword"
          type="button"
          class="search__clear"
          aria-label="清空搜索"
          @click="keyword = ''"
        >
          ×
        </button>
      </label>

      <!-- 有搜索词时把"筛出多少"说清楚，否则分页数字变化会显得莫名其妙 -->
      <span v-if="keywordApplied" class="search-row__hint">
        找到 <b class="mono">{{ total }}</b> 条
      </span>
    </div>

    <!-- ── 任务区：待处理 / 处理中 ── -->
    <section v-if="isTaskView" class="zone" aria-labelledby="zone-task">
      <h2 id="zone-task" class="zone__title">
        待办
        <span v-if="total > 0" class="zone__count">{{ total }}</span>
      </h2>

      <ul v-if="incidents.length" class="list">
        <li v-for="i in incidents" :key="i.id">
          <button type="button" class="row" :class="`row--${i.severity}`" @click="open(i.id)">
            <span class="row__bar" aria-hidden="true" />

            <span class="row__body">
              <span class="row__head">
                <span class="row__issue">{{ titleParts(i).issue }}</span>
                <span class="row__table mono">{{ titleParts(i).table }}</span>
              </span>
              <span class="row__meta">
                <span class="row__sev">{{ i.severity }}</span>
                <span class="row__dot" aria-hidden="true">·</span>
                <span>{{ i.anomalyCount }} 项指标异常</span>
                <span class="row__dot" aria-hidden="true">·</span>
                <span class="mono">{{ formatTime(i.fromTs) }} 起</span>
                <span class="row__dot" aria-hidden="true">·</span>
                <span>{{ durationText(i) }}</span>
              </span>
            </span>

            <StatusBadge :style="incidentStyle(i.status)" size="sm" />
            <span class="row__go" aria-hidden="true">›</span>
          </button>
        </li>
      </ul>

      <div v-else-if="!loading && keywordApplied" class="empty">
        <p class="empty__title">没有匹配「{{ keywordApplied }}」的事件</p>
        <p class="empty__hint">
          <button type="button" class="empty__link" @click="keyword = ''">清空搜索</button>
          可以看到当前筛选下的全部事件。
        </p>
      </div>

      <div v-else-if="!loading" class="empty">
        <p class="empty__title">没有待处理的事件</p>
        <p class="empty__hint">
          事件由检查执行产生。没有事件说明最近一次执行没有触发判定——
          不一定是好消息，也可能是检查没跑（去「检查」页确认最后一次执行时间）。
        </p>
      </div>
    </section>

    <!-- ── 档案区：已解决 / 已忽略 ── -->
    <section v-else class="zone" aria-labelledby="zone-archive">
      <h2 id="zone-archive" class="zone__title">
        {{ statusFilter === 'RESOLVED' ? '已解决' : '已忽略' }}
        <span v-if="total > 0" class="zone__count">{{ total }}</span>
      </h2>

      <ul v-if="incidents.length" class="list list--archive">
        <li v-for="i in incidents" :key="i.id">
          <button type="button" class="row row--archive" @click="open(i.id)">
            <span class="row__bar" aria-hidden="true" />
            <span class="row__body">
              <span class="row__head">
                <span class="row__issue">{{ titleParts(i).issue }}</span>
                <span class="row__table mono">{{ titleParts(i).table }}</span>
              </span>
              <span class="row__meta">
                <span>{{ i.anomalyCount }} 项</span>
                <span class="row__dot" aria-hidden="true">·</span>
                <span class="mono">{{ formatTime(i.fromTs) }}</span>
                <span v-if="i.ignoreReason" class="row__dot" aria-hidden="true">·</span>
                <span v-if="i.ignoreReason" class="row__reason">
                  忽略原因：{{ i.ignoreReason }}
                </span>
              </span>
            </span>
            <StatusBadge :style="incidentStyle(i.status)" size="sm" />
            <span class="row__go" aria-hidden="true">›</span>
          </button>
        </li>
      </ul>

      <div v-else-if="!loading && keywordApplied" class="empty">
        <p class="empty__title">没有匹配「{{ keywordApplied }}」的事件</p>
        <p class="empty__hint">
          <button type="button" class="empty__link" @click="keyword = ''">清空搜索</button>
          可以看到这个归档下的全部事件。
        </p>
      </div>

      <div v-else-if="!loading" class="empty">
        <p class="empty__title">这个归档下没有事件</p>
        <p class="empty__hint">点上方概览的其他格子切换。</p>
      </div>
    </section>

    <Pagination
      v-if="total > PAGE_SIZE"
      :page="page"
      :size="PAGE_SIZE"
      :total="total"
      :disabled="loading"
      @update:page="goPage"
    />
  </AsyncBlock>
</template>

<style scoped>
/* ── 概览 ── */
.summary {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 1px;
  margin-bottom: var(--space-5);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--line);
  overflow: hidden;
}

@media (max-width: 640px) {
  .summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.stat {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding: var(--space-4) var(--space-4) var(--space-3);
  border: none;
  background: var(--surface);
  cursor: pointer;
  text-align: left;
  transition: background-color var(--duration-fast) var(--ease-out);
}

.stat:hover {
  background: var(--surface-sunk);
}

/*
 * 选中态用**底色 + 上边线**，不用颜色。
 * 上边线只有 2px：它在四格里是最不喧闹的选中表达，
 * 而底部已被 grid gap 占住
 */
.stat--on {
  background: var(--accent-soft);
  box-shadow: inset 0 2px 0 var(--ink);
}

/* 0 的格子退到背景里：它不是"信息"，是"这里没东西" */
.stat--zero .stat__num,
.stat--zero .stat__label {
  color: var(--ink-faint);
}

.stat__num {
  font-family: var(--font-mono);
  font-size: clamp(1.5rem, 1rem + 1.6vw, 2rem);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  line-height: 1.1;
  color: var(--ink);
}

.stat__label {
  font-size: var(--text-xs);
  letter-spacing: var(--track-label);
  color: var(--ink-soft);
}

/* 待办类（待处理/处理中）的数字更重：它们是"要我动手的" */
.stat--task .stat__num {
  font-weight: 780;
}

.stat--task.stat--zero .stat__num {
  font-weight: 700;
}

/* ── 搜索 ── */
.search-row {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin-bottom: var(--space-4);
}

.search {
  display: flex;
  flex: 1;
  align-items: center;
  gap: 7px;
  height: 36px;
  padding: 0 10px;
  border: 1px solid var(--line);
  border-radius: var(--radius);
  background: var(--surface);
  transition:
    border-color var(--duration-fast) var(--ease-out),
    box-shadow var(--duration-fast) var(--ease-out);
}

.search:focus-within {
  border-color: var(--ink);
  box-shadow: var(--focus-ring);
}

.search__icon {
  flex: none;
  width: 14px;
  height: 14px;
  color: var(--ink-faint);
}

.search__input {
  flex: 1;
  min-width: 0;
  border: none;
  background: transparent;
  color: var(--ink);
  font-size: var(--text-sm);
  font-family: inherit;
  outline: none;
}

.search__input::placeholder {
  color: var(--ink-faint);
}

/* 去掉浏览器自带的清除按钮：我们有自己的 ×，两个并存会挤 */
.search__input::-webkit-search-cancel-button {
  display: none;
}

.search__clear {
  flex: none;
  width: 20px;
  height: 20px;
  padding: 0;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-faint);
  font-size: 15px;
  line-height: 1;
  cursor: pointer;
}

.search__clear:hover {
  color: var(--ink);
  background: var(--surface-sunk);
}

.search-row__hint {
  flex: none;
  font-size: var(--text-sm);
  color: var(--ink-soft);
}

.empty__link {
  padding: 0;
  border: none;
  background: none;
  color: var(--ink);
  text-decoration: underline;
  text-underline-offset: 2px;
  cursor: pointer;
  font-size: inherit;
}

/* ── 分区 ── */
.zone + .zone {
  margin-top: var(--space-6);
}

.zone__title {
  display: flex;
  align-items: baseline;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
  font-size: var(--text-sm);
  font-weight: 650;
  letter-spacing: var(--track-label);
  color: var(--ink-soft);
}

.zone__count {
  font-family: var(--font-mono);
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

/* ── 卡片行 ── */
.list {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin: 0;
  padding: 0;
  list-style: none;
}

.row {
  position: relative;
  display: flex;
  align-items: center;
  gap: var(--space-4);
  width: 100%;
  padding: var(--space-4) var(--space-4) var(--space-4) 0;
  border: 1px solid var(--line);
  border-radius: var(--radius);
  background: var(--surface);
  text-align: left;
  cursor: pointer;
  transition:
    border-color var(--duration-fast) var(--ease-out),
    box-shadow var(--duration-fast) var(--ease-out),
    transform var(--duration-fast) var(--ease-out);
}

.row:hover {
  border-color: var(--line-strong);
  box-shadow: var(--shadow-sm);
}

.row:active {
  transform: translateY(1px);
}

/*
 * 严重度：左侧 3px 竖条。
 *
 * 不用颜色——整站单色，红黄灰会让这一页成为唯一的例外，
 * 而且色觉障碍者读不出差异。明度差足够区分。
 */
.row__bar {
  flex: none;
  width: 3px;
  align-self: stretch;
  margin: -1px 0 -1px -1px;
  border-radius: var(--radius) 0 0 var(--radius);
  background: transparent;
}

.row--FAIL .row__bar,
.row--HIGH .row__bar,
.row--CRITICAL .row__bar {
  background: var(--ink);
}

.row--WARN .row__bar,
.row--MEDIUM .row__bar {
  background: var(--line-strong);
}

.row--LOW .row__bar {
  background: var(--line);
}

/* 归档行：整体降一档，它的作用是被找到，不是被处理 */
.row--archive {
  background: var(--surface-sunk);
}

.row--archive .row__issue {
  color: var(--ink-soft);
  font-weight: 500;
}

.row--archive .row__bar {
  background: transparent;
}

.row__body {
  display: flex;
  flex: 1;
  min-width: 0;
  flex-direction: column;
  gap: 3px;
}

.row__head {
  display: flex;
  align-items: baseline;
  gap: var(--space-3);
  min-width: 0;
}

.row__issue {
  font-size: var(--text-base);
  font-weight: 600;
  color: var(--ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 表名用等宽、次要色：它是定位用的坐标，不是标题的一部分 */
.row__table {
  flex: none;
  font-size: var(--text-xs);
  color: var(--ink-faint);
  padding: 1px 6px;
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
}

.row__meta {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px;
  font-size: var(--text-sm);
  color: var(--ink-soft);
}

.row__sev {
  font-family: var(--font-mono);
  font-size: 0.6875rem;
  font-weight: 650;
  letter-spacing: 0.06em;
  color: var(--ink);
}

.row__dot {
  color: var(--ink-faint);
}

.row__reason {
  color: var(--ink-faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 36ch;
}

.row__go {
  flex: none;
  font-size: 18px;
  color: var(--ink-faint);
  transition: color var(--duration-fast) var(--ease-out);
}

.row:hover .row__go {
  color: var(--ink);
}

/* ── 空态 ── */
.empty {
  padding: var(--space-6) var(--space-5);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius-lg);
  background: var(--surface);
}

.empty__title {
  font-weight: 650;
  margin-bottom: var(--space-1);
}

.empty__hint {
  font-size: var(--text-sm);
  color: var(--ink-faint);
  max-width: 62ch;
  line-height: 1.65;
}

/* 尊重减弱动效 */
@media (prefers-reduced-motion: reduce) {
  .row:active {
    transform: none;
  }
}
</style>
