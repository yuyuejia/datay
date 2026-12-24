package com.data.metadata;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 按业务主键生成参数化 DML 语句。
 *
 * <p>数据比对补偿等场景下，定位记录的主键可能不是目标表的物理主键，且只允许写入
 * 部分字段，因此不能直接复用 UPSERT。本类复用各数据库方言的标识符引用规则，
 * 生成 INSERT / UPDATE / DELETE 语句，所有值均通过 JDBC 参数占位符绑定。</p>
 */
public final class KeyDmlSqlBuilder {

    private KeyDmlSqlBuilder() {}

    public static String insert(String dbType, TableMeta table, List<ColumnMeta> columns) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("INSERT 语句至少需要一个字段: " + table.getTable());
        }
        TypeConverter converter = converter(dbType);
        StringBuilder sql = new StringBuilder("INSERT INTO ");
        sql.append(qualifiedTableName(converter, table)).append(" (");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(converter.quoteIdentifier(columns.get(i).getName()));
        }
        sql.append(") VALUES (");
        sql.append(String.join(", ", Collections.nCopies(columns.size(), "?")));
        sql.append(")");
        return sql.toString();
    }

    /**
     * 生成按条件字段更新的语句。参数顺序为更新字段在前、条件字段在后。
     */
    public static String update(
        String dbType,
        TableMeta table,
        List<ColumnMeta> updateColumns,
        List<ColumnMeta> keyColumns,
        boolean trimWhitespace,
        boolean ignoreCase
    ) {
        if (updateColumns == null || updateColumns.isEmpty()) {
            throw new IllegalArgumentException("UPDATE 语句至少需要一个更新字段: " + table.getTable());
        }
        if (keyColumns == null || keyColumns.isEmpty()) {
            throw new IllegalArgumentException("UPDATE 语句至少需要一个定位字段: " + table.getTable());
        }
        TypeConverter converter = converter(dbType);
        StringBuilder sql = new StringBuilder("UPDATE ");
        sql.append(qualifiedTableName(converter, table)).append(" SET ");
        for (int i = 0; i < updateColumns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(converter.quoteIdentifier(updateColumns.get(i).getName())).append(" = ?");
        }
        sql.append(" WHERE ");
        sql.append(whereClause(converter, dbType, keyColumns, trimWhitespace, ignoreCase));
        return sql.toString();
    }

    /**
     * 生成按条件字段删除的语句。
     */
    public static String delete(
        String dbType,
        TableMeta table,
        List<ColumnMeta> keyColumns,
        boolean trimWhitespace,
        boolean ignoreCase
    ) {
        if (keyColumns == null || keyColumns.isEmpty()) {
            throw new IllegalArgumentException("DELETE 语句至少需要一个定位字段: " + table.getTable());
        }
        TypeConverter converter = converter(dbType);
        StringBuilder sql = new StringBuilder("DELETE FROM ");
        sql.append(qualifiedTableName(converter, table)).append(" WHERE ");
        sql.append(whereClause(converter, dbType, keyColumns, trimWhitespace, ignoreCase));
        return sql.toString();
    }

    /**
     * 生成单个定位字段的 WHERE 表达式，供调用方拼接查询语句。
     */
    public static String keyExpression(String dbType, ColumnMeta column, boolean trimWhitespace, boolean ignoreCase) {
        TypeConverter converter = converter(dbType);
        String quoted = converter.quoteIdentifier(column.getName());
        return predicateExpression(quoted, dbType, trimWhitespace, ignoreCase);
    }

    private static String predicateExpression(
        String quoted,
        String dbType,
        boolean trimWhitespace,
        boolean ignoreCase
    ) {
        if (!trimWhitespace && !ignoreCase) {
            return quoted;
        }
        TypeConverter converter = converter(dbType);
        String expression = castAsText(converter, dbType, quoted);
        if (trimWhitespace) {
            expression = "TRIM(" + expression + ")";
        }
        if (ignoreCase) {
            expression = "LOWER(" + expression + ")";
        }
        return expression;
    }

    public static String whereClause(
        TypeConverter converter,
        String dbType,
        List<ColumnMeta> keyColumns,
        boolean trimWhitespace,
        boolean ignoreCase
    ) {
        StringBuilder where = new StringBuilder();
        for (int i = 0; i < keyColumns.size(); i++) {
            if (i > 0) {
                where.append(" AND ");
            }
            ColumnMeta column = keyColumns.get(i);
            String quoted = converter.quoteIdentifier(column.getName());
            String expression = predicateExpression(quoted, dbType, trimWhitespace, ignoreCase);
            where.append(expression).append(" = ?");
        }
        return where.toString();
    }

    public static String whereClause(
        String dbType,
        List<ColumnMeta> keyColumns,
        boolean trimWhitespace,
        boolean ignoreCase
    ) {
        return whereClause(converter(dbType), dbType, keyColumns, trimWhitespace, ignoreCase);
    }

    public static String quoteIdentifier(String dbType, String identifier) {
        return converter(dbType).quoteIdentifier(identifier);
    }

    public static String qualifiedTableName(String dbType, TableMeta table) {
        return qualifiedTableName(converter(dbType), table);
    }

    private static String qualifiedTableName(TypeConverter converter, TableMeta table) {
        String tableName = converter.quoteIdentifier(table.getTable());
        String schema = table.getSchema();
        if (schema == null || schema.isBlank()) {
            return tableName;
        }
        return converter.quoteIdentifier(schema) + "." + tableName;
    }

    private static String castAsText(TypeConverter converter, String dbType, String quotedColumn) {
        String type = dbType == null ? "" : dbType.trim().toUpperCase(Locale.ROOT);
        if ("ORACLE".equals(type) || "DM".equals(type) || "DMDBMS".equals(type)) {
            return "TO_CHAR(" + quotedColumn + ")";
        }
        if ("SQLSERVER".equals(type) || "MSSQL".equals(type) || "GBASE8S".equals(type)) {
            return "CAST(" + quotedColumn + " AS NVARCHAR(MAX))";
        }
        if ("MYSQL".equals(type) || "TIDB".equals(type) || "DORIS".equals(type)) {
            return "CAST(" + quotedColumn + " AS CHAR)";
        }
        return "CAST(" + quotedColumn + " AS VARCHAR)";
    }

    private static TypeConverter converter(String dbType) {
        TypeConverter converter = DatabaseConverter.getConverter(dbType);
        if (converter != null && !"common".equalsIgnoreCase(dbType)) {
            return converter;
        }
        TypeConverter common = DatabaseConverter.getCommonConverter();
        if (common == null) {
            throw new IllegalStateException("未注册数据库类型转换器: " + dbType);
        }
        return common;
    }
}
