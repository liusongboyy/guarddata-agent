package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.engine.check.MetricType;
import com.liusongboyy.guarddata.engine.datasource.MetaReader;
import com.liusongboyy.guarddata.engine.expression.MetricExpressionValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 检查的创建与更新。
 *
 * <h2>人写 SQL 表达式必须过四道闸门</h2>
 *
 * <p>{@link MetricExpressionValidator} 的四道闸门在这里执行——
 * **保存前**，不是执行时。执行时才发现问题的代价是：检查已经写进库、
 * 调度已经把它排上，而它每晚都跑一次错的查询。
 *
 * <p>闸门的判据需要表名、时间列、列清单这些上下文，所以校验放在
 * service（它知道这些），而不是 engine 的渲染器里。
 */
@Service
public class CheckSaveService {

    private static final Logger log = LoggerFactory.getLogger(CheckSaveService.class);

    /** 默认执行计划。人可以用配置覆盖。 */
    static final String DEFAULT_SCHEDULE =
            "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Asia/Shanghai\",\"windowOffset\":-1}";

    private final CheckMapper checkMapper;
    private final TableMapper tableMapper;
    private final MetaReader metaReader;

    /**
     * 调度同步。
     *
     * <p>用 {@code ObjectProvider}：调度器关闭时（默认关闭）这个 Bean 不存在，
     * 而"没开调度"不该让保存检查报错。
     */
    private final org.springframework.beans.factory.ObjectProvider<CheckScheduleService> schedules;

    public CheckSaveService(CheckMapper checkMapper, TableMapper tableMapper,
                            MetaReader metaReader,
                            org.springframework.beans.factory.ObjectProvider<CheckScheduleService>
                                    schedules) {
        this.checkMapper = checkMapper;
        this.tableMapper = tableMapper;
        this.metaReader = metaReader;
        this.schedules = schedules;
    }

    /**
     * 把计划同步进 Quartz。
     *
     * <p><b>失败只记日志，不抛。</b>配置已经在 gd_check 里了；抛出去会让
     * "保存检查"整体回滚——而用户最想保住的是**配置**，调度可以补。
     * 补的路径是启动时的 {@code ScheduleReconciler}。
     */
    private void syncSchedule(long checkId, String scheduleJson, boolean enabled) {
        var svc = schedules.getIfAvailable();
        if (svc == null) {
            return;   // 调度器未启用，配置照样存
        }
        svc.sync(checkId, scheduleJson, enabled);
    }

    /**
     * 保存请求。
     *
     * @param expression 仅 EXPRESSION 类型：聚合表达式，如 {@code SUM(amount)/COUNT(*)}
     * @param filter     仅 EXPRESSION 类型：附加过滤条件
     * @param periodCompare MOM / YOY；null 表示不做期间比较
     */
    public record SaveRequest(
            long tableId, String name, String columnName, String metricType,
            String expression, String filter,
            String periodCompare, Double periodChangeThreshold, Integer periodOffsetDays,
            Double fixedUpper, Double fixedLower, String direction,
            String caliber, String scheduleJson, Boolean enabled
    ) {
    }

    @Transactional
    public long create(SaveRequest req, String actor) {
        validate(req, null);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("tableId", req.tableId());
        params.put("name", req.name().trim());
        params.put("kind", req.columnName() == null || req.columnName().isBlank()
                ? "TABLE" : "COLUMN");
        params.put("columnName", blankToNull(req.columnName()));
        params.put("metricJson", metricJson(req));
        params.put("detectJson", detectJson(req));
        params.put("caliber", req.caliber());
        params.put("severity", "FAIL");
        params.put("scheduleJson", req.scheduleJson() == null ? DEFAULT_SCHEDULE
                : req.scheduleJson());
        params.put("enabled", req.enabled() == null || req.enabled());
        params.put("source", "MANUAL");
        params.put("createdBy", actor);
        checkMapper.insert(params);
        long id = ((Number) params.get("id")).longValue();

        // 同步进 Quartz。**失败不拦保存**——配置已经落库了，
        // 而启动时的对账会补上（见 ScheduleReconciler）
        syncSchedule(id, (String) params.get("scheduleJson"),
                Boolean.TRUE.equals(params.get("enabled")));

        log.info("已创建检查 id={} name={} type={}", id, req.name(), req.metricType());
        return id;
    }

    /**
     * 更新。
     *
     * <p>已有执行记录的检查**允许改**——但改配置不会追溯历史指标点。
     * 那些点是用旧口径算的，而它们会在基线里与新口径的点混在一起。
     * 这是已知的语义限制，提示文案里说明了。
     */
    @Transactional
    public void update(long id, SaveRequest req, String actor) {
        CheckRow existing = checkMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(40400, "检查不存在：id=" + id);
        }
        validate(req, existing);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("id", id);
        params.put("name", req.name().trim());
        params.put("columnName", blankToNull(req.columnName()));
        params.put("metricJson", metricJson(req));
        params.put("detectJson", detectJson(req));
        params.put("caliber", req.caliber());
        params.put("severity", "FAIL");
        params.put("scheduleJson", req.scheduleJson() == null ? DEFAULT_SCHEDULE
                : req.scheduleJson());
        params.put("enabled", req.enabled() == null || req.enabled());
        params.put("updatedBy", actor);
        checkMapper.update(params);

        // **必须同步。** 不在这里同步的话，改了 cron 之后 Quartz 里
        // 还是旧计划——而那与"没保存成功"看起来一模一样
        syncSchedule(id, (String) params.get("scheduleJson"),
                Boolean.TRUE.equals(params.get("enabled")));

        log.info("已更新检查 id={}", id);
    }

    /**
     * 删除。
     *
     * <p>有执行记录的检查**拒绝删除**：指标点是历史事实，删掉检查等于
     * 让"上个月这条检查有没有报过"永远无法回答。要停用它，
     * 不要删——停用保留历史。
     */
    @Transactional
    public void delete(long id) {
        CheckRow existing = checkMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(40400, "检查不存在：id=" + id);
        }
        int runs = checkMapper.countRuns(id);
        if (runs > 0) {
            throw new BusinessException(40901,
                    "「%s」有 %d 条执行记录，不能删除。请改为停用——停用会保留历史指标点"
                            .formatted(existing.name(), runs));
        }
        checkMapper.delete(id);

        // 删掉 Quartz 里的 Job，否则它会变成一个永远找不到检查的空跑任务
        var schedules = this.schedules.getIfAvailable();
        if (schedules != null) {
            schedules.remove(id);
        }

        log.info("已删除检查 id={}", id);
    }

    /**
     * 校验。**四道闸门在这里执行。**
     *
     * @param existing 更新时的原检查；新建为 null
     */
    private void validate(SaveRequest req, CheckRow existing) {
        if (req.name() == null || req.name().isBlank()) {
            throw new BusinessException(40000, "检查名不能为空");
        }
        if (req.caliber() == null || req.caliber().isBlank()) {
            throw new BusinessException(40000,
                    "口径必填。它回答「这个指标在取数时的确切算法」——"
                            + "本产品与问数各自维护建模，口径分叉必须可见而不是静默");
        }
        MetricType type;
        try {
            type = MetricType.parse(req.metricType());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(40000, e.getMessage());
        }

        validateSchedule(req.scheduleJson());

        TableRow table = tableMapper.selectById(req.tableId());
        if (table == null) {
            throw new BusinessException(40400, "表不存在：id=" + req.tableId());
        }

        // 列级检查必须有列名
        if (type != MetricType.ROW_COUNT && type != MetricType.EXPRESSION
                && type != MetricType.SCHEMA_CHANGE
                && (req.columnName() == null || req.columnName().isBlank())) {
            throw new BusinessException(40000,
                    "指标类型 %s 必须指定列".formatted(type));
        }

        // **EXPRESSION 的四道闸门**
        if (type == MetricType.EXPRESSION) {
            if (req.expression() == null || req.expression().isBlank()) {
                throw new BusinessException(40000, "自定义指标必须填写 SQL 表达式");
            }
            validateExpression(req, table);
        }

        // 时间列是数据延迟检查的前置
        if (type == MetricType.FRESHNESS
                && (table.timeColumn() == null || table.timeColumn().isBlank())) {
            throw new BusinessException(40000,
                    "数据延迟检查要求所属表声明时间列，而「%s」没有".formatted(table.tableName()));
        }

        if (req.periodCompare() != null && !req.periodCompare().isBlank()) {
            try {
                com.liusongboyy.guarddata.engine.compare.PeriodCompare
                        .parse(req.periodCompare());
            } catch (IllegalArgumentException e) {
                throw new BusinessException(40000, e.getMessage());
            }
            // 自定义偏移的上下界校验（1–3650 天）
            if (req.periodOffsetDays() != null && req.periodOffsetDays() > 0) {
                try {
                    com.liusongboyy.guarddata.engine.compare.PeriodCompare
                            .validateOffset(req.periodOffsetDays());
                } catch (IllegalArgumentException e) {
                    throw new BusinessException(40000, e.getMessage());
                }
            }
        }
        if (req.fixedUpper() != null && req.fixedLower() != null
                && req.fixedLower() > req.fixedUpper()) {
            throw new BusinessException(40000,
                    "固定下限（%s）不能大于上限（%s）".formatted(req.fixedLower(), req.fixedUpper()));
        }
    }

    /** 跑 {@link MetricExpressionValidator} 的四道闸门，失败时说清是哪一条。 */
    private void validateExpression(SaveRequest req, TableRow table) {
        Set<String> columns;
        try {
            columns = metaReader.listColumns(
                            String.valueOf(table.datasourceId()), table.schemaName(),
                            table.tableName())
                    .stream()
                    // JDBC 报告的可能是大写（Oracle/Doris），统一小写比较
                    .map(c -> c.name().toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());
        } catch (RuntimeException e) {
            // 读不到列清单时**拒绝保存**，而不是放行。
            // 读不到列 = 拿不到表结构 = 无法判断表达式引用了什么，
            // 而那是四道闸门里最关键的一道（只引用本表）
            throw new BusinessException(40002,
                    "无法读取表「%s」的列清单，不能校验表达式：%s"
                            .formatted(table.tableName(), e.getMessage()));
        }

        MetricExpressionValidator.Context ctx = new MetricExpressionValidator.Context(
                table.tableName(), table.timeColumn(), columns);
        MetricExpressionValidator.Result r = MetricExpressionValidator.validate(
                req.expression(), req.filter(), ctx);
        if (!r.ok()) {
            throw new BusinessException(40003,
                    "表达式未通过校验（%s）：%s"
                            .formatted(ruleLabel(r.rule()), r.message()));
        }
    }

    private static String ruleLabel(MetricExpressionValidator.Rule rule) {
        if (rule == null) {
            return "";
        }
        return switch (rule) {
            case READ_ONLY -> "只读";
            case TABLE_ALLOWLIST -> "表范围";
            case TIME_COLUMN -> "时间列";
            case SINGLE_VALUE -> "单值";
            case UNPARSEABLE -> "语法";
        };
    }

    private static String metricJson(SaveRequest req) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", req.metricType());
        if (req.expression() != null && !req.expression().isBlank()) {
            m.put("expr", req.expression());
        }
        if (req.filter() != null && !req.filter().isBlank()) {
            m.put("filter", req.filter());
        }
        return toJson(m);
    }

    private static String detectJson(SaveRequest req) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", "AUTO");
        if (req.direction() != null && !req.direction().isBlank()) {
            m.put("direction", req.direction());
        }
        if (req.fixedUpper() != null) {
            m.put("fixedUpper", req.fixedUpper());
        }
        if (req.fixedLower() != null) {
            m.put("fixedLower", req.fixedLower());
        }
        if (req.periodCompare() != null && !req.periodCompare().isBlank()) {
            m.put("periodCompare", req.periodCompare());
            m.put("periodChangeThreshold",
                    req.periodChangeThreshold() == null ? 0.3 : req.periodChangeThreshold());
            if (req.periodOffsetDays() != null && req.periodOffsetDays() > 0) {
                m.put("periodOffsetDays", req.periodOffsetDays());
            }
        }
        return toJson(m);
    }

    /**
     * 手写 JSON。
     *
     * <p>值只有字符串、数字、布尔三种，用 ObjectMapper 也行——
     * 但这里刻意手拼，避免"某天有人往 Map 里塞了个不可序列化的对象"
     * 导致保存失败。字段名是固定的几个。
     */
    private static String toJson(Map<String, Object> m) {
        StringBuilder sb = new StringBuilder("{");
        int i = 0;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (i++ > 0) {
                sb.append(',');
            }
            sb.append('"').append(e.getKey()).append("\":");
            Object v = e.getValue();
            if (v instanceof Number || v instanceof Boolean) {
                sb.append(v);
            } else {
                sb.append('"').append(String.valueOf(v)
                        .replace("\\", "\\\\").replace("\"", "\\\""))
                        .append('"');
            }
        }
        return sb.append('}').toString();
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }

    /**
     * 校验执行计划。
     *
     * <h2>为什么必须校验 cron 段数</h2>
     *
     * <p>Spring 的 {@code CronExpression.parse} 要求 **6 段**。而五段式
     * （Unix 惯例）**不会报错**——它只是永远不匹配，于是检查永不触发，
     * 而界面上一切正常。这是本项目最忌讳的失败形态。
     *
     * <p>前端也校验（{@code ScheduleEditor}），但 API 可以被直接调；
     * 两处都拦才是真的拦住了。
     */
    private static void validateSchedule(String scheduleJson) {
        if (scheduleJson == null || scheduleJson.isBlank()) {
            return;   // null = 用默认值，允许
        }
        String cron;
        try {
            var node = new tools.jackson.databind.ObjectMapper().readTree(scheduleJson);
            cron = node.path("cron").asString("");
        } catch (RuntimeException e) {
            throw new BusinessException(40000, "scheduleJson 不是合法 JSON：" + e.getMessage());
        }
        if (cron.isBlank()) {
            throw new BusinessException(40000, "scheduleJson 缺少 cron");
        }

        String[] parts = cron.trim().split("\\s+");
        if (parts.length != 6) {
            throw new BusinessException(40000,
                    "cron 必须是 6 段（秒 分 时 日 月 周），当前 " + parts.length + " 段："
                            + cron + "。五段式不会报错，但检查将永远不会触发");
        }
        // 用 Spring 自己的解析器做语法校验——它接受什么就是运行时接受什么，
        // 自己写一套正则迟早与它不一致
        try {
            org.springframework.scheduling.support.CronExpression.parse(cron);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(40000, "cron 不合法：" + e.getMessage());
        }
    }
}
