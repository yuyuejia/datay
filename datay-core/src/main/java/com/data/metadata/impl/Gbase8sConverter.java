package com.data.metadata.impl;

import com.data.metadata.AllDataType;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;
import com.data.metadata.util.DBUtils;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * GBase 8s 类型转换与 DDL / DML 生成器。
 *
 * <p>GBase 8s 基于 Informix 技术栈，标识符为大小写不敏感并默认折叠为小写；双引号标识符
 * 需要连接参数 {@code DELIMIDENT=y} 才能生效。字符串使用 {@code VARCHAR}（最长 255 字节）
 * 或 {@code LVARCHAR}（最长 32739 字节），更长的内容使用 {@code TEXT}；二进制使用
 * {@code BYTE}（无需额外 sbspace，开箱即用；如目标库已配置 sbspace 也可手工使用 BLOB）；
 * 时间使用 {@code DATETIME YEAR TO FRACTION(5)}。</p>
 *
 * <p>行数限制只支持 {@code SELECT FIRST n}，不支持 {@code LIMIT}；UPSERT 使用
 * {@code MERGE INTO ... USING (SELECT ? AS col ... FROM systables WHERE tabid = 1)}。
 * GBase 8s 的 MERGE 不支持 TEXT/BYTE/BLOB 参数，此类表由写入层退化为逐行
 * {@code UPDATE} + 缺失时 {@code INSERT}。</p>
 */
public class Gbase8sConverter implements TypeConverter {

    /** GBase 8s VARCHAR 上限（字节）。 */
    private static final int VARCHAR_MAX_BYTES = 255;

    /** GBase 8s LVARCHAR 上限（字节）。 */
    private static final int LVARCHAR_MAX_BYTES = 32739;

    /** DATETIME 精度：保留到小数秒第 5 位。 */
    private static final String DATETIME_DDL = "DATETIME YEAR TO FRACTION(5)";

    /** TIME 语义使用 DATETIME HOUR TO FRACTION，避免丢失小数秒。 */
    private static final String TIME_DDL = "DATETIME HOUR TO FRACTION(5)";

    enum Gbase8sType {
        SMALLINT,
        INTEGER,
        BIGINT,
        DECIMAL,
        SMALLFLOAT,
        FLOAT,
        CHAR,
        VARCHAR,
        LVARCHAR,
        TEXT,
        BYTE,
        BLOB,
        DATE,
        DATETIME,
        TIME,
        BOOLEAN,
    }

    public static HashMap<String, String> commonDataType2ColumnType = new HashMap<>();

    static {
        DatabaseConverter.register(DBType.GBASE8S.name(), new Gbase8sConverter());

        // 数值类型：GBase 8s 无 TINYINT / MEDIUMINT，向最近的整型收敛
        commonDataType2ColumnType.put(AllDataType.TINYINT.name(), Gbase8sType.SMALLINT.name());
        commonDataType2ColumnType.put(AllDataType.SMALLINT.name(), Gbase8sType.SMALLINT.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMINT.name(), Gbase8sType.INTEGER.name());
        commonDataType2ColumnType.put(AllDataType.INT.name(), Gbase8sType.INTEGER.name());
        commonDataType2ColumnType.put(AllDataType.INTEGER.name(), Gbase8sType.INTEGER.name());
        commonDataType2ColumnType.put(AllDataType.BIGINT.name(), Gbase8sType.BIGINT.name());
        // LARGEINT / 无符号 BIGINT 超出 BIGINT 范围时使用 DECIMAL
        commonDataType2ColumnType.put(AllDataType.LARGEINT.name(), Gbase8sType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT.name(), Gbase8sType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT4.name(), Gbase8sType.SMALLFLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT8.name(), Gbase8sType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.DOUBLE.name(), Gbase8sType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.BINARY_FLOAT.name(), Gbase8sType.SMALLFLOAT.name());
        commonDataType2ColumnType.put(AllDataType.BINARY_DOUBLE.name(), Gbase8sType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.DECIMAL.name(), Gbase8sType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.NUMERIC.name(), Gbase8sType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.NUMBER.name(), Gbase8sType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.MONEY.name(), Gbase8sType.DECIMAL.name());

        // 字符类型
        commonDataType2ColumnType.put(AllDataType.STRING.name(), Gbase8sType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.CHAR.name(), Gbase8sType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.BPCHAR.name(), Gbase8sType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.NCHAR.name(), Gbase8sType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR.name(), Gbase8sType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR2.name(), Gbase8sType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR.name(), Gbase8sType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR2.name(), Gbase8sType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.TEXT.name(), Gbase8sType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.TINYTEXT.name(), Gbase8sType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMTEXT.name(), Gbase8sType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.LONGTEXT.name(), Gbase8sType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.LONG.name(), Gbase8sType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.CLOB.name(), Gbase8sType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.NCLOB.name(), Gbase8sType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.XML.name(), Gbase8sType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.JSON.name(), Gbase8sType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.UUID.name(), Gbase8sType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.ENUM.name(), Gbase8sType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.SET.name(), Gbase8sType.VARCHAR.name());

        // 二进制类型：默认使用 BYTE（简单大对象），无需预先创建 sbspace；
        // BLOB（智能大对象）需要目标库存在可用 sbspace，否则驱动写入会失败。
        commonDataType2ColumnType.put(AllDataType.BINARY.name(), Gbase8sType.BYTE.name());
        commonDataType2ColumnType.put(AllDataType.VARBINARY.name(), Gbase8sType.BYTE.name());
        commonDataType2ColumnType.put(AllDataType.BYTEA.name(), Gbase8sType.BYTE.name());
        commonDataType2ColumnType.put(AllDataType.RAW.name(), Gbase8sType.BYTE.name());
        commonDataType2ColumnType.put(AllDataType.BLOB.name(), Gbase8sType.BYTE.name());
        commonDataType2ColumnType.put(AllDataType.TINYBLOB.name(), Gbase8sType.BYTE.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMBLOB.name(), Gbase8sType.BYTE.name());
        commonDataType2ColumnType.put(AllDataType.LONGBLOB.name(), Gbase8sType.BYTE.name());

        // 时间类型
        commonDataType2ColumnType.put(AllDataType.DATE.name(), Gbase8sType.DATE.name());
        commonDataType2ColumnType.put(AllDataType.DATETIME.name(), Gbase8sType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIME.name(), Gbase8sType.TIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP.name(), Gbase8sType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_6.getName(), Gbase8sType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMPTZ.name(), Gbase8sType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_TIME_ZONE.name(), Gbase8sType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_LOCAL_TIME_ZONE.name(), Gbase8sType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIME_WITH_TIME_ZONE.name(), Gbase8sType.TIME.name());
        commonDataType2ColumnType.put(AllDataType.YEAR.name(), Gbase8sType.INTEGER.name());

        // 布尔与位
        commonDataType2ColumnType.put(AllDataType.BOOLEAN.name(), Gbase8sType.BOOLEAN.name());
        commonDataType2ColumnType.put(AllDataType.BOOL.name(), Gbase8sType.BOOLEAN.name());
        commonDataType2ColumnType.put(AllDataType.BIT.name(), Gbase8sType.INTEGER.name());
        commonDataType2ColumnType.put(AllDataType.VARBIT.name(), Gbase8sType.INTEGER.name());

        // 间隔统一降级为字符串，避免不同小版本对 INTERVAL 限定符支持差异
        for (AllDataType type : AllDataType.values()) {
            if (type.name().startsWith("INTERVAL")) {
                commonDataType2ColumnType.put(type.name(), Gbase8sType.VARCHAR.name());
            }
        }
    }

    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        String upperType = columnMeta.getType() == null ? "" : columnMeta.getType().toUpperCase(Locale.ROOT).trim();
        boolean unsigned = upperType.endsWith(" UNSIGNED");
        String normalizedType = unsigned
            ? upperType.substring(0, upperType.length() - " UNSIGNED".length()).trim()
            : upperType;
        String baseType = DatabaseConverter.stripTypeParameters(normalizedType).toUpperCase(Locale.ROOT);
        String type = commonDataType2ColumnType.get(baseType);
        // GBase 8s 自身类型别名（源库为 GBase 8s 或用户手工填写时）
        if (type == null) {
            switch (baseType) {
                case "BYTE":
                    type = Gbase8sType.BYTE.name();
                    break;
                case "LVARCHAR":
                    type = Gbase8sType.LVARCHAR.name();
                    break;
                case "SERIAL":
                    type = Gbase8sType.INTEGER.name();
                    break;
                case "SERIAL8":
                case "BIGSERIAL":
                case "INT8":
                    type = Gbase8sType.BIGINT.name();
                    break;
                case "SMALLFLOAT":
                case "REAL":
                    type = Gbase8sType.FLOAT.name();
                    break;
                default:
                    if (baseType.startsWith("DATETIME") || baseType.startsWith("TIMESTAMP")) {
                        type = baseType.contains("YEAR") || baseType.contains("DAY") || baseType.startsWith("TIMESTAMP")
                            ? Gbase8sType.DATETIME.name()
                            : Gbase8sType.TIME.name();
                    }
                    break;
            }
        }

        int precision = columnMeta.getPrecision();
        int scale = columnMeta.getScale();
        int length = columnMeta.getLength();

        if (type == null) {
            if (baseType.startsWith("INTERVAL")) {
                type = Gbase8sType.VARCHAR.name();
                length = 100;
            } else if (baseType.startsWith("DECIMAL") || baseType.startsWith("NUMERIC")) {
                type = Gbase8sType.DECIMAL.name();
            } else if (baseType.startsWith("INT")) {
                type = Gbase8sType.BIGINT.name();
            } else {
                type = Gbase8sType.VARCHAR.name();
            }
        }

        // BIT(n) 没有独立类型，按位宽映射到能容纳全部位的整型 / DECIMAL
        if (("BIT".equals(baseType) || "VARBIT".equals(baseType)) && !unsigned) {
            int width = columnMeta.getLength();
            if (width <= 1) {
                type = Gbase8sType.BOOLEAN.name();
            } else if (width <= 15) {
                type = Gbase8sType.SMALLINT.name();
            } else if (width <= 31) {
                type = Gbase8sType.INTEGER.name();
            } else if (width <= 64) {
                type = Gbase8sType.BIGINT.name();
            } else {
                type = Gbase8sType.DECIMAL.name();
                precision = 20;
                scale = 0;
            }
        }

        // MySQL 无符号整数向上拓宽，避免超出目标整型取值范围
        if (unsigned) {
            switch (baseType) {
                case "TINYINT":
                    type = Gbase8sType.SMALLINT.name();
                    break;
                case "SMALLINT":
                case "MEDIUMINT":
                    type = Gbase8sType.INTEGER.name();
                    break;
                case "INT":
                case "INTEGER":
                    type = Gbase8sType.BIGINT.name();
                    break;
                case "BIGINT":
                case "LARGEINT":
                    type = Gbase8sType.DECIMAL.name();
                    precision = Math.max(precision, 20);
                    scale = 0;
                    break;
                default:
                    break;
            }
        }

        if ("LARGEINT".equals(baseType) && !unsigned) {
            // LARGEINT 超出 BIGINT 范围，使用 20 位整数 DECIMAL
            type = Gbase8sType.DECIMAL.name();
            precision = Math.max(precision, 20);
            scale = 0;
        }

        if ("DECIMAL".equals(baseType) || "NUMERIC".equals(baseType) || "NUMBER".equals(baseType)) {
            int[] parsed = DatabaseConverter.parseTypePrecisionScale(upperType);
            if (parsed != null) {
                if (precision <= 0) {
                    precision = parsed[0];
                }
                if (scale <= 0) {
                    scale = parsed[1];
                }
            }
        }

        ColumnMeta column = new ColumnMeta(columnMeta.getName(), type, length, precision, scale);
        column.setNullable(columnMeta.isNullable());
        column.setDefaultValue(columnMeta.getDefaultValue());
        column.setComment(columnMeta.getComment());
        column.setPrimaryKey(columnMeta.isPrimaryKey());
        column.setTypeDefinition(columnMeta.getTypeDefinition());
        column.setAutoIncrement(columnMeta.isAutoIncrement());

        normalizeCharacterLength(column);
        if (
            (Gbase8sType.TEXT.name().equals(column.getType()) || Gbase8sType.BYTE.name().equals(column.getType())) &&
            column.isPrimaryKey()
        ) {
            // GBase 8s 不允许 TEXT/BYTE/BLOB 参与主键，主键字符列使用可索引的 LVARCHAR
            column.setType(Gbase8sType.LVARCHAR.name());
            column.setLength(LVARCHAR_MAX_BYTES);
        }
        if (Gbase8sType.DECIMAL.name().equals(column.getType())) {
            if (column.getPrecision() > 32) {
                column.setPrecision(32);
            }
            if (column.getScale() > column.getPrecision()) {
                column.setScale(column.getPrecision());
            }
        }
        if (Gbase8sType.DECIMAL.name().equals(column.getType()) && column.getPrecision() <= 0 && column.getScale() <= 0
            && !isBitDerived(baseType)) {
            // DECIMAL 不带参数时默认 (16,2)，与 Informix / GBase 8s 的默认行为保持一致
            column.setPrecision(16);
            column.setScale(2);
        }
        return column;
    }

    private static boolean isBitDerived(String baseType) {
        return "BIT".equals(baseType) || "VARBIT".equals(baseType);
    }

    /**
     * 根据 GBase 8s 的字符串上限选择 VARCHAR / LVARCHAR / TEXT。
     */
    private void normalizeCharacterLength(ColumnMeta column) {
        if (Gbase8sType.CHAR.name().equals(column.getType())) {
            if (column.getLength() <= 0) {
                column.setLength(1);
            }
            if (column.getLength() > VARCHAR_MAX_BYTES) {
                column.setType(Gbase8sType.VARCHAR.name());
            } else {
                return;
            }
        }
        if (!Gbase8sType.VARCHAR.name().equals(column.getType())) {
            return;
        }
        int length = column.getLength();
        if (length <= 0 && column.getPrecision() > 0) {
            length = column.getPrecision();
        }
        if (length <= 0) {
            // 无长度上限：主键列必须使用可索引的 LVARCHAR，其余列使用 TEXT
            if (column.isPrimaryKey()) {
                column.setType(Gbase8sType.LVARCHAR.name());
                column.setLength(LVARCHAR_MAX_BYTES);
            } else {
                column.setType(Gbase8sType.TEXT.name());
                column.setLength(0);
            }
            return;
        }
        if (length <= VARCHAR_MAX_BYTES) {
            column.setLength(length);
            return;
        }
        if (length <= LVARCHAR_MAX_BYTES) {
            column.setType(Gbase8sType.LVARCHAR.name());
            column.setLength(length);
            return;
        }
        // 超过 LVARCHAR 上限：主键列受索引能力限制截断到上限，其余列使用 TEXT 避免长文本被截断
        if (column.isPrimaryKey()) {
            column.setType(Gbase8sType.LVARCHAR.name());
            column.setLength(LVARCHAR_MAX_BYTES);
        } else {
            column.setType(Gbase8sType.TEXT.name());
            column.setLength(0);
        }
    }

    /**
     * 复制并归一化源列类型，避免修改调用方共享的元数据对象。
     */
    @Override
    public ColumnMeta normalizeSourceColumn(ColumnMeta sourceColumn, String targetDbType) {
        if (sourceColumn == null || sourceColumn.getType() == null) {
            return sourceColumn;
        }
        String upper = sourceColumn.getType().toUpperCase(Locale.ROOT).trim();
        String base = DatabaseConverter.stripTypeParameters(upper);
        String normalized;
        if ("SERIAL".equals(base)) {
            normalized = Gbase8sType.INTEGER.name();
        } else if ("SERIAL8".equals(base) || "BIGSERIAL".equals(base) || "INT8".equals(base)) {
            normalized = Gbase8sType.BIGINT.name();
        } else if ("SMALLFLOAT".equals(base) || "REAL".equals(base)) {
            normalized = Gbase8sType.FLOAT.name();
        } else if ("LVARCHAR".equals(base)) {
            normalized = Gbase8sType.VARCHAR.name();
        } else if ("BYTE".equals(base) || "BLOB".equals(base)) {
            // 归一化为通用大对象类型，便于跨库同步：GBase 目标会再映射为 BYTE，
            // Oracle/MySQL/PostgreSQL/DuckDB 目标则映射为 BLOB/BYTEA。
            normalized = Gbase8sType.BLOB.name();
        } else if ("NCHAR".equals(base)) {
            normalized = Gbase8sType.CHAR.name();
        } else if ("NVARCHAR".equals(base)) {
            normalized = Gbase8sType.VARCHAR.name();
        } else if ("CLOB".equals(base) || "NCLOB".equals(base)) {
            normalized = Gbase8sType.TEXT.name();
        } else if (base.startsWith("DATETIME") || base.startsWith("TIMESTAMP")) {
            normalized = base.contains("YEAR") || base.contains("DAY") || base.startsWith("TIMESTAMP")
                ? Gbase8sType.DATETIME.name()
                : Gbase8sType.TIME.name();
        } else if (base.startsWith("INTERVAL")) {
            normalized = Gbase8sType.VARCHAR.name();
        } else {
            normalized = sourceColumn.getType();
        }

        if (normalized.equals(sourceColumn.getType())) {
            return sourceColumn;
        }
        ColumnMeta target = new ColumnMeta(
            sourceColumn.getName(),
            normalized,
            sourceColumn.getLength(),
            sourceColumn.getPrecision(),
            sourceColumn.getScale()
        );
        target.setNullable(sourceColumn.isNullable());
        target.setDefaultValue(sourceColumn.getDefaultValue());
        target.setComment(sourceColumn.getComment());
        target.setPrimaryKey(sourceColumn.isPrimaryKey());
        target.setTypeDefinition(sourceColumn.getTypeDefinition());
        target.setAutoIncrement(sourceColumn.isAutoIncrement());
        return target;
    }

    @Override
    public String generateTableDDL(TableMeta table) {
        boolean quoted = table.isQuoteIdentifiers();
        String tableName = quoted ? quoteIdentifier(table.getTable()) : table.getTable().toLowerCase(Locale.ROOT);
        StringBuilder ddl = new StringBuilder("CREATE TABLE ");
        if (table.getSchema() != null && !table.getSchema().isBlank()) {
            ddl
                .append(quoted ? quoteIdentifier(table.getSchema()) : table.getSchema().toLowerCase(Locale.ROOT))
                .append('.');
        }
        ddl.append(tableName).append(" (\n");

        List<String> columns = new ArrayList<>();
        List<String> primaryKeys = new ArrayList<>();
        for (ColumnMeta col : table.columns()) {
            columns.add("  " + generateColumnDDL(table, col));
            if (col.isPrimaryKey()) {
                primaryKeys.add(columnName(table, col));
            }
        }
        if (!primaryKeys.isEmpty()) {
            String constraintName = quoted
                ? quoteIdentifier("pk_" + table.getTable())
                : "pk_" + table.getTable().toLowerCase(Locale.ROOT);
            // GBase 8s 的命名主键约束语法为 PRIMARY KEY (...) CONSTRAINT name，
            // 不支持标准 SQL 的 CONSTRAINT name PRIMARY KEY (...)。
            columns.add("  PRIMARY KEY (" + String.join(", ", primaryKeys) + ") CONSTRAINT " + constraintName);
        }
        ddl.append(String.join(",\n", columns)).append("\n)");
        return ddl.toString();
    }

    @Override
    public String generateColumnDDL(ColumnMeta column) {
        return generateColumnDDL(null, column);
    }

    @Override
    public String generateColumnDDL(TableMeta table, ColumnMeta column) {
        String name = columnName(table, column);
        StringBuilder ddl = new StringBuilder(name).append(' ').append(columnTypeDDL(column));
        if (!column.isNullable()) {
            ddl.append(" NOT NULL");
        }
        return ddl.toString();
    }

    private String columnTypeDDL(ColumnMeta column) {
        String type = column.getType() == null ? "" : column.getType().toUpperCase(Locale.ROOT).trim();
        String base = DatabaseConverter.stripTypeParameters(type);
        switch (base) {
            case "DECIMAL":
                if (column.getPrecision() > 0) {
                    return column.getScale() > 0
                        ? "DECIMAL(" + column.getPrecision() + "," + column.getScale() + ")"
                        : "DECIMAL(" + column.getPrecision() + ")";
                }
                return "DECIMAL(16,2)";
            case "CHAR":
                return "CHAR(" + Math.max(column.getLength(), 1) + ")";
            case "VARCHAR":
            case "LVARCHAR":
                return column.getLength() > 0
                    ? base + "(" + column.getLength() + ")"
                    : base + "(" + VARCHAR_MAX_BYTES + ")";
            case "DATETIME":
                return DATETIME_DDL;
            case "TIME":
                return TIME_DDL;
            default:
                return type;
        }
    }

    private String columnName(TableMeta table, ColumnMeta column) {
        if (table != null && table.isQuoteIdentifiers()) {
            return quoteIdentifier(column.getName());
        }
        return column.getName() == null ? "" : column.getName().toLowerCase(Locale.ROOT);
    }

    private String qualifiedTableName(TableMeta tableMeta) {
        String table = tableMeta.isQuoteIdentifiers()
            ? quoteIdentifier(tableMeta.getTable())
            : tableMeta.getTable().toLowerCase(Locale.ROOT);
        if (tableMeta.getSchema() == null || tableMeta.getSchema().isBlank()) {
            return table;
        }
        String schema = tableMeta.isQuoteIdentifiers()
            ? quoteIdentifier(tableMeta.getSchema())
            : tableMeta.getSchema().toLowerCase(Locale.ROOT);
        return schema + "." + table;
    }

    @Override
    public String generateInsertSQL(TableMeta tableMeta) {
        List<String> columnNames = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            columnNames.add(columnName(tableMeta, column));
        }
        String columns = String.join(", ", columnNames);
        String placeholders = String.join(", ", Collections.nCopies(columnNames.size(), "?"));
        return String.format("INSERT INTO %s (%s) VALUES (%s)", qualifiedTableName(tableMeta), columns, placeholders);
    }

    @Override
    public String generateUpsertSQL(TableMeta tableMeta) {
        List<String> columnNames = new ArrayList<>();
        List<String> primaryKeyColumns = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            String name = columnName(tableMeta, column);
            columnNames.add(name);
            if (column.isPrimaryKey()) {
                primaryKeyColumns.add(name);
            }
        }
        if (primaryKeyColumns.isEmpty()) {
            return generateInsertSQL(tableMeta);
        }

        List<String> selectParts = new ArrayList<>();
        for (String columnName : columnNames) {
            selectParts.add("? AS " + columnName);
        }

        List<String> onConditions = new ArrayList<>();
        for (String pkColumn : primaryKeyColumns) {
            onConditions.add("t." + pkColumn + " = s." + pkColumn);
        }

        List<String> updateParts = new ArrayList<>();
        for (String columnName : columnNames) {
            if (!primaryKeyColumns.contains(columnName)) {
                updateParts.add("t." + columnName + " = s." + columnName);
            }
        }
        if (updateParts.isEmpty()) {
            // 全是主键列时仍需要合法的 UPDATE 子句
            updateParts.add("t." + primaryKeyColumns.get(0) + " = s." + primaryKeyColumns.get(0));
        }

        List<String> insertValues = new ArrayList<>();
        for (String columnName : columnNames) {
            insertValues.add("s." + columnName);
        }

        StringBuilder merge = new StringBuilder();
        merge
            .append("MERGE INTO ")
            .append(qualifiedTableName(tableMeta))
            .append(" t USING (SELECT ")
            .append(String.join(", ", selectParts))
            .append(" FROM systables WHERE tabid = 1) s ON (")
            .append(String.join(" AND ", onConditions))
            .append(") WHEN MATCHED THEN UPDATE SET ")
            .append(String.join(", ", updateParts))
            .append(" WHEN NOT MATCHED THEN INSERT (")
            .append(String.join(", ", columnNames))
            .append(") VALUES (")
            .append(String.join(", ", insertValues))
            .append(")");
        return merge.toString();
    }

    @Override
    public boolean supportsUpsertWithLobColumns(TableMeta tableMeta) {
        if (tableMeta == null || tableMeta.columns() == null) {
            return true;
        }
        return tableMeta.columns().stream().noneMatch(column -> isLobType(column.getType()));
    }

    private static boolean isLobType(String type) {
        String base = DatabaseConverter.stripTypeParameters(type == null ? "" : type.toUpperCase(Locale.ROOT).trim());
        return (
            Gbase8sType.TEXT.name().equals(base) ||
            Gbase8sType.BYTE.name().equals(base) ||
            Gbase8sType.BLOB.name().equals(base) ||
            "CLOB".equals(base)
        );
    }

    @Override
    public String generateUpdateSQL(TableMeta tableMeta) {
        List<String> setParts = new ArrayList<>();
        List<String> whereParts = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            String name = columnName(tableMeta, column);
            if (column.isPrimaryKey()) {
                whereParts.add(name + " = ?");
            } else {
                setParts.add(name + " = ?");
            }
        }
        if (whereParts.isEmpty()) {
            throw new IllegalStateException("GBase 8s UPDATE 需要主键列");
        }
        if (setParts.isEmpty()) {
            // 仅主键列的表：保留一个合法的 SET 子句
            String pk = whereParts.get(0).substring(0, whereParts.get(0).indexOf(" = ?"));
            setParts.add(pk + " = " + pk);
        }
        return String.format(
            "UPDATE %s SET %s WHERE %s",
            qualifiedTableName(tableMeta),
            String.join(", ", setParts),
            String.join(" AND ", whereParts)
        );
    }

    @Override
    public String generateReplaceSQL(TableMeta tableMeta) {
        return generateUpsertSQL(tableMeta);
    }

    @Override
    public String generateDeleteSQL(TableMeta tableMeta) {
        List<String> primaryKeyColumns = new ArrayList<>();
        List<String> allColumns = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            String name = columnName(tableMeta, column);
            allColumns.add(name);
            if (column.isPrimaryKey()) {
                primaryKeyColumns.add(name);
            }
        }
        List<String> whereColumns = primaryKeyColumns.isEmpty() ? allColumns : primaryKeyColumns;
        List<String> conditions = new ArrayList<>();
        for (String column : whereColumns) {
            conditions.add(column + " = ?");
        }
        return String.format(
            "DELETE FROM %s WHERE %s",
            qualifiedTableName(tableMeta),
            String.join(" AND ", conditions)
        );
    }

    @Override
    public void bindParameter(PreparedStatement statement, int index, ColumnMeta column, Object value)
        throws SQLException {
        if (value != null) {
            String type = column.getType() == null ? "" : column.getType().toUpperCase(Locale.ROOT).trim();
            String baseType = DatabaseConverter.stripTypeParameters(type);

            if (Gbase8sType.BOOLEAN.name().equals(baseType)) {
                statement.setBoolean(index, toBoolean(value));
                return;
            }
            boolean numericTarget = Gbase8sType.SMALLINT.name().equals(baseType)
                || Gbase8sType.INTEGER.name().equals(baseType)
                || Gbase8sType.BIGINT.name().equals(baseType)
                || Gbase8sType.DECIMAL.name().equals(baseType)
                || Gbase8sType.SMALLFLOAT.name().equals(baseType)
                || Gbase8sType.FLOAT.name().equals(baseType);
            if (numericTarget && (value instanceof BitSet || value instanceof byte[] || value instanceof Boolean)) {
                BigDecimal number = toNumber(value);
                if (number != null) {
                    statement.setBigDecimal(index, number);
                    return;
                }
            }
            if (numericTarget && value instanceof BigInteger) {
                statement.setBigDecimal(index, new BigDecimal((BigInteger) value));
                return;
            }
            // LVARCHAR 不在 DBUtils.isTextType 的通用列表中，需要显式按 UTF-8 解码
            if (Gbase8sType.LVARCHAR.name().equals(baseType) && value instanceof byte[]) {
                statement.setString(index, new String((byte[]) value, StandardCharsets.UTF_8));
                return;
            }
        }

        Object normalized = DBUtils.normalizeParameter(column.getType(), value);
        String normalizedBase = DatabaseConverter.stripTypeParameters(
            column.getType() == null ? "" : column.getType().toUpperCase(Locale.ROOT).trim()
        );
        if (
            (Gbase8sType.BYTE.name().equals(normalizedBase) || Gbase8sType.BLOB.name().equals(normalizedBase)) &&
            normalized instanceof byte[]
        ) {
            // GBase 8s BYTE/BLOB 使用 setBytes 绑定，避免 setObject 被驱动当作 BLOB 定位器处理
            statement.setBytes(index, (byte[]) normalized);
            return;
        }
        if (
            (Gbase8sType.TEXT.name().equals(normalizedBase) || "CLOB".equals(normalizedBase)) &&
            normalized instanceof String
        ) {
            // TEXT / CLOB 参数使用 setString，避免驱动把字符串当作其他字符类型推断
            statement.setString(index, (String) normalized);
            return;
        }
        if (normalized instanceof LocalDate) {
            statement.setDate(index, java.sql.Date.valueOf((LocalDate) normalized));
            return;
        }
        if (normalized instanceof LocalTime) {
            // GBase 8s 驱动对 LocalTime 支持不完整，使用 java.sql.Time 绑定
            statement.setTime(index, java.sql.Time.valueOf((LocalTime) normalized));
            return;
        }
        if (normalized instanceof LocalDateTime) {
            statement.setTimestamp(index, java.sql.Timestamp.valueOf((LocalDateTime) normalized));
            return;
        }
        statement.setObject(index, normalized);
    }

    private static BigDecimal toNumber(Object value) {
        if (value instanceof BitSet) {
            BitSet bits = (BitSet) value;
            BigInteger number = BigInteger.ZERO;
            for (int i = bits.nextSetBit(0); i >= 0; i = bits.nextSetBit(i + 1)) {
                number = number.setBit(i);
            }
            return new BigDecimal(number);
        }
        if (value instanceof byte[]) {
            return new BigDecimal(new BigInteger(1, (byte[]) value));
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? BigDecimal.ONE : BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal) {
            return (BigDecimal) value;
        }
        if (value instanceof BigInteger) {
            return new BigDecimal((BigInteger) value);
        }
        if (value instanceof Number) {
            return new BigDecimal(value.toString());
        }
        return null;
    }

    private static boolean toBoolean(Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof BitSet) {
            BitSet bits = (BitSet) value;
            return bits.length() > 0 && bits.get(0);
        }
        if (value instanceof byte[]) {
            for (byte b : (byte[]) value) {
                if (b != 0) {
                    return true;
                }
            }
            return false;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue() != 0;
        }
        String text = value.toString().trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "t".equalsIgnoreCase(text);
    }

    @Override
    public List<String> getSupportedTypes() {
        List<String> result = new ArrayList<>();
        for (Gbase8sType type : Gbase8sType.values()) {
            result.add(type.name());
        }
        return result;
    }
}
