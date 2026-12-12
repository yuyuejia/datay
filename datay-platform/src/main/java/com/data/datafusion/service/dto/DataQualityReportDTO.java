package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A DTO for the {@link com.data.datafusion.domain.DataQualityReport} entity.
 */
public class DataQualityReportDTO implements Serializable {

    private String id;

    private String reportName;

    private String reportDesc;

    private List<String> taskIds = new ArrayList<>();

    private String windowType;

    private Integer windowDays;

    private Map<String, Object> contentConfig = new LinkedHashMap<>();

    private Boolean enabled;

    private ZonedDateTime createTime;

    private ZonedDateTime updateTime;

    private String creater;

    private String tenantId;

    private Integer taskCount;

    private ZonedDateTime lastGeneratedTime;

    private String lastOverallStatus;

    private DataQualityReportInstanceDTO lastInstance;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getReportName() {
        return reportName;
    }

    public void setReportName(String reportName) {
        this.reportName = reportName;
    }

    public String getReportDesc() {
        return reportDesc;
    }

    public void setReportDesc(String reportDesc) {
        this.reportDesc = reportDesc;
    }

    public List<String> getTaskIds() {
        return taskIds;
    }

    public void setTaskIds(List<String> taskIds) {
        this.taskIds = taskIds == null ? new ArrayList<>() : taskIds;
    }

    public String getWindowType() {
        return windowType;
    }

    public void setWindowType(String windowType) {
        this.windowType = windowType;
    }

    public Integer getWindowDays() {
        return windowDays;
    }

    public void setWindowDays(Integer windowDays) {
        this.windowDays = windowDays;
    }

    public Map<String, Object> getContentConfig() {
        return contentConfig;
    }

    public void setContentConfig(Map<String, Object> contentConfig) {
        this.contentConfig = contentConfig == null ? new LinkedHashMap<>() : contentConfig;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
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

    public Integer getTaskCount() {
        return taskCount;
    }

    public void setTaskCount(Integer taskCount) {
        this.taskCount = taskCount;
    }

    public ZonedDateTime getLastGeneratedTime() {
        return lastGeneratedTime;
    }

    public void setLastGeneratedTime(ZonedDateTime lastGeneratedTime) {
        this.lastGeneratedTime = lastGeneratedTime;
    }

    public String getLastOverallStatus() {
        return lastOverallStatus;
    }

    public void setLastOverallStatus(String lastOverallStatus) {
        this.lastOverallStatus = lastOverallStatus;
    }

    public DataQualityReportInstanceDTO getLastInstance() {
        return lastInstance;
    }

    public void setLastInstance(DataQualityReportInstanceDTO lastInstance) {
        this.lastInstance = lastInstance;
    }
}
