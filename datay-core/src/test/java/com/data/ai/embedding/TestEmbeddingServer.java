package com.data.ai.embedding;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 测试用 OpenAI 兼容 Embedding 服务。
 */
public class TestEmbeddingServer implements AutoCloseable {

    private final HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final List<Integer> batchSizes = Collections.synchronizedList(new ArrayList<>());
    private volatile int dimension = 4;
    private volatile int failFirst = 0;
    private volatile float[] fixedVector;
    private volatile String lastAuthorization;

    public TestEmbeddingServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            requests.incrementAndGet();
            lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JSONObject request = JSONObject.parseObject(body);
            JSONArray input = request.getJSONArray("input");
            int size = input == null ? 0 : input.size();
            batchSizes.add(size);

            if (failFirst > 0) {
                failFirst--;
                byte[] error = "server error".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(500, error.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(error);
                }
                return;
            }

            JSONArray data = new JSONArray();
            for (int i = 0; i < size; i++) {
                JSONObject item = new JSONObject();
                item.put("index", i);
                JSONArray vector = new JSONArray();
                if (fixedVector != null) {
                    for (float value : fixedVector) {
                        vector.add(value);
                    }
                } else {
                    for (int d = 0; d < dimension; d++) {
                        vector.add((float) (i + 1 + d));
                    }
                }
                item.put("embedding", vector);
                data.add(item);
            }
            // 反转顺序，验证客户端按 index 还原
            Collections.reverse(data);
            JSONObject response = new JSONObject();
            response.put("data", data);
            byte[] bytes = response.toJSONString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    public int requests() {
        return requests.get();
    }

    public List<Integer> batchSizes() {
        return batchSizes;
    }

    public String lastAuthorization() {
        return lastAuthorization;
    }

    public void setDimension(int dimension) {
        this.dimension = dimension;
    }

    public void setFailFirst(int failFirst) {
        this.failFirst = failFirst;
    }

    public void setFixedVector(float[] fixedVector) {
        this.fixedVector = fixedVector;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
