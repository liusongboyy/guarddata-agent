-- 给已有的行数检查补上固定下限 1。
--
-- 背景：CheckSuggester 现在给行数检查带 fixedLower=1（抓"分区一行都没有"），
-- 但那只影响**之后新接入**的表。已有检查的 detect_json 里没有这个字段，
-- 于是连续断数的第二天仍会静默——恰好是新逻辑想修的那个洞。
--
-- 为什么是 1 而不是 0：判定用严格小于（current < lower），
-- 写 0 时 0 < 0 为假，恰好漏掉唯一该抓的值。
--
-- 幂等：只补缺的，不动已配的值。人可以手工改成别的下限，重跑不会覆盖。

UPDATE gd_check
SET detect_json = JSON_SET(detect_json, '$.fixedLower', 1.0)
WHERE JSON_UNQUOTE(JSON_EXTRACT(metric_json, '$.type')) = 'ROW_COUNT'
  AND JSON_EXTRACT(detect_json, '$.fixedLower') IS NULL;
