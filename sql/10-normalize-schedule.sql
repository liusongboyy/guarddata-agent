-- =====================================================================
-- 统一 schedule_json 的 cron 写法
--
-- 起因：早期的检查写入 `0 30 6 * * ?`（日、周用问号占位，Quartz 风格）。
-- Spring 的 CronExpression 接受它，运行完全正常。
--
-- 但前端 ScheduleEditor 靠**反推**判断该显示哪个预设（每天/每周/每月），
-- 而它的正则只匹配 `*`，不匹配 `?`。于是这些检查在界面上显示成
-- 「自定义」，人打开编辑器会以为这条检查配了特殊计划，其实只是
-- 每天 06:30。
--
-- **语义完全等价**：Quartz 里 `?` 表示"不指定"，与 `*` 在
-- 「日 月 周」三者只关心其一时是同一个意思。这里只改写法，不改行为。
--
-- 幂等：只更新含 `?` 的行，重复执行不会有副作用。
-- =====================================================================

-- 先看一眼要改哪些
SELECT id, name, `schedule_json`
FROM `gd_check`
WHERE `schedule_json` LIKE '%?%'
ORDER BY id;

-- 替换：日、周字段上的 ? → *
-- 只在这两个位置做替换（第 4、6 段），不碰其它字段——
-- 一个误改（比如把 `?` 当成通配符塞进月份）会静默改变触发时间
UPDATE `gd_check`
SET `schedule_json` = JSON_SET(
    `schedule_json`,
    '$.cron', REPLACE(REPLACE(JSON_UNQUOTE(JSON_EXTRACT(`schedule_json`, '$.cron')), ' * * ?', ' * * *'), ' ? ', ' * ')
)
WHERE `schedule_json` LIKE '%?%';

-- 核对：应当没有残留的 ?
SELECT COUNT(*) AS remaining_question_mark
FROM `gd_check`
WHERE `schedule_json` LIKE '%?%';

-- 核对：全部检查的计划一览
SELECT id, name, JSON_UNQUOTE(JSON_EXTRACT(`schedule_json`, '$.cron')) AS cron
FROM `gd_check` ORDER BY id;
