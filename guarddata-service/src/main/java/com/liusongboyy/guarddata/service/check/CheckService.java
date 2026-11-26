package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 检查的查询。
 *
 * <h2>列表不解析 JSON</h2>
 *
 * <p>{@link View} 把三段 JSON 原样带出去。解析留给真正要用它的人
 * （执行时由 {@link CheckSpecParser} 做）。理由：列表页要能显示一行
 * 配置坏掉的检查并标出来，而不是整页 500——
 * 那会让管理员看不到别的检查，只能修一个重启一次。
 */
@Service
public class CheckService {

    private final CheckMapper mapper;

    public CheckService(CheckMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 列表项。
     *
     * @param parseError 配置解析失败的说明；正常时为 null。
     *                   把它带出来，列表页才能标"这条检查的配置有问题"
     */
    public record View(long id, long tableId, String name, String kind, String columnName,
                       String metricJson, String detectJson, String caliber, String severity,
                       boolean enabled, String source, String parseError,
                       /**
                        * 执行计划 JSON：{@code {cron, timezone, windowOffset}}。
                        *
                        * <p><b>必须返回</b>——前端编辑时要靠它回填。
                        * 不返回的话每次保存都会用默认值覆盖自定义 cron，
                        * 而界面上看不出"我的计划被改回去了"。
                        */
                       String scheduleJson) {
    }

    public List<View> listByTable(long tableId) {
        return mapper.selectByTable(tableId).stream().map(CheckService::toView).toList();
    }

    public View byId(long id) {
        CheckRow row = mapper.selectById(id);
        if (row == null) {
            throw new BusinessException(40400, "检查不存在：id=" + id);
        }
        return toView(row);
    }

    private static View toView(CheckRow r) {
        return new View(r.id(), r.tableId(), r.name(), r.kind(), r.columnName(),
                r.metricJson(), r.detectJson(), r.caliber(), r.severity(),
                r.enabled(), r.source(), null, r.scheduleJson());
    }
}
