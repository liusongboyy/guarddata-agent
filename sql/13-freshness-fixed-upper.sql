-- 给已有的数据延迟检查补上固定上限 2 天（172800 秒）。
--
-- 背景：CheckSuggester 现在给延迟检查带 fixedUpper（抓"至少一整个分区
-- 没有数据"），但那只影响**之后新接入**的表。已有检查的 detect_json
-- 里没有这个字段，于是冷启动期断数仍会静默——正是新逻辑想修的洞。
--
-- 为什么是 2 天：延迟 = 分区右边界 − 时间列最大值。日更表的正常值贴着
-- 1 天（实测 86400 秒）；一天没产出就是 2 天。比 2 天小的值会在
-- "凌晨跑批时当天分区还没产出"上误报。
--
-- 为什么是固定值：本系统调度粒度就是天（targetDay 是 LocalDate），
-- 接入时也不采集分区粒度（partition_mode 只有 RANGE / NONE）。
-- 小时更的表用这个上限会报警偏晚，但不会误报，方向是安全的。
--
-- 幂等：只补缺的，不动已配的值。

UPDATE gd_check
SET detect_json = JSON_SET(detect_json, '$.fixedUpper', 172800.0)
WHERE JSON_UNQUOTE(JSON_EXTRACT(metric_json, '$.type')) = 'FRESHNESS'
  AND JSON_EXTRACT(detect_json, '$.fixedUpper') IS NULL;
