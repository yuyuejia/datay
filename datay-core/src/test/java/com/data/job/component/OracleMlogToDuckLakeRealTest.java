package com.data.job.component;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 真实 Oracle MLOG$ 表 → DuckLake 全量同步验证。
 *
 * <p>复现 Oracle NUMBER 未声明精度（MLOG$ 的 XID$$）同步到 DuckLake 的场景：
 * 旧实现会生成裸 DECIMAL（DuckDB 默认 DECIMAL(18,3)），19 位以上的 XID 写入时
 * 报 {@code invalid decimal precision, max expected: 18}。</p>
 *
 * <p>同时验证 Oracle {@code DATE} 映射为 DuckLake {@code TIMESTAMP}，确保
 * {@code SNAPTIME$$} 的时分秒在同步后仍然保留；Oracle {@code RAW} 映射为 {@code BLOB}，
 * 确保 {@code CHANGE_VECTOR$$} 的二进制内容不被 UTF-8 解码破坏。</p>
 */
public class OracleMlogToDuckLakeRealTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String ORACLE_SCHEMA = "DATAY";
    // 使用带后缀的专用表名，避免在真实 Oracle 上误删同名的物化视图日志表
    private static final String TABLE = "MLOG$_T_RGJJ_DJB_VERIFY";

    private static final String DUCKLAKE_URL = "ducklake:./target/oracle-mlog-real.ducklake";
    private static final String DUCKLAKE_DATA = "./target/oracle-mlog-real-data";

    @Test
    @Timeout(180000)
    public void syncsMlogTableWithLargeXid() throws Exception {
        assumeTrue(canConnectOracle(), "本地 Oracle 不可用，跳过真实同步验证");
        deleteDuckLake();

        try {
            prepareOracle();
            new ETLFlowTask().runJob(job());
            verifyDuckLake();
        } finally {
            dropOracleTable();
            closeDuckLake();
            deleteDuckLake();
        }
    }

    private String job() {
        return """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "type": "oracle",
                    "url": "%s",
                    "driver": "oracle.jdbc.OracleDriver",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
                  "table": "%s"
                },
                {
                  ".id": "StreamJdbcOutput",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {
                    "type": "ducklake",
                    "url": "%s",
                    "driver": "org.duckdb.DuckDBDriver",
                    "dbschema": "main",
                    "extraParams": {
                      "s3.data_path": "%s"
                    }
                  },
                  "schema": "main",
                  "table": "%s",
                  "model": "overwrite"
                }
              ],
              "connections": [
                { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
                ORACLE_URL,
                ORACLE_USER,
                ORACLE_PASSWORD,
                ORACLE_SCHEMA,
                ORACLE_SCHEMA,
                TABLE,
                DUCKLAKE_URL,
                DUCKLAKE_DATA,
                TABLE
            );
    }

    private void prepareOracle() throws Exception {
        executeOracle("DROP TABLE " + ORACLE_SCHEMA + "." + TABLE + " PURGE", true);
        executeOracle(
            "CREATE TABLE " + ORACLE_SCHEMA + "." + TABLE + " (" +
            "\"ID\" NUMBER(12,0), " +
            "\"SNAPTIME$$\" DATE, " +
            "\"DMLTYPE$$\" VARCHAR2(1), " +
            "\"OLD_NEW$$\" VARCHAR2(1), " +
            "\"CHANGE_VECTOR$$\" RAW(255), " +
            "\"XID$$\" NUMBER)",
            false
        );
        executeOracle(
            "INSERT INTO " + ORACLE_SCHEMA + "." + TABLE + " VALUES (" +
            "1, TO_DATE('2026-12-01 12:34:56','YYYY-MM-DD HH24:MI:SS'), 'I', 'N', " +
            "HEXTORAW('DEADBEEF'), 1234567890123456789)",
            false
        );
        executeOracle(
            "INSERT INTO " + ORACLE_SCHEMA + "." + TABLE + " VALUES (" +
            "2, TO_DATE('2026-12-02 01:02:03','YYYY-MM-DD HH24:MI:SS'), 'U', 'O', " +
            "HEXTORAW('0102AABBCC'), 9876543210987654321)",
            false
        );
        executeOracle("COMMIT", false);
    }

    private void verifyDuckLake() throws Exception {
        DatasourceInfo lake = duckLakeDatasource();
        Map<String, String> types = new LinkedHashMap<>();
        try (Connection conn = DBUtils.getConnection(lake); Statement st = conn.createStatement()) {
            try (ResultSet rs = st.executeQuery(
                "SELECT column_name, data_type FROM information_schema.columns " +
                "WHERE table_catalog = 'ducklake' AND table_name = '" + TABLE.toLowerCase() + "' ORDER BY ordinal_position"
            )) {
                while (rs.next()) {
                    types.put(rs.getString(1), rs.getString(2));
                }
            }
            assertEquals("BIGINT", types.get("ID"), types.toString());
            assertEquals("DECIMAL(38,10)", types.get("XID$$"), types.toString());
            assertEquals("TIMESTAMP", types.get("SNAPTIME$$"), types.toString());
            assertEquals("BLOB", types.get("CHANGE_VECTOR$$"), types.toString());

            try (ResultSet rs = st.executeQuery(
                "SELECT \"ID\", \"SNAPTIME$$\", \"DMLTYPE$$\", \"OLD_NEW$$\", " +
                "\"CHANGE_VECTOR$$\", \"XID$$\" FROM ducklake.main.\"" + TABLE.toLowerCase() + "\" ORDER BY \"ID\""
            )) {
                assertTrue(rs.next(), "目标表没有数据");
                assertEquals(1L, rs.getLong("ID"));
                assertEquals(
                    LocalDateTime.of(2026, 12, 1, 12, 34, 56),
                    rs.getTimestamp("SNAPTIME$$").toLocalDateTime()
                );
                assertArrayEquals(
                    new byte[] { (byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF },
                    readBlob(rs, "CHANGE_VECTOR$$")
                );
                assertEquals("I", rs.getString("DMLTYPE$$"));
                assertEquals("N", rs.getString("OLD_NEW$$"));
                assertEquals(0, new BigDecimal("1234567890123456789").compareTo(rs.getBigDecimal("XID$$")));

                assertTrue(rs.next(), "目标表数据不完整");
                assertEquals(2L, rs.getLong("ID"));
                assertEquals(
                    LocalDateTime.of(2026, 12, 2, 1, 2, 3),
                    rs.getTimestamp("SNAPTIME$$").toLocalDateTime()
                );
                assertArrayEquals(
                    new byte[] { 0x01, 0x02, (byte) 0xAA, (byte) 0xBB, (byte) 0xCC },
                    readBlob(rs, "CHANGE_VECTOR$$")
                );
                assertEquals(0, new BigDecimal("9876543210987654321").compareTo(rs.getBigDecimal("XID$$")));
                assertFalse(rs.next());
            }
        } finally {
            DBUtils.closePool(DBUtils.resolveDuckLakeJdbcUrl(lake), null);
        }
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

    private boolean canConnectOracle() {
        try (Connection ignored = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void executeOracle(String sql, boolean ignoreError) throws Exception {
        try (Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
             Statement st = conn.createStatement()) {
            st.execute(sql);
        } catch (Exception e) {
            if (!ignoreError) {
                throw e;
            }
        }
    }

    private void dropOracleTable() {
        try {
            executeOracle("DROP TABLE " + ORACLE_SCHEMA + "." + TABLE + " PURGE", true);
        } catch (Exception ignored) {
            // ignore
        }
    }

    private void closeDuckLake() {
        try {
            DBUtils.closePool(DBUtils.resolveDuckLakeJdbcUrl(duckLakeDatasource()), null);
        } catch (Exception ignored) {
            // ignore
        }
    }

    private void deleteDuckLake() throws Exception {
        deleteRecursively(Path.of(DUCKLAKE_URL.substring("ducklake:".length())));
        deleteRecursively(Path.of(DUCKLAKE_URL.substring("ducklake:".length()) + ".wal"));
        deleteRecursively(Path.of(DUCKLAKE_DATA));
    }

    private byte[] readBlob(ResultSet rs, String column) throws Exception {
        java.sql.Blob blob = rs.getBlob(column);
        return blob.getBytes(1, (int) blob.length());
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
}
