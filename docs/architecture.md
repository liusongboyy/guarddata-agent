# guarddata-agent 架构与实施规划

- Status: Draft
- Date: 2026-11-15
- 前置：[可行性研究](./feasibility.md)、[需求文档](./requirements.md)

---

## 1. 模块划分

与 chatdata-agent 完全对齐的模块命名与职责边界。**不共享 maven 模块**，但结构与命名保持一致，让有 chatdata 经验的人能直接上手。

```
guarddata-agent (pom)
├── guarddata-common/                  聚合 pom
│   ├── guarddata-common-core          结果信封、异常、工具
│   ├── guarddata-common-mybatis       MyBatis-Plus 配置、审计字段填充
│   └── guarddata-common-redis         缓存、分布式锁
├── guarddata-gateway          :9080   唯一入口：路由、BFF 会话、令牌中继
├── guarddata-engine           核心    检测引擎（无 Spring Web 依赖，可单测）
├── guarddata-service          :9081   API 服务：管理台 API、SSE、异常查询
├── guarddata-channel          :9083  告警渠道（飞书）
├── guarddata-web                      管理台前端（Vue 3，产物打进 service）
└── guarddata-eval                     阈值校准与回归夹具
```

### 1.1 为什么 engine 独立成模块（不带 Spring）

chatdata 的 `chatdata-query-engine` 是同一个做法，理由也一样：**判定逻辑必须是纯函数，才能单测、才能在改阈值后重跑历史数据看结果**。

engine 里的核心类都是无状态、可并发、无 Spring 注解的：

```java
// 基线计算：输入历史点 + 配置，输出基线
public final class BaselineCalculator {
    public static Baseline compute(List<MetricPoint> history, BaselineSpec spec, Instant now);
}

// 判定：输入当前值 + 基线 + 判定规则，输出 Verdict
public final class VerdictEvaluator {
    public static Verdict evaluate(double current, Baseline baseline, DetectionSpec spec);
}

// 归因：输入异常 + 维度值分布，输出 findings
public final class Attributor {
    public static List<Finding> attribute(Anomaly anomaly, DimensionSlices slices);
}
```

### 1.2 依赖方向（严格单向）

```
web (Vue) → service → engine
                       ↑
                    channel（只调 service 的 API，不碰 engine）
```

`engine` 不依赖 Spring Web、不依赖数据库（Mapper 在 service 层）。这样 engine 可以在 CLI 里跑（阈值校准、历史回放），这是本项目最重要的一个工程能力——见 §6。

---

## 2. 运行时架构

```mermaid
flowchart TB
    subgraph entry["入口层"]
        direction LR
        B["浏览器<br/>Vue 3"]
        F["飞书<br/>告警卡片"]
    end

    GW["gateway :9080<br/>BFF 会话 · 令牌中继"]
    SVC["<b>service :9081</b><br/>管理台 API · 异常查询 · SSE"]
    CH["channel :9083<br/>验签 · 卡片渲染"]
    IAM["<b>iam :9000</b><br/>iam-platform 独立部署<br/>用户·组织·角色·功能权限·OAuth 2.1"]

    subgraph engine["engine 检测引擎（无 Spring 依赖）"]
        direction LR
        COL["采集器<br/>编译 SQL · 执行 · 落点"]
        BASE["基线<br/>分桶 MAD · 波动率 · 固定值"]
        VERD["判定<br/>PASS/WARN/FAIL/ERROR/OBSERVING"]
        ATTR["归因<br/>L1 数据层 → L2 维度 → L3 交叉 → L4 变更"]
        HYP["假设生成<br/>模型 + 数字白名单"]
    end

    subgraph data["数据层"]
        direction LR
        BIZ[("业务分析库<br/>MySQL · Doris · StarRocks<br/>PostgreSQL")]
        CFG[("guarddata_ask<br/>数据源 · 检查 · 指标点<br/>异常 · 事件 · 审计")]
    end

    B --> GW --> SVC
    F --> CH --> SVC
    SVC <-->|"内省 / 读角色"| IAM
    SVC --> engine
    COL -->|"只读查询"| BIZ
    engine -.-> CFG

    style engine fill:#e0e7ff,stroke:#6366f1
    style COL fill:#dcfce7,stroke:#16a34a
```

### 2.1 三个关键边界

| 边界 | 规则 | 为什么 |
|---|---|---|
| engine 不碰 HTTP | engine 只接受纯对象，不读 request、不写 response | 判定逻辑能 CLI 跑、能回放历史 |
| channel 不判权限 | 渠道只负责"取事件 → 排版 → 发送" | 同 chatdata ADR-0011：多一个权限判定点就多一处不一致 |
| service 是唯一写库的地方 | engine 只产出对象，落库由 service 做 | 判定与存储在代码里可分离，改存储不影响算法 |

---

## 3. 数据流：一次检查的完整路径

```mermaid
sequenceDiagram
    participant S as Scheduler
    participant C as Collector
    participant DB as 业务库
    participant B as Baseline
    participant V as Verdict
    participant A as Attributor
    participant H as HypothesisWriter
    participant I as Incident
    participant CH as 飞书

    S->>S: tick（30s 轮询，截断到分钟）
    S->>I: 取本分钟该跑的检查（+ 分布式锁）
    I->>C: 执行检查
    C->>DB: 元数据比对（结构变更）
    C->>DB: 一条 SQL 算全部列指标（采样+时间分区）
    DB-->>C: 指标值 + 扫描行数 + 耗时
    C->>B: 取历史点 → 算基线
    B-->>V: 基线（median, σ̂, 分桶, 置信度）
    V->>V: 判定
    V-->>I: PASS / WARN / FAIL / ERROR / OBSERVING
    alt FAIL 或 WARN
        I->>A: 归因（L1 → L2 → L3 → L4）
        A->>DB: 按维度 GROUP BY 两期对比（预算受限）
        A-->>H: findings（每条带 evidence）
        H->>H: 模型 + 数字白名单
        H-->>I: hypotheses（分档）
        I->>I: 合并进事件 · 冷却期判断
        I->>CH: 达阈值则推送
    end
    I->>I: 落库：指标点 + 判定 + 异常 + 事件
```

**关键设计**：`Collector → Baseline → Verdict` 是硬顺序且每一步都能单独重放。`Attributor` 是**可失败**的——归因超时不影响异常本身的记录（异常的价值在于"发现"，归因是增强）。

---

## 4. 数据模型

库：`guarddata_ask`（配置 + 指标 + 异常），独立于业务库，与 chatdata 的「配置库 / 业务库分离」同一原则。

### 4.1 表清单

| 表 | 用途 | 关键设计 |
|---|---|---|
| `gd_datasource` | 数据源 | 密码 `password_enc`，只进不出；`db_type` 必须在方言注册表内 |
| `gd_table` | 接入的表 | 必填 `time_column` + `partition_mode`；`is_snapshot` 表示无时间列的纯快照表 |
| `gd_table_column` | 列元数据快照 | 每次检查前比对，变更写入 `gd_schema_change` |
| `gd_schema_change` | 结构变更历史 | 删列/加列/类型变更，含前后值 |
| `gd_check` | 检查定义 | 指标 spec + 判定 spec + 计划，全部 JSON；`caliber`（口径）**NOT NULL** |
| `gd_check_run` | 一次执行 | 状态、耗时、扫描行数、是否采样、**实际执行的 SQL** |
| `gd_metric_point` | 指标点 | `(check_id, ts)` 唯一；值用 DECIMAL 而不是 DOUBLE（金额类精度） |
| `gd_anomaly` | 异常 | 当前值、基线值、偏离度、判定方式、置信度 |
| `gd_incident` | 事件 | 状态机、严重度、合并的异常 id 列表 |
| `gd_attribution` | 归因结果 | findings JSON + hypotheses JSON + 状态（COMPLETE / PARTIAL / FAILED / NOT_APPLICABLE） |
| `gd_feedback` | 误报反馈 | 类型、原因、处理人 |
| `gd_audit_log` | 审计 | 谁改了什么配置、谁看了什么（按 ADR-0010 的"模块自己承担策略审计"） |

### 4.2 三张表的详细设计（最关键的）

#### `gd_check` —— 检查定义

```sql
CREATE TABLE `gd_check` (
  `id`            BIGINT      NOT NULL AUTO_INCREMENT,
  `table_id`      BIGINT      NOT NULL COMMENT '所属表',
  `name`          VARCHAR(100) NOT NULL COMMENT '检查名，如「订单金额-环比」',
  `kind`          VARCHAR(16) NOT NULL COMMENT 'TABLE / COLUMN / METRIC',
  `column_name`   VARCHAR(100) NULL     COMMENT 'kind=COLUMN 时必填',
  -- 指标 spec：测什么
  `metric_json`   TEXT        NOT NULL COMMENT '{type,expr,filter,aggregation,unit}',
  -- 判定 spec：什么算异常
  `detect_json`   TEXT        NOT NULL COMMENT '{mode,thresholds,direction,seasonality}',
  -- 口径：这个指标的确切算法。**必填**，不填不许保存
  `caliber`       VARCHAR(1000) NOT NULL COMMENT '口径说明：时间范围、过滤条件、排除项',
  `severity`      VARCHAR(8)  NOT NULL DEFAULT 'WARN' COMMENT 'WARN / FAIL',
  `schedule_json` TEXT        NOT NULL COMMENT '{cron,timezone,windowOffset}',
  `sample_json`   TEXT        NULL     COMMENT '{mode:full|rows|percent,size}；空表示默认采样',
  `enabled`       TINYINT(1)  NOT NULL DEFAULT 1,
  `source`        VARCHAR(16) NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL / SUGGESTED（自动推导）',
  `created_by`    VARCHAR(64), `created_at` DATETIME NOT NULL,
  `updated_by`    VARCHAR(64), `updated_at` DATETIME NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_check_table` (`table_id`, `enabled`)
) COMMENT='检查定义';
```

`metric_json` 与 `detect_json` 分离的理由：**同一个指标可以配多种判定**（订单金额既看环比也看固定下限），而两种判定各自独立告警。合在一起会逼人配两条检查，而两条检查的指标计算会各跑一遍 SQL。

#### `gd_metric_point` —— 指标点

```sql
CREATE TABLE `gd_metric_point` (
  `id`           BIGINT      NOT NULL AUTO_INCREMENT,
  `check_id`     BIGINT      NOT NULL,
  `ts`           DATETIME    NOT NULL COMMENT '业务时间（被检查的数据时间），不是采集时间',
  `collected_at` DATETIME    NOT NULL COMMENT '采集时间',
  `value`        DECIMAL(28,8) NOT NULL COMMENT '指标值。DECIMAL 而非 DOUBLE：金额精度',
  `row_count`    BIGINT      NULL     COMMENT '参与计算的行数',
  `sampled`      TINYINT(1)  NOT NULL DEFAULT 0,
  `sample_ratio` DECIMAL(6,4) NULL    COMMENT '采样比例；非采样时为空',
  `run_id`       BIGINT      NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_point_check_ts` (`check_id`, `ts`),
  KEY `idx_point_check_ts` (`check_id`, `ts`),
  KEY `idx_point_collected` (`collected_at`)
) COMMENT='指标点';
```

**`ts` 是业务时间，不是采集时间**——这个区分极其重要。补跑昨天分区时，两个时间完全不同；用采集时间做唯一键会让补跑生成重复点。`uk_point_check_ts` 保证同一业务时间只有一条（补跑覆盖，不是追加）。

#### `gd_attribution` —— 归因

```sql
CREATE TABLE `gd_attribution` (
  `id`          BIGINT      NOT NULL AUTO_INCREMENT,
  `incident_id` BIGINT      NOT NULL,
  `anomaly_id`  BIGINT      NOT NULL,
  `status`      VARCHAR(16) NOT NULL COMMENT 'COMPLETE / PARTIAL / FAILED / NOT_APPLICABLE',
  `stop_reason` VARCHAR(64) NULL     COMMENT 'PARTIAL/FAILED/NOT_APPLICABLE 时的原因码',
  `findings_json`  MEDIUMTEXT NULL   COMMENT '确定性事实数组，每条含 evidence',
  `hypotheses_json` MEDIUMTEXT NULL  COMMENT '模型假设数组，每条含 tier 与 rejected 原因',
  `plan_json`   TEXT        NULL     COMMENT '实际执行的归因步骤（可复算）',
  `model_key`   VARCHAR(64) NULL     COMMENT '写假设用的模型，便于对比',
  `duration_ms` BIGINT      NOT NULL DEFAULT 0,
  `created_at`  DATETIME    NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_attr_incident` (`incident_id`),
  KEY `idx_attr_anomaly` (`anomaly_id`)
) COMMENT='归因结果';
```

`status` 的四个取值是刻意区分的（对应需求的 F5.7）：

| 值 | 含义 | UI |
|---|---|---|
| `COMPLETE` | 归因走完，有 findings | 正常展示 |
| `PARTIAL` | 部分维度下钻超时/失败 | 展示已有 findings + "归因未完成，已完成的 2/3 个维度" |
| `FAILED` | 归因整体失败 | 「归因未完成」+ 原因；**不展示任何推测** |
| `NOT_APPLICABLE` | 该异常不适合归因（如表行数异常，无维度可下钻） | 「这类异常不做维度归因」+ 改为展示 L1 结论 |

把 `NOT_APPLICABLE` 与 `FAILED` 分开，是为了让"这类异常本来就不该归因"和"归因坏了"不混为一谈——混在一起后，第二种情况会被长期掩盖。

### 4.3 存储量估算（写下来，挡住"要不要上时序库"的讨论）

| 量 | 估算 |
|---|---|
| 200 表 × 22 指标 | 4,400 检查 |
| 每检查每天 1 点 | 4,400 点/天 |
| 年增 | 160 万行 ≈ 190 MB |
| 保留 400 天 | ~210 万行 |

**MySQL 单表足够。** 不做分表，不上 ClickHouse。

---

## 5. 核心算法与判定语义

### 5.1 基线计算（`BaselineCalculator`）

```java
public record Baseline(
    double center,          // 期望值（median 或均值，取决于模式）
    double sigma,           // 稳健标准差（1.4826 × MAD），或标准差
    int historySize,        // 参与计算的历史点数（分桶后）
    boolean bucketed,       // 是否按周期分桶
    int bucketKey,          // 分桶键（日粒度=星期几 1-7；小时粒度=dow*24+hour）
    Confidence confidence,  // HIGH / MEDIUM / LOW
    double minTolerance,    // 最小容差（MAD=0 时的兜底）
    String note             // "基线零波动，已用最小容差 0.5%"
) {}
```

四种模式，由上到下优先级（`BaselineSpec.mode = AUTO` 时按此选择）：

| 模式 | 触发条件 | 算法 |
|---|---|---|
| `FIXED` | 判定 spec 里显式给了固定阈值 | 不算基线，直接比 |
| `SEASONAL_MAD` | 历史 ≥ 2 个完整周周期（28 点） | 按 `星期几` 分桶 → 桶内 median + MAD |
| `MAD` | 历史 ≥ 8 点 | 全局 median + MAD |
| `NAIVE` | 历史 1–7 点 | 只给"上一期值"，不做 z 判定 |
| `NONE` | 历史 0 点 | 只记录，`OBSERVING` |

**退化路径必须显式**（需求的 §5.2）：每个模式的 `confidence`、`note` 都要落到 `gd_metric_point` 或判定结果里，UI 上要能看见"这条基线是怎么算的"。

MAD = 0 的处理（可行性 §2.2 的坑）：
```java
if (mad == 0.0) {
    // 完全稳定序列。用一个显式配置的最小容差，并记录用了它
    sigma = Math.max(Math.abs(center) * minRelativeTolerance, absoluteFloor);
    note = "基线零波动，已用最小容差 " + ...;
}
```

### 5.2 判定（`VerdictEvaluator`）

```java
public record Verdict(
    Status status,           // PASS / WARN / FAIL / ERROR / OBSERVING
    double score,            // z 值 或 偏离比率（用于排序与展示）
    String scoreKind,        // "z" / "ratio"
    double deviation,        // 业务语义的偏离（-0.384 = -38.4%）
    String triggeredBy,      // "z>3" / "ratio<-0.3" / "fixed<0" —— 到底是哪条规则触发的
    Confidence confidence
) {}
```

**`triggeredBy` 是必须的**。异常详情里要能显示"是 z=-6.2 触发的，还是环比 -38% 触发的"——这两个数字可能一个明显一个不明显，用户需要知道系统凭什么判。这也是"可复现"的一部分。

判定顺序（不可调换）：

```
1. 检查是否执行成功  → 否则 ERROR（不产生指标点）
2. 历史是否足够      → 否则 OBSERVING
3. 是否处于采样且低比率 → 否则 SKIP_RECORD_ONLY（标注，不判定）
4. 固定阈值（若配了）  → 触发即 FAIL/WARN，不再往下
5. 动态基线 z         → 触发即 FAIL/WARN
6. 波动率             → 触发即 FAIL/WARN
7. 全部未触发         → PASS
```

固定阈值在前，是因为它是**业务硬约束**（空值率必须为 0）。动态基线在前会让"平时也这样"掩盖掉真正的硬性违规。

### 5.3 采样容差放宽（需求的 F2.12）

采样模式下判定容差不放宽会导致持续误报。规则：

| 指标类型 | 全量 | 采样模式 |
|---|---|---|
| 计数类（行数、唯一值数） | z 阈值 3 | z 阈值 4，且要求偏离 > 5% |
| 比率类（空值率） | z 阈值 3 | z 阈值 4；真实值 < 0.5% 时**不判定** |
| 聚合类（SUM、AVG） | z 阈值 3 | z 阈值 3.5（聚合对比率对采样更稳） |

"真实值 < 0.5% 时不判定"这条要单独写注释：采样 1% 的表，0.3% 的空值期望只有 0.003 × 样本，可能一条都抽不到，于是"稳过"。把它报成 PASS 是错的，报成 FAIL 也是错的——只能标记为不可判定。

### 5.4 归因算法（`Attributor`）

**L1 数据层排查**：最先做，因为它可能直接给出结论并终止后续下钻。

```
输入：异常（指标 M 在时间 T 偏离）
检查同表在 T 附近的其他指标：
  · 行数的偏离与 M 的偏离方向一致且幅度相近  → "数据没进来"
  · 空值率显著上升                          → "数据不完整"
  · 唯一值数下降                            → "重复/覆盖写"
  · 延迟指标异常                            → "上游晚到"
输出：L1 结论（可能为"数据完整，进入下钻"）
```

判据要量化，不能是"看起来像"：
```java
// 行数与指标同步下降：|ratio_rows - ratio_metric| < 0.15 且两者都 < -0.2
boolean volumeExplains = Math.abs(rowsRatio - metricRatio) < 0.15
                      && rowsRatio < -0.2 && metricRatio < -0.2;
```

**L2 维度下钻（Adtributor）**：

```
对每个已注册维度 D：
  取本期与基期在该维度上的分布：{element → (current, baseline)}
  对每个 element e：
    p = baseline_e / baseline_total      // 基期占比
    q = current_e  / current_total       // 本期占比
    surprise(e) = JS_divergence(p, q)    // 分布变化有多"意外"
    EP(e) = (current_e - baseline_e) / (current_total - baseline_total)
  // 选能解释 ≥ 67% 变化的最小元素集（按 surprise 降序累加 EP）
  // 该维度的 surprise = 选中元素集的 surprise 之和
  若累计 EP < 67% → 该维度不构成解释
在所有维度里选 surprise 最大且有解释力的那个 → 最优归因维度
```

三个实现细节：

1. **零除与零分母**：`baseline_total == 0` 或 `current_total == 0` 时 JS 散度无定义。这样的维度直接跳过并记录原因（"该维度基期无数据"）。
2. **元素数量上限**：某维度基数 5000（如 `user_id`）时不做归因——它只会输出"所有元素变化都很小"。判据：基数 > 50 的维度不自动下钻，但允许人手动选择。
3. **预算**：每个维度一次 `GROUP BY` 两期对比 = 2 条 SQL。维度数 × 2 条 SQL 必须有上限（默认最多 5 个维度 = 10 条 SQL），超时则返回 `PARTIAL`。

**L3 交叉与时间定位**：在最优切片内再下一维，并算出异常起始时间（用基线追溯：从最早偏离点往前扫）。

**L4 关联变更**：时间窗内的结构变更、其他检查的异常、口径变更记录。

### 5.5 假设生成（`HypothesisWriter`）

```
输入：findings（含 evidence）+ 异常本身 + 口径原文
输出：hypotheses[]，每条 { text, tier, evidenceRefs[], rejectedReason? }
```

三条硬规则（对应需求的 F6.2 / F6.3 / F6.5）：

| 规则 | 实现 |
|---|---|
| **数字白名单** | 抽取输出中的所有数字与实体名（表名、列名、维度取值），逐个比对 findings 的 evidence 集合。任何不在集合内的 → 整条假设丢弃，`rejectedReason = "引用了未在证据中出现的数字/实体"` |
| **分档** | finding 的 evidence 能直接支撑的 → `SUPPORTED`；由模型补充推理的 → `UNVERIFIED`；模型自己声明证据不足的 → `INSUFFICIENT`。只有 `SUPPORTED` 进飞书卡片 |
| **可操作性** | 建议排查方向必须匹配 `(表名|检查名|列名|时间窗)` 之一。不匹配的（如"加强数据监控"）→ 丢弃 |

数字白名单的实现要注意**误杀**：模型可能把 `0.82` 写成 `82%`，把 `1234567` 写成 `123.4 万`。所以白名单比对要做**数值归一化**后再比，而不是字符串相等。这是 chatdata 的 `NarrativeGuard` 已经踩过的坑，直接照抄它的做法。

---

## 6. 阈值校准：本项目最重要的工程能力

**阈值不能拍脑袋定**（可行的误报率目标 < 15% 靠的就是它）。engine 不带 Spring 依赖就是为了这个：

```bash
# 拿历史上的指标点，用指定阈值重跑一遍判定，看误报
java -cp engine.jar com.liusongboyy.guarddata.engine.cli.Calibrate \
  --check 42 --from 2026-01-01 --to 2026-11-01 \
  --threshold 3.0 --min-history 8
# 输出：触发次数 / 触发日期 / 每次的 z 与比率 / 人工标注比对（若 eval 目录有标注文件）
```

流程：

```
1. 灰度期（M5）：所有检查 OBSERVING，只记录指标点，不判定
2. 攒够 4 周数据
3. 用 Calibrate 跑一遍：z 阈值扫 2.0 / 2.5 / 3.0 / 3.5 / 4.0
4. 人工看每次触发的日期，标注"真 / 假"
5. 选让误报率 < 15% 且漏报可接受的那个阈值
6. 把选定的阈值写进 detect_json 的默认值
```

`guarddata-eval` 模块存的就是这套标注：`eval/calibration/<table>-<check>.json`，格式与 chatdata 的 `eval/` 一致（夹具 + gold）。

**这个能力的意义**：改了基线算法之后能立刻知道"误报是变多还是变少了"。没有它，任何算法调整都是盲改。

---

## 7. 实施规划

### 7.1 阶段拆分

| 阶段 | 周期 | 交付 | 出口标准 |
|---|---|---|---|
| **M0 骨架** | 1 周 | pom 骨架、common、数据源/元数据/执行器、**接入 iam-platform（登录 / 内省 / 权限上报）**、DB schema | 能连 MySQL 列出表与列并落库；能登录、能判功能权限 |
| **M1 检测闭环** | 2 周 | 建议检查推导、五个表级 + 三个字段级指标、MAD 基线、五状态、指标点落库、**维度候选自动识别 + 接入向导第一步** | 手工触发一条检查，得到判定并能在库里看到指标点；接入向导能识别出候选维度并让人确认 |
| **M2 事件与告警** | 1 周 | 调度器、异常→事件合并、状态机、冷却期、飞书卡片 | 验收 A2 / A6 / A10 / A11 |
| **M3 指标线 + 归因** | 2 周 | 指标表达式、Adtributor L1/L2、finding + evidence、四状态归因 | 验收 A3 / A4 / A5 |
| **M4 假设 + 管理台** | 2 周 | 数字白名单、假设分档、基线视图、异常详情页、表接入向导 | 验收 A9 / A12；端到端演示 |
| **M5 灰度与校准** | 2 周 | 接入 3–5 张真实表、OBSERVING 只记录、Calibrate CLI、阈值定稿 | 误报率数据；阈值写进默认值 |

### 7.2 关键路径与并行

```
M0 ──► M1 ──┬──► M2 ──► M4 ──► M5
            └──► M3 ──┘
```

`M2`（事件/告警）与 `M3`（归因）可以在 M1 之后并行，因为它们共享的只有 `Anomaly` 对象。但**M3 的 Adtributor 必须等 M2 的 `Incident` 表结构定稿**——归因结果挂在 incident 上。

**M4 的管理台是最大的不确定项**。它页数多但每页都不复杂，风险在于"照 chatdata 的 Vue 结构抄会不会水土不服"。缓解：M1 结束就搭出第一个页面（表接入向导），用真实数据验证一遍，而不是等到 M4 才写前端。

### 7.3 无阻塞依赖的并行项

| 可并行 | 前提 |
|---|---|
| 前端骨架（Vue 3 + 路由 + 布局） | 只有 M0 的目录结构，无后端依赖 |
| 飞书卡片模板设计 | 无（可以先做静态卡片，对着 mock 数据） |
| 方言适配（Doris / StarRocks / PG） | MySQL 跑通后，逐个方言补 capitalize 差异 |
| eval 夹具构造 | 可以用固定种子的生成脚本，与代码无关（照 chatdata 的 `eval/fixture/prepare.sh`） |

### 7.4 实施顺序的第一性理由

**为什么 M1 在 M3 前面**：M1 的产出（有指标点）是 M3 的输入。没有指标点就没法做归因（归因要两期对比）。

**为什么 M2 在 M4 前面**：告警是产品的第一条价值路径（"你不用盯着看了"）。管理台再漂亮，没有告警就只是又一个需要人打开看的系统。

**为什么 M5 必须留足 2 周**：阈值只能在真实数据上定。这段不是"缓冲"，是交付物的一部分（默认阈值与校准脚本）。

---

## 8. 从 chatdata-agent 迁移清单

按"可直接拷 / 需改 / 不拷"三档，避免无意中带上不需要的复杂度。

### 8.1 直接拷（改包名即可）

| 类 | 用途 | 注意 |
|---|---|---|
| `PasswordCipher` | AES-GCM 加解密 | 密钥缺失时启动失败（不能"等用到再说"） |
| `DatasourceRegistry` | 每数据源 Hikari 池 | `evict()` 必须接到管理面的改配置路径——chatdata 的注释明说这个坑踩过 |
| `MetaReader` | 表/列元数据 | catalog vs schema 差异已处理；注释里说明了为什么两种都查 |
| `SqlExecutor` | 只读校验 + 超时 + 行数上限 | 新增采样包装 |
| `SqlDialects` | 方言注册表 | 新增分区裁剪与近似去重能力探测 |
| `ChannelCard` / `ChannelSender` / `ChannelRenderer` / `ChannelRegistry` | 渠道三件套 | 卡片内容换 |
| `SubscriptionScheduler` 的 tick 模式 | 30s 轮询 + 截断到分钟 | 为什么不用动态 cron：chatdata 里写得清楚 |
| `IamIntrospector` / `IamRoleDirectoryClient` | **已改为依赖 `iam-platform` 的 `iam-client`**，不再拷贝（见 [ADR-0006](adr/0006-reuse-iam-platform.md)） | |
| `ModelService` / `ModelPool` / `ModelAccess` | 多模型配置 | 密钥密文、角色白名单、成本记账 |
| `AskEngineModelFactory` | agentscope 模型装配 | **两个参数不可动**：`nativeStructuredOutput(true)`、`nativeStructuredOutputWithTools(false)` |

### 8.2 需改写

| chatdata 组件 | 改写要点 |
|---|---|
| `PermissionGuard` / `RowRuleCompiler` | 语义换：从"谁能看哪些行"改成"谁能看哪些表的检测结果"。**不做行级**——数据质量平台看的是聚合结果，行级权限在这里没有意义 |
| `AskAuditRecorder` 形态 | 保留"每次操作落审计"的原则，表结构重设计 |
| `ColumnProfiler` | 复用它的"一条 SQL 算多列"思路，但输出不同：这里要的是时间序列点，不是一次画像 |
| `NarrativeGuard` | 数字白名单的核心逻辑复用，比对层要加数值归一化（`82%` vs `0.82` vs `8.2e-1`） |
| `InsightCalculator.contribution()` | Adtributor 的 L2 与之同构（占比与集中度），改写为两期对比 + surprise |
| `FailureDiagnosis` | 它的"能不能修"四分类，直接映射到归因的 `NOT_APPLICABLE` / `FAILED` 区分 |

### 8.3 不拷

| 不拷 | 理由 |
|---|---|
| `AskSqlRenderer`（59K 行） | 那是 DSL → SQL 的渲染器，本项目不需要：指标表达式由人写 |
| `DslGenerator` / `DslParser` | 同上。本项目**不让模型生成任何 SQL** |
| `AnalysisExecutor` / `AnalysisPlan` | 那是问数的多步分析，与本项目的归因阶梯形态不同（后者是确定性的，不是模型规划的） |
| `chatdata-mesh`（A2A） | MVP 不需要 |
| 嵌入（embed） | 不需要 |

---

## 9. 测试策略

按 chatdata 的原则：**能测确定性逻辑的地方一定要测，且要测"错了会怎样"**。

| 层次 | 覆盖目标 | 关键用例 |
|---|---|---|
| engine 单测 | 分支覆盖 ≥ 70% | 基线各模式 × 各历史长度 × MAD=0；判定各路径（尤其 ERROR 与 FAIL 不能混）；Adtributor 的零分母/高基数/预算超限 |
| 判定语义测试 | 需求 §5 全表 | 五种状态、置信度三档、采样容差 |
| 归因"该拒绝时拒绝" | 需求 §3.4 四条 | **必须有测试断言模型输出"证据不足"而不是编一个原因**（A9） |
| 数字白名单 | 数值归一化 | `82%` / `0.82` / `82`（后者应被拒）、`123.4万` / `1234000` |
| 真库测试 | 少量 | 一条检查对 MySQL Testcontainers 真实执行，验证 SQL 与采样（手写的 fake executor 不解析 SQL，列序错了照样绿——chatdata 踩过） |
| 端到端 | 验收场景 A1–A12 | 用 ChatData 同款的明确验收清单 |
| 校准回归 | 每次改基线算法 | 用 `guarddata-eval` 的固定夹具跑一遍，误报率变化必须显式记录——这与 chatdata 的「改生成脚本 = 改基线」同一原则 |

**一条必写的测试**（照 chatdata 的 `MessageHandlerChannelRoutingTest` 的思路）：用一个假渠道跑通"异常 → 事件 → 卡片内容"，断言卡片里**不含** `UNVERIFIED` 档的假设。这是"分档"唯一能被执行验证的地方。

---

## 10. 已定稿的技术决策

D1 / D2 / D3 已于 2026-11-16 定稿（**D3 于 2026-11-25 改判**，见
[ADR-0006](./adr/0006-reuse-iam-platform.md)），见 [ADR-0004](./adr/0004-self-hosted-iam.md)、
[ADR-0005](./adr/0005-dimension-suggestion-and-sql-metric-expression.md)。以下是实现时必须遵守的约束。

| # | 决策 | 定稿结论 | 时点 |
|---|---|---|---|
| D1 | 维度的来源 | **自动识别候选 + 人工确认**。画像阶段算出每列基数与主键性，自动标记候选维度；人只能从候选里勾选或手动添加，不许留空。M1 向导必须验证这个交互 | 已定稿 |
| D2 | 指标表达式是否需要轻量 DSL | **MVP 用 SQL 表达式**，jsqlparser 解析 + 只读校验 + 表白名单；**保存时用样本数据试跑并展示结果**。收集到 20 个真实指标后再议 DSL | 已定稿（DSL 部分 M3 后复议） |
| D3 | 是否复用 chatdata 的 IAM 部署 | **复用 iam-platform**（原定自建，已改判）。见 [ADR-0006](adr/0006-reuse-iam-platform.md) | 已定稿 |
| D6 | 是否需要自带身份服务 | **不需要**——身份复用 iam-platform。原定自建，见 [ADR-0006](adr/0006-reuse-iam-platform.md)（取代 ADR-0004） | 已定稿 |
| D4 | 异常事件的合并窗口 | 默认 30 分钟内同表异常合并；需要真实数据验证（太窄会碎，太宽会糊） | M5 |
| D5 | 归因的维度数上限与超时 | 默认 5 维 / 30s；用 Calibrate 的输出调整 | M5 |

---

## 11. 与 chatdata-agent 的工程约定对齐

| 约定 | 沿用 |
|---|---|
| `.scratch/<feature>/spec.md` 放设计与 issue，不提交 | 是 |
| `GLOSSARY.md` 单上下文术语表 + `docs/adr/` | 是（术语表见需求 §11） |
| 前端产物必须提交（Maven 不构建前端） | 是 |
| 配置库 / 业务库分离 | 是（`guarddata_ask` vs 数据源） |
| 密钥只进不出 | 是 |
| fail-closed | 是（未授权的表 → 看不到，不是看到全部） |
| 宁可拒绝不要猜 | 是（归因给不出原因就明说；基线不足就说不足） |
| 量不出时不写 0 | 是（MAD=0、历史不足、采样不可判定，三者都不能显示成"正常"） |
