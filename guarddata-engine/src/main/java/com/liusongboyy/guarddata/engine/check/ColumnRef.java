package com.liusongboyy.guarddata.engine.check;

/**
 * 渲染器要引用的一列：**名字 + 底层类型**。
 *
 * <h2>为什么不能只传列名</h2>
 *
 * <p>关系库里"列名"就够了。但 Elasticsearch 的 {@code text} 字段被分词，
 * 对它做范围比较或 GROUP BY 会**静默给出错的结果**（返回 0 行，不报错）。
 * 必须改用 ES 为它派生的 {@code .keyword} 子字段。
 *
 * <p>而"这一列是不是 text"这个信息，只有元数据知道 —— 渲染器拿到一个
 * 裸列名时无从判断。所以把类型一起带上。
 *
 * <p>关系库的调用方传 {@code type=null}，行为与之前完全一致。
 *
 * @param name 列名（元数据里的原文）
 * @param type 底层映射类型；关系库为 null
 */
public record ColumnRef(String name, String type) {

    public ColumnRef {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("列名不能为空");
        }
    }

    /** 关系库用：只关心名字。 */
    public static ColumnRef of(String name) {
        return new ColumnRef(name, null);
    }
}
