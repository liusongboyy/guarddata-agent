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
import type { Anomaly, Attribution, Finding, Incident, IncidentDetail } from '../api/types'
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
import PageHeader from '../components/PageHeader.vue'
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
</script>

<template>
  <AsyncBlock :loading="loading" :error="error" @retry="load">
    <div v-if="detail">
      <PageHeader
        :title="issueOf(detail.incident)"
        :description="`${detail.incident.tableName ?? `表 #${detail.incident.tableId}`} · 事件 #${detail.incident.id} · 起始 ${formatTime(detail.incident.fromTs)} · ${durationOf(detail)}`"
      >
        <template #actions>
          <button
            v-if="detail.incident.status === 'OPEN'"
            class="btn"
            :disabled="busy"
            @click="doTransition('ACKNOWLEDGE')"
          >
            认领
          </button>
          <button
            v-if="detail.incident.status !== 'RESOLVED' && detail.incident.status !== 'IGNORED'"
            class="btn"
            :disabled="busy"
            @click="doTransition('RESOLVE')"
          >
            标记解决
          </button>
          <button
            v-if="detail.incident.status !== 'RESOLVED' && detail.incident.status !== 'IGNORED'"
            class="btn btn-quiet"
            :disabled="busy"
            @click="ignore"
          >
            忽略
          </button>
          <button class="btn btn-quiet" :disabled="busy" @click="falsePositive">
            这是误报
          </button>
        </template>
      </PageHeader>

      <p v-if="notice" class="notice">{{ notice }}</p>

      <!-- 事件概要：关键读数。严重度用左侧竖条表达，与列表页同一语言 -->
      <div class="sev-strip" :class="`sev-strip--${detail.incident.severity}`" aria-hidden="true" />
      <section class="readout" aria-label="事件概要">
        <div class="readout__cell">
          <span class="readout__label">严重度</span>
          <StatusBadge :style="severityStyle(detail.incident.severity)" />
        </div>
        <div class="readout__cell">
          <span class="readout__label">状态</span>
          <StatusBadge :style="incidentStyle(detail.incident.status)" />
        </div>
        <div class="readout__cell">
          <span class="readout__label">异常数</span>
          <span class="readout__value num">{{ detail.incident.anomalyCount }}</span>
        </div>
        <div class="readout__cell">
          <span class="readout__label">时间窗</span>
          <span class="readout__value num">
            {{ formatTime(detail.incident.fromTs) }} → {{ formatTime(detail.incident.toTs) }}
          </span>
        </div>
      </section>

      <div class="columns">
        <!-- 左：归因 -->
        <section class="panel" aria-labelledby="attr-heading">
          <div class="panel__head">
            <h2 id="attr-heading" class="panel__title">归因</h2>
            <StatusBadge
              v-if="attribution"
              :style="attributionStyle(attribution.status)"
              size="sm"
            />
            <span class="panel__spacer" />
            <button class="btn btn-quiet" :disabled="busy" @click="attribute">
              {{ attribution ? '重新归因' : '开始归因' }}
            </button>
          </div>

          <p v-if="!attribution" class="panel__empty">
            还没有归因结果。归因会查询业务库（每个维度两条聚合），
            所以不自动执行——点「开始归因」才会跑。
          </p>

          <template v-else>
            <p v-if="attribution.stopReason" class="panel__stop">
              {{ attribution.stopReason }}
            </p>

            <div v-if="findings.length > 0" class="findings">
              <FindingCard v-for="(f, i) in findings" :key="i" :finding="f" />
            </div>

            <p v-else-if="attribution.status === 'NOT_APPLICABLE'" class="panel__empty">
              这类异常不做维度归因。{{ attribution.stopReason }}
            </p>
            <p v-else-if="attribution.status === 'FAILED'" class="panel__empty panel__empty--bad">
              归因本身出错了，原因：{{ attribution.stopReason }}。
              <strong>这不是「这类异常不需要归因」</strong>——是归因坏了，值得修。
            </p>
            <p v-else class="panel__empty">没有产出可核对的事实。</p>

            <p class="panel__meta">
              耗时 {{ attribution.durationMs }}ms
              <template v-if="attribution.planJson">
                · <code>{{ attribution.planJson }}</code>
              </template>
            </p>
          </template>
        </section>

        <!-- 右：异常明细 -->
        <section class="panel" aria-labelledby="anom-heading">
          <div class="panel__head">
            <h2 id="anom-heading" class="panel__title">异常明细</h2>
            <span class="panel__count">{{ detail.anomalies.length }} 条</span>
          </div>

          <ul class="anomalies">
            <li v-for="a in detail.anomalies" :key="a.id" class="anomaly">
              <div class="anomaly__top">
                <StatusBadge :style="severityStyle(a.severity)" size="sm" />
                <span class="anomaly__kind">{{ anomalyTitle(a) }}</span>
                <span class="anomaly__spacer" />
                <span
                  v-if="a.deviation != null"
                  class="anomaly__dev num"
                  :style="{ color: deviationColor(a.deviation) }"
                >
                  {{ formatDeviation(a.deviation) }}
                </span>
              </div>

              <dl class="anomaly__facts">
                <template v-if="a.currentValue != null">
                  <dt>当前值</dt>
                  <dd class="num">{{ a.currentValue }}</dd>
                </template>
                <template v-if="a.baselineCenter != null">
                  <dt>基线</dt>
                  <dd class="num">{{ a.baselineCenter }}</dd>
                </template>
                <template v-if="a.score != null">
                  <dt>判定依据</dt>
                  <dd class="num">{{ formatScore(a.score, a.scoreKind) }}</dd>
                </template>
                <template v-if="a.confidence">
                  <dt>置信度</dt>
                  <dd>
                    <StatusBadge :style="confidenceStyle(a.confidence)" size="sm" />
                  </dd>
                </template>
                <dt>业务时间</dt>
                <dd class="num faint">{{ formatTime(a.ts) }}</dd>
              </dl>
            </li>
          </ul>
        </section>
      </div>

      <p class="back-row">
        <RouterLink :to="{ name: 'incidents' }">← 返回事件列表</RouterLink>
      </p>
    </div>
  </AsyncBlock>
</template>

<style scoped>
/*
 * 严重度竖条：与列表页同一语言（明度差，不靠色相）。
 * 它贴在概要区左侧，让"这件事多严重"在进入页面第一眼就能读到，
 * 而不必去读右上角的徽标文字。
 */
.sev-strip {
  width: 100%;
  height: 3px;
  margin-bottom: var(--space-4);
  border-radius: 2px;
  background: var(--line);
}

.sev-strip--FAIL,
.sev-strip--HIGH,
.sev-strip--CRITICAL {
  background: var(--ink);
}

.sev-strip--WARN,
.sev-strip--MEDIUM {
  background: var(--line-strong);
}

.notice {
  padding: var(--space-2) var(--space-3);
  margin-bottom: var(--space-3);
  background: var(--accent-soft);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  font-size: var(--text-sm);
}

/* 读数条：四格，用竖线分隔而不是卡片——保持仪表盘质感 */
.readout {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface);
  margin-bottom: var(--space-4);
  overflow: hidden;
}

.readout__cell {
  padding: var(--space-3) var(--space-4);
  border-right: 1px solid var(--line);
  display: flex;
  flex-direction: column;
  align-items: flex-start;   /* 徽标不该被拉伸到整格宽 */
  gap: 3px;
  min-width: 0;
}

.readout__cell:last-child {
  border-right: none;
}

.readout__label {
  font-size: var(--text-xs);
  color: var(--ink-faint);
  letter-spacing: 0.03em;
  text-transform: uppercase;
}

.readout__value {
  font-size: var(--text-sm);
  color: var(--ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.columns {
  display: grid;
  grid-template-columns: minmax(0, 1.35fr) minmax(0, 1fr);
  gap: var(--space-4);
  align-items: start;
}

@media (max-width: 900px) {
  .columns {
    grid-template-columns: 1fr;
  }
  .readout {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .readout__cell:nth-child(2) {
    border-right: none;
  }
}

.panel {
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface);
  padding: var(--space-4);
}

.panel__head {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
}

.panel__title {
  font-size: var(--text-base);
}

.panel__spacer {
  flex: 1;
}

.panel__count {
  font-size: var(--text-sm);
  color: var(--ink-faint);
}

.panel__empty {
  font-size: var(--text-sm);
  color: var(--ink-soft);
  padding: var(--space-3);
  background: var(--surface-sunk);
  border-radius: var(--radius-sm);
  line-height: 1.6;
}

.panel__empty--bad {
  background: var(--fail-soft);
  border: 1px solid var(--line-strong);
  color: var(--fail);
}

.panel__stop {
  font-size: var(--text-sm);
  color: var(--warn);
  margin-bottom: var(--space-2);
}

.panel__meta {
  margin-top: var(--space-3);
  font-size: var(--text-xs);
  color: var(--ink-faint);
  word-break: break-all;
}

.findings {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.anomalies {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.anomaly {
  border: 1px solid var(--line);
  border-radius: var(--radius);
  padding: var(--space-2) var(--space-3);
}

.anomaly__top {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.anomaly__kind {
  font-size: var(--text-sm);
  font-weight: 550;
  font-family: var(--font-mono);
}

.anomaly__spacer {
  flex: 1;
}

.anomaly__dev {
  font-size: var(--text-sm);
  font-weight: 600;
}

.anomaly__facts {
  display: grid;
  grid-template-columns: max-content 1fr;
  gap: 1px var(--space-3);
  margin: var(--space-2) 0 0;
  font-size: var(--text-xs);
}

.anomaly__facts dt {
  color: var(--ink-faint);
}

.anomaly__facts dd {
  margin: 0;
}





.back-row {
  margin-top: var(--space-5);
  font-size: var(--text-sm);
}
</style>
