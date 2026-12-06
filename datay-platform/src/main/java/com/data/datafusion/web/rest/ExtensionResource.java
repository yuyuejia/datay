package com.data.datafusion.web.rest;

import com.data.datafusion.extension.DataYModule;
import com.data.datafusion.extension.FeatureGate;
import com.data.datafusion.module.ModuleRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 扩展诊断与特性端点。
 *
 * <p>{@code /api/modules} 返回当前装配的模块；{@code /api/features} 返回当前版本、
 * License 状态和特性开关，供前端过滤菜单/路由。</p>
 */
@RestController
@RequestMapping("/api")
public class ExtensionResource {

    private static final Logger LOG = LoggerFactory.getLogger(ExtensionResource.class);

    private final ModuleRegistry moduleRegistry;

    public ExtensionResource(ModuleRegistry moduleRegistry) {
        this.moduleRegistry = moduleRegistry;
    }

    @GetMapping("/modules")
    public ResponseEntity<Map<String, Object>> modules() {
        LOG.debug("REST request to get DataY module diagnostics");
        return ResponseEntity.ok(moduleRegistry.diagnostics());
    }

    @GetMapping("/features")
    public ResponseEntity<Map<String, Object>> features() {
        LOG.debug("REST request to get DataY feature state");
        FeatureGate gate = moduleRegistry.featureGate();
        Map<String, Boolean> features = new LinkedHashMap<>();
        for (DataYModule module : moduleRegistry.modules()) {
            module.features().forEach(feature -> features.put(feature, gate.isEnabled(feature)));
        }
        features.putAll(gate.features());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("edition", gate.edition());
        body.put("status", gate.status());
        body.put("expiresAt", gate.expiresAt());
        body.put("features", features);
        body.put("limits", gate.limits());
        return ResponseEntity.ok(body);
    }
}
