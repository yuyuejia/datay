package com.data.job.component;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.data.job.DatasourceInfo;
import com.data.job.DebugResult;
import com.data.job.FlowFile;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 多表调试时验证源组件会在 FlowFile 上写入完整表名清单，
 * 即使实际采样因全局行数上限只覆盖第一张表。
 */
class StreamJdbcInputDebugTableNamesTest extends ComponentTestBase {

    @Test
    void multiTableDebugCarriesAllTableNames() throws Exception {
        String dbFile = "./target/stream-jdbc-debug-table-names-" + System.nanoTime() + ".duckdb";
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("duckdb");
        datasource.setUrl("jdbc:duckdb:" + dbFile);

        try {
            try (Connection conn = DBUtils.getConnection(datasource); Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE TABLE main.orders (id INT)");
                stmt.execute("INSERT INTO main.orders SELECT * FROM range(150)");
                stmt.execute("CREATE TABLE main.users (id INT)");
                stmt.execute("INSERT INTO main.users SELECT * FROM range(150)");
            }

            StreamJdbcInput input = new StreamJdbcInput();
            initComponent(input, "multi-table-debug", "StreamJdbcInput");
            input.setDatasource(datasource);
            input.setSchema("main");
            input.setTable("orders,users");

            context.setDebugMode(true);
            context.setDebugRowLimit(100);

            input.execute();

            DebugResult result = context.getDebugResults().get("multi-table-debug");
            assertNotNull(result, "调试结果应包含源组件采样");
            String tableNames = result.getAttributes().get(FlowFile.ATTRIBUTE_DEBUG_TABLE_NAMES);
            assertNotNull(tableNames, "多表调试应在 FlowFile 上写入完整表名清单");

            JSONArray parsed = JSON.parseArray(tableNames);
            Set<String> actual = new HashSet<>(parsed.toJavaList(String.class));
            assertEquals(Set.of("orders", "users"), actual);
        } finally {
            try (Connection conn = DBUtils.getConnection(datasource); Statement stmt = conn.createStatement()) {
                stmt.execute("DROP TABLE IF EXISTS main.orders");
                stmt.execute("DROP TABLE IF EXISTS main.users");
            } catch (Exception ignore) {
                // 清理失败不影响用例结果
            }
        }
    }
}
