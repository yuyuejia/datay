package com.data.datasource.provider;

import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.PreviewStatement;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;
import com.data.metadata.impl.IotdbTreeConverter;
import com.data.metadata.util.IotdbJdbcSupport;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Apache IoTDB 树模型数据源 Provider（支持 IoTDB 1.3.x 与 2.0.x）。
 *
 * <p>树模型没有关系型表，Provider 把“数据库 → 设备 → 测量点”映射为
 * “schema → 表 → 列”：
 * <ul>
 *   <li>数据库（如 {@code root.sg}）作为 schema；</li>
 *   <li>设备（如 {@code root.sg.d1}）作为表，<b>表名是相对数据库的路径</b>（如 {@code d1}）；</li>
 *   <li>测量点作为列，时间列固定为 {@code time}；</li>
 *   <li>{@code SHOW DATABASES}、{@code SHOW DEVICES <db>.**}、{@code SHOW TIMESERIES <device>.*}
 *       用于元数据读取，避免依赖不同版本 JDBC 元数据的差异；{@code *} 只匹配直属测量点，
 *       不包含子设备。</li>
 * </ul>
 *
 * <p>与表模型一样，驱动不随平台预置，需要用户上传官方 JDBC 完整包。连接 URL 使用
 * {@code jdbc:iotdb://host:6667/}，不带数据库路径和 {@code sql_dialect} 参数，兼容 1.3.x
 * 驱动；数据库通过默认 Schema 指定。树模型的覆盖写入使用
 * {@code DELETE FROM device.*}（只清理直属测量点；1.3.x/2.0.x 实测
 * {@code DELETE FROM device} 不会删除数据），通用按行 DELETE 会被拒绝。
 */
@DataSourceRegister("iotdb_tree")
public class IotdbTreeDataSourceProvider extends JdbcDataSourceProvider {

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return new DataSourceTypeDescriptor()
            .setType(IotdbJdbcSupport.TYPE_TREE)
            .setDisplayName("Apache IoTDB (Tree)")
            .setJdbc(true)
            .setDefaultPort("6667")
            .setDriverClassName(IotdbJdbcSupport.DRIVER_CLASS)
            .setJdbcUrlTemplate(IotdbJdbcSupport.TREE_URL_TEMPLATE)
            .setSupportedVersions(IotdbJdbcSupport.TREE_VERSIONS)
            .setDriverJars(IotdbJdbcSupport.driverJars(IotdbJdbcSupport.TREE_VERSIONS))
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
        return IotdbJdbcSupport.isTreeModelUrl(url);
    }

    @Override
    public String resolveJdbcUrl(String url) {
        return IotdbJdbcSupport.ensureTreeDialect(url);
    }

    @Override
    public TypeConverter createTypeConverter() {
        return new IotdbTreeConverter();
    }

    @Override
    public String getTestQuery() {
        // IoTDB 不支持无 FROM 的 SELECT 1
        return "SHOW DATABASES";
    }

    @Override
    public String clearTableSql(String qualifiedTableName) {
        // 树模型必须带通配符；DELETE FROM device 在 1.3.x/2.0.x 中不会删除数据。
        // 使用 .* 只清理当前设备的直属测量点，保留子设备数据。
        return "DELETE FROM " + qualifiedTableName + ".*";
    }

    @Override
    public String quoteSourceTableName(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            return tableName;
        }
        return IotdbJdbcSupport.quoteTreePath(tableName);
    }

    @Override
    public String qualifiedTableName(DatasourceInfo info, String schema, String table) {
        return IotdbJdbcSupport.quoteTreePath(IotdbJdbcSupport.treeDevicePath(schema, table));
    }

    @Override
    protected String quotePreviewIdentifier(String identifier) {
        return IotdbJdbcSupport.quoteTreeIdentifier(identifier);
    }

    @Override
    public PreviewStatement buildPreviewStatement(DatasourceInfo info, String schema, String table, int limit) {
        String device = IotdbJdbcSupport.treeDevicePath(schema, table);
        String qualified = IotdbJdbcSupport.quoteTreePath(device);
        String sql = "SELECT * FROM " + qualified;
        if (limit > 0) {
            sql += " LIMIT " + limit;
        }
        return new PreviewStatement(sql, device);
    }

    @Override
    public void validateWriteTarget(DatasourceInfo info, Connection connection, TableMeta table, String eventType)
        throws SQLException {
        if (eventType != null && "DELETE".equalsIgnoreCase(eventType.trim())) {
            throw new SQLException(
                "IoTDB 树模型不支持通用 ETL 的按行 DELETE（没有关系型主键，无法安全定位数据）。" +
                "请使用 SqlSink 按时间列或路径自定义删除条件"
            );
        }
    }

    // ------------------------------------------------------------------ 元数据

    @Override
    public List<String> getSchemas(Connection conn) throws SQLException {
        return showDatabases(conn);
    }

    @Override
    public List<TableMeta> getTables(Connection conn, String schema, Integer limit, String search) throws SQLException {
        if (hasText(schema)) {
            return listDevices(conn, schema.trim(), search, limit);
        }
        List<String> databases = showDatabases(conn);
        databases.sort(Comparator.comparingInt(String::length).reversed());
        List<TableMeta> result = new ArrayList<>();
        try (
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery("SHOW DEVICES")
        ) {
            while (rs.next()) {
                String device = IotdbJdbcSupport.stringValue(rs, "Device", 1);
                if (!hasText(device)) {
                    continue;
                }
                String database = matchingDatabase(device, databases);
                String table = relativeDevice(device, database);
                if (!matchesSearch(table, search)) {
                    continue;
                }
                result.add(deviceTableMeta(database, table));
                if (limit != null && limit > 0 && result.size() >= limit) {
                    break;
                }
            }
        }
        return result;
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
        if (!hasText(table)) {
            throw new SQLException("读取 IoTDB 树模型设备结构需要指定设备路径");
        }
        String database = hasText(schema) ? schema.trim() : null;
        String device;
        String tableName = table;
        if (hasText(database)) {
            device = devicePath(database, table);
            if (hasText(table) && table.startsWith(database + ".")) {
                tableName = table.substring(database.length() + 1);
            }
        } else {
            List<String> databases = showDatabases(conn);
            databases.sort(Comparator.comparingInt(String::length).reversed());
            database = matchingDatabase(table, databases);
            device = table;
            tableName = relativeDevice(table, database);
        }

        List<ColumnMeta> columns = new ArrayList<>();
        ColumnMeta timeColumn = new ColumnMeta("time", "TIMESTAMP");
        timeColumn.setNullable(false);
        timeColumn.setPrimaryKey(false);
        columns.add(timeColumn);

        // 只读取直属测量点：使用 .** 会把子设备的测量点也列为当前设备的列。
        String sql = "SHOW TIMESERIES " + IotdbJdbcSupport.treeDirectPattern(device);
        try (
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(sql)
        ) {
            while (rs.next()) {
                String timeseries = IotdbJdbcSupport.stringValue(rs, "Timeseries", 1);
                if (!hasText(timeseries)) {
                    continue;
                }
                String measurement = relativeMeasurement(device, timeseries);
                if (!hasText(measurement)) {
                    continue;
                }
                String type = IotdbJdbcSupport.stringValue(rs, "DataType", 4);
                ColumnMeta column = new ColumnMeta(measurement, type);
                column.setNullable(true);
                column.setPrimaryKey(false);
                columns.add(column);
            }
        }
        if (columns.size() <= 1) {
            throw new SQLException("Table " + tableName + " not found.");
        }
        TableMeta tableMeta = new TableMeta(tableName, columns);
        tableMeta.setSchema(database);
        tableMeta.setCatalog(null);
        tableMeta.setTableType("TABLE");
        tableMeta.setDbType(typeName());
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
        return getTableMeta(conn, schema, table);
    }

    @Override
    public TableMeta getTableDetail(
        Connection conn,
        String catalog,
        String schema,
        String table
    ) throws SQLException {
        return getTableMeta(conn, catalog, schema, table);
    }

    @Override
    public boolean tableExists(Connection conn, String schema, String table) throws SQLException {
        if (!hasText(table)) {
            return false;
        }
        String device = hasText(schema) && !table.startsWith(schema + ".") ? schema + "." + table : table;
        String sql = "SHOW DEVICES " + IotdbJdbcSupport.quoteTreePath(device);
        try (
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(sql)
        ) {
            while (rs.next()) {
                String found = IotdbJdbcSupport.stringValue(rs, "Device", 1);
                if (device.equals(found)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public void prepareTableCreate(
        DatasourceInfo info,
        Connection connection,
        String catalog,
        String schema
    ) throws SQLException {
        String database = hasText(schema) ? schema.trim() : catalog;
        if (!hasText(database)) {
            return;
        }
        for (String existing : showDatabases(connection)) {
            if (database.equals(existing)) {
                return;
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + IotdbJdbcSupport.quoteTreePath(database));
        } catch (SQLException e) {
            // 并发创建时可能已被其他任务创建，回读一次确认
            if (!showDatabases(connection).contains(database)) {
                throw e;
            }
        }
    }

    // ------------------------------------------------------------------ 辅助

    private List<TableMeta> listDevices(Connection conn, String database, String search, Integer limit)
        throws SQLException {
        List<TableMeta> result = new ArrayList<>();
        String sql = "SHOW DEVICES " + IotdbJdbcSupport.treePattern(database);
        try (
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(sql)
        ) {
            while (rs.next()) {
                String device = IotdbJdbcSupport.stringValue(rs, "Device", 1);
                if (!hasText(device)) {
                    continue;
                }
                String table = relativeDevice(device, database);
                if (!matchesSearch(table, search)) {
                    continue;
                }
                result.add(deviceTableMeta(database, table));
                if (limit != null && limit > 0 && result.size() >= limit) {
                    break;
                }
            }
        }
        return result;
    }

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

    private static TableMeta deviceTableMeta(String database, String table) {
        TableMeta tableMeta = new TableMeta(table);
        tableMeta.setSchema(database);
        tableMeta.setCatalog(null);
        tableMeta.setTableType("TABLE");
        tableMeta.setDbType(IotdbJdbcSupport.TYPE_TREE);
        return tableMeta;
    }

    private static String matchingDatabase(String device, List<String> databases) {
        for (String database : databases) {
            if (device.equals(database) || device.startsWith(database + ".")) {
                return database;
            }
        }
        return null;
    }

    private static String relativeDevice(String device, String database) {
        if (database != null && device.startsWith(database + ".")) {
            return device.substring(database.length() + 1);
        }
        return device;
    }

    private static String relativeMeasurement(String device, String timeseries) {
        if (timeseries.startsWith(device + ".")) {
            return timeseries.substring(device.length() + 1);
        }
        int dot = timeseries.lastIndexOf('.');
        return dot >= 0 ? timeseries.substring(dot + 1) : timeseries;
    }

    private static String devicePath(String database, String table) {
        if (!hasText(database)) {
            return table;
        }
        if (!hasText(table) || table.equals(database) || table.startsWith(database + ".")) {
            return table;
        }
        return database + "." + table;
    }

    private static boolean matchesSearch(String table, String search) {
        if (!hasText(search)) {
            return true;
        }
        return table != null && table.toLowerCase(Locale.ROOT).contains(search.trim().toLowerCase(Locale.ROOT));
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
