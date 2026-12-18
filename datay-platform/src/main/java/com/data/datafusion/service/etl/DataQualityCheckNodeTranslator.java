package com.data.datafusion.service.etl;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.data.datafusion.domain.DataQualityRule;
import com.data.datafusion.security.TenantContext;
import com.data.datafusion.service.DataQualityRuleService;
import com.data.datafusion.service.FileStorageConfigService;
import com.data.datafusion.service.FileStorageConfigService.FileStorageConfig;
import com.data.job.ComponentDescriptor;
import com.data.job.quality.QualityRuleType;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 「数据质量检核」组件翻译器。
 *
 * <p>设计器只负责规则与检核模式配置；翻译器负责注入当前文件存储配置、租户前缀，
 * 并为每个节点生成唯一的源表名、输出目录和结果前缀。</p>
 */
@Component
public class DataQualityCheckNodeTranslator implements ETLNodeTranslator {

    public static final String COMPONENT_TYPE = "DataQualityCheck";

    private static final String DEFAULT_TENANT = "default";

    private final FileStorageConfigService fileStorageConfigService;

    private final DataQualityRuleService ruleService;

    public DataQualityCheckNodeTranslator(FileStorageConfigService fileStorageConfigService) {
        this(fileStorageConfigService, null);
    }

    @Autowired
    public DataQualityCheckNodeTranslator(FileStorageConfigService fileStorageConfigService, DataQualityRuleService ruleService) {
        this.fileStorageConfigService = fileStorageConfigService;
        this.ruleService = ruleService;
    }

    @Override
    public String supportedType() {
        return COMPONENT_TYPE;
    }

    @Override
    public ComponentDescriptor descriptor() {
        ComponentDescriptor descriptor = new ComponentDescriptor(
            COMPONENT_TYPE,
            "数据质量检核",
            "数据质量",
            "支持流式/全量模式按表级/字段级规则检核数据，结果写入文件存储，质量不达标时任务失败。",
            getClass().getName(),
            10
        );
        descriptor.setSource("enterprise");
        descriptor.setUiHint("custom");
        return descriptor;
    }

    @Override
    public void translate(ETLNodeTranslationContext context) {
        Map<String, Object> unit = context.getUnit();
        unit.put(".name", COMPONENT_TYPE);
        for (String key : context.getConfig().keySet()) {
            unit.put(key, context.getConfig().get(key));
        }
        refreshCustomSqlRules(unit);

        String nodeCode = context.getNode() != null && context.getNode().getCode() != null
            ? context.getNode().getCode()
            : "dq";
        String safeCode = safe(nodeCode);
        String checkMode = context.getConfigString("checkMode", "STREAM").trim().toUpperCase();
        if (!"FULL".equals(checkMode)) {
            checkMode = "STREAM";
        }
        unit.put("checkMode", checkMode);
        unit.put("outputDir", firstNonBlank(context.getConfigString("outputDir", null), "data-quality/etl/" + safeCode));
        unit.put("resultPrefix", firstNonBlank(context.getConfigString("resultPrefix", null), "quality_" + safeCode));
        unit.put("tenantPrefix", tenantPrefix());
        unit.putIfAbsent("failOnError", true);
        unit.putIfAbsent("failOnWarn", false);
        unit.putIfAbsent("writeResult", true);
        unit.putIfAbsent("sampleLimit", 100);
        unit.putIfAbsent("outputFormat", "CSV");

        FileStorageConfig storage = fileStorageConfigService.getConfig();
        unit.put("storageType", storage.type);
        if ("minio".equalsIgnoreCase(storage.type)) {
            unit.put("minioEndpoint", storage.minioEndpoint);
            unit.put("minioAccessKey", storage.minioAccessKey);
            unit.put("minioSecretKey", storage.minioSecretKey);
            unit.put("minioBucketName", storage.minioBucketName);
            unit.put("minioUrlStyle", "path");
        } else {
            unit.put("localBasePath", storage.localBasePath);
        }
    }

    /**
     * 自定义 SQL 以规则库当前定义为准，避免 ETL 任务保存后规则库更新 SQL 但运行仍执行旧快照。
     */
    private void refreshCustomSqlRules(Map<String, Object> unit) {
        if (ruleService == null) {
            return;
        }
        Object rawRules = unit.get("rules");
        if (rawRules == null) {
            return;
        }
        JSONArray rules;
        try {
            rules = JSONUtil.parseArray(JSONUtil.toJsonStr(rawRules));
        } catch (Exception e) {
            return;
        }
        boolean changed = false;
        for (int i = 0; i < rules.size(); i++) {
            JSONObject rule = rules.getJSONObject(i);
            if (rule == null) {
                continue;
            }
            String ruleId = rule.getStr("ruleId");
            if (ruleId == null || ruleId.isBlank()) {
                continue;
            }
            Optional<DataQualityRule> ruleOptional = ruleService.findEntity(ruleId);
            if (ruleOptional.isEmpty()) {
                continue;
            }
            DataQualityRule libraryRule = ruleOptional.get();
            if (
                !QualityRuleType.CUSTOM_SQL.getCode().equals(libraryRule.getRuleType()) ||
                libraryRule.getDefaultConfig() == null ||
                libraryRule.getDefaultConfig().isBlank()
            ) {
                continue;
            }
            try {
                JSONObject defaults = JSONUtil.parseObj(libraryRule.getDefaultConfig());
                if (!defaults.containsKey("sql")) {
                    continue;
                }
                JSONObject config = rule.getJSONObject("config");
                if (config == null) {
                    config = new JSONObject();
                    rule.set("config", config);
                }
                config.set("sql", defaults.get("sql"));
                changed = true;
            } catch (Exception ignored) {
                // 规则默认参数格式非法时保留任务快照，由执行期编译器给出明确错误。
            }
        }
        if (changed) {
            unit.put("rules", rules);
        }
    }

    private static String firstNonBlank(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    private static String safe(String value) {
        if (value == null || value.isBlank()) {
            return "dq";
        }
        return value.replaceAll("[^\\p{L}\\p{N}_-]", "_");
    }

    private static String tenantPrefix() {
        String code = TenantContext.getTenantCode();
        if (code == null || code.isEmpty()) {
            Long id = TenantContext.getTenantId();
            if (id != null) {
                code = String.valueOf(id);
            }
        }
        if (code == null || code.isEmpty()) {
            code = DEFAULT_TENANT;
        }
        return "tenants/" + code;
    }
}
