<script setup lang="ts">
/**
 * 事件详情：异常清单 + 归因阶梯 + 处理动作。
 *
 * ## 归因不自动跑
 *
 * 它每个维度两条 GROUP BY，跟着页面打开自动触发意味着每次刷新都在扫业务库。
 * 所以：读缓存；没算过就显示"还没归因"+ 一个按钮。
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import {
  getAttribution,
  getIncident,
  reportFalsePositive,
  runAttribution,
  transitionIncident,
  type IncidentAction,
} from '../api/guard'
import { errorMessage } from '../api/http'
import type { Anomaly, Attribution, Finding, HypothesisBundle, Incident, IncidentDetail } from '../api/types'
import {
  attributionStyle,
  confidenceStyle,
  deviationColor,
  formatDeviation,
  formatScore,
  formatTime,
  humanizeDuration,
  incidentStyle,
  severityStyle,
} from '../api/verdict'
import AsyncBlock from '../components/AsyncBlock.vue'
import FindingCard from '../components/FindingCard.vue'
import HypothesisList from '../components/HypothesisList.vue'
import StatusBadge from '../components/StatusBadge.vue'

const route = useRoute()
const incidentId = computed(() => Number(route.params.id))

const detail = ref<IncidentDetail | null>(null)
const attribution = ref<Attribution | null>(null)
const loading = ref(true)
const error = ref<unknown>(null)
const busy = ref(false)
const notice = ref('')

/** 归因 findings 解析结果。解析失败不影响页面——归因是增强。 */
const findings = computed<Finding[]>(() => {
  const raw = attribution.value?.findingsJson
  if (!raw) return []
  try {
    const parsed = JSON.parse(raw) as Finding[]
    return Array.isArray(parsed) ? parsed : []
  } catch {
    return []
  }
})

/**
 * 模型写的假设。
 *
 * <p>解析失败时返回 null 而不是空 bundle——界面据此区分
 * 「没有假设」与「假设数据坏了」，那是两件不同的事。
 */
const hypotheses = computed<HypothesisBundle | null>(() => {
  const raw = attribution.value?.hypothesesJson
  if (!raw) return null
  try {
    return JSON.parse(raw) as HypothesisBundle
  } catch {
    return null
  }
})

async function load() {
  loading.value = true
  error.value = null
  try {
    detail.value = await getIncident(incidentId.value)
    attribution.value = await getAttribution(incidentId.value)
  } catch (e) {
    error.value = e
  } finally {
    loading.value = false
  }
}

onMounted(load)

async function doTransition(action: IncidentAction, reason?: string) {
  busy.value = true
  notice.value = ''
  try {
    await transitionIncident(incidentId.value, action, reason)
    await load()
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}

async function ignore() {
  const reason = window.prompt('忽略原因（必填）：')
  if (reason == null) return
  if (!reason.trim()) {
    notice.value = '忽略必须填写原因——否则之后没人知道当初为什么忽略'
    return
  }
  await doTransition('IGNORE', reason.trim())
}

async function falsePositive() {
  const reason = window.prompt('为什么这是误报？（可留空）') ?? ''
  busy.value = true
  notice.value = ''
  try {
    notice.value = await reportFalsePositive(incidentId.value, reason || undefined)
    await load()
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}

async function attribute() {
  busy.value = true
  notice.value = ''
  try {
    attribution.value = await runAttribution(incidentId.value)
  } catch (e) {
    notice.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}

function durationOf(i: IncidentDetail): string {
  const from = new Date(i.incident.fromTs).getTime()
  const to = new Date(i.incident.toTs).getTime()
  if (!Number.isFinite(from) || !Number.isFinite(to)) return '—'
  const m = Math.max(0, (to - from) / 60000)
  return m > 0 ? humanizeDuration(m) : '单点'
}

/**
 * 事件标题去掉「高优先级：」前缀。
 *
 * 严重度已由竖条与徽标表达，前缀只是重复——而它占掉了标题最前面的位置，
 * 那里应该放真正描述问题的话。
 */
function issueOf(i: Incident): string {
  return i.title.replace(/^[^：]*：/, '')
}

function anomalyTitle(a: Anomaly): string {
  return a.monitoringFailure ? '监控失效' : a.kind
}

/**
 * 概览四格：异常总数 / 最高严重度 / 覆盖指标 / 时间跨度。
 *
 * 与 iam-platform 的「用户」页同一结构（stats + table-card）：
 * 先给四个能一眼读完的数字，再给明细表。
 * 这四个数回答的是"这件事有多大"，而明细表回答"具体哪里"。
 */
const stats = computed(() => {
  const d = detail.value
  if (!d) return null
  const order: Record<string, number> = { HIGH: 3, MEDIUM: 2, LOW: 1 }
  let top = ''
  let topRank = 0
  for (const a of d.anomalies) {
    const r = order[a.severity] ?? 0
    if (r > topRank) { topRank = r; top = a.severity }
  }
  // 「覆盖指标」数的是不同的指标类型，不是异常条数：
  // 三条同类型的异常说的是同一个问题
  const kinds = new Set(d.anomalies.map((a) => a.kind))
  return {
    total: d.anomalies.length,
    top: top || '—',
    kinds: kinds.size,
    span: durationOf(d),
  }
})
</script>
<template>
  <AsyncBlock :loading="loading" :error="error" @retry="load">
    <div v-if="detail">
      <!--
        页头：标题 + 副标题 + 右侧动作。
        结构与 iam-platform 的「用户」页一致（page-head + 右侧主操作）——
        两个管理台并排看时不该像两个系统。
      -->
      <header class="page-head">
        <div class="page-head__text">
          <!--
            返回放在左上角、标题之上。
            原来在页面最底部——而"回列表"是**离开**这一页的动作，
            用户做出这个决定时不该先滚到底。
            左上角也是浏览器"后退"在视觉上的对应位置。
          -->
          <RouterLink :to="{ name: 'incidents' }" class="back-link">
            <svg viewBox="0 0 16 16" aria-hidden="true">
              <path d="M9.5 3.5 5 8l4.5 4.5" fill="none" stroke="currentColor"
                    stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" />
            </svg>
            事件列表
          </RouterLink>

          <h1 class="page-title">{{ issueOf(detail.incident) }}</h1>
          <p class="sub">
            <span class="crumb mono">{{ detail.incident.tableName ?? `表 #${detail.incident.tableId}` }}</span>
            <span class="crumb-sep" aria-hidden="true">·</span>
            <span class="mono">事件 #{{ detail.incident.id }}</span>
            <span class="crumb-sep" aria-hidden="true">·</span>
            <span>{{ formatTime(detail.incident.fromTs) }} 起</span>
          </p>
        </div>

        <div class="page-head__actions">
          <StatusBadge :style="severityStyle(detail.incident.severity)" />
          <StatusBadge :style="incidentStyle(detail.incident.status)" />

          <!--
            动作分两档，与 iam-platform 的表格操作列同一语汇：
            · .act          —— 轻量文字按钮，悬停才出色。日常动作用它
            · .act-primary  —— 近黑实心，只给**一个**主操作（标记解决）

            原来四个按钮全是带边框的 .btn，视觉重量相同，
            于是"忽略"和"标记解决"看起来一样重要——而前者不可逆。
          -->
          <span class="act-sep" aria-hidden="true" />
          <button
            v-if="detail.incident.status === 'OPEN'"
            type="button"
            class="act"
            :disabled="busy"
            @click="doTransition('ACKNOWLEDGE')"
          >
            认领
          </button>
          <button
            v-if="detail.incident.status !== 'RESOLVED' && detail.incident.status !== 'IGNORED'"
            type="button"
            class="act act-primary"
            :disabled="busy"
            @click="doTransition('RESOLVE')"
          >
            标记解决
          </button>
          <button
            v-if="detail.incident.status !== 'RESOLVED' && detail.incident.status !== 'IGNORED'"
            type="button"
            class="act act-danger"
            :disabled="busy"
            @click="ignore"
          >
            忽略
          </button>
          <button type="button" class="act" :disabled="busy" @click="falsePositive">
            这是误报
          </button>
        </div>
      </header>

      <p v-if="notice" class="note">{{ notice }}</p>

      <!--
        概览四格。与「用户」页的 stats 同构：先给四个能一眼读完的数字，
        再给明细表。四格回答「这件事有多大」，明细表回答「具体哪里」。
      -->
      <div v-if="stats" class="stats">
        <div class="stat">
          <span class="stat-label">异常总数</span>
          <b class="stat-value">{{ stats.total }}</b>
          <span class="stat-meta">合并进本事件</span>
        </div>
        <div class="stat">
          <span class="stat-label">最高严重度</span>
          <b class="stat-value">{{ stats.top }}</b>
          <span class="stat-meta" :class="detail.incident.severity === 'HIGH' ? 'warn' : 'muted'">
            决定告警优先级
          </span>
        </div>
        <div class="stat">
          <span class="stat-label">覆盖指标</span>
          <b class="stat-value">{{ stats.kinds }}</b>
          <span class="stat-meta muted">同类型只算一个</span>
        </div>
        <div class="stat">
          <span class="stat-label">时间跨度</span>
          <b class="stat-value stat-value--sm">{{ stats.span }}</b>
          <span class="stat-meta muted">{{ formatTime(detail.incident.toTs) }} 止</span>
        </div>
      </div>

      <!-- ── 异常明细：table-card + 表格，与「用户」页同构 ── -->
      <section class="table-card" aria-labelledby="anom-heading">
        <div class="toolbar">
          <h2 id="anom-heading" class="card-title">异常明细</h2>
          <span class="count">{{ detail.anomalies.length }} 条</span>
        </div>

        <div v-if="detail.anomalies.length === 0" class="note">
          这条事件没有关联的异常记录。它可能是手工创建的，或异常记录已被清理。
        </div>

        <div v-else class="table-wrap">
          <table class="data">
            <thead>
              <tr>
                <th scope="col">指标</th>
                <th scope="col">类型</th>
                <th scope="col">严重度</th>
                <th scope="col">当前值</th>
                <th scope="col">基线</th>
                <th scope="col">偏离</th>
                <th scope="col">置信度</th>
                <th scope="col">业务时间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="a in detail.anomalies" :key="a.id">
                <td data-label="指标">
                  <div class="kind-cell">
                    <span class="kind-mark" :class="`kind-mark--${a.severity}`" aria-hidden="true" />
                    <b>{{ anomalyTitle(a) }}</b>
                  </div>
                </td>
                <td data-label="类型">
                  <span class="mono kind-code">{{ a.kind }}</span>
                </td>
                <td data-label="严重度">
                  <StatusBadge :style="severityStyle(a.severity)" size="sm" dot />
                </td>
                <td data-label="当前值" class="num">{{ a.currentValue ?? '—' }}</td>
                <td data-label="基线" class="num faint">{{ a.baselineCenter ?? '—' }}</td>
                <td data-label="偏离" class="num">
                  <span
                    v-if="a.deviation != null"
                    class="dev"
                    :style="{ color: deviationColor(a.deviation) }"
                  >{{ formatDeviation(a.deviation) }}</span>
                  <span v-else class="dash">—</span>
                </td>
                <td data-label="置信度">
                  <StatusBadge
                    v-if="a.confidence"
                    :style="confidenceStyle(a.confidence)"
                    size="sm"
                  />
                  <span v-else class="dash">—</span>
                </td>
                <td data-label="业务时间" class="num faint">{{ formatTime(a.ts) }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <!--
          判定依据折叠在表格下方，而不是塞进表格列：
          它是长句，放进单元格会把列宽撑垮；而它只在排查时才需要看。
        -->
        <details v-if="detail.anomalies.some((a) => a.score != null)" class="card-details">
          <summary>判定依据</summary>
          <ul class="score-list">
            <li v-for="a in detail.anomalies.filter((x) => x.score != null)" :key="a.id">
              <b>{{ anomalyTitle(a) }}</b>
              <span class="mono">{{ formatScore(a.score, a.scoreKind) }}</span>
            </li>
          </ul>
        </details>
      </section>

      <!-- ── 归因 ── -->
      <section class="table-card" aria-labelledby="attr-heading">
        <div class="toolbar">
          <h2 id="attr-heading" class="card-title">归因</h2>
          <StatusBadge
            v-if="attribution"
            :style="attributionStyle(attribution.status)"
            size="sm"
          />
          <span v-if="attribution" class="count">耗时 {{ attribution.durationMs }}ms</span>
          <span class="toolbar__spacer" />
          <button class="btn btn-quiet btn-sm" :disabled="busy" @click="attribute">
            {{ attribution ? '重新归因' : '开始归因' }}
          </button>
        </div>

        <div class="attr-body">
          <p v-if="!attribution" class="note">
            还没有归因结果。归因会查询业务库（每个维度两条聚合），
            所以不自动执行——点「开始归因」才会跑。
          </p>

          <template v-else>
            <p v-if="attribution.stopReason" class="note note-warn">
              {{ attribution.stopReason }}
            </p>

            <div v-if="findings.length > 0" class="findings">
              <FindingCard v-for="(f, i) in findings" :key="i" :finding="f" />
            </div>

            <p v-else-if="attribution.status === 'NOT_APPLICABLE'" class="note">
              这类异常不做维度归因。{{ attribution.stopReason }}
            </p>
            <p v-else-if="attribution.status === 'FAILED'" class="note note-danger">
              归因本身出错了，原因：{{ attribution.stopReason }}。
              <strong>这不是「这类异常不需要归因」</strong>——是归因坏了，值得修。
            </p>
            <p v-else class="note">没有产出可核对的事实。</p>
          </template>
        </div>
      </section>

      <!--
        ── 可能原因 ──
        放在归因之后：先看"系统算出了什么事实"，再看"模型据此猜的什么"。
        顺序反过来会让人把假设当成结论。
      -->
      <section v-if="attribution && hypotheses" class="table-card" aria-labelledby="hyp-heading">
        <div class="toolbar">
          <h2 id="hyp-heading" class="card-title">可能原因</h2>
          <span class="count">{{ hypotheses.modelUsed ? '模型生成' : '确定性文本' }}</span>
          <span class="toolbar__spacer" />
          <!-- 只有"有证据支持"的才进告警卡片，这里说明清楚 -->
          <span class="hyp-note">仅「有证据支持」的会进告警</span>
        </div>
        <div class="hyp-body">
          <HypothesisList :bundle="hypotheses" />
        </div>
      </section>

      <!-- 归因过但假设字段解析失败：说清是数据问题，不是"没有假设" -->
      <section
        v-else-if="attribution && attribution.hypothesesJson === null"
        class="table-card"
      >
        <div class="toolbar">
          <h2 class="card-title">可能原因</h2>
        </div>
        <div class="hyp-body">
          <p class="note">
            这次归因没有生成假设（可能是更早版本留下的记录）。
            点「重新归因」会按当前配置重新生成。
          </p>
        </div>
      </section>

    </div>
  </AsyncBlock>
</template>

<style scoped>
/* ═══════════ 页头 ═══════════
 * 与 iam-platform 的「用户」页同构：标题与副标题在左，动作为右。
 * 动作按「频率 × 破坏性」排：解决（主操作）在前，忽略/误报在后。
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

.page-title {
  font-family: var(--font-display);
  font-size: var(--text-2xl);
  font-weight: 750;
  letter-spacing: -0.02em;
  line-height: 1.2;
}

.sub {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 7px;
  margin-top: var(--space-2);
  font-size: var(--text-sm);
  color: var(--ink-soft);
}

/* 表名是一个「坐标」：等宽 + 浅底把它从句子中挑出来 */
.crumb {
  padding: 1px 7px;
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
  color: var(--ink);
}

.crumb-sep {
  color: var(--ink-faint);
}

.page-head__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 2px;
  flex: none;
}

/* 徽标与动作之间的竖分隔：两者是不同性质的东西 */
.act-sep {
  width: 1px;
  height: 18px;
  margin: 0 var(--space-2);
  background: var(--line);
}

/*
 * 动作按钮：与 iam-platform 表格操作列的 .act 同一语汇。
 *
 * 无边框文字按钮，悬停才出色。理由：这一页的主内容是数据，
 * 四个带边框的按钮并排会让页头比内容还重。
 *
 * 高度与内边距比表格里的 .act 大一点（那里是 11.5px/4px），
 * 因为页头按钮是**单次点击的目标**，不是一列里的小操作。
 */
.act {
  padding: 6px 11px;
  border: none;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-soft);
  font-size: var(--text-sm);
  font-family: inherit;
  font-weight: 550;
  white-space: nowrap;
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

/* 主操作：整页只有「标记解决」用它 */
.act-primary {
  background: var(--ink);
  color: var(--paper);
}

.act-primary:hover:not(:disabled) {
  background: var(--ink);
  color: var(--paper);
  opacity: 0.86;
}

/* 破坏性操作：悬停时才显出危险色，常驻会让人以为这一页出错了 */
.act-danger {
  color: var(--ink-soft);
}

.act-danger:hover:not(:disabled) {
  background: var(--danger-soft);
  color: var(--danger-ink);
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
  /* grid 子项默认 min-width:auto，内容过宽会撑开轨道，四格就不再等宽 */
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
  font-weight: 700;
  line-height: 1;
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
}

/* 时间跨度可能很长（「3 天 4 小时」），降一档字号避免撑破格子 */
.stat-value--sm {
  font-size: 1.05rem;
  line-height: 1.35;
}

.stat-meta {
  font-size: 0.625rem;
  color: var(--ink-faint);
}

.stat-meta.warn {
  color: var(--ink);
  font-weight: 600;
}

.stat-meta.muted {
  color: var(--ink-faint);
}

/* ── 卡片：表格与归因共用 ── */
.table-card {
  margin-bottom: var(--space-5);
  background: var(--surface);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
  overflow: hidden;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 15px 18px;
  border-bottom: 1px solid var(--line);
  flex-wrap: wrap;
}

.card-title {
  font-size: var(--text-sm);
  font-weight: 650;
  color: var(--ink);
}

.count {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  font-variant-numeric: tabular-nums;
}

.toolbar__spacer {
  flex: 1;
}

.table-wrap {
  overflow-x: auto;
}

.note {
  padding: 14px 18px;
}

/* ── 异常明细表 ── */
.kind-cell {
  display: flex;
  align-items: center;
  gap: 8px;
}

/* 严重度标记：等宽小竖条，与列表页同一语言（明度差，不靠色相） */
.kind-mark {
  flex: none;
  width: 2px;
  height: 14px;
  border-radius: 1px;
  background: var(--line);
}

.kind-mark--HIGH,
.kind-mark--CRITICAL {
  background: var(--ink);
}

.kind-mark--MEDIUM {
  background: var(--line-strong);
}

.kind-code {
  font-size: 0.6875rem;
  color: var(--ink-soft);
  padding: 1px 6px;
  border-radius: var(--radius-sm);
  background: var(--surface-sunk);
}

.dev {
  font-family: var(--font-mono);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.dash {
  font-size: 0.6875rem;
  color: var(--ink-faint);
}

/* 判定依据折叠区 */
.card-details {
  border-top: 1px solid var(--line);
}

.card-details summary {
  padding: 10px 18px;
  font-size: var(--text-xs);
  color: var(--ink-soft);
  cursor: pointer;
}

.card-details summary:hover {
  color: var(--ink);
}

.score-list {
  display: grid;
  gap: 5px;
  margin: 0;
  padding: 0 18px 14px;
  list-style: none;
  font-size: var(--text-sm);
}

.score-list li {
  display: flex;
  justify-content: space-between;
  gap: var(--space-3);
}

.score-list .mono {
  color: var(--ink-soft);
  font-variant-numeric: tabular-nums;
}

/* ── 归因 ── */
.attr-body {
  padding: 16px 18px;
}

.attr-body .note {
  padding: 0;
}

.findings {
  display: grid;
  gap: var(--space-3);
}

@media (max-width: 720px) {
  .page-head {
    flex-direction: column;
  }

  .page-head__actions {
    width: 100%;
    gap: 4px;
  }

  /* 窄屏时分隔线换行处会很别扭，退成整行间距 */
  .act-sep {
    display: none;
  }

  .act {
    padding: 8px 12px;
  }
}
</style>
