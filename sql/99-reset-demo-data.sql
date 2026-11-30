-- 清空演示数据，回到"干净可接入真实表"的状态。
--
-- 为什么需要它：M5 灰度的出口标准是「误报率数据出来」，而误报率是
-- 本项目的一级指标（GLOSSARY）。在造的数据上调出的阈值没有意义——
-- 它度量的是造数脚本，不是真实业务。所以进灰度前必须先清干净，
-- 否则后面所有阈值判断都建立在不存在的分布上。
--
-- **不删的东西**：
--   · gd_datasource 里指向真实可连地址的行（下面用 127.0.0.1 判断）
--   · guarddata_demo 库本身及其业务数据——那是被监控对象，不是本系统的数据
--   · QRTZ_* 表：由服务启动时的 ScheduleReconciler 自动清理孤儿 Job，
--     手工删会绕过 Scheduler API，Quartz 的内存状态与表不一致
--
-- 执行前请备份：
--   mysqldump ... guarddata_ask > backup.sql

START TRANSACTION;

-- 依赖由深到浅。本库没有物理外键，顺序只为让阅读者看懂依赖方向
DELETE FROM gd_attribution;
DELETE FROM gd_feedback;
DELETE FROM gd_anomaly;
DELETE FROM gd_metric_point;
DELETE FROM gd_check_run;
DELETE FROM gd_enum_set_snapshot;
DELETE FROM gd_schema_change;
DELETE FROM gd_incident;
DELETE FROM gd_check;
DELETE FROM gd_table_column;
DELETE FROM gd_table;
DELETE FROM gd_audit_log;

-- 只删占位数据源：指向内网 10.x 之类并不存在的地址。
-- 保留本地真实可连的那些，否则每次都要重新填连接信息
DELETE FROM gd_datasource WHERE url NOT LIKE '%127.0.0.1%';

COMMIT;
