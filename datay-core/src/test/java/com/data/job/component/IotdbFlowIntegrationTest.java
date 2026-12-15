package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import com.data.metadata.util.DriverStore;
import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * IoTDB 端到端 ETL 流程集成测试：DuckDB 与 IoTDB 之间的双向读写。
 *
 * <p>默认跳过；分别通过 {@code IOTDB_IT_URL}（表模型）与 {@code IOTDB_TREE_IT_URL}
 * （树模型）开启，驱动安装要求见 {@code datay-core/src/test/docker/iotdb/README.md}。
 * 树模型测试配置了 {@code header_map} 将源时间列 {@code ts} 映射到目标时间列 {@code time}，
 * 验证通用 ETL 组件在树模型下的列名使用方式。
 */
class IotdbFlowIntegrationTest {

    private static final String DUCKDB_TABLE = "iotdb_flow_src";

    @Test
    @Timeout(180000)
    void duckDbToIotdbTableModel() throws Exception {
        String iotdbUrl = System.getenv("IOTDB_IT_URL");
        Assumptions.assumeTrue(iotdbUrl != null && !iotdbUrl.isBlank(), "未设置 IOTDB_IT_URL，跳过 IoTDB 表模型 ETL 测试");
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled("IOTDB"),
            "IoTDB 表模型 JDBC 驱动未安装，请先上传驱动到 drivers/iotdb/default/"
        );

        String duckPath = new File("target/iotdb-flow-table-source.duckdb").getAbsolutePath().replace('\\', '/');
        String duckUrl = "jdbc:duckdb:" + duckPath;
        String database = "datay_it_e2e";
        String targetTable = "meters_e2e";
        prepareDuckDb(duckUrl);

        DatasourceInfo targetInfo = iotdbInfo("IOTDB", iotdbUrl, database);
        try {
            new ETLFlowTask().runJob(
                jobJson(
                    duckUrl,
                    iotdbUrl,
                    "IOTDB",
                    database,
                    targetTable,
                    null,
                    envOrDefault("IOTDB_IT_USER", "root"),
                    envOrDefault("IOTDB_IT_PASSWORD", "root")
                )
            );
            try (Connection connection = DBUtils.getConnection(targetInfo)) {
                assertEquals(2, queryLong(connection, "SELECT COUNT(*) FROM \"" + database + "\".\"" + targetTable + "\""));
                try (Statement statement = connection.createStatement();
                     ResultSet rs = statement.executeQuery(
                         "SELECT \"s1\" FROM \"" + database + "\".\"" + targetTable + "\" ORDER BY \"s1\""
                     )) {
                    assertTrue(rs.next());
                    assertEquals(1.5d, rs.getDouble(1), 0.0001d);
                    assertTrue(rs.next());
                    assertEquals(2.5d, rs.getDouble(1), 0.0001d);
                }
            }
        } finally {
            cleanupIotdb(targetInfo, database);
            cleanupDuckDb(duckUrl, duckPath);
        }
    }

    @Test
    @Timeout(180000)
    void duckDbToIotdbTreeModel() throws Exception {
        String iotdbUrl = System.getenv("IOTDB_TREE_IT_URL");
        Assumptions.assumeTrue(
            iotdbUrl != null && !iotdbUrl.isBlank(),
            "未设置 IOTDB_TREE_IT_URL，跳过 IoTDB 树模型 ETL 测试"
        );
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled("IOTDB_TREE"),
            "IoTDB 树模型 JDBC 驱动未安装，请先上传驱动到 drivers/iotdb_tree/default/"
        );

        String duckPath = new File("target/iotdb-flow-tree-source.duckdb").getAbsolutePath().replace('\\', '/');
        String duckUrl = "jdbc:duckdb:" + duckPath;
        String database = "root.datay_it_e2e";
        String table = "d1";
        prepareDuckDb(duckUrl);

        DatasourceInfo targetInfo = iotdbInfo("IOTDB_TREE", iotdbUrl, database);
        try {
            new ETLFlowTask().runJob(
                jobJson(
                    duckUrl,
                    iotdbUrl,
                    "IOTDB_TREE",
                    database,
                    table,
                    "[{\"source\":\"ts\",\"target\":\"time\"}]",
                    envOrDefault("IOTDB_TREE_IT_USER", "root"),
                    envOrDefault("IOTDB_TREE_IT_PASSWORD", "root")
                )
            );
            try (Connection connection = DBUtils.getConnection(targetInfo)) {
                assertEquals(2, queryLong(connection, "SELECT COUNT(s1) FROM " + database + "." + table));
                try (Statement statement = connection.createStatement();
                     ResultSet rs = statement.executeQuery("SELECT s1 FROM " + database + "." + table)) {
                    assertEquals(2, countRows(rs));
                }
            }
        } finally {
            cleanupIotdb(targetInfo, database);
            cleanupDuckDb(duckUrl, duckPath);
        }
    }

    @Test
    @Timeout(180000)
    void treeOverwriteRejectsMissingTimeMappingBeforeClearing() throws Exception {
        String iotdbUrl = System.getenv("IOTDB_TREE_IT_URL");
        Assumptions.assumeTrue(
            iotdbUrl != null && !iotdbUrl.isBlank(),
            "未设置 IOTDB_TREE_IT_URL，跳过 IoTDB 树模型覆盖写校验测试"
        );
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled("IOTDB_TREE"),
            "IoTDB 树模型 JDBC 驱动未安装，请先上传驱动到 drivers/iotdb_tree/default/"
        );

        String duckPath = new File("target/iotdb-flow-tree-invalid-mapping.duckdb")
            .getAbsolutePath()
            .replace('\\', '/');
        String duckUrl = "jdbc:duckdb:" + duckPath;
        String database = "root.datay_it_guard";
        String table = "d1";
        prepareDuckDb(duckUrl);

        DatasourceInfo targetInfo = iotdbInfo("IOTDB_TREE", iotdbUrl, database);
        cleanupIotdb(targetInfo, database);
        try {
            prepareTreeSource(targetInfo, database, table);
            try (Connection connection = DBUtils.getConnection(targetInfo)) {
                assertEquals(2, queryLong(connection, "SELECT COUNT(s1) FROM " + database + "." + table));
            }
            RuntimeException error = assertThrows(
                RuntimeException.class,
                () -> new ETLFlowTask().runJob(
                    jobJson(
                        duckUrl,
                        iotdbUrl,
                        "IOTDB_TREE",
                        database,
                        table,
                        null,
                        envOrDefault("IOTDB_TREE_IT_USER", "root"),
                        envOrDefault("IOTDB_TREE_IT_PASSWORD", "root")
                    )
                )
            );
            String messages = causeMessages(error);
            assertTrue(
                messages.contains("TIMESTAMP") || messages.contains("时间列"),
                "错误信息应说明缺少时间列：" + messages
            );
            try (Connection connection = DBUtils.getConnection(targetInfo)) {
                assertEquals(
                    2,
                    queryLong(connection, "SELECT COUNT(s1) FROM " + database + "." + table),
                    "覆盖配置错误时不能先清空目标数据"
                );
            }
        } finally {
            cleanupIotdb(targetInfo, database);
            cleanupDuckDb(duckUrl, duckPath);
        }
    }

    @Test
    @Timeout(180000)
    void iotdbTableModelToDuckDb() throws Exception {
        String iotdbUrl = System.getenv("IOTDB_IT_URL");
        Assumptions.assumeTrue(
            iotdbUrl != null && !iotdbUrl.isBlank(),
            "未设置 IOTDB_IT_URL，跳过 IoTDB 表模型读取 ETL 测试"
        );
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled("IOTDB"),
            "IoTDB 表模型 JDBC 驱动未安装，请先上传驱动到 drivers/iotdb/default/"
        );

        String database = "datay_it_read";
        String table = "meters_read";
        String duckTable = "read_from_iotdb";
        String duckPath = new File("target/iotdb-flow-table-target.duckdb").getAbsolutePath().replace('\\', '/');
        String duckUrl = "jdbc:duckdb:" + duckPath;
        DatasourceInfo sourceInfo = iotdbInfo("IOTDB", iotdbUrl, database);
        cleanupIotdb(sourceInfo, database);
        cleanupDuckDb(duckUrl, duckPath);
        try {
            prepareTableSource(sourceInfo, database, table);
            new ETLFlowTask().runJob(
                readJobJson(
                    iotdbUrl,
                    "IOTDB",
                    database,
                    table,
                    envOrDefault("IOTDB_IT_USER", "root"),
                    envOrDefault("IOTDB_IT_PASSWORD", "root"),
                    duckUrl,
                    duckTable,
                    null
                )
            );
            try (Connection connection = DBUtils.getConnection(duckInfo(duckUrl))) {
                assertEquals(2, queryLong(connection, "SELECT COUNT(*) FROM main." + duckTable));
                try (
                    Statement statement = connection.createStatement();
                    ResultSet rs = statement.executeQuery("SELECT s1 FROM main." + duckTable + " ORDER BY s1")
                ) {
                    assertTrue(rs.next());
                    assertEquals(1.5d, rs.getDouble(1), 0.0001d);
                    assertTrue(rs.next());
                    assertEquals(2.5d, rs.getDouble(1), 0.0001d);
                }
            }
        } finally {
            cleanupIotdb(sourceInfo, database);
            cleanupDuckDb(duckUrl, duckPath);
        }
    }

    @Test
    @Timeout(180000)
    void iotdbTreeModelToDuckDb() throws Exception {
        String iotdbUrl = System.getenv("IOTDB_TREE_IT_URL");
        Assumptions.assumeTrue(
            iotdbUrl != null && !iotdbUrl.isBlank(),
            "未设置 IOTDB_TREE_IT_URL，跳过 IoTDB 树模型读取 ETL 测试"
        );
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled("IOTDB_TREE"),
            "IoTDB 树模型 JDBC 驱动未安装，请先上传驱动到 drivers/iotdb_tree/default/"
        );

        String database = "root.datay_it_read";
        String table = "d1";
        String duckTable = "read_from_iotdb_tree";
        String duckPath = new File("target/iotdb-flow-tree-target.duckdb").getAbsolutePath().replace('\\', '/');
        String duckUrl = "jdbc:duckdb:" + duckPath;
        DatasourceInfo sourceInfo = iotdbInfo("IOTDB_TREE", iotdbUrl, database);
        cleanupIotdb(sourceInfo, database);
        cleanupDuckDb(duckUrl, duckPath);
        try {
            prepareTreeSource(sourceInfo, database, table);
            String device = database + "." + table;
            String headerMap =
                "[{\"source\":\"Time\",\"target\":\"time\"}," +
                "{\"source\":\"" +
                device +
                ".s1\",\"target\":\"s1\"}," +
                "{\"source\":\"" +
                device +
                ".s2\",\"target\":\"s2\"}," +
                "{\"source\":\"" +
                device +
                ".label\",\"target\":\"label\"}]";
            new ETLFlowTask().runJob(
                readJobJson(
                    iotdbUrl,
                    "IOTDB_TREE",
                    database,
                    table,
                    envOrDefault("IOTDB_TREE_IT_USER", "root"),
                    envOrDefault("IOTDB_TREE_IT_PASSWORD", "root"),
                    duckUrl,
                    duckTable,
                    headerMap
                )
            );
            try (Connection connection = DBUtils.getConnection(duckInfo(duckUrl))) {
                assertEquals(2, queryLong(connection, "SELECT COUNT(*) FROM main." + duckTable));
                try (
                    Statement statement = connection.createStatement();
                    ResultSet rs = statement.executeQuery("SELECT s1 FROM main." + duckTable + " ORDER BY s1")
                ) {
                    assertTrue(rs.next());
                    assertEquals(1.5d, rs.getDouble(1), 0.0001d);
                    assertTrue(rs.next());
                    assertEquals(2.5d, rs.getDouble(1), 0.0001d);
                }
            }
        } finally {
            cleanupIotdb(sourceInfo, database);
            cleanupDuckDb(duckUrl, duckPath);
        }
    }

    private static void prepareDuckDb(String duckUrl) throws SQLException {
        cleanupDuckDb(duckUrl, duckUrl.substring("jdbc:duckdb:".length()));
        try {
            // 测试可能先于其他组件运行；DriverManager 直接连接前显式加载 DuckDB 驱动，
            // 避免依赖其他用例先通过连接池注册驱动。
            Class.forName("org.duckdb.DuckDBDriver");
        } catch (ClassNotFoundException e) {
            throw new SQLException("未找到 DuckDB JDBC 驱动", e);
        }
        try (Connection connection = DriverManager.getConnection(duckUrl); Statement statement = connection.createStatement()) {
            statement.execute(
                "CREATE TABLE main." + DUCKDB_TABLE + " (" +
                "ts TIMESTAMP, s1 DOUBLE, s2 INTEGER, label VARCHAR)"
            );
            statement.execute(
                "INSERT INTO main." + DUCKDB_TABLE +
                " VALUES (TIMESTAMP '2026-01-01 00:00:00', 1.5, 10, 'first'), " +
                "(TIMESTAMP '2026-01-01 00:00:01', 2.5, 20, 'second')"
            );
        }
    }

    private static void cleanupDuckDb(String duckUrl, String path) {
        DBUtils.closePool(duckUrl, null);
        File file = new File(path);
        if (file.exists()) {
            file.delete();
        }
        File wal = new File(path + ".wal");
        if (wal.exists()) {
            wal.delete();
        }
    }

    private static DatasourceInfo iotdbInfo(String type, String url, String database) {
        DatasourceInfo info = new DatasourceInfo();
        info.setType(type);
        info.setUrl(url);
        info.setUsername(
            "IOTDB_TREE".equalsIgnoreCase(type)
                ? envOrDefault("IOTDB_TREE_IT_USER", "root")
                : envOrDefault("IOTDB_IT_USER", "root")
        );
        info.setPassword(
            "IOTDB_TREE".equalsIgnoreCase(type)
                ? envOrDefault("IOTDB_TREE_IT_PASSWORD", "root")
                : envOrDefault("IOTDB_IT_PASSWORD", "root")
        );
        info.setDbschema(database);
        return info;
    }

    private static DatasourceInfo duckInfo(String url) {
        DatasourceInfo info = new DatasourceInfo();
        info.setUrl(url);
        info.setDbschema("main");
        return info;
    }

    private static void prepareTableSource(DatasourceInfo info, String database, String table) throws SQLException {
        try (
            Connection connection = DBUtils.getConnection(info);
            Statement statement = connection.createStatement()
        ) {
            statement.execute("CREATE DATABASE IF NOT EXISTS " + database);
            statement.execute(
                "CREATE TABLE " +
                database +
                "." +
                table +
                " (ts TIMESTAMP TIME, s1 DOUBLE FIELD, s2 INT32 FIELD, label STRING FIELD)"
            );
            statement.execute(
                "INSERT INTO " + database + "." + table + " (ts, s1, s2, label) " +
                "VALUES ('2026-01-01 00:00:00', 1.5, 10, 'first')"
            );
            statement.execute(
                "INSERT INTO " + database + "." + table + " (ts, s1, s2, label) " +
                "VALUES ('2026-01-01 00:00:01', 2.5, 20, 'second')"
            );
        }
    }

    private static void prepareTreeSource(DatasourceInfo info, String database, String table) throws SQLException {
        String device = database + "." + table;
        try (
            Connection connection = DBUtils.getConnection(info);
            Statement statement = connection.createStatement()
        ) {
            statement.execute("CREATE DATABASE " + database);
            statement.execute(
                "CREATE ALIGNED TIMESERIES " + device + "(s1 DOUBLE, s2 INT32, label TEXT)"
            );
            statement.execute(
                "INSERT INTO " + device + " (time, s1, s2, label) ALIGNED " +
                "VALUES (1767225600000, 1.5, 10, 'first')"
            );
            statement.execute(
                "INSERT INTO " + device + " (time, s1, s2, label) ALIGNED " +
                "VALUES (1767225601000, 2.5, 20, 'second')"
            );
        }
    }

    private static void cleanupIotdb(DatasourceInfo info, String database) {
        try (Connection connection = DBUtils.getConnection(info); Statement statement = connection.createStatement()) {
            if ("IOTDB_TREE".equalsIgnoreCase(info.getType())) {
                statement.execute("DELETE DATABASE " + database);
            } else {
                statement.execute("DROP DATABASE IF EXISTS " + database);
            }
        } catch (SQLException ignored) {
            // 清理失败不影响已验证结果
        }
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            assertTrue(rs.next());
            return rs.getLong(1);
        }
    }

    private static int countRows(ResultSet rs) throws SQLException {
        int rows = 0;
        while (rs.next()) {
            rows++;
        }
        return rows;
    }

    private static String causeMessages(Throwable error) {
        StringBuilder messages = new StringBuilder();
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                if (messages.length() > 0) {
                    messages.append('\n');
                }
                messages.append(current.getMessage());
            }
        }
        return messages.toString();
    }

    private static String jobJson(
        String duckUrl,
        String iotdbUrl,
        String iotdbType,
        String database,
        String table,
        String headerMap,
        String username,
        String password
    ) {
        String outputHeaderMap = headerMap == null ? "" : ",\n                  \"header_map\": " + headerMap;
        return """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "url": "%s",
                    "driver": "org.duckdb.DuckDBDriver",
                    "dbschema": "main"
                  },
                  "schema": "main",
                  "table": "%s"
                },
                {
                  ".id": "StreamJdbcOutput",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {
                    "type": "%s",
                    "url": "%s",
                    "driver": "org.apache.iotdb.jdbc.IoTDBDriver",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
                  "table": "%s",
                  "model": "overwrite"%s
                }
              ],
              "connections": [
                { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            duckUrl,
            DUCKDB_TABLE,
            iotdbType,
            iotdbUrl,
            username,
            password,
            database,
            database,
            table,
            outputHeaderMap
        );
    }

    private static String readJobJson(
        String iotdbUrl,
        String iotdbType,
        String database,
        String table,
        String username,
        String password,
        String duckUrl,
        String duckTable,
        String headerMap
    ) {
        String outputHeaderMap = headerMap == null ? "" : ",\n                  \"header_map\": " + headerMap;
        return """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "type": "%s",
                    "url": "%s",
                    "driver": "org.apache.iotdb.jdbc.IoTDBDriver",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
                  "table": "%s"
                },
                {
                  ".id": "StreamJdbcOutput",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {
                    "url": "%s",
                    "driver": "org.duckdb.DuckDBDriver",
                    "dbschema": "main"
                  },
                  "schema": "main",
                  "table": "%s",
                  "model": "overwrite"%s
                }
              ],
              "connections": [
                { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            iotdbType,
            iotdbUrl,
            username,
            password,
            database,
            database,
            table,
            duckUrl,
            duckTable,
            outputHeaderMap
        );
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
