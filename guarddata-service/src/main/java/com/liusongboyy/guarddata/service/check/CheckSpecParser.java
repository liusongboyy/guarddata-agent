package com.liusongboyy.guarddata.service.check;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.engine.check.MetricType;
import com.liusongboyy.guarddata.engine.detect.BaselineMode;
import com.liusongboyy.guarddata.engine.detect.BaselineSpec;
import com.liusongboyy.guarddata.engine.detect.DetectionSpec;
import com.liusongboyy.guarddata.engine.detect.Direction;
import com.liusongboyy.guarddata.engine.detect.MetricKind;
import com.liusongboyy.guarddata.engine.detect.Seasonality;
import org.springframework.stereotype.Component;

/**
 * 把 {@code gd_check} 的三段 JSON 解析成 engine 的配置对象。
 *
 * <h2>解析失败要说清是哪一段的哪个字段</h2>
 *
 * <p>"detect_json 解析失败"这种消息对管理员没有用——他不知道该改什么。
 * 所以每条错误都带上检查名与具体字段。
 *
 * <h2>未知取值拒绝，不回落默认</h2>
 *
 * <p>与 engine 的 {@code parse} 方法同一个原则：回落会让配错的检查静默
 * 按默认值运行，而人以为自己配的是别的。
 */
@Component
public class CheckSpecParser {

    private final ObjectMapper json;

    public CheckSpecParser(ObjectMapper json) {
        this.json = json;
    }

    /**
     * 解析出来的一条检查的完整执行配置。
     *
     * @param metricType 指标类型
     * @param columnName 列级检查的列名；表级为 null
     * @param baselineSpec 基线配置
     * @param detectionSpec 判定配置
     * @param expression 仅 {@code EXPRESSION} 类型有值
     * @param filter 人的过滤条件片段；可为 null
     * @param timeColumn 时间列（从 gd_table 来）
     */
    public record Parsed(CheckRow check, MetricType metricType, String columnName,
                         BaselineSpec baselineSpec, DetectionSpec detectionSpec,
                         String expression, String filter, String timeColumn) {
    }

    /**
     * 解析一条检查。
     *
     * @param check       检查行
     * @param timeColumn  所属表的时间列；快照表为 null
     * @throws BusinessException JSON 不合法或缺必填字段时
     */
    public Parsed parse(CheckRow check, String timeColumn) {
        JsonNode metric = read(check.metricJson(), check, "metric_json");
        JsonNode detect = read(check.detectJson(), check, "detect_json");

        MetricType type = parseMetricType(metric, check, timeColumn);
        String expression = text(metric, "expr");
        String filter = text(metric, "filter");

        DetectionSpec detection = parseDetection(detect, type, check);
        BaselineSpec baseline = parseBaseline(detect, check);

        return new Parsed(check, type, check.columnName(), baseline, detection,
                expression, filter, timeColumn);
    }

    private MetricType parseMetricType(JsonNode metric, CheckRow check, String timeColumn) {
        String raw = text(metric, "type");
        if (raw == null) {
            throw bad(check, "metric_json 缺少 type");
        }
        MetricType type;
        try {
            type = MetricType.parse(raw);
        } catch (IllegalArgumentException e) {
            throw bad(check, e.getMessage());
        }
        // 类型与表配置的一致性：在这里拦比在执行期拦早得多，
        // 而且报错能指向"这张表没声明时间列"
        if (type == MetricType.FRESHNESS && (timeColumn == null || timeColumn.isBlank())) {
            throw bad(check, "数据延迟检查要求所属表声明时间列，但该表没有");
        }
        if (type == MetricType.EXPRESSION && text(metric, "expr") == null) {
            throw bad(check, "EXPRESSION 类型必须给出 expr");
        }
        return type;
    }

    /**
     * 解析 {@code detect_json}。
     *
     * <p>形状：{@code {mode, direction, thresholds:{failZ, warnZ, sampledFailZ},
     * seasonality, kind, fixedUpper, lowRatioFloor, sampledMinDeviation}}
     *
     * <p>字段全部可选，缺省用 {@link DetectionSpec#defaults()} 的对应值——
     * 但**类型相关的默认值不同**：比率类默认只看上侧，计数类默认看双侧。
     */
    private DetectionSpec parseDetection(JsonNode detect, MetricType type, CheckRow check) {
        DetectionSpec base = switch (kindOf(type)) {
            case RATIO -> DetectionSpec.ratioUpper();
            case AGGREGATE -> DetectionSpec.aggregate();
            case COUNT -> DetectionSpec.defaults();
        };

        Direction direction = detect.hasNonNull("direction")
                ? parseDirection(detect.get("direction").asText(), check)
                : base.direction();
        double failZ = detect.path("thresholds").path("failZ").asDouble(base.zThresholdFull());
        double sampledFailZ = detect.path("thresholds").path("sampledFailZ")
                .asDouble(base.zThresholdSampled());
        double warnZ = detect.path("thresholds").path("warnZ").asDouble(base.zThresholdWarn());
        double lowRatioFloor = detect.path("lowRatioFloor").asDouble(base.lowRatioFloor());
        double sampledMinDeviation = detect.path("sampledMinDeviation")
                .asDouble(base.sampledMinDeviation());
        double naiveChange = detect.path("naiveChangeThreshold").asDouble(base.naiveChangeThreshold());
        Double fixedUpper = detect.hasNonNull("fixedUpper")
                ? detect.get("fixedUpper").asDouble() : null;
        Double fixedLower = detect.hasNonNull("fixedLower")
                ? detect.get("fixedLower").asDouble() : null;

        // 环比 / 同比。配置形如 {"periodCompare":"YOY","periodChangeThreshold":0.3}
        com.liusongboyy.guarddata.engine.compare.PeriodCompare periodCompare = null;
        if (detect.hasNonNull("periodCompare")) {
            try {
                periodCompare = com.liusongboyy.guarddata.engine.compare.PeriodCompare
                        .parse(detect.get("periodCompare").asText());
            } catch (IllegalArgumentException e) {
                throw bad(check, "detect_json 的 periodCompare 不合法：" + e.getMessage());
            }
        }
        double periodThreshold = detect.path("periodChangeThreshold").asDouble(0.3);
        int periodOffset = detect.path("periodOffsetDays").asInt(0);

        try {
            return new DetectionSpec(direction, failZ, sampledFailZ, warnZ, kindOf(type),
                    lowRatioFloor, sampledMinDeviation, base.sampledRatioToleranceFactor(),
                    naiveChange, fixedUpper, fixedLower, periodCompare, periodThreshold,
                    periodOffset);
        } catch (IllegalArgumentException e) {
            // 阈值的自洽性由 DetectionSpec 构造期校验（如采样阈值不得低于全量）
            throw bad(check, "detect_json 阈值不合法：" + e.getMessage());
        }
    }

    private BaselineSpec parseBaseline(JsonNode detect, CheckRow check) {
        BaselineMode mode;
        try {
            mode = BaselineMode.parse(detect.path("mode").isMissingNode() ? null
                    : detect.get("mode").asText());
        } catch (IllegalArgumentException e) {
            throw bad(check, e.getMessage());
        }
        Seasonality seasonality = switch (detect.path("seasonality").asText("DAILY")
                .toUpperCase(java.util.Locale.ROOT)) {
            case "NONE" -> Seasonality.NONE;
            case "DAILY", "" -> Seasonality.DAILY;
            default -> throw bad(check, "未知 seasonality：" + detect.path("seasonality").asText());
        };
        try {
            return new BaselineSpec(mode, 0.005, 1.0, seasonality, 8, 4, null);
        } catch (IllegalArgumentException e) {
            throw bad(check, e.getMessage());
        }
    }

    /** 指标类型 → 采样容差分组（architecture §5.3）。 */
    static MetricKind kindOf(MetricType type) {
        return switch (type) {
            case NULL_RATE -> MetricKind.RATIO;
            case ROW_COUNT, DISTINCT_COUNT -> MetricKind.COUNT;
            case FRESHNESS, EXPRESSION -> MetricKind.AGGREGATE;
            // 结构变更与枚举集没有数值基线，判定走 FIXED；归到 AGGREGATE 只是为了
            // 有个合法的 kind，它们不会走到 z 判定
            case SCHEMA_CHANGE, ENUM_SET -> MetricKind.AGGREGATE;
        };
    }

    private static Direction parseDirection(String raw, CheckRow check) {
        try {
            return Direction.parse(raw);
        } catch (IllegalArgumentException e) {
            throw bad(check, e.getMessage());
        }
    }

    private JsonNode read(String raw, CheckRow check, String field) {
        if (raw == null || raw.isBlank()) {
            throw bad(check, field + " 为空");
        }
        try {
            JsonNode node = json.readTree(raw);
            if (node == null || !node.isObject()) {
                throw bad(check, field + " 必须是 JSON 对象");
            }
            return node;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            // 透出底层报错的前半段：常见错因是引号/逗号，管理员看得懂
            throw bad(check, field + " 不是合法 JSON：" + e.getMessage());
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        String s = v.asText();
        return s == null || s.isBlank() ? null : s;
    }

    /**
     * 配置错误。
     *
     * <p>用 {@code 40001}（与"数据源类型不支持"同一族）：前端的处理是一样的——
     * 把 message 展示给人，让人去改配置。
     */
    private static BusinessException bad(CheckRow check, String message) {
        return new BusinessException(40001,
                "检查「%s」（id=%d）的配置有问题：%s".formatted(check.name(), check.id(), message));
    }
}
