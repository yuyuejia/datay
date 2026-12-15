package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.PreviewStatement;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.IotdbTreeConverter;
import com.data.metadata.util.DBUtils;
import com.data.metadata.util.IotdbJdbcSupport;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IotdbTreeDataSourceProviderTest {

    @Test
    void isRegisteredForIotdbTreeModel() {
        DataSourceProvider provider = DataSourceProviderFactory.provider("IOTDB_TREE");
        assertNotNull(provider);
        assertInstanceOf(IotdbTreeDataSourceProvider.class, provider);
        assertTrue(DataSourceProviderFactory.hasType("IOTDB_TREE"));
        assertInstanceOf(IotdbTreeConverter.class, DatabaseConverter.getConverter("IOTDB_TREE"));
        assertEquals("IOTDB_TREE", DBUtils.getDBType("IOTDB_TREE", "jdbc:mysql://localhost:3306/demo"));
        assertEquals("IOTDB_TREE", DBUtils.getDBType("jdbc:iotdb://localhost:6667/"));
        assertInstanceOf(
            IotdbTreeDataSourceProvider.class,
            DataSourceProviderFactory.providerForUrl("jdbc:iotdb://localhost:6667/")
        );
    }

    @Test
    void declaresTreeModelDescriptor() {
        DataSourceTypeDescriptor descriptor = new IotdbTreeDataSourceProvider().descriptors().get(0);

        assertEquals("IOTDB_TREE", descriptor.getType());
        assertEquals("Apache IoTDB (Tree)", descriptor.getDisplayName());
        assertEquals("6667", descriptor.getDefaultPort());
        assertEquals("org.apache.iotdb.jdbc.IoTDBDriver", descriptor.getDriverClassName());
        assertEquals(IotdbJdbcSupport.TREE_URL_TEMPLATE, descriptor.getJdbcUrlTemplate());
        assertTrue(descriptor.isJdbc());
        assertFalse(descriptor.isDriverPreinstalled());
        assertTrue(descriptor.getSupportedVersions().contains("1.3.7"));
        assertTrue(descriptor.getSupportedVersions().contains("2.0.12"));
        assertEquals(
            "iotdb-jdbc-1.3.7-jar-with-dependencies.jar",
            descriptor.getDriverJarForVersion("1.3.7")
        );
        assertEquals("timeseries", descriptor.getCategory());
        assertEquals(Boolean.FALSE, descriptor.getUi().get("databaseEnabled"));
        assertEquals(Boolean.TRUE, descriptor.getUi().get("schemaEnabled"));
    }

    @Test
    void recognizesOnlyTreeModelUrls() {
        IotdbTreeDataSourceProvider provider = new IotdbTreeDataSourceProvider();
        assertTrue(provider.supportsUrl("jdbc:iotdb://localhost:6667/"));
        assertTrue(provider.supportsUrl("jdbc:iotdb://localhost:6667?sql_dialect=tree"));
        assertFalse(provider.supportsUrl("jdbc:iotdb://localhost:6667?sql_dialect=table"));
        assertFalse(provider.supportsUrl("jdbc:mysql://localhost:3306/demo"));
    }

    @Test
    void rejectsTableDialectOnTreeConnection() {
        IotdbTreeDataSourceProvider provider = new IotdbTreeDataSourceProvider();
        assertEquals(
            "jdbc:iotdb://localhost:6667/",
            provider.resolveJdbcUrl("jdbc:iotdb://localhost:6667/")
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> provider.resolveJdbcUrl("jdbc:iotdb://localhost:6667?sql_dialect=table")
        );
    }

    @Test
    void buildsTreeQueriesAndNames() {
        IotdbTreeDataSourceProvider provider = new IotdbTreeDataSourceProvider();
        DatasourceInfo info = new DatasourceInfo();
        info.setType("IOTDB_TREE");
        info.setUrl("jdbc:iotdb://localhost:6667/");

        assertEquals("SHOW DATABASES", provider.getTestQuery());
        assertEquals("DELETE FROM root.sg.d1.**", provider.clearTableSql("root.sg.d1"));
        assertEquals("root.sg.d1", provider.quoteSourceTableName("root.sg.d1"));
        assertEquals("root.sg.`dev-1`", provider.quoteSourceTableName("root.sg.dev-1"));
        assertEquals("root.sg.`dev-1`", provider.qualifiedTableName(info, "root.sg", "dev-1"));

        PreviewStatement statement = provider.buildPreviewStatement(info, "root.sg", "d1", 10);
        assertEquals("SELECT * FROM root.sg.d1 LIMIT 10", statement.sql());
        assertEquals("root.sg.d1", statement.table());
    }

    @Test
    void rejectsGenericDeleteWrites() {
        IotdbTreeDataSourceProvider provider = new IotdbTreeDataSourceProvider();
        TableMeta table = new TableMeta("d1");
        table.setSchema("root.sg");

        SQLException error = assertThrows(
            SQLException.class,
            () -> provider.validateWriteTarget(null, null, table, "DELETE")
        );
        assertTrue(error.getMessage().contains("SqlSink"));
    }

    @Test
    void readsTreeMetadataFromShowStatements() throws Exception {
        Map<String, QueryResult> results = new LinkedHashMap<>();
        results.put("SHOW DATABASES", result(new String[] { "Database" }, new Object[] { "root.sg" }));
        results.put(
            "SHOW DEVICES root.sg.**",
            result(
                new String[] { "Device", "IsAligned" },
                new Object[] { "root.sg.d1", "false" },
                new Object[] { "root.sg.plant.d2", "true" }
            )
        );
        results.put(
            "SHOW TIMESERIES root.sg.d1.**",
            result(
                new String[] { "Timeseries", "Alias", "Database", "DataType" },
                new Object[] { "root.sg.d1.s1", null, "root.sg", "DOUBLE" },
                new Object[] { "root.sg.d1.s2", null, "root.sg", "INT32" }
            )
        );
        results.put(
            "SHOW TIMESERIES root.sg.missing.**",
            result(new String[] { "Timeseries", "Alias", "Database", "DataType" })
        );
        results.put(
            "SHOW DEVICES root.sg.d1",
            result(new String[] { "Device" }, new Object[] { "root.sg.d1" })
        );
        results.put(
            "SHOW DEVICES root.sg.missing",
            result(new String[] { "Device" })
        );
        Connection connection = fakeConnection(results);
        IotdbTreeDataSourceProvider provider = new IotdbTreeDataSourceProvider();

        assertEquals(List.of("root.sg"), provider.getSchemas(connection));
        List<TableMeta> tables = provider.getTables(connection, "root.sg", null, null);
        assertEquals(2, tables.size());
        assertEquals("d1", tables.get(0).getTable());
        assertEquals("plant.d2", tables.get(1).getTable());
        assertEquals("root.sg", tables.get(0).getSchema());
        assertEquals("IOTDB_TREE", tables.get(0).getDbType());

        List<TableMeta> filtered = provider.getTables(connection, "root.sg", null, "plant");
        assertEquals(1, filtered.size());
        assertEquals("plant.d2", filtered.get(0).getTable());
        assertEquals(1, provider.getTables(connection, "root.sg", 1, null).size());

        TableMeta meta = provider.getTableMeta(connection, "root.sg", "d1");
        assertEquals("root.sg", meta.getSchema());
        assertEquals("d1", meta.getTable());
        assertEquals(
            List.of("time", "s1", "s2"),
            meta.columns().stream().map(ColumnMeta::getName).toList()
        );
        assertEquals(
            List.of("TIMESTAMP", "DOUBLE", "INT32"),
            meta.columns().stream().map(ColumnMeta::getType).toList()
        );
        assertEquals("IOTDB_TREE", meta.getDbType());

        TableMeta fullPathMeta = provider.getTableMeta(connection, null, "root.sg.d1");
        assertEquals("root.sg", fullPathMeta.getSchema());
        assertEquals("d1", fullPathMeta.getTable());

        assertTrue(provider.tableExists(connection, "root.sg", "d1"));
        assertFalse(provider.tableExists(connection, "root.sg", "missing"));
        assertThrows(SQLException.class, () -> provider.getTableMeta(connection, "root.sg", "missing"));
    }

    private static QueryResult result(String[] labels, Object[]... rows) {
        return new QueryResult(List.of(labels), List.of(rows));
    }

    private static Connection fakeConnection(Map<String, QueryResult> results) {
        Statement statement = (Statement) Proxy.newProxyInstance(
            IotdbTreeDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { Statement.class },
            (proxy, method, args) -> {
                if ("executeQuery".equals(method.getName())) {
                    String sql = (String) args[0];
                    QueryResult result = results.get(sql);
                    if (result == null) {
                        throw new SQLException("Unexpected SQL: " + sql);
                    }
                    return fakeResultSet(result);
                }
                return defaultValue(method.getReturnType());
            }
        );
        return (Connection) Proxy.newProxyInstance(
            IotdbTreeDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { Connection.class },
            (proxy, method, args) -> {
                if ("createStatement".equals(method.getName())) {
                    return statement;
                }
                return defaultValue(method.getReturnType());
            }
        );
    }

    private static ResultSet fakeResultSet(QueryResult result) {
        int[] cursor = new int[] { -1 };
        return (ResultSet) Proxy.newProxyInstance(
            IotdbTreeDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { ResultSet.class },
            (proxy, method, args) -> {
                if ("next".equals(method.getName())) {
                    cursor[0]++;
                    return cursor[0] < result.rows.size();
                }
                if ("getString".equals(method.getName())) {
                    Object[] row = result.rows.get(cursor[0]);
                    int index = args[0] instanceof String
                        ? indexOf(result.labels, (String) args[0])
                        : ((Number) args[0]).intValue() - 1;
                    if (index < 0 || index >= row.length) {
                        throw new SQLException("Unknown column: " + args[0]);
                    }
                    Object value = row[index];
                    return value == null ? null : value.toString();
                }
                return defaultValue(method.getReturnType());
            }
        );
    }

    private static int indexOf(List<String> labels, String label) {
        for (int i = 0; i < labels.size(); i++) {
            if (labels.get(i).equalsIgnoreCase(label)) {
                return i;
            }
        }
        return -1;
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        return null;
    }

    private record QueryResult(List<String> labels, List<Object[]> rows) {}
}
