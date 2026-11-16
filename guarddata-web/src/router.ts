import { createRouter, createWebHistory } from 'vue-router'
import { checkSession } from './composables/useSession'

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
}

export const NAV_ITEMS: readonly NavItem[] = [
  {
    name: 'datasources',
    path: '/datasources',
    label: '数据源',
    permission: 'guard.admin.datasources',
  },
  {
    name: 'checks',
    path: '/checks',
    label: '检查',
    permission: 'guard.admin.checks',
  },
  {
    name: 'incidents',
    path: '/incidents',
    label: '事件',
    permission: 'guard.alert.view',
  },
]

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
  if (ok) return true

  return { name: 'login', query: { redirect: to.fullPath } }
})
