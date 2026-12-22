package com.data.datafusion.service.jobevent;

import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import java.io.Serializable;
import java.util.UUID;

public class JobStatusEvent implements Serializable {
    // 保持旧版本 Java 序列化事件的兼容性。
    private static final long serialVersionUID = -744989026758390500L;

    private String eventId;
    private JobInstance jobInstance;

    private String status;

    private Long startTime;

    private Long endTime;


    /**
     * 状态事件只携带回写所需字段，避免与执行线程共享可变实例及其任务上下文。
     * 启动事件仍使用完整 JobInstance。
     */
    public static JobStatusEvent forStatus(JobInstance instance, String status, Long startTime, Long endTime) {
        JobInstance copy = new JobInstance();
        copy.setId(instance.getId());
        copy.setInstanceCode(instance.getInstanceCode());
        copy.setJobCode(instance.getJobCode());
        copy.setJobName(instance.getJobName());
        copy.setType(instance.getType());
        copy.setTenantId(instance.getTenantId());
        copy.setParentInstanceCode(instance.getParentInstanceCode());
        copy.setExecNode(instance.getExecNode());
        copy.setJobMessage(instance.getJobMessage());
        copy.setStatus(status);
        copy.setStartTime(startTime == null ? null : startTime.toString());
        copy.setEndTime(endTime == null ? null : endTime.toString());
        JobStatusEvent event = new JobStatusEvent();
        event.setEventId(UUID.randomUUID().toString());
        event.setJobInstance(copy);
        event.setStatus(status);
        event.setStartTime(startTime);
        event.setEndTime(endTime);
        return event;
    }

    public JobStatusSnapshot snapshot() {
        if (jobInstance == null) {
            throw new IllegalArgumentException("任务状态事件缺少实例");
        }
        String eventStatus = status == null ? jobInstance.getStatus() : status;
        Long eventStart = startTime == null ? JobStatusSnapshot.parseTime(jobInstance.getStartTime()) : startTime;
        Long eventEnd = TaskConstants.TASK_STATUS_RUNNING.equals(eventStatus)
            ? null
            : endTime == null ? JobStatusSnapshot.parseTime(jobInstance.getEndTime()) : endTime;
        if (eventId == null || eventId.isBlank()) {
            eventId = UUID.randomUUID().toString();
        }
        return new JobStatusSnapshot(
            eventId, jobInstance.getInstanceCode(), jobInstance.getTenantId(), eventStatus,
            jobInstance.getExecNode(), eventStart, eventEnd, jobInstance.getJobMessage(), jobInstance.getParentInstanceCode()
        );
    }

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }
    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Long getStartTime() {
        return startTime;
    }

    public void setStartTime(Long startTime) {
        this.startTime = startTime;
    }

    public Long getEndTime() {
        return endTime;
    }

    public void setEndTime(Long endTime) {
        this.endTime = endTime;
    }

    public JobInstance getJobInstance() {
        return jobInstance;
    }

    public void setJobInstance(JobInstance jobInstance) {
        this.jobInstance = jobInstance;
    }
}
