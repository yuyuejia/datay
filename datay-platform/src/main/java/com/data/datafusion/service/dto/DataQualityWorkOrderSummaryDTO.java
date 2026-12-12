package com.data.datafusion.service.dto;

import java.util.Map;

/**
 * 质量工单统计概览。
 */
public record DataQualityWorkOrderSummaryDTO(
    long total,
    long pending,
    long assigned,
    long processing,
    long pendingVerify,
    long closed,
    long cancelled,
    long overdue,
    long myPending,
    Double avgResolveHours,
    Map<String, Long> bySeverity
) {}
