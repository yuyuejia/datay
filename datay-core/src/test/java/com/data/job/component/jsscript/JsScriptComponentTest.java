package com.data.job.component.jsscript;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.Component.ComponentType;
import com.data.job.ComponentFactory;
import com.data.job.Connection;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mozilla.javascript.Script;

class JsScriptComponentTest {

    private static final String COMPONENT_ID = "test-js-script";
    private static final String SINK_ID = "test-sink";

    private JsScriptComponent component;
    private ExecutionContext context;
    private LinkedBlockingQueue<Object> outputQueue;

    @BeforeEach
    void setUp() {
        component = new JsScriptComponent();
        context = new ExecutionContext();
        context.setJobInstanceCode("test-instance");
        context.setJobCode("test-job");
        component.setContext(context);
        component.setTaskLogger(new TaskLogger("test-job", "test-instance"));
        component.setId(COMPONENT_ID);
        component.setName("JsScriptComponent");
        component.setActiveThreads(new AtomicInteger(1));
        component.setOutput(List.of(new Connection(COMPONENT_ID, SINK_ID, 0)));
        outputQueue = new LinkedBlockingQueue<>();
        context.getConnections().put(COMPONENT_ID + "_" + SINK_ID, outputQueue);
    }

    @Test
    @Timeout(60)
    void testComponentTypeAndRegistration() {
        assertEquals(ComponentType.OPERATOR, component.getType());
        assertNotNull(ComponentFactory.getDescriptor("JsScriptComponent"));
        assertEquals("JS脚本", ComponentFactory.getDescriptor("JsScriptComponent").getName());
        assertTrue(JsScriptComponent.getDefaultScript().contains("function process(flowFile, context)"));
    }

    @Test
    @Timeout(60)
    void testDefaultScriptProcessesJsonArrayForInsert() {
        FlowFile flowFile = new FlowFile();
        JSONArray records = new JSONArray();
        JSONObject record = new JSONObject();
        record.put("order_amount", 100.0);
        records.add(record);
        flowFile.setJsonArray(records);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "INSERT");

        TableMeta tableMeta = new TableMeta("orders", new ArrayList<>(List.of(new ColumnMeta("order_amount", "DOUBLE"))));
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);

        component.execute(flowFile);

        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        assertNotNull(result.getJsonArray());
        assertTrue(result.getJsonArray().getJSONObject(0).getBooleanValue("processed"));
        assertNotNull(result.getJsonArray().getJSONObject(0).get("process_time"));
        assertTrue(tableMeta.columns().stream().anyMatch(column -> "processed".equals(column.getName())));
        assertTrue(tableMeta.columns().stream().anyMatch(column -> "process_time".equals(column.getName())));
    }

    @Test
    @Timeout(60)
    void testDefaultScriptHandlesUpdateBeforeRecord() {
        FlowFile flowFile = new FlowFile();
        JSONArray records = new JSONArray();
        JSONObject record = new JSONObject();
        JSONObject before = new JSONObject();
        before.put("order_amount", 50.0);
        record.put("__before", before);
        records.add(record);
        flowFile.setJsonArray(records);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "UPDATE");

        component.execute(flowFile);

        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        JSONArray processed = result.getJsonArray();
        assertNotNull(processed);
        assertEquals(2, processed.size());
        assertTrue(processed.getJSONObject(0).getBooleanValue("__processed"));
        assertTrue(processed.getJSONObject(1).getBooleanValue("processed"));
    }

    @Test
    @Timeout(60)
    void testInPlaceJsonObjectModificationIsPersisted() {
        component.setScriptCode(
            """
            function process(flowFile, context) {
                if (flowFile.getJsonObject() !== null) {
                    var record = flowFile.getJsonObject();
                    record.processed = true;
                    record.name = record.name + "-ok";
                    context.log.info("json object processed");
                }
                return flowFile;
            }"""
        );

        FlowFile flowFile = new FlowFile();
        JSONObject object = new JSONObject();
        object.put("name", "demo");
        flowFile.setJsonObject(object);

        component.execute(flowFile);

        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        assertTrue(result.getJsonObject().getBooleanValue("processed"));
        assertEquals("demo-ok", result.getJsonObject().getString("name"));
    }

    @Test
    @Timeout(60)
    void testAttributesContextAndCsvSwitch() {
        component.setScriptCode(
            """
            function process(flowFile, context) {
                flowFile.setAttribute("processor_id", context.componentId);
                flowFile.setAttribute("counter", 3);
                var csv = flowFile.getCsvData();
                var rows = csv.split("\\n");
                flowFile.setJsonArray(rows.map(function (row) {
                    var parts = row.split(",");
                    return { id: parts[0], name: parts[1] };
                }));
                flowFile.upsertColumnMeta("id", "VARCHAR");
                flowFile.upsertColumnMeta("name", "VARCHAR");
                return flowFile;
            }"""
        );

        FlowFile flowFile = new FlowFile();
        flowFile.setCsvData("1,alice\n2,bob");

        component.execute(flowFile);

        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        assertEquals(COMPONENT_ID, result.getAttribute("processor_id"));
        assertEquals(3L, result.getAttribute("counter"));
        assertEquals(FlowFile.DataFormat.JSON_ARRAY, result.getDataFormat());
        assertEquals(2, result.getJsonArray().size());
        assertEquals("alice", result.getJsonArray().getJSONObject(0).getString("name"));
    }

    @Test
    @Timeout(60)
    void testTextAndBinaryBase64RoundTrip() {
        component.setScriptCode(
            """
            function process(flowFile, context) {
                var encoded = flowFile.getBinaryData();
                flowFile.setTextData(encoded);
                flowFile.setAttribute("len", encoded.length);
                return flowFile;
            }"""
        );

        FlowFile flowFile = new FlowFile();
        byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
        flowFile.setBinaryData(bytes);

        component.execute(flowFile);

        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        assertEquals(FlowFile.DataFormat.TEXT, result.getDataFormat());
        assertEquals(Base64.getEncoder().encodeToString(bytes), result.getTextData());

        component.setScriptCode(
            """
            function process(flowFile, context) {
                flowFile.setBinaryData(flowFile.getTextData());
                return flowFile;
            }"""
        );
        component.execute(result);
        FlowFile binaryResult = (FlowFile) outputQueue.poll();
        assertNotNull(binaryResult);
        assertEquals(FlowFile.DataFormat.BINARY, binaryResult.getDataFormat());
        assertEquals("hello", new String(binaryResult.getBinaryData(), StandardCharsets.UTF_8));
    }

    @Test
    @Timeout(60)
    void testMetadataRemoveAndRename() {
        component.setScriptCode(
            """
            function process(flowFile, context) {
                flowFile.renameColumnMeta("old_name", "new_name");
                flowFile.removeColumnMeta("drop_me");
                flowFile.upsertColumnMeta("added", "BIGINT");
                return flowFile;
            }"""
        );

        TableMeta tableMeta = new TableMeta("t", new ArrayList<>(List.of(
            new ColumnMeta("old_name", "VARCHAR"),
            new ColumnMeta("drop_me", "VARCHAR")
        )));
        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);
        flowFile.setTextData("keep");

        component.execute(flowFile);

        assertNotNull(outputQueue.poll());
        assertTrue(tableMeta.columns().stream().anyMatch(column -> "new_name".equals(column.getName())));
        assertFalse(tableMeta.columns().stream().anyMatch(column -> "drop_me".equals(column.getName())));
        assertTrue(tableMeta.columns().stream().anyMatch(column -> "added".equals(column.getName())));
    }

    @Test
    @Timeout(60)
    void testInvalidScriptFailsTask() {
        component.setScriptCode("this is not valid javascript function (");
        FlowFile flowFile = new FlowFile();
        flowFile.setTextData("hello");
        RuntimeException error = assertThrows(RuntimeException.class, () -> component.execute(flowFile));
        assertTrue(error.getMessage().contains("JS脚本执行错误"));
    }

    @Test
    @Timeout(60)
    void testMissingProcessAndWrongReturnFailTask() {
        FlowFile flowFile = new FlowFile();
        flowFile.setTextData("hello");

        component.setScriptCode("var x = 1;");
        RuntimeException missing = assertThrows(RuntimeException.class, () -> component.execute(flowFile));
        assertTrue(missing.getMessage().contains("function process"));

        component.setScriptCode("function process(flowFile, context) { return {}; }");
        RuntimeException wrongReturn = assertThrows(RuntimeException.class, () -> component.execute(flowFile));
        assertTrue(wrongReturn.getMessage().contains("必须返回传入的 flowFile 对象"));
    }

    @Test
    @Timeout(60)
    void testSandboxDeniesJavaAccess() {
        FlowFile flowFile = new FlowFile();
        flowFile.setTextData("hello");

        component.setScriptCode("function process(flowFile, context) { var c = java.lang.System; return flowFile; }");
        assertThrows(RuntimeException.class, () -> component.execute(flowFile));

        component.setScriptCode("function process(flowFile, context) { var f = new java.io.File('/'); return flowFile; }");
        assertThrows(RuntimeException.class, () -> component.execute(flowFile));

        component.setScriptCode("function process(flowFile, context) { var p = Packages.java.lang.Runtime; return flowFile; }");
        assertThrows(RuntimeException.class, () -> component.execute(flowFile));
    }

    @Test
    @Timeout(60)
    void testExecutionTimeout() throws Exception {
        JsScriptEngine engine = new JsScriptEngine(200L);
        FlowFile flowFile = new FlowFile();
        JsScriptEngine.ScriptException error = assertThrows(
            JsScriptEngine.ScriptException.class,
            () -> engine.executeScript(
                "function process(flowFile, context) { while (true) {} }",
                flowFile,
                new JsScriptContext(flowFile, component)
            )
        );
        assertTrue(error.getMessage().contains("超时"));
    }

    @Test
    @Timeout(60)
    void testConcurrentExecutionCompilesOnceAndIsolatesScopes() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        JsScriptEngine engine = new JsScriptEngine() {
            @Override
            protected Script compileSource(String script) throws ScriptException {
                compilations.incrementAndGet();
                return super.compileSource(script);
            }
        };
        String script =
            "function process(flowFile, context) {\n" +
            "  var sum = 0;\n" +
            "  for (var i = 0; i < 2000; i++) { sum += i; }\n" +
            "  flowFile.setAttribute('request', flowFile.getAttribute('request'));\n" +
            "  flowFile.setAttribute('sum', sum);\n" +
            "  return flowFile;\n" +
            "}";

        int workers = 4;
        List<FlowFile> inputs = new ArrayList<>();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        List<Future<FlowFile>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                FlowFile input = new FlowFile();
                input.setTextData("x");
                input.setAttribute("request", "req-" + i);
                inputs.add(input);
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return engine.executeScript(script, input, new JsScriptContext(input, component));
                }));
            }
            start.countDown();
            for (int i = 0; i < workers; i++) {
                FlowFile output = futures.get(i).get(30, TimeUnit.SECONDS);
                assertSame(inputs.get(i), output);
                assertEquals("req-" + i, output.getAttribute("request"));
                assertEquals(1999000L, output.getAttribute("sum"));
            }
            assertEquals(1, compilations.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(60)
    void testScriptChangeRecompiles() {
        component.setScriptCode(
            "function process(flowFile, context) { flowFile.setAttribute('v', 1); return flowFile; }"
        );
        FlowFile first = new FlowFile();
        first.setTextData("a");
        component.execute(first);
        assertEquals(1L, ((FlowFile) outputQueue.poll()).getAttribute("v"));

        component.setScriptCode(
            "function process(flowFile, context) { flowFile.setAttribute('v', 2); return flowFile; }"
        );
        FlowFile second = new FlowFile();
        second.setTextData("b");
        component.execute(second);
        assertEquals(2L, ((FlowFile) outputQueue.poll()).getAttribute("v"));
    }

    @Test
    @Timeout(60)
    void testValidateScriptCode() {
        component.setScriptCode(
            "function process(flowFile, context) {\n  return flowFile;\n}"
        );
        assertTrue(component.validateScriptCode());

        component.setScriptCode("function process(flowFile, context) {");
        assertFalse(component.validateScriptCode());

        component.setScriptCode("var value = 1;");
        assertFalse(component.validateScriptCode());
    }

    @Test
    @Timeout(60)
    void testExampleScriptsCompileAndExecute() throws Exception {
        JsScriptEngine engine = new JsScriptEngine();
        for (String script : List.of(
            JsScriptComponentExample.defaultScript(),
            JsScriptComponentExample.simpleAttributeScript(),
            JsScriptComponentExample.jsonDataProcessingScript(),
            JsScriptComponentExample.complexTransformationScript(),
            JsScriptComponentExample.addFieldWithMetadataScript()
        )) {
            engine.compileScript(script);
            assertTrue(script.contains("function process"));
        }

        FlowFile flowFile = new FlowFile();
        JSONArray records = new JSONArray();
        JSONObject record = new JSONObject();
        record.put("amount", 100.0);
        records.add(record);
        flowFile.setJsonArray(records);
        FlowFile output = engine.executeScript(
            JsScriptComponentExample.addFieldWithMetadataScript(),
            flowFile,
            new JsScriptContext(flowFile, component)
        );
        assertEquals(113.0, output.getJsonArray().getJSONObject(0).getDoubleValue("tax_amount"), 0.0001);
    }

    @Test
    @Timeout(60)
    void testSetJsonArrayRejectsNonArrayAndNullPassThrough() {
        component.setScriptCode(
            """
            function process(flowFile, context) {
                flowFile.setJsonArray({ a: 1 });
                return flowFile;
            }"""
        );
        FlowFile flowFile = new FlowFile();
        flowFile.setTextData("x");
        RuntimeException error = assertThrows(RuntimeException.class, () -> component.execute(flowFile));
        assertTrue(error.getMessage().contains("setJsonArray 参数必须是数组"));

        component.setScriptCode(
            "function process(flowFile, context) { flowFile.setTextData('changed'); return flowFile; }"
        );
        component.execute(flowFile);
        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        assertEquals("changed", result.getTextData());
        assertNull(result.getJsonArray());
    }

    @Test
    @Timeout(60)
    void testBasicEs6Syntax() {
        component.setScriptCode(
            """
            function process(flowFile, context) {
                const records = flowFile.getJsonArray() || [];
                const result = records.map(record => {
                    const copy = Object.assign({}, record);
                    copy.label = `id-${record.id}`;
                    return copy;
                });
                flowFile.setJsonArray(result);
                return flowFile;
            }"""
        );
        FlowFile flowFile = new FlowFile();
        JSONArray records = new JSONArray();
        JSONObject record = new JSONObject();
        record.put("id", 7);
        records.add(record);
        flowFile.setJsonArray(records);

        component.execute(flowFile);

        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        assertEquals("id-7", result.getJsonArray().getJSONObject(0).getString("label"));
    }

    @Test
    @Timeout(60)
    void testDecimalNumbersArePersistedAsNumbers() {
        component.setScriptCode(
            """
            function process(flowFile, context) {
                flowFile.setJsonArray([
                    { id: 1, score: parseFloat("95.5"), ratio: 0.25 }
                ]);
                return flowFile;
            }"""
        );
        FlowFile flowFile = new FlowFile();
        flowFile.setTextData("x");

        component.execute(flowFile);

        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        JSONObject record = result.getJsonArray().getJSONObject(0);
        assertTrue(record.get("score") instanceof Number, "score 应为数值类型，实际: " + record.get("score").getClass());
        assertTrue(record.get("ratio") instanceof Number, "ratio 应为数值类型，实际: " + record.get("ratio").getClass());
        assertEquals(95.5, record.getDoubleValue("score"), 0.0001);
        assertEquals(0.25, record.getDoubleValue("ratio"), 0.0001);
    }
}
