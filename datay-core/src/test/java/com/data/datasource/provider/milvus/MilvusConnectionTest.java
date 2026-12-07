package com.data.datasource.provider.milvus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.data.datasource.QueryResult;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MilvusConnectionTest {

    private HttpServer server;
    private int port;

    private final Map<String, String> requestBodies = new LinkedHashMap<>();
    private final java.util.Set<String> deletedCollections = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile String lastPath;
    private volatile String lastBody;
    private volatile String lastAuthorization;
    private volatile boolean truncateUnsupported;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        port = server.getAddress().getPort();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastPath = path;
            lastBody = body;
            lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
            requestBodies.put(path, body);
            String response = responseFor(path, body);
            if (response == null) {
                respond(exchange, 404, "404 page not found");
            } else {
                respond(exchange, 200, response);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void listsDatabasesAsSchemas() throws Exception {
        assertEquals(List.of("default", "analytics"), connection().getSchemas());
        assertEquals("/v2/vectordb/databases/list", lastPath);
    }

    @Test
    void listsCollectionsAsTablesWithSearchAndLimit() throws Exception {
        List<TableMeta> tables = connection().getTables("analytics", 1, "do");
        assertEquals(1, tables.size());
        assertEquals("docs", tables.get(0).getTable());
        assertEquals("analytics", tables.get(0).getSchema());
        assertEquals(MilvusDataSourceProvider.TYPE, tables.get(0).getDbType());
        assertEquals("analytics", JSONUtil.parseObj(requestBodies.get("/v2/vectordb/collections/list")).getStr("dbName"));
    }

    @Test
    void describesCollectionFieldsIndexesAndStats() throws Exception {
        TableMeta table = connection().getTableMeta("default", "docs");
        assertEquals("docs", table.getTable());
        assertEquals("default", table.getSchema());
        assertEquals(4, table.columns().size());

        ColumnMeta id = column(table, "id");
        assertTrue(id.isPrimaryKey());
        assertEquals("BIGINT", id.getType());
        ColumnMeta title = column(table, "title");
        assertEquals("VARCHAR", title.getType());
        assertEquals(128, title.getLength());
        ColumnMeta embedding = column(table, "embedding");
        assertEquals("FLOAT_VECTOR", embedding.getType());
        assertEquals(4, embedding.getLength());
        assertTrue(embedding.getComment().contains("FloatVector"));

        assertEquals(1, table.getIndexes().size());
        assertEquals("embedding", table.getIndexes().get(0).getColumns().get(0));
        assertTrue(table.getIndexes().get(0).getType().contains("COSINE"));
        assertEquals("false", table.getOptions().get("milvus.autoId"));
        assertEquals("id", table.getOptions().get("milvus.primaryKey"));
        assertEquals("42", table.getOptions().get("milvus.rowCount"));
    }

    @Test
    void scalarQueryUsesJsonEnvelopeAndNormalizesRows() throws Exception {
        QueryResult result = connection()
            .executeQuery(
                "{\"database\":\"analytics\",\"collection\":\"docs\",\"filter\":\"id > 1\",\"outputFields\":[\"id\",\"title\"],\"limit\":5}",
                null,
                100
            );

        JSONObject body = JSONUtil.parseObj(requestBodies.get("/v2/vectordb/entities/query"));
        assertEquals("analytics", body.getStr("dbName"));
        assertEquals("docs", body.getStr("collectionName"));
        assertEquals("id > 1", body.getStr("filter"));
        assertEquals(5, body.getInt("limit"));
        assertEquals(List.of("id", "title"), body.getJSONArray("outputFields").toList(String.class));

        assertEquals(List.of("id", "title", "meta"), result.getColumns());
        assertEquals(2, result.getRows().size());
        assertEquals("hello", result.getRows().get(0).get("title"));
        assertTrue(result.getRows().get(0).get("meta") instanceof Map);
    }

    @Test
    void searchFlattensGroupedHitsAndAddsQueryIndex() throws Exception {
        QueryResult result = connection()
            .executeQuery(
                "{\"database\":\"default\",\"collection\":\"docs\",\"search\":{\"vectors\":[[0.1,0.2,0.3,0.4],[0.5,0.6,0.7,0.8]],\"annsField\":\"embedding\",\"limit\":2,\"outputFields\":[\"title\"]}}",
                null,
                10
            );

        JSONObject body = JSONUtil.parseObj(requestBodies.get("/v2/vectordb/entities/search"));
        assertEquals("default", body.getStr("dbName"));
        assertEquals("docs", body.getStr("collectionName"));
        assertEquals("embedding", body.getStr("annsField"));
        assertEquals(2, body.getJSONArray("data").size());
        assertEquals(2, body.getInt("limit"));

        assertEquals(List.of("queryIndex", "id", "distance", "title"), result.getColumns());
        assertEquals(2, result.getRows().size());
        assertEquals(0, result.getRows().get(0).get("queryIndex"));
        assertEquals("doc-1", result.getRows().get(0).get("id"));
        assertEquals(0.91, ((Number) result.getRows().get(0).get("distance")).doubleValue(), 0.0001);
        assertEquals("first", result.getRows().get(0).get("title"));
    }

    @Test
    void insertOmitsAutoIdPrimaryKeyAndUnknownFields() throws Exception {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 100L);
        row.put("title", "hello");
        row.put("embedding", "[0.1,0.2,0.3,0.4]");
        row.put("unknown", "ignored");

        int written = connection().insertEntities("default", "docs_auto", List.of(row), "INSERT");
        assertEquals(1, written);

        JSONObject body = JSONUtil.parseObj(requestBodies.get("/v2/vectordb/entities/insert"));
        JSONObject entity = body.getJSONArray("data").getJSONObject(0);
        assertFalse(entity.containsKey("id"));
        assertFalse(entity.containsKey("unknown"));
        assertEquals("hello", entity.getStr("title"));
        assertEquals(4, entity.getJSONArray("embedding").size());
    }

    @Test
    void upsertCoercesStringScalarsAndJsonFields() throws Exception {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", "100");
        row.put("title", 123);
        row.put("meta", "{\"lang\":\"zh\"}");

        int written = connection().insertEntities("default", "docs", List.of(row), "UPSERT");
        assertEquals(1, written);

        JSONObject body = JSONUtil.parseObj(requestBodies.get("/v2/vectordb/entities/upsert"));
        JSONObject entity = body.getJSONArray("data").getJSONObject(0);
        assertEquals(100L, entity.getLong("id"));
        assertEquals("123", entity.getStr("title"));
        assertEquals("zh", entity.getJSONObject("meta").getStr("lang"));
    }

    @Test
    void upsertIsRejectedForAutoIdCollection() {
        assertThrows(
            IllegalArgumentException.class,
            () -> connection().insertEntities("default", "docs_auto", List.of(Map.of("title", "hello")), "UPSERT")
        );
    }

    @Test
    void truncateSendsDatabaseAndCollection() throws Exception {
        connection().truncateCollection("analytics", "docs");
        JSONObject body = JSONUtil.parseObj(requestBodies.get("/v2/vectordb/collections/truncate"));
        assertEquals("analytics", body.getStr("dbName"));
        assertEquals("docs", body.getStr("collectionName"));
    }

    @Test
    void ensuresCollectionCreatesSchemaIndexAndLoads() throws Exception {
        MilvusCollectionSpec spec = new MilvusCollectionSpec();
        spec.setPrimaryKeyField("chunk_id");
        spec.setPrimaryKeyType("VARCHAR");
        spec.setVectorField("embedding");
        spec.setDimension(4);
        spec.setMetricType("COSINE");
        spec.setIndexType("AUTOINDEX");
        spec.setScalarFields(
            Map.of(
                "doc_id", "VarChar",
                "chunk_index", "Int64",
                "score", "Double",
                "meta", "JSON"
            )
        );

        connection().ensureCollection("default", "new_docs", spec);

        JSONObject body = JSONUtil.parseObj(requestBodies.get("/v2/vectordb/collections/create"));
        assertEquals("new_docs", body.getStr("collectionName"));
        JSONObject schema = body.getJSONObject("schema");
        assertFalse(schema.getBool("autoId"));
        assertTrue(schema.getBool("enableDynamicField"));
        Map<String, JSONObject> fields = new LinkedHashMap<>();
        JSONArray fieldArray = schema.getJSONArray("fields");
        for (int i = 0; i < fieldArray.size(); i++) {
            JSONObject field = fieldArray.getJSONObject(i);
            fields.put(field.getStr("fieldName"), field);
        }
        assertEquals("VarChar", fields.get("chunk_id").getStr("dataType"));
        assertTrue(fields.get("chunk_id").getBool("isPrimary"));
        assertEquals(4, fields.get("embedding").getJSONObject("elementTypeParams").getInt("dim"));
        assertEquals("VarChar", fields.get("doc_id").getStr("dataType"));
        assertEquals("Int64", fields.get("chunk_index").getStr("dataType"));
        assertEquals("Double", fields.get("score").getStr("dataType"));
        assertEquals("JSON", fields.get("meta").getStr("dataType"));

        JSONObject index = body.getJSONArray("indexParams").getJSONObject(0);
        assertEquals("embedding", index.getStr("fieldName"));
        assertEquals("COSINE", index.getStr("metricType"));
        assertEquals("AUTOINDEX", index.getStr("indexType"));
        assertNotNull(requestBodies.get("/v2/vectordb/collections/load"));
    }

    @Test
    void validatesVectorDimensionBeforeInsert() throws Exception {
        connection().validateVectorDimensions(
            "default",
            "docs",
            List.of(Map.of("embedding", List.of(0.1, 0.2, 0.3, 0.4))),
            "embedding"
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> connection().validateVectorDimensions(
                "default",
                "docs",
                List.of(Map.of("embedding", List.of(0.1, 0.2, 0.3))),
                "embedding"
            )
        );
    }

    @Test
    void truncateFallsBackToDeleteAllWhenEndpointMissing() throws Exception {
        truncateUnsupported = true;
        connection().truncateCollection("analytics", "docs");

        JSONObject body = JSONUtil.parseObj(requestBodies.get("/v2/vectordb/entities/delete"));
        assertEquals("analytics", body.getStr("dbName"));
        assertEquals("docs", body.getStr("collectionName"));
        assertEquals("id >= -9223372036854775807", body.getStr("filter"));
        assertNotNull(requestBodies.get("/v2/vectordb/entities/query"));
    }

    @Test
    void usesUsernamePasswordAsBearerToken() throws Exception {
        DatasourceInfo info = baseInfo();
        info.setUsername("root");
        info.setPassword("Milvus");
        new MilvusConnection(info).testConnection();
        assertEquals("Bearer root:Milvus", lastAuthorization);
    }

    @Test
    void surfacesMilvusErrorCode() {
        Exception error = assertThrows(
            Exception.class,
            () -> connection().executeQuery("{\"collection\":\"error\",\"limit\":1}", null, 10)
        );
        assertTrue(error.getMessage().contains("code=1100"));
        assertTrue(error.getMessage().contains("collection not loaded"));
    }

    @Test
    void testConnectionListsCollections() throws Exception {
        assertTrue(connection().testConnection());
        assertEquals("/v2/vectordb/collections/list", lastPath);
    }

    // ------------------------------------------------------------------ helpers

    private MilvusConnection connection() {
        return new MilvusConnection(baseInfo());
    }

    private DatasourceInfo baseInfo() {
        DatasourceInfo info = new DatasourceInfo();
        info.setType(MilvusDataSourceProvider.TYPE);
        info.setUrl("milvus://127.0.0.1:" + port);
        info.setDbschema("default");
        info.setExtraParams(Map.of("milvus.scheme", "http"));
        return info;
    }

    private static ColumnMeta column(TableMeta table, String name) {
        return table.columns().stream().filter(column -> name.equals(column.getName())).findFirst().orElseThrow();
    }

    private String responseFor(String path, String body) {
        if ("/v2/vectordb/databases/list".equals(path)) {
            return "{\"code\":0,\"data\":[\"default\",\"analytics\"]}";
        }
        if ("/v2/vectordb/collections/list".equals(path)) {
            return "{\"code\":0,\"data\":[\"docs\",\"logs\",\"other\"]}";
        }
        if ("/v2/vectordb/collections/has".equals(path)) {
            JSONObject request = JSONUtil.parseObj(body);
            boolean has = "docs".equals(request.getStr("collectionName"));
            return "{\"code\":0,\"data\":{\"has\":" + has + "}}";
        }
        if ("/v2/vectordb/collections/create".equals(path)) {
            return "{\"code\":0,\"data\":{}}";
        }
        if ("/v2/vectordb/collections/describe".equals(path)) {
            JSONObject request = JSONUtil.parseObj(body);
            String collection = request.getStr("collectionName");
            if ("error".equals(collection)) {
                return "{\"code\":1100,\"message\":\"collection not loaded\"}";
            }
            if ("docs_auto".equals(collection)) {
                return describeAutoIdResponse();
            }
            return describeResponse();
        }
        if ("/v2/vectordb/collections/get_stats".equals(path)) {
            return "{\"code\":0,\"data\":{\"rowCount\":42}}";
        }
        if ("/v2/vectordb/collections/get_load_state".equals(path)) {
            JSONObject request = JSONUtil.parseObj(body);
            String state = "new_docs".equals(request.getStr("collectionName")) ? "LoadStateNotExist" : "LoadStateLoaded";
            return "{\"code\":0,\"data\":{\"loadState\":\"" + state + "\"}}";
        }
        if ("/v2/vectordb/entities/query".equals(path)) {
            JSONObject request = JSONUtil.parseObj(body);
            if ("error".equals(request.getStr("collectionName"))) {
                return "{\"code\":1100,\"message\":\"collection not loaded\"}";
            }
            if (deletedCollections.contains(request.getStr("collectionName"))) {
                return "{\"code\":0,\"data\":[]}";
            }
            return "{\"code\":0,\"data\":[{\"id\":1,\"title\":\"hello\",\"meta\":{\"lang\":\"zh\"}},{\"id\":2,\"title\":\"world\",\"meta\":{\"lang\":\"en\"}}]}";
        }
        if ("/v2/vectordb/entities/delete".equals(path)) {
            JSONObject request = JSONUtil.parseObj(body);
            deletedCollections.add(request.getStr("collectionName"));
            return "{\"code\":0,\"data\":{\"deleteCount\":2}}";
        }
        if ("/v2/vectordb/entities/search".equals(path)) {
            return "{\"code\":0,\"data\":[[{\"id\":\"doc-1\",\"distance\":0.91,\"entity\":{\"title\":\"first\"}}],[{\"id\":\"doc-2\",\"distance\":0.83,\"entity\":{\"title\":\"second\"}}]],\"topks\":[1,1]}";
        }
        if ("/v2/vectordb/entities/insert".equals(path) || "/v2/vectordb/entities/upsert".equals(path)) {
            JSONArray data = JSONUtil.parseObj(body).getJSONArray("data");
            return "{\"code\":0,\"data\":{\"insertCount\":" + data.size() + "}}";
        }
        if ("/v2/vectordb/collections/truncate".equals(path)) {
            return truncateUnsupported ? null : "{\"code\":0,\"data\":{}}";
        }
        if ("/v2/vectordb/collections/load".equals(path) || "/v2/vectordb/collections/flush".equals(path)) {
            return "{\"code\":0,\"data\":{}}";
        }
        return "{\"code\":0,\"data\":{}}";
    }

    private static String describeResponse() {
        return """
            {
              "code": 0,
              "data": {
                "collectionName": "docs",
                "description": "documents",
                "autoId": false,
                "enableDynamicField": false,
                "consistencyLevel": "Bounded",
                "load": true,
                "fields": [
                  {"name":"id","type":"Int64","primaryKey":true,"nullable":false,"params":{}},
                  {"name":"title","type":"VarChar","primaryKey":false,"nullable":true,"params":{"max_length":128}},
                  {"name":"embedding","type":"FloatVector","primaryKey":false,"nullable":false,"params":{"dim":4}},
                  {"name":"meta","type":"JSON","primaryKey":false,"nullable":true,"params":{}}
                ],
                "indexes": [
                  {"fieldName":"embedding","indexName":"embedding_idx","indexType":"IVF_FLAT","metricType":"COSINE"}
                ]
              }
            }
            """;
    }

    private static String describeAutoIdResponse() {
        return """
            {
              "code": 0,
              "data": {
                "collectionName": "docs_auto",
                "autoId": true,
                "enableDynamicField": false,
                "fields": [
                  {"name":"id","type":"Int64","primaryKey":true,"nullable":false,"params":{}},
                  {"name":"title","type":"VarChar","primaryKey":false,"nullable":true,"params":{"max_length":128}},
                  {"name":"embedding","type":"FloatVector","primaryKey":false,"nullable":false,"params":{"dim":4}}
                ],
                "indexes": []
              }
            }
            """;
    }

    private static void respond(HttpExchange exchange, int status, String response) {
        try {
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}