/**
 * 会话与身份。
 *
 * ## 前端不持有令牌
 *
 * BFF 模式下登录由网关 + IAM 完成，浏览器只有会话 Cookie。
 * 前端唯一需要知道的是"这个会话还活着吗"——用网关的 `/bff/me` 判断。
 *
 * ## 为什么不用 localStorage 存登录态
 *
 * localStorage 的"已登录"标记与真实会话是两份状态，迟早会不一致：
 * 会话过期了但标记还在，用户看到界面却每个请求都 401。
 * 以 `/bff/me` 的响应为唯一真相。
 *
 * ## 身份与权限取两处
 *
 * - **登录态**取网关：`/bff/me`。它只回答"会话在不在"
 * - **能不能做什么**取 service：`/api/guard/me`。它读令牌内省结果，
 *   与后端 `@PreAuthorize` 同源
 *
 * 用网关的会话属性去判权限，会出现"管理员改完权限、用户不重新登录就看不到"。
 */
import { readonly, ref } from 'vue'
import { get } from '../api/http'
import { canConfig as anyAdminPage } from '../permissions'

export interface SessionUser {
  subject: string
  name: string
}

export interface Identity {
  username: string
  displayName: string
  roles: string[]
  permissions: string[]
  canConfig: boolean
}

const user = ref<SessionUser | null>(null)
const identity = ref<Identity | null>(null)
const checked = ref(false)

/** 当前用户（登录态）。未登录为 null。 */
export const currentUser = readonly(user)

/** 当前身份（含权限）。取不到时为 null——界面据此藏起所有操作入口。 */
export const currentIdentity = readonly(identity)

/** 是否已经检查过一次（避免首屏闪一下登录页）。 */
export const sessionChecked = readonly(checked)

/**
 * 检查会话。
 *
 * @returns 是否已登录
 */
export async function checkSession(): Promise<boolean> {
  try {
    const res = await fetch('/bff/me', {
      credentials: 'same-origin',
      headers: { Accept: 'application/json' },
    })
    if (res.status === 401) {
      user.value = null
      identity.value = null
      return false
    }
    if (!res.ok) {
      // 网关不可达等情况：当成未登录，但不要让页面卡在空白
      user.value = null
      return false
    }
    const body = (await res.json()) as { authenticated?: boolean; subject?: string; name?: string }
    if (body.authenticated) {
      user.value = { subject: body.subject ?? '', name: body.name ?? '' }
      return true
    }
    user.value = null
    return false
  } catch {
    user.value = null
    return false
  } finally {
    checked.value = true
  }
}

/**
 * 拉当前身份。
 *
 * 失败时把 identity 清空而不是保留旧值：**藏起按钮比显示一个点了会 403 的按钮好**。
 */
export async function refreshIdentity(): Promise<void> {
  try {
    const me = await get<{
      username: string
      displayName: string
      roles: string[]
      permissions: string[]
    }>('/api/guard/me')
    const permissions = Array.isArray(me.permissions) ? me.permissions : []
    identity.value = {
      username: me.username ?? '',
      displayName: me.displayName || me.username || '',
      roles: Array.isArray(me.roles) ? me.roles : [],
      permissions,
      // 判据与后端一致，见 permissions.ts
      canConfig: anyAdminPage(permissions),
    }
  } catch {
    identity.value = null
  }
}

/**
 * 确保身份已加载。
 *
 * 路由守卫在**首次导航**时等它，之后直接返回缓存值：
 * 不等的话首屏会先渲染一个没有导航栏的壳，然后导航突然出现——
 * 那一下闪烁会被读成"页面加载失败了一瞬"。
 *
 * 每次导航都重新拉一次没有意义：权限变更的感知延迟由后端的内省缓存
 * （30 秒）决定，前端多问几次不会让任何东西更及时。
 */
let identityInFlight: Promise<void> | null = null

export async function ensureIdentity(): Promise<void> {
  if (identity.value !== null) return
  if (identityInFlight !== null) return identityInFlight
  identityInFlight = refreshIdentity().finally(() => {
    identityInFlight = null
  })
  return identityInFlight
}

/** 是否拥有某个功能权限码。identity 还没拿到时一律 false（藏起来）。 */
export function hasPermission(code: string): boolean {
  return identity.value?.permissions.includes(code) ?? false
}

/**
 * 登录入口。
 *
 * 交给网关的 `/bff/login`：它 302 到 IAM 的授权端点，IAM 自己渲染登录页。
 * **本应用没有登录表单**——密码只在 IAM 一处，多一个输入框就会让人以为有两套账号。
 */
export function loginUrl(): string {
  return '/bff/login'
}

/**
 * 退出。
 *
 * 两步，顺序不能反：
 *
 * 1. 清 IAM 的 SSO 会话（浏览器直接 POST，带 IAM 的 CSRF token）。
 *    不清的话，回到登录页时 IAM 仍认得那个会话，会静默重新登录——
 *    用户看起来"退不出去"
 * 2. 清网关的 BFF 会话，然后整页跳转到登录入口
 *
 * **用整页跳转而不是 fetch + 前端路由**：退出要让浏览器丢掉所有会话状态，
 * 而 fetch 拿到的重定向会被跟随成一个普通请求——Cookie 清掉了，
 * 但页面内存里的用户信息还在。
 */
export async function logout(): Promise<void> {
  // **先确保两个 CSRF Cookie 都在。**
  //
  // `XSRF-TOKEN` 由网关下发给 `/app/**`，`IAM-XSRF-TOKEN` 由 IAM 下发给
  // `/iam/**`。用户如果只在新标签里打开了某个深链接就点退出，
  // 可能一个都还没拿到——那时 logout 会 403，而 403 的表现是
  // "网关会话没清掉，刷新又进去了"。
  //
  // 一次 GET 代价很小（页面本来就加载过），换来的是退出**一定**生效。
  if (!iamCsrfToken() || !gatewayCsrfToken()) {
    try {
      await fetch('/app/', { credentials: 'same-origin' })
      await fetch('/iam/auth/csrf', { credentials: 'same-origin' })
    } catch {
      // 拿不到就照旧往下走：让后端判 403，而不是在这里静默跳过
    }
  }

  const csrf = iamCsrfToken()
  try {
    await fetch('/iam/auth/logout', {
      method: 'POST',
      credentials: 'same-origin',
      headers: csrf ? { 'X-XSRF-TOKEN': csrf } : {},
    })
  } catch {
    // IAM 不可达时不阻断网关登出，否则用户会卡在"已登录"状态
  }

  try {
    // 网关的登出要求 CSRF（它面向浏览器，Cookie 凭据必须防伪造）
    const csrf = gatewayCsrfToken()
    await fetch('/bff/logout', {
      method: 'POST',
      credentials: 'same-origin',
      headers: csrf ? { 'X-XSRF-TOKEN': csrf } : {},
    })
  } catch {
    // 网关登出失败也要离开当前页面：停在这里比"会话没清干净"更糟
  }

  // 清内存里的身份，避免跳转前那一瞬间还显示旧用户名
  identity.value = null
  user.value = null

  // replace：登出后按"后退"不该回到已失效的页面
  window.location.replace(loginUrl())
}

/** 网关的 CSRF token。 */
function gatewayCsrfToken(): string | null {
  const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/)
  return match && match[1] ? decodeURIComponent(match[1]) : null
}

/** IAM 的 CSRF Cookie 名与网关的 `XSRF-TOKEN` 不同，必须分别读取。 */
function iamCsrfToken(): string | null {
  const match = document.cookie.match(/(?:^|;\s*)IAM-XSRF-TOKEN=([^;]+)/)
  return match && match[1] ? decodeURIComponent(match[1]) : null
}
