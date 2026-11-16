<script setup lang="ts">
/**
 * 事件列表。
 *
 * 默认只显示待处理（OPEN）：**打开系统时最先要看的是"有什么要处理"**，
 * 而把已解决的混进来会让列表变长、真正的待办被淹没。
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
import StatusBadge from '../components/StatusBadge.vue'

const router = useRouter()

const pageData = ref<Page<Incident> | null>(null)
const loading = ref(true)
const error = ref<unknown>(null)
const statusFilter = ref<IncidentStatus | null>('OPEN')
const page = ref(1)

/** 每页条数。固定 20：事件列表的行高较大，一屏放得下就是好的分页粒度。 */
const PAGE_SIZE = 20

const incidents = computed<Incident[]>(() => pageData.value?.items ?? [])
const total = computed(() => pageData.value?.total ?? 0)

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

/**
 * 切筛选时回第一页。
 *
 * 不回的话：在第 3 页切到"已忽略"，而那个状态只有 2 条，
 * 于是打开一个空页——用户会以为"已忽略里什么都没有"。
 */
function pick(status: IncidentStatus | null) {
  statusFilter.value = status
  page.value = 1
  void load()
}

function goPage(p: number) {
  page.value = p
  void load()
}

onMounted(load)

/** 事件持续时长（分钟）。人看到"持续 6 小时"比看到两个时间戳更容易判断严重性。 */
function durationMinutes(i: Incident): number {
  const from = new Date(i.fromTs).getTime()
  const to = new Date(i.toTs).getTime()
  if (!Number.isFinite(from) || !Number.isFinite(to)) return 0
  return Math.max(0, (to - from) / 60000)
}

const summary = computed(() => {
  if (loading.value || error.value) return ''
  if (total.value === 0) {
    return statusFilter.value === 'OPEN'
      ? '当前没有待处理的事件'
      : '这个筛选下没有事件'
  }
  return ''
})
</script>

<template>
  <PageHeader
    title="事件"
    description="需要人处理的数据质量问题。同一张表的多个指标在时间窗内同时异常时合并为一个事件。"
  />

  <div class="filters" role="group" aria-label="按状态筛选">
    <button
      v-for="f in FILTERS"
      :key="String(f.value)"
      type="button"
      class="chip"
      :class="{ 'chip--on': statusFilter === f.value }"
      :aria-pressed="statusFilter === f.value"
      @click="pick(f.value)"
    >
      {{ f.label }}
    </button>
    <span class="filters__spacer" />
    <span v-if="summary" class="filters__summary">{{ summary }}</span>
  </div>

  <AsyncBlock :loading="loading" :error="error" @retry="load">
    <DataTable v-if="incidents.length > 0" interactive>
      <template #head>
        <tr>
          <th style="width: 76px">严重度</th>
          <th style="width: 88px">状态</th>
          <th>事件</th>
          <th style="width: 68px" class="right">异常数</th>
          <th style="width: 118px">起始</th>
          <th style="width: 84px">持续</th>
        </tr>
      </template>
      <template #body>
        <tr
          v-for="i in incidents"
          :key="i.id"
          @click="router.push({ name: 'incident-detail', params: { id: i.id } })"
        >
          <td>
            <StatusBadge :style="severityStyle(i.severity)" size="sm" />
          </td>
          <td>
            <StatusBadge :style="incidentStyle(i.status)" size="sm" />
          </td>
          <td>
            <span class="title">{{ i.title }}</span>
            <span v-if="i.ignoreReason" class="ignore-reason">
              忽略原因：{{ i.ignoreReason }}
            </span>
          </td>
          <td class="num right">{{ i.anomalyCount }}</td>
          <td class="num faint">{{ formatTime(i.fromTs) }}</td>
          <td class="num faint">
            {{ durationMinutes(i) > 0 ? humanizeDuration(durationMinutes(i)) : '单点' }}
          </td>
        </tr>
      </template>
    </DataTable>

    <div v-else-if="!loading" class="empty">
      <p class="empty__title">没有事件</p>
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
.filters {
  display: flex;
  align-items: center;
  gap: var(--sp-1);
  margin-bottom: var(--sp-3);
}

.filters__spacer {
  flex: 1;
}

.filters__summary {
  font-size: var(--text-sm);
  color: var(--ink-faint);
}

.chip {
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--ink-soft);
  padding: 3px 11px;
  border-radius: 999px;
  font-size: var(--text-sm);
  transition: all var(--dur-fast) var(--ease);
}

.chip:hover {
  border-color: var(--line-strong);
  color: var(--ink);
}

.chip--on {
  background: var(--ink);
  border-color: var(--ink);
  color: var(--paper);
  font-weight: 550;
}

.title {
  display: block;
  color: var(--ink);
  font-weight: 500;
}

.ignore-reason {
  display: block;
  font-size: var(--text-xs);
  color: var(--ink-faint);
  margin-top: 1px;
}

/* 数字列右对齐。**表头与单元格都要右对齐**——
   只对齐单元格会让表头偏左，看起来像两列错位。
   用 :deep 是因为 th/td 在 DataTable 里，scoped 属性不会穿透子组件内部
   （插槽内容虽然带父作用域 id，但 th 本身来自父模板——这里显式处理更稳妥）。 */
.right,
:deep(th.right),
:deep(td.right) {
  text-align: right;
}

.empty {
  padding: var(--sp-7) var(--sp-5);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius-lg);
  text-align: center;
}

.empty__title {
  font-weight: 550;
  margin-bottom: var(--sp-1);
}

.empty__hint {
  font-size: var(--text-sm);
  color: var(--ink-faint);
  max-width: 46ch;
  margin: 0 auto;
}
</style>
