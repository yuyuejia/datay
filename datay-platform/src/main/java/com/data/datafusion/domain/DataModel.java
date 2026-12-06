package com.data.datafusion.domain;

import com.data.datafusion.config.StringMapConverter;
import com.data.datafusion.util.entity.UuidV7Id;

import jakarta.persistence.*;
import org.hibernate.annotations.Filter;
import java.io.Serializable;
import java.time.ZonedDateTime;
import java.util.Map;

@Entity
@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")
@Table(name = "data_model")
@EntityListeners(com.data.datafusion.config.TenantAwareEntityListener.class)
@SuppressWarnings("common-java:DuplicatedBlocks")
public class DataModel implements Serializable, TenantAware {

    private static final long serialVersionUID = 1L;

    @Id
    @UuidV7Id
    @Column(name = "id", length = 36)
    private String id;

    @Column(name = "name")
    private String name;

    @Column(name = "code")
    private String code;

    @Column(name = "description")
    private String description;

    @Column(name = "directory_id", length = 36)
    private String directoryId;

    @Column(name = "model_type")
    private String modelType;

    @Column(name = "dimension_kind")
    private String dimensionKind;

    @Column(name = "level_count")
    private Integer levelCount;

    @Column(name = "time_field")
    private String timeFieldName;

    /** 时间维度选中的时间粒度（逗号分隔，如 YEAR,QUARTER,MONTH,DAY）。 */
    @Column(name = "time_levels")
    private String timeLevels;

    /** 时间维度预置数据起始日期（yyyy-MM-dd）。 */
    @Column(name = "time_start")
    private String timeStart;

    /** 时间维度预置数据结束日期（yyyy-MM-dd）。 */
    @Column(name = "time_end")
    private String timeEnd;

    @Column(name = "is_registered")
    private Boolean isRegistered;

    @Column(name = "project")
    private String project;

    @Column(name = "tenant_id")
    private String tenantId;

    @Column(name = "data_source_id", length = 36)
    private String dataSourceId;

    @Column(name = "schema_name")
    private String schemaName;

    @Column(name = "table_name")
    private String tableName;

    /** 维度模型的默认显示字段：图表/筛选优先展示的字段，通常为业务名称字段。 */
    @Column(name = "display_field_name")
    private String displayFieldName;

    /** 上次物化使用的数据库特定配置，键名由目标方言约定。 */
    @Convert(converter = StringMapConverter.class)
    @Column(name = "materialize_options", columnDefinition = "TEXT")
    private Map<String, String> materializeOptions;

    @Column(name = "create_time")
    private ZonedDateTime createTime;

    @Column(name = "update_time")
    private ZonedDateTime updateTime;

    public String getId() {
        return this.id;
    }

    public DataModel id(String id) {
        this.setId(id);
        return this;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return this.name;
    }

    public DataModel name(String name) {
        this.setName(name);
        return this;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getCode() {
        return this.code;
    }

    public DataModel code(String code) {
        this.setCode(code);
        return this;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getDescription() {
        return this.description;
    }

    public DataModel description(String description) {
        this.setDescription(description);
        return this;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getDirectoryId() {
        return this.directoryId;
    }

    public DataModel directoryId(String directoryId) {
        this.setDirectoryId(directoryId);
        return this;
    }

    public void setDirectoryId(String directoryId) {
        this.directoryId = directoryId;
    }

    public String getModelType() {
        return this.modelType;
    }

    public DataModel modelType(String modelType) {
        this.setModelType(modelType);
        return this;
    }

    public void setModelType(String modelType) {
        this.modelType = modelType;
    }

    public String getDimensionKind() {
        return this.dimensionKind;
    }

    public DataModel dimensionKind(String dimensionKind) {
        this.setDimensionKind(dimensionKind);
        return this;
    }

    public void setDimensionKind(String dimensionKind) {
        this.dimensionKind = dimensionKind;
    }

    public Integer getLevelCount() {
        return this.levelCount;
    }

    public DataModel levelCount(Integer levelCount) {
        this.setLevelCount(levelCount);
        return this;
    }

    public void setLevelCount(Integer levelCount) {
        this.levelCount = levelCount;
    }

    public String getTimeFieldName() {
        return this.timeFieldName;
    }

    public DataModel timeFieldName(String timeFieldName) {
        this.setTimeFieldName(timeFieldName);
        return this;
    }

    public void setTimeFieldName(String timeFieldName) {
        this.timeFieldName = timeFieldName;
    }

    public String getTimeLevels() {
        return this.timeLevels;
    }

    public DataModel timeLevels(String timeLevels) {
        this.setTimeLevels(timeLevels);
        return this;
    }

    public void setTimeLevels(String timeLevels) {
        this.timeLevels = timeLevels;
    }

    public String getTimeStart() {
        return this.timeStart;
    }

    public DataModel timeStart(String timeStart) {
        this.setTimeStart(timeStart);
        return this;
    }

    public void setTimeStart(String timeStart) {
        this.timeStart = timeStart;
    }

    public String getTimeEnd() {
        return this.timeEnd;
    }

    public DataModel timeEnd(String timeEnd) {
        this.setTimeEnd(timeEnd);
        return this;
    }

    public void setTimeEnd(String timeEnd) {
        this.timeEnd = timeEnd;
    }

    public Boolean getIsRegistered() {
        return this.isRegistered;
    }

    public DataModel isRegistered(Boolean isRegistered) {
        this.setIsRegistered(isRegistered);
        return this;
    }

    public void setIsRegistered(Boolean isRegistered) {
        this.isRegistered = isRegistered;
    }

    public String getProject() {
        return this.project;
    }

    public DataModel project(String project) {
        this.setProject(project);
        return this;
    }

    public void setProject(String project) {
        this.project = project;
    }

    public String getTenantId() {
        return this.tenantId;
    }

    public DataModel tenantId(String tenantId) {
        this.setTenantId(tenantId);
        return this;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getDataSourceId() {
        return this.dataSourceId;
    }

    public DataModel dataSourceId(String dataSourceId) {
        this.setDataSourceId(dataSourceId);
        return this;
    }

    public void setDataSourceId(String dataSourceId) {
        this.dataSourceId = dataSourceId;
    }

    public String getSchemaName() {
        return this.schemaName;
    }

    public DataModel schemaName(String schemaName) {
        this.setSchemaName(schemaName);
        return this;
    }

    public void setSchemaName(String schemaName) {
        this.schemaName = schemaName;
    }

    public String getTableName() {
        return this.tableName;
    }

    public DataModel tableName(String tableName) {
        this.setTableName(tableName);
        return this;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }

    public String getDisplayFieldName() {
        return this.displayFieldName;
    }

    public DataModel displayFieldName(String displayFieldName) {
        this.setDisplayFieldName(displayFieldName);
        return this;
    }

    public void setDisplayFieldName(String displayFieldName) {
        this.displayFieldName = displayFieldName;
    }

    public Map<String, String> getMaterializeOptions() {
        return this.materializeOptions;
    }

    public DataModel materializeOptions(Map<String, String> materializeOptions) {
        this.setMaterializeOptions(materializeOptions);
        return this;
    }

    public void setMaterializeOptions(Map<String, String> materializeOptions) {
        this.materializeOptions = materializeOptions;
    }

    public ZonedDateTime getCreateTime() {
        return this.createTime;
    }

    public DataModel createTime(ZonedDateTime createTime) {
        this.setCreateTime(createTime);
        return this;
    }

    public void setCreateTime(ZonedDateTime createTime) {
        this.createTime = createTime;
    }

    public ZonedDateTime getUpdateTime() {
        return this.updateTime;
    }

    public DataModel updateTime(ZonedDateTime updateTime) {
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
        if (!(o instanceof DataModel)) {
            return false;
        }
        return getId() != null && getId().equals(((DataModel) o).getId());
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    @Override
    public String toString() {
        return "DataModel{" +
            "id=" + getId() +
            ", name='" + getName() + "'" +
            ", code='" + getCode() + "'" +
            ", description='" + getDescription() + "'" +
            ", directoryId=" + getDirectoryId() +
            ", modelType='" + getModelType() + "'" +
            ", dimensionKind='" + getDimensionKind() + "'" +
            ", levelCount=" + getLevelCount() +
            ", timeFieldName='" + getTimeFieldName() + "'" +
            ", timeLevels='" + getTimeLevels() + "'" +
            ", timeStart='" + getTimeStart() + "'" +
            ", timeEnd='" + getTimeEnd() + "'" +
            ", isRegistered=" + getIsRegistered() +
            ", project='" + getProject() + "'" +
            ", tenantId='" + getTenantId() + "'" +
            ", dataSourceId=" + getDataSourceId() +
            ", schemaName='" + getSchemaName() + "'" +
            ", tableName='" + getTableName() + "'" +
            ", createTime='" + getCreateTime() + "'" +
            ", updateTime='" + getUpdateTime() + "'" +
            "}";
    }
}