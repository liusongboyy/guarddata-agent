/**
 * 后端接口封装。**每个函数对应一个后端端点**，不做聚合——
 * 聚合逻辑在视图层，这样「哪个请求慢/失败」在 DevTools 里一眼可见。
 */
import { del, get, post, put } from './http'
import type {
  Attribution,
  Check,
  ConnectionTestResult,
  Datasource,
  DatasourceSaveRequest,
  Incident,
  IncidentDetail,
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

// ── 检查 ──

export const listChecks = (tableId: number) =>
  get<Check[]>(`${BASE}/admin/checks?tableId=${tableId}`)

export const getCheck = (id: number) =>
  get<Check>(`${BASE}/admin/checks/${id}`)

/**
 * 手工触发一条检查。
 *
 * @param targetDay 业务时间；省略则后端用「昨天」
 */
export const runCheck = (id: number, targetDay?: string) => {
  const q = targetDay ? `?targetDay=${encodeURIComponent(targetDay)}` : ''
  return post<RunResult>(`${BASE}/admin/checks/${id}/run${q}`)
}

// ── 事件 ──

export const listIncidents = (status?: IncidentStatus | null, limit = 50) => {
  const params = new URLSearchParams()
  if (status) params.set('status', status)
  params.set('limit', String(limit))
  return get<Incident[]>(`${BASE}/incidents?${params}`)
}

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
