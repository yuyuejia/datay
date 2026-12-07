package com.data.ai.embedding;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * OpenAI 兼容的 {@code /embeddings} 客户端。
 *
 * <p>支持批量请求、失败重试、429/5xx 退避、维度校验与可选 L2 归一化。
 * 适用于 OpenAI / 通义千问 / 智谱 / Ollama 等服务；DeepSeek 默认不提供 embeddings 接口。
 */
public class OpenAiEmbeddingClient implements EmbeddingClient, AutoCloseable {

    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final int batchSize;
    private final int retryCount;
    private final int retryIntervalMillis;
    private final boolean normalize;
    private final OkHttpClient httpClient;

    private volatile int dimensions;

    public OpenAiEmbeddingClient(String baseUrl, String apiKey, String model, int timeoutSeconds) {
        EmbeddingClientConfig config = new EmbeddingClientConfig();
        config.setBaseUrl(baseUrl);
        config.setApiKey(apiKey);
        config.setModel(model);
        config.setTimeoutSeconds(timeoutSeconds);
        this.baseUrl = config.getBaseUrl();
        this.apiKey = config.getApiKey();
        this.model = config.getModel();
        this.batchSize = 64;
        this.retryCount = 1;
        this.retryIntervalMillis = 1000;
        this.normalize = false;
        this.dimensions = 0;
        int timeout = timeoutSeconds > 0 ? timeoutSeconds : 60;
        this.httpClient = buildHttpClient(timeout);
    }

    public OpenAiEmbeddingClient(EmbeddingClientConfig config) {
        EmbeddingClientConfig source = config == null ? new EmbeddingClientConfig() : config;
        this.baseUrl = source.getBaseUrl();
        this.apiKey = source.getApiKey();
        this.model = source.getModel();
        this.batchSize = Math.max(1, source.getBatchSize());
        this.retryCount = Math.max(1, source.getRetryCount());
        this.retryIntervalMillis = Math.max(0, source.getRetryIntervalMillis());
        this.normalize = source.isNormalize();
        this.dimensions = Math.max(0, source.getDimensions());
        int timeout = source.getTimeoutSeconds() > 0 ? source.getTimeoutSeconds() : 60;
        this.httpClient = buildHttpClient(timeout);
    }

    private static OkHttpClient buildHttpClient(int timeoutSeconds) {
        return new OkHttpClient.Builder()
            .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .build();
    }

    @Override
    public String provider() {
        return "openai";
    }

    @Override
    public int dimensions() {
        return dimensions;
    }

    @Override
    public boolean available() {
        return baseUrl != null && !baseUrl.isBlank();
    }

    @Override
    public float[] embed(String text) {
        List<float[]> vectors = embedAll(List.of(text == null ? "" : text));
        return vectors.isEmpty() ? new float[0] : vectors.get(0);
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
        List<float[]> result = new ArrayList<>();
        if (texts == null || texts.isEmpty()) {
            return result;
        }
        for (int start = 0; start < texts.size(); start += batchSize) {
            List<String> batch = texts.subList(start, Math.min(start + batchSize, texts.size()));
            result.addAll(requestChunk(batch));
        }
        return result;
    }

    private List<float[]> requestChunk(List<String> batch) {
        JSONObject payload = new JSONObject();
        payload.put("model", model);
        payload.put("input", batch);

        Request.Builder builder = new Request.Builder()
            .url(resolveEndpoint())
            .header("Content-Type", "application/json")
            .post(RequestBody.create(payload.toJSONString(), JSON_TYPE));
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        Request request = builder.build();

        Exception last = null;
        for (int attempt = 0; attempt < retryCount; attempt++) {
            try (Response response = httpClient.newCall(request).execute()) {
                String body = response.body() == null ? "" : response.body().string();
                if (response.isSuccessful()) {
                    return parse(body, batch.size());
                }
                if (!retryable(response.code()) || attempt + 1 >= retryCount) {
                    throw new IllegalStateException(
                        "Embedding 请求失败，状态码 " + response.code() + "，响应：" + truncate(body)
                    );
                }
                last = new IllegalStateException("Embedding 请求失败，状态码 " + response.code());
            } catch (IOException e) {
                last = e;
                if (attempt + 1 >= retryCount) {
                    throw new IllegalStateException("调用 Embedding 服务失败: " + e.getMessage(), e);
                }
            }
            sleep(attempt);
        }
        throw new IllegalStateException("调用 Embedding 服务失败: " + (last == null ? "未知错误" : last.getMessage()), last);
    }

    private void sleep(int attempt) {
        if (retryIntervalMillis <= 0) {
            return;
        }
        try {
            Thread.sleep((long) retryIntervalMillis * (attempt + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Embedding 调用被中断", e);
        }
    }

    private static boolean retryable(int statusCode) {
        return statusCode == 429 || statusCode >= 500;
    }

    private List<float[]> parse(String body, int expected) {
        JSONObject root = JSON.parseObject(body);
        JSONArray data = root == null ? null : root.getJSONArray("data");
        if (data == null || data.isEmpty()) {
            throw new IllegalStateException("Embedding 返回内容为空：" + truncate(body));
        }
        List<float[]> ordered = new ArrayList<>();
        for (int i = 0; i < expected; i++) {
            ordered.add(null);
        }
        for (int i = 0; i < data.size(); i++) {
            JSONObject item = data.getJSONObject(i);
            JSONArray values = item.getJSONArray("embedding");
            if (values == null) {
                continue;
            }
            float[] vector = new float[values.size()];
            for (int j = 0; j < values.size(); j++) {
                vector[j] = values.getFloatValue(j);
            }
            if (normalize) {
                l2Normalize(vector);
            }
            if (dimensions > 0 && vector.length != dimensions) {
                throw new IllegalStateException(
                    "Embedding 维度不一致：期望 " + dimensions + "，实际 " + vector.length
                );
            }
            if (dimensions == 0) {
                dimensions = vector.length;
            }
            int index = item.getIntValue("index", i);
            if (index >= 0 && index < ordered.size()) {
                ordered.set(index, vector);
            } else {
                ordered.add(vector);
            }
        }
        List<float[]> result = new ArrayList<>();
        for (float[] vector : ordered) {
            if (vector != null) {
                result.add(vector);
            }
        }
        if (result.size() != expected) {
            throw new IllegalStateException(
                "Embedding 返回数量不足：期望 " + expected + "，实际 " + result.size()
            );
        }
        return result;
    }

    private String resolveEndpoint() {
        String base = baseUrl == null ? "" : baseUrl;
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.endsWith("/embeddings")) {
            return base;
        }
        return base + "/embeddings";
    }

    private static void l2Normalize(float[] vector) {
        double sum = 0;
        for (float value : vector) {
            sum += (double) value * value;
        }
        if (sum <= 0) {
            return;
        }
        float norm = (float) Math.sqrt(sum);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= norm;
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 300 ? value.substring(0, 300) + "..." : value;
    }

    @Override
    public void close() {
        httpClient.connectionPool().evictAll();
        httpClient.dispatcher().executorService().shutdown();
    }
}
