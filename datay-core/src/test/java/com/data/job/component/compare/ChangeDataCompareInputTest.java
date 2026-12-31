package com.data.job.component.compare;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.Component;
import com.data.job.ComponentFactory;
import com.data.job.ComponentFieldDescriptor;
import com.data.job.component.ComponentTestBase;
import com.data.job.component.StreamJdbcOutput;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChangeDataCompareInputTest extends ComponentTestBase {

    @TempDir
    Path tempDir;

    @Test
    void shouldOutputInsertUpdateAndDeleteEvents() throws Exception {
        DatasourceInfo source = datasource("compare-source");
        DatasourceInfo target = datasource("compare-target");
        execute(
            source,
            "CREATE TABLE src (id INTEGER PRIMARY KEY, name VARCHAR, amount DECIMAL(10,2))",
            "INSERT INTO src VALUES (1, 'same', 10.00)",
            "INSERT INTO src VALUES (2, 'new-name', 20.50)",
            "INSERT INTO src VALUES (4, 'inserted', 40.00)",
            "INSERT INTO src VALUES (100, 'outside-source', 100.00)"
        );
        execute(
            target,
            "CREATE TABLE dst (id INTEGER PRIMARY KEY, name VARCHAR, amount DECIMAL(10,2))",
            "INSERT INTO dst VALUES (1, 'same', 10.00)",
            "INSERT INTO dst VALUES (2, 'old-name', 20.50)",
            "INSERT INTO dst VALUES (3, 'deleted', 30.00)",
            "INSERT INTO dst VALUES (100, 'outside-target', 100.00)"
        );

        CapturingCompare component = component(source, "src", target, "dst");
        component.setWhere("id < 100");
        component.execute(createStartFlowFile());

        Map<String, List<JSONObject>> events = eventsByType(component.written);
        List<JSONObject> inserts = events.getOrDefault("INSERT", List.of());
        List<JSONObject> updates = events.getOrDefault("UPDATE", List.of());
        List<JSONObject> deletes = events.getOrDefault("DELETE", List.of());

        assertEquals(1, inserts.size());
        assertEquals(4, inserts.get(0).getIntValue("id"));
        assertEquals("inserted", inserts.get(0).getString("name"));
        assertFalse(inserts.get(0).containsKey("__before"));

        assertEquals(1, updates.size());
        JSONObject updated = updates.get(0);
        assertEquals(2, updated.getIntValue("id"));
        assertEquals("new-name", updated.getString("name"));
        assertEquals(0, new BigDecimal("20.50").compareTo(updated.getBigDecimal("amount")));
        JSONObject before = updated.getJSONObject("__before");
        assertNotNull(before);
        assertEquals(2, before.getIntValue("id"));
        assertEquals("old-name", before.getString("name"));

        assertEquals(1, deletes.size());
        assertEquals(3, deletes.get(0).getIntValue("id"));
        assertEquals("deleted", deletes.get(0).getString("name"));

        List<Integer> allIds = new ArrayList<>();
        events.values().forEach(list -> list.forEach(row -> allIds.add(row.getIntValue("id"))));
        assertFalse(allIds.contains(100), "WHERE 条件范围外的记录不应输出");

        FlowFile insertFile = firstFile(component.written, "INSERT");
        assertEquals(FlowFile.DataFormat.JSON_ARRAY, insertFile.getDataFormat());
        assertEquals("main", insertFile.getAttribute(FlowFile.ATTRIBUTE_DATABASE));
        assertEquals("dst", insertFile.getAttribute(FlowFile.ATTRIBUTE_TABLE));
        assertNotNull(insertFile.getAttribute(FlowFile.ATTRIBUTE_TIMESTAMP));
        TableMeta outputMeta = (TableMeta) insertFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        assertNotNull(outputMeta);
        assertEquals("main", outputMeta.getSchema());
        assertEquals("dst", outputMeta.getTable());
        assertEquals(3, outputMeta.columns().size());
        assertTrue(findColumn(outputMeta, "id").isPrimaryKey(), "输出元数据应保留比对键主键标记");
        assertFalse(findColumn(outputMeta, "name").isPrimaryKey());
    }

    @Test
    void shouldSkipWhenBothScopesAreEmpty() throws Exception {
        DatasourceInfo source = datasource("skip-source");
        DatasourceInfo target = datasource("skip-target");
        execute(
            source,
            "CREATE TABLE src (id INTEGER PRIMARY KEY, name VARCHAR)",
            "INSERT INTO src VALUES (1, 'a')"
        );
        execute(
            target,
            "CREATE TABLE dst (id INTEGER PRIMARY KEY, name VARCHAR)",
            "INSERT INTO dst VALUES (1, 'b')"
        );

        CapturingCompare component = component(source, "src", target, "dst");
        component.setWhere("id > 100");
        component.execute(createStartFlowFile());

        assertTrue(component.written.isEmpty(), "同步范围记录数为 0 时应跳过比对");
    }

    @Test
    void shouldEmitDeletesWhenSourceScopeIsEmptyButTargetHasRows() throws Exception {
        DatasourceInfo source = datasource("delete-source");
        DatasourceInfo target = datasource("delete-target");
        execute(source, "CREATE TABLE src (id INTEGER PRIMARY KEY, name VARCHAR)");
        execute(
            target,
            "CREATE TABLE dst (id INTEGER PRIMARY KEY, name VARCHAR)",
            "INSERT INTO dst VALUES (1, 'a')",
            "INSERT INTO dst VALUES (2, 'b')"
        );

        CapturingCompare component = component(source, "src", target, "dst");
        component.setWhere("id < 100");
        component.execute(createStartFlowFile());

        Map<String, List<JSONObject>> events = eventsByType(component.written);
        assertEquals(2, events.getOrDefault("DELETE", List.of()).size());
        assertTrue(events.getOrDefault("INSERT", List.of()).isEmpty());
        assertTrue(events.getOrDefault("UPDATE", List.of()).isEmpty());
    }

    @Test
    void shouldTreatMissingTargetTableAsEmpty() throws Exception {
        DatasourceInfo source = datasource("missing-target-source");
        DatasourceInfo target = datasource("missing-target");
        execute(
            source,
            "CREATE TABLE src (id INTEGER PRIMARY KEY, name VARCHAR)",
            "INSERT INTO src VALUES (1, 'a')",
            "INSERT INTO src VALUES (2, 'b')",
            "INSERT INTO src VALUES (3, 'c')"
        );

        CapturingCompare component = component(source, "src", target, "not_exists");
        component.execute(createStartFlowFile());

        Map<String, List<JSONObject>> events = eventsByType(component.written);
        assertEquals(3, events.getOrDefault("INSERT", List.of()).size());
        FlowFile file = firstFile(component.written, "INSERT");
        assertEquals("not_exists", file.getAttribute(FlowFile.ATTRIBUTE_TABLE));
        TableMeta meta = (TableMeta) file.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        assertNotNull(meta);
        assertEquals("not_exists", meta.getTable());
    }

    @Test
    void shouldAppendEventMetaWhenEnabled() throws Exception {
        DatasourceInfo source = datasource("meta-source");
        DatasourceInfo target = datasource("meta-target");
        execute(
            source,
            "CREATE TABLE src (id INTEGER PRIMARY KEY, name VARCHAR)",
            "INSERT INTO src VALUES (1, 'new')"
        );
        execute(
            target,
            "CREATE TABLE dst (id INTEGER PRIMARY KEY, name VARCHAR)",
            "INSERT INTO dst VALUES (1, 'old')"
        );

        CapturingCompare component = component(source, "src", target, "dst");
        component.setIncludeEventMeta(true);
        component.execute(createStartFlowFile());

        FlowFile file = firstFile(component.written, "UPDATE");
        JSONObject row = file.getJsonArray().getJSONObject(0);
        assertEquals("UPDATE", row.getString("_event_type"));
        assertNotNull(row.getLong("_timestamp"));
        assertEquals("old", row.getJSONObject("__before").getString("name"));
        assertFalse(row.getJSONObject("__before").containsKey("_event_type"));
        TableMeta meta = (TableMeta) file.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        assertNotNull(findColumn(meta, "_event_type"));
        assertNotNull(findColumn(meta, "_timestamp"));
    }

    @Test
    void shouldUseConfiguredKeyColumnsWhenTableHasNoPrimaryKey() throws Exception {
        DatasourceInfo source = datasource("key-source");
        DatasourceInfo target = datasource("key-target");
        execute(
            source,
            "CREATE TABLE src (id INTEGER, name VARCHAR)",
            "INSERT INTO src VALUES (1, 'same')",
            "INSERT INTO src VALUES (2, 'new')"
        );
        execute(
            target,
            "CREATE TABLE dst (id INTEGER, name VARCHAR)",
            "INSERT INTO dst VALUES (1, 'same')",
            "INSERT INTO dst VALUES (2, 'old')"
        );

        CapturingCompare component = component(source, "src", target, "dst");
        component.setKeyColumns("id");
        component.execute(createStartFlowFile());

        Map<String, List<JSONObject>> events = eventsByType(component.written);
        assertEquals(1, events.getOrDefault("UPDATE", List.of()).size());
        assertEquals(2, events.get("UPDATE").get(0).getIntValue("id"));
        assertTrue(events.getOrDefault("INSERT", List.of()).isEmpty());
        assertTrue(events.getOrDefault("DELETE", List.of()).isEmpty());
    }

    @Test
    void outputShouldBeConsumableByStreamJdbcOutput() throws Exception {
        DatasourceInfo source = datasource("sync-source");
        DatasourceInfo target = datasource("sync-target");
        execute(
            source,
            "CREATE TABLE src (id INTEGER PRIMARY KEY, name VARCHAR)",
            "INSERT INTO src VALUES (1, 'same')",
            "INSERT INTO src VALUES (2, 'new')",
            "INSERT INTO src VALUES (4, 'inserted')"
        );
        execute(
            target,
            "CREATE TABLE dst (id INTEGER PRIMARY KEY, name VARCHAR)",
            "INSERT INTO dst VALUES (1, 'same')",
            "INSERT INTO dst VALUES (2, 'old')",
            "INSERT INTO dst VALUES (3, 'deleted')"
        );

        ChangeDataCompareInput compare = new ChangeDataCompareInput();
        initComponent(compare, "compare1", "ChangeDataCompareInput");
        compare.setSourceId(source);
        compare.setSourceTable("src");
        compare.setTargetId(target);
        compare.setTargetTable("dst");
        LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
        context.getConnections().put("compare1_sink", queue);
        compare.getOutput().add(new com.data.job.Connection("compare1", "sink", 0));
        compare.execute(createStartFlowFile());

        StreamJdbcOutput sink = new StreamJdbcOutput();
        initComponent(sink, "sink", "StreamJdbcOutput");
        sink.setDatasource(target);
        sink.setSchema("main");
        sink.setModel("auto");
        Object item;
        while ((item = queue.poll()) != null) {
            sink.execute((FlowFile) item);
        }

        try (
            Connection connection = DBUtils.getConnection(target);
            Statement statement = connection.createStatement()
        ) {
            try (java.sql.ResultSet resultSet = statement.executeQuery("SELECT id, name FROM dst ORDER BY id")) {
                Map<Integer, String> actual = new LinkedHashMap<>();
                while (resultSet.next()) {
                    actual.put(resultSet.getInt("id"), resultSet.getString("name"));
                }
                assertEquals(Map.of(1, "same", 2, "new", 4, "inserted"), actual);
            }
        }
    }

    @Test
    void shouldCompareAcrossNumericTypesInDuckDbMode() throws Exception {
        DatasourceInfo source = datasource("type-source");
        DatasourceInfo target = datasource("type-target");
        execute(
            source,
            "CREATE TABLE src (id INTEGER PRIMARY KEY, amount INTEGER)",
            "INSERT INTO src VALUES (1, 10)",
            "INSERT INTO src VALUES (2, 20)",
            "INSERT INTO src VALUES (4, 40)"
        );
        execute(
            target,
            "CREATE TABLE dst (id BIGINT PRIMARY KEY, amount DECIMAL(10,2))",
            "INSERT INTO dst VALUES (1, 10.00)",
            "INSERT INTO dst VALUES (2, 20.00)",
            "INSERT INTO dst VALUES (3, 30.00)"
        );

        CapturingCompare component = component(source, "src", target, "dst");
        component.execute(createStartFlowFile());

        Map<String, List<JSONObject>> events = eventsByType(component.written);
        assertEquals(1, events.getOrDefault("INSERT", List.of()).size());
        assertEquals(4, events.get("INSERT").get(0).getIntValue("id"));
        assertEquals(1, events.getOrDefault("DELETE", List.of()).size());
        assertEquals(3, events.get("DELETE").get(0).getIntValue("id"));
        assertTrue(events.getOrDefault("UPDATE", List.of()).isEmpty(), "1 与 10.00 等数值应视为相等");
    }

    @Test
    void shouldFlushOutputByBatchSize() throws Exception {
        DatasourceInfo source = datasource("batch-source");
        DatasourceInfo target = datasource("batch-target");
        execute(
            source,
            "CREATE TABLE src (id INTEGER PRIMARY KEY, name VARCHAR)",
            "INSERT INTO src VALUES (1, 'a')",
            "INSERT INTO src VALUES (2, 'b')",
            "INSERT INTO src VALUES (3, 'c')",
            "INSERT INTO src VALUES (4, 'd')",
            "INSERT INTO src VALUES (5, 'e')"
        );
        execute(target, "CREATE TABLE dst (id INTEGER PRIMARY KEY, name VARCHAR)");

        CapturingCompare component = component(source, "src", target, "dst");
        component.setBatchSize(2);
        component.execute(createStartFlowFile());

        List<Integer> insertFileSizes = new ArrayList<>();
        int insertedRows = 0;
        for (FlowFile flowFile : component.written) {
            if ("INSERT".equals(flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE))) {
                insertFileSizes.add(flowFile.getJsonArray().size());
                insertedRows += flowFile.getJsonArray().size();
            }
        }
        assertEquals(5, insertedRows);
        assertEquals(List.of(2, 2, 1), insertFileSizes);
    }

    @Test
    void shouldCompareAllBaseTablesWhenSourceTableIsEmpty() throws Exception {
        DatasourceInfo source = datasource("all-source");
        DatasourceInfo target = datasource("all-target");
        execute(
            source,
            "CREATE TABLE src_a (id INTEGER PRIMARY KEY, name VARCHAR)",
            "CREATE TABLE src_b (id INTEGER PRIMARY KEY, name VARCHAR)",
            "CREATE VIEW src_view AS SELECT * FROM src_a",
            "INSERT INTO src_a VALUES (1, 'same'), (2, 'new'), (4, 'inserted')",
            "INSERT INTO src_b VALUES (10, 'b-same'), (20, 'b-new')"
        );
        execute(
            target,
            "CREATE TABLE src_a (id INTEGER PRIMARY KEY, name VARCHAR)",
            "CREATE TABLE src_b (id INTEGER PRIMARY KEY, name VARCHAR)",
            "INSERT INTO src_a VALUES (1, 'same'), (2, 'old'), (3, 'deleted')",
            "INSERT INTO src_b VALUES (10, 'b-same'), (20, 'b-old')"
        );

        CapturingCompare component = component(source, "", target, "");
        component.execute(createStartFlowFile());

        Map<String, List<JSONObject>> events = eventsByType(component.written);
        assertEquals(1, events.getOrDefault("INSERT", List.of()).size(), "src_b 不产生新增时，仅 src_a 新增 1 条");
        assertEquals(2, events.getOrDefault("UPDATE", List.of()).size(), "src_a、src_b 各更新 1 条");
        assertEquals(1, events.getOrDefault("DELETE", List.of()).size(), "仅 src_a 删除 1 条");

        Set<String> outputTables = new java.util.HashSet<>();
        for (FlowFile flowFile : component.written) {
            outputTables.add(String.valueOf(flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE)));
        }
        assertEquals(Set.of("src_a", "src_b"), outputTables, "源表为空时应比对 Schema 下所有基表，并排除视图");
    }

    @Test
    void shouldBeRegisteredWithDynamicFormFields() {
        Map<String, Object> params = new HashMap<>();
        params.put(".id", "compare1");
        params.put(".name", "ChangeDataCompareInput");
        Map<String, Object> source = new HashMap<>();
        source.put("type", "duckdb");
        source.put("url", "jdbc:duckdb:");
        params.put("sourceId", source);
        Map<String, Object> target = new HashMap<>();
        target.put("type", "duckdb");
        target.put("url", "jdbc:duckdb:");
        params.put("targetId", target);
        params.put("sourceTable", "src");
        params.put("targetTable", "dst");
        params.put("where", "id > 0");

        Component created = ComponentFactory.create("ChangeDataCompareInput", params);

        assertTrue(created instanceof ChangeDataCompareInput);
        ChangeDataCompareInput compare = (ChangeDataCompareInput) created;
        assertNotNull(compare.getSourceId());
        assertNotNull(compare.getTargetId());
        assertEquals("src", compare.getSourceTable());
        assertEquals("dst", compare.getTargetTable());
        assertEquals("id > 0", compare.getWhere());

        Map<String, ComponentFieldDescriptor> fields = new LinkedHashMap<>();
        ComponentFactory.getFields("ChangeDataCompareInput").forEach(field -> fields.put(field.getKey(), field));
        assertTrue(fields.containsKey("sourceId"));
        assertTrue(fields.containsKey("sourceTable"));
        assertTrue(fields.containsKey("targetId"));
        assertTrue(fields.containsKey("targetTable"));
        assertTrue(fields.containsKey("where"));
        assertFalse(fields.containsKey("sourceSchema"));
        assertFalse(fields.containsKey("targetSchema"));
        assertFalse(fields.containsKey("sourceWhere"));
        assertFalse(fields.containsKey("targetWhere"));
        assertFalse(fields.containsKey("compareMode"));
        assertTrue(fields.containsKey("compareDdl"));
        assertTrue(fields.containsKey("dropExtraColumns"));
        assertEquals("false", fields.get("compareDdl").getDefaultValue());
        assertEquals("false", fields.get("dropExtraColumns").getDefaultValue());
        assertFalse(fields.get("sourceTable").isRequired());
        assertEquals("sourceSchema", fields.get("sourceId").getSchemaField());
        assertEquals("targetSchema", fields.get("targetId").getSchemaField());
        assertEquals("sourceSchema", fields.get("sourceTable").getSchemaField());
        assertEquals("targetSchema", fields.get("targetTable").getSchemaField());
        assertEquals("targetId", fields.get("targetTable").getDataSourceField());
    }

    @Test
    void shouldSkipWhenSourceEmptyAndTargetEmpty() throws Exception {
        DatasourceInfo source = datasource("empty-source");
        DatasourceInfo target = datasource("empty-target");
        execute(source, "CREATE TABLE src (id INTEGER PRIMARY KEY, name VARCHAR)");
        execute(target, "CREATE TABLE dst (id INTEGER PRIMARY KEY, name VARCHAR)");

        CapturingCompare component = component(source, "src", target, "dst");
        component.execute(createStartFlowFile());

        assertTrue(component.written.isEmpty());
    }

    private DatasourceInfo datasource(String name) {
        Path file = tempDir.resolve(name + ".duckdb");
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("duckdb");
        datasource.setUrl("jdbc:duckdb:" + file.toAbsolutePath());
        datasource.setDbschema("main");
        return datasource;
    }

    private void execute(DatasourceInfo datasource, String... statements) throws Exception {
        try (
            Connection connection = DBUtils.getConnection(datasource);
            Statement statement = connection.createStatement()
        ) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private CapturingCompare component(
        DatasourceInfo source,
        String sourceTable,
        DatasourceInfo target,
        String targetTable
    ) {
        CapturingCompare component = new CapturingCompare();
        initComponent(component, "compare1", "ChangeDataCompareInput");
        component.setSourceId(source);
        component.setSourceTable(sourceTable);
        component.setTargetId(target);
        component.setTargetTable(targetTable);
        return component;
    }

    private Map<String, List<JSONObject>> eventsByType(List<FlowFile> flowFiles) {
        Map<String, List<JSONObject>> events = new LinkedHashMap<>();
        for (FlowFile flowFile : flowFiles) {
            Object eventType = flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE);
            if (eventType == null) {
                continue;
            }
            JSONArray array = flowFile.getJsonArray();
            if (array == null) {
                continue;
            }
            List<JSONObject> list = events.computeIfAbsent(eventType.toString(), key -> new ArrayList<>());
            for (Object item : array) {
                list.add((JSONObject) item);
            }
        }
        return events;
    }

    private FlowFile firstFile(List<FlowFile> flowFiles, String eventType) {
        for (FlowFile flowFile : flowFiles) {
            if (eventType.equals(flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE))) {
                return flowFile;
            }
        }
        throw new AssertionError("未找到事件类型: " + eventType);
    }

    private ColumnMeta findColumn(TableMeta tableMeta, String name) {
        for (ColumnMeta column : tableMeta.columns()) {
            if (column.getName() != null && column.getName().equalsIgnoreCase(name)) {
                return column;
            }
        }
        return null;
    }

    /**
     * 覆写 writeRecords 便于测试直接收集输出，不依赖下游队列。
     */
    private static class CapturingCompare extends ChangeDataCompareInput {

        private final List<FlowFile> written = new ArrayList<>();

        private CapturingCompare() {
            super();
        }

        @Override
        public void writeRecords(FlowFile flowFile) {
            written.add(flowFile);
        }
    }
}
