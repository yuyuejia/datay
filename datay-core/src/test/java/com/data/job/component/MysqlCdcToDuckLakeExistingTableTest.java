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
 * MySQL CDC → DuckLake：目标表已存在（小写表名/小写字段）时的验证。
 *
 * <p>MySQL 源表使用小写表名，DuckLake 目标预先创建为小写表名，验证：
 * 自动建表不会重复执行、已有数据保留、快照和增量 CRUD 都写入已存在的表。</p>
 */
public class MysqlCdcToDuckLakeExistingTableTest {

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";

    private static final String SOURCE_TABLE = "cdc_mysql_lake_exist_src";
    private static final String TARGET_TABLE = SOURCE_TABLE.toLowerCase();

    private static final String DUCKLAKE_URL = "ducklake:./target/mysql-cdc-existing.ducklake";
    private static final String DUCKLAKE_DATA = "./target/mysql-cdc-existing-data";
    private static final String JOB_CODE = "mysql-cdc-ducklake-existing";
    private static final String INSTANCE_CODE = JOB_CODE + "-run";

    @Test
    public void existingLowercaseDuckLakeTableShouldBeReused() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW 格式或缺少复制权限，跳过测试");
        resetEnvironment();
        prepareExistingTargetTable();

        try {
            executeMysql(
                "INSERT INTO " + SOURCE_TABLE +
                " (id, name, amount, updated_at) VALUES (1, 'alice', 10.50, '2024-01-01 10:00:00')"
            );
            executeMysql(
                "INSERT INTO " + SOURCE_TABLE +
                " (id, name, amount, updated_at) VALUES (200, 'bob', 20.00, '2024-01-02 11:00:00')"
            );

            CdcJob job = new CdcJob();
            job.start();
            try {
                await(() -> targetCount() == 3, 120000, "等待 MySQL CDC 快照写入已存在的 DuckLake 表超时");
                assertEquals("existing", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 999"));
                assertEquals("alice", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 1"));
                assertEquals("bob", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 200"));
                assertEquals(
                    1,
                    queryTargetInt(
                        "select count(*) from information_schema.tables " +
                        "where table_catalog = 'ducklake' and lower(table_name) = '" + TARGET_TABLE + "'"
                    ),
                    "DuckLake 中应只有一张小写目标表"
                );

                executeMysql(
                    "INSERT INTO " + SOURCE_TABLE +
                    " (id, name, amount, updated_at) VALUES (2, 'carol', 30.00, '2024-01-03 12:00:00')"
                );
                executeMysql("UPDATE " + SOURCE_TABLE + " SET name = 'alice2', amount = 11.11 WHERE id = 1");
                executeMysql("DELETE FROM " + SOURCE_TABLE + " WHERE id = 200");

                await(
                    () ->
                        targetCount() == 3 &&
                        "alice2".equals(targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 1")) &&
                        "carol".equals(targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 2")),
                    120000,
                    "等待 MySQL CDC 增量写入已存在的 DuckLake 表超时"
                );

                assertEquals("existing", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 999"));
                assertEquals("alice2", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 1"));
                assertEquals("11.1100", targetString("select amount from ducklake.main." + TARGET_TABLE + " where id = 1"));
                assertEquals("carol", targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 2"));
                assertNull(targetString("select name from ducklake.main." + TARGET_TABLE + " where id = 200"));
                assertEquals(3, targetCount());
                System.out.println("MYSQL_DUCKLAKE_EXISTING_OK rows=" + targetCount());
            } finally {
                job.stop();
            }
            job.assertNoError();
        } finally {
            dropMysqlTable();
            closeEngine();
            deleteDuckLake();
        }
    }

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

    private void resetEnvironment() throws Exception {
        closeEngine();
        deleteDuckLake();
        Files.deleteIfExists(Path.of(System.getProperty("user.dir"), "log", "status_" + JOB_CODE + ".json"));
        dropMysqlTable();
        executeMysql(
            "CREATE TABLE " + SOURCE_TABLE +
            " (id BIGINT PRIMARY KEY, name VARCHAR(100), amount DECIMAL(18,4), updated_at TIMESTAMP)"
        );
    }

    private boolean supportsRowBinlog() {
        try (Connection conn = mysql()) {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("show variables like 'binlog_format'")) {
                if (!rs.next() || !"ROW".equalsIgnoreCase(rs.getString(2))) {
                    return false;
                }
            }
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("show variables like 'log_bin'")) {
                return rs.next() && "ON".equalsIgnoreCase(rs.getString(2));
            }
        } catch (Exception e) {
            return false;
        }
    }

    private String jobJson() throws Exception {
        return new String(
            Files.readAllBytes(Path.of(System.getProperty("user.dir"), "src/test/mysqlCdcToDuckLakeExisting.json")),
            StandardCharsets.UTF_8
        );
    }

    private void executeMysql(String sql) throws Exception {
        try (Connection conn = mysql(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private void dropMysqlTable() {
        try (Connection conn = mysql(); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + SOURCE_TABLE);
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

    private Connection mysql() throws Exception {
        return DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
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
                throw new AssertionError("MySQL CDC 到 DuckLake 任务异常结束: " + throwable.getMessage(), throwable);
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
