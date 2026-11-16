package com.liusongboyy.guarddata.service.channel;

/**
 * 把事件变成某个渠道能显示的形态。
 *
 * <h2>为什么是具体方法而不是 {@code render(kind, data)}</h2>
 *
 * <p>通用入口把"有哪些卡片类型"藏进一个字符串参数里：新增一种卡片时
 * 编译器不会提醒实现类，而漏实现的表现是运行时的「未知卡片类型」——
 * 那正是本项目反复要避免的静默失败。列成方法之后，加一种卡片 =
 * 接口多一个方法 = 所有实现编译不过。这是刻意的摩擦。
 *
 * <h2>渠道不判权限</h2>
 *
 * <p>渠道只做「取事件 → 排版 → 发送」。「谁能看哪个表的检测结果」
 * 只在 service 里判一次（同 chatdata ADR-0011）。
 * 渠道层拿到的事件对象已经是服务端判过权限的产物。
 */
public interface AlertRenderer {

    /** 渠道标识。 */
    String channel();

    /**
     * 异常事件卡片。
     *
     * <p>内容（需求 F7.2）：异常 + 当前值 vs 基线 + 一条最优归因 +
     * 「查看详情」「这是误报」。
     *
     * <p><strong>「待验证」假设不进卡片</strong>——只有 SUPPORTED 档
     * 的假设能被推到人面前，UNVERIFIED 只在详情页展开。
     *
     * @param view 卡片要展示的全部内容，见 {@link IncidentCardView}
     */
    AlertCard renderIncident(IncidentCardView view);

    /**
     * 监控失效卡片（{@code ERROR} 判定）。
     *
     * <p><strong>措辞必须与数据异常完全不同</strong>（需求 A6）：
     * 前者是"连不上库，我们看不见数据了"，后者是"数据看起来不对"。
     * 把监控失效说成数据异常，会让用户去查一个不存在的数据问题，
     * 而真正该做的是修连接——两者的第一反应完全不同。
     */
    AlertCard renderMonitoringFailure(IncidentCardView view);
}
