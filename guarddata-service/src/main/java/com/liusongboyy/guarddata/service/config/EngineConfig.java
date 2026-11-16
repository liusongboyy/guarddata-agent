package com.liusongboyy.guarddata.service.config;

import com.liusongboyy.guarddata.engine.datasource.DatasourceConfigSource;
import com.liusongboyy.guarddata.engine.datasource.DatasourceRegistry;
import com.liusongboyy.guarddata.engine.datasource.MetaReader;
import com.liusongboyy.guarddata.engine.datasource.PasswordCipher;
import com.liusongboyy.guarddata.engine.datasource.SqlExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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

    @Bean
    public SqlExecutor engineSqlExecutor(DatasourceRegistry registry) {
        return new SqlExecutor(registry);
    }

    @Bean
    public MetaReader engineMetaReader(DatasourceRegistry registry) {
        return new MetaReader(registry);
    }
}
