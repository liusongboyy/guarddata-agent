-- =====================================================================
-- guarddata_ask · 数据源与接入的表（M0 范围）
--
-- 依据：docs/architecture.md §4.2、docs/adr/0003、docs/adr/0005
--
-- ⚠️ 表前缀 gd_，与任何其它系统的表隔离。
--
-- ⚠️ 不加 tenant_id 列。本项目单租户（与 chatdata 同一取舍）——
--    加了就是永远为空的死列。若将来启用多租户，再单独加一版迁移。
--
-- 本文件只建 M0 真正要用的三张表。check / metric_point / anomaly /
-- incident 等表等对应功能落地时再加——DDL 与代码同步比"一次建全"更重要，
-- 否则半年后没人知道哪张表是活的。
-- =====================================================================

-- ---------------------------------------------------------------------
-- 数据源
--
-- password_enc 只进不出（AES-GCM + 随机 IV，见 PasswordCipher）。
-- 管理面保存后连密文都不回显，界面只有一个「已配置」——
-- 回显密文没有用（谁也读不懂），但会让"密码在系统里"这件事变得具体，
-- 从而诱使有人去想办法读它。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_datasource` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  `name`          VARCHAR(100) NOT NULL                COMMENT '数据源名称',
  -- 取值必须落在 SqlDialects 的注册表里。首版只有 MYSQL5.7 / Doris /
  -- StarRocks / POSTGRESQL，未知类型在保存时就被拒绝——
  -- 不回落默认方言（回落的错法会在执行期才暴露，且报错指向语法而非方言选错）
  `db_type`       VARCHAR(32)  NOT NULL                COMMENT '类型：MYSQL5.7 / Doris / StarRocks / POSTGRESQL',
  `driver_class`  VARCHAR(200) NOT NULL                COMMENT 'JDBC 驱动类名',
  `url`           VARCHAR(1000) NOT NULL               COMMENT 'JDBC URL',
  `username`      VARCHAR(200) NULL                    COMMENT '数据库用户名',
  -- 长度留足 AES-GCM 的 base64 结果（IV 12 字节 + 密文 + 16 字节 tag）
  `password_enc`  VARCHAR(500) NULL                    COMMENT '数据库密码（AES-GCM 加密后的 base64）',
  `enabled`       TINYINT(1)   NOT NULL DEFAULT 1      COMMENT '是否启用',
  `created_by`    VARCHAR(64)  NULL                    COMMENT '创建人',
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_by`    VARCHAR(64)  NULL                    COMMENT '更新人',
  `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_gd_datasource_name` (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据源';

-- ---------------------------------------------------------------------
-- 接入的表
--
-- 三条必填项对应 ADR-0003 的三条约束，全部是 NOT NULL 或有明确默认：
--
--   time_column    —— 时间列。没有它就无法做分区裁剪，检查成本随表增长而线性上升。
--                     无时间列的表必须把 is_snapshot 置 1（显式声明"我知道它要全扫"）
--   partition_mode —— 分区方式。CHECK / RANGE / 无
--   sampling_json  —— 采样策略。**空表示默认采样**，而"禁用采样"必须显式写
--                     {"mode":"FULL"}——见 ADR-0003 后果节
--
-- 小写下划线列 vs JSON：这里 JSON 只用于"结构会演进的配置"
-- （采样策略、列画像结果），而表名、时间列这类核心属性用独立列——
-- 核心属性放进 JSON 会让"哪些表没配时间列"这种查询写起来别扭，
-- 而那恰恰是运维最常问的问题。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_table` (
  `id`              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  `datasource_id`   BIGINT       NOT NULL                COMMENT '所属数据源',
  `schema_name`     VARCHAR(100) NULL                    COMMENT '所属库；多库实例里必需（两个库都有 orders 时不填会选错）',
  `table_name`      VARCHAR(200) NOT NULL                COMMENT '物理表名。**必须与元数据报告原文逐字符一致**',
  `label`           VARCHAR(200) NULL                    COMMENT '显示名',
  `comment`         VARCHAR(500) NULL                    COMMENT '表注释（从元数据读，人可覆盖）',
  -- 时间列与分区方式：ADR-0003 的落地
  `time_column`     VARCHAR(200) NULL                    COMMENT '时间列；is_snapshot=0 时必填',
  `partition_mode`  VARCHAR(16)  NOT NULL DEFAULT 'NONE' COMMENT 'NONE / RANGE / LIST / TIME',
  `is_snapshot`     TINYINT(1)   NOT NULL DEFAULT 0      COMMENT '无时间列的纯快照表。置 1 时每次全量扫描，接入向导要给出成本告警',
  `sampling_json`   VARCHAR(500) NULL                    COMMENT '采样策略 {"mode":"HASH_PRIMARY_KEY","denominator":100,"keyColumn":"id"}；空=默认采样',
  -- 采集/判定所需的两个键候选：主键（采样用）与维度候选的输入
  `primary_key`     VARCHAR(200) NULL                    COMMENT '主键列（复合主键用逗号分隔）。按主键采样必需',
  `enabled`         TINYINT(1)   NOT NULL DEFAULT 1      COMMENT '是否启用监控',
  `created_by`      VARCHAR(64)  NULL,
  `created_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_by`      VARCHAR(64)  NULL,
  `updated_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  -- 同一数据源下同一个库的同一张表只能接入一次。
  -- 注意 MySQL 的唯一键里 NULL 互不相等，所以 schema_name 为空时这条约束不生效——
  -- 服务层必须自己校验（这与 chatdata 的 iam_user_role 同一个坑）
  UNIQUE KEY `uk_gd_table` (`datasource_id`, `schema_name`, `table_name`),
  KEY `idx_gd_table_datasource` (`datasource_id`, `enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接入监控的表';

-- ---------------------------------------------------------------------
-- 列元数据快照 + 维度候选
--
-- 每次检查前与真实元数据比对，差异写入 gd_schema_change。
-- 存快照而不是每次现查的理由：结构变更检测需要"上一次是什么样"，
-- 而"上一次"不能靠现查——查到的是现在。
--
-- dimension_candidate / dimension_rank 是 ADR-0005 的落地：
-- 画像算出基数与去重率后自动标记候选，人在接入向导里确认。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_table_column` (
  `id`                  BIGINT       NOT NULL AUTO_INCREMENT,
  `table_id`            BIGINT       NOT NULL COMMENT '所属接入表',
  `column_name`         VARCHAR(200) NOT NULL COMMENT '物理列名。**必须与元数据报告原文逐字符一致**',
  `ordinal_position`    INT          NOT NULL DEFAULT 0 COMMENT '列顺序。结构变更检测要能发现"顺序变了"',
  `data_type`           VARCHAR(200) NOT NULL DEFAULT '' COMMENT '类型名，含长度（如 varchar(50)）',
  `nullable`            TINYINT(1)   NOT NULL DEFAULT 1,
  `primary_key`         TINYINT(1)   NOT NULL DEFAULT 0,
  `comment`             VARCHAR(500) NULL,
  -- 画像结果。NULL 表示"还没画像"——与 0 必须区分
  `distinct_count`      BIGINT       NULL COMMENT '画像时的去重值个数；NULL=未画像',
  `null_count`          BIGINT       NULL COMMENT '画像时的空值个数；NULL=未画像',
  `total_rows`          BIGINT       NULL COMMENT '画像时的总行数；NULL=未画像',
  `sample_values`       VARCHAR(1000) NULL COMMENT '取值样例，逗号分隔（仅展示，不参与判定）',
  -- ADR-0005 的维度候选：0=非候选 1=候选
  `dimension_candidate` TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '画像自动识别的维度候选',
  `dimension_rank`      INT          NULL     COMMENT '候选排序（越小越优先）。NULL=非候选',
  `dimension_selected`  TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '人在接入向导里确认勾选',
  `created_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_gd_table_column` (`table_id`, `column_name`),
  KEY `idx_gd_column_candidate` (`table_id`, `dimension_candidate`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='列元数据快照与维度候选';

-- ---------------------------------------------------------------------
-- 结构变更历史
--
-- M0 就需要它：结构变更检测是"每次检查前顺带比对"的副产品，成本近 0，
-- 而它是归因 L4（关联变更）唯一的确定性输入。
-- 到 M3 做归因时若没有积累这段历史，L4 就永远查不到东西。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gd_schema_change` (
  `id`           BIGINT       NOT NULL AUTO_INCREMENT,
  `table_id`     BIGINT       NOT NULL,
  `change_type`  VARCHAR(16)  NOT NULL COMMENT 'COLUMN_ADDED / COLUMN_DROPPED / TYPE_CHANGED / ORDER_CHANGED',
  `column_name`  VARCHAR(200) NOT NULL,
  `before_value` VARCHAR(500) NULL COMMENT '变更前的值（加列时为 NULL）',
  `after_value`  VARCHAR(500) NULL COMMENT '变更后的值（删列时为 NULL）',
  `detected_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_gd_schema_change_table` (`table_id`, `detected_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='表结构变更历史';
