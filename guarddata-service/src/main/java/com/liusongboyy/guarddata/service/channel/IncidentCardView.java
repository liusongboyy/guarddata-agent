package com.liusongboyy.guarddata.service.channel;

import java.util.List;

/**
 * 告警卡片要展示的全部内容。**渠道无关**。
 *
 * <p>它由 service 侧从事件 + 异常 + 归因拼出来，交给 {@link AlertRenderer}
 * 转成各渠道的格式。把它做成一个扁平对象而不是让 renderer 直接读事件实体，
 * 是为了让"卡片上该有什么"这件事有一处可查——
 * 需求 F7.2 的清单直接对应这里的字段。
 *
 * <h2>为什么没有"数据内容"字段</h2>
 *
 * <p>渠道消息会进入第三方系统的存储与索引。字段值、样例数据都不该进卡片——
 * 卡片只需要"哪个表的哪条检查出了什么问题、当前值 vs 基线、往哪查"。
 *
 * @param incidentId    事件 id，用于「查看详情」链接
 * @param title         人话标题，如「订单表 行数异常」
 * @param severity      LOW / MEDIUM / HIGH
 * @param monitoringFailure 是否"监控失效"型。**决定整套措辞**
 * @param tableName     表名
 * @param checkName     检查名
 * @param currentValue  当前值的展示文本（已格式化，如「12.3 万行」）
 * @param baselineValue 基线值的展示文本（如「19.8 万行」）
 * @param deviationText 偏离的展示文本（如「-38.4%」）
 * @param scoreText     统计量的展示文本（如「z=-5.1」）。**两个都要给**：
 *                      -38% 业务听得懂，z=-5.1 更准确（feasibility §3.3）
 * @param triggeredBy   触发依据（"z 超过阈值 3" / "固定阈值" / "执行失败"）
 * @param confidence    HIGH / MEDIUM / LOW
 * @param sinceText     从什么时候开始的展示文本（如「持续 2 小时」）
 * @param anomalyCount  合并进来的异常条数
 * @param bestFinding   一条最优归因。**只能是 SUPPORTED 档**；没有时为空列表
 * @param detailUrl     详情页链接。为空表示未配置 Web 地址
 * @param feedbackUrl   「这是误报」的链接。为空表示未配置
 */
public record IncidentCardView(
        long incidentId,
        String title,
        String severity,
        boolean monitoringFailure,
        String tableName,
        String checkName,
        String currentValue,
        String baselineValue,
        String deviationText,
        String scoreText,
        String triggeredBy,
        String confidence,
        String sinceText,
        int anomalyCount,
        List<String> bestFinding,
        String detailUrl,
        String feedbackUrl
) {

    public IncidentCardView {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("卡片标题不能为空");
        }
        bestFinding = bestFinding == null ? List.of() : List.copyOf(bestFinding);
    }

    /** 卡片主标题。监控失效与数据异常用完全不同的措辞（需求 A6）。 */
    public String headline() {
        return monitoringFailure
                ? "⚠️ 【监控失效】" + title
                : "🔴 【%s】%s".formatted(severity, title);
    }
}
