package com.liusongboyy.guarddata.engine.incident;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 冷却期判定（需求 F4.4 / 验收 A10）。**纯函数。**
 *
 * <p>「同一检查**同类**异常在 N 小时内只推一次」。
 *
 * <h2>防的是告警风暴，而不只是"少发几条"</h2>
 *
 * <p>告警风暴的直接后果是用户静音，**静音之后真异常也看不见**。
 * 所以冷却期是产品能不能用的问题，不是体验优化。
 *
 * <h2>冷却只挡推送，不挡记录</h2>
 *
 * <p>事件本身在冷却期内继续更新（异常计数、时间窗、严重度）。
 * 挡住记录的话，"这个异常持续了 6 小时"这个事实就丢了——
 * 而那正是判断"要不要现在处理"的关键信息。
 *
 * <h2>为什么按"检查 + 类型"而不是只按检查</h2>
 *
 * <p>一条检查可能报两种完全不同的异常：行数掉一半（数据没进来）
 * 与行数涨十倍（重复加载）。前者刚推过不该压住后者——它们不是同一件事。
 * 但也不能按具体数值分，那样每期都是新类型，冷却永不生效。
 */
public final class CooldownPolicy {

    private CooldownPolicy() {
    }

    /**
     * 冷却的隔离键。
     *
     * @param checkId 检查 id
     * @param kind    异常类型
     */
    public record Key(long checkId, AnomalyKind kind) {
        public Key {
            if (checkId <= 0) {
                throw new IllegalArgumentException("冷却键的检查 id 必须为正：" + checkId);
            }
            if (kind == null) {
                // null 会让所有 null 类型的异常共用同一个冷却槽——
                // 表现是"一条检查推过之后，别的检查的异常也推不出来"
                throw new IllegalArgumentException("冷却键必须带异常类型");
            }
        }
    }

    /**
     * 这次要不要推送。
     *
     * @param key      隔离键
     * @param lastPush 上一次推送该键的时间；从未推过为 {@code null}
     * @param now      当前时间
     * @param cooldown 冷却时长；{@link Duration#ZERO} 表示关闭冷却（显式配置）
     * @throws IllegalArgumentException 冷却时长为负
     */
    public static boolean shouldPush(Key key, LocalDateTime lastPush, LocalDateTime now,
                                     Duration cooldown) {
        if (key == null) {
            throw new IllegalArgumentException("冷却键不能为空");
        }
        if (now == null) {
            throw new IllegalArgumentException("当前时间不能为空");
        }
        if (cooldown == null || cooldown.isNegative()) {
            throw new IllegalArgumentException("冷却时长不能为负：" + cooldown);
        }
        if (lastPush == null) {
            return true;
        }
        if (cooldown.isZero()) {
            return true;
        }
        // 上次推送时间在未来：时钟回拨或多实例时钟漂移。
        // 按"不推"处理——放过它会让这条检查在很长时间内都不推
        // （要等到现实时间追上那个未来时间戳）
        if (lastPush.isAfter(now)) {
            return false;
        }
        return !now.isBefore(lastPush.plus(cooldown));
    }
}
