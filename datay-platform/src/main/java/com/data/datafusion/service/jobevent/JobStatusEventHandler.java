package com.data.datafusion.service.jobevent;

import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.service.DataQualityWorkOrderGenerationService;
import com.data.datafusion.service.DatasetPersistenceService;
import com.data.datafusion.service.JobInstanceService;
import com.data.datafusion.service.alert.AlertEventService;
import com.data.datafusion.service.datamap.DataMapIndexService;
import com.data.datafusion.service.jobevent.JobStatusRetryStore.InvalidEvent;
import com.data.datafusion.service.jobevent.JobStatusRetryStore.PendingEvent;
import com.data.datafusion.util.SpringUtils;
import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

public class JobStatusEventHandler implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(JobStatusEventHandler.class);

    private static final int IMMEDIATE_ATTEMPTS = 3;
    private static final long INITIAL_RETRY_DELAY = 30_000;
    private static final long MAX_RETRY_DELAY = 300_000;

    @Override
    public void run() {
        Map<String, List<PendingEvent>> pending = null;
        IEventService eventService = null;
        JobStatusRetryStore store = null;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                if (pending == null) {
                    eventService = EventServiceFactory.getEventService();
                    store = eventService.statusRetryStore();
                    pending = new LinkedHashMap<>(store.load());
                    log.info("任务状态恢复队列已加载: instances={}", pending.size());
                }
                retryOneDue(store, pending);
                JobStatusEvent event = eventService.pollJobStatusEvent(1, TimeUnit.SECONDS);
                if (event != null) {
                    consumeEvent(event, store, pending);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.error("任务状态消费异常", e);
                try {
                    pause(1000);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    void consumeEvent(JobStatusEvent event, JobStatusRetryStore store, Map<String, List<PendingEvent>> pending)
        throws InterruptedException {
        JobStatusSnapshot snapshot;
        try {
            snapshot = event.snapshot();
        } catch (RuntimeException e) {
            String eventId = event.getEventId() == null || event.getEventId().isBlank() ? UUID.randomUUID().toString() : event.getEventId();
            InvalidEvent invalid = new InvalidEvent(
                eventId, event.getJobInstance() == null ? null : event.getJobInstance().getInstanceCode(),
                event.getStatus(), null, failureReason(e), now()
            );
            log.error("隔离无效任务状态事件: instanceCode={}, eventId={}", invalid.instanceCode(), eventId, e);
            persist(() -> store.quarantine(invalid));
            return;
        }

        String code = snapshot.instanceCode();
        if (pending.containsKey(code)) {
            List<PendingEvent> events = new ArrayList<>(pending.get(code));
            events.add(new PendingEvent(snapshot, 0, 0, null));
            savePending(store, pending, code, events);
            return;
        }

        RuntimeException failure = applyWithRetry(snapshot, IMMEDIATE_ATTEMPTS);
        if (failure != null) {
            if (isDatabaseFailure(failure)) {
                savePending(store, pending, code, List.of(
                    new PendingEvent(snapshot, IMMEDIATE_ATTEMPTS, now() + INITIAL_RETRY_DELAY, failureReason(failure))
                ));
                log.warn("任务状态已加入恢复队列: instanceCode={}, eventId={}", code, snapshot.eventId());
            } else {
                isolate(store, snapshot, failure);
            }
        }
    }

    void retryOneDue(JobStatusRetryStore store, Map<String, List<PendingEvent>> pending) throws InterruptedException {
        String code = null;
        long earliest = Long.MAX_VALUE;
        long currentTime = now();
        for (Map.Entry<String, List<PendingEvent>> entry : pending.entrySet()) {
            PendingEvent head = entry.getValue().get(0);
            if (head.retryAt() <= currentTime && head.retryAt() < earliest) {
                code = entry.getKey();
                earliest = head.retryAt();
            }
        }
        if (code == null) {
            return;
        }

        List<PendingEvent> events = new ArrayList<>(pending.get(code));
        PendingEvent head = events.get(0);
        int attempts = head.retryCount() == 0 ? IMMEDIATE_ATTEMPTS : 1;
        RuntimeException failure = applyWithRetry(head.snapshot(), attempts);
        if (failure != null && isDatabaseFailure(failure)) {
            int count = head.retryCount() + attempts;
            long delay = Math.min(MAX_RETRY_DELAY, INITIAL_RETRY_DELAY << Math.min(4, Math.max(0, count - IMMEDIATE_ATTEMPTS)));
            events.set(0, new PendingEvent(head.snapshot(), count, now() + delay, failureReason(failure)));
        } else {
            if (failure != null) {
                isolate(store, head.snapshot(), failure);
            } else {
                log.info("任务状态恢复完成: instanceCode={}, eventId={}", code, head.snapshot().eventId());
            }
            events.remove(0);
        }
        savePending(store, pending, code, events);
    }

    private RuntimeException applyWithRetry(JobStatusSnapshot snapshot, int attempts) throws InterruptedException {
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                processSnapshot(snapshot);
                return null;
            } catch (RuntimeException e) {
                log.error(
                    "任务状态回写失败: instanceCode={}, eventId={}, status={}, attempt={}",
                    snapshot.instanceCode(), snapshot.eventId(), snapshot.status(), attempt, e
                );
                logSqlErrors(e);
                if (!isDatabaseFailure(e) || attempt == attempts) {
                    return e;
                }
                pause(1000L * attempt);
            }
        }
        throw new IllegalStateException("无效重试次数");
    }

    private boolean isDatabaseFailure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof DataAccessException || cause instanceof PersistenceException ||
                cause instanceof TransactionException || cause instanceof SQLException) {
                return true;
            }
        }
        return false;
    }

    private void logSqlErrors(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                SQLException next = sql.getNextException();
                log.warn("任务状态回写 JDBC 错误: code={}, state={}", sql.getErrorCode(), sql.getSQLState());
                // 驱动可能通过 nextException 返回更具体的 ISAM 错误。
                for (int count = 0; next != null && next != sql && count < 10; count++, next = next.getNextException()) {
                    log.warn("任务状态回写 JDBC 附加错误: code={}, state={}, message={}", next.getErrorCode(), next.getSQLState(), next.getMessage());
                }
            }
        }
    }

    private void isolate(JobStatusRetryStore store, JobStatusSnapshot snapshot, RuntimeException failure) throws InterruptedException {
        InvalidEvent invalid = new InvalidEvent(
            snapshot.eventId(), snapshot.instanceCode(), snapshot.status(), snapshot, failureReason(failure), now()
        );
        log.error("隔离无法处理的任务状态事件: instanceCode={}, eventId={}", snapshot.instanceCode(), snapshot.eventId(), failure);
        persist(() -> store.quarantine(invalid));
    }

    private String failureReason(Throwable failure) {
        String message = failure.getMessage();
        String reason = failure.getClass().getSimpleName() + (message == null ? "" : ": " + message);
        return reason.length() > 1000 ? reason.substring(0, 1000) : reason;
    }

    private void savePending(
        JobStatusRetryStore store, Map<String, List<PendingEvent>> pending, String code, List<PendingEvent> events
    ) throws InterruptedException {
        persist(() -> store.save(code, events));
        if (events.isEmpty()) {
            pending.remove(code);
        } else {
            pending.put(code, List.copyOf(events));
        }
    }

    // 存储故障时保留当前事件，暂停继续取队列，避免一次持久化失败导致事件静默丢失。
    private void persist(Runnable write) throws InterruptedException {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                write.run();
                return;
            } catch (RuntimeException e) {
                log.error("保存任务状态恢复记录失败，将重试", e);
                pause(1000);
            }
        }
        throw new InterruptedException();
    }

    void pause(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }

    long now() {
        return System.currentTimeMillis();
    }

    void processSnapshot(JobStatusSnapshot snapshot) {
        JobInstanceService jobInstanceService = SpringUtils.getBean(JobInstanceService.class);
        JobInstance latestJobInstance = jobInstanceService.applyJobStatus(snapshot);
        if (latestJobInstance != null) {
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
            log.info(
                "######TaskStatusEvent: Code:{},Type:{},status:{},instanceCode:{}",
                latestJobInstance.getJobCode(), latestJobInstance.getType(), snapshot.status(), snapshot.instanceCode()
            );
        } else {
            log.debug("跳过已处理或过期的任务状态: instanceCode={}, eventId={}", snapshot.instanceCode(), snapshot.eventId());
        }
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
