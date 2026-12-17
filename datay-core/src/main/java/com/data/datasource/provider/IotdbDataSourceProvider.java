package com.data.datasource.provider;

import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;
import com.data.metadata.impl.IotdbConverter;
import com.data.metadata.util.IotdbJdbcSupport;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Apache IoTDB 2.0 表模型数据源 Provider。
 *
 * <p>表模型以数据库为 schema，元数据直接读取 {@code information_schema}（JDBC 驱动已实现
 * {@code getTables}/{@code getColumns}），读取失败时回退到 {@code SHOW DATABASES} /
 * {@code SHOW TABLES} / {@code DESC}。连接 URL 必须带 {@code sql_dialect=table}，Provider
 * 会在需要时自动补齐；数据库通过数据源的默认 Schema 指定，不放在 URL 路径中，以兼容
 * 树模型和不同驱动版本。
 *
 * <p>驱动不随平台预置，需要在数据源页面「JDBC 驱动」上传官方
 * {@code iotdb-jdbc-<version>-jar-with-dependencies.jar}。表模型的写入模式：
 * APPEND/INSERT/UPDATE 均使用 INSERT（相同时间戳会更新字段），OVERWRITE 使用
 * {@code DELETE FROM table}，通用按行 DELETE 会被拒绝（IoTDB 没有关系型主键）。
 */
@DataSourceRegister("iotdb")
public class IotdbDataSourceProvider extends JdbcDataSourceProvider {
    private static final String[] TABLE_TYPES = new String[] { "TABLE", "VIEW" };

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return new DataSourceTypeDescriptor()
            .setType(IotdbJdbcSupport.TYPE_TABLE)
            .setDisplayName("Apache IoTDB")
            .setJdbc(true)
            .setDefaultPort("6667")
            .setDriverClassName(IotdbJdbcSupport.DRIVER_CLASS)
            .setJdbcUrlTemplate(IotdbJdbcSupport.TABLE_URL_TEMPLATE)
            .setSupportedVersions(IotdbJdbcSupport.TABLE_VERSIONS)
            .setDriverJars(IotdbJdbcSupport.driverJars(IotdbJdbcSupport.TABLE_VERSIONS))
            .setDriverPreinstalled(false)
            .setCategory("timeseries")
            .setCategories(List.of("timeseries"))
            .setVendor("Apache")
            .setSqlDialect("sql")
            .setSqlFormatterDialect("sql")
            .setDocsUrl("https://iotdb.apache.org/")
            .setUi(Map.<String, Object>of("databaseEnabled", false, "schemaEnabled", true));
    }

    @Override
    protected List<String> urlPrefixes() {
        return IotdbJdbcSupport.urlPrefixes();
    }

    @Override
    public boolean supportsUrl(String url) {
        return IotdbJdbcSupport.isTableModelUrl(url);
    }

    @Override
    public String resolveJdbcUrl(String url) {
        return IotdbJdbcSupport.ensureTableDialect(url);
    }

    @Override
    public TypeConverter createTypeConverter() {
        return new IotdbConverter();
    }

    @Override
    public String getTestQuery() {
        // IoTDB 不支持无 FROM 的 SELECT 1
        return "SHOW DATABASES";
    }

    @Override
    public String clearTableSql(String qualifiedTableName) {
        return "DELETE FROM " + qualifiedTableName;
    }

    @Override
    public String normalizeTargetTableName(DatasourceInfo info, String tableName) {
        return tableName == null ? null : tableName.toLowerCase(Locale.ROOT);
    }

    @Override
    public String quoteSourceTableName(String tableName) {
        return IotdbJdbcSupport.quoteTableIdentifierIfNeeded(tableName);
    }

    @Override
    public String qualifiedTableName(DatasourceInfo info, String schema, String table) {
        return IotdbJdbcSupport.qualifiedTable(schema, table);
    }

    @Override
    protected String quotePreviewIdentifier(String identifier) {
        return IotdbJdbcSupport.quoteTableIdentifier(identifier);
    }

    @Override
    public void validateWriteTarget(DatasourceInfo info, Connection connection, TableMeta table, String eventType)
        throws SQLException {
        if (eventType != null && "DELETE".equalsIgnoreCase(eventType.trim())) {
            throw new SQLException(
                "IoTDB 不支持通用 ETL 的按行 DELETE（没有关系型主键，无法安全定位数据）。" +
                "请使用 SqlSink 按时间列或标签自定义删除条件"
            );
        }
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
            // 驱动元数据异常时回退到 SHOW DATABASES
        }
        return showDatabases(conn);
    }

    @Override
    public List<TableMeta> getTables(Connection conn, String schema, Integer limit, String search) throws SQLException {
        if (!hasText(schema)) {
            List<TableMeta> all = new ArrayList<>();
            for (String database : getSchemas(conn)) {
                all.addAll(getTables(conn, database, null, search));
            }
            return applyLimit(all, limit);
        }
        String database = schema.trim();
        List<TableMeta> tables = new ArrayList<>();
        try {
            tables = JdbcMetadata.readTableList(conn, null, database, TABLE_TYPES, null, null, false);
        } catch (SQLException | RuntimeException ignored) {
            tables = new ArrayList<>();
        }
        if (tables.isEmpty()) {
            tables = showTables(conn, database);
        }
        for (TableMeta table : tables) {
            table.setSchema(database);
            table.setCatalog(null);
            table.setDbType(typeName());
        }
        return applyLimit(filterTables(tables, search), limit);
    }

    @Override
    public List<TableMeta> getTables(
        Connection conn,
        String catalog,
        String schema,
        Integer limit,
        String search
    ) throws SQLException {
        return getTables(conn, hasText(schema) ? schema : catalog, limit, search);
    }

    @Override
    public TableMeta getTableMeta(Connection conn, String schema, String table) throws SQLException {
        String database = resolveDatabase(conn, schema, null);
        if (!hasText(database)) {
            database = resolveDatabase(conn, null, null);
        }
        if (!hasText(database)) {
            throw new SQLException("读取 IoTDB 表结构需要指定数据库（默认 Schema）");
        }
        String databaseName = database;
        TableMeta tableMeta;
        try {
            tableMeta = JdbcMetadata.readTableMeta(conn, null, databaseName, table);
        } catch (SQLException | RuntimeException jdbcError) {
            try {
                tableMeta = describeTable(conn, databaseName, table);
            } catch (SQLException describeError) {
                throw new SQLException(
                    "读取 IoTDB 表结构失败：" + databaseName + "." + table + "：" + describeError.getMessage(),
                    jdbcError
                );
            }
        }
        tableMeta.setSchema(databaseName);
        tableMeta.setCatalog(null);
        tableMeta.setDbType(typeName());
        clearPrimaryKeys(tableMeta);
        return tableMeta;
    }

    @Override
    public TableMeta getTableMeta(
        Connection conn,
        String catalog,
        String schema,
        String table
    ) throws SQLException {
        return getTableMeta(conn, hasText(schema) ? schema : catalog, table);
    }

    @Override
    public TableMeta getTableDetail(Connection conn, String schema, String table) throws SQLException {
        String database = resolveDatabase(conn, schema, null);
        TableMeta tableMeta = getTableMeta(conn, database, table);
        try {
            tableMeta.setComment(JdbcMetadata.getTableComment(conn, null, database, table));
        } catch (RuntimeException ignored) {
            // 注释不是必需元数据
        }
        try {
            tableMeta.setIndexes(JdbcMetadata.getTableIndexes(conn, null, database, table));
        } catch (SQLException | RuntimeException ignored) {
            // 部分 IoTDB 版本不支持标准索引元数据
        }
        return tableMeta;
    }

    @Override
    public TableMeta getTableDetail(
        Connection conn,
        String catalog,
        String schema,
        String table
    ) throws SQLException {
        return getTableDetail(conn, hasText(schema) ? schema : catalog, table);
    }

    @Override
    public boolean tableExists(Connection conn, String schema, String table) throws SQLException {
        try {
            if (!hasText(schema)) {
                return false;
            }
            boolean databaseExists = false;
            for (String database : getSchemas(conn)) {
                if (database != null && database.equalsIgnoreCase(schema)) {
                    databaseExists = true;
                    break;
                }
            }
            if (!databaseExists) {
                return false;
            }
            for (TableMeta candidate : getTables(conn, schema, null, table)) {
                if (candidate.getTable() != null && candidate.getTable().equalsIgnoreCase(table)) {
                    return true;
                }
            }
            return false;
        } catch (SQLException | RuntimeException e) {
            throw new SQLException("检查 IoTDB 表是否存在失败：" + table, e);
        }
    }

    @Override
    public void prepareTableCreate(
        DatasourceInfo info,
        Connection connection,
        String catalog,
        String schema
    ) throws SQLException {
        String database = hasText(schema) ? schema : catalog;
        if (!hasText(database)) {
            return;
        }
        for (String existing : showDatabases(connection)) {
            if (existing != null && existing.equalsIgnoreCase(database)) {
                return;
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute(
                "CREATE DATABASE IF NOT EXISTS " + IotdbJdbcSupport.quoteTableIdentifierIfNeeded(database)
            );
        }
    }

    // ------------------------------------------------------------------ 辅助

    private List<String> showDatabases(Connection conn) throws SQLException {
        List<String> databases = new ArrayList<>();
        try (
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery("SHOW DATABASES")
        ) {
            while (rs.next()) {
                String database = IotdbJdbcSupport.stringValue(rs, "Database", 1);
                if (hasText(database)) {
                    databases.add(database);
                }
            }
        }
        return databases;
    }

    private List<TableMeta> showTables(Connection conn, String database) throws SQLException {
        List<TableMeta> tables = new ArrayList<>();
        String sql = "SHOW TABLES FROM " + IotdbJdbcSupport.quoteTableIdentifierIfNeeded(database);
        try (
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(sql)
        ) {
            while (rs.next()) {
                String tableName = IotdbJdbcSupport.stringValue(rs, "TableName", 1);
                if (hasText(tableName)) {
                    tables.add(new TableMeta(tableName));
                }
            }
        }
        return tables;
    }

    private TableMeta describeTable(Connection conn, String database, String table) throws SQLException {
        String qualified = IotdbJdbcSupport.qualifiedTable(database, table);
        List<ColumnMeta> columns = new ArrayList<>();
        try (
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery("DESC " + qualified)
        ) {
            while (rs.next()) {
                String name = IotdbJdbcSupport.stringValue(rs, "ColumnName", 1);
                if (!hasText(name)) {
                    continue;
                }
                String type = IotdbJdbcSupport.stringValue(rs, "DataType", 2);
                ColumnMeta column = new ColumnMeta(name, type);
                try {
                    column.setComment(IotdbJdbcSupport.stringValue(rs, "Comment", 5));
                } catch (SQLException ignored) {
                    // 部分版本没有 Comment 列
                }
                columns.add(column);
            }
        }
        if (columns.isEmpty()) {
            throw new SQLException("Table " + table + " not found.");
        }
        TableMeta tableMeta = new TableMeta(table, columns);
        tableMeta.setSchema(database);
        return tableMeta;
    }

    private String resolveDatabase(Connection conn, String schema, String fallbackCatalog) {
        if (hasText(schema)) {
            return schema;
        }
        if (hasText(fallbackCatalog)) {
            return fallbackCatalog;
        }
        try {
            String catalog = conn.getCatalog();
            return hasText(catalog) ? catalog : null;
        } catch (SQLException e) {
            return null;
        }
    }

    private static void clearPrimaryKeys(TableMeta tableMeta) {
        if (tableMeta == null || tableMeta.columns() == null) {
            return;
        }
        for (ColumnMeta column : tableMeta.columns()) {
            column.setPrimaryKey(false);
            column.setAutoIncrement(false);
        }
    }

    private static List<TableMeta> filterTables(List<TableMeta> tables, String search) {
        if (!hasText(search)) {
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

    private static List<TableMeta> applyLimit(List<TableMeta> tables, Integer limit) {
        if (limit == null || limit <= 0 || tables.size() <= limit) {
            return tables;
        }
        return new ArrayList<>(tables.subList(0, limit));
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
