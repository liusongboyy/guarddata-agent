package com.liusongboyy.guarddata.service.check;

/**
 * {@code gd_check} 的一行。
 *
 * <p>{@code metricJson} / {@code detectJson} / {@code scheduleJson} 以原始 JSON 字符串
 * 传递，由 {@link CheckSpecParser} 解析。不在这里就解析成对象，理由：
 * <strong>列表查询不该因为一行坏 JSON 而整体失败</strong>——那会让管理员
 * 看不到其它检查，只能修一个重启一次（与 {@code DatasourceDef} 同一个取舍）。
 */
public record CheckRow(
        long id,
        long tableId,
        String name,
        String kind,
        String columnName,
        String metricJson,
        String detectJson,
        String caliber,
        String severity,
        String scheduleJson,
        String sampleJson,
        boolean enabled,
        String source
) {
}
