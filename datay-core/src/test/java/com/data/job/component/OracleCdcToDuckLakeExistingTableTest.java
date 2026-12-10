package com.data.job.component;

import com.data.job.DatasourceInfo;
import com.data.job.DuckDBEngine;
import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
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
 * Oracle CDC → DuckLake：目标表已存在（小写表名/小写字段）时的验证。
 *
 * <p>Oracle 默认表名/字段名大写；DuckLake 自动建表会使用小写。
 * 本用例先手工创建小写 DuckLake 表，再启动 Oracle CDC，验证不会重复建表，
 * 且快照、INSERT、UPDATE、DELETE 都能写入已存在的小写表。</p>
 */
public class OracleCdcToDuckLakeExistingTableTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");
    private static final String SOURCE_TABLE = "CDC_O2O_LAKE_EXIST_SRC";
    private static final String TARGET_TABLE = SOURCE_TABLE.toLowerCase();

    private static final String DUCKLAKE_URL = "ducklake:./target/oracle-cdc-existing.ducklake";
    private static final String DUCKLAKE_DATA = "./target/oracle-cdc-existing-data";
    private static final String JOB_CODE = "oracle-cdc-ducklake-existing";
    private static final String INSTANCE_CODE = JOB_CODE + "-run";

    @Test
    public void existingLowercaseDuckLakeTableShouldBeReused() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        resetEnvironment();
        prepareExistingTargetTable();

        try {
            executeOracle(
                "INSERT INTO " + qualified(SOURCE_TABLE) +
                " (ID, NAME, AMOUNT, UPDATED_AT) VALUES (1, 'alice', 10.50, TIMESTAMP '2024-01-01 10:00:00')"
            );
            executeOracle(
                "INSERT INTO " + qualified(SOURCE_TABLE) +
                " (ID, NAME, AMOUNT, UPDATED_AT) VALUES (200, 'bob', 20.00, TIMESTAMP '2024-01-02 11:00:00')"
            );

            CdcJob job = new CdcJob();
            job.start();
            try {
                // 目标表已有 999，快照写入 1/200 后应为 3 行
                await(() -> targetCount() == 3, 120000, "等待快照写入已存在的 DuckLake 表超时");
                assertEquals("existing", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 999"));
                assertEquals("alice", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 1"));
                assertEquals("bob", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 200"));
                assertEquals(1, queryTargetInt(
                    "select count(*) from information_schema.tables " +
                    "where table_catalog = 'ducklake' and lower(table_name) = '" + TARGET_TABLE + "'"
                ), "DuckLake 中应只有一张小写目标表");

                executeOracle(
                    "INSERT INTO " + qualified(SOURCE_TABLE) +
                    " (ID, NAME, AMOUNT, UPDATED_AT) VALUES (2, 'carol', 30.00, TIMESTAMP '2024-01-03 12:00:00')"
                );
                executeOracle("UPDATE " + qualified(SOURCE_TABLE) + " SET NAME = 'alice2', AMOUNT = 11.11 WHERE ID = 1");
                executeOracle("DELETE FROM " + qualified(SOURCE_TABLE) + " WHERE ID = 200");

                await(
                    () ->
                        targetCount() == 3 &&
                        "alice2".equals(targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 1")) &&
                        "carol".equals(targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 2")),
                    120000,
                    "等待增量写入已存在的 DuckLake 表超时"
                );

                assertEquals("existing", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 999"));
                assertEquals("alice2", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 1"));
                assertEquals("11.1100", targetString("select amount from ducklake.main." + TARGET_TABLE + " where id = 1"));
                assertEquals("carol", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 2"));
                assertNull(targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 200"));
                assertEquals(3, targetCount());
                System.out.println("ORACLE_DUCKLAKE_EXISTING_OK rows=" + targetCount());
            } finally {
                job.stop();
            }
            job.assertNoError();
        } finally {
            dropOracleTable();
            closeEngine();
            deleteDuckLake();
        }
    }

    /**
     * 手工创建小写目标表，并保留一条已有数据，验证 CDC 不会重建表。
     */
    private void prepareExistingTargetTable() throws Exception {
        DatasourceInfo lake = duckLakeDatasource();
        try (Connection conn = DBUtils.getConnection(lake); Statement st = conn.createStatement()) {
            st.execute("CREATE SCHEMA IF NOT EXISTS ducklake.main");
            st.execute(
                "CREATE TABLE ducklake.main." + TARGET_TABLE +
                " (id BIGINT, name VARCHAR, amount DECIMAL(18,4), updated_at TIMESTAMP)"
            );
            st.execute(
                "INSERT INTO ducklake.main." + TARGET_TABLE +
                " VALUES (999, 'existing', 0, TIMESTAMP '2024-01-01 00:00:00')"
            );
        } finally {
            try {
                DBUtils.closePool(DBUtils.resolveDuckLakeJdbcUrl(lake), null);
            } catch (Exception ignored) {
            }
        }
    }

    private String jobJson() throws Exception {
        return new String(
            Files.readAllBytes(Path.of(System.getProperty("user.dir"), "src/test/oracleCdcToDuckLakeExisting.json")),
            StandardCharsets.UTF_8
        );
    }

    private void resetEnvironment() throws Exception {
        closeEngine();
        deleteDuckLake();
        Files.deleteIfExists(Path.of(System.getProperty("user.dir"), "log", "status_" + JOB_CODE + ".json"));
        dropOracleTable();
        try (Connection conn = openOracle(); Statement st = conn.createStatement()) {
            st.execute(
                "CREATE TABLE " + qualified(SOURCE_TABLE) +
                " (ID NUMBER(10) PRIMARY KEY, NAME VARCHAR2(100), AMOUNT NUMBER(18,4), UPDATED_AT TIMESTAMP)"
            );
        }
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
            if (!"ARCHIVELOG".equalsIgnoreCase(logMode) || suppMin == null || "NO".equalsIgnoreCase(suppMin)) {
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

    private void executeOracle(String sql) throws Exception {
        try (Connection conn = openOracle(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private void dropOracleTable() {
        try (Connection conn = openOracle(); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE " + qualified(SOURCE_TABLE) + " PURGE");
        } catch (Exception ignored) {
        }
    }

    private int targetCount() {
        String value = targetString("select count(*) from ducklake.main." + TARGET_TABLE);
        return value == null ? -1 : Integer.parseInt(value);
    }

    private int queryTargetInt(String sql) {
        String value = targetString(sql);
        return value == null ? -1 : Integer.parseInt(value);
    }

    private String targetString(String sql) {
        try (
            Connection conn = DBUtils.getConnection(duckLakeDatasource());
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(sql)
        ) {
            return rs.next() ? rs.getString(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private Connection openOracle() throws Exception {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
    }

    private DatasourceInfo duckLakeDatasource() {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("ducklake");
        info.setUrl(DUCKLAKE_URL);
        info.setDriver("org.duckdb.DuckDBDriver");
        info.setDbschema("main");
        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("s3.data_path", DUCKLAKE_DATA);
        info.setExtraParams(extra);
        return info;
    }

    private void closeEngine() {
        try {
            DBUtils.closePool(DBUtils.resolveDuckLakeJdbcUrl(duckLakeDatasource()), null);
        } catch (Exception ignored) {
        }
        try {
            DuckDBEngine.deleteDBFile(INSTANCE_CODE);
        } catch (Exception ignored) {
        }
    }

    private void deleteDuckLake() throws Exception {
        deleteRecursively(Path.of(DUCKLAKE_URL.substring("ducklake:".length())));
        deleteRecursively(Path.of(DUCKLAKE_URL.substring("ducklake:".length()) + ".wal"));
        deleteRecursively(Path.of(DUCKLAKE_DATA));
    }

    private void deleteRecursively(Path path) throws Exception {
        if (!Files.exists(path)) {
            return;
        }
        try (var paths = Files.walk(path)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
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

    private TaskInstance taskInstance() {
        TaskInstance instance = new TaskInstance();
        instance.setId(INSTANCE_CODE);
        instance.setInstanceCode(INSTANCE_CODE);
        instance.setJobCode(JOB_CODE);
        instance.setJobName(JOB_CODE);
        return instance;
    }

    private final class CdcJob {

        private final AtomicReference<Throwable> error = new AtomicReference<>();
        private ETLFlowTask runner;
        private ExecutorService executor;
        private Future<?> future;

        private void start() throws Exception {
            runner = new ETLFlowTask(taskInstance(), null);
            executor = Executors.newSingleThreadExecutor();
            future = executor.submit(() -> {
                try {
                    runner.runJob(jobJson());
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
                }
            }
            if (executor != null) {
                executor.shutdownNow();
            }
        }

        private void assertNoError() {
            Throwable throwable = error.get();
            if (throwable != null && !isCancellation(throwable)) {
                throw new AssertionError("Oracle CDC 到 DuckLake 任务异常结束: " + throwable.getMessage(), throwable);
            }
        }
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
}
