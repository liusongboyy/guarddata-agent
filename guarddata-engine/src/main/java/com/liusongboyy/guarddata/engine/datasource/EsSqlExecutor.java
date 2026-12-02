package com.liusongboyy.guarddata.engine.datasource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 用 Elasticsearch 的 SQL HTTP 接口执行查询。
 *
 * <h2>为什么不用 JDBC</h2>
 *
 * <p>ES 的 SQL JDBC 驱动版本必须与集群**完全一致**（官方文档明写），
 * 而 {@code x-pack-sql-jdbc} 在 Maven Central 上从 6.8.11 才开始有，
 * 6.8.6 拿不到。SQL 插件本身提供的 HTTP 接口则一直存在：
 *
 * <pre>
 * POST /_xpack/sql?format=json
 * {"query": "SELECT COUNT(*) FROM orders"}
 * → {"columns":[{"name":"COUNT(*)","type":"long"}],"rows":[[2]]}
 * </pre>
 *
 * <h2>ES 6.8 的限制，以及我们对它的应对</h2>
 *
 * <table>
 *   <tr><th>限制</th><th>影响</th></tr>
 *   <tr><td>不支持 JOIN</td><td>本项目渲染的 SQL 全是单表聚合，不受影响</td></tr>
 *   <tr><td>不支持带聚合的子查询</td><td>同上 —— 我们不做嵌套</td></tr>
 *   <tr><td>{@code GROUP BY} 的结果排序受 composite 聚合限制</td>
 *       <td>归因的维度查询会按维度排序，需要带 LIMIT</td></tr>
 *   <tr><td>6.8 <b>不支持任何 timeout 参数</b></td>
 *       <td>body 与 URL 都会被 400 拒绝。只能靠客户端超时 —— 而那是
 *           "我们不等了"，ES 那边的查询会继续跑完</td></tr>
 * </table>
 *
 * <h2>没有事务、没有连接池</h2>
 *
 * <p>ES 是 HTTP 接口，每个查询一次请求。用 {@link HttpClient} 的连接复用
 * 就够了——不需要 HikariCP，也不需要"归还连接"。所以这个类
 * **不在 {@code DatasourceRegistry} 里**，它自己管 HTTP 客户端。
 */
public class EsSqlExecutor implements QueryExecutor {

    private static final Logger log = LoggerFactory.getLogger(EsSqlExecutor.class);

    /** ES 6.8 的 SQL 端点。7.x 起改为 {@code /_sql}，这里只支持 6.x 与 6.8。 */
    private static final String SQL_PATH_68 = "/_xpack/sql";

    private final EsConnectionSource connections;
    private final HttpClient http;
    private final int timeoutSeconds;
    private final int maxRows;

    /**
     * 每个数据源一个 HttpClient。
     *
     * <p>按数据源隔离而不是共用一个：不同集群的 TLS 配置、
     * 证书校验、超时可能不同。共用会让某一种配置污染另一种。
     */
    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();

    public EsSqlExecutor(EsConnectionSource connections, int timeoutSeconds, int maxRows) {
        this.connections = connections;
        this.timeoutSeconds = timeoutSeconds;
        this.maxRows = maxRows;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public SqlExecutor.Execution execute(String datasourceId, RenderedSql sql) {
        long id = parseId(datasourceId);
        EsConnection conn = connections.byId(id);

        // 纵深防御：渲染器本该只产出 SELECT，但这里是第二道。
        // 与 SqlExecutor 同一个判据——ES 的 SQL 也只支持只读，
        // 而它报"解析失败"的样子与本产品的错因相距很远
        String rejection = rejectUnsafe(sql.sql());
        if (rejection != null) {
            log.error("拒绝执行非只读 SQL（渲染器缺陷）：{}", sql.sql());
            throw new SqlExecutor.SqlExecutionException(rejection);
        }

        long t0 = System.currentTimeMillis();
        try {
            // **HTTP 接口没有参数绑定，必须把参数内联成字面量。**
            //
            // RenderedSql 的参数是为 JDBC 的 PreparedStatement 准备的（? + setObject）。
            // 而 ES 的 SQL 接口只接受一条完整的字符串 SQL——传 ? 会得到
            // {@code Not enough actual parameters 0}，那个报错完全不指向真实原因。
            //
            // 用 displaySql() 内联：它本来是为审计准备的（把参数填进占位符），
            // 而这里恰好是它的第二个正当用途。**注入风险由 RenderedSql 本身控制**：
            // 参数都是我们渲染时生成的（日期、int），不是用户输入。
            String result = post(conn, sql.displaySql());
            QueryResult qr = toQueryResult(result);
            long duration = System.currentTimeMillis() - t0;
            boolean truncated = qr.rowCount() >= maxRows;
            if (truncated) {
                log.warn("ES 查询结果达到行数上限 {}，可能被截断", maxRows);
            }
            return new SqlExecutor.Execution(qr, duration, truncated);
        } catch (SqlExecutor.SqlExecutionException e) {
            throw e;
        } catch (Exception e) {
            throw new SqlExecutor.SqlExecutionException(
                    "ES 查询失败：" + e.getMessage(), e);
        }
    }

    /**
     * 调 SQL 接口。
     *
     * <p>{@code format=json} 是必须的：不加时 ES 按请求的 Accept 头决定格式，
     * 而 curl 默认会拿到 txt——那个格式是给人看的表格，程序解析起来
     * 要自己切列宽，且空值表示不一致。
     */
    private String post(EsConnection conn, String query) throws Exception {
        // 手拼 JSON：形状固定（两个字符串字段），引 Jackson 会让 engine 的
        // 依赖面从"JDBC + 连接池"变成"再加一个 JSON 库"——而这个模块
        // 刻意只依赖 JDBC（见 pom 的 description）
        //
        // **body 里不能带 timeout。** ES 6.8 的 SQL 请求体只认 query 与
        // fetch_size，多一个字段直接 400：
        //   unknown field [timeout], parser not found
        // （实测；7.x 才加。URL 上的 ?timeout= 同样被拒。）
        // 所以超时只能靠下面的 HttpRequest.timeout —— 客户端不等了，
        // ES 那边的查询会继续跑完。这是 6.8 的限制，无法规避。
        String body = "{\"query\":" + quote(query) + "}";

        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(conn.baseUrl() + SQL_PATH_68 + "?format=json"))
                .timeout(Duration.ofSeconds(timeoutSeconds + 5L))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));

        if (conn.username() != null && !conn.username().isBlank()) {
            String basic = Base64.getEncoder().encodeToString(
                    (conn.username() + ":" + (conn.password() == null ? "" : conn.password()))
                            .getBytes(StandardCharsets.UTF_8));
            req.header("Authorization", "Basic " + basic);
        }

        HttpResponse<String> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofString());

        if (resp.statusCode() != 200) {
            // ES 的错误在 body 的 error.reason 里，比 HTTP 状态码具体得多：
            // 400 可能是语法错、字段不存在、或者索引不存在，三者排查方向完全不同
            String reason = extractError(resp.body());
            // **把失败的 SQL 记下来。**
            // 只报"ES 返回 HTTP 400"时，排查要从"哪个字段写错了"倒推，
            // 而 ES 的 reason 常常被换行截断（它把多个 problem 用 \n 连起来）。
            // 有了这行，能直接对比"发出去的 SQL"与"ES 说的是哪一段"。
            log.warn("ES 查询失败（HTTP {}）：{}\nSQL: {}", resp.statusCode(), reason, query);
            throw new SqlExecutor.SqlExecutionException(
                    "ES 返回 HTTP %d：%s".formatted(resp.statusCode(), reason));
        }
        return resp.body();
    }

    /**
     * 从 ES 的错误响应里取可读原因。
     *
     * <p>不引 JSON 库，用字符串定位 —— ES 的错误形状固定为
     * {@code {"error":{"reason":"...","root_cause":[{"reason":"..."}]}}}
     * 或 {@code {"error":"..."}}。取不到时退回原始 body，
     * 至少让人看到 ES 说了什么。
     */
    private static String extractError(String body) {
        String reason = fieldValue(body, "reason");
        if (reason != null && !reason.isBlank()) {
            return reason;
        }
        // 有的错误里 error 直接是字符串
        String direct = fieldValue(body, "error");
        return direct != null ? direct : body;
    }

    /** 从 JSON 文本里取某个字符串字段的值。找不到返回 null。 */
    private static String fieldValue(String json, String field) {
        String key = "\"" + field + "\":\"";
        int i = json.indexOf(key);
        if (i < 0) {
            return null;
        }
        int from = i + key.length();
        StringBuilder sb = new StringBuilder();
        for (int j = from; j < json.length(); j++) {
            char c = json.charAt(j);
            if (c == '\\' && j + 1 < json.length()) {
                // 处理 \" \\ \n 三个常见的转义
                char next = json.charAt(++j);
                sb.append(switch (next) {
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    case '"' -> '"';
                    case '\\' -> '\\';
                    default -> next;
                });
                continue;
            }
            if (c == '"') {
                return sb.toString();
            }
            sb.append(c);
        }
        return null;
    }

    /**
     * ES 的 JSON 响应 → {@link QueryResult}。
     *
     * <p>形状固定：{@code {"columns":[{"name":..,"type":..}], "rows":[[..]]}}
     *
     * <p>**列类型丢弃**：与 {@code QueryResult} 的设计一致——
     * 消费方要的是"列名 + 值"，带类型会诱使调用方按类型分支。
     */
    private static QueryResult toQueryResult(String body) {
        List<String> names = new ArrayList<>();
        // columns 段里的每个 "name":"..." 就是列名，顺序即结果顺序
        int colsStart = body.indexOf("\"columns\"");
        int colsEnd = body.indexOf("\"rows\"");
        if (colsStart >= 0 && colsEnd > colsStart) {
            String cols = body.substring(colsStart, colsEnd);
            int i = 0;
            while ((i = cols.indexOf("\"name\":\"", i)) >= 0) {
                int from = i + "\"name\":\"".length();
                int to = findStringEnd(cols, from);
                if (to < 0) {
                    break;
                }
                names.add(unescape(cols.substring(from, to)));
                i = to + 1;
            }
        }

        List<List<Object>> values = new ArrayList<>();
        int rowsStart = colsEnd >= 0 ? colsEnd : body.indexOf("\"rows\"");
        if (rowsStart >= 0) {
            int bracket = body.indexOf('[', body.indexOf(':', rowsStart));
            if (bracket >= 0) {
                parseRows(body, bracket, values);
            }
        }
        return new QueryResult(names, values);
    }

    /** 解析 rows 数组：{@code [[1,"a"],[2,null]]}。 */
    private static void parseRows(String s, int start, List<List<Object>> out) {
        int i = start + 1; // 跳过外层 '['
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ']') {
                return;
            }
            if (c == '[') {
                List<Object> row = new ArrayList<>();
                i = parseRow(s, i + 1, row);
                out.add(row);
                continue;
            }
            i++;
        }
    }

    /** 解析一行：返回行结束后的位置。 */
    private static int parseRow(String s, int i, List<Object> row) {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ']') {
                return i + 1;
            }
            if (c == ',') {
                i++;
                continue;
            }
            if (c == '"') {
                int to = findStringEnd(s, i + 1);
                if (to < 0) {
                    return s.length();
                }
                row.add(unescape(s.substring(i + 1, to)));
                i = to + 1;
                continue;
            }
            // 数字 / true / false / null
            int to = i;
            while (to < s.length() && ",]".indexOf(s.charAt(to)) < 0) {
                to++;
            }
            String token = s.substring(i, to).trim();
            row.add(scalar(token));
            i = to;
        }
        return i;
    }

    private static Object scalar(String token) {
        if (token.isEmpty() || "null".equals(token)) {
            return null;
        }
        if ("true".equals(token)) {
            return Boolean.TRUE;
        }
        if ("false".equals(token)) {
            return Boolean.FALSE;
        }
        try {
            if (token.indexOf('.') < 0 && token.indexOf('e') < 0 && token.indexOf('E') < 0) {
                return Long.parseLong(token);
            }
            return Double.parseDouble(token);
        } catch (NumberFormatException e) {
            // 不是数字也不是 null：原样返回字符串（ES 有时把日期当字符串）
            return token;
        }
    }

    /** 找字符串的结束位置（跳过转义）。 */
    private static int findStringEnd(String s, int from) {
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '"') {
                return i;
            }
        }
        return -1;
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(++i);
                sb.append(switch (next) {
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    case '"' -> '"';
                    case '\\' -> '\\';
                    default -> next;
                });
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** JSON 字符串字面量。 */
    private static String quote(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    /**
     * 元数据查询：{@code SHOW TABLES} / {@code DESCRIBE <index>}。
     *
     * <p>不走 {@link #execute} 的 SELECT 前缀校验（那条第是给业务查询的），
     * 但这里仍只允许 SHOW / DESCRIBE 两种前缀——元数据读取器只会构造这两种，
     * 而收紧白名单的成本是零。
     */
    @Override
    public SqlExecutor.Execution executeMetadata(String datasourceId, String statement) {
        String trimmed = statement == null ? "" : statement.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("show ") && !lower.startsWith("describe ")
                && !lower.startsWith("desc ")) {
            throw new SqlExecutor.SqlExecutionException(
                    "ES 元数据查询只允许 SHOW / DESCRIBE：" + statement);
        }

        long id = parseId(datasourceId);
        EsConnection conn = connections.byId(id);
        long t0 = System.currentTimeMillis();
        try {
            String result = post(conn, trimmed);
            return new SqlExecutor.Execution(toQueryResult(result),
                    System.currentTimeMillis() - t0, false);
        } catch (SqlExecutor.SqlExecutionException e) {
            throw e;
        } catch (Exception e) {
            throw new SqlExecutor.SqlExecutionException(
                    "ES 元数据查询失败：" + e.getMessage(), e);
        }
    }

    /** 与 {@code SqlExecutor.rejectUnsafe} 同一判据。 */
    static String rejectUnsafe(String sql) {
        if (sql == null || sql.isBlank()) {
            return "拒绝执行：SQL 为空";
        }
        String normalized = sql.trim().toLowerCase(Locale.ROOT);
        if (!normalized.startsWith("select") && !normalized.startsWith("with")) {
            return "拒绝执行：只允许 SELECT / WITH 开头的只读查询";
        }
        if (normalized.replaceAll(";\\s*$", "").contains(";")) {
            return "拒绝执行：不允许多语句";
        }
        return null;
    }

    private static long parseId(String datasourceId) {
        try {
            return Long.parseLong(datasourceId.trim());
        } catch (RuntimeException e) {
            throw new SqlExecutor.SqlExecutionException("数据源 id 非法：" + datasourceId);
        }
    }

    /**
     * 一个 ES 数据源的连接信息。
     *
     * @param baseUrl  如 {@code http://es-host:9200}
     * @param username 可为 null（未开安全插件时）
     * @param password 可为 null
     */
    public record EsConnection(String baseUrl, String username, String password) {
    }

    /** 读 ES 连接信息。由 service 层实现（它知道数据源配置从哪来）。 */
    public interface EsConnectionSource {
        /**
         * @throws RuntimeException 数据源不存在或未启用
         */
        EsConnection byId(long datasourceId);
    }
}
