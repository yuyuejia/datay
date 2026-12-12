package com.data.datafusion.domain;

import com.data.datafusion.util.entity.UuidV7Id;
import jakarta.persistence.*;
import java.io.Serializable;
import java.time.ZonedDateTime;
import org.hibernate.annotations.Filter;

/**
 * 数据质量报告定义。
 *
 * <p>报告从已配置的质量检核任务中选取若干任务，按统计窗口聚合任务最近一次执行结果，
 * 生成可回看的质量报告快照。</p>
 */
@Entity
@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")
@Table(name = "dp_data_quality_report")
@EntityListeners(com.data.datafusion.config.TenantAwareEntityListener.class)
@SuppressWarnings("common-java:DuplicatedBlocks")
public class DataQualityReport implements Serializable, TenantAware {

    private static final long serialVersionUID = 1L;

    public static final String WINDOW_LAST_1_DAY = "LAST_1_DAY";
    public static final String WINDOW_LAST_7_DAYS = "LAST_7_DAYS";
    public static final String WINDOW_LAST_30_DAYS = "LAST_30_DAYS";
    public static final String WINDOW_LAST_RUN = "LAST_RUN";
    public static final String WINDOW_CUSTOM = "CUSTOM";

    @Id
    @UuidV7Id
    @Column(name = "id", length = 36)
    private String id;

    @Column(name = "report_name", nullable = false)
    private String reportName;

    @Column(name = "report_desc", length = 2000)
    private String reportDesc;

    /** JSON 数组，选中的质量任务 ID。 */
    @Column(name = "task_ids")
    private String taskIds;

    @Column(name = "window_type", length = 32)
    private String windowType = WINDOW_LAST_7_DAYS;

    @Column(name = "window_days")
    private Integer windowDays;

    /** JSON 对象，控制报告展示内容。 */
    @Column(name = "content_config")
    private String contentConfig;

    @Column(name = "enabled")
    private Boolean enabled = Boolean.TRUE;

    @Column(name = "create_time")
    private ZonedDateTime createTime;

    @Column(name = "update_time")
    private ZonedDateTime updateTime;

    @Column(name = "creater")
    private String creater;

    @Column(name = "tenant_id")
    private String tenantId;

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

    public String getTaskIds() {
        return taskIds;
    }

    public void setTaskIds(String taskIds) {
        this.taskIds = taskIds;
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

    public String getContentConfig() {
        return contentConfig;
    }

    public void setContentConfig(String contentConfig) {
        this.contentConfig = contentConfig;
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
        if (!(o instanceof DataQualityReport)) {
            return false;
        }
        return getId() != null && getId().equals(((DataQualityReport) o).getId());
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    @Override
    public String toString() {
        return (
            "DataQualityReport{" +
            "id=" +
            getId() +
            ", reportName='" +
            getReportName() +
            "'" +
            ", windowType='" +
            getWindowType() +
            "'" +
            ", tenantId='" +
            getTenantId() +
            "'" +
            "}"
        );
    }
}
