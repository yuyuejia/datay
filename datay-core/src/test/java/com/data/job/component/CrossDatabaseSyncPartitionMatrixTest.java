package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * MySQL / Oracle / PostgreSQL / DuckDB 全量同步的分区 / 不分区端到端矩阵验证。
 *
 * <p>每个源库到每个目标库都执行两种场景：</p>
 * <ol>
 *   <li><b>分区</b>：203 行、单列主键、splitSize=50、parallelism=4，预期 5 个分区；</li>
 *   <li><b>不分区</b>：203 行、单列主键、splitSize=1000000、parallelism=1，预期 1 个整表查询；</li>
 *   <li><b>无主键兜底</b>：源库无主键、splitSize=10、parallelism=4，预期整表作为一个分区。</li>
 * </ol>
 *
 * <p>同步完成后逐行校验主键连续性、字符串、DECIMAL 精度和 NULL 值，确认无重复、无遗漏、无错值。</p>
 */
public class CrossDatabaseSyncPartitionMatrixTest {

    private static final int ROW_COUNT = 203;
    private static final int PARTITION_SPLIT_SIZE = 50;
    private static final int PARTITION_WORKERS = 4;
    private static final int NO_SPLIT_SIZE = 1_000_000;
    private static final int NO_SPLIT_WORKERS = 1;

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

    static Stream<Arguments> directions() {
        List<Arguments> arguments = new ArrayList<>();
        for (Db source : Db.values()) {
            for (Db target : Db.values()) {
                arguments.add(Arguments.of(source, target));
            }
        }
        return arguments.stream();
    }

    static Stream<Arguments> sources() {
        return Stream.of(Db.values()).map(Arguments::of);
    }

    @AfterEach
    void closePools() {
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        DBUtils.closePool(PG_URL, PG_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
    }

    @ParameterizedTest(name = "{0} -> {1} [partitioned]")
    @MethodSource("directions")
    @Timeout(300000)
    void partitionedSyncPreservesData(Db sourceDb, Db targetDb) throws Exception {
        assumeTrue(canConnect(sourceDb), sourceDb + " 不可用，跳过");
        assumeTrue(canConnect(targetDb), targetDb + " 不可用，跳过");
        runScenario(sourceDb, targetDb, "part", PARTITION_SPLIT_SIZE, PARTITION_WORKERS, true);
    }

    @ParameterizedTest(name = "{0} -> {1} [whole-table]")
    @MethodSource("directions")
    @Timeout(300000)
    void wholeTableSyncPreservesData(Db sourceDb, Db targetDb) throws Exception {
        assumeTrue(canConnect(sourceDb), sourceDb + " 不可用，跳过");
        assumeTrue(canConnect(targetDb), targetDb + " 不可用，跳过");
        runScenario(sourceDb, targetDb, "whole", NO_SPLIT_SIZE, NO_SPLIT_WORKERS, true);
    }

    @ParameterizedTest(name = "{0} -> DuckDB [no-primary-key]")
    @MethodSource("sources")
    @Timeout(300000)
    void noPrimaryKeySyncsWholeTable(Db sourceDb) throws Exception {
        assumeTrue(canConnect(sourceDb), sourceDb + " 不可用，跳过");
        runScenario(sourceDb, Db.DUCKDB, "nopk", 10, PARTITION_WORKERS, false);
    }

    private void runScenario(Db sourceDb, Db targetDb, String tag, int splitSize, int parallelism,
                             boolean primaryKey) throws Exception {
        String code = "ps_" + sourceDb.shortCode + "2" + targetDb.shortCode + "_" + tag;
        String sourceTable = tableName(code + "_src", sourceDb);
        String targetTable = tableName(code + "_tgt", targetDb);
        String sourceUrl = url(sourceDb, tempDir.resolve("src-" + code + ".duckdb"));
        String targetUrl = url(targetDb, tempDir.resolve("tgt-" + code + ".duckdb"));

        try {
            dropQuietly(sourceDb, sourceUrl, sourceTable);
            dropQuietly(targetDb, targetUrl, targetTable);

            createSourceTable(sourceDb, sourceUrl, sourceTable, primaryKey);

            new ETLFlowTask().runJob(job(
                sourceDb, sourceUrl, sourceTable,
                targetDb, targetUrl, targetTable,
                splitSize, parallelism
            ));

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

    private void createSourceTable(Db db, String url, String table, boolean primaryKey) throws SQLException {
        String idType = db == Db.ORACLE ? "NUMBER(19)" : "BIGINT";
        String textType = db == Db.ORACLE ? "VARCHAR2(100)" : "VARCHAR(100)";
        String amountType = switch (db) {
            case ORACLE -> "NUMBER(18,4)";
            case POSTGRESQL -> "NUMERIC(18,4)";
            default -> "DECIMAL(18,4)";
        };
        execute(db, url, "CREATE TABLE " + qualified(db, table)
            + " (ID_COL " + idType + " NOT NULL" + (primaryKey ? " PRIMARY KEY" : "")
            + ", USER_NAME " + textType + " NOT NULL"
            + ", AMOUNT_COL " + amountType + " NOT NULL"
            + ", REMARK " + textType + ")");

        try (Connection conn = openForSetup(db, url);
             PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO " + qualified(db, table) + " (ID_COL, USER_NAME, AMOUNT_COL, REMARK) VALUES (?, ?, ?, ?)")) {
            for (int i = 1; i <= ROW_COUNT; i++) {
                ps.setLong(1, i);
                ps.setString(2, nameFor(i));
                ps.setBigDecimal(3, amountFor(i));
                ps.setString(4, remarkFor(i));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void verify(Db db, String url, String table) throws SQLException {
        try (Connection conn = open(db, url);
             Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                 "SELECT ID_COL, USER_NAME, AMOUNT_COL, REMARK FROM " + qualified(db, table) + " ORDER BY ID_COL")) {
            int expectedId = 1;
            while (rs.next()) {
                assertEquals(expectedId, rs.getLong(1),
                    db + " 目标表主键不连续，期望 " + expectedId + " 但读到 " + rs.getLong(1));
                assertEquals(nameFor(expectedId), rs.getString(2),
                    db + " 主键 " + expectedId + " 的 USER_NAME 不一致");
                BigDecimal actualAmount = rs.getBigDecimal(3);
                assertEquals(0, amountFor(expectedId).compareTo(actualAmount),
                    db + " 主键 " + expectedId + " 的 AMOUNT_COL 不一致，期望 "
                        + amountFor(expectedId) + "，实际 " + actualAmount);
                assertEquals(remarkFor(expectedId), rs.getString(4),
                    db + " 主键 " + expectedId + " 的 REMARK 不一致");
                expectedId++;
            }
            assertEquals(ROW_COUNT + 1, expectedId,
                db + " 目标表行数应完整且不能重复，期望 " + ROW_COUNT + " 行");
        }
    }

    private static String nameFor(int id) {
        return "用户-" + id + "-中文";
    }

    private static BigDecimal amountFor(int id) {
        long cents = (id % 2 == 0 ? 1 : -1) * (id * 137L + 7);
        return BigDecimal.valueOf(cents, 2);
    }

    private static String remarkFor(int id) {
        if (id % 7 == 0) {
            return null;
        }
        if (id % 11 == 0) {
            return "Quote-'\"-备注-" + id;
        }
        return "备注-" + id + "-中文";
    }

    private String job(Db sourceDb, String sourceUrl, String sourceTable,
                       Db targetDb, String targetUrl, String targetTable,
                       int splitSize, int parallelism) {
        return """
            {
              "units": [
                {
                  ".id": "source",
                  ".name": "StreamJdbcInput",
                  "sourceId": {%s},
                  "schema": "%s",
                  "table": "%s",
                  "parallelism": "%d",
                  "splitSize": %d
                },
                {
                  ".id": "sink",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {%s},
                  "schema": "%s",
                  "table": "%s",
                  "model": "overwrite"
                }
              ],
              "connections": [
                { "sourceId": "source", "targetId": "sink", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            config(sourceDb, sourceUrl), sourceDb.schema, sourceTable, parallelism, splitSize,
            config(targetDb, targetUrl), targetDb.schema, targetTable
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
