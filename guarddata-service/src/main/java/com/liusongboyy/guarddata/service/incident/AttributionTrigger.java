package com.liusongboyy.guarddata.service.incident;

/**
 * 归因触发端口。
 *
 * <h2>为什么是独立接口，不是 IncidentService 的嵌套接口</h2>
 *
 * <p>归因服务依赖 {@code IncidentMapper}，而 {@code IncidentService} 需要
 * 触发归因——直接互相注入会形成循环依赖。
 *
 * <p>最初把它写成 {@code IncidentService.AttributionTrigger} 嵌套接口，
 * 结果 Spring 在启动时报「需要多个 Bean 中的一个」：
 * 嵌套接口在字节码里是一个独立类型，但它的名字带 {@code $}，
 * 自动装配时被当成了一个候选 Bean 类型。**启动就失败，不是运行期**——
 * 这是好事，但报错信息完全不指向真实原因（接口位置）。
 *
 * <p>抽成顶层接口后，一切正常。
 */
public interface AttributionTrigger {

    /**
     * 归因一个事件。
     *
     * <p><strong>实现方不应抛异常</strong>——归因是增强，
     * 失败不该影响事件本身的记录与告警推送。
     */
    void attribute(long incidentId);
}
