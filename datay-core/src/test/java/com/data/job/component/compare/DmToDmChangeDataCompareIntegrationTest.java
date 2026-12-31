package com.data.job.component.compare;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.job.component.ComponentTestBase;
import com.data.job.component.StreamJdbcOutput;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 达梦 → 达梦真实库场景下的 DDL 比对与数据变化量验证。
 */
class DmToDmChangeDataCompareIntegrationTest extends ComponentTestBase {

    private static final String URL = System.getProperty(
        "cmp.dm.url",
        "jdbc:dm://127.0.0.1:5236?connectTimeout=3000"
    );
    private static final String USER = System.getProperty("cmp.dm.user", "DATAY");
    private static final String PASSWORD = System.getProperty("cmp.dm.password", "Datay123456");
    private static final String SCHEMA = "DATAY";

    @Test
    void dmDdlCompareShouldApplyDdlAndThenSyncData() throws Exception {
        assumeTrue(canConnect(), "本地达梦不可用，跳过达梦→达梦 DDL 比对验证");

        String suffix = Long.toString(System.nanoTime(), 36).toUpperCase();
        String sourceTable = "CMP_DDL_SRC_" + suffix;
        String targetTable = "CMP_DDL_DST_" + suffix;
        try {
            createTablesAndData(sourceTable, targetTable);

            DatasourceInfo datasource = datasource();
            ChangeDataCompareInput compare = new ChangeDataCompareInput();
            initComponent(compare, "dm_ddl_compare", "ChangeDataCompareInput");
            compare.setSourceId(datasource);
                compare.setSourceTable(sourceTable);
            compare.setTargetId(datasource);
                compare.setTargetTable(targetTable);
            compare.setCompareDdl(true);
            compare.setDropExtraColumns(true);

            LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
            context.getConnections().put("dm_ddl_compare_sink", queue);
            compare.getOutput().add(new com.data.job.Connection("dm_ddl_compare", "sink", 0));
            compare.execute(createStartFlowFile());

            List<String> columns = queryColumnNames(targetTable);
            assertTrue(columns.contains("NEW_COL"), "DDL 应立即在达梦目标端执行: " + columns);
            assertFalse(columns.contains("OLD_ONLY"), "多余列应被删除: " + columns);

            List<FlowFile> dataFiles = drain(queue);
            for (FlowFile flowFile : dataFiles) {
                assertNotEquals("QUERY", flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE), "DDL 应由组件内部执行，不应输出 QUERY 事件");
            }
            Map<String, List<JSONObject>> events = eventsByType(dataFiles);
            assertEquals(1, events.getOrDefault("INSERT", List.of()).size());
            assertEquals(1, events.getOrDefault("UPDATE", List.of()).size());
            assertEquals(1, events.getOrDefault("DELETE", List.of()).size());

            StreamJdbcOutput sink = new StreamJdbcOutput();
            initComponent(sink, "dm_ddl_sink", "StreamJdbcOutput");
            sink.setDatasource(datasource);
            sink.setSchema(SCHEMA);
            sink.setModel("auto");
            for (FlowFile dataFile : dataFiles) {
                sink.execute(dataFile);
            }

            List<List<String>> sourceRows = queryRows(
                "SELECT ID, REMARK, AMOUNT, NEW_COL FROM " + SCHEMA + "." + sourceTable + " ORDER BY ID"
            );
            List<List<String>> targetRows = queryRows(
                "SELECT ID, REMARK, AMOUNT, NEW_COL FROM " + SCHEMA + "." + targetTable + " ORDER BY ID"
            );
            assertEquals(sourceRows, targetRows, "DDL 与数据回写后达梦目标端应与源端一致");

            ChangeDataCompareInput secondCompare = new ChangeDataCompareInput();
            initComponent(secondCompare, "dm_ddl_compare2", "ChangeDataCompareInput");
            secondCompare.setSourceId(datasource);
                secondCompare.setSourceTable(sourceTable);
            secondCompare.setTargetId(datasource);
                secondCompare.setTargetTable(targetTable);
            secondCompare.setCompareDdl(true);
            secondCompare.setDropExtraColumns(true);
            LinkedBlockingQueue<Object> secondQueue = new LinkedBlockingQueue<>();
            context.getConnections().put("dm_ddl_compare2_sink", secondQueue);
            secondCompare.getOutput().add(new com.data.job.Connection("dm_ddl_compare2", "sink", 0));
            secondCompare.execute(createStartFlowFile());
            assertTrue(drain(secondQueue).isEmpty(), "达梦结构、数据一致后再次比对不应输出 DDL 或变化量");
        } finally {
            dropTables(sourceTable, targetTable);
            DBUtils.closePool(URL, USER);
        }
    }

    private boolean canConnect() {
        try (Connection connection = DBUtils.getConnection(datasource())) {
            return connection.isValid(3);
        } catch (Exception e) {
            return false;
        }
    }

    private void createTablesAndData(String sourceTable, String targetTable) throws SQLException {
        try (Connection connection = DBUtils.getConnection(datasource())) {
            execute(
                connection,
                "CREATE TABLE " + SCHEMA + "." + sourceTable +
                " (ID INT PRIMARY KEY, REMARK VARCHAR(255), AMOUNT DECIMAL(18,2) NOT NULL, NEW_COL VARCHAR(32))"
            );
            execute(
                connection,
                "INSERT INTO " + SCHEMA + "." + sourceTable +
                " (ID, REMARK, AMOUNT, NEW_COL) VALUES (1, 'same', 100.00, NULL)"
            );
            execute(
                connection,
                "INSERT INTO " + SCHEMA + "." + sourceTable +
                " (ID, REMARK, AMOUNT, NEW_COL) VALUES (2, 'new', 200.00, NULL)"
            );
            execute(
                connection,
                "INSERT INTO " + SCHEMA + "." + sourceTable +
                " (ID, REMARK, AMOUNT, NEW_COL) VALUES (4, 'inserted', 400.00, NULL)"
            );

            execute(
                connection,
                "CREATE TABLE " + SCHEMA + "." + targetTable +
                " (ID INT PRIMARY KEY, REMARK VARCHAR(100), AMOUNT DECIMAL(18,2) NOT NULL, OLD_ONLY INT)"
            );
            execute(
                connection,
                "INSERT INTO " + SCHEMA + "." + targetTable +
                " (ID, REMARK, AMOUNT, OLD_ONLY) VALUES (1, 'same', 100.0, 1)"
            );
            execute(
                connection,
                "INSERT INTO " + SCHEMA + "." + targetTable +
                " (ID, REMARK, AMOUNT, OLD_ONLY) VALUES (2, 'old', 200.0, 2)"
            );
            execute(
                connection,
                "INSERT INTO " + SCHEMA + "." + targetTable +
                " (ID, REMARK, AMOUNT, OLD_ONLY) VALUES (3, 'deleted', 300.0, 3)"
            );
        }
    }

    private void dropTables(String sourceTable, String targetTable) {
        try (Connection connection = DBUtils.getConnection(datasource())) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("DROP TABLE " + SCHEMA + "." + sourceTable);
            } catch (Exception ignored) {
                // 清理失败不影响测试断言
            }
            try (Statement statement = connection.createStatement()) {
                statement.execute("DROP TABLE " + SCHEMA + "." + targetTable);
            } catch (Exception ignored) {
                // 清理失败不影响测试断言
            }
        } catch (Exception ignored) {
            // 清理失败不影响测试断言
        }
    }

    private void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private List<String> queryColumnNames(String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (
            Connection connection = DBUtils.getConnection(datasource());
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery(
                "SELECT COLUMN_NAME FROM USER_TAB_COLUMNS WHERE TABLE_NAME = '" + table + "' ORDER BY COLUMN_ID"
            )
        ) {
            while (resultSet.next()) {
                columns.add(resultSet.getString(1));
            }
        }
        return columns;
    }

    private List<List<String>> queryRows(String sql) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        try (
            Connection connection = DBUtils.getConnection(datasource());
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

    private DatasourceInfo datasource() {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("dm");
        datasource.setUrl(URL);
        datasource.setUsername(USER);
        datasource.setPassword(PASSWORD);
        datasource.setDbschema(SCHEMA);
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
        Map<String, List<JSONObject>> result = new LinkedHashMap<>();
        for (FlowFile flowFile : flowFiles) {
            Object eventType = flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE);
            if (eventType == null || flowFile.getJsonArray() == null) {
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
