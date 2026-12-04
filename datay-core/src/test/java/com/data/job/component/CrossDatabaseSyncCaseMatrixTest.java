package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * MySQL / Oracle / PostgreSQL / DuckDB 两两互相同步验证。
 *
 * <p>每个方向都使用不同大小写的表名和字段名：Oracle 默认大写，其余数据库默认小写。
 * 同步完成后逐行校验 id、字符串、DECIMAL 精度以及 NULL 值。</p>
 */
public class CrossDatabaseSyncCaseMatrixTest {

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

    private static final String PG_URL = "jdbc:postgresql://127.0.0.1:5432/testdb";
    private static final String PG_USER = "admin";
    private static final String PG_PASSWORD = "123456";
    private static final String PG_DRIVER = "org.postgresql.Driver";
    private static final String PG_SCHEMA = "public";

    @TempDir
    Path tempDir;

    static Stream<Arguments> pairs() {
        return Stream.of(
            Arguments.of(Db.MYSQL, Db.ORACLE),
            Arguments.of(Db.MYSQL, Db.POSTGRESQL),
            Arguments.of(Db.MYSQL, Db.DUCKDB),
            Arguments.of(Db.ORACLE, Db.MYSQL),
            Arguments.of(Db.ORACLE, Db.POSTGRESQL),
            Arguments.of(Db.ORACLE, Db.DUCKDB),
            Arguments.of(Db.POSTGRESQL, Db.MYSQL),
            Arguments.of(Db.POSTGRESQL, Db.ORACLE),
            Arguments.of(Db.POSTGRESQL, Db.DUCKDB),
            Arguments.of(Db.DUCKDB, Db.MYSQL),
            Arguments.of(Db.DUCKDB, Db.ORACLE),
            Arguments.of(Db.DUCKDB, Db.POSTGRESQL)
        );
    }

    static Stream<Arguments> uppercaseTargets() {
        return Stream.of(
            Arguments.of(Db.MYSQL),
            Arguments.of(Db.POSTGRESQL),
            Arguments.of(Db.DUCKDB)
        );
    }

    @AfterEach
    public void closePools() {
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        DBUtils.closePool(PG_URL, PG_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("pairs")
    @Timeout(180000)
    public void syncPair(Db sourceDb, Db targetDb) throws Exception {
        assumeTrue(canConnect(sourceDb), sourceDb + " 不可用，跳过");
        assumeTrue(canConnect(targetDb), targetDb + " 不可用，跳过");

        String code = sourceDb.shortCode + "2" + targetDb.shortCode;
        String sourceTable = tableName("CSM_" + code + "_SRC", sourceDb);
        String targetTable = tableName("CSM_" + code + "_TGT", targetDb);
        String sourceUrl = url(sourceDb, tempDir.resolve("source-" + code + ".duckdb"));
        String targetUrl = url(targetDb, tempDir.resolve("target-" + code + ".duckdb"));

        try {
            dropQuietly(sourceDb, sourceUrl, sourceTable);
            dropQuietly(targetDb, targetUrl, targetTable);

            createSourceTable(sourceDb, sourceUrl, sourceTable);
            createTargetTable(targetDb, targetUrl, targetTable);

            new ETLFlowTask().runJob(job(sourceDb, sourceUrl, sourceTable, targetDb, targetUrl, targetTable));

            verify(targetDb, targetUrl, targetTable);
        } finally {
            dropQuietly(sourceDb, sourceUrl, sourceTable);
            dropQuietly(targetDb, targetUrl, targetTable);
            if (sourceDb == Db.DUCKDB) {
                deleteDuckdb(sourceUrl);
            }
            if (targetDb == Db.DUCKDB) {
                deleteDuckdb(targetUrl);
            }
        }
    }

    @ParameterizedTest(name = "mysql -> {0} (UPPERCASE)")
    @MethodSource("uppercaseTargets")
    @Timeout(180000)
    public void syncToUppercaseTarget(Db targetDb) throws Exception {
        assumeTrue(canConnect(Db.MYSQL), "MySQL 不可用，跳过");
        assumeTrue(canConnect(targetDb), targetDb + " 不可用，跳过");

        String targetCode = targetDb.shortCode.toUpperCase(Locale.ROOT);
        String sourceTable = "csm_up_" + targetDb.shortCode + "_src";
        String targetTable = "CSM_UP_" + targetCode + "_TGT";
        String sourceUrl = MYSQL_URL;
        String targetUrl = url(targetDb, tempDir.resolve("upper-" + targetCode + ".duckdb"));

        try {
            dropQuietly(Db.MYSQL, sourceUrl, sourceTable);
            dropQuietlyQuoted(targetDb, targetUrl, targetTable);

            createSourceTable(Db.MYSQL, sourceUrl, sourceTable);
            createUppercaseTable(targetDb, targetUrl, targetTable);

            new ETLFlowTask().runJob(job(
                Db.MYSQL, sourceUrl, sourceTable,
                targetDb, targetUrl, targetTable,
                "UPPER"
            ));

            verifyQuoted(targetDb, targetUrl, targetTable);
        } finally {
            dropQuietly(Db.MYSQL, sourceUrl, sourceTable);
            dropQuietlyQuoted(targetDb, targetUrl, targetTable);
            if (targetDb == Db.DUCKDB) {
                deleteDuckdb(targetUrl);
            }
        }
    }

    private void createSourceTable(Db db, String url, String table) throws SQLException {
        execute(db, url, createTableSql(db, table));
        execute(db, url,
            "INSERT INTO " + qualified(db, table)
                + " VALUES (1, 'Alice', 12.50, 'first')");
        execute(db, url,
            "INSERT INTO " + qualified(db, table)
                + " VALUES (2, 'bob', 7.25, NULL)");
        execute(db, url,
            "INSERT INTO " + qualified(db, table)
                + " VALUES (3, '中文用户', 0.00, '中文备注')");
    }

    private void createTargetTable(Db db, String url, String table) throws SQLException {
        // 目标表使用该数据库的默认标识符大小写：Oracle 大写，其余小写
        execute(db, url, createTableSql(db, table));
    }

    private void createUppercaseTable(Db db, String url, String table) throws SQLException {
        String amountType = db == Db.POSTGRESQL ? "NUMERIC(12,2)" : "DECIMAL(12,2)";
        execute(db, url,
            "CREATE TABLE " + db.schema + "." + quote(db, table)
                + " (" + quote(db, "ID_COL") + " BIGINT NOT NULL, "
                + quote(db, "USER_NAME") + " VARCHAR(100) NOT NULL, "
                + quote(db, "AMOUNT_COL") + " " + amountType + " NOT NULL, "
                + quote(db, "REMARK") + " VARCHAR(100))");
    }

    private String createTableSql(Db db, String table) {
        String idType = db == Db.ORACLE ? "NUMBER(19)" : "BIGINT";
        String textType = db == Db.ORACLE ? "VARCHAR2(100)" : "VARCHAR(100)";
        String amountType = switch (db) {
            case ORACLE -> "NUMBER(12,2)";
            case POSTGRESQL -> "NUMERIC(12,2)";
            default -> "DECIMAL(12,2)";
        };
        return "CREATE TABLE " + qualified(db, table)
            + " (ID_COL " + idType + " NOT NULL, USER_NAME " + textType + " NOT NULL, "
            + "AMOUNT_COL " + amountType + " NOT NULL, REMARK " + textType + ")";
    }

    private void verify(Db db, String url, String table) throws SQLException {
        try (
            Connection conn = open(db, url);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT ID_COL, USER_NAME, AMOUNT_COL, REMARK FROM " + qualified(db, table) + " ORDER BY ID_COL")
        ) {
            assertTrue(rs.next(), "第 1 行缺失");
            assertEquals(1L, rs.getLong("ID_COL"));
            assertEquals("Alice", rs.getString("USER_NAME"));
            assertDecimal("12.50", rs.getBigDecimal("AMOUNT_COL"));
            assertEquals("first", rs.getString("REMARK"));

            assertTrue(rs.next(), "第 2 行缺失");
            assertEquals(2L, rs.getLong("ID_COL"));
            assertEquals("bob", rs.getString("USER_NAME"));
            assertDecimal("7.25", rs.getBigDecimal("AMOUNT_COL"));
            assertNull(rs.getString("REMARK"), "NULL 值未保留");

            assertTrue(rs.next(), "第 3 行缺失");
            assertEquals(3L, rs.getLong("ID_COL"));
            assertEquals("中文用户", rs.getString("USER_NAME"));
            assertDecimal("0.00", rs.getBigDecimal("AMOUNT_COL"));
            assertEquals("中文备注", rs.getString("REMARK"));

            assertFalse(rs.next(), "目标表存在多余数据");
        }
    }

    private void verifyQuoted(Db db, String url, String table) throws SQLException {
        try (
            Connection conn = open(db, url);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT * FROM " + db.schema + "." + quote(db, table) + " ORDER BY 1")
        ) {
            assertTrue(rs.next(), "第 1 行缺失");
            assertEquals(1L, rs.getLong(1));
            assertEquals("Alice", rs.getString(2));
            assertDecimal("12.50", rs.getBigDecimal(3));
            assertEquals("first", rs.getString(4));

            assertTrue(rs.next(), "第 2 行缺失");
            assertEquals(2L, rs.getLong(1));
            assertEquals("bob", rs.getString(2));
            assertDecimal("7.25", rs.getBigDecimal(3));
            assertNull(rs.getString(4), "NULL 值未保留");

            assertTrue(rs.next(), "第 3 行缺失");
            assertEquals(3L, rs.getLong(1));
            assertEquals("中文用户", rs.getString(2));
            assertDecimal("0.00", rs.getBigDecimal(3));
            assertEquals("中文备注", rs.getString(4));

            assertFalse(rs.next(), "目标表存在多余数据");
        }
    }

    private String quote(Db db, String identifier) {
        return db == Db.MYSQL ? "`" + identifier + "`" : "\"" + identifier + "\"";
    }

    private void assertDecimal(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "数值不一致，期望 " + expected + "，实际 " + actual);
    }

    private String job(Db sourceDb, String sourceUrl, String sourceTable,
                       Db targetDb, String targetUrl, String targetTable) {
        return job(sourceDb, sourceUrl, sourceTable, targetDb, targetUrl, targetTable, null);
    }

    private String job(Db sourceDb, String sourceUrl, String sourceTable,
                       Db targetDb, String targetUrl, String targetTable, String namingStrategy) {
        String naming = namingStrategy == null || namingStrategy.isBlank()
            ? ""
            : ",\n                  \"namingStrategy\": \"" + namingStrategy + "\"";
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
                  "schema": "%s",
                  "table": "%s",
                  "model": "overwrite"%s
                }
              ],
              "connections": [
                { "sourceId": "source", "targetId": "sink", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            config(sourceDb, sourceUrl), sourceDb.schema, sourceTable,
            config(targetDb, targetUrl), targetDb.schema, targetTable, naming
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

    private String qualified(Db db, String table) {
        return db.schema + "." + table;
    }

    private String tableName(String base, Db db) {
        return db == Db.ORACLE ? base.toUpperCase(Locale.ROOT) : base.toLowerCase(Locale.ROOT);
    }

    private String url(Db db, Path duckdbFile) {
        return db == Db.DUCKDB ? "jdbc:duckdb:" + duckdbFile.toAbsolutePath() : db.url;
    }

    private boolean canConnect(Db db) {
        if (db == Db.DUCKDB) {
            return true;
        }
        try (Connection ignored = DriverManager.getConnection(db.url, db.username, db.password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void execute(Db db, String url, String sql) throws SQLException {
        try (Connection conn = openForSetup(db, url); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private Connection openForSetup(Db db, String url) throws SQLException {
        if (db == Db.DUCKDB) {
            return DriverManager.getConnection(url);
        }
        return DriverManager.getConnection(url, db.username, db.password);
    }

    private Connection open(Db db, String url) throws SQLException {
        if (db == Db.DUCKDB) {
            DatasourceInfo datasource = new DatasourceInfo();
            datasource.setUrl(url);
            datasource.setDriver(db.driver);
            datasource.setType(db.typeCode);
            return DBUtils.getConnection(datasource);
        }
        return DriverManager.getConnection(url, db.username, db.password);
    }

    private void dropQuietly(Db db, String url, String table) {
        try {
            execute(db, url, "DROP TABLE " + qualified(db, table));
        } catch (Exception ignored) {
        }
    }

    private void dropQuietlyQuoted(Db db, String url, String table) {
        try {
            execute(db, url, "DROP TABLE " + db.schema + "." + quote(db, table));
        } catch (Exception ignored) {
        }
    }

    private void deleteDuckdb(String url) {
        DBUtils.closePool(url, null);
        String file = url.substring("jdbc:duckdb:".length());
        new File(file).delete();
        new File(file + ".wal").delete();
    }

    enum Db {
        MYSQL("mysql", "m", MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, MYSQL_DRIVER, MYSQL_SCHEMA),
        ORACLE("oracle", "o", ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, ORACLE_DRIVER, ORACLE_SCHEMA),
        POSTGRESQL("postgresql", "p", PG_URL, PG_USER, PG_PASSWORD, PG_DRIVER, PG_SCHEMA),
        DUCKDB("duckdb", "d", null, null, null, "org.duckdb.DuckDBDriver", "main");

        private final String typeCode;
        private final String shortCode;
        private final String url;
        private final String username;
        private final String password;
        private final String driver;
        private final String schema;

        Db(String typeCode, String shortCode, String url, String username, String password,
           String driver, String schema) {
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
