package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.common.core.result.Result;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 检查的查询与手工触发。
 *
 * <h2>手工触发单独一个权限码 {@code guard.admin.checks.tryrun}</h2>
 *
 * <p>与数据源的「测试连接」同一个判断：它会真的去跑一条查询打到一个受控库上。
 * 把它归到 {@code edit} 里，意味着任何能改配置的人都能直接对业务库发起查询——
 * 而"改配置"与"让它现在就去查库"是两件事。
 */
@RestController
@RequestMapping("/api/guard/admin/checks")
public class CheckController {

    private final CheckService service;
    private final CheckRunService runner;

    public CheckController(CheckService service, CheckRunService runner) {
        this.service = service;
        this.runner = runner;
    }

    @GetMapping
    @PreAuthorize("@perm.has('guard.admin.checks')")
    public Result<List<CheckService.View>> list(@RequestParam long tableId) {
        return Result.success(service.listByTable(tableId));
    }

    @GetMapping("/{id}")
    @PreAuthorize("@perm.has('guard.admin.checks')")
    public Result<CheckService.View> byId(@PathVariable long id) {
        return Result.success(service.byId(id));
    }

    /**
     * 手工触发一条检查。
     *
     * @param targetDay 业务时间；缺省是昨天（今天的分区通常还没产出）
     */
    @PostMapping("/{id}/run")
    @PreAuthorize("@perm.has('guard.admin.checks.tryrun')")
    public Result<CheckRunService.RunResult> run(
            @PathVariable long id,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate targetDay) {
        return Result.success(runner.runOnce(id, targetDay));
    }
}
