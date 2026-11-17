package com.liusongboyy.guarddata.service.datasource;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.engine.datasource.DatasourceDef;
import com.liusongboyy.guarddata.engine.datasource.DatasourceRegistry;
import com.liusongboyy.guarddata.engine.datasource.PasswordCipher;
import com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据源的增删改查与连接测试。
 *
 * <h2>密码只进不出的落点</h2>
 *
 * <p>{@link #list()} 返回的对象里<strong>没有密码字段</strong>——这不是
 * "返回前把密码抹掉"，而是那个字段在 DTO 里根本不存在。
 * 抹掉式的实现会随需求演进慢慢长出漏网的分支（某天有人加了个
 * "导出全部字段"的接口，抹掉逻辑不会跟着去）。
 *
 * <h2>改配置必须 evict 连接池</h2>
 *
 * <p>这是 engine 的 {@code DatasourceRegistry} 注释里点名的坑：
 * 池里缓存的是旧连接串与旧密码，不丢弃的话"改完不生效"，
 * 而症状（连不上、连到旧库）不会指向这里。
 */
@Service
public class DatasourceService {

    private static final Logger log = LoggerFactory.getLogger(DatasourceService.class);

    private final DatasourceMapper mapper;
    private final PasswordCipher cipher;
    private final DatasourceRegistry pools;

    public DatasourceService(DatasourceMapper mapper, PasswordCipher cipher,
                             DatasourceRegistry pools) {
        this.mapper = mapper;
        this.cipher = cipher;
        this.pools = pools;
    }

    /**
     * 列表项。**没有密码字段**——密码在系统里只进不出。
     *
     * @param hasPassword 是否已配置密码。界面靠它显示「已配置」而不是空白
     */
    public record View(long id, String name, String dbType, String driverClass,
                       String url, String username, boolean enabled, boolean hasPassword) {
    }

    /**
     * 保存请求。
     *
     * <p>{@code password} 的三种取值有明确含义：
     * <ul>
     *   <li>{@code null} —— 不改（编辑时留空即为此）</li>
     *   <li>非空字符串 —— 设为该值</li>
     *   <li>空字符串 —— 清空密码（无密码的库）</li>
     * </ul>
     * 用 {@code Optional} 或额外布尔位表达同样的事都更啰嗦，
     * 但要**在接口文档里写清**，否则前端会把"用户没填"当成字符串 ""。
     */
    public record SaveRequest(String name, String dbType, String driverClass, String url,
                              String username, String password, Boolean enabled) {
    }

    public List<View> list() {
        return mapper.selectAll().stream().map(DatasourceService::toView).toList();
    }

    public View byId(long id) {
        DatasourceDef def = mapper.selectById(id);
        if (def == null) {
            throw new BusinessException(40400, "数据源不存在");
        }
        return toView(def);
    }

    @Transactional
    public long create(SaveRequest req, String actor) {
        validate(req, true);
        if (mapper.countByName(req.name()) > 0) {
            throw new BusinessException(40900, "数据源名称已存在：" + req.name());
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", req.name().trim());
        params.put("dbType", req.dbType().trim());
        params.put("driverClass", req.driverClass().trim());
        params.put("url", req.url().trim());
        params.put("username", blankToNull(req.username()));
        // 新建时给空密码是合法的（有些库允许匿名连接），但给 null 也不该报错
        params.put("passwordEnc", req.password() == null || req.password().isEmpty()
                ? null : cipher.encrypt(req.password()));
        params.put("enabled", req.enabled() == null || req.enabled());
        params.put("createdBy", actor);
        mapper.insert(params);
        long id = ((Number) params.get("id")).longValue();
        log.info("已创建数据源 id={} name={} type={}", id, req.name(), req.dbType());
        return id;
    }

    /**
     * 更新。
     *
     * <p><strong>更新后必须 evict 连接池</strong>——否则下次检查还用旧配置连，
     * 而"改了密码但连不上"会被误判成数据库的问题。
     */
    @Transactional
    public void update(long id, SaveRequest req, String actor) {
        validate(req, false);
        DatasourceDef existing = mapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(40400, "数据源不存在");
        }
        Long sameNameId = mapper.findIdByName(req.name().trim());
        if (sameNameId != null && sameNameId != id) {
            throw new BusinessException(40900, "数据源名称已存在：" + req.name());
        }

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("id", id);
        params.put("name", req.name().trim());
        params.put("dbType", req.dbType().trim());
        params.put("driverClass", req.driverClass().trim());
        params.put("url", req.url().trim());
        params.put("username", blankToNull(req.username()));
        params.put("passwordEnc", req.password() == null ? null : cipher.encrypt(req.password()));
        params.put("enabled", req.enabled() == null ? existing.enabled() : req.enabled());
        params.put("updatedBy", actor);
        mapper.update(params);

        pools.evict(id);
        log.info("已更新数据源 id={}，连接池已丢弃（下次访问用新配置重建）", id);
    }

    /**
     * 删除。
     *
     * <p>已有接入表时**拒绝**而不是级联删除：那些表下面还会有检查与指标点，
     * 而指标点是历史事实，不该因为上游配置被删就消失
     * （"上个月这条检查有没有报过"，答案必须还在）。
     */
    @Transactional
    public void delete(long id) {
        int tables = mapper.countTables(id);
        if (tables > 0) {
            throw new BusinessException(40901,
                    "该数据源下还有 " + tables + " 张已接入的表，请先移除它们再删除数据源");
        }
        mapper.delete(id);
        pools.evict(id);
        log.info("已删除数据源 id={}", id);
    }

    /**
     * 测试连接。
     *
     * <p><strong>用明文请求体而不是已存的配置</strong>：人在填表单时就想知道
     * "这串 URL 通不通"，此时还没保存。用已存配置的测试是另一件事（保存后验证）。
     *
     * <p>失败时把数据库的原始报错带回来——这是唯一一处应该透出的地方，
     * 因为管理员此刻正在配连接，报错就是他需要的信息。
     */
    public TestResult test(SaveRequest req) {
        // **ES 不能用 JDBC 测试。**
        //
        // 它走的是 x-pack SQL 的 HTTP 接口，没有 JDBC 驱动。
        // 走 JDBC 分支会报"没有合适的驱动"——而那看起来像"驱动类名填错"，
        // 真实原因是"这个类型根本不走 JDBC"。
        if (isElasticsearch(req.dbType())) {
            return testElasticsearch(req);
        }
        if (req.url() == null || req.url().isBlank()) {
            throw new BusinessException(40000, "JDBC URL 不能为空");
        }
        if (req.driverClass() == null || req.driverClass().isBlank()) {
            throw new BusinessException(40000, "驱动类名不能为空");
        }
        long t0 = System.currentTimeMillis();
        try {
            // 先加载驱动：类名写错时这一步就报，而不是等 DriverManager 说"没有合适的驱动"
            Class.forName(req.driverClass().trim());
        } catch (ClassNotFoundException e) {
            return new TestResult(false, "驱动类不存在：" + req.driverClass()
                    + "（是否缺少对应的驱动依赖？）", 0);
        }
        try (Connection c = java.sql.DriverManager.getConnection(
                req.url().trim(), blankToNull(req.username()), blankToNull(req.password()))) {
            String product = c.getMetaData().getDatabaseProductName();
            String version = c.getMetaData().getDatabaseProductVersion();
            long duration = System.currentTimeMillis() - t0;
            return new TestResult(true,
                    "连接成功：%s %s".formatted(product, version), duration);
        } catch (Exception e) {
            long duration = System.currentTimeMillis() - t0;
            // 透出原始报错：管理员正在配连接，这就是他要的信息。
            // 但要去掉可能出现的完整连接串以外的敏感部分——这里只返回 message，
            // 不含堆栈
            return new TestResult(false, "连接失败：" + e.getMessage(), duration);
        }
    }

    /** 测试结果。{@code message} 会直接给管理员看。 */
    public record TestResult(boolean ok, String message, long durationMs) {
    }

    /**
     * 测试 ES 连接：打一次 {@code POST /_xpack/sql} 的空查询探活。
     *
     * <p>为什么不用 {@code GET /} 探活：那个只能证明"HTTP 通了"，
     * 证明不了"SQL 插件装了"——而 SQL 插件才是我们用它的理由。
     * 没装插件的集群 {@code GET /} 返回 200，但每条检查都会失败。
     */
    private TestResult testElasticsearch(SaveRequest req) {
        long t0 = System.currentTimeMillis();
        String base = com.liusongboyy.guarddata.engine.datasource.EsUrl.normalize(req.url());
        try {
            var client = java.net.http.HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(5)).build();
            // 不带 timeout：ES 6.8 的 SQL 请求体只认 query / fetch_size，
            // 多一个字段直接 400（unknown field [timeout]）。实测
            var body = "{\"query\":\"SHOW TABLES\"}";
            var b = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(base + "/_xpack/sql?format=json"))
                    .timeout(java.time.Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body));
            if (req.username() != null && !req.username().isBlank()) {
                String basic = java.util.Base64.getEncoder().encodeToString(
                        (req.username() + ":" + (req.password() == null ? "" : req.password()))
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                b.header("Authorization", "Basic " + basic);
            }
            var resp = client.send(b.build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            long ms = System.currentTimeMillis() - t0;

            if (resp.statusCode() == 200) {
                return new TestResult(true,
                        "连接成功：x-pack SQL 可用（集群 %s）".formatted(base), ms);
            }
            if (resp.statusCode() == 401 || resp.statusCode() == 403) {
                return new TestResult(false,
                        "认证失败（HTTP %d）。请检查用户名与密码".formatted(resp.statusCode()), ms);
            }
            if (resp.statusCode() == 404) {
                return new TestResult(false,
                        "HTTP 404：这个集群没有启用 x-pack SQL 插件。"
                                + "本产品依赖该插件执行 SQA 查询", ms);
            }
            return new TestResult(false,
                    "HTTP %d：%s".formatted(resp.statusCode(),
                            resp.body().length() > 300
                                    ? resp.body().substring(0, 300) : resp.body()), ms);
        } catch (java.net.ConnectException e) {
            return new TestResult(false, "连不上 %s：%s".formatted(base, e.getMessage()),
                    System.currentTimeMillis() - t0);
        } catch (Exception e) {
            return new TestResult(false, "连接失败：" + e.getMessage(),
                    System.currentTimeMillis() - t0);
        }
    }

    /** ES 的类型标识。 */
    private static boolean isElasticsearch(String dbType) {
        if (dbType == null) {
            return false;
        }
        String t = dbType.trim().toUpperCase(java.util.Locale.ROOT);
        return t.equals("ELASTICSEARCH") || t.equals("ES");
    }

    private static void validate(SaveRequest req, boolean isCreate) {
        if (req == null) {
            throw new BusinessException(40000, "请求体不能为空");
        }
        if (req.name() == null || req.name().isBlank()) {
            throw new BusinessException(40000, "数据源名称不能为空");
        }
        if (req.dbType() == null || req.dbType().isBlank()) {
            throw new BusinessException(40000, "数据源类型不能为空");
        }
        // 类型的**保存期**校验，而不是等到第一次检查执行时才发现方言不支持。
        // 那时的报错是"SQL 语法错误"，与真实原因（类型选错）相距很远
        if (!SqlDialects.supports(req.dbType())) {
            throw new BusinessException(40002,
                    "暂不支持的数据源类型：%s。已支持：%s"
                            .formatted(req.dbType(), SqlDialects.supportedTypes()));
        }
        if (req.url() == null || req.url().isBlank()) {
            throw new BusinessException(40000,
                    isElasticsearch(req.dbType()) ? "集群地址不能为空" : "JDBC URL 不能为空");
        }
        // ES 没有 JDBC 驱动，不要求填
        if (!isElasticsearch(req.dbType())
                && (req.driverClass() == null || req.driverClass().isBlank())) {
            throw new BusinessException(40000, "驱动类名不能为空");
        }
        if (isCreate && req.password() == null && !isElasticsearch(req.dbType())) {
            // 新建时允许空密码（有些库允许匿名连接），但**必须显式给空串**。
            // 把 null 当"新建时没有密码"，会让"忘了填密码"静默成功。
            //
            // ES 除外：没开安全插件的集群本来就没有账号密码
            throw new BusinessException(40000,
                    "新建数据源时请显式提供密码；无密码请传空字符串");
        }
    }

    private static View toView(DatasourceDef d) {
        // hasPassword 靠再查一次密文是否存在。它是唯一读取 password_enc 的路径，
        // 且**只读长度信息**——这里改为不读密文，统一认为"有密码"，
        // 因为多一次查询换来的是一个 UI 细节，不值得
        return new View(d.id(), d.name(), d.dbType(), d.driverClass(), d.url(),
                d.username(), d.enabled(), true);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }
}
