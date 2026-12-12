package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 质量报告快照 DTO。
 */
public class DataQualityReportInstanceDTO implements Serializable {

    private String id;

    private String reportId;

    private String reportName;

    private String instanceCode;

    private String title;

    private ZonedDateTime periodStart;

    private ZonedDateTime periodEnd;

    private String status;

    private String overallStatus;

    private ZonedDateTime generatedTime;

    private String tenantId;

    private DataQualityReportSummaryDTO summary = new DataQualityReportSummaryDTO();

    private List<DataQualityReportTaskRowDTO> tasks = new ArrayList<>();

    private List<DataQualityReportRuleRowDTO> failedRules = new ArrayList<>();

    private List<DataQualityReportTrendPointDTO> trend = new ArrayList<>();

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getReportId() {
        return reportId;
    }

    public void setReportId(String reportId) {
        this.reportId = reportId;
    }

    public String getReportName() {
        return reportName;
    }

    public void setReportName(String reportName) {
        this.reportName = reportName;
    }

    public String getInstanceCode() {
        return instanceCode;
    }

    public void setInstanceCode(String instanceCode) {
        this.instanceCode = instanceCode;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public ZonedDateTime getPeriodStart() {
        return periodStart;
    }

    public void setPeriodStart(ZonedDateTime periodStart) {
        this.periodStart = periodStart;
    }

    public ZonedDateTime getPeriodEnd() {
        return periodEnd;
    }

    public void setPeriodEnd(ZonedDateTime periodEnd) {
        this.periodEnd = periodEnd;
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

    public ZonedDateTime getGeneratedTime() {
        return generatedTime;
    }

    public void setGeneratedTime(ZonedDateTime generatedTime) {
        this.generatedTime = generatedTime;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public DataQualityReportSummaryDTO getSummary() {
        return summary;
    }

    public void setSummary(DataQualityReportSummaryDTO summary) {
        this.summary = summary == null ? new DataQualityReportSummaryDTO() : summary;
    }

    public List<DataQualityReportTaskRowDTO> getTasks() {
        return tasks;
    }

    public void setTasks(List<DataQualityReportTaskRowDTO> tasks) {
        this.tasks = tasks == null ? new ArrayList<>() : tasks;
    }

    public List<DataQualityReportRuleRowDTO> getFailedRules() {
        return failedRules;
    }

    public void setFailedRules(List<DataQualityReportRuleRowDTO> failedRules) {
        this.failedRules = failedRules == null ? new ArrayList<>() : failedRules;
    }

    public List<DataQualityReportTrendPointDTO> getTrend() {
        return trend;
    }

    public void setTrend(List<DataQualityReportTrendPointDTO> trend) {
        this.trend = trend == null ? new ArrayList<>() : trend;
    }
}
