-- =====================================================================
-- guarddata_ask · 检查定义、执行记录、指标点（M1 范围）
--
-- 依据：docs/architecture.md §4.2、docs/requirements.md §5
--
-- ⚠️ 三张表一起加，因为它们的唯一键互相约束：
--    gd_metric_point 的唯一键 (check_id, ts) 是「补跑覆盖而不是追加」
--    这条性质的唯一实现处；拆开建会让"先有表再说"变成"先有重复点再说"。
--
-- ⚠️ 不加 tenant_id。本项目单租户，理由见 01-ask-datasource-table.sql。
-- =====================================================================

-- ---------------------------------------------------------------------
-- 检查定义
--
-- metric_json 与 detect_json 分离：同一个指标可以配多种判定
-- （订单金额既看环比也看固定下限），两种判定各自独立告警。
-- 合在一起会逼人配两条检查，而两条检查的指标计算会各跑一遍 SQL。
--
-- caliber（口径）**NOT NULL**：本产品与问数各自维护建模，
-- 口径分叉必须可见而不是静默（需求 §9 / GLOSSARY「口径」）。
-- 自动推导的建议检查也必须带口径——见 CheckSuggester。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_check` (
  `id`            BIGINT        NOT NULL AUTO_INCREMENT,
  `table_id`      BIGINT        NOT NULL                       COMMENT '所属接入表（gd_table.id）',
  `name`          VARCHAR(100)  NOT NULL                       COMMENT '检查名，如「订单金额-环比」',
  `kind`          VARCHAR(16)   NOT NULL                       COMMENT 'TABLE / COLUMN / METRIC。COLUMN 时 column_name 必填',
  `column_name`   VARCHAR(200)  NULL                           COMMENT '列级检查的列名；表级为 NULL',
  -- 指标 spec：测什么。{type, expr, filter, unit}
  --   type ∈ ROW_COUNT / NULL_RATE / DISTINCT_COUNT / FRESHNESS /
  --          SCHEMA_CHANGE / ENUM_SET / EXPRESSION
  --   EXPRESSION 的 expr 是人写的 SQL 片段，保存前必须过 MetricExpressionValidator
  `metric_json`   TEXT          NOT NULL                       COMMENT '{type,expr,filter,unit}',
  -- 判定 spec：什么算异常。{mode,thresholds,direction,seasonality}
  --   mode ∈ AUTO / FIXED / SEASONAL_MAD / MAD / NAIVE / NONE
  --   direction ∈ TWO_SIDED / UPPER / LOWER
  `detect_json`   TEXT          NOT NULL                       COMMENT '{mode,thresholds,direction,seasonality}',
  `caliber`       VARCHAR(1000) NOT NULL                       COMMENT '口径：时间范围、过滤条件、排除项。**必填**',
  `severity`      VARCHAR(8)    NOT NULL DEFAULT 'WARN'        COMMENT 'WARN / FAIL。判定命中时的默认严重度',
  `schedule_json` TEXT          NOT NULL                       COMMENT '{cron,timezone,windowOffset}',
  -- 采样策略。**NULL 表示默认采样**，而"禁用采样"必须显式写
  -- {"mode":"FULL"}——见 ADR-0003 后果节。两者不能混同：
  -- 留空是"按默认采样跑"，写 FULL 是"我知道它要全扫"
  `sample_json`   TEXT          NULL                           COMMENT '{mode,full|hash|random,denominator,keyColumn}；NULL=默认采样',
  `enabled`       TINYINT(1)    NOT NULL DEFAULT 1             COMMENT '是否启用',
  `source`        VARCHAR(16)   NOT NULL DEFAULT 'MANUAL'      COMMENT 'MANUAL / SUGGESTED（自动推导后人工确认）',
  `created_by`    VARCHAR(64)   NULL,
  `created_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_by`    VARCHAR(64)   NULL,
  `updated_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_gd_check_table_name` (`table_id`, `name`),
  KEY `idx_gd_check_table` (`table_id`, `enabled`),
  KEY `idx_gd_check_column` (`table_id`, `column_name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检查定义';

-- ---------------------------------------------------------------------
-- 一次执行
--
-- **不产生指标点也必须留一行**：ERROR / OBSERVING / SKIP_RECORD_ONLY
-- 都不写 gd_metric_point，但它们的存在本身就是信息——
-- 尤其 ERROR："检查静默失效"与"数据健康"在指标点表里长得一模一样（都没有行）。
--
-- executed_sql 是必填的：feasibility §1.4 引的 ThirdEye 教训——
-- 「检测必须查在数据最终被消费的地方，且必须保留这次检测实际执行的 SQL」。
-- 没有它，出了异常要去数仓里手写 SQL 核对，而查不出问题时
-- 无法判断是异常是真的、检测有 bug、还是手查漏了。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_check_run` (
  `id`              BIGINT       NOT NULL AUTO_INCREMENT,
  `check_id`        BIGINT       NOT NULL                     COMMENT '所属检查',
  `ts`              DATETIME     NOT NULL                     COMMENT '**业务时间**（被检查的数据时间），不是采集时间',
  `status`          VARCHAR(20)  NOT NULL                     COMMENT 'PASS / WARN / FAIL / ERROR / OBSERVING / SKIP_RECORD_ONLY',
  `started_at`      DATETIME     NOT NULL                     COMMENT '采集开始时间',
  `duration_ms`     BIGINT       NOT NULL DEFAULT 0           COMMENT '耗时。判断"这条检查是不是太重"的唯一依据',
  `scanned_rows`    BIGINT       NULL                         COMMENT '扫描行数（能取到时）',
  `sampled`         TINYINT(1)   NOT NULL DEFAULT 0,
  `sample_ratio`    DECIMAL(6,4) NULL                         COMMENT '采样比例；非采样时为 NULL',
  `executed_sql`    MEDIUMTEXT   NOT NULL                     COMMENT '**这次实际执行的 SQL**（参数已内联，仅供审计）',
  `score`           DOUBLE       NULL                         COMMENT '判定分数：z 值或偏离比率',
  `score_kind`      VARCHAR(8)   NULL                         COMMENT 'z / ratio',
  `deviation`       DOUBLE       NULL                         COMMENT '业务语义的偏离（-0.384 = -38.4%）',
  `triggered_by`    VARCHAR(500) NULL                         COMMENT '人话：哪条规则触发的。可复现性的一部分',
  `confidence`      VARCHAR(8)   NULL                         COMMENT 'HIGH / MEDIUM / LOW',
  `baseline_json`   TEXT         NULL                         COMMENT '这条基线是怎么算的（center/sigma/history/mode/note）',
  `error_message`   VARCHAR(1000) NULL                        COMMENT '仅 ERROR：失败原因',
  PRIMARY KEY (`id`),
  -- 一个检查在一个业务时间上只能有一次"最终"执行记录。
  -- 重跑覆盖而不是追加——与 gd_metric_point 同一个判据
  UNIQUE KEY `uk_gd_run_check_ts` (`check_id`, `ts`),
  KEY `idx_gd_run_status` (`status`, `ts`),
  KEY `idx_gd_run_check` (`check_id`, `started_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检查执行记录';

-- ---------------------------------------------------------------------
-- 指标点
--
-- **ts 是业务时间，不是采集时间**——这个区分极其重要。
-- 补跑昨天分区时两个时间完全不同；用采集时间做唯一键会让补跑生成重复点，
-- 而重复点会污染基线。错误方向是"基线偏宽、异常漏报"，
-- 不会报错，只会慢慢失灵（issue 02 点名的风险）。
--
-- value 用 DECIMAL 而不是 DOUBLE：金额类指标要精确。
-- DOUBLE 在 0.1 + 0.2 上就有误差，而质量检查里"空值率从 0 变成 1e-17"
-- 会让判定从 PASS 跳到 FAIL。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_metric_point` (
  `id`           BIGINT        NOT NULL AUTO_INCREMENT,
  `check_id`     BIGINT        NOT NULL,
  `ts`           DATETIME      NOT NULL                     COMMENT '业务时间（被检查的数据时间），不是采集时间',
  `collected_at` DATETIME      NOT NULL                     COMMENT '采集时间',
  `value`        DECIMAL(28,8) NOT NULL                     COMMENT '指标值',
  `row_count`    BIGINT        NULL                         COMMENT '参与计算的行数',
  `sampled`      TINYINT(1)    NOT NULL DEFAULT 0,
  `sample_ratio` DECIMAL(6,4)  NULL                         COMMENT '采样比例；非采样时为 NULL',
  `run_id`       BIGINT        NOT NULL                     COMMENT '来源执行记录（gd_check_run.id）',
  PRIMARY KEY (`id`),
  -- **补跑覆盖而不是追加**。这一条唯一键就是 issue 02 风险段的实现
  UNIQUE KEY `uk_gd_point_check_ts` (`check_id`, `ts`),
  KEY `idx_gd_point_ts` (`ts`),
  KEY `idx_gd_point_collected` (`collected_at`),
  -- 基线查询永远带「这个检查、这段时间、这个采样状态」三个条件，
  -- 单列索引会让它退化成扫描
  KEY `idx_gd_point_baseline` (`check_id`, `ts`, `sampled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标点';
