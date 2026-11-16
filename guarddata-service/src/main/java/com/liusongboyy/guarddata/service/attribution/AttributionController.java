package com.liusongboyy.guarddata.service.attribution;

import com.liusongboyy.guarddata.common.core.result.Result;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 归因。
 *
 * <h2>为什么归因是单独的接口而不是事件详情里自动做</h2>
 *
 * <p>归因会真的去打业务库（每个维度两条 GROUP BY）。让它跟着"看详情"
 * 自动触发意味着**每次刷新页面都在扫库**——而数据质量平台的常见事故
 * 就是监控系统拖垮它监控的系统。
 *
 * <p>所以：事件产生时由调度链路自动归因一次（M3 之后接上）；
 * 人想看详情时读缓存的结果；只有显式点"重新归因"才会再跑。
 */
@RestController
@RequestMapping("/api/guard/incidents")
public class AttributionController {

    private final AttributionService service;

    public AttributionController(AttributionService service) {
        this.service = service;
    }

    /**
     * 归因（或重新归因）一个事件。
     *
     * <p>幂等：重复调用覆盖上一条结果。
     */
    @PostMapping("/{incidentId}/attribute")
    @PreAuthorize("@perm.has('guard.alert.view')")
    public Result<AttributionService.AttributionRow> attribute(
            @PathVariable long incidentId) {
        return Result.success(service.doAttribute(incidentId));
    }

    /**
     * 读已缓存的归因结果。
     *
     * @return 没有归因过时 {@code data} 为 null——**不是 404**：
     *         详情页要能区分"还没归因"与"事件不存在"
     */
    @GetMapping("/{incidentId}/attribution")
    @PreAuthorize("@perm.has('guard.alert.view')")
    public Result<AttributionService.AttributionRow> latest(@PathVariable long incidentId) {
        return Result.success(service.latest(incidentId));
    }
}
