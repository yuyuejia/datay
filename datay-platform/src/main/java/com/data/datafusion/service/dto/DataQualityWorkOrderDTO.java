package com.data.datafusion.service.dto;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * 数据质量问题工单。
 *
 * <p>{@code dataOwner} / {@code dataSteward} 为发起时从资产目录快照的数据权责；
 * {@code overdue}、{@code ageHours} 为服务端按当前时间计算的派生字段。</p>
 */
public record DataQualityWorkOrderDTO(
    String id,
    String orderNo,
    String title,
    String description,
    String assetType,
    String assetNodeId,
    String assetName,
    String assetPath,
    String dataOwner,
    String dataSteward,
    String severity,
    String source,
    String sourceRefId,
    String sourceRefName,
    String sourceRefKey,
    String status,
    String assignee,
    String verifier,
    String reporter,
    ZonedDateTime dueTime,
    ZonedDateTime assignTime,
    ZonedDateTime acceptTime,
    ZonedDateTime submitTime,
    ZonedDateTime resolveTime,
    ZonedDateTime closeTime,
    String rootCause,
    String fixAction,
    String verifyComment,
    ZonedDateTime createTime,
    ZonedDateTime updateTime,
    String creater,
    String updater,
    Boolean overdue,
    Long ageHours,
    List<DataQualityWorkOrderLogDTO> logs
) {}
