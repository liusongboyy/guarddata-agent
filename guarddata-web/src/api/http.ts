/**
 * HTTP 基础设施。
 *
 * ## 凭据只走 Cookie，而且是网关的会话 Cookie
 *
 * 登录由网关的 BFF 完成，浏览器只有会话 Cookie（HttpOnly），
 * **拿不到也不需要 access token**。service 不接受浏览器直连，
 * 所以所有请求都发到 `/api/**`，由网关转发。
 *
 * ## 写请求要带 CSRF token
 *
 * 会话 Cookie 鉴权必须防 CSRF。网关下发非 HttpOnly 的 `XSRF-TOKEN` Cookie，
 * 前端读出来回填到 `X-XSRF-TOKEN` 头（Spring Security 的约定）。
 * 读不到就照发——让后端判 403，而不是在这里静默跳过。
 *
 * ## 业务错误在 body 里，HTTP 状态码只管传输与鉴权
 *
 * 后端统一信封 `{code, message, data}`，`code === 0` 才是业务成功。
 * 只看 HTTP 200 会把"业务拒绝"当成"成功"，然后拿着 `data: null` 往下走——
 * 失败点是下一屏的空指针，离真实原因很远。
 */

/** 后端统一信封。 */
interface Envelope<T> {
  code: number
  message: string
  data: T
}

/** 接口错误。带 HTTP 状态码，调用方可据此分支（401 跳登录）。 */
export class ApiError extends Error {
  readonly status: number
  readonly bizCode: number

  constructor(status: number, message: string, bizCode = -1) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.bizCode = bizCode
  }
}

/** 从任意抛出物里取可读信息。不用 `any`——外部输入一律先当 unknown。 */
export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) return error.message
  if (error instanceof Error) return error.message
  return '未知错误'
}

/** 从 Cookie 读 CSRF token；读不到返回 null。 */
export function csrfToken(): string | null {
  const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/)
  return match && match[1] ? decodeURIComponent(match[1]) : null
}

async function parse<T>(response: Response): Promise<T> {
  // 204 或空响应体时不尝试解析——那会抛一个与真实原因无关的语法错误
  const text = await response.text()
  if (!text) {
    if (!response.ok) {
      throw new ApiError(response.status, `请求失败（HTTP ${response.status}）`)
    }
    return null as T
  }

  let body: Envelope<T>
  try {
    body = JSON.parse(text) as Envelope<T>
  } catch {
    // 不是 JSON（如网关的 502 HTML 错误页）——用状态码，不把 HTML 塞进提示
    if (!response.ok) {
      throw new ApiError(response.status, `请求失败（HTTP ${response.status}）`)
    }
    throw new ApiError(response.status, '响应不是合法的 JSON')
  }

  if (!response.ok) {
    throw new ApiError(response.status, body.message || `请求失败（HTTP ${response.status}）`,
      body.code)
  }
  // HTTP 200 但业务失败：必须当成错误，否则调用方会拿着 null 往下走
  if (body.code !== 0) {
    throw new ApiError(response.status, body.message || '业务处理失败', body.code)
  }
  return body.data
}

async function send<T>(method: string, url: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  const csrf = csrfToken()
  if (csrf) headers['X-XSRF-TOKEN'] = csrf

  const response = await fetch(url, {
    method,
    credentials: 'same-origin',
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  return parse<T>(response)
}

export function get<T>(url: string): Promise<T> {
  return send<T>('GET', url)
}

export function post<T>(url: string, body?: unknown): Promise<T> {
  return send<T>('POST', url, body ?? {})
}

export function put<T>(url: string, body?: unknown): Promise<T> {
  return send<T>('PUT', url, body ?? {})
}

export function del<T>(url: string): Promise<T> {
  return send<T>('DELETE', url, {})
}
