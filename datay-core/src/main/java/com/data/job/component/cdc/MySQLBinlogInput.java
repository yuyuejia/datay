package com.data.job.component.cdc;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.ComponentRegister;
import com.data.job.DatasourceInfo;
import com.data.job.DebugMockUtils;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * MySQL Binlog采集组件
 * 作为ETL流程的输入组件，实时采集MySQL的Binlog数据变更
 */
@ComponentRegister(
    value = "MySQLBinlogInput",
    name = "Mysql CDC",
    group = "实时输入",
    desc = "基于 MySQL Binlog 实时捕获数据库数据变更（INSERT/UPDATE/DELETE），作为流式 ETL 输入。",
    order = 10
)
public class MySQLBinlogInput extends FlowComponent {

    public MySQLBinlogInput() {
        setType(ComponentType.SOURCE);  // 设置为Source类型
    }

    // 配置参数
    private DatasourceInfo datasource;
    private String binlogFile; // 指定从哪个Binlog文件开始采集（可选）
    private Long binlogPosition; // 指定从哪个位置开始采集（可选）
    private String databaseNamePattern;
    /** 兼容旧配置：表名过滤正则，为空表示不限制。 */
    private String tableNamePattern;
    /** 表选择原始配置（逗号分隔字符串或数组）；非空时优先于 tableNamePattern。 */
    private Object tables;
    /** 解析后的表选择；非空时优先于 tableNamePattern。 */
    private List<String> selectedTables = new ArrayList<>();
    /** 归一化后的表选择（大写），用于事件过滤。 */
    private Set<String> selectedTableKeys = Collections.emptySet();
    /** 伪装成从库的 server-id，默认 1000，多个任务连接同一实例时需保证唯一。 */
    private Long serverId;

    /** 是否首次读取历史全量数据（快照）后再启动增量同步。 */
    private Boolean snapshot = false;
    /** 快照分批大小。 */
    private Integer snapshotFetchSize = 10000;

    /** 是否在输出数据行中追加事件类型和时间戳。 */
    private Boolean includeEventMeta = false;

    /** 是否将 DDL 作为 QUERY 事件下发；默认关闭。 */
    private Boolean collectDdl = false;

    /** 连续重连失败的最大次数，超过后任务失败；默认 5。 */
    private Integer reconnectMaxAttempts = MySQLBinlogCollector.DEFAULT_RECONNECT_MAX_ATTEMPTS;
    /** 两次重连之间的等待时间（毫秒）；默认 3000。 */
    private Long reconnectIntervalMs = MySQLBinlogCollector.DEFAULT_RECONNECT_INTERVAL_MS;

    private final BlockingQueue<BinlogEvent> queue = new ArrayBlockingQueue<>(1000);

    // 采集器实例
    private MySQLBinlogCollector collector;

    private volatile boolean started = false;

    /** 启动互斥标志：并发线程只允许一个线程真正启动采集器/快照。 */
    private final AtomicBoolean starting = new AtomicBoolean(false);

    @Override
    public void execute(FlowFile flowFile) {
        // 调试模式：不启动真实 Binlog 采集，根据源表结构生成一条模拟变更事件后结束
        if (getContext() != null && getContext().isDebugMode()) {
            executeDebugMock();
            return;
        }
        if (started) {
            logInfo("Binlog采集器已经在运行中");
            return;
        }
        if (!starting.compareAndSet(false, true)) {
            logInfo("Binlog采集器正在启动中，当前并发线程跳过");
            return;
        }
        try {
            startBinlogCollector();
        } finally {
            starting.set(false);
        }
    }

    /**
     * 调试模式：生成一条模拟的 INSERT 变更事件 FlowFile 并结束。
     */
    private void executeDebugMock() {
        TableMeta tableMeta = resolveDebugTableMeta();
        // 调试模拟数据没有真实 Binlog 事件，时间戳仅用于预览展示
        long timestamp = System.currentTimeMillis();
        JSONObject row = DebugMockUtils.sampleRow(tableMeta);
        if (Boolean.TRUE.equals(includeEventMeta)) {
            CdcEventMeta.appendRecord(row, "INSERT", timestamp);
            tableMeta = CdcEventMeta.appendColumns(tableMeta);
        }
        JSONArray rows = new JSONArray();
        rows.add(row);

        FlowFile mockFlowFile = new FlowFile();
        mockFlowFile.setJsonArray(rows);
        mockFlowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "INSERT");
        mockFlowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);
        mockFlowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, tableMeta.getSchema());
        mockFlowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, tableMeta.getTable());
        mockFlowFile.setAttribute(FlowFile.ATTRIBUTE_TIMESTAMP, timestamp);
        mockFlowFile.setAttribute("_debugMock", true);
        writeRecords(mockFlowFile);
        logInfo("调试模式：根据组件能力生成模拟 Binlog INSERT 事件，表 " + tableMeta.getSchema() + "." + tableMeta.getTable());
    }

    /**
     * 尝试读取源库真实表结构用于生成模拟数据，失败时使用占位结构。
     */
    private TableMeta resolveDebugTableMeta() {
        if (datasource == null || datasource.getUrl() == null) {
            return DebugMockUtils.placeholderTableMeta(null, null);
        }
        String schema = datasource.getDbschema();
        try (Connection conn = DBUtils.getConnection(datasource.getUrl(), datasource.getUsername(), datasource.getPassword())) {
            List<TableMeta> tables = DBUtils.getTableList(conn, schema);
            if (tables != null) {
                if (!selectedTables.isEmpty()) {
                    // 已选表优先：调试时使用第一张实际存在的已选表生成模拟数据
                    for (TableMeta table : tables) {
                        if (isSelectedTable(table.getTable())) {
                            return DBUtils.getTableMetaData(conn, schema, table.getTable());
                        }
                    }
                }
                if (selectedTables.isEmpty()) {
                    for (TableMeta table : tables) {
                        if (DebugMockUtils.matchesPattern(tableNamePattern, table.getTable())) {
                            return DBUtils.getTableMetaData(conn, schema, table.getTable());
                        }
                    }
                }
                if (!tables.isEmpty()) {
                    return DBUtils.getTableMetaData(conn, schema, tables.get(0).getTable());
                }
            }
        } catch (Exception e) {
            logWarn("调试模式：读取源表结构失败，使用内置模拟结构：" + e.getMessage());
        }
        return DebugMockUtils.placeholderTableMeta(schema, null);
    }

    /**
     * 启动Binlog采集器
     */
    private void startBinlogCollector() {
        try {
            // 显式选表时先校验表是否存在，避免启动后才发现配置错误
            if (!selectedTables.isEmpty()) {
                validateSelectedTables();
            }

            // 创建事件处理器
            BinlogEventHandler eventHandler = new DefaultBinlogEventHandler(
                this,
                queue,
                Boolean.TRUE.equals(includeEventMeta)
            );

            // 创建Binlog采集器
            collector = new MySQLBinlogCollector(datasource, eventHandler);
            collector.setCollectDdl(Boolean.TRUE.equals(collectDdl));
            if (serverId != null) {
                collector.setServerId(serverId);
            }
            if (reconnectMaxAttempts != null) {
                collector.setReconnectMaxAttempts(reconnectMaxAttempts);
            }
            if (reconnectIntervalMs != null) {
                collector.setReconnectIntervalMs(reconnectIntervalMs);
            }
            if (databaseNamePattern != null && !databaseNamePattern.isEmpty()) {
                collector.setDatabaseNamePattern(Pattern.compile(databaseNamePattern));
            }
            if (selectedTables.isEmpty() && tableNamePattern != null && !tableNamePattern.isEmpty()) {
                collector.setTableNamePattern(Pattern.compile(tableNamePattern));
            }
            if (!selectedTables.isEmpty()) {
                collector.setTargetTableNames(selectedTables);
            }
            logInfo(
                "启动 Binlog 采集，数据库范围=" + describeDatabaseScope() + "，表范围=" + describeTableScope()
            );

            // 如果指定了起始位置，则从指定位置开始采集
            Object binlogFileStatus = getStatus("binlogFile");
            Object binlogPositionStatus = getStatus("binlogPosition");
            boolean hasCheckpoint = (binlogFileStatus != null && binlogPositionStatus != null) || (binlogFile != null && binlogPosition != null);

            if (Boolean.TRUE.equals(snapshot) && !hasCheckpoint && getStatus("snapshotDone") == null) {
                // 首次全量快照：先记录当前 binlog 位点，全量读取后从该位点启动增量
                String[] position = queryCurrentBinlogPosition();
                long startPosition = Long.parseLong(position[1]);
                Map<String, Object> startStatus = new LinkedHashMap<>();
                startStatus.put("binlogFile", position[0]);
                startStatus.put("binlogPosition", startPosition);
                List<CdcSnapshotReader.TableRef> snapshotTables = resolveSnapshotTables();
                logInfo("开始读取历史全量数据（snapshot），起始位点 " + position[0] + ":" + position[1] + "，表范围=" + snapshotTables);
                new CdcSnapshotReader(
                    this,
                    datasource,
                    snapshotFetchSize,
                    Boolean.TRUE.equals(includeEventMeta),
                    getParallelism()
                ).snapshot(snapshotTables, startStatus);
                logInfo("历史全量数据读取完成，启动 CDC 增量同步");
                collector.startFromPosition(position[0], startPosition);
            } else if (binlogFileStatus != null && binlogPositionStatus != null) {
                logInfo("从状态启动Binlog采集:", binlogFileStatus.toString(), binlogPositionStatus.toString());
                collector.startFromPosition(binlogFileStatus.toString(), Long.parseLong(binlogPositionStatus.toString()));
            } else if (binlogFile != null && binlogPosition != null) {
                logInfo("从指定位置启动Binlog采集:", binlogFile, String.valueOf(binlogPosition));
                collector.startFromPosition(binlogFile, binlogPosition);
            } else {
                logInfo("启动Binlog采集，从当前位置开始");
                collector.start();
            }

            started = true;
        } catch (Exception e) {
            logError("MySQL Binlog采集失败: ", e.getMessage());
            throw new RuntimeException("MySQL Binlog采集失败: " + e.getMessage(), e);
        }
    }

    /**
     * 查询当前 binlog 位点（MySQL 8.4+ 使用 {@code SHOW BINARY LOG STATUS}，旧版本回退 {@code SHOW MASTER STATUS}）。
     */
    private String[] queryCurrentBinlogPosition() throws Exception {
        try (Connection conn = DBUtils.getConnection(datasource)) {
            try (java.sql.Statement st = conn.createStatement()) {
                try (java.sql.ResultSet rs = st.executeQuery("SHOW BINARY LOG STATUS")) {
                    rs.next();
                    return new String[] { rs.getString("File"), rs.getString("Position") };
                } catch (Exception e) {
                    try (java.sql.ResultSet rs = st.executeQuery("SHOW MASTER STATUS")) {
                        rs.next();
                        return new String[] { rs.getString("File"), rs.getString("Position") };
                    }
                }
            }
        }
    }

    /**
     * 解析快照读取使用的 schema。
     */
    private String resolveSnapshotSchema() {
        if (databaseNamePattern != null && databaseNamePattern.matches("[A-Za-z0-9_]+")) {
            return databaseNamePattern;
        }
        if (datasource.getDbschema() != null && !datasource.getDbschema().trim().isEmpty()) {
            return datasource.getDbschema();
        }
        DatasourceInfo parsed = DBUtils.parseConnectionUrl(datasource);
        return parsed.getDbschema();
    }

    /**
     * 解析快照读取的表范围，与 CDC 增量同步范围保持一致：
     * 库由 {@code databaseNamePattern} 控制（为空回退到数据源 schema），
     * 表优先使用显式选择（{@code tables}），未选择时回退到 {@code tableNamePattern}。
     */
    private List<CdcSnapshotReader.TableRef> resolveSnapshotTables() throws Exception {
        List<String> databases = resolveSnapshotDatabases();
        boolean explicitSelection = !selectedTables.isEmpty();
        Pattern tablePattern = (!explicitSelection && tableNamePattern != null && !tableNamePattern.trim().isEmpty())
            ? Pattern.compile(tableNamePattern)
            : null;

        List<CdcSnapshotReader.TableRef> tables = new ArrayList<>();
        Set<String> matchedExplicit = new LinkedHashSet<>();
        try (Connection conn = DBUtils.getConnection(datasource)) {
            for (String database : databases) {
                if (database == null || database.trim().isEmpty()) {
                    continue;
                }
                for (TableMeta tableMeta : DBUtils.getBaseTableList(conn, database)) {
                    String table = tableMeta.getTable();
                    if (table == null || table.trim().isEmpty()) {
                        continue;
                    }
                    if (explicitSelection) {
                        if (!isSelectedTable(table)) {
                            continue;
                        }
                        matchedExplicit.add(table.trim().toUpperCase(Locale.ROOT));
                    } else if (tablePattern != null && !tablePattern.matcher(table).matches()) {
                        continue;
                    }
                    tables.add(new CdcSnapshotReader.TableRef(database, table));
                }
            }
        }
        if (explicitSelection) {
            List<String> missing = missingSelectedTables(matchedExplicit);
            if (!missing.isEmpty()) {
                throw new RuntimeException(
                    "未在数据库 " + databases + " 中找到所选表：" + missing + "，请检查表选择配置或数据库是否正确"
                );
            }
        }
        if (tables.isEmpty()) {
            throw new RuntimeException(
                "未找到匹配的表，无法读取历史全量数据，请检查 databaseNamePattern / tableNamePattern / tables"
            );
        }
        return tables;
    }

    /**
     * 启动前校验显式选择的表是否存在，避免采集已启动后才发现配置错误。
     */
    private void validateSelectedTables() throws Exception {
        List<String> databases = resolveSnapshotDatabases();
        Set<String> found = new LinkedHashSet<>();
        try (Connection conn = DBUtils.getConnection(datasource)) {
            for (String database : databases) {
                if (database == null || database.trim().isEmpty()) {
                    continue;
                }
                for (TableMeta tableMeta : DBUtils.getBaseTableList(conn, database)) {
                    String table = tableMeta.getTable();
                    if (table != null && isSelectedTable(table)) {
                        found.add(table.trim().toUpperCase(Locale.ROOT));
                    }
                }
            }
        }
        List<String> missing = missingSelectedTables(found);
        if (!missing.isEmpty()) {
            throw new RuntimeException(
                "未在数据库 " + databases + " 中找到所选表：" + missing + "，请检查表选择配置或数据库是否正确"
            );
        }
    }

    private List<String> missingSelectedTables(Set<String> found) {
        List<String> missing = new ArrayList<>();
        for (String selected : selectedTables) {
            if (selected == null || selected.trim().isEmpty()) {
                continue;
            }
            if (!found.contains(selected.trim().toUpperCase(Locale.ROOT))) {
                missing.add(selected);
            }
        }
        return missing;
    }

    /**
     * 解析快照覆盖的数据库：{@code databaseNamePattern} 为单个库名时直接使用；
     * 为正则时枚举匹配的库；为空时回退到数据源 schema。
     */
    private List<String> resolveSnapshotDatabases() throws Exception {
        if (databaseNamePattern != null && !databaseNamePattern.trim().isEmpty() && !databaseNamePattern.matches("[A-Za-z0-9_]+")) {
            Pattern databasePattern = Pattern.compile(databaseNamePattern);
            List<String> matched = new ArrayList<>();
            try (
                Connection conn = DBUtils.getConnection(datasource);
                java.sql.Statement st = conn.createStatement();
                java.sql.ResultSet rs = st.executeQuery("SHOW DATABASES")
            ) {
                while (rs.next()) {
                    String database = rs.getString(1);
                    if (isSystemDatabase(database)) {
                        continue;
                    }
                    if (databasePattern.matcher(database).matches()) {
                        matched.add(database);
                    }
                }
            }
            if (!matched.isEmpty()) {
                return matched;
            }
        }
        return Collections.singletonList(resolveSnapshotSchema());
    }

    private boolean isSystemDatabase(String database) {
        return (
            "information_schema".equalsIgnoreCase(database) ||
            "performance_schema".equalsIgnoreCase(database) ||
            "mysql".equalsIgnoreCase(database) ||
            "sys".equalsIgnoreCase(database)
        );
    }

    /**
     * 停止采集器
     */
    public synchronized void stop() {
        // 重连等待期间 running=false，因此不能只在 isRunning() 时停止，
        // 否则手动停止后采集器仍会继续重试直到耗尽次数。
        if (collector != null) {
            boolean active = started || collector.isRunning();
            collector.stop();
            started = false;
            if (active) {
                logInfo("MySQL Binlog采集组件已停止");
            }
        }
        super.stop();
    }

    // Getter和Setter方法
    public void setDatasource(DatasourceInfo datasource) {
        this.datasource = datasource;
    }

    public void setBinlogFile(String binlogFile) {
        this.binlogFile = binlogFile;
    }

    public void setBinlogPosition(Long binlogPosition) {
        this.binlogPosition = binlogPosition;
    }

    public boolean isStarted() {
        return started;
    }

    public void setDatabaseNamePattern(String databaseNamePattern) {
        this.databaseNamePattern = databaseNamePattern;
    }

    public void setTableNamePattern(String tableNamePattern) {
        this.tableNamePattern = tableNamePattern;
    }

    /**
     * 表选择组件配置。
     * <p>兼容逗号分隔字符串、字符串数组，以及 {@code [{table: "..."}]} 形式的对象数组。</p>
     */
    public void setTables(Object tables) {
        this.tables = tables;
        this.selectedTables = CdcTableSelection.parseTableNames(tables);
        Set<String> keys = CdcTableSelection.normalize(selectedTables);
        this.selectedTableKeys = keys == null ? Collections.emptySet() : keys;
    }

    public Object getTables() {
        return tables;
    }

    /** 返回当前已选表快照。 */
    List<String> getSelectedTables() {
        return List.copyOf(selectedTables);
    }

    /**
     * 解析表选择配置为去重后的表名列表（保留首次出现的写法）。
     */
    static List<String> parseTableNames(Object value) {
        return CdcTableSelection.parseTableNames(value);
    }

    private boolean isSelectedTable(String table) {
        return CdcTableSelection.contains(selectedTableKeys, table);
    }

    private String describeDatabaseScope() {
        if (databaseNamePattern != null && !databaseNamePattern.trim().isEmpty()) {
            return databaseNamePattern.trim();
        }
        String schema = resolveSnapshotSchema();
        return (schema == null || schema.trim().isEmpty()) ? "数据源默认库" : schema;
    }

    private String describeTableScope() {
        if (!selectedTables.isEmpty()) {
            return "已选表 " + selectedTables;
        }
        if (tableNamePattern != null && !tableNamePattern.trim().isEmpty()) {
            return "正则 " + tableNamePattern.trim();
        }
        return "全部表";
    }

    public void setServerId(Long serverId) {
        this.serverId = serverId;
    }

    public void setSnapshot(Boolean snapshot) {
        this.snapshot = snapshot;
    }

    public void setIncludeEventMeta(Boolean includeEventMeta) {
        this.includeEventMeta = includeEventMeta;
    }

    public Boolean getIncludeEventMeta() {
        return includeEventMeta;
    }

    public void setCollectDdl(Boolean collectDdl) {
        this.collectDdl = collectDdl;
    }

    public Boolean getCollectDdl() {
        return collectDdl;
    }

    public void setSnapshotFetchSize(Integer snapshotFetchSize) {
        this.snapshotFetchSize = snapshotFetchSize;
    }

    public void setReconnectMaxAttempts(Integer reconnectMaxAttempts) {
        this.reconnectMaxAttempts = reconnectMaxAttempts;
    }

    public void setReconnectIntervalMs(Long reconnectIntervalMs) {
        this.reconnectIntervalMs = reconnectIntervalMs;
    }
}
