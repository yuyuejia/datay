package com.data.metadata.impl;

import com.data.metadata.*;
import com.data.metadata.util.DBUtils;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MysqlConverter implements TypeConverter {

    /** MySQL VARCHAR/CHAR 的常用长度上限；超过该值按 LONGTEXT/LONGBLOB 处理。 */
    private static final int MYSQL_VARCHAR_MAX_LENGTH = 16383;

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
     * 补齐 information_schema 中才有的原始类型定义（ENUM/SET 成员列表等）。
     */
    @Override
    public void enrichSourceTableMeta(Connection connection, String schema, String table, TableMeta tableMeta)
        throws SQLException {
        String sql =
            "SELECT COLUMN_NAME, COLUMN_TYPE FROM information_schema.COLUMNS " +
            "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, schema);
            stmt.setString(2, table);
            try (ResultSet rs = stmt.executeQuery()) {
                HashMap<String, String> definitions = new HashMap<>();
                while (rs.next()) {
                    definitions.put(rs.getString(1), rs.getString(2));
                }
                for (ColumnMeta column : tableMeta.columns()) {
                    String definition = definitions.get(column.getName());
                    if (definition != null) {
                        column.setTypeDefinition(definition);
                    }
                }
            }
        }
    }

    @Override
    public void bindParameter(PreparedStatement statement, int index, ColumnMeta column, Object value) throws SQLException {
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
        return column;
    }

    /**
     * DuckDB 结果集中的 {@code VARCHAR} 没有长度概念，JDBC 元数据会返回
     * {@link Integer#MAX_VALUE}。直接按超长字符串处理会落成 {@code LONGTEXT}，
     * 与用户期望的普通字符串列不一致；这里在转换为 MySQL/SQLite 等 MySQL 方言目标时，
     * 将其归一化为默认的 {@code VARCHAR(255)}。
     */
    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta, String sourceDbType) {
        return toTargetColumnType(normalizeDuckDbUnboundedVarchar(columnMeta, sourceDbType));
    }

    private ColumnMeta normalizeDuckDbUnboundedVarchar(ColumnMeta columnMeta, String sourceDbType) {
        if (columnMeta == null || sourceDbType == null || !"duckdb".equalsIgnoreCase(sourceDbType.trim())) {
            return columnMeta;
        }
        String type = columnMeta.getType();
        if (type == null || !type.trim().toUpperCase().startsWith(MysqlType.VARCHAR.name())) {
            return columnMeta;
        }
        // DuckDB 结果集元数据中 VARCHAR 的长度为 Integer.MAX_VALUE。
        // 已有明确长度（包括 0，DDL 会自动补默认长度）时保持原值。
        if (columnMeta.getLength() <= MYSQL_VARCHAR_MAX_LENGTH) {
            return columnMeta;
        }
        int defaultLength = getDefaultLength(MysqlType.VARCHAR.name());
        ColumnMeta normalized = new ColumnMeta(columnMeta.getName(), columnMeta.getType(), defaultLength, defaultLength, columnMeta.getScale());
        normalized.setComment(columnMeta.getComment());
        normalized.setDefaultValue(columnMeta.getDefaultValue());
        normalized.setNullable(columnMeta.isNullable());
        normalized.setTypeDefinition(columnMeta.getTypeDefinition());
        normalized.setPrimaryKey(columnMeta.isPrimaryKey());
        return normalized;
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
        if (table.getSchema() != null) {
            ddl.append(table.getSchema()).append(".");
        }
        ddl.append(quoted ? quoteIdentifier(table.getTable()) : table.getTable().toLowerCase(Locale.ROOT)).append(" (\n");

        List<String> primaryKeys = new ArrayList<>();

        for (ColumnMeta col : table.columns()) {
            String columnDDL = generateColumnDDL(table, col);
            ddl.append("  ").append(columnDDL);

            // 添加列注释
            if (col.getComment() != null && !col.getComment().isEmpty()) {
                ddl.append(" COMMENT '").append(col.getComment().replace("'", "''")).append("'");
            }

            ddl.append(",\n");

            // 收集主键
            if (col.isPrimaryKey()) {
                primaryKeys.add(quoted ? quoteIdentifier(col.getName()) : "`" + col.getName().toLowerCase(Locale.ROOT) + "`");
            }
        }

        // 添加主键约束
        if (!primaryKeys.isEmpty()) {
            ddl.append("  PRIMARY KEY (").append(String.join(", ", primaryKeys)).append(")");
        } else {
            ddl.deleteCharAt(ddl.lastIndexOf(",")); // 没有主键时移除最后一个逗号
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
        if (typeUpper.matches("VARCHAR|CHAR|VARBINARY|BINARY|BIT")) {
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
//            String defaultValue = column.getDefaultValue().toString();
//
//            // 检查是否为需要不加引号的特殊默认值
//            if (isSpecialDefaultValue(defaultValue)) {
//                sb.append(" DEFAULT ").append(defaultValue);
//            } else {
//                sb.append(" DEFAULT '").append(defaultValue).append("'");
//            }
//        }
        //        else{
        //            if (column.isNullable()) {
        //                sb.append(" DEFAULT NULL");
        //            }
        //        }

        return String.format("`%s` %s", column.getName().toLowerCase(Locale.ROOT), sb.toString());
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

    /**
     * 检查是否为需要不加引号的特殊默认值
     * 例如：CURRENT_TIMESTAMP, NOW(), UUID(), RAND() 等函数调用
     */
    private boolean isSpecialDefaultValue(String defaultValue) {
        if (defaultValue == null) {
            return false;
        }

        String upperValue = defaultValue.toUpperCase();

        // 检查是否为函数调用（包含括号）
        if (upperValue.contains("(") && upperValue.contains(")")) {
            return true;
        }

        // 检查是否为特殊关键字
        return upperValue.matches("(?i)CURRENT_TIMESTAMP|NOW|UUID|RAND|CURDATE|CURTIME|UNIX_TIMESTAMP");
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