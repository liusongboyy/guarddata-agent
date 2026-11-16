/**
 * 判定状态 / 严重度 / 归因状态 → 展示语义。
 *
 * ## 为什么单独一个文件
 *
 * 这一层是**产品语义的唯一映射点**。散落在各组件里的
 * `status === 'FAIL' ? 'red' : 'green'` 会慢慢长出不一致：
 * 某个页面把 ERROR 画成绿色（"0 个异常"），而另一个页面画成红色。
 *
 * 而 ERROR 的视觉**必须**是灰色而不是红色（需求 A6）：前者是
 * "我们看不见数据"，后者是"数据坏了"。人的下一步动作完全不同。
 */

import type {
  AttributionStatus,
  Confidence,
  IncidentStatus,
  Severity,
  VerdictStatus,
} from './types'

/** 一个状态在界面上的全部呈现信息。 */
export interface StatusStyle {
  /** 中文标签。**必须与 GLOSSARY 的用词一致**——术语分叉会让同一件事有两种叫法。 */
  label: string
  /** 一句话解释。悬停或空状态时用。 */
  hint: string
  /**
   * CSS 变量前缀。对应 tokens.css 里的一组三件套（`--x` / `--x-soft` / `--x-ink`）。
   *
   * **`blind` 是灰色的**：监控失效不是数据异常，见 tokens 里的说明。
   */
  tone: 'fail' | 'warn' | 'pass' | 'blind' | 'observe'
}

const VERDICT: Record<VerdictStatus, StatusStyle> = {
  PASS: {
    label: '通过',
    hint: '未触发任何判定规则',
    tone: 'pass',
  },
  WARN: {
    label: '警告',
    hint: '触发橙色阈值，进日报',
    tone: 'warn',
  },
  FAIL: {
    label: '异常',
    hint: '触发红色阈值，实时告警',
    tone: 'fail',
  },
  ERROR: {
    // 关键：不是"异常"，是"没跑成"
    label: '监控失效',
    hint: '检查本身没跑成（连不上、超时、SQL 错）。这不代表数据有问题——代表我们暂时无法判断',
    tone: 'blind',
  },
  OBSERVING: {
    label: '积累基线',
    hint: '历史不足，只记录指标点，不判定也不告警',
    tone: 'observe',
  },
  SKIP_RECORD_ONLY: {
    label: '不可判定',
    hint: '采样模式下真实值低于可判定下限，只记录不判定。报通过是错的，报异常也是错的',
    tone: 'observe',
  },
}

const SEVERITY: Record<Severity, StatusStyle> = {
  HIGH: { label: '高', hint: '进实时告警通道', tone: 'fail' },
  MEDIUM: { label: '中', hint: '进日报', tone: 'warn' },
  LOW: { label: '低', hint: '只在 Web 显示', tone: 'observe' },
}

const INCIDENT: Record<IncidentStatus, StatusStyle> = {
  // **待处理用琥珀不用红。**
  // 红色已经在「严重度」列表达了"这个事件有多严重"；状态列再红一次，
  // 同一行里两个红徽标会让两者在视觉上无法区分——
  // 而它们的含义完全不同（"数据坏了" vs "没人看"）。
  OPEN: { label: '待处理', hint: '新事件，还没人接手', tone: 'warn' },
  ACKNOWLEDGED: { label: '处理中', hint: '有人认领了', tone: 'warn' },
  RESOLVED: { label: '已解决', hint: '问题已处理', tone: 'pass' },
  IGNORED: { label: '已忽略', hint: '已知不是问题（必须填过原因）', tone: 'blind' },
}

const ATTRIBUTION: Record<AttributionStatus, StatusStyle> = {
  COMPLETE: { label: '归因完成', hint: '走完了确定性排查，结论有证据', tone: 'pass' },
  PARTIAL: {
    label: '归因未完成',
    hint: '部分维度下钻失败或预算用完。已有的结论仍然有效',
    tone: 'warn',
  },
  FAILED: {
    label: '归因失败',
    hint: '归因本身出错了。**这不是"这类异常不需要归因"**',
    tone: 'fail',
  },
  NOT_APPLICABLE: {
    label: '不做维度归因',
    hint: '这类异常本来就不适合按切片拆（如无维度可下钻的表行数异常）',
    tone: 'blind',
  },
}

const CONFIDENCE: Record<Confidence, StatusStyle> = {
  HIGH: { label: '高置信', hint: '历史 ≥14 点、非采样、z 超阈值', tone: 'pass' },
  MEDIUM: { label: '中置信', hint: '历史 8–13 点，或采样模式，或 z 在 2.5–3 之间', tone: 'warn' },
  LOW: { label: '低置信', hint: '历史不足 8 点，只在 Web 显示', tone: 'observe' },
}

/** 取判定状态的展示信息。未知值不抛异常——回退到一个明确的中性态。 */
export function verdictStyle(status: string | null | undefined): StatusStyle {
  if (status && status in VERDICT) return VERDICT[status as VerdictStatus]
  return { label: status ?? '未知', hint: '未识别的状态', tone: 'observe' }
}

export function severityStyle(severity: string | null | undefined): StatusStyle {
  if (severity && severity in SEVERITY) return SEVERITY[severity as Severity]
  return { label: severity ?? '未知', hint: '未识别的严重度', tone: 'observe' }
}

export function incidentStyle(status: string | null | undefined): StatusStyle {
  if (status && status in INCIDENT) return INCIDENT[status as IncidentStatus]
  return { label: status ?? '未知', hint: '未识别的状态', tone: 'observe' }
}

export function attributionStyle(status: string | null | undefined): StatusStyle {
  if (status && status in ATTRIBUTION) return ATTRIBUTION[status as AttributionStatus]
  return { label: status ?? '未知', hint: '未识别的状态', tone: 'observe' }
}

export function confidenceStyle(c: string | null | undefined): StatusStyle {
  if (c && c in CONFIDENCE) return CONFIDENCE[c as Confidence]
  return { label: c ?? '未知', hint: '', tone: 'observe' }
}

/**
 * 偏离的方向色。
 *
 * **与判定状态分开**：偏离是"往哪边变"（红=变少，绿=变多），
 * 判定是"算不算问题"。行数少了是红的偏离，但如果检查只关心上涨，
 * 它仍是 PASS。混成一个颜色会让用户以为"红色=有问题"。
 */
export function deviationColor(deviation: number | null | undefined): string {
  if (deviation == null || !Number.isFinite(deviation)) return 'var(--ink-faint)'
  if (deviation > 0) return 'var(--pass)'
  if (deviation < 0) return 'var(--fail)'
  return 'var(--ink-faint)'
}

/** 格式化偏离为百分比。 */
export function formatDeviation(deviation: number | null | undefined): string {
  if (deviation == null || !Number.isFinite(deviation)) return '—'
  const pct = deviation * 100
  return `${pct >= 0 ? '+' : ''}${pct.toFixed(1)}%`
}

/** 格式化判定分数。z 与 ratio 是两种可读性完全不同的量。 */
export function formatScore(score: number | null | undefined, kind: string | null | undefined): string {
  if (score == null || !Number.isFinite(score)) return '—'
  if (kind === 'ratio') return formatDeviation(score)
  return `z=${score.toFixed(2)}`
}

/** 时间文本：只显示到秒，不解析时区（它是业务时间不是时刻）。 */
export function formatTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  return iso.replace('T', ' ').replace(/\.\d+$/, '').slice(0, 19)
}

/** 日期文本。 */
export function formatDate(iso: string | null | undefined): string {
  if (!iso) return '—'
  return iso.slice(0, 10)
}

/**
 * 时长的人话表达。
 *
 * @param minutes 分钟数
 */
export function humanizeDuration(minutes: number): string {
  if (minutes < 1) return '不到 1 分钟'
  if (minutes < 60) return `${Math.round(minutes)} 分钟`
  const hours = minutes / 60
  if (hours < 24) return `${hours.toFixed(hours < 10 ? 1 : 0)} 小时`
  return `${(hours / 24).toFixed(1)} 天`
}
