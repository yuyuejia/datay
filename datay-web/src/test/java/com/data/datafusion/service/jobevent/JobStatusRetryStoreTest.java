package com.data.datafusion.service.jobevent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.data.datafusion.service.jobevent.JobStatusRetryStore.PendingEvent;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.redisson.api.RMap;

class JobStatusRetryStoreTest {

    @TempDir
    Path directory;

    @Test
    void localStoreRestoresOrderedFailuresAndRemovesCompletedRecords() {
        JobStatusRetryStore store = JobStatusRetryStore.local(directory);
        List<PendingEvent> events = events();
        store.save("instance", events);

        JobStatusRetryStore restarted = JobStatusRetryStore.local(directory);
        assertThat(restarted.load()).containsEntry("instance", events);
        restarted.save("instance", List.of());
        assertThat(JobStatusRetryStore.local(directory).load()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisStoreRestoresAndRemovesRecords() {
        RMap<String, String> pending = mock(RMap.class);
        RMap<String, String> invalid = mock(RMap.class);
        Map<String, String> values = new HashMap<>();
        when(pending.put(anyString(), anyString())).thenAnswer(invocation ->
            values.put(invocation.getArgument(0), invocation.getArgument(1))
        );
        when(pending.readAllMap()).thenAnswer(invocation -> new HashMap<>(values));
        when(pending.remove(anyString())).thenAnswer(invocation -> values.remove(invocation.getArgument(0)));
        JobStatusRetryStore store = new JobStatusRetryStore.RedisStore(pending, invalid);
        List<PendingEvent> events = events();
        store.save("instance", events);

        JobStatusRetryStore restarted = new JobStatusRetryStore.RedisStore(pending, invalid);
        assertThat(restarted.load()).containsEntry("instance", events);
        restarted.save("instance", List.of());
        assertThat(restarted.load()).isEmpty();
    }

    @Test
    void isolatesInvalidEventsWithoutBlockingPendingRecovery() {
        JobStatusRetryStore store = JobStatusRetryStore.local(directory);
        store.save("instance", events());
        store.quarantine(new JobStatusRetryStore.InvalidEvent(
            "invalid", "other", "UNKNOWN", null, "invalid event", 1000
        ));
        assertThat(store.load()).containsEntry("instance", events());
        assertThat(directory.toFile().listFiles((dir, name) -> name.endsWith(".invalid.json"))).hasSize(1);
    }
    private List<PendingEvent> events() {
        return List.of(
            new PendingEvent(new JobStatusSnapshot("1", "instance", "1", "RUNNING", null, 100L, null, null, null), 3, 1000, "failure"),
            new PendingEvent(new JobStatusSnapshot("2", "instance", "1", "SUCCESSFUL", null, 100L, 200L, null, null), 0, 0, null)
        );
    }
}
