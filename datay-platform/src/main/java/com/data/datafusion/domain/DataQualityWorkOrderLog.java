package com.data.datafusion.domain;

import com.data.datafusion.util.entity.UuidV7Id;
import jakarta.persistence.*;
import java.io.Serializable;
import java.time.ZonedDateTime;
import org.hibernate.annotations.Filter;

/**
 * 数据质量工单流转日志。
 *
 * <p>每次状态变更都会写入一条日志，用于在工单详情中回放完整的处理闭环。</p>
 */
@Entity
@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")
@Table(name = "dp_data_quality_work_order_log")
@EntityListeners(com.data.datafusion.config.TenantAwareEntityListener.class)
@SuppressWarnings("common-java:DuplicatedBlocks")
public class DataQualityWorkOrderLog implements Serializable, TenantAware {

    private static final long serialVersionUID = 1L;

    public static final String ACTION_CREATE = "CREATE";
    public static final String ACTION_ASSIGN = "ASSIGN";
    public static final String ACTION_ACCEPT = "ACCEPT";
    public static final String ACTION_SUBMIT = "SUBMIT";
    public static final String ACTION_VERIFY_PASS = "VERIFY_PASS";
    public static final String ACTION_VERIFY_REJECT = "VERIFY_REJECT";
    public static final String ACTION_CLOSE = "CLOSE";
    public static final String ACTION_CANCEL = "CANCEL";
    public static final String ACTION_REOPEN = "REOPEN";
    public static final String ACTION_UPDATE = "UPDATE";

    @Id
    @UuidV7Id
    @Column(name = "id", length = 36)
    private String id;

    @Column(name = "tenant_id")
    private String tenantId;

    @Column(name = "order_id", nullable = false, length = 36)
    private String orderId;

    @Column(name = "action", nullable = false, length = 32)
    private String action;

    @Column(name = "from_status", length = 32)
    private String fromStatus;

    @Column(name = "to_status", length = 32)
    private String toStatus;

    @Column(name = "operator", length = 128)
    private String operator;

    @Column(name = "comment", length = 2000)
    private String comment;

    @Column(name = "create_time")
    private ZonedDateTime createTime;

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

    public String getOrderId() {
        return orderId;
    }

    public void setOrderId(String orderId) {
        this.orderId = orderId;
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public String getFromStatus() {
        return fromStatus;
    }

    public void setFromStatus(String fromStatus) {
        this.fromStatus = fromStatus;
    }

    public String getToStatus() {
        return toStatus;
    }

    public void setToStatus(String toStatus) {
        this.toStatus = toStatus;
    }

    public String getOperator() {
        return operator;
    }

    public void setOperator(String operator) {
        this.operator = operator;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }

    public ZonedDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(ZonedDateTime createTime) {
        this.createTime = createTime;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DataQualityWorkOrderLog)) {
            return false;
        }
        return getId() != null && getId().equals(((DataQualityWorkOrderLog) o).getId());
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    @Override
    public String toString() {
        return (
            "DataQualityWorkOrderLog{" +
            "id=" +
            getId() +
            ", orderId='" +
            getOrderId() +
            "'" +
            ", action='" +
            getAction() +
            "'" +
            ", toStatus='" +
            getToStatus() +
            "'" +
            "}"
        );
    }
}
