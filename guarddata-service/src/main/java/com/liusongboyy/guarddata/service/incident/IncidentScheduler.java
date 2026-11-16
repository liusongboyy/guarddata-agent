package com.liusongboyy.guarddata.service.incident;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 异常合并与告警推送的定时任务。
 *
 * <h2>30s tick + 截断到分钟（同一个理由）</h2>
 *
 * <p>不截断的话 30 秒一次的轮询会在同一分钟内跑两次合并——
 * 而合并不是幂等在"推送"这一侧：第二次会把第一次刚标记的
 * {@code last_pushed_at} 当成"刚推过"，从而漏推新到的异常。
 *
 * <h2>为什么没有分布式锁的强依赖</h2>
 *
 * <p>多实例时同一分钟可能有多个实例同时进来。这不会造成数据错误：
 * {@code gd_anomaly.incident_id} 是"只挂一次"的（未挂事件的查询会
 * 跳过已挂的），而事件创建走 {@code findMergeableIncident} + 插入，
 * 竞态下最坏结果是同一批异常被挂到两个事件上——中间那一瞬间的
 * 不一致会被下一轮合并修正（两个事件都 OPEN，异常只属于其中一个）。
 *
 * <p>代价是可接受的重复推送（两次 tick 都在冷却判断前看到了同一批异常），
 * 而引入 Redisson 的代价是新增一个分布式依赖 + 在 Redis 不可用时
 * 整个告警链路停摆。**M2 不做**：宁可偶尔多推一条，也不要在
 * Redis 抖动时把告警全部卡住。
 *
 * <p>（如果将来真需要严格去重，正确的位置是给 {@code gd_incident}
 * 加一个 {@code push_lock} 列做乐观锁，而不是引分布式锁组件。）
 */
@Component
public class IncidentScheduler {

    private static final Logger log = LoggerFactory.getLogger(IncidentScheduler.class);

    private final IncidentService service;

    /** 上一轮的分钟。避免同一分钟内重复执行。 */
    private String lastMinute;

    /** 防止同一实例里上一次还没跑完，下一次就进来（合并是数据库密集操作）。 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    private final boolean enabled;

    public IncidentScheduler(IncidentService service,
                             IncidentProperties props,
                             @org.springframework.beans.factory.annotation.Value(
                                     "${guarddata.incident.scheduler-enabled:true}") boolean enabled) {
        this.service = service;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${guarddata.incident.check-interval-ms:30000}",
            initialDelayString = "${guarddata.incident.initial-delay-ms:60000}")
    public void tick() {
        if (!enabled) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        String minute = now.truncatedTo(java.time.temporal.ChronoUnit.MINUTES).toString();
        if (minute.equals(lastMinute)) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            // 上一轮还在跑：跳过这一轮而不是排队。合并不是"必须每次执行"的
            // 任务——异常会留在库里等下一轮
            log.debug("上一轮合并尚未结束，跳过本次 tick");
            return;
        }
        lastMinute = minute;
        try {
            service.mergePending(now);
        } catch (RuntimeException e) {
            // **一轮失败不能让调度停摆**：@Scheduled 的 fixedDelay 在异常后
            // 仍然会继续，但记一条清晰的日志，否则"告警不来了"查不到
            log.error("异常合并轮次失败（下一轮会重试）", e);
        } finally {
            running.set(false);
        }
    }

    /** 供测试观察。 */
    String lastMinuteForTest() {
        return lastMinute;
    }
}
