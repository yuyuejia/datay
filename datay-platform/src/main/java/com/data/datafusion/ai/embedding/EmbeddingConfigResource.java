package com.data.datafusion.ai.embedding;

import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Embedding 服务配置接口。
 */
@RestController
@RequestMapping("/api/ai/embedding/config")
public class EmbeddingConfigResource {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingConfigResource.class);

    private final EmbeddingConfigService configService;

    public EmbeddingConfigResource(EmbeddingConfigService configService) {
        this.configService = configService;
    }

    @GetMapping("")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_TENANT_ADMIN')")
    public ResponseEntity<EmbeddingConfig> getConfig() {
        return ResponseEntity.ok(configService.getConfigForDisplay());
    }

    @PostMapping("")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_TENANT_ADMIN')")
    public ResponseEntity<Map<String, Object>> updateConfig(@RequestBody EmbeddingConfig config) {
        LOG.info("REST request to update embedding config: baseUrl={}, model={}", config.getBaseUrl(), config.getModel());
        try {
            configService.updateAndReload(config);
            Map<String, Object> result = new HashMap<>();
            result.put("success", true);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            LOG.error("Failed to update embedding config", e);
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("error", e.getMessage());
            return ResponseEntity.internalServerError().body(error);
        }
    }

    @GetMapping("/test")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_TENANT_ADMIN')")
    public ResponseEntity<Map<String, Object>> testConfig() {
        Map<String, Object> result = new HashMap<>();
        try {
            result.put("success", true);
            result.putAll(configService.testConnection());
        } catch (Exception e) {
            LOG.error("Failed to test embedding config", e);
            result.put("success", false);
            result.put("error", e.getMessage());
        }
        return ResponseEntity.ok(result);
    }
}
