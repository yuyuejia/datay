package com.data.datasource.provider;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DorisStreamLoadWriter} 的 HTTP 行为测试。
 *
 * <p>用本地 HTTP 服务模拟 Doris FE，覆盖 StreamJdbcOutput 复用 Stream Load 后必须支持的
 * INSERT / UPDATE / DELETE（含主键变更）语义。</p>
 */
class DorisStreamLoadWriterTest {

    private HttpServer server;
    private DatasourceInfo datasource;
    private TableMeta table;
    private final List<CapturedRequest> requests = new ArrayList<>();
    private volatile String responseBody;

    @BeforeEach
    void setUp() throws Exception {
        responseBody =
            "{\"Status\":\"Success\",\"Message\":\"OK\",\"NumberTotalRows\":1," +
            "\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}";
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/db/t_order/_stream_load", exchange -> {
            Headers headers = exchange.getRequestHeaders();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            synchronized (requests) {
                requests.add(new CapturedRequest(headers, body));
            }
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();

        datasource = new DatasourceInfo();
        datasource.setType("doris");
        datasource.setUrl("jdbc:mysql://127.0.0.1:" + (server.getAddress().getPort() + 1000) + "/db");
        datasource.setUsername("root");
        datasource.setPassword("");
        datasource.setDbschema("db");
        Map<String, String> extraParams = new HashMap<>();
        extraParams.put("fe_endpoint", "http://127.0.0.1:" + server.getAddress().getPort());
        datasource.setExtraParams(extraParams);

        table = new TableMeta();
        table.setSchema("db");
        table.setTable("t_order");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        table.addColumn(id);
        table.addColumn(new ColumnMeta("name", "VARCHAR"));
        table.addColumn(new ColumnMeta("amount", "INT"));
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void insertAppendsAllMappedColumns() throws Exception {
        JSONArray rows = new JSONArray();
        rows.add(row(1L, "a", 10));

        String result = DorisStreamLoadWriter.INSTANCE.write(
            datasource, table, null, rows, "INSERT", null, null
        );

        assertEquals(1, requests.size());
        CapturedRequest request = requests.get(0);
        assertNull(request.headers.getFirst("merge_type"), "INSERT 不应设置 merge_type");
        assertEquals("json", request.headers.getFirst("format"));
        assertEquals("true", request.headers.getFirst("read_json_by_line"));
        assertEquals("0", request.headers.getFirst("max_filter_ratio"));
        assertTrue(request.body.contains("\"id\":1"), request.body);
        assertTrue(request.body.contains("\"name\":\"a\""), request.body);
        assertTrue(request.body.contains("\"amount\":10"), request.body);
        assertTrue(result.contains("模式=INSERT"), result);
    }

    @Test
    void largeBatchDoesNotUseGzipBecauseDorisJsonStreamLoadDoesNotSupportIt() throws Exception {
        JSONArray rows = new JSONArray();
        String payload = "x".repeat(100);
        for (int i = 1; i <= 800; i++) {
            JSONObject row = new JSONObject();
            row.put("id", i);
            row.put("name", payload + i);
            rows.add(row);
        }

        DorisStreamLoadWriter.INSTANCE.write(datasource, table, null, rows, "INSERT", null, null);

        CapturedRequest request = requests.get(0);
        assertNull(request.headers.getFirst("Content-Encoding"));
        assertTrue(request.body.contains("\"id\":800"));
    }

    @Test
    void textTargetDecodesByteArrayAsUtf8InsteadOfJsonArray() throws Exception {
        JSONArray rows = new JSONArray();
        JSONObject record = new JSONObject();
        record.put("id", 1L);
        record.put("name", "中文".getBytes(StandardCharsets.UTF_8));
        record.put("amount", 10);
        rows.add(record);

        DorisStreamLoadWriter.INSTANCE.write(datasource, table, null, rows, "INSERT", null, null);

        assertEquals(1, requests.size());
        String body = requests.get(0).body;
        assertTrue(body.contains("\"name\":\"中文\""), body);
        assertFalse(body.contains("[\"228\""), "byte[] 不应被 fastjson2 序列化成数字数组: " + body);
        assertFalse(body.contains("\"228\""), "byte[] 不应被 fastjson2 序列化成数字数组: " + body);
    }

    @Test
    void updateUpsertsWithoutDeleteHeaderWhenPrimaryKeyUnchanged() throws Exception {
        JSONArray rows = new JSONArray();
        JSONObject record = row(1L, "updated", 20);
        record.put("__before", row(1L, "old", 10));
        rows.add(record);

        DorisStreamLoadWriter.INSTANCE.write(datasource, table, null, rows, "UPDATE", null, null);

        assertEquals(1, requests.size());
        CapturedRequest request = requests.get(0);
        assertNull(request.headers.getFirst("merge_type"), "主键未变化的 UPDATE 直接 UPSERT");
        assertTrue(request.body.contains("\"name\":\"updated\""), request.body);
        assertFalse(request.body.contains("__before"), "内部字段不能进入 Stream Load 请求体");
    }

    @Test
    void updateWithPrimaryKeyChangeDeletesOldKeyBeforeInsert() throws Exception {
        JSONArray rows = new JSONArray();
        JSONObject record = row(2L, "moved", 20);
        record.put("__before", row(1L, "old", 10));
        rows.add(record);

        DorisStreamLoadWriter.INSTANCE.write(datasource, table, null, rows, "UPDATE", null, null);

        assertEquals(2, requests.size(), "主键变化应拆成删除旧 key + 写入新行两次请求");
        CapturedRequest delete = requests.get(0);
        assertEquals("DELETE", delete.headers.getFirst("merge_type"));
        assertTrue(delete.body.contains("\"id\":1"), delete.body);
        assertFalse(delete.body.contains("\"name\""), "删除只提交主键列: " + delete.body);

        CapturedRequest insert = requests.get(1);
        assertNull(insert.headers.getFirst("merge_type"));
        assertTrue(insert.body.contains("\"id\":2"), insert.body);
        assertTrue(insert.body.contains("\"name\":\"moved\""), insert.body);
    }

    @Test
    void deleteSendsPrimaryKeyColumnsWithDeleteMergeType() throws Exception {
        JSONArray rows = new JSONArray();
        rows.add(row(7L, "to-delete", 1));

        String result = DorisStreamLoadWriter.INSTANCE.write(
            datasource, table, null, rows, "DELETE", null, null
        );

        assertEquals(1, requests.size());
        CapturedRequest request = requests.get(0);
        assertEquals("DELETE", request.headers.getFirst("merge_type"));
        assertTrue(request.body.contains("\"id\":7"), request.body);
        assertFalse(request.body.contains("\"name\""), "删除只提交主键列: " + request.body);
        assertTrue(result.contains("模式=DELETE"), result);
    }

    @Test
    void columnMappingIsRespected() throws Exception {
        JSONArray rows = new JSONArray();
        JSONObject record = new JSONObject();
        record.put("order_id", 3L);
        record.put("order_name", "mapped");
        rows.add(record);

        Map<String, String> mapping = new HashMap<>();
        mapping.put("id", "order_id");
        mapping.put("name", "order_name");
        mapping.put("amount", "order_amount");

        DorisStreamLoadWriter.INSTANCE.write(datasource, table, null, rows, "INSERT", mapping, null);

        CapturedRequest request = requests.get(0);
        assertTrue(request.body.contains("\"id\":3"), request.body);
        assertTrue(request.body.contains("\"name\":\"mapped\""), request.body);
    }

    @Test
    void urlHostAndPortOverrideStaleStandaloneFields() throws Exception {
        datasource.setExtraParams(null);
        datasource.setHostname("stale-host.invalid");
        datasource.setPort("9999");

        JSONArray rows = new JSONArray();
        rows.add(row(1L, "a", 1));

        DorisStreamLoadWriter.INSTANCE.write(datasource, table, null, rows, "INSERT", null, null);

        assertEquals(1, requests.size(), "应使用 URL 中的 host/port 推导 FE 地址，而不是残留的独立字段");
    }

    @Test
    void fallsBackToDerivedFeEndpointWhenNotConfigured() throws Exception {
        datasource.setExtraParams(null);

        JSONArray rows = new JSONArray();
        rows.add(row(1L, "a", 1));

        DorisStreamLoadWriter.INSTANCE.write(datasource, table, null, rows, "INSERT", null, null);

        assertEquals(1, requests.size(), "应从 JDBC 端口 - 1000 推导出 FE HTTP 端口");
    }

    @Test
    void failStatusThrowsEvenWithHttp200() {
        responseBody =
            "{\"Status\":\"Fail\",\"Message\":\"too many filtered rows\"," +
            "\"NumberTotalRows\":1,\"NumberLoadedRows\":0,\"NumberFilteredRows\":1}";
        JSONArray rows = new JSONArray();
        rows.add(row(1L, "a", 1));

        IOException error = assertThrows(
            IOException.class,
            () -> DorisStreamLoadWriter.INSTANCE.write(datasource, table, null, rows, "INSERT", null, null)
        );
        assertTrue(error.getMessage().contains("Status=Fail"));
    }

    @Test
    void duplicateKeyTableDoesNotSupportUpdateOrDelete() {
        TableMeta duplicate = new TableMeta();
        duplicate.setSchema("db");
        duplicate.setTable("t_dup");
        duplicate.addColumn(new ColumnMeta("id", "BIGINT"));

        assertTrue(DorisStreamLoadWriter.INSTANCE.supports(duplicate, "INSERT"));
        assertFalse(DorisStreamLoadWriter.INSTANCE.supports(duplicate, "UPDATE"));
        assertFalse(DorisStreamLoadWriter.INSTANCE.supports(duplicate, "DELETE"));
    }

    @Test
    void dorisProviderRoutesInsertUpdateDeleteToStreamLoad() {
        DorisDataSourceProvider provider = new DorisDataSourceProvider();
        assertTrue(provider.supportsTableWrite(datasource, table, "INSERT"));
        assertTrue(provider.supportsTableWrite(datasource, table, "APPEND"));
        assertTrue(provider.supportsTableWrite(datasource, table, "UPDATE"));
        assertTrue(provider.supportsTableWrite(datasource, table, "DELETE"));

        TableMeta duplicate = new TableMeta();
        duplicate.setSchema("db");
        duplicate.setTable("t_dup");
        duplicate.addColumn(new ColumnMeta("id", "BIGINT"));
        assertTrue(provider.supportsTableWrite(datasource, duplicate, "INSERT"));
        assertFalse(provider.supportsTableWrite(datasource, duplicate, "UPDATE"));
        assertFalse(provider.supportsTableWrite(datasource, duplicate, "DELETE"));
    }

    @Test
    void dorisProviderWriteTableSendsStreamLoadRequest() throws Exception {
        DorisDataSourceProvider provider = new DorisDataSourceProvider();
        JSONArray rows = new JSONArray();
        rows.add(row(9L, "provider", 90));

        String result = provider.writeTable(datasource, null, table, rows, "INSERT", null);

        assertEquals(1, requests.size());
        assertTrue(requests.get(0).body.contains("\"id\":9"), requests.get(0).body);
        assertTrue(result.contains("模式=INSERT"), result);
    }

    @Test
    void dorisProviderTranslatesStreamLoadFailureToSqlException() {
        responseBody = "{\"Status\":\"Fail\",\"Message\":\"bad data\"}";
        DorisDataSourceProvider provider = new DorisDataSourceProvider();
        JSONArray rows = new JSONArray();
        rows.add(row(1L, "a", 1));

        java.sql.SQLException error = assertThrows(
            java.sql.SQLException.class,
            () -> provider.writeTable(datasource, null, table, rows, "INSERT", null)
        );
        assertTrue(error.getMessage().contains("Doris Stream Load 写入失败"));
    }

    private JSONObject row(long id, String name, int amount) {
        JSONObject row = new JSONObject();
        row.put("id", id);
        row.put("name", name);
        row.put("amount", amount);
        return row;
    }

    private static final class CapturedRequest {

        private final Headers headers;
        private final String body;

        private CapturedRequest(Headers headers, String body) {
            this.headers = headers;
            this.body = body;
        }
    }
}
