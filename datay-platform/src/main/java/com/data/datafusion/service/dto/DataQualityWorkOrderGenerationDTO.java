package com.data.datafusion.service.dto;

import java.util.List;

/**
 * 质检任务生成质量工单的结果汇总。
 */
public record DataQualityWorkOrderGenerationDTO(
    String taskId,
    String taskName,
    String resultId,
    String instanceCode,
    String overallStatus,
    int generated,
    int skipped,
    int failed,
    List<DataQualityWorkOrderDTO> workOrders,
    List<String> messages
) {}
