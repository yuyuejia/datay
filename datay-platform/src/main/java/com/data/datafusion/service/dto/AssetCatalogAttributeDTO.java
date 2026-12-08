package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 资产管理属性 DTO。
 */
@SuppressWarnings("common-java:DuplicatedBlocks")
public class AssetCatalogAttributeDTO implements Serializable {

    private String id;
    private String assetType;
    private String assetNodeId;
    private String owner;
    private String steward;
    private String description;
    private String businessDefinition;
    /** JSON 数组字符串（历史自由标签，保留兼容，不再作为新标签来源）。 */
    private String tags;
    /** 资产已关联的标签值 ID，保存属性时提交。 */
    private List<String> tagValueIds = new ArrayList<>();
    /** 资产已关联标签的展示信息。 */
    private List<AssetTagAssignmentDTO> tagAssignments = new ArrayList<>();
    private String securityLevel;
    private String lifecycleStatus;
    /** JSON 对象字符串。 */
    private String customAttributes;
    private String updateBy;
    private ZonedDateTime createTime;
    private ZonedDateTime updateTime;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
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

    public String getOwner() {
        return owner;
    }

    public void setOwner(String owner) {
        this.owner = owner;
    }

    public String getSteward() {
        return steward;
    }

    public void setSteward(String steward) {
        this.steward = steward;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getBusinessDefinition() {
        return businessDefinition;
    }

    public void setBusinessDefinition(String businessDefinition) {
        this.businessDefinition = businessDefinition;
    }

    public String getTags() {
        return tags;
    }

    public void setTags(String tags) {
        this.tags = tags;
    }

    public List<String> getTagValueIds() {
        return tagValueIds;
    }

    public void setTagValueIds(List<String> tagValueIds) {
        this.tagValueIds = tagValueIds;
    }

    public List<AssetTagAssignmentDTO> getTagAssignments() {
        return tagAssignments;
    }

    public void setTagAssignments(List<AssetTagAssignmentDTO> tagAssignments) {
        this.tagAssignments = tagAssignments;
    }

    public String getSecurityLevel() {
        return securityLevel;
    }

    public void setSecurityLevel(String securityLevel) {
        this.securityLevel = securityLevel;
    }

    public String getLifecycleStatus() {
        return lifecycleStatus;
    }

    public void setLifecycleStatus(String lifecycleStatus) {
        this.lifecycleStatus = lifecycleStatus;
    }

    public String getCustomAttributes() {
        return customAttributes;
    }

    public void setCustomAttributes(String customAttributes) {
        this.customAttributes = customAttributes;
    }

    public String getUpdateBy() {
        return updateBy;
    }

    public void setUpdateBy(String updateBy) {
        this.updateBy = updateBy;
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
        if (!(o instanceof AssetCatalogAttributeDTO)) {
            return false;
        }
        return getId() != null && getId().equals(((AssetCatalogAttributeDTO) o).getId());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getId());
    }

    @Override
    public String toString() {
        return "AssetCatalogAttributeDTO{" +
            "id=" + getId() +
            ", assetType='" + getAssetType() + "'" +
            ", assetNodeId='" + getAssetNodeId() + "'" +
            ", owner='" + getOwner() + "'" +
            "}";
    }
}
