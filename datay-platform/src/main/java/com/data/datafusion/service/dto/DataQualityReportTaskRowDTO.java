package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.time.ZonedDateTime;

/**
 * 质量报告中的任务明细行。
 */
public class DataQualityReportTaskRowDTO implements Serializable {

    private String taskId;

    private String taskName;

    private String dataSourceId;

    private String schemaName;

    private String tableName;

    private String jobId;

    private String jobInstanceId;

    private String instanceCode;

    private ZonedDateTime startTime;

    private String status;

    private String overallStatus;

    private Integer totalRules = 0;

    private Integer passRules = 0;

    private Integer warnRules = 0;

    private Integer failRules = 0;

    private Long checkedRows = 0L;

    private Long invalidRows = 0L;

    private Integer runCount = 0;

    public String getTaskId() {
        return taskId;
    }

    public void setTaskId(String taskId) {
        this.taskId = taskId;
    }

    public String getTaskName() {
        return taskName;
    }

    public void setTaskName(String taskName) {
        this.taskName = taskName;
    }

    public String getDataSourceId() {
        return dataSourceId;
    }

    public void setDataSourceId(String dataSourceId) {
        this.dataSourceId = dataSourceId;
    }

    public String getSchemaName() {
        return schemaName;
    }

    public void setSchemaName(String schemaName) {
        this.schemaName = schemaName;
    }

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }

    public String getJobId() {
        return jobId;
    }

    public void setJobId(String jobId) {
        this.jobId = jobId;
    }

    public String getJobInstanceId() {
        return jobInstanceId;
    }

    public void setJobInstanceId(String jobInstanceId) {
        this.jobInstanceId = jobInstanceId;
    }

    public String getInstanceCode() {
        return instanceCode;
    }

    public void setInstanceCode(String instanceCode) {
        this.instanceCode = instanceCode;
    }

    public ZonedDateTime getStartTime() {
        return startTime;
    }

    public void setStartTime(ZonedDateTime startTime) {
        this.startTime = startTime;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getOverallStatus() {
        return overallStatus;
    }

    public void setOverallStatus(String overallStatus) {
        this.overallStatus = overallStatus;
    }

    public Integer getTotalRules() {
        return totalRules;
    }

    public void setTotalRules(Integer totalRules) {
        this.totalRules = totalRules;
    }

    public Integer getPassRules() {
        return passRules;
    }

    public void setPassRules(Integer passRules) {
        this.passRules = passRules;
    }

    public Integer getWarnRules() {
        return warnRules;
    }

    public void setWarnRules(Integer warnRules) {
        this.warnRules = warnRules;
    }

    public Integer getFailRules() {
        return failRules;
    }

    public void setFailRules(Integer failRules) {
        this.failRules = failRules;
    }

    public Long getCheckedRows() {
        return checkedRows;
    }

    public void setCheckedRows(Long checkedRows) {
        this.checkedRows = checkedRows;
    }

    public Long getInvalidRows() {
        return invalidRows;
    }

    public void setInvalidRows(Long invalidRows) {
        this.invalidRows = invalidRows;
    }

    public Integer getRunCount() {
        return runCount;
    }

    public void setRunCount(Integer runCount) {
        this.runCount = runCount;
    }
}
