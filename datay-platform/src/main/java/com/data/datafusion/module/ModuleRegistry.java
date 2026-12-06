package com.data.datafusion.module;

import com.data.datafusion.extension.DataYModule;
import com.data.datafusion.extension.FeatureGate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 模块注册中心。收集容器内所有 {@link DataYModule}，提供模块清单、特性清单和启动诊断。
 *
 * <p>外部模块通过 Spring 自动配置注册 {@link DataYModule} Bean，本类不需要任何中心化改动。</p>
 */
@Service
public class ModuleRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(ModuleRegistry.class);

    private final List<DataYModule> modules;

    private final FeatureGate featureGate;

    public ModuleRegistry(List<DataYModule> modules, FeatureGate featureGate) {
        List<DataYModule> sorted = new ArrayList<>(modules == null ? List.of() : modules);
        sorted.sort(Comparator.comparingInt(DataYModule::order).thenComparing(DataYModule::id));
        this.modules = List.copyOf(sorted);
        this.featureGate = featureGate;
        LOG.info(
            "DataY modules registered: {} (edition={}, status={})",
            this.modules.stream().map(DataYModule::id).toList(),
            featureGate.edition(),
            featureGate.status()
        );
    }

    public List<DataYModule> modules() {
        return modules;
    }

    public FeatureGate featureGate() {
        return featureGate;
    }

    public List<String> moduleIds() {
        return modules.stream().map(DataYModule::id).toList();
    }

    public Set<String> features() {
        Set<String> features = new LinkedHashSet<>();
        modules.forEach(module -> features.addAll(module.features()));
        return features;
    }

    public Map<String, Object> diagnostics() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("edition", featureGate.edition());
        result.put("status", featureGate.status());
        result.put("expiresAt", featureGate.expiresAt());
        result.put("limits", featureGate.limits());
        result.put("modules", modules.stream().map(this::moduleView).toList());
        return result;
    }

    private Map<String, Object> moduleView(DataYModule module) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", module.id());
        view.put("name", module.name());
        view.put("version", module.version());
        view.put("minimumEdition", module.minimumEdition().name());
        view.put("features", module.features());
        view.put("authorities", module.authorities());
        view.put("order", module.order());
        view.put("requiredModules", module.requiredModules());
        view.put("description", module.description());
        return view;
    }
}
