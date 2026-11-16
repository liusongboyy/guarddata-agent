package com.liusongboyy.guarddata.engine.detect;

/**
 * 一次判定的结果。
 *
 * <h2>{@code triggeredBy} 不是调试信息</h2>
 *
 * <p>异常详情里要能显示"是 z=-6.2 触发的，还是环比 -38% 触发的"——
 * 这两个数字可能一个明显一个不明显，用户需要知道系统凭什么判。
 * 这也是"可复现"的一部分：给出依据，用户才能判断该不该信这条告警。
 *
 * @param status      五取一（外加采样跳过）
 * @param score       用于排序与展示的分数：z 值或偏离比率
 * @param scoreKind   {@code "z"} 或 {@code "ratio"}——决定 {@code score} 该怎么读
 * @param deviation   业务语义的偏离（{@code -0.384} = -38.4%）。展示用
 * @param triggeredBy 人话：哪条规则触发的
 * @param confidence  置信度，决定告警走哪条路
 */
public record Verdict(
        VerdictStatus status,
        double score,
        String scoreKind,
        double deviation,
        String triggeredBy,
        Confidence confidence
) {

    public Verdict {
        if (status == null) {
            throw new IllegalArgumentException("判定状态不能为空");
        }
        if (scoreKind == null) {
            scoreKind = "z";
        }
        if (triggeredBy == null) {
            triggeredBy = "";
        }
        if (confidence == null) {
            confidence = Confidence.LOW;
        }
    }

    /** 展示用的一句话，直接进卡片与详情页。 */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append(status.name());
        if ("z".equals(scoreKind)) {
            sb.append("（z=").append(String.format(java.util.Locale.ROOT, "%.2f", score)).append("）");
        } else {
            sb.append("（变化 ").append(String.format(java.util.Locale.ROOT, "%+.1f%%", deviation * 100))
                    .append("）");
        }
        if (!triggeredBy.isBlank()) {
            sb.append(" — ").append(triggeredBy);
        }
        return sb.toString();
    }
}
