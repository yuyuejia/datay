package com.data.metadata.impl;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Trino 方言转换器。
 *
 * <p>首版以数据查询与 ETL 读取为主，重点是源端类型归一化：Trino 的
 * {@code ARRAY(...)}、{@code MAP(...)}、{@code ROW(...)}、{@code JSON}、{@code UUID}、
 * {@code IPADDRESS}、{@code INTERVAL} 等类型在跨库写入时统一降级为 {@code VARCHAR}，
 * 避免目标方言无法识别。
 *
 * <p>作为目标方言时只提供标准 ANSI DDL 与 INSERT。Trino 是否支持 UPSERT、DELETE
 * 取决于底层 connector，因此 UPSERT/REPLACE 明确抛出异常，而不是生成不可执行的 SQL。
 */
public class TrinoConverter implements TypeConverter {

    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        if (columnMeta == null) {
            return null;
        }
        ColumnMeta column = copy(columnMeta);
        column.setType(toTrinoType(columnMeta));
        return column;
    }

    @Override
    public ColumnMeta normalizeSourceColumn(ColumnMeta sourceColumn, String targetDbType) {
        if (sourceColumn == null) {
            return null;
        }
        String normalized = normalizeSourceType(sourceColumn.getType());
        if (normalized.equals(sourceColumn.getType())) {
            return sourceColumn;
        }
        ColumnMeta column = copy(sourceColumn);
        column.setType(normalized);
        return column;
    }

    @Override
    public String generateColumnDDL(ColumnMeta column) {
        return quoteIdentifier(column.getName()) + " " + toTrinoType(column);
    }

    @Override
    public String generateTableDDL(TableMeta tableMeta) {
        StringBuilder ddl = new StringBuilder("CREATE TABLE ")
            .append(qualifiedTableName(tableMeta))
            .append(" (\n");
        List<String> columns = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            columns.add("  " + generateColumnDDL(column));
        }
        ddl.append(String.join(",\n", columns)).append("\n)");
        return ddl.toString();
    }

    @Override
    public String generateInsertSQL(TableMeta tableMeta) {
        List<String> columnNames = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            columnNames.add(quoteIdentifier(column.getName()));
        }
        String columns = String.join(", ", columnNames);
        String placeholders = String.join(", ", Collections.nCopies(columnNames.size(), "?"));
        return String.format("INSERT INTO %s (%s) VALUES (%s)", qualifiedTableName(tableMeta), columns, placeholders);
    }

    @Override
    public String generateUpsertSQL(TableMeta tableMeta) {
        throw new UnsupportedOperationException(
            "Trino 数据源暂不支持 UPSERT 写入；写入能力取决于底层 connector，请改用 INSERT/APPEND 或 SqlSink。"
        );
    }

    @Override
    public String generateDeleteSQL(TableMeta tableMeta) {
        List<String> allColumns = new ArrayList<>();
        List<String> primaryKeyColumns = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            String name = quoteIdentifier(column.getName());
            allColumns.add(name);
            if (column.isPrimaryKey()) {
                primaryKeyColumns.add(name);
            }
        }
        List<String> conditions = new ArrayList<>();
        for (String column : primaryKeyColumns.isEmpty() ? allColumns : primaryKeyColumns) {
            conditions.add(column + " = ?");
        }
        return String.format("DELETE FROM %s WHERE %s", qualifiedTableName(tableMeta), String.join(" AND ", conditions));
    }

    @Override
    public String generateReplaceSQL(TableMeta tableMeta) {
        throw new UnsupportedOperationException(
            "Trino 数据源暂不支持 REPLACE 写入；写入能力取决于底层 connector，请改用 INSERT/APPEND 或 SqlSink。"
        );
    }

    @Override
    public List<String> getSupportedTypes() {
        return List.of(
            "BOOLEAN",
            "TINYINT",
            "SMALLINT",
            "INTEGER",
            "BIGINT",
            "REAL",
            "DOUBLE",
            "DECIMAL",
            "VARCHAR",
            "CHAR",
            "VARBINARY",
            "DATE",
            "TIME",
            "TIMESTAMP",
            "JSON",
            "UUID",
            "IPADDRESS"
        );
    }

    /**
     * 将 Trino 源类型归一化为跨库可识别的标准类型。
     */
    static String normalizeSourceType(String type) {
        if (type == null || type.isBlank()) {
            return "VARCHAR";
        }
        String upper = type.trim().toUpperCase(Locale.ROOT);
        String base = DatabaseConverter.stripTypeParameters(upper);

        // 带时区的时间类型统一降级为不带时区的标准类型，避免目标方言不识别 WITH TIME ZONE。
        if (upper.startsWith("TIMESTAMP")) {
            return "TIMESTAMP";
        }
        if (upper.startsWith("TIME")) {
            return "TIME";
        }
        if (base.startsWith("ARRAY") || base.startsWith("MAP") || base.startsWith("ROW")) {
            return "VARCHAR";
        }
        if (
            base.equals("JSON") ||
            base.equals("UUID") ||
            base.equals("IPADDRESS") ||
            base.equals("HYPERLOGLOG") ||
            base.equals("P4HYPERLOGLOG") ||
            base.equals("QDIGEST") ||
            base.equals("TDIGEST") ||
            base.equals("SETDIGEST") ||
            base.equals("GEOMETRY") ||
            base.equals("SPHERICALGEOGRAPHY") ||
            base.startsWith("INTERVAL")
        ) {
            return "VARCHAR";
        }
        if (base.equals("DECIMAL") || base.equals("NUMERIC") || base.equals("NUMBER")) {
            return upper;
        }
        if (base.equals("VARCHAR") || base.equals("CHAR") || base.equals("VARBINARY") || base.equals("BINARY")) {
            return upper;
        }
        switch (base) {
            case "BOOL":
            case "BOOLEAN":
                return "BOOLEAN";
            case "TINYINT":
                return "TINYINT";
            case "SMALLINT":
            case "INT2":
                return "SMALLINT";
            case "INT":
            case "INTEGER":
            case "INT4":
            case "MEDIUMINT":
                return "INTEGER";
            case "BIGINT":
            case "INT8":
                return "BIGINT";
            case "REAL":
            case "FLOAT4":
                return "REAL";
            case "DOUBLE":
            case "FLOAT":
            case "FLOAT8":
                return "DOUBLE";
            case "DATE":
                return "DATE";
            default:
                return "VARCHAR";
        }
    }

    /**
     * 将通用类型映射为 Trino 物理类型。
     */
    static String toTrinoType(ColumnMeta column) {
        String raw = column.getType() == null ? "" : column.getType().trim().toUpperCase(Locale.ROOT);
        String base = DatabaseConverter.stripTypeParameters(raw);
        if (base.startsWith("TIMESTAMP")) {
            return "TIMESTAMP";
        }
        if (base.startsWith("TIME")) {
            return "TIME";
        }
        switch (base) {
            case "BOOL":
            case "BOOLEAN":
                return "BOOLEAN";
            case "TINYINT":
                return "TINYINT";
            case "SMALLINT":
            case "INT2":
                return "SMALLINT";
            case "INT":
            case "INTEGER":
            case "INT4":
            case "MEDIUMINT":
                return "INTEGER";
            case "BIGINT":
            case "INT8":
                return "BIGINT";
            case "REAL":
            case "FLOAT4":
                return "REAL";
            case "DOUBLE":
            case "FLOAT":
            case "FLOAT8":
                return "DOUBLE";
            case "DECIMAL":
            case "NUMERIC":
            case "NUMBER":
                return decimalType(column);
            case "CHAR":
            case "NCHAR":
                return column.getLength() > 0 ? "CHAR(" + column.getLength() + ")" : "CHAR";
            case "VARCHAR":
            case "NVARCHAR":
            case "TEXT":
            case "STRING":
            case "CLOB":
                return "VARCHAR";
            case "VARBINARY":
            case "BINARY":
            case "BLOB":
            case "BYTEA":
                return "VARBINARY";
            case "DATE":
                return "DATE";
            case "DATETIME":
                return "TIMESTAMP";
            case "JSON":
                return "JSON";
            case "UUID":
                return "UUID";
            case "IPADDRESS":
                return "IPADDRESS";
            default:
                return "VARCHAR";
        }
    }

    private static String decimalType(ColumnMeta column) {
        if (column.getPrecision() > 0) {
            return "DECIMAL(" + column.getPrecision() + "," + Math.max(column.getScale(), 0) + ")";
        }
        return "DECIMAL";
    }

    private String qualifiedTableName(TableMeta tableMeta) {
        List<String> parts = new ArrayList<>();
        if (tableMeta.getCatalog() != null && !tableMeta.getCatalog().isBlank()) {
            parts.add(quoteIdentifier(tableMeta.getCatalog()));
        }
        if (tableMeta.getSchema() != null && !tableMeta.getSchema().isBlank()) {
            parts.add(quoteIdentifier(tableMeta.getSchema()));
        }
        parts.add(quoteIdentifier(tableMeta.getTable()));
        return String.join(".", parts);
    }

    private static ColumnMeta copy(ColumnMeta source) {
        ColumnMeta column = new ColumnMeta(source.getName(), source.getType(), source.getLength(), source.getPrecision(), source.getScale());
        column.setNullable(source.isNullable());
        column.setDefaultValue(source.getDefaultValue());
        column.setComment(source.getComment());
        column.setPrimaryKey(source.isPrimaryKey());
        column.setTypeDefinition(source.getTypeDefinition());
        return column;
    }
}
