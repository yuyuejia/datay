package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 验证任务级连接清理不依赖具体数据库：PostgreSQL 的阻塞查询同样应在取消后释放连接。
 */
class TaskConnectionRegistryPostgresCancellationTest {

    private static final String URL = "jdbc:postgresql://127.0.0.1:5432/testdb";
    private static final String USER = "admin";
    private static final String PASSWORD = "123456";

    @Test
    @Timeout(90)
    void cancelledTaskShouldReleaseBlockedPostgresConnection() throws Exception {
        assumeTrue(canConnect(), "本地 PostgreSQL 不可用，跳过测试");
        String jobCode = "task-registry-postgres-" + System.nanoTime();
        TaskInstance instance = new TaskInstance();
        instance.setId(jobCode);
        instance.setInstanceCode(jobCode);
        instance.setJobCode(jobCode);
        instance.setJobName(jobCode);

        ETLFlowTask task = new ETLFlowTask(instance, null);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread runner = new Thread(() -> {
            try {
                task.runJob(job());
            } catch (Throwable e) {
                error.set(e);
            }
        }, "task-registry-postgres-runner");
        runner.start();

        try {
            awaitActiveConnections(1, 10);
            task.cancel();
            runner.join(TimeUnit.SECONDS.toMillis(10));
            assertFalse(runner.isAlive(), "取消后任务线程应退出");
            assertNotNull(error.get(), "取消后任务应以异常结束");
            awaitActiveConnections(0, 10);

            try (Connection conn = DBUtils.getConnection(URL, USER, PASSWORD);
                 Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT 1")) {
                rs.next();
                assertEquals(1, rs.getInt(1));
            }
        } finally {
            task.cancel();
            runner.join(TimeUnit.SECONDS.toMillis(10));
            ConnectionPoolManager.closePool(URL, USER);
            deleteLogDir(jobCode);
        }
    }

    private String job() {
        return """
            {
              "units": [
                {
                  ".id": "SqlInput",
                  ".name": "SqlInput",
                  "sql": "SELECT pg_sleep(30)",
                  "sourceId": {
                    "url": "%s",
                    "driver": "org.postgresql.Driver",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "public"
                  }
                }
              ],
              "connections": [],
              "version": "1.0.0"
            }
            """.formatted(URL, USER, PASSWORD);
    }

    private void awaitActiveConnections(int expected, int timeoutSeconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            Map<String, Object> stats = ConnectionPoolManager.getPoolStats(URL, USER);
            Object active = stats.get("activeConnections");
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
