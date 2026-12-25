package com.data.datafusion.service.jobevent;

import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.service.DataQualityWorkOrderGenerationService;
import com.data.datafusion.service.DatasetPersistenceService;
import com.data.datafusion.service.JobInstanceService;
import com.data.datafusion.service.alert.AlertEventService;
import com.data.datafusion.service.datamap.DataMapIndexService;
import com.data.datafusion.util.SpringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class JobStatusEventHandler implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(JobStatusEventHandler.class);

    @Override
    public void run() {
        while (!Thread.currentThread().isInterrupted()) {
            JobStatusEvent event = null;
            try {
                event = EventServiceFactory.getEventService().takeJobStatusEvent();
                processEvent(event);
            } catch (Exception e) {
                // 队列实现会将 InterruptedException 包装为 RuntimeException。
                if (Thread.currentThread().isInterrupted() || e.getCause() instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    return;
                }

                JobInstance instance = event == null ? null : event.getJobInstance();
                log.error(
                    "任务状态事件处理失败: instanceCode={}, status={}",
                    instance == null ? null : instance.getInstanceCode(),
                    event == null ? null : event.getStatus(),
                    e
                );

                // 获取队列异常时稍作等待，避免连续失败导致循环空转。
                if (event == null) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    private void processEvent(JobStatusEvent event) {
        JobInstance instance = event == null ? null : event.getJobInstance();
        if (instance == null || instance.getInstanceCode() == null || instance.getInstanceCode().isBlank()) {
            log.warn("忽略缺少实例编码的任务状态事件");
            return;
        }

        // 事件中的 JobInstance 可能已被执行线程修改，优先使用事件记录的状态。
        String eventStatus = event.getStatus() == null ? instance.getStatus() : event.getStatus();
        if (eventStatus == null || eventStatus.isBlank()) {
            log.warn("忽略缺少状态的任务状态事件: instanceCode={}", instance.getInstanceCode());
            return;
        }

        JobInstanceService jobInstanceService = SpringUtils.getBean(JobInstanceService.class);
        // 重新从数据库获取最新的 JobInstance，避免使用过时的对象。
        JobInstance latestJobInstance = jobInstanceService.findOneJobInstanceByInstanceCode(instance.getInstanceCode());
        if (latestJobInstance != null) {
            if (TaskConstants.TASK_STATUS_INTERRUPTED.equals(eventStatus)) {
                latestJobInstance.setStatus(eventStatus);
                latestJobInstance.setEndTime(String.valueOf(event.getEndTime()));
            } else {
                latestJobInstance.setExecNode(instance.getExecNode());
                latestJobInstance.setStatus(eventStatus);
                latestJobInstance.setStartTime(instance.getStartTime());
                latestJobInstance.setEndTime(instance.getEndTime());
            }
            // 失败日志由执行节点写入事件，需要同步落库，供告警内容使用。
            if (instance.getJobMessage() != null && !instance.getJobMessage().isBlank()) {
                latestJobInstance.setJobMessage(instance.getJobMessage());
            }
            jobInstanceService.save(latestJobInstance);
            if (TaskConstants.TASK_TYPE_DATASET.equalsIgnoreCase(latestJobInstance.getType())) {
                try {
                    SpringUtils.getBean(DatasetPersistenceService.class).updateFromJobInstance(latestJobInstance);
                } catch (Exception e) {
                    // 持久化状态是旁路能力，不能影响任务状态事件循环。
                    log.error("Failed to update dataset persistence status for instance {}", latestJobInstance.getInstanceCode(), e);
                }
            }
            try {
                SpringUtils.getBean(AlertEventService.class).onJobInstanceStatus(latestJobInstance);
            } catch (Exception e) {
                // 告警是旁路能力，任何异常都不能影响任务状态事件循环。
                log.error("Failed to submit alert event for instance {}", latestJobInstance.getInstanceCode(), e);
            }
            if (
                TaskConstants.TASK_TYPE_DATA_QUALITY.equalsIgnoreCase(latestJobInstance.getType()) &&
                isTerminalStatus(latestJobInstance.getStatus())
            ) {
                try {
                    SpringUtils
                        .getBean(DataQualityWorkOrderGenerationService.class)
                        .generateForInstanceAsync(latestJobInstance.getId(), latestJobInstance.getJobCode(), latestJobInstance.getTenantId());
                } catch (Exception e) {
                    // 自动建单是旁路能力，不能影响任务状态事件循环。
                    log.error("Failed to generate quality work orders for instance {}", latestJobInstance.getInstanceCode(), e);
                }
            }
            if (
                TaskConstants.TASK_TYPE_METADATA_COLLECT.equalsIgnoreCase(latestJobInstance.getType()) &&
                TaskConstants.TASK_STATUS_SUCCESSFUL.equalsIgnoreCase(latestJobInstance.getStatus())
            ) {
                try {
                    SpringUtils.getBean(DataMapIndexService.class).markStale(latestJobInstance.getTenantId());
                } catch (Exception e) {
                    // 数据地图是旁路能力，采集成功事件不能因索引刷新失败而中断。
                    log.warn("Failed to mark data map index stale for tenant {}", latestJobInstance.getTenantId(), e);
                }
            }
        }

        log.info(
            "######TaskStatusEvent: Code:{},Type:{},status:{}",
            instance.getJobCode(),
            instance.getType(),
            eventStatus
        );
    }

    private boolean isTerminalStatus(String status) {
        return (
            TaskConstants.TASK_STATUS_SUCCESSFUL.equalsIgnoreCase(status) ||
            TaskConstants.TASK_STATUS_FAILED.equalsIgnoreCase(status) ||
            TaskConstants.TASK_STATUS_INTERRUPTED.equalsIgnoreCase(status) ||
            TaskConstants.TASK_STATUS_TIMEOUT.equalsIgnoreCase(status)
        );
    }
}
