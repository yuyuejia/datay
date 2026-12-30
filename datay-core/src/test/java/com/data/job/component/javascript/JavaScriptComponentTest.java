package com.data.job.component.javascript;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.Component.ComponentType;
import com.data.job.Connection;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class JavaScriptComponentTest {

    private static final String COMPONENT_ID = "test-javascript";
    private static final String SINK_ID = "test-sink";

    private JavaScriptComponent component;
    private ExecutionContext context;
    private LinkedBlockingQueue<Object> outputQueue;

    @BeforeEach
    public void setUp() {
        component = new JavaScriptComponent();

        context = new ExecutionContext();
        context.setJobInstanceCode("test-instance");
        context.setJobCode("test-job");

        component.setContext(context);
        component.setTaskLogger(new TaskLogger("test-job", "test-instance"));
        component.setId(COMPONENT_ID);
        component.setName("JavaScriptComponent");
        component.setActiveThreads(new AtomicInteger(1));

        component.setOutput(List.of(new Connection(COMPONENT_ID, SINK_ID, 0)));
        outputQueue = new LinkedBlockingQueue<>();
        context.getConnections().put(COMPONENT_ID + "_" + SINK_ID, outputQueue);
    }

    @Test
    @Timeout(60000)
    public void testComponentType() {
        assertEquals(ComponentType.OPERATOR, component.getType());
    }

    @Test
    @Timeout(60000)
    public void testDefaultScriptProcessesJsonArrayForInsert() throws Exception {
        FlowFile flowFile = new FlowFile();
        JSONArray records = new JSONArray();
        JSONObject record = new JSONObject();
        record.put("order_amount", 100.0);
        records.add(record);
        flowFile.setJsonArray(records);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "INSERT");

        component.execute(flowFile);

        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        assertNotNull(result.getJsonArray());
        assertTrue(result.getJsonArray().getJSONObject(0).getBooleanValue("processed"));
    }

    @Test
    @Timeout(60000)
    public void testDefaultScriptHandlesUpdateBeforeRecord() throws Exception {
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
    }

    @Test
    @Timeout(60000)
    public void testCustomJsonScript() throws Exception {
        component.setScriptCode(
            "import com.data.job.FlowFile;\n" +
                "import com.data.job.component.javascript.ScriptContext.LogFunction;\n" +
                "import com.alibaba.fastjson2.JSONObject;\n" +
                "import java.util.Map;\n\n" +
                "public class UserScript {\n" +
                "    public FlowFile process(FlowFile flowFile, Map<String, Object> context) {\n" +
                "        LogFunction log = (LogFunction) context.get(\"log\");\n" +
                "        if (flowFile.getJsonObject() != null) {\n" +
                "            flowFile.getJsonObject().put(\"processed\", true);\n" +
                "            log.info(\"json object processed\");\n" +
                "        }\n" +
                "        return flowFile;\n" +
                "    }\n" +
                "}"
        );

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonObject(new JSONObject());
        component.execute(flowFile);

        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        assertTrue(result.getJsonObject().getBooleanValue("processed"));
    }

    @Test
    @Timeout(60000)
    public void testInvalidScriptFailsTask() {
        component.setScriptCode("this is not valid java code");

        FlowFile flowFile = new FlowFile();
        flowFile.setTextData("hello");
        assertThrows(RuntimeException.class, () -> component.execute(flowFile));
    }

    @Test
    @Timeout(60)
    public void testConcurrentFirstExecutionCompilesOnceAndRunsInParallel() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        JavaScriptEngine engine = new JavaScriptEngine(new ScriptBytecodeCache(1, 65536)) {
            @Override
            public Map<String, byte[]> compileScriptClasses(String className, String javaCode) throws Exception {
                compilations.incrementAndGet();
                return super.compileScriptClasses(className, javaCode);
            }
        };
        String script = """
            import com.data.job.FlowFile;
            import java.util.Map;
            import java.util.concurrent.CountDownLatch;
            import java.util.concurrent.TimeUnit;

            public class UserScript {
                public FlowFile process(FlowFile flowFile, Map<String, Object> context) throws InterruptedException {
                    CountDownLatch enteredProcess = (CountDownLatch) context.get("enteredProcess");
                    enteredProcess.countDown();
                    if (!enteredProcess.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Both workers must enter process concurrently");
                    }
                    flowFile.setAttribute("processedRequest", context.get("request"));
                    return flowFile;
                }
            }
            """;
        List<String> requests = List.of("first", "second");
        List<FlowFile> inputs = new ArrayList<>();
        List<Future<FlowFile>> results = new ArrayList<>();
        CyclicBarrier start = new CyclicBarrier(requests.size());
        CountDownLatch enteredProcess = new CountDownLatch(requests.size());
        ExecutorService workers = Executors.newFixedThreadPool(requests.size());
        try {
            for (String request : requests) {
                FlowFile input = new FlowFile();
                inputs.add(input);
                ScriptContext scriptContext = new ScriptContext(input, component);
                scriptContext.getContext().put("request", request);
                scriptContext.getContext().put("enteredProcess", enteredProcess);
                results.add(workers.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return engine.executeScript("UserScript", script, input, scriptContext);
                }));
            }

            for (int i = 0; i < results.size(); i++) {
                FlowFile output = results.get(i).get(30, TimeUnit.SECONDS);
                assertSame(inputs.get(i), output);
                assertEquals(requests.get(i), output.getAttribute("processedRequest"));
            }
            assertEquals(1, compilations.get());
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    @Timeout(60)
    public void testConcurrentEnginesReuseBytecodeButIsolateScriptState() throws Exception {
        ScriptBytecodeCache cache = new ScriptBytecodeCache(1, 65536);
        AtomicInteger compilations = new AtomicInteger();
        class Engine extends JavaScriptEngine {
            Engine() {
                super(cache);
            }

            @Override
            public Map<String, byte[]> compileScriptClasses(String name, String source) throws Exception {
                compilations.incrementAndGet();
                return super.compileScriptClasses(name, source);
            }
        }
        String source = """
            import com.data.job.FlowFile;
            import java.util.Map;
            public class UserScript {
                private static int shared;
                private int local;
                static class Helper { static String value() { return "old"; } }
                public FlowFile process(FlowFile f, Map<String, Object> ctx) {
                    f.setAttribute("state", (++shared) + "/" + (++local));
                    if (local > 1) f.setAttribute("late", Helper.value());
                    return f;
                }
            }
            """;
        Engine first = new Engine();
        Engine second = new Engine();
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            List<Future<FlowFile>> results = new ArrayList<>();
            for (Engine engine : List.of(first, second)) {
                results.add(workers.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return runScript(engine, source);
                }));
            }
            for (Future<FlowFile> result : results) {
                assertEquals("1/1", result.get().getAttribute("state"));
            }
        } finally {
            workers.shutdownNow();
        }
        assertEquals("1/1", runScript(new Engine(), source).getAttribute("state"));
        assertEquals(1, compilations.get());

        // 显式编译不读写运行缓存，其返回值也不能修改已缓存的字节码。
        new Engine().compileScript("UserScript", source)[0] = 0;
        assertEquals("1/1", runScript(new Engine(), source).getAttribute("state"));
        assertEquals(2, compilations.get());

        // 更新脚本淘汰旧版本后，正在运行的引擎仍可首次加载旧版本的辅助类。
        String updated = source.replace("old", "new");
        Engine next = new Engine();
        runScript(next, updated);
        assertEquals("new", runScript(next, updated).getAttribute("late"));
        FlowFile previous = runScript(first, source);
        assertEquals("2/2", previous.getAttribute("state"));
        assertEquals("old", previous.getAttribute("late"));
        assertEquals(3, compilations.get());
    }

    private FlowFile runScript(JavaScriptEngine engine, String source) throws Exception {
        FlowFile input = new FlowFile();
        return engine.executeScript("UserScript", source, input, new ScriptContext(input, component));
    }

    @Test
    @Timeout(60)
    public void testMissingProcessMethodDoesNotCachePartialInitialization() throws Exception {
        JavaScriptEngine engine = new JavaScriptEngine();
        FlowFile input = new FlowFile();
        ScriptContext scriptContext = new ScriptContext(input, component);

        assertThrows(NoSuchMethodException.class, () ->
            engine.executeScript("UserScript", "public class UserScript {}", input, scriptContext)
        );

        FlowFile output = engine.executeScript("UserScript", JavaScriptComponentExample.simpleAttributeScript(), input, scriptContext);
        assertSame(input, output);
        assertEquals(COMPONENT_ID, output.getAttribute("processor_id"));
    }

    @Test
    @Timeout(60000)
    public void testExampleScriptsCompile() throws Exception {
        JavaScriptEngine engine = new JavaScriptEngine();
        engine.compileScript("UserScript", JavaScriptComponentExample.simpleAttributeScript());
        engine.compileScript("UserScript", JavaScriptComponentExample.jsonDataProcessingScript());
        engine.compileScript("UserScript", JavaScriptComponentExample.complexTransformationScript());
        engine.compileScript("UserScript", JavaScriptComponentExample.addFieldWithMetadataScript());
    }

    @Test
    @Timeout(60000)
    public void testSwitchOnEnumScriptExecutes() throws Exception {
        // 回归：switch-on-enum 会生成辅助类 UserScript$1，必须与主类一同加载，
        // 否则运行时抛 NoClassDefFoundError: UserScript$1。
        component.setScriptCode(JavaScriptComponentExample.complexTransformationScript());

        FlowFile flowFile = new FlowFile();
        JSONArray records = new JSONArray();
        records.add(new JSONObject());
        flowFile.setJsonArray(records);

        component.execute(flowFile);

        FlowFile result = (FlowFile) outputQueue.poll();
        assertNotNull(result);
        assertNotNull(result.getJsonArray());
    }

    @Test
    @Timeout(60000)
    public void testValidateJavaCode() {
        component.setScriptCode(
            "import com.data.job.FlowFile;\n" +
                "import java.util.Map;\n" +
                "public class UserScript {\n" +
                "    public FlowFile process(FlowFile flowFile, Map<String, Object> context) {\n" +
                "        return flowFile;\n" +
                "    }\n" +
                "}"
        );
        assertTrue(component.validateJavaCode());
    }
}
