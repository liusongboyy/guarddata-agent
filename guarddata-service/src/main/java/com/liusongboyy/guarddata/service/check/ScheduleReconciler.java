package com.liusongboyy.guarddata.service.check;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 启动时把数据库里的检查对账成 Quartz 的 Job/Trigger。
 *
 * <h2>为什么必须有这一步</h2>
 *
 * <p>{@code gd_check} 是配置的事实来源，Quartz 表是它的**投影**。
 * 而投影会漂移：
 *
 * <ul>
 *   <li>服务停着的时候有人直接改了库</li>
 *   <li>上次保存时 Quartz 同步失败（{@code CheckScheduleService.sync}
 *       只记日志不抛，见那边的说明）</li>
 *   <li>Quartz 表被清过但 gd_check 还在</li>
 * </ul>
 *
 * <p>不重建投影的话，症状是「检查配了但不跑」，而配置看起来完全正常。
 *
 * <h2>为什么是启动时而不是定时对账</h2>
 *
 * <p>定时对账会与保存路径竞争（同一时刻一边在写一边在对账）。
 * 启动时做一次，加上"每次保存都同步"就够了——两处覆盖了所有正常路径，
 * 而异常的漂移只可能发生在停机期间。
 *
 * <h2>失败不拦启动</h2>
 *
 * <p>对账失败时服务仍要起来：检查照常可以手工执行，
 * 判定与告警都不依赖调度器。拦启动等于因为"调度没同步"让整个产品不可用。
 */
@Component
@ConditionalOnProperty(name = "guarddata.check.scheduler-enabled", havingValue = "true")
public class ScheduleReconciler implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ScheduleReconciler.class);

    private final CheckScheduleService schedules;

    public ScheduleReconciler(CheckScheduleService schedules) {
        this.schedules = schedules;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            var r = schedules.reconcile();
            log.info("调度初始化完成：{} 条检查已注册，{} 个孤儿 Job 已清理",
                    r.synced(), r.orphansRemoved());
        } catch (RuntimeException e) {
            // 不抛：调度坏了不该让整个服务起不来
            log.error("调度初始化失败（服务继续启动，检查仍可手工执行）：{}", e.getMessage(), e);
        }
    }
}
