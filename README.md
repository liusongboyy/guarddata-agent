# guarddata-agent

**把「数据出问题了」变成「哪里出了问题、为什么、从哪查起」，且每一步都有证据。**

数据质量 Agent 平台：自动发现表与指标的异常，做确定性下钻归因，再用模型把结论
写成业务方读得懂的话。技术栈与 [chatdata-agent](https://github.com/ai-data-org/chatdata-agent) 完全一致。

> 判定是确定性的，模型只负责措辞。所以同一份数据、同一套配置，重跑永远是同一个结论。

- Status: **M1–M3 已完成**（检测闭环、事件告警、指标归因）；M4 假设生成与管理台补齐进行中
- 技术栈：Java 21 · Spring Boot 4.1 · MyBatis-Plus · Vue 3 · agentscope-java
- 身份：复用 [iam-platform](https://github.com/ai-data-org/iam-platform)（[ADR-0006](docs/adr/0006-reuse-iam-platform.md)）。
  构建前需先在该仓库 `mvn install` 一次，本仓库依赖它的 `iam-client`

> **这套系统由三个仓库组成**：本仓库是**数据质量监控**；
> 问数在 [chatdata-agent](https://github.com/ai-data-org/chatdata-agent)；
> 账号与组织权限在 [iam-platform](https://github.com/ai-data-org/iam-platform)。
> 从 [ai-data-platform](https://github.com/ai-data-org/ai-data-platform) 开始看全景。

---

## 快速开始

需要 **Java 21**、**Maven**、**MySQL 8**、**Redis**、**Docker**、**Git**。

```bash
# 0) 先装 IAM 的 SDK（只需一次；不装会报 iam-client:0.1.0-SNAPSHOT was not found）
git clone https://github.com/ai-data-org/iam-platform.git /tmp/iam-platform
cd /tmp/iam-platform && mvn -DskipTests install -pl iam-client -am && cd -

# 1) 起依赖（MySQL 13307 / Redis 16380，避开本机 3306/6379 与问数的 13306/16379）
docker compose up -d

# 2) 配置
cp .env.example .env          # 填数据库密码；密钥用 openssl rand -base64 32 生成
set -a; . ./.env; set +a

# 3) 建库
mysql -h127.0.0.1 -P13307 -uroot -p -e "CREATE DATABASE guarddata_ask DEFAULT CHARSET utf8mb4;"
for f in 01 02 03 04 05; do mysql -h127.0.0.1 -P13307 -uroot -p guarddata_ask < sql/$f-*.sql; done

# 4) 构建并启动（IAM 要先在 :9000 起起来，见下方「身份」）
mvn -DskipTests package
java -jar guarddata-service/target/*.jar &
java -jar guarddata-gateway/target/*.jar &
```

打开 <http://127.0.0.1:9080/>（网关）。**登录页在 IAM**——本应用的 `/app/login`
只做一次跳转，所以 IAM 必须已经起在 :9000。

### 身份：先在 IAM 里登记本平台

本仓库不带身份库。第一次跑需要：

1. 在 iam-platform 仓库建库、起 IAM（:9000），见它的 `docs/local-dev.md`
2. 在 IAM 管理台「应用」页新建应用，应用编码 `guard`、回调
   `http://127.0.0.1:9080/bff/callback`，记下 `client_secret`
3. 把它填进 `.env` 的 `IAM_BFF_SECRET`

`IAM_RESOURCE_SECRET` 不配也能跑，只是不上报权限清单（已有权限照常生效）。
**三处地址必须一致**：网关的 `IAM_ISSUER`、service 的 `IAM_BASE_URL`、
IAM 自己的 `IAM_ISSUER`。不一致的症状是"令牌无效"。

**完整步骤见 [docs/local-dev.md](docs/local-dev.md)。**

---

## 它解决什么

数据出问题时，最耗时的不是发现，是**为什么**。一个熟练分析师的做法是确定的：

```
确认数据有没有进来 → 按区域/渠道/品类各拆一遍 → 定位到某个切片
→ 找那个时间窗有什么变更 → 得出假设
```

这条路径可以自动化。本产品把它做成一条**带证据的流水线**：

```mermaid
flowchart LR
    A["异常<br/>订单金额 -38%"] --> B["L1 数据层<br/>行数/空值/重复/延迟"]
    B --> C["L2 维度下钻<br/>Adtributor"]
    C --> D["L3 交叉与时间<br/>哪个切片/从哪天起"]
    D --> E["L4 关联变更<br/>结构/口径/同期异常"]
    E --> F["L5 假设 + 建议<br/><i>模型只做措辞</i>"]

    style B fill:#e0e7ff,stroke:#6366f1
    style C fill:#e0e7ff,stroke:#6366f1
    style F fill:#dcfce7,stroke:#16a34a
```

输出形态：

```
异常    订单金额环比 -38.4%（z=-6.2）
类型    FAIL · 置信度 HIGH · 触发条件 z>3
L1      数据完整（行数 -2%，空值率正常，无重复）
L2      区域——华东贡献 82% 的降幅（EP=0.82, surprise=0.31）  ★最优维度
L3      华东×渠道=直营 贡献 79%；起始 11-13，持续 2 天
L4      同期无结构变更；订单明细表行数正常
可能原因
  ① 华东-直营的订单均价从 412 元降至 186 元，集中在 11-13 至 11-14
     [证据支持]
  ② 可能是华东区促销活动结束
     [待验证——此条不进告警卡片]
建议排查
  · 查 11-13 华东区直营渠道的定价配置变更
  · 对比 ins_policy 同日分区是否有对应调整
```

**「待验证」的假设不会出现在飞书卡片里**，只在详情页展开。
理由：没有证据的猜测一旦进了默认摘要，用户就分不清哪些是系统算出来的、哪些是猜的。

---

## 为什么不是「把数据丢给 LLM 问它哪里异常」

| | LLM 直接判定 | 本项目 |
|---|---|---|
| 可复现 | 不能（模型版本会变） | 能——同一份配置生成同一个结论 |
| 能不能算错 | 能，且静默 | 判定是算术，错了有单元测试 |
| 能不能说"我不知道" | 基本不能 | 有 `OBSERVING` / `ERROR` / `SKIP` 三个显式状态 |
| 成本 | 每次判定一次模型调用 | 只在异常时调用，用于写一句话 |
| 可解释 | "我觉得" | "z=-6.2，因为基线 19.8 万、σ̂=1.2 万" |

这与 chatdata「模型只产 DSL、不产 SQL」是同一个判断：
**把判定交给确定性代码，模型只做它擅长的部分——把事实说成人话。**

---

## 核心设计取舍

| 取舍 | 决定 | 为什么 |
|---|---|---|
| 与 chatdata 的关系 | **独立产品，自带建模** | 见 [ADR-0001](docs/adr/0001-independent-product-own-modeling.md) |
| 身份 | **复用 iam-platform**，不自建 | 见 [ADR-0006](docs/adr/0006-reuse-iam-platform.md) |
| 判定 vs 归因 | 判定 100% 确定性，归因先确定性下钻再让模型措辞 | 见 [ADR-0002](docs/adr/0002-deterministic-verdict-llm-only-for-narrative.md) |
| 全量 vs 采样 | **默认采样**，时间列为接入必填 | 见 [ADR-0003](docs/adr/0003-sampling-default-and-time-column-required.md) |
| 维度从哪来 | 画像自动给候选（基数 2–50、非主键、去重率<50%），人只做取舍 | 见 [ADR-0005](docs/adr/0005-dimension-suggestion-and-sql-metric-expression.md) |
| 指标口径怎么表达 | **SQL 表达式 + 保存时试跑展示结果** | 见 [ADR-0005](docs/adr/0005-dimension-suggestion-and-sql-metric-expression.md) |
| 基线算法 | 分桶 + MAD（median absolute deviation） | 只要几周历史就能工作，每个参数都能向业务解释 |
| 短历史怎么办 | 四级降级 + 置信度标注，不做假判定 | 「不知道」不能显示成「正常」 |
| 归因做不到时 | 明说做不了，并说明是"不该归因"还是"归因坏了" | 硬编一个原因会摧毁信任 |
| 要不要做健康分 | **不做** | 一个加权总分会让管理者得出「85 分还行」的假结论 |
| 数据修复 | **不做** | 判定可能错，自动修复会放大错误 |

---

## 文档

| 文档 | 内容 |
|---|---|
| [docs/feasibility.md](docs/feasibility.md) | **技术可行性研究**：领域调研、算法选型、成本约束、风险清单、被否决的方案 |
| [docs/requirements.md](docs/requirements.md) | **需求文档（PRD）**：目标、场景、功能清单（P0/P1/P2）、判定语义、验收场景 |
| [docs/architecture.md](docs/architecture.md) | **架构与实施规划**：模块划分、数据模型、算法细节、迁移清单、9 周里程碑 |
| [docs/adr/](docs/adr/) | 架构决策记录——每个决定的**为什么**，以及**被否决的方案** |

### 建议的阅读顺序

第一次来：本 README → `requirements.md` §3 场景 → `feasibility.md` §0 结论。

要动手实现：`architecture.md` §3 数据流 + §4 数据模型 → `requirements.md` §5 判定语义
→ `architecture.md` §8 迁移清单。

想知道"为什么不那样做"：`feasibility.md` §8 与各 ADR 的「被否决的方案」节。

---

## MVP 范围

两条线并行，各取最小集：

| 线 | 指标 | 归因 |
|---|---|---|
| **表/字段** | 行数、空值率、唯一值数、数据延迟、结构变更 | L1 数据层排查 |
| **指标** | 业务指标环比/同比偏离 | L1 + L2 单维度 Adtributor |

共用：一个异常事件模型（含合并、状态机、冷却期）、一个归因入口、一个飞书卡片。

**明确不做**：数据修复与回写、调度链阻塞、全链路血缘图、多租户、实时检测、
ML 自动学习正常模式、数据质量健康分。

---

## 成功指标

| 指标 | 目标 | 为什么是它 |
|---|---|---|
| **误报率** | 灰度期 < 30%，稳态 < 15% | 决定产品生死。误报多了用户静音，产品即失效 |
| 平均发现时间 | 从人工 1–3 天 → < 1 小时 | 核心价值 |
| 归因给出有效方向的占比 | > 60% | 人工判定：这条归因有没有指向正确方向 |
| 接入一张表耗时 | < 5 分钟 | 衡量"不是配置地狱" |

---

## 计划

| 阶段 | 周期 | 出口标准 |
|---|---|---|
| M0 骨架 | 1 周 | 能连 MySQL 列出表与列并落库；能登录并判功能权限（接入 iam-platform） |
| M1 检测闭环 | 2 周 | 手工触发检查 → 得到判定 → 指标点落库；接入向导能识别候选维度并让人确认 |
| M2 事件与告警 | 1 周 | 异常合并成事件、状态机、冷却期、飞书卡片 |
| M3 指标线 + 归因 | 2 周 | 指标表达式（含保存时试跑）、单维度 Adtributor 输出带 evidence 的 findings |
| M4 假设 + 管理台 | 2 周 | 数字白名单生效、端到端演示可跑 |
| M5 灰度与校准 | 2 周 | 接入 3–5 张真实表，用真实数据定阈值 |

约 10–11 周。**M5 不是缓冲，是交付物**——阈值只能在真实数据上定。

---

## 许可

Apache License 2.0（与 chatdata-agent 一致）
