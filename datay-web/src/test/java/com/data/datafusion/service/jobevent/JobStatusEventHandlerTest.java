package com.data.datafusion.service.jobevent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.service.JobInstanceService;
import com.data.datafusion.service.alert.AlertEventService;
import com.data.datafusion.util.SpringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.MockedStatic;
import org.springframework.dao.TransientDataAccessResourceException;

@Timeout(10)
class JobStatusEventHandlerTest {

    @Test
    void continuesAfterDatabaseQueryAndSaveFailures() {
        IEventService eventService = mock(IEventService.class);
        JobInstanceService instanceService = mock(JobInstanceService.class);
        AlertEventService alertService = mock(AlertEventService.class);
        JobInstance saveFailure = instance("save-failure", TaskConstants.TASK_STATUS_APPENDING);
        JobInstance next = instance("next", TaskConstants.TASK_STATUS_APPENDING);

        when(eventService.takeJobStatusEvent())
            .thenReturn(
                event("query-failure", TaskConstants.TASK_STATUS_RUNNING),
                event("save-failure", TaskConstants.TASK_STATUS_RUNNING),
                event("next", TaskConstants.TASK_STATUS_RUNNING)
            )
            .thenThrow(new RuntimeException(new InterruptedException()));
        when(instanceService.findOneJobInstanceByInstanceCode("query-failure"))
            .thenThrow(new TransientDataAccessResourceException("query failed"));
        when(instanceService.findOneJobInstanceByInstanceCode("save-failure")).thenReturn(saveFailure);
        when(instanceService.findOneJobInstanceByInstanceCode("next")).thenReturn(next);
        doThrow(new TransientDataAccessResourceException("save failed")).when(instanceService).save(same(saveFailure));

        runHandler(eventService, instanceService, alertService);

        verify(instanceService).findOneJobInstanceByInstanceCode("query-failure");
        verify(instanceService).save(same(saveFailure));
        verify(instanceService).save(same(next));
        assertThat(next.getStatus()).isEqualTo(TaskConstants.TASK_STATUS_RUNNING);
        verify(alertService).onJobInstanceStatus(same(next));
        verifyNoMoreInteractions(alertService);
    }

    @Test
    void ignoresInvalidEventsAndFallsBackToInstanceStatus() {
        IEventService eventService = mock(IEventService.class);
        JobInstanceService instanceService = mock(JobInstanceService.class);
        AlertEventService alertService = mock(AlertEventService.class);
        JobStatusEvent fallback = event("fallback", TaskConstants.TASK_STATUS_INTERRUPTED);
        fallback.setStatus(null);
        fallback.setEndTime(200L);
        JobInstance next = instance("fallback", TaskConstants.TASK_STATUS_RUNNING);

        when(eventService.takeJobStatusEvent())
            .thenReturn(
                null,
                new JobStatusEvent(),
                event(" ", TaskConstants.TASK_STATUS_RUNNING),
                event("missing-status", null),
                fallback
            )
            .thenThrow(new RuntimeException(new InterruptedException()));
        when(instanceService.findOneJobInstanceByInstanceCode("fallback")).thenReturn(next);

        runHandler(eventService, instanceService, alertService);

        verify(instanceService, times(1)).findOneJobInstanceByInstanceCode(any());
        verify(instanceService, times(1)).save(any(JobInstance.class));
        assertThat(next.getStatus()).isEqualTo(TaskConstants.TASK_STATUS_INTERRUPTED);
        assertThat(next.getEndTime()).isEqualTo("200");
    }

    @Test
    void continuesAfterQueueFailureAndExitsWhenInterrupted() {
        IEventService eventService = mock(IEventService.class);
        JobInstanceService instanceService = mock(JobInstanceService.class);
        AlertEventService alertService = mock(AlertEventService.class);
        JobInstance next = instance("next", TaskConstants.TASK_STATUS_APPENDING);

        when(eventService.takeJobStatusEvent())
            .thenThrow(new IllegalStateException("queue unavailable"))
            .thenReturn(event("next", TaskConstants.TASK_STATUS_RUNNING))
            .thenThrow(new RuntimeException(new InterruptedException()));
        when(instanceService.findOneJobInstanceByInstanceCode("next")).thenReturn(next);

        runHandler(eventService, instanceService, alertService);

        verify(instanceService).save(same(next));
        verify(eventService, times(3)).takeJobStatusEvent();
    }

    private void runHandler(IEventService eventService, JobInstanceService instanceService, AlertEventService alertService) {
        try (
            MockedStatic<EventServiceFactory> factory = mockStatic(EventServiceFactory.class);
            MockedStatic<SpringUtils> spring = mockStatic(SpringUtils.class)
        ) {
            factory.when(EventServiceFactory::getEventService).thenReturn(eventService);
            spring.when(() -> SpringUtils.getBean(JobInstanceService.class)).thenReturn(instanceService);
            spring.when(() -> SpringUtils.getBean(AlertEventService.class)).thenReturn(alertService);
            new JobStatusEventHandler().run();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private JobStatusEvent event(String code, String status) {
        JobStatusEvent event = new JobStatusEvent();
        event.setJobInstance(instance(code, status));
        event.setStatus(status);
        return event;
    }

    private JobInstance instance(String code, String status) {
        JobInstance instance = new JobInstance();
        instance.setInstanceCode(code);
        instance.setType(TaskConstants.TASK_TYPE_ETL);
        instance.setStatus(status);
        return instance;
    }
}
