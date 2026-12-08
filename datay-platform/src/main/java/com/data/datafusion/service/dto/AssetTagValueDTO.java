package com.data.datafusion.service.dto;

/**
 * 资产标签值。
 */
public record AssetTagValueDTO(
    String id,
    String tagId,
    String tagValue,
    String description,
    Integer sortOrder,
    long assetCount
) {}
