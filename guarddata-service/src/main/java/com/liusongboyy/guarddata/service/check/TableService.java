package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 移除接入的表。
 *
 * <h2>为什么不是"删表"</h2>
 *
 * <p>这个动作移除的是**接入登记**（{@code gd_table} 与其列快照），
 * 不是业务库里的那张表——本产品永远不写业务库。界面上写「移除接入」
 * 而不是「删除」，因为"删除"会让人担心数据被删掉。
 *
 * <h2>依赖非空就拒绝，不级联</h2>
 *
 * <p>检查、异常、事件都是**已经发生过的事实**：
 *
 * <ul>
 *   <li>级联删掉检查会让"点一下移除一张表"顺手清掉八条监控配置，
 *       而人以为自己只是移除了接入</li>
 *   <li>级联删掉异常与事件会让历史无法回答——"上个月这张表有没有报过"
 *       正是这个产品的核心价值</li>
 * </ul>
 *
 * <p>所以拒绝并说清还差什么。真要移除，按提示逐层清理：
 * 先删检查（无执行记录的才能删）→ 再移除接入。
 *
 * <p>与检查删除是同一条原则（有执行记录的检查不能删，只能停用）。
 */
@Service
public class TableService {

    private static final Logger log = LoggerFactory.getLogger(TableService.class);

    private final TableMapper tables;

    public TableService(TableMapper tables) {
        this.tables = tables;
    }

    /**
     * 移除接入。
     *
     * @throws BusinessException 表不存在（40401）或仍有依赖（40902）
     */
    @Transactional(rollbackFor = Exception.class)
    public void remove(long id) {
        TableRow table = tables.selectById(id);
        if (table == null) {
            throw new BusinessException(40401, "表不存在：id=" + id);
        }

        // 按"越靠近事实越后说"的顺序检查，报错提示的是最该先处理的那一层
        int anomalies = tables.countAnomalies(id);
        int incidents = tables.countIncidents(id);
        int checks = tables.countChecks(id);

        if (incidents > 0) {
            throw new BusinessException(40902,
                    "「%s」关联了 %d 个事件与 %d 条异常，不能移除接入。"
                            .formatted(displayName(table), incidents, anomalies)
                    + "异常与事件是已经发生的事实，移除会让历史无法回答");
        }
        if (anomalies > 0) {
            throw new BusinessException(40902,
                    "「%s」有 %d 条异常记录，不能移除接入。"
                            .formatted(displayName(table), anomalies)
                    + "异常是判定过的事实，移除会让历史无法回答");
        }
        if (checks > 0) {
            throw new BusinessException(40902,
                    "「%s」还有 %d 条检查，不能移除接入。先逐条删除检查（有执行记录的只能停用），再移除接入"
                            .formatted(displayName(table), checks));
        }

        // 列快照跟着表走：留着会让下次接入同一张表读到过期的画像
        tables.deleteColumns(id);
        tables.delete(id);
        log.info("已移除接入：id={} table={}", id, table.tableName());
    }

    private static String displayName(TableRow t) {
        return t.label() != null && !t.label().isBlank() ? t.label() : t.tableName();
    }
}
