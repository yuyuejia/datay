package com.data.datasource.provider;

import com.alibaba.fastjson2.JSONArray;
import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;
import com.data.metadata.util.JdbcValueNormalizer;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Apache Hive 数据源 Provider。
 *
 * <p>Hive 的层级为 {@code database → table}，database 对应平台的 schema，catalog 为空。
 * Hive JDBC 的 {@link java.sql.DatabaseMetaData} 在不同版本/服务端实现上并不完全可靠，
 * 因此库表浏览优先使用 JDBC 元数据，失败或为空时回退到 {@code SHOW DATABASES} /
 * {@code SHOW TABLES} / {@code DESCRIBE}。
 *
 * <p>Hive JDBC 不支持 {@code addBatch()}、{@code setBytes()}、{@code setTime()}，
 * 写入必须使用 {@link HiveTableWriter}：按多行 {@code INSERT ... VALUES} 批量执行，
 * {@code OVERWRITE} 首批使用 {@code INSERT OVERWRITE TABLE}。
 *
 * <p>首期仅支持 {@code INSERT/APPEND/OVERWRITE}；UPSERT/DELETE/REPLACE 由
 * {@code HiveConverter} 和 {@link #validateWriteTarget} 明确拒绝。
 */
@DataSourceRegister("hive")
public class HiveDataSourceProvider extends JdbcDataSourceProvider {

    private static final String[] TABLE_TYPES = new String[] { "TABLE", "VIEW" };

    /** Hive DECIMAL/VARCHAR/CHAR 类型中的精度与长度。 */
    private static final Pattern TYPE_PRECISION = Pattern.compile("^\\s*(?:DECIMAL|NUMERIC|NUMBER)\\s*\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\)");

    private static final Pattern TYPE_LENGTH = Pattern.compile("^\\s*(?:VARCHAR|CHAR|NVARCHAR|NCHAR)\\s*\\(\\s*(\\d+)\\s*\\)");

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return descriptorOf(DBType.HIVE)
            .setDefaultPort("10000")
            .setCategory("analytical")
            .setCategories(List.of("relational", "analytical"))
            .setVendor("Apache Hive")
            .setIcon("/content/images/hive.svg")
            .setSqlDialect("hive")
            .setSqlFormatterDialect("hive")
            .setDocsUrl("https://hive.apache.org/");
    }

    @Override
    public String getTestQuery() {
        return "SELECT 1";
    }

    /**
     * Hive metastore 会把未加引号的 database/table/column 折叠为小写，写入目标需保持一致，
     * 避免自动建表后回读到的表名与后续 DML 不一致。
     */
    @Override
    public String normalizeTargetTableName(DatasourceInfo info, String tableName) {
        return tableName == null ? null : tableName.toLowerCase(Locale.ROOT);
    }

    /**
     * Hive 默认会把结果集列名加上表名前缀（如 {@code flow_src.id}），与表元数据中的
     * {@code id} 不一致，导致 ETL 读取后按字段名映射时全部写成 NULL。
     *
     * <p>HiveServer2 支持通过会话级 {@code hive.resultset.use.unique.column.names} 关闭该行为；
     * 旧版本不支持时忽略即可，调用方仍会回退到列标签。</p>
     */
    @Override
    public Connection openConnection(DatasourceInfo info) throws SQLException {
        Connection connection = super.openConnection(info);
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET hive.resultset.use.unique.column.names=false");
        } catch (SQLException ignored) {
            // 旧版本 HiveServer2 可能不支持该配置，保留驱动默认行为
        }
        return connection;
    }

    @Override
    public String quoteSourceTableName(String tableName) {
        return tableName == null || tableName.isBlank() ? tableName : quote(tableName.toLowerCase(Locale.ROOT));
    }

    @Override
    protected String quotePreviewIdentifier(String identifier) {
        return quote(identifier == null ? "" : identifier.toLowerCase(Locale.ROOT));
    }

    @Override
    public String qualifiedTableName(DatasourceInfo info, String schema, String table) {
        List<String> parts = new ArrayList<>();
        if (schema != null && !schema.isBlank()) {
            parts.add(quote(schema.toLowerCase(Locale.ROOT)));
        }
        if (table != null && !table.isBlank()) {
            parts.add(quote(table.toLowerCase(Locale.ROOT)));
        }
        return String.join(".", parts);
    }

    // ------------------------------------------------------------------ 元数据

    @Override
    public List<String> getSchemas(Connection conn) throws SQLException {
        try {
            List<String> schemas = JdbcMetadata.readSchemas(conn);
            if (!schemas.isEmpty()) {
                return schemas;
            }
        } catch (SQLException | RuntimeException ignored) {
            // Hive JDBC 对 getSchemas 的实现不完整时使用 SHOW DATABASES 兜底
        }
        return showDatabases(conn);
    }

    @Override
    public List<String> getSchemas(Connection conn, String catalog) throws SQLException {
        // Hive 无 catalog 概念，忽略 catalog 参数
        return getSchemas(conn);
    }

    @Override
    public List<TableMeta> getTables(Connection conn, String schema, Integer limit, String search) throws SQLException {
        String normalizedSchema = lower(schema);
        List<TableMeta> tables = new ArrayList<>();
        try {
            tables = JdbcMetadata.readTableList(conn, null, normalizedSchema, TABLE_TYPES, null, search, false);
        } catch (SQLException | RuntimeException ignored) {
            // 回退到 SHOW TABLES
        }
        if (tables.isEmpty()) {
            tables = showTables(conn, normalizedSchema, search);
        }
        return applyLimit(filterTables(tables, search), limit);
    }

    @Override
    public List<TableMeta> getTables(Connection conn, String catalog, String schema, Integer limit, String search)
        throws SQLException {
        return getTables(conn, schema, limit, search);
    }

    @Override
    public TableMeta getTableMeta(Connection conn, String schema, String table) throws SQLException {
        String normalizedSchema = lower(schema);
        String normalizedTable = lower(table);
        try {
            TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, null, normalizedSchema, normalizedTable);
            if (tableMeta != null && tableMeta.columns() != null && !tableMeta.columns().isEmpty()) {
                tableMeta.setDbType(typeName());
                tableMeta.setCatalog(null);
                if (tableMeta.getSchema() == null) {
                    tableMeta.setSchema(normalizedSchema);
                }
                return tableMeta;
            }
        } catch (SQLException | RuntimeException ignored) {
            // 驱动未实现 getColumns 或返回空时，使用 DESCRIBE 兜底
        }
        return describeTable(conn, normalizedSchema, normalizedTable);
    }

    @Override
    public TableMeta getTableMeta(Connection conn, String catalog, String schema, String table) throws SQLException {
        return getTableMeta(conn, schema, table);
    }

    @Override
    public TableMeta getTableDetail(Connection conn, String schema, String table) throws SQLException {
        TableMeta tableMeta = getTableMeta(conn, schema, table);
        tableMeta.setComment(readTableComment(conn, lower(schema), lower(table)));
        return tableMeta;
    }

    @Override
    public TableMeta getTableDetail(Connection conn, String catalog, String schema, String table) throws SQLException {
        return getTableDetail(conn, schema, table);
    }

    @Override
    public String getTableComment(Connection conn, String catalog, String schema, String table) {
        return readTableComment(conn, lower(schema), lower(table));
    }

    @Override
    public boolean tableExists(Connection conn, String schema, String table) throws SQLException {
        if (table == null || table.isBlank()) {
            return false;
        }
        String sql = "SHOW TABLES" + (schema == null || schema.isBlank() ? "" : " IN " + quote(lower(schema))) +
            " LIKE '" + escapeLiteral(lower(table)) + "'";
        try (Statement statement = conn.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                String found = tableName(rs);
                if (found != null && found.equalsIgnoreCase(table)) {
                    return true;
                }
            }
            return false;
        } catch (SQLException e) {
            // 极少数 Hive 版本不支持 SHOW TABLES IN db LIKE；退化为 JDBC 元数据（catalog=null, schema=database）
            return tableExists(conn, null, schema, table);
        }
    }

    // ------------------------------------------------------------------ 写入

    @Override
    public void validateWriteTarget(DatasourceInfo info, Connection connection, TableMeta table, String eventType)
        throws SQLException {
        if (table != null && table.getTableType() != null &&
            table.getTableType().toUpperCase(Locale.ROOT).contains("VIEW")) {
            throw new SQLException("Hive 目标表是视图，不能写入：" + table.getTable());
        }
        if (!HiveTableWriter.INSTANCE.supports(eventType)) {
            throw new SQLException(
                "Hive 首期仅支持 INSERT/APPEND/OVERWRITE 写入，当前模式：" + eventType +
                "；UPSERT/DELETE/REPLACE 需要 ACID 事务表，请改用 SqlSink。"
            );
        }
    }

    @Override
    public boolean supportsTableWrite(DatasourceInfo info, TableMeta table, String eventType) {
        return table != null && HiveTableWriter.INSTANCE.supports(eventType);
    }

    @Override
    public String writeTable(DatasourceInfo info, Connection connection, TableMeta table, JSONArray records,
                             String eventType, Map<String, String> columnMapping) throws SQLException {
        return HiveTableWriter.INSTANCE.write(connection, table, records, eventType, columnMapping);
    }

    /**
     * Hive 的 OVERWRITE 由 {@link HiveTableWriter} 在首个批次执行
     * {@code INSERT OVERWRITE TABLE}，这里返回空白表示跳过通用清表步骤。
     */
    @Override
    public String clearTableSql(String qualifiedTableName) {
        return "";
    }

    @Override
    public boolean handlesEmptyOverwrite() {
        return true;
    }

    // ------------------------------------------------------------------ 读取值归一化

    @Override
    public Object readQueryValue(ResultSet rs, int index, int sqlType, String typeName) throws SQLException {
        // Hive 复杂类型可能返回 java.sql.Array / Struct / Map，统一转成可 JSON 序列化的结构
        return JdbcValueNormalizer.normalize(rs.getObject(index));
    }

    /**
     * Hive JDBC 在结果集读完后继续调用 {@code getUpdateCount()} 会等待一个已经结束的操作状态，
     * 在 Hive 4.x + Tez 上可能长期阻塞；结果集本身已经是最终结果，直接结束读取。
     */
    @Override
    public boolean completesAfterResultSet() {
        return true;
    }

    @Override
    public Object normalizeReadValue(ColumnMeta column, Object value) {
        return JdbcValueNormalizer.normalize(value);
    }

    // ------------------------------------------------------------------ Hive 元数据兜底

    private List<String> showDatabases(Connection conn) throws SQLException {
        Set<String> schemas = new LinkedHashSet<>();
        try (Statement statement = conn.createStatement(); ResultSet rs = statement.executeQuery("SHOW DATABASES")) {
            while (rs.next()) {
                String schema = rs.getString(1);
                if (schema != null && !schema.isBlank()) {
                    schemas.add(schema);
                }
            }
        }
        return new ArrayList<>(schemas);
    }

    private List<TableMeta> showTables(Connection conn, String schema, String search) throws SQLException {
        String sql = "SHOW TABLES" + (schema == null || schema.isBlank() ? "" : " IN " + quote(lower(schema)));
        List<TableMeta> tables = new ArrayList<>();
        try (Statement statement = conn.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                String name = tableName(rs);
                if (name == null || name.isBlank()) {
                    continue;
                }
                TableMeta table = new TableMeta(name);
                table.setSchema(lower(schema));
                table.setTableType("TABLE");
                tables.add(table);
            }
        }
        return filterTables(tables, search);
    }

    private List<TableMeta> filterTables(List<TableMeta> tables, String search) {
        if (search == null || search.isBlank()) {
            return tables;
        }
        String keyword = search.toLowerCase(Locale.ROOT);
        List<TableMeta> filtered = new ArrayList<>();
        for (TableMeta table : tables) {
            if (table.getTable() != null && table.getTable().toLowerCase(Locale.ROOT).contains(keyword)) {
                filtered.add(table);
            }
        }
        return filtered;
    }

    private List<TableMeta> applyLimit(List<TableMeta> tables, Integer limit) {
        if (limit == null || limit <= 0 || tables.size() <= limit) {
            return tables;
        }
        return new ArrayList<>(tables.subList(0, limit));
    }

    private TableMeta describeTable(Connection conn, String schema, String table) throws SQLException {
        String sql = "DESCRIBE " + qualifiedTableName(null, schema, table);
        List<ColumnMeta> columns = new ArrayList<>();
        try (Statement statement = conn.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                String name = rs.getString(1);
                if (name == null || name.isBlank()) {
                    continue;
                }
                String trimmed = name.trim();
                // 分区表 DESCRIBE 输出中的 "# Partition Information" / "# col_name ..." 等标题行
                if (trimmed.startsWith("#")) {
                    continue;
                }
                String type = rs.getString(2);
                if (type == null || type.isBlank()) {
                    continue;
                }
                ColumnMeta column = new ColumnMeta(trimmed, type.trim());
                applyTypeAttributes(column, type);
                column.setComment(rs.getString(3));
                columns.add(column);
            }
        }
        if (columns.isEmpty()) {
            throw new SQLException("Hive 表不存在或没有可读字段：" + qualifiedTableName(null, schema, table));
        }
        TableMeta tableMeta = new TableMeta(table, columns);
        tableMeta.setSchema(schema);
        tableMeta.setTableType("TABLE");
        tableMeta.setDbType(typeName());
        return tableMeta;
    }

    private static void applyTypeAttributes(ColumnMeta column, String type) {
        String upper = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        Matcher decimal = TYPE_PRECISION.matcher(upper);
        if (decimal.find()) {
            int precision = parsePositive(decimal.group(1));
            int scale = Math.max(parsePositive(decimal.group(2)), 0);
            column.setPrecision(precision);
            column.setScale(scale);
            return;
        }
        Matcher length = TYPE_LENGTH.matcher(upper);
        if (length.find()) {
            int size = parsePositive(length.group(1));
            column.setLength(size);
            column.setPrecision(size);
        }
    }

    private static int parsePositive(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String readTableComment(Connection conn, String schema, String table) {
        String sql = "DESCRIBE FORMATTED " + qualifiedTableName(null, schema, table);
        try (Statement statement = conn.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            boolean tableParameters = false;
            while (rs.next()) {
                String line = rs.getString(1);
                if (line == null) {
                    continue;
                }
                String trimmed = line.trim();
                if (trimmed.startsWith("Table Parameters:")) {
                    tableParameters = true;
                    continue;
                }
                if (tableParameters && trimmed.startsWith("#")) {
                    break;
                }
                if (tableParameters && (trimmed.startsWith("comment ") || trimmed.startsWith("comment\t"))) {
                    String comment = trimmed.substring("comment".length()).trim();
                    return comment.isBlank() ? null : comment;
                }
            }
        } catch (SQLException | RuntimeException ignored) {
            // 注释不是关键元数据，读取失败时保持为空
        }
        return null;
    }

    private static String tableName(ResultSet rs) throws SQLException {
        try {
            return rs.getString("tab_name");
        } catch (SQLException ignored) {
            return rs.getString(1);
        }
    }

    private static String quote(String identifier) {
        return "`" + (identifier == null ? "" : identifier.replace("`", "``")) + "`";
    }

    private static String escapeLiteral(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }
}
