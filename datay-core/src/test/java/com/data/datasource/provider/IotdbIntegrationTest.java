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
 * IoTDB 表模型端到端集成测试，默认跳过。
 *
 * <p>启动方式见 {@code datay-core/src/test/docker/iotdb/README.md}，通过环境变量
 * {@code IOTDB_IT_URL} 开启，例如：
 * <pre>
 * IOTDB_IT_URL="jdbc:iotdb://127.0.0.1:16667?sql_dialect=table" mvn -pl datay-core test -Dtest=IotdbIntegrationTest
 * </pre>
 *
 * <p>测试前需将 {@code iotdb-jdbc-<version>-jar-with-dependencies.jar} 上传到
 * {@code drivers/iotdb/default/}。
 */
class IotdbIntegrationTest {

    private static final String DATABASE = "datay_it";
    private static final String TABLE = "meters";

    @Test
    void browsesMetadataWritesAndClearsTable() throws Exception {
        String url = System.getenv("IOTDB_IT_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未设置 IOTDB_IT_URL，跳过 IoTDB 表模型集成测试");
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled("IOTDB"),
            "IoTDB 表模型 JDBC 驱动未安装，请先上传 iotdb-jdbc-*-jar-with-dependencies.jar 到 drivers/iotdb/default/"
        );
        assertInstanceOf(IotdbDataSourceProvider.class, DataSourceProviderFactory.provider("IOTDB"));

        DatasourceInfo info = new DatasourceInfo();
        info.setType("IOTDB");
        info.setUrl(url);
        info.setUsername(envOrDefault("IOTDB_IT_USER", "root"));
        info.setPassword(envOrDefault("IOTDB_IT_PASSWORD", "root"));
        info.setDbschema(DATABASE);

        IotdbDataSourceProvider provider = new IotdbDataSourceProvider();
        String qualifiedTable = provider.qualifiedTableName(info, DATABASE, TABLE);
        try {
            try (Connection connection = provider.openConnection(info)) {
                cleanUp(connection, qualifiedTable);
                provider.prepareTableCreate(info, connection, null, DATABASE);
                assertTrue(provider.getSchemas(connection).contains(DATABASE));

                TableMeta expected = meterTable();
                String ddl = DatabaseConverter.generateTableDDL("IOTDB", expected);
                try (Statement statement = connection.createStatement()) {
                    statement.execute(ddl);
                }
                assertTrue(provider.tableExists(connection, DATABASE, TABLE));
                List<String> tables = new ArrayList<>();
                for (TableMeta table : provider.getTables(connection, DATABASE, null, null)) {
                    tables.add(table.getTable());
                }
                assertTrue(tables.contains(TABLE), "表清单应包含 " + TABLE + "，实际：" + tables);

                TableMeta actual = provider.getTableMeta(connection, DATABASE, TABLE);
                assertEquals(DATABASE, actual.getSchema());
                assertTrue(hasColumn(actual, "ts"), "表结构应包含自定义时间列 ts");
                assertTrue(hasColumn(actual, "temperature"));
                assertEquals("TIMESTAMP", column(actual, "ts").getType().toUpperCase());

                LocalDateTime timestamp = LocalDateTime.of(2026, 1, 1, 0, 0, 0);
                insert(connection, actual, timestamp, "beijing", "d1", 23.5, true);
                assertEquals(1, count(connection, qualifiedTable));

                // 相同时间戳重复写入更新字段
                insert(connection, actual, timestamp, "beijing", "d1", 30.5, false);
                assertEquals(1, count(connection, qualifiedTable));

                // UPDATE 模式准备语句使用的按时间 DELETE 语法可用
                String deleteSql = DatabaseConverter.generateWriteSQL("IOTDB", actual, "delete");
                try (PreparedStatement statement = connection.prepareStatement(deleteSql)) {
                    DatabaseConverter.bindParameter(
                        "IOTDB",
                        statement,
                        1,
                        column(actual, "ts"),
                        timestamp
                    );
                    statement.executeUpdate();
                }
                assertEquals(0, count(connection, qualifiedTable));

                insert(connection, actual, timestamp, "beijing", "d1", 23.5, true);
                String clearSql = provider.clearTableSql(qualifiedTable);
                assertFalse(clearSql.isBlank());
                try (Statement statement = connection.createStatement()) {
                    statement.execute(clearSql);
                }
                assertEquals(0, count(connection, qualifiedTable));

                SQLException error = assertThrows(
                    SQLException.class,
                    () -> provider.validateWriteTarget(info, connection, actual, "DELETE")
                );
                assertTrue(error.getMessage().contains("SqlSink"));
            }
        } finally {
            try (Connection connection = provider.openConnection(info)) {
                cleanUp(connection, qualifiedTable);
            } catch (SQLException ignored) {
                // 清理失败不影响已验证结果
            }
        }
    }

    private TableMeta meterTable() {
        TableMeta table = new TableMeta(TABLE, new ArrayList<>());
        table.setSchema(DATABASE);
        table.setDbType("IOTDB");
        table.columns().add(new ColumnMeta("ts", "TIMESTAMP"));
        table.columns().add(new ColumnMeta("region", "STRING"));
        table.columns().add(new ColumnMeta("device", "STRING"));
        table.columns().add(new ColumnMeta("temperature", "DOUBLE"));
        table.columns().add(new ColumnMeta("status", "BOOLEAN"));
        return table;
    }

    private static void insert(
        Connection connection,
        TableMeta table,
        LocalDateTime timestamp,
        String region,
        String device,
        double temperature,
        boolean status
    ) throws SQLException {
        String sql = DatabaseConverter.generateWriteSQL("IOTDB", table, "append");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            List<ColumnMeta> columns = table.columns();
            for (int i = 0; i < columns.size(); i++) {
                ColumnMeta column = columns.get(i);
                Object value = switch (column.getName().toLowerCase()) {
                    case "ts", "time" -> timestamp;
                    case "region" -> region;
                    case "device" -> device;
                    case "temperature" -> temperature;
                    case "status" -> status;
                    default -> null;
                };
                DatabaseConverter.bindParameter("IOTDB", statement, i + 1, column, value);
            }
            statement.executeUpdate();
        }
    }

    private static long count(Connection connection, String qualifiedTable) throws SQLException {
        try (
            Statement statement = connection.createStatement();
            ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + qualifiedTable)
        ) {
            assertTrue(rs.next());
            return rs.getLong(1);
        }
    }

    private static void cleanUp(Connection connection, String qualifiedTable) {
        try (Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + qualifiedTable);
            statement.execute("DROP DATABASE IF EXISTS " + DATABASE);
        } catch (SQLException ignored) {
            // 首次运行或清理失败时忽略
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
