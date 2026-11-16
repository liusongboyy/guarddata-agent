package com.liusongboyy.guarddata.common.core.result;

import java.util.List;

/**
 * 一页数据。
 *
 * <p>分页响应的元数据放在 envelope 的 {@code data} 里而不是外层：
 * 外层是"这次请求的结果"，分页信息是"这份数据的一个属性"，
 * 两者混在一起会让前端的类型定义变得别扭。
 *
 * @param total  总条数
 * @param page   页码，从 1 开始
 * @param size   每页条数
 * @param items  本页数据
 */
public record PageResult<T>(long total, int page, int size, List<T> items) {

    public PageResult {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public int totalPages() {
        return size <= 0 ? 0 : (int) ((total + size - 1) / size);
    }
}
