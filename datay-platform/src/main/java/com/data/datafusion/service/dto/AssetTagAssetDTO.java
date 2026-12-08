package com.data.datafusion.service.dto;

import java.util.List;

/**
 * 打了某个标签的资产。
 */
public record AssetTagAssetDTO(
    String assetNodeId,
    String assetType,
    String name,
    String qualifiedName,
    String dataSourceName,
    String schema,
    String table,
    String tagId,
    String tagKey,
    String tagName,
    List<String> tagValues
) {}
