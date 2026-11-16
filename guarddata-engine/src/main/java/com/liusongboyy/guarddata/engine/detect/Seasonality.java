package com.liusongboyy.guarddata.engine.detect;

/**
 * 周期粒度：按什么分桶。
 *
 * <p>分桶是必须的（feasibility §2.2 第三个坑）：周一与周六的行数天然不同，
 * 全局基线下每个周一都是异常。
 *
 * <p>首版只有日粒度。小时粒度（{@code dow*24+hour}）等真有分钟级指标再加——
 * 提前加上会让分桶键从这个枚举里长出去，而每个消费方都要跟着改。
 */
public enum Seasonality {
    /** 不分桶。历史点不够两个完整周期时的唯一选择。 */
    NONE,
    /** 按星期几分桶（1-7）。日粒度指标用这个。 */
    DAILY
}
