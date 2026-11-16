package com.liusongboyy.guarddata.engine.detect;

/**
 * 算基线用的输入配置。对应 {@code gd_check.detect_json} 里与基线相关的部分。
 *
 * <h2>为什么最小容差是参数而不是常量</h2>
 *
 * <p>feasibility §2.2 的原话：「这个兜底本身会被滥用成"放宽灵敏度"，
 * 所以要显式配、并记录用了哪个」。写成 {@link #defaults()} 里的默认值，
 * 调用方可以覆盖；而算法里不再出现裸的 {@code 0.005} 字面量——
 * 那样调值要改代码，且改完没人知道改了什么。
 *
 * <h2>这里没有 z 阈值</h2>
 *
 * <p>阈值属于<b>判定</b>而不属于<b>基线</b>：基线回答"平时是多少、波动多大"，
 * 判定回答"这次算不算异常"。所以阈值在 {@link DetectionSpec}。
 * 两个类各存一份会让配置出现两个真相源——谁配了 A=3 而 B=4 时，A 静默说谎。
 *
 * @param mode                 模式；{@link BaselineMode#AUTO} 按历史点数自动选
 * @param minRelativeTolerance MAD=0 时的相对容差（乘中心值的绝对值）
 * @param absoluteFloor        MAD=0 且中心值很小时的下限（相对容差乘 0 仍是 0）
 * @param seasonality          分桶粒度
 * @param minHistoryForMad     用 MAD 所需的最少历史点数
 * @param minBucketSize        分桶后桶内的最少点数；不足则退回全局 MAD
 * @param currentSampleRatio   当前期的采样比例；null 表示全量当期
 */
public record BaselineSpec(
        BaselineMode mode,
        double minRelativeTolerance,
        double absoluteFloor,
        Seasonality seasonality,
        int minHistoryForMad,
        int minBucketSize,
        Double currentSampleRatio
) {

    public BaselineSpec {
        if (mode == null) {
            mode = BaselineMode.AUTO;
        }
        if (seasonality == null) {
            seasonality = Seasonality.NONE;
        }
        if (minRelativeTolerance < 0) {
            throw new IllegalArgumentException("最小相对容差不能为负：" + minRelativeTolerance);
        }
        if (absoluteFloor <= 0) {
            throw new IllegalArgumentException("绝对容差下限必须为正：" + absoluteFloor);
        }
        if (minHistoryForMad < 2) {
            // 少于 2 点的 MAD 恒为 0，兜底容差会变成唯一判据——那不是基线
            throw new IllegalArgumentException("MAD 至少需要 2 个历史点，实际 " + minHistoryForMad);
        }
        if (minBucketSize < 2) {
            throw new IllegalArgumentException("桶内至少需要 2 个点，实际 " + minBucketSize);
        }
        if (currentSampleRatio != null && (currentSampleRatio <= 0 || currentSampleRatio >= 1)) {
            throw new IllegalArgumentException(
                    "当期采样比例必须落在 (0,1)，全量请传 null，实际 " + currentSampleRatio);
        }
    }

    /**
     * 默认配置。
     *
     * <p>各默认值的依据：
     * <ul>
     *   <li>{@code minRelativeTolerance=0.005} —— 需求 §5.2 的"最小容差 0.5%"</li>
     *   <li>{@code absoluteFloor=1.0} —— 中心值为 0 时的兜底，取 1 个计数单位</li>
     *   <li>{@code minHistoryForMad=8} —— feasibility §2.3 的降级阶梯</li>
     *   <li>{@code minBucketSize=4} —— 28 点分 7 桶平均每桶 4 点；
     *       不足 4 点的 median/MAD 不该拿来判定</li>
     * </ul>
     *
     * <p>这些数字**都要在 M5 用真实数据校准**（issue 06），此处只是起点。
     */
    public static BaselineSpec defaults() {
        return new BaselineSpec(BaselineMode.AUTO, 0.005, 1.0, Seasonality.DAILY, 8, 4, null);
    }

    public BaselineSpec withMode(BaselineMode newMode) {
        return new BaselineSpec(newMode, minRelativeTolerance, absoluteFloor, seasonality,
                minHistoryForMad, minBucketSize, currentSampleRatio);
    }

    public BaselineSpec withSampleRatio(Double ratio) {
        return new BaselineSpec(mode, minRelativeTolerance, absoluteFloor, seasonality,
                minHistoryForMad, minBucketSize, ratio);
    }
}
