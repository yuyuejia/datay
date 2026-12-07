package com.data.datafusion.ai.embedding;

/**
 * Embedding 服务配置。
 *
 * <p>由 {@link EmbeddingConfigService} 从 {@code dp_service_config} 的 {@code embedding} 分组读写，
 * 未配置项回退到 {@link AiEmbeddingProperties} 与大模型配置。
 */
public class EmbeddingConfig {

    private boolean enabled = true;
    private String baseUrl;
    private String apiKey;
    private String model = "text-embedding-3-small";
    private int dimensions = 0;
    private int timeoutSeconds = 60;
    private int batchSize = 64;
    private int retryCount = 2;
    private int retryIntervalMillis = 1000;

    public boolean isConfigured() {
        return enabled && baseUrl != null && !baseUrl.isBlank();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public int getDimensions() {
        return dimensions;
    }

    public void setDimensions(int dimensions) {
        this.dimensions = dimensions;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public int getRetryCount() {
        return retryCount;
    }

    public void setRetryCount(int retryCount) {
        this.retryCount = retryCount;
    }

    public int getRetryIntervalMillis() {
        return retryIntervalMillis;
    }

    public void setRetryIntervalMillis(int retryIntervalMillis) {
        this.retryIntervalMillis = retryIntervalMillis;
    }
}
