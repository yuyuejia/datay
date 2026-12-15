package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datasource.DataSourceProviderFactory;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DriverStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * IoTDB 树模型端到端集成测试，默认跳过。
 *
 * <p>通过环境变量 {@code IOTDB_TREE_IT_URL} 开启，例如：
 * <pre>
 * IOTDB_TREE_IT_URL="jdbc:iotdb://127.0.0.1:16668/" mvn -pl datay-core test -Dtest=IotdbTreeIntegrationTest
 * </pre>
 *
 * <p>可用于 IoTDB 1.3.x 或 2.0.x 的树模型；测试前需将对应版本的
 * {@code iotdb-jdbc-<version>-jar-with-dependencies.jar} 上传到
 * {@code drivers/iotdb_tree/default/}。
 */
class IotdbTreeIntegrationTest {

    @Test
    void browsesTreeDevicesWritesAndClears() throws Exception {
        String url = System.getenv("IOTDB_TREE_IT_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未设置 IOTDB_TREE_IT_URL，跳过 IoTDB 树模型集成测试");
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled("IOTDB_TREE"),
            "IoTDB 树模型 JDBC 驱动未安装，请先上传 iotdb-jdbc-*-jar-with-dependencies.jar 到 drivers/iotdb_tree/default/"
        );
        assertInstanceOf(
            IotdbTreeDataSourceProvider.class,
            DataSourceProviderFactory.provider("IOTDB_TREE")
        );

        String database = "root.datay_it_" + Long.toString(System.nanoTime(), 36);
        String table = "d1";
        String device = database + "." + table;
        DatasourceInfo info = new DatasourceInfo();
        info.setType("IOTDB_TREE");
        info.setUrl(url);
        info.setUsername(envOrDefault("IOTDB_TREE_IT_USER", "root"));
        info.setPassword(envOrDefault("IOTDB_TREE_IT_PASSWORD", "root"));
        info.setDbschema(database);

        IotdbTreeDataSourceProvider provider = new IotdbTreeDataSourceProvider();
        String qualifiedDevice = provider.qualifiedTableName(info, database, table);
        try {
            try (Connection connection = provider.openConnection(info)) {
                provider.prepareTableCreate(info, connection, null, database);
                assertTrue(provider.getSchemas(connection).contains(database));

                TableMeta expected = treeTable(database, table);
                String ddl = DatabaseConverter.generateTableDDL("IOTDB_TREE", expected);
                try (Statement statement = connection.createStatement()) {
                    statement.execute(ddl);
                }
                assertTrue(provider.tableExists(connection, database, table));

                List<String> tables = new ArrayList<>();
                for (TableMeta meta : provider.getTables(connection, database, null, null)) {
                    tables.add(meta.getTable());
                }
                assertTrue(tables.contains(table), "设备清单应包含 " + table + "，实际：" + tables);

                TableMeta actual = provider.getTableMeta(connection, database, table);
                assertEquals(database, actual.getSchema());
                assertEquals(table, actual.getTable());
                assertEquals("time", actual.columns().get(0).getName());
                assertTrue(hasColumn(actual, "s1"));
                assertTrue(hasColumn(actual, "s2"));
                assertTrue(hasColumn(actual, "label"));

                LocalDateTime timestamp = LocalDateTime.of(2026, 1, 1, 0, 0, 0);
                insert(connection, actual, timestamp, 1.5d, 10, "first");
                assertEquals(1, count(connection, device, "s1"));
                insert(connection, actual, timestamp, 2.5d, 20, "second");
                assertEquals(1, count(connection, device, "s1"));

                String clearSql = provider.clearTableSql(qualifiedDevice);
                assertFalse(clearSql.isBlank());
                try (Statement statement = connection.createStatement()) {
                    statement.execute(clearSql);
                }
                assertEquals(0, count(connection, device, "s1"));

                // UPDATE 模式准备语句使用的按时间 DELETE 语法可用
                insert(connection, actual, timestamp, 3.5d, 30, "third");
                String deleteSql = DatabaseConverter.generateWriteSQL("IOTDB_TREE", actual, "delete");
                try (PreparedStatement statement = connection.prepareStatement(deleteSql)) {
                    DatabaseConverter.bindParameter(
                        "IOTDB_TREE",
                        statement,
                        1,
                        actual.columns().get(0),
                        timestamp
                    );
                    statement.executeUpdate();
                }
                assertEquals(0, count(connection, device, "s1"));

                SQLException error = assertThrows(
                    SQLException.class,
                    () -> provider.validateWriteTarget(info, connection, actual, "DELETE")
                );
                assertTrue(error.getMessage().contains("SqlSink"));
            }
        } finally {
            try (Connection connection = provider.openConnection(info)) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("DELETE DATABASE " + database);
                }
            } catch (SQLException ignored) {
                // 清理失败不影响已验证结果
            }
        }
    }

    private TableMeta treeTable(String database, String table) {
        TableMeta tableMeta = new TableMeta(table, new ArrayList<>());
        tableMeta.setSchema(database);
        tableMeta.setDbType("IOTDB_TREE");
        tableMeta.columns().add(new ColumnMeta("time", "TIMESTAMP"));
        tableMeta.columns().add(new ColumnMeta("s1", "DOUBLE"));
        tableMeta.columns().add(new ColumnMeta("s2", "INT32"));
        tableMeta.columns().add(new ColumnMeta("label", "TEXT"));
        return tableMeta;
    }

    private static void insert(
        Connection connection,
        TableMeta table,
        LocalDateTime timestamp,
        double s1,
        int s2,
        String label
    ) throws SQLException {
        String sql = DatabaseConverter.generateWriteSQL("IOTDB_TREE", table, "append");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            List<ColumnMeta> columns = table.columns();
            for (int i = 0; i < columns.size(); i++) {
                ColumnMeta column = columns.get(i);
                Object value = switch (column.getName().toLowerCase()) {
                    case "time", "timestamp" -> timestamp;
                    case "s1" -> s1;
                    case "s2" -> s2;
                    case "label" -> label;
                    default -> null;
                };
                DatabaseConverter.bindParameter("IOTDB_TREE", statement, i + 1, column, value);
            }
            statement.executeUpdate();
        }
    }

    private static long count(Connection connection, String device, String measurement) throws SQLException {
        try (
            Statement statement = connection.createStatement();
            ResultSet rs = statement.executeQuery("SELECT COUNT(" + measurement + ") FROM " + device)
        ) {
            assertTrue(rs.next());
            return rs.getLong(1);
        }
    }

    private static ColumnMeta column(TableMeta table, String name) {
        for (ColumnMeta column : table.columns()) {
            if (column.getName() != null && column.getName().equalsIgnoreCase(name)) {
                return column;
            }
        }
        return null;
    }

    private static boolean hasColumn(TableMeta table, String name) {
        return column(table, name) != null;
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
