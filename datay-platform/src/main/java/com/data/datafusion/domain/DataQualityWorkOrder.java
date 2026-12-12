package com.data.datafusion.domain;

import com.data.datafusion.util.entity.UuidV7Id;
import jakarta.persistence.*;
import java.io.Serializable;
import java.time.ZonedDateTime;
import org.hibernate.annotations.Filter;

/**
 * 数据质量问题工单。
 *
 * <p>工单从资产目录中的资产发起，发起时快照资产的数据权责（负责人 / 数据责任人），
 * 并按数据责任人、负责人自动确定处理人与复核人，形成「发起 → 派单 → 接单 → 处理 → 复核 → 关闭」闭环。</p>
 */
@Entity
@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")
@Table(name = "dp_data_quality_work_order")
@EntityListeners(com.data.datafusion.config.TenantAwareEntityListener.class)
@SuppressWarnings("common-java:DuplicatedBlocks")
public class DataQualityWorkOrder implements Serializable, TenantAware {

    private static final long serialVersionUID = 1L;

    /** 待派单。 */
    public static final String STATUS_PENDING = "PENDING";

    /** 已派单，等待处理人接单。 */
    public static final String STATUS_ASSIGNED = "ASSIGNED";

    /** 处理中。 */
    public static final String STATUS_PROCESSING = "PROCESSING";

    /** 已提交处理结果，等待复核。 */
    public static final String STATUS_PENDING_VERIFY = "PENDING_VERIFY";

    /** 已关闭。 */
    public static final String STATUS_CLOSED = "CLOSED";

    /** 已取消。 */
    public static final String STATUS_CANCELLED = "CANCELLED";

    /** 资产目录发起。 */
    public static final String SOURCE_ASSET_CATALOG = "ASSET_CATALOG";

    /** 质量检核任务发起。 */
    public static final String SOURCE_QUALITY_TASK = "QUALITY_TASK";

    /** 质量报告发起。 */
    public static final String SOURCE_QUALITY_REPORT = "QUALITY_REPORT";

    /** 手工发起。 */
    public static final String SOURCE_MANUAL = "MANUAL";

    @Id
    @UuidV7Id
    @Column(name = "id", length = 36)
    private String id;

    @Column(name = "tenant_id")
    private String tenantId;

    @Column(name = "order_no", nullable = false, length = 64)
    private String orderNo;

    @Column(name = "title", nullable = false)
    private String title;

    @Column(name = "description", length = 4000)
    private String description;

    @Column(name = "asset_type", length = 64)
    private String assetType;

    @Column(name = "asset_node_id", nullable = false, length = 384)
    private String assetNodeId;

    @Column(name = "asset_name", length = 512)
    private String assetName;

    @Column(name = "asset_path", length = 1000)
    private String assetPath;

    /** 发起时快照的资产负责人。 */
    @Column(name = "data_owner", length = 128)
    private String dataOwner;

    /** 发起时快照的资产数据责任人。 */
    @Column(name = "data_steward", length = 128)
    private String dataSteward;

    /** CRITICAL / HIGH / MEDIUM / LOW。 */
    @Column(name = "severity", length = 20)
    private String severity;

    @Column(name = "source", length = 32)
    private String source;

    @Column(name = "source_ref_id", length = 255)
    private String sourceRefId;

    @Column(name = "source_ref_name", length = 512)
    private String sourceRefName;

    /** 来源去重键，例如质检任务 ID + 规则 key；同一来源问题未关闭前不重复建单。 */
    @Column(name = "source_ref_key", length = 255)
    private String sourceRefKey;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    /** 处理人，默认取资产的数据责任人，缺省时取负责人。 */
    @Column(name = "assignee", length = 128)
    private String assignee;

    /** 复核人，默认取资产负责人。 */
    @Column(name = "verifier", length = 128)
    private String verifier;

    @Column(name = "reporter", length = 128)
    private String reporter;

    @Column(name = "due_time")
    private ZonedDateTime dueTime;

    @Column(name = "assign_time")
    private ZonedDateTime assignTime;

    @Column(name = "accept_time")
    private ZonedDateTime acceptTime;

    @Column(name = "submit_time")
    private ZonedDateTime submitTime;

    @Column(name = "resolve_time")
    private ZonedDateTime resolveTime;

    @Column(name = "close_time")
    private ZonedDateTime closeTime;

    @Column(name = "root_cause", length = 2000)
    private String rootCause;

    @Column(name = "fix_action", length = 4000)
    private String fixAction;

    @Column(name = "verify_comment", length = 2000)
    private String verifyComment;

    @Column(name = "create_time")
    private ZonedDateTime createTime;

    @Column(name = "update_time")
    private ZonedDateTime updateTime;

    @Column(name = "creater", length = 128)
    private String creater;

    @Column(name = "updater", length = 128)
    private String updater;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    @Override
    public String getTenantId() {
        return tenantId;
    }

    @Override
    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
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

    public String getAssetName() {
        return assetName;
    }

    public void setAssetName(String assetName) {
        this.assetName = assetName;
    }

    public String getAssetPath() {
        return assetPath;
    }

    public void setAssetPath(String assetPath) {
        this.assetPath = assetPath;
    }

    public String getDataOwner() {
        return dataOwner;
    }

    public void setDataOwner(String dataOwner) {
        this.dataOwner = dataOwner;
    }

    public String getDataSteward() {
        return dataSteward;
    }

    public void setDataSteward(String dataSteward) {
        this.dataSteward = dataSteward;
    }

    public String getSeverity() {
        return severity;
    }

    public void setSeverity(String severity) {
        this.severity = severity;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getSourceRefId() {
        return sourceRefId;
    }

    public void setSourceRefId(String sourceRefId) {
        this.sourceRefId = sourceRefId;
    }

    public String getSourceRefName() {
        return sourceRefName;
    }

    public void setSourceRefName(String sourceRefName) {
        this.sourceRefName = sourceRefName;
    }

    public String getSourceRefKey() {
        return sourceRefKey;
    }

    public void setSourceRefKey(String sourceRefKey) {
        this.sourceRefKey = sourceRefKey;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getAssignee() {
        return assignee;
    }

    public void setAssignee(String assignee) {
        this.assignee = assignee;
    }

    public String getVerifier() {
        return verifier;
    }

    public void setVerifier(String verifier) {
        this.verifier = verifier;
    }

    public String getReporter() {
        return reporter;
    }

    public void setReporter(String reporter) {
        this.reporter = reporter;
    }

    public ZonedDateTime getDueTime() {
        return dueTime;
    }

    public void setDueTime(ZonedDateTime dueTime) {
        this.dueTime = dueTime;
    }

    public ZonedDateTime getAssignTime() {
        return assignTime;
    }

    public void setAssignTime(ZonedDateTime assignTime) {
        this.assignTime = assignTime;
    }

    public ZonedDateTime getAcceptTime() {
        return acceptTime;
    }

    public void setAcceptTime(ZonedDateTime acceptTime) {
        this.acceptTime = acceptTime;
    }

    public ZonedDateTime getSubmitTime() {
        return submitTime;
    }

    public void setSubmitTime(ZonedDateTime submitTime) {
        this.submitTime = submitTime;
    }

    public ZonedDateTime getResolveTime() {
        return resolveTime;
    }

    public void setResolveTime(ZonedDateTime resolveTime) {
        this.resolveTime = resolveTime;
    }

    public ZonedDateTime getCloseTime() {
        return closeTime;
    }

    public void setCloseTime(ZonedDateTime closeTime) {
        this.closeTime = closeTime;
    }

    public String getRootCause() {
        return rootCause;
    }

    public void setRootCause(String rootCause) {
        this.rootCause = rootCause;
    }

    public String getFixAction() {
        return fixAction;
    }

    public void setFixAction(String fixAction) {
        this.fixAction = fixAction;
    }

    public String getVerifyComment() {
        return verifyComment;
    }

    public void setVerifyComment(String verifyComment) {
        this.verifyComment = verifyComment;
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

    public String getUpdater() {
        return updater;
    }

    public void setUpdater(String updater) {
        this.updater = updater;
    }

    /** 是否为未结束状态。 */
    public boolean isOpen() {
        return !STATUS_CLOSED.equals(status) && !STATUS_CANCELLED.equals(status);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DataQualityWorkOrder)) {
            return false;
        }
        return getId() != null && getId().equals(((DataQualityWorkOrder) o).getId());
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    @Override
    public String toString() {
        return (
            "DataQualityWorkOrder{" +
            "id=" +
            getId() +
            ", orderNo='" +
            getOrderNo() +
            "'" +
            ", title='" +
            getTitle() +
            "'" +
            ", status='" +
            getStatus() +
            "'" +
            ", tenantId='" +
            getTenantId() +
            "'" +
            "}"
        );
    }
}
