package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * DuckDB → MySQL / PostgreSQL / Oracle 自动建表验证：
 * 无界 {@code VARCHAR} 应按源数据实际长度落成合理长度的 {@code VARCHAR}，而不是全部 TEXT/CLOB。
 */
class DuckDbVarcharLengthSyncTest {

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";
    private static final String MYSQL_SCHEMA = "test";

    private static final String PG_URL = "jdbc:postgresql://127.0.0.1:5432/testdb";
    private static final String PG_USER = "admin";
    private static final String PG_PASSWORD = "123456";
    private static final String PG_SCHEMA = "public";

    private static final String ORACLE_URL = "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1";
    private static final String ORACLE_USER = "datay";
    private static final String ORACLE_PASSWORD = "datay123";
    private static final String ORACLE_SCHEMA = "DATAY";

    private static final String SOURCE_TABLE = "d2x_len_src";
    private static final String MYSQL_TARGET = "d2x_len_tgt";
    private static final String PG_TARGET = "d2x_len_tgt";
    private static final String ORACLE_TARGET = "D2X_LEN_TGT";

    private String duckUrl;

    @AfterEach
    void tearDown() {
        dropQuietly(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS " + MYSQL_SCHEMA + "." + MYSQL_TARGET);
        dropQuietly(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS " + PG_SCHEMA + "." + PG_TARGET);
        dropQuietly(
            ORACLE_URL,
            ORACLE_USER,
            ORACLE_PASSWORD,
            "DROP TABLE " + ORACLE_SCHEMA + "." + ORACLE_TARGET + " PURGE"
        );
        if (duckUrl != null) {
            DBUtils.closePool(duckUrl, null);
        }
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        DBUtils.closePool(PG_URL, PG_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
    }

    @Test
    @Timeout(300)
    void duckDbVarcharLengthsBecomeBoundedVarchar(@TempDir Path tempDir) throws Exception {
        assumeTrue(canConnect(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD), "本地 MySQL 不可用，跳过");
        assumeTrue(canConnect(PG_URL, PG_USER, PG_PASSWORD), "本地 PostgreSQL 不可用，跳过");
        assumeTrue(canConnect(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD), "本地 Oracle 不可用，跳过");

        duckUrl = "jdbc:duckdb:" + tempDir.resolve("d2x_len.duckdb").toAbsolutePath();
        prepareDuckDbSource();

        migrate("MYSQL", MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, MYSQL_SCHEMA, MYSQL_TARGET);
        migrate("POSTGRESQL", PG_URL, PG_USER, PG_PASSWORD, PG_SCHEMA, PG_TARGET);
        migrate("ORACLE", ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, ORACLE_SCHEMA, ORACLE_TARGET);

        assertMysqlTarget();
        assertPostgresTarget();
        assertOracleTarget();
    }

    private void prepareDuckDbSource() throws Exception {
        try (Connection conn = DriverManager.getConnection(duckUrl); Statement statement = conn.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + SOURCE_TABLE);
            statement.execute(
                "CREATE TABLE " +
                SOURCE_TABLE +
                " (id BIGINT, short_name VARCHAR, medium_text VARCHAR, long_text VARCHAR, huge_text VARCHAR)"
            );
        }
        try (
            Connection conn = DriverManager.getConnection(duckUrl);
            PreparedStatement ps = conn.prepareStatement("INSERT INTO " + SOURCE_TABLE + " VALUES (?,?,?,?,?)")
        ) {
            ps.setLong(1, 1L);
            ps.setString(2, "短名称abc");
            ps.setString(3, "m".repeat(300));
            ps.setString(4, "l".repeat(1000));
            ps.setString(5, "h".repeat(17000));
            ps.executeUpdate();
        }
    }

    private void migrate(String targetType, String targetUrl, String user, String password, String schema, String table)
        throws Exception {
        String job = """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "type": "duckdb",
                    "url": "%s",
                    "driver": "org.duckdb.DuckDBDriver",
                    "username": "",
                    "password": "",
                    "dbschema": "main"
                  },
                  "schema": "main",
                  "table": "%s"
                },
                {
                  ".id": "StreamJdbcOutput",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {
                    "type": "%s",
                    "url": "%s",
                    "driver": "%s",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
                  "table": "%s",
                  "model": "overwrite",
                  "dropIfTableExists": true
                }
              ],
              "connections": [
                { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            duckUrl,
            SOURCE_TABLE,
            targetType,
            targetUrl,
            DBUtils.getDriverClassName(targetUrl),
            user,
            password,
            schema,
            schema,
            table
        );
        new ETLFlowTask().runJob(job);
    }

    private void assertMysqlTarget() throws Exception {
        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD)) {
            assertMysqlColumn(conn, "short_name", "varchar(255)");
            assertMysqlColumn(conn, "medium_text", "varchar(512)");
            assertMysqlColumn(conn, "long_text", "varchar(1024)");
            assertMysqlColumn(conn, "huge_text", "longtext");
        }
    }

    private void assertMysqlColumn(Connection conn, String column, String expectedType) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(
            "SELECT COLUMN_TYPE FROM information_schema.columns WHERE table_schema = 'test' AND table_name = ? AND column_name = ?"
        )) {
            ps.setString(1, MYSQL_TARGET);
            ps.setString(2, column);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).as("MySQL 目标列 " + column).isTrue();
                assertThat(rs.getString(1)).as("MySQL 目标列 " + column).isEqualTo(expectedType);
            }
        }
    }

    private void assertPostgresTarget() throws Exception {
        try (Connection conn = DriverManager.getConnection(PG_URL, PG_USER, PG_PASSWORD)) {
            assertPostgresColumn(conn, "short_name", "character varying", 255);
            assertPostgresColumn(conn, "medium_text", "character varying", 512);
            assertPostgresColumn(conn, "long_text", "character varying", 1024);
            assertPostgresColumn(conn, "huge_text", "text", null);
        }
    }

    private void assertPostgresColumn(Connection conn, String column, String expectedType, Integer expectedLength)
        throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(
            "SELECT data_type, character_maximum_length FROM information_schema.columns "
                + "WHERE table_schema = 'public' AND table_name = ? AND column_name = ?"
        )) {
            ps.setString(1, PG_TARGET);
            ps.setString(2, column);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).as("PostgreSQL 目标列 " + column).isTrue();
                assertThat(rs.getString("data_type")).as("PostgreSQL 目标列 " + column).isEqualTo(expectedType);
                if (expectedLength == null) {
                    rs.getObject("character_maximum_length");
                    assertThat(rs.wasNull()).as("PostgreSQL 目标列 " + column + " 长度").isTrue();
                } else {
                    assertThat(rs.getInt("character_maximum_length")).as("PostgreSQL 目标列 " + column).isEqualTo(expectedLength);
                }
            }
        }
    }

    private void assertOracleTarget() throws Exception {
        try (Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD)) {
            assertOracleColumn(conn, "SHORT_NAME", "VARCHAR2", 765);
            assertOracleColumn(conn, "MEDIUM_TEXT", "VARCHAR2", 1536);
            assertOracleColumn(conn, "LONG_TEXT", "VARCHAR2", 3072);
            assertOracleColumn(conn, "HUGE_TEXT", "CLOB", null);
        }
    }

    private void assertOracleColumn(Connection conn, String column, String expectedType, Integer expectedLength)
        throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(
            "SELECT DATA_TYPE, DATA_LENGTH FROM ALL_TAB_COLUMNS WHERE OWNER = 'DATAY' AND TABLE_NAME = ? AND COLUMN_NAME = ?"
        )) {
            ps.setString(1, ORACLE_TARGET);
            ps.setString(2, column);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).as("Oracle 目标列 " + column).isTrue();
                assertThat(rs.getString("DATA_TYPE")).as("Oracle 目标列 " + column).isEqualTo(expectedType);
                if (expectedLength != null) {
                    assertThat(rs.getInt("DATA_LENGTH")).as("Oracle 目标列 " + column).isEqualTo(expectedLength);
                }
            }
        }
    }

    private static boolean canConnect(String url, String user, String password) {
        try (Connection ignored = DriverManager.getConnection(url, user, password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void dropQuietly(String url, String user, String password, String sql) {
        try (Connection conn = DriverManager.getConnection(url, user, password); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        } catch (Exception ignored) {
            // ignore
        }
    }
}
