/**
 * 后端 DTO 的 TypeScript 镜像。
 *
 * ## 为什么手写而不是生成
 *
 * 生成的类型会把后端的每个实现细节都带过来（包括不该暴露字段的），
 * 而前端真正关心的是「契约」。手写一份是**有意的重复**：
 * 它使得后端改字段时前端不会静默跟着变——而是编译不过。
 *
 * ## 时间一律是 string
 *
 * 后端发的是 `LocalDateTime` 的 ISO 文本（无时区）。前端不解析成 Date
 * 再格式化，因为那会把"业务时间"当成"时刻"处理，而它们不是一回事
 * （补跑历史分区时两者相差很远）。
 */

/** 判定状态。与 engine 的 VerdictStatus 对应。 */
export type VerdictStatus =
  | 'PASS'
  | 'WARN'
  | 'FAIL'
  | 'ERROR'
  | 'OBSERVING'
  | 'SKIP_RECORD_ONLY'

/** 事件状态。 */
export type IncidentStatus = 'OPEN' | 'ACKNOWLEDGED' | 'RESOLVED' | 'IGNORED'

/** 严重度。 */
export type Severity = 'LOW' | 'MEDIUM' | 'HIGH'

/** 置信度。 */
export type Confidence = 'LOW' | 'MEDIUM' | 'HIGH'

/** 归因状态。四个取值刻意区分，见 architecture §4.2。 */
export type AttributionStatus =
  | 'COMPLETE'
  | 'PARTIAL'
  | 'FAILED'
  | 'NOT_APPLICABLE'

export interface Datasource {
  id: number
  name: string
  dbType: string
  driverClass: string
  url: string
  username: string | null
  enabled: boolean
  hasPassword: boolean
}

export interface DatasourceSaveRequest {
  name: string
  dbType: string
  driverClass: string
  url: string
  username?: string | null
  /** 三种取值：null=不改 / 非空=设为该值 / ""=清空 */
  password?: string | null
  enabled?: boolean
}

export interface ConnectionTestResult {
  ok: boolean
  message: string
  durationMs: number
}

export interface Check {
  id: number
  tableId: number
  name: string
  kind: string
  columnName: string | null
  metricJson: string
  detectJson: string
  caliber: string
  severity: string
  enabled: boolean
  source: string
  /** 配置解析失败时的说明；正常为 null */
  parseError: string | null
  /**
   * 执行计划 JSON：`{cron, timezone, windowOffset}`。
   *
   * 编辑时必须回填 —— 不回填的话保存会用默认值覆盖，
   * 而界面上看不出"我的 cron 被改回去了"。
   */
  scheduleJson: string | null
}

export interface RunResult {
  runId: number
  checkId: number
  ts: string
  status: VerdictStatus
  value: number | null
  baselineDesc: string
  triggeredBy: string
  sql: string
  metricPointWritten: boolean
  anomalyId: number | null
}

export interface Incident {
  id: number
  tableId: number
  /** 表的展示名：优先接入时填的显示名，否则物理表名。表被移除后为 null */
  tableName: string | null
  severity: Severity
  status: IncidentStatus
  fromTs: string
  toTs: string
  anomalyCount: number
  title: string
  ignoreReason: string | null
  lastPushedAt: string | null
  acknowledgedAt: string | null
  resolvedAt: string | null
}

export interface Anomaly {
  id: number
  checkId: number
  tableId: number
  runId: number
  ts: string
  detectedAt: string
  severity: Severity
  kind: string
  monitoringFailure: boolean
  currentValue: string | null
  baselineCenter: string | null
  deviation: number | null
  score: number | null
  scoreKind: string | null
  confidence: Confidence | null
  incidentId: number | null
}

export interface IncidentDetail {
  incident: Incident
  anomalies: Anomaly[]
}

export interface Attribution {
  id: number
  incidentId: number
  anomalyId: number
  status: AttributionStatus
  stopReason: string | null
  findingsJson: string | null
  /** 模型写的假设。见 {@link HypothesisBundle} */
  hypothesesJson: string | null
  planJson: string | null
  /** 写假设用的模型；null 表示未配置（走了降级） */
  modelKey: string | null
  durationMs: number
}

/** 假设的强度分档。只有 SUPPORTED 进告警卡片。 */
export type HypothesisTier = 'SUPPORTED' | 'UNVERIFIED' | 'INSUFFICIENT'

/** 一条假设。 */
export interface Hypothesis {
  text: string
  tier: HypothesisTier
  tierLabel: string
}

/** 被丢弃的假设。保留文字与原因——排查"为什么没有假设"要看它。 */
export interface RejectedHypothesis {
  text: string
  rejectedReason: string
}

/**
 * `hypotheses_json` 解析后的形状。
 *
 * 与后端 {@code AttributionService.hypothesesJson} 对应。
 */
export interface HypothesisBundle {
  modelUsed: boolean
  items: (Hypothesis | RejectedHypothesis)[]
  /** 模型不可用时的确定性文本（findings 机械拼接） */
  fallbackText?: string
  /** 没有可用假设时的说明：为什么没有 */
  emptyReason?: string
}

/** 判断一条 item 是通过的还是被拒的。 */
export function isRejected(
  h: Hypothesis | RejectedHypothesis,
): h is RejectedHypothesis {
  return 'rejectedReason' in h
}

/** findings_json 解析后的形状。与 engine 的 Finding 对应。 */
export interface Finding {
  layer: 'L1' | 'L2' | 'L3' | 'L4'
  statement: string
  sourceRef: string
  evidence: Record<string, string | number>
}

/**
 * 一页数据。
 *
 * 与后端 {@code PageResult} 对应。分页元数据放在 data 里而不是外层信封——
 * 外层是"这次请求的结果"，分页是"这份数据的一个属性"。
 */
export interface Page<T> {
  total: number
  page: number
  size: number
  items: T[]
}

/** 总页数。size 为 0 时返回 0 而不是除零。 */
export function totalPages(page: Page<unknown>): number {
  return page.size <= 0 ? 0 : Math.ceil(page.total / page.size)
}

/** 接入的表。 */
export interface GuardTable {
  id: number
  datasourceId: number
  /** 数据源展示名。数据源被删除时为 null */
  datasourceName: string | null
  /** 数据源类型（MYSQL5.7 / Doris / StarRocks / POSTGRESQL / ELASTICSEARCH） */
  datasourceType: string | null
  schemaName: string | null
  tableName: string
  label: string | null
  comment: string | null
  timeColumn: string | null
  partitionMode: string
  snapshot: boolean
  primaryKey: string | null
  samplingJson: string | null
  enabled: boolean
  checkCount: number
}

// ── 接入向导 ──

export interface MetaTable {
  name: string
  comment: string
  type: string
  schema: string
}

export interface ColumnView {
  name: string
  ordinal: number
  dataType: string
  nullable: boolean
  primaryKey: boolean
  comment: string | null
  distinctCount: number | null
  nullCount: number | null
  totalRows: number | null
  dimensionCandidate: boolean
  dimensionRank: number | null
  dimensionSelected: boolean
}

export interface TimeColumnCandidate {
  name: string
  dataType: string
  distinctCount: number | null
  note: string | null
}

export interface SuggestedCheck {
  name: string
  metricType: string
  columnName: string | null
  caliber: string
  unit: string | null
}

export interface DimensionCandidate {
  column: string
  rank: number
  cardinality: number
  distinctRatio: number
  reason: string
  defaultSelected: boolean
}

export interface OnboardPreview {
  table: string
  schema: string | null
  snapshot: boolean
  previewDay: string
  columns: ColumnView[]
  timeColumnCandidates: TimeColumnCandidate[]
  suggestedChecks: SuggestedCheck[]
  dimensionCandidates: DimensionCandidate[]
}

export interface CheckDraft {
  name: string
  columnName: string | null
  metricJson: string
  detectJson: string
  caliber: string
  scheduleJson: string
}

/** ES 的索引名模式。 */
export type EsIndexKind = 'WILDCARD' | 'DATED'

export interface OnboardCommit {
  datasourceId: number
  schema: string | null
  table: string
  label: string | null
  comment: string | null
  timeColumn: string | null
  snapshot: boolean
  partitionMode: string
  primaryKey: string | null
  columns: ColumnView[]
  checks: CheckDraft[]
  /** ES 专用：WILDCARD / DATED；关系库传 null */
  esIndexKind?: EsIndexKind | null
  /** ES 专用：索引名模式，如 sk_traffic_pos_day_* */
  esIndexTemplate?: string | null
  /** ES 专用：DATED 的日期格式，如 yyyyMMdd */
  esDateFormat?: string | null
}

// ── 检查的创建/更新 ──

/** 指标类型。与 engine 的 MetricType 一致。 */
export type MetricTypeName =
  | 'ROW_COUNT' | 'NULL_RATE' | 'DISTINCT_COUNT' | 'FRESHNESS'
  | 'SCHEMA_CHANGE' | 'ENUM_SET' | 'EXPRESSION'

export type PeriodCompareName = 'MOM' | 'YOY'

export type DirectionName = 'TWO_SIDED' | 'UPPER' | 'LOWER'

/**
 * 试跑请求：保存前的一次真实查询。
 *
 * <p>字段只覆盖指标本身，不含调度/严重度——试跑不关心什么时候跑。
 */
export interface TryRunRequest {
  tableId: number
  metricType: string
  columnName: string | null
  expression: string | null
  filter: string | null
  /** 业务时间；省略则后端按昨天 */
  targetDay?: string | null
}

/**
 * 试跑结果。
 *
 * <p>`ok=false` 是**正常返回值**，不是错误：列名拼错、目标库不支持某个函数，
 * 都是用户要看的答案。`hint` 把数据库的报错翻译成下一步动作。
 */
export interface TryRunResult {
  ok: boolean
  value: number | null
  /** 实际执行的 SQL（参数已内联），用于对照 */
  sql: string | null
  elapsedMs: number
  error: string | null
  hint: string | null
}

export interface CheckSaveRequest {
  tableId: number
  name: string
  columnName: string | null
  metricType: MetricTypeName
  /** 仅 EXPRESSION：聚合表达式 */
  expression?: string | null
  /** 仅 EXPRESSION：附加过滤条件 */
  filter?: string | null
  periodCompare?: PeriodCompareName | null
  periodChangeThreshold?: number | null
  /** 参照期偏移天数；null/0 表示用 periodCompare 的预设（环比 1、同比 7） */
  periodOffsetDays?: number | null
  /** 固定上限：超过即判异常 */
  fixedUpper?: number | null
  /** 固定下限：低于即判异常 */
  fixedLower?: number | null
  direction?: DirectionName | null
  caliber: string
  scheduleJson?: string | null
  enabled?: boolean | null
}

// ── 基线视图 ──

/** 指标时间序列中的一个点。基带字段在历史不足时为 null。 */
export interface SeriesPoint {
  ts: string
  value: number
  sampled: boolean
  /** 该点当时算出的基线中心；历史不足时为 null */
  center: number | null
  /** 基带下界 = center − 3σ */
  lower: number | null
  /** 基带上界 = center + 3σ */
  upper: number | null
  sigma: number | null
  historySize: number
}

export interface MetricSeries {
  checkId: number
  checkName: string
  from: string
  to: string
  points: SeriesPoint[]
  /** 一句话说明基带是怎么算的，直接显示给用户 */
  baselineExplanation: string
  /** 最近一次执行时落库的基线 JSON（原始依据） */
  lastRunBaselineJson?: string
}
