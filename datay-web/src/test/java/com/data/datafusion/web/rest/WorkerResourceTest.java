package com.data.datafusion.web.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.service.JobInstanceService;
import com.data.datafusion.service.TaskManagementService;
import com.data.datafusion.service.WorkerLogForwardService;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

public class WorkerResourceTest {

    private WorkerResource workerResource;

    private JobInstanceService jobInstanceService;

    private WorkerLogForwardService workerLogForwardService;

    private TaskManagementService taskManagementService;

    @TempDir
    Path tempDir;

    @BeforeEach
    public void setUp() {
        jobInstanceService = Mockito.mock(JobInstanceService.class);
        workerLogForwardService = Mockito.mock(WorkerLogForwardService.class);
        taskManagementService = Mockito.mock(TaskManagementService.class);
        workerResource = new WorkerResource(taskManagementService, jobInstanceService, workerLogForwardService);
    }

    private Path writeLog(String dir, String fileName, String content) throws Exception {
        Path dirPath = Files.createDirectories(tempDir.resolve(dir));
        Path file = dirPath.resolve(fileName);
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private String buildHeader(String jobCode) {
        return "\n---------- jobCode: " + jobCode + " ----------\n";
    }

    private String invokeReadAggregatedLog(List<Path> paths, long offset, long maxRead, long[] meta) throws Exception {
        Method method = WorkerResource.class.getDeclaredMethod("readAggregatedLog", List.class, long.class, long.class, long[].class);
        method.setAccessible(true);
        List<File> files = paths.stream().map(Path::toFile).collect(Collectors.toList());
        return (String) method.invoke(workerResource, files, offset, maxRead, meta);
    }

    @Test
    public void testAggregateReadsAllChildLogsWithHeaders() throws Exception {
        Path fileA = writeLog("1001", "2024-01-01-100.log", "line A1\nline A2\n");
        Path fileB = writeLog("1002", "2024-01-01-100.log", "line B1\n");

        List<Path> files = Arrays.asList(fileA, fileB);
        long[] meta = new long[3];
        String content = invokeReadAggregatedLog(files, 0, 10000, meta);

        String expected =
            buildHeader("1001") + "line A1\nline A2\n" + buildHeader("1002") + "line B1\n";
        assertEquals(expected, content);
        assertEquals(expected.getBytes(StandardCharsets.UTF_8).length, meta[0]);
        assertEquals(0, meta[1]);
        assertEquals(meta[0], meta[2]);
    }

    @Test
    public void testIncrementalSlicesReassembleFullAggregate() throws Exception {
        Path fileA = writeLog("1001", "2024-01-01-100.log", "aaaa bbbb\ncccc dddd\n");
        Path fileB = writeLog("1002", "2024-01-01-100.log", "eeee ffff\n");
        Path fileC = writeLog("1003", "2024-01-01-100.log", "gggg\n");

        List<Path> files = Arrays.asList(fileA, fileB, fileC);
        StringBuilder rebuilt = new StringBuilder();
        long offset = 0;
        int chunks = 0;
        while (true) {
            long[] meta = new long[3];
            String chunk = invokeReadAggregatedLog(files, offset, 7, meta);
            rebuilt.append(chunk);
            if (meta[2] == 0) {
                break;
            }
            offset = meta[1] + meta[2];
            chunks++;
        }

        String expected =
            buildHeader("1001") +
            "aaaa bbbb\ncccc dddd\n" +
            buildHeader("1002") +
            "eeee ffff\n" +
            buildHeader("1003") +
            "gggg\n";
        assertEquals(expected, rebuilt.toString());
        assertTrue(chunks > 1, "expected multiple incremental reads");
    }

    @Test
    public void testOffsetBeyondTotalRestartsFromBeginning() throws Exception {
        Path fileA = writeLog("1001", "2024-01-01-100.log", "hello world\n");

        List<Path> files = Arrays.asList(fileA);
        long[] meta = new long[3];
        String content = invokeReadAggregatedLog(files, 99999, 10000, meta);

        assertEquals(buildHeader("1001") + "hello world\n", content);
        assertEquals(0, meta[1]);
        assertEquals(buildHeader("1001").length() + "hello world\n".length(), meta[2]);
    }

    @Test
    public void testSubJobLogUsesParentInstanceCode() throws Exception {
        withUserDir(() -> {
            Path dir = Files.createDirectories(tempDir.resolve("log").resolve("2001"));
            Files.write(dir.resolve("parent-123.log"), "sub node log\n".getBytes(StandardCharsets.UTF_8));

            JobInstance subJob = new JobInstance();
            subJob.setInstanceCode("2001-999");
            subJob.setParentInstanceCode("parent-123");
            Mockito.when(jobInstanceService.findOneJobInstanceByInstanceCode("2001-999")).thenReturn(subJob);

            Map<String, Object> body = workerResource.getTaskLog("2001", "2001-999", 0, 10000, 0, null, new HttpHeaders()).getBody();
            assertEquals(Boolean.TRUE, body.get("success"));
            assertEquals("sub node log\n", body.get("content"));
        });
    }

    @Test
    public void testDagParentAggregatesChildLogs() throws Exception {
        withUserDir(() -> {
            Path logRoot = tempDir.resolve("log");
            Files.createDirectories(logRoot.resolve("100"));
            Files.write(logRoot.resolve("100").resolve("100-1.log"), new byte[0]);
            for (String node : Arrays.asList("2001", "2002")) {
                Files.createDirectories(logRoot.resolve(node));
                Files.write(logRoot.resolve(node).resolve("100-1.log"), ("node-" + node + "\n").getBytes(StandardCharsets.UTF_8));
            }

            Map<String, Object> body = workerResource.getTaskLog("100", "100-1", 0, 10000, 0, null, new HttpHeaders()).getBody();
            assertEquals(Boolean.TRUE, body.get("success"));
            String content = (String) body.get("content");
            assertTrue(content.contains("node-2001\n"));
            assertTrue(content.contains("node-2002\n"));
        });
    }

    @Test
    public void testTailLinesReturnsOnlyLatestLinesAndAdvancesOffset() throws Exception {
        withUserDir(() -> {
            Path dir = Files.createDirectories(tempDir.resolve("log").resolve("3001"));
            StringBuilder content = new StringBuilder();
            for (int i = 1; i <= 20; i++) {
                content.append("line-").append(i).append("\n");
            }
            Path logFile = dir.resolve("3001-1.log");
            Files.write(logFile, content.toString().getBytes(StandardCharsets.UTF_8));

            Map<String, Object> body = workerResource.getTaskLog("3001", "3001-1", 0, 10000, 5, null, new HttpHeaders()).getBody();

            assertEquals(Boolean.TRUE, body.get("success"));
            String tail = (String) body.get("content");
            assertTrue(tail.startsWith("line-16\n"), "tail should start from the 16th line");
            assertTrue(tail.contains("line-20"), "tail should contain the latest line");
            assertFalse(tail.contains("line-15"), "tail should not contain older lines");
            assertEquals(logFile.toFile().length(), body.get("newOffset"));
            assertEquals(5, body.get("tailLines"));
        });
    }

    @Test
    public void testForwardedSubJobLogUsesParentInstanceCodeWithoutDatabase() throws Exception {
        withUserDir(() -> {
            Path dir = Files.createDirectories(tempDir.resolve("log").resolve("2001"));
            Files.write(dir.resolve("parent-123.log"), "forwarded sub node log\n".getBytes(StandardCharsets.UTF_8));

            HttpHeaders headers = new HttpHeaders();
            headers.set(WorkerLogForwardService.FORWARDED_HEADER, "1");

            Map<String, Object> body = workerResource.getTaskLog(
                "2001",
                "2001-999",
                0,
                10000,
                0,
                "parent-123",
                headers
            ).getBody();

            assertEquals(Boolean.TRUE, body.get("success"));
            assertEquals("forwarded sub node log\n", body.get("content"));
            Mockito.verifyNoInteractions(jobInstanceService);
        });
    }

    @Test
    public void testLogRequestForwardedToExecNode() throws Exception {
        JobInstance subJob = new JobInstance();
        subJob.setInstanceCode("2001-999");
        subJob.setParentInstanceCode("parent-123");
        subJob.setExecNode("10.0.0.9:18081");
        Mockito.when(jobInstanceService.findOneJobInstanceByInstanceCode("2001-999")).thenReturn(subJob);
        Mockito.when(workerLogForwardService.shouldForward(subJob, false)).thenReturn(true);
        Map<String, Object> workerResult = Map.of("success", true, "content", "from-worker", "newOffset", 10);
        Mockito.when(
            workerLogForwardService.forwardGet(
                Mockito.eq("10.0.0.9:18081"),
                Mockito.eq("/api/worker/log"),
                Mockito.anyMap(),
                Mockito.eq("Bearer jwt")
            )
        ).thenReturn(workerResult);

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "Bearer jwt");

        ResponseEntity<Map<String, Object>> response = workerResource.getTaskLog(
            "2001",
            "2001-999",
            0,
            10000,
            0,
            null,
            headers
        );

        assertEquals(workerResult, response.getBody());
        Mockito.verify(workerLogForwardService)
            .forwardGet(
                Mockito.eq("10.0.0.9:18081"),
                Mockito.eq("/api/worker/log"),
                Mockito.argThat(params ->
                    "2001".equals(params.get("jobCode")) &&
                    "2001-999".equals(params.get("jobInstanceCode")) &&
                    "parent-123".equals(params.get("parentInstanceCode")) &&
                    "0".equals(params.get("offset"))
                ),
                Mockito.eq("Bearer jwt")
            );
    }

    @Test
    public void testRunningStatusQueriesLocalExecutionMap() {
        Mockito.when(taskManagementService.isTaskRunning("running-1")).thenReturn(true);

        ResponseEntity<Map<String, Object>> response = workerResource.isJobInstanceRunning("running-1");

        assertEquals(200, response.getStatusCode().value());
        assertEquals(Boolean.TRUE, response.getBody().get("success"));
        assertEquals(Boolean.TRUE, response.getBody().get("running"));
        assertEquals("running-1", response.getBody().get("instanceCode"));
        Mockito.verify(taskManagementService).isTaskRunning("running-1");
    }

    @Test
    public void testStopMissingInstanceReturnsConflict() {
        Mockito.when(jobInstanceService.findOneJobInstanceByInstanceCode("missing")).thenReturn(null);

        ResponseEntity<Map<String, Object>> response = workerResource.stopJobInstance("missing", new HttpHeaders());

        assertEquals(409, response.getStatusCode().value());
        assertEquals(Boolean.FALSE, response.getBody().get("success"));
        assertEquals("任务实例不存在或已被删除", response.getBody().get("message"));
    }

    @Test
    public void testStopFinishedInstanceReturnsConflict() {
        JobInstance finished = new JobInstance();
        finished.setInstanceCode("finished-1");
        finished.setStatus("SUCCESSFUL");
        Mockito.when(jobInstanceService.findOneJobInstanceByInstanceCode("finished-1")).thenReturn(finished);

        ResponseEntity<Map<String, Object>> response = workerResource.stopJobInstance("finished-1", new HttpHeaders());

        assertEquals(409, response.getStatusCode().value());
        assertEquals(Boolean.FALSE, response.getBody().get("success"));
        assertEquals("任务实例已结束，无需终止", response.getBody().get("message"));
    }

    @Test
    public void testStopForwardsToExecNode() throws Exception {
        JobInstance running = new JobInstance();
        running.setInstanceCode("running-1");
        running.setStatus("RUNNING");
        running.setExecNode("10.0.0.9:18081");
        Mockito.when(jobInstanceService.findOneJobInstanceByInstanceCode("running-1")).thenReturn(running);
        Mockito.when(workerLogForwardService.shouldForward(running, false)).thenReturn(true);
        Map<String, Object> workerResult = Map.of("success", true, "message", "任务已终止");
        Mockito.when(
            workerLogForwardService.forwardPost("10.0.0.9:18081", "/api/worker/running-1/stop", "Bearer jwt")
        ).thenReturn(new WorkerLogForwardService.ForwardResult(200, workerResult));

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "Bearer jwt");

        ResponseEntity<Map<String, Object>> response = workerResource.stopJobInstance("running-1", headers);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(workerResult, response.getBody());
        Mockito.verify(workerLogForwardService).forwardPost("10.0.0.9:18081", "/api/worker/running-1/stop", "Bearer jwt");
    }

    private void withUserDir(ThrowingRunnable runnable) throws Exception {
        String originalUserDir = System.getProperty("user.dir");
        try {
            System.setProperty("user.dir", tempDir.toString());
            runnable.run();
        } finally {
            System.setProperty("user.dir", originalUserDir);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
