<script setup lang="ts">
/**
 * 基线视图：指标时间序列 + 基带。
 *
 * ## 为什么不用图表库
 *
 * 只需要一条折线加一块带子。引一个 60KB+ 的图表库，代价是首屏多一次
 * 解析与渲染，收益是能用上不上的交互（缩放、多轴、图例拖拽）。
 * 这里的 SVG 是手写路径，产物增量 2KB 以内。
 *
 * ## 为什么基带从第 9 个点才开始
 *
 * 每个点只用它**之前**的历史算基线。少于 8 个点时 MAD 没有意义，
 * 硬画会得到一条剧烈摆动的带，看起来像"基线不稳定"——
 * 实际只是样本不足。那种图会误导人做出错误判断，不如留空。
 *
 * ## 为什么纵轴要含基带
 *
 * 只按数据点算量程的话，超出基带的异常点会把量程拉大，
 * 于是基带被压成一条细线，"偏了多少"看不出来。反过来，
 * 如果只按数据点算而某点远在基带之外，那个点会被裁到画布外。
 * 所以量程要同时覆盖**数据点与基带**。
 */
import { computed } from 'vue'
import type { MetricSeries } from '../api/types'

const props = defineProps<{
  series: MetricSeries
}>()

// ── 画布尺寸 ──
// viewBox 固定、CSS 自适应宽度：这样不需要监听 resize，
// 也不会因为窗口变化而重算路径
const W = 760
const H = 220
const PAD = { top: 16, right: 14, bottom: 26, left: 56 }

const innerW = W - PAD.left - PAD.right
const innerH = H - PAD.top - PAD.bottom

const points = computed(() => props.series.points)

/** 纵轴量程：同时覆盖数据点与基带上下界。 */
const range = computed(() => {
  const vals: number[] = []
  for (const p of points.value) {
    vals.push(p.value)
    if (p.lower != null) vals.push(p.lower)
    if (p.upper != null) vals.push(p.upper)
  }
  if (vals.length === 0) return { min: 0, max: 1 }
  let min = Math.min(...vals)
  let max = Math.max(...vals)
  if (min === max) {
    // 所有值相同：给一点上下余量，否则线会贴在边框上
    const pad = Math.abs(min) * 0.05 || 1
    return { min: min - pad, max: max + pad }
  }
  const pad = (max - min) * 0.12
  return { min: min - pad, max: max + pad }
})

function x(i: number): number {
  const n = points.value.length
  if (n <= 1) return PAD.left + innerW / 2
  return PAD.left + (i / (n - 1)) * innerW
}

function y(v: number): number {
  const { min, max } = range.value
  const t = (v - min) / (max - min)
  // SVG 的 y 向下增长，所以要翻过来
  return PAD.top + innerH - t * innerH
}

/** 折线路径。数据点很少时也要能画出来。 */
const linePath = computed(() => {
  const pts = points.value
  if (pts.length === 0) return ''
  return pts.map((p, i) => `${i === 0 ? 'M' : 'L'}${x(i).toFixed(1)},${y(p.value).toFixed(1)}`)
    .join(' ')
})

/**
 * 基带路径：一段有基线的点连成一个闭合区域。
 *
 * 只取有基带的连续段——中间断开的点（历史不足）不连线，
 * 否则会出现一条从"有基线"直飞到"没基线"的错误线段。
 */
const bandPath = computed(() => {
  const pts = points.value
  const segs: { i: number; p: typeof pts[number] }[] = []
  const out: string[] = []
  let open = false

  const flush = () => {
    if (segs.length < 2) { segs.length = 0; open = false; return }
    const up = segs.map((s) => `${x(s.i).toFixed(1)},${y(s.p.upper!).toFixed(1)}`)
    const down = [...segs].reverse()
      .map((s) => `${x(s.i).toFixed(1)},${y(s.p.lower!).toFixed(1)}`)
    out.push(`M${up.join(' L')} L${down.join(' L')} Z`)
    segs.length = 0
    open = false
  }

  pts.forEach((p, i) => {
    if (p.lower != null && p.upper != null) {
      segs.push({ i, p })
      open = true
    } else if (open) {
      flush()
    }
  })
  flush()
  return out.join(' ')
})

/** 落在基带之外的点：用实心圆标出来——那是"可能异常"的信号。 */
const outliers = computed(() => {
  const out: { i: number; p: typeof points.value[number] }[] = []
  points.value.forEach((p, i) => {
    if (p.lower == null || p.upper == null) return
    if (p.value < p.lower || p.value > p.upper) out.push({ i, p })
  })
  return out
})

/** 纵轴刻度：4 条即可，再多就成网格噪音。 */
const yTicks = computed(() => {
  const { min, max } = range.value
  const n = 4
  return Array.from({ length: n + 1 }, (_, k) => {
    const v = min + ((max - min) * k) / n
    return { v, y: y(v) }
  })
})

/** 横轴刻度：最多 5 个日期，避免挤成一团。 */
const xTicks = computed(() => {
  const n = points.value.length
  if (n === 0) return []
  const want = Math.min(5, n)
  const step = Math.max(1, Math.floor((n - 1) / (want - 1 || 1)))
  const out: { i: number; label: string }[] = []
  for (let i = 0; i < n; i += step) {
    out.push({ i, label: points.value[i]!.ts.slice(5, 10) })
  }
  // 末尾一定要有：走势的"最近"是最该看的
  const last = n - 1
  if (out[out.length - 1]?.i !== last) out.push({ i: last, label: points.value[last]!.ts.slice(5, 10) })
  return out
})

/** 数值格式化：量级差别很大（行数 2560 / 率 0.1438），统一 4 位有效数字。 */
function fmt(v: number | null): string {
  if (v == null) return '—'
  if (Math.abs(v) >= 1000) return v.toFixed(0)
  return Number(v.toPrecision(4)).toString()
}
</script>

<template>
  <div class="chart">
    <svg
      class="chart__svg"
      :viewBox="`0 0 ${W} ${H}`"
      role="img"
      :aria-label="`${series.checkName} 的指标走势，共 ${points.length} 个点`"
    >
      <!-- 纵轴网格与刻度 -->
      <g class="grid">
        <line
          v-for="t in yTicks"
          :key="`g-${t.v}`"
          :x1="PAD.left"
          :x2="W - PAD.right"
          :y1="t.y"
          :y2="t.y"
        />
        <text
          v-for="t in yTicks"
          :key="`t-${t.v}`"
          :x="PAD.left - 8"
          :y="t.y + 3.5"
          text-anchor="end"
        >{{ fmt(t.v) }}</text>
      </g>

      <!-- 基带 -->
      <path v-if="bandPath" class="band" :d="bandPath" />

      <!-- 指标折线 -->
      <path v-if="linePath" class="line" :d="linePath" />

      <!-- 落在基带外的点 -->
      <circle
        v-for="o in outliers"
        :key="`o-${o.i}`"
        class="outlier"
        :cx="x(o.i)"
        :cy="y(o.p.value)"
        r="3.5"
      />

      <!-- 横轴日期 -->
      <g class="axis-x">
        <text
          v-for="t in xTicks"
          :key="`x-${t.i}`"
          :x="x(t.i)"
          :y="H - 8"
          text-anchor="middle"
        >{{ t.label }}</text>
      </g>
    </svg>

    <!-- 图例：说明两种视觉元素的含义，不让人猜 -->
    <div class="legend">
      <span class="legend__item"><i class="legend__line" />指标值</span>
      <span class="legend__item"><i class="legend__band" />基带（中位数 ± 3σ）</span>
      <span v-if="outliers.length" class="legend__item">
        <i class="legend__dot" />{{ outliers.length }} 个点超出基带
      </span>
      <span class="legend__spacer" />
      <span class="legend__stat mono">{{ points.length }} 个点</span>
    </div>

    <!--
      「这条基线是怎么算的」——不做成折叠项。
      用户不看到这句话，就无法判断基带宽度是否合理，
      也就无法判断那条告警该不该信。
    -->
    <p class="explain">{{ series.baselineExplanation }}</p>
  </div>
</template>

<style scoped>
.chart {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.chart__svg {
  width: 100%;
  height: auto;
  display: block;
  overflow: visible;
}

/* 网格：极浅，只做参考不抢视线 */
.grid line {
  stroke: var(--line);
  stroke-width: 1;
  stroke-dasharray: 2 4;
}

.grid text {
  fill: var(--ink-faint);
  font-family: var(--font-mono);
  font-size: 10px;
}

/* 基带：中性浅灰。不用彩色——整站单色，而它是"正常范围"不是"警告" */
.band {
  fill: var(--surface-sunk);
  stroke: none;
}

.line {
  fill: none;
  stroke: var(--ink);
  stroke-width: 1.6;
  stroke-linejoin: round;
  stroke-linecap: round;
}

/* 超出基带的点：实心，与线的颜色一致 */
.outlier {
  fill: var(--ink);
  stroke: var(--surface);
  stroke-width: 1.5;
}

.axis-x text {
  fill: var(--ink-faint);
  font-family: var(--font-mono);
  font-size: 10px;
}

.legend {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3);
  font-size: var(--text-xs);
  color: var(--ink-soft);
}

.legend__item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.legend__line {
  width: 14px;
  height: 2px;
  background: var(--ink);
  border-radius: 1px;
}

.legend__band {
  width: 14px;
  height: 9px;
  background: var(--surface-sunk);
  border: 1px solid var(--line);
  border-radius: 2px;
}

.legend__dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--ink);
}

.legend__spacer {
  flex: 1;
}

.legend__stat {
  color: var(--ink-faint);
}

.explain {
  font-size: var(--text-xs);
  line-height: 1.65;
  color: var(--ink-faint);
  padding-top: var(--space-2);
  border-top: 1px solid var(--line);
}

/* 尊重减弱动效：这里没有动画，但保留惯例 */
@media (prefers-reduced-motion: reduce) {
  .chart__svg {
    scroll-behavior: auto;
  }
}
</style>
