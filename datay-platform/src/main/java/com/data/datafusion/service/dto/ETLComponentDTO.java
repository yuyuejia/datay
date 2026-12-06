package com.data.datafusion.service.dto;

import com.data.job.ComponentFieldDescriptor;
import java.io.Serializable;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;

/**
 * A DTO for the {@link com.data.datafusion.domain.ETLComponent} entity.
 */
@SuppressWarnings("common-java:DuplicatedBlocks")
public class ETLComponentDTO implements Serializable {

    private String id;

    private String name;

    private String code;

    private String desc;

    private String group;

    private String type;

    private String config;

    private String status;

    private ZonedDateTime updateTime;

    private ZonedDateTime createTime;

    private String creater;

    private String tenantId;

    private Integer dr;

    /** 组件来源：builtin / plugin / enterprise。 */
    private String source;

    /** License 特性码；平台内置组件为空。 */
    private String licenseFeature;

    /** 组件图标标识。 */
    private String icon;

    /** 前端配置提示：dynamic / custom / external。 */
    private String uiHint;

    /** 组件配置字段元数据，用于前端动态表单。 */
    private List<ComponentFieldDescriptor> fields;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getDesc() {
        return desc;
    }

    public void setDesc(String desc) {
        this.desc = desc;
    }

    public String getGroup() {
        return group;
    }

    public void setGroup(String group) {
        this.group = group;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getConfig() {
        return config;
    }

    public void setConfig(String config) {
        this.config = config;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public ZonedDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(ZonedDateTime updateTime) {
        this.updateTime = updateTime;
    }

    public ZonedDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(ZonedDateTime createTime) {
        this.createTime = createTime;
    }

    public String getCreater() {
        return creater;
    }

    public void setCreater(String creater) {
        this.creater = creater;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public Integer getDr() {
        return dr;
    }

    public void setDr(Integer dr) {
        this.dr = dr;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getLicenseFeature() {
        return licenseFeature;
    }

    public void setLicenseFeature(String licenseFeature) {
        this.licenseFeature = licenseFeature;
    }

    public String getIcon() {
        return icon;
    }

    public void setIcon(String icon) {
        this.icon = icon;
    }

    public String getUiHint() {
        return uiHint;
    }

    public void setUiHint(String uiHint) {
        this.uiHint = uiHint;
    }

    public List<ComponentFieldDescriptor> getFields() {
        return fields;
    }

    public void setFields(List<ComponentFieldDescriptor> fields) {
        this.fields = fields;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ETLComponentDTO)) {
            return false;
        }

        ETLComponentDTO eTLComponentDTO = (ETLComponentDTO) o;
        if (this.id == null) {
            return false;
        }
        return Objects.equals(this.id, eTLComponentDTO.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.id);
    }

    // prettier-ignore
    @Override
    public String toString() {
        return "ETLComponentDTO{" +
            "id=" + getId() +
            ", name='" + getName() + "'" +
            ", code='" + getCode() + "'" +
            ", desc='" + getDesc() + "'" +
            ", group='" + getGroup() + "'" +
            ", type='" + getType() + "'" +
            ", config='" + getConfig() + "'" +
            ", status='" + getStatus() + "'" +
            ", updateTime='" + getUpdateTime() + "'" +
            ", createTime='" + getCreateTime() + "'" +
            ", creater='" + getCreater() + "'" +
            ", tenantId='" + getTenantId() + "'" +
            ", dr=" + getDr() +
            "}";
    }
}
