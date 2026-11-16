<script setup lang="ts">
/**
 * 事件列表。
 *
 * ## 搜索与筛选在同一行
 *
 * 上一版把状态筛选放在输入框外面，两者各自占一行，加上"共 N 条"
 * 挤成了三块漂浮的控件。现在统一进一个搜索栏：
 * 搜索框（可清空）+ 状态分段控件 + 右侧条数。
 *
 * ## 搜索是前端过滤
 *
 * 事件按状态分页取（每页 20 条），搜索只在**当前页**内过滤。
 * 这是刻意的：跨页搜索需要服务端支持，而"我在这一页里找那条事件"
 * 是更常见的用法。条数显示成 `M / N` 明确告诉人"这是筛出来的"。
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { listIncidents } from '../api/guard'
import type { Incident, IncidentStatus, Page } from '../api/types'
import {
  formatTime,
  humanizeDuration,
  incidentStyle,
  severityStyle,
} from '../api/verdict'
import AsyncBlock from '../components/AsyncBlock.vue'
import DataTable from '../components/DataTable.vue'
import PageHeader from '../components/PageHeader.vue'
import Pagination from '../components/Pagination.vue'
import SearchBar from '../components/SearchBar.vue'
import StatusBadge from '../components/StatusBadge.vue'

const router = useRouter()

const pageData = ref<Page<Incident> | null>(null)
const loading = ref(true)
const error = ref<unknown>(null)
const statusFilter = ref<IncidentStatus | null>('OPEN')
const page = ref(1)
const query = ref('')

const PAGE_SIZE = 20

/** 后端给的是当前页的原始数据；搜索在它上面做前端过滤。 */
const allItems = computed<Incident[]>(() => pageData.value?.items ?? [])
const total = computed(() => pageData.value?.total ?? 0)

const incidents = computed<Incident[]>(() => {
  const q = query.value.trim().toLowerCase()
  if (!q) return allItems.value
  return allItems.value.filter((i) =>
    i.title.toLowerCase().includes(q)
    || String(i.id).includes(q)
    || (i.ignoreReason ?? '').toLowerCase().includes(q),
  )
})

const FILTERS: { value: IncidentStatus | null; label: string }[] = [
  { value: 'OPEN', label: '待处理' },
  { value: 'ACKNOWLEDGED', label: '处理中' },
  { value: 'RESOLVED', label: '已解决' },
  { value: 'IGNORED', label: '已忽略' },
  { value: null, label: '全部' },
]

async function load() {
  loading.value = true
  error.value = null
  try {
    pageData.value = await listIncidents(statusFilter.value, page.value, PAGE_SIZE)
  } catch (e) {
    error.value = e
  } finally {
    loading.value = false
  }
}

/** 切筛选回第一页并清空搜索——旧的搜索词在新状态下大概率无意义。 */
function pick(status: IncidentStatus | null) {
  statusFilter.value = status
  page.value = 1
  query.value = ''
  void load()
}

function goPage(p: number) {
  page.value = p
  query.value = ''
  void load()
}

onMounted(load)

function durationMinutes(i: Incident): number {
  const from = new Date(i.fromTs).getTime()
  const to = new Date(i.toTs).getTime()
  if (!Number.isFinite(from) || !Number.isFinite(to)) return 0
  return Math.max(0, (to - from) / 60000)
}

function open(id: number) {
  void router.push({ name: 'incident-detail', params: { id } })
}
</script>

<template>
  <PageHeader
    title="事件"
    description="需要人处理的数据质量问题。同一张表的多个指标在时间窗内同时异常时合并为一个事件。"
  />

  <SearchBar
    v-model="query"
    placeholder="搜索事件标题、编号或忽略原因…"
    :filtered="incidents.length"
    :total="allItems.length"
  >
    <template #filters>
      <div class="seg" role="group" aria-label="按状态筛选">
        <button
          v-for="f in FILTERS"
          :key="String(f.value)"
          type="button"
          class="seg__item"
          :class="{ 'seg__item--on': statusFilter === f.value }"
          :aria-pressed="statusFilter === f.value"
          @click="pick(f.value)"
        >
          {{ f.label }}
        </button>
      </div>
    </template>
  </SearchBar>

  <AsyncBlock :loading="loading" :error="error" @retry="load">
    <DataTable v-if="incidents.length > 0" interactive>
      <template #head>
        <tr>
          <th style="width: 80px">严重度</th>
          <th style="width: 88px">状态</th>
          <th>事件</th>
          <th style="width: 68px" class="right">异常</th>
          <th style="width: 168px">起始</th>
          <th style="width: 104px">持续</th>
        </tr>
      </template>
      <template #body>
        <tr v-for="i in incidents" :key="i.id" @click="open(i.id)">
          <td><StatusBadge :style="severityStyle(i.severity)" size="sm" dot /></td>
          <td><StatusBadge :style="incidentStyle(i.status)" size="sm" /></td>
          <td>
            <span class="title">{{ i.title }}</span>
            <span v-if="i.ignoreReason" class="ignore-reason">
              忽略原因：{{ i.ignoreReason }}
            </span>
          </td>
          <td class="num right">{{ i.anomalyCount }}</td>
          <td class="num faint time-cell">{{ formatTime(i.fromTs) }}</td>
          <td class="num faint duration-cell">
            {{ durationMinutes(i) > 0 ? humanizeDuration(durationMinutes(i)) : '单点' }}
          </td>
        </tr>
      </template>
    </DataTable>

    <!-- 有数据但筛不出来：说清是搜索没命中，而不是"没有事件" -->
    <div v-else-if="!loading && allItems.length > 0" class="empty">
      <p class="empty__title">没有匹配「{{ query }}」的事件</p>
      <p class="empty__hint">搜索只在当前页内进行。清空搜索词，或翻到其它页再试。</p>
    </div>

    <div v-else-if="!loading" class="empty">
      <p class="empty__title">
        {{ statusFilter === 'OPEN' ? '当前没有待处理的事件' : '这个筛选下没有事件' }}
      </p>
      <p class="empty__hint">
        事件由检查执行产生。若还没有任何事件，先确认「检查」页里的检查已经跑过。
      </p>
    </div>

    <Pagination
      v-if="total > 0"
      :page="page"
      :size="PAGE_SIZE"
      :total="total"
      :disabled="loading"
      @update:page="goPage"
    />
  </AsyncBlock>
</template>

<style scoped>
/* 状态筛选做成分段控件，与顶栏导航同一套观感 */
.seg {
  display: flex;
  gap: 2px;
  padding: 3px;
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
}

.seg__item {
  padding: 4px 11px;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-soft);
  font-size: 12px;
  font-weight: 550;
  white-space: nowrap;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.seg__item:hover {
  color: var(--ink);
}

.seg__item--on {
  background: var(--surface);
  color: var(--accent-deep);
  font-weight: 650;
  box-shadow: var(--shadow-sm);
}

.title {
  display: block;
  color: var(--ink);
  font-weight: 500;
}

/* 时间戳放不进一行时换行，而不是截断成「2026-11-15 05...」—— 
   省略号把最关键的小时分钟吃掉了 */
.time-cell {
  white-space: normal;
  overflow-wrap: anywhere;
  line-height: 1.45;
}

.duration-cell {
  white-space: nowrap;
}

.ignore-reason {
  display: block;
  font-size: var(--text-xs);
  color: var(--ink-faint);
  margin-top: 1px;
}

.empty {
  padding: var(--space-7) var(--space-5);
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
  color: var(--ink-faint);
  max-width: 48ch;
  margin: 0 auto;
  line-height: 1.65;
}
</style>
