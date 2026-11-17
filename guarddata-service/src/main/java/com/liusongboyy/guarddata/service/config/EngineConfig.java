package com.liusongboyy.guarddata.service.config;

import com.liusongboyy.guarddata.engine.datasource.DatasourceConfigSource;
import com.liusongboyy.guarddata.engine.datasource.EsMetaReader;
import com.liusongboyy.guarddata.engine.datasource.EsSqlExecutor;
import com.liusongboyy.guarddata.engine.datasource.RoutingExecutor;
import com.liusongboyy.guarddata.engine.datasource.dialect.ElasticsearchDialect;
import com.liusongboyy.guarddata.engine.datasource.DatasourceRegistry;
import com.liusongboyy.guarddata.engine.datasource.MetaReader;
import com.liusongboyy.guarddata.engine.datasource.PasswordCipher;
import com.liusongboyy.guarddata.engine.datasource.SqlExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.liusongboyy.guarddata.service.datasource.DatasourceMapper;

/**
 * engine 组件的 Bean 装配。
 *
 * <h2>{@link PasswordCipher} 不惰性，且缺密钥就启动失败</h2>
 *
 * <p>它和数据源层那些"用到才建"的 Bean 不同：一个用默认密钥加密的密码库
 * 等于没有加密，而"等用到才发现没配密钥"意味着此时库里可能已经有一批
 * 用错误密钥加密的数据。宁可启动就失败。
 *
 * <h2>其余组件是普通单例</h2>
 *
 * <p>{@link DatasourceRegistry} 自己管连接池的生命周期（懒建、按 id 缓存、
 * 关闭时释放），所以它是单例；{@link SqlExecutor} 与 {@link MetaReader}
 * 都无状态。
 */
@Configuration
public class EngineConfig {

    /**
     * @param secret 数据源密码加密密钥。**没有默认值**——见类注释
     */
    @Bean
    public PasswordCipher enginePasswordCipher(
            @Value("${guarddata.engine.datasource.secret:}") String secret) {
        return new PasswordCipher(secret);
    }

    @Bean(destroyMethod = "close")
    public DatasourceRegistry engineDatasourceRegistry(DatasourceConfigSource config,
                                                       PasswordCipher enginePasswordCipher) {
        return new DatasourceRegistry(config, enginePasswordCipher);
    }

    /** 纯 JDBC 执行器。MySQL / PG / Doris / StarRocks 走它。 */
    @Bean
    public SqlExecutor engineSqlExecutor(DatasourceRegistry registry) {
        return new SqlExecutor(registry);
    }

    /**
     * ES 的 HTTP 执行器。**它不是 JDBC。**
     *
     * <p>ES 的 SQL 是 x-pack 插件提供的 HTTP 接口
     * （{@code POST /_xpack/sql?format=json}），而它的 JDBC 驱动在
     * 6.8.6 上拿不到（官方要求驱动与集群完全同版本，而 Maven Central
     * 从 6.8.11 才开始有）。所以走 HTTP。
     *
     * <p>连接信息从 {@code gd_datasource} 读：{@code url} 是集群地址
     * （如 {@code http://es:9200}），{@code username}/{@code password}
     * 用 Basic 认证。
     */
    @Bean
    public EsSqlExecutor engineEsSqlExecutor(DatasourceMapper mapper,
                                             PasswordCipher enginePasswordCipher,
                                             @Value("${guarddata.check.timeout-seconds:120}")
                                             int timeoutSeconds) {
        return new EsSqlExecutor(datasourceId -> {
            var def = mapper.selectById(datasourceId);
            if (def == null || !def.enabled()) {
                throw new org.springframework.dao.DataAccessResourceFailureException(
                        "数据源 id=" + datasourceId + " 不存在或未启用");
            }
            String enc = mapper.selectPasswordEnc(datasourceId);
            String password = enc == null ? null : enginePasswordCipher.decrypt(enc);
            return new EsSqlExecutor.EsConnection(
                    normalizeEsUrl(def.url()), def.username(), password);
        }, timeoutSeconds, 1000);
    }

    /**
     * 按 {@code db_type} 分派。
     *
     * <p>调用方（检查执行、归因、画像）只写 {@code executor.execute(id, sql)}，
     * 不必知道数据源是 MySQL 还是 ES。分派集中在这一处——
     * 散在各调用点的后果是"某个功能在 ES 上莫名失败"。
     */
    @Bean
    public RoutingExecutor engineQueryExecutor(SqlExecutor jdbc, EsSqlExecutor es,
                                               DatasourceMapper mapper) {
        return new RoutingExecutor(jdbc, es, id -> {
            var def = mapper.selectById(Long.parseLong(id));
            return def == null ? null : def.dbType();
        });
    }

    /**
     * ES 的 URL 规范化。
     *
     * <p>数据源表单里的 url 可能被填成 JDBC 形式的
     * {@code jdbc:es://host:9200} 或裸的 {@code host:9200}，
     * 而 {@link EsSqlExecutor} 需要的是 {@code http://host:9200}。
     */
    static String normalizeEsUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("ES 数据源的地址不能为空");
        }
        String url = raw.trim();
        if (url.startsWith("jdbc:es://http://") || url.startsWith("jdbc:es://https://")) {
            return url.substring("jdbc:es://".length());
        }
        if (url.startsWith("jdbc:es://")) {
            return "http://" + url.substring("jdbc:es://".length());
        }
        if (url.startsWith("http://") || url.startsWith("https://")) {
            return url;
        }
        return "http://" + url;
    }

    @Bean
    public MetaReader engineMetaReader(DatasourceRegistry registry) {
        return new MetaReader(registry);
    }

    /**
     * ES 的元数据读取器。
     *
     * <p>它不能复用 {@link MetaReader}——后者依赖 JDBC 的
     * {@code DatabaseMetaData}，而 ES 不提供（即使有驱动也不完整）。
     * ES 走自己的 {@code SHOW TABLES} / {@code DESCRIBE}。
     *
     * <p>注意它用的方言固定是 ES 的：元数据查询里的标识符引用
     * 必须用 ES 的规则（双引号），不能借调用方的数据源方言。
     */
    @Bean
    public EsMetaReader engineEsMetaReader(RoutingExecutor executor) {
        return new EsMetaReader(executor, new ElasticsearchDialect());
    }
}
