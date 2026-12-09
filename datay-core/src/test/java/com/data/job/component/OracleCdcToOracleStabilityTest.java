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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Oracle CDC（LogMiner）实时同步到 Oracle 的稳定性测试。
 *
 * <p>通过多轮持续的 INSERT / UPDATE / DELETE 混合负载，反复校验源表与目标表是否完全一致，
 * 并在中途停止任务、制造停机期间的变更后重启，验证位点续采能力。默认 8 轮、每轮 300 条新增，
 * 可通过系统属性调整：
 * <ul>
 *   <li>{@code -Doracle.stability.rounds=20}</li>
 *   <li>{@code -Doracle.stability.batchSize=1000}</li>
 *   <li>{@code -Doracle.stability.seedRows=200}</li>
 * </ul>
 *
 * <p>前置条件（可用 {@code src/test/docker/oracle} 启动验证实例）：
 * ARCHIVELOG 模式、最小补充日志、采集账号的 LogMiner 权限。不满足时测试自动跳过。
 */
public class OracleCdcToOracleStabilityTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");

    private static final String SOURCE_TABLE = "CDC_O2O_STAB_SRC";
    private static final String TARGET_TABLE = "CDC_O2O_STAB_TGT";
    private static final String JOB_CODE = "oracle-cdc-to-oracle-stability-test";

    private static final int ROUNDS = Integer.getInteger("oracle.stability.rounds", 8);
    private static final int BATCH_SIZE = Integer.getInteger("oracle.stability.batchSize", 300);
    private static final int SEED_ROWS = Integer.getInteger("oracle.stability.seedRows", 100);
    private static final int OFFLINE_ROWS = Integer.getInteger("oracle.stability.offlineRows", 10);
    private static final long SYNC_TIMEOUT_MS = Long.getLong("oracle.stability.syncTimeoutMs", 180000L);

    @Test
    public void sustainedMixedWorkloadShouldStayConsistent() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或 datay 账号权限不足，跳过测试");
        resetEnvironment();
        seedSource();

        CdcRunner runner = new CdcRunner("run1");
        runner.start();
        try {
            awaitConsistent(120000, "等待 Oracle CDC 快照把基线数据同步到目标 Oracle 超时");
            System.out.printf("STABILITY_SNAPSHOT rows=%d%n", sourceCount());

            int restartRound = Math.max(2, ROUNDS / 2);
            long nextId = SEED_ROWS + 1L;

            for (int round = 1; round <= ROUNDS; round++) {
                if (round == restartRound) {
                    // 等待最后一个检查点落盘后重启，验证位点续采
                    Thread.sleep(1500);
                    runner.stop();
                    runner.assertNoError();

                    applyOfflineChanges(nextId);
                    nextId += OFFLINE_ROWS;

                    runner = new CdcRunner("restart-" + round);
                    runner.start();
                    long restartStart = System.nanoTime();
                    awaitConsistent(SYNC_TIMEOUT_MS, "重启后未补放停机期间的源库变更");
                    System.out.printf(
                        "STABILITY_RESTART round=%d srcRows=%d elapsedMs=%d%n",
                        round,
                        sourceCount(),
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - restartStart)
                    );
                }

                applyRoundWorkload(round, nextId);
                nextId += BATCH_SIZE;

                long syncStart = System.nanoTime();
                awaitConsistent(SYNC_TIMEOUT_MS, "第 " + round + " 轮增量同步未在超时内收敛");
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - syncStart);
                System.out.printf(
                    "STABILITY_ROUND round=%d srcRows=%d targetRows=%d elapsedMs=%d%n",
                    round,
                    sourceCount(),
                    targetCount(),
                    elapsedMs
                );
            }

            assertEquals(sourceCount(), targetCount(), "稳定性测试结束后源/目标行数不一致");
            assertEquals(sourceCount(), targetDistinctCount(), "目标表主键应唯一");
            assertEquals(0, sourceDiffRows(), "目标表存在源表没有的数据");
            assertEquals(0, targetDiffRows(), "目标表缺少源表的数据");
            System.out.printf("STABILITY_OK rounds=%d batchSize=%d finalRows=%d%n", ROUNDS, BATCH_SIZE, sourceCount());
        } finally {
            runner.stop();
            runner.assertNoError();
        }
    }

    private void seedSource() throws Exception {
        execute(
            "INSERT INTO " +
            qualified(SOURCE_TABLE) +
            " (ID, NAME, AMOUNT, STATUS, UPDATED_AT) " +
            "SELECT LEVEL, 'name-' || LEVEL, ROUND(MOD(LEVEL, 1000) * 1.37, 4), " +
            "CASE MOD(LEVEL, 3) WHEN 0 THEN 'NEW' WHEN 1 THEN 'ACTIVE' ELSE 'HOLD' END, " +
            "TIMESTAMP '2024-01-01 00:00:00' + NUMTODSINTERVAL(MOD(LEVEL, 86400), 'SECOND') " +
            "FROM DUAL CONNECT BY LEVEL <= " +
            SEED_ROWS
        );
    }

    /**
     * 一轮混合负载：批量 INSERT + 按 ID 取模批量 UPDATE + 按 ID 取模批量 DELETE，
     * 放在同一个事务里提交，验证事务内的增删改都能完整同步。
     */
    private void applyRoundWorkload(int round, long firstId) throws Exception {
        try (Connection conn = openOracle()) {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute(
                    "INSERT INTO " +
                    qualified(SOURCE_TABLE) +
                    " (ID, NAME, AMOUNT, STATUS, UPDATED_AT) " +
                    "SELECT LEVEL + " +
                    (firstId - 1) +
                    ", 'name-' || (LEVEL + " +
                    (firstId - 1) +
                    "), ROUND(MOD(LEVEL + " +
                    (firstId - 1) +
                    ", 1000) * 1.37, 4), " +
                    "CASE MOD(LEVEL + " +
                    (firstId - 1) +
                    ", 3) WHEN 0 THEN 'NEW' WHEN 1 THEN 'ACTIVE' ELSE 'HOLD' END, " +
                    "TIMESTAMP '2024-01-01 00:00:00' + NUMTODSINTERVAL(MOD(LEVEL + " +
                    (firstId - 1) +
                    ", 86400), 'SECOND') " +
                    "FROM DUAL CONNECT BY LEVEL <= " +
                    BATCH_SIZE
                );
                st.execute(
                    "UPDATE " +
                    qualified(SOURCE_TABLE) +
                    " SET NAME = 'upd-' || ID, AMOUNT = AMOUNT + 1, STATUS = 'UPDATED', " +
                    "UPDATED_AT = TIMESTAMP '2024-01-01 00:00:00' + NUMTODSINTERVAL(MOD(ID + 1, 86400), 'SECOND') " +
                    "WHERE MOD(ID, 11) = MOD(" +
                    round +
                    ", 11)"
                );
                st.execute(
                    "DELETE FROM " +
                    qualified(SOURCE_TABLE) +
                    " WHERE ID > " +
                    SEED_ROWS +
                    " AND MOD(ID, 97) = MOD(" +
                    round +
                    ", 97)"
                );
            }
            conn.commit();
        }
    }

    /**
     * 任务停止期间产生的变更，重启后应通过位点续采补放到目标端。
     */
    private void applyOfflineChanges(long firstId) throws Exception {
        try (Connection conn = openOracle()) {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute(
                    "INSERT INTO " +
                    qualified(SOURCE_TABLE) +
                    " (ID, NAME, AMOUNT, STATUS, UPDATED_AT) " +
                    "SELECT LEVEL + " +
                    (firstId - 1) +
                    ", 'offline-' || (LEVEL + " +
                    (firstId - 1) +
                    "), ROUND((LEVEL + " +
                    (firstId - 1) +
                    ") * 2.5, 4), 'OFFLINE', " +
                    "TIMESTAMP '2025-01-01 00:00:00' + NUMTODSINTERVAL(LEVEL, 'SECOND') " +
                    "FROM DUAL CONNECT BY LEVEL <= " +
                    OFFLINE_ROWS
                );
                st.execute(
                    "UPDATE " +
                    qualified(SOURCE_TABLE) +
                    " SET NAME = 'offline-upd-' || ID, AMOUNT = AMOUNT + 10 WHERE MOD(ID, 5) = 0"
                );
                st.execute(
                    "DELETE FROM " +
                    qualified(SOURCE_TABLE) +
                    " WHERE ID > " +
                    SEED_ROWS +
                    " AND MOD(ID, 53) = 0"
                );
            }
            conn.commit();
        }
    }

    private void awaitConsistent(long timeoutMillis, String message) throws InterruptedException {
        awaitTrue(
            () ->
                targetTableExists() &&
                sourceCount() == targetCount() &&
                targetCount() == targetDistinctCount() &&
                targetDiffRows() == 0 &&
                sourceDiffRows() == 0,
            timeoutMillis,
            message
        );
    }

    private boolean supportsLogMiner() {
        try (Connection conn = openOracle()) {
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
            boolean roleOk = queryInt(conn, "SELECT COUNT(*) FROM SESSION_ROLES WHERE ROLE = 'LOGMINING'") > 0;
            boolean privOk =
                queryInt(conn, "SELECT COUNT(*) FROM SESSION_PRIVS WHERE PRIVILEGE = 'SELECT ANY TRANSACTION'") > 0;
            return roleOk || privOk;
        } catch (Exception e) {
            return false;
        }
    }

    private int queryInt(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private void resetEnvironment() throws Exception {
        Files.deleteIfExists(Path.of(System.getProperty("user.dir"), "log", "status_" + JOB_CODE + ".json"));
        try (Connection conn = openOracle(); Statement st = conn.createStatement()) {
            dropTable(st, TARGET_TABLE);
            dropTable(st, SOURCE_TABLE);
            st.execute(
                "CREATE TABLE " +
                qualified(SOURCE_TABLE) +
                " (" +
                "ID NUMBER(10) PRIMARY KEY, " +
                "NAME VARCHAR2(100), " +
                "AMOUNT NUMBER(18,4), " +
                "STATUS VARCHAR2(20), " +
                "UPDATED_AT TIMESTAMP)"
            );
        }
    }

    private void dropTable(Statement st, String table) {
        try {
            st.execute("DROP TABLE " + qualified(table) + " PURGE");
        } catch (Exception ignored) {
            // 表不存在
        }
    }

    private boolean targetTableExists() {
        Integer count = queryIntQuiet(
            "select count(*) from USER_TABLES where TABLE_NAME = '" + TARGET_TABLE + "'"
        );
        return count != null && count > 0;
    }

    private int sourceCount() {
        Integer count = queryIntQuiet("select count(*) from " + qualified(SOURCE_TABLE));
        return count == null ? -1 : count;
    }

    private int targetCount() {
        Integer count = queryIntQuiet("select count(*) from " + qualified(TARGET_TABLE));
        return count == null ? -1 : count;
    }

    private int targetDistinctCount() {
        Integer count = queryIntQuiet("select count(distinct ID) from " + qualified(TARGET_TABLE));
        return count == null ? -1 : count;
    }

    /** 源表有、目标表没有（或值不同）的行数。 */
    private int targetDiffRows() {
        return diffRows(SOURCE_TABLE, TARGET_TABLE);
    }

    /** 目标表有、源表没有（或值不同）的行数。 */
    private int sourceDiffRows() {
        return diffRows(TARGET_TABLE, SOURCE_TABLE);
    }

    private int diffRows(String left, String right) {
        Integer count = queryIntQuiet(
            "select count(*) from (" +
            "select ID, NAME, AMOUNT, STATUS, UPDATED_AT from " +
            qualified(left) +
            " minus " +
            "select ID, NAME, AMOUNT, STATUS, UPDATED_AT from " +
            qualified(right) +
            ")"
        );
        return count == null ? -1 : count;
    }

    private Integer queryIntQuiet(String sql) {
        try (Connection conn = openOracle(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection conn = openOracle(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private Connection openOracle() throws Exception {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
    }

    private String qualified(String table) {
        return SCHEMA + "." + table;
    }

    private String job() throws Exception {
        return new String(
            Files.readAllBytes(Path.of(System.getProperty("user.dir"), "src/test/oracleCdcToOracleStability.json")),
            StandardCharsets.UTF_8
        );
    }

    private static TaskInstance taskInstance(String suffix) {
        TaskInstance instance = new TaskInstance();
        instance.setId(JOB_CODE + "-" + suffix);
        instance.setInstanceCode(JOB_CODE + "-" + suffix);
        instance.setJobCode(JOB_CODE);
        instance.setJobName(JOB_CODE);
        return instance;
    }

    private void awaitTrue(BooleanSupplier condition, long timeoutMillis, String message) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(500);
        }
        assertTrue(false, message);
    }

    private static boolean isCancellation(Throwable throwable) {
        while (throwable != null) {
            if (throwable instanceof InterruptedException) {
                return true;
            }
            String message = throwable.getMessage();
            if (message != null && message.contains("InterruptedException")) {
                return true;
            }
            throwable = throwable.getCause();
        }
        return false;
    }

    /**
     * 后台运行一次 CDC 任务，支持停止与异常检查。
     */
    private final class CdcRunner {

        private final String suffix;
        private final AtomicReference<Throwable> error = new AtomicReference<>();
        private ETLFlowTask runner;
        private ExecutorService executor;
        private Future<?> future;

        private CdcRunner(String suffix) {
            this.suffix = suffix;
        }

        private void start() throws Exception {
            String jobJson = job();
            runner = new ETLFlowTask(taskInstance(suffix), null);
            executor = Executors.newSingleThreadExecutor();
            future = executor.submit(() -> {
                try {
                    runner.runJob(jobJson);
                } catch (Throwable e) {
                    error.set(e);
                }
            });
        }

        private void stop() {
            if (runner != null) {
                runner.cancel();
            }
            if (future != null) {
                try {
                    future.get(15, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // 停止过程中被中断属于预期
                }
            }
            if (executor != null) {
                executor.shutdownNow();
            }
        }

        private void assertNoError() {
            Throwable throwable = error.get();
            if (throwable != null && !isCancellation(throwable)) {
                throw new AssertionError("Oracle CDC 稳定性任务异常结束: " + throwable.getMessage(), throwable);
            }
        }
    }
}
