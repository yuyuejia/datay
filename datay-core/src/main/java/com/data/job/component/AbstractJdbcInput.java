package com.data.job.component;

import com.alibaba.fastjson2.JSONObject;
import com.data.datasource.provider.JdbcDataSourceProvider;
import com.data.expression.ParameterUtil;
import com.data.job.DatasourceInfo;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.job.util.TablePartitionPlanner;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * JDBC 输入组件抽象基类。
 * <p>
 * 负责源库流式读取的公共逻辑：多表解析（含 schema 全表发现）、增量字段与状态、查询构建、
 * 只进游标流式读取与分批、增量值类型化比较。子类只需通过 {@link #emitBatch} 决定每批记录的去向
 * （下沉为 FlowFile 或物化到 DuckDB），并按需覆写增量状态持久化与物化资源准备。
 */
public abstract class AbstractJdbcInput extends FlowComponent {

    protected String schema;
    protected String table;
    protected String incrColumn;
    /** 每张表用于切分读取任务的分区字段，JSON 格式：{"table":"column"}；为空时回退单列主键。 */
    protected String partitionColumn;
    protected String where;
    protected String ytenantId;
    protected DatasourceInfo datasource;

    // 源端 Provider 缓存，避免逐行解析 JDBC URL
    private JdbcDataSourceProvider sourceProvider;
    private boolean sourceProviderResolved;

    // 流式读取配置
    protected static final int FETCH_SIZE = 10000;

    // 默认每个分区的目标行数
    protected static final int DEFAULT_SPLIT_SIZE = 100000;

    // 每个 FlowFile 承载的记录数；<= 0 表示未配置，回退为 maxRowsPerPartition 或 FETCH_SIZE
    protected int batchSize = 0;

    // 每个分区的目标行数；<= 0 时回退默认值
    protected int splitSize = DEFAULT_SPLIT_SIZE;

    // 兼容旧任务的每批行数配置；<= 0 表示未配置
    protected int maxRowsPerPartition = -1;

    // 增量同步状态存储（多表支持）：本次运行观察到的最新值
    protected final Map<String, Object> lastIncrValues = new ConcurrentHashMap<>();

    // 本次运行启动时加载的历史增量水位，用于构建查询条件；运行期间不随读取推进
    protected final Map<String, Object> loadedIncrValues = new ConcurrentHashMap<>();

    // 增量水位是否已加载：并发线程只加载一次，避免读到本次运行中途推进的水位
    private boolean incrStatusLoaded = false;

    // 每张表的分区任务缓存：先生成全部区块查询 SQL，供所有并发线程共享消费
    private final Map<String, TableReadTask> tableReadTasks = new ConcurrentHashMap<>();

    // 任一并发线程读取失败时，禁止推进增量水位
    private volatile boolean partitionReadFailed = false;

    // 本次运行解析出的完整表清单，调试模式下写入 FlowFile 供下游获取表名
    private volatile List<String> debugTableNames = List.of();

    // 多表解析结果缓存：并发线程只做一次 schema 表发现，避免每个线程重复查询
    private volatile String parsedTablesKey;
    private volatile List<String> parsedTables;

    protected AbstractJdbcInput() {
        setType(ComponentType.SOURCE);
    }

    /**
     * 子类实现：处理一批记录。
     */
    protected abstract void emitBatch(List<JSONObject> batchRecords, TableMeta srcTable) throws SQLException;

    /**
     * 子类实现：读取完成后持久化增量状态。默认不处理（由子类在下沉数据时随 FlowFile 携带状态）。
     */
    protected void persistIncrStatus(TableMeta srcTable, Object lastIncrValue) {
    }

    /**
     * 无数据时是否发送一个空批次。流式模式需要，以便下游感知表边界；物化模式不需要。
     */
    protected boolean emitEmptyBatch() {
        return false;
    }

    /**
     * 处理开始前的钩子，便于子类准备额外资源（如打开 DuckDB 连接）。
     */
    protected void beforeProcess() throws SQLException {
    }

    /**
     * 处理结束后的钩子，便于子类释放额外资源。
     */
    protected void afterProcess() throws SQLException {
    }

    /**
     * 读取单表前的钩子，便于子类准备目标资源（如解析 DuckDB 目标表元数据）。
     */
    protected void beforeMigrateTable(TableMeta srcTable) throws SQLException {
    }

    @Override
    public void execute(FlowFile flowFile) {
        List<String> tables = parseTables();
        this.debugTableNames = List.copyOf(tables);
        Map<String, String> incrColumns = parseIncrColumns(tables);
        Map<String, String> partitionColumns = parsePartitionColumns(tables);

        // 加载增量同步状态
        loadIncrStatus(incrColumns);

        try {
            beforeProcess();
            try {
                String sourceDBType = DBUtils.getDBType(datasource.getType(), datasource.getUrl());
                for (String tableName : tables) {
                    String trimmedTable = tableName.trim();
                    String sourceSchema = resolveSchema();

                    TableMeta srcTable;
                    TableReadTask task;
                    // 元数据/分区统计只用短连接，避免把连接一直占着；分区 SQL 执行时再单独获取连接。
                    try (Connection metaConn = getSourceConnection()) {
                        srcTable = DBUtils.getTableMetaData(datasource, metaConn, sourceSchema, trimmedTable);
                        // 表结构元数据不包含表注释，补充后随 flowfile 传给输出组件，自动建表时才能保留表注释
                        String tableComment = DBUtils.getTableComment(metaConn, null, sourceSchema, trimmedTable);
                        if (tableComment != null && !tableComment.isBlank()) {
                            srcTable.setComment(tableComment);
                        }
                        srcTable.setDbType(sourceDBType);
                        // DuckDB 等无界字符串源：同步前按实际数据推断字段长度，避免目标端全部落成 TEXT/CLOB
                        JdbcDataSourceProvider sourceMetadataProvider = resolveSourceProvider();
                        if (sourceMetadataProvider != null) {
                            sourceMetadataProvider.enrichTableMetaForSync(metaConn, sourceSchema, trimmedTable, srcTable);
                        }

                        String tableIncrColumn = incrColumns.get(trimmedTable);

                        // 调试模式仅保留 0 号线程采样，避免并发线程重复采样
                        if (isDebugMode() && getParallelism() > 1 && getWorkerIndex() != 0) {
                            logInfo("调试模式：当前线程 " + getWorkerIndex() + " 不参与采样，表 " + trimmedTable);
                            continue;
                        }

                        // 每张表只生成一次分区 SQL，所有并发线程共享同一个任务队列
                        TableMeta tableMeta = srcTable;
                        task = tableReadTasks.computeIfAbsent(
                            trimmedTable,
                            key -> buildTableReadTask(
                                metaConn, tableMeta, tableIncrColumn,
                                partitionColumns.get(trimmedTable), flowFile));
                    }

                    try {
                        executePartitions(task);
                    } catch (SQLException e) {
                        logInfo("处理表 " + trimmedTable + " 时发生错误: " + e.getMessage());
                        throw new RuntimeException("数据迁移失败", e);
                    }
                }
            } finally {
                afterProcess();
            }
        } catch (SQLException e) {
            logInfo("数据库连接失败: " + e.getMessage());
            throw new RuntimeException("数据迁移失败", e);
        }
    }

    /**
     * 调试模式下把本次运行解析出的完整表清单写入 FlowFile，供下游组件获取多表表名。
     */
    @Override
    protected List<String> debugSourceTableNames() {
        return debugTableNames;
    }

    /**
     * 消费当前表的分区队列：所有并发线程共享同一个队列，每次取一条分区 SQL 执行。
     *
     * <p>每个分区单独获取并关闭源端连接，避免一个连接被长时间占用（例如大表全量同步或
     * 服务端/中间网络设备主动 reset 空闲连接）。连接池本身仍会复用底层连接，因此不会为
     * 每个分区创建新的物理连接。</p>
     */
    private void executePartitions(TableReadTask task) throws SQLException {
        String sql;
        while ((sql = task.partitionSqls.poll()) != null) {
            boolean success = false;
            try (Connection partitionConn = getSourceConnection()) {
                beforeMigrateTable(task.srcTable);
                migrateDataByQuery(partitionConn, task.srcTable, task.tableIncrColumn, sql);
                success = true;
            } finally {
                task.complete(success);
            }
        }
    }

    /**
     * 为单表生成分区查询 SQL。
     *
     * <p>优先使用表配置中指定的分区字段；未配置、字段不存在或类型不支持时回退单列主键。
     * 有可用分区字段时按 {@code splitSize} 计算分区数并生成区间查询；分区字段存在 NULL 时
     * 额外生成一个 {@code column IS NULL} 分区，避免范围查询漏掉空值行。所有 SQL 只生成一次，
     * 供并发线程共享执行。</p>
     */
    private TableReadTask buildTableReadTask(Connection conn, TableMeta srcTable, String tableIncrColumn,
                                             String configuredPartitionColumn, FlowFile flowFile) {
        String condition = buildCondition(srcTable, tableIncrColumn, flowFile);
        List<String> queries = new ArrayList<>();

        if (isDebugMode()) {
            queries.add(buildSelectQuery(srcTable, condition, null));
            return new TableReadTask(srcTable, tableIncrColumn, queries);
        }

        ColumnMeta partitionColumn = resolvePartitionColumn(srcTable, configuredPartitionColumn);
        if (partitionColumn == null) {
            queries.add(buildSelectQuery(srcTable, condition, null));
            logInfo("表 " + srcTable.getTable() + " 没有可用的分区字段，整表作为一个分区读取");
            return new TableReadTask(srcTable, tableIncrColumn, queries);
        }
        String sourceLabel = isConfiguredPartitionColumn(configuredPartitionColumn, partitionColumn) ? "配置字段" : "主键";

        int effectiveSplitSize = effectiveSplitSize();
        TablePartitionPlanner.Stats stats = null;
        try {
            stats = TablePartitionPlanner.queryStats(
                conn, qualifyTable(srcTable), partitionColumn.getName(), condition);
        } catch (SQLException e) {
            logInfo("获取表 " + srcTable.getTable() + " 分区统计失败: " + e.getMessage() + "，整表读取");
        }

        if (stats == null || !stats.hasRange() || stats.getCount() <= 0) {
            queries.add(buildSelectQuery(srcTable, condition, null));
            if (stats != null) {
                logInfo("表 " + srcTable.getTable() + " 没有可用的分区范围，整表读取");
            }
            return new TableReadTask(srcTable, tableIncrColumn, queries);
        }

        if (stats.getCount() <= effectiveSplitSize) {
            queries.add(buildSelectQuery(srcTable, condition, null));
            logInfo("表 " + srcTable.getTable() + " 待读取 " + stats.getCount()
                + " 行，不超过 splitSize " + effectiveSplitSize + "，整表读取");
            return new TableReadTask(srcTable, tableIncrColumn, queries);
        }

        TablePartitionPlanner.Plan plan = TablePartitionPlanner.planByRowCount(
            partitionColumn, stats.getMin(), stats.getMax(), stats.getCount(), effectiveSplitSize,
            srcTable.getDbType());
        if (!plan.isPartitionable()) {
            queries.add(buildSelectQuery(srcTable, condition, null));
            logInfo("表 " + srcTable.getTable() + " 无法按" + sourceLabel + " " + partitionColumn.getName()
                + " 生成有效区间，整表读取");
            return new TableReadTask(srcTable, tableIncrColumn, queries);
        }

        for (int i = 0; i < plan.size(); i++) {
            queries.add(buildSelectQuery(srcTable, condition, plan.predicate(i)));
        }
        // 范围查询不包含 NULL：用户指定的分区字段可空时补一个 NULL 分区，保证数据不丢
        boolean hasNullPartition = stats.hasNulls();
        if (hasNullPartition) {
            queries.add(buildSelectQuery(srcTable, condition, partitionColumn.getName() + " IS NULL"));
        }
        logInfo("表 " + srcTable.getTable() + " 使用" + sourceLabel + " " + partitionColumn.getName()
            + " 分区，待读取 " + stats.getCount() + " 行，splitSize " + effectiveSplitSize
            + "，实际分区数 " + plan.size() + (hasNullPartition ? "（含 1 个 NULL 分区）" : ""));
        return new TableReadTask(srcTable, tableIncrColumn, queries);
    }

    /**
     * 选择分区字段：优先使用表配置中指定的字段，字段不存在或类型不支持时回退单列主键。
     */
    private ColumnMeta resolvePartitionColumn(TableMeta srcTable, String configuredColumn) {
        if (configuredColumn != null && !configuredColumn.trim().isEmpty()) {
            String columnName = configuredColumn.trim();
            ColumnMeta configured = findColumn(srcTable, columnName);
            if (configured == null) {
                logInfo("表 " + srcTable.getTable() + " 配置的分区字段 " + columnName
                    + " 不存在，回退单列主键");
            } else if (!TablePartitionPlanner.supportsPartitionField(configured)) {
                logInfo("表 " + srcTable.getTable() + " 配置的分区字段 " + columnName
                    + " 类型不支持分区，回退单列主键");
            } else {
                return configured;
            }
        }
        return resolveSinglePrimaryKey(srcTable);
    }

    private ColumnMeta findColumn(TableMeta srcTable, String columnName) {
        for (ColumnMeta column : srcTable.columns()) {
            if (columnName.equals(column.getName()) || columnName.equalsIgnoreCase(column.getName())) {
                return column;
            }
        }
        return null;
    }

    private boolean isConfiguredPartitionColumn(String configuredColumn, ColumnMeta partitionColumn) {
        return configuredColumn != null && configuredColumn.trim().equalsIgnoreCase(partitionColumn.getName());
    }

    /**
     * 选择单列主键作为分区字段；复合主键或类型不支持时返回 {@code null}。
     */
    private ColumnMeta resolveSinglePrimaryKey(TableMeta srcTable) {
        List<ColumnMeta> primaryKeys = new ArrayList<>();
        for (ColumnMeta column : srcTable.columns()) {
            if (column.isPrimaryKey()) {
                primaryKeys.add(column);
            }
        }
        if (primaryKeys.size() == 1 && TablePartitionPlanner.supports(primaryKeys.get(0))) {
            return primaryKeys.get(0);
        }
        return null;
    }

    /**
     * 单表分区任务：保存整表所有分区 SQL 和完成计数，供多个并发线程共享消费。
     */
    private final class TableReadTask {

        private final TableMeta srcTable;
        private final String tableIncrColumn;
        private final Queue<String> partitionSqls;
        private final AtomicInteger remaining;
        private final AtomicBoolean failed = new AtomicBoolean(false);

        private TableReadTask(TableMeta srcTable, String tableIncrColumn, List<String> queries) {
            this.srcTable = srcTable;
            this.tableIncrColumn = tableIncrColumn;
            this.partitionSqls = new ConcurrentLinkedQueue<>(queries);
            this.remaining = new AtomicInteger(queries.size());
        }

        /**
         * 一条分区 SQL 执行完成后调用；最后一个分区完成时统一持久化该表的增量水位。
         */
        private void complete(boolean success) {
            if (!success) {
                failed.set(true);
                partitionReadFailed = true;
            }
            if (remaining.decrementAndGet() == 0) {
                if (!failed.get() && !partitionReadFailed) {
                    persistTableStatus(srcTable);
                }
            }
        }
    }

    /**
     * 构造带数据库方言限定的源表名。
     *
     * <p>DuckLake / Polaris 等需要显式 catalog 的数据源由
     * {@link JdbcDataSourceProvider#qualifiedTableName} 生成 {@code catalog.schema.table}；
     * 其余数据源由 Provider 按方言分别引用 schema 与表名，避免含连字符的数据库名
     * （如 MySQL 的 {@code ry-vue}）被解析成减法表达式。</p>
     */
    private String qualifiedTableName(String tableSchema, String tableName) {
        JdbcDataSourceProvider provider = resolveSourceProvider();
        // 只有需要显式 catalog 的数据源（DuckLake / Polaris / Quack）才使用 Provider 的完整限定名，
        // 其余数据源保持原有 schema.table 形式，但由 Provider 负责必要的标识符引用。
        if (provider != null && provider.targetCatalog(datasource) != null) {
            return provider.qualifiedTableName(datasource, tableSchema, tableName);
        }
        if (provider != null) {
            return provider.qualifiedSourceTableName(datasource, tableSchema, tableName);
        }
        return tableSchema == null || tableSchema.trim().isEmpty() ? tableName : tableSchema + "." + tableName;
    }

    private String qualifyTable(TableMeta table) {
        String tableSchema = table.getSchema();
        if (tableSchema == null || tableSchema.trim().isEmpty()) {
            tableSchema = resolveSchema();
        }
        return qualifiedTableName(tableSchema, table.getTable());
    }

    private void persistTableStatus(TableMeta srcTable) {
        Object lastValue = lastIncrValues.get(srcTable.getTable());
        if (lastValue != null) {
            persistIncrStatus(srcTable, lastValue);
        }
    }

    /**
     * 打开源数据库连接。
     */
    protected Connection getSourceConnection() throws SQLException {
        // 通过数据源类型解析连接（支持通用 JDBC 等需要按类型加载自定义驱动的数据源）
        return DBUtils.getConnection(datasource);
    }

    /**
     * 解析本次读取使用的 schema：优先使用配置的 schema，否则回退到数据源的 dbschema。
     */
    protected String resolveSchema() {
        if (schema != null && !schema.trim().isEmpty()) {
            return schema;
        }
        return datasource.getDbschema();
    }

    /**
     * 解析多表配置。
     * 当 table 为空但 schema 不为空时，获取当前 schema 下的所有表进行同步。
     * <p>并发线程共享同一个组件实例，这里对解析结果做缓存，保证 schema 表发现只执行一次。</p>
     */
    protected List<String> parseTables() {
        String key = String.valueOf(schema) + "\u0000" + String.valueOf(table);
        List<String> cached = parsedTables;
        if (cached != null && key.equals(parsedTablesKey)) {
            return cached;
        }
        synchronized (this) {
            if (parsedTables == null || !key.equals(parsedTablesKey)) {
                parsedTables = List.copyOf(resolveTables());
                parsedTablesKey = key;
            }
            return parsedTables;
        }
    }

    private List<String> resolveTables() {
        if ((table == null || table.trim().isEmpty())
                && schema != null && !schema.trim().isEmpty()) {
            try (Connection conn = getSourceConnection()) {
                List<TableMeta> tableList = DBUtils.getBaseTableList(conn, schema);
                if (tableList.isEmpty()) {
                    throw new IllegalArgumentException("schema " + schema + " 下没有找到任何表");
                }
                List<String> tables = new ArrayList<>();
                for (TableMeta tableMeta : tableList) {
                    String tableName = tableMeta.getTable();
                    // 备份表、临时表不参与同步
                    if (tableName.endsWith("_backup") || tableName.endsWith("_tmp")) {
                        continue;
                    }
                    tables.add(tableName);
                }
                // 并发线程需要一致的顺序，保证不可分区时按表序号分发不会重复或遗漏
                tables.sort(String::compareToIgnoreCase);
                logInfo("获取schema " + schema + " 下的所有表，共 " + tables.size() + " 个表.");
                return tables;
            } catch (SQLException e) {
                throw new RuntimeException("获取schema下表列表失败: " + e.getMessage(), e);
            }
        }

        if (table == null || table.trim().isEmpty()) {
            throw new IllegalArgumentException("table参数不能为空");
        }
        String[] tables = table.split(",");
        if (tables.length == 0) {
            throw new IllegalArgumentException("table参数格式错误，应包含至少一个表名");
        }
        List<String> result = new ArrayList<>(tables.length);
        for (String tableName : tables) {
            result.add(tableName.trim());
        }
        return result;
    }

    /**
     * 解析增量字段配置（JSON格式）。
     * 格式示例：{"table1": "id", "table2": "update_time"}
     */
    protected Map<String, String> parseIncrColumns(List<String> tables) {
        Map<String, String> incrColumns = new HashMap<>();
        if (incrColumn != null && !incrColumn.trim().isEmpty()) {
            try {
                // 尝试解析为JSON
                JSONObject json = JSONObject.parseObject(incrColumn);
                for (String key : json.keySet()) {
                    incrColumns.put(key, json.getString(key));
                }
            } catch (Exception e) {
                // 如果不是JSON格式，则按旧方式处理（单表）
                if (tables.size() == 1) {
                    incrColumns.put(tables.get(0), incrColumn.trim());
                } else {
                    logInfo("警告：多表同步时incrColumn应为JSON格式，当前使用默认配置");
                }
            }
        }
        return incrColumns;
    }

    /**
     * 解析每张表的分区字段配置（JSON格式）。
     * <p>格式示例：{@code {"table1": "update_time", "table2": "id"}}；单表也兼容直接填字段名。
     * 未配置的表回退单列主键。
     */
    protected Map<String, String> parsePartitionColumns(List<String> tables) {
        Map<String, String> partitionColumns = new HashMap<>();
        if (partitionColumn == null || partitionColumn.trim().isEmpty()) {
            return partitionColumns;
        }
        try {
            JSONObject json = JSONObject.parseObject(partitionColumn);
            if (json == null) {
                return partitionColumns;
            }
            for (String key : json.keySet()) {
                String value = json.getString(key);
                if (value != null && !value.trim().isEmpty()) {
                    partitionColumns.put(key, value.trim());
                }
            }
        } catch (Exception e) {
            // 非 JSON 格式：单表时按字段名处理，多表时忽略并回退默认分区字段
            if (tables.size() == 1) {
                partitionColumns.put(tables.get(0), partitionColumn.trim());
            } else {
                logInfo("警告：多表同步时 partitionColumn 应为 JSON 格式，当前使用默认分区字段");
            }
        }
        return partitionColumns;
    }

    /**
     * 加载增量同步状态。
     * <p>并发读取时多个线程共享同一个组件实例，只允许加载一次，避免线程读到本次运行中途推进的水位。</p>
     */
    protected synchronized void loadIncrStatus(Map<String, String> incrColumns) {
        if (incrStatusLoaded) {
            return;
        }
        for (String tableName : incrColumns.keySet()) {
            String statusKey = "lastIncrValue." + tableName;
            Object lastValue = getStatus(statusKey);
            if (lastValue != null) {
                loadedIncrValues.put(tableName, lastValue);
                lastIncrValues.put(tableName, lastValue);
                logInfo("加载表 " + tableName + " 的上次增量值: " + lastValue);
            }
        }
        incrStatusLoaded = true;
    }

    /**
     * 流式读取单表数据并分批交给子类处理。
     */
    protected void migrateData(Connection srcConn, TableMeta srcTable, String tableIncrColumn) throws SQLException {
        migrateData(srcConn, srcTable, tableIncrColumn, null);
    }

    /**
     * 流式读取单表数据并分批交给子类处理。
     *
     * @param flowFile 触发本次读取的 FlowFile，用于解析 WHERE 条件中的动态参数
     */
    protected void migrateData(Connection srcConn, TableMeta srcTable, String tableIncrColumn, FlowFile flowFile)
            throws SQLException {
        migrateData(srcConn, srcTable, tableIncrColumn, flowFile, null);
    }

    /**
     * 流式读取单表数据并分批交给子类处理。
     *
     * @param flowFile          触发本次读取的 FlowFile，用于解析 WHERE 条件中的动态参数
     * @param partitionPredicate 当前线程负责的分区谓词，为 {@code null} 时读取整表
     */
    protected void migrateData(Connection srcConn, TableMeta srcTable, String tableIncrColumn, FlowFile flowFile,
                               String partitionPredicate) throws SQLException {
        String srcQuery = buildQuery(srcTable, tableIncrColumn, flowFile, partitionPredicate);
        migrateDataByQuery(srcConn, srcTable, tableIncrColumn, srcQuery);
    }

    /**
     * 执行一条已经生成好的查询 SQL，并流式读取、分批交给子类处理。
     */
    protected void migrateDataByQuery(Connection srcConn, TableMeta srcTable, String tableIncrColumn,
                                      String srcQuery) throws SQLException {
        logInfo("执行查询: " + srcQuery);

        try (Statement srcStmt = DBUtils.createStreamStatement(srcTable.getDbType(), srcConn);
             ResultSet rs = srcStmt.executeQuery(srcQuery)) {
            // 列名/类型在查询期间固定，提前读一次，避免每行每列都调用 getMetaData()
            ResultSetMetaData metaData = rs.getMetaData();
            int columnCount = metaData.getColumnCount();
            String[] columnNames = new String[columnCount + 1];
            int[] columnTypes = new int[columnCount + 1];
            String[] columnTypeNames = new String[columnCount + 1];
            int incrColumnIndex = -1;
            for (int i = 1; i <= columnCount; i++) {
                // Hive 等驱动返回的 getColumnName 可能带表名前缀（如 flow_src.id），
                // 统一取列标签，保证与表元数据中的字段名一致。
                columnNames[i] = DBUtils.getResultColumnName(metaData, i);
                columnTypes[i] = metaData.getColumnType(i);
                columnTypeNames[i] = metaData.getColumnTypeName(i);
                if (incrColumnIndex < 0 && tableIncrColumn != null && tableIncrColumn.equals(columnNames[i])) {
                    incrColumnIndex = i;
                }
            }

            int batchCount = 0;
            int batchLimit = effectiveBatchSize();
            List<JSONObject> batchRecords = new ArrayList<>();
            Object currentTableLastIncrValue = lastIncrValues.get(srcTable.getTable());

            while (rs.next()) {
                JSONObject jsonRecord = new JSONObject(columnCount);
                for (int i = 1; i <= columnCount; i++) {
                    int incrColumnSqlType = columnTypes[i];
                    Object value = readColumnValue(rs, i, incrColumnSqlType, columnTypeNames[i], srcTable);
                    jsonRecord.put(columnNames[i], value);

                    // 记录增量字段的最大值；并发读取时共享水位只增不减。
                    // 增量字段值为 null 时跳过水位更新：ConcurrentHashMap 不允许 null value，
                    // 直接 merge 会抛 NullPointerException。
                    if (i == incrColumnIndex && value != null) {
                        if (currentTableLastIncrValue == null || compareIncrValue(value, currentTableLastIncrValue, incrColumnSqlType) > 0) {
                            currentTableLastIncrValue = value;
                            mergeLastIncrValue(srcTable.getTable(), value, incrColumnSqlType);
                        }
                    }
                }
                batchRecords.add(jsonRecord);
                batchCount++;

                // 每 batchLimit 条记录作为一组交给子类处理
                if (batchCount % batchLimit == 0) {
                    emitBatch(batchRecords, srcTable);
                    batchRecords.clear();
                    logInfo("已处理 " + batchCount + " 条记录, table: " + srcTable.getTable());
                }

                // 调试模式：达到采样行数上限后停止读取
                if (getContext() != null && getContext().isDebugMode() && batchCount >= getContext().getDebugRowLimit()) {
                    logInfo("调试模式：表 " + srcTable.getTable() + " 达到采样行数上限 " + getContext().getDebugRowLimit());
                    break;
                }
            }

            // 处理剩余记录；流式模式下记录为 0 时也发送一个空数据事件
            if (!batchRecords.isEmpty() || (emitEmptyBatch() && batchCount == 0)) {
                emitBatch(batchRecords, srcTable);
            }

            logInfo("表 " + srcTable.getTable() + " 同步完成，共处理 " + batchCount + " 条记录");
        }
    }

    /**
     * 读取列值。
     *
     * <p>SQL Server 的 {@code TIME} 通过 {@code getObject} 返回 {@link java.sql.Time}（本地墙上时间），
     * 后续按 UTC 还原会发生时区偏移（如 12:34 变 04:34），因此直接读取为 {@link LocalTime}。
     */
    protected Object readColumnValue(ResultSet rs, int index, int sqlType, TableMeta table) throws SQLException {
        return readColumnValue(rs, index, sqlType, null, table);
    }

    protected Object readColumnValue(ResultSet rs, int index, int sqlType, String typeName, TableMeta table)
        throws SQLException {
        Object value;
        JdbcDataSourceProvider provider = resolveSourceProvider();
        if (sqlType == Types.TIME) {
            // JDBC 的 TIME 是本地墙上时间，直接读取为 LocalTime，避免按 UTC 还原导致时区偏移
            value = null;
            try {
                value = rs.getObject(index, LocalTime.class);
            } catch (SQLException | AbstractMethodError | UnsupportedOperationException e) {
                // 驱动不支持 java.time 时退回 java.sql.Time
            }
            if (value == null) {
                java.sql.Time time = rs.getTime(index);
                value = time == null ? null : time.toLocalTime();
            }
        } else if (provider != null) {
            ColumnMeta column = null;
            if (table != null && index > 0 && index <= table.columns().size()) {
                column = table.columns().get(index - 1);
            }
            value = provider.readSourceValue(rs, index, sqlType, typeName, column);
        } else if (table != null && "SQLSERVER".equalsIgnoreCase(table.getDbType())) {
            String actualTypeName = typeName != null ? typeName : rs.getMetaData().getColumnTypeName(index);
            if ("datetimeoffset".equalsIgnoreCase(actualTypeName)) {
                value = rs.getObject(index, OffsetDateTime.class);
            } else {
                value = rs.getObject(index);
            }
        } else {
            value = rs.getObject(index);
        }
        return normalizeReadValue(table, index, value);
    }

    /**
     * 按源端 Provider 归一化列值（如 ClickHouse 数组 -> JSONArray、无符号整数 -> BigInteger）。
     */
    private Object normalizeReadValue(TableMeta table, int index, Object value) {
        JdbcDataSourceProvider provider = resolveSourceProvider();
        if (provider == null) {
            return value;
        }
        ColumnMeta column = null;
        if (table != null && index > 0 && index <= table.columns().size()) {
            column = table.columns().get(index - 1);
        }
        return provider.normalizeReadValue(column, value);
    }

    private JdbcDataSourceProvider resolveSourceProvider() {
        if (!sourceProviderResolved) {
            sourceProvider = DBUtils.resolveJdbcProvider(datasource);
            sourceProviderResolved = true;
        }
        return sourceProvider;
    }

    /**
     * 将单行增量字段值合并到共享水位，只保留较大值。
     *
     * <p>{@link ConcurrentHashMap#merge} 不接受 {@code null} value，因此增量字段为
     * {@code null} 时直接跳过水位更新。</p>
     */
    protected void mergeLastIncrValue(String tableName, Object value, int sqlType) {
        if (value == null) {
            return;
        }
        lastIncrValues.merge(tableName, value, (oldValue, newValue) ->
            compareIncrValue(newValue, oldValue, sqlType) > 0 ? newValue : oldValue);
    }

    /**
     * 根据增量字段的 JDBC 类型比较两个值的大小，用于确定最大值。
     * <p>
     * 整数、浮点、定点、时间类型分别走对应的快速比较，避免统一 toString 后字符串/字典序比较导致的
     * 错误（如「99999 > 100000」）以及每行重复的字符串解析开销。
     */
    protected int compareIncrValue(Object a, Object b, int sqlType) {
        if (a == null && b == null) {
            return 0;
        }
        if (a == null) {
            return -1;
        }
        if (b == null) {
            return 1;
        }

        switch (sqlType) {
            case Types.TINYINT:
            case Types.SMALLINT:
            case Types.INTEGER:
            case Types.BIGINT:
                return Long.compare(toLong(a), toLong(b));
            case Types.FLOAT:
            case Types.REAL:
            case Types.DOUBLE:
                return Double.compare(toDouble(a), toDouble(b));
            case Types.NUMERIC:
            case Types.DECIMAL:
                return toBigDecimal(a).compareTo(toBigDecimal(b));
            case Types.DATE:
            case Types.TIME:
            case Types.TIME_WITH_TIMEZONE:
            case Types.TIMESTAMP:
            case Types.TIMESTAMP_WITH_TIMEZONE:
                return Long.compare(toEpochMillis(a), toEpochMillis(b));
            default:
                return a.toString().compareTo(b.toString());
        }
    }

    private long toLong(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : Long.parseLong(value.toString());
    }

    private double toDouble(Object value) {
        return value instanceof Number ? ((Number) value).doubleValue() : Double.parseDouble(value.toString());
    }

    private BigDecimal toBigDecimal(Object value) {
        return value instanceof BigDecimal ? (BigDecimal) value : new BigDecimal(value.toString());
    }

    private long toEpochMillis(Object value) {
        if (value instanceof java.sql.Timestamp) {
            return ((java.sql.Timestamp) value).getTime();
        }
        if (value instanceof java.sql.Date) {
            return ((java.sql.Date) value).getTime();
        }
        if (value instanceof java.sql.Time) {
            return ((java.sql.Time) value).getTime();
        }
        if (value instanceof java.util.Date) {
            return ((java.util.Date) value).getTime();
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }

        // 增量状态通过 FlowFile 持久化后时间类型会变成字符串（如 2026-11-09 10:00:49.0），
        // 需要先按日期时间解析，不能直接 Long.parseLong，否则时间字段的增量同步会失败。
        String text = value.toString().trim();
        try {
            return Timestamp.valueOf(text).getTime();
        } catch (IllegalArgumentException ignored) {
            // 非 "yyyy-MM-dd HH:mm:ss" 格式，继续尝试 ISO 格式
        }
        try {
            return LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli();
        } catch (Exception ignored) {
            // 非日期格式，按数字时间戳解析
        }
        return Long.parseLong(text);
    }

    /**
     * 构建查询语句，支持增量同步与 where 动态参数替换（多表版本）。
     */
    protected String buildQuery(TableMeta srcTable, String tableIncrColumn) {
        return buildQuery(srcTable, tableIncrColumn, null, null);
    }

    /**
     * 构建查询语句，支持增量同步与 where 动态参数替换（多表版本）。
     *
     * @param flowFile 触发本次读取的 FlowFile，用于解析 where 中的动态参数；为 null 时仍会解析
     *                 {@code #{...}} 内置参数，属性类参数保持原样
     */
    protected String buildQuery(TableMeta srcTable, String tableIncrColumn, FlowFile flowFile) {
        return buildQuery(srcTable, tableIncrColumn, flowFile, null);
    }

    /**
     * 构建查询语句，支持增量同步、where 动态参数替换和分区谓词（多表版本）。
     *
     * @param partitionPredicate 当前线程负责的分区谓词，为 {@code null} 时不追加分区条件
     */
    protected String buildQuery(TableMeta srcTable, String tableIncrColumn, FlowFile flowFile, String partitionPredicate) {
        String condition = buildCondition(srcTable, tableIncrColumn, flowFile);
        return buildSelectQuery(srcTable, condition, partitionPredicate);
    }

    /**
     * 返回当前表实际使用的 where 条件。
     *
     * <p>默认直接返回组件配置的 {@link #where}。子类可以按表元数据决定是否应用、替换或追加条件，
     * 例如整库同步时只对包含租户字段的表应用租户过滤。</p>
     *
     * @param srcTable 当前表元数据
     * @return 当前表的 where 条件；为 {@code null} 或空时不追加条件
     */
    protected String whereForTable(TableMeta srcTable) {
        return where;
    }

    /**
     * 构建 where + 增量条件（不含分区谓词）。
     *
     * <p>分区统计和所有分区 SQL 复用同一个条件，避免动态参数（如 {@code #{NOW}}）在多次调用间漂移。</p>
     *
     * @return 条件 SQL；没有条件时返回 {@code null}
     */
    protected String buildCondition(TableMeta srcTable, String tableIncrColumn, FlowFile flowFile) {
        StringBuilder condition = new StringBuilder();

        // 处理 where 条件，支持 ${ytenantid} 以及 ${attr:属性名}、${属性名}、${FLOW_FILE_DATA}、#{...} 等动态参数
        String processedWhere = resolveWhere(whereForTable(srcTable), flowFile);
        if (processedWhere != null && !processedWhere.trim().isEmpty()) {
            condition.append(processedWhere);
        }

        // 如果增量字段不为空，添加增量条件
        if (tableIncrColumn != null && !tableIncrColumn.trim().isEmpty()) {
            Object lastIncrValue = loadedIncrValues.get(srcTable.getTable());
            if (lastIncrValue != null) {
                if (condition.length() > 0) {
                    condition.append(" AND ");
                }
                // 如果上次有保存的增量值，查询大于该值的记录
                if (lastIncrValue instanceof String) {
                    condition.append(tableIncrColumn).append(" > '").append(lastIncrValue).append("'");
                } else {
                    condition.append(tableIncrColumn).append(" > ").append(lastIncrValue);
                }
                logInfo("表 " + srcTable.getTable() + " 使用增量同步，查询条件: " + tableIncrColumn + " > " + lastIncrValue);
            } else {
                // 第一次执行，查询所有记录
                logInfo("表 " + srcTable.getTable() + " 首次增量同步，查询所有记录");
            }
        }

        return condition.length() == 0 ? null : condition.toString();
    }

    /**
     * 根据基础条件和分区谓词生成最终 SELECT 语句。
     */
    protected String buildSelectQuery(TableMeta srcTable, String condition, String partitionPredicate) {
        StringBuilder query = new StringBuilder();
        query.append("SELECT * FROM ");
        String tableSchema = srcTable.getSchema();
        if (tableSchema == null || tableSchema.trim().isEmpty()) {
            tableSchema = resolveSchema();
        }
        query.append(qualifiedTableName(tableSchema, srcTable.getTable()));

        boolean hasCondition = condition != null && !condition.trim().isEmpty();
        if (hasCondition) {
            query.append(" WHERE ").append(condition);
        }

        // 追加当前分区条件
        if (partitionPredicate != null && !partitionPredicate.trim().isEmpty()) {
            query.append(hasCondition ? " AND " : " WHERE ");
            query.append("(").append(partitionPredicate).append(")");
        }

        String sql = query.toString();
        if (getContext() != null && getContext().isDebugMode()) {
            // 调试模式：把采样行数上限下推到 SQL，具体语法由数据源 Provider 决定
            return DBUtils.applyRowLimit(sql, datasource, getContext().getDebugRowLimit());
        }
        return sql;
    }

    /**
     * 解析 where 条件中的动态参数。
     *
     * <p>支持的参数语法与其他组件保持一致：{@code ${ytenantid}}（兼容旧配置）、
     * {@code ${attr:属性名}}、{@code ${属性名}}、{@code ${FLOW_FILE_DATA}} 以及 {@code #{...}}
     * 内置参数。参数值来自触发本次读取的 FlowFile；无法解析的参数保持原样并记录告警。</p>
     *
     * <p>注意：参数值直接拼接进 SQL，字符串/日期需要自行加引号，例如
     * {@code stat_date >= '${attr:start_date}'}；请确保参数来源可信。</p>
     *
     * @param where    配置的 where 条件
     * @param flowFile 触发本次读取的 FlowFile，可为 null
     * @return 替换参数后的 where 条件
     */
    protected String resolveWhere(String where, FlowFile flowFile) {
        if (where == null || where.trim().isEmpty()) {
            return where;
        }

        String resolved = where;
        // 兼容旧的租户占位符，取值来自组件配置的 ytenantId
        if (ytenantId != null) {
            resolved = resolved.replace("${ytenantid}", ytenantId);
        }

        try {
            ParameterUtil.ReplacementResult result = ParameterUtil.replaceParametersStrict(
                resolved,
                flowFile,
                null,
                getContext()
            );
            if (result.hasUnresolved()) {
                logWarn("where 条件中存在未解析的动态参数，将按原样拼接: " + result.getUnresolvedParameters());
            }
            return result.getText();
        } catch (Exception e) {
            logWarn("where 条件动态参数替换失败，按原条件执行: " + e.getMessage());
            return resolved;
        }
    }

    /**
     * 当前是否处于调试模式。
     */
    protected boolean isDebugMode() {
        return getContext() != null && getContext().isDebugMode();
    }

    /**
     * 当前生效的每批输出行数：优先使用 batchSize，其次兼容 maxRowsPerPartition，最后回退默认值。
     */
    private int effectiveBatchSize() {
        if (batchSize > 0) {
            return batchSize;
        }
        if (maxRowsPerPartition > 0) {
            return maxRowsPerPartition;
        }
        return FETCH_SIZE;
    }

    public int getBatchSize() {
        return effectiveBatchSize();
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = Math.max(batchSize, 1);
    }

    public void setBatchSize(String batchSize) {
        if (batchSize == null || batchSize.trim().isEmpty()) {
            return;
        }
        try {
            setBatchSize(Integer.parseInt(batchSize.trim()));
        } catch (NumberFormatException e) {
            this.batchSize = FETCH_SIZE;
        }
    }

    /**
     * 当前生效的每个分区目标行数。
     */
    protected int effectiveSplitSize() {
        return splitSize > 0 ? splitSize : DEFAULT_SPLIT_SIZE;
    }

    public int getSplitSize() {
        return effectiveSplitSize();
    }

    public void setSplitSize(int splitSize) {
        this.splitSize = splitSize > 0 ? splitSize : DEFAULT_SPLIT_SIZE;
    }

    public void setSplitSize(String splitSize) {
        if (splitSize == null || splitSize.trim().isEmpty()) {
            return;
        }
        try {
            setSplitSize(Integer.parseInt(splitSize.trim()));
        } catch (NumberFormatException e) {
            this.splitSize = DEFAULT_SPLIT_SIZE;
        }
    }

    /**
     * 兼容旧任务中的 maxRowsPerPartition 配置，统一作为每批输出行数处理。
     */
    public void setMaxRowsPerPartition(int maxRowsPerPartition) {
        this.maxRowsPerPartition = Math.max(maxRowsPerPartition, 1);
    }

    public void setMaxRowsPerPartition(String maxRowsPerPartition) {
        if (maxRowsPerPartition == null || maxRowsPerPartition.trim().isEmpty()) {
            return;
        }
        try {
            setMaxRowsPerPartition(Integer.parseInt(maxRowsPerPartition.trim()));
        } catch (NumberFormatException e) {
            this.maxRowsPerPartition = -1;
        }
    }

    public int getMaxRowsPerPartition() {
        return maxRowsPerPartition;
    }

    // 自动注入参数的setters
    public void setTable(String table) {
        this.table = table;
    }

    public void setIncrColumn(String incrColumn) {
        this.incrColumn = incrColumn;
    }

    public String getPartitionColumn() {
        return partitionColumn;
    }

    public void setPartitionColumn(String partitionColumn) {
        this.partitionColumn = partitionColumn;
    }

    public void setWhere(String where) {
        this.where = where;
    }

    public void setDatasource(DatasourceInfo datasource) {
        this.datasource = datasource;
    }

    public void setSourceId(DatasourceInfo sourceId) {
        this.datasource = sourceId;
    }

    public void setYtenantId(String ytenantId) {
        this.ytenantId = ytenantId;
    }

    public void setSchema(String schema) {
        this.schema = schema;
    }

    public String getSchema() {
        return schema;
    }

    /**
     * 设置上次增量值（用于测试或手动设置）- 多表版本
     */
    public void setLastIncrValue(String tableName, Object lastIncrValue) {
        this.lastIncrValues.put(tableName, lastIncrValue);
        this.loadedIncrValues.put(tableName, lastIncrValue);
    }

    /**
     * 获取上次增量值 - 多表版本
     */
    public Object getLastIncrValue(String tableName) {
        return lastIncrValues.get(tableName);
    }

    /**
     * 获取所有表的增量状态
     */
    public Map<String, Object> getLastIncrValues() {
        return new HashMap<>(lastIncrValues);
    }
}
