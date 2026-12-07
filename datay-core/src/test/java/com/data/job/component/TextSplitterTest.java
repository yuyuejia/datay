package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.metadata.TableMeta;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TextSplitterTest {

    @Test
    void splitsRecursivelyWithOverlapAndDeterministicIds() {
        CapturingTextSplitter splitter = splitter();
        splitter.setStrategy("RECURSIVE");
        splitter.setChunkSize(20);
        splitter.setChunkOverlap(5);

        JSONArray first = run(splitter, record("doc-1", "第一段内容。\n第二段内容。\n第三段内容。\n第四段内容。"));
        assertTrue(first.size() > 1);
        for (int i = 0; i < first.size(); i++) {
            JSONObject chunk = first.getJSONObject(i);
            assertEquals("doc-1", chunk.getString("doc_id"));
            assertEquals(i, chunk.getIntValue("chunk_index"));
            assertEquals(first.size(), chunk.getIntValue("chunk_total"));
            assertEquals(32, chunk.getString("chunk_id").length());
            assertEquals(64, chunk.getString("content_hash").length());
            assertTrue(chunk.getString("content").length() <= 20);
            assertEquals("/docs/a.md", chunk.getString("source"));
        }

        CapturingTextSplitter secondSplitter = splitter();
        secondSplitter.setStrategy("RECURSIVE");
        secondSplitter.setChunkSize(20);
        secondSplitter.setChunkOverlap(5);
        JSONArray second = run(secondSplitter, record("doc-1", "第一段内容。\n第二段内容。\n第三段内容。\n第四段内容。"));
        for (int i = 0; i < first.size(); i++) {
            assertEquals(first.getJSONObject(i).getString("chunk_id"), second.getJSONObject(i).getString("chunk_id"));
        }
        assertNotNull(splitter.written.get(0).getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA));
        TableMeta tableMeta = (TableMeta) splitter.written.get(0).getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        assertTrue(tableMeta.columns().stream().anyMatch(column -> "chunk_id".equals(column.getName())));
        assertTrue(tableMeta.columns().stream().anyMatch(column -> "content".equals(column.getName())));
    }

    @Test
    void fixedStrategySplitsByCharacterWindow() {
        CapturingTextSplitter splitter = splitter();
        splitter.setStrategy("FIXED");
        splitter.setChunkSize(10);
        splitter.setChunkOverlap(2);

        JSONArray chunks = run(splitter, record("doc-2", "0123456789abcdefghijklmno"));
        assertEquals(3, chunks.size());
        assertEquals(10, chunks.getJSONObject(0).getString("content").length());
        assertEquals(10, chunks.getJSONObject(1).getString("content").length());
        assertEquals(9, chunks.getJSONObject(2).getString("content").length());
        assertEquals("0123456789", chunks.getJSONObject(0).getString("content"));
        assertEquals("89abcdefgh", chunks.getJSONObject(1).getString("content"));
    }

    @Test
    void markdownStrategyKeepsHeadingsInChunks() {
        CapturingTextSplitter splitter = splitter();
        splitter.setStrategy("MARKDOWN");
        splitter.setChunkSize(40);
        splitter.setChunkOverlap(0);

        JSONArray chunks = run(splitter, record("doc-3", "# 标题一\n这是第一段内容。\n\n## 标题二\n这是第二段内容。"));
        assertTrue(chunks.size() >= 2);
        String all = chunks.stream().map(item -> ((JSONObject) item).getString("content")).reduce("", String::concat);
        assertTrue(all.contains("# 标题一"));
        assertTrue(all.contains("## 标题二"));
    }

    @Test
    void supportsInt64ChunkId() {
        CapturingTextSplitter splitter = splitter();
        splitter.setChunkSize(20);
        splitter.setChunkOverlap(0);
        splitter.setChunkIdType("INT64");

        JSONArray chunks = run(splitter, record("doc-4", "这是一段用于测试 Int64 主键的文本内容。"));
        assertFalse(chunks.isEmpty());
        Object chunkId = chunks.getJSONObject(0).get("chunk_id");
        assertInstanceOf(Long.class, chunkId);
        assertTrue(((Long) chunkId) > 0);
    }

    @Test
    void removesSourceTextFieldWhenOutputFieldDiffers() {
        CapturingTextSplitter splitter = splitter();
        splitter.setChunkSize(50);
        splitter.setChunkOverlap(0);
        splitter.setOutputField("chunk");

        JSONArray chunks = run(splitter, record("doc-5", "一段很短的文本内容。"));
        JSONObject chunk = chunks.getJSONObject(0);
        assertFalse(chunk.containsKey("content"));
        assertEquals("一段很短的文本内容。", chunk.getString("chunk"));
        assertEquals("doc-5", chunk.getString("doc_id"));
        assertEquals("/docs/a.md", chunk.getString("source"));
    }

    @Test
    void tailDoesNotSplitSurrogatePair() {
        assertEquals("😀b", TextSplitter.tail("a😀b", 2));
    }

    private static JSONArray run(CapturingTextSplitter splitter, JSONObject record) {
        JSONArray records = new JSONArray();
        records.add(record);
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(records);
        splitter.execute(flowFile);
        assertFalse(splitter.written.isEmpty());
        return splitter.written.get(splitter.written.size() - 1).getJsonArray();
    }

    private static JSONObject record(String docId, String content) {
        JSONObject record = new JSONObject();
        record.put("doc_id", docId);
        record.put("source", "/docs/a.md");
        record.put("title", "测试文档");
        record.put("content", content);
        return record;
    }

    private static CapturingTextSplitter splitter() {
        CapturingTextSplitter splitter = new CapturingTextSplitter();
        splitter.setId("splitter");
        splitter.setName("TextSplitter");
        splitter.setTaskLogger(new TaskLogger("test-job", "test-instance"));
        return splitter;
    }

    private static class CapturingTextSplitter extends TextSplitter {

        private final List<FlowFile> written = new ArrayList<>();

        @Override
        public void writeRecords(FlowFile flowFile) {
            written.add(flowFile);
        }
    }
}
