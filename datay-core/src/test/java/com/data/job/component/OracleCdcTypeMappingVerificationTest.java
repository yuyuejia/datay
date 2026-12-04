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
import java.util.LinkedHashMap;
import java.util.Map;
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
 * Oracle CDC -> DuckDB 全类型映射验证。
 *
 * <p>与 {@link OracleCdcTypesToDuckDBTest} 的区别：本测试额外校验 DuckDB 实际列类型
 * （{@code information_schema.columns.data_type}），并覆盖 DATE 带时间、TIMESTAMP 时区、
 * INTERVAL、NCHAR、无精度 NUMBER 等边界类型，同时验证快照与增量两条链路。
 *
 * <p>前置条件同 {@link OracleCdcToDuckDBTest}，不满足时自动跳过。
 */
public class OracleCdcTypeMappingVerificationTest {

    private static final String ORACLE_URL = System.getProperty("oracle.url", "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1");
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String DUCK_URL = "jdbc:duckdb:./target/oracle-cdc-type-mapping-test.db";

    private static final String SCHEMA = "DATAY";
    private static final String TABLE = "CDC_TYPE_MAP";

    @Test
    public void verifyAllTypeMappings() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或 datay 账号权限不足，跳过测试");
        resetEnvironment();

        // 快照行：任务启动前已存在
        executeOracle(
            "INSERT INTO " + SCHEMA + "." + TABLE + " VALUES (" +
            "100, 123.4567, 12345, 98765432109876543210, 'snapshot', 'snap', '快照', 'snapn', " +
            "1.5, 2.25, " +
            "TO_DATE('2024-01-01 12:34:56','YYYY-MM-DD HH24:MI:SS'), " +
            "TIMESTAMP '2024-01-01 10:00:00.123456', " +
            "HEXTORAW('0102030405'), " +
            "INTERVAL '2-3' YEAR TO MONTH, " +
            "INTERVAL '1 02:03:04.567' DAY TO SECOND)"
        );

        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicReference<Throwable> jobError = new AtomicReference<>();
        ETLFlowTask runner = new ETLFlowTask();
        String job = new String(Files.readAllBytes(
            Paths.get(System.getProperty("user.dir"), "src/test/oracleCdcTypeMappingToDuckDB.json")));

        Future<?> jobFuture = executor.submit(() -> {
            try {
                runner.runJob(job);
            } catch (Throwable e) {
                jobError.set(e);
            }
        });

        try {
            awaitTrue(this::duckTableExists, 90000, "等待 Oracle CDC 快照创建目标表超时");
            awaitTrue(() -> queryDuckCount() >= 1, 90000, "等待快照行同步到 DuckDB 超时");

            // 增量行
            executeOracle(
                "INSERT INTO " + SCHEMA + "." + TABLE + " VALUES (" +
                "1, 1.2345, 42, 12345678901234567890, 'incremental', 'inc', '增量', 'incn', " +
                "3.5, 4.5, " +
                "TO_DATE('2025-02-03 08:09:10','YYYY-MM-DD HH24:MI:SS'), " +
                "TIMESTAMP '2025-02-03 08:09:10.654321', " +
                "HEXTORAW('0A0B0C'), " +
                "INTERVAL '1-1' YEAR TO MONTH, " +
                "INTERVAL '2 03:04:05.678' DAY TO SECOND)"
            );
            awaitTrue(() -> queryDuckCount() >= 2, 60000, "等待增量行同步到 DuckDB 超时");

            Map<String, String> duckTypes = queryDuckColumnTypes();
            System.out.println("===== Oracle -> DuckDB 实际列类型 =====");
            duckTypes.forEach((column, type) -> System.out.println(column + " -> " + type));

            // Oracle DATE 含时分秒，映射为 DuckDB TIMESTAMP 以保留完整时间
            assertEquals("TIMESTAMP", duckTypes.get("C_DATE"), "Oracle DATE 应映射为 DuckDB TIMESTAMP");
            assertEquals("TIMESTAMP", duckTypes.get("C_TIMESTAMP"), "Oracle TIMESTAMP 应映射为 DuckDB TIMESTAMP");
            assertEquals("VARCHAR", duckTypes.get("C_INTERVAL_YM"), "Oracle INTERVAL YEAR TO MONTH 应映射为 DuckDB VARCHAR");
            assertEquals("VARCHAR", duckTypes.get("C_INTERVAL_DS"), "Oracle INTERVAL DAY TO SECOND 应映射为 DuckDB VARCHAR");
            assertTrue(duckTypes.get("C_NUMBER").startsWith("DECIMAL"), "Oracle NUMBER(p,s) 应映射为 DECIMAL");
            assertTrue(duckTypes.get("C_INT").startsWith("DECIMAL") || duckTypes.get("C_INT").startsWith("BIGINT"), "Oracle INTEGER 应映射为整数/DECIMAL");
            assertTrue(duckTypes.get("C_NUMBER_UNCONSTRAINED").startsWith("DECIMAL"), "无精度 NUMBER 应映射为 DECIMAL");
            assertEquals("FLOAT", duckTypes.get("C_FLOAT"), "Oracle BINARY_FLOAT 应映射为 FLOAT");
            assertEquals("DOUBLE", duckTypes.get("C_DOUBLE"), "Oracle BINARY_DOUBLE 应映射为 DOUBLE");
            assertEquals("VARCHAR", duckTypes.get("C_VARCHAR2"), "Oracle VARCHAR2 应映射为 VARCHAR");
            assertEquals("VARCHAR", duckTypes.get("C_CHAR"), "Oracle CHAR 应映射为 VARCHAR");
            assertEquals("VARCHAR", duckTypes.get("C_NVARCHAR2"), "Oracle NVARCHAR2 应映射为 VARCHAR");
            assertEquals("VARCHAR", duckTypes.get("C_NCHAR"), "Oracle NCHAR 应映射为 VARCHAR");
            assertEquals("VARCHAR", duckTypes.get("C_RAW"), "Oracle RAW 当前应映射为 VARCHAR");

            // 快照行取值
            assertDuckValue(100, "C_VARCHAR2", "snapshot");
            assertDuckValue(100, "C_NVARCHAR2", "快照");
            assertEquals(
                "2024-01-01 12:34:56",
                queryDuckString("select strftime(C_DATE, '%Y-%m-%d %H:%M:%S') from main." + TABLE + " where ID = 100"),
                "快照 Oracle DATE 的时间部分应完整保留"
            );
            assertDuckValue(100, "trim(C_CHAR)", "snap");
            assertDuckValue(100, "trim(C_NCHAR)", "snapn");
            assertEquals(
                "2024-01-01 10:00:00.123456",
                queryDuckString("select strftime(C_TIMESTAMP, '%Y-%m-%d %H:%M:%S.%f') from main." + TABLE + " where ID = 100"),
                "快照 TIMESTAMP 精度应保留到微秒"
            );

            // 增量行取值
            assertDuckValue(1, "C_VARCHAR2", "incremental");
            assertDuckValue(1, "C_NVARCHAR2", "增量");
            assertEquals(
                "2025-02-03 08:09:10",
                queryDuckString("select strftime(C_DATE, '%Y-%m-%d %H:%M:%S') from main." + TABLE + " where ID = 1"),
                "增量 Oracle DATE 的时间部分应完整保留"
            );
            assertDuckValue(1, "trim(C_CHAR)", "inc");
            assertDuckValue(1, "trim(C_NCHAR)", "incn");
            assertEquals(
                "2025-02-03 08:09:10.654321",
                queryDuckString("select strftime(C_TIMESTAMP, '%Y-%m-%d %H:%M:%S.%f') from main." + TABLE + " where ID = 1"),
                "增量 TIMESTAMP 精度应保留到微秒"
            );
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

    private void assertDuckValue(long id, String projection, String expected) {
        String actual = queryDuckString("select " + projection + " from main." + TABLE + " where ID = " + id);
        assertNotNull(actual, "ID=" + id + " 的 " + projection + " 不应为空");
        assertEquals(expected, actual, "ID=" + id + " 的 " + projection + " 取值不正确");
    }

    private Map<String, String> queryDuckColumnTypes() throws Exception {
        Map<String, String> types = new LinkedHashMap<>();
        try (
            Connection conn = duckConnection();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "select column_name, data_type from information_schema.columns " +
                "where lower(table_name) = lower('" + TABLE + "') order by ordinal_position"
            )
        ) {
            while (rs.next()) {
                types.put(rs.getString(1).toUpperCase(), rs.getString(2));
            }
        }
        return types;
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
            boolean roleOk = queryInt(conn, "SELECT COUNT(*) FROM SESSION_ROLES WHERE ROLE = 'LOGMINING'") > 0;
            boolean privOk = queryInt(conn, "SELECT COUNT(*) FROM SESSION_PRIVS WHERE PRIVILEGE = 'SELECT ANY TRANSACTION'") > 0;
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
                "C_NUMBER NUMBER(12,4), " +
                "C_INT INTEGER, " +
                "C_NUMBER_UNCONSTRAINED NUMBER, " +
                "C_VARCHAR2 VARCHAR2(100), " +
                "C_CHAR CHAR(10), " +
                "C_NVARCHAR2 NVARCHAR2(50), " +
                "C_NCHAR NCHAR(10), " +
                "C_FLOAT BINARY_FLOAT, " +
                "C_DOUBLE BINARY_DOUBLE, " +
                "C_DATE DATE, " +
                "C_TIMESTAMP TIMESTAMP, " +
                "C_RAW RAW(16), " +
                "C_INTERVAL_YM INTERVAL YEAR TO MONTH, " +
                "C_INTERVAL_DS INTERVAL DAY TO SECOND)"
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
            File file = new File("./target/oracle-cdc-type-mapping-test.db" + suffix);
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
