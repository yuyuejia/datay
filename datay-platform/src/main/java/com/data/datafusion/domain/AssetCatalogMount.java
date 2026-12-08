package com.data.datafusion.domain;

import com.data.datafusion.util.entity.UuidV7Id;
import jakarta.persistence.*;
import java.io.Serializable;
import java.time.ZonedDateTime;
import org.hibernate.annotations.Filter;

/**
 * 资产目录业务视角挂载关系。
 *
 * <p>资产采用引用式挂载：同一个资产可以挂载到多个业务目录，删除目录不会影响资产本体。</p>
 */
@Entity
@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")
@Table(name = "dp_asset_catalog_mount")
@EntityListeners(com.data.datafusion.config.TenantAwareEntityListener.class)
@SuppressWarnings("common-java:DuplicatedBlocks")
public class AssetCatalogMount implements Serializable, TenantAware {

    private static final long serialVersionUID = 1L;

    @Id
    @UuidV7Id
    @Column(name = "id", length = 36)
    private String id;

    @Column(name = "tenant_id")
    private String tenantId;

    /** 业务目录 ID；为空表示根目录/未分类。 */
    @Column(name = "directory_id", length = 36)
    private String directoryId;

    @Column(name = "asset_type", nullable = false, length = 64)
    private String assetType;

    /** 数据地图节点 ID，是资产的稳定引用。 */
    @Column(name = "asset_node_id", nullable = false, length = 384)
    private String assetNodeId;

    /** 资产原始业务主键（去掉数据地图节点前缀）。 */
    @Column(name = "asset_ref_id", length = 255)
    private String assetRefId;

    @Column(name = "display_name", length = 512)
    private String displayName;

    @Column(name = "sort_order")
    private Integer sortOrder;

    @Column(name = "create_time")
    private ZonedDateTime createTime;

    @Column(name = "update_time")
    private ZonedDateTime updateTime;

    public String getId() {
        return id;
    }

    public AssetCatalogMount id(String id) {
        this.setId(id);
        return this;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public AssetCatalogMount tenantId(String tenantId) {
        this.setTenantId(tenantId);
        return this;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getDirectoryId() {
        return directoryId;
    }

    public AssetCatalogMount directoryId(String directoryId) {
        this.setDirectoryId(directoryId);
        return this;
    }

    public void setDirectoryId(String directoryId) {
        this.directoryId = directoryId;
    }

    public String getAssetType() {
        return assetType;
    }

    public AssetCatalogMount assetType(String assetType) {
        this.setAssetType(assetType);
        return this;
    }

    public void setAssetType(String assetType) {
        this.assetType = assetType;
    }

    public String getAssetNodeId() {
        return assetNodeId;
    }

    public AssetCatalogMount assetNodeId(String assetNodeId) {
        this.setAssetNodeId(assetNodeId);
        return this;
    }

    public void setAssetNodeId(String assetNodeId) {
        this.assetNodeId = assetNodeId;
    }

    public String getAssetRefId() {
        return assetRefId;
    }

    public AssetCatalogMount assetRefId(String assetRefId) {
        this.setAssetRefId(assetRefId);
        return this;
    }

    public void setAssetRefId(String assetRefId) {
        this.assetRefId = assetRefId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public AssetCatalogMount displayName(String displayName) {
        this.setDisplayName(displayName);
        return this;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public AssetCatalogMount sortOrder(Integer sortOrder) {
        this.setSortOrder(sortOrder);
        return this;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }

    public ZonedDateTime getCreateTime() {
        return createTime;
    }

    public AssetCatalogMount createTime(ZonedDateTime createTime) {
        this.setCreateTime(createTime);
        return this;
    }

    public void setCreateTime(ZonedDateTime createTime) {
        this.createTime = createTime;
    }

    public ZonedDateTime getUpdateTime() {
        return updateTime;
    }

    public AssetCatalogMount updateTime(ZonedDateTime updateTime) {
        this.setUpdateTime(updateTime);
        return this;
    }

    public void setUpdateTime(ZonedDateTime updateTime) {
        this.updateTime = updateTime;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AssetCatalogMount)) {
            return false;
        }
        return getId() != null && getId().equals(((AssetCatalogMount) o).getId());
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    @Override
    public String toString() {
        return "AssetCatalogMount{" +
            "id=" + getId() +
            ", directoryId=" + getDirectoryId() +
            ", assetType='" + getAssetType() + "'" +
            ", assetNodeId='" + getAssetNodeId() + "'" +
            ", displayName='" + getDisplayName() + "'" +
            ", tenantId='" + getTenantId() + "'" +
            "}";
    }
}
