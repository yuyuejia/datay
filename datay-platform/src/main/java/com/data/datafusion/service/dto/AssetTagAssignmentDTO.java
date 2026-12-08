package com.data.datafusion.service.dto;

/**
 * 资产已关联的标签。
 */
public record AssetTagAssignmentDTO(
    String tagId,
    String tagKey,
    String tagName,
    String tagValueId,
    String tagValue
) {}
