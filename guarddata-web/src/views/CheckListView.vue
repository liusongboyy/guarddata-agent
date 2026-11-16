<script setup lang="ts">
/**
 * 检查列表与手工触发。
 *
 * ## 为什么按表筛选
 *
 * 检查总是属于某张表，而人排查问题时的思路是"订单表怎么了"。
 * 后端接口也按 tableId 查（`/checks?tableId=`），所以页面需要一个表的入口。
 * M4 之前没有表管理页，这里用「输入表 id」过渡，M4 后半做接入向导时替换。
 */
import { onMounted, ref } from 'vue'
import { listChecks, runCheck } from '../api/guard'
import { errorMessage } from '../api/http'
import type { Check, RunResult } from '../api/types'
import { formatTime, verdictStyle } from '../api/verdict'
import AsyncBlock from '../components/AsyncBlock.vue'
import DataTable from '../components/DataTable.vue'
import PageHeader from '../components/PageHeader.vue'
import StatusBadge from '../components/StatusBadge.vue'

const tableIdInput = ref('')
const activeTableId = ref<number | null>(null)
const checks = ref<Check[]>([])
const loading = ref(false)
const error = ref<unknown>(null)
const busyId = ref<number | null>(null)
const notice = ref('')

/** 本次会话内每次手工执行的结果，按检查 id 索引。 */
const lastRuns = ref<Record<number, RunResult>>({})

async function load() {
  if (activeTableId.value == null) return
  loading.value = true
  error.value = null
  try {
    checks.value = await listChecks(activeTableId.value)
  } catch (e) {
    error.value = e
  } finally {
    loading.value = false
  }
}

function search() {
  const id = Number(tableIdInput.value.trim())
  if (!Number.isFinite(id) || id <= 0) {
    notice.value = '请输入有效的表 id（正整数）'
    return
  }
  notice.value = ''
  activeTableId.value = id
  void load()
}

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

/** 从 metric_json 里取 type，列表要显示"这条检查测什么"。 */
function metricType(c: Check): string {
  try {
    const j = JSON.parse(c.metricJson) as { type?: string }
    return j.type ?? '—'
  } catch {
    return '配置损坏'
  }
}

onMounted(() => {
  // 允许通过 ?tableId= 直接进入，便于从别处跳转
  const q = new URLSearchParams(window.location.search).get('tableId')
  if (q) {
    tableIdInput.value = q
    search()
  }
})
</script>

<template>
  <PageHeader
    title="检查"
    description="监控配置。每条检查是一个指标加一个判定方式，手工触发会真的查询业务库。"
  />

  <div class="toolbar">
    <label class="search">
      <span class="search__label">表 id</span>
      <input
        v-model="tableIdInput"
        class="input"
        inputmode="numeric"
        placeholder="如 1"
        @keyup.enter="search"
      />
    </label>
    <button class="btn" @click="search">载入检查</button>
    <span class="toolbar__hint">
      检查按表组织。表管理页（接入向导）在后续版本提供，当前用表 id 进入。
    </span>
  </div>

  <p v-if="notice" class="notice">{{ notice }}</p>

  <AsyncBlock :loading="loading" :error="error" @retry="load">
    <template v-if="activeTableId != null">
      <DataTable v-if="checks.length > 0">
        <template #head>
          <tr>
            <th>名称</th>
            <th style="width: 128px">指标</th>
            <th style="width: 84px">类型</th>
            <th style="width: 66px">启用</th>
            <th style="width: 108px">最近结果</th>
            <th style="width: 100px" />
          </tr>
        </template>
        <template #body>
          <tr v-for="c in checks" :key="c.id">
            <td>
              <span class="check-name">{{ c.name }}</span>
              <span class="check-caliber">{{ c.caliber }}</span>
            </td>
            <td><code>{{ metricType(c) }}</code></td>
            <td class="tiny faint">{{ c.kind }}{{ c.columnName ? ` · ${c.columnName}` : '' }}</td>
            <td class="tiny">{{ c.enabled ? '是' : '否' }}</td>
            <td>
              <template v-if="lastRun(c)">
                <StatusBadge :style="verdictStyle(lastRun(c)!.status)" size="sm" />
                <span class="run-time num">{{ formatTime(lastRun(c)!.ts) }}</span>
              </template>
              <span v-else class="faint tiny">未执行</span>
            </td>
            <td>
              <button
                class="link"
                :disabled="busyId === c.id"
                @click="run(c)"
              >
                {{ busyId === c.id ? '执行中…' : '执行' }}
              </button>
            </td>
          </tr>
        </template>
      </DataTable>

      <div v-else class="empty">
        <p class="empty__title">表 #{{ activeTableId }} 下没有检查</p>
        <p class="empty__hint">
          检查由接入向导自动推导（建议检查），当前版本需要先通过向导或 SQL 建好。
        </p>
      </div>

      <!-- 执行结果：展开显示实际 SQL 与判定依据 -->
      <section
        v-for="c in checks.filter((x) => lastRun(x))"
        :key="`run-${c.id}`"
        class="run-result"
      >
        <header class="run-result__head">
          <StatusBadge :style="verdictStyle(lastRun(c)!.status)" size="sm" />
          <span class="run-result__name">{{ c.name }}</span>
          <span class="run-result__spacer" />
          <span class="faint tiny">{{ lastRun(c)!.triggeredBy }}</span>
        </header>
        <dl class="run-result__facts">
          <dt>采集值</dt>
          <dd class="num">{{ lastRun(c)!.value ?? '—' }}</dd>
          <dt>基线</dt>
          <dd>{{ lastRun(c)!.baselineDesc }}</dd>
          <dt>指标点</dt>
          <dd>{{ lastRun(c)!.metricPointWritten ? '已写入' : '未写入（不判定的状态不写点）' }}</dd>
          <dt>异常</dt>
          <dd>{{ lastRun(c)!.anomalyId != null ? `已产生 #${lastRun(c)!.anomalyId}` : '无' }}</dd>
        </dl>
        <details class="run-result__sql">
          <summary>实际执行的 SQL</summary>
          <pre>{{ lastRun(c)!.sql }}</pre>
        </details>
      </section>
    </template>

    <div v-else class="empty">
      <p class="empty__title">选择一张表</p>
      <p class="empty__hint">
        输入表 id 后载入它的检查列表。检查按表组织，因为排查问题的思路是
        「订单表怎么了」，而不是「所有检查怎么了」。
      </p>
    </div>
  </AsyncBlock>
</template>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  margin-bottom: var(--sp-3);
  flex-wrap: wrap;
}

.search {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
}

.search__label {
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

.toolbar__hint {
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

.input {
  border: 1px solid var(--line-strong);
  border-radius: 2px;
  background: var(--surface);
  color: var(--ink);
  padding: 4px 8px;
  font: inherit;
  font-size: var(--text-sm);
  font-family: var(--font-mono);
  width: 100px;
}

.notice {
  padding: var(--sp-2) var(--sp-3);
  margin-bottom: var(--sp-3);
  background: var(--accent-soft);
  border: 1px solid var(--line);
  border-radius: 2px;
  font-size: var(--text-sm);
}

.check-name {
  display: block;
  font-weight: 550;
}

.check-caliber {
  display: block;
  font-size: var(--text-xs);
  color: var(--ink-faint);
  max-width: 52ch;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.run-time {
  display: block;
  font-size: var(--text-xs);
  color: var(--ink-faint);
}

.run-result {
  margin-top: var(--sp-3);
  border: 1px solid var(--line);
  border-left: 2px solid var(--line-strong);
  border-radius: var(--radius);
  background: var(--surface);
  padding: var(--sp-3);
}

.run-result__head {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  margin-bottom: var(--sp-2);
}

.run-result__name {
  font-weight: 550;
  font-size: var(--text-sm);
}

.run-result__spacer { flex: 1; }

.run-result__facts {
  display: grid;
  grid-template-columns: max-content 1fr;
  gap: 2px var(--sp-3);
  margin: 0 0 var(--sp-2);
  font-size: var(--text-sm);
}

.run-result__facts dt { color: var(--ink-faint); }
.run-result__facts dd { margin: 0; }

.run-result__sql summary {
  font-size: var(--text-xs);
  color: var(--accent);
  cursor: pointer;
}

.run-result__sql pre {
  margin-top: var(--sp-2);
  max-height: 220px;
}

.btn {
  border: 1px solid var(--line-strong);
  background: var(--surface);
  color: var(--ink);
  padding: 3px 12px;
  border-radius: 2px;
  font-size: var(--text-sm);
}

.btn:hover { background: var(--surface-sunk); }

.link {
  border: none;
  background: none;
  padding: 0;
  color: var(--accent);
  font-size: var(--text-sm);
}

.link:hover:not(:disabled) { text-decoration: underline; }
.link:disabled { opacity: 0.5; cursor: not-allowed; }

.empty {
  padding: var(--sp-7) var(--sp-5);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius-lg);
  text-align: center;
}

.empty__title { font-weight: 550; margin-bottom: var(--sp-1); }

.empty__hint {
  font-size: var(--text-sm);
  color: var(--ink-faint);
  max-width: 48ch;
  margin: 0 auto;
}
</style>
