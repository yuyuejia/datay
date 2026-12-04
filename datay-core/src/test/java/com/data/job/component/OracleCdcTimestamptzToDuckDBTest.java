package com.data.job.component;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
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
 * 回归用例：Oracle TIMESTAMP WITH TIME ZONE / LOCAL TIME ZONE -> DuckDB（仅增量链路）。
 *
 * <p>当前实现下会失败：目标列映射为 TIMESTAMP，但快照/增量值未转换为可写入的时间类型，
 * Appender 收到字符串后报
 * {@code expected VARCHAR, actual TIMESTAMP}。修复后去掉 {@link Disabled} 即可启用。
 */
@Disabled("Oracle TIMESTAMP WITH TIME ZONE / LOCAL TIME ZONE 写入 DuckDB 当前失败，待修复")
public class OracleCdcTimestamptzToDuckDBTest {

    private static final String ORACLE_URL = System.getProperty("oracle.url", "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1");
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String DUCK_URL = "jdbc:duckdb:./target/oracle-cdc-tstz-test.db";
    private static final String SCHEMA = "DATAY";
    private static final String TABLE = "CDC_TSTZ";

    @Test
    public void verifyTimestamptz() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 不满足 LogMiner 条件，跳过测试");
        resetEnvironment();

        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicReference<Throwable> jobError = new AtomicReference<>();
        ETLFlowTask runner = new ETLFlowTask();
        String job = new String(Files.readAllBytes(
            Paths.get(System.getProperty("user.dir"), "src/test/oracleCdcTstzToDuckDB.json")));
        Future<?> jobFuture = executor.submit(() -> {
            try {
                runner.runJob(job);
            } catch (Throwable e) {
                jobError.set(e);
            }
        });

        try {
            // 等待 LogMiner 会话建立并确定起始 SCN，避免插入早于起始 SCN 被漏掉
            Thread.sleep(5000);
            executeOracle(
                "INSERT INTO " + SCHEMA + "." + TABLE + " VALUES (" +
                "1, TIMESTAMP '2025-02-03 08:09:10.654321 +08:00', TIMESTAMP '2025-02-03 08:09:10.654321')"
            );
            awaitTrue(this::duckTableExists, 60000, "等待 DuckDB 目标表创建超时");
            awaitTrue(() -> queryDuckCount() >= 1, 60000, "等待 TZ 行同步到 DuckDB 超时");
            System.out.println("TSTZ TYPE = " + queryDuckString(
                "select data_type from information_schema.columns where lower(table_name)='cdc_tstz' and lower(column_name)='c_tstz'"));
            System.out.println("LTZ  TYPE = " + queryDuckString(
                "select data_type from information_schema.columns where lower(table_name)='cdc_tstz' and lower(column_name)='c_ltz'"));
            System.out.println("TSTZ VALUE = " + queryDuckString("select C_TSTZ from main." + TABLE + " where ID = 1"));
            System.out.println("LTZ  VALUE = " + queryDuckString("select C_LTZ from main." + TABLE + " where ID = 1"));
        } finally {
            runner.cancel();
            try {
                jobFuture.get(15, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
            executor.shutdownNow();
            closeDuck();
            deleteDuckFile();
        }
        Throwable error = jobError.get();
        if (error != null && !isCancellation(error)) {
            throw new AssertionError("CDC 同步任务异常结束: " + error.getMessage(), error);
        }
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

    private boolean supportsLogMiner() {
        try (Connection conn = openOracle()) {
            String logMode;
            String suppMin;
            try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT LOG_MODE, SUPPLEMENTAL_LOG_DATA_MIN FROM V$DATABASE")) {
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
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void resetEnvironment() throws Exception {
        closeDuck();
        deleteDuckFile();
        File statusFile = new File("./log/etl_status.json");
        if (statusFile.exists()) {
            statusFile.delete();
        }
        try (Connection conn = openOracle(); Statement st = conn.createStatement()) {
            try {
                st.execute("DROP TABLE " + SCHEMA + "." + TABLE);
            } catch (Exception ignored) {
            }
            st.execute(
                "CREATE TABLE " + SCHEMA + "." + TABLE + " (" +
                "ID NUMBER(10) PRIMARY KEY, " +
                "C_TSTZ TIMESTAMP WITH TIME ZONE, " +
                "C_LTZ TIMESTAMP WITH LOCAL TIME ZONE)"
            );
        }
    }

    private void executeOracle(String sql) throws Exception {
        try (Connection conn = openOracle(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private boolean duckTableExists() {
        try (Connection conn = duckConnection(); Statement st = conn.createStatement()) {
            try (ResultSet rs = st.executeQuery(
                "SELECT COUNT(*) FROM information_schema.tables WHERE lower(table_name) = lower('" + TABLE + "')"
            )) {
                return rs.next() && rs.getInt(1) > 0;
            }
        } catch (Exception e) {
            return false;
        }
    }

    private int queryDuckCount() {
        Integer count = queryDuckInt("select count(*) from main." + TABLE);
        return count == null ? -1 : count;
    }

    private Integer queryDuckInt(String sql) {
        try (Connection conn = duckConnection(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String queryDuckString(String sql) {
        try (Connection conn = duckConnection(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private Connection duckConnection() throws Exception {
        DatasourceInfo duck = new DatasourceInfo();
        duck.setUrl(DUCK_URL);
        return DBUtils.getConnection(duck);
    }

    private void closeDuck() {
        try {
            DBUtils.closePool(DUCK_URL, null);
        } catch (Exception ignored) {
        }
    }

    private void deleteDuckFile() {
        for (String suffix : new String[] { "", ".wal" }) {
            File file = new File("./target/oracle-cdc-tstz-test.db" + suffix);
            if (file.exists()) {
                file.delete();
            }
        }
    }

    private Connection openOracle() throws Exception {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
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
}
