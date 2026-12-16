package com.data.job.component;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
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
 * Oracle CDC -> Oracle 场景验证：
 *
 * <ul>
 *   <li>多表正常同步（每表独立位点、表名映射）；</li>
 *   <li>单个大事务完整同步；</li>
 *   <li>长时间停采后重启，归档日志仍保留时能够追平；</li>
 *   <li>位点对应的归档日志丢失时快速失败；</li>
 *   <li>位点早于最早可用归档日志（SCN 过期）时快速失败，并能在重新初始化后恢复。</li>
 * </ul>
 */
public class OracleCdcScenarioVerificationTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");

    private static final String MULTI_A = "CDC_MULTI_A";
    private static final String MULTI_A_TGT = "CDC_MULTI_A_TGT";
    private static final String MULTI_B = "CDC_MULTI_B";
    private static final String MULTI_B_TGT = "CDC_MULTI_B_TGT";

    private static final String BIG_SRC = "CDC_BIG_SRC";
    private static final String BIG_TGT = "CDC_BIG_TGT";
    private static final int BIG_ROWS = Integer.getInteger("oracle.scenario.largeRows", 50_000);

    private static final String DOWNTIME_SRC = "CDC_DOWNTIME_SRC";
    private static final String DOWNTIME_TGT = "CDC_DOWNTIME_TGT";
    private static final int DOWNTIME_BATCHES = Integer.getInteger("oracle.scenario.downtimeBatches", 5);
    private static final long DOWNTIME_DELAY_MS = Long.getLong("oracle.scenario.downtimeDelayMs", 300L);

    private static final String POS_SRC = "CDC_POS_SRC";
    private static final String POS_TGT = "CDC_POS_TGT";

    private static final String EXPIRED_SRC = "CDC_EXPIRED_SRC";
    private static final String EXPIRED_TGT = "CDC_EXPIRED_TGT";

    @Test
    public void multiTableSyncShouldStayConsistent() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        assumeTrue(supportsTransactionView(), "缺少 V$TRANSACTION 查询权限，跳过测试");
        resetMultiTable();

        execute("INSERT INTO " + qualified(MULTI_A) + " (ID, NAME, AMOUNT) VALUES (1, 'a0', 0)");
        execute("INSERT INTO " + qualified(MULTI_B) + " (ID, NAME, AMOUNT) VALUES (1, 'b0', 0)");

        CdcJob job = new CdcJob("oracle-cdc-multi-table", jobJson("oracleCdcMultiTableToOracle.json"));
        job.start(true);
        try {
            await(() -> count(MULTI_A_TGT) == 1 && count(MULTI_B_TGT) == 1, 60000, "多表快照同步超时");

            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (Statement st = conn.createStatement()) {
                    st.execute(
                        "INSERT INTO " + qualified(MULTI_A) + " (ID, NAME, AMOUNT) " +
                        "SELECT LEVEL + 9, 'a-' || (LEVEL + 9), LEVEL FROM DUAL CONNECT BY LEVEL <= 10"
                    );
                    st.execute(
                        "INSERT INTO " + qualified(MULTI_B) + " (ID, NAME, AMOUNT) " +
                        "SELECT LEVEL + 9, 'b-' || (LEVEL + 9), LEVEL FROM DUAL CONNECT BY LEVEL <= 10"
                    );
                    st.execute("UPDATE " + qualified(MULTI_A) + " SET NAME = 'a-upd' WHERE ID = 1");
                    st.execute("DELETE FROM " + qualified(MULTI_B) + " WHERE ID = 1");
                    st.execute("INSERT INTO " + qualified(MULTI_A) + " (ID, NAME, AMOUNT) VALUES (20, 'a-20', 20)");
                    st.execute("INSERT INTO " + qualified(MULTI_B) + " (ID, NAME, AMOUNT) VALUES (20, 'b-20', 20)");
                }
                conn.commit();
            }

            await(
                () -> count(MULTI_A_TGT) == 12 && count(MULTI_B_TGT) == 11,
                90000,
                "多表事务 1 同步超时"
            );
            assertTableEquals(MULTI_A, MULTI_A_TGT);
            assertTableEquals(MULTI_B, MULTI_B_TGT);
            assertEquals("a-upd", value(MULTI_A_TGT, "NAME", 1));
            assertEquals(null, value(MULTI_B_TGT, "NAME", 1));

            // 第二个事务跨两张表交错更新/删除/插入
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (Statement st = conn.createStatement()) {
                    st.execute("UPDATE " + qualified(MULTI_A) + " SET AMOUNT = AMOUNT + 1 WHERE ID >= 10");
                    st.execute("DELETE FROM " + qualified(MULTI_B) + " WHERE ID = 10");
                    st.execute("INSERT INTO " + qualified(MULTI_A) + " (ID, NAME, AMOUNT) VALUES (100, 'a-100', 100)");
                    st.execute("INSERT INTO " + qualified(MULTI_B) + " (ID, NAME, AMOUNT) VALUES (100, 'b-100', 100)");
                }
                conn.commit();
            }

            await(
                () -> count(MULTI_A_TGT) == 13 && count(MULTI_B_TGT) == 11,
                90000,
                "多表事务 2 同步超时"
            );
            assertTableEquals(MULTI_A, MULTI_A_TGT);
            assertTableEquals(MULTI_B, MULTI_B_TGT);
            assertEquals("b-100", value(MULTI_B_TGT, "NAME", 100));
            assertEquals(null, value(MULTI_B_TGT, "NAME", 10));
        } finally {
            job.stop();
        }
        job.assertNoError();
    }

    @Test
    public void largeTransactionShouldCompleteConsistently() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        assumeTrue(supportsTransactionView(), "缺少 V$TRANSACTION 查询权限，跳过测试");
        resetSingleTable(BIG_SRC, BIG_TGT);
        execute("INSERT INTO " + qualified(BIG_SRC) + " (ID, NAME, AMOUNT) VALUES (1, 'baseline', 0)");

        CdcJob job = new CdcJob("oracle-cdc-large-transaction", jobJson("oracleCdcLargeTransactionToOracle.json"));
        job.start(true);
        try {
            await(() -> count(BIG_TGT) == 1, 60000, "大事务测试基线同步超时");

            long start = System.nanoTime();
            execute(
                "INSERT INTO " + qualified(BIG_SRC) + " (ID, NAME, AMOUNT) " +
                "SELECT LEVEL + 1000, 'big-' || (LEVEL + 1000), ROUND(MOD(LEVEL, 1000) * 1.37, 4) " +
                "FROM DUAL CONNECT BY LEVEL <= " + BIG_ROWS
            );
            long insertMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            long syncStart = System.nanoTime();
            await(() -> count(BIG_TGT) == BIG_ROWS + 1, 300000, "大事务同步超时");
            long syncMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - syncStart);

            assertEquals(BIG_ROWS + 1, count(BIG_SRC), "源表行数不正确");
            assertEquals(BIG_ROWS + 1, count(BIG_TGT), "目标表行数不正确");
            assertEquals(BIG_ROWS + 1, queryInt("select count(distinct ID) from " + qualified(BIG_TGT)));
            assertTableEquals(BIG_SRC, BIG_TGT, "ID", "NAME", "AMOUNT");
            System.out.printf("LARGE_TXN_OK rows=%d insertMs=%d syncMs=%d%n", BIG_ROWS + 1, insertMs, syncMs);
        } finally {
            job.stop();
        }
        job.assertNoError();
    }

    @Test
    public void longDowntimeWithRetainedLogsShouldCatchUp() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        assumeTrue(supportsTransactionView(), "缺少 V$TRANSACTION 查询权限，跳过测试");
        resetSingleTable(DOWNTIME_SRC, DOWNTIME_TGT);
        execute("INSERT INTO " + qualified(DOWNTIME_SRC) + " (ID, NAME, AMOUNT) VALUES (1, 'baseline', 0)");

        String jobCode = "oracle-cdc-long-downtime";
        String json = jobJson("oracleCdcLongDowntimeToOracle.json");
        CdcJob firstRun = new CdcJob(jobCode, json);
        firstRun.start(true);
        try {
            await(() -> count(DOWNTIME_TGT) == 1, 60000, "停机前基线同步超时");
        } finally {
            firstRun.stop();
        }
        firstRun.assertNoError();
        Thread.sleep(500);

        // 停采期间产生多个事务，模拟长时间未启动
        try (Connection conn = open()) {
            for (int batch = 0; batch < DOWNTIME_BATCHES; batch++) {
                conn.setAutoCommit(false);
                int offset = 1000 + batch * 1000;
                try (Statement st = conn.createStatement()) {
                    st.execute(
                        "INSERT INTO " + qualified(DOWNTIME_SRC) + " (ID, NAME, AMOUNT) " +
                        "SELECT LEVEL + " + (offset - 1) + ", 'down-' || (LEVEL + " + (offset - 1) + "), " +
                        "ROUND(MOD(LEVEL, 100) * 1.25, 4) FROM DUAL CONNECT BY LEVEL <= 1000"
                    );
                    st.execute(
                        "UPDATE " + qualified(DOWNTIME_SRC) + " SET AMOUNT = AMOUNT + 1, NAME = 'upd-' || ID " +
                        "WHERE MOD(ID, 11) = " + batch
                    );
                    st.execute(
                        "DELETE FROM " + qualified(DOWNTIME_SRC) + " WHERE ID > 1000 AND MOD(ID, 17) = " + batch
                    );
                }
                conn.commit();
                Thread.sleep(DOWNTIME_DELAY_MS);
            }
        }
        Thread.sleep(2000);

        int expectedRows = count(DOWNTIME_SRC);
        CdcJob secondRun = new CdcJob(jobCode, json);
        secondRun.start(false);
        try {
            await(
                () -> count(DOWNTIME_TGT) == expectedRows,
                180000,
                "长时间停采后重启未追平"
            );
            assertEquals(expectedRows, count(DOWNTIME_TGT), "重启后目标行数不一致");
            assertTableEquals(DOWNTIME_SRC, DOWNTIME_TGT, "ID", "NAME", "AMOUNT");
            System.out.printf("LONG_DOWNTIME_OK rows=%d%n", expectedRows);
        } finally {
            secondRun.stop();
        }
        secondRun.assertNoError();
    }

    @Test
    public void snapshotWithActiveLongTransactionShouldNotLoseCommittedRows() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        assumeTrue(supportsTransactionView(), "缺少 V$TRANSACTION 查询权限，跳过测试");
        String src = "CDC_O2O_LONG_SRC";
        String tgt = "CDC_O2O_LONG_TGT";
        resetSingleTable(src, tgt);
        execute("INSERT INTO " + qualified(src) + " (ID, NAME, AMOUNT) VALUES (1, 'baseline', 0)");

        CdcJob job = new CdcJob("oracle-cdc-snapshot-long-txn", jobJson("oracleCdcLongTransactionToOracle.json"));
        try (Connection longTxn = open()) {
            longTxn.setAutoCommit(false);
            try (Statement st = longTxn.createStatement()) {
                for (int id = 100; id < 110; id++) {
                    st.execute("INSERT INTO " + qualified(src) + " (ID, NAME, AMOUNT) VALUES (" + id + ", 'snap-txn', " + id + ")");
                }
            }

            // 快照开始时事务 A 仍未提交，快照只能看到 baseline
            job.start(true);
            await(() -> count(tgt) == 1, 60000, "快照基线同步超时");
            Thread.sleep(500);

            // 快照完成后提交事务 A，增量应从 A 的 START_SCN 补放
            longTxn.commit();
            await(() -> count(tgt) == 11, 90000, "快照期间的活动长事务提交后未补放");
            assertEquals(10, queryInt("select count(*) from " + qualified(tgt) + " where ID between 100 and 109"));
            assertEquals("baseline", value(tgt, "NAME", 1));
        } finally {
            job.stop();
        }
        job.assertNoError();
    }

    @Test
    public void missingCheckpointLogShouldFailFast() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        resetSingleTable(POS_SRC, POS_TGT);
        execute("INSERT INTO " + qualified(POS_SRC) + " (ID, NAME, AMOUNT) VALUES (1, 'baseline', 0)");

        String jobCode = "oracle-cdc-missing-position";
        String json = jobJson("oracleCdcMissingPositionToOracle.json");
        CdcJob firstRun = new CdcJob(jobCode, json);
        firstRun.start(true);
        try {
            await(() -> count(POS_TGT) == 1, 60000, "位点测试基线同步超时");
        } finally {
            firstRun.stop();
        }
        firstRun.assertNoError();
        Thread.sleep(500);

        // 模拟位点对应的归档日志已经被清理：把恢复位点改成极早的 SCN
        rewriteStatusPosition(jobCode, 1L);

        CdcJob secondRun = new CdcJob(jobCode, json);
        secondRun.start(false);
        try {
            await(secondRun::isDone, 30000, "位点日志丢失时任务未在超时内失败");
            Throwable error = secondRun.error();
            assertNotNull(error, "任务应失败");
            String message = messages(error);
            System.out.println("[MISSING_POSITION_ERROR] " + message);
            assertTrue(
                message.contains("起始 SCN") || message.contains("归档日志") || message.contains("ORA-01291"),
                "错误信息应说明位点日志缺失：" + message
            );
        } finally {
            secondRun.stop();
        }
    }

    @Test
    public void expiredCheckpointFailsFastAndRecoversAfterReinitializing() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        resetSingleTable(EXPIRED_SRC, EXPIRED_TGT);
        execute("INSERT INTO " + qualified(EXPIRED_SRC) + " (ID, NAME, AMOUNT) VALUES (1, 'baseline', 0)");

        String jobCode = "oracle-cdc-expired-position";
        String json = jobJson("oracleCdcExpiredPositionToOracle.json");
        CdcJob firstRun = new CdcJob(jobCode, json);
        firstRun.start(true);
        try {
            await(() -> count(EXPIRED_TGT) == 1, 60000, "SCN 过期测试基线同步超时");
        } finally {
            firstRun.stop();
        }
        firstRun.assertNoError();
        Thread.sleep(500);

        // 把恢复位点改成早于当前最早可用归档日志，模拟长时间停采后日志被清理
        long earliest = earliestAvailableScn();
        assertTrue(earliest > 1, "无法读取最早可用日志 SCN，无法模拟位点过期");
        long expiredScn = earliest > 100_000 ? earliest - 100_000 : 1;
        rewriteStatusPosition(jobCode, expiredScn);

        CdcJob expiredRun = new CdcJob(jobCode, json);
        long startedAt = System.currentTimeMillis();
        expiredRun.start(false);
        try {
            await(expiredRun::isDone, 30000, "位点过期时任务未在超时内失败");
            long elapsed = System.currentTimeMillis() - startedAt;
            Throwable error = expiredRun.error();
            assertNotNull(error, "位点过期时任务应失败");
            String message = messages(error);
            System.out.println("[EXPIRED-POSITION-ERROR] " + message);
            assertTrue(
                message.contains("归档日志") && message.contains("起始 SCN"),
                "错误信息应说明位点早于可用归档日志：" + message
            );
            assertTrue(
                message.contains("最早日志 SCN") || message.contains("ORA-01291") || message.contains("缺少日志"),
                "错误信息应说明归档日志已过期/缺失：" + message
            );
            assertTrue(
                message.contains("重新初始化"),
                "错误信息应给出重新初始化同步的处理建议：" + message
            );
            assertTrue(
                elapsed < 30000,
                "位点过期属于不可恢复错误，应快速失败而不是持续重试，实际耗时 " + elapsed + "ms"
            );
        } finally {
            expiredRun.stop();
        }

        // 按错误提示清理目标端并重新初始化：应从新快照开始，并继续采集新变更
        execute("DROP TABLE " + qualified(EXPIRED_TGT) + " PURGE");
        CdcJob freshRun = new CdcJob(jobCode, json);
        freshRun.start(true);
        try {
            await(() -> count(EXPIRED_TGT) == 1, 60000, "重新初始化后快照同步超时");
            execute("INSERT INTO " + qualified(EXPIRED_SRC) + " (ID, NAME, AMOUNT) VALUES (2, 'after-reinit', 2)");
            await(() -> count(EXPIRED_TGT) == 2, 60000, "重新初始化后增量同步超时");
            assertTableEquals(EXPIRED_SRC, EXPIRED_TGT);
            System.out.println("EXPIRED_POSITION_RECOVERY_OK");
        } finally {
            freshRun.stop();
        }
        freshRun.assertNoError();
    }

    private long earliestAvailableScn() throws Exception {
        String sql =
            "SELECT MIN(FIRST_CHANGE#) FROM (" +
            "SELECT FIRST_CHANGE# FROM V$ARCHIVED_LOG WHERE DELETED = 'NO' AND NAME IS NOT NULL " +
            "UNION ALL " +
            "SELECT FIRST_CHANGE# FROM V$LOG WHERE FIRST_CHANGE# IS NOT NULL)";
        try (
            Connection conn = open();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(sql)
        ) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private void rewriteStatusPosition(String jobCode, long scn) throws Exception {
        Path path = Path.of(System.getProperty("user.dir"), "log", "status_" + jobCode + ".json");
        JSONObject status = JSON.parseObject(Files.readString(path, StandardCharsets.UTF_8));
        status.put("OracleCDCInput.resumeFromScn", scn);
        status.put("OracleCDCInput.binlogPosition", scn);
        status.remove("OracleCDCInput.maxProcessedScn");
        Files.writeString(path, status.toJSONString(), StandardCharsets.UTF_8);
    }

    private void resetSingleTable(String src, String tgt) throws Exception {
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            dropQuietly(st, tgt);
            dropQuietly(st, src);
            st.execute(
                "CREATE TABLE " + qualified(src) +
                " (ID NUMBER(10) PRIMARY KEY, NAME VARCHAR2(100), AMOUNT NUMBER(18,4))"
            );
        }
    }

    private void resetMultiTable() throws Exception {
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            for (String table : new String[] { MULTI_A_TGT, MULTI_B_TGT, MULTI_A, MULTI_B }) {
                dropQuietly(st, table);
            }
            st.execute(
                "CREATE TABLE " + qualified(MULTI_A) +
                " (ID NUMBER(10) PRIMARY KEY, NAME VARCHAR2(100), AMOUNT NUMBER(18,4))"
            );
            st.execute(
                "CREATE TABLE " + qualified(MULTI_B) +
                " (ID NUMBER(10) PRIMARY KEY, NAME VARCHAR2(100), AMOUNT NUMBER(18,4))"
            );
        }
    }

    private void dropQuietly(Statement st, String table) {
        try {
            st.execute("DROP TABLE " + qualified(table) + " PURGE");
        } catch (Exception ignored) {
        }
    }

    private void assertTableEquals(String source, String target, String... columns) {
        String[] effectiveColumns = columns == null || columns.length == 0
            ? new String[] { "ID", "NAME", "AMOUNT" }
            : columns;
        String columnList = String.join(", ", effectiveColumns);
        int sourceOnly = queryInt(
            "select count(*) from (select " + columnList + " from " + qualified(source) +
            " minus select " + columnList + " from " + qualified(target) + ")"
        );
        int targetOnly = queryInt(
            "select count(*) from (select " + columnList + " from " + qualified(target) +
            " minus select " + columnList + " from " + qualified(source) + ")"
        );
        assertEquals(0, sourceOnly, "目标表缺少源表数据");
        assertEquals(0, targetOnly, "目标表存在源表没有的数据");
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

    private int queryInt(String sql) {
        try (Connection conn = open(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : -1;
        } catch (Exception e) {
            return -1;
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
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current.getMessage() != null) {
                builder.append(current.getMessage()).append(" <- ");
            }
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
