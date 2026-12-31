package com.data.job.component.compare;

import com.data.job.ComponentField;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.DatasourceInfo;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 变化量比对输入组件。
 *
 * <p>按主键比对源表与目标表，输出 CDC 风格的 INSERT / UPDATE / DELETE 事件：</p>
 * <ul>
 *   <li>INSERT：仅源端存在，数据为源端记录；</li>
 *   <li>UPDATE：两端主键相同但字段值不同，数据为源端记录，{@code __before} 为目标端旧记录；</li>
 *   <li>DELETE：仅目标端存在，数据为目标端旧记录。</li>
 * </ul>
 *
 * <p>输出 FlowFile 的 {@code _eventType}、{@code _tableMetadata}、{@code _database}、
 * {@code _table}、{@code _timestamp} 与 CDC 组件保持一致；输出库表按目标端配置，
 * 便于下游直接写入目标端。</p>
 *
 * <p>同步范围由公共 WHERE 条件确定；两端范围内记录数都为 0 时直接跳过。
 * 两端数据装载到本地 DuckDB 后执行 SQL 差异比对。开启 DDL 比对且目标表存在时，
 * 先比较源/目标表结构，发现差异则立即在目标端执行 DDL，再用最新结构继续数据比对，详见组件文档。</p>
 *
 * <p>源表为空时，按源数据源所选 Schema 下所有基表（不含视图）逐表比对，目标表按同名匹配；
 * 数据源 Schema 直接使用数据源选择器中选中的 Schema。</p>
 */
@ComponentRegister(
    value = "ChangeDataCompareInput",
    name = "变化量比对",
    group = "数据输入",
    desc = "按主键比对源表与目标表，将两端数据加载到本地 DuckDB 计算差异，输出 CDC 格式的 INSERT/UPDATE/DELETE 变化量；支持 WHERE 过滤、DDL 结构比对并自动应用到目标端、源表为空时比对所选 Schema 下所有基表，以及同步范围为 0 条时跳过。",
    order = 40
)
public class ChangeDataCompareInput extends FlowComponent {

    @ComponentField(
        key = "sourceId",
        label = "源数据源",
        type = ComponentFieldType.DATASOURCE,
        required = true,
        group = "源端配置",
        order = 10,
        schemaField = "sourceSchema",
        dataSourceField = "sourceId",
        help = "作为权威数据的源端数据库连接；在数据源选择弹窗中同时选择 Schema"
    )
    private DatasourceInfo sourceId;

    @ComponentField(
        label = "源表",
        type = ComponentFieldType.TABLE,
        group = "源端配置",
        order = 20,
        dataSourceField = "sourceId",
        schemaField = "sourceSchema",
        placeholder = "为空表示比对数据源 Schema 下所有基表",
        help = "变化量的权威数据表；为空时比对源数据源所选 Schema 下所有基表，并按同名表匹配目标端"
    )
    private String sourceTable;

    @ComponentField(
        key = "targetId",
        label = "目标数据源",
        type = ComponentFieldType.DATASOURCE,
        required = true,
        group = "目标端配置",
        order = 10,
        schemaField = "targetSchema",
        dataSourceField = "targetId",
        help = "用于比对和下游写入的目标端数据库连接；在数据源选择弹窗中同时选择 Schema"
    )
    private DatasourceInfo targetId;

    @ComponentField(
        label = "目标表",
        type = ComponentFieldType.TABLE,
        group = "目标端配置",
        order = 20,
        dataSourceField = "targetId",
        schemaField = "targetSchema",
        placeholder = "为空时与源表同名；源表为空时忽略",
        help = "用于比对的目标表；为空时与源表同名；源表为空时本项忽略，按同名目标表逐表比对；目标表不存在时按空表处理，源端记录全部输出 INSERT"
    )
    private String targetTable;

    @ComponentField(
        label = "比对键字段",
        type = ComponentFieldType.INPUT,
        group = "比对配置",
        order = 10,
        placeholder = "例如：id 或 tenant_id,id",
        help = "主键或唯一键字段，多个用英文逗号分隔；源端字段名，目标端按同名字段（忽略大小写）匹配；为空时自动使用源表主键"
    )
    private String keyColumns;

    @ComponentField(
        label = "比对字段",
        type = ComponentFieldType.INPUT,
        group = "比对配置",
        order = 20,
        placeholder = "为空表示比对源表全部字段",
        help = "需要比对的字段，多个用英文逗号分隔；主键字段会自动包含；为空时比对源表全部字段，目标表必须存在同名字段"
    )
    private String compareColumns;

    @ComponentField(
        label = "WHERE 条件",
        type = ComponentFieldType.TEXTAREA,
        group = "比对配置",
        order = 30,
        placeholder = "例如：status = 'A' AND id > 100",
        help = "同时作用于源端和目标端的过滤条件；只写条件，WHERE 关键字会自动去掉；不满足条件的记录不参与比对"
    )
    private String where;

    @ComponentField(
        label = "批量条数",
        type = ComponentFieldType.NUMBER,
        group = "高级配置",
        order = 10,
        defaultValue = "1000",
        min = 1,
        step = 1,
        help = "每个输出 FlowFile 包含的最大变化量条数，默认 1000"
    )
    private int batchSize = 1000;

    @ComponentField(
        label = "启用 DDL 比对",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 30,
        defaultValue = "false",
        help = "默认关闭；开启后目标表存在时比较源/目标表结构，发现差异立即在目标端执行 DDL，然后继续数据比对。当前支持 MySQL、PostgreSQL、Oracle/DM、SQL Server 目标方言"
    )
    private boolean compareDdl = false;

    @ComponentField(
        label = "删除目标端多余字段",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 40,
        defaultValue = "false",
        dependsOn = "compareDdl",
        visibleWhen = { "true" },
        help = "开启后，目标表存在但源表不存在的字段会生成 DROP COLUMN；默认关闭，避免误删目标端数据"
    )
    private boolean dropExtraColumns = false;

    @ComponentField(
        label = "输出事件元数据",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 20,
        defaultValue = "false",
        help = "开启后输出行追加 _event_type 和 _timestamp（比对时间，毫秒），并同步扩展表元数据；默认关闭"
    )
    private boolean includeEventMeta = false;

    /** 并发线程只允许第一线程执行一次比对。 */
    private final AtomicBoolean started = new AtomicBoolean(false);

    public ChangeDataCompareInput() {
        setType(ComponentType.SOURCE);
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (!started.compareAndSet(false, true)) {
            logInfo("变化量比对已经在运行或已执行，当前并发线程跳过");
            return;
        }
        try {
            if (sourceId == null) {
                throw new IllegalArgumentException("源数据源不能为空");
            }
            if (targetId == null) {
                throw new IllegalArgumentException("目标数据源不能为空");
            }
            List<TablePair> tablePairs = resolveTablePairs();
            if (tablePairs.isEmpty()) {
                return;
            }
            for (TablePair pair : tablePairs) {
                ChangeDataCompareEngine engine = new ChangeDataCompareEngine(
                    this,
                    sourceId,
                    pair.sourceTable(),
                    targetId,
                    pair.targetTable(),
                    where,
                    keyColumns,
                    compareColumns,
                    batchSize,
                    includeEventMeta,
                    compareDdl,
                    dropExtraColumns
                );
                engine.execute();
            }
        } catch (RuntimeException e) {
            logError("变化量比对失败: " + e.getMessage());
            throw e;
        }
    }

    private List<TablePair> resolveTablePairs() {
        if (!isBlank(sourceTable)) {
            String resolvedTargetTable = isBlank(targetTable) ? sourceTable : targetTable;
            return List.of(new TablePair(sourceTable, resolvedTargetTable));
        }
        if (!isBlank(targetTable)) {
            logWarn("源表为空，目标表配置将被忽略，将按源端、目标端同名表进行比对");
        }
        String sourceSchema = ChangeDataCompareEngine.resolveSchema(sourceId, "源端");
        List<TableMeta> tables;
        try (Connection connection = DBUtils.getConnection(sourceId)) {
            tables = DBUtils.getBaseTableList(connection, sourceSchema);
        } catch (SQLException e) {
            throw new RuntimeException(
                "读取源端 Schema[" + sourceSchema + "]下的表清单失败: " + e.getMessage(),
                e
            );
        }
        List<TablePair> pairs = new ArrayList<>(tables.size());
        for (TableMeta table : tables) {
            if (!isBlank(table.getTable())) {
                pairs.add(new TablePair(table.getTable(), table.getTable()));
            }
        }
        pairs.sort(Comparator.comparing(TablePair::sourceTable, String.CASE_INSENSITIVE_ORDER));
        if (pairs.isEmpty()) {
            logWarn("源端 Schema[" + sourceSchema + "]下没有可比较的基表");
        } else {
            logInfo(
                "源表为空，将比对源端 Schema[" + sourceSchema + "]下的所有基表，共 " + pairs.size() + " 张"
            );
        }
        return pairs;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private record TablePair(String sourceTable, String targetTable) {}

    public DatasourceInfo getSourceId() {
        return sourceId;
    }

    public void setSourceId(DatasourceInfo sourceId) {
        this.sourceId = sourceId;
    }

    public DatasourceInfo getTargetId() {
        return targetId;
    }

    public void setTargetId(DatasourceInfo targetId) {
        this.targetId = targetId;
    }

    public String getSourceTable() {
        return sourceTable;
    }

    public void setSourceTable(String sourceTable) {
        this.sourceTable = sourceTable;
    }

    public String getTargetTable() {
        return targetTable;
    }

    public void setTargetTable(String targetTable) {
        this.targetTable = targetTable;
    }

    public String getKeyColumns() {
        return keyColumns;
    }

    public void setKeyColumns(String keyColumns) {
        this.keyColumns = keyColumns;
    }

    public String getCompareColumns() {
        return compareColumns;
    }

    public void setCompareColumns(String compareColumns) {
        this.compareColumns = compareColumns;
    }

    public String getWhere() {
        return where;
    }

    public void setWhere(String where) {
        this.where = where;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public boolean isCompareDdl() {
        return compareDdl;
    }

    public void setCompareDdl(boolean compareDdl) {
        this.compareDdl = compareDdl;
    }

    public boolean isDropExtraColumns() {
        return dropExtraColumns;
    }

    public void setDropExtraColumns(boolean dropExtraColumns) {
        this.dropExtraColumns = dropExtraColumns;
    }

    public boolean isIncludeEventMeta() {
        return includeEventMeta;
    }

    public void setIncludeEventMeta(boolean includeEventMeta) {
        this.includeEventMeta = includeEventMeta;
    }
}
