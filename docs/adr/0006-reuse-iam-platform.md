---
Status: accepted
Supersedes: ADR-0004
---

# 复用 iam-platform，不再自建 IAM

## 背景

[ADR-0004](./0004-self-hosted-iam.md) 决定自建 IAM，理由是"复用会让 guarddata 的
部署与发布依赖 chatdata"。当时的前提是：IAM 的代码住在 chatdata-agent 仓库里，
复用它就意味着两个产品共用一个仓库、一套发布节奏。

**这个前提已经不成立。** 用户、组织、角色、权限已经从 chatdata-agent 物理拆分成
独立平台 [`iam-platform`](https://github.com/liusongboyy/iam-platform)：

| 模块 | 内容 |
|---|---|
| `iam-server` | OAuth 2.1 授权服务器 + 用户/组织/角色/权限管理接口 |
| `iam-client` | 接入方 SDK：内省、权限上报、角色与用户目录 |
| `iam-console` | 管理台前端（Vue 3） |
| `sql/` | 建库脚本 |

它独立构建、独立发布、独立部署，同一套账号体系可以服务多个应用。

## 决定

**删除 `guarddata-identity-service` 与 `guarddata-identity-client`，改为依赖
`iam-platform` 的 `iam-client`。**

| 方面 | 自建（ADR-0004） | 现在 |
|---|---|---|
| 身份服务 | `guarddata-identity-service :9082` | `iam-server :9000`（独立部署） |
| 身份库 | `guarddata_iam` 12 张表 | IAM 自己的库，本仓库不连 |
| 用户/组织/角色管理界面 | 无（只有一个探针接口） | IAM 管理台 |
| 功能权限定义 | 本仓库 `PermissionCatalog` 常量 | 本仓库 `GuardPermissionCatalog` **上报**给 IAM |
| 登录 | 自建的账号密码表单 | IAM 自己的登录页（网关 302 过去） |
| 客户端 SDK | `guarddata-identity-client` | `com.liusongboyy.iam:iam-client` |

## 理由

### 1. ADR-0004 的主要论据消失了

"发布节奏被绑在一起"是因为代码在同一个仓库。物理拆分之后，IAM 改一个权限码
不再要求 guarddata 发版，反之亦然。**剩下的共享只是一次 HTTP 调用**，
它与"依赖一个 MySQL 实例"是同一量级的耦合。

### 2. 自建的本质代价是"多一套账号体系"

不是多写几千行代码——那部分是一次性的。真正的代价是持续的：

- 一套独立的用户与密码（用户要记两个账号）
- 一套独立的角色配置界面（管理员要在两个系统里配同一件事）
- 一套独立的密码重置与审计流程

而这三样**都不产生任何差异化价值**。它们是任何应用都必须有的东西，
重复做第二遍只会更好吗？

### 3. 功能权限的耦合方向仍然是对的

ADR-0004 之后引入的"权限上报"机制解决了原来的反向耦合：权限码的事实来源
在**应用自己的代码里**（`@PreAuthorize` 上的字符串），应用启动时上报给 IAM，
新码进待审核、管理员确认后生效。

这样：
- 改本平台的权限清单 → 只改 `GuardPermissionCatalog` → 不用动 IAM
- IAM 改内部结构 → 本平台只要 SDK 的 API 不变就不用重新编译

### 4. iam-platform 的能力是自建版本没有的

组织物化路径、编码路径、行级规则、列级脱敏、兼岗（多组织取并集）、
外部身份绑定（飞书/钉钉/企微）。自建的 `guarddata-identity-service` 只有
用户、角色、一个扁平的功能权限列表。

## 代价

| 代价 | 缓解 |
|---|---|
| 部署多一个组件 | IAM 是共享基础设施，一套服务多个应用；单独部署一次，不是每个应用一次 |
| 本地开发要起 IAM | `guarddata.iam.client-secret` 不配就跳过上报；IAM 不可达时业务接口返回 401（与自建时一致） |
| 上线前要在 IAM 登记应用 | `sql/06-iam-scope.sql` + IAM 管理台「应用」页 |
| 两个仓库的构建顺序 | `iam-client` 先 `mvn install`，再构建本仓库。CI 里显式两步 |

## 被否决的方案

| 方案 | 为什么不做 |
|---|---|
| 保留自建 IAM，与 iam-platform 双向同步用户 | 同步是两个方向都会出错的分布式问题，收益是"少一次部署" |
| 让 guarddata 直接用 chatdata 的 IAM 客户端配置 | 客户端 id/密钥不该跨应用共享——一份令牌两边能用，泄露面翻倍 |
| 把 `iam-server` 作为 git submodule 引进本仓库 | 回到了"发布绑在一起"，而这个 ADR 的出发点正是解开它 |

## 影响

- `pom.xml` 去掉两个 module，加 `com.liusongboyy.iam:iam-client`
- 所有 `com.liusongboyy.guarddata.iam.client.*` → `com.liusongboyy.iam.client.*`
- 网关的账号密码登录入口删除；登录走 `/oauth2/authorization/iam`
- `GuardPermissionCatalog` 取代 `PermissionCatalog`（只保留 `guard.*` 部分）
- `docs/requirements.md` §6 与 `docs/architecture.md` 的部署图随之更新
