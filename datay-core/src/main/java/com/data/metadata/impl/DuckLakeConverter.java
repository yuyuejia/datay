package com.data.metadata.impl;

import com.data.metadata.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class DuckLakeConverter implements TypeConverter {

    /** Parquet 压缩算法。 */
    public static final String OPTION_PARQUET_COMPRESSION = "ducklake.parquetCompression";
    /** Parquet 压缩级别（zstd）。 */
    public static final String OPTION_PARQUET_COMPRESSION_LEVEL = "ducklake.parquetCompressionLevel";
    /** Parquet 每个 row group 的行数。 */
    public static final String OPTION_PARQUET_ROW_GROUP_SIZE = "ducklake.parquetRowGroupSize";
    /** 目标数据文件大小，如 512MB。 */
    public static final String OPTION_TARGET_FILE_SIZE = "ducklake.targetFileSize";
    /** 小批量数据内联到元数据的行数上限。 */
    public static final String OPTION_DATA_INLINING_ROW_LIMIT = "ducklake.dataInliningRowLimit";
    /** 插入时是否按 SORTED BY 排序。 */
    public static final String OPTION_SORT_ON_INSERT = "ducklake.sortOnInsert";
    /** 并行写入时是否每个线程独立输出文件。 */
    public static final String OPTION_PER_THREAD_OUTPUT = "ducklake.perThreadOutput";
    /** 是否允许该表参与自动 compaction。 */
    public static final String OPTION_AUTO_COMPACT = "ducklake.autoCompact";
    /** 分区数据是否使用 Hive 风格目录结构。 */
    public static final String OPTION_HIVE_FILE_PATTERN = "ducklake.hiveFilePattern";

    private static final Set<String> PARQUET_COMPRESSIONS = Set.of(
        "uncompressed",
        "snappy",
        "gzip",
        "zstd",
        "brotli",
        "lz4",
        "lz4_raw"
    );

    enum DuckLakeType {
        CHAR,
        VARCHAR,
        TEXT,
        UUID,
        BIT,
        INT,
        UINTEGER,
        USMALLINT,
        UTINYINT,
        TINYINT,
        BIGINT,
        FLOAT,
        DOUBLE,
        DECIMAL,
        BLOB,
        DATE,
        TIME,
        TIMESTAMP,
        JSON,
        BOOLEAN,
    }

    public static HashMap<String, String> commonDataType2ColumnType = new HashMap<>();

    static {
        DatabaseConverter.register(DBType.DUCKLAKE.name(), new DuckLakeConverter());

        commonDataType2ColumnType.put(AllDataType.CHAR.name(), DuckLakeType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.BPCHAR.name(), DuckLakeType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.NCHAR.name(), DuckLakeType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR.name(), DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR2.name(), DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR.name(), DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR2.name(), DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.TINYTEXT.name(), DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.TEXT.name(), DuckLakeType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMTEXT.name(), DuckLakeType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.LONGTEXT.name(), DuckLakeType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.CLOB.name(), DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NCLOB.name(), DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.RAW.name(), DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.BIT.name(), DuckLakeType.BIT.name());
        commonDataType2ColumnType.put(AllDataType.VARBIT.name(), DuckLakeType.BIT.name()); // MySQL BIT 多位
        commonDataType2ColumnType.put(AllDataType.TINYINT.name(), DuckLakeType.TINYINT.name());
        commonDataType2ColumnType.put(AllDataType.SMALLINT.name(), DuckLakeType.INT.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMINT.name(), DuckLakeType.INT.name());
        commonDataType2ColumnType.put(AllDataType.INT.name(), DuckLakeType.INT.name());
        commonDataType2ColumnType.put(AllDataType.INTEGER.name(), DuckLakeType.INT.name());
        commonDataType2ColumnType.put(AllDataType.BIGINT.name(), DuckLakeType.BIGINT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT.name(), DuckLakeType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT4.name(), DuckLakeType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT8.name(), DuckLakeType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.DOUBLE.name(), DuckLakeType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.NUMERIC.name(), DuckLakeType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.DECIMAL.name(), DuckLakeType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.NUMBER.name(), DuckLakeType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.MONEY.name(), DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.BINARY.name(), DuckLakeType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.BYTEA.name(), DuckLakeType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.BINARY_DOUBLE.name(), DuckLakeType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.BINARY_FLOAT.name(), DuckLakeType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.VARBINARY.name(), DuckLakeType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.TINYBLOB.name(), DuckLakeType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.BLOB.name(), DuckLakeType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMBLOB.name(), DuckLakeType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.LONGBLOB.name(), DuckLakeType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.LONG.name(), DuckLakeType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.DATE.name(), DuckLakeType.DATE.name());
        commonDataType2ColumnType.put(AllDataType.DATETIME.name(), DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIME.name(), DuckLakeType.TIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP.name(), DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMPTZ.name(), DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIME_WITH_TIME_ZONE.name(), DuckLakeType.TIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_TIME_ZONE.name(), DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_LOCAL_TIME_ZONE.name(), DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_6.getName(), DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_TIME_ZONE.getName(), DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_LOCAL_TIME_ZONE.getName(), DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.BOOLEAN.name(), DuckLakeType.BOOLEAN.name());
        commonDataType2ColumnType.put(AllDataType.BOOL.name(), DuckLakeType.BOOLEAN.name());
        commonDataType2ColumnType.put(AllDataType.XML.name(), DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.JSON.name(), DuckLakeType.JSON.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL.name(), DuckLakeType.VARCHAR.name());

        // SQL Server 物理类型名（JDBC 元数据直接返回的 TYPE_NAME），避免跨库 ETL 类型退化为 VARCHAR
        commonDataType2ColumnType.put("REAL", DuckLakeType.FLOAT.name());
        commonDataType2ColumnType.put("DATETIME2", DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put("SMALLDATETIME", DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put("DATETIMEOFFSET", DuckLakeType.TIMESTAMP.name());
        commonDataType2ColumnType.put("SMALLMONEY", DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put("NTEXT", DuckLakeType.VARCHAR.name());
        commonDataType2ColumnType.put("IMAGE", DuckLakeType.BLOB.name());
    }

    public ColumnMeta toLogicalType(ColumnMeta columnMeta) {
        String upperType = columnMeta.getType().toUpperCase();
        columnMeta.setType(commonDataType2ColumnType.get(upperType));
        return columnMeta;
    }

    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        String upperType = columnMeta.getType().toUpperCase();
        // DuckDB/DuckLake 的类型名可能携带精度/长度（如 DECIMAL(18,2)），查表前去掉括号部分
        String baseType = DatabaseConverter.stripTypeParameters(upperType);
        String type = commonDataType2ColumnType.get(baseType);
        if (type == null) {
            if (baseType.startsWith("INTERVAL")) {
                type = DuckLakeType.VARCHAR.name();
                columnMeta.setLength(100);
            } else if (baseType.startsWith("INT")) {
                // PostgreSQL int2/int4/int8 等整型名称统一回退为 BIGINT
                type = DuckLakeType.BIGINT.name();
            } else {
                System.out.println("ducklake not found type:" + upperType);
                type = DuckLakeType.VARCHAR.name();
            }
        }
        if ("NUMBER".equals(baseType) && columnMeta.getScale() <= 0 && columnMeta.getPrecision() <= 20 && columnMeta.getPrecision() > 0) {
            type = DuckLakeType.BIGINT.name();
        }
        // 精度/小数位兜底：部分 JDBC 驱动只在类型名里给出 DECIMAL(18,2)，ColumnMeta 的 precision 为空
        int precision = columnMeta.getPrecision();
        int scale = columnMeta.getScale();
        if (DuckLakeType.DECIMAL.name().equals(type)) {
            int[] precisionScale = DatabaseConverter.parseTypePrecisionScale(upperType);
            if (precisionScale != null) {
                if (precision <= 0) {
                    precision = precisionScale[0];
                }
                if (scale <= 0) {
                    scale = precisionScale[1];
                }
            } else if (precision <= 0 && columnMeta.getLength() > 0) {
                precision = columnMeta.getLength();
            }
            // Oracle 的 NUMBER 未声明精度时 JDBC 返回 precision=0、scale=-127，若生成裸 DECIMAL
            // 会退化为 DuckDB 默认的 DECIMAL(18,3)，写入 19 位以上的 XID/NUMBER 会报
            // "invalid decimal precision, max expected: 18"。这里统一补成明确的 DECIMAL(38,10)，
            // 与 DuckDBConverter 的处理保持一致，既保留小数能力，也保证 DDL 与 Appender 写入 scale 一致。
            if (precision <= 0) {
                precision = 38;
                if (scale < 0) {
                    scale = 10;
                }
            } else if (scale < 0) {
                scale = 0;
            }
        }
        ColumnMeta column = new ColumnMeta(columnMeta.getName(), type);
        column.setLength(columnMeta.getLength());
        column.setPrecision(precision);
        column.setScale(scale);
        column.setNullable(columnMeta.isNullable());
        column.setDefaultValue(columnMeta.getDefaultValue());
        column.setComment(columnMeta.getComment());
        column.setPrimaryKey(columnMeta.isPrimaryKey());
        return column;
    }

    /**
     * 按源数据库类型微调目标类型。
     *
     * <p>Oracle 的 {@code DATE} 实际包含年月日时分秒，而 DuckLake 的 {@code DATE} 只有日期。
     * 为保证 Oracle DATE 同步后不丢失时间，源库为 Oracle 时将其映射为 {@code TIMESTAMP}。</p>
     *
     * <p>Oracle 的 {@code RAW} 是二进制类型，映射为 {@code VARCHAR} 会按 UTF-8 解码，
     * 非文本字节会变成替换字符且无法还原；源库为 Oracle 时映射为 {@code BLOB} 以保留原始字节。</p>
     *
     * <p>其他数据库（如 MySQL/PostgreSQL）的 {@code DATE}、{@code RAW} 等类型保持原有映射不变。</p>
     */
    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta, String sourceDbType) {
        ColumnMeta target = toTargetColumnType(columnMeta);
        if (target == null || columnMeta == null || sourceDbType == null) {
            return target;
        }
        if (!"oracle".equalsIgnoreCase(sourceDbType.trim())) {
            return target;
        }
        String sourceType = DatabaseConverter.stripTypeParameters(columnMeta.getType());
        if (sourceType == null) {
            return target;
        }
        sourceType = sourceType.trim().toUpperCase(Locale.ROOT);
        if ("DATE".equals(sourceType)) {
            target.setType(DuckLakeType.TIMESTAMP.name());
        } else if ("RAW".equals(sourceType)) {
            target.setType(DuckLakeType.BLOB.name());
        }
        return target;
    }

    public String generateTableDDL(TableMeta table) {
        StringBuilder ddl = new StringBuilder("CREATE TABLE ");
        if (table.getCatalog() != null) {
            ddl.append(table.getCatalog()).append(".");
        }
        if (table.getSchema() != null) {
            ddl.append(table.getSchema()).append(".");
        }
        ddl.append(table.isQuoteIdentifiers() ? quoteIdentifier(table.getTable()) : table.getTable().toLowerCase(Locale.ROOT)).append(" (\n");

        List<String> primaryKeys = new ArrayList<>();

        for (ColumnMeta col : table.columns()) {
            String columnDDL = generateColumnDDL(table, col);
            ddl.append("  ").append(columnDDL);

            ddl.append(",\n");
            // 收集主键
            //            if (col.isPrimaryKey()) {
            //                primaryKeys.add(col.getName());
            //            }
        }

        // 添加主键约束
        if (!primaryKeys.isEmpty()) {
            ddl.append("  PRIMARY KEY (").append(String.join(", ", primaryKeys)).append(")");
        } else {
            ddl.deleteCharAt(ddl.lastIndexOf(",")); // 没有主键时移除最后一个逗号
        }

        ddl.append("\n)");
        // 添加表注释和存储引擎
        if (table.getComment() != null && !table.getComment().isEmpty()) {
            ddl.append(" COMMENT='").append(table.getComment().replace("'", "''")).append("'");
        }

        return ddl.toString();
    }

    /**
     * DuckLake 的表级选项通过 {@code CALL <catalog>.set_option(...)} 持久化。
     *
     * <p>部分 DuckDB/ducklake 版本不支持 CREATE TABLE ... WITH，因此统一使用建表后置语句，
     * 兼容性更稳定。</p>
     */
    @Override
    public List<String> generatePostCreateStatements(TableMeta table) {
        Map<String, String> options = table.getOptions() == null ? Collections.emptyMap() : table.getOptions();
        List<String> statements = new ArrayList<>();
        String function = setOptionFunction(table);
        String target = setOptionTarget(table);

        String compression = lower(option(options, OPTION_PARQUET_COMPRESSION));
        if (compression != null) {
            if (!PARQUET_COMPRESSIONS.contains(compression)) {
                throw new IllegalArgumentException(
                    "DuckLake Parquet 压缩算法仅支持 " + String.join(" / ", PARQUET_COMPRESSIONS) + "，当前值：" + compression
                );
            }
            addSetOption(statements, function, "parquet_compression", quoteLiteral(compression), target);
        }
        addSetOption(
            statements,
            function,
            "parquet_compression_level",
            intValue(option(options, OPTION_PARQUET_COMPRESSION_LEVEL), 1, 22, "Parquet 压缩级别"),
            target
        );
        addSetOption(
            statements,
            function,
            "parquet_row_group_size",
            longValue(option(options, OPTION_PARQUET_ROW_GROUP_SIZE), "Parquet row group 行数"),
            target
        );

        String targetFileSize = option(options, OPTION_TARGET_FILE_SIZE);
        if (targetFileSize != null) {
            if (!targetFileSize.matches("(?i)\\d+(\\.\\d+)?\\s*(B|KB|MB|GB|TB|KIB|MIB|GIB|TIB)")) {
                throw new IllegalArgumentException("DuckLake 目标文件大小格式示例：512MB、1GB，当前值：" + targetFileSize);
            }
            addSetOption(statements, function, "target_file_size", quoteLiteral(targetFileSize), target);
        }
        addSetOption(
            statements,
            function,
            "data_inlining_row_limit",
            intValue(option(options, OPTION_DATA_INLINING_ROW_LIMIT), 0, Integer.MAX_VALUE, "数据内联行数上限"),
            target
        );
        addSetOption(statements, function, "sort_on_insert", booleanValue(option(options, OPTION_SORT_ON_INSERT), "sort_on_insert"), target);
        addSetOption(
            statements,
            function,
            "per_thread_output",
            booleanValue(option(options, OPTION_PER_THREAD_OUTPUT), "per_thread_output"),
            target
        );
        addSetOption(statements, function, "auto_compact", booleanValue(option(options, OPTION_AUTO_COMPACT), "auto_compact"), target);
        addSetOption(
            statements,
            function,
            "hive_file_pattern",
            booleanValue(option(options, OPTION_HIVE_FILE_PATTERN), "hive_file_pattern"),
            target
        );
        return statements;
    }

    private void addSetOption(List<String> statements, String function, String option, String value, String target) {
        if (value == null) {
            return;
        }
        statements.add("CALL " + function + "(" + quoteLiteral(option) + ", " + value + target + ")");
    }

    private String setOptionFunction(TableMeta table) {
        String catalog = table.getCatalog();
        if (catalog == null || catalog.isBlank()) {
            return "set_option";
        }
        if (catalog.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return catalog + ".set_option";
        }
        return "\"" + catalog.replace("\"", "\"\"") + "\".set_option";
    }

    private String setOptionTarget(TableMeta table) {
        StringBuilder target = new StringBuilder();
        if (table.getSchema() != null && !table.getSchema().isBlank()) {
            target.append(", schema => ").append(quoteLiteral(table.getSchema()));
        }
        target.append(", table_name => ").append(quoteLiteral(table.getTable()));
        return target.toString();
    }

    private String intValue(String rawValue, int min, int max, String label) {
        if (rawValue == null) {
            return null;
        }
        int value;
        try {
            value = Integer.parseInt(rawValue);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("DuckLake " + label + "必须为整数，当前值：" + rawValue);
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException("DuckLake " + label + "范围为 " + min + "-" + max + "，当前值：" + value);
        }
        return String.valueOf(value);
    }

    private String longValue(String rawValue, String label) {
        if (rawValue == null) {
            return null;
        }
        long value;
        try {
            value = Long.parseLong(rawValue);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("DuckLake " + label + "必须为整数，当前值：" + rawValue);
        }
        if (value <= 0) {
            throw new IllegalArgumentException("DuckLake " + label + "必须大于 0，当前值：" + value);
        }
        return String.valueOf(value);
    }

    private String booleanValue(String rawValue, String label) {
        if (rawValue == null) {
            return null;
        }
        String value = rawValue.toLowerCase(Locale.ROOT);
        if (!"true".equals(value) && !"false".equals(value)) {
            throw new IllegalArgumentException("DuckLake " + label + "仅支持 true / false，当前值：" + rawValue);
        }
        return value;
    }

    private String quoteLiteral(String value) {
        return "'" + escapeString(value) + "'";
    }

    private String option(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private String escapeString(String value) {
        return value.replace("'", "''");
    }

    private String qualifiedTableName(TableMeta tableMeta) {
        StringBuilder sb = new StringBuilder();
        if (tableMeta.getCatalog() != null && !tableMeta.getCatalog().isEmpty()) {
            sb.append(tableMeta.getCatalog()).append(".");
        }
        if (tableMeta.getSchema() != null && !tableMeta.getSchema().isEmpty()) {
            sb.append(tableMeta.getSchema()).append(".");
        }
        sb.append(tableMeta.isQuoteIdentifiers() ? quoteIdentifier(tableMeta.getTable()) : tableMeta.getTable());
        return sb.toString();
    }

    // 新增：生成INSERT语句（append模式）
    public String generateInsertSQL(TableMeta tableMeta) {
        List<String> columnNames = new ArrayList<>();

        for (ColumnMeta column : tableMeta.columns()) {
            columnNames.add(tableMeta.isQuoteIdentifiers() ? quoteIdentifier(column.getName()) : column.getName());
        }

        String columns = String.join(", ", columnNames);
        String placeholders = String.join(", ", Collections.nCopies(columnNames.size(), "?"));

        String tableName = qualifiedTableName(tableMeta);

        // DuckDB使用INSERT OR REPLACE语法
        return String.format("INSERT INTO %s (%s) VALUES (%s)", tableName, columns, placeholders);
    }

    // 新增：生成UPSERT语句（update模式）- DuckDB使用INSERT OR REPLACE
    public String generateUpsertSQL(TableMeta tableMeta) {
        List<String> columnNames = new ArrayList<>();
        List<String> primaryKeyColumns = new ArrayList<>();

        for (ColumnMeta column : tableMeta.columns()) {
            columnNames.add(tableMeta.isQuoteIdentifiers() ? quoteIdentifier(column.getName()) : column.getName());
            if (column.isPrimaryKey()) {
                primaryKeyColumns.add(tableMeta.isQuoteIdentifiers() ? quoteIdentifier(column.getName()) : column.getName());
            }
        }

        String columns = String.join(", ", columnNames);
        String placeholders = String.join(", ", Collections.nCopies(columnNames.size(), "?"));

        String tableName = qualifiedTableName(tableMeta);

        // 如果没有主键，则回退到普通INSERT
        if (primaryKeyColumns.isEmpty()) {
            return String.format("INSERT INTO %s (%s) VALUES (%s)", tableName, columns, placeholders);
        }

        // DuckDB使用INSERT OR REPLACE语法
        return String.format("INSERT OR REPLACE INTO %s (%s) VALUES (%s)", tableName, columns, placeholders);
    }

    // 新增：生成REPLACE语句（replace模式）- DuckDB使用INSERT OR REPLACE
    public String generateReplaceSQL(TableMeta tableMeta) {
        // DuckDB的REPLACE模式与UPSERT模式相同
        return generateUpsertSQL(tableMeta);
    }

    // 新增：生成DELETE语句（delete模式）- DuckDB使用WHERE条件删除
    public String generateDeleteSQL(TableMeta tableMeta) {
        List<String> primaryKeyColumns = new ArrayList<>();
        List<String> allColumns = new ArrayList<>();

        for (ColumnMeta column : tableMeta.columns()) {
            allColumns.add(tableMeta.isQuoteIdentifiers() ? quoteIdentifier(column.getName()) : column.getName());
            if (column.isPrimaryKey()) {
                primaryKeyColumns.add(tableMeta.isQuoteIdentifiers() ? quoteIdentifier(column.getName()) : column.getName());
            }
        }

        String tableName = qualifiedTableName(tableMeta);

        // 如果有主键，使用主键作为WHERE条件
        if (!primaryKeyColumns.isEmpty()) {
            List<String> whereConditions = new ArrayList<>();
            for (String pkColumn : primaryKeyColumns) {
                // IS NOT DISTINCT FROM 可正确匹配 NULL（DuckLake 无物理主键约束，历史上按全列删除时尤其重要）
                whereConditions.add(pkColumn + " IS NOT DISTINCT FROM ?");
            }
            return String.format("DELETE FROM %s WHERE %s", tableName, String.join(" AND ", whereConditions));
        } else {
            // 如果没有主键，使用所有列作为WHERE条件
            List<String> whereConditions = new ArrayList<>();
            for (String column : allColumns) {
                whereConditions.add(column + " IS NOT DISTINCT FROM ?");
            }
            return String.format("DELETE FROM %s WHERE %s", tableName, String.join(" AND ", whereConditions));
        }
    }

    public String generateColumnDDL(ColumnMeta column) {
        StringBuilder sb = new StringBuilder();
        // 根据不同类型处理长度定义
        String typeUpper = column.getType().toUpperCase();
        //        if (typeUpper.matches("VARCHAR|CHAR|VARBINARY|BINARY|BIT")) {
        //            // 这些类型必须明确指定长度
        //            int length = column.getLength() > 0 ? column.getLength() : getDefaultLength(typeUpper);
        //            sb.append(column.getType()).append("(").append(length).append(")");
        //        } else
        if (typeUpper.matches("DECIMAL|NUMERIC")) {
            int precision = column.getPrecision();
            int scale = column.getScale();
            if (precision > 38) {
                precision = 18;
                scale = 0;
                column.setPrecision(precision);
                column.setScale(scale);
            }
            // 未知 precision/scale 时补成 DuckDB 可用的明确值，避免生成裸 DECIMAL
            // （DuckDB 默认 DECIMAL(18,3)）后 Appender 写入超精度数值失败。
            if (precision <= 0) {
                precision = 38;
                column.setPrecision(precision);
                if (scale < 0) {
                    scale = 10;
                    column.setScale(scale);
                }
            } else if (scale < 0) {
                scale = 0;
                column.setScale(scale);
            }
            sb.append(column.getType()).append("(").append(precision);
            if (scale > 0) {
                sb.append(",").append(scale);
            }
            sb.append(")");
        } else if (typeUpper.matches("BIT") && column.getLength() == 1) {
            // BIT类型必须明确指定长度
            sb.append(DuckLakeType.TINYINT.name());
        } else {
            // 其他类型不添加长度（如TEXT/BLOB等）
            sb.append(column.getType());
        }
        // 添加自增属性（仅限主键且是整数类型）
        //        if (column.isPrimaryKey() && isAutoIncrementType(typeUpper)) {
        //            sb.append(" AUTO_INCREMENT");
        //        }
        // 处理非空约束
        //        if (!column.isNullable()) {
        //            sb.append(" NOT NULL");
        //        }
        // 处理默认值（增加引号转义）
        //        if (
        //            column.getDefaultValue() != null &&
        //            !"NULL".equalsIgnoreCase(column.getDefaultValue()) &&
        //            !"''".equalsIgnoreCase(column.getDefaultValue())
        //        ) {
        //            sb.append(" DEFAULT '").append(column.getDefaultValue().toString()).append("'");
        //        }

        return String.format("%s %s", column.getName(), sb.toString());
    }

    @Override
    public String generateColumnDDL(TableMeta table, ColumnMeta column) {
        String ddl = generateColumnDDL(column);
        if (table == null || !table.isQuoteIdentifiers()) {
            return ddl;
        }
        String name = column.getName() == null ? "" : column.getName();
        return quoteIdentifier(column.getName()) + ddl.substring(name.length());
    }

    private int getDefaultLength(String type) {
        switch (type.toUpperCase()) {
            case "VARCHAR":
            case "VARBINARY":
                return 255; // MySQL默认varchar长度
            case "CHAR":
            case "BINARY":
                return 1;
            case "BIT":
                return 1; // 常见bit(1)表示布尔
            default:
                return 0;
        }
    }

    private boolean isNumericType(String type) {
        return type.matches("(?i)TINYINT|SMALLINT|MEDIUMINT|INT|BIGINT|DECIMAL|NUMERIC|FLOAT|DOUBLE");
    }

    @Override
    public List<String> getSupportedTypes() {
        List<String> result = new ArrayList<>();
        for (DuckLakeType t : DuckLakeType.values()) {
            result.add(t.name());
        }
        return result;
    }
}