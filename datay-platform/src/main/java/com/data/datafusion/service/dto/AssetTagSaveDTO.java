package com.data.datafusion.service.dto;

/**
 * 标签 Key 新增/编辑请求。
 */
public record AssetTagSaveDTO(
    String tagKey,
    String tagName,
    String description,
    Integer sortOrder
) {}
