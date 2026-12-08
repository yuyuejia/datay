package com.data.datafusion.domain;

import com.data.datafusion.util.entity.UuidV7Id;
import jakarta.persistence.*;
import java.io.Serializable;
import java.time.ZonedDateTime;
import org.hibernate.annotations.Filter;

/**
 * 资产管理属性：按资产维度保存业务属性，包括预置字段和自定义扩展属性。
 */
@Entity
@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")
@Table(name = "dp_asset_catalog_attribute")
@EntityListeners(com.data.datafusion.config.TenantAwareEntityListener.class)
@SuppressWarnings("common-java:DuplicatedBlocks")
public class AssetCatalogAttribute implements Serializable, TenantAware {

    private static final long serialVersionUID = 1L;

    @Id
    @UuidV7Id
    @Column(name = "id", length = 36)
    private String id;

    @Column(name = "tenant_id")
    private String tenantId;

    @Column(name = "asset_type", nullable = false, length = 64)
    private String assetType;

    @Column(name = "asset_node_id", nullable = false, length = 384)
    private String assetNodeId;

    /** 负责人。 */
    @Column(name = "owner", length = 128)
    private String owner;

    /** 数据责任人。 */
    @Column(name = "steward", length = 128)
    private String steward;

    @Column(name = "description", length = 2000)
    private String description;

    @Column(name = "business_definition", length = 4000)
    private String businessDefinition;

    /** JSON 数组字符串，例如 ["核心","订单"]。 */
    @Column(name = "tags", length = 2000)
    private String tags;

    /** PUBLIC / INTERNAL / CONFIDENTIAL / SECRET。 */
    @Column(name = "security_level", length = 32)
    private String securityLevel;

    /** DRAFT / ACTIVE / MAINTENANCE / DEPRECATED / ARCHIVED。 */
    @Column(name = "lifecycle_status", length = 32)
    private String lifecycleStatus;

    /** JSON 对象字符串，用于任意扩展属性。 */
    @Column(name = "custom_attributes")
    private String customAttributes;

    @Column(name = "update_by", length = 128)
    private String updateBy;

    @Column(name = "create_time")
    private ZonedDateTime createTime;

    @Column(name = "update_time")
    private ZonedDateTime updateTime;

    public String getId() {
        return id;
    }

    public AssetCatalogAttribute id(String id) {
        this.setId(id);
        return this;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public AssetCatalogAttribute tenantId(String tenantId) {
        this.setTenantId(tenantId);
        return this;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getAssetType() {
        return assetType;
    }

    public AssetCatalogAttribute assetType(String assetType) {
        this.setAssetType(assetType);
        return this;
    }

    public void setAssetType(String assetType) {
        this.assetType = assetType;
    }

    public String getAssetNodeId() {
        return assetNodeId;
    }

    public AssetCatalogAttribute assetNodeId(String assetNodeId) {
        this.setAssetNodeId(assetNodeId);
        return this;
    }

    public void setAssetNodeId(String assetNodeId) {
        this.assetNodeId = assetNodeId;
    }

    public String getOwner() {
        return owner;
    }

    public AssetCatalogAttribute owner(String owner) {
        this.setOwner(owner);
        return this;
    }

    public void setOwner(String owner) {
        this.owner = owner;
    }

    public String getSteward() {
        return steward;
    }

    public AssetCatalogAttribute steward(String steward) {
        this.setSteward(steward);
        return this;
    }

    public void setSteward(String steward) {
        this.steward = steward;
    }

    public String getDescription() {
        return description;
    }

    public AssetCatalogAttribute description(String description) {
        this.setDescription(description);
        return this;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getBusinessDefinition() {
        return businessDefinition;
    }

    public AssetCatalogAttribute businessDefinition(String businessDefinition) {
        this.setBusinessDefinition(businessDefinition);
        return this;
    }

    public void setBusinessDefinition(String businessDefinition) {
        this.businessDefinition = businessDefinition;
    }

    public String getTags() {
        return tags;
    }

    public AssetCatalogAttribute tags(String tags) {
        this.setTags(tags);
        return this;
    }

    public void setTags(String tags) {
        this.tags = tags;
    }

    public String getSecurityLevel() {
        return securityLevel;
    }

    public AssetCatalogAttribute securityLevel(String securityLevel) {
        this.setSecurityLevel(securityLevel);
        return this;
    }

    public void setSecurityLevel(String securityLevel) {
        this.securityLevel = securityLevel;
    }

    public String getLifecycleStatus() {
        return lifecycleStatus;
    }

    public AssetCatalogAttribute lifecycleStatus(String lifecycleStatus) {
        this.setLifecycleStatus(lifecycleStatus);
        return this;
    }

    public void setLifecycleStatus(String lifecycleStatus) {
        this.lifecycleStatus = lifecycleStatus;
    }

    public String getCustomAttributes() {
        return customAttributes;
    }

    public AssetCatalogAttribute customAttributes(String customAttributes) {
        this.setCustomAttributes(customAttributes);
        return this;
    }

    public void setCustomAttributes(String customAttributes) {
        this.customAttributes = customAttributes;
    }

    public String getUpdateBy() {
        return updateBy;
    }

    public AssetCatalogAttribute updateBy(String updateBy) {
        this.setUpdateBy(updateBy);
        return this;
    }

    public void setUpdateBy(String updateBy) {
        this.updateBy = updateBy;
    }

    public ZonedDateTime getCreateTime() {
        return createTime;
    }

    public AssetCatalogAttribute createTime(ZonedDateTime createTime) {
        this.setCreateTime(createTime);
        return this;
    }

    public void setCreateTime(ZonedDateTime createTime) {
        this.createTime = createTime;
    }

    public ZonedDateTime getUpdateTime() {
        return updateTime;
    }

    public AssetCatalogAttribute updateTime(ZonedDateTime updateTime) {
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
        if (!(o instanceof AssetCatalogAttribute)) {
            return false;
        }
        return getId() != null && getId().equals(((AssetCatalogAttribute) o).getId());
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    @Override
    public String toString() {
        return "AssetCatalogAttribute{" +
            "id=" + getId() +
            ", assetType='" + getAssetType() + "'" +
            ", assetNodeId='" + getAssetNodeId() + "'" +
            ", owner='" + getOwner() + "'" +
            ", tenantId='" + getTenantId() + "'" +
            "}";
    }
}
