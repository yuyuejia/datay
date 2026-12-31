package com.data.job.component.compare;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.job.component.ComponentTestBase;
import com.data.job.component.StreamJdbcOutput;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * MySQL → MySQL 真实库场景下的变化量比对验证。
 *
 * <p>使用两个真实 MySQL 数据库（同一实例下的独立 schema）验证：</p>
 * <ul>
 *   <li>MySQL 字段类型经 DuckDB 临时表装载后的比对结果；</li>
 *   <li>INSERT / UPDATE / DELETE 变化量输出；</li>
 *   <li>WHERE 范围过滤；</li>
 *   <li>输出结果直接交给 StreamJdbcOutput（auto 模式）回写目标库后的最终一致性；</li>
 *   <li>表结构存在差异时先生成并执行 DDL，再在最新结构上比对数据。</li>
 * </ul>
 *
 * <p>连接参数可通过 -Dcmp.mysql.host / -Dcmp.mysql.port / -Dcmp.mysql.user /
 * -Dcmp.mysql.password 覆盖；默认连接 127.0.0.1:3306 的 root 空密码实例。</p>
 */
class MysqlToMysqlChangeDataCompareIntegrationTest extends ComponentTestBase {

    private static final String HOST = System.getProperty("cmp.mysql.host", "127.0.0.1");
    private static final String PORT = System.getProperty("cmp.mysql.port", "3306");
    private static final String USER = System.getProperty("cmp.mysql.user", "root");
    private static final String PASSWORD = System.getProperty(
        "cmp.mysql.password",
        System.getenv().getOrDefault("MYSQL_PASSWORD", "")
    );
    private static final String PARAMS =
        "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=3000&characterEncoding=UTF-8";

    @Test
    void mysqlToMysqlCompareShouldEmitAndApplyChanges() throws Exception {
        assumeTrue(canConnectServer(), "本地 MySQL 不可用，跳过 MySQL→MySQL 变化量比对验证");

        String suffix = Long.toString(System.nanoTime(), 36);
        String sourceDb = "datay_cmp_src_" + suffix;
        String targetDb = "datay_cmp_dst_" + suffix;
        String sourceUrl = jdbcUrl(sourceDb);
        String targetUrl = jdbcUrl(targetDb);

        try {
            createDatabasesAndData(sourceDb, targetDb, sourceUrl, targetUrl);

            DatasourceInfo source = datasource(sourceUrl, sourceDb);
            DatasourceInfo target = datasource(targetUrl, targetDb);

            ChangeDataCompareInput compare = new ChangeDataCompareInput();
            initComponent(compare, "mysql_compare", "ChangeDataCompareInput");
            compare.setSourceId(source);
                compare.setSourceTable("orders");
            compare.setTargetId(target);
                compare.setTargetTable("orders");
            compare.setWhere("id < 100");

            LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
            context.getConnections().put("mysql_compare_mysql_sink", queue);
            compare.getOutput().add(new com.data.job.Connection("mysql_compare", "mysql_sink", 0));
            compare.execute(createStartFlowFile());

            List<FlowFile> changes = new ArrayList<>();
            Object item;
            while ((item = queue.poll()) != null) {
                changes.add((FlowFile) item);
            }
            Map<String, List<JSONObject>> events = eventsByType(changes);
            assertEquals(1, events.getOrDefault("INSERT", List.of()).size(), "应输出 1 条 INSERT");
            assertEquals(1, events.getOrDefault("UPDATE", List.of()).size(), "应输出 1 条 UPDATE");
            assertEquals(1, events.getOrDefault("DELETE", List.of()).size(), "应输出 1 条 DELETE");

            JSONObject inserted = events.get("INSERT").get(0);
            assertEquals(4L, inserted.getLongValue("id"));
            assertEquals("inserted", inserted.getString("remark"));

            JSONObject updated = events.get("UPDATE").get(0);
            assertEquals(2L, updated.getLongValue("id"));
            assertEquals("updated", updated.getString("remark"));
            JSONObject before = updated.getJSONObject("__before");
            assertNotNull(before);
            assertEquals("old", before.getString("remark"));
            assertEquals("PENDING", before.getString("status"));

            JSONObject deleted = events.get("DELETE").get(0);
            assertEquals(3L, deleted.getLongValue("id"));

            StreamJdbcOutput sink = new StreamJdbcOutput();
            initComponent(sink, "mysql_sink", "StreamJdbcOutput");
            sink.setDatasource(target);
            sink.setSchema(targetDb);
            sink.setModel("auto");
            for (FlowFile change : changes) {
                sink.execute(change);
            }

            List<List<String>> sourceRows = queryRows(
                sourceUrl,
                "SELECT id, order_no, amount, status, remark, CAST(payload AS CHAR), CAST(created_date AS CHAR), " +
                "CAST(updated_at AS CHAR), HEX(raw_bytes), active + 0 FROM orders WHERE id < 100 ORDER BY id"
            );
            List<List<String>> targetRows = queryRows(
                targetUrl,
                "SELECT id, order_no, amount, status, remark, CAST(payload AS CHAR), CAST(created_date AS CHAR), " +
                "CAST(updated_at AS CHAR), HEX(raw_bytes), active + 0 FROM orders WHERE id < 100 ORDER BY id"
            );
            assertEquals(sourceRows, targetRows, "回写后目标端范围内的数据应与源端完全一致");

            List<List<String>> outsideRows = queryRows(
                targetUrl,
                "SELECT CAST(id AS CHAR), remark FROM orders WHERE id = 100"
            );
            assertEquals(1, outsideRows.size());
            assertEquals("outside-target", outsideRows.get(0).get(1), "WHERE 范围外的目标端记录不应被修改");
        } finally {
            DBUtils.closePool(sourceUrl, USER);
            DBUtils.closePool(targetUrl, USER);
            dropDatabases(sourceDb, targetDb);
        }
    }

    @Test
    void mysqlToMysqlAllTablesCompareShouldSyncEveryBaseTable() throws Exception {
        assumeTrue(canConnectServer(), "本地 MySQL 不可用，跳过 MySQL→MySQL 全表比对验证");

        String suffix = Long.toString(System.nanoTime(), 36);
        String sourceDb = "datay_cmp_all_src_" + suffix;
        String targetDb = "datay_cmp_all_dst_" + suffix;
        String sourceUrl = jdbcUrl(sourceDb);
        String targetUrl = jdbcUrl(targetDb);

        try {
            createAllTablesDatabasesAndData(sourceDb, targetDb, sourceUrl, targetUrl);

            DatasourceInfo source = datasource(sourceUrl, sourceDb);
            DatasourceInfo target = datasource(targetUrl, targetDb);

            ChangeDataCompareInput compare = new ChangeDataCompareInput();
            initComponent(compare, "mysql_all_compare", "ChangeDataCompareInput");
            compare.setSourceId(source);
            compare.setSourceTable("");
            compare.setTargetId(target);
            compare.setTargetTable("");

            LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
            context.getConnections().put("mysql_all_compare_sink", queue);
            compare.getOutput().add(new com.data.job.Connection("mysql_all_compare", "sink", 0));
            compare.execute(createStartFlowFile());

            List<FlowFile> files = drain(queue);
            Map<String, List<JSONObject>> events = eventsByType(files);
            assertEquals(1, events.getOrDefault("INSERT", List.of()).size());
            assertEquals(2, events.getOrDefault("UPDATE", List.of()).size());
            assertEquals(1, events.getOrDefault("DELETE", List.of()).size());

            Set<String> tables = new HashSet<>();
            for (FlowFile flowFile : files) {
                tables.add(String.valueOf(flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE)));
            }
            assertEquals(Set.of("multi_a", "multi_b"), tables, "源表为空时应比对 Schema 下所有基表，并排除视图");

            StreamJdbcOutput sink = new StreamJdbcOutput();
            initComponent(sink, "mysql_all_sink", "StreamJdbcOutput");
            sink.setDatasource(target);
            sink.setSchema(targetDb);
            sink.setModel("auto");
            for (FlowFile flowFile : files) {
                sink.execute(flowFile);
            }

            List<List<String>> sourceA = queryRows(sourceUrl, "SELECT id, name FROM multi_a ORDER BY id");
            List<List<String>> targetA = queryRows(targetUrl, "SELECT id, name FROM multi_a ORDER BY id");
            assertEquals(sourceA, targetA, "multi_a 回写后应与源端一致");
            List<List<String>> sourceB = queryRows(sourceUrl, "SELECT id, name FROM multi_b ORDER BY id");
            List<List<String>> targetB = queryRows(targetUrl, "SELECT id, name FROM multi_b ORDER BY id");
            assertEquals(sourceB, targetB, "multi_b 回写后应与源端一致");
        } finally {
            DBUtils.closePool(sourceUrl, USER);
            DBUtils.closePool(targetUrl, USER);
            dropDatabases(sourceDb, targetDb);
        }
    }

    @Test
    void mysqlToMysqlBulkCompareShouldSyncByBatch() throws Exception {
        assumeTrue(canConnectServer(), "本地 MySQL 不可用，跳过 MySQL→MySQL 批量变化量比对验证");

        String suffix = Long.toString(System.nanoTime(), 36);
        String sourceDb = "datay_cmp_bulk_src_" + suffix;
        String targetDb = "datay_cmp_bulk_dst_" + suffix;
        String sourceUrl = jdbcUrl(sourceDb);
        String targetUrl = jdbcUrl(targetDb);

        try {
            createBulkDatabasesAndData(sourceDb, targetDb, sourceUrl, targetUrl);

            DatasourceInfo source = datasource(sourceUrl, sourceDb);
            DatasourceInfo target = datasource(targetUrl, targetDb);

            ChangeDataCompareInput compare = new ChangeDataCompareInput();
            initComponent(compare, "mysql_bulk_compare", "ChangeDataCompareInput");
            compare.setSourceId(source);
                compare.setSourceTable("bulk_orders");
            compare.setTargetId(target);
                compare.setTargetTable("bulk_orders");
            compare.setWhere("id < 10000");
            compare.setBatchSize(32);

            LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
            context.getConnections().put("mysql_bulk_compare_mysql_bulk_sink", queue);
            compare.getOutput().add(new com.data.job.Connection("mysql_bulk_compare", "mysql_bulk_sink", 0));
            compare.execute(createStartFlowFile());

            List<FlowFile> changes = new ArrayList<>();
            Object item;
            while ((item = queue.poll()) != null) {
                changes.add((FlowFile) item);
            }
            Map<String, List<JSONObject>> events = eventsByType(changes);
            assertEquals(50, events.getOrDefault("INSERT", List.of()).size(), "应输出 50 条 INSERT");
            assertEquals(100, events.getOrDefault("UPDATE", List.of()).size(), "应输出 100 条 UPDATE");
            assertEquals(50, events.getOrDefault("DELETE", List.of()).size(), "应输出 50 条 DELETE");

            StreamJdbcOutput sink = new StreamJdbcOutput();
            initComponent(sink, "mysql_bulk_sink", "StreamJdbcOutput");
            sink.setDatasource(target);
            sink.setSchema(targetDb);
            sink.setModel("auto");
            for (FlowFile change : changes) {
                sink.execute(change);
            }

            List<List<String>> result = queryRows(
                sourceUrl,
                "SELECT " +
                "(SELECT COUNT(*) FROM `" + sourceDb + "`.bulk_orders WHERE id < 10000), " +
                "(SELECT COUNT(*) FROM `" + targetDb + "`.bulk_orders WHERE id < 10000), " +
                "(SELECT COUNT(*) FROM `" + sourceDb + "`.bulk_orders s JOIN `" + targetDb + "`.bulk_orders t " +
                "ON s.id = t.id AND s.payload = t.payload WHERE s.id < 10000)"
            );
            assertEquals(List.of(List.of("2050", "2050", "2050")), result, "批量回写后两端数据应完全一致");

            List<List<String>> outsideRows = queryRows(
                targetUrl,
                "SELECT payload FROM bulk_orders WHERE id = 99999"
            );
            assertEquals(1, outsideRows.size());
            assertEquals("outside-target", outsideRows.get(0).get(0), "WHERE 范围外的目标端记录不应被修改");
        } finally {
            DBUtils.closePool(sourceUrl, USER);
            DBUtils.closePool(targetUrl, USER);
            dropDatabases(sourceDb, targetDb);
        }
    }

    @Test
    void mysqlToMysqlDdlCompareShouldApplyDdlAndThenSyncData() throws Exception {
        assumeTrue(canConnectServer(), "本地 MySQL 不可用，跳过 MySQL→MySQL DDL 比对验证");

        String suffix = Long.toString(System.nanoTime(), 36);
        String sourceDb = "datay_cmp_ddl_src_" + suffix;
        String targetDb = "datay_cmp_ddl_dst_" + suffix;
        String sourceUrl = jdbcUrl(sourceDb);
        String targetUrl = jdbcUrl(targetDb);

        try {
            createDdlDatabasesAndData(sourceDb, targetDb, sourceUrl, targetUrl);

            DatasourceInfo source = datasource(sourceUrl, sourceDb);
            DatasourceInfo target = datasource(targetUrl, targetDb);

            ChangeDataCompareInput compare = new ChangeDataCompareInput();
            initComponent(compare, "mysql_ddl_compare", "ChangeDataCompareInput");
            compare.setSourceId(source);
                compare.setSourceTable("orders_ddl");
            compare.setTargetId(target);
                compare.setTargetTable("orders_ddl");
            compare.setCompareDdl(true);
            compare.setDropExtraColumns(true);

            LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
            context.getConnections().put("mysql_ddl_compare_sink", queue);
            compare.getOutput().add(new com.data.job.Connection("mysql_ddl_compare", "sink", 0));
            compare.execute(createStartFlowFile());

            List<List<String>> columns = queryRows(
                targetUrl,
                "SELECT COLUMN_NAME, DATA_TYPE, CHARACTER_MAXIMUM_LENGTH, NUMERIC_PRECISION, NUMERIC_SCALE " +
                "FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = '" + targetDb +
                "' AND TABLE_NAME = 'orders_ddl' ORDER BY ORDINAL_POSITION"
            );
            List<String> columnNames = new ArrayList<>();
            for (List<String> column : columns) {
                columnNames.add(column.get(0));
            }
            assertTrue(columnNames.contains("new_col"), "DDL 应立即在目标端执行，新增列已存在: " + columnNames);
            assertFalse(columnNames.contains("old_only"), "dropExtraColumns=true 时多余列应被删除: " + columnNames);
            List<String> remarkColumn = columns.stream()
                .filter(column -> "remark".equals(column.get(0)))
                .findFirst()
                .orElseThrow();
            assertEquals("255", remarkColumn.get(2), "remark 长度应修改为 255");
            List<String> amountColumn = columns.stream()
                .filter(column -> "amount".equals(column.get(0)))
                .findFirst()
                .orElseThrow();
            assertEquals("18", amountColumn.get(3), "amount 精度应修改为 18");
            assertEquals("2", amountColumn.get(4), "amount 小数位应修改为 2");

            List<FlowFile> dataFiles = drain(queue);
            for (FlowFile flowFile : dataFiles) {
                assertNotEquals("QUERY", flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE), "DDL 立即执行后不应再输出 QUERY 事件");
            }
            Map<String, List<JSONObject>> events = eventsByType(dataFiles);
            assertEquals(1, events.getOrDefault("INSERT", List.of()).size());
            assertEquals(1, events.getOrDefault("UPDATE", List.of()).size());
            assertEquals(1, events.getOrDefault("DELETE", List.of()).size());

            StreamJdbcOutput sink = new StreamJdbcOutput();
            initComponent(sink, "mysql_ddl_sink", "StreamJdbcOutput");
            sink.setDatasource(target);
            sink.setSchema(targetDb);
            sink.setModel("auto");
            for (FlowFile dataFile : dataFiles) {
                sink.execute(dataFile);
            }

            List<List<String>> sourceRows = queryRows(
                sourceUrl,
                "SELECT id, remark, amount, new_col FROM orders_ddl ORDER BY id"
            );
            List<List<String>> targetRows = queryRows(
                targetUrl,
                "SELECT id, remark, amount, new_col FROM orders_ddl ORDER BY id"
            );
            assertEquals(sourceRows, targetRows, "DDL 与数据回写后目标端应与源端完全一致");

            // 再次运行，结构与数据均已一致，不应再产生任何输出
            ChangeDataCompareInput secondCompare = new ChangeDataCompareInput();
            initComponent(secondCompare, "mysql_ddl_compare2", "ChangeDataCompareInput");
            secondCompare.setSourceId(source);
                secondCompare.setSourceTable("orders_ddl");
            secondCompare.setTargetId(target);
                secondCompare.setTargetTable("orders_ddl");
            secondCompare.setCompareDdl(true);
            secondCompare.setDropExtraColumns(true);
            LinkedBlockingQueue<Object> secondQueue = new LinkedBlockingQueue<>();
            context.getConnections().put("mysql_ddl_compare2_sink", secondQueue);
            secondCompare.getOutput().add(new com.data.job.Connection("mysql_ddl_compare2", "sink", 0));
            secondCompare.execute(createStartFlowFile());
            assertTrue(drain(secondQueue).isEmpty(), "结构、数据一致后再次比对不应输出变化量");
        } finally {
            DBUtils.closePool(sourceUrl, USER);
            DBUtils.closePool(targetUrl, USER);
            dropDatabases(sourceDb, targetDb);
        }
    }

    private boolean canConnectServer() {
        try (
            Connection connection = DriverManager.getConnection(serverUrl(), USER, PASSWORD)
        ) {
            return connection.isValid(3);
        } catch (Exception e) {
            return false;
        }
    }

    private void createDatabasesAndData(String sourceDb, String targetDb, String sourceUrl, String targetUrl)
        throws Exception {
        try (
            Connection server = DriverManager.getConnection(serverUrl(), USER, PASSWORD);
            Statement statement = server.createStatement()
        ) {
            statement.execute("CREATE DATABASE `" + sourceDb + "` CHARACTER SET utf8mb4");
            statement.execute("CREATE DATABASE `" + targetDb + "` CHARACTER SET utf8mb4");
        }

        try (Connection source = DriverManager.getConnection(sourceUrl, USER, PASSWORD)) {
            createTable(source);
            execute(
                source,
                """
                INSERT INTO orders (id, order_no, amount, status, remark, payload, created_date, updated_at, raw_bytes, active) VALUES
                (1, 'SO-1', 100.00, 'PAID', 'same', '{"k":"v1"}', '2026-01-01', '2026-01-01 10:00:00.123456', X'0102', b'1'),
                (2, 'SO-2', 200.00, 'PAID', 'updated', '{"k":"v2"}', '2026-01-02', '2026-01-02 10:00:00.234567', X'0304', b'1'),
                (4, 'SO-4', 400.00, 'NEW', 'inserted', '{"k":"v4"}', '2026-01-04', '2026-01-04 10:00:00.345678', X'0506', b'0'),
                (100, 'SO-100', 1000.00, 'PAID', 'outside-source', '{"k":"v100"}', '2026-02-01', '2026-02-01 10:00:00.000000', X'FF', b'1')
                """
            );
        }

        try (Connection target = DriverManager.getConnection(targetUrl, USER, PASSWORD)) {
            createTable(target);
            execute(
                target,
                """
                INSERT INTO orders (id, order_no, amount, status, remark, payload, created_date, updated_at, raw_bytes, active) VALUES
                (1, 'SO-1', 100.00, 'PAID', 'same', '{"k":"v1"}', '2026-01-01', '2026-01-01 10:00:00.123456', X'0102', b'1'),
                (2, 'SO-2', 200.00, 'PENDING', 'old', '{"k":"old"}', '2026-01-02', '2026-01-01 09:00:00.000000', X'0000', b'0'),
                (3, 'SO-3', 300.00, 'CANCELLED', 'deleted', '{"k":"v3"}', '2026-01-03', '2026-01-03 10:00:00.456789', X'0708', b'1'),
                (100, 'SO-100', 1000.00, 'PAID', 'outside-target', '{"k":"v100"}', '2026-02-01', '2026-02-01 10:00:00.000000', X'FF', b'0')
                """
            );
        }
    }

    private void createDdlDatabasesAndData(String sourceDb, String targetDb, String sourceUrl, String targetUrl)
        throws Exception {
        try (
            Connection server = DriverManager.getConnection(serverUrl(), USER, PASSWORD);
            Statement statement = server.createStatement()
        ) {
            statement.execute("CREATE DATABASE `" + sourceDb + "` CHARACTER SET utf8mb4");
            statement.execute("CREATE DATABASE `" + targetDb + "` CHARACTER SET utf8mb4");
        }

        try (Connection source = DriverManager.getConnection(sourceUrl, USER, PASSWORD)) {
            execute(
                source,
                """
                CREATE TABLE orders_ddl (
                  id BIGINT NOT NULL PRIMARY KEY,
                  remark VARCHAR(255) NULL,
                  amount DECIMAL(18,2) NOT NULL DEFAULT 0.00,
                  new_col VARCHAR(32) NOT NULL DEFAULT 'ddl-default'
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """
            );
            execute(
                source,
                """
                INSERT INTO orders_ddl (id, remark, amount, new_col) VALUES
                (1, 'same', 100.00, 'ddl-default'),
                (2, 'new', 200.00, 'ddl-default'),
                (4, 'inserted', 400.00, 'inserted-new')
                """
            );
        }

        try (Connection target = DriverManager.getConnection(targetUrl, USER, PASSWORD)) {
            execute(
                target,
                """
                CREATE TABLE orders_ddl (
                  id BIGINT NOT NULL PRIMARY KEY,
                  remark VARCHAR(100) NULL,
                  amount DECIMAL(18,1) NOT NULL DEFAULT 0.0,
                  old_only INT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """
            );
            execute(
                target,
                """
                INSERT INTO orders_ddl (id, remark, amount, old_only) VALUES
                (1, 'same', 100.0, 1),
                (2, 'old', 200.0, 2),
                (3, 'deleted', 300.0, 3)
                """
            );
        }
    }

    private void createAllTablesDatabasesAndData(
        String sourceDb,
        String targetDb,
        String sourceUrl,
        String targetUrl
    ) throws Exception {
        try (
            Connection server = DriverManager.getConnection(serverUrl(), USER, PASSWORD);
            Statement statement = server.createStatement()
        ) {
            statement.execute("CREATE DATABASE `" + sourceDb + "` CHARACTER SET utf8mb4");
            statement.execute("CREATE DATABASE `" + targetDb + "` CHARACTER SET utf8mb4");
        }

        try (Connection source = DriverManager.getConnection(sourceUrl, USER, PASSWORD)) {
            execute(source, "CREATE TABLE multi_a (id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(64) NULL)");
            execute(source, "CREATE TABLE multi_b (id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(64) NULL)");
            execute(source, "CREATE VIEW multi_view AS SELECT id, name FROM multi_a");
            execute(source, "INSERT INTO multi_a (id, name) VALUES (1, 'same'), (2, 'new'), (4, 'inserted')");
            execute(source, "INSERT INTO multi_b (id, name) VALUES (10, 'b-same'), (20, 'b-new')");
        }

        try (Connection target = DriverManager.getConnection(targetUrl, USER, PASSWORD)) {
            execute(target, "CREATE TABLE multi_a (id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(64) NULL)");
            execute(target, "CREATE TABLE multi_b (id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(64) NULL)");
            execute(target, "INSERT INTO multi_a (id, name) VALUES (1, 'same'), (2, 'old'), (3, 'deleted')");
            execute(target, "INSERT INTO multi_b (id, name) VALUES (10, 'b-same'), (20, 'b-old')");
        }
    }

    private void createBulkDatabasesAndData(String sourceDb, String targetDb, String sourceUrl, String targetUrl)
        throws Exception {
        try (
            Connection server = DriverManager.getConnection(serverUrl(), USER, PASSWORD);
            Statement statement = server.createStatement()
        ) {
            statement.execute("CREATE DATABASE `" + sourceDb + "` CHARACTER SET utf8mb4");
            statement.execute("CREATE DATABASE `" + targetDb + "` CHARACTER SET utf8mb4");
        }

        try (Connection source = DriverManager.getConnection(sourceUrl, USER, PASSWORD)) {
            createBulkTable(source);
            insertBulk(source, 1, 2000);
            insertBulk(source, 2001, 2050);
            execute(source, "INSERT INTO bulk_orders VALUES (99999, 'outside-source')");
        }

        try (Connection target = DriverManager.getConnection(targetUrl, USER, PASSWORD)) {
            createBulkTable(target);
            insertBulk(target, 1, 2000);
            execute(target, "UPDATE bulk_orders SET payload = CONCAT(payload, '-old') WHERE id BETWEEN 1001 AND 1100");
            insertBulk(target, 3001, 3050);
            execute(target, "INSERT INTO bulk_orders VALUES (99999, 'outside-target')");
        }
    }

    private void createBulkTable(Connection connection) throws SQLException {
        execute(
            connection,
            """
            CREATE TABLE bulk_orders (
              id BIGINT NOT NULL PRIMARY KEY,
              payload VARCHAR(64) NOT NULL
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """
        );
    }

    private void insertBulk(Connection connection, int fromInclusive, int toInclusive) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO bulk_orders (id, payload) VALUES (?, ?)")) {
            for (int id = fromInclusive; id <= toInclusive; id++) {
                statement.setLong(1, id);
                statement.setString(2, "row-" + id);
                statement.addBatch();
                if ((id - fromInclusive + 1) % 500 == 0) {
                    statement.executeBatch();
                }
            }
            statement.executeBatch();
        }
    }

    private void createTable(Connection connection) throws SQLException {
        execute(
            connection,
            """
            CREATE TABLE orders (
              id BIGINT NOT NULL PRIMARY KEY,
              order_no VARCHAR(32) NOT NULL,
              amount DECIMAL(18,2) NOT NULL,
              status VARCHAR(16) NOT NULL,
              remark VARCHAR(255) NULL,
              payload JSON NULL,
              created_date DATE NULL,
              updated_at DATETIME(6) NULL,
              raw_bytes VARBINARY(32) NULL,
              active BIT(1) NULL
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """
        );
    }

    private void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private List<List<String>> queryRows(String url, String sql) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        try (
            Connection connection = DriverManager.getConnection(url, USER, PASSWORD);
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery(sql)
        ) {
            int columnCount = resultSet.getMetaData().getColumnCount();
            while (resultSet.next()) {
                List<String> row = new ArrayList<>(columnCount);
                for (int i = 1; i <= columnCount; i++) {
                    row.add(resultSet.getString(i));
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private List<FlowFile> drain(LinkedBlockingQueue<Object> queue) {
        List<FlowFile> files = new ArrayList<>();
        Object item;
        while ((item = queue.poll()) != null) {
            files.add((FlowFile) item);
        }
        return files;
    }

    private Map<String, List<JSONObject>> eventsByType(List<FlowFile> flowFiles) {
        Map<String, List<JSONObject>> events = new LinkedHashMap<>();
        for (FlowFile flowFile : flowFiles) {
            Object eventType = flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE);
            if (eventType == null || flowFile.getJsonArray() == null) {
                continue;
            }
            List<JSONObject> list = events.computeIfAbsent(eventType.toString(), key -> new ArrayList<>());
            for (Object item : flowFile.getJsonArray()) {
                list.add((JSONObject) item);
            }
        }
        return events;
    }

    private DatasourceInfo datasource(String url, String schema) {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("mysql");
        datasource.setUrl(url);
        datasource.setUsername(USER);
        datasource.setPassword(PASSWORD);
        datasource.setDbschema(schema);
        return datasource;
    }

    private String jdbcUrl(String database) {
        return "jdbc:mysql://" + HOST + ":" + PORT + "/" + database + PARAMS;
    }

    private String serverUrl() {
        return "jdbc:mysql://" + HOST + ":" + PORT + "/" + PARAMS;
    }

    private void dropDatabases(String sourceDb, String targetDb) {
        try (
            Connection server = DriverManager.getConnection(serverUrl(), USER, PASSWORD);
            Statement statement = server.createStatement()
        ) {
            statement.execute("DROP DATABASE IF EXISTS `" + sourceDb + "`");
            statement.execute("DROP DATABASE IF EXISTS `" + targetDb + "`");
        } catch (Exception ignored) {
            // 清理失败不影响测试断言
        }
    }
}
