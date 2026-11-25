-- =====================================================================
-- 在 iam-platform 上为本平台登记应用与客户端 scope
--
-- **本脚本操作的是 IAM 的库（默认 chatdata_iam），不是 guarddata_ask。**
-- 身份归 iam-platform，本仓库只留一份"怎么接"的说明性 SQL，免得
-- 接入步骤散落在聊天记录里。
--
-- 执行顺序：
--   1) iam-platform 的 sql/01-schema.sql … sql/19-app-nav.sql 全部跑完
--   2) 本脚本
--
-- 为什么不全靠 IAM 管理台点：「应用」页会建客户端并给一次明文密钥，
-- 那条路更推荐。本脚本是给**无法访问管理台**的部署准备的
-- （比如 CI 里的一次性环境），并且**不写任何明文密钥**。
-- =====================================================================

-- ── 1) 登记应用 ──
-- app_code 是权限码前缀，创建后不可改。用 INSERT IGNORE 让它可重复执行。
INSERT IGNORE INTO `iam_app`
  (`app_code`, `name`, `description`, `app_type`, `client_id`, `enabled`)
VALUES
  ('guard', '数据质量', '自动发现数据异常、确定性归因、模型只做措辞',
   'WEB_APP', 'guard-web-bff', 1);

-- ── 2) 客户端 scope ──
-- 两个客户端都要有本平台的业务 scope：
--   guard.read  —— 看事件、看基线（只读）
--   guard.write —— 改数据源、改检查、确认事件
--
-- **不用 ask.* 的 scope**：scope 表达的是"这张令牌能调哪个应用的接口"，
-- 两个应用共用一套 scope 会让一份令牌两边都能用——那正是资源服务器
-- 不该接受的东西。
--
-- 客户端本身（密钥）由 IAM 的 seedClients 或管理台创建，这里只补 scope。
-- 用 CONCAT 而不是覆盖：漏写别的 scope 会让别的功能 401
UPDATE `oauth2_registered_client`
SET `scopes` = CONCAT(
      `scopes`,
      IF(FIND_IN_SET('guard.read', `scopes`), '', ',guard.read'),
      IF(FIND_IN_SET('guard.write', `scopes`), '', ',guard.write'))
WHERE `client_id` IN ('guard-web-bff', 'guard-resource-server');

-- ── 3) 服务客户端的上报 scope ──
-- 权限上报只需要写自己的清单，**不给 iam.principal**
-- （那个能读全量用户目录——用不上的权限是负债）
UPDATE `oauth2_registered_client`
SET `scopes` = CONCAT(
      `scopes`,
      IF(FIND_IN_SET('iam.permission.report', `scopes`), '', ',iam.permission.report'))
WHERE `client_id` = 'guard-resource-server';

-- ── 4) 给内置超管所在角色挂上本平台的权限 ──
-- 首次上报的码进「待审核」，管理员在 IAM 管理台确认后才会出现在
-- 角色配置界面。这里**不预设**任何角色拥有哪些 guard.* 权限——
-- 那是部署方的决定，不是本脚本的。
--
-- 核对：两个客户端应有的 scope
SELECT `client_id`, `scopes`
FROM `oauth2_registered_client`
WHERE `client_id` IN ('guard-web-bff', 'guard-resource-server');

-- 核对：应用已登记
SELECT `app_code`, `name`, `app_type`, `client_id`, `enabled`
FROM `iam_app` WHERE `app_code` = 'guard';
