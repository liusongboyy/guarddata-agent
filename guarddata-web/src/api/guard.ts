/**
 * 后端接口封装。**每个函数对应一个后端端点**，不做聚合——
 * 聚合逻辑在视图层，这样「哪个请求慢/失败」在 DevTools 里一眼可见。
 */
import { del, get, post, put } from './http'
import type {
  Attribution,
  MetricSeries,
  Check,
  CheckSaveRequest,
  TryRunRequest,
  TryRunResult,
  ConnectionTestResult,
  Datasource,
  DatasourceSaveRequest,
  GuardTable,
  Incident,
  MetaTable,
  OnboardCommit,
  OnboardPreview,
  IncidentDetail,
  Page,
  RunResult,
} from './types'

const BASE = '/api/guard'

// ── 数据源 ──

export const listDatasources = () =>
  get<Datasource[]>(`${BASE}/admin/datasources`)

export const getDatasource = (id: number) =>
  get<Datasource>(`${BASE}/admin/datasources/${id}`)

export const createDatasource = (req: DatasourceSaveRequest) =>
  post<number>(`${BASE}/admin/datasources`, req)

export const updateDatasource = (id: number, req: DatasourceSaveRequest) =>
  put<void>(`${BASE}/admin/datasources/${id}`, req)

export const deleteDatasource = (id: number) =>
  del<void>(`${BASE}/admin/datasources/${id}`)

/** 测试连接。接受**未保存的表单内容**，不是 id。 */
export const testConnection = (req: DatasourceSaveRequest) =>
  post<ConnectionTestResult>(`${BASE}/admin/datasources/test`, req)

// ── 接入的表 ──

/** 列出接入的表。检查页的入口——没有它人不知道该填哪个表 id。 */
export const listTables = (datasourceId?: number | null) => {
  const q = datasourceId ? `?datasourceId=${datasourceId}` : ''
  return get<GuardTable[]>(`${BASE}/admin/tables${q}`)
}

/**
 * 移除接入。
 *
 * 移除的是**接入登记**（gd_table 与列快照），不是业务库里的表——
 * 本产品从不写业务库。有检查/异常/事件时后端会拒绝并说明原因。
 */
export const removeTable = (id: number) =>
  del<void>(`${BASE}/admin/tables/${id}`)

// ── 接入向导 ──

/** 数据源里可接入的表（已排除接入过的）。 */
export const listOnboardTables = (datasourceId: number) =>
  get<MetaTable[]>(`${BASE}/admin/onboard/tables?datasourceId=${datasourceId}`)

/** 画像预览。**会真扫一次业务库**，不落库。 */
export const previewOnboard = (params: {
  datasourceId: number
  schema?: string | null
  table: string
  timeColumn?: string | null
  targetDay?: string | null
}) => {
  const q = new URLSearchParams({ datasourceId: String(params.datasourceId), table: params.table })
  if (params.schema) q.set('schema', params.schema)
  if (params.timeColumn) q.set('timeColumn', params.timeColumn)
  if (params.targetDay) q.set('targetDay', params.targetDay)
  return get<OnboardPreview>(`${BASE}/admin/onboard/preview?${q}`)
}

/** 落库：接入表 + 列快照 + 勾选的检查。 */
export const commitOnboard = (req: OnboardCommit) =>
  post<number>(`${BASE}/admin/onboard`, req)

// ── 检查 ──

export const listChecks = (tableId: number) =>
  get<Check[]>(`${BASE}/admin/checks?tableId=${tableId}`)

export const getCheck = (id: number) =>
  get<Check>(`${BASE}/admin/checks/${id}`)

/** 新建检查。EXPRESSION 类型会在服务端跑四道闸门。 */
export const createCheck = (req: CheckSaveRequest) =>
  post<number>(`${BASE}/admin/checks`, req)

export const updateCheck = (id: number, req: CheckSaveRequest) =>
  put<void>(`${BASE}/admin/checks/${id}`, req)

/** 删除。有执行记录的检查会被拒绝——应改为停用。 */
export const deleteCheck = (id: number) =>
  del<void>(`${BASE}/admin/checks/${id}`)

/**
 * 试跑一条**尚未保存**的配置。
 *
 * <p>与 {@link runCheck} 的区别：试跑不写任何表、不做判定，
 * 只在业务库上真跑一次并返回取值或失败原因。
 *
 * <p>**失败不会 reject。** 后端固定返回 200 且结果里带 `ok=false`，
 * 因为"列名拼错"是用户要看的答案，不是"服务坏了"。
 */
export const tryRunCheck = (req: TryRunRequest) =>
  post<TryRunResult>(`${BASE}/admin/checks/try-run`, req)

/**
 * 手工触发一条检查。
 *
 * @param targetDay 业务时间；省略则后端用「昨天」
 */
export const runCheck = (id: number, targetDay?: string) => {
  const q = targetDay ? `?targetDay=${encodeURIComponent(targetDay)}` : ''
  return post<RunResult>(`${BASE}/admin/checks/${id}/run${q}`)
}

/**
 * 指标时间序列 + 基带。
 *
 * 回答「这条指标过去是什么走势、这个点算不算偏」。
 * 读的是本系统的指标点表，**不查业务库**，所以每次打开都安全。
 */
export const getCheckSeries = (checkId: number, days = 30) =>
  get<MetricSeries>(`${BASE}/admin/checks/${checkId}/series?days=${days}`)

// ── 事件 ──

/**
 * 事件分页。
 *
 * @param status  状态筛选；null 表示全部
 * @param page    页码，从 1 开始
 * @param size    每页条数
 * @param keyword 关键字（表名 / 标题 / 编号 / 忽略原因）。**服务端过滤**，
 *                所以搜索结果跨页有效，分页总数也是筛选后的。
 */
export const listIncidents = (
  status: IncidentStatus | null,
  page = 1,
  size = 20,
  keyword = '',
): Promise<Page<Incident>> => {
  const params = new URLSearchParams()
  if (status) params.set('status', status)
  if (keyword.trim()) params.set('keyword', keyword.trim())
  params.set('page', String(page))
  params.set('size', String(size))
  return get<Page<Incident>>(`${BASE}/incidents?${params}`)
}

/**
 * 各状态的事件数。
 *
 * 列表页顶部的概览用它。**与分页接口分开**：分页只回当前筛选下的总数，
 * 而"待处理 3 / 处理中 1 / 已解决 12"需要跨状态的全量计数。
 */
export const getIncidentCounts = () =>
  get<Record<'OPEN' | 'ACKNOWLEDGED' | 'RESOLVED' | 'IGNORED' | 'TOTAL', number>>(
    `${BASE}/incidents/counts`)

export const getIncident = (id: number) =>
  get<IncidentDetail>(`${BASE}/incidents/${id}`)

export type IncidentAction = 'ACKNOWLEDGE' | 'RESOLVE' | 'IGNORE'

export const transitionIncident = (id: number, action: IncidentAction, reason?: string) =>
  post<string>(`${BASE}/incidents/${id}/transition`, { action, reason })

/** 「这是误报」。返回后端给的一句后续建议。 */
export const reportFalsePositive = (id: number, reason?: string) =>
  post<string>(`${BASE}/incidents/${id}/false-positive`, { reason })

// ── 归因 ──

/** 读已缓存的归因。没算过时 data 为 null。 */
export const getAttribution = (incidentId: number) =>
  get<Attribution | null>(`${BASE}/incidents/${incidentId}/attribution`)

/** 归因（或重新归因）。会真的打业务库，所以不自动触发。 */
export const runAttribution = (incidentId: number) =>
  post<Attribution>(`${BASE}/incidents/${incidentId}/attribute`)

type IncidentStatus = 'OPEN' | 'ACKNOWLEDGED' | 'RESOLVED' | 'IGNORED'
