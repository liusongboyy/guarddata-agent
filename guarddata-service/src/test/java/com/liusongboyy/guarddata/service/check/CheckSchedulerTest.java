package com.liusongboyy.guarddata.service.check;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/**
 * 检查调度。
 *
 * <p>它把 cron 从"只展示"变成"真的会跑"。三类错误方向都很隐蔽：
 * 重复执行（同一分钟跑两遍）、漏执行（cron 判错）、一条坏了全停。
 */
@DisplayName("检查调度")
class CheckSchedulerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static CheckRow check(long id, String scheduleJson) {
        return new CheckRow(id, 1, "检查" + id, "TABLE", null,
                "{\"type\":\"ROW_COUNT\"}", "{\"mode\":\"AUTO\"}", "口径",
                "FAIL", scheduleJson, null, true, "SUGGESTED");
    }

    private CheckScheduler scheduler(CheckMapper mapper, CheckRunService runner) {
        return new CheckScheduler(mapper, runner, JSON, true);
    }

    @Test
    @DisplayName("★ 命中 cron 且当天未跑过 → 执行")
    void runsWhenCronFiresAndNotDone() {
        CheckMapper mapper = mock(CheckMapper.class);
        CheckRunService runner = mock(CheckRunService.class);

        // 每天 06:00
        when(mapper.selectAllEnabled()).thenReturn(
                List.of(check(1, "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Asia/Shanghai\",\"windowOffset\":-1}")));
        when(mapper.countRunsAt(anyLong(), any())).thenReturn(0);

        // 2026-11-26 06:00 Asia/Shanghai = 2025-11-25T22:00Z（这里用相对时刻构造）
        var zone = java.time.ZoneId.of("Asia/Shanghai");
        Instant at = LocalDate.of(2026, 11, 26).atTime(6, 0).atZone(zone).toInstant();

        int ran = scheduler(mapper, runner).runDueChecks(at);

        assertEquals(1, ran);
        // 业务日期应当是 11-25（windowOffset = -1）
        verify(runner).runOnce(1L, LocalDate.of(2026, 11, 25));
    }

    @Test
    @DisplayName("★ 当天已跑过 → 跳过（多实例去重的唯一依据）")
    void skipsWhenAlreadyRun() {
        CheckMapper mapper = mock(CheckMapper.class);
        CheckRunService runner = mock(CheckRunService.class);

        when(mapper.selectAllEnabled()).thenReturn(
                List.of(check(1, "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Asia/Shanghai\",\"windowOffset\":-1}")));
        when(mapper.countRunsAt(anyLong(), any())).thenReturn(1);

        var zone = java.time.ZoneId.of("Asia/Shanghai");
        Instant at = LocalDate.of(2026, 11, 26).atTime(6, 0).atZone(zone).toInstant();

        int ran = scheduler(mapper, runner).runDueChecks(at);

        assertEquals(0, ran);
        verify(runner, never()).runOnce(anyLong(), any());
    }

    @Test
    @DisplayName("★ 一条检查失败 → 其余照常执行")
    void oneFailureDoesNotStopOthers() {
        CheckMapper mapper = mock(CheckMapper.class);
        CheckRunService runner = mock(CheckRunService.class);

        when(mapper.selectAllEnabled()).thenReturn(List.of(
                check(1, "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Asia/Shanghai\"}"),
                check(2, "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Asia/Shanghai\"}")));
        when(mapper.countRunsAt(anyLong(), any())).thenReturn(0);
        when(runner.runOnce(eq(1L), any()))
                .thenThrow(new IllegalStateException("SQL 写错了"));

        var zone = java.time.ZoneId.of("Asia/Shanghai");
        Instant at = LocalDate.of(2026, 11, 26).atTime(6, 0).atZone(zone).toInstant();

        int ran = scheduler(mapper, runner).runDueChecks(at);

        assertEquals(1, ran, "第 2 条应当照常执行");
        verify(runner).runOnce(eq(2L), any());
    }

    @Test
    @DisplayName("★ windowOffset 生效：前一周的配置查的是 7 天前")
    void windowOffsetIsApplied() {
        CheckMapper mapper = mock(CheckMapper.class);
        CheckRunService runner = mock(CheckRunService.class);

        when(mapper.selectAllEnabled()).thenReturn(
                List.of(check(1, "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Asia/Shanghai\",\"windowOffset\":-7}")));
        when(mapper.countRunsAt(anyLong(), any())).thenReturn(0);

        var zone = java.time.ZoneId.of("Asia/Shanghai");
        Instant at = LocalDate.of(2026, 11, 26).atTime(6, 0).atZone(zone).toInstant();

        scheduler(mapper, runner).runDueChecks(at);

        verify(runner).runOnce(1L, LocalDate.of(2026, 11, 19));
    }

    @Test
    @DisplayName("cron 未命中 → 不执行")
    void doesNotRunWhenCronDoesNotFire() {
        CheckMapper mapper = mock(CheckMapper.class);
        CheckRunService runner = mock(CheckRunService.class);

        when(mapper.selectAllEnabled()).thenReturn(
                List.of(check(1, "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Asia/Shanghai\"}")));

        var zone = java.time.ZoneId.of("Asia/Shanghai");
        // 05:00 不是 06:00
        Instant at = LocalDate.of(2026, 11, 26).atTime(5, 0).atZone(zone).toInstant();

        assertEquals(0, scheduler(mapper, runner).runDueChecks(at));
        verify(runner, never()).runOnce(anyLong(), any());
    }

    @Test
    @DisplayName("没有 scheduleJson 的老记录 → 用默认计划（不静默不跑）")
    void missingScheduleUsesDefault() {
        CheckMapper mapper = mock(CheckMapper.class);
        CheckRunService runner = mock(CheckRunService.class);

        when(mapper.selectAllEnabled()).thenReturn(List.of(check(1, null)));
        when(mapper.countRunsAt(anyLong(), any())).thenReturn(0);

        var zone = java.time.ZoneId.of("Asia/Shanghai");
        Instant at = LocalDate.of(2026, 11, 26).atTime(6, 0).atZone(zone).toInstant();

        assertEquals(1, scheduler(mapper, runner).runDueChecks(at),
                "老数据没有计划时该按默认每天 06:00 跑，而不是永远不跑");
    }

    @Test
    @DisplayName("错误的时区 → 回落默认时区，不抛")
    void badTimezoneFallsBack() {
        CheckMapper mapper = mock(CheckMapper.class);
        CheckRunService runner = mock(CheckRunService.class);

        when(mapper.selectAllEnabled()).thenReturn(
                List.of(check(1, "{\"cron\":\"0 0 6 * * *\",\"timezone\":\"Mars/Olympus\"}")));
        when(mapper.countRunsAt(anyLong(), any())).thenReturn(0);

        var zone = java.time.ZoneId.of("Asia/Shanghai");
        Instant at = LocalDate.of(2026, 11, 26).atTime(6, 0).atZone(zone).toInstant();

        assertDoesNotThrow(() -> scheduler(mapper, runner).runDueChecks(at));
    }

    @Test
    @DisplayName("读检查列表失败 → 返回 0，不抛")
    void listFailureDoesNotThrow() {
        CheckMapper mapper = mock(CheckMapper.class);
        CheckRunService runner = mock(CheckRunService.class);
        when(mapper.selectAllEnabled()).thenThrow(new IllegalStateException("DB down"));

        assertDoesNotThrow(() -> scheduler(mapper, runner).runDueChecks(Instant.now()));
    }
}
