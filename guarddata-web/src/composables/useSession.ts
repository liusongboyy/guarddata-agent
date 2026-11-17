/**
 * 会话状态。
 *
 * ## 前端不持有令牌
 *
 * BFF 模式下登录由网关完成，浏览器只有会话 Cookie。
 * 前端唯一需要知道的是"这个会话还活着吗"——用 `/bff/me` 判断。
 *
 * ## 为什么不用 localStorage 存登录态
 *
 * localStorage 的"已登录"标记与真实会话是两份状态，迟早会不一致：
 * 会话过期了但标记还在，用户看到界面却每个请求都 401。
 * 以 `/bff/me` 的响应为唯一真相。
 */
import { readonly, ref } from 'vue'

export interface SessionUser {
  subject: string
  name: string
}

const user = ref<SessionUser | null>(null)
const checked = ref(false)

/** 当前用户。未登录为 null。 */
export const currentUser = readonly(user)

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
 * 登录。
 *
 * 发到网关的 `/bff/login`：它转给 IAM 校验，成功后把令牌写进
 * HttpOnly Cookie。**令牌不返回给前端**——这正是 BFF 的意义。
 *
 * @throws Error 账号密码不正确时
 */
export async function login(username: string, password: string): Promise<void> {
  const res = await fetch('/bff/login', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify({ username, password }),
  })

  if (res.ok) {
    // 重新检查会话，让 currentUser 立刻反映登录状态
    await checkSession()
    return
  }

  let message = '登录失败'
  try {
    const body = (await res.json()) as { message?: string }
    if (body.message) message = body.message
  } catch {
    // 响应不是 JSON（如网关 502 的 HTML 页）——用默认信息
  }
  throw new Error(message)
}

/**
 * 退出。
 *
 * 走**网关的** `/bff/logout`（不是 service）：会话在网关，
 * service 不看 Cookie，清不到它。
 *
 * 用整页跳转而不是 fetch + 前端路由：退出要让浏览器丢掉所有会话状态，
 * 而 fetch 拿到的重定向会被跟随成一个普通请求——Cookie 清掉了，
 * 但页面内存里的用户信息还在。
 */
export function logout() {
  // 用 replace 而不是 href：退出后不该能"后退"回到已登录的页面
  window.location.replace('/bff/logout')
}
