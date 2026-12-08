package com.data.datafusion.service.dto;

import java.util.List;

/**
 * 资产标签 Key 及其可选值。
 */
public record AssetTagDTO(
    String id,
    String tagKey,
    String tagName,
    String description,
    Integer sortOrder,
    long assetCount,
    List<AssetTagValueDTO> values
) {}
