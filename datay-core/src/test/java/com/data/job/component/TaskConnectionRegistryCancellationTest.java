package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import com.data.metadata.util.ConnectionPoolManager;
import com.data.metadata.util.DBUtils;
import com.data.metadata.util.TaskConnectionRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 验证任务取消时，即使驱动仍阻塞在 JDBC 查询中，也会强制释放本任务占用的连接。
 */
class TaskConnectionRegistryCancellationTest {

    private static final String URL = "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String USER = "root";
    private static final String PASSWORD = "1234qwer";

    @Test
    @Timeout(90)
    void cancelledTaskShouldReleaseConnectionBlockedInJdbcQuery() throws Exception {
        assumeTrue(canConnect(), "本地 MySQL 不可用，跳过测试");
        String jobCode = "task-connection-registry-test";
        String instanceCode = jobCode + "-" + System.currentTimeMillis();

        TaskInstance instance = new TaskInstance();
        instance.setId(instanceCode);
        instance.setInstanceCode(instanceCode);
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
        }, "task-connection-registry-test-runner");
        runner.start();

        try {
            awaitActiveConnections(1, 10);
            task.cancel();
            runner.join(TimeUnit.SECONDS.toMillis(10));
            assertFalse(runner.isAlive(), "取消后任务线程应退出");
            assertNotNull(error.get(), "取消后任务应以异常结束");

            awaitActiveConnections(0, 10);
            // 连接池必须仍然可用，验证失败任务没有留下不可回收的连接。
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

    /**
     * 同一连接池上并发运行两个任务：取消 A 只能释放 A 的连接，不能影响 B 仍在执行的查询。
     */
    @Test
    @Timeout(90)
    void cancellingOneTaskShouldNotAffectAnotherTaskOnSharedPool() throws Exception {
        assumeTrue(canConnect(), "本地 MySQL 不可用，跳过测试");
        String suffix = String.valueOf(System.nanoTime());
        String jobCodeA = "task-registry-isolation-a-" + suffix;
        String jobCodeB = "task-registry-isolation-b-" + suffix;

        ETLFlowTask taskA = task(jobCodeA);
        ETLFlowTask taskB = task(jobCodeB);
        AtomicReference<Throwable> errorA = new AtomicReference<>();
        AtomicReference<Throwable> errorB = new AtomicReference<>();
        Thread runnerA = new Thread(() -> runTask(taskA, errorA), "task-registry-isolation-a-runner");
        Thread runnerB = new Thread(() -> runTask(taskB, errorB), "task-registry-isolation-b-runner");
        runnerA.start();
        runnerB.start();

        try {
            awaitActiveConnections(2, 20);

            taskA.cancel();
            runnerA.join(TimeUnit.SECONDS.toMillis(10));
            assertFalse(runnerA.isAlive(), "取消后任务 A 线程应退出");
            assertNotNull(errorA.get(), "取消后任务 A 应以异常结束");

            awaitActiveConnections(1, 10);
            // 短暂等待，确认 B 的连接没有被 A 的清理逻辑误伤。
            Thread.sleep(500);
            assertEquals(1, activeConnections(), "取消 A 后 B 应继续占用自己的连接");
            assertTrue(runnerB.isAlive(), "取消 A 后任务 B 应仍在运行");

            taskB.cancel();
            runnerB.join(TimeUnit.SECONDS.toMillis(10));
            assertFalse(runnerB.isAlive(), "取消后任务 B 线程应退出");
            assertNotNull(errorB.get(), "取消后任务 B 应以异常结束");
            awaitActiveConnections(0, 10);

            try (Connection conn = DBUtils.getConnection(URL, USER, PASSWORD);
                 Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT 1")) {
                rs.next();
                assertEquals(1, rs.getInt(1));
            }
        } finally {
            taskA.cancel();
            taskB.cancel();
            runnerA.join(TimeUnit.SECONDS.toMillis(10));
            runnerB.join(TimeUnit.SECONDS.toMillis(10));
            ConnectionPoolManager.closePool(URL, USER);
            deleteLogDir(jobCodeA);
            deleteLogDir(jobCodeB);
        }
    }

    /**
     * 验证 InheritableThreadLocal 能让任务工作线程创建的子线程（如 CDC 快照线程）登记连接，
     * 任务结束时这些子线程的连接也能被强制释放。
     */
    @Test
    @Timeout(60)
    void connectionBorrowedByChildThreadShouldBeTrackedAndClosed() throws Exception {
        assumeTrue(canConnect(), "本地 MySQL 不可用，跳过测试");
        TaskConnectionRegistry registry = new TaskConnectionRegistry();
        CountDownLatch childAcquired = new CountDownLatch(1);
        CountDownLatch releaseChild = new CountDownLatch(1);
        AtomicReference<Throwable> childError = new AtomicReference<>();

        Thread parent = new Thread(() -> {
            TaskConnectionRegistry.bind(registry);
            try {
                Thread child = new Thread(() -> {
                    try (Connection conn = ConnectionPoolManager.getConnection(URL, USER, PASSWORD)) {
                        childAcquired.countDown();
                        releaseChild.await(20, TimeUnit.SECONDS);
                    } catch (Throwable e) {
                        childError.set(e);
                        childAcquired.countDown();
                    }
                }, "task-registry-child-borrower");
                child.start();
                child.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                TaskConnectionRegistry.unbind();
            }
        }, "task-registry-parent");
        parent.start();

        try {
            assertTrue(childAcquired.await(10, TimeUnit.SECONDS), "子线程应已借出连接");
            assertNull(childError.get(), "子线程借连接失败: " + childError.get());
            awaitActiveConnections(1, 10);

            registry.closeAll();
            awaitActiveConnections(0, 10);

            releaseChild.countDown();
            parent.join(TimeUnit.SECONDS.toMillis(10));
            assertFalse(parent.isAlive(), "子线程应在释放后退出");
        } finally {
            releaseChild.countDown();
            parent.join(TimeUnit.SECONDS.toMillis(10));
            TaskConnectionRegistry.unbind();
            ConnectionPoolManager.closePool(URL, USER);
        }
    }

    /**
     * 任务结束后登记表已关闭：重复清理应幂等，后续借用连接会被拒绝并立即归还，解除绑定后连接池恢复正常。
     */
    @Test
    @Timeout(60)
    void closeAllShouldBeIdempotentAndRejectNewConnections() throws Exception {
        assumeTrue(canConnect(), "本地 MySQL 不可用，跳过测试");
        TaskConnectionRegistry registry = new TaskConnectionRegistry();
        TaskConnectionRegistry.bind(registry);

        try {
            try (Connection ignored = ConnectionPoolManager.getConnection(URL, USER, PASSWORD)) {
                // 正常借还一次，确认登记表可用。
            }
            registry.closeAll();
            assertDoesNotThrow(registry::closeAll, "重复关闭登记表应保持幂等");
            awaitActiveConnections(0, 10);

            assertThrows(
                java.sql.SQLException.class,
                () -> ConnectionPoolManager.getConnection(URL, USER, PASSWORD),
                "任务结束后不应再借出新的连接"
            );
            awaitActiveConnections(0, 10);

            TaskConnectionRegistry.unbind();
            try (Connection conn = DBUtils.getConnection(URL, USER, PASSWORD);
                 Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT 1")) {
                rs.next();
                assertEquals(1, rs.getInt(1));
            }
        } finally {
            TaskConnectionRegistry.unbind();
            ConnectionPoolManager.closePool(URL, USER);
        }
    }

    /**
     * 连续多次取消任务，验证失败/重试场景不会逐步耗尽共享连接池。
     */
    @Test
    @Timeout(150)
    void repeatedCancellationShouldNotExhaustSharedPool() throws Exception {
        assumeTrue(canConnect(), "本地 MySQL 不可用，跳过测试");
        String suffix = String.valueOf(System.nanoTime());
        String jobCodePrefix = "task-registry-stress-" + suffix;
        try {
            for (int i = 0; i < 12; i++) {
                String jobCode = jobCodePrefix + "-" + i;
                ETLFlowTask task = task(jobCode);
                AtomicReference<Throwable> error = new AtomicReference<>();
                Thread runner = new Thread(() -> runTask(task, error), "task-registry-stress-" + i);
                runner.start();
                try {
                    awaitActiveConnections(1, 10);
                    task.cancel();
                    runner.join(TimeUnit.SECONDS.toMillis(10));
                    assertFalse(runner.isAlive(), "第 " + (i + 1) + " 次取消后任务线程应退出");
                    assertNotNull(error.get(), "第 " + (i + 1) + " 次取消后任务应以异常结束");
                    awaitActiveConnections(0, 10);
                } finally {
                    task.cancel();
                    runner.join(TimeUnit.SECONDS.toMillis(10));
                    deleteLogDir(jobCode);
                }
            }

            try (Connection conn = DBUtils.getConnection(URL, USER, PASSWORD);
                 Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT 1")) {
                rs.next();
                assertEquals(1, rs.getInt(1));
            }
        } finally {
            ConnectionPoolManager.closePool(URL, USER);
        }
    }

    private ETLFlowTask task(String jobCode) {
        TaskInstance instance = new TaskInstance();
        instance.setId(jobCode);
        instance.setInstanceCode(jobCode);
        instance.setJobCode(jobCode);
        instance.setJobName(jobCode);
        return new ETLFlowTask(instance, null);
    }

    private void runTask(ETLFlowTask task, AtomicReference<Throwable> error) {
        try {
            task.runJob(job());
        } catch (Throwable e) {
            error.set(e);
        }
    }

    private int activeConnections() {
        Object active = ConnectionPoolManager.getPoolStats(URL, USER).get("activeConnections");
        assertTrue(active instanceof Number, "连接池尚未创建");
        return ((Number) active).intValue();
    }

    private String job() {
        return """
            {
              "units": [
                {
                  ".id": "SqlInput",
                  ".name": "SqlInput",
                  "sql": "SELECT SLEEP(30)",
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
