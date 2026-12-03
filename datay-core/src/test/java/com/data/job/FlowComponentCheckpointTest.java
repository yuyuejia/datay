package com.data.job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.data.status.LocalFileStatusStorageStrategy;
import com.data.status.StatusStorageException;
import com.data.status.StatusStorageStrategy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 验证检查点保存失败会中止组件，而不是继续推进消费位点。
 */
class FlowComponentCheckpointTest {

    @Test
    void saveStatusFailureStopsComponentEvenWithErrorIgnore() {
        ExecutionContext context = newContext(new FailingStatusStorageStrategy());
        FlowComponent component = newSink(context);

        FlowFile flowFile = new FlowFile();
        flowFile.setStatus("kafkaOffset.topic.0", 1L);
        // 即使 FlowFile 要求忽略错误，检查点保存失败也必须向上抛出并停止任务。
        flowFile.setAttribute(FlowFile.ATTRIBUTE_ERROR_IGNORE, true);
        dispatch(component, context, flowFile);

        StatusStorageException exception = assertThrows(StatusStorageException.class, component::execute);

        assertEquals(StatusStorageException.Reason.WRITE_FAILED, exception.getReason());
    }

    @Test
    void writeFailureDoesNotSaveCheckpoint() {
        RecordingStatusStorageStrategy strategy = new RecordingStatusStorageStrategy();
        ExecutionContext context = newContext(strategy);
        FlowComponent component = newFailingWriteSink(context);

        FlowFile flowFile = new FlowFile();
        flowFile.setStatus("kafkaOffset.topic.0", 1L);
        dispatch(component, context, flowFile);

        assertThrows(IllegalStateException.class, component::execute);
        assertEquals(0, strategy.savedStatuses.size(), "写入失败时不能保存检查点，否则位点会前移");
    }

    @Test
    void localFileReplaceFailureStopsComponent(@TempDir Path tempDir) throws Exception {
        // 用同名目录占住目标状态文件，复现“状态文件无法替换”的真实失败路径。
        Files.createDirectory(tempDir.resolve("status_job.json"));
        ExecutionContext context = newContext(new LocalFileStatusStorageStrategy(tempDir.toString()));
        FlowComponent component = newSink(context);

        FlowFile flowFile = new FlowFile();
        flowFile.setStatus("kafkaOffset.topic.0", 1L);
        dispatch(component, context, flowFile);

        StatusStorageException exception = assertThrows(StatusStorageException.class, component::execute);

        assertEquals(StatusStorageException.Reason.WRITE_FAILED, exception.getReason());
    }

    private ExecutionContext newContext(StatusStorageStrategy statusStorageStrategy) {
        ExecutionContext context = new ExecutionContext();
        context.setJobCode("job");
        context.setStatusStorageStrategy(statusStorageStrategy);
        return context;
    }

    private FlowComponent newSink(ExecutionContext context) {
        return initComponent(new NoopSink(), context);
    }

    private FlowComponent newFailingWriteSink(ExecutionContext context) {
        return initComponent(new FailingWriteSink(), context);
    }

    private FlowComponent initComponent(FlowComponent component, ExecutionContext context) {
        component.setId("sink");
        component.setName("sink");
        component.setContext(context);
        component.setTaskLogger(new TaskLogger("test", "test"));
        component.setActiveThreads(new AtomicInteger(1));
        return component;
    }

    private void dispatch(FlowComponent component, ExecutionContext context, FlowFile flowFile) {
        component.setInput(new LinkedList<>(List.of(new Connection("source", "sink", 0))));
        context.getConnections().put("source_sink", new LinkedBlockingQueue<>(List.of(flowFile)));
    }

    private static class NoopSink extends FlowComponent {

        NoopSink() {
            setType(ComponentType.SINK);
        }

        @Override
        public void execute(FlowFile flowFile) {
            // 写入成功由测试替身模拟，真正要验证的是检查点保存失败后的行为。
        }
    }

    private static class FailingWriteSink extends FlowComponent {

        FailingWriteSink() {
            setType(ComponentType.SINK);
        }

        @Override
        public void execute(FlowFile flowFile) {
            throw new IllegalStateException("模拟写入失败");
        }
    }

    private static class RecordingStatusStorageStrategy implements StatusStorageStrategy {

        private final List<Map<String, Object>> savedStatuses = new ArrayList<>();

        @Override
        public boolean saveStatus(Map<String, Object> status, String jobCode) {
            savedStatuses.add(Map.copyOf(status));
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
            return "Recording";
        }
    }

    private static class FailingStatusStorageStrategy implements StatusStorageStrategy {

        @Override
        public boolean saveStatus(Map<String, Object> status, String jobCode) {
            return false;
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
            return "Failing";
        }
    }
}
