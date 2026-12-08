package com.data.datafusion.service;

import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.AssetCatalogAssetDetailDTO;
import com.data.datafusion.service.dto.AssetCatalogAttributeDTO;
import com.data.datafusion.service.dto.AssetCatalogLocationDTO;
import com.data.datafusion.service.dto.DataQualityTaskDTO;
import com.data.datafusion.service.dto.datamap.DataMapAssetDetailDTO;
import com.data.datafusion.service.dto.datamap.DataMapAssetTypes;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 资产目录聚合服务：资产详情 = 数据地图详情 + 管理属性 + 业务挂载位置。
 */
@Service
@Transactional(readOnly = true)
public class AssetCatalogService {

    private static final Set<String> TABLE_LEVEL_QUALITY_ASSET_TYPES = Set.of(
        DataMapAssetTypes.TABLE,
        DataMapAssetTypes.COLUMN,
        DataMapAssetTypes.DATA_MODEL,
        DataMapAssetTypes.MODEL_FIELD,
        DataMapAssetTypes.DATA_API
    );

    private final DataMapQueryService dataMapQueryService;
    private final AssetCatalogAttributeService attributeService;
    private final AssetCatalogMountService mountService;
    private final DataQualityTaskService qualityTaskService;

    public AssetCatalogService(
        DataMapQueryService dataMapQueryService,
        AssetCatalogAttributeService attributeService,
        AssetCatalogMountService mountService,
        DataQualityTaskService qualityTaskService
    ) {
        this.dataMapQueryService = dataMapQueryService;
        this.attributeService = attributeService;
        this.mountService = mountService;
        this.qualityTaskService = qualityTaskService;
    }

    public AssetCatalogAssetDetailDTO detail(String assetNodeId) {
        DataMapAssetDetailDTO detail = dataMapQueryService.detail(assetNodeId);
        AssetCatalogAttributeDTO attributes = attributeService.get(assetNodeId);
        List<AssetCatalogLocationDTO> locations = mountService.locations(assetNodeId);
        return new AssetCatalogAssetDetailDTO(detail, attributes, locations);
    }

    /**
     * 查询资产关联的数据质量任务。
     *
     * <p>表 / 字段 / 模型等带物理表信息的资产按数据源 + 表名匹配；Schema 按数据源 + Schema 匹配；
     * 数据源返回其下全部任务；其它资产类型暂不关联物理质量任务。</p>
     */
    public List<DataQualityTaskDTO> quality(String assetNodeId) {
        DataMapNodeDTO node = dataMapQueryService
            .findNode(assetNodeId)
            .orElseThrow(() -> new IllegalArgumentException("数据地图资产不存在: " + assetNodeId));
        String dataSourceId = node.dataSourceId();
        if (dataSourceId == null || dataSourceId.isBlank()) {
            return List.of();
        }

        String assetType = node.type();
        if (DataMapAssetTypes.DATASOURCE.equals(assetType)) {
            return qualityTaskService.findByDataSourceId(dataSourceId);
        }
        if (DataMapAssetTypes.SCHEMA.equals(assetType)) {
            String schema = node.schema();
            if (schema == null || schema.isBlank()) {
                return List.of();
            }
            return qualityTaskService
                .findByDataSourceId(dataSourceId)
                .stream()
                .filter(task -> Objects.equals(task.getSchemaName(), schema))
                .toList();
        }
        if (!TABLE_LEVEL_QUALITY_ASSET_TYPES.contains(assetType)) {
            return List.of();
        }

        String table = node.table();
        if (table == null || table.isBlank()) {
            return List.of();
        }
        List<DataQualityTaskDTO> tasks = qualityTaskService.findByDataSourceIdAndTableName(dataSourceId, table);
        String schema = node.schema();
        if (schema != null && !schema.isBlank()) {
            tasks = tasks
                .stream()
                .filter(task ->
                    task.getSchemaName() == null ||
                    task.getSchemaName().isBlank() ||
                    Objects.equals(task.getSchemaName(), schema)
                )
                .toList();
        }
        return tasks;
    }
}
