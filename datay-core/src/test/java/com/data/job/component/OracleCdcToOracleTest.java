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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Oracle CDC（LogMiner）实时同步到 Oracle 的端到端测试。
 *
 * <p>源表与目标表位于同一个 Oracle 实例（不同表名，避免目标写入再次触发采集）。
 * 重点验证：
 * <ul>
 *   <li>首次快照把存量数据同步到自动创建的目标表；</li>
 *   <li>INSERT / UPDATE / DELETE 增量事件的实时同步；</li>
 *   <li>NUMBER、VARCHAR2、CHAR、NVARCHAR2、DATE、TIMESTAMP、NULL 等常见类型的取值；</li>
 *   <li>UPDATE 修改主键时，目标端能删除旧主键并写入新主键。</li>
 * </ul>
 *
 * <p>前置条件（可用 {@code src/test/docker/oracle} 启动验证实例）：
 * ARCHIVELOG 模式、最小补充日志、采集账号的 LogMiner 权限。不满足时测试自动跳过。
 */
public class OracleCdcToOracleTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");

    private static final String SOURCE_TABLE = "CDC_O2O_SRC";
    private static final String TARGET_TABLE = "CDC_O2O_TGT";
    private static final String JOB_CODE = "oracle-cdc-to-oracle-test";

    @Test
    public void testOracleCdcToOracle() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或 datay 账号权限不足，跳过测试");
        resetEnvironment();

        // 快照前已存在的基线数据
        executeOracle("INSERT INTO " + qualified(SOURCE_TABLE) + " (ID, C_VARCHAR2) VALUES (1, 'baseline')");

        ETLFlowTask runner = new ETLFlowTask(taskInstance("run"), null);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicReference<Throwable> jobError = new AtomicReference<>();
        Future<?> jobFuture = executor.submit(() -> {
            try {
                runner.runJob(job());
            } catch (Throwable e) {
                jobError.set(e);
            }
        });

        try {
            // 快照
            awaitTrue(
                () -> targetTableExists() && targetCount() == 1,
                120000,
                "等待 Oracle CDC 快照创建目标表并同步基线数据超时"
            );
            assertEquals("baseline", targetString("select C_VARCHAR2 from " + qualified(TARGET_TABLE) + " where ID = 1"));

            // INSERT：覆盖常用类型
            executeOracle(
                "INSERT INTO " +
                qualified(SOURCE_TABLE) +
                " (ID, C_NUMBER, C_VARCHAR2, C_CHAR, C_NVARCHAR2, C_DATE, C_TIMESTAMP) VALUES (" +
                "2, 123.4567, 'hello', 'abc', '中文', DATE '2024-01-01', TIMESTAMP '2024-01-01 10:00:00')"
            );
            awaitTrue(() -> targetCount() == 2, 90000, "等待 Oracle INSERT 同步到目标 Oracle 超时");
            assertEquals("123.4567", targetString("select C_NUMBER from " + qualified(TARGET_TABLE) + " where ID = 2"));
            assertEquals("hello", targetString("select C_VARCHAR2 from " + qualified(TARGET_TABLE) + " where ID = 2"));
            assertEquals("abc", targetString("select trim(C_CHAR) from " + qualified(TARGET_TABLE) + " where ID = 2"));
            assertEquals("中文", targetString("select C_NVARCHAR2 from " + qualified(TARGET_TABLE) + " where ID = 2"));
            assertEquals(
                "2024-01-01",
                targetString("select to_char(C_DATE, 'YYYY-MM-DD') from " + qualified(TARGET_TABLE) + " where ID = 2")
            );
            assertEquals(
                "2024-01-01 10:00:00",
                targetString(
                    "select to_char(C_TIMESTAMP, 'YYYY-MM-DD HH24:MI:SS') from " + qualified(TARGET_TABLE) + " where ID = 2"
                )
            );

            // UPDATE：数值、字符、日期时间
            executeOracle(
                "UPDATE " +
                qualified(SOURCE_TABLE) +
                " SET C_NUMBER = 999.9999, C_VARCHAR2 = 'world', C_CHAR = 'xyz', C_NVARCHAR2 = '更新', " +
                "C_DATE = DATE '2025-02-03', C_TIMESTAMP = TIMESTAMP '2025-02-03 04:05:06' WHERE ID = 2"
            );
            awaitTrue(
                () -> "world".equals(targetString("select C_VARCHAR2 from " + qualified(TARGET_TABLE) + " where ID = 2")),
                90000,
                "等待 Oracle UPDATE 同步到目标 Oracle 超时"
            );
            assertEquals("999.9999", targetString("select C_NUMBER from " + qualified(TARGET_TABLE) + " where ID = 2"));
            assertEquals("xyz", targetString("select trim(C_CHAR) from " + qualified(TARGET_TABLE) + " where ID = 2"));
            assertEquals("更新", targetString("select C_NVARCHAR2 from " + qualified(TARGET_TABLE) + " where ID = 2"));
            assertEquals(
                "2025-02-03",
                targetString("select to_char(C_DATE, 'YYYY-MM-DD') from " + qualified(TARGET_TABLE) + " where ID = 2")
            );
            assertEquals(
                "2025-02-03 04:05:06",
                targetString(
                    "select to_char(C_TIMESTAMP, 'YYYY-MM-DD HH24:MI:SS') from " + qualified(TARGET_TABLE) + " where ID = 2"
                )
            );

            // NULL 行
            executeOracle("INSERT INTO " + qualified(SOURCE_TABLE) + " (ID, C_VARCHAR2) VALUES (3, 'only-string')");
            awaitTrue(() -> targetCount() == 3, 90000, "等待 Oracle NULL 行同步到目标 Oracle 超时");
            assertNull(targetString("select C_NUMBER from " + qualified(TARGET_TABLE) + " where ID = 3"));
            assertNull(targetString("select C_DATE from " + qualified(TARGET_TABLE) + " where ID = 3"));
            assertEquals("only-string", targetString("select C_VARCHAR2 from " + qualified(TARGET_TABLE) + " where ID = 3"));

            // 主键变更：3 -> 30，目标端应删除旧主键并写入新主键
            executeOracle("UPDATE " + qualified(SOURCE_TABLE) + " SET ID = 30, C_VARCHAR2 = 'moved' WHERE ID = 3");
            awaitTrue(
                () ->
                    Integer.valueOf(0).equals(
                        targetInt("select count(*) from " + qualified(TARGET_TABLE) + " where ID = 3")
                    ) &&
                    "moved".equals(
                        targetString("select C_VARCHAR2 from " + qualified(TARGET_TABLE) + " where ID = 30")
                    ),
                90000,
                "等待 Oracle 主键变更同步到目标 Oracle 超时"
            );
            assertEquals(3, targetCount(), "主键变更后目标行数应保持不变");

            // DELETE
            executeOracle("DELETE FROM " + qualified(SOURCE_TABLE) + " WHERE ID = 1");
            awaitTrue(() -> targetCount() == 2, 90000, "等待 Oracle DELETE 同步到目标 Oracle 超时");

            printTargetTypes();
        } finally {
            stop(runner, jobFuture, executor);
        }

        Throwable error = jobError.get();
        if (error != null && !isCancellation(error)) {
            throw new AssertionError("Oracle CDC 到 Oracle 同步任务异常结束: " + error.getMessage(), error);
        }
    }

    private void printTargetTypes() throws Exception {
        try (
            Connection conn = openOracle();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "select COLUMN_NAME, DATA_TYPE, DATA_LENGTH, DATA_PRECISION, DATA_SCALE from USER_TAB_COLUMNS " +
                "where TABLE_NAME = '" +
                TARGET_TABLE +
                "' order by COLUMN_ID"
            )
        ) {
            StringBuilder types = new StringBuilder();
            while (rs.next()) {
                if (types.length() > 0) {
                    types.append(", ");
                }
                types
                    .append(rs.getString(1))
                    .append("=")
                    .append(rs.getString(2))
                    .append("(")
                    .append(rs.getString(3))
                    .append(",")
                    .append(rs.getString(4))
                    .append(",")
                    .append(rs.getString(5))
                    .append(")");
            }
            System.out.println("[ORACLE-ORACLE-TYPES] " + types);
        }
    }

    private String job() throws Exception {
        return new String(
            Files.readAllBytes(Path.of(System.getProperty("user.dir"), "src/test/oracleCdcToOracle.json")),
            StandardCharsets.UTF_8
        );
    }

    private TaskInstance taskInstance(String suffix) {
        TaskInstance instance = new TaskInstance();
        instance.setId(JOB_CODE + "-" + suffix);
        instance.setInstanceCode(JOB_CODE + "-" + suffix);
        instance.setJobCode(JOB_CODE);
        instance.setJobName(JOB_CODE);
        return instance;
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
        deleteStatusFile();
        try (Connection conn = openOracle(); Statement st = conn.createStatement()) {
            dropTable(st, TARGET_TABLE);
            dropTable(st, SOURCE_TABLE);
            st.execute(
                "CREATE TABLE " +
                qualified(SOURCE_TABLE) +
                " (" +
                "ID NUMBER(10) PRIMARY KEY, " +
                "C_NUMBER NUMBER(12,4), " +
                "C_VARCHAR2 VARCHAR2(100), " +
                "C_CHAR CHAR(10), " +
                "C_NVARCHAR2 NVARCHAR2(50), " +
                "C_DATE DATE, " +
                "C_TIMESTAMP TIMESTAMP)"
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

    private void deleteStatusFile() throws Exception {
        Files.deleteIfExists(Path.of(System.getProperty("user.dir"), "log", "status_" + JOB_CODE + ".json"));
    }

    private void executeOracle(String sql) throws Exception {
        try (Connection conn = openOracle(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private boolean targetTableExists() {
        return Integer.valueOf(1).equals(
            queryIntQuiet("select count(*) from USER_TABLES where TABLE_NAME = '" + TARGET_TABLE + "'")
        );
    }

    private int targetCount() {
        Integer count = targetInt("select count(*) from " + qualified(TARGET_TABLE));
        return count == null ? -1 : count;
    }

    private Integer targetInt(String sql) {
        return queryIntQuiet(sql);
    }

    private String targetString(String sql) {
        try (Connection conn = openOracle(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private Integer queryIntQuiet(String sql) {
        try (Connection conn = openOracle(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private Connection openOracle() throws Exception {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
    }

    private String qualified(String table) {
        return SCHEMA + "." + table;
    }

    private void stop(ETLFlowTask runner, Future<?> future, ExecutorService executor) {
        runner.cancel();
        try {
            future.get(15, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // 停止过程中任务线程被中断属于预期
        }
        executor.shutdownNow();
    }

    private boolean isCancellation(Throwable throwable) {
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

    private void awaitTrue(BooleanSupplier condition, long timeoutMillis, String message) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(300);
        }
        assertTrue(false, message);
    }
}
