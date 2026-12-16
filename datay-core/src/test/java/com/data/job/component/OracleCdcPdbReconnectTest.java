package com.data.job.component;

import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * PDB + 快照 + 正常 CDC + 采集中断自动恢复验证。
 *
 * <p>使用独立 PDB 采集账号 {@code CDCUSER}，这样终止会话时不会误伤目标端写入连接。
 * 流程：快照 → 正常增量 → 杀掉采集会话 → 等待自动重连 → 继续增量 → 精确比对源目标。
 * 默认跳过，使用 {@code -Doracle.reconnectTest=true} 开启。</p>
 */
public class OracleCdcPdbReconnectTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");

    private static final String CDC_USER = "CDCUSER";
    private static final String CDC_PASSWORD = "cdc123";
    private static final String SRC = "CDC_RECONNECT_SRC";
    private static final String TGT = "CDC_RECONNECT_TGT";
    private static final String JOB_CODE = "oracle-cdc-pdb-reconnect";

    private static boolean enabled;

    @BeforeAll
    public static void setUp() throws Exception {
        enabled = Boolean.getBoolean("oracle.reconnectTest");
        assumeTrue(enabled, "未开启 -Doracle.reconnectTest=true，跳过 PDB 断线重连测试");
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        prepareCdcUser();
        resetTables();
        Files.deleteIfExists(statusPath());
    }

    @AfterAll
    public static void tearDown() throws Exception {
        if (!enabled) {
            return;
        }
        try (Connection admin = openAdmin()) {
            killCdcSessions(admin);
            executeQuietly(admin, "DROP USER " + CDC_USER + " CASCADE");
        } catch (Exception ignored) {
        }
        try (Connection conn = openDatay(); Statement st = conn.createStatement()) {
            dropQuietly(st, TGT);
            dropQuietly(st, SRC);
        } catch (Exception ignored) {
        }
        Files.deleteIfExists(statusPath());
    }

    @Test
    public void snapshotThenCdcShouldAutoRecoverAfterSessionKill() throws Exception {
        CdcJob job = new CdcJob(JOB_CODE, jobJson("oracleCdcReconnectToOracle.json"));
        job.start(true);
        try {
            await(() -> count(TGT) == 3, 60000, "PDB 快照基线同步超时");
            assertTableEquals();
            System.out.println("PDB_SNAPSHOT_OK rows=" + count(TGT));

            applyBatch(100, 5, "normal");
            await(() -> count(TGT) == count(SRC), 90000, "快照后正常 CDC 同步超时");
            assertTableEquals();
            System.out.println("PDB_NORMAL_CDC_OK rows=" + count(TGT));

            String oldKey = waitForCdcSession(10000);
            int killed = killCdcSessions();
            assertTrue(killed > 0, "未找到可终止的 CDCUSER 采集会话");
            System.out.println("PDB_KILLED_SESSIONS=" + killed + " old=" + oldKey);

            String newKey = waitForNewCdcSession(oldKey, 60000);
            assertNotEquals(oldKey, newKey, "采集会话未重建");
            assertFalse(job.isDone(), "会话被杀后任务不应结束，应自动重连");
            assertNoError(job);
            System.out.println("PDB_RECONNECTED old=" + oldKey + " new=" + newKey);

            applyBatch(200, 5, "after-reconnect-1");
            await(() -> count(TGT) == count(SRC), 90000, "第一次重连后增量同步超时");
            assertTableEquals();
            System.out.println("PDB_RECONNECT_CDC_1_OK rows=" + count(TGT));

            String secondOld = newKey;
            int killedAgain = killCdcSessions();
            assertTrue(killedAgain > 0, "第二次未找到可终止的 CDCUSER 采集会话");
            String secondNew = waitForNewCdcSession(secondOld, 60000);
            assertNotEquals(secondOld, secondNew, "第二次终止后采集会话未重建");
            assertFalse(job.isDone(), "第二次终止后任务不应结束，应继续自动重连");
            assertNoError(job);
            System.out.println("PDB_RECONNECTED_AGAIN old=" + secondOld + " new=" + secondNew);

            applyBatch(300, 5, "after-reconnect-2");
            await(() -> count(TGT) == count(SRC), 90000, "第二次重连后增量同步超时");
            assertTableEquals();
            assertNoDuplicates();
            System.out.println(
                "PDB_RECONNECT_CDC_2_OK rows=" + count(TGT) +
                " sessions=" + oldKey + "->" + newKey + "->" + secondNew
            );
        } finally {
            job.stop();
        }
        job.assertNoError();
    }

    private static void prepareCdcUser() throws Exception {
        try (Connection admin = openAdmin()) {
            killCdcSessions(admin);
            executeQuietly(admin, "DROP USER " + CDC_USER + " CASCADE");
            try (Statement st = admin.createStatement()) {
                st.execute("CREATE USER " + CDC_USER + " IDENTIFIED BY " + CDC_PASSWORD);
                st.execute("GRANT CREATE SESSION TO " + CDC_USER);
                st.execute("GRANT LOGMINING TO " + CDC_USER);
                st.execute("GRANT SELECT ANY TRANSACTION TO " + CDC_USER);
                st.execute("GRANT SELECT ANY DICTIONARY TO " + CDC_USER);
                st.execute("GRANT SELECT ANY TABLE TO " + CDC_USER);
                st.execute("GRANT EXECUTE ON SYS.DBMS_LOGMNR TO " + CDC_USER);
                st.execute("GRANT EXECUTE ON SYS.DBMS_LOGMNR_D TO " + CDC_USER);
            }
        }
    }

    private static void resetTables() throws Exception {
        try (Connection conn = openDatay(); Statement st = conn.createStatement()) {
            dropQuietly(st, TGT);
            dropQuietly(st, SRC);
            st.execute(
                "CREATE TABLE " + qualified(SRC) +
                " (ID NUMBER(10) PRIMARY KEY, NAME VARCHAR2(100), AMOUNT NUMBER(18,4))"
            );
            st.execute("INSERT INTO " + qualified(SRC) + " VALUES (1, 'base-1', 1)");
            st.execute("INSERT INTO " + qualified(SRC) + " VALUES (2, 'base-2', 2)");
            st.execute("INSERT INTO " + qualified(SRC) + " VALUES (3, 'base-3', 3)");
        }
    }

    private static void applyBatch(int base, int rows, String label) throws Exception {
        try (Connection conn = openDatay()) {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                for (int i = 0; i < rows; i++) {
                    int id = base + i;
                    st.executeUpdate(
                        "INSERT INTO " + qualified(SRC) + " (ID, NAME, AMOUNT) VALUES (" +
                        id + ", '" + label + "-" + id + "', " + id + ")"
                    );
                }
                st.executeUpdate(
                    "UPDATE " + qualified(SRC) + " SET NAME = '" + label + "-updated', AMOUNT = AMOUNT + 1 " +
                    "WHERE ID = " + base
                );
                st.executeUpdate("DELETE FROM " + qualified(SRC) + " WHERE ID = " + (base + rows - 1));
            }
            conn.commit();
        }
    }

    private static String waitForCdcSession(long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            List<String> keys = cdcSessionKeys();
            if (!keys.isEmpty()) {
                return keys.get(0);
            }
            Thread.sleep(100);
        }
        assertTrue(false, "未找到 CDCUSER 采集会话");
        return null;
    }

    private static String waitForNewCdcSession(String oldKey, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            for (String key : cdcSessionKeys()) {
                if (!key.equals(oldKey)) {
                    return key;
                }
            }
            Thread.sleep(100);
        }
        assertTrue(false, "采集会话被终止后未自动重建");
        return null;
    }

    private static List<String> cdcSessionKeys() throws Exception {
        List<String> keys = new ArrayList<>();
        try (Connection admin = openAdmin(); PreparedStatement ps = admin.prepareStatement(
            "SELECT SID, SERIAL# FROM V$SESSION WHERE USERNAME = ? AND STATUS <> 'KILLED' ORDER BY SID"
        )) {
            ps.setString(1, CDC_USER);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    keys.add(rs.getInt(1) + "," + rs.getInt(2));
                }
            }
        }
        return keys;
    }

    private static int killCdcSessions(Connection admin) {
        int killed = 0;
        try (PreparedStatement ps = admin.prepareStatement(
            "SELECT SID, SERIAL# FROM V$SESSION WHERE USERNAME = ? AND STATUS <> 'KILLED'"
        )) {
            ps.setString(1, CDC_USER);
            List<String> targets = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    targets.add(rs.getInt(1) + "," + rs.getInt(2));
                }
            }
            try (Statement st = admin.createStatement()) {
                for (String target : targets) {
                    try {
                        st.execute("ALTER SYSTEM KILL SESSION '" + target + "' IMMEDIATE");
                        killed++;
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return killed;
    }

    private static int killCdcSessions() throws Exception {
        try (Connection admin = openAdmin()) {
            return killCdcSessions(admin);
        }
    }

    private static void assertNoDuplicates() {
        int duplicates = queryInt(
            "select count(*) - count(distinct ID) from " + qualified(TGT)
        );
        assertEquals(0, duplicates, "目标表存在重复主键");
    }

    private static void assertTableEquals() {
        String[] columns = { "ID", "NAME", "AMOUNT" };
        String columnList = String.join(", ", columns);
        int sourceOnly = queryInt(
            "select count(*) from (select " + columnList + " from " + qualified(SRC) +
            " minus select " + columnList + " from " + qualified(TGT) + ")"
        );
        int targetOnly = queryInt(
            "select count(*) from (select " + columnList + " from " + qualified(TGT) +
            " minus select " + columnList + " from " + qualified(SRC) + ")"
        );
        assertEquals(0, sourceOnly, "目标表缺少源表数据");
        assertEquals(0, targetOnly, "目标表存在源表没有的数据");
    }

    private static void assertNoError(CdcJob job) {
        Throwable error = job.error();
        if (error != null && !isCancellation(error)) {
            throw new AssertionError("重连过程中任务异常结束: " + messages(error), error);
        }
    }

    private static boolean supportsLogMiner() {
        try (Connection conn = openDatay()) {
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

    private static int queryIntOn(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static int count(String table) {
        Integer value = queryInt("select count(*) from " + qualified(table));
        return value == null ? -1 : value;
    }

    private static int queryInt(String sql) {
        try (Connection conn = openDatay(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    private static String jobJson(String fileName) throws Exception {
        return new String(
            Files.readAllBytes(Path.of(System.getProperty("user.dir"), "src/test", fileName)),
            StandardCharsets.UTF_8
        );
    }

    private static Path statusPath() {
        return Path.of(System.getProperty("user.dir"), "log", "status_" + JOB_CODE + ".json");
    }

    private static Connection openDatay() throws Exception {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
    }

    private static Connection openAdmin() throws Exception {
        Properties properties = new Properties();
        properties.setProperty("user", "sys");
        properties.setProperty("password", "oracle");
        properties.setProperty("internal_logon", "sysdba");
        return DriverManager.getConnection(ORACLE_URL, properties);
    }

    private static void dropQuietly(Statement st, String table) {
        try {
            st.execute("DROP TABLE " + qualified(table) + " PURGE");
        } catch (Exception ignored) {
        }
    }

    private static void executeQuietly(Connection conn, String sql) {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        } catch (Exception ignored) {
        }
    }

    private static String qualified(String table) {
        return SCHEMA + "." + table;
    }

    private static void await(BooleanSupplier condition, long timeoutMillis, String message) throws InterruptedException {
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
                Files.deleteIfExists(statusPath());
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
