package com.data.datasource.provider;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.StarRocksConverter;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import java.sql.SQLException;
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
 * {@link StarRocksStreamLoadWriter} 的 HTTP 行为测试。
 *
 * <p>用本地 HTTP 服务模拟 StarRocks FE，验证 INSERT / UPDATE / DELETE 的协议差异：
 * 删除必须使用 {@code columns:key,__op='delete'}，不能发送 Doris 的 {@code merge_type}。</p>
 */
class StarRocksStreamLoadWriterTest {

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
            byte[] rawBody = exchange.getRequestBody().readAllBytes();
            String body;
            if ("gzip".equalsIgnoreCase(headers.getFirst("Content-Encoding"))) {
                try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(rawBody))) {
                    body = new String(gzip.readAllBytes(), StandardCharsets.UTF_8);
                }
            } else {
                body = new String(rawBody, StandardCharsets.UTF_8);
            }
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
        datasource.setType("starrocks");
        datasource.setUrl("jdbc:mysql://127.0.0.1:" + (server.getAddress().getPort() + 1000) + "/db");
        datasource.setUsername("root");
        datasource.setPassword("");
        datasource.setDbschema("db");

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
    void insertSendsJsonLinesWithoutDeleteHeaders() throws Exception {
        JSONArray rows = new JSONArray();
        rows.add(row(1L, "a", 10));

        String result = StarRocksStreamLoadWriter.INSTANCE.write(
            datasource, table, null, rows, "INSERT", null, null
        );

        assertEquals(1, requests.size());
        CapturedRequest request = requests.get(0);
        assertEquals("json", request.headers.getFirst("format"));
        assertEquals("true", request.headers.getFirst("read_json_by_line"));
        assertEquals("0", request.headers.getFirst("max_filter_ratio"));
        assertEquals("100-continue", request.headers.getFirst("Expect"));
        assertNull(request.headers.getFirst("merge_type"));
        assertNull(request.headers.getFirst("columns"));
        assertNull(request.headers.getFirst("Content-Encoding"));
        assertTrue(request.body.contains("\"id\":1"), request.body);
        assertTrue(request.body.contains("\"name\":\"a\""), request.body);
        assertTrue(result.contains("StarRocks StreamLoad"), result);
        assertTrue(result.contains("模式=INSERT"), result);
    }

    @Test
    void deleteUsesColumnsOpHeaderInsteadOfMergeType() throws Exception {
        JSONArray rows = new JSONArray();
        rows.add(row(7L, "to-delete", 1));

        String result = StarRocksStreamLoadWriter.INSTANCE.write(
            datasource, table, null, rows, "DELETE", null, null
        );

        assertEquals(1, requests.size());
        CapturedRequest request = requests.get(0);
        assertNull(request.headers.getFirst("merge_type"), "StarRocks 删除不使用 Doris 的 merge_type");
        assertEquals("`id`,__op='delete'", request.headers.getFirst("columns"));
        assertTrue(request.body.contains("\"id\":7"), request.body);
        assertFalse(request.body.contains("\"name\""), "删除只提交主键列: " + request.body);
        assertTrue(result.contains("模式=DELETE"), result);
    }

    @Test
    void updateWithPrimaryKeyChangeDeletesOldKeyThenUpserts() throws Exception {
        JSONArray rows = new JSONArray();
        JSONObject record = row(2L, "moved", 20);
        record.put("__before", row(1L, "old", 10));
        rows.add(record);

        String result = StarRocksStreamLoadWriter.INSTANCE.write(
            datasource, table, null, rows, "UPDATE", null, null
        );

        assertEquals(2, requests.size(), "主键变化应拆成删除旧 key + 写入新行两次请求");
        CapturedRequest delete = requests.get(0);
        assertNull(delete.headers.getFirst("merge_type"));
        assertEquals("`id`,__op='delete'", delete.headers.getFirst("columns"));
        assertTrue(delete.body.contains("\"id\":1"), delete.body);
        assertFalse(delete.body.contains("\"name\""), delete.body);

        CapturedRequest insert = requests.get(1);
        assertNull(insert.headers.getFirst("columns"));
        assertTrue(insert.body.contains("\"id\":2"), insert.body);
        assertTrue(insert.body.contains("\"name\":\"moved\""), insert.body);
        assertTrue(result.contains("请求=2"), result);
    }

    @Test
    void uniqueKeyModelDoesNotUseStreamLoadForUpdateOrDelete() {
        TableMeta unique = new TableMeta();
        unique.setSchema("db");
        unique.setTable("t_unique");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        unique.addColumn(id);
        unique.putOption(StarRocksConverter.OPTION_TABLE_MODEL, "UNIQUE");

        assertTrue(StarRocksStreamLoadWriter.INSTANCE.supports(unique, "INSERT"));
        assertFalse(StarRocksStreamLoadWriter.INSTANCE.supports(unique, "UPDATE"));
        assertFalse(StarRocksStreamLoadWriter.INSTANCE.supports(unique, "DELETE"));
    }

    @Test
    void binaryColumnsFallBackToJdbc() {
        TableMeta binary = new TableMeta();
        binary.setSchema("db");
        binary.setTable("t_binary");
        binary.addColumn(new ColumnMeta("id", "BIGINT"));
        binary.addColumn(new ColumnMeta("payload", "VARBINARY"));

        assertFalse(StarRocksStreamLoadWriter.INSTANCE.supports(binary, "INSERT"));
    }

    @Test
    void providerRoutesToStreamLoadAndTranslatesFailure() {
        StarRocksDataSourceProvider provider = new StarRocksDataSourceProvider();
        assertTrue(provider.supportsTableWrite(datasource, table, "INSERT"));
        assertTrue(provider.supportsTableWrite(datasource, table, "UPDATE"));
        assertTrue(provider.supportsTableWrite(datasource, table, "DELETE"));

        responseBody = "{\"Status\":\"Fail\",\"Message\":\"bad data\"}";
        JSONArray rows = new JSONArray();
        rows.add(row(1L, "a", 1));
        SQLException error = assertThrows(
            SQLException.class,
            () -> provider.writeTable(datasource, null, table, rows, "INSERT", null)
        );
        assertTrue(error.getMessage().contains("StarRocks Stream Load 写入失败"), error.getMessage());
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

        StarRocksStreamLoadWriter.INSTANCE.write(datasource, table, null, rows, "INSERT", mapping, null);

        CapturedRequest request = requests.get(0);
        assertTrue(request.body.contains("\"id\":3"), request.body);
        assertTrue(request.body.contains("\"name\":\"mapped\""), request.body);
    }

    @Test
    void largeBatchIsGzipCompressed() throws Exception {
        JSONArray rows = new JSONArray();
        String payload = "large-payload-".repeat(8);
        for (int i = 1; i <= 600; i++) {
            rows.add(row(i, payload + i, i));
        }

        StarRocksStreamLoadWriter.INSTANCE.write(datasource, table, null, rows, "INSERT", null, null);

        assertEquals(1, requests.size());
        CapturedRequest request = requests.get(0);
        assertEquals("gzip", request.headers.getFirst("Content-Encoding"));
        assertTrue(request.body.contains("\"id\":600"), "服务端解压后应包含完整数据");
        assertEquals(600, request.body.lines().count());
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
