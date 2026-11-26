package com.liusongboyy.guarddata.service.check;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerKey;
import org.quartz.CronTrigger;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 计划同步到 Quartz。
 *
 * <p>这一层的错误方向是「配置改了但调度没变」——那不报错，
 * 只是检查按旧计划跑，而人以为自己改生效了。
 */
@DisplayName("Quartz 计划同步")
class CheckScheduleServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private CheckScheduleService service(Scheduler scheduler) {
        return new CheckScheduleService(scheduler, JSON, mock(CheckMapper.class));
    }

    @Test
    @DisplayName("★ 同步时用检查的 cron 与时区建 Trigger")
    void syncUsesCronAndTimezone() throws SchedulerException {
        Scheduler scheduler = mock(Scheduler.class);
        when(scheduler.checkExists(any(org.quartz.JobKey.class))).thenReturn(false);

        service(scheduler).sync(42,
                "{\"cron\":\"0 30 8 * * *\",\"timezone\":\"Asia/Shanghai\",\"windowOffset\":-7}",
                true);

        var triggerCaptor = org.mockito.ArgumentCaptor.forClass(org.quartz.Trigger.class);
        verify(scheduler).scheduleJob(any(org.quartz.JobDetail.class), triggerCaptor.capture());

        CronTrigger t = (CronTrigger) triggerCaptor.getValue();
        assertEquals("0 30 8 * * ?", t.getCronExpression(),
                "Spring 的 * * * 要转成 Quartz 的 * * ?");
        assertEquals("Asia/Shanghai", t.getTimeZone().getID());
        assertEquals("trigger-42", t.getKey().getName());
        // windowOffset 不进 Trigger——它在运行时由检查自己算
        verify(scheduler, never()).pauseTrigger(any(TriggerKey.class));
    }

    @Test
    @DisplayName("★ 已有 Trigger 时用 rescheduleJob，不删 Job")
    void reschedulesExistingTrigger() throws SchedulerException {
        Scheduler scheduler = mock(Scheduler.class);
        // Trigger 已存在
        when(scheduler.checkExists(any(org.quartz.JobKey.class))).thenReturn(false);
        when(scheduler.checkExists(any(TriggerKey.class))).thenReturn(true);

        service(scheduler).sync(7, "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Asia/Shanghai\"}", true);

        // **不能 deleteJob**：那一刻 Job 可能正被 Worker 执行，
        // 删了之后 scheduleJob 会静默失败
        verify(scheduler, never()).deleteJob(any(org.quartz.JobKey.class));
        // **不能 addJob**：Quartz 要求单独 add 的 Job 必须 durable，
        // 而 durable Job 在没有 Trigger 时会永久驻留。JobData 里只有 checkId，不需要更新
        verify(scheduler, never()).addJob(any(org.quartz.JobDetail.class), anyBoolean());
        verify(scheduler).rescheduleJob(any(TriggerKey.class), any(org.quartz.Trigger.class));
    }

    @Test
    @DisplayName("停用的检查：Job 建出来但立刻暂停")
    void disabledCheckIsPaused() throws SchedulerException {
        Scheduler scheduler = mock(Scheduler.class);
        when(scheduler.checkExists(any(org.quartz.JobKey.class))).thenReturn(false);

        service(scheduler).sync(9, "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Asia/Shanghai\"}", false);

        verify(scheduler).pauseTrigger(argThat(k -> k.getName().equals("trigger-9")));
    }

    @Test
    @DisplayName("★ 坏时区 → 回落默认，不抛")
    void badTimezoneFallsBack() throws SchedulerException {
        Scheduler scheduler = mock(Scheduler.class);
        when(scheduler.checkExists(any(org.quartz.JobKey.class))).thenReturn(false);

        assertDoesNotThrow(() -> service(scheduler).sync(1,
                "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Mars/Olympus\"}", true));

        var captor = org.mockito.ArgumentCaptor.forClass(org.quartz.Trigger.class);
        verify(scheduler).scheduleJob(any(org.quartz.JobDetail.class), captor.capture());
        assertEquals("Asia/Shanghai", ((CronTrigger) captor.getValue()).getTimeZone().getID());
    }

    @Test
    @DisplayName("★ Spring 的 * * * 转成 Quartz 的 * * ?")
    void convertsToQuartzCron() {
        assertEquals("0 30 8 * * ?", CheckScheduleService.toQuartzCron("0 30 8 * * *"));
        // 周有值、日是 * → 日改 ?
        assertEquals("0 0 6 ? * MON", CheckScheduleService.toQuartzCron("0 0 6 * * MON"),
                "Quartz 不接受日与周同时指定");
        // 日有值、周是 * → 周改 ?
        assertEquals("0 0 6 1 * ?", CheckScheduleService.toQuartzCron("0 0 6 1 * *"));
        // 已经是 ? 的原样返回
        assertEquals("0 30 6 * * ?", CheckScheduleService.toQuartzCron("0 30 6 * * ?"));
        // 两个都指定 → 保留日，周改 ?
        assertEquals("0 0 6 15 * ?", CheckScheduleService.toQuartzCron("0 0 6 15 * MON"));
    }

    @Test
    @DisplayName("没有 scheduleJson → 用默认每天 06:00")
    void missingScheduleUsesDefault() {
        var s = service(mock(Scheduler.class)).parse(null);
        assertEquals("0 0 6 * * ?", s.cron(), "默认值也要是 Quartz 能接受的写法");
        assertEquals("Asia/Shanghai", s.zone());
    }

    @Test
    @DisplayName("★ Quartz 同步失败不抛（配置已经落库，调度可以补）")
    void syncFailureDoesNotThrow() throws SchedulerException {
        Scheduler scheduler = mock(Scheduler.class);
        when(scheduler.checkExists(any(org.quartz.JobKey.class))).thenReturn(false);
        doThrow(new SchedulerException("DB down"))
                .when(scheduler).scheduleJob(any(), any());

        assertDoesNotThrow(() -> service(scheduler).sync(5,
                "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Asia/Shanghai\"}", true));
    }

    @Test
    @DisplayName("删除时清掉 Quartz 的 Job")
    void removeDeletesJob() throws SchedulerException {
        Scheduler scheduler = mock(Scheduler.class);
        when(scheduler.deleteJob(any(org.quartz.JobKey.class))).thenReturn(true);

        service(scheduler).remove(3);

        verify(scheduler).deleteJob(argThat(k -> k.getName().equals("check-3")));
    }
}
