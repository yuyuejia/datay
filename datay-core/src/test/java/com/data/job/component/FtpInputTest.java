package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.ComponentFactory;
import com.data.job.Connection;
import com.data.job.FlowFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockftpserver.fake.FakeFtpServer;
import org.mockftpserver.fake.UserAccount;
import org.mockftpserver.fake.filesystem.DirectoryEntry;
import org.mockftpserver.fake.filesystem.FileEntry;
import org.mockftpserver.fake.filesystem.UnixFakeFileSystem;

import java.nio.charset.Charset;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FtpInput 单元测试，使用 MockFtpServer 模拟本地 FTP 服务。
 */
class FtpInputTest extends ComponentTestBase {

    private static final String INPUT = "ftp_input";
    private static final String SINK = "sink";

    private FakeFtpServer server;
    private UnixFakeFileSystem fileSystem;
    private FtpInput component;
    private LinkedBlockingQueue<Object> outputQueue;

    @BeforeEach
    void setUpFtp() throws Exception {
        server = new FakeFtpServer();
        server.setServerControlPort(0);
        server.addUserAccount(new UserAccount("user", "pass", "/"));
        fileSystem = new UnixFakeFileSystem();
        fileSystem.add(new DirectoryEntry("/data"));
        server.setFileSystem(fileSystem);
        server.start();

        component = new FtpInput();
        initComponent(component, INPUT, "FtpInput");
        component.setHost("127.0.0.1");
        component.setPort(server.getServerControlPort());
        component.setUsername("user");
        component.setPassword("pass");
        component.setRemoteDir("/data");
        component.setMatchMode("REGEX");
        component.setFileRegex(".*\\.csv$");
        component.setBatchSize(2);
        component.getOutput().add(new Connection(INPUT, SINK, 0));

        outputQueue = new LinkedBlockingQueue<>();
        context.getConnections().put(INPUT + "_" + SINK, outputQueue);
    }

    @AfterEach
    void tearDownFtp() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    @Timeout(120000)
    void readsAllMatchedFilesAndSplitsBatches() {
        addCsv("/data/orders_20260101.csv", "id,name\n1,a\n2,b\n3,c");
        addCsv("/data/orders_20260102.csv", "id,name\n4,d\n5,e");

        component.execute(createStartFlowFile());

        List<FlowFile> outputs = drainOutput();
        assertEquals(3, outputs.size(), "3 行和 2 行按每批 2 行拆分应得到 3 个 FlowFile");
        assertEquals(List.of(2, 1, 2), outputSizes(outputs));
        assertEquals(5, totalRows(outputs));
        assertEquals(Set.of("orders_20260101.csv", "orders_20260102.csv"), fileNames(outputs));
    }

    @Test
    @Timeout(120000)
    void readsExactFileByName() {
        addCsv("/data/a.csv", "id,name\n1,a");
        addCsv("/data/b.csv", "id,name\n2,b\n3,c");
        component.setMatchMode("NAME");
        component.setFileName("b.csv");

        component.execute(createStartFlowFile());

        List<FlowFile> outputs = drainOutput();
        assertEquals(1, outputs.size());
        assertEquals("b.csv", outputs.get(0).getAttribute("_fileName"));
        assertEquals(2, totalRows(outputs));
    }

    @Test
    @Timeout(120000)
    void matchesRelativePathWhenRecursive() {
        addCsv("/data/root.csv", "id,name\n1,root");
        fileSystem.add(new DirectoryEntry("/data/nested"));
        addCsv("/data/nested/child.csv", "id,name\n2,child");
        component.setRecursive(true);
        component.setFileRegex("nested/.*\\.csv$");

        component.execute(createStartFlowFile());

        List<FlowFile> outputs = drainOutput();
        assertEquals(1, outputs.size());
        assertEquals("child.csv", outputs.get(0).getAttribute("_fileName"));
        assertEquals(1, totalRows(outputs));
    }

    @Test
    @Timeout(120000)
    void readsTextFileByLines() {
        addCsv("/data/notes.txt", "hello\nworld\n\n张三\n");
        component.setFileRegex(".*\\.txt$");

        component.execute(createStartFlowFile());

        List<FlowFile> outputs = drainOutput();
        assertEquals(3, totalRows(outputs), "空行应跳过，共读取 3 行");
        assertEquals(List.of("hello", "world", "张三"), textContents(outputs));
    }

    @Test
    @Timeout(120000)
    void readsExplicitTextFormatForUnknownExtension() {
        addCsv("/data/records.dat", "alpha\nbeta");
        component.setFileRegex("^records\\.dat$");
        component.setFileFormat("text");

        component.execute(createStartFlowFile());

        List<FlowFile> outputs = drainOutput();
        assertEquals(2, totalRows(outputs));
        assertEquals(List.of("alpha", "beta"), textContents(outputs));
    }

    @Test
    @Timeout(120000)
    void resolvesFlowFileAttributeInRemoteDir() {
        fileSystem.add(new DirectoryEntry("/data/20260101"));
        addCsv("/data/20260101/orders.csv", "id,name\n1,a");
        component.setRemoteDir("/data/${bizDate}");

        FlowFile start = createStartFlowFile();
        start.setAttribute("bizDate", "20260101");
        component.execute(start);

        List<FlowFile> outputs = drainOutput();
        assertEquals(1, outputs.size());
        assertEquals("orders.csv", outputs.get(0).getAttribute("_fileName"));
        assertEquals(1, totalRows(outputs));
    }

    @Test
    @Timeout(120000)
    void resolvesDateExpressionInFileRegex() {
        String today = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        addCsv("/data/orders_" + today + ".csv", "id,name\n1,today");
        addCsv("/data/orders_19990101.csv", "id,name\n2,old");
        component.setFileRegex("^orders_#{NOW + 0d, yyyyMMdd}\\.csv$");

        component.execute(createStartFlowFile());

        List<FlowFile> outputs = drainOutput();
        assertEquals(1, outputs.size());
        assertEquals("orders_" + today + ".csv", outputs.get(0).getAttribute("_fileName"));
        assertEquals(1, totalRows(outputs));
    }

    @Test
    @Timeout(120000)
    void failsWhenDynamicParameterCannotBeResolved() {
        component.setRemoteDir("/data/#{UNKNOWN_PARAM}");

        RuntimeException error = assertThrows(RuntimeException.class, () -> component.execute(createStartFlowFile()));
        assertTrue(error.getMessage().contains("未解析的动态参数"));
    }

    @Test
    @Timeout(120000)
    void readsJsonFile() {
        fileSystem.add(new FileEntry("/data/items.json", "[{\"id\":1},{\"id\":2},{\"id\":3}]"));
        component.setFileRegex(".*\\.json$");

        component.execute(createStartFlowFile());

        List<FlowFile> outputs = drainOutput();
        assertEquals(2, outputs.size());
        assertEquals(3, totalRows(outputs));
    }

    @Test
    @Timeout(120000)
    void failsWhenNoFileMatchedAndConfigured() {
        addCsv("/data/a.csv", "id,name\n1,a");
        component.setFileRegex("^missing_.*\\.csv$");
        component.setFailWhenNoMatch(true);

        RuntimeException error = assertThrows(RuntimeException.class, () -> component.execute(createStartFlowFile()));
        assertTrue(error.getMessage().contains("未匹配到文件"));
    }

    @Test
    @Timeout(120000)
    void invalidRegexGivesClearError() {
        component.setFileRegex("[");

        RuntimeException error = assertThrows(RuntimeException.class, () -> component.execute(createStartFlowFile()));
        assertTrue(error.getMessage().contains("文件正则不合法"));
    }

    @Test
    @Timeout(120000)
    void convertsGbkCsvToUtf8() throws Exception {
        FileEntry entry = new FileEntry("/data/gbk.csv");
        entry.setContents("id,name\n1,张三\n".getBytes(Charset.forName("GBK")));
        fileSystem.add(entry);
        component.setFileRegex("^gbk\\.csv$");
        component.setFileEncoding("GBK");

        component.execute(createStartFlowFile());

        List<FlowFile> outputs = drainOutput();
        assertEquals(1, outputs.size());
        JSONObject record = outputs.get(0).getJsonArray().getJSONObject(0);
        assertEquals("张三", record.getString("name"));
    }

    @Test
    @Timeout(120000)
    void partitionsFilesAcrossWorkers() {
        addCsv("/data/1.csv", "id,name\n1,a");
        addCsv("/data/2.csv", "id,name\n2,b");
        addCsv("/data/3.csv", "id,name\n3,c");
        addCsv("/data/4.csv", "id,name\n4,d");
        component.setParallelism(2);

        component.setWorkerIndex(0);
        component.execute(createStartFlowFile());
        component.setWorkerIndex(1);
        component.execute(createStartFlowFile());

        List<FlowFile> outputs = drainOutput();
        assertEquals(4, totalRows(outputs), "两个并发线程应分别读取不同文件，不能重复读取");
    }

    private void addCsv(String path, String content) {
        fileSystem.add(new FileEntry(path, content));
    }

    private List<FlowFile> drainOutput() {
        List<FlowFile> outputs = new ArrayList<>();
        Object item;
        while ((item = outputQueue.poll()) != null) {
            outputs.add((FlowFile) item);
        }
        return outputs;
    }

    private int totalRows(List<FlowFile> outputs) {
        int total = 0;
        for (FlowFile output : outputs) {
            JSONArray array = output.getJsonArray();
            if (array != null) {
                total += array.size();
            }
        }
        return total;
    }

    private List<Integer> outputSizes(List<FlowFile> outputs) {
        return outputs.stream()
            .map(output -> output.getJsonArray() == null ? 0 : output.getJsonArray().size())
            .collect(Collectors.toList());
    }

    private Set<String> fileNames(List<FlowFile> outputs) {
        return outputs.stream()
            .map(output -> String.valueOf(output.getAttribute("_fileName")))
            .collect(Collectors.toSet());
    }

    private List<String> textContents(List<FlowFile> outputs) {
        List<String> contents = new ArrayList<>();
        for (FlowFile output : outputs) {
            JSONArray array = output.getJsonArray();
            if (array == null) {
                continue;
            }
            for (int i = 0; i < array.size(); i++) {
                contents.add(array.getJSONObject(i).getString("content"));
            }
        }
        return contents;
    }

    @Test
    @Timeout(120000)
    void componentMetadataContainsConfigFields() {
        assertNotNull(ComponentFactory.getDescriptor("FtpInput"));
        var fields = ComponentFactory.getFields("FtpInput");
        assertFalse(fields.isEmpty());
        assertTrue(fields.stream().noneMatch(field -> "deleteAfterRead".equals(field.getKey())));
        assertTrue(fields.stream().noneMatch(field -> "archiveDir".equals(field.getKey())));
        assertEquals(
            "高级配置",
            fields.stream().filter(field -> "batchSize".equals(field.getKey())).findFirst().orElseThrow().getGroup()
        );
    }
}
