package com.liusongboyy.guarddata.engine.profile;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 一列的画像结果。
 *
 * <h2>{@code null} 与 {@code 0} 必须分开</h2>
 *
 * <p>{@code distinctCount} 为 {@code null} 表示"还没画像"，为 {@code 0} 表示
 * "画像过，里面没有非空值"。混同的后果：向导里分不清"这列没数据"和
 * "这列没跑过画像"，而后者应该显示"正在分析"，前者应该显示"该列全为空，请检查"。
 *
 * <h2>为什么带 {@code sampleValues}</h2>
 *
 * <p>取值样例只用于展示，不参与任何判定。它的作用是让人在接入向导里一眼看出
 * "这列到底装的是什么"——列名与注释经常骗人，而三个真实取值不会。
 *
 * @param column        物理列名，与元数据报告原文逐字符一致
 * @param dataType      类型名（含长度）
 * @param nullable      是否可空
 * @param primaryKey    是否主键
 * @param distinctCount 去重值个数（不含 NULL）；null = 未画像
 * @param nullCount     空值个数；null = 未画像
 * @param totalRows     画像时扫描到的总行数；null = 未画像
 * @param sampleValues  取值样例（仅展示）
 */
public record ColumnProfile(
        String column,
        String dataType,
        boolean nullable,
        boolean primaryKey,
        Long distinctCount,
        Long nullCount,
        Long totalRows,
        List<String> sampleValues
) {

    /** 大对象类型。不能 GROUP BY，且基数不可估。 */
    private static final Set<String> BLOB_TYPES = Set.of(
            "text", "tinytext", "mediumtext", "longtext", "blob", "tinyblob",
            "mediumblob", "longblob", "json", "clob", "bytea", "xml");

    public ColumnProfile {
        if (column == null || column.isBlank()) {
            throw new IllegalArgumentException("列名不能为空");
        }
        dataType = dataType == null ? "" : dataType;
        sampleValues = sampleValues == null ? List.of() : List.copyOf(sampleValues);
    }

    /** 是否已画像。 */
    public boolean profiled() {
        return distinctCount != null && totalRows != null;
    }

    /**
     * 去重率：{@code COUNT(DISTINCT) / COUNT(*)}。
     *
     * <p>**分母用总行数而不是非空行数**：ADR-0005 的判据是
     * "这列有多接近唯一"，而一列如果 90% 是 NULL、10% 是唯一值，
     * 它作为维度的价值仍然很低（几乎全是"未知"这一组）。
     *
     * @return 未画像或总行数为 0 时返回 {@code null}
     */
    public Double distinctRatio() {
        if (!profiled() || totalRows == 0) {
            return null;
        }
        return (double) distinctCount / totalRows;
    }

    /** 这一列是不是大对象类型。 */
    public boolean blobLike() {
        return isBlobLike(dataType);
    }

    /**
     * 类型名是否属于大对象。
     *
     * <p>放在这里而不是 {@code DimensionSuggester} 上：它是**类型判据**，
     * 而建议检查推导与维度候选识别都要用。放在其中一边会让另一边
     * 跨包依赖一个静态工具方法，归属就错了。
     */
    public static boolean isBlobLike(String type) {
        if (type == null || type.isBlank()) {
            return false;
        }
        // 去掉长度后缀：varchar(20) → varchar
        String base = type.toLowerCase(Locale.ROOT).replaceAll("\\(.*$", "").trim();
        return BLOB_TYPES.contains(base);
    }

    /** 空值率。 */
    public Double nullRatio() {
        if (nullCount == null || totalRows == null || totalRows == 0) {
            return null;
        }
        return (double) nullCount / totalRows;
    }
}
