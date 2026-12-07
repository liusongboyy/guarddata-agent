# 本地启动

## 前提

- Java 21（仓库里 `java -version` 默认可能是 8，注意 `JAVA_HOME`）
- Maven 3.9+
- Docker（起 MySQL 与 Redis）
- **`iam-platform` 已构建并起起来**——身份不归本仓库，见 [ADR-0006](adr/0006-reuse-iam-platform.md)

## 1. 起 iam-platform（身份）

```bash
git clone https://github.com/liusongboyy/iam-platform.git ../iam-platform
cd ../iam-platform

# 建库（库名默认 chatdata_iam，与 IAM 的 application.yml 一致）
mysql -h127.0.0.1 -P3306 -uroot -p -e "CREATE DATABASE IF NOT EXISTS chatdata_iam DEFAULT CHARSET utf8mb4"
for f in sql/*.sql; do mysql -h127.0.0.1 -P3306 -uroot -p chatdata_iam < "$f"; done

export IAM_BFF_SECRET=$(openssl rand -base64 32)
export IAM_RESOURCE_SECRET=$(openssl rand -base64 32)
export IAM_CHANNEL_SECRET=$(openssl rand -base64 32)
export IAM_MESH_SECRET=$(openssl rand -base64 32)

mvn -DskipTests package
java -jar iam-server/target/iam-server-*.jar
```

管理台：<http://127.0.0.1:9000/iam/app/>

> **GRANT 顺序**：README 里是按序号执行，但 `sql/02-seed-dev.sql` 里有开发账号，
> 生产只跑 `01-schema` + `08-bootstrap`。本地开发用全量脚本即可。

## 2. 起本仓库的依赖

```bash
cd ../guarddata-agent
docker compose up -d
```

默认端口避开本机常见的 3306/6379，也避开 chatdata-agent 用的 13306/16379：
**MySQL 13307、Redis 16380**。

## 3. 建库

```bash
# 必须带 -P 13307。裸 mysql 会连本机 3306 上的 MySQL，
# 表建在了另一个实例里，服务起来报"表不存在"
MYSQL="mysql -h127.0.0.1 -P13307 -uroot -p"

$MYSQL -e "CREATE DATABASE guarddata_ask DEFAULT CHARSET utf8mb4;"
for f in 01 02 03 04 05; do $MYSQL guarddata_ask < sql/$f-*.sql; done
```

**身份库不在这里。** 本仓库只连 `guarddata_ask`——IAM 的库由它自己管，
跨库直连会让它的 schema 变成公开契约。

**脚本都是幂等的**（`CREATE TABLE IF NOT EXISTS`），可以重复执行。

## 4. 在 IAM 里登记本平台

两件事：**应用** 与 **客户端 scope**。

### 4.1 应用（权限码前缀）

IAM 管理台 →「应用」→ 新建：

| 字段 | 值 |
|---|---|
| 应用编码 | `guard` |
| 名称 | 数据质量 |
| 类型 | Web 应用（浏览器） |
| 客户端 id | `guard-web-bff` |
| 回调地址 | `http://127.0.0.1:9080/bff/callback` |
| Scope | `guard.read,guard.write` |

**记下弹出的客户端密钥**——它只显示一次，就是下面要填的 `IAM_BFF_SECRET`。

> 应用编码 `guard` 同时是权限码前缀：本平台上报的每一个码都以 `guard.` 开头，
> IAM 会校验，不符合的整批拒收。

### 4.2 服务客户端（权限上报）

本平台启动时要把自己的权限清单上报给 IAM，需要一个能换
`iam.permission.report` 令牌的客户端。两种做法：

- **推荐**：在「应用」页再建一个类型为「服务间调用」的应用，客户端 id `guard-resource-server`，
  scope 填 `iam.permission.report`。密钥填到 `IAM_RESOURCE_SECRET`
- **或**：用 `sql/06-iam-scope.sql`（给已存在的客户端补 scope，不写明文密钥）

**不配也能跑**：没有 `IAM_RESOURCE_SECRET` 就跳过上报，
已有权限（上一次上报或管理员手工配的）照常生效。

## 5. 配置

```bash
cp .env.example .env    # 填入真实值
set -a; . ./.env; set +a
```

密钥必须自己生成，**没有默认值**：

```bash
openssl rand -base64 32     # 每一项各生成一次
```

| 变量 | 用途 | 缺了会怎样 |
|---|---|---|
| `IAM_BFF_SECRET` | 网关作为 OAuth 客户端的密钥 | 登录换不到令牌，401 |
| `IAM_RESOURCE_SECRET` | 服务间上报权限用 | 跳过上报（不影响运行） |
| `GUARD_ENGINE_DS_SECRET` | 数据源密码加解密 | service 启动失败 |

**三处地址必须一致**：网关的 `IAM_ISSUER`、service 的 `IAM_BASE_URL`、
IAM 自己的 `IAM_ISSUER`。不一致的症状是"令牌无效"，看不出是 issuer 不匹配。

## 6. 构建并启动

```bash
mvn -DskipTests package

java -jar guarddata-service/target/*.jar &
java -jar guarddata-gateway/target/*.jar &
```

打开 <http://127.0.0.1:9080/>（网关）。**登录页在 IAM**——
本应用的 `/app/login` 只做一次跳转。

> **端口**：网关 9080、service 9081。整段 908x 是 guarddata 自用段，
> 与 chatdata-agent（gateway 8082 / ask 8081）不重叠。IAM 在 9000，
> 由 iam-platform 自己的配置决定。
>
> 改 `SERVICE_PORT` 时要同步改网关的 `SERVICE_BASE_URL`。

## 7. 核对启动日志

service 启动时会上报权限清单：

```
权限上报完成：18 个权限码、4 个导航项，0 处变更
```

第一次上报会有新码：

```
权限上报完成：18 个新权限码待审核，请在 IAM 管理台的「权限审核」页确认
```

**待审核的码不会出现在角色配置界面**，必须去 IAM 管理台确认。这是刻意的：
应用上报是代码行为，一个 bug 可能上报一堆垃圾码，而权限码一旦分给角色，
清理很麻烦。

## 常见问题

### 登录后每个页面都被弹回登录

按顺序查：

1. IAM 的 `oauth2_registered_client` 里 `guard-web-bff` 的 `redirect_uris`
   是不是 `http://127.0.0.1:9080/bff/callback`
2. 网关的 `IAM_BFF_SECRET` 与 IAM 里登记的密钥是否一致（不一致会得到 `invalid_client`）
3. 浏览器里 IAM 的会话是不是还在（`IAM_SESSION`）——退出时清两处，见下

### 退出后刷新又进去了

退出要清**两处**会话：网关的 `GUARD_SESSION` 与 IAM 的 `IAM_SESSION`。
只清一处的话，另一处会让下一次登录**静默成功**——看起来像"退不出去"。

前端 `logout()` 会先 POST `/iam/auth/logout` 再 POST `/bff/logout`。
IAM 那个请求需要 `IAM-XSRF-TOKEN`，缺了会 403 但不会拦后续步骤。

### 每个 API 都是 401，但 `/bff/me` 说已登录

令牌没注入。按顺序查：

1. 网关 `TokenRelayFilter` 是否拿到 `OAuth2AuthenticationToken`（未登录时不注入，是正确的）
2. `/bff/me` 里的 `tokenReady` 是不是 `false`——是的话会话里没有 authorized client，
   多半是授权码流程没跑完就被跳回
3. service 的 `IAM_BASE_URL` 能否访问，内省失败一律拒绝（fail-closed）

### 登录成功但每个接口都 403

权限码没生效。按顺序查：

1. IAM 管理台「权限审核」里有没有待确认的 `guard.*` 码
2. 当前用户的角色上有没有这些码
3. 等 30 秒（内省缓存）或清 Redis 的 `iam:tok:*`

### `BodyInserter` 找不到 / `reactiveOpaqueTokenIntrospector` 创建失败

service 是纯 WebMVC，但 Boot 4 的 reactive OAuth2 自动配置被触发了。两个原因，
都已在代码里处理：

1. `application.yml` 里**不要**配 `spring.security.oauth2.resourceserver.opaquetoken`
2. `IamClientConfig` 返回**具体类型** `IamIntrospector` 而不是接口

### 改完数据源配置不生效

`DatasourceRegistry` 的池一旦建立就不随配置重建。管理面的更新路径
**必须调 `evict`**——这一条已在 `DatasourceService.update()` 里做了，
自己加新的写入路径时要记得。

### 启动日志说"未配置权限上报客户端"

缺 `IAM_RESOURCE_SECRET`。本地只想跑业务接口时这是正常的，不影响登录与判定，
只是 IAM 的权限树里看不到本平台的新码。

### 9080 / 9081 端口被占

```bash
lsof -i:9080 -i:9081
```

改 `SERVICE_PORT` 时同步改网关的 `SERVICE_BASE_URL`。
