package com.data.job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.status.StatusStorageStrategy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * 验证位点状态按时间窗口合并落盘：窗口内的多次推进只写一次，任务结束用 flushStatus 强制补齐。
 */
class ExecutionContextStatusThrottleTest {

    @Test
    void throttlesRepeatedSavesWithinInterval() {
        RecordingStrategy strategy = new RecordingStrategy();
        ExecutionContext context = newContext(strategy);
        context.put("binlog.position", 1L);

        assertTrue(context.saveStatus());
        assertTrue(context.saveStatus());
        assertTrue(context.saveStatus());

        assertEquals(1, strategy.saves.get(), "同一窗口内只应落盘一次");
    }

    @Test
    void forceSaveBypassesThrottle() {
        RecordingStrategy strategy = new RecordingStrategy();
        ExecutionContext context = newContext(strategy);
        context.put("binlog.position", 1L);

        context.saveStatus();
        context.put("binlog.position", 2L);
        context.saveStatus();
        assertEquals(1, strategy.saves.get());

        assertTrue(context.flushStatus(), "force 落盘必须立即执行");
        assertEquals(2, strategy.saves.get());
    }

    @Test
    void zeroIntervalKeepsLegacyBehavior() {
        String previous = System.getProperty("datay.status.save.interval.ms");
        System.setProperty("datay.status.save.interval.ms", "0");
        try {
            RecordingStrategy strategy = new RecordingStrategy();
            ExecutionContext context = newContext(strategy);
            context.put("binlog.position", 1L);

            context.saveStatus();
            context.saveStatus();
            context.saveStatus();

            assertEquals(3, strategy.saves.get(), "间隔为 0 时应逐次落盘");
        } finally {
            if (previous == null) {
                System.clearProperty("datay.status.save.interval.ms");
            } else {
                System.setProperty("datay.status.save.interval.ms", previous);
            }
        }
    }

    private ExecutionContext newContext(StatusStorageStrategy strategy) {
        ExecutionContext context = new ExecutionContext();
        context.setJobCode("job");
        context.setStatusStorageStrategy(strategy);
        return context;
    }

    private static class RecordingStrategy implements StatusStorageStrategy {

        final AtomicInteger saves = new AtomicInteger();
        final List<Map<String, Object>> snapshots = new ArrayList<>();

        @Override
        public boolean saveStatus(Map<String, Object> status, String jobCode) {
            saves.incrementAndGet();
            snapshots.add(Map.copyOf(status));
            return true;
        }

        @Override
        public Map<String, Object> loadStatus(String jobCode) {
            return null;
        }

        @Override
        public boolean deleteStatus(String jobCode) {
            return true;
        }

        @Override
        public List<String> listJobCodes() {
            return List.of();
        }

        @Override
        public String getStrategyName() {
            return "recording";
        }
    }
}
