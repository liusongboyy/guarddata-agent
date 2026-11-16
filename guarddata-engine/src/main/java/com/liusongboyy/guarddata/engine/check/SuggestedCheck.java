package com.liusongboyy.guarddata.engine.check;

import com.liusongboyy.guarddata.engine.detect.DetectionSpec;

/**
 * 一条**建议**检查：系统推导出来的草稿，等人确认后才落库为 {@code gd_check}。
 *
 * <h2>口径（caliber）在建议阶段就必须填</h2>
 *
 * <p>{@code gd_check.caliber} 是 {@code NOT NULL}，因为产品与问数各自维护建模，
 * **口径分叉必须可见而不是静默**（需求 §9 / GLOSSARY「口径」）。
 * 把口径留到"保存时再让人补"，结果就是所有自动生成的检查都顶着
 * "待补充"上线，而没人会回头补。
 *
 * @param name        建议的检查名
 * @param metricType  指标类型
 * @param columnName  列级检查的列名；表级检查为 null
 * @param caliber     口径说明（时间范围、过滤条件、排除项）
 * @param detection   初始判定配置
 * @param unit        单位（如 "行"、"%"、"秒"）；无单位时为 null
 */
public record SuggestedCheck(
        String name,
        MetricType metricType,
        String columnName,
        String caliber,
        DetectionSpec detection,
        String unit
) {

    public SuggestedCheck {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("检查名不能为空");
        }
        if (metricType == null) {
            throw new IllegalArgumentException("指标类型不能为空");
        }
        if (caliber == null || caliber.isBlank()) {
            // 见类注释：口径留空会让所有建议检查都顶着"待补充"上线
            throw new IllegalArgumentException("建议检查必须带口径：" + name);
        }
        if (detection == null) {
            throw new IllegalArgumentException("建议检查必须带判定配置：" + name);
        }
    }
}
