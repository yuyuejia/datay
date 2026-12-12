package com.data.datafusion.service.dto;

import java.time.ZonedDateTime;

/**
 * 质量工单流转日志。
 */
public record DataQualityWorkOrderLogDTO(
    String id,
    String orderId,
    String action,
    String fromStatus,
    String toStatus,
    String operator,
    String comment,
    ZonedDateTime createTime
) {}
