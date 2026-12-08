package com.data.datafusion.service.dto;

import java.util.List;
import java.util.Map;

/**
 * 资产目录前端初始化元数据。
 */
public record AssetCatalogMetaDTO(
    List<Module> modules,
    Map<String, String> assetTypes,
    List<Option> securityLevels,
    List<Option> lifecycleStatuses
) {
    public record Module(String id, String label, List<Category> categories) {}

    public record Category(String key, String label, List<String> assetTypes) {}

    public record Option(String value, String label) {}
}
