package com.data.job.component;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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
 * 临时端到端验证：Oracle CDC -> DuckDB 大量 DATE/TIMESTAMP 增量同步的吞吐与取值。
 */
public class OracleCdcDateTimeSyncPerformanceTest {

    private static final String ORACLE_URL = System.getProperty("oracle.url", "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1");
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String DUCK_URL = "jdbc:duckdb:./target/oracle-cdc-datetime-perf-test.db";
    private static final String SCHEMA = "DATAY";
    private static final String TABLE = "CDC_DT_PERF";
    private static final int BATCH_ROWS = 10000;
    private static final int BATCHES = 2;

    @Test
    public void verifyDateTimeSyncThroughput() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 不满足 LogMiner 条件，跳过测试");
        resetEnvironment();

        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicReference<Throwable> jobError = new AtomicReference<>();
        ETLFlowTask runner = new ETLFlowTask();
        String job = new String(Files.readAllBytes(
            Paths.get(System.getProperty("user.dir"), "src/test/oracleCdcDateTimePerfToDuckDB.json")));

        Future<?> jobFuture = executor.submit(() -> {
            try {
                runner.runJob(job);
            } catch (Throwable e) {
                jobError.set(e);
            }
        });

        try {
            awaitTrue(this::duckTableExists, 90000, "等待 Oracle CDC 创建目标表超时");
            Thread.sleep(3000);

            // 预热行：确认 LogMiner 已开始采集，避免批量写入落到起始 SCN 之前
            executeOracle(
                "INSERT INTO " + SCHEMA + "." + TABLE + " VALUES (" +
                "0, TO_DATE('2023-12-31 23:59:59','YYYY-MM-DD HH24:MI:SS'), TIMESTAMP '2023-12-31 23:59:59.123456')"
            );
            awaitTrue(() -> queryDuckCount() >= 1, 60000, "等待预热行同步到 DuckDB 超时");

            int synced = 1;
            for (int batch = 0; batch < BATCHES; batch++) {
                int offset = batch * BATCH_ROWS;
                long insertStart = System.nanoTime();
                executeOracle(batchInsertSql(offset, BATCH_ROWS));
                long insertMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - insertStart);

                long syncStart = System.nanoTime();
                int expected = synced + BATCH_ROWS;
                awaitTrue(() -> queryDuckCount() >= expected, 300000, "等待第 " + (batch + 1) + " 批增量同步超时");
                long syncMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - syncStart);
                synced = expected;

                System.out.printf(
                    "BATCH_%d insertMs=%d syncMs=%d rows=%d rowsPerSec=%.1f timeValuesPerSec=%.1f%n",
                    batch + 1,
                    insertMs,
                    syncMs,
                    BATCH_ROWS,
                    BATCH_ROWS * 1000.0 / Math.max(syncMs, 1),
                    BATCH_ROWS * 2 * 1000.0 / Math.max(syncMs, 1)
                );
            }

            assertEquals(synced, queryDuckCount(), "DuckDB 行数应与 Oracle 增量行数一致");
            assertEquals("TIMESTAMP", duckColumnType("C_DATE"), "Oracle DATE 应映射为 DuckDB TIMESTAMP");
            assertEquals("TIMESTAMP", duckColumnType("C_TIMESTAMP"), "Oracle TIMESTAMP 应映射为 DuckDB TIMESTAMP");

            assertDuckTime(0, "2023-12-31 23:59:59");
            assertDuckTime(1, "2024-01-01 00:00:00");
            assertDuckTime(BATCH_ROWS, formatExpected(BATCH_ROWS));
            assertDuckTime(BATCH_ROWS * BATCHES, formatExpected(BATCH_ROWS * BATCHES));

            // 全量逐行校验：每一行的 DATE/TIMESTAMP 都应等于基准时间 + (ID-1) 秒
            Integer fullyMatched = queryDuckInt(
                "select count(*) from main." + TABLE + " where ID between 1 and " + (BATCH_ROWS * BATCHES) +
                " and C_DATE = TIMESTAMP '2024-01-01 00:00:00' + (ID - 1) * INTERVAL 1 SECOND" +
                " and C_TIMESTAMP = TIMESTAMP '2024-01-01 00:00:00' + (ID - 1) * INTERVAL 1 SECOND"
            );
            assertEquals(BATCH_ROWS * BATCHES, fullyMatched.intValue(), "所有增量行的时间值都应与预期一致");
            System.out.println("PERF_ASSERTIONS_OK totalRows=" + synced + " fullyMatched=" + fullyMatched);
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

    private String batchInsertSql(int offset, int rows) {
        return (
            "INSERT INTO " + SCHEMA + "." + TABLE + " " +
            "SELECT LEVEL + " + offset + ", " +
            "TO_DATE('2024-01-01 00:00:00','YYYY-MM-DD HH24:MI:SS') + ((LEVEL + " + offset + " - 1) / 86400), " +
            "TIMESTAMP '2024-01-01 00:00:00' + NUMTODSINTERVAL(LEVEL + " + offset + " - 1, 'SECOND') " +
            "FROM DUAL CONNECT BY LEVEL <= " + rows
        );
    }

    private String formatExpected(int id) {
        LocalDateTime dateTime = LocalDateTime.of(2024, 1, 1, 0, 0).plusSeconds(id - 1L);
        return dateTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private void assertDuckTime(long id, String expected) {
        assertEquals(
            expected,
            queryDuckString("select strftime(C_DATE, '%Y-%m-%d %H:%M:%S') from main." + TABLE + " where ID = " + id),
            "ID=" + id + " 的 Oracle DATE 时间不匹配"
        );
        assertEquals(
            expected,
            queryDuckString("select strftime(C_TIMESTAMP, '%Y-%m-%d %H:%M:%S') from main." + TABLE + " where ID = " + id),
            "ID=" + id + " 的 Oracle TIMESTAMP 时间不匹配"
        );
    }

    private String duckColumnType(String column) {
        return queryDuckString(
            "select data_type from information_schema.columns " +
            "where lower(table_name)=lower('" + TABLE + "') and lower(column_name)=lower('" + column + "')"
        );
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
            return "ARCHIVELOG".equalsIgnoreCase(logMode) && suppMin != null && !"NO".equalsIgnoreCase(suppMin);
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
                "C_DATE DATE, " +
                "C_TIMESTAMP TIMESTAMP)"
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
            File file = new File("./target/oracle-cdc-datetime-perf-test.db" + suffix);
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
            Thread.sleep(200);
        }
        assertTrue(false, message);
    }
}
