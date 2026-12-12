package com.data.metadata.impl;

import com.data.metadata.*;
import com.data.metadata.util.DBUtils;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

public class OracleConverter implements TypeConverter {

    /** Oracle VARCHAR2(n) 默认按字节计量，标准模式最大 4000 字节。 */
    private static final int ORACLE_VARCHAR2_MAX_BYTES = 4000;
    /** Oracle CHAR(n) 默认按字节计量，标准模式最大 2000 字节。 */
    private static final int ORACLE_CHAR_MAX_BYTES = 2000;
    /** Oracle RAW(n) 最大 2000 字节。 */
    private static final int ORACLE_RAW_MAX_BYTES = 2000;
    /** Oracle NUMBER(p,s) 精度上限为 38。 */
    private static final int ORACLE_NUMBER_MAX_PRECISION = 38;
    /** MySQL utf8mb4 每个字符最多占 4 字节。 */
    private static final int MYSQL_UTF8MB4_BYTES_PER_CHAR = 4;

    enum OracleType {
        VARCHAR2,
        NVARCHAR2,
        CHAR,
        NCHAR,
        NUMBER,
        INT,
        FLOAT,
        DOUBLE,
        DATE,
        TIMESTAMP,
        TIMESTAMP_WITH_TIME_ZONE,
        TIMESTAMP_WITH_LOCAL_TZ,
        INTERVAL_YEAR_TO_MONTH,
        INTERVAL_DAY_TO_SECOND,
        BLOB,
        CLOB,
        NCLOB,
        BFILE,
        RAW,
        LONG,
        LONG_RAW,
        ROWID,
        UROWID,
        XMLTYPE,
    }

    public static HashMap<String, String> commonDataType2ColumnType = new HashMap<>();

    static {
        DatabaseConverter.register(DBType.ORACLE.name(), new OracleConverter());

        // 数值类型映射
        commonDataType2ColumnType.put(AllDataType.TINYINT.name(), OracleType.INT.name());
        commonDataType2ColumnType.put(AllDataType.SMALLINT.name(), OracleType.INT.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMINT.name(), OracleType.INT.name());
        commonDataType2ColumnType.put(AllDataType.INT.name(), OracleType.INT.name());
        commonDataType2ColumnType.put(AllDataType.INTEGER.name(), OracleType.INT.name());
        commonDataType2ColumnType.put(AllDataType.BIGINT.name(), OracleType.INT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT.name(), OracleType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT4.name(), OracleType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT8.name(), OracleType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.DOUBLE.name(), OracleType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.DECIMAL.name(), OracleType.NUMBER.name());
        commonDataType2ColumnType.put(AllDataType.NUMERIC.name(), OracleType.NUMBER.name());
        commonDataType2ColumnType.put(AllDataType.MONEY.name(), OracleType.NUMBER.name());

        // 字符类型
        commonDataType2ColumnType.put(AllDataType.CHAR.name(), OracleType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.BPCHAR.name(), OracleType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.NCHAR.name(), OracleType.NCHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR.name(), OracleType.VARCHAR2.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR2.name(), OracleType.VARCHAR2.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR.name(), OracleType.NVARCHAR2.name());
        commonDataType2ColumnType.put(AllDataType.TINYTEXT.name(), OracleType.CLOB.name());
        commonDataType2ColumnType.put(AllDataType.TEXT.name(), OracleType.CLOB.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMTEXT.name(), OracleType.CLOB.name());
        commonDataType2ColumnType.put(AllDataType.LONGTEXT.name(), OracleType.CLOB.name());
        commonDataType2ColumnType.put(AllDataType.CLOB.name(), OracleType.CLOB.name());
        commonDataType2ColumnType.put(AllDataType.NCLOB.name(), OracleType.NCLOB.name());

        // 二进制类型
        commonDataType2ColumnType.put(AllDataType.BINARY.name(), OracleType.RAW.name());
        commonDataType2ColumnType.put(AllDataType.BYTEA.name(), OracleType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.VARBINARY.name(), OracleType.RAW.name());
        commonDataType2ColumnType.put(AllDataType.TINYBLOB.name(), OracleType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.BLOB.name(), OracleType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMBLOB.name(), OracleType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.LONGBLOB.name(), OracleType.BLOB.name());

        commonDataType2ColumnType.put(AllDataType.BIT.name(), OracleType.RAW.name());

        // 时间类型
        commonDataType2ColumnType.put(AllDataType.DATE.name(), OracleType.DATE.name());
        commonDataType2ColumnType.put(AllDataType.DATETIME.name(), OracleType.DATE.name());
        commonDataType2ColumnType.put(AllDataType.TIME.name(), OracleType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP.name(), OracleType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMPTZ.name(), OracleType.TIMESTAMP_WITH_TIME_ZONE.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_TIME_ZONE.name(), OracleType.TIMESTAMP_WITH_TIME_ZONE.name());
        commonDataType2ColumnType.put(
            AllDataType.TIMESTAMP_WITH_LOCAL_TIME_ZONE.name(),
            OracleType.TIMESTAMP_WITH_LOCAL_TZ.name()
        );

        commonDataType2ColumnType.put(AllDataType.INTERVAL.name(), OracleType.VARCHAR2.name());
        // 其他类型
        commonDataType2ColumnType.put(AllDataType.BOOLEAN.name(), OracleType.NUMBER.name() + "(1)");
        commonDataType2ColumnType.put(AllDataType.XML.name(), OracleType.XMLTYPE.name());
        commonDataType2ColumnType.put(AllDataType.JSON.name(), OracleType.CLOB.name());
    }

    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        String upperType = columnMeta.getType().toUpperCase();
        // DuckDB 等驱动返回的类型名会带精度，如 DECIMAL(18,4)、TIMESTAMP(6)；
        // 查表前先去掉参数，否则会落入 unknown 分支退化成 VARCHAR2。
        // 但带时区的类型不能简单截断，否则会丢掉 WITH TIME ZONE 语义。
        String baseType;
        if (upperType.contains("WITH LOCAL TIME ZONE")) {
            baseType = "TIMESTAMP_WITH_LOCAL_TIME_ZONE";
        } else if (upperType.contains("WITH TIME ZONE")) {
            baseType = "TIMESTAMP_WITH_TIME_ZONE";
        } else {
            baseType = DatabaseConverter.stripTypeParameters(upperType);
        }
        String type = commonDataType2ColumnType.get(baseType);
        if (type == null) {
            System.out.println("oracle not found type:" + upperType);
            type = OracleType.VARCHAR2.name();
        }
        ColumnMeta column = new ColumnMeta(columnMeta.getName(), type);
        column.setLength(columnMeta.getLength());
        column.setPrecision(columnMeta.getPrecision());
        column.setScale(columnMeta.getScale());
        column.setNullable(columnMeta.isNullable());
        column.setDefaultValue(columnMeta.getDefaultValue());
        column.setComment(columnMeta.getComment());
        column.setPrimaryKey(columnMeta.isPrimaryKey());
        // 兜底修正目标类型自身在 Oracle 中的长度/精度上限，避免源库类型上下文丢失时生成非法 DDL。
        applyOracleTypeBounds(column);
        return column;
    }

    /**
     * 按 Oracle 的硬性上限修正列类型：
     *
     * <ul>
     *   <li>{@code VARCHAR2/NVARCHAR2} 超过 4000 字节、{@code CHAR/NCHAR} 超过 2000 字节时降级；</li>
     *   <li>{@code RAW} 超过 2000 字节时降级为 {@code BLOB}；</li>
     *   <li>{@code NUMBER} 精度超过 38 时截断到 38，小数位不超过精度。</li>
     * </ul>
     */
    private void applyOracleTypeBounds(ColumnMeta column) {
        String type = column.getType();
        if (type == null) {
            return;
        }
        String typeUpper = type.toUpperCase();

        if (typeUpper.startsWith(OracleType.NUMBER.name()) || typeUpper.startsWith("DECIMAL")) {
            if (column.getPrecision() > ORACLE_NUMBER_MAX_PRECISION) {
                column.setPrecision(ORACLE_NUMBER_MAX_PRECISION);
            }
            if (column.getScale() > 0) {
                int precision = column.getPrecision();
                if (precision > 0 && column.getScale() > precision) {
                    column.setScale(precision);
                } else if (column.getScale() > ORACLE_NUMBER_MAX_PRECISION) {
                    column.setScale(ORACLE_NUMBER_MAX_PRECISION);
                }
            }
            return;
        }

        if (OracleType.VARCHAR2.name().equals(typeUpper) || OracleType.NVARCHAR2.name().equals(typeUpper)) {
            if (column.getLength() > ORACLE_VARCHAR2_MAX_BYTES) {
                fallbackToClobOrMaxVarchar2(column);
            }
            return;
        }

        if (OracleType.CHAR.name().equals(typeUpper) || OracleType.NCHAR.name().equals(typeUpper)) {
            int length = column.getLength();
            if (length > ORACLE_CHAR_MAX_BYTES && length <= ORACLE_VARCHAR2_MAX_BYTES) {
                column.setType(OracleType.VARCHAR2.name());
            } else if (length > ORACLE_VARCHAR2_MAX_BYTES) {
                fallbackToClobOrMaxVarchar2(column);
            }
            return;
        }

        if (OracleType.RAW.name().equals(typeUpper) && column.getLength() > ORACLE_RAW_MAX_BYTES) {
            if (column.isPrimaryKey()) {
                // BLOB 不能作为主键，主键列回退到 RAW 上限。
                column.setLength(ORACLE_RAW_MAX_BYTES);
            } else {
                column.setType(OracleType.BLOB.name());
                column.setLength(0);
            }
        }
    }

    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta, String sourceDbType) {
        ColumnMeta target = toTargetColumnType(columnMeta);
        if (PgCharacterLengthSupport.isCharacterSourceType(columnMeta.getType())) {
            if (PgCharacterLengthSupport.isCharacterLengthSource(sourceDbType)) {
                widenCharacterLengthToUtf8Bytes(target, PgCharacterLengthSupport.UTF8_BYTES_PER_CHAR);
            } else if (isMysql(sourceDbType)) {
                // MySQL 的 VARCHAR(n)/CHAR(n) 中 n 是字符数，Oracle 默认按字节计量；
                // utf8mb4 下每字符最多 4 字节，必须放大后再落 DDL，否则中文数据会触发 ORA-12899。
                widenCharacterLengthToUtf8Bytes(target, MYSQL_UTF8MB4_BYTES_PER_CHAR);
            }
        }
        return target;
    }

    private static boolean isMysql(String sourceDbType) {
        return sourceDbType != null && "mysql".equals(sourceDbType.trim().toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Oracle 的 {@code DATE} 同时保存日期和时分秒。通用归一化会把 DATE 截断为
     * {@link java.time.LocalDate}，导致 Oracle → Oracle 迁移静默丢失时间部分；
     * 这里对 DATE 目标列保留完整时间，仍以 {@link Timestamp} 绑定。
     */
    @Override
    public void bindParameter(PreparedStatement statement, int index, ColumnMeta column, Object value) throws SQLException {
        String type = column == null || column.getType() == null ? "" : column.getType().toUpperCase(Locale.ROOT).trim();
        if ("DATE".equals(type) && value != null) {
            Timestamp timestamp = toTimestamp(value);
            if (timestamp != null) {
                statement.setTimestamp(index, timestamp);
                return;
            }
        }
        statement.setObject(index, DBUtils.normalizeParameter(column == null ? null : column.getType(), value));
    }

    /**
     * 把常见日期/日期时间对象转换为 {@link Timestamp}；无法安全转换时返回 {@code null}。
     */
    private Timestamp toTimestamp(Object value) {
        if (value instanceof Timestamp) {
            return (Timestamp) value;
        }
        if (value instanceof LocalDateTime) {
            return Timestamp.valueOf((LocalDateTime) value);
        }
        if (value instanceof OffsetDateTime) {
            return Timestamp.from(((OffsetDateTime) value).toInstant());
        }
        if (value instanceof java.sql.Date) {
            return new Timestamp(((java.sql.Date) value).getTime());
        }
        if (value instanceof java.util.Date) {
            return new Timestamp(((java.util.Date) value).getTime());
        }
        if (value instanceof CharSequence) {
            String text = value.toString().trim();
            if (text.isEmpty()) {
                return null;
            }
            try {
                return Timestamp.valueOf(DBUtils.parseDateTime(text));
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * 把按字符数声明的长度扩大为 Oracle 默认的字节长度。
     *
     * <ul>
     *   <li>{@code VARCHAR(n)} -> {@code VARCHAR2(n*bytesPerChar)}，超过 4000 字节降级为 {@code CLOB}；</li>
     *   <li>{@code CHAR(n)} -> {@code CHAR(n*bytesPerChar)}，超过 2000 字节降级为 {@code VARCHAR2}，
     *       超过 4000 字节降级为 {@code CLOB}；</li>
     *   <li>无长度限制的 {@code varchar} 使用 {@code CLOB}，主键列回退为
     *       {@code VARCHAR2(4000)}（CLOB 不能作为主键）。</li>
     * </ul>
     *
     * @param bytesPerChar 源库单个字符在 UTF-8 下可能占用的最大字节数
     */
    private void widenCharacterLengthToUtf8Bytes(ColumnMeta column, int bytesPerChar) {
        if (OracleType.CHAR.name().equals(column.getType())) {
            int charLength = column.getLength() > 0 ? column.getLength() : 1;
            long bytes = (long) charLength * bytesPerChar;
            if (bytes <= ORACLE_CHAR_MAX_BYTES) {
                column.setLength((int) bytes);
            } else if (bytes <= ORACLE_VARCHAR2_MAX_BYTES) {
                column.setType(OracleType.VARCHAR2.name());
                column.setLength((int) bytes);
            } else {
                fallbackToClobOrMaxVarchar2(column);
            }
            return;
        }

        if (!OracleType.VARCHAR2.name().equals(column.getType())) {
            // NVARCHAR2/NCHAR 按字符数计量，不需要按 UTF-8 字节放大。
            return;
        }

        int length = column.getLength();
        if (PgCharacterLengthSupport.isUnbounded(length)) {
            fallbackToClobOrMaxVarchar2(column);
            return;
        }

        long bytes = (long) length * bytesPerChar;
        if (bytes <= ORACLE_VARCHAR2_MAX_BYTES) {
            column.setLength((int) bytes);
        } else {
            fallbackToClobOrMaxVarchar2(column);
        }
    }

    /**
     * 超过 Oracle VARCHAR2 上限或无长度限制时，非主键列使用 CLOB，主键列回退到最大 VARCHAR2。
     */
    private void fallbackToClobOrMaxVarchar2(ColumnMeta column) {
        if (column.isPrimaryKey()) {
            column.setType(OracleType.VARCHAR2.name());
            column.setLength(ORACLE_VARCHAR2_MAX_BYTES);
        } else {
            column.setType(OracleType.CLOB.name());
            column.setLength(0);
        }
    }

    public String generateTableDDL(TableMeta table) {
        boolean quoted = table.isQuoteIdentifiers();
        String tableName = quoted ? quoteIdentifier(table.getTable()) : table.getTable().toUpperCase(Locale.ROOT);
        StringBuilder ddl = new StringBuilder("CREATE TABLE ")
            .append(table.getSchema())
            .append(".")
            .append(tableName)
            .append(" (\n");

        List<String> primaryKeys = new ArrayList<>();

        for (ColumnMeta col : table.columns()) {
            String columnDDL = generateColumnDDL(table, col);
            ddl.append("  ").append(columnDDL);

            // Oracle列注释需要单独语句
            ddl.append(",\n");

            if (col.isPrimaryKey()) {
                primaryKeys.add(quoted ? columnName(table, col) : col.getName());
            }
        }

        // 添加主键约束。引用模式下约束名保留表名大小写，避免同 schema 下仅大小写不同的表同名。
        if (!primaryKeys.isEmpty()) {
            ddl
                .append("  CONSTRAINT ")
                .append(quoted ? quoteIdentifier("PK_" + table.getTable()) : "PK_" + table.getTable())
                .append(" PRIMARY KEY (")
                .append(String.join(", ", primaryKeys))
                .append(")");
        } else {
            ddl.deleteCharAt(ddl.lastIndexOf(",")); // 移除末尾逗号
        }

        ddl.append("\n)"); // 结束表定义

        return ddl.toString();
    }

    // 新增：生成INSERT语句（append模式）
    public String generateInsertSQL(TableMeta tableMeta) {
        List<String> columnNames = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            columnNames.add(columnName(tableMeta, column));
        }

        String columns = String.join(", ", columnNames);
        String placeholders = String.join(", ", Collections.nCopies(columnNames.size(), "?"));

        String tableName = qualifiedTableName(tableMeta);

        return String.format("INSERT INTO %s (%s) VALUES (%s)", tableName, columns, placeholders);
    }

    // 新增：生成UPSERT语句（update模式）- Oracle使用MERGE INTO
    public String generateUpsertSQL(TableMeta tableMeta) {
        List<String> columnNames = new ArrayList<>();
        List<String> primaryKeyColumns = new ArrayList<>();

        for (ColumnMeta column : tableMeta.columns()) {
            columnNames.add(columnName(tableMeta, column));
            if (column.isPrimaryKey()) {
                primaryKeyColumns.add(columnName(tableMeta, column));
            }
        }

        String tableName = qualifiedTableName(tableMeta);

        // 如果没有主键，则回退到普通INSERT
        if (primaryKeyColumns.isEmpty()) {
            return generateInsertSQL(tableMeta);
        }

        // 生成MERGE INTO语句
        StringBuilder mergeSQL = new StringBuilder();
        mergeSQL.append("MERGE INTO ").append(tableName).append(" t USING (SELECT ");

        // 生成SELECT部分
        List<String> selectParts = new ArrayList<>();
        for (int i = 0; i < columnNames.size(); i++) {
            selectParts.add("? AS " + columnNames.get(i));
        }
        mergeSQL.append(String.join(", ", selectParts));

        mergeSQL.append(" FROM dual) s ON (");

        // 生成ON条件
        List<String> onConditions = new ArrayList<>();
        for (String pkColumn : primaryKeyColumns) {
            onConditions.add("t." + pkColumn + " = s." + pkColumn);
        }
        mergeSQL.append(String.join(" AND ", onConditions));

        mergeSQL.append(") WHEN MATCHED THEN UPDATE SET ");

        // 生成UPDATE部分（排除主键）
        List<String> updateParts = new ArrayList<>();
        for (String columnName : columnNames) {
            if (!primaryKeyColumns.contains(columnName)) {
                updateParts.add("t." + columnName + " = s." + columnName);
            }
        }
        mergeSQL.append(String.join(", ", updateParts));

        mergeSQL.append(" WHEN NOT MATCHED THEN INSERT (");
        mergeSQL.append(String.join(", ", columnNames));
        mergeSQL.append(") VALUES (");

        List<String> insertValues = new ArrayList<>();
        for (String columnName : columnNames) {
            insertValues.add("s." + columnName);
        }
        mergeSQL.append(String.join(", ", insertValues));
        mergeSQL.append(")");

        return mergeSQL.toString();
    }

    // 新增：生成REPLACE语句（replace模式）- Oracle使用MERGE INTO替代
    public String generateReplaceSQL(TableMeta tableMeta) {
        // Oracle没有直接的REPLACE语句，使用UPSERT替代
        return generateUpsertSQL(tableMeta);
    }

    // 新增：生成DELETE语句（delete模式）- Oracle使用WHERE条件删除
    public String generateDeleteSQL(TableMeta tableMeta) {
        List<String> primaryKeyColumns = new ArrayList<>();
        List<String> allColumns = new ArrayList<>();

        for (ColumnMeta column : tableMeta.columns()) {
            allColumns.add(columnName(tableMeta, column));
            if (column.isPrimaryKey()) {
                primaryKeyColumns.add(columnName(tableMeta, column));
            }
        }

        String tableName = qualifiedTableName(tableMeta);

        // 如果有主键，使用主键作为WHERE条件
        if (!primaryKeyColumns.isEmpty()) {
            List<String> whereConditions = new ArrayList<>();
            for (String pkColumn : primaryKeyColumns) {
                whereConditions.add(pkColumn + " = ?");
            }
            return String.format("DELETE FROM %s WHERE %s", tableName, String.join(" AND ", whereConditions));
        } else {
            // 如果没有主键，使用所有列作为WHERE条件
            List<String> whereConditions = new ArrayList<>();
            for (String column : allColumns) {
                whereConditions.add(column + " = ?");
            }
            return String.format("DELETE FROM %s WHERE %s", tableName, String.join(" AND ", whereConditions));
        }
    }

    public String generateColumnDDL(ColumnMeta column) {
        StringBuilder sb = new StringBuilder();
        String typeUpper = column.getType().toUpperCase();

        // 处理带有括号的类型（如NUMBER(10,2)）
        if (typeUpper.startsWith("NUMBER") || typeUpper.startsWith("DECIMAL")) {
            appendNumberType(sb, column, typeUpper);
        } else if (typeUpper.matches("CHAR|NCHAR|VARCHAR2|NVARCHAR2")) {
            appendCharacterType(sb, column, typeUpper);
        } else if ("RAW".equals(typeUpper)) {
            appendRawType(sb, column);
        } else {
            sb.append(toSqlTypeName(typeUpper));
        }
        // 非空约束
        if (!column.isNullable()) {
            sb.append(" NOT NULL");
        }

        // 默认值处理
//        if (column.getDefaultValue() != null) {
//            sb.append(" DEFAULT '").append(column.getDefaultValue().toString().replace("'", "''")).append("'");
//        }

        return String.format("\"%s\" %s", column.getName().toUpperCase(Locale.ROOT), sb.toString());
    }

    @Override
    public String generateColumnDDL(TableMeta table, ColumnMeta column) {
        String ddl = generateColumnDDL(column);
        if (table == null || !table.isQuoteIdentifiers()) {
            return ddl;
        }
        int suffixIndex = ddl.indexOf("\" ", 1);
        if (suffixIndex < 0) {
            return ddl;
        }
        return quoteIdentifier(column.getName()) + ddl.substring(suffixIndex + 1);
    }

    private String columnName(TableMeta table, ColumnMeta column) {
        if (table.isQuoteIdentifiers()) {
            return quoteIdentifier(column.getName());
        }
        return quoteIdentifier(column.getName().toUpperCase(Locale.ROOT));
    }

    private String qualifiedTableName(TableMeta tableMeta) {
        String table = tableMeta.isQuoteIdentifiers() ? quoteIdentifier(tableMeta.getTable()) : tableMeta.getTable();
        return tableMeta.getSchema() != null ? tableMeta.getSchema() + "." + table : table;
    }

    /**
     * 生成 NUMBER 类型定义，并保证精度不超过 Oracle 的 38 位。
     */
    private void appendNumberType(StringBuilder sb, ColumnMeta column, String typeUpper) {
        int paren = typeUpper.indexOf('(');
        String baseType = paren >= 0 ? typeUpper.substring(0, paren) : typeUpper;
        int precision = column.getPrecision();
        if (precision <= 0) {
            // 类型本身已带参数（如 NUMBER(1)）时直接沿用，否则生成裸类型。
            sb.append(paren >= 0 ? column.getType() : toSqlTypeName(baseType));
            return;
        }

        precision = Math.min(precision, ORACLE_NUMBER_MAX_PRECISION);
        sb.append(toSqlTypeName(baseType)).append("(").append(precision);
        if (column.getScale() <= 0) {
            sb.append(")");
        } else {
            sb.append(",").append(Math.min(column.getScale(), precision)).append(")");
        }
    }

    /**
     * 生成字符类型定义，超过 Oracle 上限时降级为 VARCHAR2/CLOB。
     */
    private void appendCharacterType(StringBuilder sb, ColumnMeta column, String typeUpper) {
        boolean charType = "CHAR".equals(typeUpper) || "NCHAR".equals(typeUpper);
        int maxLength = charType ? ORACLE_CHAR_MAX_BYTES : ORACLE_VARCHAR2_MAX_BYTES;
        int length = column.getLength() > 0 ? column.getLength() : getDefaultLength(typeUpper);

        if (length <= maxLength) {
            sb.append(typeUpper).append("(").append(length).append(")");
            return;
        }
        if (charType && length <= ORACLE_VARCHAR2_MAX_BYTES) {
            sb.append(OracleType.VARCHAR2.name()).append("(").append(length).append(")");
            return;
        }
        // CLOB 不能作为主键，主键列回退到最大 VARCHAR2。
        if (column.isPrimaryKey()) {
            sb.append(OracleType.VARCHAR2.name()).append("(").append(ORACLE_VARCHAR2_MAX_BYTES).append(")");
        } else {
            sb.append(OracleType.CLOB.name());
        }
    }

    /**
     * 生成 RAW 类型定义，超过 Oracle 2000 字节上限时降级为 BLOB。
     */
    private void appendRawType(StringBuilder sb, ColumnMeta column) {
        int length = column.getLength() > 0 ? column.getLength() : getDefaultLength("RAW");
        if (length <= ORACLE_RAW_MAX_BYTES) {
            sb.append("RAW(").append(length).append(")");
        } else if (column.isPrimaryKey()) {
            sb.append("RAW(").append(ORACLE_RAW_MAX_BYTES).append(")");
        } else {
            sb.append(OracleType.BLOB.name());
        }
    }

    private int getDefaultLength(String type) {
        switch (type) {
            case "VARCHAR2":
            case "NVARCHAR2":
                return 255; // Oracle最大4000字节
            case "CHAR":
            case "NCHAR":
                return 50;
            case "RAW":
                return 2000; // Oracle RAW 最大 2000 字节
            default:
                return 0;
        }
    }

    /**
     * 将内部类型枚举名转换为合法的 Oracle 数据类型名。
     */
    private static String toSqlTypeName(String type) {
        switch (type) {
            case "DOUBLE":
                return "BINARY_DOUBLE";
            case "TIMESTAMP_WITH_TIME_ZONE":
                return "TIMESTAMP WITH TIME ZONE";
            case "TIMESTAMP_WITH_LOCAL_TZ":
                return "TIMESTAMP WITH LOCAL TIME ZONE";
            case "INTERVAL_YEAR_TO_MONTH":
                return "INTERVAL YEAR TO MONTH";
            case "INTERVAL_DAY_TO_SECOND":
                return "INTERVAL DAY TO SECOND";
            case "LONG_RAW":
                return "LONG RAW";
            default:
                return type;
        }
    }

    @Override
    public List<String> getSupportedTypes() {
        List<String> result = new ArrayList<>();
        for (OracleType t : OracleType.values()) {
            result.add(t.name());
        }
        return result;
    }
}