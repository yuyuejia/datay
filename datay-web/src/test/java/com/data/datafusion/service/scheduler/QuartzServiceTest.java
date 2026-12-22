package com.data.datafusion.service.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.config.DeploymentProperties;
import com.data.datafusion.domain.Job;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.JobRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.quartz.JobDetail;
import org.quartz.Scheduler;
import org.springframework.test.util.ReflectionTestUtils;

class QuartzServiceTest {

    @Test
    void addJobReplacesExistingTriggerInsteadOfFailingSilently() throws Exception {
        Scheduler scheduler = mock(Scheduler.class);
        QuartzService service = new QuartzService();
        ReflectionTestUtils.setField(service, "scheduler", scheduler);

        service.addJob(SchedulerQuartzTask.class, "job-1", QuartzService.GROUP_DATAFUSION, "0 30 1 * * ?", null);

        verify(scheduler).scheduleJob(any(JobDetail.class), anySet(), eq(true));
    }

    @Test
    void initJobSchedulerRestoresOnlineDatasetJobsIncludingAfterRestart() throws Exception {
        new DeploymentProperties().init();
        JobRepository jobRepository = mock(JobRepository.class);
        Scheduler scheduler = mock(Scheduler.class);
        Job datasetJob = new Job();
        datasetJob.setId("dataset-job-1");
        datasetJob.setType(TaskConstants.TASK_TYPE_DATASET);
        datasetJob.setCron("0 0 2 * * ?");
        datasetJob.setStatus(TaskConstants.TASK_STATUS_ONLINE);
        Job onlineWithoutCron = new Job();
        onlineWithoutCron.setId("job-without-cron");
        onlineWithoutCron.setType(TaskConstants.TASK_TYPE_DATASET);
        onlineWithoutCron.setStatus(TaskConstants.TASK_STATUS_ONLINE);
        when(jobRepository.findByStatus(TaskConstants.TASK_STATUS_ONLINE)).thenReturn(List.of(datasetJob, onlineWithoutCron));
        QuartzService service = new QuartzService();
        ReflectionTestUtils.setField(service, "scheduler", scheduler);
        ReflectionTestUtils.setField(service, "jobRepository", jobRepository);

        service.initJobScheduler();

        ArgumentCaptor<JobDetail> detailCaptor = ArgumentCaptor.forClass(JobDetail.class);
        verify(scheduler, times(2)).scheduleJob(detailCaptor.capture(), anySet(), eq(true));
        assertThat(detailCaptor.getAllValues().stream().map(detail -> detail.getKey().getName()).toList())
            .containsExactlyInAnyOrder("dataset-job-1", WaitingJobQuartzTask.TASK_NAME);
        verify(jobRepository).findByStatus(TaskConstants.TASK_STATUS_ONLINE);
    }

    @Test
    void addJobWithInvalidCronDoesNotBreakSchedulerInitialization() {
        Scheduler scheduler = mock(Scheduler.class);
        QuartzService service = new QuartzService();
        ReflectionTestUtils.setField(service, "scheduler", scheduler);

        assertThatCode(() ->
            service.addJob(SchedulerQuartzTask.class, "job-1", QuartzService.GROUP_DATAFUSION, "invalid-cron", null)
        ).doesNotThrowAnyException();
    }
}
