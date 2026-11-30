package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.Connection;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 验证上游查询结果经过 FlowFile 传递给下游 SqlInput，并在下游 SQL 中通过
 * {@code ${字段名}} / {@code ${attr:属性名}} 引用上游结果。
 */
class SqlInputUpstreamResultParameterTest extends ComponentTestBase {

    private static final String UPSTREAM = "upstream_query";
    private static final String DOWNSTREAM = "downstream_query";
    private static final String SINK = "sink";

    private SqlInput upstream;
    private SqlInput downstream;
    private LinkedBlockingQueue<Object> upstreamToDownstream;
    private LinkedBlockingQueue<Object> downstreamToSink;

    @BeforeEach
    void setUp(@TempDir Path tempDir) throws Exception {
        String dbPath = tempDir.resolve("sql-input-upstream.duckdb").toString();
        String url = "jdbc:duckdb:" + dbPath;
        seedDatabase(url);

        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setUrl(url);
        datasource.setDriver("org.duckdb.DuckDBDriver");
        datasource.setDbschema("main");
        datasource.setType("DUCKDB");

        upstream = new SqlInput();
        initComponent(upstream, UPSTREAM, "SqlInput");
        upstream.setDatasource(datasource);
        upstream.setSql("SELECT id_condition FROM param_config WHERE id = 1");
        upstream.getOutput().add(new Connection(UPSTREAM, DOWNSTREAM, 0));

        downstream = new SqlInput();
        initComponent(downstream, DOWNSTREAM, "SqlInput");
        downstream.setDatasource(datasource);
        downstream.setSql("SELECT id, name FROM orders WHERE id IN (${id_condition}) ORDER BY id");
        downstream.getOutput().add(new Connection(DOWNSTREAM, SINK, 0));

        upstreamToDownstream = new LinkedBlockingQueue<>();
        downstreamToSink = new LinkedBlockingQueue<>();
        context.getConnections().put(UPSTREAM + "_" + DOWNSTREAM, upstreamToDownstream);
        context.getConnections().put(DOWNSTREAM + "_" + SINK, downstreamToSink);
    }

    @Test
    void downstreamSqlUsesFieldFromUpstreamQueryResult() {
        // 1. 执行上游查询，产出携带查询结果的 FlowFile
        upstream.execute(createStartFlowFile());
        FlowFile upstreamResult = (FlowFile) upstreamToDownstream.poll();
        assertNotNull(upstreamResult, "上游应产出查询结果 FlowFile");

        JSONArray rows = upstreamResult.getJsonArray();
        assertNotNull(rows, "上游查询结果应以 JSON 数组传递");
        assertEquals(1, rows.size());
        assertEquals("1,2,3", rows.getJSONObject(0).getString("id_condition"));

        // 2. 下游 SqlInput 的 SQL 通过 ${id_condition} 引用上游结果字段
        assertEquals(
            "SELECT id, name FROM orders WHERE id IN (1,2,3) ORDER BY id",
            downstream.resolveSqlToExecute(upstreamResult),
            "下游 SQL 应使用上游结果中的 id_condition 完成参数替换"
        );

        // 3. 下游实际执行替换后的 SQL，并输出匹配的数据
        downstream.execute(upstreamResult);
        FlowFile downstreamResult = (FlowFile) downstreamToSink.poll();
        assertNotNull(downstreamResult, "下游应产出查询结果 FlowFile");

        JSONArray resultRows = downstreamResult.getJsonArray();
        assertEquals(3, resultRows.size(), "下游应查询到 id in (1,2,3) 的 3 行数据");
        assertEquals(List.of(1, 2, 3), columnValues(resultRows, "id"));
    }

    @Test
    void downstreamSqlUsesAttributeFromUpstreamQueryResult() {
        // 上游 FlowFile 在查询结果之外还可以携带属性，下游通过 ${attr:...} 引用
        upstream.execute(createStartFlowFile());
        FlowFile upstreamResult = (FlowFile) upstreamToDownstream.poll();
        assertNotNull(upstreamResult);
        upstreamResult.setAttribute("max_name", "b");

        downstream.setSql("SELECT id, name FROM orders WHERE id IN (${id_condition}) AND name <= '${attr:max_name}' ORDER BY id");

        assertEquals(
            "SELECT id, name FROM orders WHERE id IN (1,2,3) AND name <= 'b' ORDER BY id",
            downstream.resolveSqlToExecute(upstreamResult)
        );

        downstream.execute(upstreamResult);
        FlowFile downstreamResult = (FlowFile) downstreamToSink.poll();
        assertNotNull(downstreamResult);

        JSONArray resultRows = downstreamResult.getJsonArray();
        assertEquals(2, resultRows.size(), "id in (1,2,3) 且 name <= 'b' 应命中 2 行");
        assertEquals(List.of(1, 2), columnValues(resultRows, "id"));
    }

    private static List<Object> columnValues(JSONArray rows, String column) {
        List<Object> values = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            values.add(row.get(column));
        }
        return values;
    }

    private static void seedDatabase(String url) throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        try (java.sql.Connection connection = DriverManager.getConnection(url);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE param_config (id INT, id_condition VARCHAR)");
            statement.execute("INSERT INTO param_config VALUES (1, '1,2,3')");
            statement.execute("CREATE TABLE orders (id INT, name VARCHAR)");
            statement.execute("INSERT INTO orders VALUES (1, 'a'), (2, 'b'), (3, 'c'), (4, 'd')");
        }
    }
}
