package com.data.job.component.compare;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.datasource.provider.JdbcDataSourceProvider;
import com.data.job.DatasourceInfo;
import com.data.job.DuckDBEngine;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.job.component.cdc.CdcEventMeta;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;
import com.data.metadata.util.DBUtils;
import com.zaxxer.hikari.pool.HikariProxyConnection;
import org.duckdb.DuckDBAppender;
import org.duckdb.DuckDBConnection;

import java.nio.ByteBuffer;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.sql.Statement;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 变化量比对引擎。
 *
 * <p>源端是权威数据，目标端是待比对数据。比对结果按 CDC 事件语义输出：</p>
 * <ul>
 *   <li>仅源端存在：INSERT，数据为源端后镜像；</li>
 *   <li>两端都存在但字段值不同：UPDATE，数据为源端后镜像，{@code __before} 为目标端前镜像；</li>
 *   <li>仅目标端存在：DELETE，数据为目标端前镜像。</li>
 * </ul>
 *
 * <p>比对算法：源端和目标端数据由两个线程同时读取，分别通过 Appender 装载到当前任务
 * 本地 DuckDB 的两个临时表，再用 FULL OUTER JOIN 计算差异，适合大表和跨库类型差异。</p>
 *
 * <p>输出按目标端的库/表/字段名组织，便于下游写入目标端；如果目标表不存在，则按
 * “目标端为空表”处理，源端全部记录输出 INSERT，表元数据使用源端字段结构并改写为目标库表名。</p>
 */
final class ChangeDataCompareEngine {

    private static final String EVENT_INSERT = "INSERT";
    private static final String EVENT_UPDATE = "UPDATE";
    private static final String EVENT_DELETE = "DELETE";

    private final FlowComponent component;
    private final Endpoint source;
    private final Endpoint target;
    private final String condition;
    private final String keyColumnsConfig;
    private final String compareColumnsConfig;
    private final int batchSize;
    private final boolean includeEventMeta;
    private final boolean compareDdl;
    private final boolean dropExtraColumns;
    private final long compareTime = System.currentTimeMillis();

    ChangeDataCompareEngine(
        FlowComponent component,
        DatasourceInfo sourceDatasource,
        String sourceTable,
        DatasourceInfo targetDatasource,
        String targetTable,
        String where,
        String keyColumns,
        String compareColumns,
        int batchSize,
        boolean includeEventMeta,
        boolean compareDdl,
        boolean dropExtraColumns
    ) {
        if (component == null) {
            throw new IllegalArgumentException("组件不能为空");
        }
        if (sourceDatasource == null) {
            throw new IllegalArgumentException("源数据源不能为空");
        }
        if (targetDatasource == null) {
            throw new IllegalArgumentException("目标数据源不能为空");
        }
        this.component = component;
        this.source = new Endpoint(sourceDatasource, requireTable(sourceTable, "源表"), "源端");
        this.target = new Endpoint(targetDatasource, requireTable(targetTable, "目标表"), "目标端");
        this.condition = normalizeCondition(where);
        this.keyColumnsConfig = keyColumns;
        this.compareColumnsConfig = compareColumns;
        this.batchSize = batchSize <= 0 ? 1000 : batchSize;
        this.includeEventMeta = includeEventMeta;
        this.compareDdl = compareDdl;
        this.dropExtraColumns = dropExtraColumns;
    }

    void execute() {
        long startedAt = System.currentTimeMillis();
        component.logInfo(
            "变化量比对开始，源=" + source.displayName() + "，目标=" + target.displayName()
        );
        try (
            Connection sourceConnection = DBUtils.getConnection(source.datasource);
            Connection targetConnection = DBUtils.getConnection(target.datasource)
        ) {
            if (!DBUtils.tableExists(sourceConnection, source.schema, source.table)) {
                throw new IllegalArgumentException("源表不存在: " + source.displayName());
            }
            boolean targetExists = DBUtils.tableExists(targetConnection, target.schema, target.table);
            long sourceCount = count(sourceConnection, source, condition);
            long targetCount = targetExists ? count(targetConnection, target, condition) : 0L;
            component.logInfo("同步范围记录数，源端=" + sourceCount + "，目标端=" + targetCount);

            TableMeta sourceMeta = DBUtils.getTableMetaData(source.datasource, sourceConnection, source.schema, source.table);
            if (sourceMeta == null || sourceMeta.columns() == null || sourceMeta.columns().isEmpty()) {
                throw new IllegalStateException("无法读取源表字段信息: " + source.displayName());
            }
            TableMeta targetMeta = null;
            if (targetExists) {
                targetMeta = DBUtils.getTableMetaData(target.datasource, targetConnection, target.schema, target.table);
                if (targetMeta == null || targetMeta.columns() == null || targetMeta.columns().isEmpty()) {
                    throw new IllegalStateException("无法读取目标表字段信息: " + target.displayName());
                }
            }

            if (compareDdl && targetExists) {
                if (DdlDiffGenerator.supports(source.dbType, target.dbType)) {
                    List<String> ddlStatements = DdlDiffGenerator.generate(
                        sourceMeta,
                        targetMeta,
                        source.dbType,
                        target.dbType,
                        dropExtraColumns
                    );
                    if (!ddlStatements.isEmpty()) {
                        executeDdlStatements(targetConnection, ddlStatements);
                        targetMeta = DBUtils.getTableMetaData(
                            target.datasource,
                            targetConnection,
                            target.schema,
                            target.table
                        );
                        if (targetMeta == null || targetMeta.columns() == null || targetMeta.columns().isEmpty()) {
                            throw new IllegalStateException("执行 DDL 后无法读取目标表字段信息: " + target.displayName());
                        }
                        component.logInfo("表结构差异已应用，继续执行数据内容比对");
                    }
                } else {
                    component.logInfo(
                        "DDL 比对跳过：当前源/目标数据库类型不支持 DDL 比对，源=" + source.dbType + "，目标=" + target.dbType
                    );
                }
            }

            if (sourceCount == 0L && targetCount == 0L) {
                component.logInfo("同步范围内源端、目标端记录数均为 0，跳过比对");
                return;
            }

            Plan plan = buildPlan(sourceMeta, targetMeta, targetExists);
            TableMeta outputMeta = includeEventMeta ? CdcEventMeta.appendColumns(plan.outputMeta) : plan.outputMeta;
            OutputEmitter emitter = new OutputEmitter(
                component,
                outputMeta,
                target.schema,
                target.table,
                batchSize,
                includeEventMeta,
                compareTime
            );

            if (!targetExists) {
                component.logWarn("目标表不存在，按空表处理，源端记录全部输出 INSERT: " + target.displayName());
                emitAllSourceAsInserts(sourceConnection, sourceCount, plan, emitter);
            } else {
                duckDbCompare(sourceConnection, targetConnection, sourceCount, targetCount, plan, emitter);
            }
            emitter.finish();
            long elapsed = System.currentTimeMillis() - startedAt;
            component.logInfo(
                "变化量比对完成，新增=" + emitter.insertedCount() +
                "，更新=" + emitter.updatedCount() +
                "，删除=" + emitter.deletedCount() +
                "，耗时=" + elapsed + " ms"
            );
        } catch (SQLException e) {
            throw new RuntimeException("变化量比对失败: " + e.getMessage(), e);
        }
    }

    private void duckDbCompare(
        Connection sourceConnection,
        Connection targetConnection,
        long sourceCount,
        long targetCount,
        Plan plan,
        OutputEmitter emitter
    ) throws SQLException {
        String duckDbFile = component.getContext() == null ? null : component.getContext().getJobInstanceCode();
        if (isBlank(duckDbFile)) {
            throw new IllegalStateException("无法获取当前任务的 DuckDB 实例，不能使用 DUCKDB 比对模式");
        }
        String leftTable = newStageTableName("l");
        String rightTable = newStageTableName("r");
        List<ColumnMeta> sourceStageColumns = buildDuckDbColumns(plan.sourceColumns, source.dbType);
        List<ColumnMeta> targetStageColumns = buildDuckDbColumns(plan.targetColumns, target.dbType);
        alignTemporalStageColumns(sourceStageColumns, targetStageColumns);
        try {
            try (Connection setupConnection = DuckDBEngine.getInstance().getConnection(duckDbFile)) {
                createStageTable(setupConnection, leftTable, sourceStageColumns);
                createStageTable(setupConnection, rightTable, targetStageColumns);
            }
            component.logInfo(
                "DuckDB 比对: 并行装载源端 " + sourceCount + " 行、目标端 " + targetCount + " 行"
            );
            loadStageTablesConcurrently(
                duckDbFile,
                leftTable,
                rightTable,
                sourceConnection,
                targetConnection,
                plan,
                sourceStageColumns,
                targetStageColumns
            );
            try (Connection queryConnection = DuckDBEngine.getInstance().getConnection(duckDbFile)) {
                if (!plan.keysArePrimaryKeys) {
                    validateUniqueKeys(queryConnection, leftTable, plan.keyIndices, "源端");
                    validateUniqueKeys(queryConnection, rightTable, plan.keyIndices, "目标端");
                }
                String diffSql = buildDuckDbDiffSql(leftTable, rightTable, plan);
                component.logInfo("DuckDB 比对: 执行差异查询");
                readDuckDbDiff(queryConnection, diffSql, plan, emitter);
            }
        } finally {
            dropStageTables(duckDbFile, leftTable, rightTable);
        }
    }

    /**
     * 同时把源端和目标端数据装载到本地 DuckDB 的两个临时表。
     */
    private void loadStageTablesConcurrently(
        String duckDbFile,
        String leftTable,
        String rightTable,
        Connection sourceConnection,
        Connection targetConnection,
        Plan plan,
        List<ColumnMeta> sourceStageColumns,
        List<ColumnMeta> targetStageColumns
    ) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch start = new CountDownLatch(1);

        Thread sourceLoader = new Thread(
            () -> loadStageTableInThread(
                start,
                failure,
                duckDbFile,
                leftTable,
                sourceConnection,
                source,
                condition,
                plan.sourceColumns,
                plan.sourceNames,
                plan,
                sourceStageColumns
            ),
            "change-compare-source-loader"
        );
        Thread targetLoader = new Thread(
            () -> loadStageTableInThread(
                start,
                failure,
                duckDbFile,
                rightTable,
                targetConnection,
                target,
                condition,
                plan.targetColumns,
                plan.targetNames,
                plan,
                targetStageColumns
            ),
            "change-compare-target-loader"
        );
        sourceLoader.setDaemon(true);
        targetLoader.setDaemon(true);

        sourceLoader.start();
        targetLoader.start();
        start.countDown();
        try {
            sourceLoader.join();
            targetLoader.join();
        } catch (InterruptedException e) {
            sourceLoader.interrupt();
            targetLoader.interrupt();
            Thread.currentThread().interrupt();
            throw new RuntimeException("变化量比对被中断", e);
        }

        Throwable error = failure.get();
        if (error != null) {
            if (error instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (error instanceof Error errorValue) {
                throw errorValue;
            }
            throw new RuntimeException("装载数据到 DuckDB 失败: " + error.getMessage(), error);
        }
    }

    private void loadStageTableInThread(
        CountDownLatch start,
        AtomicReference<Throwable> failure,
        String duckDbFile,
        String tableName,
        Connection dataConnection,
        Endpoint endpoint,
        String condition,
        List<ColumnMeta> readColumns,
        List<String> readNames,
        Plan plan,
        List<ColumnMeta> stageColumns
    ) {
        try {
            start.await();
            try (Connection duckConnection = DuckDBEngine.getInstance().getConnection(duckDbFile)) {
                loadStageTable(
                    duckConnection,
                    tableName,
                    dataConnection,
                    endpoint,
                    condition,
                    readColumns,
                    readNames,
                    plan,
                    stageColumns
                );
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure.compareAndSet(null, new RuntimeException(endpoint.label + "装载被中断", e));
        } catch (Throwable t) {
            failure.compareAndSet(null, t);
        }
    }

    private List<ColumnMeta> buildDuckDbColumns(List<ColumnMeta> columns, String dbType) {
        List<ColumnMeta> stageColumns = new ArrayList<>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            ColumnMeta column = columns.get(i);
            ColumnMeta converted;
            try {
                converted = DatabaseConverter.convert(dbType, "DUCKDB", column);
            } catch (Exception e) {
                throw new IllegalArgumentException(
                    "无法将字段[" + column.getName() + "]转换为 DuckDB 类型: " + e.getMessage(), e
                );
            }
            if (converted == null || isBlank(converted.getType())) {
                throw new IllegalArgumentException("字段[" + column.getName() + "]无法获得 DuckDB 类型");
            }
            converted.setName("c" + i);
            converted.setPrimaryKey(false);
            stageColumns.add(converted);
        }
        return stageColumns;
    }

    /**
     * 两端都是日期/时间类型时统一使用 DuckDB TIMESTAMP 暂存，避免 DATE/TIMESTAMP 差异产生假差异。
     */
    private void alignTemporalStageColumns(List<ColumnMeta> sourceColumns, List<ColumnMeta> targetColumns) {
        int size = Math.min(sourceColumns.size(), targetColumns.size());
        for (int i = 0; i < size; i++) {
            if (
                isTemporalDuckDbType(sourceColumns.get(i).getType()) &&
                isTemporalDuckDbType(targetColumns.get(i).getType())
            ) {
                sourceColumns.get(i).setType("TIMESTAMP");
                targetColumns.get(i).setType("TIMESTAMP");
            }
        }
    }

    private boolean isTemporalDuckDbType(String type) {
        if (isBlank(type)) {
            return false;
        }
        String normalized = type.trim().toUpperCase(Locale.ROOT);
        return (
            "DATE".equals(normalized) ||
            "TIMESTAMP".equals(normalized) ||
            "TIMESTAMP_NS".equals(normalized) ||
            "TIMESTAMPTZ".equals(normalized)
        );
    }

    private void createStageTable(Connection duckConnection, String tableName, List<ColumnMeta> columns) throws SQLException {
        TypeConverter duckConverter = DatabaseConverter.getConverter("DUCKDB");
        StringBuilder sql = new StringBuilder("CREATE TABLE main.")
            .append(quoteDuck(tableName))
            .append(" (");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(duckConverter.generateColumnDDL(columns.get(i)));
        }
        sql.append(", \"__present\" INTEGER)");
        try (Statement statement = duckConnection.createStatement()) {
            statement.execute(sql.toString());
        }
    }

    private void loadStageTable(
        Connection duckConnection,
        String tableName,
        Connection dataConnection,
        Endpoint endpoint,
        String condition,
        List<ColumnMeta> readColumns,
        List<String> readNames,
        Plan plan,
        List<ColumnMeta> stageColumns
    ) {
        String sql = buildSelect(endpoint, readNames, condition);
        try (
            RowCursor cursor = openCursor(dataConnection, endpoint, sql, readColumns, plan.outputNames, plan.keyIndices, endpoint.label);
            DuckDBAppender appender = createAppender(duckConnection, tableName)
        ) {
            JSONObject row;
            long loaded = 0;
            while ((row = cursor.next()) != null) {
                checkInterrupt();
                appender.beginRow();
                for (int i = 0; i < stageColumns.size(); i++) {
                    DBUtils.appendValue(appender, stageColumns.get(i), row.get(plan.outputNames.get(i)));
                }
                appender.append(1);
                appender.endRow();
                loaded++;
            }
            appender.flush();
            component.logInfo("DuckDB 比对: " + endpoint.label + " 装载完成，共 " + loaded + " 行");
        } catch (SQLException e) {
            throw new RuntimeException("装载" + endpoint.label + "数据到 DuckDB 失败: " + e.getMessage(), e);
        }
    }

    private DuckDBAppender createAppender(Connection duckConnection, String tableName) throws SQLException {
        Connection rawConnection = DBUtils.getRawConnection((HikariProxyConnection) duckConnection);
        if (!(rawConnection instanceof DuckDBConnection)) {
            throw new SQLException("DuckDB 连接类型不匹配: " + rawConnection.getClass().getName());
        }
        return ((DuckDBConnection) rawConnection).createAppender("main", tableName);
    }

    private void validateUniqueKeys(Connection duckConnection, String tableName, int[] keyIndices, String label)
        throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT 1 FROM main.")
            .append(quoteDuck(tableName))
            .append(" GROUP BY ");
        for (int i = 0; i < keyIndices.length; i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append("c").append(keyIndices[i]);
        }
        sql.append(" HAVING COUNT(*) > 1 LIMIT 1");
        try (Statement statement = duckConnection.createStatement(); ResultSet resultSet = statement.executeQuery(sql.toString())) {
            if (resultSet.next()) {
                throw new IllegalStateException(label + "比对键在 DuckDB 临时表中存在重复值，无法比对");
            }
        }
    }

    private String buildDuckDbDiffSql(String leftTable, String rightTable, Plan plan) {
        int columnCount = plan.outputNames.size();
        boolean[] keyFlags = new boolean[columnCount];
        for (int keyIndex : plan.keyIndices) {
            keyFlags[keyIndex] = true;
        }

        StringBuilder join = new StringBuilder();
        for (int keyIndex : plan.keyIndices) {
            if (join.length() > 0) {
                join.append(" AND ");
            }
            join.append("l.c").append(keyIndex).append(" IS NOT DISTINCT FROM r.c").append(keyIndex);
        }

        StringBuilder valueDiff = new StringBuilder();
        for (int i = 0; i < columnCount; i++) {
            if (keyFlags[i]) {
                continue;
            }
            if (valueDiff.length() > 0) {
                valueDiff.append(" OR ");
            }
            valueDiff.append("l.c").append(i).append(" IS DISTINCT FROM r.c").append(i);
        }

        StringBuilder sql = new StringBuilder(
            "SELECT CASE WHEN r.\"__present\" IS NULL THEN 'INSERT' WHEN l.\"__present\" IS NULL THEN 'DELETE' "
        );
        if (valueDiff.length() > 0) {
            sql.append("WHEN ").append(valueDiff).append(" THEN 'UPDATE' ");
        }
        sql.append("ELSE 'SAME' END AS __diff");
        for (int i = 0; i < columnCount; i++) {
            sql.append(", l.c").append(i);
        }
        for (int i = 0; i < columnCount; i++) {
            sql.append(", r.c").append(i);
        }
        sql.append(" FROM main.").append(quoteDuck(leftTable)).append(" l FULL OUTER JOIN main.")
            .append(quoteDuck(rightTable)).append(" r ON ").append(join);
        sql.append(" WHERE l.\"__present\" IS NULL OR r.\"__present\" IS NULL");
        if (valueDiff.length() > 0) {
            sql.append(" OR ").append(valueDiff);
        }
        return sql.toString();
    }

    private void readDuckDbDiff(Connection duckConnection, String diffSql, Plan plan, OutputEmitter emitter)
        throws SQLException {
        int columnCount = plan.outputNames.size();
        try (Statement statement = duckConnection.createStatement()) {
            statement.setFetchSize(10000);
            try (ResultSet resultSet = statement.executeQuery(diffSql)) {
                while (resultSet.next()) {
                    checkInterrupt();
                    String diffType = resultSet.getString(1);
                    if ("SAME".equals(diffType)) {
                        continue;
                    }
                    if ("INSERT".equals(diffType)) {
                        JSONObject after = new JSONObject(columnCount);
                        for (int i = 0; i < columnCount; i++) {
                            after.put(plan.outputNames.get(i), normalizeOutputValue(resultSet.getObject(2 + i)));
                        }
                        emitter.insert(after);
                    } else if ("DELETE".equals(diffType)) {
                        JSONObject before = new JSONObject(columnCount);
                        for (int i = 0; i < columnCount; i++) {
                            before.put(
                                plan.outputNames.get(i),
                                normalizeOutputValue(resultSet.getObject(2 + columnCount + i))
                            );
                        }
                        emitter.delete(before);
                    } else if ("UPDATE".equals(diffType)) {
                        JSONObject after = new JSONObject(columnCount);
                        JSONObject before = new JSONObject(columnCount);
                        for (int i = 0; i < columnCount; i++) {
                            after.put(plan.outputNames.get(i), normalizeOutputValue(resultSet.getObject(2 + i)));
                            before.put(
                                plan.outputNames.get(i),
                                normalizeOutputValue(resultSet.getObject(2 + columnCount + i))
                            );
                        }
                        emitter.update(after, before);
                    }
                }
            }
        }
    }

    private void dropStageTables(String duckDbFile, String leftTable, String rightTable) {
        try (Connection duckConnection = DuckDBEngine.getInstance().getConnection(duckDbFile)) {
            dropStageTable(duckConnection, leftTable);
            dropStageTable(duckConnection, rightTable);
        } catch (Exception e) {
            component.logWarn("清理 DuckDB 临时表失败: " + e.getMessage());
        }
    }

    private void dropStageTable(Connection duckConnection, String tableName) {
        try (Statement statement = duckConnection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS main." + quoteDuck(tableName));
        } catch (SQLException e) {
            component.logWarn("清理 DuckDB 临时表失败: " + tableName + "，" + e.getMessage());
        }
    }

    private String newStageTableName(String side) {
        return "cmp_" + side + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static String quoteDuck(String identifier) {
        TypeConverter converter = DatabaseConverter.getConverter("DUCKDB");
        return converter == null ? "\"" + identifier + "\"" : converter.quoteIdentifier(identifier);
    }

    private void executeDdlStatements(Connection targetConnection, List<String> ddlStatements)
        throws SQLException {
        DatabaseConverter.prepareDDLConnection(target.dbType, targetConnection, target.schema);
        boolean autoCommit = targetConnection.getAutoCommit();
        for (String ddl : ddlStatements) {
            component.logInfo("执行 DDL: " + ddl);
            try (Statement statement = targetConnection.createStatement()) {
                statement.execute(ddl);
            } catch (SQLException e) {
                throw new SQLException("执行 DDL 失败: " + ddl + "，原因: " + e.getMessage(), e);
            }
        }
        if (!autoCommit) {
            targetConnection.commit();
        }
    }

    private void emitAllSourceAsInserts(
        Connection sourceConnection,
        long sourceCount,
        Plan plan,
        OutputEmitter emitter
    ) {
        if (sourceCount <= 0) {
            return;
        }
        String sourceSql = buildSelect(source, plan.sourceNames, condition);
        try (
            RowCursor sourceCursor = openCursor(sourceConnection, source, sourceSql, plan.sourceColumns, plan.outputNames, plan.keyIndices, "源端")
        ) {
            JSONObject row;
            while ((row = sourceCursor.next()) != null) {
                checkInterrupt();
                emitter.insert(row);
            }
        }
    }

    private RowCursor openCursor(
        Connection connection,
        Endpoint endpoint,
        String sql,
        List<ColumnMeta> columns,
        List<String> outputNames,
        int[] keyIndices,
        String label
    ) {
        return new RowCursor(connection, endpoint, sql, columns, outputNames, keyIndices, label);
    }

    private Plan buildPlan(TableMeta sourceMeta, TableMeta targetMeta, boolean targetExists) {
        List<ColumnMeta> sourceColumns = sourceMeta.columns();
        Map<String, ColumnMeta> sourceLookup = indexColumns(sourceColumns);
        Map<String, ColumnMeta> targetLookup = targetExists ? indexColumns(targetMeta.columns()) : new HashMap<>();

        List<ColumnMeta> keyColumns = resolveKeyColumns(sourceColumns, sourceLookup, targetMeta, targetExists);
        if (keyColumns.isEmpty()) {
            throw new IllegalArgumentException(
                "源表未定义主键，请配置 keyColumns；比对键必须两端都存在且唯一: " + source.displayName()
            );
        }

        List<ColumnMeta> selectedColumns = resolveSelectedColumns(sourceColumns, sourceLookup, keyColumns);
        if (selectedColumns.isEmpty()) {
            throw new IllegalArgumentException("比对字段不能为空");
        }

        List<ColumnBinding> bindings = new ArrayList<>(selectedColumns.size());
        for (ColumnMeta sourceColumn : selectedColumns) {
            String lower = lower(sourceColumn.getName());
            ColumnMeta targetColumn = targetExists ? targetLookup.get(lower) : null;
            if (targetExists && targetColumn == null) {
                throw new IllegalArgumentException(
                    "目标表缺少源端字段[" + sourceColumn.getName() + "]，请通过 compareColumns 指定比对字段或先同步表结构: " +
                    target.displayName()
                );
            }
            bindings.add(new ColumnBinding(sourceColumn, targetColumn));
        }

        int[] keyIndices = new int[keyColumns.size()];
        for (int i = 0; i < keyColumns.size(); i++) {
            int index = indexOfBinding(bindings, keyColumns.get(i).getName());
            if (index < 0) {
                throw new IllegalStateException("比对键字段未包含在选中字段中: " + keyColumns.get(i).getName());
            }
            keyIndices[i] = index;
        }

        String keyDescription = keyColumns.stream().map(ColumnMeta::getName).reduce((a, b) -> a + "," + b).orElse("");
        String compareDescription = bindings.stream().map(binding -> binding.sourceName).reduce((a, b) -> a + "," + b).orElse("");
        component.logInfo("比对键=" + keyDescription + "，比对字段=" + compareDescription);

        TableMeta outputMeta = buildOutputMeta(sourceMeta, targetMeta, targetExists, bindings, keyColumns);
        return new Plan(bindings, keyIndices, outputMeta);
    }

    private List<ColumnMeta> resolveKeyColumns(
        List<ColumnMeta> sourceColumns,
        Map<String, ColumnMeta> sourceLookup,
        TableMeta targetMeta,
        boolean targetExists
    ) {
        List<ColumnMeta> keyColumns = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        if (!isBlank(keyColumnsConfig)) {
            for (String name : parseColumnNames(keyColumnsConfig)) {
                ColumnMeta column = sourceLookup.get(lower(name));
                if (column == null) {
                    throw new IllegalArgumentException("源表不存在比对键字段: " + name);
                }
                if (seen.add(lower(column.getName()))) {
                    keyColumns.add(column);
                }
            }
            return keyColumns;
        }

        for (ColumnMeta column : sourceColumns) {
            if (column.isPrimaryKey() && seen.add(lower(column.getName()))) {
                keyColumns.add(column);
            }
        }
        if (keyColumns.isEmpty() && targetExists) {
            // 源端元数据拿不到主键时，用目标端主键名回查源端字段；目标主键字段必须全部存在于源表
            List<ColumnMeta> targetKeyColumns = new ArrayList<>();
            List<String> missing = new ArrayList<>();
            for (ColumnMeta targetColumn : targetMeta.columns()) {
                if (!targetColumn.isPrimaryKey()) {
                    continue;
                }
                targetKeyColumns.add(targetColumn);
                if (sourceLookup.get(lower(targetColumn.getName())) == null) {
                    missing.add(targetColumn.getName());
                }
            }
            if (!missing.isEmpty()) {
                throw new IllegalArgumentException(
                    "源表无法确定主键，且目标表主键字段在源表中不存在" + missing + "，请配置 keyColumns: " +
                    source.displayName()
                );
            }
            for (ColumnMeta targetColumn : targetKeyColumns) {
                ColumnMeta sourceColumn = sourceLookup.get(lower(targetColumn.getName()));
                if (sourceColumn != null && seen.add(lower(sourceColumn.getName()))) {
                    keyColumns.add(sourceColumn);
                }
            }
        }
        return keyColumns;
    }

    private List<ColumnMeta> resolveSelectedColumns(
        List<ColumnMeta> sourceColumns,
        Map<String, ColumnMeta> sourceLookup,
        List<ColumnMeta> keyColumns
    ) {
        if (isBlank(compareColumnsConfig)) {
            return new ArrayList<>(sourceColumns);
        }
        LinkedHashSet<String> wanted = new LinkedHashSet<>();
        for (ColumnMeta key : keyColumns) {
            wanted.add(lower(key.getName()));
        }
        for (String name : parseColumnNames(compareColumnsConfig)) {
            ColumnMeta column = sourceLookup.get(lower(name));
            if (column == null) {
                throw new IllegalArgumentException("源表不存在比对字段: " + name);
            }
            wanted.add(lower(column.getName()));
        }
        List<ColumnMeta> selected = new ArrayList<>();
        for (ColumnMeta column : sourceColumns) {
            if (wanted.contains(lower(column.getName()))) {
                selected.add(column);
            }
        }
        return selected;
    }

    private TableMeta buildOutputMeta(
        TableMeta sourceMeta,
        TableMeta targetMeta,
        boolean targetExists,
        List<ColumnBinding> bindings,
        List<ColumnMeta> keyColumns
    ) {
        TableMeta base = targetExists ? targetMeta : sourceMeta;
        TableMeta output = new TableMeta();
        String baseDbType = base.getDbType();
        if (isBlank(baseDbType)) {
            baseDbType = targetExists ? target.dbType : source.dbType;
        }
        output.setDbType(baseDbType);
        output.setCatalog(targetExists ? targetMeta.getCatalog() : null);
        output.setSchema(target.schema);
        output.setTable(target.table);
        output.setTableType(base.getTableType());
        output.setComment(base.getComment());
        output.setQuoteIdentifiers(base.isQuoteIdentifiers());
        output.setOptions(new LinkedHashMap<>(base.getOptions() == null ? Map.of() : base.getOptions()));

        Set<String> keyNames = new HashSet<>();
        for (ColumnMeta key : keyColumns) {
            keyNames.add(lower(key.getName()));
        }
        for (ColumnBinding binding : bindings) {
            ColumnMeta baseColumn = targetExists ? binding.targetColumn : binding.sourceColumn;
            output.addColumn(copyColumn(baseColumn, binding.outputName, keyNames.contains(lower(binding.sourceName))));
        }
        return output;
    }

    private String buildSelect(Endpoint endpoint, List<String> columns, String condition) {
        StringBuilder sql = new StringBuilder("SELECT ");
        sql.append(joinQuoted(endpoint, columns));
        sql.append(" FROM ").append(endpoint.qualifiedTable());
        if (!isBlank(condition)) {
            sql.append(" WHERE ").append(condition);
        }
        return sql.toString();
    }

    private long count(Connection connection, Endpoint endpoint, String condition) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM ").append(endpoint.qualifiedTable());
        if (!isBlank(condition)) {
            sql.append(" WHERE ").append(condition);
        }
        try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery(sql.toString())) {
            if (!resultSet.next()) {
                return 0L;
            }
            return resultSet.getLong(1);
        }
    }

    private String joinQuoted(Endpoint endpoint, List<String> columns) {
        StringBuilder builder = new StringBuilder();
        for (String column : columns) {
            if (builder.length() > 0) {
                builder.append(", ");
            }
            builder.append(endpoint.quote(column));
        }
        return builder.toString();
    }

    private Map<String, ColumnMeta> indexColumns(List<ColumnMeta> columns) {
        Map<String, ColumnMeta> lookup = new HashMap<>();
        for (ColumnMeta column : columns) {
            if (column != null && column.getName() != null) {
                lookup.put(lower(column.getName()), column);
            }
        }
        return lookup;
    }

    private int indexOfBinding(List<ColumnBinding> bindings, String sourceColumnName) {
        String target = lower(sourceColumnName);
        for (int i = 0; i < bindings.size(); i++) {
            if (target.equals(lower(bindings.get(i).sourceName))) {
                return i;
            }
        }
        return -1;
    }

    private ColumnMeta copyColumn(ColumnMeta source, String name, boolean primaryKey) {
        ColumnMeta copy = new ColumnMeta(
            name,
            source.getType(),
            source.getLength(),
            source.getPrecision(),
            source.getScale()
        );
        copy.setComment(source.getComment());
        copy.setDefaultValue(source.getDefaultValue());
        copy.setNullable(source.isNullable());
        copy.setTypeDefinition(source.getTypeDefinition());
        copy.setDefaultDefinition(source.getDefaultDefinition());
        copy.setPrimaryKey(primaryKey);
        copy.setAutoIncrement(source.isAutoIncrement());
        copy.setExtra(source.getExtra());
        copy.setCharacterSet(source.getCharacterSet());
        copy.setCollation(source.getCollation());
        return copy;
    }

    private static List<String> parseColumnNames(String text) {
        List<String> columns = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String part : text.split(",")) {
            String name = part.trim();
            if (!name.isEmpty() && seen.add(lower(name))) {
                columns.add(name);
            }
        }
        return columns;
    }

    private static String normalizeCondition(String condition) {
        if (isBlank(condition)) {
            return "";
        }
        String value = condition.trim();
        while (value.endsWith(";")) {
            value = value.substring(0, value.length() - 1).trim();
        }
        if (
            value.length() >= 5 &&
            value.regionMatches(true, 0, "where", 0, 5) &&
            (value.length() == 5 || Character.isWhitespace(value.charAt(5)))
        ) {
            value = value.substring(5).trim();
        }
        return value;
    }

    private static String requireTable(String table, String label) {
        if (isBlank(table)) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        return table.trim();
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static void checkInterrupt() {
        if (Thread.currentThread().isInterrupted()) {
            throw new RuntimeException("变化量比对被中断");
        }
    }

    private static String clobToString(Clob clob) {
        try {
            long length = clob.length();
            if (length > Integer.MAX_VALUE) {
                throw new IllegalStateException("CLOB 内容长度超过可比较范围: " + length);
            }
            return clob.getSubString(1, (int) length);
        } catch (SQLException e) {
            return clob.toString();
        }
    }

    private static byte[] blobToBytes(Blob blob) {
        try {
            long length = blob.length();
            if (length > Integer.MAX_VALUE) {
                throw new IllegalStateException("BLOB 内容长度超过可比较范围: " + length);
            }
            return blob.getBytes(1, (int) length);
        } catch (SQLException e) {
            throw new IllegalStateException("读取 BLOB 内容失败: " + e.getMessage(), e);
        }
    }

    private static String sqlXmlToString(SQLXML sqlxml) {
        try {
            return sqlxml.getString();
        } catch (SQLException e) {
            return sqlxml.toString();
        }
    }

    private static byte[] toBytes(ByteBuffer buffer) {
        ByteBuffer copy = buffer.duplicate();
        byte[] bytes = new byte[copy.remaining()];
        copy.get(bytes);
        return bytes;
    }

    private static Object normalizeOutputValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Clob) {
            return clobToString((Clob) value);
        }
        if (value instanceof Blob) {
            return blobToBytes((Blob) value);
        }
        if (value instanceof SQLXML) {
            return sqlXmlToString((SQLXML) value);
        }
        if (value instanceof ByteBuffer) {
            return toBytes((ByteBuffer) value);
        }
        if (
            value instanceof String ||
            value instanceof Number ||
            value instanceof Boolean ||
            value instanceof byte[] ||
            value instanceof java.util.Date ||
            value instanceof Temporal ||
            value instanceof UUID
        ) {
            return value;
        }
        return value.toString();
    }

    static String resolveSchema(DatasourceInfo datasource, String label) {
        if (!isBlank(datasource.getDbschema())) {
            return datasource.getDbschema().trim();
        }
        DatasourceInfo parsed = DBUtils.parseConnectionUrl(datasource);
        if (parsed != null && !isBlank(parsed.getDbschema())) {
            return parsed.getDbschema().trim();
        }
        throw new IllegalArgumentException(label + " Schema 不能为空，请选择数据源对应的 Schema");
    }

    private static final class Endpoint {

        private final DatasourceInfo datasource;
        private final String schema;
        private final String table;
        private final String label;
        private final JdbcDataSourceProvider provider;
        private final String dbType;
        private final TypeConverter converter;

        private Endpoint(DatasourceInfo datasource, String table, String label) {
            this.datasource = datasource;
            this.schema = ChangeDataCompareEngine.resolveSchema(datasource, label);
            this.table = table;
            this.label = label;
            this.provider = DBUtils.resolveJdbcProvider(datasource);
            this.dbType = DBUtils.getDBType(datasource.getType(), datasource.getUrl());
            this.converter = DatabaseConverter.getConverter(dbType);
        }

        private String displayName() {
            return label + "[" + (isBlank(schema) ? "" : schema + ".") + table + "]";
        }

        private String qualifiedTable() {
            if (provider != null) {
                return provider.qualifiedTableName(datasource, schema, table);
            }
            return isBlank(schema) ? table : schema + "." + table;
        }

        private String quote(String identifier) {
            if (converter != null) {
                return converter.quoteIdentifier(identifier);
            }
            if (provider != null) {
                return provider.quoteSourceTableName(identifier);
            }
            return identifier;
        }

        private Object readValue(ResultSet resultSet, int index, int jdbcType, String typeName, ColumnMeta column)
            throws SQLException {
            Object value = provider != null
                ? provider.readSourceValue(resultSet, index, jdbcType, typeName, column)
                : resultSet.getObject(index);
            if (provider != null) {
                value = provider.normalizeReadValue(column, value);
            }
            if (converter != null) {
                value = converter.normalizeSourceValue(column, value);
            }
            return normalizeOutputValue(value);
        }

    }

    private static final class ColumnBinding {

        private final ColumnMeta sourceColumn;
        private final ColumnMeta targetColumn;
        private final String sourceName;
        private final String targetName;
        private final String outputName;

        private ColumnBinding(ColumnMeta sourceColumn, ColumnMeta targetColumn) {
            this.sourceColumn = sourceColumn;
            this.targetColumn = targetColumn;
            this.sourceName = sourceColumn.getName();
            this.targetName = targetColumn == null ? null : targetColumn.getName();
            this.outputName = targetColumn == null ? sourceColumn.getName() : targetColumn.getName();
        }
    }

    private static final class Plan {

        private final int[] keyIndices;
        private final TableMeta outputMeta;
        private final boolean keysArePrimaryKeys;
        private final List<String> sourceNames = new ArrayList<>();
        private final List<String> targetNames = new ArrayList<>();
        private final List<String> outputNames = new ArrayList<>();
        private final List<ColumnMeta> sourceColumns = new ArrayList<>();
        private final List<ColumnMeta> targetColumns = new ArrayList<>();

        private Plan(List<ColumnBinding> bindings, int[] keyIndices, TableMeta outputMeta) {
            this.keyIndices = keyIndices;
            this.outputMeta = outputMeta;
            for (ColumnBinding binding : bindings) {
                sourceNames.add(binding.sourceName);
                targetNames.add(binding.targetName);
                outputNames.add(binding.outputName);
                sourceColumns.add(binding.sourceColumn);
                targetColumns.add(binding.targetColumn);
            }
            boolean primaryKeys = true;
            for (int keyIndex : keyIndices) {
                ColumnBinding binding = bindings.get(keyIndex);
                if (!binding.sourceColumn.isPrimaryKey() || binding.targetColumn == null || !binding.targetColumn.isPrimaryKey()) {
                    primaryKeys = false;
                }
            }
            this.keysArePrimaryKeys = primaryKeys;
        }
    }

    private static final class RowCursor implements AutoCloseable {

        private final Endpoint endpoint;
        private final Statement statement;
        private final ResultSet resultSet;
        private final List<ColumnMeta> columns;
        private final List<String> outputNames;
        private final int[] keyIndices;
        private final String label;
        private final int[] jdbcTypes;
        private final String[] typeNames;

        private RowCursor(
            Connection connection,
            Endpoint endpoint,
            String sql,
            List<ColumnMeta> columns,
            List<String> outputNames,
            int[] keyIndices,
            String label
        ) {
            this.endpoint = endpoint;
            this.columns = columns;
            this.outputNames = outputNames;
            this.keyIndices = keyIndices;
            this.label = label;

            Statement createdStatement = null;
            ResultSet createdResultSet = null;
            try {
                createdStatement = DBUtils.createStreamStatement(endpoint.dbType, connection);
                createdResultSet = createdStatement.executeQuery(sql);
                ResultSetMetaData metaData = createdResultSet.getMetaData();
                if (metaData.getColumnCount() != columns.size()) {
                    throw new SQLException("查询返回字段数与预期不一致: " + metaData.getColumnCount() + " != " + columns.size());
                }
                jdbcTypes = new int[columns.size()];
                typeNames = new String[columns.size()];
                for (int i = 0; i < columns.size(); i++) {
                    jdbcTypes[i] = metaData.getColumnType(i + 1);
                    typeNames[i] = metaData.getColumnTypeName(i + 1);
                }
                this.statement = createdStatement;
                this.resultSet = createdResultSet;
            } catch (SQLException e) {
                closeQuietly(createdResultSet);
                closeQuietly(createdStatement);
                throw new RuntimeException("打开" + label + "查询失败: " + e.getMessage(), e);
            }
        }

        private JSONObject next() {
            try {
                if (Thread.currentThread().isInterrupted()) {
                    throw new RuntimeException("变化量比对被中断");
                }
                if (!resultSet.next()) {
                    return null;
                }
                JSONObject row = new JSONObject(columns.size());
                for (int i = 0; i < columns.size(); i++) {
                    Object value = endpoint.readValue(resultSet, i + 1, jdbcTypes[i], typeNames[i], columns.get(i));
                    row.put(outputNames.get(i), value);
                }
                for (int keyIndex : keyIndices) {
                    if (row.get(outputNames.get(keyIndex)) == null) {
                        throw new IllegalStateException(
                            label + "比对键字段存在 NULL 值: " + outputNames.get(keyIndex)
                        );
                    }
                }
                return row;
            } catch (SQLException e) {
                throw new RuntimeException("读取" + label + "数据失败: " + e.getMessage(), e);
            }
        }

        @Override
        public void close() {
            closeQuietly(resultSet);
            closeQuietly(statement);
        }

        private static void closeQuietly(AutoCloseable closeable) {
            if (closeable == null) {
                return;
            }
            try {
                closeable.close();
            } catch (Exception ignored) {
                // 读取结束后的关闭异常不影响比对结果
            }
        }
    }

    private static final class OutputEmitter {

        private final FlowComponent component;
        private final TableMeta outputMeta;
        private final String targetSchema;
        private final String targetTable;
        private final int batchSize;
        private final boolean includeEventMeta;
        private final long compareTime;
        private final List<JSONObject> inserts = new ArrayList<>();
        private final List<JSONObject> updates = new ArrayList<>();
        private final List<JSONObject> deletes = new ArrayList<>();
        private long insertedCount;
        private long updatedCount;
        private long deletedCount;

        private OutputEmitter(
            FlowComponent component,
            TableMeta outputMeta,
            String targetSchema,
            String targetTable,
            int batchSize,
            boolean includeEventMeta,
            long compareTime
        ) {
            this.component = component;
            this.outputMeta = outputMeta;
            this.targetSchema = targetSchema;
            this.targetTable = targetTable;
            this.batchSize = batchSize;
            this.includeEventMeta = includeEventMeta;
            this.compareTime = compareTime;
        }

        private void insert(JSONObject row) {
            insertedCount++;
            add(EVENT_INSERT, row);
        }

        private void update(JSONObject after, JSONObject before) {
            after.put("__before", before);
            updatedCount++;
            add(EVENT_UPDATE, after);
        }

        private void delete(JSONObject row) {
            deletedCount++;
            add(EVENT_DELETE, row);
        }

        private void add(String eventType, JSONObject row) {
            if (includeEventMeta) {
                CdcEventMeta.appendRecord(row, eventType, compareTime);
            }
            List<JSONObject> buffer = buffer(eventType);
            buffer.add(row);
            if (buffer.size() >= batchSize) {
                flush(eventType);
            }
        }

        private List<JSONObject> buffer(String eventType) {
            if (EVENT_INSERT.equals(eventType)) {
                return inserts;
            }
            if (EVENT_UPDATE.equals(eventType)) {
                return updates;
            }
            return deletes;
        }

        private void finish() {
            // 先删、后增、再改，尽量避免主键/唯一键变更时出现中间态冲突
            flush(EVENT_DELETE);
            flush(EVENT_INSERT);
            flush(EVENT_UPDATE);
        }

        private void flush(String eventType) {
            List<JSONObject> buffer = buffer(eventType);
            if (buffer.isEmpty()) {
                return;
            }
            int count = buffer.size();
            JSONArray records = new JSONArray(count);
            records.addAll(buffer);
            FlowFile flowFile = new FlowFile();
            flowFile.setJsonArray(records);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, eventType);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, outputMeta);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, targetSchema);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, targetTable);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_TIMESTAMP, compareTime);
            component.writeRecords(flowFile);
            component.logInfo("输出" + eventType + "变化量 " + count + " 条，表 " + targetSchema + "." + targetTable);
            buffer.clear();
        }

        private long insertedCount() {
            return insertedCount;
        }

        private long updatedCount() {
            return updatedCount;
        }

        private long deletedCount() {
            return deletedCount;
        }
    }
}
