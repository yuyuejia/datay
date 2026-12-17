package com.data.metadata.impl;

import com.data.metadata.AllDataType;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;
import com.data.metadata.util.DBUtils;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Apache IoTDB 表模型/树模型转换器的公共实现。
 *
 * <p>两种模型的物理类型基本一致（BOOLEAN、INT32、INT64、FLOAT、DOUBLE、TEXT、BLOB、
 * TIMESTAMP 等），区别在于字符串类型与 SQL 语法：表模型使用 {@code STRING} 和双引号，
 * 树模型使用 {@code TEXT} 和反引号。公共的类型归一化、参数绑定与源类型还原逻辑放在这里。
 */
abstract class AbstractIotdbConverter implements TypeConverter {

    protected static final String TYPE_TIMESTAMP = "TIMESTAMP";
    protected static final String TYPE_BOOLEAN = "BOOLEAN";
    protected static final String TYPE_INT32 = "INT32";
    protected static final String TYPE_INT64 = "INT64";
    protected static final String TYPE_FLOAT = "FLOAT";
    protected static final String TYPE_DOUBLE = "DOUBLE";
    protected static final String TYPE_STRING = "STRING";
    protected static final String TYPE_TEXT = "TEXT";
    protected static final String TYPE_BLOB = "BLOB";

    /**
     * 当前模型用于字符串的物理类型：表模型为 {@code STRING}，树模型为 {@code TEXT}。
     */
    protected abstract String textType();

    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        return toTargetColumnType(columnMeta, null);
    }

    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta, String sourceDbType) {
        if (columnMeta == null) {
            return null;
        }
        ColumnMeta target = copyColumn(columnMeta, mapTargetType(columnMeta.getType()));
        // IoTDB 没有关系型主键概念；时间列/标签列的写入语义由模型自身约束，清空源库主键标记，
        // 避免 ETL 误走按主键 UPDATE/DELETE 分支。
        target.setPrimaryKey(false);
        target.setAutoIncrement(false);
        return target;
    }

    /**
     * 把 IoTDB 物理类型还原为平台通用类型，供后续转换为关系型/分析型目标库时使用。
     */
    @Override
    public ColumnMeta normalizeSourceColumn(ColumnMeta sourceColumn, String targetDbType) {
        if (sourceColumn == null || sourceColumn.getType() == null) {
            return sourceColumn;
        }
        String canonical = switch (baseType(sourceColumn.getType())) {
            case "BOOLEAN", "BOOL" -> AllDataType.BOOLEAN.name();
            case "INT32" -> AllDataType.INT.name();
            case "INT64" -> AllDataType.BIGINT.name();
            case "FLOAT" -> AllDataType.FLOAT.name();
            case "DOUBLE" -> AllDataType.DOUBLE.name();
            case "STRING", "VARCHAR" -> AllDataType.VARCHAR.name();
            case "TEXT" -> AllDataType.TEXT.name();
            case "BLOB" -> AllDataType.BLOB.name();
            case "TIMESTAMP" -> AllDataType.TIMESTAMP.name();
            case "DATE" -> AllDataType.DATE.name();
            default -> null;
        };
        if (canonical == null || canonical.equalsIgnoreCase(baseType(sourceColumn.getType()))) {
            return sourceColumn;
        }
        return copyColumn(sourceColumn, canonical);
    }

    @Override
    public String generateUpsertSQL(TableMeta tableMeta) {
        // IoTDB 相同时间戳重复写入会更新/覆盖对应列，UPDATE 语义直接复用 INSERT。
        return generateInsertSQL(tableMeta);
    }

    @Override
    public String generateReplaceSQL(TableMeta tableMeta) {
        return generateInsertSQL(tableMeta);
    }

    @Override
    public void bindParameter(PreparedStatement statement, int index, ColumnMeta column, Object value)
        throws SQLException {
        String type = column == null ? null : column.getType();
        Object normalized;
        if (value instanceof byte[] && isCharacterType(type)) {
            normalized = new String((byte[]) value, StandardCharsets.UTF_8);
        } else {
            normalized = DBUtils.normalizeParameter(type, value);
        }

        normalized = coerceNumber(column, type, normalized);
        if (normalized == null) {
            statement.setObject(index, null);
            return;
        }
        if (isCharacterType(type) && !(normalized instanceof String) && !(normalized instanceof Character)) {
            statement.setString(index, normalized.toString());
            return;
        }
        if (isTimestampType(type) && normalized instanceof Number && !(normalized instanceof Boolean)) {
            statement.setTimestamp(index, new Timestamp(((Number) normalized).longValue()));
        } else if (normalized instanceof String) {
            statement.setString(index, (String) normalized);
        } else if (normalized instanceof Character) {
            statement.setString(index, normalized.toString());
        } else if (normalized instanceof Boolean) {
            statement.setBoolean(index, (Boolean) normalized);
        } else if (normalized instanceof Float) {
            statement.setFloat(index, (Float) normalized);
        } else if (normalized instanceof Double) {
            statement.setDouble(index, (Double) normalized);
        } else if (normalized instanceof Integer || normalized instanceof Short || normalized instanceof Byte) {
            statement.setInt(index, ((Number) normalized).intValue());
        } else if (normalized instanceof Long) {
            statement.setLong(index, (Long) normalized);
        } else if (normalized instanceof BigDecimal) {
            statement.setBigDecimal(index, (BigDecimal) normalized);
        } else if (normalized instanceof Timestamp) {
            statement.setTimestamp(index, (Timestamp) normalized);
        } else if (normalized instanceof LocalDateTime) {
            statement.setTimestamp(index, Timestamp.valueOf((LocalDateTime) normalized));
        } else if (normalized instanceof LocalDate) {
            statement.setTimestamp(index, Timestamp.valueOf(((LocalDate) normalized).atStartOfDay()));
        } else if (normalized instanceof LocalTime) {
            statement.setString(index, normalized.toString());
        } else if (normalized instanceof OffsetDateTime) {
            statement.setTimestamp(index, Timestamp.from(((OffsetDateTime) normalized).toInstant()));
        } else if (normalized instanceof byte[]) {
            statement.setBytes(index, (byte[]) normalized);
        } else {
            statement.setObject(index, normalized);
        }
    }

    /**
     * 把数值对象转换为目标列可接受的最小数值类型，避免 IoTDB 驱动对
     * BigDecimal/BigInteger 的 setObject 支持不一致。
     *
     * <p>整数列必须做精确检查：{@code BigDecimal#intValue()}/{@code longValue()} 会静默截断
     * 小数部分并发生溢出回绕，导致写入值与源值不一致。这里先判断整数性再检查目标范围，
     * 无法无损转换时抛出带列名的 SQLException，由上层在写入阶段拒绝该数据。</p>
     */
    private static Object coerceNumber(ColumnMeta column, String type, Object value) throws SQLException {
        if (!(value instanceof Number number)) {
            return value;
        }
        String base = baseType(type);
        if (TYPE_DOUBLE.equals(base) || TYPE_FLOAT.equals(base)) {
            if (number instanceof BigDecimal || number instanceof BigInteger) {
                return number.doubleValue();
            }
            return number;
        }
        if (TYPE_INT32.equals(base)) {
            return toExactInteger(column, number, Integer.MIN_VALUE, Integer.MAX_VALUE, TYPE_INT32);
        }
        if (TYPE_INT64.equals(base)) {
            return toExactInteger(column, number, Long.MIN_VALUE, Long.MAX_VALUE, TYPE_INT64);
        }
        return value;
    }

    private static Object toExactInteger(
        ColumnMeta column,
        Number value,
        long min,
        long max,
        String targetType
    ) throws SQLException {
        BigDecimal decimal = toBigDecimal(column, value, targetType);
        BigInteger integer;
        try {
            integer = decimal.toBigIntegerExact();
        } catch (ArithmeticException e) {
            throw integerConversionError(column, value, targetType, "包含小数部分");
        }
        BigInteger lower = BigInteger.valueOf(min);
        BigInteger upper = BigInteger.valueOf(max);
        if (integer.compareTo(lower) < 0 || integer.compareTo(upper) > 0) {
            throw integerConversionError(
                column,
                value,
                targetType,
                "超出范围 [" + min + ", " + max + "]"
            );
        }
        if (TYPE_INT32.equals(targetType)) {
            return integer.intValue();
        }
        return integer.longValue();
    }

    private static BigDecimal toBigDecimal(ColumnMeta column, Number value, String targetType) throws SQLException {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof BigInteger integer) {
            return new BigDecimal(integer);
        }
        if (value instanceof Double || value instanceof Float) {
            double number = value.doubleValue();
            if (!Double.isFinite(number)) {
                throw integerConversionError(column, value, targetType, "不是有限数值");
            }
            // 使用二进制精确值。Float.toString/Double.toString 返回的是可往返的最短十进制，
            // 不等于原始浮点值的精确十进制（例如 float 2^30 会显示为 1.07374182E9），
            // 直接转 BigDecimal 会把整数边界改值。
            return new BigDecimal(number);
        }
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException e) {
            throw integerConversionError(column, value, targetType, "无法解析为数值");
        }
    }

    private static SQLException integerConversionError(
        ColumnMeta column,
        Number value,
        String targetType,
        String reason
    ) {
        String columnName =
            column == null || column.getName() == null || column.getName().isBlank()
                ? "<unknown>"
                : column.getName();
        return new SQLException(
            "IoTDB 列 " + columnName + " 无法无损写入数值 " + value + " 到 " + targetType + "：" + reason
        );
    }

    @Override
    public Object normalizeSourceValue(ColumnMeta column, Object value) {
        if (value instanceof byte[] && column != null && isCharacterType(column.getType())) {
            return new String((byte[]) value, StandardCharsets.UTF_8);
        }
        return value;
    }

    @Override
    public List<String> getSupportedTypes() {
        Set<String> types = new LinkedHashSet<>();
        types.add(TYPE_TIMESTAMP);
        types.add(TYPE_BOOLEAN);
        types.add(TYPE_INT32);
        types.add(TYPE_INT64);
        types.add(TYPE_FLOAT);
        types.add(TYPE_DOUBLE);
        types.add(textType());
        types.add(TYPE_TEXT);
        types.add(TYPE_BLOB);
        return new ArrayList<>(types);
    }

    /**
     * 按目标模型映射物理类型。
     */
    protected String mapTargetType(String sourceType) {
        String base = baseType(sourceType);
        switch (base) {
            case "BOOLEAN":
            case "BOOL":
            case "BIT":
                return TYPE_BOOLEAN;
            case "INT32":
            case "INT":
            case "INTEGER":
            case "TINYINT":
            case "SMALLINT":
            case "MEDIUMINT":
            case "YEAR":
                return TYPE_INT32;
            case "INT64":
            case "BIGINT":
            case "LARGEINT":
            case "LONG":
                return TYPE_INT64;
            case "FLOAT":
            case "FLOAT4":
            case "BINARY_FLOAT":
                return TYPE_FLOAT;
            case "DOUBLE":
            case "FLOAT8":
            case "BINARY_DOUBLE":
            case "DECIMAL":
            case "NUMERIC":
            case "NUMBER":
            case "MONEY":
                return TYPE_DOUBLE;
            case "STRING":
            case "CHAR":
            case "BPCHAR":
            case "NCHAR":
            case "VARCHAR":
            case "VARCHAR2":
            case "NVARCHAR":
            case "NVARCHAR2":
            case "UUID":
            case "ROWID":
            case "UROWID":
            case "JSON":
            case "XML":
            case "SET":
            case "ENUM":
                return textType();
            case "CLOB":
            case "NCLOB":
            case "TINYTEXT":
            case "TEXT":
            case "MEDIUMTEXT":
            case "LONGTEXT":
                return TYPE_TEXT;
            case "BINARY":
            case "VARBINARY":
            case "BYTEA":
            case "RAW":
            case "VARBIT":
            case "BLOB":
            case "TINYBLOB":
            case "MEDIUMBLOB":
            case "LONGBLOB":
                return TYPE_BLOB;
            case "DATE":
            case "DATETIME":
            case "TIMESTAMP":
                return TYPE_TIMESTAMP;
            case "TIME":
            case "TIME WITH TIME ZONE":
                return textType();
            default:
                break;
        }
        if (base.startsWith("TIMESTAMP") || base.startsWith("DATETIME") || base.startsWith("DATE")) {
            return TYPE_TIMESTAMP;
        }
        if (
            base.startsWith("DECIMAL") ||
            base.startsWith("NUMERIC") ||
            base.startsWith("NUMBER")
        ) {
            return TYPE_DOUBLE;
        }
        if (base.startsWith("INT")) {
            return TYPE_INT32;
        }
        if (
            base.contains("CHAR") ||
            base.contains("TEXT") ||
            base.contains("CLOB") ||
            base.startsWith("JSON") ||
            base.startsWith("ENUM") ||
            base.startsWith("SET")
        ) {
            return textType();
        }
        if (base.contains("BINARY") || base.contains("BLOB") || base.startsWith("RAW")) {
            return TYPE_BLOB;
        }
        return textType();
    }

    protected static String baseType(String type) {
        if (type == null) {
            return "";
        }
        return DatabaseConverter.stripTypeParameters(type.trim().toUpperCase(Locale.ROOT)).trim();
    }

    protected static boolean isTimestampType(String type) {
        String base = baseType(type);
        return (
            TYPE_TIMESTAMP.equals(base) ||
            "DATETIME".equals(base) ||
            "DATE".equals(base) ||
            base.startsWith("TIMESTAMP") ||
            base.startsWith("DATETIME")
        );
    }

    protected static boolean isCharacterType(String type) {
        String base = baseType(type);
        return (
            TYPE_STRING.equals(base) ||
            TYPE_TEXT.equals(base) ||
            base.contains("CHAR") ||
            base.contains("TEXT") ||
            base.contains("CLOB") ||
            base.startsWith("JSON")
        );
    }

    protected static ColumnMeta copyColumn(ColumnMeta source, String type) {
        ColumnMeta column = new ColumnMeta(source.getName(), type);
        column.setLength(source.getLength());
        column.setPrecision(source.getPrecision());
        column.setScale(source.getScale());
        column.setNullable(source.isNullable());
        column.setDefaultValue(source.getDefaultValue());
        column.setComment(source.getComment());
        column.setDefaultDefinition(source.getDefaultDefinition());
        column.setExtra(source.getExtra());
        column.setTypeDefinition(source.getTypeDefinition());
        return column;
    }

    /**
     * 找到用于时间列的列：表模型以显式/自动的 TIMESTAMP 列为时间列，树模型以目标表元数据中的
     * 时间列为准。
     */
    protected static ColumnMeta findTimestampColumn(TableMeta table) {
        if (table == null || table.columns() == null) {
            return null;
        }
        for (ColumnMeta column : table.columns()) {
            if (isTimestampType(column.getType())) {
                return column;
            }
        }
        return null;
    }
}
