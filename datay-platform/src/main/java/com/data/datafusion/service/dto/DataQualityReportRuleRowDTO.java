package com.data.datafusion.service.dto;

import java.io.Serializable;

/**
 * 质量报告中的失败/告警规则明细。
 */
public class DataQualityReportRuleRowDTO implements Serializable {

    private String taskId;

    private String taskName;

    private String schemaName;

    private String tableName;

    private String ruleKey;

    private String ruleName;

    private String columnName;

    private String ruleType;

    private String severity;

    private Long checkedRows;

    private Long invalidRows;

    private Double invalidRatio;

    private String status;

    private String message;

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

    public String getRuleKey() {
        return ruleKey;
    }

    public void setRuleKey(String ruleKey) {
        this.ruleKey = ruleKey;
    }

    public String getRuleName() {
        return ruleName;
    }

    public void setRuleName(String ruleName) {
        this.ruleName = ruleName;
    }

    public String getColumnName() {
        return columnName;
    }

    public void setColumnName(String columnName) {
        this.columnName = columnName;
    }

    public String getRuleType() {
        return ruleType;
    }

    public void setRuleType(String ruleType) {
        this.ruleType = ruleType;
    }

    public String getSeverity() {
        return severity;
    }

    public void setSeverity(String severity) {
        this.severity = severity;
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

    public Double getInvalidRatio() {
        return invalidRatio;
    }

    public void setInvalidRatio(Double invalidRatio) {
        this.invalidRatio = invalidRatio;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
