package com.data.metadata.impl;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * StarRocks 类型/DDL 转换器。
 *
 * <p>StarRocks 使用 MySQL 协议，因此继承 {@link MysqlConverter} 复用源值/参数归一化与
 * INSERT/DELETE 语句生成；但 StarRocks 的建表方言与 MySQL 存在差异，不能直接沿用
 * MySQL 建表语句：</p>
 * <ul>
 *   <li>列定义不支持 {@code CHARACTER SET / COLLATE}、{@code ON UPDATE}、表达式默认值；</li>
 *   <li>表级主键/排序键必须写在列定义之后的 {@code PRIMARY KEY / UNIQUE KEY / DUPLICATE KEY}
 *       子句中，且 KEY 列必须位于列定义最前面；</li>
 *   <li>索引定义只支持 {@code INDEX ... USING BITMAP}，不支持 MySQL 的 {@code KEY / UNIQUE KEY /
 *       FULLTEXT KEY}；</li>
 *   <li>需要分桶子句与 PROPERTIES（默认副本数 1，兼容单 BE 环境）。</li>
 * </ul>
 */
public class StarRocksConverter extends MysqlConverter {

    /** 表模型：PRIMARY / UNIQUE / DUPLICATE。 */
    public static final String OPTION_TABLE_MODEL = "starrocks.tableModel";
    /** 逗号分隔的 KEY 列，必须按建表列顺序排列。 */
    public static final String OPTION_KEY_COLUMNS = "starrocks.keyColumns";
    /** 分桶方式：HASH / RANDOM。 */
    public static final String OPTION_DISTRIBUTION_TYPE = "starrocks.distributionType";
    /** 逗号分隔的分桶列，HASH 分桶时生效。 */
    public static final String OPTION_DISTRIBUTION_COLUMNS = "starrocks.distributionColumns";
    /** 分桶数，正整数。 */
    public static final String OPTION_BUCKETS = "starrocks.buckets";
    /** 副本数，默认 1。 */
    public static final String OPTION_REPLICATION_NUM = "starrocks.replicationNum";
    /** 存储介质：SSD / HDD。 */
    public static final String OPTION_STORAGE_MEDIUM = "starrocks.storageMedium";
    /** 存储冷却时间，格式 yyyy-MM-dd HH:mm:ss。 */
    public static final String OPTION_STORAGE_COOLDOWN_TIME = "starrocks.storageCooldownTime";
    /** 压缩算法：LZ4 / ZSTD / ZLIB / SNAPPY。 */
    public static final String OPTION_COMPRESSION = "starrocks.compression";
    /** UNIQUE 模型是否开启 merge on write。 */
    public static final String OPTION_MERGE_ON_WRITE = "starrocks.enableUniqueKeyMergeOnWrite";
    /** 附加 PROPERTIES，多行 key=value。 */
    public static final String OPTION_EXTRA_PROPERTIES = "starrocks.extraProperties";
    /** 分区表达式，原样拼接到 {@code PARTITION BY} 之后。 */
    public static final String OPTION_PARTITION_BY = "starrocks.partitionBy";

    private static final Set<String> SUPPORTED_TABLE_MODELS = Set.of("PRIMARY", "UNIQUE", "DUPLICATE");
    private static final Set<String> SUPPORTED_DISTRIBUTION_TYPES = Set.of("HASH", "RANDOM");

    /** StarRocks VARCHAR 最大长度（字节）。 */
    private static final int STARROCKS_VARCHAR_MAX_LENGTH = 1048576;
    /** StarRocks CHAR 最大长度。 */
    private static final int STARROCKS_CHAR_MAX_LENGTH = 255;
    /** StarRocks VARBINARY 最大长度（字节）。 */
    private static final int STARROCKS_VARBINARY_MAX_LENGTH = 1048576;
    /** UTF-8 中单个字符可能占用的最大字节数（含 emoji 等 4 字节字符）。 */
    private static final int UTF8_BYTES_PER_CHAR = 4;
    /** StarRocks DECIMAL 最大精度。 */
    private static final int STARROCKS_DECIMAL_MAX_PRECISION = 38;
    /**
     * 未声明精度/小数位的 DECIMAL（如 Oracle NUMBER、PostgreSQL NUMERIC）默认小数位。
     *
     * <p>裸 DECIMAL 在 StarRocks 中等价于 DECIMAL(10,0)，会丢失小数部分；参考
     * DuckDBConverter 的约定统一补成 DECIMAL(38,10)。</p>
     */
    private static final int STARROCKS_DECIMAL_DEFAULT_SCALE = 10;

    /** StarRocks 属性 key 支持点号分段（如 dynamic_partition.enable）。 */
    private static final Pattern PROPERTY_KEY_PATTERN = Pattern.compile("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*");

    /**
     * 复用 Doris 的类型映射表：StarRocks 与 Doris 的目标类型体系一致（如无符号整数宽化、
     * TEXT/BLOB 映射为 STRING、TIMESTAMP 映射为 DATETIME、MEDIUMINT 映射为 INT 等）。
     */
    private static final DorisConverter TYPE_MAPPING = new DorisConverter();

    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        return normalizeSourceTargetColumn(columnMeta, normalizeTargetColumn(TYPE_MAPPING.toTargetColumnType(columnMeta)));
    }

    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta, String sourceDbType) {
        // 统一按 StarRocks 的字节长度语义换算源字符长度，不依赖 Doris 的 PG 专用换算，
        // 从而同时覆盖 MySQL / Oracle / PostgreSQL 等各类源库。
        return toTargetColumnType(columnMeta);
    }

    /**
     * 按源类型修正 StarRocks 目标列：
     *
     * <ul>
     *   <li>二进制列（BINARY/VARBINARY/BLOB/BYTEA/RAW）映射为 VARBINARY，保留任意字节；</li>
     *   <li>字符列在源库按字符数声明长度时，按 UTF-8 最多 4 字节/字符放大，避免中文、emoji
     *       写入 StarRocks 时报超长（如 MySQL VARCHAR(100) 写入 60 个中文需要 180 字节）；</li>
     *   <li>无长度的大文本映射为 StarRocks 支持的最大 VARCHAR（1MB）。</li>
     * </ul>
     */
    private ColumnMeta normalizeSourceTargetColumn(ColumnMeta source, ColumnMeta target) {
        if (source == null || target == null) {
            return target;
        }
        String baseType = DatabaseConverter.stripTypeParameters(
            source.getType() == null ? "" : source.getType().trim().toUpperCase(Locale.ROOT)
        );
        if (isBinarySourceType(baseType)) {
            target.setType("VARBINARY");
            int length = source.getLength();
            if (
                ("BINARY".equals(baseType) || "VARBINARY".equals(baseType) || "RAW".equals(baseType)) &&
                length > 0 &&
                length <= STARROCKS_VARBINARY_MAX_LENGTH
            ) {
                target.setLength(length);
            } else {
                target.setLength(0);
            }
            target.setPrecision(-1);
            target.setScale(-1);
            return target;
        }
        if (isCharacterSourceType(baseType)) {
            String targetType = target.getType() == null ? "" : target.getType().trim().toUpperCase(Locale.ROOT);
            if ("VARCHAR".equals(targetType) || "CHAR".equals(targetType)) {
                int length = source.getLength();
                if (length <= 0 || length == Integer.MAX_VALUE) {
                    target.setType("VARCHAR");
                    target.setLength(STARROCKS_VARCHAR_MAX_LENGTH);
                } else {
                    int bytes = (int) Math.min((long) length * UTF8_BYTES_PER_CHAR, STARROCKS_VARCHAR_MAX_LENGTH);
                    if ("CHAR".equals(targetType) && bytes <= STARROCKS_CHAR_MAX_LENGTH) {
                        target.setType("CHAR");
                        target.setLength(Math.max(bytes, 1));
                    } else {
                        target.setType("VARCHAR");
                        target.setLength(bytes);
                    }
                }
            }
        }
        return target;
    }

    private boolean isCharacterSourceType(String baseType) {
        return switch (baseType) {
            case "VARCHAR", "VARCHAR2", "NVARCHAR", "NVARCHAR2", "CHAR", "NCHAR",
                "BPCHAR", "CHARACTER", "CHARACTER VARYING" -> true;
            default -> false;
        };
    }

    private boolean isBinarySourceType(String baseType) {
        return switch (baseType) {
            case "BINARY", "VARBINARY", "TINYBLOB", "BLOB", "MEDIUMBLOB", "LONGBLOB",
                "BYTEA", "RAW", "LONG RAW", "IMAGE", "BINARY VARYING" -> true;
            default -> false;
        };
    }

    private ColumnMeta normalizeTargetColumn(ColumnMeta target) {
        if (target == null) {
            return null;
        }
        // StarRocks 不识别列级字符集/排序规则，也不输出 MySQL 专属默认值、自增等属性。
        target.setCharacterSet(null);
        target.setCollation(null);
        target.setDefaultDefinition(null);
        target.setTypeDefinition(null);
        target.setExtra(null);
        target.setAutoIncrement(false);
        // StarRocks 3.2 及之前版本的 DATETIME 不支持小数秒精度，DDL 中不输出 scale。
        if ("DATETIME".equalsIgnoreCase(target.getType())) {
            target.setScale(0);
        }
        // StarRocks 的 STRING 实际等价于 VARCHAR(65533)，大文本统一使用 1MB 的 VARCHAR。
        if ("STRING".equalsIgnoreCase(target.getType())) {
            target.setType("VARCHAR");
            target.setLength(STARROCKS_VARCHAR_MAX_LENGTH);
        }
        // 未声明精度的 DECIMAL（Oracle NUMBER / PostgreSQL NUMERIC）不能让 StarRocks
        // 退化成默认的 DECIMAL(10,0)，否则小数部分会被截断。
        if ("DECIMAL".equalsIgnoreCase(target.getType()) && target.getPrecision() <= 0) {
            target.setPrecision(STARROCKS_DECIMAL_MAX_PRECISION);
            int scale = target.getScale();
            target.setScale(scale > 0 ? Math.min(scale, STARROCKS_DECIMAL_MAX_PRECISION) : STARROCKS_DECIMAL_DEFAULT_SCALE);
        }
        return target;
    }

    @Override
    public String generateColumnDDL(ColumnMeta column) {
        return generateColumnDDL(column, column.isPrimaryKey());
    }

    private String generateColumnDDL(ColumnMeta column, boolean forceNotNull) {
        String type = column.getType() == null ? "VARCHAR" : column.getType().trim().toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        if ("VARCHAR".equals(type)) {
            int length = column.getLength() > 0 ? column.getLength() : 255;
            if (length > STARROCKS_VARCHAR_MAX_LENGTH) {
                sb.append("STRING");
            } else {
                sb.append("VARCHAR(").append(length).append(")");
            }
        } else if ("CHAR".equals(type)) {
            int length = column.getLength() > 0 ? column.getLength() : 1;
            if (length > STARROCKS_CHAR_MAX_LENGTH) {
                sb.append("VARCHAR(").append(Math.min(length, STARROCKS_VARCHAR_MAX_LENGTH)).append(")");
            } else {
                sb.append("CHAR(").append(length).append(")");
            }
        } else if ("VARBINARY".equals(type)) {
            int length = column.getLength();
            if (length > 0 && length <= STARROCKS_VARBINARY_MAX_LENGTH) {
                sb.append("VARBINARY(").append(length).append(")");
            } else {
                sb.append("VARBINARY");
            }
        } else if ("DECIMAL".equals(type)) {
            int precision = column.getPrecision();
            int scale = column.getScale();
            if (precision <= 0) {
                precision = STARROCKS_DECIMAL_MAX_PRECISION;
                scale = scale > 0 ? Math.min(scale, STARROCKS_DECIMAL_MAX_PRECISION) : STARROCKS_DECIMAL_DEFAULT_SCALE;
            } else {
                precision = Math.min(precision, STARROCKS_DECIMAL_MAX_PRECISION);
                scale = Math.min(Math.max(scale, 0), precision);
            }
            sb.append("DECIMAL(").append(precision);
            if (scale > 0) {
                sb.append(",").append(scale);
            }
            sb.append(")");
        } else {
            sb.append(type);
        }

        if (!column.isNullable() || forceNotNull) {
            sb.append(" NOT NULL");
        }
        String name = column.getName() == null ? "" : column.getName().toLowerCase(Locale.ROOT);
        return "`" + name.replace("`", "``") + "` " + sb;
    }

    @Override
    public String generateColumnDDL(TableMeta table, ColumnMeta column) {
        return renderColumnDDL(table, column, column.isPrimaryKey());
    }

    private String renderColumnDDL(TableMeta table, ColumnMeta column, boolean forceNotNull) {
        String ddl = generateColumnDDL(column, forceNotNull);
        if (table == null || !table.isQuoteIdentifiers()) {
            return ddl;
        }
        int suffixIndex = ddl.indexOf("` ", 1);
        if (suffixIndex < 0) {
            return ddl;
        }
        return quoteIdentifier(column.getName()) + ddl.substring(suffixIndex + 1);
    }

    @Override
    public String generateTableDDL(TableMeta table) {
        Map<String, String> options = table.getOptions() != null ? table.getOptions() : Collections.emptyMap();
        String tableModelOption = upper(option(options, OPTION_TABLE_MODEL));
        boolean hasExplicitKeyColumns = !parseColumnNames(option(options, OPTION_KEY_COLUMNS)).isEmpty();
        boolean hasPrimaryKey = table.columns().stream().anyMatch(ColumnMeta::isPrimaryKey);

        String tableModel;
        if (tableModelOption == null || tableModelOption.isEmpty()) {
            tableModel = hasPrimaryKey ? "PRIMARY" : "DUPLICATE";
        } else if (SUPPORTED_TABLE_MODELS.contains(tableModelOption)) {
            tableModel = tableModelOption;
        } else {
            throw new IllegalArgumentException(
                "StarRocks 表模型仅支持 PRIMARY / UNIQUE / DUPLICATE，当前值：" + tableModelOption
            );
        }

        List<ColumnMeta> keyColumns = resolveColumns(table, option(options, OPTION_KEY_COLUMNS), "KEY");
        if (keyColumns.isEmpty() && ("PRIMARY".equals(tableModel) || "UNIQUE".equals(tableModel))) {
            for (ColumnMeta column : table.columns()) {
                if (column.isPrimaryKey()) {
                    keyColumns.add(column);
                }
            }
        }
        if (("PRIMARY".equals(tableModel) || "UNIQUE".equals(tableModel)) && keyColumns.isEmpty()) {
            throw new IllegalArgumentException("StarRocks " + tableModel + " 模型需要至少一个 KEY 列");
        }
        if ("DUPLICATE".equals(tableModel) && hasExplicitKeyColumns && keyColumns.isEmpty()) {
            throw new IllegalArgumentException("StarRocks DUPLICATE 模型配置了 KEY 列，但未匹配到任何字段");
        }

        String distributionType = upper(option(options, OPTION_DISTRIBUTION_TYPE));
        if (distributionType != null && !distributionType.isEmpty() && !SUPPORTED_DISTRIBUTION_TYPES.contains(distributionType)) {
            throw new IllegalArgumentException("StarRocks 分桶方式仅支持 HASH / RANDOM，当前值：" + distributionType);
        }
        if ("RANDOM".equals(distributionType) && !"DUPLICATE".equals(tableModel)) {
            throw new IllegalArgumentException("StarRocks RANDOM 分桶仅支持 DUPLICATE 表模型");
        }

        StringBuilder ddl = new StringBuilder("CREATE TABLE IF NOT EXISTS ");
        String schema = table.getSchema();
        if (schema != null && !schema.isBlank()) {
            ddl.append(quoteTableIdentifierIfNeeded(schema)).append(".");
        }
        String rawTableName = table.isQuoteIdentifiers()
            ? table.getTable()
            : table.getTable().toLowerCase(Locale.ROOT);
        ddl.append(
            table.isQuoteIdentifiers() ? quoteIdentifier(rawTableName) : quoteTableIdentifierIfNeeded(rawTableName)
        ).append(" (\n");

        // StarRocks 要求 KEY 列必须是列定义的最左前缀，按 KEY 顺序前置其余列。
        List<ColumnMeta> orderedColumns = orderColumns(table.columns(), keyColumns);
        Set<String> keyNames = new LinkedHashSet<>();
        for (ColumnMeta keyColumn : keyColumns) {
            keyNames.add(keyColumn.getName().toLowerCase(Locale.ROOT));
        }
        for (ColumnMeta column : orderedColumns) {
            boolean forceNotNull = keyNames.contains(column.getName().toLowerCase(Locale.ROOT));
            ddl.append("  ").append(renderColumnDDL(table, column, forceNotNull));
            if (column.getComment() != null && !column.getComment().isEmpty()) {
                ddl.append(" COMMENT '").append(column.getComment().replace("'", "''")).append("'");
            }
            ddl.append(",\n");
        }
        ddl.deleteCharAt(ddl.lastIndexOf(","));
        ddl.append(")\n");

        if ("PRIMARY".equals(tableModel)) {
            ddl.append("PRIMARY KEY (").append(joinColumnNames(table, keyColumns)).append(")\n");
        } else if ("UNIQUE".equals(tableModel)) {
            ddl.append("UNIQUE KEY (").append(joinColumnNames(table, keyColumns)).append(")\n");
        } else if (hasExplicitKeyColumns && !keyColumns.isEmpty()) {
            ddl.append("DUPLICATE KEY (").append(joinColumnNames(table, keyColumns)).append(")\n");
        }

        String tableComment = table.getComment();
        if (tableComment != null && !tableComment.isBlank()) {
            ddl.append("COMMENT \"").append(escapePropertyValue(tableComment.trim())).append("\"\n");
        }

        appendPartition(ddl, options);
        appendDistribution(ddl, table, tableModel, options, keyColumns);
        appendProperties(ddl, tableModel, options);

        return ddl.toString();
    }

    private void appendPartition(StringBuilder ddl, Map<String, String> options) {
        String partitionBy = option(options, OPTION_PARTITION_BY);
        if (partitionBy == null || partitionBy.isEmpty()) {
            return;
        }
        if (partitionBy.contains(";") || partitionBy.contains("--") || partitionBy.contains("/*")) {
            throw new IllegalArgumentException("StarRocks 分区表达式不能包含 SQL 分隔符或注释：" + partitionBy);
        }
        ddl.append("PARTITION BY ").append(partitionBy).append("\n");
    }

    private void appendDistribution(
        StringBuilder ddl,
        TableMeta table,
        String tableModel,
        Map<String, String> options,
        List<ColumnMeta> keyColumns
    ) {
        String distributionType = upper(option(options, OPTION_DISTRIBUTION_TYPE));
        if (distributionType == null || distributionType.isEmpty()) {
            distributionType = "HASH";
        }
        if ("RANDOM".equals(distributionType)) {
            ddl.append("DISTRIBUTED BY RANDOM");
        } else {
            List<ColumnMeta> distributionColumns = resolveColumns(
                table,
                option(options, OPTION_DISTRIBUTION_COLUMNS),
                "分桶"
            );
            if (!distributionColumns.isEmpty() && !"DUPLICATE".equals(tableModel)) {
                Set<String> keyNames = new LinkedHashSet<>();
                for (ColumnMeta keyColumn : keyColumns) {
                    keyNames.add(keyColumn.getName().toLowerCase(Locale.ROOT));
                }
                for (ColumnMeta distributionColumn : distributionColumns) {
                    if (!keyNames.contains(distributionColumn.getName().toLowerCase(Locale.ROOT))) {
                        throw new IllegalArgumentException(
                            "StarRocks " + tableModel + " 模型的分桶列必须是 KEY 列：" + distributionColumn.getName()
                        );
                    }
                }
            }
            List<String> names = new ArrayList<>();
            if (!distributionColumns.isEmpty()) {
                for (ColumnMeta column : distributionColumns) {
                    names.add(columnName(table, column));
                }
            } else if (!keyColumns.isEmpty()) {
                names.add(columnName(table, keyColumns.get(0)));
            } else if (!table.columns().isEmpty()) {
                names.add(columnName(table, table.columns().get(0)));
            } else {
                names.add("id");
            }
            ddl.append("DISTRIBUTED BY HASH(").append(String.join(", ", names)).append(")");
        }

        String buckets = option(options, OPTION_BUCKETS);
        if (buckets == null || buckets.isEmpty()) {
            buckets = "10";
        }
        validateBuckets(buckets);
        ddl.append(" BUCKETS ").append(buckets).append("\n");
    }

    private void appendProperties(StringBuilder ddl, String tableModel, Map<String, String> options) {
        Map<String, String> properties = new LinkedHashMap<>();
        String replicationNum = option(options, OPTION_REPLICATION_NUM);
        properties.put("replication_num", replicationNum == null || replicationNum.isEmpty() ? "1" : replicationNum);
        putIfPresent(properties, "storage_medium", option(options, OPTION_STORAGE_MEDIUM));
        putIfPresent(properties, "storage_cooldown_time", option(options, OPTION_STORAGE_COOLDOWN_TIME));
        putIfPresent(properties, "compression", option(options, OPTION_COMPRESSION));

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
            ddl.append("    \"")
                .append(entry.getKey())
                .append("\" = \"")
                .append(escapePropertyValue(entry.getValue()))
                .append("\"");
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
        try {
            int value = Integer.parseInt(buckets);
            if (value <= 0) {
                throw new NumberFormatException("non-positive");
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("StarRocks 分桶数必须为正整数，当前值：" + buckets);
        }
    }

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
                throw new IllegalArgumentException("StarRocks " + optionLabel + " 列不存在：" + name);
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
            names.add(columnName(table, column));
        }
        return String.join(", ", names);
    }

    private String columnName(TableMeta table, ColumnMeta column) {
        return table.isQuoteIdentifiers()
            ? quoteIdentifier(column.getName())
            : quoteIdentifier(column.getName().toLowerCase(Locale.ROOT));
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

    private String quoteTableIdentifierIfNeeded(String identifier) {
        if (identifier == null || identifier.isBlank() || identifier.matches("[A-Za-z0-9_$]+")) {
            return identifier;
        }
        return quoteIdentifier(identifier);
    }

    @Override
    public String quoteIdentifier(String identifier) {
        return "`" + (identifier == null ? "" : identifier.replace("`", "``")) + "`";
    }

    /**
     * StarRocks 的 PRIMARY/UNIQUE KEY 表对相同主键执行 INSERT 即为整行覆盖，
     * 不支持 MySQL 的 {@code REPLACE INTO} 语法。
     */
    @Override
    public String generateUpsertSQL(TableMeta tableMeta) {
        return generateInsertSQL(tableMeta);
    }

    @Override
    public String generateReplaceSQL(TableMeta tableMeta) {
        return generateInsertSQL(tableMeta);
    }

    @Override
    public List<String> getSupportedTypes() {
        return new ArrayList<>(
            List.of(
                "BOOLEAN",
                "TINYINT",
                "SMALLINT",
                "INT",
                "BIGINT",
                "LARGEINT",
                "FLOAT",
                "DOUBLE",
                "DECIMAL",
                "CHAR",
                "VARCHAR",
                "STRING",
                "DATE",
                "DATETIME",
                "JSON",
                "VARBINARY",
                "BITMAP",
                "HLL"
            )
        );
    }
}
