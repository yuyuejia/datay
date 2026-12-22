package com.data.datafusion.service.jobevent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.JobInstanceRepository;
import com.data.datafusion.repository.JobRepository;
import com.data.datafusion.service.JobInstanceService;
import com.data.datafusion.service.mapper.JobInstanceMapper;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class JobStatusSnapshotTest {

    @Test
    void snapshotDoesNotShareMutableInstance() {
        JobInstance instance = instance("APPENDING", null, null);
        instance.setJobContext("private context");
        JobStatusEvent event = JobStatusEvent.forStatus(instance, TaskConstants.TASK_STATUS_RUNNING, 100L, null);
        instance.setStatus(TaskConstants.TASK_STATUS_SUCCESSFUL);
        instance.setEndTime("150");
        instance.setJobMessage("later message");

        JobStatusSnapshot snapshot = event.snapshot();
        assertThat(snapshot.status()).isEqualTo(TaskConstants.TASK_STATUS_RUNNING);
        assertThat(snapshot.startTime()).isEqualTo(100L);
        assertThat(snapshot.endTime()).isNull();
        assertThat(snapshot.jobMessage()).isNull();
        assertThat(event.getJobInstance().getJobContext()).isNull();
        assertThat(event.snapshot().eventId()).isEqualTo(snapshot.eventId());
    }

    @Test
    void ignoresOldRunningAndDuplicateTerminalEvents() {
        JobInstanceRepository repository = mock(JobInstanceRepository.class);
        JobInstance current = instance("SUCCESSFUL", "100", "200");
        when(repository.findByInstanceCode("instance")).thenReturn(Optional.of(current));
        JobInstanceService service = new JobInstanceService(repository, mock(JobRepository.class), mock(JobInstanceMapper.class));

        assertThat(service.applyJobStatus(snapshot("RUNNING", 100L, null))).isNull();
        assertThat(service.applyJobStatus(snapshot("RUNNING", 300L, null))).isNull();
        assertThat(service.applyJobStatus(snapshot("SUCCESSFUL", 100L, 200L))).isNull();
        verify(repository, never()).updateStatusIfCurrent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void acceptsNewDagAttemptAndIgnoresDelayedPreviousAttempt() {
        JobInstanceRepository repository = mock(JobInstanceRepository.class);
        JobInstance current = instance("FAILED", "100", "200");
        current.setParentInstanceCode("parent");
        when(repository.findByInstanceCode("instance")).thenReturn(Optional.of(current));
        when(repository.updateStatusIfCurrent(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(),
            anyString(), isNull(), isNull(), isNull())).thenReturn(1);
        JobInstanceService service = new JobInstanceService(repository, mock(JobRepository.class), mock(JobInstanceMapper.class));

        assertThat(service.applyJobStatus(snapshot("RUNNING", 300L, null))).isNotNull();
        assertThat(current.getStartTime()).isEqualTo("300");
        assertThat(current.getEndTime()).isNull();
        assertThat(service.applyJobStatus(snapshot("FAILED", 100L, 200L))).isNull();
    }

    private JobStatusSnapshot snapshot(String status, Long start, Long end) {
        return new JobStatusSnapshot("event", "instance", "1", status, null, start, end, null);
    }

    private JobInstance instance(String status, String start, String end) {
        JobInstance instance = new JobInstance();
        instance.setId("id");
        instance.setInstanceCode("instance");
        instance.setTenantId("1");
        instance.setStatus(status);
        instance.setStartTime(start);
        instance.setEndTime(end);
        return instance;
    }
}
