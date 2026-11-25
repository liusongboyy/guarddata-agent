package com.liusongboyy.guarddata.service.incident;

import com.liusongboyy.guarddata.common.core.result.PageResult;
import com.liusongboyy.guarddata.common.core.result.Result;
import com.liusongboyy.guarddata.engine.incident.IncidentStateMachine;
import com.liusongboyy.guarddata.engine.incident.IncidentStatus;
import com.liusongboyy.guarddata.service.identity.CurrentUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 事件与反馈。
 *
 * <h2>权限粒度</h2>
 *
 * <ul>
 *   <li>{@code guard.alert.view} —— 看事件列表与详情</li>
 *   <li>{@code guard.alert.handle} —— 确认 / 解决 / 忽略</li>
 *   <li>{@code guard.alert.feedback} —— 「这是误报」</li>
 * </ul>
 *
 * <p>反馈单独一个码：它能改变指标的统计结果（误报率），
 * 而"能看告警"不该等于"能改统计"。
 *
 * <h2>数据权限（F9.3）在哪判</h2>
 *
 * <p><strong>在 service。</strong>渠道不判权限——渠道只做「取事件 → 排版 → 发送」，
 * 「谁能看哪个表的检测结果」只在 service 里判一次（同 chatdata ADR-0011）。
 * M2 先做功能权限；按表的资源授权（ADR-0010）在 M4 管理台一起做。
 */
@RestController
@RequestMapping("/api/guard/incidents")
public class IncidentController {

    private final IncidentService service;
    private final CurrentUser currentUser;

    public IncidentController(IncidentService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    /** 状态转换请求体。 */
    public record ActionRequest(String action, String reason) {
    }

    /** 误报反馈请求体。 */
    public record FeedbackRequest(String reason) {
    }

    /**
     * 事件列表（分页）。
     *
     * @param status 状态筛选；省略表示全部
     * @param page   页码，从 1 开始
     * @param size   每页条数，默认 20
     */
    @GetMapping
    @PreAuthorize("@perm.has('guard.alert.view')")
    public Result<PageResult<IncidentRow>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(service.page(status, keyword, page, size));
    }

    /**
     * 各状态的事件数。列表页顶部概览用。
     *
     * <p>路径放在 {@code /{id}} 之前会被 Spring 正确区分（字面量优先于模板），
     * 但 {@code counts} 不是数字，所以两者不会冲突。
     */
    @GetMapping("/counts")
    @PreAuthorize("@perm.has('guard.alert.view')")
    public Result<Map<String, Long>> counts() {
        return Result.success(service.counts());
    }

    @GetMapping("/{id}")
    @PreAuthorize("@perm.has('guard.alert.view')")
    public Result<Map<String, Object>> detail(@PathVariable long id) {
        return Result.success(service.detail(id));
    }

    /**
     * 状态转换。
     *
     * <p>忽略必须带原因——状态机会拒绝，且报错说明为什么。
     */
    @PostMapping("/{id}/transition")
    @PreAuthorize("@perm.has('guard.alert.handle')")
    public Result<String> transition(@PathVariable long id,
                                     @RequestBody ActionRequest req) {
        IncidentStateMachine.Action action;
        try {
            action = IncidentStateMachine.Action.valueOf(req.action().toUpperCase());
        } catch (RuntimeException e) {
            return Result.error(40000, "未知动作：" + req.action()
                    + "；可选 ACKNOWLEDGE / RESOLVE / IGNORE");
        }
        IncidentStatus next = service.transition(id, action, req.reason(),
                currentUser.username());
        return Result.success(next.name());
    }

    /**
     * 「这是误报」（验收 A11）。
     *
     * <p>返回一句人话的后续建议——"记录误报；提示可调低灵敏度"
     * 是验收标准里写明的要求。
     */
    @PostMapping("/{id}/false-positive")
    @PreAuthorize("@perm.has('guard.alert.feedback')")
    public Result<String> falsePositive(@PathVariable long id,
                                        @RequestBody(required = false) FeedbackRequest req) {
        String hint = service.reportFalsePositive(id,
                req == null ? null : req.reason(), currentUser.username());
        return Result.success(hint);
    }
}
