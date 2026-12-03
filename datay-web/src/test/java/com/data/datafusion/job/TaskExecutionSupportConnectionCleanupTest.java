package com.data.datafusion.job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.etl.ETLTask;
import com.data.metadata.util.ConnectionPoolManager;
import com.data.metadata.util.DBUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 验证超时尝试在自动重试前已经释放连接：第一次尝试阻塞在 JDBC 查询并超时，第二次尝试应能正常成功。
 */
class TaskExecutionSupportConnectionCleanupTest {

    private static final String URL = "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String USER = "root";
    private static final String PASSWORD = "1234qwer";

    private static final String TIMEOUT_JOB = job("SELECT SLEEP(30)");
    private static final String SUCCESS_JOB = job("SELECT 1");

    @Test
    @Timeout(90)
    void timedOutAttemptShouldReleaseConnectionBeforeRetry() throws Exception {
        assumeTrue(canConnect(), "本地 MySQL 不可用，跳过测试");
        String jobCode = "retry-connection-cleanup-" + System.nanoTime();
        JobInstance jobInstance = new JobInstance();
        jobInstance.setJobCode(jobCode);
        jobInstance.setInstanceCode(jobCode);
        jobInstance.setType(TaskConstants.TASK_TYPE_ETL);
        jobInstance.setTimeoutSeconds(1);
        jobInstance.setRetryCount(1);
        jobInstance.setJobContext(TIMEOUT_JOB);

        long originalRetryInterval = TaskExecutionSupport.retryIntervalMillis;
        TaskExecutionSupport.retryIntervalMillis = 100L;
        AtomicInteger attempts = new AtomicInteger();

        try {
            String status = TaskExecutionSupport.execute(
                jobInstance,
                () -> {
                    int attempt = attempts.incrementAndGet();
                    // 第一次制造超时，第二次改为可快速成功的查询。
                    jobInstance.setJobContext(attempt == 1 ? TIMEOUT_JOB : SUCCESS_JOB);
                    return new ETLTask(jobInstance);
                },
                null,
                () -> false
            );

            assertEquals(TaskConstants.TASK_STATUS_SUCCESSFUL, status, "超时后的重试应成功");
            assertEquals(2, attempts.get(), "应执行一次超时尝试和一次成功重试");
            awaitActiveConnections(0, 10);

            try (Connection conn = DBUtils.getConnection(URL, USER, PASSWORD);
                 Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT 1")) {
                rs.next();
                assertEquals(1, rs.getInt(1));
            }
        } finally {
            Thread.interrupted();
            TaskExecutionSupport.retryIntervalMillis = originalRetryInterval;
            ConnectionPoolManager.closePool(URL, USER);
            deleteLogDir(jobCode);
        }
    }

    private static String job(String sql) {
        return """
            {
              "units": [
                {
                  ".id": "SqlInput",
                  ".name": "SqlInput",
                  "sql": "%s",
                  "sourceId": {
                    "url": "%s",
                    "driver": "com.mysql.cj.jdbc.Driver",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "test"
                  }
                }
              ],
              "connections": [],
              "version": "1.0.0"
            }
            """.formatted(sql, URL, USER, PASSWORD);
    }

    private void awaitActiveConnections(int expected, int timeoutSeconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            Object active = ConnectionPoolManager.getPoolStats(URL, USER).get("activeConnections");
            if (active instanceof Number number && number.intValue() == expected) {
                return;
            }
            Thread.sleep(100);
        }
        Map<String, Object> stats = ConnectionPoolManager.getPoolStats(URL, USER);
        throw new AssertionError("等待连接池 activeConnections=" + expected + " 超时，当前状态: " + stats);
    }

    private boolean canConnect() {
        try (Connection ignored = DBUtils.getConnection(URL, USER, PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void deleteLogDir(String jobCode) throws IOException {
        Files.deleteIfExists(Path.of("./log", "status_" + jobCode + ".json"));
        Path dir = Path.of("./log", jobCode);
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths
                .sorted(Comparator.reverseOrder())
                .forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                    }
                });
        }
    }
}
