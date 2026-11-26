/**
 * 执行计划的共享定义。
 *
 * <p>单独一个 .ts 而不是放在 ScheduleEditor.vue 里：`<script setup>`
 * 不允许 ES export，而常量与类型需要被 OnboardView 与 CheckForm 共用。
 */

/** 与后端 {@code CheckSaveService.DEFAULT_SCHEDULE} 一致：每天 06:00。 */
export const DEFAULT_CRON = '0 0 6 * * *'

/** 执行计划：什么时候跑、跑哪一天的分区。 */
export interface ScheduleValue {
  cron: string
  timezone: string
  /** 业务时间相对执行日的偏移：-1 = 昨天，0 = 当天 */
  windowOffset: number
}

/** 默认计划。 */
export function defaultSchedule(): ScheduleValue {
  return { cron: DEFAULT_CRON, timezone: 'Asia/Shanghai', windowOffset: -1 }
}
