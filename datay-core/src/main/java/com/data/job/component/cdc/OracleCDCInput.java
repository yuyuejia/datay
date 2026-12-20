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

import java.lang.reflect.Array;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Oracle CDC 采集组件。
 *
 * <p>基于 Oracle 内置日志挖掘（{@code DBMS_LOGMNR}）实时捕获 {@code INSERT/UPDATE/DELETE} 变更，
 * 作为流式 ETL 的输入源。组件通过 JDBC 读取在线与归档重做日志，无需部署 Debezium/GoldenGate 等额外组件。
 *
 * <p>前置要求：
 * <ul>
 *   <li>数据库需处于 {@code ARCHIVELOG} 模式；</li>
 *   <li>开启补充日志：{@code ALTER DATABASE ADD SUPPLEMENTAL LOG DATA (ALL) COLUMNS;}；</li>
 *   <li>采集账号需具备 {@code LOGMINING} 角色、{@code SELECT ANY TRANSACTION} 权限及
 *       {@code DBMS_LOGMNR} 执行权限。</li>
 * </ul>
 */
@ComponentRegister(
    value = "OracleCDCInput",
    name = "Oracle CDC",
    group = "实时输入",
    desc = "基于 Oracle LogMiner 实时捕获 INSERT/UPDATE/DELETE 变更，作为流式 ETL 输入。",
    order = 40
)
public class OracleCDCInput extends FlowComponent {

    /** 配置参数。 */
    private DatasourceInfo datasource;
    private String schemaName;
    /** 兼容旧配置：表名过滤正则，为空表示不限制。 */
    private String tableNamePattern;
    /** 表选择原始配置（逗号分隔字符串或数组）；非空时优先于 tableNamePattern。 */
    private Object tables;
    /** 解析后的表选择；非空时优先于 tableNamePattern。 */
    private List<String> selectedTables = new ArrayList<>();
    /** 起始 SCN，为空表示从上次保存位点或当前 SCN 开始。 */
    private Long startScn;
    /** LogMiner 轮询间隔（毫秒）。 */
    private Long pollIntervalMs;
    /** 是否首次读取历史全量数据（快照）后再启动增量同步。 */
    private Boolean snapshot = false;
    /** 快照分批大小。 */
    private Integer snapshotFetchSize = 10000;
    private Boolean ignoreError = true;

    /** 是否采集匹配表的 DDL；默认关闭。 */
    private Boolean collectDdl = false;

    /** 连续重连失败的最大次数，超过后任务失败；默认 5。 */
    private Integer reconnectMaxAttempts = OracleLogMinerCollector.DEFAULT_RECONNECT_MAX_ATTEMPTS;
    /** 两次重连之间的等待时间（毫秒）；默认 3000。 */
    private Long reconnectIntervalMs = OracleLogMinerCollector.DEFAULT_RECONNECT_INTERVAL_MS;
    /** 单个普通挖掘窗口允许的最大 SCN 跨度；0 表示不限制。 */
    private Long maxWindowScnSpan = OracleLogMinerCollector.DEFAULT_MAX_WINDOW_SCN_SPAN;

    private final BlockingQueue<BinlogEvent> queue = new ArrayBlockingQueue<>(1000);

    private OracleLogMinerCollector collector;

    private volatile boolean started = false;

    /** 启动互斥标志：并发线程只允许一个线程真正启动采集器/快照。 */
    private final AtomicBoolean starting = new AtomicBoolean(false);

    public OracleCDCInput() {
        setType(ComponentType.SOURCE);
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (getContext() != null && getContext().isDebugMode()) {
            executeDebugMock();
            return;
        }
        if (started) {
            logInfo("Oracle LogMiner 采集器已经在运行中");
            return;
        }
        if (!starting.compareAndSet(false, true)) {
            logInfo("Oracle LogMiner 采集器正在启动中，当前并发线程跳过");
            return;
        }
        try {
            startCollector();
        } finally {
            starting.set(false);
        }
    }

    /**
     * 调试模式：生成一条模拟的 INSERT 变更事件并结束。
     */
    private void executeDebugMock() {
        TableMeta tableMeta = resolveDebugTableMeta();
        JSONObject row = DebugMockUtils.sampleRow(tableMeta);
        JSONArray rows = new JSONArray();
        rows.add(row);

        FlowFile mockFlowFile = new FlowFile();
        mockFlowFile.setJsonArray(rows);
        mockFlowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "INSERT");
        mockFlowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);
        mockFlowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, tableMeta.getSchema());
        mockFlowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, tableMeta.getTable());
        mockFlowFile.setAttribute(FlowFile.ATTRIBUTE_TIMESTAMP, System.currentTimeMillis());
        mockFlowFile.setAttribute("_debugMock", true);
        writeRecords(mockFlowFile);
        logInfo("调试模式：根据组件能力生成模拟 CDC INSERT 事件，表 " + tableMeta.getSchema() + "." + tableMeta.getTable());
    }

    /**
     * 尝试读取源库真实表结构用于生成模拟数据，失败时使用占位结构。
     */
    private TableMeta resolveDebugTableMeta() {
        if (datasource == null || datasource.getUrl() == null) {
            return DebugMockUtils.placeholderTableMeta(null, null);
        }
        String schema = resolveSchema();
        try (Connection conn = DBUtils.getConnection(datasource)) {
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
                for (TableMeta table : tables) {
                    if (DebugMockUtils.matchesPattern(tableNamePattern, table.getTable())) {
                        return DBUtils.getTableMetaData(conn, schema, table.getTable());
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
     * 启动 LogMiner 采集器（阻塞当前源线程）。
     */
    private void startCollector() {
        try {
            String schema = resolveSchema();

            // 断点续传：
            // 1. 用户显式配置 startScn 优先，且不再使用长事务恢复位点，便于人工回溯；
            // 2. 其次使用新的安全低水位 resumeFromScn（包含）；
            // 3. 最后兼容历史 binlogPosition 位点（排他）。
            Long legacyStatusScn = parseScn(getStatus("binlogPosition"));
            Long resumeFromScn = startScn == null ? parseScn(getStatus("resumeFromScn")) : null;
            Map<String, Long> maxProcessedScnByTable = startScn == null
                ? parseMaxProcessedScn(getStatus("maxProcessedScn"))
                : new LinkedHashMap<>();

            Long legacyStartScn = startScn;
            if (legacyStartScn == null && resumeFromScn == null) {
                legacyStartScn = legacyStatusScn;
            }
            Long positionScn = startScn != null ? startScn : (resumeFromScn != null ? resumeFromScn : legacyStatusScn);

            long pollInterval = (pollIntervalMs != null && pollIntervalMs > 0) ? pollIntervalMs : 1000L;
            BinlogEventHandler eventHandler = new DefaultBinlogEventHandler(this, queue);
            collector = new OracleLogMinerCollector(datasource, schema, tableNamePattern, legacyStartScn, pollInterval, eventHandler);
            if (!selectedTables.isEmpty()) {
                collector.setTargetTableNames(selectedTables);
            }
            collector.setCollectDdl(Boolean.TRUE.equals(collectDdl));
            collector.setResumeFromScn(resumeFromScn);
            collector.setMaxProcessedScnByTable(maxProcessedScnByTable);
            if (reconnectMaxAttempts != null) {
                collector.setReconnectMaxAttempts(reconnectMaxAttempts);
            }
            if (reconnectIntervalMs != null) {
                collector.setReconnectIntervalMs(reconnectIntervalMs);
            }
            if (maxWindowScnSpan != null) {
                collector.setMaxWindowScnSpan(maxWindowScnSpan);
            }
            started = true;
            logInfo("启动 Oracle CDC 采集，schema=" + schema + "，表范围=" + describeTableScope());

            if (Boolean.TRUE.equals(snapshot) && positionScn == null && getStatus("snapshotDone") == null) {
                long consistentScn = collector.prepare();
                // 快照只读取已提交数据；快照开始时仍在运行的长事务如果在快照之后提交，
                // 其 DML 可能早于 consistentScn，需要把增量起点回退到该事务的 START_SCN。
                Long oldestActiveStart = collector.getOldestActiveTransactionStartScn();
                Long snapshotResumeFrom = oldestActiveStart != null && oldestActiveStart > 0 && oldestActiveStart <= consistentScn
                    ? oldestActiveStart
                    : null;
                if (snapshotResumeFrom != null) {
                    collector.setStartScn(null);
                    collector.setResumeFromScn(snapshotResumeFrom);
                } else {
                    collector.setStartScn(consistentScn);
                    collector.setResumeFromScn(null);
                }
                collector.setMaxProcessedScnByTable(null);
                Map<String, Object> startStatus = new LinkedHashMap<>();
                startStatus.put("binlogPosition", consistentScn);
                if (snapshotResumeFrom != null) {
                    startStatus.put("resumeFromScn", snapshotResumeFrom);
                    logInfo(
                        "快照开始时检测到活动事务 START_SCN=" +
                        snapshotResumeFrom +
                        "，增量起点将回退到该 SCN，保证长事务提交后不丢失"
                    );
                }
                logInfo("开始读取历史全量数据（snapshot），起始 SCN=" + consistentScn + "，表范围=" + collector.getTargetTables());
                new CdcSnapshotReader(this, datasource, snapshotFetchSize, false, getParallelism())
                    .snapshot(collector.getTargetTables(), startStatus);
                logInfo("历史全量数据读取完成，启动 CDC 增量同步");
            }

            collector.start();
        } catch (CdcConnectionException e) {
            started = false;
            throw e;
        } catch (CdcMiningException e) {
            // 归档日志缺失 / LogMiner 内存不足等不可恢复错误，无论 ignoreError 如何都必须让任务失败
            started = false;
            throw e;
        } catch (Exception e) {
            started = false;
            if (CdcConnectionErrors.isConnectionFailure(e)) {
                throw new CdcConnectionException("Oracle CDC 采集器连接失败: " + e.getMessage(), e);
            }
            if (Boolean.FALSE.equals(ignoreError)) {
                throw new RuntimeException("启动 Oracle CDC 采集器失败", e);
            }
            logError("启动 Oracle CDC 采集器失败: " + e.getMessage());
        }
    }

    @Override
    public void stop() {
        // 重连等待期间 running=false，因此不能只在 isRunning() 时停止
        if (collector != null) {
            collector.stop();
        }
        started = false;
        super.stop();
    }

    private String resolveSchema() {
        if (schemaName != null && !schemaName.trim().isEmpty()) {
            return schemaName.trim();
        }
        if (datasource != null && datasource.getDbschema() != null && !datasource.getDbschema().trim().isEmpty()) {
            return datasource.getDbschema().trim();
        }
        if (datasource != null && datasource.getUsername() != null && !datasource.getUsername().trim().isEmpty()) {
            return datasource.getUsername().trim().toUpperCase();
        }
        return null;
    }

    private Long parseScn(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value.toString().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 解析每表高水位状态。
     * <p>状态文件反序列化后可能是 fastjson 的 JSONObject，也可能是普通 Map。</p>
     */
    private Map<String, Long> parseMaxProcessedScn(Object value) {
        Map<String, Long> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }
                Long scn = parseScn(entry.getValue());
                if (scn != null) {
                    result.put(entry.getKey().toString(), scn);
                }
            }
        }
        return result;
    }

    public void setDatasource(DatasourceInfo datasource) {
        this.datasource = datasource;
    }

    public void setSchemaName(String schemaName) {
        this.schemaName = schemaName;
    }

    /** 兼容前端数据源选择器输出的 {@code schema} 字段。 */
    public void setSchema(Object schema) {
        if (schema != null) {
            this.schemaName = schema.toString();
        }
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
        this.selectedTables = parseTableNames(tables);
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
        List<String> names = new ArrayList<>();
        if (value == null) {
            return names;
        }
        Set<String> seen = new LinkedHashSet<>();
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                addTableName(names, seen, extractTableName(item));
            }
        } else if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                addTableName(names, seen, extractTableName(Array.get(value, i)));
            }
        } else {
            for (String part : value.toString().split(",")) {
                addTableName(names, seen, part);
            }
        }
        return names;
    }

    private static String extractTableName(Object item) {
        if (item == null) {
            return null;
        }
        if (item instanceof Map<?, ?> map) {
            for (String key : new String[] { "table", "tableName", "name", "srcTableName" }) {
                Object value = map.get(key);
                if (value != null && !value.toString().trim().isEmpty()) {
                    return value.toString();
                }
            }
            return null;
        }
        return item.toString();
    }

    private static void addTableName(List<String> names, Set<String> seen, String raw) {
        if (raw == null) {
            return;
        }
        String name = raw.trim();
        if (name.isEmpty()) {
            return;
        }
        // 兼容 SCHEMA.TABLE 与带双引号的写法，最终只保留表名
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            name = name.substring(dot + 1).trim();
        }
        if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
            name = name.substring(1, name.length() - 1).trim();
        }
        if (name.isEmpty()) {
            return;
        }
        if (seen.add(name.toUpperCase(Locale.ROOT))) {
            names.add(name);
        }
    }

    private boolean isSelectedTable(String table) {
        if (table == null || table.trim().isEmpty()) {
            return false;
        }
        String name = table.trim();
        for (String selected : selectedTables) {
            if (selected.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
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

    public void setStartScn(Long startScn) {
        this.startScn = startScn;
    }

    public void setPollIntervalMs(Long pollIntervalMs) {
        this.pollIntervalMs = pollIntervalMs;
    }

    public void setSnapshot(Boolean snapshot) {
        this.snapshot = snapshot;
    }

    public void setSnapshotFetchSize(Integer snapshotFetchSize) {
        this.snapshotFetchSize = snapshotFetchSize;
    }

    public void setIgnoreError(Boolean ignoreError) {
        this.ignoreError = ignoreError;
    }

    public Boolean getCollectDdl() {
        return collectDdl;
    }

    public void setCollectDdl(Boolean collectDdl) {
        this.collectDdl = collectDdl;
    }

    public void setReconnectMaxAttempts(Integer reconnectMaxAttempts) {
        this.reconnectMaxAttempts = reconnectMaxAttempts;
    }

    public void setReconnectIntervalMs(Long reconnectIntervalMs) {
        this.reconnectIntervalMs = reconnectIntervalMs;
    }

    public void setMaxWindowScnSpan(Long maxWindowScnSpan) {
        this.maxWindowScnSpan = maxWindowScnSpan;
    }

    public boolean isStarted() {
        return started;
    }
}
