package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
import com.data.job.DuckDBEngine;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Oracle / MySQL 同步到 DuckDB 的真实链路验证，重点覆盖字段名大小写不一致的场景。
 *
 * <ul>
 *   <li>Oracle 未加引号建表返回大写字段，DuckDB 手工建表使用小写字段；</li>
 *   <li>MySQL 小写字段，DuckDB 手工建表使用大写字段；</li>
 *   <li>StreamJdbcOutput 批量同步与 DuckDBWrite 组件两种写入路径。</li>
 * </ul>
 */
public class OracleMysqlToDuckdbCaseIntegrationTest {

    private static final String ORACLE_URL = "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1";
    private static final String ORACLE_USER = "datay";
    private static final String ORACLE_PASSWORD = "datay123";
    private static final String ORACLE_DRIVER = "oracle.jdbc.OracleDriver";
    private static final String ORACLE_SCHEMA = "DATAY";

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";
    private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final String MYSQL_SCHEMA = "test";

    private static final String O2D_SRC = "IT_O2D_CASE_SRC";
    private static final String M2D_SRC = "it_m2d_case_src";
    private static final String O2DW_SRC = "IT_O2DW_CASE_SRC";
    private static final String M2DA_SRC = "it_m2da_case_src";

    @TempDir
    Path tempDir;

    @BeforeEach
    public void checkDatabases() {
        assumeTrue(canConnect(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD), "本地 Oracle 不可用，跳过大写字段验证");
        assumeTrue(canConnect(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD), "本地 MySQL 不可用，跳过大写字段验证");
    }

    @AfterEach
    public void tearDown() {
        dropOracle(O2D_SRC);
        dropOracle(O2DW_SRC);
        dropMysql(M2D_SRC);
        dropMysql(M2DA_SRC);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        for (Path file : new Path[] {
            tempDir.resolve("o2d.duckdb"),
            tempDir.resolve("m2d.duckdb"),
            tempDir.resolve("o2dw.duckdb"),
            tempDir.resolve("m2da.duckdb"),
        }) {
            DBUtils.closePool("jdbc:duckdb:" + file, null);
            DuckDBEngine.close(file.toString());
            new File(file.toString()).delete();
            new File(file + ".wal").delete();
        }
    }

    @Test
    @Timeout(180000)
    public void oracleUppercaseToDuckdbLowercaseExistingTable() throws Exception {
        prepareOracle(O2D_SRC);
        Path dbFile = tempDir.resolve("o2d.duckdb");
        String targetUrl = "jdbc:duckdb:" + dbFile;
        executeDuckdb(targetUrl,
            "CREATE TABLE main.o2d_tgt (id BIGINT NOT NULL, user_name VARCHAR NOT NULL, "
                + "amount DECIMAL(10,2) NOT NULL, created_flag VARCHAR NOT NULL DEFAULT 'N')");

        new ETLFlowTask().runJob(streamJob(
            oracleSource(), ORACLE_SCHEMA, O2D_SRC,
            duckdbTarget(targetUrl), "o2d_tgt"
        ));

        try (
            Connection conn = duckdbConnection(targetUrl);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "select id, user_name, amount, created_flag from main.o2d_tgt order by id")
        ) {
            assertTrue(rs.next());
            assertEquals(1L, rs.getLong("id"));
            assertEquals("alice", rs.getString("user_name"));
            assertEquals(0, rs.getBigDecimal("amount").compareTo(new java.math.BigDecimal("12.50")));
            assertEquals("N", rs.getString("created_flag"), "目标独有 NOT NULL 字段应使用默认值");

            assertTrue(rs.next());
            assertEquals(2L, rs.getLong("id"));
            assertEquals("bob", rs.getString("user_name"));
            assertEquals(0, rs.getBigDecimal("amount").compareTo(new java.math.BigDecimal("7.25")));
            assertEquals("N", rs.getString("created_flag"));

            assertFalse(rs.next());
        }
    }

    @Test
    @Timeout(180000)
    public void mysqlLowercaseToDuckdbUppercaseExistingTable() throws Exception {
        prepareMysql(M2D_SRC);
        Path dbFile = tempDir.resolve("m2d.duckdb");
        String targetUrl = "jdbc:duckdb:" + dbFile;
        executeDuckdb(targetUrl,
            "CREATE TABLE main.m2d_tgt (\"ID\" BIGINT NOT NULL, \"USER_NAME\" VARCHAR NOT NULL, "
                + "\"AMOUNT\" DECIMAL(10,2) NOT NULL)");

        new ETLFlowTask().runJob(streamJob(
            mysqlSource(), MYSQL_SCHEMA, M2D_SRC,
            duckdbTarget(targetUrl), "m2d_tgt"
        ));

        try (
            Connection conn = duckdbConnection(targetUrl);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "select id, user_name, amount from main.m2d_tgt order by id")
        ) {
            assertTrue(rs.next());
            assertEquals(1L, rs.getLong("id"));
            assertEquals("alice", rs.getString("user_name"));
            assertEquals(0, rs.getBigDecimal("amount").compareTo(new java.math.BigDecimal("12.50")));

            assertTrue(rs.next());
            assertEquals(2L, rs.getLong("id"));
            assertEquals("bob", rs.getString("user_name"));
            assertEquals(0, rs.getBigDecimal("amount").compareTo(new java.math.BigDecimal("7.25")));

            assertFalse(rs.next());
        }
    }

    @Test
    @Timeout(180000)
    public void oracleUppercaseToDuckdbLowercaseViaDuckDBWrite() throws Exception {
        prepareOracle(O2DW_SRC);
        Path dbFile = tempDir.resolve("o2dw.duckdb");
        String dbFilePath = dbFile.toAbsolutePath().toString();
        try (Connection conn = DuckDBEngine.getInstance().getConnection(dbFilePath);
             Statement statement = conn.createStatement()) {
            statement.execute(
                "CREATE TABLE main.o2dw_tgt (id BIGINT NOT NULL, user_name VARCHAR NOT NULL, "
                    + "amount DECIMAL(10,2) NOT NULL)");
        }

        new ETLFlowTask().runJob(duckDbWriteJob(oracleSource(), ORACLE_SCHEMA, O2DW_SRC, dbFilePath, "o2dw_tgt"));

        try (
            Connection conn = DuckDBEngine.getInstance().getConnection(dbFilePath);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "select id, user_name, amount from main.o2dw_tgt order by id")
        ) {
            assertTrue(rs.next());
            assertEquals(1L, rs.getLong("id"));
            assertEquals("alice", rs.getString("user_name"));
            assertEquals(0, rs.getBigDecimal("amount").compareTo(new java.math.BigDecimal("12.50")));

            assertTrue(rs.next());
            assertEquals(2L, rs.getLong("id"));
            assertEquals("bob", rs.getString("user_name"));
            assertEquals(0, rs.getBigDecimal("amount").compareTo(new java.math.BigDecimal("7.25")));

            assertFalse(rs.next());
        }
    }

    @Test
    @Timeout(180000)
    public void mysqlLowercaseToDuckdbAutoCreate() throws Exception {
        prepareMysql(M2DA_SRC);
        Path dbFile = tempDir.resolve("m2da.duckdb");
        String targetUrl = "jdbc:duckdb:" + dbFile;

        new ETLFlowTask().runJob(streamJob(
            mysqlSource(), MYSQL_SCHEMA, M2DA_SRC,
            duckdbTarget(targetUrl), "m2da_tgt"
        ));

        try (
            Connection conn = duckdbConnection(targetUrl);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "select id, user_name, amount from main.m2da_tgt order by id")
        ) {
            assertTrue(rs.next());
            assertEquals(1L, rs.getLong("id"));
            assertEquals("alice", rs.getString("user_name"));
            assertEquals(0, rs.getBigDecimal("amount").compareTo(new java.math.BigDecimal("12.50")));

            assertTrue(rs.next());
            assertEquals(2L, rs.getLong("id"));
            assertEquals("bob", rs.getString("user_name"));
            assertEquals(0, rs.getBigDecimal("amount").compareTo(new java.math.BigDecimal("7.25")));

            assertFalse(rs.next());
        }
    }

    private void prepareOracle(String table) throws SQLException {
        dropOracle(table);
        execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD,
            "CREATE TABLE " + ORACLE_SCHEMA + "." + table
                + " (ID NUMBER(19) NOT NULL, USER_NAME VARCHAR2(100) NOT NULL, AMOUNT NUMBER(10,2) NOT NULL)");
        execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD,
            "INSERT INTO " + ORACLE_SCHEMA + "." + table + " VALUES (1, 'alice', 12.50)");
        execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD,
            "INSERT INTO " + ORACLE_SCHEMA + "." + table + " VALUES (2, 'bob', 7.25)");
    }

    private void prepareMysql(String table) throws SQLException {
        dropMysql(table);
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD,
            "CREATE TABLE " + MYSQL_SCHEMA + "." + table
                + " (id BIGINT NOT NULL, user_name VARCHAR(100) NOT NULL, amount DECIMAL(10,2) NOT NULL)");
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD,
            "INSERT INTO " + MYSQL_SCHEMA + "." + table + " VALUES (1, 'alice', 12.50)");
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD,
            "INSERT INTO " + MYSQL_SCHEMA + "." + table + " VALUES (2, 'bob', 7.25)");
    }

    private String streamJob(String sourceConfig, String sourceSchema, String sourceTable,
                             String targetConfig, String targetTable) {
        return """
            {
              "units": [
                {
                  ".id": "source",
                  ".name": "StreamJdbcInput",
                  "sourceId": {%s},
                  "schema": "%s",
                  "table": "%s"
                },
                {
                  ".id": "sink",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {%s},
                  "schema": "main",
                  "table": "%s",
                  "model": "overwrite"
                }
              ],
              "connections": [
                { "sourceId": "source", "targetId": "sink", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(sourceConfig, sourceSchema, sourceTable, targetConfig, targetTable);
    }

    private String oracleSource() {
        return "\"type\":\"oracle\",\"url\":\"" + ORACLE_URL + "\",\"driver\":\"" + ORACLE_DRIVER
            + "\",\"username\":\"" + ORACLE_USER + "\",\"password\":\"" + ORACLE_PASSWORD
            + "\",\"dbschema\":\"" + ORACLE_SCHEMA + "\"";
    }

    private String mysqlSource() {
        return "\"type\":\"mysql\",\"url\":\"" + MYSQL_URL + "\",\"driver\":\"" + MYSQL_DRIVER
            + "\",\"username\":\"" + MYSQL_USER + "\",\"password\":\"" + MYSQL_PASSWORD
            + "\",\"dbschema\":\"" + MYSQL_SCHEMA + "\"";
    }

    private String duckdbTarget(String targetUrl) {
        return "\"type\":\"duckdb\",\"url\":\"" + targetUrl + "\",\"driver\":\"org.duckdb.DuckDBDriver\""
            + ",\"dbschema\":\"main\"";
    }

    private String duckDbWriteJob(String sourceConfig, String sourceSchema, String sourceTable,
                                  String dbFile, String targetTable) {
        return """
            {
              "units": [
                {
                  ".id": "source",
                  ".name": "StreamJdbcInput",
                  "sourceId": {%s},
                  "schema": "%s",
                  "table": "%s"
                },
                {
                  ".id": "sink",
                  ".name": "DuckDBWrite",
                  "table": "%s",
                  "model": "overwrite",
                  "dbFile": "%s"
                }
              ],
              "connections": [
                { "sourceId": "source", "targetId": "sink", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(sourceConfig, sourceSchema, sourceTable, targetTable, dbFile);
    }

    private Connection duckdbConnection(String url) throws SQLException {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setUrl(url);
        return DBUtils.getConnection(datasource);
    }

    private boolean canConnect(String url, String user, String password) {
        try (Connection ignored = DriverManager.getConnection(url, user, password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void executeDuckdb(String url, String sql) throws SQLException {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setUrl(url);
        try (Connection conn = DBUtils.getConnection(datasource); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private void execute(String url, String user, String password, String sql) throws SQLException {
        try (Connection conn = DriverManager.getConnection(url, user, password);
             Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private void dropOracle(String table) {
        try {
            execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD,
                "DROP TABLE " + ORACLE_SCHEMA + "." + table);
        } catch (Exception ignored) {
        }
    }

    private void dropMysql(String table) {
        try {
            execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD,
                "DROP TABLE IF EXISTS " + MYSQL_SCHEMA + "." + table);
        } catch (Exception ignored) {
        }
    }
}
