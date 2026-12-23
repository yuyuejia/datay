package com.data.metadata.impl;

import com.data.metadata.*;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

public class DuckDBConverter implements TypeConverter {

    enum DuckDBType {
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
        HUGEINT,
        FLOAT,
        DOUBLE,
        BOOLEAN,
        DECIMAL,
        BLOB,
        DATE,
        TIME,
        TIMESTAMP,
        TIMESTAMP_NS,
        TIMESTAMPTZ,
        TINYINT1,
        JSON,
    }

    public static HashMap<String, String> commonDataType2ColumnType = new HashMap<>();

    //    public static HashMap<String, String> columnType2CommonDataType = new HashMap<>();

    static {
        DatabaseConverter.register(DBType.DUCKDB.name(), new DuckDBConverter());

        commonDataType2ColumnType.put(AllDataType.CHAR.name(), DuckDBType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.BPCHAR.name(), DuckDBType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.NCHAR.name(), DuckDBType.CHAR.name());
        commonDataType2ColumnType.put(AllDataType.STRING.name(), DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR.name(), DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.VARCHAR2.name(), DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR.name(), DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NVARCHAR2.name(), DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.TINYTEXT.name(), DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.TEXT.name(), DuckDBType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMTEXT.name(), DuckDBType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.LONGTEXT.name(), DuckDBType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.CLOB.name(), DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.NCLOB.name(), DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.RAW.name(), DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.BIT.name(), DuckDBType.BIT.name());
        commonDataType2ColumnType.put(AllDataType.VARBIT.name(), DuckDBType.BIT.name()); // MySQL BIT 多位
        commonDataType2ColumnType.put(AllDataType.TINYINT.name(), DuckDBType.TINYINT.name());
        commonDataType2ColumnType.put(AllDataType.SMALLINT.name(), DuckDBType.INT.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMINT.name(), DuckDBType.INT.name());
        commonDataType2ColumnType.put(AllDataType.INT.name(), DuckDBType.INT.name());
        commonDataType2ColumnType.put(AllDataType.INTEGER.name(), DuckDBType.INT.name());
        commonDataType2ColumnType.put(AllDataType.BIGINT.name(), DuckDBType.BIGINT.name());
        // DuckDB 对整数聚合（如 SUM(BIGINT)）返回 HUGEINT；JDBC 元数据会直接给出 HUGEINT。
        // 若不登记，会退化为 VARCHAR，导致 Appender 写入整数时类型不匹配。
        commonDataType2ColumnType.put(DuckDBType.HUGEINT.name(), DuckDBType.HUGEINT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT.name(), DuckDBType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT4.name(), DuckDBType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.FLOAT8.name(), DuckDBType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.DOUBLE.name(), DuckDBType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.NUMERIC.name(), DuckDBType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.DECIMAL.name(), DuckDBType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.NUMBER.name(), DuckDBType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.MONEY.name(), DuckDBType.DECIMAL.name());
        commonDataType2ColumnType.put(AllDataType.BINARY.name(), DuckDBType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.BYTEA.name(), DuckDBType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.BINARY_DOUBLE.name(), DuckDBType.DOUBLE.name());
        commonDataType2ColumnType.put(AllDataType.BINARY_FLOAT.name(), DuckDBType.FLOAT.name());
        commonDataType2ColumnType.put(AllDataType.VARBINARY.name(), DuckDBType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.TINYBLOB.name(), DuckDBType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.BLOB.name(), DuckDBType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.MEDIUMBLOB.name(), DuckDBType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.LONGBLOB.name(), DuckDBType.BLOB.name());
        commonDataType2ColumnType.put(AllDataType.LONG.name(), DuckDBType.TEXT.name());
        commonDataType2ColumnType.put(AllDataType.DATE.name(), DuckDBType.DATE.name());
        commonDataType2ColumnType.put(AllDataType.DATETIME.name(), DuckDBType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIME.name(), DuckDBType.TIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP.name(), DuckDBType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMPTZ.name(), DuckDBType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIME_WITH_TIME_ZONE.name(), DuckDBType.TIME.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_TIME_ZONE.name(), DuckDBType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_LOCAL_TIME_ZONE.name(), DuckDBType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_6.getName(), DuckDBType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_TIME_ZONE.getName(), DuckDBType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.TIMESTAMP_WITH_LOCAL_TIME_ZONE.getName(), DuckDBType.TIMESTAMP.name());
        commonDataType2ColumnType.put(AllDataType.BOOLEAN.name(), DuckDBType.BOOLEAN.name());
        commonDataType2ColumnType.put(AllDataType.BOOL.name(), DuckDBType.BOOLEAN.name());
        commonDataType2ColumnType.put(AllDataType.XML.name(), DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put(AllDataType.JSON.name(), DuckDBType.JSON.name());

        commonDataType2ColumnType.put(AllDataType.INTERVAL.name(), DuckDBType.VARCHAR.name());

        // SQL Server 物理类型名（JDBC 元数据直接返回的 TYPE_NAME），保证跨库 ETL 类型不退化
        commonDataType2ColumnType.put("SMALLMONEY", DuckDBType.DECIMAL.name());
        commonDataType2ColumnType.put("REAL", DuckDBType.FLOAT.name());
        commonDataType2ColumnType.put("DATETIME2", DuckDBType.TIMESTAMP_NS.name());
        commonDataType2ColumnType.put("TIMESTAMP_NS", DuckDBType.TIMESTAMP_NS.name());
        commonDataType2ColumnType.put("SMALLDATETIME", DuckDBType.TIMESTAMP.name());
        commonDataType2ColumnType.put("DATETIMEOFFSET", DuckDBType.TIMESTAMPTZ.name());
        commonDataType2ColumnType.put("TIMESTAMPTZ", DuckDBType.TIMESTAMPTZ.name());
        commonDataType2ColumnType.put("UNIQUEIDENTIFIER", DuckDBType.UUID.name());
        commonDataType2ColumnType.put(AllDataType.UUID.name(), DuckDBType.UUID.name());
        commonDataType2ColumnType.put("NTEXT", DuckDBType.VARCHAR.name());
        commonDataType2ColumnType.put("IMAGE", DuckDBType.BLOB.name());
        commonDataType2ColumnType.put("BIT", DuckDBType.BOOLEAN.name());
        // SQL Server FLOAT 为 8 字节双精度，映射到 DOUBLE 避免精度损失
        commonDataType2ColumnType.put("FLOAT", DuckDBType.DOUBLE.name());
    }

    public ColumnMeta toLogicalType(ColumnMeta columnMeta) {
        String upperType = columnMeta.getType().toUpperCase();
        columnMeta.setType(commonDataType2ColumnType.get(upperType));
        return columnMeta;
    }

    /**
     * Oracle 的 {@code DATE} 语义是“日期 + 时分秒”，而 DuckDB 的 {@code DATE} 只保存日期。
     * Oracle 作为源库时映射为 DuckDB {@code TIMESTAMP}，避免同步过程中静默丢失时间部分；
     * 其他数据库的 {@code DATE} 仍保持原有的日期映射。
     */
    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta, String sourceDbType) {
        ColumnMeta target = toTargetColumnType(columnMeta);
        if (
            sourceDbType != null &&
            "oracle".equalsIgnoreCase(sourceDbType.trim()) &&
            "DATE".equalsIgnoreCase(DatabaseConverter.stripTypeParameters(columnMeta.getType()))
        ) {
            target.setType(DuckDBType.TIMESTAMP.name());
        }
        return target;
    }

    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        String upperType = columnMeta.getType().toUpperCase();
        // DuckDB JDBC 的 TYPE_NAME 会携带精度/长度（如 DECIMAL(18,2)），查表前去掉括号部分
        String baseType = DatabaseConverter.stripTypeParameters(upperType);
        String type = commonDataType2ColumnType.get(baseType);
        if (type == null) {
            if (baseType.startsWith("INTERVAL")) {
                type = DuckDBType.VARCHAR.name();
                columnMeta.setLength(100);
            } else if (baseType.startsWith("INT")) {
                type = DuckDBType.BIGINT.name();
            } else {
                System.out.println("duckdb not found type:" + upperType);
                type = DuckDBType.VARCHAR.name();
            }
        }
        if ("NUMBER".equals(baseType) && columnMeta.getScale() <= 0 && columnMeta.getPrecision() <= 20 && columnMeta.getPrecision() > 0) {
            type = DuckDBType.BIGINT.name();
        }
        // 精度/小数位兜底：部分 JDBC 驱动只在类型名里给出 DECIMAL(18,2)，ColumnMeta 的 precision 为空
        int precision = columnMeta.getPrecision();
        int scale = columnMeta.getScale();
        if (DuckDBType.DECIMAL.name().equals(type)) {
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
            // Oracle NUMBER 等类型可能既不携带 precision 也不携带 scale（JDBC 返回 -127），
            // 此时生成裸 DECIMAL 会使用 DuckDB 默认 scale，Appender 写入时容易因 scale 不一致失败。
            // 统一补成明确的 DECIMAL(38,10)，既保留小数能力，也保证 DDL 与写入 scale 一致。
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
     * DuckDB 的 {@code VARCHAR} 不携带长度，直接迁移到 MySQL/PostgreSQL/Oracle 等目标时
     * 只能退化成 {@code LONGTEXT}/{@code TEXT}/{@code CLOB}。这里在同步前根据源表实际数据
     * 计算字符列的最大长度，让目标端生成更合理的 {@code VARCHAR(n)}；只有确实超过目标
     * 数据库 VARCHAR 上限时才继续退化为大文本类型。
     *
     * <p>仅处理长度未知的字符列，已有明确长度的列不重复扫描。空表或全空列无法推断长度时
     * 保持原样，仍按无界字符串处理。</p>
     */
    @Override
    public void enrichSourceTableMeta(Connection connection, String schema, String table, TableMeta tableMeta)
        throws SQLException {
        if (connection == null || tableMeta == null || table == null || table.isBlank()) {
            return;
        }
        List<ColumnMeta> targetColumns = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            if (isCharacterColumn(column) && PgCharacterLengthSupport.isUnbounded(column.getLength())) {
                targetColumns.add(column);
            }
        }
        if (targetColumns.isEmpty()) {
            return;
        }

        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < targetColumns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append("MAX(LENGTH(").append(quoteIdentifier(targetColumns.get(i).getName())).append("))");
        }
        sql.append(" FROM ").append(qualifiedNameForQuery(tableMeta, schema, table));

        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql.toString())) {
            if (!rs.next()) {
                return;
            }
            for (int i = 0; i < targetColumns.size(); i++) {
                int maxContentLength = rs.getInt(i + 1);
                if (rs.wasNull() || maxContentLength <= 0) {
                    continue;
                }
                int length = inferCharacterLength(maxContentLength);
                ColumnMeta column = targetColumns.get(i);
                column.setLength(length);
                column.setPrecision(length);
            }
        }
    }

    /**
     * 根据数据中的最大字符数推断目标 VARCHAR 长度。
     *
     * <p>255 以内统一按 255，给常见的短文本字段保留后续增长空间；255~1024 之间按 256
     * 向上取整；超过 1024 直接使用实际最大长度，避免无限膨胀，也避免把 Oracle 目标
     * 过早推入 CLOB（Oracle VARCHAR2 上限为 4000 字节）。</p>
     */
    private static int inferCharacterLength(int maxContentLength) {
        if (maxContentLength <= 255) {
            return 255;
        }
        if (maxContentLength <= 1024) {
            return ((maxContentLength + 255) / 256) * 256;
        }
        return maxContentLength;
    }

    private static boolean isCharacterColumn(ColumnMeta column) {
        if (column == null || column.getType() == null) {
            return false;
        }
        String baseType = DatabaseConverter.stripTypeParameters(column.getType().toUpperCase(Locale.ROOT));
        return switch (baseType) {
            case "VARCHAR", "VARCHAR2", "CHAR", "NCHAR", "NVARCHAR", "NVARCHAR2", "BPCHAR", "TEXT", "STRING",
                "CHARACTER", "CHARACTER VARYING" -> true;
            default -> false;
        };
    }

    private String qualifiedNameForQuery(TableMeta tableMeta, String schema, String table) {
        StringBuilder name = new StringBuilder();
        String catalog = tableMeta.getCatalog();
        if (catalog != null && !catalog.isBlank()) {
            name.append(quoteIdentifier(catalog)).append(".");
        }
        String resolvedSchema = schema != null && !schema.isBlank() ? schema : tableMeta.getSchema();
        if (resolvedSchema != null && !resolvedSchema.isBlank()) {
            name.append(quoteIdentifier(resolvedSchema)).append(".");
        }
        name.append(quoteIdentifier(table));
        return name.toString();
    }

    private String qualifiedTableName(TableMeta table) {
        StringBuilder sb = new StringBuilder();
        if (table.getCatalog() != null && !table.getCatalog().isEmpty()) {
            sb.append(table.getCatalog()).append(".");
        }
        if (table.getSchema() != null && !table.getSchema().isEmpty()) {
            sb.append(table.getSchema()).append(".");
        }
        if (table.isQuoteIdentifiers() && table.getTable() != null) {
            sb.append(quoteIdentifier(table.getTable()));
        } else {
            sb.append(table.getTable() == null ? "" : table.getTable().toLowerCase(Locale.ROOT));
        }
        return sb.toString();
    }

    public String generateTableDDL(TableMeta table) {
        if (table == null || table.columns().isEmpty()) {
            throw new IllegalArgumentException(
                "生成 DuckDB 建表语句失败：表 " +
                (table == null ? "" : qualifiedTableName(table)) +
                " 未包含任何列，请检查上游表元数据或查询结果"
            );
        }
        StringBuilder ddl = new StringBuilder("CREATE TABLE ");
        ddl.append(qualifiedTableName(table)).append(" (\n");

        List<String> primaryKeys = new ArrayList<>();

        for (ColumnMeta col : table.columns()) {
            String columnDDL = generateColumnDDL(table, col);
            ddl.append("  ").append(columnDDL);

            // 添加列注释
            //            if (col.getComment() != null && !col.getComment().isEmpty()) {
            //                ddl.append(" COMMENT '").append(col.getComment().replace("'", "''")).append("'");
            //            }

            ddl.append(",\n");

            // 收集主键
            if (col.isPrimaryKey()) {
                primaryKeys.add(table.isQuoteIdentifiers() ? quoteIdentifier(col.getName()) : col.getName());
            }
        }

        // 添加主键约束
        if (!primaryKeys.isEmpty()) {
            ddl.append("  PRIMARY KEY (").append(String.join(", ", primaryKeys)).append(")");
        } else {
            int lastComma = ddl.lastIndexOf(",");
            if (lastComma >= 0) {
                ddl.deleteCharAt(lastComma); // 没有主键时移除最后一个逗号
            }
        }

        ddl.append("\n)").append(";");

        // DuckDB 不支持 MySQL 风格的 CREATE TABLE ... COMMENT='...'
        // （Parser Error: syntax error at or near "COMMENT"），表注释需建表后单独设置。
        // 与 PostgresqlConverter 保持一致：在同一条 DDL 里拼成多条语句，由 JDBC 依次执行。
        if (table.getComment() != null && !table.getComment().isEmpty()) {
            ddl
                .append("\nCOMMENT ON TABLE ")
                .append(qualifiedTableName(table))
                .append(" IS '")
                .append(table.getComment().replace("'", "''"))
                .append("';");
        }

        return ddl.toString();
    }

    // 新增：生成INSERT语句（append模式）
    public String generateInsertSQL(TableMeta tableMeta) {
        return generateUpsertSQL(tableMeta);
        //        List<String> columnNames = new ArrayList<>();
        //        for (ColumnMeta column : tableMeta.columns()) {
        //            columnNames.add(column.getName());
        //        }
        //
        //        String columns = String.join(", ", columnNames);
        //        String placeholders = String.join(", ", Collections.nCopies(columnNames.size(), "?"));
        //
        //        String tableName = qualifiedTableName(tableMeta);
        //
        //        return String.format("INSERT INTO %s (%s) VALUES (%s)", tableName, columns, placeholders);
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

        // 无主键时退化为普通 INSERT。Quack 远程表的 DML 会有 StreamJdbcOutput 通过
        // quack.query() 交给远端执行，远端 DuckDB 支持 INSERT OR REPLACE。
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
                column.setPrecision(precision);
            }
            // 处理精度和小数位：未知 precision/scale 时补成 DuckDB 可用的明确值，
            // 保证 DDL 中声明的 scale 与 Appender 写入时使用的 scale 一致。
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
            sb.append(DuckDBType.TINYINT.name());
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
        for (DuckDBType t : DuckDBType.values()) {
            result.add(t.name());
        }
        return result;
    }
}