/**
 * 功能权限码（guarddata 侧）。
 *
 * 与后端的 `GuardPermissionCatalog` 一一对应，由后端启动时上报给 IAM。
 * **写常量而不是到处拼裸字符串**：打错一个字母不会报错，
 * 只会表现为"这个按钮永远不出现"，极难发现。
 */
export const P = {
  // 数据质量管理台
  ADMIN_DATASOURCES: 'guard.admin.datasources',
  ADMIN_DATASOURCES_WRITE: 'guard.admin.datasources.write',
  ADMIN_DATASOURCES_DELETE: 'guard.admin.datasources.delete',
  ADMIN_DATASOURCES_TEST: 'guard.admin.datasources.test',

  ADMIN_TABLES: 'guard.admin.tables',
  ADMIN_TABLES_WRITE: 'guard.admin.tables.write',
  ADMIN_TABLES_DELETE: 'guard.admin.tables.delete',
  ADMIN_TABLES_PROFILE: 'guard.admin.tables.profile',

  ADMIN_CHECKS: 'guard.admin.checks',
  ADMIN_CHECKS_WRITE: 'guard.admin.checks.write',
  ADMIN_CHECKS_DELETE: 'guard.admin.checks.delete',
  ADMIN_CHECKS_TRYRUN: 'guard.admin.checks.tryrun',

  // 异常与事件
  ALERT_VIEW: 'guard.alert.view',
  ALERT_HANDLE: 'guard.alert.handle',
  ALERT_SILENCE: 'guard.alert.silence',
  ALERT_FEEDBACK: 'guard.alert.feedback',
} as const

export type PermissionCode = (typeof P)[keyof typeof P]

/**
 * 管理台的**页面**权限。
 *
 * 用于回答"这个人能不能进管理台"。判据与后端
 * `GuardPermissionCatalog.adminPageCodes()` 一致——两处不一致的表现是
 * "导航里看得见、点进去被弹回"。
 */
export const ADMIN_PAGE_CODES: readonly string[] = [
  P.ADMIN_DATASOURCES,
  P.ADMIN_TABLES,
  P.ADMIN_CHECKS,
]

/** 是否拥有任一管理页权限。 */
export function canConfig(permissions: readonly string[]): boolean {
  return ADMIN_PAGE_CODES.some((code) => permissions.includes(code))
}
