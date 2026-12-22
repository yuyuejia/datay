package com.data.datafusion.service.jobevent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.service.jobevent.JobStatusRetryStore.PendingEvent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.dao.TransientDataAccessResourceException;

class JobStatusEventHandlerTest {

    @Test
    void continuesAfterDatabaseFailureAndInvalidEvent() throws InterruptedException {
        IEventService service = mock(IEventService.class);
        JobStatusRetryStore store = mock(JobStatusRetryStore.class);
        when(service.statusRetryStore()).thenReturn(store);
        when(store.load()).thenReturn(Map.of());
        JobStatusEvent failed = event("failed", "RUNNING", null);
        JobStatusEvent next = event("next", "RUNNING", null);
        JobStatusEventHandler handler = spy(new JobStatusEventHandler());
        doReturn(1000L).when(handler).now();
        doNothing().when(handler).pause(anyLong());
        doThrow(new TransientDataAccessResourceException("database unavailable")).when(handler).processSnapshot(failed.snapshot());
        doNothing().when(handler).processSnapshot(next.snapshot());
        when(service.pollJobStatusEvent(1, TimeUnit.SECONDS))
            .thenReturn(failed, new JobStatusEvent(), next).thenThrow(new InterruptedException());

        try (MockedStatic<EventServiceFactory> factory = mockStatic(EventServiceFactory.class)) {
            factory.when(EventServiceFactory::getEventService).thenReturn(service);
            handler.run();
            verify(handler, times(3)).processSnapshot(failed.snapshot());
            verify(handler).processSnapshot(next.snapshot());
            verify(store).save(eq("failed"), anyList());
            verify(store).quarantine(any());
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void preservesOrderAndRecoversAfterDatabaseReturns() throws InterruptedException {
        JobStatusRetryStore store = mock(JobStatusRetryStore.class);
        Map<String, List<PendingEvent>> pending = new LinkedHashMap<>();
        JobStatusEvent running = event("instance", "RUNNING", null);
        JobStatusEvent completed = event("instance", "SUCCESSFUL", 200L);
        JobStatusEvent unrelated = event("other", "RUNNING", null);
        JobStatusEventHandler handler = spy(new JobStatusEventHandler());
        doReturn(1000L).when(handler).now();
        doNothing().when(handler).pause(anyLong());
        doThrow(new TransientDataAccessResourceException("database unavailable"))
            .doThrow(new TransientDataAccessResourceException("database unavailable"))
            .doThrow(new TransientDataAccessResourceException("database unavailable"))
            .doNothing().when(handler).processSnapshot(running.snapshot());
        doNothing().when(handler).processSnapshot(completed.snapshot());
        doNothing().when(handler).processSnapshot(unrelated.snapshot());

        handler.consumeEvent(running, store, pending);
        handler.consumeEvent(completed, store, pending);
        handler.consumeEvent(unrelated, store, pending);
        assertThat(pending.get("instance")).hasSize(2);
        verify(handler, never()).processSnapshot(completed.snapshot());
        verify(handler).processSnapshot(unrelated.snapshot());

        doReturn(31_000L).when(handler).now();
        handler.retryOneDue(store, pending);
        assertThat(pending.get("instance")).hasSize(1);
        handler.retryOneDue(store, pending);
        assertThat(pending).isEmpty();
        verify(handler, times(4)).processSnapshot(running.snapshot());
        verify(handler).processSnapshot(completed.snapshot());
        verify(store).save("instance", List.of());
    }

    @Test
    void retriesFailedPersistenceAndContinuesDelayedDatabaseRetry() throws InterruptedException {
        JobStatusRetryStore store = mock(JobStatusRetryStore.class);
        Map<String, List<PendingEvent>> pending = new LinkedHashMap<>();
        JobStatusEvent running = event("instance", "RUNNING", null);
        JobStatusEventHandler handler = spy(new JobStatusEventHandler());
        doReturn(1000L).when(handler).now();
        doNothing().when(handler).pause(anyLong());
        doThrow(new TransientDataAccessResourceException("database unavailable"))
            .when(handler).processSnapshot(running.snapshot());
        doThrow(new IllegalStateException("temporary store failure")).doNothing().when(store).save(eq("instance"), anyList());

        handler.consumeEvent(running, store, pending);
        assertThat(pending.get("instance")).hasSize(1);
        verify(store, times(2)).save(eq("instance"), anyList());
        doReturn(31_000L).when(handler).now();
        handler.retryOneDue(store, pending);
        PendingEvent head = pending.get("instance").get(0);
        assertThat(head.retryCount()).isEqualTo(4);
        assertThat(head.retryAt()).isEqualTo(91_000L);
        verify(handler, times(4)).processSnapshot(running.snapshot());
    }
    private JobStatusEvent event(String code, String status, Long end) {
        JobInstance instance = new JobInstance();
        instance.setInstanceCode(code);
        return JobStatusEvent.forStatus(instance, status, 100L, end);
    }
}
