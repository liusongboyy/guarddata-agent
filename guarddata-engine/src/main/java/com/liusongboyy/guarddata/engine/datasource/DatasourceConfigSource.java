package com.liusongboyy.guarddata.engine.datasource;

import java.util.List;

/**
 * 数据源配置的来源。
 *
 * <h2>为什么是一个接口，而不是直接注入 Mapper</h2>
 *
 * <p>engine 模块**不带 MyBatis**（见模块 description）。它需要的只有两样东西：
 * "有哪些启用的数据源"和"某个数据源的加密密码"。把这两件事抽象成接口，
 * 带来三个具体好处：
 *
 * <ul>
 *   <li>engine 的单测与 CLI 可以传一个内存实现，不碰数据库</li>
 *   <li>engine 的依赖面只有 JDBC + 连接池，编译快、启动快</li>
 *   <li>将来若要支持"数据源配置来自别处"（如配置中心），只换实现</li>
 * </ul>
 *
 * <p><strong>密码单独取。</strong>不放进 {@link DatasourceDef}——
 * 那个对象会被列表展示、缓存、写日志，密码进去就等于到处都在。
 */
public interface DatasourceConfigSource {

    /** 全部启用的数据源。**不含密码。** */
    List<DatasourceDef> enabledDatasources();

    /**
     * 某个数据源的**加密**密码。没有密码或数据源不存在时返回 {@code null}。
     *
     * <p>返回的是密文，解密由 {@link PasswordCipher} 做——
     * 让加密与解密都在同一个门里，密钥才不会散落。
     */
    String encryptedPassword(long datasourceId);
}
