package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.metadata.TableMeta;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DocumentInputTest {

    @TempDir
    Path tempDir;

    @Test
    void readsMarkdownFileFromFileStorage() throws Exception {
        Files.writeString(
            tempDir.resolve("guide.md"),
            "# Milvus 指南\n\n这是正文内容。\n\n## 第二节\n更多内容。",
            StandardCharsets.UTF_8
        );

        CapturingDocumentInput input = input("guide.md", "FILE");
        input.execute(new FlowFile());

        JSONObject record = output(input);
        assertEquals("guide.md", record.getString("doc_id"));
        assertEquals("Milvus 指南", record.getString("title"));
        assertEquals("guide.md", record.getString("source"));
        assertTrue(record.getString("mime_type").startsWith("text/markdown"));
        assertTrue(record.getString("content").contains("这是正文内容"));
        assertTrue(record.getString("content").contains("## 第二节"));

        TableMeta tableMeta = (TableMeta) input.written.get(0).getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        assertNotNull(tableMeta);
        assertTrue(tableMeta.columns().stream().anyMatch(column -> "content".equals(column.getName())));
        assertTrue(tableMeta.columns().stream().anyMatch(column -> "doc_id".equals(column.getName())));
    }

    @Test
    void parsesHtmlToPlainTextAndTitle() throws Exception {
        Files.writeString(
            tempDir.resolve("page.html"),
            "<html><head><title>HTML 标题</title></head><body><h1>页面标题</h1>"
                + "<p>第一段。</p><p>第二段。</p><script>bad()</script></body></html>",
            StandardCharsets.UTF_8
        );

        CapturingDocumentInput input = input("page.html", "FILE");
        input.execute(new FlowFile());

        JSONObject record = output(input);
        assertEquals("page.html", record.getString("doc_id"));
        assertEquals("HTML 标题", record.getString("title"));
        assertTrue(record.getString("content").contains("第一段"));
        assertTrue(record.getString("content").contains("第二段"));
        assertFalse(record.getString("content").contains("bad()"));
        assertTrue(record.getString("mime_type").startsWith("text/html"));
    }

    @Test
    void readsPlainTextWithFileNameAsDefaultTitle() throws Exception {
        Files.writeString(tempDir.resolve("notes.txt"), "纯文本内容", StandardCharsets.UTF_8);

        CapturingDocumentInput input = input("notes.txt", "FILE");
        input.execute(new FlowFile());

        JSONObject record = output(input);
        assertEquals("notes.txt", record.getString("title"));
        assertEquals("纯文本内容", record.getString("content"));
        assertTrue(record.getString("mime_type").startsWith("text/plain"));
    }

    @Test
    void usesConfiguredDocIdForSingleFileOnly() throws Exception {
        Files.writeString(tempDir.resolve("single.md"), "# 标题\n正文", StandardCharsets.UTF_8);
        CapturingDocumentInput input = input("single.md", "FILE");
        input.setDocId("fixed-doc-id");
        input.execute(new FlowFile());

        assertEquals("fixed-doc-id", output(input).getString("doc_id"));
    }

    @Test
    void readsAllSupportedDocumentsInDirectoryRecursively() throws Exception {
        Path docs = Files.createDirectories(tempDir.resolve("docs"));
        Files.writeString(docs.resolve("guide.md"), "# Markdown 文档\n内容", StandardCharsets.UTF_8);
        Files.writeString(docs.resolve("notes.txt"), "文本内容", StandardCharsets.UTF_8);
        Path sub = Files.createDirectories(docs.resolve("sub"));
        Files.writeString(
            sub.resolve("page.html"),
            "<html><head><title>子目录 HTML</title></head><body><p>子目录内容</p></body></html>",
            StandardCharsets.UTF_8
        );
        Files.writeString(docs.resolve("ignore.pdf"), "not a pdf", StandardCharsets.UTF_8);
        Files.writeString(sub.resolve("ignore.docx"), "not a docx", StandardCharsets.UTF_8);

        CapturingDocumentInput input = input("docs", "DIRECTORY");
        input.execute(new FlowFile());

        List<JSONObject> records = records(input);
        assertEquals(3, records.size());
        Set<String> sources = records.stream().map(record -> record.getString("source")).collect(Collectors.toSet());
        assertEquals(Set.of("docs/guide.md", "docs/notes.txt", "docs/sub/page.html"), sources);
        for (JSONObject record : records) {
            assertEquals(record.getString("source"), record.getString("doc_id"));
        }
        JSONObject html = records.stream().filter(record -> "docs/sub/page.html".equals(record.getString("source"))).findFirst().orElseThrow();
        assertEquals("子目录 HTML", html.getString("title"));
        assertTrue(html.getString("content").contains("子目录内容"));
    }

    @Test
    void directoryWithoutRecursiveOnlyReadsTopLevelFiles() throws Exception {
        Path docs = Files.createDirectories(tempDir.resolve("docs"));
        Files.writeString(docs.resolve("a.md"), "# A", StandardCharsets.UTF_8);
        Files.writeString(docs.resolve("b.txt"), "B", StandardCharsets.UTF_8);
        Path sub = Files.createDirectories(docs.resolve("sub"));
        Files.writeString(sub.resolve("c.md"), "# C", StandardCharsets.UTF_8);

        CapturingDocumentInput input = input("docs", "DIRECTORY");
        input.setRecursive(false);
        input.execute(new FlowFile());

        List<JSONObject> records = records(input);
        assertEquals(2, records.size());
        assertEquals(Set.of("docs/a.md", "docs/b.txt"), records.stream().map(record -> record.getString("source")).collect(Collectors.toSet()));
    }

    private CapturingDocumentInput input(String sourcePath, String pathKind) {
        CapturingDocumentInput input = new CapturingDocumentInput();
        input.setId("document-input");
        input.setName("DocumentInput");
        input.setTaskLogger(new TaskLogger("test-job", "test-instance"));
        input.setStorageType("local");
        input.setLocalBasePath(tempDir.toString());
        input.setSourcePath(sourcePath);
        input.setStoragePath(sourcePath);
        input.setPathKind(pathKind);
        return input;
    }

    private static List<JSONObject> records(CapturingDocumentInput input) {
        assertFalse(input.written.isEmpty());
        List<JSONObject> result = new ArrayList<>();
        for (FlowFile flowFile : input.written) {
            JSONArray array = flowFile.getJsonArray();
            if (array == null) {
                continue;
            }
            for (int i = 0; i < array.size(); i++) {
                result.add(array.getJSONObject(i));
            }
        }
        return result;
    }

    private static JSONObject output(CapturingDocumentInput input) {
        List<JSONObject> records = records(input);
        assertEquals(1, records.size());
        return records.get(0);
    }

    private static class CapturingDocumentInput extends DocumentInput {

        private final List<FlowFile> written = new ArrayList<>();

        @Override
        public void writeRecords(FlowFile flowFile) {
            written.add(flowFile);
        }
    }
}
