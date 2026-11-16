package com.liusongboyy.guarddata.engine.profile;

import java.util.List;

/**
 * 一张表的画像结果：列清单 + 是否声明了时间列。
 *
 * <p>建议检查与维度候选都从这一个对象推导——ADR-0005 要求
 * 「候选识别与建议检查推导**在同一次画像里完成**，不额外扫表」。
 * 所以两者接受同一个输入，而不是各自去查一次元数据。
 *
 * @param tableName     物理表名
 * @param schemaName    所属库；null 表示用连接默认库
 * @param columns       列画像
 * @param hasTimeColumn 是否声明了时间列
 * @param timeColumn    时间列名；没声明时 null
 */
public record TableProfile(
        String tableName,
        String schemaName,
        List<ColumnProfile> columns,
        boolean hasTimeColumn,
        String timeColumn
) {

    public TableProfile {
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("表名不能为空");
        }
        columns = columns == null ? List.of() : List.copyOf(columns);
        if (hasTimeColumn && (timeColumn == null || timeColumn.isBlank())) {
            throw new IllegalArgumentException(
                    "声明了有时间列却没给列名——下游渲染器无法生成时间条件");
        }
    }
}
