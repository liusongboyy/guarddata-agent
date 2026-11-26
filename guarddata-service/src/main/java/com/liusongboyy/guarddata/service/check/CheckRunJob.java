package com.liusongboyy.guarddata.service.check;

import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;

/**
 * Quartz 调起来执行一条检查。
 *
 * <h2>{@code @DisallowConcurrentExecution} 是必须的</h2>
 *
 * <p>Quartz 默认允许同一个 Job 并发跑——一条检查跑 60 秒而 cron 是每分钟时，
 * 第二分钟的触发会在第一条还没结束时开始。两条同时打同一个业务库，
 * 而那正是本项目最忌讳的事（监控拖垮被监控系统）。
 *
 * <p>加了它之后，Quartz 会把后续触发**排队**而不是并发，
 * 与"宁可晚几分钟"同一个取舍。
 *
 * <h2>JobData 里只放最少的东西</h2>
 *
 * <p>只放 {@code checkId}。业务日期由检查自己的 {@code windowOffset}
 * 在运行时算——把它固化进 JobData 会让"改了窗口配置但不生效"，
 * 因为 Quartz 表里的 JobData 是**保存那一刻的快照**。
 *
 * <h2>失败不让 Quartz 停摆</h2>
 *
 * <p>这里 try/catch 而不是抛出去：Quartz 会把抛出的异常记进日志并继续调度，
 * 但它也会标记这次执行为失败，累计到阈值可能触发 misfire 策略。
 * 我们要的是"这一条失败了，下一分钟照常再试"——那由下一轮触发自然发生。
 */
@DisallowConcurrentExecution
public class CheckRunJob implements Job {

    private static final Logger log = LoggerFactory.getLogger(CheckRunJob.class);

    /** JobDataMap 里 checkId 的键。 */
    public static final String KEY_CHECK_ID = "checkId";

    /**
     * 由 {@code AutowiringSpringBeanJobFactory} 注入。
     *
     * <p><b>必须标 {@code @Autowired}。</b>它的注入方式是
     * {@code AutowireCapableBeanFactory.autowireBean()}——那个方法只处理
     * 标注了注入注解的成员，**不会**因为"有一个单参数的 setter"就自动调用它。
     *
     * <p>不标的话：Job 照常每分钟执行（Quartz 那边完全正常），
     * 但 runner 永远是 null，于是每次都打一条「未注入」的 ERROR 然后返回。
     * 症状是"调度在跑但不执行检查"，而 Quartz 的日志里看不出问题——
     * 实测踩到过。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CheckRunService runner;

    public void setRunner(CheckRunService runner) {
        this.runner = runner;
    }

    @Override
    public void execute(JobExecutionContext context) {
        long checkId;
        try {
            checkId = context.getMergedJobDataMap().getLong(KEY_CHECK_ID);
        } catch (RuntimeException e) {
            log.error("任务 {} 缺少 checkId，跳过执行", context.getJobDetail().getKey());
            return;
        }

        if (runner == null) {
            // 装配没走对。说清是配置问题，而不是记一条"执行失败"
            log.error("CheckRunJob 未注入 CheckRunService，检查 {} 无法执行",
                    checkId);
            return;
        }

        try {
            // targetDay = null → runOnce 按检查自己的 windowOffset 算
            var r = runner.runOnce(checkId, (LocalDate) null);
            log.info("Quartz 执行检查 id={} status={} 业务时间={}",
                    checkId, r.status(), r.ts());
        } catch (RuntimeException e) {
            // **不抛**：抛出去会让 Quartz 标记这次执行失败，
            // 而"这一条检查配错了"不该影响调度器对其它检查的调度
            log.warn("Quartz 执行检查 id={} 失败（下一轮照常重试）：{}",
                    checkId, e.getMessage());
        }
    }
}
