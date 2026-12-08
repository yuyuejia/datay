package com.data.datafusion.service;

import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.AssetCatalogMetaDTO;
import com.data.datafusion.service.dto.AssetCatalogTreeNodeDTO;
import com.data.datafusion.service.dto.datamap.DataMapAssetTypes;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * 资产目录技术视角服务。
 *
 * <p>技术视角固定为「一级目录 → 分类 → 资产」，完全由数据地图索引驱动；
 * 资产可以继续展开为字段、模型字段、Schema、物理表等子资产，但不引入各模块原始目录。</p>
 */
@Service
public class AssetCatalogTechnicalService {

    private static final String ROOT = "root";
    private static final String MODULE_PREFIX = "module:";
    private static final String CATEGORY_PREFIX = "category:";

    private static final Map<String, String> MODEL_TYPE_LABELS = Map.of(
        "ODS", "ODS 贴源层",
        "DWD", "DWD 明细层",
        "DWS", "DWS 汇总层",
        "ADS", "ADS 应用层",
        "DIMENSION", "维度表"
    );
    private static final List<String> MODEL_TYPE_ORDER = List.of("ODS", "DWD", "DWS", "ADS", "DIMENSION");

    private static final Map<String, String> METRIC_TYPE_LABELS = Map.of(
        "ATOMIC", "原子指标",
        "DERIVED", "衍生原子指标"
    );
    private static final List<String> METRIC_TYPE_ORDER = List.of("ATOMIC", "DERIVED");

    private static final Map<String, String> DATASET_TYPE_LABELS = Map.of(
        "METRIC", "指标数据集",
        "SQL", "SQL 数据集"
    );
    private static final List<String> DATASET_TYPE_ORDER = List.of("METRIC", "SQL");

    private static final Map<String, String> API_SOURCE_TYPE_LABELS = Map.of(
        "TABLE", "数据源的表",
        "SQL", "自定义 SQL",
        "API", "已存在的 API",
        "DATASET", "分析数据集"
    );
    private static final List<String> API_SOURCE_TYPE_ORDER = List.of("TABLE", "SQL", "DATASET", "API");

    private static final List<ModuleDef> MODULES = List.of(
        new ModuleDef("datasource", "数据源"),
        new ModuleDef("model", "维度模型"),
        new ModuleDef("metric", "指标管理"),
        new ModuleDef("dataset", "数据集"),
        new ModuleDef("api", "数据服务"),
        new ModuleDef("dashboard", "分析看板")
    );

    private final DataMapQueryService dataMapQueryService;

    public AssetCatalogTechnicalService(DataMapQueryService dataMapQueryService) {
        this.dataMapQueryService = dataMapQueryService;
    }

    public AssetCatalogMetaDTO meta() {
        List<AssetCatalogMetaDTO.Module> modules = MODULES
            .stream()
            .map(module -> new AssetCatalogMetaDTO.Module(module.id(), module.label(), List.of()))
            .toList();
        return new AssetCatalogMetaDTO(
            modules,
            DataMapAssetTypes.labels(),
            List.of(
                new AssetCatalogMetaDTO.Option("PUBLIC", "公开"),
                new AssetCatalogMetaDTO.Option("INTERNAL", "内部"),
                new AssetCatalogMetaDTO.Option("CONFIDENTIAL", "机密"),
                new AssetCatalogMetaDTO.Option("SECRET", "绝密")
            ),
            List.of(
                new AssetCatalogMetaDTO.Option("DRAFT", "草稿"),
                new AssetCatalogMetaDTO.Option("ACTIVE", "在用"),
                new AssetCatalogMetaDTO.Option("MAINTENANCE", "维护中"),
                new AssetCatalogMetaDTO.Option("DEPRECATED", "已废弃"),
                new AssetCatalogMetaDTO.Option("ARCHIVED", "已归档")
            )
        );
    }

    public List<AssetCatalogTreeNodeDTO> children(String nodeKey, String keyword, Integer limit) {
        String key = nodeKey == null || nodeKey.isBlank() ? ROOT : nodeKey.trim();
        if (ROOT.equals(key)) {
            return modules();
        }
        if (key.startsWith(MODULE_PREFIX)) {
            return moduleChildren(key.substring(MODULE_PREFIX.length()), keyword, limit);
        }
        if (key.startsWith(CATEGORY_PREFIX)) {
            return categoryAssets(key.substring(CATEGORY_PREFIX.length()), keyword, limit);
        }
        return assetChildren(key);
    }

    private List<AssetCatalogTreeNodeDTO> modules() {
        List<AssetCatalogTreeNodeDTO> result = new ArrayList<>();
        int order = 10;
        for (ModuleDef module : MODULES) {
            result.add(
                new AssetCatalogTreeNodeDTO(
                    MODULE_PREFIX + module.id(),
                    "MODULE",
                    module.label(),
                    null,
                    null,
                    null,
                    null,
                    "layer-group",
                    null,
                    0,
                    order,
                    true,
                    Map.of("moduleId", module.id()),
                    null
                )
            );
            order += 10;
        }
        return result;
    }

    private List<AssetCatalogTreeNodeDTO> moduleChildren(String moduleId, String keyword, Integer limit) {
        boolean exists = MODULES.stream().anyMatch(item -> item.id().equals(moduleId));
        if (!exists) {
            return List.of();
        }
        int safeLimit = safeLimit(limit);
        return switch (moduleId) {
            case "datasource" -> assetCategories(
                "datasource",
                DataMapAssetTypes.DATASOURCE,
                "type",
                List.of(),
                Map.of(),
                keyword,
                safeLimit
            );
            case "model" -> assetCategories(
                "model",
                DataMapAssetTypes.DATA_MODEL,
                "modelType",
                MODEL_TYPE_ORDER,
                MODEL_TYPE_LABELS,
                keyword,
                safeLimit
            );
            case "metric" -> assetCategories(
                "metric",
                DataMapAssetTypes.METRIC,
                "metricType",
                METRIC_TYPE_ORDER,
                METRIC_TYPE_LABELS,
                keyword,
                safeLimit
            );
            case "dataset" -> assetCategories(
                "dataset",
                DataMapAssetTypes.DATASET,
                "datasetType",
                DATASET_TYPE_ORDER,
                DATASET_TYPE_LABELS,
                keyword,
                safeLimit
            );
            case "api" -> assetCategories(
                "api",
                DataMapAssetTypes.DATA_API,
                "sourceType",
                API_SOURCE_TYPE_ORDER,
                API_SOURCE_TYPE_LABELS,
                keyword,
                safeLimit
            );
            case "dashboard" -> assets(DataMapAssetTypes.DASHBOARD, keyword, safeLimit);
            default -> List.of();
        };
    }

    /**
     * 按资产元数据字段动态分类，分类顺序优先使用业务期望顺序，未知分类追加在末尾。
     */
    private List<AssetCatalogTreeNodeDTO> assetCategories(
        String moduleId,
        String assetType,
        String metaKey,
        List<String> preferredOrder,
        Map<String, String> labels,
        String keyword,
        int limit
    ) {
        List<DataMapNodeDTO> nodes = dataMapQueryService.listNodes(Set.of(assetType), keyword, limit, 0);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (DataMapNodeDTO node : nodes) {
            counts.merge(metaValue(node, metaKey), 1, Integer::sum);
        }
        List<String> ordered = new ArrayList<>();
        for (String key : preferredOrder) {
            if (counts.containsKey(key)) {
                ordered.add(key);
            }
        }
        for (String key : counts.keySet()) {
            if (!ordered.contains(key)) {
                ordered.add(key);
            }
        }
        List<AssetCatalogTreeNodeDTO> result = new ArrayList<>();
        int order = 10;
        for (String key : ordered) {
            result.add(categoryNode(moduleId, key, labels.getOrDefault(key, key), counts.getOrDefault(key, 0), order));
            order += 10;
        }
        return result;
    }

    private List<AssetCatalogTreeNodeDTO> categoryAssets(String categoryKey, String keyword, Integer limit) {
        int separator = categoryKey.indexOf(':');
        if (separator <= 0) {
            return List.of();
        }
        String moduleId = categoryKey.substring(0, separator);
        String key = categoryKey.substring(separator + 1);
        int safeLimit = safeLimit(limit);

        return switch (moduleId) {
            case "datasource" -> assetsByMeta(DataMapAssetTypes.DATASOURCE, "type", key, keyword, safeLimit);
            case "model" -> assetsByMeta(DataMapAssetTypes.DATA_MODEL, "modelType", key, keyword, safeLimit);
            case "metric" -> assetsByMeta(DataMapAssetTypes.METRIC, "metricType", key, keyword, safeLimit);
            case "dataset" -> assetsByMeta(DataMapAssetTypes.DATASET, "datasetType", key, keyword, safeLimit);
            case "api" -> assetsByMeta(DataMapAssetTypes.DATA_API, "sourceType", key, keyword, safeLimit);
            default -> List.of();
        };
    }

    private List<AssetCatalogTreeNodeDTO> assetsByMeta(
        String assetType,
        String metaKey,
        String categoryKey,
        String keyword,
        int limit
    ) {
        return dataMapQueryService
            .listNodes(Set.of(assetType), keyword, limit, 0)
            .stream()
            .filter(node -> Objects.equals(metaValue(node, metaKey), categoryKey))
            .map(this::toAssetNode)
            .toList();
    }

    private List<AssetCatalogTreeNodeDTO> assets(String assetType, String keyword, int limit) {
        return dataMapQueryService
            .listNodes(Set.of(assetType), keyword, limit, 0)
            .stream()
            .map(this::toAssetNode)
            .toList();
    }

    private List<AssetCatalogTreeNodeDTO> assetChildren(String nodeId) {
        return dataMapQueryService.children(nodeId).stream().map(this::toAssetNode).toList();
    }

    private AssetCatalogTreeNodeDTO categoryNode(String moduleId, String categoryKey, String label, long count, int order) {
        String key = CATEGORY_PREFIX + moduleId + ":" + categoryKey;
        return new AssetCatalogTreeNodeDTO(
            key,
            "CATEGORY",
            label,
            null,
            null,
            null,
            null,
            "tags",
            null,
            count,
            order,
            true,
            Map.of("moduleId", moduleId, "categoryKey", categoryKey),
            null
        );
    }

    private AssetCatalogTreeNodeDTO toAssetNode(DataMapNodeDTO node) {
        return AssetCatalogTreeNodeDTO.assetNode(
            node.id(),
            node.name(),
            node.type(),
            node.id(),
            node.description(),
            isExpandable(node.type()),
            node.meta()
        );
    }

    private boolean isExpandable(String assetType) {
        return (
            DataMapAssetTypes.DATASOURCE.equals(assetType) ||
            DataMapAssetTypes.SCHEMA.equals(assetType) ||
            DataMapAssetTypes.TABLE.equals(assetType) ||
            DataMapAssetTypes.DATA_MODEL.equals(assetType)
        );
    }

    private String metaValue(DataMapNodeDTO node, String metaKey) {
        Map<String, Object> meta = node.meta();
        return stringValue(meta == null ? null : meta.get(metaKey), "其他");
    }

    private int safeLimit(Integer limit) {
        return limit == null || limit <= 0 ? 500 : Math.min(limit, 5000);
    }

    private String stringValue(Object value, String defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? defaultValue : text;
    }

    private record ModuleDef(String id, String label) {}
}
