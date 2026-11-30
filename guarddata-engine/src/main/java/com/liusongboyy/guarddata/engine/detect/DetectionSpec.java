package com.liusongboyy.guarddata.engine.detect;

import com.liusongboyy.guarddata.engine.compare.PeriodCompare;

/**
 * 判定配置。对应 {@code gd_check.detect_json} 的判定部分。
 *
 * <h2>采样容差为什么是参数而不是算法常量</h2>
 *
 * <p>architecture §5.3 给了三张表的数字（计数 4 / 比率 4 / 聚合 3.5），
 * 但那是**默认值不是真理**：M5 灰度期要按真实数据调（issue 06）。
 * 写成参数，调值改配置；写成常量，调值要发版。
 *
 * <h2>WARN 阈值在采样模式下同步抬高</h2>
 *
 * <p>否则会出现"WARN 比 FAIL 更容易触发"的荒谬情况——症状是用户看到一堆 WARN，
 * 而 FAIL 一条没有。见 {@link #warnZ(boolean)}。
 *
 * @param direction                  偏离方向
 * @param zThresholdFull             全量模式的 FAIL z 阈值
 * @param zThresholdSampled          采样模式的 FAIL z 阈值。**不得低于全量阈值**
 * @param zThresholdWarn             全量模式的 WARN z 阈值
 * @param kind                       指标类型
 * @param lowRatioFloor              采样模式下比率类指标的可判定下限（仅 RATIO 用）
 * @param sampledMinDeviation        采样模式下计数类要求的最小绝对偏离
 * @param sampledRatioToleranceFactor 采样模式比率容差倍数（留给 M3 归因用）
 * @param naiveChangeThreshold       NAIVE 模式下"大幅变化"的阈值（0.5 = 50%）
 * @param fixedUpper                 固定上限；null 表示不配。
 *                                   超过即判异常，**不看动态基线**
 * @param fixedLower                 固定下限；null 表示不配
 * @param periodCompare              环比/同比；null 表示不做期间比较
 * @param periodChangeThreshold      期间比较的触发阈值（0.3 = 变化超过 30%）
 * @param periodOffsetDays           参照期相对当前业务时间的偏移天数。
 *                                   0 表示用 {@code periodCompare} 的预设值
 */
public record DetectionSpec(
        Direction direction,
        double zThresholdFull,
        double zThresholdSampled,
        double zThresholdWarn,
        MetricKind kind,
        double lowRatioFloor,
        double sampledMinDeviation,
        double sampledRatioToleranceFactor,
        double naiveChangeThreshold,
        Double fixedUpper,
        Double fixedLower,
        PeriodCompare periodCompare,
        double periodChangeThreshold,
        int periodOffsetDays
) {

    public DetectionSpec {
        if (direction == null) {
            direction = Direction.TWO_SIDED;
        }
        if (kind == null) {
            kind = MetricKind.COUNT;
        }
        if (zThresholdFull <= 0) {
            throw new IllegalArgumentException("全量 z 阈值必须为正：" + zThresholdFull);
        }
        if (zThresholdSampled <= 0) {
            throw new IllegalArgumentException("采样 z 阈值必须为正：" + zThresholdSampled);
        }
        if (zThresholdSampled < zThresholdFull) {
            // 采样只会让判定更保守。反过来说明配置写反了，
            // 而症状是"采样比全量还敏感"——方向反了但看起来一切正常
            throw new IllegalArgumentException(
                    "采样阈值(" + zThresholdSampled + ")不能低于全量阈值(" + zThresholdFull
                            + ")：采样只会让判定更保守");
        }
        if (zThresholdWarn <= 0 || zThresholdWarn >= zThresholdFull) {
            throw new IllegalArgumentException(
                    "WARN 阈值必须落在 (0, FAIL 阈值) 之间，实际 " + zThresholdWarn);
        }
        if (lowRatioFloor < 0) {
            throw new IllegalArgumentException("低比率下限不能为负：" + lowRatioFloor);
        }
        if (sampledMinDeviation < 0) {
            throw new IllegalArgumentException("采样最小偏离不能为负：" + sampledMinDeviation);
        }
        if (naiveChangeThreshold <= 0) {
            throw new IllegalArgumentException("NAIVE 变化阈值必须为正：" + naiveChangeThreshold);
        }
        if (periodChangeThreshold <= 0) {
            throw new IllegalArgumentException(
                    "期间比较阈值必须为正：" + periodChangeThreshold);
        }
        if (periodOffsetDays != 0) {
            PeriodCompare.validateOffset(periodOffsetDays);
        }
        if (fixedUpper != null && fixedLower != null && fixedLower > fixedUpper) {
            throw new IllegalArgumentException(
                    "固定下限（%s）不能大于上限（%s）".formatted(fixedLower, fixedUpper));
        }
    }

    /**
     * 默认：双侧、z 3 / 采样 4 / WARN 2.5、计数类。
     *
     * <p>数字来源：feasibility §2.2（z=3）、§2.3（冷启动 z=4）、
     * architecture §5.3（采样放宽）、需求 §5.3（WARN 2.5）。
     */
    public static DetectionSpec defaults() {
        return new DetectionSpec(Direction.TWO_SIDED, 3.0, 4.0, 2.5,
                MetricKind.COUNT, 0.005, 0.05, 1.5, 0.5, null, null, null, 0.3, 0);
    }

    /**
     * 一天有多少秒。延迟上限按它取整。
     *
     * <p>写死 86400 而不是 {@code Duration.ofDays(1)}：延迟值本身就是
     * {@code TIMESTAMPDIFF(SECOND, ...)} 的结果，两边必须是同一套单位，
     * 用常量能让"单位是秒"这件事在代码里显式可见。
     */
    public static final double SECONDS_PER_DAY = 86_400.0;

    /**
     * 数据延迟用：只看上侧，**并带一个按天推导的硬上限**。
     *
     * <h2>为什么延迟必须有硬上限</h2>
     *
     * <p>与行数下限同一个洞：判定层的动态基线需要 ≥8 个历史点，
     * 冷启动期一律 OBSERVING。而"数据延迟 2 天"是新接入表**最该立刻报警**
     * 的一类问题——它比行数下跌更早发生（先断数、再发现行数异常）。
     *
     * <p>实测踩到：某表断数两天，延迟算出 172800 秒（2 天），
     * 而界面只显示「基线积累中」，什么都没报。
     *
     * <h2>上限为什么是 2 天</h2>
     *
     * <p>延迟的定义是「分区右边界 − 时间列最大值」。对**按天分区**的表，
     * 正常值贴着 1 天（实测：日更表在分区右边界当天算出 86400 秒）。
     * 一天没产出就是 2 天，两天没产出就是 3 天。
     *
     * <p>所以 2 天是分界线：它意味着**至少一整个分区没有数据**，
     * 而"某一整天完全没有数据"不存在合理的业务解释。
     * 比它小的值（如 1.5 天）会在正常的分区产出延迟上误报
     * ——凌晨跑批的表，当天分区本来就还没产出。
     *
     * <h2>为什么是固定值而不是"按分区粒度推导"</h2>
     *
     * <p>本系统的调度粒度就是天（{@code targetDay} 是 {@code LocalDate}、
     * 业务时间偏移单位是天），接入时也不采集"日更还是小时更"
     * （{@code partition_mode} 只有 {@code RANGE} / {@code NONE}）。
     * 没有这个输入就不该假装能推导——那会得到一个看起来聪明、
     * 实际按猜测行动的结果。
     *
     * <p>小时更的表用 2 天上限会**报警偏晚但不会误报**，方向是安全的。
     * 真要做细，应该在接入时问清分区粒度，而不是在这里猜。
     */
    public static DetectionSpec freshnessUpper() {
        return new DetectionSpec(Direction.UPPER, 3.0, 4.0, 2.5,
                MetricKind.COUNT, 0.005, 0.05, 1.5, 0.5,
                2 * SECONDS_PER_DAY, null, null, 0.3, 0);
    }

    /** 空值率用：只看上侧、比率类、真值低于 0.5% 时采样下不判定。 */
    public static DetectionSpec ratioUpper() {
        return new DetectionSpec(Direction.UPPER, 3.0, 4.0, 2.5,
                MetricKind.RATIO, 0.005, 0.05, 1.5, 0.5, null, null, null, 0.3, 0);
    }

    /** 行数用：只看下侧、计数类、采样下还要求偏离 > 5%。 */
    public static DetectionSpec countLower() {
        return new DetectionSpec(Direction.LOWER, 3.0, 4.0, 2.5,
                MetricKind.COUNT, 0.005, 0.05, 1.5, 0.5, null, null, null, 0.3, 0);
    }

    /** 聚合指标（SUM/AVG）用：采样对聚合更稳，容差放得少一些。 */
    public static DetectionSpec aggregate() {
        return new DetectionSpec(Direction.TWO_SIDED, 3.0, 3.5, 2.5,
                MetricKind.AGGREGATE, 0.005, 0.05, 1.5, 0.5, null, null, null, 0.3, 0);
    }

    /** 生效的 FAIL z 阈值。 */
    public double failZ(boolean sampled) {
        return sampled ? zThresholdSampled : zThresholdFull;
    }

    /** 生效的 WARN z 阈值，采样时按 FAIL 的同比例抬高。 */
    public double warnZ(boolean sampled) {
        return sampled ? zThresholdWarn * (zThresholdSampled / zThresholdFull) : zThresholdWarn;
    }

    public DetectionSpec withFixedUpper(Double v) {
        return new DetectionSpec(direction, zThresholdFull, zThresholdSampled, zThresholdWarn,
                kind, lowRatioFloor, sampledMinDeviation, sampledRatioToleranceFactor,
                naiveChangeThreshold, v, fixedLower, periodCompare, periodChangeThreshold, periodOffsetDays);
    }

    /**
     * 配固定上下限。
     *
     * <p>它是**业务硬约束**，不是统计阈值：命中即判异常，不看动态基线。
     * 典型场景是「空值率必须为 0」（upper=0）与「行数不得为 0」（lower=0）。
     * 传 null 表示该侧不约束。
     */
    public DetectionSpec withFixedBounds(Double upper, Double lower) {
        if (upper != null && lower != null && lower > upper) {
            throw new IllegalArgumentException(
                    "固定下限（%s）不能大于上限（%s）——两者都不可能有值满足"
                            .formatted(lower, upper));
        }
        return new DetectionSpec(direction, zThresholdFull, zThresholdSampled, zThresholdWarn,
                kind, lowRatioFloor, sampledMinDeviation, sampledRatioToleranceFactor,
                naiveChangeThreshold, upper, lower, periodCompare, periodChangeThreshold,
                periodOffsetDays);
    }

    /** 配环比/同比（用预设偏移）。{@code threshold} 为触发阈值（0.3 = 变化超过 30%）。 */
    public DetectionSpec withPeriodCompare(PeriodCompare compare, double threshold) {
        return withPeriodCompare(compare, threshold, 0);
    }

    /**
     * 配环比/同比（可选自定义偏移）。
     *
     * @param offsetDays 参照偏移天数；0 表示用 {@code compare} 的预设值
     */
    public DetectionSpec withPeriodCompare(PeriodCompare compare, double threshold,
                                           int offsetDays) {
        if (offsetDays != 0) {
            PeriodCompare.validateOffset(offsetDays);
        }
        return new DetectionSpec(direction, zThresholdFull, zThresholdSampled, zThresholdWarn,
                kind, lowRatioFloor, sampledMinDeviation, sampledRatioToleranceFactor,
                naiveChangeThreshold, fixedUpper, fixedLower, compare, threshold, offsetDays);
    }

    /** 生效的参照偏移天数：自定义优先，否则用预设。 */
    public int effectivePeriodOffsetDays() {
        if (periodCompare == null) {
            return 0;
        }
        return periodOffsetDays != 0 ? periodOffsetDays : periodCompare.defaultOffsetDays();
    }

    public DetectionSpec withDirection(Direction d) {
        return new DetectionSpec(d, zThresholdFull, zThresholdSampled, zThresholdWarn,
                kind, lowRatioFloor, sampledMinDeviation, sampledRatioToleranceFactor,
                naiveChangeThreshold, fixedUpper, fixedLower, periodCompare, periodChangeThreshold, periodOffsetDays);
    }

    public DetectionSpec withKind(MetricKind k) {
        return new DetectionSpec(direction, zThresholdFull, zThresholdSampled, zThresholdWarn,
                k, lowRatioFloor, sampledMinDeviation, sampledRatioToleranceFactor,
                naiveChangeThreshold, fixedUpper, fixedLower, periodCompare, periodChangeThreshold, periodOffsetDays);
    }
}
