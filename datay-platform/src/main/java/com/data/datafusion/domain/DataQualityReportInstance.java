package com.data.datafusion.domain;

import com.data.datafusion.util.entity.UuidV7Id;
import jakarta.persistence.*;
import java.io.Serializable;
import java.time.ZonedDateTime;
import org.hibernate.annotations.Filter;

/**
 * 数据质量报告快照。
 *
 * <p>每次生成报告都会落一份快照，避免后续质量任务执行覆盖历史报告内容。</p>
 */
@Entity
@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")
@Table(name = "dp_data_quality_report_instance")
@EntityListeners(com.data.datafusion.config.TenantAwareEntityListener.class)
@SuppressWarnings("common-java:DuplicatedBlocks")
public class DataQualityReportInstance implements Serializable, TenantAware {

    private static final long serialVersionUID = 1L;

    public static final String STATUS_SUCCESSFUL = "SUCCESSFUL";
    public static final String STATUS_FAILED = "FAILED";

    @Id
    @UuidV7Id
    @Column(name = "id", length = 36)
    private String id;

    @Column(name = "report_id", length = 36, nullable = false)
    private String reportId;

    @Column(name = "instance_code", length = 100)
    private String instanceCode;

    @Column(name = "title")
    private String title;

    @Column(name = "period_start")
    private ZonedDateTime periodStart;

    @Column(name = "period_end")
    private ZonedDateTime periodEnd;

    @Column(name = "status", length = 50)
    private String status;

    @Column(name = "overall_status", length = 20)
    private String overallStatus;

    @Column(name = "summary_json")
    private String summaryJson;

    @Column(name = "payload_json")
    private String payloadJson;

    @Column(name = "generated_time")
    private ZonedDateTime generatedTime;

    @Column(name = "tenant_id")
    private String tenantId;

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

    public String getSummaryJson() {
        return summaryJson;
    }

    public void setSummaryJson(String summaryJson) {
        this.summaryJson = summaryJson;
    }

    public String getPayloadJson() {
        return payloadJson;
    }

    public void setPayloadJson(String payloadJson) {
        this.payloadJson = payloadJson;
    }

    public ZonedDateTime getGeneratedTime() {
        return generatedTime;
    }

    public void setGeneratedTime(ZonedDateTime generatedTime) {
        this.generatedTime = generatedTime;
    }

    @Override
    public String getTenantId() {
        return tenantId;
    }

    @Override
    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DataQualityReportInstance)) {
            return false;
        }
        return getId() != null && getId().equals(((DataQualityReportInstance) o).getId());
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    @Override
    public String toString() {
        return (
            "DataQualityReportInstance{" +
            "id=" +
            getId() +
            ", reportId='" +
            getReportId() +
            "'" +
            ", instanceCode='" +
            getInstanceCode() +
            "'" +
            ", overallStatus='" +
            getOverallStatus() +
            "'" +
            ", tenantId='" +
            getTenantId() +
            "'" +
            "}"
        );
    }
}
