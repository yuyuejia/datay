package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.Connection;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 全局变量跨组件验证：GlobalVariable 设置变量后，下游组件应能通过动态参数读取。
 */
public class GlobalVariableIntegrationTest extends ComponentTestBase {

    private HttpServer server;
    private final AtomicReference<String> authorizationHeader = new AtomicReference<>();

    @BeforeEach
    public void setUpServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/echo", exchange -> {
            authorizationHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    public void tearDownServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @Timeout(60000)
    public void shouldPassGlobalVariableToDownstreamHttpInvoke() throws Exception {
        // 模拟 ETLFlowTask 在组件工作线程中绑定任务上下文
        ExecutionContext.bindCurrent(context);
        try {
            GlobalVariable globalVariable = initGlobalVariable("token", "${access_token}");
            JSONObject authResponse = new JSONObject();
            authResponse.put("access_token", "abc123");
            FlowFile authFlowFile = new FlowFile();
            authFlowFile.setJsonObject(authResponse);

            globalVariable.execute(authFlowFile);

            HttpInvoke httpInvoke = new HttpInvoke();
            initComponent(httpInvoke, "http-node", "HttpInvoke");
            LinkedBlockingQueue<Object> outputQueue = new LinkedBlockingQueue<>();
            context.getConnections().put("http-node_sink", outputQueue);
            httpInvoke.getOutput().add(new Connection("http-node", "sink", 0));

            HashMap<String, String> headers = new HashMap<>();
            headers.put("Authorization", "Bearer ${token}");
            httpInvoke.setHeaders(headers);
            httpInvoke.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/echo");
            httpInvoke.setMethod("GET");
            httpInvoke.setTimeout(5000);

            httpInvoke.execute(new FlowFile());

            assertEquals("Bearer abc123", authorizationHeader.get());
            assertNotNull(outputQueue.poll());
        } finally {
            ExecutionContext.unbindCurrent();
        }
    }

    @Test
    @Timeout(60000)
    public void shouldPassGlobalVariableToDownstreamGenerateFlowFile() {
        GlobalVariable globalVariable = initGlobalVariable("token", "${access_token}");
        JSONObject authResponse = new JSONObject();
        authResponse.put("access_token", "gen-token");
        FlowFile authFlowFile = new FlowFile();
        authFlowFile.setJsonObject(authResponse);
        globalVariable.execute(authFlowFile);

        GenerateFlowFile generateFlowFile = new GenerateFlowFile();
        initComponent(generateFlowFile, "gen", "GenerateFlowFile");
        LinkedBlockingQueue<Object> outputQueue = new LinkedBlockingQueue<>();
        context.getConnections().put("gen_sink", outputQueue);
        generateFlowFile.getOutput().add(new Connection("gen", "sink", 0));
        generateFlowFile.setDataFormat("TEXT");
        generateFlowFile.setInputData("Authorization: Bearer ${token}");

        generateFlowFile.execute(createStartFlowFile());

        FlowFile output = (FlowFile) outputQueue.poll();
        assertNotNull(output);
        assertEquals("Authorization: Bearer gen-token", output.getTextData());
    }

    private GlobalVariable initGlobalVariable(String name, String value) {
        GlobalVariable component = new GlobalVariable();
        initComponent(component, "global-variable", "GlobalVariable");
        component.setVariables(List.of(Map.of("name", name, "value", value)));
        return component;
    }
}
