package com.data.metadata.impl;

import com.data.metadata.*;
import com.data.metadata.util.DBUtils;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MysqlConverter implements TypeConverter {

    /** MySQL VARCHAR/CHAR 的常用长度上限；超过该值按 LONGTEXT/LONGBLOB 处理。 */
    private static final int MYSQL_VARCHAR_MAX_LENGTH = 16383;

    /** MySQL 可安全用于 DDL 的字符集/排序规则标识符。 */
    private static final Pattern MYSQL_CHARSET_IDENTIFIER = Pattern.compile("[A-Za-z0-9_]+");

    /** 零日期/零日期时间默认值（含小数秒），用于在 NO_ZERO_DATE 下归一化。 */
    private static final Pattern ZERO_TEMPORAL_DEFAULT = Pattern.compile(
        "(?i)^(\\d{4})-(\\d{2})-(\\d{2})(?:[ T](\\d{2}):(\\d{2}):(\\d{2})(?:\\.\\d+)?)?$"
    );

    /** MySQL 可生成的索引类型；COLUMNAR/SE_SPECIFIC 等专用索引不参与目标建表。 */
    private static final Set<String> SUPPORTED_INDEX_TYPES = Set.of("BTREE", "FULLTEXT", "SPATIAL", "HASH", "RTREE");

    /** information_schema.COLUMNS.COLUMN_TYPE 中的数值类型定义（可带显示宽度/精度和小数位）。 */
    private static final Pattern MYSQL_NUMERIC_TYPE_DEFINITION = Pattern.compile(
        "(?i)^(TINYINT|SMALLINT|MEDIUMINT|INT|INTEGER|BIGINT|DECIMAL|NUMERIC|FLOAT|DOUBLE)" +
        "(?:\\s*\\(\\s*\\d+(?:\\s*,\\s*\\d+)?\\s*\\))?(?:\\s+UNSIGNED)?(?:\\s+ZEROFILL)?$"
    );

    enum MysqlType {
        CHAR,
        VARCHAR,
        TINYTEXT,
        TEXT,
        MEDIUMTEXT,
        LONGTEXT,
        BIT,
        TINYINT,
        SMALLINT,
        MEDIUMINT,
        INT,
        BIGINT,
        FLOAT,
        DOUBLE,
        DECIMAL,
        BINARY,
        VARBINARY,
        TINYBLOB,
        BLOB,
        MEDIUMBLOB,
        LONGBLOB,
        DATE,
        TIME,
        DATETIME,
        BOOLEAN,
        JSON,
    }

    public static HashMap<String, String> commonDataType2ColumnType = new HashMap<>();

    //    public static HashMap<String, String> columnType2CommonDataType = new HashMap<>();

    static {
        DatabaseConverter.register(DBType.MYSQL.name(), new MysqlConverter());

        commonDataType2ColumnType.put(AllDataType.STRING.name(), MysqlType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.CHAR.name(), MysqlType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.BPCHAR.name(), MysqlType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.NCHAR.name(), MysqlType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR.name(), MysqlType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR2.name(), MysqlType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR.name(), MysqlType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR2.name(), MysqlType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.TINYTEXT.name(), MysqlType.TINYTEXT.name());
        commonDataType2ColumnType.put(AllDataType.TEXT.name(), MysqlType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMTEXT.name(), MysqlType.MEDIUMTEXT.name());
        commonDataType2ColumnType.put(AllDataType.LONGTEXT.name(), MysqlType.LONGTEXT.name());
        commonDataType2ColumnType.put(AllDataType.CLOB.name(), MysqlType.LONGTEXT.name());
        commonDataType2ColumnType.put(AllDataType.NCLOB.name(), MysqlType.LONGTEXT.name());
        commonDataType2ColumnType.put(AllDataType.RAW.name(), MysqlType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.BIT.name(), MysqlType.BIT.name());
        commonDataType2ColumnType.put(AllDataType.VARBIT.name(), MysqlType.BIT.name()); // MySQL BIT 多位
        commonDataType2ColumnType.put(AllDataType.TINYINT.name(), MysqlType.TINYINT.name());
        commonDataType2ColumnType.put(AllDataType.SMALLINT.name(), MysqlType.SMALLINT.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMINT.name(), MysqlType.MEDIUMINT.name());
        commonDataType2ColumnType.put(AllDataType.INT.name(), MysqlType.INT.name());
        commonDataType2ColumnType.put(AllDataType.INTEGER.name(), MysqlType.INT.name());
        commonDataType2ColumnType.put(AllDataType.BIGINT.name(), MysqlType.BIGINT.name());
        // DuckDB 整数聚合（SUM 等）返回 HUGEINT，超出 BIGINT 范围，落 MySQL 用 DECIMAL 保精度。
        commonDataType2ColumnType.put("HUGEINT", MysqlType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT.name(), MysqlType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT4.name(), MysqlType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT8.name(), MysqlType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.LONG.name(), MysqlType.LONGTEXT.name());
        commonDataType2ColumnType.put(AllDataType.DOUBLE.name(), MysqlType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.NUMERIC.name(), MysqlType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.NUMBER.name(), MysqlType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.MONEY.name(), MysqlType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.BINARY.name(), MysqlType.BINARY.name());
        commonDataType2ColumnType.put(AllDataType.BYTEA.name(), MysqlType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.BINARY_DOUBLE.name(), MysqlType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.BINARY_FLOAT.name(), MysqlType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.VARBINARY.name(), MysqlType.VARBINARY.name());
        commonDataType2ColumnType.put(AllDataType.TINYBLOB.name(), MysqlType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.BLOB.name(), MysqlType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMBLOB.name(), MysqlType.MEDIUMBLOB.name());
        commonDataType2ColumnType.put(AllDataType.LONGBLOB.name(), MysqlType.LONGBLOB.name());
        commonDataType2ColumnType.put(AllDataType.DATE.name(), MysqlType.DATE.name());
        commonDataType2ColumnType.put(AllDataType.TIME.name(), MysqlType.TIME.name());
        commonDataType2ColumnType.put(AllDataType.DATETIME.name(), MysqlType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP.name(), MysqlType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_6.getName(), MysqlType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIME_WITH_TIME_ZONE.name(), MysqlType.TIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMPTZ.name(), MysqlType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_TIME_ZONE.getName(), MysqlType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_LOCAL_TIME_ZONE.getName(), MysqlType.DATETIME.name());
        commonDataType2ColumnType.put(AllDataType.BOOLEAN.name(), MysqlType.BOOLEAN.name());
        commonDataType2ColumnType.put(AllDataType.BOOL.name(), MysqlType.BOOLEAN.name());
        commonDataType2ColumnType.put(AllDataType.XML.name(), MysqlType.LONGTEXT.name());
        commonDataType2ColumnType.put(AllDataType.JSON.name(), MysqlType.JSON.name());

        commonDataType2ColumnType.put(AllDataType.INTERVAL.name(), MysqlType.VARCHAR.name());

        // SQL Server 物理类型名（JDBC 元数据直接返回的 TYPE_NAME）
        commonDataType2ColumnType.put("SMALLMONEY", MysqlType.DECIMAL.name());
        commonDataType2ColumnType.put("DATETIME2", MysqlType.DATETIME.name());
        commonDataType2ColumnType.put("SMALLDATETIME", MysqlType.DATETIME.name());
        commonDataType2ColumnType.put("TIMESTAMP_NS", MysqlType.DATETIME.name());
        // MySQL 无时区时间类型，用字符串保留原始偏移，避免时区换算丢信息
        commonDataType2ColumnType.put("DATETIMEOFFSET", MysqlType.VARCHAR.name());
        commonDataType2ColumnType.put("TIMESTAMPTZ", MysqlType.VARCHAR.name());
        commonDataType2ColumnType.put("UNIQUEIDENTIFIER", MysqlType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.UUID.name(), MysqlType.VARCHAR.name());
        commonDataType2ColumnType.put("NTEXT", MysqlType.LONGTEXT.name());
        commonDataType2ColumnType.put("IMAGE", MysqlType.LONGBLOB.name());
        commonDataType2ColumnType.put("REAL", MysqlType.FLOAT.name());
        // SQL Server FLOAT 为 8 字节，映射为 DOUBLE 避免精度损失
        commonDataType2ColumnType.put("FLOAT", MysqlType.DOUBLE.name());
        // MySQL 侧用 TINYINT 表示 0/1，避免 BIT 在链路中类型不兼容
        commonDataType2ColumnType.put("BIT", MysqlType.TINYINT.name());
    }

    @Override
    public Object normalizeSourceValue(ColumnMeta column, Object value) {
        // MySQL Connector/J 默认 yearIsDateType=true，YEAR 会读成 java.sql.Date，
        // 下游按 SMALLINT 等数值类型落库时需还原为年份。
        if (value != null && column != null && "YEAR".equalsIgnoreCase(column.getType()) && value instanceof java.util.Date) {
            if (value instanceof java.sql.Date) {
                return ((java.sql.Date) value).toLocalDate().getYear();
            }
            return new java.sql.Date(((java.util.Date) value).getTime()).toLocalDate().getYear();
        }
        return value;
    }

    /**
     * 补齐 information_schema 中才有的原始类型定义（ENUM/SET 成员列表等），
     * 并从 {@code SHOW CREATE TABLE} 中提取默认值原始表达式。
     *
     * <p>MySQL 9.x 的 {@code information_schema.COLUMN_DEFAULT} 对非 ASCII 的表达式
     * 默认值（如 {@code json_object(..., '中文')}）会返回二次编码后的内容，直接用于建表
     * 会改变默认值。{@code SHOW CREATE TABLE} 返回的是可直接执行的原始定义。</p>
     */
    @Override
    public void enrichSourceTableMeta(Connection connection, String schema, String table, TableMeta tableMeta)
        throws SQLException {
        String sql =
            "SELECT COLUMN_NAME, COLUMN_TYPE, EXTRA FROM information_schema.COLUMNS " +
            "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, schema);
            stmt.setString(2, table);
            try (ResultSet rs = stmt.executeQuery()) {
                HashMap<String, String[]> definitions = new HashMap<>();
                while (rs.next()) {
                    definitions.put(rs.getString(1), new String[] { rs.getString(2), rs.getString(3) });
                }
                for (ColumnMeta column : tableMeta.columns()) {
                    String[] definition = definitions.get(column.getName());
                    if (definition != null) {
                        column.setTypeDefinition(definition[0]);
                        column.setExtra(definition[1]);
                    }
                }
            }
        }
        enrichCharacterSets(connection, schema, table, tableMeta);
        enrichDefaultDefinitions(connection, schema, table, tableMeta);
    }

    /**
     * 读取源 MySQL 列的字符集/排序规则。目标库默认字符集可能不同（如源库 utf8、
     * 目标库 utf8mb4），丢失字符集会使索引 key 长度按 4 字节/字符计算并超过 3072 字节。
     */
    private void enrichCharacterSets(Connection connection, String schema, String table, TableMeta tableMeta) {
        String sql =
            "SELECT COLUMN_NAME, CHARACTER_SET_NAME, COLLATION_NAME FROM information_schema.COLUMNS " +
            "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, schema);
            stmt.setString(2, table);
            try (ResultSet rs = stmt.executeQuery()) {
                HashMap<String, String[]> charsets = new HashMap<>();
                while (rs.next()) {
                    String characterSet = rs.getString(2);
                    String collation = rs.getString(3);
                    if (characterSet != null || collation != null) {
                        charsets.put(rs.getString(1), new String[] { characterSet, collation });
                    }
                }
                for (ColumnMeta column : tableMeta.columns()) {
                    String[] charset = charsets.get(column.getName());
                    if (charset == null) {
                        continue;
                    }
                    if (charset[0] != null && !charset[0].isBlank()) {
                        column.setCharacterSet(charset[0].trim());
                    }
                    if (charset[1] != null && !charset[1].isBlank()) {
                        column.setCollation(charset[1].trim());
                    }
                }
            }
        } catch (SQLException e) {
            // 兼容不提供 CHARACTER_SET_NAME/COLLATION_NAME 的 MySQL 协议数据源（如部分 Doris 版本）
        }
    }

    private void enrichDefaultDefinitions(Connection connection, String schema, String table, TableMeta tableMeta)
        throws SQLException {
        String qualifiedTable = "`" + schema.replace("`", "``") + "`.`" + table.replace("`", "``") + "`";
        String createDdl = null;
        try (
            PreparedStatement stmt = connection.prepareStatement("SHOW CREATE TABLE " + qualifiedTable);
            ResultSet rs = stmt.executeQuery()
        ) {
            if (rs.next()) {
                createDdl = rs.getString(2);
            }
        } catch (SQLException e) {
            // SHOW CREATE TABLE 不可用时保留 information_schema 的默认值，不影响迁移
            return;
        }
        if (createDdl == null) {
            return;
        }
        HashMap<String, String> defaults = new HashMap<>();
        for (String rawLine : createDdl.split("\\R")) {
            String line = rawLine.trim();
            if (!line.startsWith("`")) {
                continue;
            }
            int nameEnd = line.indexOf('`', 1);
            if (nameEnd < 0) {
                continue;
            }
            String columnName = line.substring(1, nameEnd);
            String definition = line.substring(nameEnd + 1).trim();
            if (definition.endsWith(",")) {
                definition = definition.substring(0, definition.length() - 1).trim();
            }
            String defaultExpression = extractDefaultExpression(definition);
            if (defaultExpression != null) {
                defaults.put(columnName, defaultExpression);
            }
        }
        for (ColumnMeta column : tableMeta.columns()) {
            String defaultExpression = defaults.get(column.getName());
            if (defaultExpression != null) {
                column.setDefaultDefinition(defaultExpression);
            }
        }
    }

    /**
     * 从单列定义中提取 {@code DEFAULT} 后的原始表达式，遇到顶层
     * {@code ON UPDATE}/{@code AUTO_INCREMENT}/{@code COMMENT} 时停止。
     */
    static String extractDefaultExpression(String definition) {
        if (definition == null) {
            return null;
        }
        int defaultIndex = indexOfKeywordOutsideQuotes(definition, "DEFAULT", 0);
        if (defaultIndex < 0) {
            return null;
        }
        int start = defaultIndex + "DEFAULT".length();
        while (start < definition.length() && Character.isWhitespace(definition.charAt(start))) {
            start++;
        }
        if (start >= definition.length()) {
            return null;
        }
        int end = indexOfTopLevelKeyword(definition, start, "ON UPDATE", "AUTO_INCREMENT", "COMMENT");
        if (end < 0) {
            end = definition.length();
        }
        String expression = definition.substring(start, end).trim();
        return expression.isEmpty() ? null : expression;
    }

    private static int indexOfKeywordOutsideQuotes(String text, String keyword, int fromIndex) {
        boolean inQuote = false;
        for (int i = fromIndex; i <= text.length() - keyword.length(); i++) {
            char c = text.charAt(i);
            if (inQuote) {
                if (c == '\\') {
                    i++;
                } else if (c == '\'') {
                    inQuote = false;
                }
                continue;
            }
            if (c == '\'') {
                inQuote = true;
                continue;
            }
            if (isKeywordAt(text, i, keyword)) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfTopLevelKeyword(String text, int fromIndex, String... keywords) {
        int depth = 0;
        boolean inQuote = false;
        for (int i = fromIndex; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQuote) {
                if (c == '\\') {
                    i++;
                } else if (c == '\'') {
                    inQuote = false;
                }
                continue;
            }
            if (c == '\'') {
                inQuote = true;
                continue;
            }
            if (c == '(') {
                depth++;
                continue;
            }
            if (c == ')') {
                depth = Math.max(0, depth - 1);
                continue;
            }
            if (depth == 0) {
                for (String keyword : keywords) {
                    if (isKeywordAt(text, i, keyword)) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    private static boolean isKeywordAt(String text, int index, String keyword) {
        if (!text.regionMatches(true, index, keyword, 0, keyword.length())) {
            return false;
        }
        boolean leftBoundary = index == 0 || Character.isWhitespace(text.charAt(index - 1));
        int end = index + keyword.length();
        boolean rightBoundary = end == text.length() || Character.isWhitespace(text.charAt(end));
        return leftBoundary && rightBoundary;
    }

    /**
     * 归一化 MySQL 目标写入参数值，兼容源库非严格模式下的非法 ENUM 空串与零日期。
     *
     * <p>源库非严格模式（{@code sql_mode=''}）下允许向 ENUM 列写入不在枚举列表中的值，
     * MySQL 会把它保存为特殊的空字符串 {@code ''}。目标库开启严格模式时，直接写入空串会触发
     * {@code Data truncated for column}。当目标字段为可空 ENUM 且源值为空字符串时，将其转换为
     * {@code NULL} 后再绑定。</p>
     *
     * <p>源库非严格模式下的零日期（{@code 0000-00-00 00:00:00}）在任务 JDBC URL 配置
     * {@code zeroDateTimeBehavior=ROUND} 时会被驱动读成 {@code 0001-01-01 00:00:00}，
     * 该值超出 MySQL 目标列合法范围。写入日期/时间戳列前统一转成 {@code NULL}，
     * 目标列的可空性由 DDL 转换阶段配合放宽。</p>
     */
    @Override
    public Object normalizeParameterValue(ColumnMeta column, Object value) {
        if (column == null) {
            return value;
        }
        if (column.isNullable() && isEnumColumn(column) && value instanceof String && ((String) value).isEmpty()) {
            return null;
        }
        if (isDateOrTimestampColumn(column) && isZeroDateSentinel(value)) {
            return null;
        }
        return value;
    }

    @Override
    public void bindParameter(PreparedStatement statement, int index, ColumnMeta column, Object value) throws SQLException {
        value = normalizeParameterValue(column, value);
        if (value != null) {
            String type = column.getType() == null ? "" : column.getType().toUpperCase().trim();
            if ("BIT".equals(type) || type.startsWith("BIT(")) {
                statement.setBytes(index, toBitBytes(value, column.getLength()));
                return;
            }
            // Connector/J 对 BIGINT UNSIGNED 超出 long 的值以 BigInteger 返回，
            // 用 BigDecimal 下发可避免驱动按有符号 long 截断。
            if (value instanceof BigInteger) {
                statement.setBigDecimal(index, new BigDecimal((BigInteger) value));
                return;
            }
        }
        statement.setObject(index, DBUtils.normalizeParameter(column.getType(), value));
    }

    private static boolean isDateOrTimestampColumn(ColumnMeta column) {
        return isDateOrTimestampTypeName(column.getType()) || isDateOrTimestampTypeName(column.getTypeDefinition());
    }

    private static boolean isDateOrTimestampTypeName(String typeName) {
        if (typeName == null) {
            return false;
        }
        String upper = typeName.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith("DATE") || upper.startsWith("DATETIME") || upper.startsWith("TIMESTAMP");
    }

    /**
     * 判断值是否为 MySQL 零日期/ROUND 转换后的哨兵值（0000-00-00 或 0001-01-01）。
     */
    private static boolean isZeroDateSentinel(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof LocalDateTime) {
            return ((LocalDateTime) value).getYear() <= 1;
        }
        if (value instanceof LocalDate) {
            return ((LocalDate) value).getYear() <= 1;
        }
        if (value instanceof java.sql.Timestamp) {
            return ((java.sql.Timestamp) value).toLocalDateTime().getYear() <= 1;
        }
        if (value instanceof java.sql.Date) {
            return ((java.sql.Date) value).toLocalDate().getYear() <= 1;
        }
        if (value instanceof java.util.Date) {
            return new java.sql.Timestamp(((java.util.Date) value).getTime()).toLocalDateTime().getYear() <= 1;
        }
        if (value instanceof CharSequence) {
            String text = value.toString().trim();
            return text.startsWith("0000-00-00") || text.startsWith("0001-01-01");
        }
        return false;
    }

    /**
     * 判断目标字段是否为 ENUM 类型。
     * <p>部分驱动在 {@code TYPE_NAME} 中直接返回 {@code ENUM}，MySQL 元数据补充后的
     * {@code typeDefinition} 则为完整的 {@code enum('a','b')} 定义，两者都需要识别。</p>
     */
    private static boolean isEnumColumn(ColumnMeta column) {
        if (isEnumTypeName(column.getType())) {
            return true;
        }
        return isEnumTypeName(column.getTypeDefinition());
    }

    private static boolean isEnumTypeName(String typeName) {
        if (typeName == null) {
            return false;
        }
        String upper = typeName.trim().toUpperCase(Locale.ROOT);
        return "ENUM".equals(upper) || upper.startsWith("ENUM(") || upper.startsWith("ENUM ");
    }

    /**
     * DDL 中的库名替换为目标库名，支持 source.t / `source`.`t` 两种写法。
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

    /**
     * MySQL BIT(n) 使用大端字节数组写入；Binlog 的 BitSet 为低位在前。
     */
    private byte[] toBitBytes(Object value, int length) {
        int width = length > 0 ? length : 1;
        if (value instanceof byte[]) {
            return (byte[]) value;
        }
        long number;
        if (value instanceof java.util.BitSet) {
            java.util.BitSet bits = (java.util.BitSet) value;
            number = 0L;
            for (int i = 0; i < Math.min(width, 64); i++) {
                if (bits.get(i)) {
                    number |= 1L << i;
                }
            }
        } else if (value instanceof Number) {
            number = ((Number) value).longValue();
        } else if (value instanceof Boolean) {
            number = ((Boolean) value) ? 1L : 0L;
        } else {
            String text = value.toString().trim();
            number = "true".equalsIgnoreCase(text) || "1".equals(text) ? 1L : 0L;
        }
        int byteCount = Math.max(1, (width + 7) / 8);
        byte[] bytes = new byte[byteCount];
        for (int i = 0; i < byteCount; i++) {
            bytes[i] = (byte) ((number >> (8 * i)) & 0xFF);
        }
        // 转为大端
        byte[] bigEndian = new byte[byteCount];
        for (int i = 0; i < byteCount; i++) {
            bigEndian[i] = bytes[byteCount - 1 - i];
        }
        return bigEndian;
    }

    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        String upperType = columnMeta.getType().toUpperCase();
        String type = commonDataType2ColumnType.get(upperType);
        if (type == null) {
            if (upperType.startsWith("INTERVAL")) {
                type = MysqlType.VARCHAR.name();
                columnMeta.setLength(100);
            } else if (upperType.startsWith("DECIMAL")) {
                type = MysqlType.DECIMAL.name();
            } else if (upperType.startsWith("INT")) {
                type = MysqlType.BIGINT.name();
            } else {
                System.out.println("mysql not found type:" + upperType);
                type = MysqlType.VARCHAR.name();
            }
        }
        if ("NUMBER".equals(upperType) && columnMeta.getScale() <= 0 && columnMeta.getPrecision() <= 38 && columnMeta.getPrecision() > 0) {
            type = MysqlType.BIGINT.name();
        }
        // 超长字符串/二进制列（VARCHAR(MAX)/NVARCHAR(MAX)/VARBINARY(MAX)）映射为 LONGTEXT/LONGBLOB
        if ("VARCHAR".equals(type) || "CHAR".equals(type) || "VARBINARY".equals(type) || "BINARY".equals(type)) {
            int maxLength = MYSQL_VARCHAR_MAX_LENGTH;
            if (columnMeta.getLength() > maxLength) {
                type = ("VARBINARY".equals(type) || "BINARY".equals(type)) ? MysqlType.LONGBLOB.name() : MysqlType.LONGTEXT.name();
            }
        }
        int precision = columnMeta.getPrecision();
        int scale = columnMeta.getScale();
        if ("HUGEINT".equals(upperType)) {
            // HUGEINT 是 128 位整数，MySQL 用 DECIMAL(38,0) 承接，避免退化成字符串列。
            if (precision <= 0) {
                precision = 38;
            }
            if (scale < 0) {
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
        column.setAutoIncrement(columnMeta.isAutoIncrement());
        column.setExtra(columnMeta.getExtra());
        column.setTypeDefinition(columnMeta.getTypeDefinition());
        column.setDefaultDefinition(columnMeta.getDefaultDefinition());
        column.setCharacterSet(columnMeta.getCharacterSet());
        column.setCollation(columnMeta.getCollation());
        return column;
    }

    /**
     * DuckDB 的 {@code VARCHAR} 没有长度概念，JDBC 元数据会返回 {@code COLUMN_SIZE=0}
     * 或 {@link Integer#MAX_VALUE}。不能把它收敛为 {@code VARCHAR(255)}，否则
     * 超过 255 字符的数据会在写入 MySQL 时被截断。这里保留无界语义，映射为可承载
     * 完整数据的 {@code LONGTEXT}。
     */
    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta, String sourceDbType) {
        ColumnMeta target = toTargetColumnType(columnMeta);
        if (columnMeta == null || sourceDbType == null || !"duckdb".equalsIgnoreCase(sourceDbType.trim())) {
            return target;
        }
        String baseType = columnMeta.getType() == null
            ? ""
            : DatabaseConverter.stripTypeParameters(columnMeta.getType().toUpperCase(Locale.ROOT));
        if (("VARCHAR".equals(baseType) || "CHAR".equals(baseType)) && columnMeta.getLength() <= 0) {
            target.setType(MysqlType.LONGTEXT.name());
            target.setLength(0);
        }
        return target;
    }

    //    public String generateColumnDDL(ColumnMeta column) {
    //        return String.format("`%s` %s%s",
    //                column.getName(),
    //                column.getType(),
    //                column.isNullable() ? "" : " NOT NULL");
    //    }

    public String generateTableDDL(TableMeta table) {
        boolean quoted = table.isQuoteIdentifiers();
        StringBuilder ddl = new StringBuilder("CREATE TABLE ");
        String schema = table.getSchema();
        if (schema != null && !schema.isBlank()) {
            ddl.append(quoteTableIdentifierIfNeeded(schema)).append(".");
        }
        String rawTableName = quoted ? table.getTable() : table.getTable().toLowerCase(Locale.ROOT);
        ddl.append(quoted ? quoteIdentifier(rawTableName) : quoteTableIdentifierIfNeeded(rawTableName)).append(" (\n");

        List<String> primaryKeys = new ArrayList<>();

        for (ColumnMeta col : table.columns()) {
            String columnDDL = generateColumnDDL(table, col);
            ddl.append("  ").append(columnDDL);

            // 添加列注释
            if (col.getComment() != null && !col.getComment().isEmpty()) {
                ddl.append(" COMMENT '").append(col.getComment().replace("'", "''")).append("'");
            }

            ddl.append(",\n");

            // 收集主键；MySQL 字段名大小写不敏感，默认与源库定义保持一致
            if (col.isPrimaryKey()) {
                primaryKeys.add(quoteIdentifier(col.getName()));
            }
        }

        // 添加主键与索引约束
        List<String> constraints = new ArrayList<>();
        if (!primaryKeys.isEmpty()) {
            constraints.add("PRIMARY KEY (" + String.join(", ", primaryKeys) + ")");
        }
        for (IndexMeta index : table.getIndexes()) {
            if (index == null || index.getName() == null || "PRIMARY".equalsIgnoreCase(index.getName())) {
                continue;
            }
            if (index.getColumns() == null || index.getColumns().isEmpty()) {
                continue;
            }
            String indexType = index.getType() == null ? "" : index.getType().trim().toUpperCase(Locale.ROOT);
            if (!isSupportedIndexType(indexType)) {
                continue;
            }
            StringBuilder indexDdl;
            if ("FULLTEXT".equals(indexType)) {
                indexDdl = new StringBuilder("FULLTEXT KEY ");
            } else if ("SPATIAL".equals(indexType) || "RTREE".equals(indexType)) {
                indexDdl = new StringBuilder("SPATIAL KEY ");
            } else {
                indexDdl = new StringBuilder(index.isUnique() ? "UNIQUE KEY " : "KEY ");
            }
            // 索引名与索引列名保持源库大小写
            indexDdl.append(quoteIdentifier(index.getName())).append(" (");
            List<String> indexColumns = new ArrayList<>();
            Map<String, Integer> prefixes = index.getColumnPrefixes();
            for (String indexColumn : index.getColumns()) {
                StringBuilder col = new StringBuilder(quoteIdentifier(indexColumn));
                Integer prefixLength = prefixes == null ? null : prefixes.get(indexColumn);
                if (prefixLength != null && prefixLength > 0) {
                    col.append("(").append(prefixLength).append(")");
                }
                indexColumns.add(col.toString());
            }
            indexDdl.append(String.join(", ", indexColumns)).append(")");
            constraints.add(indexDdl.toString());
        }
        if (!constraints.isEmpty()) {
            for (int i = 0; i < constraints.size(); i++) {
                ddl.append("  ").append(constraints.get(i));
                if (i < constraints.size() - 1) {
                    ddl.append(",\n");
                }
            }
        } else {
            ddl.deleteCharAt(ddl.lastIndexOf(",")); // 没有主键/索引时移除最后一个逗号
        }

        ddl.append(")");
        // 添加表注释和存储引擎
//        ddl.append(" ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        if (table.getComment() != null && !table.getComment().isEmpty()) {
            ddl.append(" COMMENT='").append(table.getComment().replace("'", "''")).append("'");
        }

        return ddl.toString();
    }

    // 新增：生成INSERT语句（append模式）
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

    // 新增：生成UPSERT语句（update模式）- MySQL使用ON DUPLICATE KEY UPDATE
    public String generateUpsertSQL(TableMeta tableMeta) {
        return generateReplaceSQL(tableMeta);
        //        List<String> columnNames = new ArrayList<>();
        //        List<String> primaryKeyColumns = new ArrayList<>();
        //
        //        for (ColumnMeta column : tableMeta.columns()) {
        //            columnNames.add("`" + column.getName() + "`");
        //            if (column.isPrimaryKey()) {
        //                primaryKeyColumns.add("`" + column.getName() + "`");
        //            }
        //        }
        //
        //        String columns = String.join(", ", columnNames);
        //        String placeholders = String.join(", ", Collections.nCopies(columnNames.size(), "?"));
        //
        //        String tableName = tableMeta.getSchema() != null ?
        //            tableMeta.getSchema() + "." + tableMeta.getTable() : tableMeta.getTable();
        //
        //        // 如果没有主键，则回退到普通INSERT
        //        if (primaryKeyColumns.isEmpty()) {
        //            return String.format("INSERT INTO %s (%s) VALUES (%s)", tableName, columns, placeholders);
        //        }
        //
        //        // 生成UPDATE部分
        //        List<String> updateParts = new ArrayList<>();
        //        for (String columnName : columnNames) {
        //            updateParts.add(columnName + " = VALUES(" + columnName + ")");
        //        }
        //
        //        return String.format("INSERT INTO %s (%s) VALUES (%s) ON DUPLICATE KEY UPDATE %s",
        //            tableName, columns, placeholders, String.join(", ", updateParts));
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

    // 新增：生成REPLACE语句（replace模式）- MySQL使用REPLACE INTO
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
        String table = quoteTableIdentifierIfNeeded(tableMeta.getTable());
        if (tableMeta.isQuoteIdentifiers()) {
            table = quoteIdentifier(tableMeta.getTable());
        }
        String schema = tableMeta.getSchema();
        return schema == null || schema.isBlank() ? table : quoteTableIdentifierIfNeeded(schema) + "." + table;
    }

    /**
     * 仅对无法安全裸写的标识符加反引号，保持既有 {@code schema.table} SQL 形式不变；
     * 数据库名含连字符（如 {@code ry-vue}）时必须引用，否则会被 MySQL 解析成减法表达式。
     */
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

    public String generateColumnDDL(ColumnMeta column) {
        StringBuilder sb = new StringBuilder();
        // 根据不同类型处理长度定义
        String typeUpper = column.getType().toUpperCase();
        String numericTypeDefinition = preservedNumericTypeDefinition(column);
        if (numericTypeDefinition != null) {
            // MySQL 源库的数值类型保留 COLUMN_TYPE 原始定义，例如 TINYINT(1)、
            // FLOAT(10,2)、INT UNSIGNED，避免显示宽度/小数位/无符号属性丢失。
            sb.append(numericTypeDefinition);
        } else if (typeUpper.matches("VARCHAR|CHAR|VARBINARY|BINARY|BIT")) {
            // 这些类型必须明确指定长度
            int length = column.getLength() > 0 && column.getLength() <= 16383 ? column.getLength() : getDefaultLength(typeUpper);
            sb.append(column.getType()).append("(").append(length).append(")");
        } else if (typeUpper.matches("DATETIME|TIMESTAMP|TIME")) {
            sb.append(typeUpper);
            int scale = Math.min(Math.max(column.getScale(), 0), 6);
            if (scale > 0) {
                sb.append("(").append(scale).append(")");
            }
        } else if ("TINYINT".equals(typeUpper) && column.getLength() == 1) {
            // 保留 MySQL 的 TINYINT(1) 语义，避免被当成 BIT(1)
            sb.append("TINYINT(1)");
        } else if (typeUpper.matches("DECIMAL|NUMERIC")) {
            // 处理精度和小数位
            if (column.getPrecision() <= 0) {
                sb.append(column.getType());
            } else {
                sb.append(column.getType()).append("(").append(column.getPrecision());
                if (column.getScale() < 0) {
                    sb.append(")");
                } else {
                    sb.append(",").append(column.getScale()).append(")");
                }
            }
        } else if ("ENUM".equals(typeUpper) || "SET".equals(typeUpper)) {
            // ENUM/SET 必须带成员列表；拿不到 COLUMN_TYPE 时退化为 VARCHAR，避免生成非法 DDL
            sb.append(column.getTypeDefinition() != null ? column.getTypeDefinition() : "VARCHAR(255)");
        } else {
            // 其他类型不添加长度（如TEXT/BLOB等）
            sb.append(column.getType());
        }
        if (supportsColumnCharacterSet() && supportsCharacterSet(typeUpper)) {
            // 保留 MySQL 源列字符集/排序规则，避免目标默认 utf8mb4 扩大索引 key 长度
            String characterSet = safeCharsetIdentifier(column.getCharacterSet());
            if (characterSet != null) {
                sb.append(" CHARACTER SET ").append(characterSet);
            }
            String collation = safeCharsetIdentifier(column.getCollation());
            if (collation != null) {
                sb.append(" COLLATE ").append(collation);
            }
        }
        // 默认值：优先使用 SHOW CREATE TABLE 中可直接执行的原始表达式，
        // 回退到按 COLUMN_DEF 还原（跨库来源时没有原始表达式）。
        String defaultClause = column.getDefaultDefinition();
        if (defaultClause == null) {
            defaultClause = formatDefaultValue(column);
        }
        // 目标 MySQL 8.4 启用 NO_ZERO_DATE/NO_ZERO_IN_DATE，而源库非严格模式下可能保存
        // 零日期/零日期时间。任务 JDBC URL 的 zeroDateTimeBehavior=ROUND 会将其读成
        // 0001-01-01 00:00:00，写入时会被归一化为 NULL。因此源端非空的
        // DATE/DATETIME/TIMESTAMP 列在目标端均需要允许 NULL（包括带 CURRENT_TIMESTAMP
        // 等正常默认值的列，零日期仍可能由显式写入产生），避免写入时触发非空约束。
        boolean zeroDateDefault = isZeroDateTemporalType(typeUpper) && isZeroDateDefault(defaultClause);
        boolean zeroDateCompatible = isZeroDateTemporalType(typeUpper) && !column.isNullable();
        if (zeroDateDefault) {
            defaultClause = "NULL";
        }
        // 非空约束
        if (!column.isNullable() && !zeroDateCompatible) {
            sb.append(" NOT NULL");
        } else if ("TIMESTAMP".equals(typeUpper)) {
            // MySQL 在 explicit_defaults_for_timestamp=OFF 时，未显式声明 NULL 的
            // TIMESTAMP 会隐式变成 NOT NULL，导致 "DEFAULT NULL" 建表报
            // Invalid default value。可空 TIMESTAMP 必须显式输出 NULL。
            sb.append(" NULL");
        }
        if (defaultClause != null) {
            sb.append(" DEFAULT ").append(defaultClause);
        }
        // ON UPDATE CURRENT_TIMESTAMP(n)
        String onUpdate = onUpdateClause(column);
        if (onUpdate != null) {
            sb.append(" ON UPDATE ").append(onUpdate);
        }
        // 自增属性（仅限整数类型）
        if (column.isAutoIncrement() && isIntegerType(typeUpper)) {
            sb.append(" AUTO_INCREMENT");
        }

        return String.format("`%s` %s", column.getName() == null ? "" : column.getName().replace("`", "``"), sb.toString());
    }

    private static boolean isSupportedIndexType(String indexType) {
        if (indexType == null || indexType.isBlank()) {
            // 通用 JDBC 元数据未携带索引类型时保留既有普通 KEY 行为
            return true;
        }
        return SUPPORTED_INDEX_TYPES.contains(indexType.trim().toUpperCase(Locale.ROOT));
    }

    /**
     * 目标方言是否支持列级 {@code CHARACTER SET / COLLATE} 子句。
     *
     * <p>MySQL 方言支持；继承自 MySQL 但语法不同的目标（如 SQLite）需覆盖为 {@code false}。</p>
     */
    protected boolean supportsColumnCharacterSet() {
        return true;
    }

    private static boolean supportsCharacterSet(String typeUpper) {
        return (
            "CHAR".equals(typeUpper) ||
            "VARCHAR".equals(typeUpper) ||
            "ENUM".equals(typeUpper) ||
            "SET".equals(typeUpper) ||
            typeUpper.endsWith("TEXT")
        );
    }

    private static String safeCharsetIdentifier(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || !MYSQL_CHARSET_IDENTIFIER.matcher(trimmed).matches()) {
            return null;
        }
        return trimmed;
    }

    /**
     * 判断默认值是否为 MySQL 零日期（如 {@code '0000-00-00 00:00:00'}）或含零月/零日。
     */
    private static boolean isZeroDateDefault(String clause) {
        if (clause == null) {
            return false;
        }
        String value = clause.trim();
        while (value.startsWith("(") && value.endsWith(")") && value.length() >= 2) {
            value = value.substring(1, value.length() - 1).trim();
        }
        if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
            value = value.substring(1, value.length() - 1).trim();
        }
        Matcher matcher = ZERO_TEMPORAL_DEFAULT.matcher(value);
        if (!matcher.matches()) {
            return false;
        }
        int year = Integer.parseInt(matcher.group(1));
        int month = Integer.parseInt(matcher.group(2));
        int day = Integer.parseInt(matcher.group(3));
        return year == 0 || month == 0 || day == 0;
    }

    /**
     * 从 MySQL 的 COLUMN_TYPE 中提取可安全复用的数值类型定义。
     *
     * <p>仅接受标准 MySQL 数值类型及其可选的 (M)/(M,D)、UNSIGNED、ZEROFILL，
     * 避免把其他数据库的原始类型定义直接带入 MySQL DDL。
     */
    private String preservedNumericTypeDefinition(ColumnMeta column) {
        String definition = column.getTypeDefinition();
        if (definition == null) {
            return null;
        }
        String trimmed = definition.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return MYSQL_NUMERIC_TYPE_DEFINITION.matcher(trimmed).matches() ? trimmed : null;
    }

    /**
     * 还原 MySQL 默认值。{@code DatabaseMetaData.getColumns} 的 {@code COLUMN_DEF}
     * 对字符串默认值返回不带引号的原始值（如 {@code hello}），对表达式默认值返回
     * {@code CURRENT_TIMESTAMP(6)} / {@code json_object(...)}，必须按列类型分别处理。
     */
    private String formatDefaultValue(ColumnMeta column) {
        String raw = column.getDefaultValue();
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            // 字符串列的空串默认值在 COLUMN_DEF 中表现为空串
            return isQuotedLiteralType(column.getType()) ? "''" : null;
        }
        if ("NULL".equalsIgnoreCase(value)) {
            return null;
        }
        // Connector/J 对表达式默认值中的单引号会返回 \' 转义形式，DDL 中需要还原为 '
        value = value.replace("\\'", "'");
        String type = column.getType() == null ? "" : column.getType().toUpperCase(Locale.ROOT);
        boolean generated =
            column.getExtra() != null && column.getExtra().toUpperCase(Locale.ROOT).contains("DEFAULT_GENERATED");
        // 二进制字面量，如 b'10101010' / 0xCAFEBABE
        if (value.regionMatches(true, 0, "b'", 0, 2) || value.regionMatches(true, 0, "0x", 0, 2)) {
            return value;
        }
        if (generated) {
            if (isTemporalType(type) && isTemporalFunction(value)) {
                return value;
            }
            // MySQL 8.0.13+ 的表达式默认值需要括号
            return value.startsWith("(") ? value : "(" + value + ")";
        }
        if (isLobOrJson(type)) {
            // TEXT/BLOB/JSON 的字符串默认值必须使用表达式默认值语法
            return "(" + quoteLiteral(value) + ")";
        }
        if (isQuotedLiteralType(type)) {
            return quoteLiteral(value);
        }
        // 数值、YEAR 等直接使用
        return value;
    }

    private String onUpdateClause(ColumnMeta column) {
        if (column.getExtra() == null) {
            return null;
        }
        Matcher matcher = Pattern
            .compile("(?i)on update\\s+(current_timestamp(?:\\(\\d+\\))?)")
            .matcher(column.getExtra());
        return matcher.find() ? matcher.group(1) : null;
    }

    private static boolean isTemporalFunction(String value) {
        String upper = value.toUpperCase(Locale.ROOT);
        return (
            upper.startsWith("CURRENT_TIMESTAMP") ||
            upper.startsWith("CURRENT_DATE") ||
            upper.startsWith("CURRENT_TIME") ||
            upper.startsWith("LOCALTIME") ||
            upper.startsWith("LOCALTIMESTAMP") ||
            upper.startsWith("NOW(")
        );
    }

    private static boolean isQuotedLiteralType(String type) {
        String upper = type == null ? "" : type.toUpperCase(Locale.ROOT);
        return (
            upper.startsWith("CHAR") ||
            upper.startsWith("VARCHAR") ||
            upper.startsWith("ENUM") ||
            upper.startsWith("SET") ||
            upper.startsWith("BINARY") ||
            upper.startsWith("VARBINARY") ||
            upper.startsWith("DATE") ||
            upper.startsWith("TIME") ||
            upper.startsWith("DATETIME") ||
            upper.startsWith("TIMESTAMP")
        );
    }

    private static boolean isLobOrJson(String type) {
        String upper = type == null ? "" : type.toUpperCase(Locale.ROOT);
        return (
            upper.startsWith("TINYTEXT") ||
            upper.startsWith("TEXT") ||
            upper.startsWith("MEDIUMTEXT") ||
            upper.startsWith("LONGTEXT") ||
            upper.startsWith("TINYBLOB") ||
            upper.startsWith("BLOB") ||
            upper.startsWith("MEDIUMBLOB") ||
            upper.startsWith("LONGBLOB") ||
            "JSON".equals(upper)
        );
    }

    private static boolean isTemporalType(String type) {
        String upper = type == null ? "" : type.toUpperCase(Locale.ROOT);
        return (
            upper.startsWith("DATE") ||
            upper.startsWith("TIME") ||
            upper.startsWith("DATETIME") ||
            upper.startsWith("TIMESTAMP")
        );
    }

    /**
     * 判断列类型是否可能出现源库零日期（DATE/DATETIME/TIMESTAMP）。
     * TIME 的 00:00:00 是合法值，不在此范围内。
     */
    private static boolean isZeroDateTemporalType(String type) {
        String upper = type == null ? "" : type.toUpperCase(Locale.ROOT);
        return (
            upper.startsWith("DATE") ||
            upper.startsWith("DATETIME") ||
            upper.startsWith("TIMESTAMP")
        );
    }

    private static boolean isIntegerType(String type) {
        String upper = type == null ? "" : type.toUpperCase(Locale.ROOT);
        return (
            upper.startsWith("TINYINT") ||
            upper.startsWith("SMALLINT") ||
            upper.startsWith("MEDIUMINT") ||
            upper.startsWith("INT") ||
            upper.startsWith("BIGINT")
        );
    }

    private static String quoteLiteral(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
    }

    @Override
    public String generateColumnDDL(TableMeta table, ColumnMeta column) {
        String ddl = generateColumnDDL(column);
        if (table == null || !table.isQuoteIdentifiers()) {
            return ddl;
        }
        // 引用模式下按调用方给定名称原样输出，仅替换字段名前缀
        int suffixIndex = ddl.indexOf("` ", 1);
        if (suffixIndex < 0) {
            return ddl;
        }
        return quoteIdentifier(column.getName()) + ddl.substring(suffixIndex + 1);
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
        for (MysqlType t : MysqlType.values()) {
            result.add(t.name());
        }
        return result;
    }
}