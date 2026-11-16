package com.liusongboyy.guarddata.engine.datasource;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按数据源 id 取连接池。
 *
 * <h2>每个数据源一个池，懒建 + 缓存</h2>
 *
 * <p>不用 DriverManager 每次新建连接：检测是定时批处理，一次检查可能要发几条 SQL，
 * 连接建立的开销（TCP + 认证）会直接体现在整轮检查的耗时上。
 *
 * <p>池按数据源隔离而不是共用一个：不同库的驱动、时区、字符集都可能不同，
 * 混用会让某一种库的参数污染到其它库。
 *
 * <h2>密码只在此处解密，用完即弃</h2>
 *
 * <p>池建好之后密码就不再需要——{@link HikariDataSource} 自己持有它。
 * 这个类不缓存明文密码。
 *
 * <h2>池一旦建立就不会随配置变更重建</h2>
 *
 * <p>改了数据源密码需要重启，或者调用 {@link #evict}。
 * <strong>管理面的"改配置"路径必须调 {@link #evict}</strong>——
 * 这一条是踩过的坑：evict 写了却从没被调用，症状是"改完密码不生效，
 * 重启才好"，而排查时第一反应总是去查网络和权限。
 */
public class DatasourceRegistry implements DatasourceResolver, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(DatasourceRegistry.class);

    /**
     * 池的默认上限。
     *
     * <p>比问数版（5）大：检测是后台批量任务，一轮可能同时跑几个检查。
     * 但不能太大——数据质量平台的连接是**额外**占用的，业务库的池属于业务应用。
     * 8 是"能并发、但不会把库连满"的经验值，且可通过构造器覆盖。
     */
    private static final int DEFAULT_MAX_POOL_SIZE = 8;

    private final DatasourceConfigSource config;
    private final PasswordCipher cipher;
    private final int maxPoolSize;

    /** datasourceId → 池。 */
    private final Map<Long, HikariDataSource> pools = new ConcurrentHashMap<>();

    public DatasourceRegistry(DatasourceConfigSource config, PasswordCipher cipher) {
        this(config, cipher, DEFAULT_MAX_POOL_SIZE);
    }

    public DatasourceRegistry(DatasourceConfigSource config, PasswordCipher cipher, int maxPoolSize) {
        this.config = config;
        this.cipher = cipher;
        this.maxPoolSize = maxPoolSize;
    }

    /**
     * 取某个数据源的连接池。
     *
     * @throws DatasourceUnavailableException 数据源不存在、未启用、或连接池建不起来
     */
    @Override
    public DataSource resolve(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            throw new DatasourceUnavailableException("未指定数据源");
        }
        long id;
        try {
            id = Long.parseLong(datasourceId.trim());
        } catch (NumberFormatException e) {
            throw new DatasourceUnavailableException("数据源 id 非法：" + datasourceId);
        }
        return resolve(id);
    }

    public DataSource resolve(long datasourceId) {
        return pools.computeIfAbsent(datasourceId, this::createPool);
    }

    private HikariDataSource createPool(long id) {
        DatasourceDef def = config.enabledDatasources().stream()
                .filter(d -> d.id() == id)
                .findFirst()
                .orElseThrow(() -> new DatasourceUnavailableException(
                        "数据源 id=" + id + " 不存在或未启用"));

        // 密码单独取、单独解密，用完即弃——不放进 DatasourceDef，也就不会跟着它到处走
        String encrypted = config.encryptedPassword(id);
        String password = encrypted == null ? null : cipher.decrypt(encrypted);

        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(def.url());
        cfg.setUsername(def.username());
        cfg.setPassword(password);
        if (def.driverClass() != null && !def.driverClass().isBlank()) {
            cfg.setDriverClassName(def.driverClass());
        }
        cfg.setMaximumPoolSize(maxPoolSize);
        cfg.setPoolName("gd-ds-" + id);
        // 连接建立超时短一点：检查是后台任务，卡住比快速失败更糟——
        // 卡住的检查会占住调度槽位，让后面的检查全部排队
        cfg.setConnectionTimeout(10_000);
        cfg.setInitializationFailTimeout(-1);   // 建池时不试连，首次查询才连

        try {
            HikariDataSource ds = new HikariDataSource(cfg);
            log.info("已为数据源 {}（{}）建立连接池", def.name(), def.dbType());
            return ds;
        } catch (Exception e) {
            throw new DatasourceUnavailableException(
                    "数据源「" + def.name() + "」的连接池建立失败：" + e.getMessage(), e);
        }
    }

    /**
     * 丢弃某个数据源的池。
     *
     * <p><strong>管理面改配置后必须调它。</strong>池里缓存的是旧的连接串与密码，
     * 不丢弃的话"改完不生效"，而症状（连接失败或仍连旧库）不会指向这里。
     */
    public void evict(long datasourceId) {
        HikariDataSource ds = pools.remove(datasourceId);
        if (ds != null) {
            ds.close();
            log.info("已关闭数据源 {} 的连接池", datasourceId);
        }
    }

    /** 应用关闭时释放所有池。不释放会让进程无法正常退出。 */
    @Override
    public void close() {
        pools.forEach((id, ds) -> {
            try {
                ds.close();
            } catch (Exception e) {
                log.warn("关闭数据源 {} 的连接池时出错", id, e);
            }
        });
        pools.clear();
    }

    /** 当前已建立的池数量。供运维与测试观察。 */
    public int poolCount() {
        return pools.size();
    }
}
