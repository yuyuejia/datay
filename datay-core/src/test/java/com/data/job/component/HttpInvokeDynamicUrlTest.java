package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.Connection;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * HttpInvoke URL 动态参数测试：使用本地 HTTP 服务验证按行字段替换 URL、Header 与 Body。
 */
public class HttpInvokeDynamicUrlTest {

    private HttpServer server;
    private final AtomicInteger requestCount = new AtomicInteger();
    private final List<String> requestedPaths = new ArrayList<>();
    private final List<String> requestedQueries = new ArrayList<>();
    private final List<JSONObject> requestBodies = new ArrayList<>();
    private final List<String> requestIds = new ArrayList<>();
    private final List<Long> requestTimestamps = new ArrayList<>();

    @BeforeEach
    public void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/items/", this::handleItem);
        server.createContext("/attr", this::handleAttribute);
        server.createContext("/echo", this::handleEcho);
        server.start();
    }

    @AfterEach
    public void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @Timeout(60000)
    public void shouldResolveRowFieldInUrlForEachRecord() throws Exception {
        HttpInvoke component = newComponent("/items/${id}", "GET");
        FlowFile input = new FlowFile();
        input.setJsonArray(rows(1, 2, 3));

        component.execute(input);

        assertEquals(List.of("/items/1", "/items/2", "/items/3"), requestedPaths);
        List<FlowFile> outputs = drainOutput(component);
        assertEquals(3, outputs.size());
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        for (int i = 0; i < outputs.size(); i++) {
            JSONObject object = outputs.get(i).getJsonObject();
            assertNotNull(object);
            assertEquals(i + 1, object.getIntValue("id"));
            assertEquals(i + 1, outputs.get(i).getAttribute("_httpRowIndex"));
            assertEquals(baseUrl + "/items/" + (i + 1), outputs.get(i).getAttribute("_httpUrl"));
        }
    }

    @Test
    @Timeout(60000)
    public void shouldWaitRequestIntervalBetweenPerRowRequests() throws Exception {
        HttpInvoke component = newComponent("/items/${id}", "GET");
        component.setRequestInterval(80L);
        FlowFile input = new FlowFile();
        input.setJsonArray(rows(1, 2, 3));

        component.execute(input);

        assertEquals(3, requestTimestamps.size());
        for (int i = 1; i < requestTimestamps.size(); i++) {
            long gapMillis = TimeUnit.NANOSECONDS.toMillis(requestTimestamps.get(i) - requestTimestamps.get(i - 1));
            assertTrue(gapMillis >= 60, "两次按行调用间隔过短: " + gapMillis + "ms");
        }
    }

    @Test
    @Timeout(60000)
    public void shouldResolveSingleJsonObjectFieldInUrl() throws Exception {
        HttpInvoke component = newComponent("/items/${id}", "GET");
        JSONObject row = new JSONObject();
        row.put("id", 42);
        FlowFile input = new FlowFile();
        input.setJsonObject(row);

        component.execute(input);

        assertEquals(List.of("/items/42"), requestedPaths);
        List<FlowFile> outputs = drainOutput(component);
        assertEquals(1, outputs.size());
        assertEquals(42, outputs.get(0).getJsonObject().getIntValue("id"));
    }

    @Test
    @Timeout(60000)
    public void shouldPreferRowFieldOverFlowFileAttribute() throws Exception {
        HttpInvoke component = newComponent("/items/${id}", "GET");
        FlowFile input = new FlowFile();
        input.setAttribute("id", 99);
        input.setJsonArray(rows(7));

        component.execute(input);

        assertEquals(List.of("/items/7"), requestedPaths);
    }

    @Test
    @Timeout(60000)
    public void shouldResolveNestedRowFieldInUrl() throws Exception {
        HttpInvoke component = newComponent("/items/${user.id}", "GET");
        JSONObject user = new JSONObject();
        user.put("id", 5);
        JSONObject row = new JSONObject();
        row.put("user", user);
        JSONArray records = new JSONArray();
        records.add(row);
        FlowFile input = new FlowFile();
        input.setJsonArray(records);

        component.execute(input);

        assertEquals(List.of("/items/5"), requestedPaths);
    }

    @Test
    @Timeout(60000)
    public void shouldNotRepeatRequestWhenUrlOnlyUsesAttributes() throws Exception {
        HttpInvoke component = newComponent("/attr?token=${authToken}", "GET");
        FlowFile input = new FlowFile();
        input.setAttribute("authToken", "abc");
        input.setJsonArray(rows(1, 2, 3));

        component.execute(input);

        assertEquals(1, requestCount.get());
        assertEquals(List.of("token=abc"), requestedQueries);
        assertEquals(1, drainOutput(component).size());
    }

    @Test
    @Timeout(60000)
    public void shouldUseAttrSyntaxWithoutPerRowProcessing() throws Exception {
        HttpInvoke component = newComponent("/attr?token=${attr:authToken}", "GET");
        FlowFile input = new FlowFile();
        input.setAttribute("authToken", "abc");
        JSONObject row = new JSONObject();
        row.put("authToken", "row-token");
        JSONArray records = new JSONArray();
        records.add(row);
        input.setJsonArray(records);

        component.execute(input);

        assertEquals(1, requestCount.get());
        assertEquals(List.of("token=abc"), requestedQueries);
    }

    @Test
    @Timeout(60000)
    public void shouldKeepSingleRequestForStaticUrlWithMultipleRows() throws Exception {
        HttpInvoke component = newComponent("/attr", "GET");
        FlowFile input = new FlowFile();
        input.setJsonArray(rows(1, 2, 3));

        component.execute(input);

        assertEquals(1, requestCount.get());
        assertEquals(1, drainOutput(component).size());
    }

    @Test
    @Timeout(60000)
    public void shouldResolveRowFieldsInHeadersAndBody() throws Exception {
        HttpInvoke component = newComponent("/echo", "POST");
        HashMap<String, String> headers = new HashMap<>();
        headers.put("X-Id", "${id}");
        component.setHeaders(headers);
        component.setBody("{\"id\":${id}}");
        FlowFile input = new FlowFile();
        input.setJsonArray(rows(11, 22));

        component.execute(input);

        assertEquals(2, requestCount.get());
        assertEquals(List.of("11", "22"), requestIds);
        assertEquals(2, requestBodies.size());
        assertEquals(11, requestBodies.get(0).getIntValue("id"));
        assertEquals(22, requestBodies.get(1).getIntValue("id"));
    }

    @Test
    @Timeout(60000)
    public void shouldFailWithClearMessageWhenUrlParameterCannotBeResolved() {
        HttpInvoke component = newComponent("/items/${missing}", "GET");
        FlowFile input = new FlowFile();
        input.setJsonArray(rows(1));

        RuntimeException exception = assertThrows(RuntimeException.class, () -> component.execute(input));

        assertTrue(exception.getMessage().contains("未解析的动态参数"));
    }

    private HttpInvoke newComponent(String path, String method) {
        HttpInvoke component = new HttpInvoke();
        ExecutionContext context = new ExecutionContext();
        context.setJobInstanceCode("test-instance");
        context.setJobCode("test-job");

        LinkedBlockingQueue<Object> outputQueue = new LinkedBlockingQueue<>();
        context.getConnections().put("http-node_sink", outputQueue);

        component.setContext(context);
        component.setTaskLogger(new TaskLogger("test-job", "test-instance"));
        component.setId("http-node");
        component.setName("HttpInvoke");
        component.setActiveThreads(new AtomicInteger(1));
        component.getOutput().add(new Connection("http-node", "sink", 0));

        component.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + path);
        component.setMethod(method);
        component.setHeaders(new HashMap<>());
        component.setTimeout(5000);
        return component;
    }

    private JSONArray rows(int... ids) {
        JSONArray rows = new JSONArray();
        for (int id : ids) {
            JSONObject row = new JSONObject();
            row.put("id", id);
            rows.add(row);
        }
        return rows;
    }

    @SuppressWarnings("unchecked")
    private List<FlowFile> drainOutput(HttpInvoke component) {
        LinkedBlockingQueue<Object> outputQueue = (LinkedBlockingQueue<Object>) component.getContext()
            .getConnections()
            .get("http-node_sink");
        List<FlowFile> outputs = new ArrayList<>();
        Object item;
        while ((item = outputQueue.poll()) != null) {
            outputs.add((FlowFile) item);
        }
        return outputs;
    }

    private void handleItem(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requestedPaths.add(path);
        requestCount.incrementAndGet();
        requestTimestamps.add(System.nanoTime());

        int id = Integer.parseInt(path.substring(path.lastIndexOf('/') + 1));
        JSONObject response = new JSONObject();
        response.put("id", id);
        response.put("name", "item-" + id);
        respond(exchange, response.toJSONString());
    }

    private void handleAttribute(HttpExchange exchange) throws IOException {
        requestCount.incrementAndGet();
        requestedQueries.add(exchange.getRequestURI().getQuery());

        JSONObject response = new JSONObject();
        response.put("ok", true);
        respond(exchange, response.toJSONString());
    }

    private void handleEcho(HttpExchange exchange) throws IOException {
        requestCount.incrementAndGet();
        requestIds.add(exchange.getRequestHeaders().getFirst("X-Id"));
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requestBodies.add(JSON.parseObject(body));

        JSONObject response = new JSONObject();
        response.put("ok", true);
        respond(exchange, response.toJSONString());
    }

    private void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
