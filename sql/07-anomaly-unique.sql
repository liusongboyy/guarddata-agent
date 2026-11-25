-- =====================================================================
-- gd_anomaly 加唯一键：(check_id, ts, kind)
--
-- 起因：重跑检查会重复插入同一业务时间的同类异常。
-- gd_metric_point 有 (check_id, ts) 的唯一键，重跑是覆盖；
-- 而 gd_anomaly 没有，重跑是追加。实测：连跑三次「数据延迟」，
-- 库里留下四条一模一样的异常（同检查、同类型、同 ts），
-- 而事件里的「异常数」也跟着虚高。
--
-- 唯一键选 (check_id, ts, kind) 而不是 (check_id, ts)：
-- 一个检查在同一业务时间**可能同时**产生不同类型的异常
-- （例如既"降幅过大"又"跌破零"），那是两条真实信号，不该互相覆盖。
--
-- 与 DDL 里的注释一致：kind 是「冷却期的隔离维度」，也应当是幂等的隔离维度。
--
-- 先清理历史重复行，再加约束。保留每组里 id 最小的一条（最早发现的那条），
-- 并把它的 incident_id 设为组内非空的那一个——直接删会让事件里的异常明细变少。
-- =====================================================================

-- 1) 把重复组的 incident_id 合并到保留行
UPDATE `gd_anomaly` k
JOIN (
  SELECT MIN(id) AS keep_id, MIN(incident_id) AS inc
  FROM `gd_anomaly`
  GROUP BY check_id, ts, kind
  HAVING COUNT(*) > 1
) d ON d.keep_id = k.id
SET k.incident_id = COALESCE(k.incident_id, d.inc)
WHERE d.inc IS NOT NULL;

-- 2) 删掉重复行（保留每组 id 最小的）
DELETE a FROM `gd_anomaly` a
JOIN (
  SELECT MIN(id) AS keep_id, check_id, ts, kind
  FROM `gd_anomaly`
  GROUP BY check_id, ts, kind
  HAVING COUNT(*) > 1
) d ON d.check_id = a.check_id AND d.ts = a.ts AND d.kind = a.kind
WHERE a.id <> d.keep_id;

-- 3) 加唯一键（幂等：已存在则跳过）
SET @idx_exists = (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'gd_anomaly'
    AND INDEX_NAME = 'uk_gd_anomaly_check_ts_kind'
);
SET @sql = IF(@idx_exists = 0,
  'ALTER TABLE `gd_anomaly` ADD UNIQUE KEY `uk_gd_anomaly_check_ts_kind` (`check_id`, `ts`, `kind`)',
  'SELECT ''唯一键已存在'' AS msg');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SELECT check_id, ts, kind, COUNT(*) AS n FROM `gd_anomaly`
GROUP BY check_id, ts, kind HAVING COUNT(*) > 1;
