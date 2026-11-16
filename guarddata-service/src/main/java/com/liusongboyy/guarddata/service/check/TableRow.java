package com.liusongboyy.guarddata.service.check;

/**
 * {@code gd_table} 的一行的**检查执行所需部分**。
 *
 * <p>只取检查执行要用的字段，不是整表映射：一张表的 {@code sampling_json}
 * 与 {@code partition_mode} 在 M1 用不到，多映射一列就多一处要跟着变的地方。
 *
 * @param primaryKey 主键列（复合主键逗号分隔）。按主键采样必需
 */
public record TableRow(
        long id,
        long datasourceId,
        String schemaName,
        String tableName,
        String timeColumn,
        String partitionMode,
        boolean snapshot,
        String primaryKey,
        String samplingJson,
        boolean enabled
) {
}
