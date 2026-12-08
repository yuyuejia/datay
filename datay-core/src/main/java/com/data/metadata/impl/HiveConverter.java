package com.data.metadata.impl;

import com.alibaba.fastjson2.JSON;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Apache Hive 方言转换器。
 *
 * <p>Hive 的标识符使用反引号，database 即 schema。类型体系与通用 JDBC 差异较大：
 * {@code ARRAY/MAP/STRUCT/UNIONTYPE/INTERVAL} 等复杂类型在跨库写入时统一降级为
 * {@code VARCHAR/STRING}；{@code TIME} 类型 Hive 不支持，降级为 {@code STRING}；
 * {@code BINARY} 由于 Hive JDBC 不支持 {@code setBytes}，自动建表时降级为
 * {@code STRING}，写入时按 Base64 字符串保存。
 *
 * <p>Hive 原生不支持通用 UPSERT/REPLACE/行级 DELETE（仅 ACID 事务表支持），
 * 因此这些写入模式明确抛出异常，而不是生成不可执行的 SQL。
 */
public class HiveConverter implements TypeConverter {

    private static final DateTimeFormatter HIVE_TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        if (columnMeta == null) {
            return null;
        }
        ColumnMeta column = copy(columnMeta);
        column.setType(toHiveType(columnMeta));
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
        return quoteIdentifier(lowerCase(column.getName())) + " " + toHiveType(column) + columnComment(column);
    }

    @Override
    public String generateColumnDDL(TableMeta table, ColumnMeta column) {
        // Hive metastore 会把 database/table/column 名称折叠为小写，自动建表后
        // StreamJdbcOutput 会回读真实元数据，因此这里统一按小写生成，避免回读后 DML 不一致。
        return generateColumnDDL(column);
    }

    @Override
    public String generateTableDDL(TableMeta tableMeta) {
        StringBuilder ddl = new StringBuilder("CREATE TABLE ")
            .append(qualifiedTableName(tableMeta))
            .append(" (\n");
        List<String> columns = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            columns.add("  " + generateColumnDDL(tableMeta, column));
        }
        ddl.append(String.join(",\n", columns)).append("\n)");
        if (tableMeta.getComment() != null && !tableMeta.getComment().isBlank()) {
            ddl.append(" COMMENT '").append(escapeLiteral(tableMeta.getComment())).append("'");
        }
        // Hive 默认 TextFile，显式使用 Parquet 便于后续查询与压缩。
        ddl.append(" STORED AS PARQUET");
        return ddl.toString();
    }

    @Override
    public String generateInsertSQL(TableMeta tableMeta) {
        // Hive 的 INSERT ... VALUES 不支持普通字段列表，参数按目标表字段顺序绑定全部字段。
        String placeholders = String.join(", ", java.util.Collections.nCopies(tableMeta.columns().size(), "?"));
        return String.format("INSERT INTO %s VALUES (%s)", qualifiedTableName(tableMeta), placeholders);
    }

    @Override
    public String generateUpsertSQL(TableMeta tableMeta) {
        throw new UnsupportedOperationException(
            "Hive 数据源暂不支持 UPSERT 写入：Hive 原生不支持 ON CONFLICT，仅 ACID 事务表支持行级更新。请改用 INSERT/APPEND/OVERWRITE 或 SqlSink。"
        );
    }

    @Override
    public String generateDeleteSQL(TableMeta tableMeta) {
        throw new UnsupportedOperationException(
            "Hive 数据源暂不支持 DELETE 写入：Hive 原生不支持行级 DELETE，仅 ACID 事务表支持。请改用 INSERT/APPEND/OVERWRITE 或 SqlSink。"
        );
    }

    @Override
    public String generateReplaceSQL(TableMeta tableMeta) {
        throw new UnsupportedOperationException(
            "Hive 数据源暂不支持 REPLACE 写入：Hive 原生不支持 REPLACE，请改用 INSERT/APPEND/OVERWRITE 或 SqlSink。"
        );
    }

    @Override
    public String quoteIdentifier(String identifier) {
        return "`" + (identifier == null ? "" : identifier.replace("`", "``")) + "`";
    }

    @Override
    public void bindParameter(PreparedStatement statement, int index, ColumnMeta column, Object value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.NULL);
            return;
        }
        // HivePreparedStatement 只支持有限的 setXxx；优先使用精确类型，避免 setObject
        // 对 LocalDateTime/复杂对象直接抛 "Can't infer the SQL type"。
        if (value instanceof Boolean booleanValue) {
            statement.setBoolean(index, booleanValue);
            return;
        }
        if (value instanceof Byte byteValue) {
            statement.setByte(index, byteValue);
            return;
        }
        if (value instanceof Short shortValue) {
            statement.setShort(index, shortValue);
            return;
        }
        if (value instanceof Integer intValue) {
            statement.setInt(index, intValue);
            return;
        }
        if (value instanceof Long longValue) {
            statement.setLong(index, longValue);
            return;
        }
        if (value instanceof Float floatValue) {
            statement.setFloat(index, floatValue);
            return;
        }
        if (value instanceof Double doubleValue) {
            statement.setDouble(index, doubleValue);
            return;
        }
        if (value instanceof BigDecimal decimalValue) {
            statement.setBigDecimal(index, decimalValue);
            return;
        }
        if (value instanceof BigInteger integerValue) {
            statement.setString(index, integerValue.toString());
            return;
        }
        if (value instanceof Timestamp timestamp) {
            statement.setTimestamp(index, timestamp);
            return;
        }
        if (value instanceof java.sql.Date date) {
            statement.setDate(index, date);
            return;
        }
        if (value instanceof java.sql.Time time) {
            statement.setString(index, time.toLocalTime().format(HIVE_TIME_FORMATTER));
            return;
        }
        if (value instanceof LocalDateTime dateTime) {
            statement.setTimestamp(index, Timestamp.valueOf(dateTime));
            return;
        }
        if (value instanceof LocalDate date) {
            statement.setDate(index, java.sql.Date.valueOf(date));
            return;
        }
        if (value instanceof LocalTime time) {
            statement.setString(index, time.format(HIVE_TIME_FORMATTER));
            return;
        }
        if (value instanceof OffsetDateTime dateTime) {
            statement.setTimestamp(index, Timestamp.from(dateTime.toInstant()));
            return;
        }
        if (value instanceof ZonedDateTime dateTime) {
            statement.setTimestamp(index, Timestamp.from(dateTime.toInstant()));
            return;
        }
        if (value instanceof Instant instant) {
            statement.setTimestamp(index, Timestamp.from(instant));
            return;
        }
        if (value instanceof java.util.Date date) {
            statement.setTimestamp(index, new Timestamp(date.getTime()));
            return;
        }
        if (value instanceof byte[] bytes) {
            // HivePreparedStatement.setBytes 直接抛 SQLFeatureNotSupportedException；
            // 自动建表已将二进制列降级为 STRING，这里按 Base64 保存。
            String type = column == null ? "" : column.getType();
            if (!isStringType(type)) {
                throw new SQLException(
                    "Hive JDBC 不支持 BINARY 参数绑定，目标列类型为 " + type + "；请将目标列改为 STRING 或使用 SqlSink。"
                );
            }
            statement.setString(index, Base64.getEncoder().encodeToString(bytes));
            return;
        }
        if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
            statement.setString(index, JSON.toJSONString(value));
            return;
        }
        statement.setString(index, value.toString());
    }

    @Override
    public List<String> getSupportedTypes() {
        return List.of(
            "BOOLEAN",
            "TINYINT",
            "SMALLINT",
            "INT",
            "BIGINT",
            "FLOAT",
            "DOUBLE",
            "DECIMAL",
            "STRING",
            "VARCHAR",
            "CHAR",
            "BINARY",
            "DATE",
            "TIMESTAMP",
            "ARRAY",
            "MAP",
            "STRUCT",
            "UNIONTYPE",
            "INTERVAL"
        );
    }

    /**
     * 将 Hive 源类型归一化为跨库可识别的标准类型。
     */
    static String normalizeSourceType(String type) {
        if (type == null || type.isBlank()) {
            return "VARCHAR";
        }
        String upper = type.trim().toUpperCase(Locale.ROOT);
        String base = DatabaseConverter.stripTypeParameters(upper);

        if (upper.startsWith("TIMESTAMP")) {
            return "TIMESTAMP";
        }
        if (
            base.startsWith("ARRAY") ||
            base.startsWith("MAP") ||
            base.startsWith("STRUCT") ||
            base.startsWith("UNIONTYPE") ||
            base.startsWith("INTERVAL")
        ) {
            return "VARCHAR";
        }
        if (
            base.equals("STRING") ||
            base.equals("TEXT") ||
            base.equals("JSON") ||
            base.equals("XML") ||
            base.equals("UUID") ||
            base.equals("ENUM") ||
            base.equals("SET")
        ) {
            return "VARCHAR";
        }
        if (base.equals("BINARY")) {
            return "BLOB";
        }
        if (base.equals("DECIMAL") || base.equals("NUMERIC") || base.equals("NUMBER")) {
            return upper;
        }
        if (base.equals("VARCHAR") || base.equals("CHAR")) {
            return upper;
        }
        return switch (base) {
            case "BOOL", "BOOLEAN" -> "BOOLEAN";
            case "TINYINT" -> "TINYINT";
            case "SMALLINT", "INT2" -> "SMALLINT";
            case "INT", "INTEGER", "INT4", "MEDIUMINT" -> "INTEGER";
            case "BIGINT", "INT8", "LONG" -> "BIGINT";
            case "FLOAT", "REAL", "FLOAT4" -> "FLOAT";
            case "DOUBLE", "FLOAT8" -> "DOUBLE";
            case "DATE" -> "DATE";
            case "TIME" -> "TIME";
            default -> "VARCHAR";
        };
    }

    /**
     * 将通用类型映射为 Hive 物理类型。
     */
    static String toHiveType(ColumnMeta column) {
        String raw = column.getType() == null ? "" : column.getType().trim().toUpperCase(Locale.ROOT);
        String base = DatabaseConverter.stripTypeParameters(raw);
        if (
            raw.startsWith("ARRAY") ||
            raw.startsWith("MAP") ||
            raw.startsWith("STRUCT") ||
            raw.startsWith("UNIONTYPE") ||
            raw.startsWith("INTERVAL") ||
            base.startsWith("ARRAY") ||
            base.startsWith("MAP") ||
            base.startsWith("STRUCT") ||
            base.startsWith("UNIONTYPE") ||
            base.startsWith("INTERVAL")
        ) {
            return "STRING";
        }
        if (base.startsWith("TIMESTAMP")) {
            return "TIMESTAMP";
        }
        if (base.startsWith("TIME")) {
            // Hive 没有 TIME 类型
            return "STRING";
        }
        return switch (base) {
            case "BOOL", "BOOLEAN" -> "BOOLEAN";
            case "TINYINT" -> "TINYINT";
            case "SMALLINT" -> "SMALLINT";
            case "INT", "INTEGER", "INT4", "MEDIUMINT" -> "INT";
            case "BIGINT", "INT8", "LONG", "LARGEINT" -> "BIGINT";
            case "FLOAT", "REAL", "FLOAT4" -> "FLOAT";
            case "DOUBLE", "FLOAT8" -> "DOUBLE";
            case "DECIMAL", "NUMERIC", "NUMBER", "MONEY", "SMALLMONEY" -> decimalType(column);
            case "DATE", "YEAR" -> "DATE";
            case "DATETIME", "TIMESTAMP_6" -> "TIMESTAMP";
            // Hive JDBC 不支持 BINARY 参数绑定，自动建表统一降级为 STRING。
            case "BINARY", "VARBINARY", "BLOB", "BYTEA", "RAW", "BIT", "VARBIT" -> "STRING";
            case "CHAR", "NCHAR", "VARCHAR", "NVARCHAR", "TEXT", "STRING", "CLOB", "NCLOB",
                 "JSON", "XML", "ENUM", "SET", "UUID", "INTERVAL" -> "STRING";
            default -> "STRING";
        };
    }

    private static String decimalType(ColumnMeta column) {
        int precision = column.getPrecision();
        int scale = Math.max(column.getScale(), 0);
        if (precision <= 0) {
            precision = 38;
        }
        precision = Math.min(precision, 38);
        if (scale > precision) {
            scale = precision;
        }
        return "DECIMAL(" + precision + "," + scale + ")";
    }

    private String qualifiedTableName(TableMeta tableMeta) {
        List<String> parts = new ArrayList<>();
        if (tableMeta.getSchema() != null && !tableMeta.getSchema().isBlank()) {
            parts.add(quoteIdentifier(lowerCase(tableMeta.getSchema())));
        }
        parts.add(quoteIdentifier(lowerCase(tableMeta.getTable())));
        return String.join(".", parts);
    }

    private static String columnComment(ColumnMeta column) {
        if (column.getComment() == null || column.getComment().isBlank()) {
            return "";
        }
        return " COMMENT '" + escapeLiteral(column.getComment()) + "'";
    }

    private static String escapeLiteral(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    private static String lowerCase(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static boolean isStringType(String type) {
        if (type == null || type.isBlank()) {
            return true;
        }
        String base = DatabaseConverter.stripTypeParameters(type.trim().toUpperCase(Locale.ROOT));
        return switch (base) {
            case "STRING", "TEXT", "VARCHAR", "CHAR", "CLOB", "NCLOB", "JSON", "XML", "UUID" -> true;
            default -> false;
        };
    }

    private static ColumnMeta copy(ColumnMeta source) {
        ColumnMeta column = new ColumnMeta(
            source.getName(),
            source.getType(),
            source.getLength(),
            source.getPrecision(),
            source.getScale()
        );
        column.setNullable(source.isNullable());
        column.setDefaultValue(source.getDefaultValue());
        column.setComment(source.getComment());
        column.setPrimaryKey(source.isPrimaryKey());
        column.setTypeDefinition(source.getTypeDefinition());
        return column;
    }
}
