package com.liusongboyy.guarddata.engine.incident;

import org.springframework.scheduling.support.CronExpression;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 检查计划的 tick 判定（需求 F2.10）。
 *
 * <h2>30s 轮询 + 截断到分钟，不用动态 cron</h2>
 *
 * <p>{@code TaskScheduler} 的动态注册在检查增删时要同步，而同步漏掉的
 * 表现是「新建的检查不生效，要重启服务」——那是最难被发现的一类失败
 * （chatdata 的 {@code SubscriptionScheduler} 注释里有完整论述）。
 *
 * <h2>两个必须做对的细节</h2>
 *
 * <ol>
 *   <li><strong>截断到分钟</strong>：30 秒轮询不截断的话，同一个 cron
 *       会在同一分钟内命中两次，用户收到两条一样的卡片</li>
 *   <li><strong>{@code next()} 是严格大于</strong>：{@code next(09:00:00)}
 *       返回明天 09:00，今天的被跳过。所以从"本分钟起点减一秒"往前推</li>
 * </ol>
 *
 * <h2>为什么时区必须显式传</h2>
 *
 * <p>不提供"按系统时区"的重载。服务器时区与用户时区不一致时，
 * 表现为"检查在凌晨三点跑"，而没人会想到去查时区。
 */
public final class ScheduleTick {

    private ScheduleTick() {
    }

    /**
     * 在给定时刻是否命中 cron。
     *
     * @param cron 标准 5 段 cron（Spring 的 {@link CronExpression} 支持 6 段带秒）
     * @param at   时刻
     * @param zone 检查配置的时区
     * @return 命中为 true；cron 非法或为空时返回 false（**不抛**——
     *         一条检查的 cron 写错不该让整轮停摆，需求 §6 可用性）
     */
    public static boolean fires(String cron, Instant at, ZoneId zone) {
        if (zone == null) {
            throw new IllegalArgumentException("时区必须显式给出——用系统时区会让检查在错的时刻跑");
        }
        if (cron == null || cron.isBlank() || at == null) {
            return false;
        }
        try {
            ZonedDateTime minuteStart = at.atZone(zone).truncatedTo(ChronoUnit.MINUTES);
            // next() 严格大于：从"本分钟起点减一秒"往前推，得到的就是本分钟内的那次触发
            ZonedDateTime next = CronExpression.parse(cron).next(minuteStart.minusSeconds(1));
            if (next == null) {
                return false;
            }
            return next.truncatedTo(ChronoUnit.MINUTES).equals(minuteStart);
        } catch (RuntimeException e) {
            // 非法 cron：记不记日志由调用方决定（这里保持纯函数）
            return false;
        }
    }

    /** 把时刻截到分钟。Scheduler 用它做"本分钟是否已跑过"的去重。 */
    public static Instant minuteOf(Instant at) {
        return at.truncatedTo(ChronoUnit.MINUTES);
    }

    /**
     * 这次执行要查哪个业务日期。
     *
     * <p>"每天 06:00 检查昨天分区" → {@code offset = -1}。
     *
     * <p><strong>按检查配置的时区取日期，不是系统时区。</strong>
     * 06:00 Asia/Shanghai 的 UTC 时刻是前一天 22:00——按 UTC 取日期
     * 会让"检查昨天"变成"检查前天"，而数据看起来"延迟了一天"。
     *
     * @param at     触发时刻
     * @param zone   检查配置的时区
     * @param offset 相对今天的偏移天数；负数往过去
     */
    public static LocalDate businessDate(Instant at, ZoneId zone, int offset) {
        if (at == null) {
            throw new IllegalArgumentException("触发时刻不能为空");
        }
        if (zone == null) {
            throw new IllegalArgumentException("时区必须显式给出");
        }
        return at.atZone(zone).toLocalDate().plusDays(offset);
    }
}
