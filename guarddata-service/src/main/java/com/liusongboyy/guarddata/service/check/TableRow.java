package com.liusongboyy.guarddata.service.check;

/**
 * {@code gd_table} 的一行。
 *
 * <h2>为什么带上 label 与 comment</h2>
 *
 * <p>检查页要让人"从列表里认出表"，而 {@code order_table} 这种物理名
 * 在几十张表里辨识度很低。中文注释与显示名才是人真正用来认表的线索。
 *
 * @param primaryKey   主键列（复合主键逗号分隔）。按主键采样必需
 * @param samplingJson 采样策略；null 表示默认采样
 */
public record TableRow(
        long id,
        long datasourceId,
        String schemaName,
        String tableName,
        String label,
        String comment,
        String timeColumn,
        String partitionMode,
        boolean snapshot,
        String primaryKey,
        String samplingJson,
        boolean enabled,
        int checkCount
) {
}
