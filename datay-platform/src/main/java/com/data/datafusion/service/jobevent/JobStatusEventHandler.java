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
                if (event == null || event.getJobInstance() == null || event.getJobInstance().getInstanceCode() == null) {
                    log.warn("忽略无效任务状态事件");
                    continue;
                }
                processEvent(event);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.error(
                    "任务状态事件处理失败: instanceCode={}, status={}",
                    event == null || event.getJobInstance() == null ? null : event.getJobInstance().getInstanceCode(),
                    event == null ? null : event.getStatus(),
                    e
                );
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

    void processEvent(JobStatusEvent event) {
        JobInstanceService jobInstanceService = SpringUtils.getBean(JobInstanceService.class);
        //            jobInstanceService.save(event.getJobInstance());
        //重新从数据库获取最新的JobInstance，避免使用过时的对象
        JobInstance latestJobInstance = jobInstanceService.findOneJobInstanceByInstanceCode(event.getJobInstance().getInstanceCode());
        if (latestJobInstance != null) {
            if (TaskConstants.TASK_STATUS_INTERRUPTED.equals(event.getStatus())) {
                latestJobInstance.setStatus(event.getStatus());
                latestJobInstance.setEndTime(String.valueOf(event.getEndTime()));
            } else {
                latestJobInstance.setExecNode(event.getJobInstance().getExecNode());
                // 事件中的 JobInstance 会被执行线程复用并继续修改，状态必须以事件快照为准，
                // 否则 RUNNING 事件可能被读成 FAILED，导致告警重复累计。
                String eventStatus = event.getStatus() == null ? event.getJobInstance().getStatus() : event.getStatus();
                latestJobInstance.setStatus(eventStatus);
                latestJobInstance.setStartTime(event.getJobInstance().getStartTime());
                latestJobInstance.setEndTime(event.getJobInstance().getEndTime());
            }
            // 失败日志由执行节点写入事件，需要同步落库，供告警内容使用。
            if (event.getJobInstance().getJobMessage() != null && !event.getJobInstance().getJobMessage().isBlank()) {
                latestJobInstance.setJobMessage(event.getJobInstance().getJobMessage());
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
            event.getJobInstance().getJobCode(),
            event.getJobInstance().getType(),
            event.getStatus()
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
