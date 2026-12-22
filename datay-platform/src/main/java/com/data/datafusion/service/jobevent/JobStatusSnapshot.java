package com.data.datafusion.service.jobevent;

import com.data.datafusion.job.TaskConstants;
import java.io.Serializable;

public record JobStatusSnapshot(
    String eventId,
    String instanceCode,
    String tenantId,
    String status,
    String execNode,
    Long startTime,
    Long endTime,
    String jobMessage,
    String parentInstanceCode
) implements Serializable {
    public JobStatusSnapshot {
        if (eventId == null || eventId.isBlank() || instanceCode == null || instanceCode.isBlank() || !isStatus(status)) {
            throw new IllegalArgumentException("无效任务状态事件");
        }
        if ((TaskConstants.TASK_STATUS_RUNNING.equals(status) && (startTime == null || endTime != null)) ||
            (isTerminal(status) && endTime == null) ||
            (startTime != null && (startTime < 0 || (endTime != null && endTime < startTime))) ||
            (endTime != null && endTime < 0)) {
            throw new IllegalArgumentException("无效任务状态事件时间");
        }
    }

    public static boolean isTerminal(String status) {
        return TaskConstants.TASK_STATUS_SUCCESSFUL.equals(status) ||
            TaskConstants.TASK_STATUS_FAILED.equals(status) ||
            TaskConstants.TASK_STATUS_TIMEOUT.equals(status) ||
            TaskConstants.TASK_STATUS_INTERRUPTED.equals(status);
    }

    private static boolean isStatus(String status) {
        return TaskConstants.TASK_STATUS_RUNNING.equals(status) || isTerminal(status);
    }

    public static Long parseTime(String value) {
        return value == null || value.isBlank() || "null".equals(value) ? null : Long.valueOf(value);
    }
}
