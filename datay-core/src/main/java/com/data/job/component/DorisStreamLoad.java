package com.data.job.component;

import com.data.datasource.provider.DorisStreamLoadWriter;
import com.data.job.ComponentField;
import com.data.job.ComponentFieldOption;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.DatasourceInfo;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

@ComponentRegister(
    value = "DorisStreamLoad",
    name = "Doris写入",
    group = "数据输出",
    desc = "通过 Stream Load 将数据批量导入 Doris，支持 insert/update/delete 写入模式。",
    order = 30
)
public class DorisStreamLoad extends FlowComponent {

    // 对应job.json参数
    @ComponentField(
        label = "Schema",
        type = ComponentFieldType.SCHEMA,
        dependsOn = "sourceId",
        group = "基础配置",
        order = 20,
        help = "Doris 数据库 Schema 名称"
    )
    private String schema;

    @ComponentField(
        label = "目标表名",
        type = ComponentFieldType.TABLE,
        required = true,
        dependsOn = "sourceId",
        dataSourceField = "sourceId",
        schemaField = "schema",
        group = "基础配置",
        order = 30,
        placeholder = "请输入 Doris 表名"
    )
    private String table;

    @ComponentField(
        label = "写入模式",
        type = ComponentFieldType.SELECT,
        defaultValue = "INSERT",
        group = "基础配置",
        order = 40,
        options = {
            @ComponentFieldOption(value = "INSERT", label = "INSERT"),
            @ComponentFieldOption(value = "UPDATE", label = "UPDATE"),
            @ComponentFieldOption(value = "DELETE", label = "DELETE"),
        },
        help = "Doris StreamLoad 支持的写入模式；UPDATE 依赖 UNIQUE KEY 模型的 UPSERT 语义"
    )
    private String model; // 写入模式：insert, update, delete

    @ComponentField(
        key = "sourceId",
        label = "Doris 数据源",
        type = ComponentFieldType.DATASOURCE,
        required = true,
        group = "基础配置",
        order = 10,
        schemaField = "schema",
        help = "选择 Doris 数据库数据源"
    )
    private DatasourceInfo datasource;

    private final Map<String, TableMeta> tableMetaMap = new HashMap<>();

    private final DorisStreamLoadWriter.Log writerLog = new DorisStreamLoadWriter.Log() {
        @Override
        public void info(String message) {
            logInfo(message);
        }

        @Override
        public void warn(String message) {
            logWarn(message);
        }
    };

    public DorisStreamLoad() {
        setType(ComponentType.SINK);
    }

    @Override
    public void execute(FlowFile flowFile) {
        // 调试模式：跳过实际写库
        if (getContext() != null && getContext().isDebugMode()) {
            logInfo("调试模式：跳过写入 Doris");
            return;
        }
        if (flowFile.getData() == null || flowFile.getJsonArray().isEmpty()) {
            return;
        }

        // 获取目标表名和schema
        String targetTableName = getTargetTableName(flowFile);
        String targetSchema = getTargetSchema(flowFile);

        // 获取源表元数据
        TableMeta targetTable = getTableMeta(targetTableName, targetSchema, flowFile);
        // 获取事件类型
        String eventType = getEventType(flowFile);
        if (eventType == null) {
            eventType = this.model != null ? this.model.toUpperCase() : "INSERT";
        }

        // 执行StreamLoad
        try {
            streamLoadData(targetTable, flowFile, eventType);
        } catch (IOException e) {
            logError("StreamLoad失败: " + e.getMessage());
            throw new RuntimeException("StreamLoad失败", e);
        }
    }

    private synchronized TableMeta getTableMeta(String table, String schema, FlowFile flowFile) {
        String tableKey = schema + "." + table;
        TableMeta targetTable = this.tableMetaMap.get(tableKey);
        if (targetTable == null) {
            try (Connection targetConn = DBUtils.getConnection(datasource)) {
                if (!DBUtils.tableExists(targetConn, schema, table)) {
                    String targetDbType = datasource.getType();
                    if (flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA) != null) {
                        logInfo("表 " + schema + "." + table + " 不存在，从flowfile属性获取表元数据");
                        TableMeta sourceTable = (TableMeta) flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
                        targetTable = DatabaseConverter.convert(sourceTable.getDbType(), targetDbType, sourceTable);
                        targetTable.setDbType(targetDbType);
                        targetTable.setTable(table);
                        targetTable.setSchema(schema);
                    }
                    logInfo("表 " + schema + "." + table + " 不存在，创建表");
                    String ddl = DatabaseConverter.generateTableDDL(targetDbType, targetTable);
                    logInfo("创建表 " + schema + "." + table + " 的DDL: " + ddl);
                    DBUtils.execute(targetConn, ddl);
                    // 建表后回读真实元数据：Doris 会把字段名规范化为小写，如果继续使用
                    // 源表转换结果（可能为大写）构造 Stream Load JSON，Doris 按字段名匹配时
                    // 会把所有行过滤掉并报 [DATA_QUALITY_ERROR]too many filtered rows。
                    targetTable = refreshCreatedTableMeta(targetConn, schema, table, targetTable);
                } else {
                    logInfo("表 " + schema + "." + table + " 已存在");
                    targetTable = DBUtils.getTableMetaData(this.datasource, targetConn, schema, table);
                }
                if ("overwrite".equals(this.model)) {
                    logInfo("清空表 " + schema + "." + table);
                    DBUtils.execute(targetConn, String.format("TRUNCATE TABLE %s", schema + "." + table));
                }
            } catch (SQLException e) {
                logError("获取表元数据失败，" + e.getMessage());
                throw new RuntimeException(e);
            }

            this.tableMetaMap.put(tableKey, targetTable);
        }

        return targetTable;
    }

    /**
     * 自动建表后回读目标表实际元数据，确保字段名与 Doris 实际列名一致（Doris 会规范化为小写）。
     * <p>读取失败时沿用建表前按源表转换出的元数据。</p>
     */
    private TableMeta refreshCreatedTableMeta(Connection targetConn, String schema, String table, TableMeta fallback) {
        try {
            TableMeta actual = DBUtils.getTableMetaData(this.datasource, targetConn, schema, table);
            if (actual != null && actual.columns() != null && !actual.columns().isEmpty()) {
                return actual;
            }
        } catch (SQLException e) {
            logDebug("读取新建表元数据失败，沿用源表转换结果：" + e.getMessage());
        }
        return fallback;
    }

    /**
     * 执行 Stream Load 数据写入，具体协议细节复用 {@link DorisStreamLoadWriter}。
     */
    private void streamLoadData(TableMeta targetTable, FlowFile flowFile, String eventType) throws IOException {
        TableMeta sourceTable = flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA) instanceof TableMeta meta
            ? meta
            : null;
        DorisStreamLoadWriter.INSTANCE.write(
            datasource,
            targetTable,
            sourceTable,
            flowFile.getJsonArray(),
            eventType,
            null,
            writerLog
        );
    }

    /**
     * 校验 Stream Load 响应体。保留该入口以兼容既有测试与调用方。
     */
    void validateStreamLoadResult(String responseBody, int recordCount, TableMeta targetTable) throws IOException {
        DorisStreamLoadWriter.validateResponse(responseBody, recordCount, targetTable, writerLog);
    }

    /**
     * 获取目标表名（参考JdbcOutput的实现）
     */
    private String getTargetTableName(FlowFile flowFile) {
        if (this.table != null && !this.table.trim().isEmpty()) {
            return this.table;
        }

        Object tableAttr = flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE);
        if (tableAttr != null) {
            return tableAttr.toString();
        }

        TableMeta tableMeta = (TableMeta) flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        if (tableMeta != null && tableMeta.getTable() != null) {
            return tableMeta.getTable();
        }

        throw new IllegalArgumentException("未配置目标表名，且无法从flowfile属性中获取表名");
    }

    /**
     * 获取目标schema（参考JdbcOutput的实现）
     */
    private String getTargetSchema(FlowFile flowFile) {
        if (this.schema != null && !this.schema.trim().isEmpty()) {
            return this.schema;
        }

        if (this.table != null && !this.table.trim().isEmpty() &&
            this.datasource != null && this.datasource.getDbschema() != null &&
            !this.datasource.getDbschema().trim().isEmpty()) {
            return this.datasource.getDbschema();
        }

        Object databaseAttr = flowFile.getAttribute(FlowFile.ATTRIBUTE_DATABASE);
        if (databaseAttr != null) {
            return databaseAttr.toString();
        }

        if (this.datasource != null && this.datasource.getDbschema() != null) {
            return this.datasource.getDbschema();
        }

        TableMeta tableMeta = (TableMeta) flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        if (tableMeta != null && tableMeta.getSchema() != null) {
            return tableMeta.getSchema();
        }

        return this.datasource.getDbschema();
    }

    /**
     * 从FlowFile中获取事件类型
     */
    private String getEventType(FlowFile flowFile) {
        Object eventTypeAttr = flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE);
        if (eventTypeAttr != null) {
            return eventTypeAttr.toString().toUpperCase();
        }
        return null;
    }

    // 自动注入方法
    public void setTable(String table) {
        this.table = table;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public void setDatasource(DatasourceInfo datasource) {
        this.datasource = datasource;
    }

    public String getSchema() {
        return schema;
    }

    public void setSchema(String schema) {
        this.schema = schema;
    }
}
