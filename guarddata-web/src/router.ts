import { createRouter, createWebHistory } from 'vue-router'
import { checkSession, ensureIdentity } from './composables/useSession'
import { P } from './permissions'

/**
 * 导航清单：路径、名称、标题、以及**进入它需要的权限**。
 *
 * 导航与路由守卫读同一份，免得"菜单里看得见、点进去被弹回"。
 *
 * 顺序即导航顺序，按「先配什么、再看什么」排：
 *   数据源 → 检查 → 事件 → 质量看板
 * 数据源排第一：没配数据源什么都做不了。事件排第三：
 * 它才是日常打开系统时最先看的东西，但配置顺序上在检查后面。
 */
export interface NavItem {
  name: string
  path: string
  label: string
  /** 进入需要的权限码。undefined 表示只要求登录。 */
  permission?: string
  /** 任一即可。用于两个角色都该看到的页面（与后端上报的 anyPermission 同义）。 */
  anyPermission?: readonly string[]
}

export const NAV_ITEMS: readonly NavItem[] = [
  {
    name: 'datasources',
    path: '/datasources',
    label: '数据源',
    permission: P.ADMIN_DATASOURCES,
  },
  {
    name: 'onboard',
    path: '/onboard',
    label: '接入表',
    // 与后端上报的 NAV 同一条判据：两个码任一即可（见 GuardPermissionCatalog.NAV）
    anyPermission: [P.ADMIN_TABLES, P.ADMIN_CHECKS],
  },
  {
    name: 'checks',
    path: '/checks',
    label: '检查',
    permission: P.ADMIN_CHECKS,
  },
  {
    name: 'incidents',
    path: '/incidents',
    label: '事件',
    permission: P.ALERT_VIEW,
  },
]

/**
 * 按权限过滤导航。
 *
 * 与后端上报给 IAM 的 `GuardPermissionCatalog.NAV` **同一判据**：
 * 两处不一致的表现是"导航里看得见、点进去被弹回"——那是最让人困惑的失败。
 *
 * @param permissions 当前主体持有的权限码
 */
export function visibleNav(permissions: readonly string[]): NavItem[] {
  const granted = new Set(permissions)
  return NAV_ITEMS.filter((item) => {
    if (item.anyPermission && item.anyPermission.length > 0) {
      return item.anyPermission.some((code) => granted.has(code))
    }
    return item.permission === undefined || granted.has(item.permission)
  })
}

export const router = createRouter({
  history: createWebHistory('/app/'),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('./views/LoginView.vue'),
    },
    {
      path: '/onboard',
      name: 'onboard',
      component: () => import('./views/OnboardView.vue'),
    },
    { path: '/', redirect: '/incidents' },
    {
      path: '/datasources',
      name: 'datasources',
      component: () => import('./views/DatasourceListView.vue'),
    },
    {
      path: '/checks',
      name: 'checks',
      component: () => import('./views/CheckListView.vue'),
    },
    {
      path: '/incidents',
      name: 'incidents',
      component: () => import('./views/IncidentListView.vue'),
    },
    {
      path: '/incidents/:id',
      name: 'incident-detail',
      component: () => import('./views/IncidentDetailView.vue'),
    },
    {
      path: '/:pathMatch(.*)*',
      name: 'not-found',
      component: () => import('./views/NotFoundView.vue'),
    },
  ],
})

/**
 * 会话守卫。
 *
 * 未登录时跳登录页，并把当前路径带上——登录后回到原处。
 *
 * **不缓存"已登录"状态**：每次导航都问一次网关。多一次往返换来的是
 * "会话过期后第一下点击就跳登录"，而不是点出一堆 401 才明白。
 * （`/bff/me` 很轻，且浏览器会复用连接。）
 */
router.beforeEach(async (to) => {
  if (to.name === 'login') return true

  const ok = await checkSession()
  if (ok) {
    // 首次进入时等身份就绪，再渲染带导航的壳。见 ensureIdentity 的说明
    await ensureIdentity()
    return true
  }

  // 未登录 → 本应用的跳转页。它再跳网关 /bff/login → IAM 登录页。
  // **redirect 参数不再传**：登录成功后由网关的 request cache 回到原处，
  // 而每个应用关心"回到哪一页"会让 IAM 的 returnTo 变成跨应用拼接
  return { name: 'login' }
})
