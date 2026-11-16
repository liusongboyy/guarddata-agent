-- =====================================================================
-- guarddata_ask · 异常、事件、反馈、审计（M2 范围）
--
-- 依据：docs/requirements.md §4.6 §4.7 §5、docs/architecture.md §4
--
-- ⚠️ **cron 是 6 段（秒 分 时 日 月 周），不是 Unix 的 5 段。**
--    判定用的是 Spring 的 CronExpression.parse，它硬性要求 6 段。
--    写 5 段的后果不是报错，而是 fires() 恒返回 false——
--    表现是"这条检查从来不在计划时刻跑"，日志里什么都没有。
--    已有一致性测试锁住（ScheduleTickTest.只接受六段cron带秒）。
-- =====================================================================

-- ---------------------------------------------------------------------
-- 异常
--
-- 一条 WARN / FAIL / ERROR 判定对应一行。
--
-- **ERROR 也在这里**：「监控失效」是需要人处理的事，而且比数据异常更紧急——
-- 数据异常时至少还能看，监控失效意味着所有其它检查的结果都可能已不可靠。
-- 但它与数据异常措辞完全不同（需求 A6），所以用 monitoring_failure 显式区分。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_anomaly` (
  `id`              BIGINT        NOT NULL AUTO_INCREMENT,
  `check_id`        BIGINT        NOT NULL                  COMMENT '所属检查',
  `table_id`        BIGINT        NOT NULL                  COMMENT '所属表。**事件合并的唯一依据**',
  `run_id`          BIGINT        NOT NULL                  COMMENT '来源执行记录（gd_check_run.id），基线/偏离/SQL 都在那里',
  `ts`              DATETIME      NOT NULL                  COMMENT '业务时间（异常发生的那个数据时间）',
  `detected_at`     DATETIME      NOT NULL                  COMMENT '发现时间（与 ts 不同：补跑历史分区时相差很远）',
  `severity`        VARCHAR(8)    NOT NULL                  COMMENT 'LOW / MEDIUM / HIGH',
  `kind`            VARCHAR(24)   NOT NULL                  COMMENT 'ROW_COUNT_DROP / NULL_RATE_SPIKE / ... 冷却期的隔离维度',
  `monitoring_failure` TINYINT(1) NOT NULL DEFAULT 0        COMMENT '1 表示"监控失效"（ERROR），措辞与数据异常完全不同',
  -- 卡片要用，且这些值在补跑后可能变（来源 run 会被覆盖），
  -- 所以**快照一份**而不是每次 join 回去取
  `current_value`   DECIMAL(28,8) NULL                      COMMENT '当前值',
  `baseline_center` DECIMAL(28,8) NULL                      COMMENT '基线中心值',
  `deviation`       DOUBLE        NULL                      COMMENT '带符号偏离（-0.384 = -38.4%）',
  `score`           DOUBLE        NULL                      COMMENT '判定分数（z 值或比率）',
  `score_kind`      VARCHAR(8)    NULL                      COMMENT 'z / ratio',
  `confidence`      VARCHAR(8)    NULL                      COMMENT 'HIGH / MEDIUM / LOW',
  `incident_id`     BIGINT        NULL                      COMMENT '合并进的事件；NULL 表示尚未处理',
  PRIMARY KEY (`id`),
  KEY `idx_gd_anomaly_table_ts` (`table_id`, `ts`),
  KEY `idx_gd_anomaly_incident` (`incident_id`),
  -- 合并任务按"未处理的异常 + 时间序"扫。没有这个索引它会全表扫
  KEY `idx_gd_anomaly_pending` (`incident_id`, `detected_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异常';

-- ---------------------------------------------------------------------
-- 事件
--
-- 由一个或多个异常合并而成。状态机见 IncidentStateMachine：
--   OPEN ──ack──► ACKNOWLEDGED ──resolve──► RESOLVED
--     └──resolve / ignore(原因)──► 终态
--
-- `from_ts` / `to_ts` 是异常时间窗。**冷却期内事件仍要更新这两个值**——
-- "这个异常持续了 6 小时"是判断要不要现在处理的关键信息，
-- 而它正是冷却期最容易丢掉的东西。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_incident` (
  `id`             BIGINT       NOT NULL AUTO_INCREMENT,
  `table_id`       BIGINT       NOT NULL                    COMMENT '所属表。同表 + 时间窗内合并',
  `severity`       VARCHAR(8)   NOT NULL                    COMMENT 'LOW / MEDIUM / HIGH（最高异常严重度 + 数量加权）',
  `status`         VARCHAR(16)  NOT NULL DEFAULT 'OPEN'     COMMENT 'OPEN / ACKNOWLEDGED / RESOLVED / IGNORED',
  `from_ts`        DATETIME     NOT NULL                    COMMENT '组内最早异常的业务时间',
  `to_ts`          DATETIME     NOT NULL                    COMMENT '组内最晚异常的业务时间',
  `anomaly_count`  INT          NOT NULL DEFAULT 0          COMMENT '合并进来的异常条数。严重度加权要用',
  `title`          VARCHAR(200) NOT NULL                    COMMENT '人话标题，如「订单表 行数异常」',
  -- 忽略必须填原因（状态机强制，这里也在库层面兜一层）。
  -- 不填的话三个月后没人知道当初为什么忽略，而误报率是一级指标
  `ignore_reason`  VARCHAR(500) NULL                        COMMENT '仅 IGNORED：忽略原因',
  `last_pushed_at` DATETIME     NULL                        COMMENT '最近一次推送时间。冷却期判定用',
  `acknowledged_at` DATETIME    NULL,
  `resolved_at`    DATETIME     NULL,
  `created_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  -- 合并时查"这张表有没有 OPEN 事件、时间窗是否相邻"
  KEY `idx_gd_incident_merge` (`table_id`, `status`, `to_ts`),
  KEY `idx_gd_incident_status` (`status`, `severity`, `from_ts`),
  -- 忽略必须有原因：库层兜底。状态机已经强校验，这里防的是绕过服务层的写入
  CONSTRAINT `ck_gd_incident_ignore_reason`
    CHECK (`status` <> 'IGNORED' OR (`ignore_reason` IS NOT NULL AND `ignore_reason` <> ''))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='事件';

-- ---------------------------------------------------------------------
-- 误报反馈（需求 F4.7 / 验收 A11）
--
-- 误报率是产品的**一级指标**（GLOSSARY）。所以这张表要能回答
-- "这条检查的误报率是多少"，而不只是"有人点过按钮"。
-- 因此 check_id 与 incident_id 都记，不依赖 join 到底层异常。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_feedback` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `incident_id` BIGINT       NOT NULL                    COMMENT '反馈针对的事件',
  `anomaly_id`  BIGINT       NULL                        COMMENT '反馈针对的单条异常；整事件反馈时为 NULL',
  `check_id`    BIGINT       NOT NULL                    COMMENT '冗余存一份：误报率按检查统计，不依赖 join',
  `type`        VARCHAR(24)  NOT NULL                    COMMENT 'FALSE_POSITIVE / REAL_ISSUE',
  `reason`      VARCHAR(500) NULL                        COMMENT '人填的原因。误报是"因为业务做了促销"这类信息，调阈值时最关键',
  `created_by`  VARCHAR(64)  NOT NULL                    COMMENT '反馈人',
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_gd_feedback_incident` (`incident_id`),
  KEY `idx_gd_feedback_check` (`check_id`, `type`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='误报反馈';

-- ---------------------------------------------------------------------
-- 审计（需求 §6 安全：所有管理操作审计）
--
-- 180 天保留（需求 §6）。**只记"谁改了什么"，不记数据内容**——
-- 审计表里有数据内容会让它变成第二个数据副本，而它的留存策略、
-- 访问控制都跟业务表不一样。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_audit_log` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `actor`       VARCHAR(64)  NOT NULL                    COMMENT '操作人登录名',
  `actor_id`    BIGINT       NULL                        COMMENT '内部用户 id',
  `action`      VARCHAR(64)  NOT NULL                    COMMENT '动作码，如 datasource.create / check.run / incident.ignore',
  `target_type` VARCHAR(32)  NOT NULL                    COMMENT '对象类型：DATASOURCE / TABLE / CHECK / INCIDENT / FEEDBACK',
  `target_id`   BIGINT       NULL                        COMMENT '对象 id',
  `detail`      VARCHAR(1000) NULL                       COMMENT '动作相关的简要信息（不含数据内容与密钥）',
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_gd_audit_actor` (`actor`, `created_at`),
  KEY `idx_gd_audit_target` (`target_type`, `target_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='管理操作审计';
