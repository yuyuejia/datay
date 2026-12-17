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
 * 端到端验证 Oracle CDC 使用表选择组件配置（{@code tables}）时的同步范围：
 * 只同步已选择的表，未选择的表既不快照也不同步。
 */
public class OracleCdcTableSelectionSyncTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");

    private static final String SRC_A = "CDC_SEL_A";
    private static final String SRC_B = "CDC_SEL_B";
    private static final String TGT_A = "CDC_SEL_A_TGT";
    private static final String TGT_B = "CDC_SEL_B_TGT";
    private static final String JOB_CODE = "oracle-cdc-table-selection-sync";

    @Test
    public void onlySelectedTablesAreSynced() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        resetTables();
        execute("INSERT INTO " + qualified(SRC_A) + " (ID, NAME, AMOUNT) VALUES (1, 'a0', 0)");
        execute("INSERT INTO " + qualified(SRC_B) + " (ID, NAME, AMOUNT) VALUES (1, 'b0', 0)");

        Files.deleteIfExists(Path.of(System.getProperty("user.dir"), "log", "status_" + JOB_CODE + ".json"));
        CdcJob job = new CdcJob(jobJson("oracleCdcTableSelectionToOracle.json"));
        job.start();
        try {
            await(() -> count(TGT_A) == 1, 60000, "所选表快照同步超时");
            assertEquals(0, count(TGT_B), "未选择的表不应被快照同步");

            execute("INSERT INTO " + qualified(SRC_A) + " (ID, NAME, AMOUNT) VALUES (2, 'a2', 2)");
            execute("INSERT INTO " + qualified(SRC_A) + " (ID, NAME, AMOUNT) VALUES (3, 'a3', 3)");
            execute("INSERT INTO " + qualified(SRC_B) + " (ID, NAME, AMOUNT) VALUES (2, 'b2', 2)");
            execute("INSERT INTO " + qualified(SRC_B) + " (ID, NAME, AMOUNT) VALUES (3, 'b3', 3)");

            await(() -> count(TGT_A) == 3, 60000, "所选表增量同步超时");
            Thread.sleep(1500);
            assertEquals(0, count(TGT_B), "未选择的表不应被增量同步");
            assertEquals(3, count(SRC_A));
            assertEquals(3, count(SRC_B));
        } finally {
            job.stop();
            deleteLogDir(JOB_CODE);
        }
        job.assertNoError();
    }

    private void resetTables() throws Exception {
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            for (String table : new String[] { TGT_A, TGT_B, SRC_A, SRC_B }) {
                dropQuietly(st, table);
            }
            for (String table : new String[] { SRC_A, SRC_B }) {
                st.execute(
                    "CREATE TABLE " + qualified(table) +
                    " (ID NUMBER(10) PRIMARY KEY, NAME VARCHAR2(100), AMOUNT NUMBER(18,4))"
                );
            }
            for (String table : new String[] { TGT_A, TGT_B }) {
                st.execute(
                    "CREATE TABLE " + qualified(table) +
                    " (ID NUMBER(10) PRIMARY KEY, NAME VARCHAR2(100), AMOUNT NUMBER(18,4))"
                );
            }
        }
    }

    private void dropQuietly(Statement st, String table) {
        try {
            st.execute("DROP TABLE " + qualified(table) + " PURGE");
        } catch (Exception ignored) {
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
            return "ARCHIVELOG".equalsIgnoreCase(logMode) && suppMin != null && !"NO".equalsIgnoreCase(suppMin);
        } catch (Exception e) {
            return false;
        }
    }

    private int count(String table) {
        try (
            Connection conn = open();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("select count(*) from " + qualified(table))
        ) {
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

    private void deleteLogDir(String jobCode) {
        Path dir = Path.of(System.getProperty("user.dir"), "log", jobCode);
        if (!Files.exists(dir)) {
            return;
        }
        try (var paths = Files.walk(dir)) {
            paths
                .sorted(java.util.Comparator.reverseOrder())
                .forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception ignored) {
                    }
                });
        } catch (Exception ignored) {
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

    private static TaskInstance taskInstance(String jobCode) {
        TaskInstance instance = new TaskInstance();
        instance.setId(jobCode);
        instance.setInstanceCode(jobCode);
        instance.setJobCode(jobCode);
        instance.setJobName(jobCode);
        return instance;
    }

    private static final class CdcJob {

        private final String json;
        private final AtomicReference<Throwable> error = new AtomicReference<>();
        private ETLFlowTask runner;
        private ExecutorService executor;
        private Future<?> future;

        private CdcJob(String json) {
            this.json = json;
        }

        private void start() {
            runner = new ETLFlowTask(taskInstance(JOB_CODE), null);
            executor = Executors.newSingleThreadExecutor();
            future = executor.submit(() -> {
                try {
                    runner.runJob(json);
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
                throw new AssertionError("Oracle CDC 表选择同步任务异常结束: " + throwable.getMessage(), throwable);
            }
        }
    }
}
