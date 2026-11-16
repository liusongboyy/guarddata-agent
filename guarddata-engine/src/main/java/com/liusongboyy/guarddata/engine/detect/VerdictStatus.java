package com.liusongboyy.guarddata.engine.detect;

/**
 * 判定结果，五取一。对应 {@code gd_check_run.status}。
 *
 * <p>**{@code ERROR} 不是 {@code FAIL}**：前者是检查本身没跑成
 * （连不上、超时、SQL 错、权限失效），后者是数据真的不符合预期。
 * 两者混同会让「监控静默失效」看起来像「数据健康」——
 * 这是本项目最严重的失败形态（GLOSSARY「判定」）。
 *
 * <p>{@link #SKIP_RECORD_ONLY} 是第六个取值，只出现在采样模式：
 * 比率类指标真实值低于可判定下限时不判定，只记录。报 {@code PASS} 是错的
 * （可能真有少量空值没人管），报 {@code FAIL} 也是错的（可能是噪声）。
 */
public enum VerdictStatus {

    /** 未触发。 */
    PASS(false),
    /** 触发橙色阈值，进日报。 */
    WARN(true),
    /** 触发红色阈值，实时告警。 */
    FAIL(true),
    /**
     * 检查本身没跑成。也告警，但措辞是「监控失效」而不是「数据异常」，
     * 且**不产生指标点**（否则基线里会混进 0）。
     */
    ERROR(true),
    /** 历史不足，只记录不判定。 */
    OBSERVING(false),
    /** 采样模式下低于可判定下限，只记录不判定。 */
    SKIP_RECORD_ONLY(false);

    private final boolean alerts;

    VerdictStatus(boolean alerts) {
        this.alerts = alerts;
    }

    /** 是否值得打扰人。 */
    public boolean alerts() {
        return alerts;
    }

    /** 这次执行是否产出一个可入库的指标点。 */
    public boolean producesMetricPoint() {
        return this != ERROR;
    }
}
