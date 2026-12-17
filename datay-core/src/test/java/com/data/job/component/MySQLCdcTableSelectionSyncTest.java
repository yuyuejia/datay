package com.data.job.component;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 端到端验证 MySQL CDC 使用表选择配置（{@code tables}）时的同步范围：
 * 只同步已选择的表，未选择的表既不快照也不同步；选择不存在的表时快速失败。
 */
public class MySQLCdcTableSelectionSyncTest {

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";
    private static final String DUCK_URL = "jdbc:duckdb:./target/mysql-cdc-table-selection.duckdb";
    private static final String JOB_CODE = "mysql-cdc-table-selection-sync";

    private static final String SRC_A = "cdc_sel_a";
    private static final String SRC_B = "cdc_sel_b";

    @Test
    public void onlySelectedTablesAreSynced() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW 格式或缺少复制权限，跳过测试");
        resetEnvironment();
        executeMysql("INSERT INTO " + SRC_A + " (id, name) VALUES (1, 'a0')");
        executeMysql("INSERT INTO " + SRC_B + " (id, name) VALUES (1, 'b0')");

        CdcJob job = new CdcJob(JOB_CODE, jobJson("mysqlCdcTableSelectionToDuckDB.json"));
        job.start();
        try {
            await(() -> countDuck(SRC_A) == 1, 60000, "所选表快照同步超时");
            assertFalse(duckTableExists(SRC_B), "未选择的表不应被快照同步");

            executeMysql("INSERT INTO " + SRC_A + " (id, name) VALUES (2, 'a2')");
            executeMysql("INSERT INTO " + SRC_B + " (id, name) VALUES (2, 'b2')");

            await(() -> countDuck(SRC_A) == 2, 60000, "所选表增量同步超时");
            Thread.sleep(1500);
            assertFalse(duckTableExists(SRC_B), "未选择的表不应被增量同步");
            assertEquals(2, countMysql(SRC_A));
            assertEquals(2, countMysql(SRC_B));
        } finally {
            job.stop();
            cleanup(JOB_CODE);
        }
        job.assertNoError();
    }

    @Test
    public void noSelectionSyncsAllTables() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW 格式或缺少复制权限，跳过测试");
        resetEnvironment();
        executeMysql("INSERT INTO " + SRC_A + " (id, name) VALUES (1, 'a0')");
        executeMysql("INSERT INTO " + SRC_B + " (id, name) VALUES (1, 'b0')");

        String jobCode = JOB_CODE + "-all";
        String json = jobJson("mysqlCdcTableSelectionToDuckDB.json")
            .replace("\"tables\": \"CDC_SEL_A\"", "\"tables\": \"\"")
            .replace("\"tableNamePattern\": \"CDC_SEL_B\"", "\"tableNamePattern\": \"\"");
        CdcJob job = new CdcJob(jobCode, json);
        job.start();
        try {
            await(() -> countDuck(SRC_A) == 1 && countDuck(SRC_B) == 1, 60000, "未选表时快照同步全部表超时");

            executeMysql("INSERT INTO " + SRC_A + " (id, name) VALUES (2, 'a2')");
            executeMysql("INSERT INTO " + SRC_B + " (id, name) VALUES (2, 'b2')");
            await(() -> countDuck(SRC_A) == 2 && countDuck(SRC_B) == 2, 60000, "未选表时增量同步全部表超时");
        } finally {
            job.stop();
            cleanup(jobCode);
        }
        job.assertNoError();
    }

    @Test
    public void missingSelectedTableFailsFast() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW 格式或缺少复制权限，跳过测试");
        resetEnvironment();
        String jobCode = JOB_CODE + "-missing";
        String json = jobJson("mysqlCdcTableSelectionToDuckDB.json").replace(
            "\"tables\": \"CDC_SEL_A\"",
            "\"tables\": \"CDC_NOT_EXISTS\""
        );

        ETLFlowTask task = new ETLFlowTask(taskInstance(jobCode), null);
        try {
            RuntimeException error = assertThrows(RuntimeException.class, () -> task.runJob(json));
            String messages = messages(error);
            assertTrue(messages.contains("未在数据库"), messages);
            assertTrue(messages.contains("CDC_NOT_EXISTS"), messages);
        } finally {
            cleanup(jobCode);
        }
    }

    private void resetEnvironment() throws Exception {
        DBUtils.closePool(DUCK_URL, null);
        new File("./target/mysql-cdc-table-selection.duckdb").delete();
        new File("./target/mysql-cdc-table-selection.duckdb.wal").delete();
        try (Connection conn = openMysql(); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + SRC_A);
            st.execute("DROP TABLE IF EXISTS " + SRC_B);
            st.execute("CREATE TABLE " + SRC_A + " (id bigint primary key, name varchar(100))");
            st.execute("CREATE TABLE " + SRC_B + " (id bigint primary key, name varchar(100))");
        }
    }

    private String jobJson(String fileName) throws Exception {
        return Files.readString(Path.of(System.getProperty("user.dir"), "src/test", fileName), StandardCharsets.UTF_8);
    }

    private boolean supportsRowBinlog() {
        try (Connection conn = openMysql()) {
            try (
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("show variables like 'binlog_format'")
            ) {
                if (!rs.next() || !"ROW".equalsIgnoreCase(rs.getString(2))) {
                    return false;
                }
            }
            try (
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("show variables like 'log_bin'")
            ) {
                return rs.next() && "ON".equalsIgnoreCase(rs.getString(2));
            }
        } catch (Exception e) {
            return false;
        }
    }

    private boolean duckTableExists(String table) {
        try (
            Connection conn = duckConnection();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "select 1 from information_schema.tables where table_schema = 'main' and table_name = '" + table + "'"
            )
        ) {
            return rs.next();
        } catch (Exception e) {
            return false;
        }
    }

    private int countDuck(String table) {
        return queryDuckInt("select count(*) from main." + table);
    }

    private int countMysql(String table) {
        try (
            Connection conn = openMysql();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("select count(*) from " + table)
        ) {
            return rs.next() ? rs.getInt(1) : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    private int queryDuckInt(String sql) {
        try (
            Connection conn = duckConnection();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(sql)
        ) {
            return rs.next() ? rs.getInt(1) : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    private void executeMysql(String sql) throws Exception {
        try (Connection conn = openMysql(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private Connection openMysql() throws Exception {
        return DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
    }

    private Connection duckConnection() throws Exception {
        DatasourceInfo duck = new DatasourceInfo();
        duck.setUrl(DUCK_URL);
        return DBUtils.getConnection(duck);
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

    private void cleanup(String jobCode) {
        try {
            Files.deleteIfExists(Path.of(System.getProperty("user.dir"), "log", "status_" + jobCode + ".json"));
        } catch (Exception ignored) {
        }
        Path logDir = Path.of(System.getProperty("user.dir"), "log", jobCode);
        if (!Files.exists(logDir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(logDir)) {
            paths
                .sorted(Comparator.reverseOrder())
                .forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception ignored) {
                    }
                });
        } catch (Exception ignored) {
        }
    }

    private static TaskInstance taskInstance(String jobCode) {
        TaskInstance instance = new TaskInstance();
        instance.setId(jobCode);
        instance.setInstanceCode(jobCode);
        instance.setJobCode(jobCode);
        instance.setJobName(jobCode);
        return instance;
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

        private void start() {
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
                throw new AssertionError("MySQL CDC 表选择同步任务异常结束: " + throwable.getMessage(), throwable);
            }
        }
    }
}
