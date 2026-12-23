package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.metadata.TableMeta;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * InfluxDBInput 增量同步测试。
 *
 * <p>通过本地 HTTP 桩验证 1.x / 2.x / 3.x 的增量查询语句、结果过滤、水位跨批次推进与状态 key。</p>
 */
class InfluxDBInputTest {

    private HttpServer server;
    private int port;
    private TaskLogger taskLogger;

    private volatile String v3DataResponse;
    private volatile String v3ColumnsResponse;
    private volatile String v1DataResponse;
    private volatile String v2DataResponse;
    private volatile String lastV3DataBody;
    private volatile String lastInfluxQlData;
    private volatile String lastFluxDataBody;

    @BeforeEach
    void startServer() throws Exception {
        v3DataResponse = rowsJson(
            "{\"time\":\"2024-01-01T00:00:00\",\"host\":\"s1\",\"usage\":1.5}," +
            "{\"time\":\"2024-01-01T01:00:00\",\"host\":\"s2\",\"usage\":2.5}," +
            "{\"time\":\"2024-01-01T02:00:00\",\"host\":\"s3\",\"usage\":3.5}"
        );
        v1DataResponse =
            "{\"results\":[{\"series\":[{\"name\":\"cpu\",\"columns\":[\"time\",\"value\"]," +
            "\"values\":[[\"2024-01-01T00:00:00Z\",1.5],[\"2024-01-01T01:00:00Z\",2.5]]}]}]}";
        v3ColumnsResponse =
            "[{\"table_name\":\"cpu\",\"column_name\":\"time\",\"data_type\":\"Timestamp(Nanosecond, None)\"}," +
            "{\"table_name\":\"cpu\",\"column_name\":\"host\",\"data_type\":\"Dictionary(Int32, Utf8)\"}," +
            "{\"table_name\":\"cpu\",\"column_name\":\"usage\",\"data_type\":\"Float64\"}," +
            "{\"table_name\":\"cpu\",\"column_name\":\"count\",\"data_type\":\"Int64\"}]";
        v2DataResponse = fluxDataResponse(
            "#group,false,false,false,false\n" +
            "#datatype,string,long,dateTime:RFC3339,double\n" +
            "#default,_result,,,\n" +
            ",result,table,_time,_value\n" +
            ",,0,2024-01-01T00:00:00Z,1.5\n" +
            ",,0,2024-01-01T01:00:00Z,2.5\n"
        );

        server = HttpServer.create(new InetSocketAddress(0), 0);
        port = server.getAddress().getPort();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getQuery();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String response;
            if ("/api/v3/query_sql".equals(path)) {
                if (body.contains("information_schema.columns")) {
                    response = v3ColumnsResponse;
                } else {
                    lastV3DataBody = body;
                    response = v3DataResponse;
                }
            } else if ("/api/v3/configure/database".equals(path)) {
                response = "[{\"iox::database\":\"db1\"}]";
            } else if ("/api/v2/query".equals(path)) {
                if (body.contains("schema.measurementTagKeys") || body.contains("schema.measurementFieldKeys")) {
                    response = fluxSchemaResponse(body);
                } else {
                    lastFluxDataBody = body;
                    response = v2DataResponse;
                }
            } else if ("/query".equals(path)) {
                String q = param(query, "q");
                if (q != null && q.trim().toUpperCase().startsWith("SHOW FIELD KEYS")) {
                    response =
                        "{\"results\":[{\"series\":[{\"columns\":[\"fieldKey\",\"fieldType\"],\"values\":[[\"usage\",\"float\"],[\"count\",\"integer\"]]}]}]}";
                } else if (q != null && q.trim().toUpperCase().startsWith("SHOW TAG KEYS")) {
                    response = "{\"results\":[{\"series\":[{\"columns\":[\"tagKey\"],\"values\":[[\"host\"]]}]}]}";
                } else {
                    lastInfluxQlData = q;
                    response = v1DataResponse;
                }
            } else {
                response = "{}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        taskLogger = new TaskLogger("influx-input-test", "instance-" + System.nanoTime());
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
        if (taskLogger != null) {
            taskLogger.closeLogFile();
        }
    }

    @Test
    void v3TimeIncrementalFirstRunPersistsWatermarkPerBatch() {
        TestInput input = newInput("3", "db1", "cpu");
        input.setAllTime(true);
        input.setIncrColumn("time");
        input.setBatchSize(2);

        input.execute(startFlowFile());

        assertEquals(2, input.output.size());
        assertEquals(2, input.output.get(0).getJsonArray().size());
        assertEquals(1, input.output.get(1).getJsonArray().size());
        assertEquals(
            "2024-01-01T01:00:00Z",
            input.output.get(0).getStatusMap().get("influx.lastIncrValue.cpu")
        );
        assertEquals(
            "2024-01-01T02:00:00Z",
            input.output.get(1).getStatusMap().get("influx.lastIncrValue.cpu")
        );
        assertTrue(v3Query().contains("SELECT * FROM \"cpu\""));
        assertFalse(v3Query().contains("WHERE"), "首次全量执行无水位时不应附加时间/增量条件");
    }

    @Test
    void v3TimeIncrementalSecondRunUsesWatermarkInsteadOfStartWindow() {
        TestInput input = newInput("3", "db1", "cpu");
        // 即使配置了 start，有水位后也不再叠加初始时间窗口
        input.setStart("-30d");
        input.setIncrColumn("time");
        input.getContext().put("influx.lastIncrValue.cpu", "2024-01-01T01:00:00Z");

        input.execute(startFlowFile());

        assertEquals(
            "SELECT * FROM \"cpu\" WHERE time > '2024-01-01T01:00:00Z' ORDER BY time",
            v3Query()
        );
        assertEquals(1, input.output.size());
        assertEquals(1, input.output.get(0).getJsonArray().size());
        assertEquals("2024-01-01T02:00:00", input.output.get(0).getJsonArray().getJSONObject(0).getString("time"));
        assertEquals(
            "2024-01-01T02:00:00Z",
            input.output.get(0).getStatusMap().get("influx.lastIncrValue.cpu")
        );
    }

    @Test
    void v3IncrementalOnNumericFieldFiltersAndAdvancesWatermark() {
        v3DataResponse = rowsJson(
            "{\"time\":\"2024-01-01T00:00:00\",\"count\":42}," +
            "{\"time\":\"2024-01-01T01:00:00\",\"count\":45}," +
            "{\"time\":\"2024-01-01T02:00:00\",\"count\":50}"
        );
        TestInput input = newInput("3", "db1", "cpu");
        input.setAllTime(true);
        input.setIncrColumn("count");
        input.getContext().put("influx.lastIncrValue.cpu", "42");

        input.execute(startFlowFile());

        assertTrue(v3Query().contains("\"count\" > 42"), "实际查询: " + v3Query());
        assertEquals(1, input.output.size());
        assertEquals(2, input.output.get(0).getJsonArray().size());
        assertEquals(45, input.output.get(0).getJsonArray().getJSONObject(0).getIntValue("count"));
        assertEquals("50", input.output.get(0).getStatusMap().get("influx.lastIncrValue.cpu"));
    }

    @Test
    void v3CustomQueryIncrementalFiltersResultRows() {
        TestInput input = newInput("3", "db1", "cpu");
        input.setQuery("SELECT * FROM \"cpu\" WHERE host = 's1'");
        input.setIncrColumn("time");
        input.getContext().put("influx.lastIncrValue.cpu", "2024-01-01T01:00:00Z");

        input.execute(startFlowFile());

        assertTrue(v3Query().contains("SELECT * FROM \"cpu\" WHERE host = 's1'"), "实际查询: " + v3Query());
        assertEquals(1, input.output.size());
        assertEquals(1, input.output.get(0).getJsonArray().size());
        assertEquals("2024-01-01T02:00:00", input.output.get(0).getJsonArray().getJSONObject(0).getString("time"));
        assertEquals(
            "2024-01-01T02:00:00Z",
            input.output.get(0).getStatusMap().get("influx.lastIncrValue.cpu")
        );
    }

    @Test
    void v1TimeIncrementalAddsInfluxQlWhereCondition() {
        TestInput input = newInput("1", "mydb", "cpu");
        input.setIncrColumn("time");
        input.getContext().put("influx.lastIncrValue.cpu", "2024-01-01T00:00:00Z");

        input.execute(startFlowFile());

        assertEquals("SELECT * FROM \"cpu\" WHERE time > '2024-01-01T00:00:00Z'", lastInfluxQlData);
        assertEquals(1, input.output.size());
        assertEquals(1, input.output.get(0).getJsonArray().size());
        assertEquals("2024-01-01T01:00:00Z", input.output.get(0).getJsonArray().getJSONObject(0).getString("time"));
        assertEquals(
            "2024-01-01T01:00:00Z",
            input.output.get(0).getStatusMap().get("influx.lastIncrValue.cpu")
        );
    }

    @Test
    void v2FluxTimeIncrementalUsesWatermarkAsRangeStartAndExclusiveFilter() {
        TestInput input = newInput("2", "bucket1", "cpu");
        input.setIncrColumn("time");
        input.getContext().put("influx.lastIncrValue.cpu", "2024-01-01T00:00:00Z");

        input.execute(startFlowFile());

        assertTrue(
            lastFluxDataBody.contains("range(start: time(v: \"2024-01-01T00:00:00Z\"))"),
            "实际查询: " + lastFluxDataBody
        );
        assertTrue(
            lastFluxDataBody.contains("r._time > time(v: \"2024-01-01T00:00:00Z\")"),
            "实际查询: " + lastFluxDataBody
        );
        assertEquals(1, input.output.size());
        assertEquals(1, input.output.get(0).getJsonArray().size());
        assertEquals("2024-01-01T01:00:00Z", input.output.get(0).getJsonArray().getJSONObject(0).getString("_time"));
        assertEquals(
            "2024-01-01T01:00:00Z",
            input.output.get(0).getStatusMap().get("influx.lastIncrValue.cpu")
        );
    }

    @Test
    void v2AutoQueryRejectsNonTimeIncrementalField() {
        TestInput input = newInput("2", "bucket1", "cpu");
        input.setIncrColumn("usage");
        input.getContext().put("influx.lastIncrValue.cpu", "1.5");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> input.execute(startFlowFile()));
        assertTrue(error.getMessage().contains("仅支持按 time 增量同步"));
    }

    @Test
    void v3NumericIncrementalSortsRowsBeforeAdvancingPerBatchWatermark() {
        v3DataResponse = rowsJson(
            "{\"time\":\"2024-01-01T02:00:00\",\"count\":50}," +
            "{\"time\":\"2024-01-01T00:00:00\",\"count\":45}," +
            "{\"time\":\"2024-01-01T01:00:00\",\"count\":60}"
        );
        TestInput input = newInput("3", "db1", "cpu");
        input.setAllTime(true);
        input.setIncrColumn("count");
        input.setBatchSize(1);
        input.getContext().put("influx.lastIncrValue.cpu", "42");

        input.execute(startFlowFile());

        assertEquals(3, input.output.size());
        assertEquals(45, input.output.get(0).getJsonArray().getJSONObject(0).getIntValue("count"));
        assertEquals("45", input.output.get(0).getStatusMap().get("influx.lastIncrValue.cpu"));
        assertEquals(50, input.output.get(1).getJsonArray().getJSONObject(0).getIntValue("count"));
        assertEquals("50", input.output.get(1).getStatusMap().get("influx.lastIncrValue.cpu"));
        assertEquals(60, input.output.get(2).getJsonArray().getJSONObject(0).getIntValue("count"));
        assertEquals("60", input.output.get(2).getStatusMap().get("influx.lastIncrValue.cpu"));
    }

    @Test
    void v3IncrementalDoesNotSplitEqualTimeAcrossBatches() {
        v3DataResponse = rowsJson(
            "{\"time\":\"2024-01-01T00:00:00\",\"host\":\"s1\"}," +
            "{\"time\":\"2024-01-01T00:00:00\",\"host\":\"s2\"}," +
            "{\"time\":\"2024-01-01T00:00:00\",\"host\":\"s3\"}," +
            "{\"time\":\"2024-01-01T01:00:00\",\"host\":\"s4\"}"
        );
        TestInput input = newInput("3", "db1", "cpu");
        input.setAllTime(true);
        input.setIncrColumn("time");
        input.setBatchSize(2);

        input.execute(startFlowFile());

        assertEquals(2, input.output.size());
        assertEquals(3, input.output.get(0).getJsonArray().size(), "相同时间点的记录应作为同一批发送");
        assertEquals(
            "2024-01-01T00:00:00Z",
            input.output.get(0).getStatusMap().get("influx.lastIncrValue.cpu")
        );
        assertEquals(1, input.output.get(1).getJsonArray().size());
        assertEquals(
            "2024-01-01T01:00:00Z",
            input.output.get(1).getStatusMap().get("influx.lastIncrValue.cpu")
        );
    }

    @Test
    void v3IncrementalNoNewRowsSendsEmptyBatchWithoutAdvancingWatermark() {
        TestInput input = newInput("3", "db1", "cpu");
        input.setAllTime(true);
        input.setIncrColumn("time");
        input.getContext().put("influx.lastIncrValue.cpu", "2024-01-01T02:00:00Z");

        input.execute(startFlowFile());

        assertEquals(1, input.output.size());
        assertEquals(0, input.output.get(0).getJsonArray().size());
        assertFalse(input.output.get(0).getStatusMap().containsKey("influx.lastIncrValue.cpu"));
        assertTrue(v3Query().contains("time > '2024-01-01T02:00:00Z'"), "实际查询: " + v3Query());
    }

    @Test
    void v3FullSyncWithoutTimeWindowReadsAllData() {
        TestInput input = newInput("3", "db1", "cpu");
        input.setSyncMode("full");

        input.execute(startFlowFile());

        assertEquals("SELECT * FROM \"cpu\" ORDER BY time", v3Query());
    }

    @Test
    void v3FullSyncAppliesStartAndStopWindow() {
        TestInput input = newInput("3", "db1", "cpu");
        input.setSyncMode("full");
        input.setStart("2024-01-01T00:00:00Z");
        input.setStop("2024-01-02T00:00:00Z");

        input.execute(startFlowFile());

        assertEquals(
            "SELECT * FROM \"cpu\" WHERE time >= '2024-01-01T00:00:00Z' AND time <= '2024-01-02T00:00:00Z' ORDER BY time",
            v3Query()
        );
    }

    @Test
    void v3IncrementalDefaultsToTimeWhenOnlySyncModeConfigured() {
        TestInput input = newInput("3", "db1", "cpu");
        input.setSyncMode("incremental");
        input.setStart("2024-01-01T00:00:00Z");
        input.setStop("2024-01-02T00:00:00Z");
        input.getContext().put("influx.lastIncrValue.cpu", "2024-01-01T01:00:00Z");

        input.execute(startFlowFile());

        assertEquals(
            "SELECT * FROM \"cpu\" WHERE time <= '2024-01-02T00:00:00Z' AND time > '2024-01-01T01:00:00Z' ORDER BY time",
            v3Query()
        );
        assertEquals(
            "2024-01-01T02:00:00Z",
            input.output.get(0).getStatusMap().get("influx.lastIncrValue.cpu")
        );
    }

    @Test
    void v3IncrementalFirstRunAppliesStartAndStopWindow() {
        TestInput input = newInput("3", "db1", "cpu");
        input.setSyncMode("incremental");
        input.setStart("2024-01-01T00:00:00Z");
        input.setStop("2024-01-01T01:00:00Z");

        input.execute(startFlowFile());

        assertEquals(
            "SELECT * FROM \"cpu\" WHERE time >= '2024-01-01T00:00:00Z' AND time <= '2024-01-01T01:00:00Z' ORDER BY time",
            v3Query()
        );
        assertEquals(
            "2024-01-01T02:00:00Z",
            input.output.get(0).getStatusMap().get("influx.lastIncrValue.cpu")
        );
    }

    @Test
    void v3FullSyncModeIgnoresIncrColumn() {
        TestInput input = newInput("3", "db1", "cpu");
        input.setSyncMode("full");
        input.setIncrColumn("count");

        input.execute(startFlowFile());

        assertEquals("SELECT * FROM \"cpu\" ORDER BY time", v3Query());
        assertFalse(input.output.get(0).getStatusMap().containsKey("influx.lastIncrValue.cpu"));
    }

    @Test
    void v1FullSyncAppliesStartAndStopTimeWindow() {
        TestInput input = newInput("1", "mydb", "cpu");
        input.setStart("-30d");
        input.setStop("now()");

        input.execute(startFlowFile());

        assertEquals(
            "SELECT * FROM \"cpu\" WHERE time >= now() - 30d AND time <= now()",
            lastInfluxQlData
        );
    }

    @Test
    void v1TimeIncrementalWithStopAddsStopCondition() {
        TestInput input = newInput("1", "mydb", "cpu");
        input.setIncrColumn("time");
        input.setStop("2024-01-02T00:00:00Z");
        input.getContext().put("influx.lastIncrValue.cpu", "2024-01-01T00:00:00Z");

        input.execute(startFlowFile());

        assertEquals(
            "SELECT * FROM \"cpu\" WHERE time > '2024-01-01T00:00:00Z' AND time <= '2024-01-02T00:00:00Z'",
            lastInfluxQlData
        );
    }

    @Test
    void v2FullSyncWithoutTimeWindowReadsAllDataFromEpoch() {
        TestInput input = newInput("2", "bucket1", "cpu");
        input.setSyncMode("full");

        input.execute(startFlowFile());

        assertTrue(lastFluxDataBody.contains("range(start: 0)"), "实际查询: " + lastFluxDataBody);
        assertFalse(lastFluxDataBody.contains("stop:"), "实际查询: " + lastFluxDataBody);
    }

    @Test
    void v2FullSyncWithStartAndStopUsesConfiguredRange() {
        TestInput input = newInput("2", "bucket1", "cpu");
        input.setStart("-1h");
        input.setStop("now()");

        input.execute(startFlowFile());

        assertTrue(
            lastFluxDataBody.contains("range(start: -1h, stop: now())"),
            "实际查询: " + lastFluxDataBody
        );
    }

    @Test
    void v2FullSyncWithOnlyStopStartsFromEpoch() {
        TestInput input = newInput("2", "bucket1", "cpu");
        input.setStop("-1h");

        input.execute(startFlowFile());

        assertTrue(
            lastFluxDataBody.contains("range(start: 0, stop: -1h)"),
            "实际查询: " + lastFluxDataBody
        );
    }

    @Test
    void v3StartTimeSupportsRelative7dAndExactTimestamp() {
        TestInput relative = newInput("3", "db1", "cpu");
        relative.setStart("-7d");
        relative.execute(startFlowFile());
        assertEquals(
            "SELECT * FROM \"cpu\" WHERE time >= now() - INTERVAL '7 days' ORDER BY time",
            v3Query()
        );

        TestInput exact = newInput("3", "db1", "cpu");
        exact.setStart("2024-01-01T00:00:00Z");
        exact.execute(startFlowFile());
        assertEquals(
            "SELECT * FROM \"cpu\" WHERE time >= '2024-01-01T00:00:00Z' ORDER BY time",
            v3Query()
        );
    }

    @Test
    void v2StartTimeSupportsRelative7dAndExactTimestamp() {
        TestInput relative = newInput("2", "bucket1", "cpu");
        relative.setStart("-7d");
        relative.execute(startFlowFile());
        assertTrue(
            lastFluxDataBody.contains("range(start: -7d)"),
            "实际查询: " + lastFluxDataBody
        );

        TestInput exact = newInput("2", "bucket1", "cpu");
        exact.setStart("2024-01-01T00:00:00Z");
        exact.execute(startFlowFile());
        assertTrue(
            lastFluxDataBody.contains("range(start: time(v: \"2024-01-01T00:00:00Z\"))"),
            "实际查询: " + lastFluxDataBody
        );
    }

    @Test
    void v1StartTimeSupportsRelative7dAndExactTimestamp() {
        TestInput relative = newInput("1", "mydb", "cpu");
        relative.setStart("-7d");
        relative.execute(startFlowFile());
        assertEquals(
            "SELECT * FROM \"cpu\" WHERE time >= now() - 7d",
            lastInfluxQlData
        );

        TestInput exact = newInput("1", "mydb", "cpu");
        exact.setStart("2024-01-01T00:00:00Z");
        exact.execute(startFlowFile());
        assertEquals(
            "SELECT * FROM \"cpu\" WHERE time >= '2024-01-01T00:00:00Z'",
            lastInfluxQlData
        );
    }

    @Test
    void v2AllTimeQueryUsesFluxEpochStartAndIgnoresStop() {
        TestInput input = newInput("2", "bucket1", "cpu");
        input.setAllTime(true);
        input.setStop("-1h");

        input.execute(startFlowFile());

        assertTrue(lastFluxDataBody.contains("range(start: 0)"), "实际查询: " + lastFluxDataBody);
        assertFalse(lastFluxDataBody.contains("stop:"), "allTime 时应忽略 stop");
    }

    @Test
    void v3CustomQueryFallsBackToResultColumnsWhenMetadataMissing() {
        v3ColumnsResponse = "[]";
        v3DataResponse = rowsJson(
            "{\"Scada_name\":\"pump-1\",\"Scada_value\":1.5}," +
            "{\"Scada_name\":\"pump-2\",\"Scada_value\":2.5}"
        );
        TestInput input = newInput("3", "db1", "SIXDEVICE");
        input.setQuery(
            "SELECT Scada_name, Scada_value FROM \"SIXDEVICE\" WHERE time >= now() - interval '5 minutes'"
        );

        input.execute(startFlowFile());

        assertEquals(1, input.output.size());
        TableMeta meta = (TableMeta) input.output.get(0).getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        assertNotNull(meta);
        assertEquals(
            List.of("Scada_name", "Scada_value"),
            meta.columns().stream().map(c -> c.getName()).toList()
        );
        assertEquals("STRING", meta.columns().get(0).getType());
        assertEquals("DOUBLE", meta.columns().get(1).getType());
    }

    @Test
    void v3CustomQueryAlignsMetadataWithQueryProjection() {
        v3DataResponse = rowsJson(
            "{\"Scada_name\":\"pump-1\",\"Scada_value\":1.5}"
        );
        TestInput input = newInput("3", "db1", "SIXDEVICE");
        input.setQuery("SELECT Scada_name, Scada_value FROM \"SIXDEVICE\"");

        input.execute(startFlowFile());

        TableMeta meta = (TableMeta) input.output.get(0).getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        assertNotNull(meta);
        assertEquals(
            List.of("Scada_name", "Scada_value"),
            meta.columns().stream().map(c -> c.getName()).toList()
        );
    }

    private TestInput newInput(String version, String schema, String measurement) {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("INFLUXDB");
        info.setUrl("http://127.0.0.1:" + port);
        info.setDbschema(schema);
        info.setVersion(version + ".x");
        Map<String, String> extra = new HashMap<>();
        if ("2".equals(version)) {
            extra.put("influx.org", "myorg");
        }
        if ("2".equals(version) || "3".equals(version)) {
            extra.put("influx.token", "tok");
        }
        info.setExtraParams(extra);

        TestInput input = new TestInput();
        input.setId("influx");
        input.setName("InfluxDBInput");
        input.setDatasource(info);
        input.setMeasurement(measurement);
        input.setContext(new ExecutionContext());
        input.setTaskLogger(taskLogger);
        return input;
    }

    private String v3Query() {
        return JSONObject.parseObject(lastV3DataBody).getString("q");
    }

    private static FlowFile startFlowFile() {
        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute("_start", true);
        return flowFile;
    }

    private static String rowsJson(String rows) {
        return "[" + rows + "]";
    }

    private static String fluxDataResponse(String csv) {
        return csv;
    }

    private static String fluxSchemaResponse(String body) {
        if (body.contains("measurementTagKeys")) {
            return "#group,false,false\n#datatype,string,string\n#default,_result,\n,result,_value\n,,host\n";
        }
        return "#group,false,false\n#datatype,string,string\n#default,_result,\n,result,_value\n,,usage\n";
    }

    private static String param(String query, String key) {
        if (query == null) {
            return null;
        }
        for (String part : query.split("&")) {
            int idx = part.indexOf('=');
            if (idx > 0 && key.equals(part.substring(0, idx))) {
                return URLDecoder.decode(part.substring(idx + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static class TestInput extends InfluxDBInput {

        private final List<FlowFile> output = new ArrayList<>();

        @Override
        public void writeRecords(FlowFile flowFile) {
            output.add(flowFile);
        }
    }
}
