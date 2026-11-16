package com.liusongboyy.guarddata.engine.attribution;

/**
 * 归因结果状态（需求 F5.7 / architecture §4.2）。
 *
 * <h2>{@code NOT_APPLICABLE} 与 {@code FAILED} 必须分开</h2>
 *
 * <p>前者是"这类异常本来不该归因"（如表行数异常而无维度可下钻），
 * 后者是"归因坏了"。混同后第二种会被长期掩盖——
 * 一个坏掉的归因看起来像"这类异常不需要归因"，而没人会去修它。
 */
public enum AttributionStatus {

    /** 归因走完，有 findings。 */
    COMPLETE,
    /** 部分维度下钻超时/失败。展示已有 findings + "归因未完成" */
    PARTIAL,
    /** 归因整体失败。**不展示任何推测** */
    FAILED,
    /** 这类异常不适合归因（无维度可下钻） */
    NOT_APPLICABLE;

    /** 是否可以向用户展示 findings。 */
    public boolean hasFindings() {
        return this == COMPLETE || this == PARTIAL;
    }
}
