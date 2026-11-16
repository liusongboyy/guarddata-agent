-- =====================================================================
-- guarddata_ask · 归因结果（M3 范围）
--
-- 依据：docs/architecture.md §4.2、docs/requirements.md F5、ADR-0005
-- =====================================================================

-- ---------------------------------------------------------------------
-- 归因结果
--
-- status 的四个取值是刻意区分的（需求 F5.7）：
--
--   COMPLETE        归因走完，有 findings            → 正常展示
--   PARTIAL         部分维度下钻超时/失败            → 展示已有 + "未完成 2/3"
--   FAILED          归因整体失败                     → 「归因未完成」+ 原因，**不展示任何推测**
--   NOT_APPLICABLE  该异常不适合归因（无维度可下钻） → 「这类异常不做维度归因」+ 展示 L1
--
-- 把 NOT_APPLICABLE 与 FAILED 分开，是为了让"这类异常本来就不该归因"
-- 和"归因坏了"不混为一谈——混在一起后，第二种情况会被长期掩盖。
--
-- findings_json 里的每一条都带 evidence（参与计算的数字 + 可追溯来源）。
-- 这是本产品唯一能防住模型幻觉的机制：模型只能引用这里出现过的数字（M4 的白名单）。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_attribution` (
  `id`             BIGINT       NOT NULL AUTO_INCREMENT,
  `incident_id`    BIGINT       NOT NULL                 COMMENT '所属事件',
  `anomaly_id`     BIGINT       NOT NULL                 COMMENT '主异常（归因由它触发）',
  `status`         VARCHAR(16)  NOT NULL                 COMMENT 'COMPLETE / PARTIAL / FAILED / NOT_APPLICABLE',
  `stop_reason`    VARCHAR(64)  NULL                     COMMENT 'PARTIAL/FAILED/NOT_APPLICABLE 时的原因码',
  `findings_json`  MEDIUMTEXT   NULL                     COMMENT '确定性事实数组，每条含 evidence',
  `hypotheses_json` MEDIUMTEXT  NULL                     COMMENT '模型假设数组（M4），每条含 tier 与 rejected 原因',
  `plan_json`      TEXT         NULL                     COMMENT '实际执行的归因步骤（可复算）',
  `model_key`      VARCHAR(64)  NULL                     COMMENT '写假设用的模型，便于对比',
  `duration_ms`    BIGINT       NOT NULL DEFAULT 0,
  `created_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_gd_attr_incident` (`incident_id`),
  KEY `idx_gd_attr_anomaly` (`anomaly_id`),
  -- 归因是幂等的：同一异常重复归因应覆盖而不是追加。
  -- 与 gd_metric_point 同一个判据——重复记录会让"归因了几次"失去意义
  UNIQUE KEY `uk_gd_attr_anomaly` (`anomaly_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='归因结果';
