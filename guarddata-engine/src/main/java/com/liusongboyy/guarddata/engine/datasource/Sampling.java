package com.liusongboyy.guarddata.engine.datasource;

import java.util.Locale;

/**
 * 采样策略：**用哪种方式取一个随机子集**。
 *
 * <h2>为什么不是简单的 {@code LIMIT N}</h2>
 *
 * <p>ADR-0003 里列了这条风险，但它太容易被绕过，所以写在这里并做成类型：
 *
 * <blockquote>
 * {@code LIMIT 100000} 拿到的是**前 10 万行**——如果表按时间顺序写入，
 * 样本就是"最早的那批"。这会让分布类指标系统性失真，
 * 而失真的方向是可预测的（永远偏向早期数据），所以看起来"很稳定"，
 * 更难被发现。
 * </blockquote>
 *
 * <p>故采样方式必须显式声明，且 {@link #predicate} 只对外暴露
 * "生成一个随机化谓词的 SQL 片段"这一种形态——调用方没有机会自己写 {@code LIMIT}。
 *
 * <h2>为什么不用 {@code RAND()}</h2>
 *
 * <p>{@code WHERE RAND() < p} 在 MySQL 上要对**每一行**求值，
 * 大表上比全表扫描还慢。而按主键取模 {@code MOD(id, n) = 0} 走索引，
 * 但它要求主键分布均匀——主键是自增 ID 时它均匀，是哈希值时也均匀，
 * 是业务主键（如按地区编码）时就可能有偏。
 *
 * <p>所以两种都提供，并且**要求调用方显式选择**：
 * 选择本身就是一次"我确认过主键分布均匀"的判断。默认值给
 * {@link Mode#HASH_PRIMARY_KEY}（快且通常均匀），但接入向导里要展示这个选择。
 */
public record Sampling(Mode mode, int denominator, String keyColumn) {

    /**
     * 采样方式。
     */
    public enum Mode {
        /**
         * 不采样：全表扫描（受时间分区裁剪约束）。
         * **必须显式选择**，不能是默认值——见 ADR-0003 后果节。
         */
        FULL,
        /**
         * 按主键取模：{@code MOD(<key>, n) = 0}。
         * 走索引，快；要求主键分布均匀。
         */
        HASH_PRIMARY_KEY,
        /**
         * 随机函数：{@code RAND() < 1/n}。
         * 无偏但慢（每行求值）。**只在小表上可接受**。
         */
        RANDOM,
        /**
         * 表本身支持 {@code TABLESAMPLE}（Doris/StarRocks/ClickHouse 的部分版本）。
         * 语义最清楚，但支持情况随版本而变，调用方要先探测。
         */
        TABLESAMPLE
    }

    public Sampling {
        if (mode == null) {
            throw new IllegalArgumentException("采样方式不能为空");
        }
        if (mode == Mode.HASH_PRIMARY_KEY && (keyColumn == null || keyColumn.isBlank())) {
            throw new IllegalArgumentException(
                    "按主键取模必须给出主键列。给不出主键列时只能用 RANDOM 或 FULL——"
                            + "而这两者要么慢、要么是故意的全表");
        }
        if (denominator <= 0) {
            denominator = 100;
        }
    }

    /** 不采样。名称强调"这是显式决定"，不是默认值。 */
    public static Sampling full() {
        return new Sampling(Mode.FULL, 1, null);
    }

    /** 默认采样：按主键取模 1/100。 */
    public static Sampling hashPrimaryKey(String keyColumn) {
        return new Sampling(Mode.HASH_PRIMARY_KEY, 100, keyColumn);
    }

    /** 采样比例。1/denominator。 */
    public double ratio() {
        return mode == Mode.FULL ? 1.0 : 1.0 / denominator;
    }

    public boolean isFull() {
        return mode == Mode.FULL;
    }

    /**
     * 生成采样谓词。
     *
     * <p>返回的片段必须被**放在 WHERE 里**，与时间分区条件用 AND 连接。
     *
     * <p>全量采样返回 {@code null}——调用方据此不加条件。
     * 返回空串会生成 {@code WHERE ... AND } 这种语法错，
     * 而那个错误的报错位置与实际原因相距很远。
     *
     * @param dialect 用于引用主键列的标识符
     * @return 谓词片段；全量时 {@code null}
     */
    public String predicate(com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialect dialect) {
        return switch (mode) {
            case FULL -> null;
            case HASH_PRIMARY_KEY ->
                    "MOD(" + dialect.quoteIdentifier(keyColumn) + ", " + denominator + ") = 0";
            // RANDOM 的比例写法各家一致：RAND() 返回 [0,1)
            case RANDOM -> "RAND() < " + (1.0 / denominator);
            // TABLESAMPLE 的语法各家差异很大（BERNOULLI / SYSTEM / 百分比 / 行数），
            // 首版**不生成**，而是要求调用方在探测到支持后显式降级到 FULL 或 HASH。
            // 生成一个猜测的语法，错的方式是"SQL 报错"，而用户会以为是我们的 bug
            case TABLESAMPLE -> throw new UnsupportedOperationException(
                    "TABLESAMPLE 语法随版本差异大，首版不自动生成；"
                            + "请改用 HASH_PRIMARY_KEY 或 RANDOM");
        };
    }

    /** 供审计与 UI 展示。 */
    public String describe() {
        return switch (mode) {
            case FULL -> "全量（不分采样）";
            case HASH_PRIMARY_KEY -> "按主键取模 1/" + denominator + "（列 " + keyColumn + "）";
            case RANDOM -> "随机 1/" + denominator;
            case TABLESAMPLE -> "TABLESAMPLE";
        };
    }

    @Override
    public String toString() {
        return "Sampling[" + describe() + "]";
    }

    /** 从配置字符串解析。未知取值拒绝，不回落——回落会让"采样"静默变成"全量"。 */
    public static Mode parseMode(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("采样方式不能为空");
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "FULL" -> Mode.FULL;
            case "HASH_PRIMARY_KEY", "HASH" -> Mode.HASH_PRIMARY_KEY;
            case "RANDOM" -> Mode.RANDOM;
            case "TABLESAMPLE" -> Mode.TABLESAMPLE;
            default -> throw new IllegalArgumentException("未知采样方式：" + raw);
        };
    }
}
