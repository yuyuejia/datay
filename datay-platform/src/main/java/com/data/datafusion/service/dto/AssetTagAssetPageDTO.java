package com.data.datafusion.service.dto;

import java.util.List;

/**
 * 标签关联资产分页结果。
 */
public record AssetTagAssetPageDTO(
    List<AssetTagAssetDTO> content,
    long totalElements,
    int page,
    int size
) {}
