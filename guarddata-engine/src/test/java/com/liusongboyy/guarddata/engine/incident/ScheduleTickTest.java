package com.liusongboyy.guarddata.engine.incident;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 检查计划的 tick 判定。
 *
 * <p>「30s 轮询 + 截断到分钟」（chatdata 的 {@code SubscriptionScheduler}）。
 * 为什么不用 {@code TaskScheduler} 动态注册 cron：增删检查时要同步，
 * 而同步漏掉的表现是「新建的检查不生效，要重启服务」——
 * 那是最难被发现的一类失败。
 *
 * <h2>两个必须做对的细节</h2>
 *
 * <ol>
 *   <li><strong>截断到分钟</strong>：30 秒轮询不截断的话，同一个 cron
 *       会在同一分钟内命中两次</li>
 *   <li><strong>{@code next()} 是严格大于</strong>：{@code next(09:00:00)}
 *       返回明天 09:00，今天的被跳过。所以要从"本分钟起点减一秒"往前推</li>
 * </ol>
 */
@DisplayName("检查计划 tick")
class ScheduleTickTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static Instant at(String isoLocal) {
        return java.time.LocalDateTime.parse(isoLocal).atZone(ZONE).toInstant();
    }

    @Test
    void 命中本分钟的cron() {
        assertTrue(ScheduleTick.fires("0 0 6 * * *", at("2026-11-15T06:00:00"), ZONE));
        // 本分钟内的任意时刻都算命中（轮询可能在 06:00:30 到达）
        assertTrue(ScheduleTick.fires("0 0 6 * * *", at("2026-11-15T06:00:29"), ZONE));
        assertTrue(ScheduleTick.fires("0 0 6 * * *", at("2026-11-15T06:00:59"), ZONE));
    }

    @Test
    void 分钟边界前后不串() {
        assertFalse(ScheduleTick.fires("0 0 6 * * *", at("2026-11-15T05:59:59"), ZONE));
        assertFalse(ScheduleTick.fires("0 0 6 * * *", at("2026-11-15T06:01:00"), ZONE));
    }

    @Test
    void 同一分钟多次轮询只算命中一次() {
        // 截断到分钟就是为了这个：30 秒轮询会在一分钟内到两次
        Instant first = at("2026-11-15T06:00:10");
        Instant second = at("2026-11-15T06:00:40");
        assertTrue(ScheduleTick.fires("0 0 6 * * *", first, ZONE));
        assertTrue(ScheduleTick.fires("0 0 6 * * *", second, ZONE),
                "fires() 本身是幂等的；去重由 Scheduler 的 lastTick 负责");
        // 但"本分钟"是同一个，所以 Scheduler 只跑一次
        assertEquals(ScheduleTick.minuteOf(first), ScheduleTick.minuteOf(second));
    }

    @Test
    void 每五分钟的cron() {
        assertTrue(ScheduleTick.fires("0 */5 * * * *", at("2026-11-15T06:05:00"), ZONE));
        assertFalse(ScheduleTick.fires("0 */5 * * * *", at("2026-11-15T06:06:00"), ZONE));
    }

    @Test
    void 每日一次在指定时区判定() {
        // 06:00 Asia/Shanghai = 前一天 22:00 UTC
        Instant utc = java.time.LocalDateTime.parse("2026-11-14T22:00:00")
                .atZone(ZoneId.of("UTC")).toInstant();
        assertTrue(ScheduleTick.fires("0 0 6 * * *", utc, ZONE),
                "按检查配置的时区算，不是服务器时区");
        assertFalse(ScheduleTick.fires("0 0 6 * * *", utc, ZoneId.of("UTC")));
    }

    @Test
    void 时区参数必须显式给出() {
        // 不提供"按系统时区"的重载：服务器时区与用户时区不一致时，
        // 表现为"检查在凌晨三点跑"，而没人会想到去查时区
        assertThrows(IllegalArgumentException.class,
                () -> ScheduleTick.fires("0 0 6 * * *", Instant.now(), null));
    }

    @Test
    void 只接受六段cron带秒() {
        // Spring 的 CronExpression 是 6 段（秒 分 时 日 月 周），
        // 不是 Unix 的 5 段。写 5 段会被 parse 拒绝，而 fires() 返回 false——
        // 表现是"这条检查从来不在计划时刻跑"，且没有任何报错
        assertFalse(ScheduleTick.fires("0 6 * * *", at("2026-11-15T06:00:00"), ZONE),
                "5 段 Unix cron 不被接受，此时必须返回 false 而不是猜");
        assertTrue(ScheduleTick.fires("0 0 6 * * *", at("2026-11-15T06:00:00"), ZONE));
    }

    @Test
    void 非法cron返回false而不是抛异常() {
        // 一条检查的 cron 写错不该让整轮停摆（需求 §6 可用性）
        assertFalse(ScheduleTick.fires("not a cron", at("2026-11-15T06:00:00"), ZONE));
        assertFalse(ScheduleTick.fires(null, at("2026-11-15T06:00:00"), ZONE));
        assertFalse(ScheduleTick.fires("", at("2026-11-15T06:00:00"), ZONE));
    }

    @Test
    void 业务时间按窗口偏移回推() {
        // "每天 06:00 检查昨天分区" → windowOffset=-1
        assertEquals(LocalDate.of(2026, 11, 14),
                ScheduleTick.businessDate(at("2026-11-15T06:00:00"), ZONE, -1));
        // 不偏移就是当天
        assertEquals(LocalDate.of(2026, 11, 15),
                ScheduleTick.businessDate(at("2026-11-15T06:00:00"), ZONE, 0));
    }

    @Test
    void 业务时间用的是检查配置时区的日期() {
        // 06:00 Asia/Shanghai = 前一天 22:00 UTC。按 UTC 取日期会得到前一天，
        // 于是"每天 06:00 检查昨天"变成"检查前天"
        Instant utc = java.time.LocalDateTime.parse("2026-11-14T22:00:00")
                .atZone(ZoneId.of("UTC")).toInstant();
        assertEquals(LocalDate.of(2026, 11, 15),
                ScheduleTick.businessDate(utc, ZONE, 0));
        assertEquals(LocalDate.of(2026, 11, 14),
                ScheduleTick.businessDate(utc, ZoneId.of("UTC"), 0));
    }
}
