-- =====================================================================
-- 枚举值集合快照：gd_enum_set_snapshot
--
-- 为什么需要它：gd_metric_point.value 是 decimal(28,8)，装不下集合。
-- 而"枚举值变了"这件事**必须比对集合本身**——只比基数会漏掉
-- {A,B} → {A,C} 这种变化（基数都是 2）。
--
-- 所以：
--   · gd_metric_point.value  = 集合的**基数**（可画趋势、可看"取值变多还是变少"）
--   · gd_enum_set_snapshot   = 集合本身（用于精确比对"新增/消失了哪几个"）
--
-- 唯一键 (check_id, ts) 与 metric_point 一致：补跑覆盖而不是追加。
--
-- values_enc 用 US(0x1f) 分隔、排序后拼接，而不是 JSON：
--   · 这些集合很小（基数 2–20），JSON 的引号转义只是噪音
--   · 排序后拼接让"同一集合"在库里是同一个字符串，可以直接做等值比较
-- 代价是取值里若含 0x1f 会破坏编解码——实际业务里没有这种取值，
-- 而 EnumSetComparator 的测试已经覆盖了编解码往返。
-- =====================================================================

CREATE TABLE IF NOT EXISTS `gd_enum_set_snapshot` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `check_id`    BIGINT       NOT NULL                COMMENT '所属检查',
  `ts`          DATETIME     NOT NULL                COMMENT '业务时间',
  `collected_at` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `cardinality` INT          NOT NULL                COMMENT '取值个数（与 metric_point.value 同源）',
  `values_enc`  TEXT         NOT NULL                COMMENT '排序后的取值，US(0x1f) 分隔',
  `run_id`      BIGINT       NOT NULL                COMMENT '来源执行记录',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_enum_set_check_ts` (`check_id`, `ts`),
  KEY `idx_enum_set_check` (`check_id`, `ts` DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='枚举值集合快照';
