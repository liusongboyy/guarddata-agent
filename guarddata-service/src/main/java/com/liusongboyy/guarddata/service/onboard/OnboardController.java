package com.liusongboyy.guarddata.service.onboard;

import com.liusongboyy.guarddata.common.core.result.Result;
import com.liusongboyy.guarddata.engine.datasource.MetaReader;
import com.liusongboyy.guarddata.service.identity.CurrentUser;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 表接入向导。
 *
 * <h2>权限：读用 tables，写用 tables.write</h2>
 *
 * <p>与数据源同一套划分：能看到表清单 ≠ 能接入。
 * 接入会真的扫一次业务库（画像），而"扫库"是一种资源消耗。
 */
@RestController
@RequestMapping("/api/guard/admin/onboard")
public class OnboardController {

    private final OnboardService service;
    private final CurrentUser currentUser;

    public OnboardController(OnboardService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    /** 数据源里可接入的表（已排除接入过的）。 */
    @GetMapping("/tables")
    @PreAuthorize("@perm.has('guard.admin.tables')")
    public Result<List<MetaReader.TableMeta>> listTables(@RequestParam long datasourceId) {
        return Result.success(service.listTables(datasourceId));
    }

    /**
     * 画像预览。**会真扫一次业务库**，不落库。
     *
     * @param timeColumn 时间列；省略表示按快照表画像（全表）
     */
    @GetMapping("/preview")
    @PreAuthorize("@perm.has('guard.admin.tables')")
    public Result<OnboardService.Preview> preview(
            @RequestParam long datasourceId,
            @RequestParam(required = false) String schema,
            @RequestParam String table,
            @RequestParam(required = false) String timeColumn,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate targetDay) {
        return Result.success(service.preview(datasourceId, schema, table, timeColumn, targetDay));
    }

    /** 落库。 */
    @PostMapping
    @PreAuthorize("@perm.has('guard.admin.tables.write')")
    public Result<Long> commit(@RequestBody OnboardService.CommitRequest req) {
        return Result.success(service.commit(req, currentUser.username()));
    }
}
