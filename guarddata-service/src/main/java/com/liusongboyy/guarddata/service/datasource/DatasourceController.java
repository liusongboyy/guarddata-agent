package com.liusongboyy.guarddata.service.datasource;

import com.liusongboyy.guarddata.common.core.result.Result;
import com.liusongboyy.guarddata.service.identity.CurrentUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 数据源管理。
 *
 * <h2>权限粒度：读 / 写 / 删 / 试连 四个码</h2>
 *
 * <p>「试连」单独一个码，理由是它会真的去连一个受控库——
 * 等于一次受限的探测能力（能探内网某端口是否可达）。
 * 这与 chatdata 把"测试连通性"单列是同一个判断：
 * 一个看起来只是"点一下看看通不通"的操作，其实是网络探测。
 *
 * <h2>每个方法各自声明 @PreAuthorize</h2>
 *
 * <p>类上不加、方法上逐个加。反过来（类级允许、方法级收紧）
 * 漏一个方法就多一个后门，而漏掉的那个不会有任何症状。
 */
@RestController
@RequestMapping("/api/guard/admin/datasources")
public class DatasourceController {

    private final DatasourceService service;
    private final CurrentUser currentUser;

    public DatasourceController(DatasourceService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    @GetMapping
    @PreAuthorize("@perm.has('guard.admin.datasources')")
    public Result<List<DatasourceService.View>> list() {
        return Result.success(service.list());
    }

    @GetMapping("/{id}")
    @PreAuthorize("@perm.has('guard.admin.datasources')")
    public Result<DatasourceService.View> byId(@PathVariable long id) {
        return Result.success(service.byId(id));
    }

    @PostMapping
    @PreAuthorize("@perm.has('guard.admin.datasources.write')")
    public Result<Long> create(@RequestBody DatasourceService.SaveRequest req) {
        return Result.success(service.create(req, currentUser.username()));
    }

    @PutMapping("/{id}")
    @PreAuthorize("@perm.has('guard.admin.datasources.write')")
    public Result<Void> update(@PathVariable long id,
                               @RequestBody DatasourceService.SaveRequest req) {
        service.update(id, req, currentUser.username());
        return Result.success();
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("@perm.has('guard.admin.datasources.delete')")
    public Result<Void> delete(@PathVariable long id) {
        service.delete(id);
        return Result.success();
    }

    /**
     * 测试连接。
     *
     * <p>接受的是**未保存的表单内容**，不是 id——人填完表单当下就想知道通不通。
     * 已保存配置的验证是另一件事（保存后由定时检查自然验证）。
     */
    @PostMapping("/test")
    @PreAuthorize("@perm.has('guard.admin.datasources.test')")
    public Result<DatasourceService.TestResult> test(@RequestBody DatasourceService.SaveRequest req) {
        return Result.success(service.test(req));
    }
}
