package com.data.datafusion.service.etl;

import com.data.datafusion.ai.embedding.EmbeddingConfig;
import com.data.datafusion.ai.embedding.EmbeddingConfigService;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 「文本向量化」组件翻译器。
 *
 * <p>设计器侧只配置文本字段、向量字段、批大小等业务参数；Embedding 服务地址、
 * API Key、模型、超时与重试参数统一从「服务配置 · 向量化」读取并注入任务定义，
 * 避免在任务 JSON 中暴露密钥。
 */
@Component
public class EmbeddingNodeTranslator implements ETLNodeTranslator {

    public static final String COMPONENT_TYPE = "EmbeddingComponent";
    public static final String TARGET_COMPONENT = "EmbeddingComponent";

    private final EmbeddingConfigService embeddingConfigService;

    public EmbeddingNodeTranslator(EmbeddingConfigService embeddingConfigService) {
        this.embeddingConfigService = embeddingConfigService;
    }

    @Override
    public String supportedType() {
        return COMPONENT_TYPE;
    }

    @Override
    public void translate(ETLNodeTranslationContext context) {
        EmbeddingConfig config = embeddingConfigService.getConfig();
        if (!config.isConfigured()) {
            throw new IllegalStateException("未配置向量化服务，请在「服务配置 · 向量化」中设置 Embedding 接口地址");
        }

        Map<String, Object> unit = context.getUnit();
        unit.put(".name", TARGET_COMPONENT);
        unit.put("baseUrl", config.getBaseUrl());
        unit.put("apiKey", config.getApiKey());
        unit.put("model", config.getModel());
        unit.put("dimensions", config.getDimensions());
        unit.put("timeoutSeconds", config.getTimeoutSeconds());
        unit.put("retryCount", config.getRetryCount());
        unit.put("retryIntervalMillis", config.getRetryIntervalMillis());
    }
}
