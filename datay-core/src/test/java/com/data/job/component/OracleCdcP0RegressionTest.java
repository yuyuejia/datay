package com.data.job.component;

import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * P0 回归测试：
 *
 * <ul>
 *   <li>长事务未提交期间，其他事务先提交，长事务提交后不能丢失；</li>
 *   <li>长事务跨越任务重启，重启后仍能补放；</li>
 *   <li>位点早于最早可用归档日志时，任务必须失败并给出明确原因，不能静默重试。</li>
 * </ul>
 */
public class OracleCdcP0RegressionTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");

    private static final String LONG_SRC = "CDC_O2O_LONG_SRC";
    private static final String LONG_TGT = "CDC_O2O_LONG_TGT";
    private static final String GAP_SRC = "CDC_O2O_GAP_SRC";
    private static final String GAP_TGT = "CDC_O2O_GAP_TGT";

    @Test
    public void longTransactionCrossingOtherCommitIsNotLost() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        assumeTrue(supportsTransactionView(), "缺少 V$TRANSACTION 查询权限，跳过长事务测试");
        reset(LONG_SRC, LONG_TGT);
        execute("INSERT INTO " + qualified(LONG_SRC) + " (ID, NAME) VALUES (1, 'baseline')");

        String jobCode = "oracle-cdc-long-txn-runtime";
        CdcJob job = new CdcJob(jobCode, jobJson("oracleCdcLongTransactionToOracle.json"));
        job.start(true);
        try {
            await(() -> count(LONG_TGT) == 1, 60000, "等待快照同步基线数据超时");

            try (Connection longTxn = open()) {
                longTxn.setAutoCommit(false);
                try (Statement st = longTxn.createStatement()) {
                    for (int id = 100; id < 110; id++) {
                        st.execute("INSERT INTO " + qualified(LONG_SRC) + " (ID, NAME) VALUES (" + id + ", 'long-txn')");
                    }
                }
                // 长事务保持未提交，期间另一个事务先提交
                execute("INSERT INTO " + qualified(LONG_SRC) + " (ID, NAME) VALUES (200, 'short-txn')");
                await(() -> count(LONG_TGT) == 2, 60000, "等待短事务先同步到目标端超时");
                Thread.sleep(1500);

                longTxn.commit();
            }

            await(() -> count(LONG_TGT) == 12, 90000, "长事务提交后未同步到目标端");
            assertEquals(10, queryInt("select count(*) from " + qualified(LONG_TGT) + " where ID between 100 and 109"));
            assertEquals("short-txn", value(LONG_TGT, "NAME", 200));
        } finally {
            job.stop();
        }
        job.assertNoError();
    }

    @Test
    public void longTransactionAcrossRestartIsRecovered() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        assumeTrue(supportsTransactionView(), "缺少 V$TRANSACTION 查询权限，跳过长事务测试");
        reset(LONG_SRC, LONG_TGT);
        execute("INSERT INTO " + qualified(LONG_SRC) + " (ID, NAME) VALUES (1, 'baseline')");

        String jobCode = "oracle-cdc-long-txn-restart";
        String json = jobJson("oracleCdcLongTransactionToOracle.json");
        CdcJob firstRun = new CdcJob(jobCode, json);
        Connection longTxn = open();
        try {
            firstRun.start(true);
            await(() -> count(LONG_TGT) == 1, 60000, "等待首次快照同步基线数据超时");

            longTxn.setAutoCommit(false);
            try (Statement st = longTxn.createStatement()) {
                for (int id = 100; id < 110; id++) {
                    st.execute("INSERT INTO " + qualified(LONG_SRC) + " (ID, NAME) VALUES (" + id + ", 'long-txn')");
                }
            }
            execute("INSERT INTO " + qualified(LONG_SRC) + " (ID, NAME) VALUES (200, 'short-txn')");
            await(() -> count(LONG_TGT) == 2, 60000, "等待短事务同步到目标端超时");
            Thread.sleep(1500);

            // 停机时长事务仍未提交；停止后提交，重启应从长事务 START_SCN 续采
            firstRun.stop();
            longTxn.commit();
            // 等待旧任务的最终检查点写入完成，模拟真实重启间隔
            Thread.sleep(500);
        } finally {
            try {
                longTxn.close();
            } catch (Exception ignored) {
            }
            firstRun.stop();
        }
        firstRun.assertNoError();

        // 保留 status，模拟任务重启
        CdcJob secondRun = new CdcJob(jobCode, json);
        secondRun.start(false);
        try {
            await(() -> count(LONG_TGT) == 12, 90000, "重启后未补放长事务数据");
            assertEquals(10, queryInt("select count(*) from " + qualified(LONG_TGT) + " where ID between 100 and 109"));
            assertEquals("short-txn", value(LONG_TGT, "NAME", 200));
        } finally {
            secondRun.stop();
        }
        secondRun.assertNoError();
    }

    @Test
    public void missingArchivedLogFailsFast() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        reset(GAP_SRC, GAP_TGT);

        CdcJob job = new CdcJob("oracle-cdc-gap", jobJson("oracleCdcMissingLogToOracle.json"));
        job.start(true);
        try {
            // ignoreError=true 也必须因为归档日志缺失而失败，不能静默重试
            await(job::isDone, 30000, "归档日志缺失时任务未在超时内失败");
            Throwable error = job.error();
            assertNotNull(error, "任务应失败并带异常");
            String message = messages(error);
            System.out.println("[P0-GAP-ERROR] " + message);
            assertTrue(
                message.contains("起始 SCN") || message.contains("ORA-01291") || message.contains("归档日志"),
                "错误信息应说明归档日志缺失或位点早于可用日志：" + message
            );
        } finally {
            job.stop();
        }
    }

    private String jobJson(String fileName) throws Exception {
        return new String(
            Files.readAllBytes(Path.of(System.getProperty("user.dir"), "src/test", fileName)),
            StandardCharsets.UTF_8
        );
    }

    private boolean supportsLogMiner() {
        try (Connection conn = open()) {
            String logMode;
            String suppMin;
            try (
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT LOG_MODE, SUPPLEMENTAL_LOG_DATA_MIN FROM V$DATABASE")
            ) {
                if (!rs.next()) {
                    return false;
                }
                logMode = rs.getString(1);
                suppMin = rs.getString(2);
            }
            if (!"ARCHIVELOG".equalsIgnoreCase(logMode)) {
                return false;
            }
            if (suppMin == null || "NO".equalsIgnoreCase(suppMin)) {
                return false;
            }
            boolean roleOk = queryIntOn(conn, "SELECT COUNT(*) FROM SESSION_ROLES WHERE ROLE = 'LOGMINING'") > 0;
            boolean privOk =
                queryIntOn(conn, "SELECT COUNT(*) FROM SESSION_PRIVS WHERE PRIVILEGE = 'SELECT ANY TRANSACTION'") > 0;
            return roleOk || privOk;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean supportsTransactionView() {
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            st.executeQuery("SELECT MIN(START_SCN) FROM V$TRANSACTION").close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private int queryIntOn(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private void reset(String src, String tgt) throws Exception {
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            for (String table : new String[] { tgt, src }) {
                try {
                    st.execute("DROP TABLE " + qualified(table) + " PURGE");
                } catch (Exception ignored) {
                }
            }
            st.execute("CREATE TABLE " + qualified(src) + " (ID NUMBER(10) PRIMARY KEY, NAME VARCHAR2(100))");
        }
    }

    private int count(String table) {
        Integer value = queryInt("select count(*) from " + qualified(table));
        return value == null ? -1 : value;
    }

    private String value(String table, String column, int id) {
        try (
            Connection conn = open();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("select " + column + " from " + qualified(table) + " where ID = " + id)
        ) {
            return rs.next() ? rs.getString(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private Integer queryInt(String sql) {
        try (Connection conn = open(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private Connection open() throws Exception {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
    }

    private String qualified(String table) {
        return SCHEMA + "." + table;
    }

    private void await(BooleanSupplier condition, long timeoutMillis, String message) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(200);
        }
        assertTrue(false, message);
    }

    private static String messages(Throwable throwable) {
        StringBuilder builder = new StringBuilder();
        Throwable current = throwable;
        while (current != null) {
            if (current.getMessage() != null) {
                builder.append(current.getMessage()).append(" <- ");
            }
            current = current.getCause();
        }
        return builder.toString();
    }

    private static boolean isCancellation(Throwable throwable) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current instanceof InterruptedException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.contains("InterruptedException")) {
                return true;
            }
        }
        return false;
    }

    private static TaskInstance taskInstance(String jobCode) {
        TaskInstance instance = new TaskInstance();
        instance.setId(jobCode);
        instance.setInstanceCode(jobCode);
        instance.setJobCode(jobCode);
        instance.setJobName(jobCode);
        return instance;
    }

    private static final class CdcJob {

        private final String jobCode;
        private final String json;
        private final AtomicReference<Throwable> error = new AtomicReference<>();
        private ETLFlowTask runner;
        private ExecutorService executor;
        private Future<?> future;

        private CdcJob(String jobCode, String json) {
            this.jobCode = jobCode;
            this.json = json;
        }

        private void start(boolean resetStatus) throws Exception {
            if (resetStatus) {
                Files.deleteIfExists(Path.of(System.getProperty("user.dir"), "log", "status_" + jobCode + ".json"));
            }
            runner = new ETLFlowTask(taskInstance(jobCode), null);
            executor = Executors.newSingleThreadExecutor();
            future = executor.submit(() -> {
                try {
                    runner.runJob(json);
                } catch (Throwable e) {
                    error.set(e);
                }
            });
        }

        private boolean isDone() {
            return future != null && future.isDone();
        }

        private Throwable error() {
            return error.get();
        }

        private void stop() {
            if (runner != null) {
                runner.cancel();
            }
            if (future != null) {
                try {
                    future.get(15, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            }
            if (executor != null) {
                executor.shutdownNow();
            }
        }

        private void assertNoError() {
            Throwable throwable = error.get();
            if (throwable != null && !isCancellation(throwable)) {
                throw new AssertionError("CDC 任务异常结束: " + messages(throwable), throwable);
            }
        }
    }
}
