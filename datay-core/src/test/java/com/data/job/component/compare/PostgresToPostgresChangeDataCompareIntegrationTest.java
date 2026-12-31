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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * PostgreSQL → PostgreSQL 真实库场景下的 DDL 比对与数据变化量验证。
 */
class PostgresToPostgresChangeDataCompareIntegrationTest extends ComponentTestBase {

    private static final String URL = System.getProperty(
        "cmp.pg.url",
        "jdbc:postgresql://127.0.0.1:15432/datay?connectTimeout=3"
    );
    private static final String USER = System.getProperty("cmp.pg.user", "datay");
    private static final String PASSWORD = System.getProperty("cmp.pg.password", "datay123");

    @Test
    void postgresDdlCompareShouldApplyDdlAndThenSyncData() throws Exception {
        assumeTrue(canConnect(), "本地 PostgreSQL 不可用，跳过 PostgreSQL→PostgreSQL DDL 比对验证");

        String suffix = Long.toString(System.nanoTime(), 36);
        String sourceSchema = "datay_cmp_pg_src_" + suffix;
        String targetSchema = "datay_cmp_pg_dst_" + suffix;
        try {
            createDatabasesAndData(sourceSchema, targetSchema);

            DatasourceInfo source = datasource(sourceSchema);
            DatasourceInfo target = datasource(targetSchema);

            ChangeDataCompareInput compare = new ChangeDataCompareInput();
            initComponent(compare, "pg_ddl_compare", "ChangeDataCompareInput");
            compare.setSourceId(source);
                compare.setSourceTable("orders_ddl");
            compare.setTargetId(target);
                compare.setTargetTable("orders_ddl");
            compare.setCompareDdl(true);
            compare.setDropExtraColumns(true);

            LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
            context.getConnections().put("pg_ddl_compare_sink", queue);
            compare.getOutput().add(new com.data.job.Connection("pg_ddl_compare", "sink", 0));
            compare.execute(createStartFlowFile());

            List<List<String>> columns = queryRows(
                "SELECT column_name, data_type, character_maximum_length, numeric_precision, numeric_scale, is_nullable " +
                "FROM information_schema.columns WHERE table_schema = '" + targetSchema +
                "' AND table_name = 'orders_ddl' ORDER BY ordinal_position"
            );
            List<String> names = new ArrayList<>();
            for (List<String> column : columns) {
                names.add(column.get(0));
            }
            assertTrue(names.contains("new_col"), "DDL 应立即在 PostgreSQL 目标端执行: " + names);
            assertFalse(names.contains("old_only"), "多余列应被删除: " + names);
            List<String> remark = columns.stream().filter(c -> "remark".equals(c.get(0))).findFirst().orElseThrow();
            assertEquals("255", remark.get(2));
            List<String> amount = columns.stream().filter(c -> "amount".equals(c.get(0))).findFirst().orElseThrow();
            assertEquals("18", amount.get(3));
            assertEquals("2", amount.get(4));

            List<FlowFile> dataFiles = drain(queue);
            for (FlowFile flowFile : dataFiles) {
                assertNotEquals("QUERY", flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE), "DDL 应由组件内部执行，不应输出 QUERY 事件");
            }
            Map<String, List<JSONObject>> events = eventsByType(dataFiles);
            assertEquals(1, events.getOrDefault("INSERT", List.of()).size());
            assertEquals(1, events.getOrDefault("UPDATE", List.of()).size());
            assertEquals(1, events.getOrDefault("DELETE", List.of()).size());

            StreamJdbcOutput sink = new StreamJdbcOutput();
            initComponent(sink, "pg_ddl_sink", "StreamJdbcOutput");
            sink.setDatasource(target);
            sink.setSchema(targetSchema);
            sink.setModel("auto");
            for (FlowFile dataFile : dataFiles) {
                sink.execute(dataFile);
            }

            List<List<String>> sourceRows = queryRows(
                "SELECT id, remark, amount, new_col FROM " + sourceSchema + ".orders_ddl ORDER BY id"
            );
            List<List<String>> targetRows = queryRows(
                "SELECT id, remark, amount, new_col FROM " + targetSchema + ".orders_ddl ORDER BY id"
            );
            assertEquals(sourceRows, targetRows, "DDL 与数据回写后 PostgreSQL 目标端应与源端一致");

            ChangeDataCompareInput secondCompare = new ChangeDataCompareInput();
            initComponent(secondCompare, "pg_ddl_compare2", "ChangeDataCompareInput");
            secondCompare.setSourceId(source);
                secondCompare.setSourceTable("orders_ddl");
            secondCompare.setTargetId(target);
                secondCompare.setTargetTable("orders_ddl");
            secondCompare.setCompareDdl(true);
            secondCompare.setDropExtraColumns(true);
            LinkedBlockingQueue<Object> secondQueue = new LinkedBlockingQueue<>();
            context.getConnections().put("pg_ddl_compare2_sink", secondQueue);
            secondCompare.getOutput().add(new com.data.job.Connection("pg_ddl_compare2", "sink", 0));
            secondCompare.execute(createStartFlowFile());
            assertTrue(drain(secondQueue).isEmpty(), "PostgreSQL 结构、数据一致后再次比对不应输出 DDL 或变化量");
        } finally {
            DBUtils.closePool(URL, USER);
            dropSchemas(sourceSchema, targetSchema);
        }
    }

    private boolean canConnect() {
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD)) {
            return connection.isValid(3);
        } catch (Exception e) {
            return false;
        }
    }

    private void createDatabasesAndData(String sourceSchema, String targetSchema) throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD)) {
            execute(connection, "CREATE SCHEMA " + sourceSchema);
            execute(connection, "CREATE SCHEMA " + targetSchema);
            execute(
                connection,
                """
                CREATE TABLE %s.orders_ddl (
                  id INTEGER NOT NULL PRIMARY KEY,
                  remark VARCHAR(255) NULL,
                  amount NUMERIC(18,2) NOT NULL DEFAULT 0.00,
                  new_col VARCHAR(32) NOT NULL DEFAULT 'pg-default'
                )
                """.formatted(sourceSchema)
            );
            execute(
                connection,
                "COMMENT ON COLUMN " + sourceSchema + ".orders_ddl.remark IS 'source comment'"
            );
            execute(
                connection,
                """
                INSERT INTO %s.orders_ddl (id, remark, amount, new_col) VALUES
                  (1, 'same', 100.00, 'pg-default'),
                  (2, 'new', 200.00, 'pg-default'),
                  (4, 'inserted', 400.00, 'inserted-new')
                """.formatted(sourceSchema)
            );
            execute(
                connection,
                """
                CREATE TABLE %s.orders_ddl (
                  id INTEGER NOT NULL PRIMARY KEY,
                  remark VARCHAR(100) NULL,
                  amount NUMERIC(18,1) NOT NULL DEFAULT 0.0,
                  old_only INTEGER NULL
                )
                """.formatted(targetSchema)
            );
            execute(
                connection,
                "COMMENT ON COLUMN " + targetSchema + ".orders_ddl.remark IS 'target comment'"
            );
            execute(
                connection,
                """
                INSERT INTO %s.orders_ddl (id, remark, amount, old_only) VALUES
                  (1, 'same', 100.0, 1),
                  (2, 'old', 200.0, 2),
                  (3, 'deleted', 300.0, 3)
                """.formatted(targetSchema)
            );
        }
    }

    private void dropSchemas(String sourceSchema, String targetSchema) {
        try (
            Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
            Statement statement = connection.createStatement()
        ) {
            statement.execute("DROP SCHEMA IF EXISTS " + sourceSchema + " CASCADE");
            statement.execute("DROP SCHEMA IF EXISTS " + targetSchema + " CASCADE");
        } catch (Exception ignored) {
            // 清理失败不影响测试断言
        }
    }

    private void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private List<List<String>> queryRows(String sql) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        try (
            Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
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

    private DatasourceInfo datasource(String schema) {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("postgresql");
        datasource.setUrl(URL);
        datasource.setUsername(USER);
        datasource.setPassword(PASSWORD);
        datasource.setDbschema(schema);
        return datasource;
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
        Map<String, List<JSONObject>> result = new java.util.LinkedHashMap<>();
        for (FlowFile flowFile : flowFiles) {
            if (flowFile.getJsonArray() == null) {
                continue;
            }
            Object eventType = flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE);
            if (eventType == null) {
                continue;
            }
            List<JSONObject> list = result.computeIfAbsent(eventType.toString(), key -> new ArrayList<>());
            for (Object item : flowFile.getJsonArray()) {
                list.add((JSONObject) item);
            }
        }
        return result;
    }
}
