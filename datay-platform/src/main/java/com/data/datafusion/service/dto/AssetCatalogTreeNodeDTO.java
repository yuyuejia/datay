package com.data.datafusion.service.dto;

import java.util.List;
import java.util.Map;

/**
 * 资产目录树节点。
 *
 * <p>技术视角使用懒加载：一次只返回当前节点的直接子节点；业务视角一次性返回完整目录树。</p>
 *
 * @param key         节点唯一标识，前端用于定位和懒加载
 * @param nodeType    MODULE / CATEGORY / DIRECTORY / UNCATEGORIZED / ASSET
 * @param label       展示名称
 * @param assetType   数据地图资产类型，仅 ASSET 节点有值
 * @param assetNodeId 数据地图节点 ID，仅 ASSET 节点有值
 * @param id          业务目录或挂载记录 ID
 * @param parentId    业务目录父 ID
 * @param icon        图标名，前端可按资产类型覆盖
 * @param description 描述
 * @param count       节点下资产数量
 * @param sortOrder   排序
 * @param expandable  是否可继续展开
 * @param meta        扩展信息
 * @param children    子节点；技术视角懒加载时为 null
 */
public record AssetCatalogTreeNodeDTO(
    String key,
    String nodeType,
    String label,
    String assetType,
    String assetNodeId,
    String id,
    String parentId,
    String icon,
    String description,
    long count,
    int sortOrder,
    boolean expandable,
    Map<String, Object> meta,
    List<AssetCatalogTreeNodeDTO> children
) {
    public static AssetCatalogTreeNodeDTO assetNode(
        String key,
        String label,
        String assetType,
        String assetNodeId,
        String description,
        boolean expandable,
        Map<String, Object> meta
    ) {
        return new AssetCatalogTreeNodeDTO(
            key,
            "ASSET",
            label,
            assetType,
            assetNodeId,
            null,
            null,
            null,
            description,
            0,
            0,
            expandable,
            meta == null ? Map.of() : meta,
            null
        );
    }
}
