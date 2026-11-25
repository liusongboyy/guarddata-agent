package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.common.core.result.Result;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import com.liusongboyy.guarddata.service.identity.CurrentUser;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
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
    private final CheckSaveService saver;
    private final MetricSeriesService series;
    private final CurrentUser currentUser;

    public CheckController(CheckService service, CheckRunService runner,
                           CheckSaveService saver, MetricSeriesService series,
                           CurrentUser currentUser) {
        this.service = service;
        this.runner = runner;
        this.saver = saver;
        this.series = series;
        this.currentUser = currentUser;
    }

    /**
     * 指标时间序列 + 基带。
     *
     * <p>回答「这条指标过去是什么走势、这个点算不算偏」。
     * 只读，不查业务库——读的是本系统自己的指标点表。
     *
     * @param days 往回取多少天（含今天），默认 30
     */
    @GetMapping("/{id}/series")
    @PreAuthorize("@perm.has('guard.admin.checks')")
    public Result<java.util.Map<String, Object>> series(
            @PathVariable long id,
            @RequestParam(defaultValue = "30") int days) {
        return Result.success(series.series(id, days));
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
    /** 新建检查。EXPRESSION 类型会在这里跑四道闸门。 */
    @PostMapping
    @PreAuthorize("@perm.has('guard.admin.checks.write')")
    public Result<Long> create(@RequestBody CheckSaveService.SaveRequest req) {
        return Result.success(saver.create(req, currentUser.username()));
    }

    @PutMapping("/{id}")
    @PreAuthorize("@perm.has('guard.admin.checks.write')")
    public Result<Void> update(@PathVariable long id,
                               @RequestBody CheckSaveService.SaveRequest req) {
        saver.update(id, req, currentUser.username());
        return Result.success();
    }

    /** 删除。有执行记录的检查会被拒绝——应改为停用。 */
    @DeleteMapping("/{id}")
    @PreAuthorize("@perm.has('guard.admin.checks.delete')")
    public Result<Void> delete(@PathVariable long id) {
        saver.delete(id);
        return Result.success();
    }

    @PostMapping("/{id}/run")
    @PreAuthorize("@perm.has('guard.admin.checks.tryrun')")
    public Result<CheckRunService.RunResult> run(
            @PathVariable long id,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate targetDay) {
        return Result.success(runner.runOnce(id, targetDay));
    }
}
