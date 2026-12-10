package com.data.datasource.provider;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * DuckLake 写入策略。
 *
 * <p>DuckLake 没有主键/唯一约束，因此：</p>
 * <ul>
 *   <li>INSERT / APPEND / OVERWRITE 优先使用 DuckDB Appender，Appender 不可用时回退多值 INSERT；</li>
 *   <li>不支持 {@code INSERT OR REPLACE} / {@code ON CONFLICT}，UPDATE 必须使用 CDC 的
 *       {@code __before} 前镜像定位旧行（有主键时优先按主键匹配）；</li>
 *   <li>DELETE 有主键时按主键删除，否则使用变更前镜像全列匹配；比较统一使用
 *       {@code IS NOT DISTINCT FROM}，保证 NULL 列也能正确匹配。</li>
 * </ul>
 */
final class DuckLakeTableWriter {

    static final DuckLakeTableWriter INSTANCE = new DuckLakeTableWriter();

    private static final String DB_TYPE = "DUCKLAKE";
    /** 单条 INSERT 的最大行数。 */
    private static final int INSERT_MAX_ROWS = 1_000;
    /** 单条 INSERT 的最大参数数。 */
    private static final int INSERT_MAX_PARAMS = 32_000;
    /** UPDATE / DELETE 的批大小。 */
    private static final int MUTATION_BATCH_SIZE = 500;

    private DuckLakeTableWriter() {}

    boolean supports(String eventType) {
        if (eventType == null) {
            return false;
        }
        switch (eventType.toUpperCase(Locale.ROOT)) {
            case "INSERT":
            case "APPEND":
            case "OVERWRITE":
            case "UPDATE":
            case "DELETE":
                return true;
            default:
                return false;
        }
    }

    String write(Connection connection, TableMeta table, JSONArray records, String eventType,
                 Map<String, String> columnMapping) throws SQLException {
        String type = eventType == null ? "" : eventType.toUpperCase(Locale.ROOT);
        if (records == null || records.isEmpty()) {
            return "DuckLake 批量写入";
        }
        switch (type) {
            case "INSERT":
            case "APPEND":
            case "OVERWRITE":
                if (DuckDbAppenderWriter.append(connection, table, records, columnMapping)) {
                    return "DuckLakeAppender";
                }
                insertBySql(connection, table, records, columnMapping);
                return "DuckLake 多值 INSERT";
            case "UPDATE":
                update(connection, table, records, columnMapping);
                return "DuckLake UPDATE（按变更前镜像匹配）";
            case "DELETE":
                delete(connection, table, records, columnMapping);
                return "DuckLake DELETE（按变更前镜像匹配）";
            default:
                throw new SQLException("不支持的 DuckLake 写入模式: " + eventType);
        }
    }

    // ------------------------------------------------------------------ INSERT

    private void insertBySql(Connection connection, TableMeta table, JSONArray records,
                             Map<String, String> columnMapping) throws SQLException {
        List<ColumnMeta> columns = writableColumns(table, columnMapping);
        if (columns.isEmpty()) {
            throw new SQLException("目标表没有可写入的列: " + table.getTable());
        }
        String sql = buildInsertSQL(table, columns);
        int chunkRows = resolveRows(columns.size());
        int offset = 0;
        while (offset < records.size()) {
            int rows = Math.min(chunkRows, records.size() - offset);
            StringBuilder chunkSql = new StringBuilder(sql);
            // 第一行占位符已包含在 sql 中，后续行追加
            for (int i = 1; i < rows; i++) {
                chunkSql.append(", (");
                for (int c = 0; c < columns.size(); c++) {
                    if (c > 0) {
                        chunkSql.append(", ");
                    }
                    chunkSql.append('?');
                }
                chunkSql.append(')');
            }
            try (PreparedStatement statement = connection.prepareStatement(chunkSql.toString())) {
                int parameterIndex = 1;
                for (int r = 0; r < rows; r++) {
                    JSONObject record = (JSONObject) records.get(offset + r);
                    DBUtils.RecordLookup lookup = DBUtils.recordLookup(record);
                    for (ColumnMeta column : columns) {
                        DatabaseConverter.bindParameter(
                            DB_TYPE,
                            statement,
                            parameterIndex++,
                            column,
                            lookup.get(sourceColumn(column, columnMapping))
                        );
                    }
                }
                statement.executeUpdate();
            }
            offset += rows;
        }
    }

    private String buildInsertSQL(TableMeta table, List<ColumnMeta> columns) {
        List<String> names = new ArrayList<>(columns.size());
        List<String> placeholders = new ArrayList<>(columns.size());
        for (ColumnMeta column : columns) {
            names.add(columnName(table, column));
            placeholders.add("?");
        }
        return "INSERT INTO " + qualifiedTableName(table) + " (" + String.join(", ", names) + ") VALUES (" +
            String.join(", ", placeholders) + ")";
    }

    // ------------------------------------------------------------------ UPDATE

    /**
     * UPDATE = 「用 after 镜像替换 before 镜像」。
     * <p>SET 覆盖可写列；WHERE 有主键时按主键匹配，否则使用 before 镜像全列匹配。
     * DuckLake 没有物理主键约束，不能使用 INSERT OR REPLACE，否则会退化为 INSERT 产生重复行。</p>
     */
    private void update(Connection connection, TableMeta table, JSONArray records,
                        Map<String, String> columnMapping) throws SQLException {
        List<ColumnMeta> setColumns = writableColumns(table, columnMapping);
        if (setColumns.isEmpty()) {
            throw new SQLException("目标表没有可更新的列: " + table.getTable());
        }

        List<JSONObject> withBefore = new ArrayList<>();
        JSONArray withoutBefore = new JSONArray();
        for (Object o : records) {
            JSONObject record = (JSONObject) o;
            JSONObject before = record.getJSONObject("__before");
            if (before == null || before.isEmpty()) {
                withoutBefore.add(record);
            } else {
                withBefore.add(record);
            }
        }

        // 没有变更前镜像时无法定位旧行，退化为追加 after 镜像
        if (!withoutBefore.isEmpty()) {
            insertBySql(connection, table, withoutBefore, columnMapping);
        }
        if (withBefore.isEmpty()) {
            return;
        }

        List<ColumnMeta> primaryKeys = primaryKeyColumns(table);
        List<ColumnMeta> whereColumns = !primaryKeys.isEmpty() &&
            containsAllColumns(setColumns, primaryKeys) ? primaryKeys : setColumns;

        StringBuilder sql = new StringBuilder("UPDATE ")
            .append(qualifiedTableName(table))
            .append(" SET ");
        for (int i = 0; i < setColumns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(columnName(table, setColumns.get(i))).append(" = ?");
        }
        sql.append(" WHERE ");
        for (int i = 0; i < whereColumns.size(); i++) {
            if (i > 0) {
                sql.append(" AND ");
            }
            sql.append(columnName(table, whereColumns.get(i))).append(" IS NOT DISTINCT FROM ?");
        }

        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            int pending = 0;
            for (JSONObject record : withBefore) {
                JSONObject before = record.getJSONObject("__before");
                DBUtils.RecordLookup afterLookup = DBUtils.recordLookup(record);
                DBUtils.RecordLookup beforeLookup = DBUtils.recordLookup(before);
                int parameterIndex = 1;
                for (ColumnMeta column : setColumns) {
                    DatabaseConverter.bindParameter(
                        DB_TYPE,
                        statement,
                        parameterIndex++,
                        column,
                        afterLookup.get(sourceColumn(column, columnMapping))
                    );
                }
                for (ColumnMeta column : whereColumns) {
                    DatabaseConverter.bindParameter(
                        DB_TYPE,
                        statement,
                        parameterIndex++,
                        column,
                        beforeLookup.get(sourceColumn(column, columnMapping))
                    );
                }
                statement.addBatch();
                if (++pending >= MUTATION_BATCH_SIZE) {
                    statement.executeBatch();
                    pending = 0;
                }
            }
            if (pending > 0) {
                statement.executeBatch();
            }
        }
    }

    // ------------------------------------------------------------------ DELETE

    /**
     * DELETE：有主键时按主键删除；没有主键时使用变更前镜像全列匹配。
     * <p>比较使用 {@code IS NOT DISTINCT FROM}，否则含 NULL 的列永远无法命中。</p>
     */
    private void delete(Connection connection, TableMeta table, JSONArray records,
                        Map<String, String> columnMapping) throws SQLException {
        JSONObject sample = records.isEmpty() ? null : (JSONObject) records.get(0);
        JSONObject sampleSource = beforeOrSelf(sample);
        List<ColumnMeta> primaryKeys = primaryKeyColumns(table);
        List<ColumnMeta> whereColumns = !primaryKeys.isEmpty() &&
            containsAllSourceColumns(sampleSource, primaryKeys, columnMapping)
            ? primaryKeys
            : writableColumns(table, columnMapping);
        if (whereColumns.isEmpty()) {
            throw new SQLException("目标表没有可删除的列: " + table.getTable());
        }

        StringBuilder sql = new StringBuilder("DELETE FROM ").append(qualifiedTableName(table)).append(" WHERE ");
        for (int i = 0; i < whereColumns.size(); i++) {
            if (i > 0) {
                sql.append(" AND ");
            }
            sql.append(columnName(table, whereColumns.get(i))).append(" IS NOT DISTINCT FROM ?");
        }

        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            int pending = 0;
            for (Object o : records) {
                JSONObject record = (JSONObject) o;
                JSONObject source = beforeOrSelf(record);
                DBUtils.RecordLookup lookup = DBUtils.recordLookup(source);
                int parameterIndex = 1;
                for (ColumnMeta column : whereColumns) {
                    DatabaseConverter.bindParameter(
                        DB_TYPE,
                        statement,
                        parameterIndex++,
                        column,
                        lookup.get(sourceColumn(column, columnMapping))
                    );
                }
                statement.addBatch();
                if (++pending >= MUTATION_BATCH_SIZE) {
                    statement.executeBatch();
                    pending = 0;
                }
            }
            if (pending > 0) {
                statement.executeBatch();
            }
        }
    }

    // ------------------------------------------------------------------ 辅助

    /**
     * 可直接参与写入的目标列：配置了字段映射时只写源端确实提供的字段，
     * 避免目标表独有字段被显式写成 NULL。
     */
    private List<ColumnMeta> writableColumns(TableMeta table, Map<String, String> columnMapping) {
        if (columnMapping == null || columnMapping.isEmpty()) {
            return table.columns();
        }
        List<ColumnMeta> columns = new ArrayList<>();
        for (ColumnMeta column : table.columns()) {
            if (columnMapping.containsKey(column.getName())) {
                columns.add(column);
            }
        }
        return columns.isEmpty() ? table.columns() : columns;
    }

    private String sourceColumn(ColumnMeta column, Map<String, String> columnMapping) {
        if (columnMapping == null) {
            return column.getName();
        }
        return columnMapping.getOrDefault(column.getName(), column.getName());
    }

    private List<ColumnMeta> primaryKeyColumns(TableMeta table) {
        List<ColumnMeta> primaryKeys = new ArrayList<>();
        for (ColumnMeta column : table.columns()) {
            if (column.isPrimaryKey()) {
                primaryKeys.add(column);
            }
        }
        return primaryKeys;
    }

    private boolean containsAllColumns(List<ColumnMeta> columns, List<ColumnMeta> required) {
        for (ColumnMeta column : required) {
            if (!columns.contains(column)) {
                return false;
            }
        }
        return true;
    }

    private boolean containsAllSourceColumns(JSONObject record, List<ColumnMeta> columns,
                                             Map<String, String> columnMapping) {
        if (record == null) {
            return false;
        }
        DBUtils.RecordLookup lookup = DBUtils.recordLookup(record);
        for (ColumnMeta column : columns) {
            if (!lookup.contains(sourceColumn(column, columnMapping))) {
                return false;
            }
        }
        return true;
    }

    private JSONObject beforeOrSelf(JSONObject record) {
        if (record == null) {
            return null;
        }
        JSONObject before = record.getJSONObject("__before");
        return before != null && !before.isEmpty() ? before : record;
    }

    private int resolveRows(int columnCount) {
        int byParams = INSERT_MAX_PARAMS / Math.max(1, columnCount);
        return Math.max(1, Math.min(INSERT_MAX_ROWS, byParams));
    }

    private String qualifiedTableName(TableMeta table) {
        StringBuilder sb = new StringBuilder();
        if (table.getCatalog() != null && !table.getCatalog().isBlank()) {
            sb.append(table.getCatalog()).append('.');
        }
        if (table.getSchema() != null && !table.getSchema().isBlank()) {
            sb.append(table.getSchema()).append('.');
        }
        sb.append(tableName(table));
        return sb.toString();
    }

    private String tableName(TableMeta table) {
        return table.isQuoteIdentifiers() ? quote(table.getTable()) : table.getTable();
    }

    private String columnName(TableMeta table, ColumnMeta column) {
        return table.isQuoteIdentifiers() ? quote(column.getName()) : column.getName();
    }

    private String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
