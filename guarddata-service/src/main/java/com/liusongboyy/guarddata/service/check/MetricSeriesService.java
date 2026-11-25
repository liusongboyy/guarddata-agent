package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.engine.detect.Baseline;
import com.liusongboyy.guarddata.engine.detect.BaselineCalculator;
import com.liusongboyy.guarddata.engine.detect.BaselineSpec;
import com.liusongboyy.guarddata.engine.detect.MetricKind;
import com.liusongboyy.guarddata.engine.detect.MetricPoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 指标时间序列 + 基带：回答「这条指标过去是什么走势」。
 *
 * <h2>为什么要有它</h2>
 *
 * <p>检查页执行完只显示**这一次**的采集值与基线。而用户最该问的问题是
 * 「过去两周是什么样」「这个值算不算偏」——一个只显示
 * {@code z=-6.2} 而不显示基带的页面，无法让人判断这 6.2 是合理的
 * 还是算法有问题。这是 M4「基线视图」的核心。
 *
 * <h2>基带是重算的，不是读历史库里的</h2>
 *
 * <p>{@code gd_check_run} 里存了每次执行时的 {@code baseline_json}，
 * 但那是"当时算的"。改了基线参数（阈值、季节分桶）之后，
 * 历史点应当按**新参数**重新解释——否则页面显示的是旧算法的结论，
 * 而用户以为自己看的是当前配置下的判定。
 *
 * <p>所以这里按当前 {@link BaselineSpec} 对每个点重算基线，
 * 一条曲线一套基带。代价是 N 次中位数计算（点数是百级，可忽略）。
 *
 * <h2>为什么从第三个点才开始画基带</h2>
 *
 * <p>首个点没有历史、第二个点的 MAD 没有意义。硬画出来会得到一条
 * 上下剧烈摆动的带，看起来像"基线不稳定"，实际只是样本不足。
 * 所以 {@code judgeable()} 为 false 的位置基带留空。
 */
@Service
public class MetricSeriesService {

    private static final Logger log = LoggerFactory.getLogger(MetricSeriesService.class);

    /** 最多返回的点数。超过就只给最近这么多——画图不需要更多，而查询要快。 */
    private static final int MAX_POINTS = 180;

    private final MetricPointMapper points;
    private final CheckMapper checks;
    private final CheckSpecParser parser;

    public MetricSeriesService(MetricPointMapper points, CheckMapper checks,
                               CheckSpecParser parser) {
        this.points = points;
        this.checks = checks;
        this.parser = parser;
    }

    /**
     * @param days 往回取多少天（含今天）。默认 30
     */
    public Map<String, Object> series(long checkId, int days) {
        CheckRow check = checks.selectById(checkId);
        if (check == null) {
            throw new BusinessException(40400, "检查不存在：id=" + checkId);
        }

        int span = Math.clamp(days, 1, 365);
        LocalDate today = LocalDate.now();
        LocalDateTime from = today.minusDays(span - 1L).atStartOfDay();
        LocalDateTime to = today.plusDays(1).atStartOfDay();

        List<MetricPointMapper.MetricPointRow> rows = points.selectRange(checkId, from, to);
        // 只留最近 MAX_POINTS 个：画图看不出更多，而查全部会把
        // 补跑过很多历史分区的检查变成一次大查询
        if (rows.size() > MAX_POINTS) {
            rows = rows.subList(rows.size() - MAX_POINTS, rows.size());
        }

        // spec 按指标量纲收口（比率类 0~1、计数类上万），与判定同源
        BaselineSpec spec = currentSpec(check);

        List<Map<String, Object>> series = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            MetricPointMapper.MetricPointRow row = rows.get(i);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("ts", row.ts().toString());
            p.put("value", row.value());
            p.put("sampled", row.sampled());

            // 每个点的基线只用它**之前**的点算——用全序列算等于让未来
            // 影响过去，画出来的带会比判定时宽，看起来"都很正常"
            List<MetricPoint> history = historyOf(rows, i);
            Baseline b = BaselineCalculator.compute(history, spec, row.ts());
            if (b.judgeable()) {
                p.put("center", b.center());
                p.put("lower", b.center() - 3 * b.sigma());
                p.put("upper", b.center() + 3 * b.sigma());
                p.put("sigma", b.sigma());
                p.put("historySize", b.historySize());
            } else {
                // 点太少时**不放基带**，而不是放一条猜的
                p.put("center", null);
                p.put("lower", null);
                p.put("upper", null);
                p.put("sigma", null);
                p.put("historySize", b.historySize());
            }
            series.add(p);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checkId", check.id());
        out.put("checkName", check.name());
        out.put("from", from.toLocalDate().toString());
        out.put("to", today.toString());
        out.put("points", series);
        // 最后一句话解释"基带是怎么算的"——用户据此判断要不要信
        out.put("baselineExplanation", explain(spec, rows.size()));
        if (!rows.isEmpty()) {
            MetricPointMapper.MetricPointRow last = rows.get(rows.size() - 1);
            MetricPointMapper.RunRow run =
                    points.selectRunAtOrBefore(checkId, last.ts());
            if (run != null && run.baselineJson() != null) {
                out.put("lastRunBaselineJson", run.baselineJson());
            }
        }
        return out;
    }

    /** 前 {@code index} 个点作为历史。空列表表示没有历史。 */
    private static List<MetricPoint> historyOf(
            List<MetricPointMapper.MetricPointRow> rows, int index) {
        List<MetricPoint> out = new ArrayList<>(index);
        for (int i = 0; i < index; i++) {
            MetricPointMapper.MetricPointRow r = rows.get(i);
            out.add(new MetricPoint(r.value().doubleValue(), r.ts(), r.sampled(),
                    r.sampleRatio() == null ? null : r.sampleRatio().doubleValue()));
        }
        return out;
    }

    /**
     * 当前配置下的基线参数。
     *
     * <p>从检查的 {@code detect_json} 解析；解析失败退回默认值——
     * 基线视图是**只读的增强**，不该因为配置写坏就无法显示走势。
     */
    private BaselineSpec currentSpec(CheckRow check) {
        try {
            CheckSpecParser.Parsed parsed = parser.parse(check, null);
            MetricKind kind = parsed.metricType() == null
                    ? MetricKind.COUNT : kindOf(parsed.metricType());
            return BaselineSpec.defaults().forKind(kind);
        } catch (RuntimeException e) {
            log.debug("检查 {} 的配置解析失败，基线视图用默认参数：{}",
                    check.id(), e.getMessage());
            return BaselineSpec.defaults();
        }
    }

    private static MetricKind kindOf(com.liusongboyy.guarddata.engine.check.MetricType type) {
        return switch (type) {
            case ROW_COUNT, DISTINCT_COUNT -> MetricKind.COUNT;
            case NULL_RATE -> MetricKind.RATIO;
            default -> MetricKind.AGGREGATE;
        };
    }

    /** 一句话说完基带是怎么来的。UI 直接显示，不让人去猜。 */
    private static String explain(BaselineSpec spec, int n) {
        return "基带 = 中位数 ± 3σ，σ 由 MAD 估算（1.4826 × 中位绝对偏差）。"
                + "每个点只用它之前的 " + spec.minHistoryForMad() + " 个以上历史点计算，"
                + "最少 " + spec.minHistoryForMad() + " 个点才开始出现基带。"
                + "当前窗口共 " + n + " 个点。";
    }
}
