package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * PostgreSQL → Oracle 全量迁移端到端验证。
 *
 * <p>覆盖真实建表、PostgreSQL 特有类型（BOOLEAN/BYTEA/TEXT/REAL/DOUBLE PRECISION）、
 * 中文与二进制大字段、日期时间、NULL 值以及重复执行，并校验 Oracle 目标表的实际列类型
 * 没有超过 Oracle 的硬性上限。</p>
 */
public class PostgresqlToOracleMigrationIntegrationTest {

    private static final String PG_URL = "jdbc:postgresql://127.0.0.1:5432/testdb";
    private static final String PG_USER = "admin";
    private static final String PG_PASSWORD = "123456";
    private static final String PG_DRIVER = "org.postgresql.Driver";
    private static final String PG_SCHEMA = "public";

    private static final String ORACLE_URL = "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1";
    private static final String ORACLE_USER = "datay";
    private static final String ORACLE_PASSWORD = "datay123";
    private static final String ORACLE_DRIVER = "oracle.jdbc.OracleDriver";
    private static final String ORACLE_SCHEMA = "DATAY";

    private static final String SOURCE_TABLE = "p2o_types_src";
    private static final String TARGET_TABLE = "p2o_types_tgt";

    private static final byte[] PAYLOAD = new byte[] { 0, 1, 2, 3, 127, -1, -128 };
    /** 100 个中文字符：UTF-8 下 300 字节，超过 PostgreSQL VARCHAR(100) 按字节计量时的 Oracle VARCHAR2(100)。 */
    private static final String LONG_NAME = "中".repeat(100);
    /** 6000 字符，用于验证 CLOB 写入不截断。 */
    private static final String LONG_CONTENT = "中A".repeat(3000);
    /** 5000 字节，用于验证 BLOB 写入不截断。 */
    private static final byte[] LARGE_PAYLOAD = largePayload();

    @BeforeEach
    public void checkDatabases() {
        assumeTrue(canConnect(PG_URL, PG_USER, PG_PASSWORD), "本地 PostgreSQL 不可用，跳过 PostgreSQL→Oracle 验证");
        assumeTrue(canConnect(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD), "本地 Oracle 不可用，跳过 PostgreSQL→Oracle 验证");
    }

    @AfterEach
    public void tearDown() {
        try {
            execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS " + PG_SCHEMA + "." + SOURCE_TABLE);
        } catch (Exception ignored) {}
        dropOracleTable(TARGET_TABLE);
        DBUtils.closePool(PG_URL, PG_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
    }

    @Test
    @Timeout(240000)
    public void migratesComplexTypesAndRepeatsWithoutRecreatingTable() throws Exception {
        prepareSourceTable();
        dropOracleTable(TARGET_TABLE);

        String job = job();
        runJob(job);

        verifyOracleColumnTypes();
        verifyOracleData();

        // 再次执行：目标表已存在（Oracle 实际为大写），不得重复建表，且 overwrite 后数据仍一致
        runJob(job);

        verifyOracleColumnTypes();
        verifyOracleData();
    }

    private void prepareSourceTable() throws SQLException {
        execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS " + PG_SCHEMA + "." + SOURCE_TABLE);
        execute(
            PG_URL,
            PG_USER,
            PG_PASSWORD,
            "CREATE TABLE " + PG_SCHEMA + "." + SOURCE_TABLE + " ("
                + "id BIGINT PRIMARY KEY, "
                + "name VARCHAR(100) NOT NULL, "
                + "amount NUMERIC(10,2), "
                + "big_num NUMERIC(38,0), "
                + "small_val SMALLINT, "
                + "int_val INTEGER, "
                + "flag BOOLEAN, "
                + "content TEXT, "
                + "note TEXT, "
                + "payload BYTEA, "
                + "created_at TIMESTAMP, "
                + "date_val DATE, "
                + "price DOUBLE PRECISION, "
                + "ratio REAL, "
                + "code CHAR(10)"
                + ")"
        );

        String insert = "INSERT INTO " + PG_SCHEMA + "." + SOURCE_TABLE
            + " (id, name, amount, big_num, small_val, int_val, flag, content, note, payload, created_at,"
            + " date_val, price, ratio, code) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (
            Connection conn = DriverManager.getConnection(PG_URL, PG_USER, PG_PASSWORD);
            PreparedStatement ps = conn.prepareStatement(insert)
        ) {
            ps.setLong(1, 1L);
            ps.setString(2, "张三-测试");
            ps.setBigDecimal(3, new BigDecimal("1234.56"));
            ps.setBigDecimal(4, new BigDecimal("12345678901234567890123456789012345678"));
            ps.setInt(5, 32767);
            ps.setInt(6, 2147483647);
            ps.setBoolean(7, true);
            ps.setString(8, "中文内容\n第二行");
            ps.setString(9, "备注");
            ps.setBytes(10, PAYLOAD);
            ps.setTimestamp(11, Timestamp.valueOf("2025-01-02 03:04:05"));
            ps.setDate(12, java.sql.Date.valueOf("2025-01-02"));
            ps.setDouble(13, 3.14159d);
            ps.setFloat(14, 0.5f);
            ps.setString(15, "ABC");
            ps.executeUpdate();

            ps.setLong(1, 2L);
            ps.setString(2, "null-row");
            for (int i = 3; i <= 15; i++) {
                ps.setNull(i, java.sql.Types.NULL);
            }
            ps.executeUpdate();

            ps.setLong(1, 3L);
            ps.setString(2, "empty-row");
            ps.setBigDecimal(3, BigDecimal.ZERO);
            ps.setBigDecimal(4, BigDecimal.ONE);
            ps.setInt(5, 0);
            ps.setInt(6, 0);
            ps.setBoolean(7, false);
            ps.setString(8, "");
            ps.setString(9, "");
            ps.setBytes(10, new byte[0]);
            ps.setTimestamp(11, Timestamp.valueOf("2025-12-31 23:59:59"));
            ps.setDate(12, java.sql.Date.valueOf("2025-12-31"));
            ps.setDouble(13, 0d);
            ps.setFloat(14, 0f);
            ps.setString(15, "");
            ps.executeUpdate();

            // 大字段与多字节字符：验证 CLOB/BLOB 的真实写入能力，以及 Oracle 字符列按字节计量的长度是否足够
            ps.setLong(1, 4L);
            ps.setString(2, LONG_NAME);
            ps.setBigDecimal(3, new BigDecimal("9.99"));
            ps.setBigDecimal(4, BigDecimal.TEN);
            ps.setInt(5, 1);
            ps.setInt(6, 1);
            ps.setBoolean(7, true);
            ps.setString(8, LONG_CONTENT);
            ps.setString(9, LONG_CONTENT);
            ps.setBytes(10, LARGE_PAYLOAD);
            ps.setTimestamp(11, Timestamp.valueOf("2026-01-01 00:00:00"));
            ps.setDate(12, java.sql.Date.valueOf("2026-01-01"));
            ps.setDouble(13, 1d);
            ps.setFloat(14, 1f);
            ps.setString(15, "LONG");
            ps.executeUpdate();
        }
    }

    private void verifyOracleColumnTypes() throws SQLException {
        Map<String, ColumnType> types = new LinkedHashMap<>();
        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            PreparedStatement ps = conn.prepareStatement(
                "SELECT COLUMN_NAME, DATA_TYPE, DATA_LENGTH, DATA_PRECISION, DATA_SCALE "
                    + "FROM ALL_TAB_COLUMNS WHERE OWNER = ? AND TABLE_NAME = ?"
            )
        ) {
            ps.setString(1, ORACLE_SCHEMA);
            ps.setString(2, TARGET_TABLE.toUpperCase(java.util.Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    types.put(
                        rs.getString("COLUMN_NAME"),
                        new ColumnType(
                            rs.getString("DATA_TYPE"),
                            rs.getInt("DATA_LENGTH"),
                            rs.getInt("DATA_PRECISION"),
                            rs.getInt("DATA_SCALE")
                        )
                    );
                }
            }
        }
        assertFalse(types.isEmpty(), "Oracle 目标表应已创建");

        assertEquals("NUMBER", types.get("ID").dataType);
        assertEquals("VARCHAR2", types.get("NAME").dataType);
        assertTrue(types.get("NAME").dataLength <= 4000, "VARCHAR2 长度不能超过 4000: " + types.get("NAME"));
        assertEquals("NUMBER", types.get("AMOUNT").dataType);
        assertEquals("NUMBER", types.get("BIG_NUM").dataType);
        assertEquals(38, types.get("BIG_NUM").precision, "NUMERIC(38) 精度应保留为 Oracle 上限 38");
        assertEquals("NUMBER", types.get("FLAG").dataType, "PostgreSQL BOOLEAN 应映射为 Oracle NUMBER(1)");
        assertEquals("CLOB", types.get("CONTENT").dataType, "PostgreSQL TEXT 应映射为 CLOB");
        assertEquals("CLOB", types.get("NOTE").dataType, "PostgreSQL TEXT 应映射为 CLOB");
        assertEquals("BLOB", types.get("PAYLOAD").dataType, "PostgreSQL BYTEA 应映射为 BLOB");
        assertTrue(types.get("CREATED_AT").dataType.startsWith("TIMESTAMP"), types.get("CREATED_AT").toString());
        assertEquals("DATE", types.get("DATE_VAL").dataType);
        // PostgreSQL 的 double precision/real 通过 JDBC 元数据返回 float8/float4，
        // 在 Oracle 侧统一落为二进制浮点类型 FLOAT（Oracle FLOAT 无精度时为双精度）。
        assertEquals("FLOAT", types.get("PRICE").dataType);
        assertEquals("FLOAT", types.get("RATIO").dataType);
        assertEquals("CHAR", types.get("CODE").dataType);

        // 任意字符列都不能超过 Oracle 标准模式 4000 字节上限
        for (Map.Entry<String, ColumnType> entry : types.entrySet()) {
            ColumnType type = entry.getValue();
            if ("VARCHAR2".equals(type.dataType) || "NVARCHAR2".equals(type.dataType) || "CHAR".equals(type.dataType)) {
                assertTrue(type.dataLength <= 4000, entry.getKey() + " 长度非法: " + type);
            }
            if ("NUMBER".equals(type.dataType) && type.precision > 0) {
                assertTrue(type.precision <= 38, entry.getKey() + " 精度非法: " + type);
            }
        }
    }

    private void verifyOracleData() throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT id, name, amount, big_num, small_val, int_val, flag, content, note, payload, "
                    + "created_at, date_val, price, ratio, code FROM " + ORACLE_SCHEMA + "." + TARGET_TABLE
                    + " ORDER BY id"
            )
        ) {
            assertTrue(rs.next(), "Oracle 目标表应有第一行数据");
            assertEquals(1L, rs.getLong("ID"));
            assertEquals("张三-测试", rs.getString("NAME"));
            assertEquals(0, new BigDecimal("1234.56").compareTo(rs.getBigDecimal("AMOUNT")));
            assertEquals(
                0,
                new BigDecimal("12345678901234567890123456789012345678").compareTo(rs.getBigDecimal("BIG_NUM"))
            );
            assertEquals(32767, rs.getInt("SMALL_VAL"));
            assertEquals(2147483647, rs.getInt("INT_VAL"));
            assertEquals(1, rs.getInt("FLAG"));
            assertEquals("中文内容\n第二行", rs.getString("CONTENT"));
            assertEquals("备注", rs.getString("NOTE"));
            assertArrayEquals(PAYLOAD, rs.getBytes("PAYLOAD"));
            assertEquals(Timestamp.valueOf("2025-01-02 03:04:05"), rs.getTimestamp("CREATED_AT"));
            assertEquals(Timestamp.valueOf("2025-01-02 00:00:00"), rs.getTimestamp("DATE_VAL"));
            assertEquals(3.14159d, rs.getDouble("PRICE"), 0.0000001d);
            assertEquals(0.5d, rs.getDouble("RATIO"), 0.0000001d);
            assertEquals("ABC", rs.getString("CODE").trim());

            assertTrue(rs.next(), "Oracle 目标表应有第二行数据");
            assertEquals(2L, rs.getLong("ID"));
            assertEquals("null-row", rs.getString("NAME"));
            assertNull(rs.getBigDecimal("AMOUNT"));
            assertNull(rs.getBigDecimal("BIG_NUM"));
            assertNull(rs.getString("CONTENT"));
            assertNull(rs.getString("NOTE"));
            assertNull(rs.getBytes("PAYLOAD"));
            assertNull(rs.getTimestamp("CREATED_AT"));
            assertNull(rs.getTimestamp("DATE_VAL"));

            assertTrue(rs.next(), "Oracle 目标表应有第三行数据");
            assertEquals(3L, rs.getLong("ID"));
            assertEquals("empty-row", rs.getString("NAME"));
            assertEquals(0, BigDecimal.ZERO.compareTo(rs.getBigDecimal("AMOUNT")));
            assertEquals(0, BigDecimal.ONE.compareTo(rs.getBigDecimal("BIG_NUM")));
            assertEquals(0, rs.getInt("FLAG"), "PostgreSQL false 应写成 Oracle 0");
            // Oracle 将空字符串视为 NULL
            assertNull(rs.getString("CONTENT"));
            // 空二进制写入 Oracle BLOB 后按 NULL 返回
            assertNull(rs.getBytes("PAYLOAD"));
            assertEquals(Timestamp.valueOf("2025-12-31 23:59:59"), rs.getTimestamp("CREATED_AT"));
            assertEquals(Timestamp.valueOf("2025-12-31 00:00:00"), rs.getTimestamp("DATE_VAL"));

            assertTrue(rs.next(), "Oracle 目标表应有第四行数据");
            assertEquals(4L, rs.getLong("ID"));
            assertEquals(LONG_NAME, rs.getString("NAME"));
            assertEquals(LONG_CONTENT, rs.getString("CONTENT"));
            assertEquals(LONG_CONTENT, rs.getString("NOTE"));
            assertArrayEquals(LARGE_PAYLOAD, rs.getBytes("PAYLOAD"));
            assertEquals("LONG", rs.getString("CODE").trim());

            assertFalse(rs.next(), "Oracle 目标表应只有四行数据");
        }
    }

    private static byte[] largePayload() {
        byte[] bytes = new byte[5000];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i % 251);
        }
        return bytes;
    }

    private String job() {
        return """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "type": "postgresql",
                    "url": "%s",
                    "driver": "%s",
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
                    "type": "oracle",
                    "url": "%s",
                    "driver": "%s",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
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
            PG_URL,
            PG_DRIVER,
            PG_USER,
            PG_PASSWORD,
            PG_SCHEMA,
            PG_SCHEMA,
            SOURCE_TABLE,
            ORACLE_URL,
            ORACLE_DRIVER,
            ORACLE_USER,
            ORACLE_PASSWORD,
            ORACLE_SCHEMA,
            ORACLE_SCHEMA,
            TARGET_TABLE
        );
    }

    private void runJob(String job) throws Exception {
        new ETLFlowTask().runJob(job);
    }

    private boolean canConnect(String url, String user, String password) {
        try (Connection ignored = DriverManager.getConnection(url, user, password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void execute(String url, String user, String password, String sql) throws SQLException {
        try (Connection conn = DriverManager.getConnection(url, user, password); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private void dropOracleTable(String table) {
        try {
            execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, "DROP TABLE " + ORACLE_SCHEMA + "." + table);
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }

    private static final class ColumnType {

        private final String dataType;
        private final int dataLength;
        private final int precision;
        private final int scale;

        private ColumnType(String dataType, int dataLength, int precision, int scale) {
            this.dataType = dataType;
            this.dataLength = dataLength;
            this.precision = precision;
            this.scale = scale;
        }

        @Override
        public String toString() {
            return dataType + "(length=" + dataLength + ", precision=" + precision + ", scale=" + scale + ")";
        }
    }
}