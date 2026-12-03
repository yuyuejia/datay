package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 验证 Oracle、达梦、Doris 连接同样受任务级连接登记表管理。
 *
 * <p>Oracle/达梦通过真实行锁制造阻塞查询，验证取消任务只释放任务自己的连接；Doris 使用
 * MySQL 协议，验证从 Doris 连接池借出的连接在任务清理时会被强制关闭，且连接池随后仍可用。</p>
 */
class TaskConnectionRegistryCrossDatabaseCancellationTest {

    private static final DbCase ORACLE = new DbCase(
        "oracle",
        "ORACLE",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1",
        "datay",
        "datay123",
        "DATAY",
        "DROP TABLE DATAY.TASK_REG_ORA_LOCK PURGE",
        "CREATE TABLE DATAY.TASK_REG_ORA_LOCK (id NUMBER(10) PRIMARY KEY, v VARCHAR2(20))",
        "INSERT INTO DATAY.TASK_REG_ORA_LOCK (id, v) VALUES (1, 'lock')",
        "SELECT id FROM DATAY.TASK_REG_ORA_LOCK WHERE id = 1 FOR UPDATE",
        "SELECT 1 FROM DUAL"
    );

    private static final DbCase DM = new DbCase(
        "dm",
        "DM",
        "jdbc:dm://127.0.0.1:5236",
        "DATAY",
        "Datay123456",
        "DATAY",
        "DROP TABLE DATAY.TASK_REG_DM_LOCK",
        "CREATE TABLE DATAY.TASK_REG_DM_LOCK (id INT PRIMARY KEY, v VARCHAR(20))",
        "INSERT INTO DATAY.TASK_REG_DM_LOCK (id, v) VALUES (1, 'lock')",
        "SELECT id FROM DATAY.TASK_REG_DM_LOCK WHERE id = 1 FOR UPDATE",
        "SELECT 1"
    );

    private static final DatasourceInfo DORIS_INFO = datasource(
        "doris",
        "jdbc:mysql://127.0.0.1:9030/information_schema?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
        "root",
        "",
        "information_schema"
    );

    @Test
    @Timeout(120)
    void oracleCancelledTaskShouldReleaseOnlyItsOwnConnection() throws Exception {
        runBlockedQueryCase(ORACLE);
    }

    @Test
    @Timeout(120)
    void dmCancelledTaskShouldReleaseOnlyItsOwnConnection() throws Exception {
        runBlockedQueryCase(DM);
    }

    @Test
    @Timeout(60)
    void dorisPooledConnectionShouldBeTrackedAndForcedClosed() throws Exception {
        assumeTrue(canConnect(DORIS_INFO), "本地 Doris 不可用，跳过测试");
        TaskConnectionRegistry registry = new TaskConnectionRegistry();
        TaskConnectionRegistry.bind(registry);
        Connection connection = null;
        try {
            connection = DBUtils.getConnection(DORIS_INFO);
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery("SELECT 1")) {
                assertTrue(rs.next(), "Doris 连通性查询应返回结果");
                assertEquals(1, rs.getInt(1));
            }
            awaitActiveConnections(DORIS_INFO, 1, 10);

            registry.closeAll();
            awaitActiveConnections(DORIS_INFO, 0, 10);
            assertTrue(connection.isClosed(), "Doris 连接应已被强制关闭");

            TaskConnectionRegistry.unbind();
            try (Connection again = DBUtils.getConnection(DORIS_INFO);
                 Statement statement = again.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT 1")) {
                assertTrue(rs.next(), "清理后 Doris 连接池应仍可用");
                assertEquals(1, rs.getInt(1));
            }
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // ignore
                }
            }
            TaskConnectionRegistry.unbind();
            ConnectionPoolManager.closePool(DORIS_INFO.getUrl(), DORIS_INFO.getUsername());
        }
    }

    private void runBlockedQueryCase(DbCase db) throws Exception {
        assumeTrue(canConnect(db.info()), db.name() + " 不可用，跳过测试");
        String jobCode = "task-registry-" + db.type().toLowerCase() + "-" + System.nanoTime();
        DatasourceInfo info = db.info();
        try {
            executeQuietly(info, db.dropTableSql());
            execute(info, db.createTableSql());
            execute(info, db.insertSql());

            Connection lockConnection = DBUtils.getConnection(info);
            try {
                lockConnection.setAutoCommit(false);
                try (Statement statement = lockConnection.createStatement();
                     ResultSet rs = statement.executeQuery(db.lockSql())) {
                    assertTrue(rs.next(), "锁占用查询应返回行");
                }
                awaitActiveConnections(info, 1, 10);

                TaskInstance instance = new TaskInstance();
                instance.setId(jobCode);
                instance.setInstanceCode(jobCode);
                instance.setJobCode(jobCode);
                instance.setJobName(jobCode);
                ETLFlowTask task = new ETLFlowTask(instance, null);
                AtomicReference<Throwable> error = new AtomicReference<>();
                Thread runner = new Thread(() -> {
                    try {
                        task.runJob(job(db, jobCode));
                    } catch (Throwable e) {
                        error.set(e);
                    }
                }, "task-registry-" + db.type() + "-runner");
                runner.start();

                try {
                    awaitActiveConnections(info, 2, 15);
                    task.cancel();
                    runner.join(TimeUnit.SECONDS.toMillis(10));
                    assertFalse(runner.isAlive(), "取消后任务线程应退出");
                    assertNotNull(error.get(), "取消后任务应以异常结束");
                    // 锁占用连接不属于任务登记表，取消任务后应仍然存活。
                    awaitActiveConnections(info, 1, 10);
                } finally {
                    task.cancel();
                    runner.join(TimeUnit.SECONDS.toMillis(10));
                }
            } finally {
                try {
                    lockConnection.rollback();
                } catch (Exception ignored) {
                    // ignore
                }
                lockConnection.close();
            }

            awaitActiveConnections(info, 0, 10);
            try (Connection connection = DBUtils.getConnection(info);
                 Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(db.validationSql())) {
                assertTrue(rs.next(), "清理后连接池应仍可用");
                assertEquals(1, rs.getInt(1));
            }
        } finally {
            executeQuietly(info, db.dropTableSql());
            ConnectionPoolManager.closePool(info.getUrl(), info.getUsername());
            deleteLogDir(jobCode);
        }
    }

    private String job(DbCase db, String jobCode) {
        return """
            {
              "units": [
                {
                  ".id": "SqlInput",
                  ".name": "SqlInput",
                  "sql": "%s",
                  "sourceId": {
                    "type": "%s",
                    "url": "%s",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  }
                }
              ],
              "connections": [],
              "version": "1.0.0"
            }
            """.formatted(db.lockSql(), db.type(), db.url(), db.user(), db.password(), db.schema());
    }

    private boolean canConnect(DatasourceInfo info) {
        try (Connection ignored = DBUtils.getConnection(info)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void execute(DatasourceInfo info, String sql) throws Exception {
        try (Connection connection = DBUtils.getConnection(info);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private void executeQuietly(DatasourceInfo info, String sql) {
        try {
            execute(info, sql);
        } catch (Exception ignored) {
            // 清理旧表失败不影响测试
        }
    }

    private void awaitActiveConnections(DatasourceInfo info, int expected, int timeoutSeconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            Map<String, Object> stats = ConnectionPoolManager.getPoolStats(info.getUrl(), info.getUsername());
            Object active = stats.get("activeConnections");
            if (active instanceof Number number && number.intValue() == expected) {
                return;
            }
            Thread.sleep(100);
        }
        Map<String, Object> stats = ConnectionPoolManager.getPoolStats(info.getUrl(), info.getUsername());
        throw new AssertionError("等待连接池 activeConnections=" + expected + " 超时，当前状态: " + stats);
    }

    private static DatasourceInfo datasource(String type, String url, String user, String password, String schema) {
        DatasourceInfo info = new DatasourceInfo();
        info.setType(type);
        info.setUrl(url);
        info.setUsername(user);
        info.setPassword(password);
        info.setDbschema(schema);
        return info;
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
                        // ignore
                    }
                });
        }
    }

    private record DbCase(
        String name,
        String type,
        String url,
        String user,
        String password,
        String schema,
        String dropTableSql,
        String createTableSql,
        String insertSql,
        String lockSql,
        String validationSql
    ) {
        DatasourceInfo info() {
            return datasource(type, url, user, password, schema);
        }
    }
}
