package com.data.datafusion.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.data.datafusion.IntegrationTest;
import com.data.datafusion.domain.ETLTask;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.security.TenantContext;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * 校验 master 启动对账使用的实时任务查询：只返回 RUNNING 的顶层 STREAM 实例。
 */
@IntegrationTest
@Transactional
class RealtimeTaskRecoveryQueryIT {

    @Autowired
    private ETLTaskRepository etlTaskRepository;

    @Autowired
    private JobInstanceRepository jobInstanceRepository;

    @Test
    void returnsOnlyRunningTopLevelStreamInstances() {
        TenantContext.setTenantId(1L);
        try {
            createTaskAndInstance("stream-running", TaskConstants.ETL_TASK_KIND_STREAM, TaskConstants.TASK_STATUS_RUNNING, null);
            createTaskAndInstance("batch-running", TaskConstants.ETL_TASK_KIND_BATCH, TaskConstants.TASK_STATUS_RUNNING, null);
            createTaskAndInstance("stream-success", TaskConstants.ETL_TASK_KIND_STREAM, TaskConstants.TASK_STATUS_SUCCESSFUL, null);
            createTaskAndInstance(
                "stream-sub-running",
                TaskConstants.ETL_TASK_KIND_STREAM,
                TaskConstants.TASK_STATUS_RUNNING,
                "parent-instance"
            );

            List<String> streamJobIds = etlTaskRepository.findJobIdsByType(TaskConstants.ETL_TASK_KIND_STREAM);
            assertThat(streamJobIds)
                .contains("job-stream-running", "job-stream-success", "job-stream-sub-running")
                .doesNotContain("job-batch-running");

            List<JobInstance> result = jobInstanceRepository.findTopLevelInstancesByStatusAndJobCodes(
                TaskConstants.TASK_STATUS_RUNNING,
                streamJobIds
            );

            assertThat(result)
                .extracting(JobInstance::getInstanceCode)
                .contains("instance-stream-running")
                .doesNotContain(
                    "instance-batch-running",
                    "instance-stream-success",
                    "instance-stream-sub-running"
                );
        } finally {
            TenantContext.clear();
        }
    }

    private void createTaskAndInstance(String suffix, String taskType, String status, String parentInstanceCode) {
        String jobId = "job-" + suffix;
        ETLTask task = new ETLTask();
        task.setTaskName("task-" + suffix);
        task.setTaskCode("task-code-" + suffix);
        task.setJobId(jobId);
        task.setType(taskType);
        task.setTenantId("1");
        etlTaskRepository.saveAndFlush(task);

        JobInstance instance = new JobInstance();
        instance.setInstanceCode("instance-" + suffix);
        instance.setJobName(task.getTaskName());
        instance.setJobCode(jobId);
        instance.setType(TaskConstants.TASK_TYPE_ETL);
        instance.setStatus(status);
        instance.setTenantId("1");
        instance.setParentInstanceCode(parentInstanceCode);
        instance.setCreateTime(ZonedDateTime.now());
        jobInstanceRepository.saveAndFlush(instance);
    }
}
