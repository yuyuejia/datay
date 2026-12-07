package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.ai.embedding.TestEmbeddingServer;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.metadata.TableMeta;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EmbeddingComponentTest {

    @Test
    void embedsRecordsAndSetsDimensionAttribute() throws Exception {
        try (TestEmbeddingServer server = new TestEmbeddingServer()) {
            CapturingEmbeddingComponent component = component(server.url());
            JSONArray records = new JSONArray();
            records.add(record("第一段"));
            records.add(record("第二段"));

            FlowFile flowFile = new FlowFile();
            flowFile.setJsonArray(records);
            component.execute(flowFile);

            assertFalse(component.written.isEmpty());
            FlowFile out = component.written.get(0);
            JSONArray output = out.getJsonArray();
            assertEquals(2, output.size());
            assertArrayEquals(new float[] { 1, 2, 3, 4 }, vector(output.getJSONObject(0)));
            assertArrayEquals(new float[] { 2, 3, 4, 5 }, vector(output.getJSONObject(1)));
            assertEquals(4, out.getAttribute("_embedding_dimension"));
            assertEquals("test-model", out.getAttribute("_embedding_model"));
            assertEquals("openai", out.getAttribute("_embedding_provider"));

            TableMeta tableMeta = (TableMeta) out.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
            assertNotNull(tableMeta);
            assertTrue(tableMeta.columns().stream().anyMatch(column -> "embedding".equals(column.getName())));
        }
    }

    @Test
    void skipsEmptyTextRecords() throws Exception {
        try (TestEmbeddingServer server = new TestEmbeddingServer()) {
            CapturingEmbeddingComponent component = component(server.url());
            JSONArray records = new JSONArray();
            records.add(record(" "));
            records.add(record("有效文本"));

            FlowFile flowFile = new FlowFile();
            flowFile.setJsonArray(records);
            component.execute(flowFile);

            JSONArray output = component.written.get(0).getJsonArray();
            assertEquals(1, output.size());
            assertEquals("有效文本", output.getJSONObject(0).getString("content"));
            assertEquals(1, server.requests());
        }
    }

    @Test
    void supportsCustomVectorField() throws Exception {
        try (TestEmbeddingServer server = new TestEmbeddingServer()) {
            CapturingEmbeddingComponent component = component(server.url());
            component.setOutputField("vector");
            JSONArray records = new JSONArray();
            records.add(record("自定义字段"));

            FlowFile flowFile = new FlowFile();
            flowFile.setJsonArray(records);
            component.execute(flowFile);

            JSONObject output = component.written.get(0).getJsonArray().getJSONObject(0);
            assertTrue(output.containsKey("vector"));
            assertFalse(output.containsKey("embedding"));
            assertArrayEquals(new float[] { 1, 2, 3, 4 }, vector(output, "vector"));
        }
    }

    private static CapturingEmbeddingComponent component(String baseUrl) {
        CapturingEmbeddingComponent component = new CapturingEmbeddingComponent();
        component.setId("embedding");
        component.setName("EmbeddingComponent");
        component.setTaskLogger(new TaskLogger("test-job", "test-instance"));
        component.setBaseUrl(baseUrl);
        component.setApiKey("test-key");
        component.setModel("test-model");
        component.setTimeoutSeconds(5);
        component.setRetryCount(1);
        component.setRetryIntervalMillis(1);
        return component;
    }

    private static JSONObject record(String content) {
        JSONObject record = new JSONObject();
        record.put("doc_id", "doc-1");
        record.put("content", content);
        return record;
    }

    private static float[] vector(JSONObject record) {
        return vector(record, "embedding");
    }

    private static float[] vector(JSONObject record, String field) {
        JSONArray array = record.getJSONArray(field);
        float[] values = new float[array.size()];
        for (int i = 0; i < array.size(); i++) {
            values[i] = array.getFloatValue(i);
        }
        return values;
    }

    private static class CapturingEmbeddingComponent extends EmbeddingComponent {

        private final List<FlowFile> written = new ArrayList<>();

        @Override
        public void writeRecords(FlowFile flowFile) {
            written.add(flowFile);
        }
    }
}
