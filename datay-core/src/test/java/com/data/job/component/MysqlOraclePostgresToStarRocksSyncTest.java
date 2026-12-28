package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * MySQL / Oracle / PostgreSQL → StarRocks 自动建表与全量/覆盖同步端到端验证。
 */
public class MysqlOraclePostgresToStarRocksSyncTest {

    private static final String ORACLE_URL = "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1";
    private static final String ORACLE_USER = "datay";
    private static final String ORACLE_PASSWORD = "datay123";
    private static final String ORACLE_DRIVER = "oracle.jdbc.OracleDriver";
    private static final String ORACLE_SCHEMA = "DATAY";

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "";
    private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final String MYSQL_SCHEMA = "test";

    private static final String PG_URL = "jdbc:postgresql://127.0.0.1:5432/testdb";
    private static final String PG_USER = "admin";
    private static final String PG_PASSWORD = "123456";
    private static final String PG_DRIVER = "org.postgresql.Driver";
    private static final String PG_SCHEMA = "public";

    private static final String SR_DB = "datay_sr_it";
    private static final String SR_HOST = System.getProperty("datay.test.starrocks.host", "127.0.0.1");
    private static final int SR_PORT = Integer.parseInt(System.getProperty("datay.test.starrocks.port", "9030"));
    private static final String SR_USER = System.getProperty("datay.test.starrocks.user", "root");
    private static final String SR_PASSWORD = System.getProperty("datay.test.starrocks.password", "");
    private static final String SR_JDBC_OPTS =
        "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8"
            + "&connectTimeout=10000&socketTimeout=120000";
    private static final String SR_ADMIN_URL = "jdbc:mysql://" + SR_HOST + ":" + SR_PORT + "/" + SR_JDBC_OPTS;
    private static final String SR_URL = "jdbc:mysql://" + SR_HOST + ":" + SR_PORT + "/" + SR_DB + SR_JDBC_OPTS;
    private static final String SR_DRIVER = "com.mysql.cj.jdbc.Driver";

    static Stream<Arguments> sources() {
        return Stream.of(
            Arguments.of(Db.MYSQL),
            Arguments.of(Db.ORACLE),
            Arguments.of(Db.POSTGRESQL)
        );
    }

    @AfterEach
    public void closePools() {
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        DBUtils.closePool(PG_URL, PG_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
        DBUtils.closePool(SR_ADMIN_URL, SR_USER);
        DBUtils.closePool(SR_URL, SR_USER);
    }

    @ParameterizedTest(name = "{0} -> starrocks (auto create + overwrite)")
    @MethodSource("sources")
    @Timeout(300000)
    public void autoCreateAndOverwriteSync(Db sourceDb) throws Exception {
        assumeTrue(canConnect(sourceDb), sourceDb + " 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();

        String code = sourceDb.shortCode;
        String sourceTable = tableName("sr_it_" + code + "_src", sourceDb);
        String targetTable = "sr_it_" + code + "_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);

        try {
            execute(sourceDb, sourceDb.url,
                "CREATE TABLE " + qualified(sourceDb, sourceTable) + " ("
                    + quote(sourceDb, "remark") + " " + textType(sourceDb, 200) + ", "
                    + quote(sourceDb, "id") + " " + idType(sourceDb) + " NOT NULL PRIMARY KEY, "
                    + quote(sourceDb, "user_name") + " " + textType(sourceDb, 100) + " NOT NULL, "
                    + quote(sourceDb, "amount") + " " + decimalType(sourceDb, 18, 4) + " NOT NULL, "
                    + quote(sourceDb, "qty") + " " + intType(sourceDb) + ", "
                    + quote(sourceDb, "created_at") + " " + timestampType(sourceDb) + ", "
                    + quote(sourceDb, "payload") + " " + clobType(sourceDb) + ")"
            );
            execute(sourceDb, sourceDb.url,
                "INSERT INTO " + qualified(sourceDb, sourceTable) + " VALUES ("
                    + "'first', 1, 'Alice', 12.5000, 10, " + timestampLiteral(sourceDb, "2026-01-02 03:04:05") + ", 'hello')");
            execute(sourceDb, sourceDb.url,
                "INSERT INTO " + qualified(sourceDb, sourceTable) + " VALUES ("
                    + "NULL, 2, '中文用户', -7.2500, NULL, " + timestampLiteral(sourceDb, "2026-02-03 04:05:06") + ", '中文大字段')");
            execute(sourceDb, sourceDb.url,
                "INSERT INTO " + qualified(sourceDb, sourceTable) + " VALUES ("
                    + "'quote''\"', 3, 'O''Brien', 0.0000, 0, NULL, NULL)");

            runJob(job(sourceDb, sourceTable, targetTable, "overwrite"));

            assertSynced(sourceTable, targetTable);

            // 覆盖模式：源端更新/删除/新增后重跑，目标端应完全镜像源端
            execute(sourceDb, sourceDb.url,
                "UPDATE " + qualified(sourceDb, sourceTable)
                    + " SET " + quote(sourceDb, "user_name") + " = 'Alice-Updated', "
                    + quote(sourceDb, "amount") + " = 99.9900 WHERE " + quote(sourceDb, "id") + " = 1");
            execute(sourceDb, sourceDb.url,
                "DELETE FROM " + qualified(sourceDb, sourceTable) + " WHERE " + quote(sourceDb, "id") + " = 2");
            execute(sourceDb, sourceDb.url,
                "INSERT INTO " + qualified(sourceDb, sourceTable) + " VALUES ("
                    + "'new', 4, '新用户', 12345.6789, 7, " + timestampLiteral(sourceDb, "2026-03-04 05:06:07") + ", 'new')");

            runJob(job(sourceDb, sourceTable, targetTable, "overwrite"));

            try (
                Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
                Statement st = conn.createStatement()
            ) {
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + SR_DB + "." + targetTable)) {
                    assertTrue(rs.next());
                    assertEquals(3L, rs.getLong(1), "覆盖同步后目标行数应等于源表当前行数");
                }
                try (
                    ResultSet rs = st.executeQuery(
                        "SELECT id, user_name, amount, qty, remark, payload FROM " + SR_DB + "." + targetTable
                            + " ORDER BY id"
                    )
                ) {
                    assertTrue(rs.next());
                    assertEquals(1L, rs.getLong("id"));
                    assertEquals("Alice-Updated", rs.getString("user_name"));
                    assertEquals(0, new BigDecimal("99.9900").compareTo(rs.getBigDecimal("amount")));
                    assertEquals(10, rs.getInt("qty"));
                    assertEquals("first", rs.getString("remark"));
                    assertEquals("hello", rs.getString("payload"));

                    assertTrue(rs.next());
                    assertEquals(3L, rs.getLong("id"));
                    assertEquals("O'Brien", rs.getString("user_name"));
                    assertEquals(0, BigDecimal.ZERO.compareTo(rs.getBigDecimal("amount")));
                    assertEquals(0, rs.getInt("qty"));
                    assertEquals("quote'\"", rs.getString("remark"));
                    assertNull(rs.getString("payload"));

                    assertTrue(rs.next());
                    assertEquals(4L, rs.getLong("id"));
                    assertEquals("新用户", rs.getString("user_name"));
                    assertEquals(0, new BigDecimal("12345.6789").compareTo(rs.getBigDecimal("amount")));
                    assertEquals(7, rs.getInt("qty"));
                    assertEquals("new", rs.getString("remark"));
                    assertEquals("new", rs.getString("payload"));
                    assertFalse(rs.next());
                }

                // 校验真实生成的 StarRocks DDL
                try (ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + SR_DB + "." + targetTable)) {
                    assertTrue(rs.next());
                    String ddl = rs.getString(2);
                    assertTrue(ddl.toUpperCase(Locale.ROOT).contains("PRIMARY KEY"), "DDL 应包含 PRIMARY KEY: " + ddl);
                    assertTrue(ddl.contains("replication_num"), "DDL 应包含默认副本数: " + ddl);
                    assertFalse(ddl.toUpperCase(Locale.ROOT).contains("COLLATE"), "DDL 不应包含 COLLATE: " + ddl);
                    assertFalse(ddl.toUpperCase(Locale.ROOT).contains("CHARACTER SET"), "DDL 不应包含 CHARACTER SET: " + ddl);
                    assertTrue(ddl.contains("DISTRIBUTED BY"), "DDL 应包含分桶子句: " + ddl);
                }
            }
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        }
    }

    @ParameterizedTest(name = "{0} -> starrocks (字符长度放大 + 大文本)")
    @MethodSource("sources")
    @Timeout(300000)
    public void characterLengthAndLargeTextSync(Db sourceDb) throws Exception {
        assumeTrue(canConnect(sourceDb), sourceDb + " 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        String sourceTable = tableName("sr_it_" + sourceDb.shortCode + "_chr_src", sourceDb);
        String targetTable = "sr_it_" + sourceDb.shortCode + "_chr_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        String multiByte = "中".repeat(80); // 80 字符 / UTF-8 240 字节
        String largeText = "大文本".repeat(10000); // 30000 字符 / UTF-8 90000 字节 > STRING 的 65533
        try {
            String ddl = switch (sourceDb) {
                case MYSQL -> "CREATE TABLE test." + sourceTable
                    + " (id BIGINT NOT NULL PRIMARY KEY, v VARCHAR(100), txt LONGTEXT)";
                case ORACLE -> "CREATE TABLE DATAY." + sourceTable
                    + " (ID NUMBER(19) NOT NULL PRIMARY KEY, V VARCHAR2(100 CHAR), TXT CLOB)";
                default -> "CREATE TABLE public." + sourceTable
                    + " (id BIGINT NOT NULL PRIMARY KEY, v VARCHAR(100), txt TEXT)";
            };
            execute(sourceDb, sourceDb.url, ddl);
            try (
                Connection conn = DriverManager.getConnection(sourceDb.url, sourceDb.username, sourceDb.password);
                java.sql.PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO " + qualified(sourceDb, sourceTable) + " VALUES (?, ?, ?)"
                )
            ) {
                ps.setLong(1, 1L);
                ps.setString(2, multiByte);
                if (sourceDb == Db.ORACLE) {
                    ps.setCharacterStream(3, new java.io.StringReader(largeText), largeText.length());
                } else {
                    ps.setString(3, largeText);
                }
                ps.executeUpdate();
            }

            runJob(job(sourceDb, sourceTable, targetTable, "overwrite"));

            try (
                Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
                Statement st = conn.createStatement()
            ) {
                try (ResultSet rs = st.executeQuery("SELECT v, txt FROM " + SR_DB + "." + targetTable + " WHERE id = 1")) {
                    assertTrue(rs.next());
                    assertEquals(multiByte, rs.getString("v"), "多字节字符列内容不一致");
                    assertEquals(largeText, rs.getString("txt"), "大文本内容不一致");
                }
                try (ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + SR_DB + "." + targetTable)) {
                    assertTrue(rs.next());
                    String targetDdl = rs.getString(2).toLowerCase(Locale.ROOT);
                    assertTrue(targetDdl.contains("`v` varchar(400)"), "字符长度应按 4 倍放大: " + targetDdl);
                    assertTrue(targetDdl.contains("`txt` varchar(1048576)"), "大文本应使用 1MB VARCHAR: " + targetDdl);
                }
            }
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void mysqlRichTypesToStarRocks() throws Exception {
        assumeTrue(canConnect(Db.MYSQL), "MySQL 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        String sourceTable = "sr_it_m_types_src";
        String targetTable = "sr_it_m_types_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(Db.MYSQL, MYSQL_URL, MYSQL_SCHEMA, sourceTable);
        try {
            execute(Db.MYSQL, MYSQL_URL, """
                CREATE TABLE test.%s (
                  id BIGINT NOT NULL PRIMARY KEY,
                  c_tiny TINYINT,
                  c_small SMALLINT,
                  c_medium MEDIUMINT,
                  c_int INT,
                  c_big BIGINT,
                  c_utiny TINYINT UNSIGNED,
                  c_usmall SMALLINT UNSIGNED,
                  c_umedium MEDIUMINT UNSIGNED,
                  c_uint INT UNSIGNED,
                  c_ubig BIGINT UNSIGNED,
                  c_decimal DECIMAL(20,6),
                  c_float FLOAT,
                  c_double DOUBLE,
                  c_char CHAR(10),
                  c_varchar VARCHAR(100),
                  c_text TEXT,
                  c_date DATE,
                  c_datetime DATETIME(3),
                  c_timestamp TIMESTAMP(3) NULL,
                  c_time TIME,
                  c_year YEAR,
                  c_bool BOOLEAN,
                  c_json JSON,
                  c_enum ENUM('x','y')
                )
                """.formatted(sourceTable));
            execute(Db.MYSQL, MYSQL_URL, """
                INSERT INTO test.%s VALUES (
                  1, -128, -32768, -8388608, -2147483648, -9223372036854775808,
                  255, 65535, 16777215, 4294967295, 18446744073709551615,
                  12345678901234.567890, 1.25, 2.5,
                  'abc', '中文abcd', '大文本中文',
                  '2026-01-02', '2026-01-02 03:04:05.123', '2026-01-02 03:04:06.456',
                  '12:34:56', 2026, TRUE, '{"a": 1, "b": "中文"}', 'x'
                )
                """.formatted(sourceTable));
            execute(Db.MYSQL, MYSQL_URL, "INSERT INTO test." + sourceTable + " (id) VALUES (2)");

            runJob(job(Db.MYSQL, sourceTable, targetTable, "overwrite"));

            try (
                Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM " + SR_DB + "." + targetTable + " ORDER BY id")
            ) {
                assertTrue(rs.next());
                assertEquals(1L, rs.getLong("id"));
                assertEquals(-128, rs.getInt("c_tiny"));
                assertEquals(-32768, rs.getInt("c_small"));
                assertEquals(-8388608, rs.getInt("c_medium"));
                assertEquals(-2147483648, rs.getInt("c_int"));
                assertEquals(-9223372036854775808L, rs.getLong("c_big"));
                assertEquals(255, rs.getInt("c_utiny"));
                assertEquals(65535, rs.getInt("c_usmall"));
                assertEquals(16777215, rs.getInt("c_umedium"));
                assertEquals(4294967295L, rs.getLong("c_uint"));
                assertEquals(new java.math.BigInteger("18446744073709551615"), rs.getBigDecimal("c_ubig").toBigInteger());
                assertEquals(0, new BigDecimal("12345678901234.567890").compareTo(rs.getBigDecimal("c_decimal")));
                assertEquals(1.25f, rs.getFloat("c_float"), 0.0001f);
                assertEquals(2.5d, rs.getDouble("c_double"), 0.000001d);
                assertEquals("abc", rs.getString("c_char").trim());
                assertEquals("中文abcd", rs.getString("c_varchar"));
                assertEquals("大文本中文", rs.getString("c_text"));
                assertEquals("2026-01-02", rs.getDate("c_date").toString());
                assertTrue(rs.getTimestamp("c_datetime").toString().startsWith("2026-01-02 03:04:05"));
                assertTrue(rs.getTimestamp("c_timestamp").toString().startsWith("2026-01-02 03:04:06"));
                assertEquals("12:34:56", rs.getString("c_time"));
                assertEquals(2026, rs.getInt("c_year"));
                assertEquals(1, rs.getInt("c_bool"));
                String json = rs.getString("c_json");
                assertTrue(json.contains("\"a\"") && json.contains("中文"), "JSON 内容异常: " + json);
                assertEquals("x", rs.getString("c_enum"));

                assertTrue(rs.next());
                assertEquals(2L, rs.getLong("id"));
                for (String col : new String[] {
                    "c_tiny", "c_small", "c_medium", "c_int", "c_big", "c_utiny", "c_usmall",
                    "c_umedium", "c_uint", "c_ubig", "c_decimal", "c_float", "c_double", "c_char",
                    "c_varchar", "c_text", "c_date", "c_datetime", "c_timestamp", "c_time",
                    "c_year", "c_bool", "c_json", "c_enum"
                }) {
                    assertNull(rs.getObject(col), "列 " + col + " 的 NULL 未保留");
                }
                assertFalse(rs.next());
            }
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(Db.MYSQL, MYSQL_URL, MYSQL_SCHEMA, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void postgresRichTypesToStarRocks() throws Exception {
        assumeTrue(canConnect(Db.POSTGRESQL), "PostgreSQL 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        String sourceTable = "sr_it_p_types_src";
        String targetTable = "sr_it_p_types_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(Db.POSTGRESQL, PG_URL, PG_SCHEMA, sourceTable);
        try {
            execute(Db.POSTGRESQL, PG_URL, """
                CREATE TABLE public.%s (
                  id BIGINT NOT NULL PRIMARY KEY,
                  c_small SMALLINT,
                  c_int INTEGER,
                  c_big BIGINT,
                  c_num NUMERIC(20,6),
                  c_num_unbounded NUMERIC,
                  c_real REAL,
                  c_double DOUBLE PRECISION,
                  c_bool BOOLEAN,
                  c_char CHAR(10),
                  c_varchar VARCHAR(100),
                  c_text TEXT,
                  c_uuid UUID,
                  c_json JSON,
                  c_jsonb JSONB,
                  c_date DATE,
                  c_time TIME,
                  c_timestamp TIMESTAMP(6),
                  c_timestamptz TIMESTAMPTZ
                )
                """.formatted(sourceTable));
            execute(Db.POSTGRESQL, PG_URL, """
                INSERT INTO public.%s VALUES (
                  1, 1234, 123456, 1234567890, 12345678901234.567890, 123.45,
                  1.5, 2.5, TRUE, 'abc', '中文abcd', '大文本中文',
                  '123e4567-e89b-12d3-a456-426614174000',
                  '{"a": 1}'::json, '{"b": "中文"}'::jsonb,
                  DATE '2026-01-02', TIME '12:34:56',
                  TIMESTAMP '2026-01-02 03:04:05.123456',
                  TIMESTAMP WITH TIME ZONE '2026-01-02 03:04:06.789012+08'
                )
                """.formatted(sourceTable));
            execute(Db.POSTGRESQL, PG_URL, "INSERT INTO public." + sourceTable + " (id) VALUES (2)");

            runJob(job(Db.POSTGRESQL, sourceTable, targetTable, "overwrite"));

            try (
                Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM " + SR_DB + "." + targetTable + " ORDER BY id")
            ) {
                assertTrue(rs.next());
                assertEquals(1L, rs.getLong("id"));
                assertEquals(1234, rs.getInt("c_small"));
                assertEquals(123456, rs.getInt("c_int"));
                assertEquals(1234567890L, rs.getLong("c_big"));
                assertEquals(0, new BigDecimal("12345678901234.567890").compareTo(rs.getBigDecimal("c_num")));
                assertTrue(rs.getBigDecimal("c_num_unbounded") != null);
                assertEquals(0, new BigDecimal("123.45").compareTo(rs.getBigDecimal("c_num_unbounded")));
                assertEquals(1.5f, rs.getFloat("c_real"), 0.0001f);
                assertEquals(2.5d, rs.getDouble("c_double"), 0.000001d);
                assertEquals(1, rs.getInt("c_bool"));
                assertEquals("abc", rs.getString("c_char").trim());
                assertEquals("中文abcd", rs.getString("c_varchar"));
                assertEquals("大文本中文", rs.getString("c_text"));
                assertEquals("123e4567-e89b-12d3-a456-426614174000", rs.getString("c_uuid"));
                String json = rs.getString("c_json");
                String jsonb = rs.getString("c_jsonb");
                assertTrue(json.contains("\"a\"") && json.contains("1"), "JSON 内容异常: " + json);
                assertTrue(jsonb.contains("\"b\"") && jsonb.contains("中文"), "JSONB 内容异常: " + jsonb);
                assertEquals("2026-01-02", rs.getDate("c_date").toString());
                assertEquals("12:34:56", rs.getString("c_time"));
                assertTrue(rs.getTimestamp("c_timestamp").toString().startsWith("2026-01-02 03:04:05"));
                assertTrue(rs.getTimestamp("c_timestamptz").toString().startsWith("2026-01-02 03:04:06"));

                assertTrue(rs.next());
                assertEquals(2L, rs.getLong("id"));
                for (String col : new String[] {
                    "c_small", "c_int", "c_big", "c_num", "c_num_unbounded", "c_real", "c_double",
                    "c_bool", "c_char", "c_varchar", "c_text", "c_uuid", "c_json", "c_jsonb",
                    "c_date", "c_time", "c_timestamp", "c_timestamptz"
                }) {
                    assertNull(rs.getObject(col), "列 " + col + " 的 NULL 未保留");
                }
                assertFalse(rs.next());
            }
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(Db.POSTGRESQL, PG_URL, PG_SCHEMA, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void oracleRichTypesToStarRocks() throws Exception {
        assumeTrue(canConnect(Db.ORACLE), "Oracle 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        String sourceTable = "SR_IT_O_TYPES_SRC";
        String targetTable = "sr_it_o_types_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(Db.ORACLE, ORACLE_URL, ORACLE_SCHEMA, sourceTable);
        try {
            execute(Db.ORACLE, ORACLE_URL, """
                CREATE TABLE DATAY.%s (
                  ID NUMBER(19) NOT NULL PRIMARY KEY,
                  C_INT NUMBER(10),
                  C_BIGINT NUMBER(19),
                  C_DEC NUMBER(20,6),
                  C_NUM_UNBOUNDED NUMBER,
                  C_FLOAT FLOAT(126),
                  C_BFLOAT BINARY_FLOAT,
                  C_BDOUBLE BINARY_DOUBLE,
                  C_VARCHAR VARCHAR2(100 CHAR),
                  C_NVARCHAR NVARCHAR2(100),
                  C_CHAR CHAR(10),
                  C_NCHAR NCHAR(10),
                  C_CLOB CLOB,
                  C_DATE DATE,
                  C_TIMESTAMP TIMESTAMP(6),
                  C_TSTZ TIMESTAMP(6) WITH TIME ZONE
                )
                """.formatted(sourceTable));
            execute(Db.ORACLE, ORACLE_URL, """
                INSERT INTO DATAY.%s VALUES (
                  1, 12345, 1234567890, 12345678901234.567890, 123.45,
                  1.5, 2.25, 3.5,
                  '中文abcd', N'中文nv', 'abc', N'xyz', 'clob中文',
                  DATE '2026-01-02',
                  TIMESTAMP '2026-01-02 03:04:05.123456',
                  TIMESTAMP '2026-01-02 03:04:06.789012 +08:00'
                )
                """.formatted(sourceTable));
            execute(Db.ORACLE, ORACLE_URL, "INSERT INTO DATAY." + sourceTable + " (ID) VALUES (2)");

            runJob(job(Db.ORACLE, sourceTable, targetTable, "overwrite"));

            try (
                Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM " + SR_DB + "." + targetTable + " ORDER BY id")
            ) {
                assertTrue(rs.next());
                assertEquals(1L, rs.getLong("id"));
                assertEquals(12345, rs.getInt("c_int"));
                assertEquals(1234567890L, rs.getLong("c_bigint"));
                assertEquals(0, new BigDecimal("12345678901234.567890").compareTo(rs.getBigDecimal("c_dec")));
                assertTrue(rs.getBigDecimal("c_num_unbounded") != null, "无精度 NUMBER 应有值");
                assertEquals(0, new BigDecimal("123.45").compareTo(rs.getBigDecimal("c_num_unbounded")));
                assertEquals(1.5f, rs.getFloat("c_float"), 0.0001f);
                assertEquals(2.25f, rs.getFloat("c_bfloat"), 0.0001f);
                assertEquals(3.5d, rs.getDouble("c_bdouble"), 0.000001d);
                assertEquals("中文abcd", rs.getString("c_varchar"));
                assertEquals("中文nv", rs.getString("c_nvarchar"));
                assertEquals("abc", rs.getString("c_char").trim());
                assertEquals("xyz", rs.getString("c_nchar").trim());
                assertEquals("clob中文", rs.getString("c_clob"));
                assertEquals("2026-01-02", rs.getDate("c_date").toString());
                assertTrue(rs.getTimestamp("c_timestamp").toString().startsWith("2026-01-02 03:04:05"));
                assertTrue(rs.getTimestamp("c_tstz").toString().startsWith("2026-01-02 03:04:06"));

                assertTrue(rs.next());
                assertEquals(2L, rs.getLong("id"));
                for (String col : new String[] {
                    "c_int", "c_bigint", "c_dec", "c_num_unbounded", "c_float", "c_bfloat",
                    "c_bdouble", "c_varchar", "c_nvarchar", "c_char", "c_nchar", "c_clob",
                    "c_date", "c_timestamp", "c_tstz"
                }) {
                    assertNull(rs.getObject(col), "列 " + col + " 的 NULL 未保留");
                }
                assertFalse(rs.next());
            }
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(Db.ORACLE, ORACLE_URL, ORACLE_SCHEMA, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void mysqlBinaryTypesToStarRocks() throws Exception {
        assumeTrue(canConnect(Db.MYSQL), "MySQL 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        String sourceTable = "sr_it_m_bin_src";
        String targetTable = "sr_it_m_bin_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(Db.MYSQL, MYSQL_URL, MYSQL_SCHEMA, sourceTable);
        byte[] raw = new byte[] { 0, -1, 65, 66 };
        byte[] varbin = new byte[] { 0, -1, 16, -2, 127, -128 };
        byte[] blob = new byte[5000];
        for (int i = 0; i < blob.length; i++) {
            blob[i] = (byte) ((i * 31 + 7) & 0xFF);
        }
        try {
            execute(Db.MYSQL, MYSQL_URL, """
                CREATE TABLE test.%s (
                  id BIGINT NOT NULL PRIMARY KEY,
                  c_bin BINARY(4),
                  c_varbin VARBINARY(16),
                  c_blob BLOB,
                  c_longblob LONGBLOB
                )
                """.formatted(sourceTable));
            try (
                Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
                java.sql.PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO test." + sourceTable + " VALUES (?, ?, ?, ?, ?)"
                )
            ) {
                ps.setLong(1, 1L);
                ps.setBytes(2, raw);
                ps.setBytes(3, varbin);
                ps.setBytes(4, blob);
                ps.setBytes(5, blob);
                ps.executeUpdate();
                ps.setLong(1, 2L);
                ps.setNull(2, java.sql.Types.BINARY);
                ps.setNull(3, java.sql.Types.VARBINARY);
                ps.setNull(4, java.sql.Types.BLOB);
                ps.setNull(5, java.sql.Types.LONGVARBINARY);
                ps.executeUpdate();
            }

            runJob(job(Db.MYSQL, sourceTable, targetTable, "overwrite"));

            verifyBinaryTarget(targetTable, raw, varbin, blob);
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(Db.MYSQL, MYSQL_URL, MYSQL_SCHEMA, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void postgresBinaryTypesToStarRocks() throws Exception {
        assumeTrue(canConnect(Db.POSTGRESQL), "PostgreSQL 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        String sourceTable = "sr_it_p_bin_src";
        String targetTable = "sr_it_p_bin_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(Db.POSTGRESQL, PG_URL, PG_SCHEMA, sourceTable);
        byte[] raw = new byte[] { 0, -1, 65, 66 };
        byte[] varbin = new byte[] { 0, -1, 16, -2, 127, -128 };
        byte[] blob = new byte[5000];
        for (int i = 0; i < blob.length; i++) {
            blob[i] = (byte) ((i * 31 + 7) & 0xFF);
        }
        try {
            execute(Db.POSTGRESQL, PG_URL, """
                CREATE TABLE public.%s (
                  id BIGINT NOT NULL PRIMARY KEY,
                  c_bin BYTEA,
                  c_varbin BYTEA,
                  c_blob BYTEA,
                  c_longblob BYTEA
                )
                """.formatted(sourceTable));
            try (
                Connection conn = DriverManager.getConnection(PG_URL, PG_USER, PG_PASSWORD);
                java.sql.PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO public." + sourceTable + " VALUES (?, ?, ?, ?, ?)"
                )
            ) {
                ps.setLong(1, 1L);
                ps.setBytes(2, raw);
                ps.setBytes(3, varbin);
                ps.setBytes(4, blob);
                ps.setBytes(5, blob);
                ps.executeUpdate();
                ps.setLong(1, 2L);
                ps.setNull(2, java.sql.Types.BINARY);
                ps.setNull(3, java.sql.Types.VARBINARY);
                ps.setNull(4, java.sql.Types.VARBINARY);
                ps.setNull(5, java.sql.Types.VARBINARY);
                ps.executeUpdate();
            }

            runJob(job(Db.POSTGRESQL, sourceTable, targetTable, "overwrite"));

            verifyBinaryTarget(targetTable, raw, varbin, blob);
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(Db.POSTGRESQL, PG_URL, PG_SCHEMA, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void oracleBinaryTypesToStarRocks() throws Exception {
        assumeTrue(canConnect(Db.ORACLE), "Oracle 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        String sourceTable = "SR_IT_O_BIN_SRC";
        String targetTable = "sr_it_o_bin_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(Db.ORACLE, ORACLE_URL, ORACLE_SCHEMA, sourceTable);
        byte[] raw = new byte[] { 0, -1, 65, 66 };
        byte[] varbin = new byte[] { 0, -1, 16, -2, 127, -128 };
        byte[] blob = new byte[5000];
        for (int i = 0; i < blob.length; i++) {
            blob[i] = (byte) ((i * 31 + 7) & 0xFF);
        }
        try {
            execute(Db.ORACLE, ORACLE_URL, """
                CREATE TABLE DATAY.%s (
                  ID NUMBER(19) NOT NULL PRIMARY KEY,
                  C_BIN RAW(16),
                  C_VARBIN BLOB,
                  C_BLOB BLOB,
                  C_LONGBLOB BLOB
                )
                """.formatted(sourceTable));
            try (
                Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
                java.sql.PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO DATAY." + sourceTable + " VALUES (?, ?, ?, ?, ?)"
                )
            ) {
                ps.setLong(1, 1L);
                ps.setBytes(2, raw);
                ps.setBytes(3, varbin);
                ps.setBytes(4, blob);
                ps.setBytes(5, blob);
                ps.executeUpdate();
                ps.setLong(1, 2L);
                ps.setNull(2, java.sql.Types.BINARY);
                ps.setNull(3, java.sql.Types.BLOB);
                ps.setNull(4, java.sql.Types.BLOB);
                ps.setNull(5, java.sql.Types.BLOB);
                ps.executeUpdate();
            }

            runJob(job(Db.ORACLE, sourceTable, targetTable, "overwrite"));

            verifyBinaryTarget(targetTable, raw, varbin, blob);
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(Db.ORACLE, ORACLE_URL, ORACLE_SCHEMA, sourceTable);
        }
    }

    @ParameterizedTest(name = "{0} -> starrocks (复合主键 + update 更新)")
    @MethodSource("sources")
    @Timeout(300000)
    public void compositePrimaryKeyAndUpdateMode(Db sourceDb) throws Exception {
        assumeTrue(canConnect(sourceDb), sourceDb + " 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        String sourceTable = tableName("sr_it_" + sourceDb.shortCode + "_pk_src", sourceDb);
        String targetTable = "sr_it_" + sourceDb.shortCode + "_pk_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        try {
            execute(sourceDb, sourceDb.url,
                "CREATE TABLE " + qualified(sourceDb, sourceTable) + " ("
                    + quote(sourceDb, "remark") + " " + textType(sourceDb, 100) + ", "
                    + quote(sourceDb, "name") + " " + textType(sourceDb, 100) + ", "
                    + quote(sourceDb, "amount") + " " + decimalType(sourceDb, 18, 2) + ", "
                    + quote(sourceDb, "tenant_id") + " " + idType(sourceDb) + " NOT NULL, "
                    + quote(sourceDb, "id") + " " + idType(sourceDb) + " NOT NULL, "
                    + "PRIMARY KEY (" + quote(sourceDb, "tenant_id") + ", " + quote(sourceDb, "id") + "))"
            );
            insertPkRow(sourceDb, sourceTable, "r1", "Alice", "12.50", 10, 1);
            insertPkRow(sourceDb, sourceTable, "r2", "Bob", "7.25", 20, 2);

            runJob(job(sourceDb, sourceTable, targetTable, "overwrite"));

            try (
                Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
                Statement st = conn.createStatement()
            ) {
                try (ResultSet rs = st.executeQuery("SELECT tenant_id, id, name, amount FROM " + SR_DB + "." + targetTable + " ORDER BY tenant_id, id")) {
                    assertTrue(rs.next());
                    assertEquals(10L, rs.getLong("tenant_id"));
                    assertEquals(1L, rs.getLong("id"));
                    assertEquals("Alice", rs.getString("name"));
                    assertEquals(0, new BigDecimal("12.50").compareTo(rs.getBigDecimal("amount")));
                    assertTrue(rs.next());
                    assertEquals(20L, rs.getLong("tenant_id"));
                    assertEquals(2L, rs.getLong("id"));
                    assertEquals("Bob", rs.getString("name"));
                    assertFalse(rs.next());
                }
                try (ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + SR_DB + "." + targetTable)) {
                    assertTrue(rs.next());
                    String ddl = rs.getString(2);
                    assertTrue(ddl.contains("`tenant_id`") && ddl.contains("`id`"), ddl);
                    assertTrue(
                        ddl.indexOf("`tenant_id`") < ddl.indexOf("`remark`"),
                        "KEY 列应移动到非 KEY 列之前: " + ddl
                    );
                    assertTrue(
                        ddl.matches("(?s).*PRIMARY KEY\\s*\\(\\s*`tenant_id`\\s*,\\s*`id`\\s*\\).*"),
                        "应包含复合 PRIMARY KEY: " + ddl
                    );
                }
            }

            // update 模式：主键相同的行整行覆盖，新主键插入，其余行保持不变
            execute(sourceDb, sourceDb.url,
                "UPDATE " + qualified(sourceDb, sourceTable) + " SET "
                    + quote(sourceDb, "name") + " = 'Alice-Updated', "
                    + quote(sourceDb, "amount") + " = 99.99 "
                    + "WHERE " + quote(sourceDb, "tenant_id") + " = 10 AND " + quote(sourceDb, "id") + " = 1");
            insertPkRow(sourceDb, sourceTable, "r3", "Cara", "1.00", 10, 3);
            runJob(job(sourceDb, sourceTable, targetTable, "update"));

            try (
                Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
                Statement st = conn.createStatement()
            ) {
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + SR_DB + "." + targetTable)) {
                    assertTrue(rs.next());
                    assertEquals(3L, rs.getLong(1), "update 模式写入后行数应为 3");
                }
                try (ResultSet rs = st.executeQuery("SELECT tenant_id, id, name, amount FROM " + SR_DB + "." + targetTable + " ORDER BY tenant_id, id")) {
                    assertTrue(rs.next());
                    assertEquals(10L, rs.getLong("tenant_id"));
                    assertEquals(1L, rs.getLong("id"));
                    assertEquals("Alice-Updated", rs.getString("name"));
                    assertEquals(0, new BigDecimal("99.99").compareTo(rs.getBigDecimal("amount")));
                    assertTrue(rs.next());
                    assertEquals(10L, rs.getLong("tenant_id"));
                    assertEquals(3L, rs.getLong("id"));
                    assertEquals("Cara", rs.getString("name"));
                    assertEquals(0, new BigDecimal("1.00").compareTo(rs.getBigDecimal("amount")));
                    assertTrue(rs.next());
                    assertEquals(20L, rs.getLong("tenant_id"));
                    assertEquals(2L, rs.getLong("id"));
                    assertEquals("Bob", rs.getString("name"));
                    assertFalse(rs.next());
                }
            }
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        }
    }

    @ParameterizedTest(name = "{0} -> starrocks (无主键 DUPLICATE 表 + 覆盖)")
    @MethodSource("sources")
    @Timeout(300000)
    public void tableWithoutPrimaryKeyUsesDuplicateModel(Db sourceDb) throws Exception {
        assumeTrue(canConnect(sourceDb), sourceDb + " 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        String sourceTable = tableName("sr_it_" + sourceDb.shortCode + "_nopk_src", sourceDb);
        String targetTable = "sr_it_" + sourceDb.shortCode + "_nopk_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        try {
            execute(sourceDb, sourceDb.url,
                "CREATE TABLE " + qualified(sourceDb, sourceTable) + " ("
                    + quote(sourceDb, "id") + " " + idType(sourceDb) + ", "
                    + quote(sourceDb, "name") + " " + textType(sourceDb, 100) + ", "
                    + quote(sourceDb, "amount") + " " + decimalType(sourceDb, 18, 2) + ")"
            );
            insertNoPkRow(sourceDb, sourceTable, 1, "Alice", "12.50");
            insertNoPkRow(sourceDb, sourceTable, 2, "Bob", "7.25");
            insertNoPkRow(sourceDb, sourceTable, 3, "Cara", "1.00");

            runJob(job(sourceDb, sourceTable, targetTable, "overwrite"));

            verifyNoPkRows(targetTable, 3, "Alice", "12.50", "Bob", "7.25", "Cara", "1.00");
            try (
                Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + SR_DB + "." + targetTable)
            ) {
                assertTrue(rs.next());
                String ddl = rs.getString(2).toUpperCase(Locale.ROOT);
                assertFalse(ddl.contains("PRIMARY KEY"), "无主键源表不应生成 PRIMARY KEY: " + ddl);
                assertFalse(ddl.contains("UNIQUE KEY"), "无主键源表不应生成 UNIQUE KEY: " + ddl);
            }

            execute(sourceDb, sourceDb.url,
                "DELETE FROM " + qualified(sourceDb, sourceTable) + " WHERE " + quote(sourceDb, "id") + " = 2");
            execute(sourceDb, sourceDb.url,
                "UPDATE " + qualified(sourceDb, sourceTable) + " SET "
                    + quote(sourceDb, "name") + " = 'Alice-New' WHERE " + quote(sourceDb, "id") + " = 1");
            insertNoPkRow(sourceDb, sourceTable, 4, "Dan", "3.33");
            runJob(job(sourceDb, sourceTable, targetTable, "overwrite"));

            verifyNoPkRows(targetTable, 3, "Alice-New", "12.50", "Cara", "1.00", "Dan", "3.33");
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        }
    }

    @ParameterizedTest(name = "{0} -> starrocks (大写命名策略)")
    @MethodSource("sources")
    @Timeout(300000)
    public void uppercaseNamingStrategy(Db sourceDb) throws Exception {
        assumeTrue(canConnect(sourceDb), sourceDb + " 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        String code = sourceDb.shortCode.toUpperCase(Locale.ROOT);
        String sourceTable = tableName("sr_it_" + sourceDb.shortCode + "_up_src", sourceDb);
        String targetTable = "sr_it_" + sourceDb.shortCode + "_up_tgt";
        String actualTargetTable = "SR_IT_" + code + "_UP_TGT";
        dropQuietlyQuoted(Db.STARROCKS, SR_ADMIN_URL, SR_DB, actualTargetTable);
        dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        try {
            execute(sourceDb, sourceDb.url,
                "CREATE TABLE " + qualified(sourceDb, sourceTable) + " ("
                    + quote(sourceDb, "id") + " " + idType(sourceDb) + " NOT NULL PRIMARY KEY, "
                    + quote(sourceDb, "user_name") + " " + textType(sourceDb, 100) + " NOT NULL, "
                    + quote(sourceDb, "amount") + " " + decimalType(sourceDb, 12, 2) + " NOT NULL)"
            );
            execute(sourceDb, sourceDb.url,
                "INSERT INTO " + qualified(sourceDb, sourceTable) + " VALUES (1, 'Alice', 12.50)");
            execute(sourceDb, sourceDb.url,
                "INSERT INTO " + qualified(sourceDb, sourceTable) + " VALUES (2, '中文用户', 7.25)");

            runJob(job(
                sourceDb, sourceTable, targetTable, "overwrite",
                "",
                ",\n                  \"namingStrategy\": \"UPPER\""
            ));

            try (
                Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
                Statement st = conn.createStatement()
            ) {
                try (
                    ResultSet rs = st.executeQuery(
                        "SELECT `ID`, `USER_NAME`, `AMOUNT` FROM " + SR_DB + ".`" + actualTargetTable
                            + "` ORDER BY `ID`"
                    )
                ) {
                    assertTrue(rs.next());
                    assertEquals(1L, rs.getLong("ID"));
                    assertEquals("Alice", rs.getString("USER_NAME"));
                    assertEquals(0, new BigDecimal("12.50").compareTo(rs.getBigDecimal("AMOUNT")));
                    assertTrue(rs.next());
                    assertEquals(2L, rs.getLong("ID"));
                    assertEquals("中文用户", rs.getString("USER_NAME"));
                    assertFalse(rs.next());
                }
                try (ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + SR_DB + ".`" + actualTargetTable + "`")) {
                    assertTrue(rs.next());
                    String ddl = rs.getString(2);
                    assertTrue(ddl.contains("`ID`"), "大写策略应保留列名大小写: " + ddl);
                    assertTrue(ddl.contains("`USER_NAME`"), "大写策略应保留列名大小写: " + ddl);
                    assertFalse(ddl.toUpperCase(Locale.ROOT).contains("COLLATE"), ddl);
                }
            }
        } finally {
            dropQuietlyQuoted(Db.STARROCKS, SR_ADMIN_URL, SR_DB, actualTargetTable);
            dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        }
    }

    @ParameterizedTest(name = "{0} -> starrocks (3000 行 + 并发分区/分批)")
    @MethodSource("sources")
    @Timeout(600000)
    public void parallelMultiBatchSync(Db sourceDb) throws Exception {
        assumeTrue(canConnect(sourceDb), sourceDb + " 不可用，跳过");
        assumeTrue(canConnect(Db.STARROCKS), "StarRocks 不可用，跳过");
        ensureStarRocksDatabase();
        final int rowCount = 3000;
        String sourceTable = tableName("sr_it_" + sourceDb.shortCode + "_par_src", sourceDb);
        String targetTable = "sr_it_" + sourceDb.shortCode + "_par_tgt";
        dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
        dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        try {
            execute(sourceDb, sourceDb.url,
                "CREATE TABLE " + qualified(sourceDb, sourceTable) + " ("
                    + quote(sourceDb, "id") + " " + idType(sourceDb) + " NOT NULL PRIMARY KEY, "
                    + quote(sourceDb, "name") + " " + textType(sourceDb, 100) + " NOT NULL, "
                    + quote(sourceDb, "amount") + " " + decimalType(sourceDb, 18, 2) + " NOT NULL, "
                    + quote(sourceDb, "remark") + " " + textType(sourceDb, 200) + ")"
            );
            try (
                Connection conn = DriverManager.getConnection(sourceDb.url, sourceDb.username, sourceDb.password);
                java.sql.PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO " + qualified(sourceDb, sourceTable) + " VALUES (?, ?, ?, ?)"
                )
            ) {
                for (int i = 1; i <= rowCount; i++) {
                    ps.setLong(1, i);
                    ps.setString(2, "用户-" + i + "-中文");
                    ps.setBigDecimal(3, BigDecimal.valueOf((i % 2 == 0 ? 1 : -1) * (i * 137L + 7), 2));
                    if (i % 7 == 0) {
                        ps.setNull(4, java.sql.Types.VARCHAR);
                    } else {
                        ps.setString(4, i % 11 == 0 ? "Quote-'\"-备注-" + i : "备注-" + i + "-中文");
                    }
                    ps.addBatch();
                    if (i % 500 == 0) {
                        ps.executeBatch();
                    }
                }
                ps.executeBatch();
            }

            runJob(job(
                sourceDb, sourceTable, targetTable, "overwrite",
                ",\n                  \"parallelism\": \"4\",\n                  \"splitSize\": 500,\n                  \"batchSize\": 300",
                ",\n                  \"parallelism\": \"4\""
            ));

            try (
                Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
                Statement st = conn.createStatement()
            ) {
                try (
                    ResultSet rs = st.executeQuery(
                        "SELECT COUNT(*), COUNT(DISTINCT id), MIN(id), MAX(id), SUM(id) FROM "
                            + SR_DB + "." + targetTable
                    )
                ) {
                    assertTrue(rs.next());
                    assertEquals(rowCount, rs.getLong(1), "总行数不一致");
                    assertEquals(rowCount, rs.getLong(2), "主键去重后行数不一致");
                    assertEquals(1L, rs.getLong(3));
                    assertEquals(rowCount, rs.getLong(4));
                    assertEquals((long) rowCount * (rowCount + 1) / 2, rs.getLong(5), "id 汇总不一致");
                }
                for (int id : new int[] { 1, 7, 11, rowCount }) {
                    try (
                        ResultSet rs = st.executeQuery(
                            "SELECT name, amount, remark FROM " + SR_DB + "." + targetTable + " WHERE id = " + id
                        )
                    ) {
                        assertTrue(rs.next(), "缺少 id=" + id);
                        assertEquals("用户-" + id + "-中文", rs.getString("name"));
                        assertEquals(
                            0,
                            BigDecimal.valueOf((id % 2 == 0 ? 1 : -1) * (id * 137L + 7), 2)
                                .compareTo(rs.getBigDecimal("amount"))
                        );
                        if (id % 7 == 0) {
                            assertNull(rs.getString("remark"));
                        } else {
                            assertTrue(rs.getString("remark").contains("备注-" + id), "remark 异常: " + rs.getString("remark"));
                        }
                    }
                }
            }
        } finally {
            dropQuietly(Db.STARROCKS, SR_ADMIN_URL, SR_DB, targetTable);
            dropQuietly(sourceDb, sourceDb.url, sourceDb.schema, sourceTable);
        }
    }

    private void insertPkRow(Db sourceDb, String table, String remark, String name, String amount, long tenantId, long id)
        throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(sourceDb.url, sourceDb.username, sourceDb.password);
            Statement st = conn.createStatement()
        ) {
            st.execute(
                "INSERT INTO " + qualified(sourceDb, table) + " ("
                    + quote(sourceDb, "remark") + ", " + quote(sourceDb, "name") + ", "
                    + quote(sourceDb, "amount") + ", " + quote(sourceDb, "tenant_id") + ", "
                    + quote(sourceDb, "id") + ") VALUES ('" + remark + "', '" + name + "', " + amount + ", "
                    + tenantId + ", " + id + ")"
            );
        }
    }

    private void insertNoPkRow(Db sourceDb, String table, long id, String name, String amount) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(sourceDb.url, sourceDb.username, sourceDb.password);
            Statement st = conn.createStatement()
        ) {
            st.execute(
                "INSERT INTO " + qualified(sourceDb, table) + " ("
                    + quote(sourceDb, "id") + ", " + quote(sourceDb, "name") + ", "
                    + quote(sourceDb, "amount") + ") VALUES (" + id + ", '" + name + "', " + amount + ")"
            );
        }
    }

    private void verifyNoPkRows(
        String targetTable,
        int expectedCount,
        String name1,
        String amount1,
        String name2,
        String amount2,
        String name3,
        String amount3
    ) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
            Statement st = conn.createStatement()
        ) {
            try (ResultSet rs = st.executeQuery("SELECT id, name, amount FROM " + SR_DB + "." + targetTable + " ORDER BY id")) {
                assertTrue(rs.next());
                assertEquals(1L, rs.getLong("id"));
                assertEquals(name1, rs.getString("name"));
                assertEquals(0, new BigDecimal(amount1).compareTo(rs.getBigDecimal("amount")));
                assertTrue(rs.next());
                assertEquals(name2, rs.getString("name"));
                assertEquals(0, new BigDecimal(amount2).compareTo(rs.getBigDecimal("amount")));
                assertTrue(rs.next());
                assertEquals(name3, rs.getString("name"));
                assertEquals(0, new BigDecimal(amount3).compareTo(rs.getBigDecimal("amount")));
                assertFalse(rs.next(), "多余数据");
            }
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + SR_DB + "." + targetTable)) {
                assertTrue(rs.next());
                assertEquals(expectedCount, rs.getInt(1));
            }
        }
    }

    private void verifyBinaryTarget(String targetTable, byte[] raw, byte[] varbin, byte[] blob) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("SELECT * FROM " + SR_DB + "." + targetTable + " ORDER BY id")
        ) {
            assertTrue(rs.next());
            assertEquals(1L, rs.getLong("id"));
            org.junit.jupiter.api.Assertions.assertArrayEquals(raw, rs.getBytes("c_bin"), "c_bin 二进制不一致");
            org.junit.jupiter.api.Assertions.assertArrayEquals(varbin, rs.getBytes("c_varbin"), "c_varbin 二进制不一致");
            org.junit.jupiter.api.Assertions.assertArrayEquals(blob, rs.getBytes("c_blob"), "c_blob 二进制不一致");
            org.junit.jupiter.api.Assertions.assertArrayEquals(blob, rs.getBytes("c_longblob"), "c_longblob 二进制不一致");

            assertTrue(rs.next());
            assertEquals(2L, rs.getLong("id"));
            for (String col : new String[] { "c_bin", "c_varbin", "c_blob", "c_longblob" }) {
                assertNull(rs.getBytes(col), "列 " + col + " 的 NULL 未保留");
            }
            assertFalse(rs.next());
        }
        try (
            Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + SR_DB + "." + targetTable)
        ) {
            assertTrue(rs.next());
            String ddl = rs.getString(2);
            assertTrue(ddl.toUpperCase(Locale.ROOT).contains("VARBINARY"), "二进制列应映射为 VARBINARY: " + ddl);
            assertFalse(ddl.toUpperCase(Locale.ROOT).contains("COLLATE"), ddl);
        }
    }

    private void assertSynced(String sourceTable, String targetTable) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT id, user_name, amount, qty, remark, payload, created_at FROM " + SR_DB + "." + targetTable
                    + " ORDER BY id"
            )
        ) {
            assertTrue(rs.next());
            assertEquals(1L, rs.getLong("id"));
            assertEquals("Alice", rs.getString("user_name"));
            assertEquals(0, new BigDecimal("12.5000").compareTo(rs.getBigDecimal("amount")));
            assertEquals(10, rs.getInt("qty"));
            assertEquals("first", rs.getString("remark"));
            assertEquals("hello", rs.getString("payload"));
            assertTrue(rs.getTimestamp("created_at").toString().startsWith("2026-01-02 03:04:05"));

            assertTrue(rs.next());
            assertEquals(2L, rs.getLong("id"));
            assertEquals("中文用户", rs.getString("user_name"));
            assertEquals(0, new BigDecimal("-7.2500").compareTo(rs.getBigDecimal("amount")));
            rs.getInt("qty");
            assertTrue(rs.wasNull(), "NULL 整数未保留");
            assertEquals("中文大字段", rs.getString("payload"));
            assertTrue(rs.getTimestamp("created_at").toString().startsWith("2026-02-03 04:05:06"));

            assertTrue(rs.next());
            assertEquals(3L, rs.getLong("id"));
            assertEquals("O'Brien", rs.getString("user_name"));
            assertEquals(0, BigDecimal.ZERO.compareTo(rs.getBigDecimal("amount")));
            assertEquals("quote'\"", rs.getString("remark"));
            assertNull(rs.getString("payload"));
            assertNull(rs.getTimestamp("created_at"));

            assertFalse(rs.next(), "目标表存在多余数据");
        }
    }

    private static void ensureStarRocksDatabase() throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(SR_ADMIN_URL, SR_USER, SR_PASSWORD);
            Statement st = conn.createStatement()
        ) {
            st.execute("CREATE DATABASE IF NOT EXISTS " + SR_DB);
        }
    }

    private String job(Db sourceDb, String sourceTable, String targetTable, String model) {
        return job(sourceDb, sourceTable, targetTable, model, "", "");
    }

    private String job(
        Db sourceDb,
        String sourceTable,
        String targetTable,
        String model,
        String sourceExtraFields,
        String sinkExtraFields
    ) {
        return """
            {
              "units": [
                {
                  ".id": "source",
                  ".name": "StreamJdbcInput",
                  "sourceId": {%s},
                  "schema": "%s",
                  "table": "%s"%s
                },
                {
                  ".id": "sink",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {%s},
                  "schema": "%s",
                  "table": "%s",
                  "model": "%s"%s
                }
              ],
              "connections": [
                { "sourceId": "source", "targetId": "sink", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            config(sourceDb, sourceDb.url), sourceDb.schema, sourceTable, sourceExtraFields,
            config(Db.STARROCKS, SR_URL), SR_DB, targetTable, model, sinkExtraFields
        );
    }

    private String config(Db db, String url) {
        StringBuilder json = new StringBuilder();
        json.append("\"type\":\"").append(db.typeCode).append("\",")
            .append("\"url\":\"").append(url).append("\",")
            .append("\"driver\":\"").append(db.driver).append("\",")
            .append("\"dbschema\":\"").append(db.schema).append("\"");
        if (db.username != null) {
            json.append(",\"username\":\"").append(db.username).append("\"")
                .append(",\"password\":\"").append(db.password).append("\"");
        }
        return json.toString();
    }

    private String idType(Db db) {
        return switch (db) {
            case ORACLE -> "NUMBER(19)";
            default -> "BIGINT";
        };
    }

    private String intType(Db db) {
        return switch (db) {
            case ORACLE -> "NUMBER(10)";
            default -> "INT";
        };
    }

    private String textType(Db db, int length) {
        return switch (db) {
            case ORACLE -> "VARCHAR2(" + length + ")";
            default -> "VARCHAR(" + length + ")";
        };
    }

    private String decimalType(Db db, int precision, int scale) {
        return switch (db) {
            case ORACLE -> "NUMBER(" + precision + "," + scale + ")";
            case POSTGRESQL -> "NUMERIC(" + precision + "," + scale + ")";
            default -> "DECIMAL(" + precision + "," + scale + ")";
        };
    }

    private String timestampType(Db db) {
        return switch (db) {
            case ORACLE -> "TIMESTAMP(6)";
            case POSTGRESQL -> "TIMESTAMP(6)";
            default -> "DATETIME(6)";
        };
    }

    private String clobType(Db db) {
        return switch (db) {
            case ORACLE -> "CLOB";
            case POSTGRESQL -> "TEXT";
            default -> "LONGTEXT";
        };
    }

    private String timestampLiteral(Db db, String value) {
        return switch (db) {
            case ORACLE -> "TIMESTAMP '" + value + "'";
            case POSTGRESQL -> "TIMESTAMP '" + value + "'";
            default -> "'" + value + "'";
        };
    }

    private String qualified(Db db, String table) {
        return db == Db.ORACLE ? db.schema + "." + table : db.schema + "." + table;
    }

    private String tableName(String base, Db db) {
        return db == Db.ORACLE ? base.toUpperCase(Locale.ROOT) : base.toLowerCase(Locale.ROOT);
    }

    private String quote(Db db, String identifier) {
        return db == Db.MYSQL ? "`" + identifier + "`" : "\"" + identifier + "\"";
    }

    private boolean canConnect(Db db) {
        String url = db == Db.STARROCKS ? SR_ADMIN_URL : db.url;
        try (Connection ignored = DriverManager.getConnection(url, db.username, db.password)) {
            return true;
        } catch (Exception e) {
            System.err.println("CONNECT_FAIL " + db + " " + url + ": " + e);
            return false;
        }
    }

    private void execute(Db db, String url, String sql) throws SQLException {
        try (Connection conn = DriverManager.getConnection(url, db.username, db.password); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private void dropQuietly(Db db, String url, String schema, String table) {
        try {
            execute(db, url, "DROP TABLE " + schema + "." + table);
        } catch (Exception ignored) {
        }
    }

    private void dropQuietlyQuoted(Db db, String url, String schema, String table) {
        try {
            execute(db, url, "DROP TABLE " + schema + ".`" + table + "`");
        } catch (Exception ignored) {
        }
    }

    private void runJob(String job) throws Exception {
        new ETLFlowTask().runJob(job);
    }

    enum Db {
        MYSQL("mysql", "m", MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, MYSQL_DRIVER, MYSQL_SCHEMA),
        ORACLE("oracle", "o", ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, ORACLE_DRIVER, ORACLE_SCHEMA),
        POSTGRESQL("postgresql", "p", PG_URL, PG_USER, PG_PASSWORD, PG_DRIVER, PG_SCHEMA),
        STARROCKS("starrocks", "s", SR_URL, SR_USER, SR_PASSWORD, SR_DRIVER, SR_DB);

        private final String typeCode;
        private final String shortCode;
        private final String url;
        private final String username;
        private final String password;
        private final String driver;
        private final String schema;

        Db(String typeCode, String shortCode, String url, String username, String password, String driver, String schema) {
            this.typeCode = typeCode;
            this.shortCode = shortCode;
            this.url = url;
            this.username = username;
            this.password = password;
            this.driver = driver;
            this.schema = schema;
        }
    }
}
