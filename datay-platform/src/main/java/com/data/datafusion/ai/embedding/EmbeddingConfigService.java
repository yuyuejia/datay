package com.data.datafusion.ai.embedding;

import com.data.ai.embedding.EmbeddingClientConfig;
import com.data.ai.embedding.OpenAiEmbeddingClient;
import com.data.datafusion.ai.llm.LlmConfig;
import com.data.datafusion.ai.llm.LlmConfigService;
import com.data.datafusion.domain.ServiceConfig;
import com.data.datafusion.repository.ServiceConfigRepository;
import com.data.datafusion.security.TenantContext;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Embedding 服务配置。
 *
 * <p>配置按「租户级覆盖、系统级兜底」解析：
 * <ul>
 *     <li>租户级：{@code dp_service_config} 的 {@code embedding} 分组；</li>
 *     <li>系统级：{@code datay.ai.embedding.*}；</li>
 *     <li>base-url / api-key 仍为空时，回退大模型配置，便于复用同一供应商密钥。</li>
 * </ul>
 */
@Service
public class EmbeddingConfigService {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingConfigService.class);

    public static final String CONFIG_GROUP = "embedding";
    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_BASE_URL = "base-url";
    public static final String KEY_API_KEY = "api-key";
    public static final String KEY_MODEL = "model";
    public static final String KEY_DIMENSIONS = "dimensions";
    public static final String KEY_TIMEOUT_SECONDS = "timeout-seconds";
    public static final String KEY_BATCH_SIZE = "batch-size";
    public static final String KEY_RETRY_COUNT = "retry-count";
    public static final String KEY_RETRY_INTERVAL_MILLIS = "retry-interval-millis";

    private final ServiceConfigRepository serviceConfigRepository;
    private final AiEmbeddingProperties defaults;
    private final LlmConfigService llmConfigService;

    public EmbeddingConfigService(
        ServiceConfigRepository serviceConfigRepository,
        AiEmbeddingProperties defaults,
        LlmConfigService llmConfigService
    ) {
        this.serviceConfigRepository = serviceConfigRepository;
        this.defaults = defaults;
        this.llmConfigService = llmConfigService;
    }

    @Transactional(readOnly = true)
    public EmbeddingConfig getConfig() {
        LlmConfig llm = llmConfigService.getConfig();
        EmbeddingConfig config = new EmbeddingConfig();
        config.setEnabled(getBoolean(KEY_ENABLED, defaults.isEnabled()));
        config.setBaseUrl(firstNonBlank(getString(KEY_BASE_URL, null), defaults.getBaseUrl(), llm.getBaseUrl()));
        config.setApiKey(firstNonBlank(getString(KEY_API_KEY, null), defaults.getApiKey(), llm.getApiKey()));
        config.setModel(firstNonBlank(getString(KEY_MODEL, null), defaults.getModel(), "text-embedding-3-small"));
        config.setDimensions(getInt(KEY_DIMENSIONS, defaults.getDimensions()));
        config.setTimeoutSeconds(getInt(KEY_TIMEOUT_SECONDS, defaults.getTimeoutSeconds()));
        config.setBatchSize(getInt(KEY_BATCH_SIZE, defaults.getBatchSize()));
        config.setRetryCount(getInt(KEY_RETRY_COUNT, defaults.getRetryCount()));
        config.setRetryIntervalMillis(getInt(KEY_RETRY_INTERVAL_MILLIS, defaults.getRetryIntervalMillis()));
        return config;
    }

    /**
     * 获取界面展示配置：沿用系统级 API Key 时不返回该密钥。
     */
    @Transactional(readOnly = true)
    public EmbeddingConfig getConfigForDisplay() {
        EmbeddingConfig config = getConfig();
        if (findTenantItem(KEY_API_KEY).map(ServiceConfig::getDfValue).filter(v -> v != null && !v.isEmpty()).isEmpty()) {
            config.setApiKey("");
        }
        return config;
    }

    @Transactional
    public void saveConfig(EmbeddingConfig config) {
        saveItem(KEY_ENABLED, String.valueOf(config.isEnabled()));
        saveItem(KEY_BASE_URL, config.getBaseUrl() != null ? config.getBaseUrl() : "");
        saveItem(KEY_API_KEY, config.getApiKey() != null ? config.getApiKey() : "");
        saveItem(KEY_MODEL, config.getModel() != null ? config.getModel() : "");
        saveItem(KEY_DIMENSIONS, String.valueOf(config.getDimensions()));
        saveItem(KEY_TIMEOUT_SECONDS, String.valueOf(config.getTimeoutSeconds()));
        saveItem(KEY_BATCH_SIZE, String.valueOf(config.getBatchSize()));
        saveItem(KEY_RETRY_COUNT, String.valueOf(config.getRetryCount()));
        saveItem(KEY_RETRY_INTERVAL_MILLIS, String.valueOf(config.getRetryIntervalMillis()));
    }

    public void updateAndReload(EmbeddingConfig config) {
        saveConfig(config);
    }

    /**
     * 使用当前配置发起一次最小 Embedding 请求。
     */
    public Map<String, Object> testConnection() {
        EmbeddingConfig config = getConfig();
        if (!config.isConfigured()) {
            throw new IllegalStateException("未配置 Embedding 服务地址");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        try (OpenAiEmbeddingClient client = buildClient(config)) {
            float[] vector = client.embed("ping");
            result.put("dimensions", vector == null ? 0 : vector.length);
            result.put("model", config.getModel());
            return result;
        }
    }

    public OpenAiEmbeddingClient buildClient(EmbeddingConfig config) {
        EmbeddingClientConfig clientConfig = new EmbeddingClientConfig();
        clientConfig.setBaseUrl(config.getBaseUrl());
        clientConfig.setApiKey(config.getApiKey());
        clientConfig.setModel(config.getModel());
        clientConfig.setDimensions(config.getDimensions());
        clientConfig.setTimeoutSeconds(config.getTimeoutSeconds());
        clientConfig.setBatchSize(config.getBatchSize());
        clientConfig.setRetryCount(config.getRetryCount());
        clientConfig.setRetryIntervalMillis(config.getRetryIntervalMillis());
        return new OpenAiEmbeddingClient(clientConfig);
    }

    private String getString(String key, String defaultValue) {
        return findTenantItem(key)
            .map(ServiceConfig::getDfValue)
            .filter(v -> v != null && !v.isEmpty())
            .orElse(defaultValue);
    }

    private boolean getBoolean(String key, boolean defaultValue) {
        String value = getString(key, null);
        return value == null ? defaultValue : Boolean.parseBoolean(value.trim());
    }

    private int getInt(String key, int defaultValue) {
        String value = getString(key, null);
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private void saveItem(String key, String value) {
        Long tenantId = TenantContext.getTenantId();
        String tenant = tenantId == null ? null : String.valueOf(tenantId);
        Optional<ServiceConfig> existing = findTenantItem(key);
        ServiceConfig item;
        if (existing.isPresent()) {
            item = existing.get();
            item.setDfValue(value);
        } else {
            item = new ServiceConfig();
            item.setDfGroup(CONFIG_GROUP);
            item.setDfKey(key);
            item.setDfValue(value);
            item.setCreateTime(ZonedDateTime.now());
            if (tenant != null) {
                item.setTenantId(tenant);
            }
        }
        serviceConfigRepository.save(item);
    }

    private Optional<ServiceConfig> findTenantItem(String key) {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            return serviceConfigRepository.findByDfGroupAndDfKey(CONFIG_GROUP, key);
        }
        return serviceConfigRepository.findByDfGroupAndDfKeyAndTenantId(CONFIG_GROUP, key, String.valueOf(tenantId));
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }
}
