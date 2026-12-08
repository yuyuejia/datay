package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.time.ZonedDateTime;
import java.util.Objects;

/**
 * 资产目录业务视角挂载 DTO。
 */
@SuppressWarnings("common-java:DuplicatedBlocks")
public class AssetCatalogMountDTO implements Serializable {

    private String id;
    private String directoryId;
    private String assetType;
    private String assetNodeId;
    private String assetRefId;
    private String displayName;
    private Integer sortOrder;
    private ZonedDateTime createTime;
    private ZonedDateTime updateTime;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getDirectoryId() {
        return directoryId;
    }

    public void setDirectoryId(String directoryId) {
        this.directoryId = directoryId;
    }

    public String getAssetType() {
        return assetType;
    }

    public void setAssetType(String assetType) {
        this.assetType = assetType;
    }

    public String getAssetNodeId() {
        return assetNodeId;
    }

    public void setAssetNodeId(String assetNodeId) {
        this.assetNodeId = assetNodeId;
    }

    public String getAssetRefId() {
        return assetRefId;
    }

    public void setAssetRefId(String assetRefId) {
        this.assetRefId = assetRefId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }

    public ZonedDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(ZonedDateTime createTime) {
        this.createTime = createTime;
    }

    public ZonedDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(ZonedDateTime updateTime) {
        this.updateTime = updateTime;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AssetCatalogMountDTO)) {
            return false;
        }
        return getId() != null && getId().equals(((AssetCatalogMountDTO) o).getId());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getId());
    }

    @Override
    public String toString() {
        return "AssetCatalogMountDTO{" +
            "id=" + getId() +
            ", directoryId=" + getDirectoryId() +
            ", assetType='" + getAssetType() + "'" +
            ", assetNodeId='" + getAssetNodeId() + "'" +
            ", displayName='" + getDisplayName() + "'" +
            "}";
    }
}
