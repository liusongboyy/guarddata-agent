# 本地启动

## 前提

- Java 21
- Maven 3.9+
- Docker（起 MySQL 与 Redis）

## 1. 起依赖

```bash
docker compose up -d
```

默认端口避开本机常见的 3306/6379，也避开 chatdata-agent 用的 13306/16379：
**MySQL 13307、Redis 16380**。

## 2. 建库

```bash
# 必须带 -P 13307。裸 mysql 会连本机 3306 上的 MySQL，
# 表建在了另一个实例里，服务起来报"表不存在"
MYSQL="mysql -h127.0.0.1 -P13307 -uroot -p"

$MYSQL -e "
CREATE DATABASE guarddata_ask DEFAULT CHARSET utf8mb4;
CREATE DATABASE guarddata_iam DEFAULT CHARSET utf8mb4;"

$MYSQL guarddata_ask < sql/01-ask-datasource-table.sql
$MYSQL guarddata_iam < sql/iam/01-schema.sql
```

**两个脚本都是幂等的**（`CREATE TABLE IF NOT EXISTS`），可以重复执行。

## 3. 配置

```bash
cp .env.example .env    # 填入真实值
set -a; . ./.env; set +a
```

密钥必须自己生成，**没有默认值**：

```bash
openssl rand -base64 32     # 分别用于下面四项
```

| 变量 | 用途 | 缺了会怎样 |
|---|---|---|
| `GUARD_ENGINE_DS_SECRET` | 数据源密码加解密 | service 启动失败 |
| `IAM_BFF_SECRET` | 网关作为 OAuth 客户端的密钥 | IAM 启动失败 |
| `IAM_RESOURCE_SECRET` | 资源服务器内省用的客户端密钥 | IAM 启动失败 |
| `IAM_BOOTSTRAP_ADMIN_PASSWORD` | 首个管理员密码 | 不建管理员，日志警告 |

## 4. 构建并启动

```bash
mvn -DskipTests package

java -jar guarddata-identity-service/target/*.jar &
java -jar guarddata-service/target/*.jar &
java -jar guarddata-gateway/target/*.jar &
```

打开 <http://127.0.0.1:9080/>（网关），账号是 `IAM_BOOTSTRAP_ADMIN_USERNAME`。

> **端口**：网关 9080、service 9081、IAM 9082。整段 908x 是 guarddata 自用段，
> 与 chatdata-agent（gateway 8082 / ask 8081 / IAM 9000）不重叠，两个项目可以同时起。
> 若仍要改，设 `IAM_PORT=9182` 并同步改 `IAM_ISSUER` 与
> service 的 `IAM_BASE_URL`。**这三处必须一致**，否则令牌校验失败，
> 而报错是"令牌无效"，看不出是 issuer 不匹配。

## 5. 核对启动报告

IAM 启动日志末尾有一段：

```
──────── IAM 启动核对 ────────
租户：t_default
功能权限目录：25 项
超级管理员持有者数：1（必须 >= 1，否则没人能进管理台）
```

**「超级管理员持有者数」为 0 时必须处理**——否则没人能进管理台，
而症状是"登录成功但每个页面都 403"。

## 开发期拿令牌（仅 dev profile）

生产上拿用户令牌只有一条路：浏览器走授权码 + PKCE。那条路用 curl 复现不了，
所以 `dev` profile 下有一个直接发令牌的端点：

```bash
java -jar guarddata-identity-service/target/*.jar --spring.profiles.active=dev &

curl -s -X POST http://127.0.0.1:9082/iam/dev/token \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}'
```

它**在非 dev 环境里根本不存在**（`@Profile("dev")`），不是"配开关关掉了"。

## 常见问题

### 9082 / 9080 / 9081 端口被占

```bash
lsof -i:9082 -i:9080 -i:9081
```

改 `IAM_PORT` + `IAM_ISSUER` + service 的 `IAM_BASE_URL` 三处。

### `BodyInserter` 找不到 / `reactiveOpaqueTokenIntrospector` 创建失败

service 是纯 WebMVC，但 Boot 4 的 reactive OAuth2 自动配置被触发了。
两个原因，都已在代码里处理：

1. `application.yml` 里**不要**配 `spring.security.oauth2.resourceserver.opaquetoken`
2. `IamClientConfig` 返回**具体类型** `IamIntrospector` 而不是接口

### 改完数据源配置不生效

`DatasourceRegistry` 的池一旦建立就不随配置重建。管理面的更新路径
**必须调 `evict`**——这一条已在 `DatasourceService.update()` 里做了，
自己加新的写入路径时要记得。

### 登录成功但每个接口都 403

按顺序查：

1. IAM 启动报告里「超级管理员持有者数」是不是 0
2. `iam_user_role` 里那条授予的 `org_id` 是不是 `NULL`——
   如果是，注意 MySQL 唯一键里 NULL 互不相等，`INSERT IGNORE` 会插重复行
3. 网关、IAM、service 三处的 `IAM_ISSUER` / `IAM_BASE_URL` 是否一致
