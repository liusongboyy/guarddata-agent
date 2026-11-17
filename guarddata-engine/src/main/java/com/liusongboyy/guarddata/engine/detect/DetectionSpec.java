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
 * @param fixedUpper                 固定上限；null 表示不配
 * @param periodCompare              环比/同比；null 表示不做期间比较
 * @param periodChangeThreshold      期间比较的触发阈值（0.3 = 变化超过 30%）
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
        PeriodCompare periodCompare,
        double periodChangeThreshold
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
    }

    /**
     * 默认：双侧、z 3 / 采样 4 / WARN 2.5、计数类。
     *
     * <p>数字来源：feasibility §2.2（z=3）、§2.3（冷启动 z=4）、
     * architecture §5.3（采样放宽）、需求 §5.3（WARN 2.5）。
     */
    public static DetectionSpec defaults() {
        return new DetectionSpec(Direction.TWO_SIDED, 3.0, 4.0, 2.5,
                MetricKind.COUNT, 0.005, 0.05, 1.5, 0.5, null, null, 0.3);
    }

    /** 空值率用：只看上侧、比率类、真值低于 0.5% 时采样下不判定。 */
    public static DetectionSpec ratioUpper() {
        return new DetectionSpec(Direction.UPPER, 3.0, 4.0, 2.5,
                MetricKind.RATIO, 0.005, 0.05, 1.5, 0.5, null, null, 0.3);
    }

    /** 行数用：只看下侧、计数类、采样下还要求偏离 > 5%。 */
    public static DetectionSpec countLower() {
        return new DetectionSpec(Direction.LOWER, 3.0, 4.0, 2.5,
                MetricKind.COUNT, 0.005, 0.05, 1.5, 0.5, null, null, 0.3);
    }

    /** 聚合指标（SUM/AVG）用：采样对聚合更稳，容差放得少一些。 */
    public static DetectionSpec aggregate() {
        return new DetectionSpec(Direction.TWO_SIDED, 3.0, 3.5, 2.5,
                MetricKind.AGGREGATE, 0.005, 0.05, 1.5, 0.5, null, null, 0.3);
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
                naiveChangeThreshold, v, periodCompare, periodChangeThreshold);
    }

    /** 配环比/同比。{@code threshold} 为触发阈值（0.3 = 变化超过 30%）。 */
    public DetectionSpec withPeriodCompare(PeriodCompare compare, double threshold) {
        return new DetectionSpec(direction, zThresholdFull, zThresholdSampled, zThresholdWarn,
                kind, lowRatioFloor, sampledMinDeviation, sampledRatioToleranceFactor,
                naiveChangeThreshold, fixedUpper, compare, threshold);
    }

    public DetectionSpec withDirection(Direction d) {
        return new DetectionSpec(d, zThresholdFull, zThresholdSampled, zThresholdWarn,
                kind, lowRatioFloor, sampledMinDeviation, sampledRatioToleranceFactor,
                naiveChangeThreshold, fixedUpper, periodCompare, periodChangeThreshold);
    }

    public DetectionSpec withKind(MetricKind k) {
        return new DetectionSpec(direction, zThresholdFull, zThresholdSampled, zThresholdWarn,
                k, lowRatioFloor, sampledMinDeviation, sampledRatioToleranceFactor,
                naiveChangeThreshold, fixedUpper, periodCompare, periodChangeThreshold);
    }
}
