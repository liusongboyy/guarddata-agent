package com.liusongboyy.guarddata.engine.datasource;

/**
 * 规范化 Elasticsearch 的连接地址。
 *
 * <h2>为什么需要它</h2>
 *
 * <p>管理员在数据源表单里填的地址可能是几种形态，而
 * {@link EsSqlExecutor} 只认 {@code http(s)://host:port}：
 *
 * <ul>
 *   <li>{@code http://es-host:9200} —— 正确</li>
 *   <li>{@code https://es-host:9200} —— 正确</li>
 *   <li>{@code jdbc:es://es-host:9200} —— 照 ES 的 JDBC URL 惯例填的</li>
 *   <li>{@code jdbc:es://http://es-host:9200} —— JDBC 文档里的完整形式</li>
 *   <li>{@code es-host:9200} —— 只填了主机</li>
 * </ul>
 *
 * <p>不规范化的话，报错会是"不支持的协议"或"URI 解析失败"，
 * 而真实原因是"地址格式不对"——管理员很难从前者推出后者。
 */
public final class EsUrl {

    private EsUrl() {
    }

    /**
     * @throws IllegalArgumentException 地址为空
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("ES 数据源的地址不能为空");
        }
        String url = raw.trim();
        // 去掉 JDBC 前缀；带协议时保留协议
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
}
