-- =====================================================================
-- ES 的索引名模式
--
-- 为什么要这几列：
--
-- ES 的"表"通常是一串按时间滚动的索引：
--   sk_traffic_pos_day_20250801 / _20250802 / ...
--   sk_traffic_kfk_pos_week_202520 / _202521 / ...
--   filebeat-6.8.6-2026.09.02 / -2026.09.03 / ...
--
-- 若 gd_table 只能存一个具体索引名，监控就永远只在看那一天。
-- 而监控要回答的是「今天这批数据有没有问题」——必须能按业务时间定位索引。
--
-- 落库形态：
--   es_index_kind     WILDCARD / DATED
--   es_index_template 如 sk_traffic_pos_day_* 或 sk_traffic_pos_day_{date}
--   es_date_format    DATED 时才用，如 yyyyMMdd / yyyyww / yyyy_MM_dd
--
-- 两条路的分工（实测于真实集群）：
--   WILDCARD —— 索引里有 date 类型的时间列。一个查询覆盖所有分片，
--               配合时间列过滤只扫命中的分片。**优先用它**
--   DATED    —— 索引里没有时间列，只能靠索引名。按目标业务时间展开
--
-- ⚠️ **本脚本必须可重复执行**（与 01-04 一致）。
--    MySQL 8 没有 `ADD COLUMN IF NOT EXISTS`，所以用 information_schema
--    判断后再拼语句执行。直接用裸 ALTER 会在第二次执行时报
--    "Duplicate column name"，而那会让"重跑一次建库"变成"先手动清库"。
-- =====================================================================

SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE() AND table_name = 'gd_table'
     AND column_name = 'es_index_kind') = 0,
  'ALTER TABLE `gd_table` ADD COLUMN `es_index_kind` VARCHAR(16) NULL COMMENT ''ES 专用：WILDCARD / DATED；关系库为 NULL'' AFTER `primary_key`',
  'DO 0'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE() AND table_name = 'gd_table'
     AND column_name = 'es_index_template') = 0,
  'ALTER TABLE `gd_table` ADD COLUMN `es_index_template` VARCHAR(500) NULL COMMENT ''ES 专用：索引名模式，如 sk_traffic_pos_day_*'' AFTER `es_index_kind`',
  'DO 0'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql := IF(
  (SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE() AND table_name = 'gd_table'
     AND column_name = 'es_date_format') = 0,
  'ALTER TABLE `gd_table` ADD COLUMN `es_date_format` VARCHAR(64) NULL COMMENT ''ES 专用：DATED 模式的日期格式，如 yyyyMMdd / yyyyww'' AFTER `es_index_template`',
  'DO 0'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
