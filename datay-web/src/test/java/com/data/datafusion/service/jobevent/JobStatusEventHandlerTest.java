package com.data.datafusion.service.jobevent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.data.datafusion.domain.JobInstance;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.dao.TransientDataAccessResourceException;

class JobStatusEventHandlerTest {

    @Test
    void continuesAfterDatabaseFailureAndInvalidEvent() throws InterruptedException {
        IEventService service = mock(IEventService.class);
        JobStatusEvent failed = event("failed");
        JobStatusEvent next = event("next");
        JobStatusEventHandler handler = spy(new JobStatusEventHandler());
        doThrow(new TransientDataAccessResourceException("database unavailable")).when(handler).processEvent(failed);
        doNothing().when(handler).processEvent(next);
        when(service.takeJobStatusEvent()).thenReturn(failed, new JobStatusEvent(), next).thenThrow(new InterruptedException());

        try (MockedStatic<EventServiceFactory> factory = mockStatic(EventServiceFactory.class)) {
            factory.when(EventServiceFactory::getEventService).thenReturn(service);
            handler.run();
            verify(handler).processEvent(next);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private JobStatusEvent event(String code) {
        JobInstance instance = new JobInstance();
        instance.setInstanceCode(code);
        JobStatusEvent event = new JobStatusEvent();
        event.setJobInstance(instance);
        event.setStatus("RUNNING");
        return event;
    }
}
