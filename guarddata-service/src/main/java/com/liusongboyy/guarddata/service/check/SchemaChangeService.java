package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.engine.check.SchemaChangeDetector;
import com.liusongboyy.guarddata.engine.check.SchemaChangeDetector.Change;
import com.liusongboyy.guarddata.engine.check.SchemaChangeDetector.Column;
import com.liusongboyy.guarddata.engine.datasource.EsMetaReader;
import com.liusongboyy.guarddata.engine.datasource.MetaReader;
import com.liusongboyy.guarddata.engine.datasource.DatasourceDef;
import com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialect;
import com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialects;
import com.liusongboyy.guarddata.service.datasource.DatasourceMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 结构变更检查的执行。
 *
 * <h2>它不跑 SQL</h2>
 *
 * <p>其余指标都是"聚合 SQL 拿一个数，与基线比"。结构变更比的是**列清单本身**：
 * 读一次元数据（{@code DatabaseMetaData}，成本近 0），与接入时的快照比对。
 *
 * <h2>基准从哪来</h2>
 *
 * <p>{@code gd_table_column} 是接入时写下的列快照。每次执行把当前元数据与它比，
 * 得到变更清单。**比对完不更新快照**——快照代表"我们认可的结构"，
 * 更新它等于把变更悄悄接受了，下次就再也报不出来。
 *
 * <p>要接受新结构，应该重新跑一次接入（那会重写快照）。
 * 这个取舍是刻意的：结构变更需要人确认，不该被一次自动执行抹平。
 */
@Service
public class SchemaChangeService {

    private static final Logger log = LoggerFactory.getLogger(SchemaChangeService.class);

    private final MetaReader metaReader;
    private final EsMetaReader esMetaReader;
    private final DatasourceMapper datasources;
    private final SchemaChangeMapper mapper;

    public SchemaChangeService(MetaReader metaReader, EsMetaReader esMetaReader,
                               DatasourceMapper datasources, SchemaChangeMapper mapper) {
        this.metaReader = metaReader;
        this.esMetaReader = esMetaReader;
        this.datasources = datasources;
        this.mapper = mapper;
    }

    /** 一次结构变更检查的结果。 */
    public record Outcome(
            /** 变更清单；首次检测时为空 */
            List<Change> changes,
            /** 是否是首次检测（没有可比的快照） */
            boolean firstRun,
            /** 当前列数，用于说明"读了什么" */
            int columnCount,
            /** 摘要，直接进判定文案 */
            String summary
    ) {
        public boolean changed() {
            return !changes.isEmpty();
        }
    }

    /**
     * 执行一次结构比对。
     *
     * @throws RuntimeException 读元数据失败（连接不上、表不存在）
     */
    public Outcome check(TableRow table) {
        List<Column> snapshot = mapper.selectSnapshot(table.id());
        List<Column> current = readCurrent(table);

        if (snapshot.isEmpty()) {
            // 没有快照：老数据（接入早于快照功能）或快照被清过。
            // **不判 PASS**——那等于说"结构没变"，而实际是"我们不知道"。
            return new Outcome(List.of(), true, current.size(),
                    "还没有列快照（首次检测），本次只记录当前结构（" + current.size() + " 列）");
        }

        List<Change> changes = SchemaChangeDetector.detect(snapshot, current);
        return new Outcome(changes, false, current.size(), summarize(changes, current.size()));
    }

    /** 把变更清单落进 {@code gd_schema_change}，供界面与告警引用。 */
    public void persist(long tableId, List<Change> changes) {
        for (Change c : changes) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tableId", tableId);
            row.put("changeType", c.kind().name());
            row.put("columnName", c.column());
            row.put("beforeValue", c.before());
            row.put("afterValue", c.after());
            mapper.insertChange(row);
        }
        if (!changes.isEmpty()) {
            log.info("结构变更已记录 tableId={} 共 {} 条", tableId, changes.size());
        }
    }

    /**
     * 读当前元数据。
     *
     * <p>ES 走 {@code DESCRIBE}（它没有 JDBC 的 DatabaseMetaData），
     * 关系库走 {@code MetaReader}。两条路的输出统一成 {@link Column}。
     */
    private List<Column> readCurrent(TableRow table) {
        String dsId = String.valueOf(table.datasourceId());
        DatasourceDef def = datasources.selectById(table.datasourceId());
        if (def == null) {
            throw new IllegalStateException(
                    "检查所属表的数据源不存在：datasourceId=" + table.datasourceId());
        }
        SqlDialect dialect = SqlDialects.of(def.dbType());

        List<MetaReader.ColumnMeta> raw = dialect.id().equals("ELASTICSEARCH")
                ? esMetaReader.listColumns(dsId, table.tableName())
                : metaReader.listColumns(dsId, table.schemaName(), table.tableName());

        List<Column> out = new ArrayList<>(raw.size());
        for (MetaReader.ColumnMeta c : raw) {
            out.add(new Column(c.name(), c.type(), c.nullable(), c.primary()));
        }
        return out;
    }

    /** 摘要：说清"变了什么"，而不是只给一个布尔。 */
    private static String summarize(List<Change> changes, int columnCount) {
        if (changes.isEmpty()) {
            return "结构未变（" + columnCount + " 列）";
        }
        // 危险变更优先出现在摘要最前面：删列与类型变化会让已有检查失效
        List<Change> breaking = changes.stream()
                .filter(c -> c.kind().breaksChecks()).toList();
        List<Change> rest = changes.stream()
                .filter(c -> !c.kind().breaksChecks()).toList();

        StringBuilder sb = new StringBuilder();
        sb.append("结构变更 ").append(changes.size()).append(" 项");
        if (!breaking.isEmpty()) {
            sb.append("，其中 ").append(breaking.size()).append(" 项会让已有检查失效：");
            sb.append(breaking.stream().limit(2).map(Change::describe)
                    .reduce((a, b) -> a + "；" + b).orElse(""));
            if (breaking.size() > 2) {
                sb.append(" 等");
            }
        }
        if (!rest.isEmpty() && breaking.isEmpty()) {
            sb.append("：").append(rest.stream().limit(2).map(Change::describe)
                    .reduce((a, b) -> a + "；" + b).orElse(""));
            if (rest.size() > 2) {
                sb.append(" 等");
            }
        }
        return sb.toString();
    }
}
