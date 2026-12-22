package com.data.metadata;

import com.data.metadata.util.DBUtils;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;

public interface TypeConverter {

    // 转换为目标物理类型
    ColumnMeta toTargetColumnType(ColumnMeta columnMeta);

    /**
     * 转换为目标物理类型，并携带源数据库类型上下文。
     *
     * <p>默认忽略源数据库类型，保持既有实现兼容；需要按源方言区分类型映射的转换器可覆写。
     */
    default ColumnMeta toTargetColumnType(ColumnMeta columnMeta, String sourceDbType) {
        return toTargetColumnType(columnMeta);
    }

    /**
     * 在按目标方言转换前归一化源列类型。
     *
     * <p>由源数据库方言自行实现：例如 PostgreSQL 需要把 JDBC 内部类型名
     * {@code int8} 还原为 {@code BIGINT}；ClickHouse 需要把 {@code UInt64}、
     * {@code Array(...)} 等归一化为通用类型。默认原样返回。</p>
     *
     * @param sourceColumn 源列元数据
     * @param targetDbType 目标数据库类型，可为空
     */
    default ColumnMeta normalizeSourceColumn(ColumnMeta sourceColumn, String targetDbType) {
        return sourceColumn;
    }

    String generateColumnDDL(ColumnMeta column);

    /**
     * 生成字段 DDL，并携带表级上下文。
     *
     * <p>数据迁移开启标识符引用后，转换器需要根据 {@link TableMeta#isQuoteIdentifiers()}
     * 决定字段名是否保持原样并加引号。默认忽略表上下文，保持既有实现兼容。</p>
     */
    default String generateColumnDDL(TableMeta table, ColumnMeta column) {
        return generateColumnDDL(column);
    }

    /**
     * 按方言引用单个标识符。默认使用 SQL 标准的双引号。
     */
    default String quoteIdentifier(String identifier) {
        return "\"" + (identifier == null ? "" : identifier.replace("\"", "\"\"")) + "\"";
    }

    String generateTableDDL(TableMeta tableMeta);

    /**
     * 建表之后需要执行的附加语句（如 DuckLake 的表级 set_option）。
     * 默认没有附加语句。
     */
    default List<String> generatePostCreateStatements(TableMeta tableMeta) {
        return Collections.emptyList();
    }

    // 新增：生成INSERT语句（append模式）
    String generateInsertSQL(TableMeta tableMeta);

    // 新增：生成UPSERT语句（update模式）
    String generateUpsertSQL(TableMeta tableMeta);

    /**
     * UPSERT（MERGE）是否支持写入 LOB 列。
     *
     * <p>GBase 8s 的 {@code MERGE} 不接受 TEXT/BYTE/BLOB 参数，写入层可据此退化为
     * 逐行 {@code UPDATE} + 缺失时 {@code INSERT}。默认支持。</p>
     */
    default boolean supportsUpsertWithLobColumns(TableMeta tableMeta) {
        return true;
    }

    /**
     * 生成按主键更新的 {@code UPDATE} 语句，用于不支持 LOB UPSERT 的方言。
     * 参数顺序为：非主键列在前，主键列在后。
     */
    default String generateUpdateSQL(TableMeta tableMeta) {
        throw new UnsupportedOperationException("当前数据库方言未实现 UPDATE 语句生成");
    }

    // 新增：生成DELETE语句（delete模式）
    String generateDeleteSQL(TableMeta tableMeta);

    // 新增：生成REPLACE语句（replace模式）
    String generateReplaceSQL(TableMeta tableMeta);
    //    String generateSchemaDDL(TableMeta tableMeta);
    //    TableMeta getTableMetaData(Connection conn, String table) throws SQLException;

    /**
     * 按目标数据库方言归一化待写入的参数值。默认原样返回，
     * 数据库特有的值修正由对应方言覆写。
     */
    default Object normalizeParameterValue(ColumnMeta column, Object value) {
        return value;
    }

    /**
     * 按目标数据库方言绑定单个 SQL 参数。
     *
     * <p>默认实现只做通用值归一化；某些数据库（如 PostgreSQL 的 BOOLEAN/BIT/JSONB）
     * 需要特殊绑定方式，由对应方言覆写。</p>
     */
    default void bindParameter(PreparedStatement statement, int index, ColumnMeta column, Object value)
        throws SQLException {
        statement.setObject(index, DBUtils.normalizeParameter(column.getType(), value));
    }

    /**
     * 将从源库读取到的原始值转换为通用值。默认原样返回，
     * 源库特有的 JDBC 类型差异由对应方言覆写。
     */
    default Object normalizeSourceValue(ColumnMeta column, Object value) {
        return value;
    }

    /**
     * 补充源表元数据中 JDBC 标准接口取不到的信息（如 MySQL ENUM/SET 的成员定义）。
     * 默认无需补充。
     */
    default void enrichSourceTableMeta(Connection connection, String schema, String table, TableMeta tableMeta)
        throws SQLException {}

    /**
     * 将源库 DDL 转换为目标库可执行的 DDL。默认原样返回。
     */
    default String translateDDL(String sql, String sourceSchema, String targetSchema) {
        return sql;
    }

    /**
     * 执行 DDL 前为目标连接设置默认 schema。默认无需处理。
     */
    default void prepareDDLConnection(Connection connection, String targetSchema) throws SQLException {}

    // 返回此数据库支持的所有物理字段类型
    default List<String> getSupportedTypes() {
        return Collections.emptyList();
    }
}