package com.liusongboyy.guarddata.service.onboard;

import com.liusongboyy.guarddata.engine.datasource.MetaReader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 「这一列能不能当时间列」的判据。
 *
 * <p>错判的代价不是报错，而是**接入向导发出的画像查询直接 400**，
 * 而报错只显示"画像失败"——排查要从 89 个列里找哪一列被当成了时间。
 */
@DisplayName("时间列候选判据")
class TimeColumnHeuristicTest {

    private static MetaReader.ColumnMeta col(String name, String type, String mapping) {
        return new MetaReader.ColumnMeta(name, type, true, false, null, mapping);
    }

    @Test
    @DisplayName("★ float 的 bill_time 不是时间列（实测踩到）")
    void numericBillTimeIsNotTime() {
        // 实测：某索引 bill_time 是 float（营业小时数 14.5），
        // 旧判据只看名字以 _time 结尾就选中它，
        // 画像发出 range: {bill_time: {from: "2026-11-23"}} → ES 400
        assertFalse(OnboardService.looksLikeTime(col("bill_time", "REAL", "float")),
                "float 的 bill_time 不能当时间列");
        assertFalse(OnboardService.looksLikeTime(col("duration_time", "BIGINT", "long")),
                "整数的时间字段同样是数值，不能做日期范围查询");
    }

    @Test
    @DisplayName("datetime 的 biz_date 是时间列")
    void datetimeBizDateIsTime() {
        assertTrue(OnboardService.looksLikeTime(col("biz_date", "TIMESTAMP", "datetime")));
    }

    @Test
    @DisplayName("字符串类型的时间列仍然接受（ES 常见：没用 date mapping）")
    void stringTimeColumnAccepted() {
        // 实测这个集群：yw / ym 是 VARCHAR(keyword)，存 yyyyWW / yyyyMM
        assertTrue(OnboardService.looksLikeTime(col("yw", "VARCHAR", "keyword")));
        assertTrue(OnboardService.looksLikeTime(col("ym", "VARCHAR", "keyword")));
    }

    @Test
    @DisplayName("名字不像时间的字符串列不接受")
    void nonTimeNameRejected() {
        assertFalse(OnboardService.looksLikeTime(col("store_id", "VARCHAR", "keyword")));
        assertFalse(OnboardService.looksLikeTime(col("store_name", "VARCHAR", "keyword")));
    }

    @Test
    @DisplayName("_dt / _date 后缀仍识别")
    void suffixRecognized() {
        assertTrue(OnboardService.looksLikeTime(col("create_dt", "VARCHAR", "keyword")));
        assertTrue(OnboardService.looksLikeTime(col("stat_date", "VARCHAR", "keyword")));
    }
}
