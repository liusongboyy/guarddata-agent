package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.common.core.result.Result;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 接入表的查询。
 *
 * <h2>为什么检查页需要它</h2>
 *
 * <p>检查属于某张表。之前的检查页要求人**输入表 id**——而人不知道有哪些表，
 * 更不知道 id 是几。这不是"不够方便"，是**页面无法使用**：
 * 除了直接查数据库的人，没人能从空白表单里填出正确的 id。
 *
 * <p>所以这里提供表清单，前端用它做选择入口。
 *
 * <h2>M4 只做读</h2>
 *
 * <p>接入（选表 → 画像 → 确认）在下一个迭代。当前的表必须靠 SQL 建，
 * 这一点在页面上明说——比让人以为"应该有入口但我找不到"要好。
 */
@RestController
@RequestMapping("/api/guard/admin/tables")
public class TableController {

    private final TableMapper mapper;

    public TableController(TableMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * @param datasourceId 只看某个数据源下的表；省略表示全部
     */
    @GetMapping
    @PreAuthorize("@perm.has('guard.admin.checks')")
    public Result<List<TableRow>> list(
            @RequestParam(required = false) Long datasourceId) {
        return Result.success(mapper.selectAll(datasourceId));
    }

    @GetMapping("/{id}")
    @PreAuthorize("@perm.has('guard.admin.checks')")
    public Result<TableRow> byId(@PathVariable long id) {
        TableRow row = mapper.selectById(id);
        if (row == null) {
            throw new BusinessException(40400, "表不存在：id=" + id);
        }
        return Result.success(row);
    }
}
