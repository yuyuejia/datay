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
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Hive 专用批量写入器。
 *
 * <p>Hive JDBC 的 {@code PreparedStatement} 不支持 {@code addBatch()/executeBatch()}，
 * 因此不能复用通用 JDBC 写入路径。这里按批次拼多行 {@code INSERT ... VALUES}，
 * 每个批次只调用一次 {@code executeUpdate()}。
 *
 * <p>Hive 的 {@code INSERT OVERWRITE TABLE} 可用于 managed/external 表覆盖，避免
 * {@code TRUNCATE} 对外部表不可用的问题：第一批数据使用 {@code INSERT OVERWRITE}，
 * 后续批次使用 {@code INSERT INTO}。空批次覆盖仍退化为 {@code TRUNCATE}。
 */
final class HiveTableWriter {

    static final HiveTableWriter INSTANCE = new HiveTableWriter();

    private static final String DB_TYPE = "HIVE";
    /** 单条 SQL 最多行数，避免 VALUES 过大。 */
    private static final int MAX_ROWS_PER_STATEMENT = 500;
    /** 单条 SQL 最多参数数，避免 Thrift/驱动侧消息过大。 */
    private static final int MAX_PARAMS_PER_STATEMENT = 20_000;

    private HiveTableWriter() {}

    boolean supports(String eventType) {
        if (eventType == null) {
            return false;
        }
        String type = eventType.toUpperCase(Locale.ROOT);
        return "INSERT".equals(type) || "APPEND".equals(type) || "OVERWRITE".equals(type);
    }

    String write(Connection connection, TableMeta table, JSONArray records, String eventType,
                 Map<String, String> columnMapping) throws SQLException {
        String type = eventType == null ? "" : eventType.toUpperCase(Locale.ROOT);
        if (!supports(type)) {
            throw new SQLException("Hive 专用写入仅支持 INSERT/APPEND/OVERWRITE，当前模式：" + eventType);
        }
        if (table == null || table.columns() == null || table.columns().isEmpty()) {
            throw new SQLException("Hive 写入缺少目标表字段元数据");
        }
        // Hive 的 INSERT ... VALUES 不支持普通字段列表（INSERT INTO t (a,b) VALUES 在
        // 2.x/3.x 会解析失败），VALUES 必须按目标表字段顺序提供全部字段。源端没有的字段
        // 绑定 NULL，由 Hive 按可空性处理。
        List<ColumnMeta> columns = table.columns();
        boolean hasMapping = columnMapping != null && !columnMapping.isEmpty();

        if (records == null || records.isEmpty()) {
            if ("OVERWRITE".equals(type)) {
                // INSERT OVERWRITE 无法表达空 VALUES；空批次时直接清空表。
                // managed 表可用；external 表是否允许 TRUNCATE 取决于 Hive 版本。
                try (Statement statement = connection.createStatement()) {
                    statement.executeUpdate("TRUNCATE TABLE " + qualifiedTableName(table));
                }
            }
            return "Hive 批量写入（0 行）";
        }

        int rowsPerChunk = Math.max(
            1,
            Math.min(MAX_ROWS_PER_STATEMENT, MAX_PARAMS_PER_STATEMENT / Math.max(1, columns.size()))
        );
        int offset = 0;
        boolean firstChunk = true;
        while (offset < records.size()) {
            int rows = Math.min(rowsPerChunk, records.size() - offset);
            boolean overwrite = "OVERWRITE".equals(type) && firstChunk;
            String sql = buildInsertSql(table, columns.size(), rows, overwrite);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                int parameterIndex = 1;
                for (int row = 0; row < rows; row++) {
                    JSONObject record = (JSONObject) records.get(offset + row);
                    DBUtils.RecordLookup lookup = DBUtils.recordLookup(record);
                    for (ColumnMeta column : columns) {
                        String sourceColumn = column.getName();
                        if (hasMapping) {
                            sourceColumn = mappedSourceColumn(columnMapping, column.getName());
                        }
                        DatabaseConverter.bindParameter(
                            DB_TYPE,
                            statement,
                            parameterIndex++,
                            column,
                            sourceColumn == null ? null : lookup.get(sourceColumn)
                        );
                    }
                }
                statement.executeUpdate();
            }
            offset += rows;
            firstChunk = false;
        }
        return "Hive 批量 INSERT（每批最多 " + rowsPerChunk + " 行）";
    }

    /**
     * 查找目标字段对应的源字段；未配置映射（或键大小写不一致）时返回 {@code null}，
     * 由调用方绑定 NULL。
     */
    private String mappedSourceColumn(Map<String, String> columnMapping, String targetColumn) {
        String sourceColumn = columnMapping.get(targetColumn);
        if (sourceColumn != null) {
            return sourceColumn;
        }
        for (Map.Entry<String, String> entry : columnMapping.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetColumn)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private String buildInsertSql(TableMeta table, int columnCount, int rows, boolean overwrite) {
        StringBuilder sql = new StringBuilder(
            overwrite ? "INSERT OVERWRITE TABLE " : "INSERT INTO TABLE "
        ).append(qualifiedTableName(table)).append(" VALUES ");
        for (int row = 0; row < rows; row++) {
            if (row > 0) {
                sql.append(", ");
            }
            sql.append("(");
            for (int column = 0; column < columnCount; column++) {
                if (column > 0) {
                    sql.append(", ");
                }
                sql.append("?");
            }
            sql.append(")");
        }
        return sql.toString();
    }

    private String qualifiedTableName(TableMeta table) {
        List<String> parts = new ArrayList<>();
        if (table.getSchema() != null && !table.getSchema().isBlank()) {
            parts.add(quoteIdentifier(table.getSchema().toLowerCase(Locale.ROOT)));
        }
        parts.add(quoteIdentifier(table.getTable().toLowerCase(Locale.ROOT)));
        return String.join(".", parts);
    }

    private static String quoteIdentifier(String identifier) {
        return "`" + (identifier == null ? "" : identifier.replace("`", "``")) + "`";
    }
}
