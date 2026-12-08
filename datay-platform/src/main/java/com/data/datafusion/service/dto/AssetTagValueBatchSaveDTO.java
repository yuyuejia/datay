package com.data.datafusion.service.dto;

import java.util.List;

/**
 * 批量新增标签值请求。
 */
public record AssetTagValueBatchSaveDTO(
    List<String> values,
    String description
) {}
