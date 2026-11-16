package com.liusongboyy.guarddata.engine.datasource;

import javax.sql.DataSource;

/**
 * 按数据源 id 取连接池。
 *
 * <p>抽成接口而不是直接用 {@code DatasourceRegistry}：engine 的单测与 CLI
 * （阈值校准、历史回放）需要一个"不发真查询"的实现，而那不该通过继承
 * 一个带 HikariCP 的类来做。
 *
 * <p>实现方必须保证：**同一个 id 多次调用返回同一个池**。否则每次 check
 * 都新建一个池，几分钟就把数据库连接数打满。
 */
public interface DatasourceResolver {

    /**
     * @throws DatasourceUnavailableException 数据源不存在、未启用、或连接池建不起来
     */
    DataSource resolve(String datasourceId);

    /** 数据源不可用。调用方应转成用户可读的错误，不要暴露连接串等内部信息。 */
    class DatasourceUnavailableException extends RuntimeException {
        public DatasourceUnavailableException(String message) {
            super(message);
        }

        public DatasourceUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
