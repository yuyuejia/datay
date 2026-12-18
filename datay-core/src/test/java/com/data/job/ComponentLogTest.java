package com.data.job;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ComponentLogTest {

    @Test
    void appendsWorkerIndexOnlyWhenParallelismGreaterThanOne() throws Exception {
        String jobCode = "component-log-test-" + System.nanoTime();
        String instanceCode = "instance";
        Path logFile = Path.of(System.getProperty("user.dir"), "log", jobCode, instanceCode + TaskLogger.LOG_FILE_SUFFIX);
        TaskLogger taskLogger = new TaskLogger(jobCode, instanceCode);
        try {
            TestComponent component = new TestComponent();
            component.setId("YMmfYbbN");
            component.setName("StreamJdbcInput");
            component.setTaskLogger(taskLogger);

            component.setParallelism(3);
            component.setWorkerIndex(0);
            component.logInfo("hello");
            component.setWorkerIndex(2);
            component.logInfo("world");

            component.setParallelism(1);
            component.setWorkerIndex(0);
            component.logInfo("single");
            taskLogger.flush();

            String content = Files.readString(logFile);
            assertTrue(content.contains("[StreamJdbcInput-YMmfYbbN-1] - [INFO] hello"), content);
            assertTrue(content.contains("[StreamJdbcInput-YMmfYbbN-3] - [INFO] world"), content);
            assertTrue(content.contains("[StreamJdbcInput-YMmfYbbN] - [INFO] single"), content);
            assertFalse(content.contains("[StreamJdbcInput-YMmfYbbN-1] - [INFO] single"), content);
        } finally {
            try {
                taskLogger.closeLogFile();
            } catch (Exception ignored) {
            }
            Files.deleteIfExists(logFile);
            try {
                Files.deleteIfExists(logFile.getParent());
            } catch (Exception ignored) {
            }
        }
    }

    private static class TestComponent extends Component {

        @Override
        public void execute() {
            // no-op
        }
    }
}
