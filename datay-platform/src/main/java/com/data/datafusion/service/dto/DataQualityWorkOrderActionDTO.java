package com.data.datafusion.service.dto;

import java.time.ZonedDateTime;

/**
 * 质量工单操作入参：不同动作按需使用其中的字段。
 */
public record DataQualityWorkOrderActionDTO(
    String assignee,
    String verifier,
    String comment,
    String rootCause,
    String fixAction,
    String verifyComment,
    Boolean pass,
    ZonedDateTime dueTime
) {}
