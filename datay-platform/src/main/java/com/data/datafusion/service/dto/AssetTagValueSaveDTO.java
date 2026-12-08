package com.data.datafusion.service.dto;

/**
 * 标签值新增/编辑请求。
 */
public record AssetTagValueSaveDTO(
    String tagValue,
    String description,
    Integer sortOrder
) {}
