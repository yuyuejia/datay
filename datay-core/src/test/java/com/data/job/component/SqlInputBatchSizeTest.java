package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.alibaba.fastjson2.JSONArray;
import com.data.job.Component;
import com.data.job.ComponentFactory;
import com.data.job.Connection;
import com.data.job.DatasourceInfo;
import com.data.job.DuckDBEngine;
import com.data.job.ETLFlowTask;
import com.data.job.FlowFile;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * SqlInput 每批行数配置测试。
 */
class SqlInputBatchSizeTest extends ComponentTestBase {

    private static final String INPUT = "sql_input";
    private static final String SINK = "sink";

    @TempDir
    Path tempDir;

    private SqlInput component;
    private DatasourceInfo datasource;
    private LinkedBlockingQueue<Object> outputQueue;

    @BeforeEach
    void setUp() throws Exception {
        String url = "jdbc:duckdb:" + tempDir.resolve("sql-input-batch.duckdb");
        seedDatabase(url);

        datasource = new DatasourceInfo();
        datasource.setUrl(url);
        datasource.setDriver("org.duckdb.DuckDBDriver");
        datasource.setDbschema("main");
        datasource.setType("DUCKDB");

        component = new SqlInput();
        initComponent(component, INPUT, "SqlInput");
        component.setDatasource(datasource);
        component.setSql("SELECT id, name FROM batch_rows ORDER BY id");
        component.getOutput().add(new Connection(INPUT, SINK, 0));

        outputQueue = new LinkedBlockingQueue<>();
        context.getConnections().put(INPUT + "_" + SINK, outputQueue);
    }

    @Test
    void splitsResultAccordingToConfiguredBatchSize() {
        component.setBatchSize(2);

        component.execute(createStartFlowFile());

        List<FlowFile> batches = drainOutput();
        assertEquals(3, batches.size(), "5 行按每批 2 行拆分应得到 3 个 FlowFile");
        assertEquals(List.of(2, 2, 1), batchSizes(batches));
    }

    @Test
    void defaultBatchSizeKeepsSingleBatch() {
        component.execute(createStartFlowFile());

        List<FlowFile> batches = drainOutput();
        assertEquals(1, batches.size(), "默认每批 10000 行，5 行结果应只产生 1 个 FlowFile");
        assertEquals(5, batches.get(0).getJsonArray().size());
    }

    @Test
    void batchSizeOneEmitsOneRowPerFlowFileForDownstreamLoop() {
        component.setBatchSize(1);

        component.execute(createStartFlowFile());

        List<FlowFile> batches = drainOutput();
        assertEquals(5, batches.size(), "每批 1 行时，5 行结果应产生 5 个 FlowFile");

        // 每个 FlowFile 只包含一行，下游 SqlInput 可以用 ${id} 逐行替换参数
        SqlInput downstream = new SqlInput();
        initComponent(downstream, "downstream", "SqlInput");
        downstream.setSql("SELECT * FROM batch_rows WHERE id = ${id}");

        for (int i = 0; i < batches.size(); i++) {
            FlowFile batch = batches.get(i);
            assertEquals(1, batch.getJsonArray().size());
            assertEquals(
                "SELECT * FROM batch_rows WHERE id = " + (i + 1),
                downstream.resolveSqlToExecute(batch),
                "第 " + (i + 1) + " 批应使用该行 id 完成参数替换"
            );
        }
    }

    @Test
    void batchSizeOneDrivesDownstreamExecutionOncePerRow() {
        component.setBatchSize(1);

        // 上游每行一个 FlowFile
        component.execute(createStartFlowFile());
        List<FlowFile> batches = drainOutput();
        assertEquals(5, batches.size());

        // 下游 SqlInput 使用 ${id} 逐行执行，模拟框架对每个 FlowFile 调用一次 execute
        SqlInput downstream = new SqlInput();
        initComponent(downstream, "downstream", "SqlInput");
        downstream.setDatasource(datasource);
        downstream.setSql("SELECT id, name FROM batch_rows WHERE id = ${id}");
        downstream.getOutput().add(new Connection("downstream", "downstream_sink", 0));
        LinkedBlockingQueue<Object> downstreamQueue = new LinkedBlockingQueue<>();
        context.getConnections().put("downstream_downstream_sink", downstreamQueue);

        List<FlowFile> downstreamBatches = new ArrayList<>();
        for (FlowFile batch : batches) {
            downstream.execute(batch);
            Object result;
            while ((result = downstreamQueue.poll()) != null) {
                downstreamBatches.add((FlowFile) result);
            }
        }

        // 上游 5 行 → 下游执行 5 次 → 5 个结果批次，每批 1 行且 id 依次为 1..5
        assertEquals(5, downstreamBatches.size(), "下游应对每个上游 FlowFile 各执行一次");
        List<Object> resultIds = new ArrayList<>();
        for (FlowFile result : downstreamBatches) {
            assertEquals(1, result.getJsonArray().size());
            resultIds.add(result.getJsonArray().getJSONObject(0).get("id"));
        }
        assertEquals(List.of(1, 2, 3, 4, 5), resultIds);
    }

    @Test
    @Timeout(60000)
    void batchSizeOneRunsDownstreamOncePerRowInRealJob() throws Exception {
        Path resultDb = tempDir.resolve("loop_result.duckdb");
        String sourceConfig = "\"url\":\"" + datasource.getUrl() + "\","
            + "\"driver\":\"org.duckdb.DuckDBDriver\","
            + "\"dbschema\":\"main\",\"type\":\"DUCKDB\"";
        String job = """
            {
              "units": [
                {".id": "param_source", ".name": "SqlInput", "batchSize": 1,
                 "sourceId": {%s},
                 "sql": "SELECT id FROM batch_rows ORDER BY id"},
                {".id": "biz_query", ".name": "SqlInput",
                 "sourceId": {%s},
                 "sql": "SELECT id, name FROM batch_rows WHERE id = ${id}"},
                {".id": "result_sink", ".name": "DuckDBWrite", "table": "loop_result", "dbFile": "%s"}
              ],
              "connections": [
                {"sourceId": "param_source", "targetId": "biz_query", "sourcePort": 0},
                {"sourceId": "biz_query", "targetId": "result_sink", "sourcePort": 0}
              ],
              "version": "1.0.0"
            }
            """.formatted(sourceConfig, sourceConfig, resultDb.toAbsolutePath());

        new ETLFlowTask().runJob(job);

        List<Object> ids = new ArrayList<>();
        try (java.sql.Connection connection = DuckDBEngine.getInstance().getConnection(resultDb.toString());
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT id FROM loop_result ORDER BY id")) {
            while (rs.next()) {
                ids.add(rs.getObject(1));
            }
        }
        assertEquals(List.of(1, 2, 3, 4, 5), ids, "真实任务中下游应逐行执行并写入 5 条结果");
    }

    @Test
    void emptyResultStillEmitsSingleEmptyBatch() {
        component.setSql("SELECT id, name FROM batch_rows WHERE id < 0");

        component.execute(createStartFlowFile());

        List<FlowFile> batches = drainOutput();
        assertEquals(1, batches.size(), "空结果也应发送一个空批次");
        assertEquals(0, batches.get(0).getJsonArray().size());
    }

    @Test
    void setterNormalizesInvalidBatchSize() {
        component.setBatchSize(0);
        assertEquals(1, component.getBatchSize());

        component.setBatchSize("3");
        assertEquals(3, component.getBatchSize());

        component.setBatchSize(" ");
        assertEquals(3, component.getBatchSize());

        component.setBatchSize("abc");
        assertEquals(10000, component.getBatchSize());
    }

    @Test
    void factoryBindsBatchSize() {
        Map<String, Object> params = new HashMap<>();
        params.put(".id", "factory-sql-input");
        params.put(".name", "SqlInput");
        params.put("batchSize", 2);

        Component numeric = ComponentFactory.create("SqlInput", params);
        assertEquals(2, ((SqlInput) numeric).getBatchSize());

        params.put("batchSize", "3");
        Component textual = ComponentFactory.create("SqlInput", params);
        assertEquals(3, ((SqlInput) textual).getBatchSize());
    }

    private List<FlowFile> drainOutput() {
        List<FlowFile> batches = new ArrayList<>();
        Object item;
        while ((item = outputQueue.poll()) != null) {
            assertNotNull(item);
            batches.add((FlowFile) item);
        }
        return batches;
    }

    private static List<Integer> batchSizes(List<FlowFile> batches) {
        List<Integer> sizes = new ArrayList<>(batches.size());
        for (FlowFile batch : batches) {
            JSONArray rows = batch.getJsonArray();
            assertNotNull(rows);
            sizes.add(rows.size());
        }
        return sizes;
    }

    private static void seedDatabase(String url) throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        try (java.sql.Connection connection = DriverManager.getConnection(url);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE batch_rows (id INT, name VARCHAR)");
            statement.execute("INSERT INTO batch_rows VALUES (1, 'a'), (2, 'b'), (3, 'c'), (4, 'd'), (5, 'e')");
        }
    }
}
