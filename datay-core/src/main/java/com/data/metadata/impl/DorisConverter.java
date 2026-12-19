package com.data.metadata.impl;

import com.data.metadata.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DorisConverter implements TypeConverter {

    /** Doris VARCHAR(M) 中 M 为 UTF-8 字节长度，最大 65533。 */
    private static final int DORIS_VARCHAR_MAX_BYTES = 65533;
    /** Doris CHAR(M) 中 M 为 UTF-8 字节长度，最大 255。 */
    private static final int DORIS_CHAR_MAX_BYTES = 255;

    /** 表模型：UNIQUE / DUPLICATE。 */
    public static final String OPTION_TABLE_MODEL = "doris.tableModel";
    /** 逗号分隔的 KEY 列，必须按建表列顺序排列。 */
    public static final String OPTION_KEY_COLUMNS = "doris.keyColumns";
    /** 分桶方式：HASH / RANDOM。 */
    public static final String OPTION_DISTRIBUTION_TYPE = "doris.distributionType";
    /** 逗号分隔的分桶列，HASH 分桶时生效。 */
    public static final String OPTION_DISTRIBUTION_COLUMNS = "doris.distributionColumns";
    /** 分桶数，正整数或 AUTO。 */
    public static final String OPTION_BUCKETS = "doris.buckets";
    /** 副本数，默认 1。 */
    public static final String OPTION_REPLICATION_NUM = "doris.replicationNum";
    /** 存储介质：SSD / HDD。 */
    public static final String OPTION_STORAGE_MEDIUM = "doris.storageMedium";
    /** 存储冷却时间，格式 yyyy-MM-dd HH:mm:ss。 */
    public static final String OPTION_STORAGE_COOLDOWN_TIME = "doris.storageCooldownTime";
    /** 压缩算法：LZ4 / ZSTD / ZLIB / SNAPPY。 */
    public static final String OPTION_COMPRESSION = "doris.compression";
    /** UNIQUE 模型是否开启 merge on write。 */
    public static final String OPTION_MERGE_ON_WRITE = "doris.enableUniqueKeyMergeOnWrite";
    /** 是否开启 light schema change。 */
    public static final String OPTION_LIGHT_SCHEMA_CHANGE = "doris.lightSchemaChange";
    /** 附加 PROPERTIES，多行 key=value。 */
    public static final String OPTION_EXTRA_PROPERTIES = "doris.extraProperties";
    /**
     * 分区表达式，原样拼接到 {@code PARTITION BY} 之后。
     *
     * <p>例如 {@code RANGE(`dt`) (PARTITION p202401 VALUES [('2024-01-01'), ('2024-02-01')))}。
     * 分区列必须是 KEY 列或表定义的最左前缀列，具体由 Doris 校验。</p>
     */
    public static final String OPTION_PARTITION_BY = "doris.partitionBy";

    /** Doris 属性 key 支持点号分段（如 dynamic_partition.enable、function_column.sequence_col）。 */
    private static final Pattern PROPERTY_KEY_PATTERN = Pattern.compile("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*");

    enum DorisType {
        // 数值类型
        TINYINT,
        SMALLINT,
        INT,
        BIGINT,
        LARGEINT,
        FLOAT,
        DOUBLE,
        DECIMAL,
        
        // 字符串类型
        CHAR,
        VARCHAR,
        STRING,
        TEXT,
        
        // 日期时间类型
        DATE,
        DATETIME,
        
        // 其他类型
        BOOLEAN,
        HLL,
        BITMAP,
        JSON
    }

    public static HashMap<String, String> commonDataType2ColumnType = new HashMap<>();

    static {
        DatabaseConverter.register(DBType.DORIS.name(), new DorisConverter());

        // 数值类型映射
        commonDataType2ColumnType.put(AllDataType.TINYINT.name(), DorisType.TINYINT.name());
        commonDataType2ColumnType.put(AllDataType.SMALLINT.name(), DorisType.SMALLINT.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMINT.name(), DorisType.INT.name());
        commonDataType2ColumnType.put(AllDataType.INT.name(), DorisType.INT.name());
        commonDataType2ColumnType.put(AllDataType.INTEGER.name(), DorisType.INT.name());
        commonDataType2ColumnType.put(AllDataType.BIGINT.name(), DorisType.BIGINT.name());
        commonDataType2ColumnType.put(AllDataType.LARGEINT.name(), DorisType.LARGEINT.name());
        commonDataType2ColumnType.put(AllDataType.LONG.name(), DorisType.BIGINT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT.name(), DorisType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT4.name(), DorisType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT8.name(), DorisType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.DOUBLE.name(), DorisType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.NUMERIC.name(), DorisType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.DECIMAL.name(), DorisType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.NUMBER.name(), DorisType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.MONEY.name(), DorisType.DECIMAL.name());

        // 字符类型映射
        commonDataType2ColumnType.put(AllDataType.CHAR.name(), DorisType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.BPCHAR.name(), DorisType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.NCHAR.name(), DorisType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR2.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR2.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.TINYTEXT.name(), DorisType.STRING.name());
        commonDataType2ColumnType.put(AllDataType.TEXT.name(), DorisType.STRING.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMTEXT.name(), DorisType.STRING.name());
        commonDataType2ColumnType.put(AllDataType.LONGTEXT.name(), DorisType.STRING.name());
        commonDataType2ColumnType.put(AllDataType.CLOB.name(), DorisType.STRING.name());
        commonDataType2ColumnType.put(AllDataType.NCLOB.name(), DorisType.STRING.name());
        commonDataType2ColumnType.put(AllDataType.RAW.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.UUID.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.ROWID.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.UROWID.name(), DorisType.VARCHAR.name());

        // 二进制类型映射
        commonDataType2ColumnType.put(AllDataType.BIT.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARBIT.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.BINARY.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.BYTEA.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.BINARY_DOUBLE.name(), DorisType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.BINARY_FLOAT.name(), DorisType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.VARBINARY.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.TINYBLOB.name(), DorisType.STRING.name());
        commonDataType2ColumnType.put(AllDataType.BLOB.name(), DorisType.STRING.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMBLOB.name(), DorisType.STRING.name());
        commonDataType2ColumnType.put(AllDataType.LONGBLOB.name(), DorisType.STRING.name());

        // 时间类型映射
        commonDataType2ColumnType.put(AllDataType.YEAR.name(), DorisType.INT.name());
        commonDataType2ColumnType.put(AllDataType.DATE.name(), DorisType.DATE.name());
        commonDataType2ColumnType.put(AllDataType.DATETIME.name(), DorisType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIME.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP.name(), DorisType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_6.getName(), DorisType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIME_WITH_TIME_ZONE.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMPTZ.name(), DorisType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_TIME_ZONE.getName(), DorisType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_LOCAL_TIME_ZONE.getName(), DorisType.DATETIME.name());

        // 布尔类型映射
        commonDataType2ColumnType.put(AllDataType.BOOLEAN.name(), DorisType.BOOLEAN.name());
        commonDataType2ColumnType.put(AllDataType.BOOL.name(), DorisType.BOOLEAN.name());

        // 其他类型映射
        commonDataType2ColumnType.put(AllDataType.XML.name(), DorisType.STRING.name());
        commonDataType2ColumnType.put(AllDataType.JSON.name(), DorisType.JSON.name());
        commonDataType2ColumnType.put(AllDataType.SET.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.ENUM.name(), DorisType.VARCHAR.name());

        // 时间间隔类型映射
        commonDataType2ColumnType.put(AllDataType.INTERVAL.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_YEAR.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_YEAR_TO_MONTH.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_MONTH.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_DAY.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_DAY_TO_HOUR.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_DAY_TO_MINUTE.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_DAY_TO_SECOND.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_HOUR.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_HOUR_TO_MINUTE.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_HOUR_TO_SECOND.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_MINUTE.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_MINUTE_TO_SECOND.name(), DorisType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.INTERVAL_SECOND.name(), DorisType.VARCHAR.name());
    }

    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        String upperType = columnMeta.getType().toUpperCase();
        String type = commonDataType2ColumnType.get(upperType);
        if (type == null) {
            // MySQL 的无符号整数 TYPE_NAME 形如 "BIGINT UNSIGNED"，按可容纳的取值范围向上宽化，
            // 不能直接落到 VARCHAR，否则数值列会变成字符串列。
            type = unsignedIntegerTargetType(upperType);
        }
        if (type == null) {
            if (upperType.startsWith("INTERVAL")) {
                type = DorisType.VARCHAR.name();
                columnMeta.setLength(100);
            } else if (upperType.startsWith("DECIMAL")) {
                type = DorisType.DECIMAL.name();
            } else if (upperType.startsWith("INT")) {
                type = DorisType.BIGINT.name();
            } else {
                System.out.println("doris not found type:" + upperType);
                type = DorisType.VARCHAR.name();
            }
        }
        if ("NUMBER".equals(upperType) && columnMeta.getScale() <= 0 && columnMeta.getPrecision() <= 38 && columnMeta.getPrecision() > 0) {
            type = DorisType.BIGINT.name();
        }
        ColumnMeta column = new ColumnMeta(columnMeta.getName(), type);
        column.setLength(columnMeta.getLength());
        column.setPrecision(columnMeta.getPrecision());
        column.setScale(columnMeta.getScale());
        column.setNullable(columnMeta.isNullable());
        column.setDefaultValue(columnMeta.getDefaultValue());
        column.setComment(columnMeta.getComment());
        column.setPrimaryKey(columnMeta.isPrimaryKey());
        // 无长度上限的 varchar 不能生成 Doris VARCHAR(2147483647)：Doris 上限为 65533。
        // 这里对所有源库兜底，避免源库类型上下文丢失（如经 DuckDB 中转）时生成非法 DDL。
        if (DorisType.VARCHAR.name().equals(type) && column.getLength() == Integer.MAX_VALUE) {
            if (column.isPrimaryKey()) {
                column.setLength(DORIS_VARCHAR_MAX_BYTES);
            } else {
                column.setType(DorisType.STRING.name());
                column.setLength(0);
            }
        }
        return column;
    }

    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta, String sourceDbType) {
        ColumnMeta target = toTargetColumnType(columnMeta);
        if (
            PgCharacterLengthSupport.isCharacterLengthSource(sourceDbType) &&
            PgCharacterLengthSupport.isCharacterSourceType(columnMeta.getType())
        ) {
            widenCharacterLengthToUtf8Bytes(target);
        }
        return target;
    }

    /**
     * 把按字符数声明的长度扩大为 Doris 需要的 UTF-8 字节长度。
     *
     * <ul>
     *   <li>{@code VARCHAR(n)} -> {@code VARCHAR(min(n*3, 65533))}；</li>
     *   <li>{@code CHAR(n)} -> {@code CHAR(n*3)}，超过 255 时降级为 {@code VARCHAR}；</li>
     *   <li>无长度限制的 {@code varchar} 映射为 {@code STRING}，主键列则回退为
     *       {@code VARCHAR(65533)}（Doris 的 STRING 不能作为 KEY 列）。</li>
     * </ul>
     */
    private void widenCharacterLengthToUtf8Bytes(ColumnMeta column) {
        if (DorisType.CHAR.name().equals(column.getType())) {
            int charLength = column.getLength() > 0 ? column.getLength() : 1;
            long bytes = PgCharacterLengthSupport.utf8Bytes(charLength);
            if (bytes <= DORIS_CHAR_MAX_BYTES) {
                column.setLength((int) bytes);
            } else if (bytes <= DORIS_VARCHAR_MAX_BYTES) {
                column.setType(DorisType.VARCHAR.name());
                column.setLength((int) bytes);
            } else {
                column.setType(DorisType.VARCHAR.name());
                column.setLength(DORIS_VARCHAR_MAX_BYTES);
            }
            return;
        }

        int length = column.getLength();
        if (PgCharacterLengthSupport.isUnbounded(length)) {
            if (column.isPrimaryKey()) {
                column.setType(DorisType.VARCHAR.name());
                column.setLength(DORIS_VARCHAR_MAX_BYTES);
            } else {
                column.setType(DorisType.STRING.name());
                column.setLength(0);
            }
            return;
        }

        long bytes = PgCharacterLengthSupport.utf8Bytes(length);
        column.setLength((int) Math.min(bytes, DORIS_VARCHAR_MAX_BYTES));
    }

    /**
     * 把 MySQL 无符号整数类型映射为能容纳其取值范围的 Doris 有符号类型。
     *
     * <p>例如 {@code BIGINT UNSIGNED} 最大值为 2^64-1，超出 Doris BIGINT，需要使用 LARGEINT。</p>
     *
     * @return 对应的 Doris 类型；不是无符号整数时返回 {@code null}
     */
    private String unsignedIntegerTargetType(String upperType) {
        String baseType = DatabaseConverter.stripTypeParameters(upperType);
        if (!baseType.endsWith(" UNSIGNED")) {
            return null;
        }
        String integerType = baseType.substring(0, baseType.length() - " UNSIGNED".length()).trim();
        switch (integerType) {
            case "TINYINT":
                return DorisType.SMALLINT.name();
            case "SMALLINT":
            case "MEDIUMINT":
                return DorisType.INT.name();
            case "INT":
            case "INTEGER":
                return DorisType.BIGINT.name();
            case "BIGINT":
                return DorisType.LARGEINT.name();
            default:
                return null;
        }
    }

    /**
     * DDL 中的库名替换为目标库名，支持 source.t / `source`.`t` 两种写法。
     * <p>Doris 使用 MySQL 协议，但 DDL 方言与 MySQL 基本一致；库名映射必须单独处理，
     * 否则 MySQL CDC 的 {@code ALTER TABLE source.t ...} 会被原样发到 Doris，
     * 作用到错误的库（甚至因库不存在而失败）。</p>
     */
    @Override
    public String translateDDL(String sql, String sourceSchema, String targetSchema) {
        if (
            sql == null ||
            sourceSchema == null ||
            sourceSchema.isBlank() ||
            targetSchema == null ||
            targetSchema.isBlank() ||
            sourceSchema.equalsIgnoreCase(targetSchema)
        ) {
            return sql;
        }
        Pattern pattern = Pattern.compile("(?i)(?<![\\w$`])(`?)" + Pattern.quote(sourceSchema) + "\\1\\s*\\.");
        return pattern.matcher(sql).replaceAll(Matcher.quoteReplacement("`" + targetSchema + "`."));
    }

    @Override
    public void prepareDDLConnection(Connection connection, String targetSchema) throws SQLException {
        if (targetSchema != null && !targetSchema.isBlank()) {
            connection.setCatalog(targetSchema);
        }
    }

    public String generateTableDDL(TableMeta table) {
        Map<String, String> options = table.getOptions() != null ? table.getOptions() : Collections.emptyMap();
        String tableModelOption = upper(option(options, OPTION_TABLE_MODEL));
        boolean hasExplicitKeyColumns = !parseColumnNames(option(options, OPTION_KEY_COLUMNS)).isEmpty();
        boolean hasPrimaryKey = table.columns().stream().anyMatch(ColumnMeta::isPrimaryKey);

        String tableModel;
        if (tableModelOption == null || tableModelOption.isEmpty()) {
            tableModel = hasPrimaryKey ? "UNIQUE" : "DUPLICATE";
        } else if ("UNIQUE".equals(tableModelOption) || "DUPLICATE".equals(tableModelOption)) {
            tableModel = tableModelOption;
        } else {
            throw new IllegalArgumentException("Doris 表模型仅支持 UNIQUE / DUPLICATE，当前值：" + tableModelOption);
        }

        List<ColumnMeta> keyColumns = resolveColumns(table, option(options, OPTION_KEY_COLUMNS), "KEY");
        if (keyColumns.isEmpty() && "UNIQUE".equals(tableModel)) {
            for (ColumnMeta col : table.columns()) {
                if (col.isPrimaryKey()) {
                    keyColumns.add(col);
                }
            }
        }
        if ("UNIQUE".equals(tableModel) && keyColumns.isEmpty()) {
            throw new IllegalArgumentException("Doris UNIQUE 模型需要至少一个 KEY 列");
        }
        String configuredDistributionType = upper(option(options, OPTION_DISTRIBUTION_TYPE));
        if ("RANDOM".equals(configuredDistributionType) && !"DUPLICATE".equals(tableModel)) {
            throw new IllegalArgumentException("Doris RANDOM 分桶仅支持 DUPLICATE 表模型");
        }
        if ("DUPLICATE".equals(tableModel) && hasExplicitKeyColumns && keyColumns.isEmpty()) {
            throw new IllegalArgumentException("Doris DUPLICATE 模型配置了 KEY 列，但未匹配到任何字段");
        }

        StringBuilder ddl = new StringBuilder("CREATE TABLE IF NOT EXISTS ");
        if (table.getSchema() != null) {
            ddl.append(table.getSchema()).append(".");
        }
        ddl.append(table.isQuoteIdentifiers() ? quoteIdentifier(table.getTable()) : table.getTable().toLowerCase(Locale.ROOT)).append(" (\n");

        // Doris 要求 KEY 列必须是列定义的有序前缀：从第一列开始、顺序一致且连续。
        // 因此把 KEY 列按配置顺序前置，普通列依次后移。
        List<ColumnMeta> orderedColumns = orderColumns(table.columns(), keyColumns);

        for (ColumnMeta col : orderedColumns) {
            String columnDDL = generateColumnDDL(table, col);
            ddl.append("  ").append(columnDDL);

            // 添加列注释
            if (col.getComment() != null && !col.getComment().isEmpty()) {
                ddl.append(" COMMENT '").append(col.getComment().replace("'", "''")).append("'");
            }

            ddl.append(",\n");
        }
        ddl.deleteCharAt(ddl.lastIndexOf(",")); // 没有主键时移除最后一个逗号
        ddl.append(")\n");

        if ("UNIQUE".equals(tableModel) && !keyColumns.isEmpty()) {
            ddl.append("UNIQUE KEY (").append(joinColumnNames(table, keyColumns)).append(")\n");
        } else if ("DUPLICATE".equals(tableModel) && hasExplicitKeyColumns && !keyColumns.isEmpty()) {
            ddl.append("DUPLICATE KEY (").append(joinColumnNames(table, keyColumns)).append(")\n");
        }

        String tableComment = table.getComment();
        if (tableComment != null && !tableComment.isBlank()) {
            ddl.append("COMMENT \"").append(escapePropertyValue(tableComment.trim())).append("\"\n");
        }

        appendPartition(ddl, options);
        appendDistribution(ddl, table, options, keyColumns);
        appendProperties(ddl, table, tableModel, options);

        return ddl.toString();
    }

    /**
     * 输出 Doris 分区子句，位置在 COMMENT 之后、DISTRIBUTED BY 之前。
     *
     * <p>配置值是 {@code PARTITION BY} 之后的完整表达式，由用户按 Doris 语法书写，
     * 例如 {@code RANGE(`dt`) (PARTITION p1 VALUES ...)}；留空则不分区。</p>
     */
    private void appendPartition(StringBuilder ddl, Map<String, String> options) {
        String partitionBy = option(options, OPTION_PARTITION_BY);
        if (partitionBy == null || partitionBy.isEmpty()) {
            return;
        }
        validatePartitionExpression(partitionBy);
        ddl.append("PARTITION BY ").append(partitionBy).append("\n");
    }

    private void validatePartitionExpression(String value) {
        if (value.contains(";") || value.contains("--") || value.contains("/*")) {
            throw new IllegalArgumentException("Doris 分区表达式不能包含 SQL 分隔符或注释：" + value);
        }
    }

    /**
     * 按 KEY 列顺序前置列定义，其余列保持原有相对顺序。
     */
    private List<ColumnMeta> orderColumns(List<ColumnMeta> columns, List<ColumnMeta> keyColumns) {
        if (keyColumns.isEmpty()) {
            return new ArrayList<>(columns);
        }
        Set<String> keyNames = new LinkedHashSet<>();
        for (ColumnMeta key : keyColumns) {
            keyNames.add(key.getName().toLowerCase(Locale.ROOT));
        }
        List<ColumnMeta> ordered = new ArrayList<>(columns.size());
        ordered.addAll(keyColumns);
        for (ColumnMeta column : columns) {
            if (!keyNames.contains(column.getName().toLowerCase(Locale.ROOT))) {
                ordered.add(column);
            }
        }
        return ordered;
    }

    private void appendDistribution(StringBuilder ddl, TableMeta table, Map<String, String> options, List<ColumnMeta> keyColumns) {
        String distributionType = upper(option(options, OPTION_DISTRIBUTION_TYPE));
        if (distributionType == null || distributionType.isEmpty()) {
            distributionType = "HASH";
        }
        if (!"HASH".equals(distributionType) && !"RANDOM".equals(distributionType)) {
            throw new IllegalArgumentException("Doris 分桶方式仅支持 HASH / RANDOM，当前值：" + distributionType);
        }

        if ("RANDOM".equals(distributionType)) {
            ddl.append("DISTRIBUTED BY RANDOM");
        } else {
            List<ColumnMeta> distributionColumns = resolveColumns(table, option(options, OPTION_DISTRIBUTION_COLUMNS), "分桶");
            String distributionColumn;
            if (!distributionColumns.isEmpty()) {
                List<String> names = new ArrayList<>();
                for (ColumnMeta column : distributionColumns) {
                    names.add(table.isQuoteIdentifiers() ? quoteIdentifier(column.getName()) : column.getName().toLowerCase(Locale.ROOT));
                }
                distributionColumn = String.join(", ", names);
            } else if (!keyColumns.isEmpty()) {
                distributionColumn = table.isQuoteIdentifiers()
                    ? quoteIdentifier(keyColumns.get(0).getName())
                    : keyColumns.get(0).getName().toLowerCase(Locale.ROOT);
            } else if (!table.columns().isEmpty()) {
                distributionColumn = table.isQuoteIdentifiers()
                    ? quoteIdentifier(table.columns().get(0).getName())
                    : table.columns().get(0).getName();
            } else {
                distributionColumn = "id"; // 默认使用id作为分布键
            }
            ddl.append("DISTRIBUTED BY HASH(").append(distributionColumn).append(")");
        }

        String buckets = option(options, OPTION_BUCKETS);
        if (buckets == null || buckets.isEmpty()) {
            buckets = "10";
        }
        validateBuckets(buckets);
        ddl.append(" BUCKETS ").append(buckets.toUpperCase(Locale.ROOT)).append("\n");
    }

    private void appendProperties(StringBuilder ddl, TableMeta table, String tableModel, Map<String, String> options) {
        Map<String, String> properties = new LinkedHashMap<>();
        String replicationNum = option(options, OPTION_REPLICATION_NUM);
        properties.put("replication_num", replicationNum == null || replicationNum.isEmpty() ? "1" : replicationNum);
        putIfPresent(properties, "storage_medium", option(options, OPTION_STORAGE_MEDIUM));
        putIfPresent(properties, "storage_cooldown_time", option(options, OPTION_STORAGE_COOLDOWN_TIME));
        putIfPresent(properties, "compression", option(options, OPTION_COMPRESSION));
        putIfPresent(properties, "light_schema_change", option(options, OPTION_LIGHT_SCHEMA_CHANGE));

        String mergeOnWrite = option(options, OPTION_MERGE_ON_WRITE);
        if (mergeOnWrite != null && !mergeOnWrite.isEmpty()) {
            if (!"UNIQUE".equals(tableModel)) {
                throw new IllegalArgumentException("enable_unique_key_merge_on_write 仅适用于 UNIQUE 表模型");
            }
            properties.put("enable_unique_key_merge_on_write", mergeOnWrite.toLowerCase(Locale.ROOT));
        }

        String extraProperties = option(options, OPTION_EXTRA_PROPERTIES);
        if (extraProperties != null && !extraProperties.isEmpty()) {
            parseExtraProperties(extraProperties).forEach(properties::put);
        }

        ddl.append("PROPERTIES (\n");
        int index = 0;
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            if (index > 0) {
                ddl.append(",\n");
            }
            ddl.append("    \"").append(entry.getKey()).append("\" = \"").append(escapePropertyValue(entry.getValue())).append("\"");
            index++;
        }
        ddl.append("\n)");
    }

    private Map<String, String> parseExtraProperties(String raw) {
        Map<String, String> properties = new LinkedHashMap<>();
        for (String line : raw.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int separator = trimmed.indexOf('=');
            if (separator <= 0) {
                throw new IllegalArgumentException("附加 PROPERTIES 需要按 key=value 格式填写，无法解析：" + trimmed);
            }
            String key = unquotePropertyToken(trimmed.substring(0, separator).trim());
            String value = unquotePropertyToken(trimmed.substring(separator + 1).trim());
            if (!PROPERTY_KEY_PATTERN.matcher(key).matches()) {
                throw new IllegalArgumentException("附加 PROPERTIES 的 key 只能包含字母、数字、下划线和点号：" + key);
            }
            properties.put(key, value);
        }
        return properties;
    }

    /**
     * 兼容 Doris 常见的 {@code "key" = "value"} 写法，去掉最外层引号。
     */
    private String unquotePropertyToken(String token) {
        if (token.length() >= 2) {
            char first = token.charAt(0);
            char last = token.charAt(token.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return token.substring(1, token.length() - 1);
            }
        }
        return token;
    }

    private void validateBuckets(String buckets) {
        if ("AUTO".equalsIgnoreCase(buckets)) {
            return;
        }
        try {
            int value = Integer.parseInt(buckets);
            if (value <= 0) {
                throw new NumberFormatException("non-positive");
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Doris 分桶数必须为正整数或 AUTO，当前值：" + buckets);
        }
    }

    /**
     * 解析逗号分隔的列名，并按表列定义匹配（大小写不敏感）。
     */
    private List<ColumnMeta> resolveColumns(TableMeta table, String rawColumnNames, String optionLabel) {
        List<String> names = parseColumnNames(rawColumnNames);
        if (names.isEmpty()) {
            return new ArrayList<>();
        }
        Map<String, ColumnMeta> columnMap = new HashMap<>();
        for (ColumnMeta column : table.columns()) {
            columnMap.put(column.getName().toLowerCase(Locale.ROOT), column);
        }
        List<ColumnMeta> columns = new ArrayList<>();
        for (String name : names) {
            ColumnMeta column = columnMap.get(name.toLowerCase(Locale.ROOT));
            if (column == null) {
                throw new IllegalArgumentException("Doris " + optionLabel + " 列不存在：" + name);
            }
            columns.add(column);
        }
        return columns;
    }

    private List<String> parseColumnNames(String rawColumnNames) {
        List<String> names = new ArrayList<>();
        if (rawColumnNames == null || rawColumnNames.isBlank()) {
            return names;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String name : rawColumnNames.split(",")) {
            String trimmed = name.trim();
            if (!trimmed.isEmpty() && seen.add(trimmed.toLowerCase(Locale.ROOT))) {
                names.add(trimmed);
            }
        }
        return names;
    }

    private String joinColumnNames(TableMeta table, List<ColumnMeta> columns) {
        List<String> names = new ArrayList<>();
        for (ColumnMeta column : columns) {
            names.add(
                table.isQuoteIdentifiers()
                    ? quoteIdentifier(column.getName())
                    : "`" + column.getName().toLowerCase(Locale.ROOT) + "`"
            );
        }
        return String.join(", ", names);
    }

    private void putIfPresent(Map<String, String> properties, String key, String value) {
        if (value != null && !value.isEmpty()) {
            properties.put(key, value);
        }
    }

    private String option(Map<String, String> options, String key) {
        String value = options.get(key);
        return value == null ? null : value.trim();
    }

    private String upper(String value) {
        return value == null ? null : value.toUpperCase(Locale.ROOT);
    }

    private String escapePropertyValue(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    // 生成INSERT语句
    public String generateInsertSQL(TableMeta tableMeta) {
        List<String> columnNames = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            columnNames.add(quoteIdentifier(column.getName()));
        }

        String columns = String.join(", ", columnNames);
        String placeholders = String.join(", ", Collections.nCopies(columnNames.size(), "?"));

        String tableName = qualifiedTableName(tableMeta);

        return String.format("INSERT INTO %s (%s) VALUES (%s)", tableName, columns, placeholders);
    }

    /**
     * 生成 UPSERT 语句。
     *
     * <p>Doris 的 UNIQUE KEY 模型对相同主键执行普通 INSERT 即完成整行覆盖（UPSERT），
     * 且 Doris 2.x 并不支持 MySQL 的 {@code ON DUPLICATE KEY UPDATE} 语法（会直接报
     * ParseException）。CDC 的 UPDATE 事件携带完整 after 镜像，因此这里直接生成 INSERT。</p>
     */
    public String generateUpsertSQL(TableMeta tableMeta) {
        return generateInsertSQL(tableMeta);
    }

    @Override
    public String generateDeleteSQL(TableMeta tableMeta) {
        // 获取表名（包含schema）
        String tableName = qualifiedTableName(tableMeta);

        // 获取主键列
        List<String> primaryKeyColumns = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            if (column.isPrimaryKey()) {
                primaryKeyColumns.add(quoteIdentifier(column.getName()));
            }
        }

        // 生成WHERE条件
        String whereClause;
        if (!primaryKeyColumns.isEmpty()) {
            // 有主键时，使用主键作为WHERE条件
            List<String> whereParts = new ArrayList<>();
            for (String columnName : primaryKeyColumns) {
                whereParts.add(columnName + " = ?");
            }
            whereClause = "WHERE " + String.join(" AND ", whereParts);
        } else {
            // 没有主键时，使用所有列作为WHERE条件
            List<String> whereParts = new ArrayList<>();
            for (ColumnMeta column : tableMeta.columns()) {
                whereParts.add(quoteIdentifier(column.getName()) + " = ?");
            }
            whereClause = "WHERE " + String.join(" AND ", whereParts);
        }

        return String.format("DELETE FROM %s %s", tableName, whereClause);
    }

    // 生成REPLACE语句 - Doris使用REPLACE INTO
    public String generateReplaceSQL(TableMeta tableMeta) {
        List<String> columnNames = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            columnNames.add(quoteIdentifier(column.getName()));
        }

        String columns = String.join(", ", columnNames);
        String placeholders = String.join(", ", Collections.nCopies(columnNames.size(), "?"));

        String tableName = qualifiedTableName(tableMeta);

        return String.format("REPLACE INTO %s (%s) VALUES (%s)", tableName, columns, placeholders);
    }

    private String qualifiedTableName(TableMeta tableMeta) {
        String table = tableMeta.isQuoteIdentifiers() ? quoteIdentifier(tableMeta.getTable()) : tableMeta.getTable();
        return tableMeta.getSchema() != null ? tableMeta.getSchema() + "." + table : table;
    }

    @Override
    public String quoteIdentifier(String identifier) {
        return "`" + (identifier == null ? "" : identifier.replace("`", "``")) + "`";
    }

    public String generateColumnDDL(ColumnMeta column) {
        StringBuilder sb = new StringBuilder();
        // 根据不同类型处理长度定义
        String typeUpper = column.getType().toUpperCase();
        
        if (typeUpper.matches("VARCHAR|CHAR")) {
            // 字符串类型必须明确指定长度
            int length = column.getLength() > 0 ? column.getLength() : getDefaultLength(typeUpper);
            sb.append(column.getType()).append("(").append(length).append(")");
        } else if (typeUpper.matches("DATETIME(V2)?|TIMESTAMP")) {
            // Doris 的 DATETIME 支持 0~6 位小数秒，裸 DATETIME 等价于 DATETIME(0)。
            // 必须按源元数据回填精度，否则 DATETIME(3)/(6) 同步后会被降为秒级。
            // 统一输出 DATETIME：Doris 的 DATETIMEV2 是内部类型名，TIMESTAMP 也不存在。
            sb.append(DorisType.DATETIME.name());
            int scale = Math.min(Math.max(column.getScale(), 0), 6);
            if (scale > 0) {
                sb.append("(").append(scale).append(")");
            }
        } else if (typeUpper.equals("DECIMAL")) {
            // 处理精度和小数位。Doris DECIMAL 最大精度为 38，而 MySQL 最大可到 65，
            // 超限时按 38 截断并将小数位收敛到不超过精度，避免建表报错。
            int precision = column.getPrecision();
            int scale = Math.max(column.getScale(), 0);
            if (precision <= 0) {
                sb.append(column.getType());
            } else {
                int dorisPrecision = Math.min(precision, 38);
                int dorisScale = Math.min(scale, dorisPrecision);
                sb.append(column.getType()).append("(").append(dorisPrecision);
                if (dorisScale <= 0) {
                    sb.append(")");
                } else {
                    sb.append(",").append(dorisScale).append(")");
                }
            }
        } else {
            // 其他类型不添加长度
            sb.append(column.getType());
        }
        
        // 处理非空约束
        if (!column.isNullable()) {
            sb.append(" NOT NULL");
        }
        
        // 不生成默认值：Doris 对默认值语法/版本兼容性较差，源库（如 SQL Server 的 ((0))）
        // 的默认约束定义也不一定能直接转换，自动建表时统一忽略，避免建表失败。
        return String.format("`%s` %s", column.getName().toLowerCase(Locale.ROOT), sb.toString());
    }

    @Override
    public String generateColumnDDL(TableMeta table, ColumnMeta column) {
        String ddl = generateColumnDDL(column);
        if (table == null || !table.isQuoteIdentifiers()) {
            return ddl;
        }
        int suffixIndex = ddl.indexOf("` ", 1);
        if (suffixIndex < 0) {
            return ddl;
        }
        return quoteIdentifier(column.getName()) + ddl.substring(suffixIndex + 1);
    }

    private int getDefaultLength(String type) {
        switch (type.toUpperCase()) {
            case "VARCHAR":
                return 255; // Doris默认varchar长度
            case "CHAR":
                return 1;
            default:
                return 0;
        }
    }

    @Override
    public List<String> getSupportedTypes() {
        List<String> result = new ArrayList<>();
        for (DorisType t : DorisType.values()) {
            result.add(t.name());
        }
        return result;
    }
}