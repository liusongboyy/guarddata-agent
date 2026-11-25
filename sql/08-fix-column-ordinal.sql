-- =====================================================================
-- 修复：gd_table_column.ordinal_position 全是 0
--
-- 起因：OnboardService.toColumnView 把 ordinal 写死成 0，于是接入时
-- 落库的列位置全部为 0。而结构变更检测靠 ordinal_position 判断
-- "列顺序有没有变"——全 0 时排序退化成按列名，于是每次比对都报
-- 「列顺序变化」。一个恒假的告警，而它看起来像真消息。
--
-- 代码已修（新接入会写对位置），本脚本修复**已有数据**。
--
-- 怎么补：按 gd_table_column.id 的顺序回填。id 是自增主键，而插入顺序
-- 就是预览返回的列顺序（即库里的原始顺序），所以它比 ordinal_position 可信。
--
-- 幂等：只更新 ordinal_position = 0 或为 NULL 的行。
-- =====================================================================

UPDATE `gd_table_column` c
JOIN (
  SELECT id,
         ROW_NUMBER() OVER (PARTITION BY table_id ORDER BY id) AS pos
  FROM `gd_table_column`
) t ON t.id = c.id
SET c.ordinal_position = t.pos
WHERE c.ordinal_position = 0 OR c.ordinal_position IS NULL;

-- 核对：每张表的列位置应当是 1..N 连续
SELECT table_id, COUNT(*) AS cols, MIN(ordinal_position) AS min_pos, MAX(ordinal_position) AS max_pos
FROM `gd_table_column` GROUP BY table_id ORDER BY table_id;
