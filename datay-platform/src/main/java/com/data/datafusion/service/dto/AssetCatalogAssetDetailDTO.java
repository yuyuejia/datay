package com.data.datafusion.service.dto;

import com.data.datafusion.service.dto.datamap.DataMapAssetDetailDTO;
import java.util.List;

/**
 * 资产目录资产详情：数据地图详情 + 管理属性 + 业务挂载位置。
 */
public record AssetCatalogAssetDetailDTO(
    DataMapAssetDetailDTO detail,
    AssetCatalogAttributeDTO attributes,
    List<AssetCatalogLocationDTO> locations
) {}
