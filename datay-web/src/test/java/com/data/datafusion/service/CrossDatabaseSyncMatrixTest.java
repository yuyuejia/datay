package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.datafusion.domain.DataCompareTask;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.service.FileStorageConfigService.FileStorageConfig;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import com.data.job.TaskLogger;
import com.data.metadata.util.DBUtils;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * MySQL / PostgreSQL / Oracle / DuckDB 四库两两全量同步验证矩阵。
 *
 * <p>覆盖 12 个有方向的组合（4 × 3），每个组合都通过产品 ETL 链路
 * {@code StreamJdbcInput -> StreamJdbcOutput} 自动建表并写入，再用
 * {@code DataCompareService} 逐字段比对源表与目标表。</p>
 *
 * <p>数据覆盖中文、NULL、负数、高精度小数、浮点、时间、长文本和二进制，
 * 目标是确认任意两库之间都能完成建表、类型映射和值级同步。</p>
 */
class CrossDatabaseSyncMatrixTest {

    private static final String MYSQL_SERVER_URL =
        "jdbc:mysql://127.0.0.1:3306/?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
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

    private static final String SOURCE_TABLE = "xdb_sync_src";

    /** 除主键外参与逐字段比对的列。 */
    private static final List<String> COMPARE_COLUMNS = List.of(
        "name",
        "amount",
        "ratio",
        "flag",
        "created_at",
        "birth_date",
        "content",
        "payload"
    );

    private static final Set<String> TEMPORAL_COLUMNS = Set.of("created_at", "birth_date");

    private static final byte[] SMALL_PAYLOAD = new byte[] { 0, 1, 2, 3, 127, -1, -128 };
    private static final byte[] LARGE_PAYLOAD = largePayload();
    private static final String LONG_CONTENT = "长文本".repeat(300);

    private static final int EXPECTED_ROWS = 4;

    private final List<Db> databases = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (Db db : databases) {
            try {
                dropTable(db, db.schema, SOURCE_TABLE);
            } catch (Exception ignored) {
                // ignore
            }
            for (Db other : databases) {
                try {
                    dropTable(db, db.schema, targetTable(other, db));
                } catch (Exception ignored) {
                    // ignore
                }
            }
        }
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        DBUtils.closePool(PG_URL, PG_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
        databases.clear();
    }

    @Test
    @Timeout(900)
    void syncsEveryOrderedPairWithAllFields(@TempDir Path tempDir) throws Exception {
        assumeTrue(canConnect(MYSQL_SERVER_URL, MYSQL_USER, MYSQL_PASSWORD), "本地 MySQL 不可用，跳过四库同步矩阵");
        assumeTrue(canConnect(PG_URL, PG_USER, PG_PASSWORD), "本地 PostgreSQL 不可用，跳过四库同步矩阵");
        assumeTrue(canConnect(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD), "本地 Oracle 不可用，跳过四库同步矩阵");

        String duckUrl = "jdbc:duckdb:" + tempDir.resolve("sync_matrix.duckdb").toAbsolutePath();

        databases.add(new Db("mysql", "MYSQL", MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, MYSQL_SCHEMA, "com.mysql.cj.jdbc.Driver"));
        databases.add(new Db("postgresql", "POSTGRESQL", PG_URL, PG_USER, PG_PASSWORD, PG_SCHEMA, "org.postgresql.Driver"));
        databases.add(new Db("oracle", "ORACLE", ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, ORACLE_SCHEMA, "oracle.jdbc.OracleDriver"));
        databases.add(new Db("duckdb", "DUCKDB", duckUrl, null, null, "main", "org.duckdb.DuckDBDriver"));

        for (Db db : databases) {
            prepareSource(db);
        }

        List<String> summary = new ArrayList<>();
        for (Db source : databases) {
            for (Db target : databases) {
                if (source == target) {
                    continue;
                }
                String targetTable = targetTable(source, target);
                dropTable(target, target.schema, targetTable);

                runMigration(source, target, targetTable);
                CompareResult result = runDataCompare(tempDir, source, target, targetTable);
                assertCompareResult(source, target, result);
                assertTargetSchema(target, targetTable);

                String line = source.name + " -> " + target.name + " " + result;
                summary.add(line);
                System.out.println("[同步矩阵] " + line);
            }
        }

        System.out.println("[同步矩阵] 全部 " + summary.size() + " 个方向通过");
        assertThat(summary).hasSize(12);
    }

    private void assertCompareResult(Db source, Db target, CompareResult result) {
        String pair = source.name + " -> " + target.name;
        assertThat(result.leftRows()).as(pair + " 源表行数").isEqualTo(EXPECTED_ROWS);
        assertThat(result.rightRows()).as(pair + " 目标表行数").isEqualTo(EXPECTED_ROWS);
        assertThat(result.sameRows()).as(pair + " 完全一致行数").isEqualTo(EXPECTED_ROWS);
        assertThat(result.diffRows()).as(pair + " 差异行数").isZero();
        assertThat(result.valueDiffRows()).as(pair + " 值差异行数").isZero();
        assertThat(result.onlyLeftRows()).as(pair + " 仅源表存在行数").isZero();
        assertThat(result.onlyRightRows()).as(pair + " 仅目标表存在行数").isZero();
    }

    private void prepareSource(Db db) throws Exception {
        dropTable(db, db.schema, SOURCE_TABLE);
        execute(db, sourceDdl(db));
        insertRows(db);
    }

    private String sourceDdl(Db db) {
        String qualified = qualifiedName(db, SOURCE_TABLE);
        return switch (db.name) {
            case "mysql" -> "CREATE TABLE " + qualified + " ("
                + "id BIGINT NOT NULL, "
                + "name VARCHAR(100), "
                + "amount DECIMAL(18,2), "
                + "ratio DOUBLE, "
                + "flag INT, "
                + "created_at DATETIME, "
                + "birth_date DATE, "
                + "content TEXT, "
                + "payload BLOB, "
                + "PRIMARY KEY (id))";
            case "postgresql" -> "CREATE TABLE " + qualified + " ("
                + "id BIGINT NOT NULL, "
                + "name VARCHAR(100), "
                + "amount NUMERIC(18,2), "
                + "ratio DOUBLE PRECISION, "
                + "flag INTEGER, "
                + "created_at TIMESTAMP, "
                + "birth_date DATE, "
                + "content TEXT, "
                + "payload BYTEA, "
                + "PRIMARY KEY (id))";
            case "oracle" -> "CREATE TABLE " + qualified + " ("
                + "ID NUMBER(19) NOT NULL, "
                + "NAME VARCHAR2(100), "
                + "AMOUNT NUMBER(18,2), "
                + "RATIO BINARY_DOUBLE, "
                + "FLAG NUMBER(10), "
                + "CREATED_AT TIMESTAMP, "
                + "BIRTH_DATE DATE, "
                + "CONTENT CLOB, "
                + "PAYLOAD BLOB, "
                + "PRIMARY KEY (ID))";
            case "duckdb" -> "CREATE TABLE " + qualified + " ("
                + "id BIGINT NOT NULL, "
                + "name VARCHAR, "
                + "amount DECIMAL(18,2), "
                + "ratio DOUBLE, "
                + "flag INTEGER, "
                + "created_at TIMESTAMP, "
                + "birth_date DATE, "
                + "content VARCHAR, "
                + "payload BLOB, "
                + "PRIMARY KEY (id))";
            default -> throw new IllegalArgumentException("未知数据库: " + db.name);
        };
    }

    private void insertRows(Db db) throws Exception {
        String sql = "INSERT INTO " + qualifiedName(db, SOURCE_TABLE)
            + " (id, name, amount, ratio, flag, created_at, birth_date, content, payload)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection connection = connect(db); PreparedStatement ps = connection.prepareStatement(sql)) {
            addRow(
                ps,
                1L,
                "张三-Alice",
                new BigDecimal("12345.67"),
                3.1415926535d,
                1,
                Timestamp.valueOf("2024-03-15 12:34:56"),
                java.sql.Date.valueOf("1990-01-01"),
                "中文内容\n第二行",
                SMALL_PAYLOAD
            );
            addRow(
                ps,
                2L,
                "bob",
                new BigDecimal("-9876.54"),
                -2.5d,
                0,
                Timestamp.valueOf("1970-01-02 00:00:01"),
                java.sql.Date.valueOf("2000-02-29"),
                null,
                null
            );
            addRow(
                ps,
                3L,
                null,
                new BigDecimal("0.00"),
                0.0d,
                0,
                null,
                null,
                null,
                null
            );
            addRow(
                ps,
                4L,
                "长名字" + "中".repeat(20),
                new BigDecimal("9999999999999999.99"),
                123.456d,
                1,
                Timestamp.valueOf("2025-12-31 23:59:59"),
                java.sql.Date.valueOf("2024-02-29"),
                LONG_CONTENT,
                LARGE_PAYLOAD
            );
        }
    }

    private void addRow(
        PreparedStatement ps,
        long id,
        String name,
        BigDecimal amount,
        double ratio,
        int flag,
        Timestamp createdAt,
        java.sql.Date birthDate,
        String content,
        byte[] payload
    ) throws Exception {
        ps.setLong(1, id);
        ps.setString(2, name);
        ps.setBigDecimal(3, amount);
        ps.setDouble(4, ratio);
        ps.setInt(5, flag);
        ps.setTimestamp(6, createdAt);
        ps.setDate(7, birthDate);
        ps.setString(8, content);
        ps.setBytes(9, payload);
        ps.executeUpdate();
    }

    private void runMigration(Db source, Db target, String targetTable) throws Exception {
        String job = """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "type": "%s",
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
            source.type,
            source.url,
            source.driver,
            orEmpty(source.user),
            orEmpty(source.password),
            source.schema,
            source.schema,
            SOURCE_TABLE,
            target.type,
            target.url,
            target.driver,
            orEmpty(target.user),
            orEmpty(target.password),
            target.schema,
            target.schema,
            targetTable
        );
        new ETLFlowTask().runJob(job);
    }

    private CompareResult runDataCompare(Path tempDir, Db source, Db target, String targetTable) throws Exception {
        String pair = source.name + "-" + target.name;
        String instanceCode = "xdb-sync-" + pair + "-" + System.currentTimeMillis();
        String runDir = "data-compare/xdb-sync/" + pair;
        String resultPath = runDir + "/diff_result_" + instanceCode + ".csv";
        String summaryPath = runDir + "/summary_" + instanceCode + ".csv";
        Files.createDirectories(tempDir.resolve("tenants/test/" + runDir));

        DataCompareTask task = new DataCompareTask();
        task.setTaskName("verify-xdb-" + pair);
        task.setLeftTable(SOURCE_TABLE);
        task.setRightTable(targetTable);
        task.setLeftWhere("");
        task.setRightWhere("");

        DataCompareSqlBuilder builder = new DataCompareSqlBuilder();
        String compareSql = builder.buildCompareSql(
            "0",
            List.of("id"),
            COMPARE_COLUMNS,
            false,
            false,
            TEMPORAL_COLUMNS
        );
        FileStorageConfig storage = new FileStorageConfig();
        storage.type = "local";
        storage.localBasePath = tempDir.toString();
        String exportSql = builder.buildExportSql(
            storage,
            "tenants/test",
            resultPath,
            summaryPath,
            "CSV",
            DataCompareSqlBuilder.tableName(DataCompareSqlBuilder.RESULT_TABLE, "0"),
            DataCompareSqlBuilder.tableName(DataCompareSqlBuilder.SUMMARY_TABLE, "0")
        );

        DataCompareService service = new DataCompareService(null, null, null, null, null, null, null, null, null);
        String jobJson = service.buildJobJson(
            task,
            dataSource(source),
            dataSource(target),
            source.schema,
            target.schema,
            compareSql,
            exportSql
        );
        runEtl(jobJson, instanceCode);

        Path summaryFile = tempDir.resolve("tenants/test/" + summaryPath);
        Path resultFile = tempDir.resolve("tenants/test/" + resultPath);
        assertThat(summaryFile).as(pair + " 汇总文件").exists();
        assertThat(resultFile).as(pair + " 差异文件").exists();

        List<String> values = DataCompareResultService.parseCsvLine(Files.readAllLines(summaryFile).get(1));
        List<String> resultLines = Files.readAllLines(resultFile);
        if (resultLines.size() > 1) {
            System.out.println("[同步矩阵] " + pair + " 差异明细：");
            resultLines.forEach(System.out::println);
        }
        return new CompareResult(
            Long.parseLong(values.get(0)),
            Long.parseLong(values.get(1)),
            Long.parseLong(values.get(2)),
            Long.parseLong(values.get(3)),
            Long.parseLong(values.get(4)),
            Long.parseLong(values.get(5)),
            Long.parseLong(values.get(6))
        );
    }

    private void assertTargetSchema(Db db, String table) throws Exception {
        Map<String, String> types = readColumnTypes(db, table);
        String pair = db.name + "." + table;
        assertThat(types).as(pair + " 字段数量").hasSize(9);
        assertType(types, pair, "id", "BIGINT", "NUMBER", "DECIMAL", "NUMERIC", "INT", "INTEGER");
        assertType(
            types,
            pair,
            "name",
            "VARCHAR",
            "VARCHAR2",
            "CHAR",
            "BPCHAR",
            "TEXT",
            "LONGTEXT",
            "CLOB",
            "CHARACTER VARYING"
        );
        assertType(types, pair, "amount", "DECIMAL", "NUMERIC", "NUMBER");
        assertType(types, pair, "ratio", "DOUBLE", "DOUBLE PRECISION", "FLOAT", "BINARY_DOUBLE", "REAL");
        assertType(types, pair, "flag", "INT", "INTEGER", "BIGINT", "SMALLINT", "NUMBER", "TINYINT", "DECIMAL", "NUMERIC");
        assertType(types, pair, "created_at", "TIMESTAMP", "TIMESTAMP WITHOUT TIME ZONE", "TIMESTAMP WITH TIME ZONE", "DATETIME", "DATE");
        assertType(types, pair, "birth_date", "DATE", "TIMESTAMP", "TIMESTAMP WITHOUT TIME ZONE", "DATETIME");
        assertType(
            types,
            pair,
            "content",
            "TEXT",
            "MEDIUMTEXT",
            "LONGTEXT",
            "VARCHAR",
            "VARCHAR2",
            "CHARACTER VARYING",
            "CLOB"
        );
        assertType(
            types,
            pair,
            "payload",
            "BLOB",
            "LONGBLOB",
            "MEDIUMBLOB",
            "TINYBLOB",
            "BYTEA",
            "BINARY",
            "VARBINARY"
        );
    }

    private void assertType(Map<String, String> types, String pair, String column, String... allowed) {
        String actual = types.get(column);
        assertThat(actual).as(pair + " 字段 " + column + " 应存在").isNotNull();
        String normalized = actual.toUpperCase(Locale.ROOT);
        assertThat(allowed)
            .as(pair + " 字段 " + column + " 实际类型=" + actual)
            .anyMatch(type -> normalized.equals(type) || normalized.startsWith(type + "("));
    }

    private Map<String, String> readColumnTypes(Db db, String table) throws Exception {
        Map<String, String> types = new LinkedHashMap<>();
        String sql;
        if ("oracle".equals(db.name)) {
            sql = "SELECT COLUMN_NAME, DATA_TYPE FROM ALL_TAB_COLUMNS WHERE OWNER = '"
                + ORACLE_SCHEMA
                + "' AND TABLE_NAME = '"
                + table.toUpperCase(Locale.ROOT)
                + "' ORDER BY COLUMN_ID";
        } else {
            sql = "SELECT column_name, data_type FROM information_schema.columns WHERE table_schema = '"
                + db.schema
                + "' AND table_name = '"
                + table.toLowerCase(Locale.ROOT)
                + "' ORDER BY ordinal_position";
        }
        try (Connection connection = connect(db); Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                types.put(rs.getString(1).toLowerCase(Locale.ROOT), rs.getString(2));
            }
        }
        return types;
    }

    private void runEtl(String jobJson, String instanceCode) throws Exception {
        TaskInstance taskInstance = new TaskInstance();
        taskInstance.setJobCode("xdb-sync-verify");
        taskInstance.setInstanceCode(instanceCode);
        taskInstance.setJobContext(jobJson);
        taskInstance.setType(TaskConstants.TASK_TYPE_ETL);

        TaskLogger logger = new TaskLogger("xdb-sync-verify", instanceCode);
        try {
            new ETLFlowTask(taskInstance, logger).runJob(jobJson);
        } finally {
            logger.closeLogFile();
        }
    }

    private DataSourceDTO dataSource(Db db) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setType(db.type);
        dto.setUrl(db.url);
        dto.setUsername(db.user);
        dto.setPassword(db.password);
        dto.setSchemaName(db.schema);
        dto.setHostname("127.0.0.1");
        return dto;
    }

    private static String targetTable(Db source, Db target) {
        return "xdb_tgt_" + shortName(source) + "_" + shortName(target);
    }

    private static String shortName(Db db) {
        return switch (db.name) {
            case "mysql" -> "m";
            case "postgresql" -> "p";
            case "oracle" -> "o";
            case "duckdb" -> "d";
            default -> db.name;
        };
    }

    private static String qualifiedName(Db db, String table) {
        return db.schema + "." + ("oracle".equals(db.name) ? table.toUpperCase(Locale.ROOT) : table.toLowerCase(Locale.ROOT));
    }

    private void dropTable(Db db, String schema, String table) {
        try {
            execute(db, "DROP TABLE " + qualifiedName(db, table));
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }

    private void execute(Db db, String sql) throws Exception {
        try (Connection connection = connect(db); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private Connection connect(Db db) throws Exception {
        if ("duckdb".equals(db.name)) {
            // 与 DuckDbDataSourceProvider 保持一致的连接配置，否则同一文件会因配置不同被拒绝打开。
            Properties properties = new Properties();
            properties.setProperty("jdbc_stream_results", "true");
            return DriverManager.getConnection(db.url, properties);
        }
        if (db.user == null) {
            return DriverManager.getConnection(db.url);
        }
        return DriverManager.getConnection(db.url, db.user, db.password);
    }

    private static boolean canConnect(String url, String user, String password) {
        try (Connection ignored = DriverManager.getConnection(url, user, password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    private static byte[] largePayload() {
        byte[] bytes = new byte[1000];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i % 251);
        }
        return bytes;
    }

    private record Db(
        String name,
        String type,
        String url,
        String user,
        String password,
        String schema,
        String driver
    ) {}

    private record CompareResult(
        long leftRows,
        long rightRows,
        long sameRows,
        long valueDiffRows,
        long onlyLeftRows,
        long onlyRightRows,
        long diffRows
    ) {}
}
