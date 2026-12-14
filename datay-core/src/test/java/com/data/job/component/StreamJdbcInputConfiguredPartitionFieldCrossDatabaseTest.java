package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * MySQL / Oracle / PostgreSQL / DuckDB 作为源端时，显式配置分区字段（非主键）的分区读取验证。
 *
 * <p>每张表 60 行、单列主键；分别把数值、字符串、DATE、TIMESTAMP 列配置为分区字段，
 * splitSize=10、parallelism=4，预期生成 6 个范围分区 + 1 个 NULL 分区。验证：</p>
 * <ul>
 *   <li>配置字段优先于主键；</li>
 *   <li>每条分区 SQL 只执行一次，每行恰好读取一次；</li>
 *   <li>NULL 分区存在且 NULL 行不丢失；</li>
 *   <li>日期时间字面量按数据库方言生成（Oracle TO_DATE/TO_TIMESTAMP，其余带引号字符串）。</li>
 * </ul>
 */
class StreamJdbcInputConfiguredPartitionFieldCrossDatabaseTest extends ComponentTestBase {

    private static final int ROW_COUNT = 60;
    private static final int SPLIT_SIZE = 10;
    private static final int WORKERS = 4;
    private static final int EXPECTED_RANGE_PARTITIONS = 6;
    private static final int EXPECTED_PARTITIONS_WITH_NULL = EXPECTED_RANGE_PARTITIONS + 1;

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

    private static final LocalDate BASE_DATE = LocalDate.of(2026, 1, 1);
    private static final LocalDateTime BASE_TIME = LocalDateTime.of(2026, 1, 1, 0, 0);

    @TempDir
    Path tempDir;

    static Stream<Arguments> configuredFields() {
        return Stream.of(Db.values()).flatMap(db -> Stream.of(
            Arguments.of(db, Field.NUM),
            Arguments.of(db, Field.STR),
            Arguments.of(db, Field.DATE),
            Arguments.of(db, Field.TIMESTAMP)
        ));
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

    @ParameterizedTest(name = "{0} / {1}")
    @MethodSource("configuredFields")
    @Timeout(180000)
    void configuredPartitionFieldReadsEachRowExactlyOnce(Db db, Field field) throws Exception {
        assumeTrue(canConnect(db), db + " 不可用，跳过");

        String table = tableName("CFG_PART_" + db.shortCode + "_" + field.code, db);
        String url = url(db);
        try {
            dropQuietly(db, url, table);
            createTable(db, url, table);

            CapturingInput input = new CapturingInput();
            initComponent(input, "cfg-part-" + db.shortCode + "-" + field.code, "StreamJdbcInput");
            input.setDatasource(datasource(db, url));
            input.setSchema(db.schema);
            input.setTable(table);
            input.setPartitionColumn(field.column);
            input.setParallelism(WORKERS);
            input.setSplitSize(SPLIT_SIZE);

            runWorkers(input, WORKERS);

            String upperQueries = String.join("\n", input.queries).toUpperCase(Locale.ROOT);
            assertEquals(EXPECTED_PARTITIONS_WITH_NULL, input.queries.size(),
                db + " / " + field + " 应生成 " + EXPECTED_RANGE_PARTITIONS
                    + " 个范围分区和 1 个 NULL 分区，实际: " + input.queries);
            assertTrue(input.queries.stream().allMatch(sql -> upperContains(sql, field.column)),
                db + " / " + field + " 分区 SQL 应使用配置字段 " + field.column + ": " + input.queries);
            assertFalse(input.queries.stream().anyMatch(sql -> upperContains(sql, "ID_COL >=")),
                db + " / " + field + " 不应回退主键分区: " + input.queries);
            assertTrue(upperQueries.contains(field.column + " IS NULL"),
                db + " / " + field + " 应包含 NULL 分区: " + input.queries);

            assertEquals(ROW_COUNT, input.totalRows.get(),
                db + " / " + field + " 读取总行数必须等于源表行数，不能重复读取");
            assertEquals(ROW_COUNT, input.rows.size(),
                db + " / " + field + " 应读取到 " + ROW_COUNT + " 个不同主键");
            for (int id = 1; id <= ROW_COUNT; id++) {
                JSONObject row = input.rows.get(id);
                assertNotNull(row, db + " / " + field + " 缺少主键 " + id);
                assertEquals("row-" + id, getIgnoreCase(row, "DATA_COL"),
                    db + " / " + field + " 主键 " + id + " 的数据不一致");
            }

            if (field == Field.DATE || field == Field.TIMESTAMP) {
                assertTemporalLiteral(db, field, input.queries);
            }
        } finally {
            dropQuietly(db, url, table);
            if (db == Db.DUCKDB) {
                deleteDuckdb(url);
            }
        }
    }

    @ParameterizedTest(name = "{0} / missing field")
    @MethodSource("sources")
    @Timeout(180000)
    void missingConfiguredPartitionFieldFallsBackToPrimaryKey(Db db) throws Exception {
        assumeTrue(canConnect(db), db + " 不可用，跳过");

        String table = tableName("CFG_PART_MISS_" + db.shortCode, db);
        String url = url(db);
        try {
            dropQuietly(db, url, table);
            createTable(db, url, table);

            CapturingInput input = new CapturingInput();
            initComponent(input, "cfg-part-missing-" + db.shortCode, "StreamJdbcInput");
            input.setDatasource(datasource(db, url));
            input.setSchema(db.schema);
            input.setTable(table);
            input.setPartitionColumn("NOT_EXISTS_COLUMN");
            input.setParallelism(WORKERS);
            input.setSplitSize(SPLIT_SIZE);

            runWorkers(input, WORKERS);

            assertEquals(EXPECTED_RANGE_PARTITIONS, input.queries.size(),
                db + " 配置字段不存在时应回退主键并生成 " + EXPECTED_RANGE_PARTITIONS
                    + " 个分区，实际: " + input.queries);
            assertTrue(input.queries.stream().allMatch(sql -> upperContains(sql, "ID_COL >=")),
                db + " 配置字段不存在时应使用主键 ID_COL 分区: " + input.queries);
            assertEquals(ROW_COUNT, input.totalRows.get(), db + " 回退主键后读取总行数不正确");
            assertEquals(ROW_COUNT, input.rows.size(), db + " 回退主键后应读取到 " + ROW_COUNT + " 个不同主键");
        } finally {
            dropQuietly(db, url, table);
            if (db == Db.DUCKDB) {
                deleteDuckdb(url);
            }
        }
    }

    private void runWorkers(CapturingInput input, int workers) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                final int index = i;
                futures.add(pool.submit(() -> {
                    input.setWorkerIndex(index);
                    start.await();
                    input.execute(new FlowFile());
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(120, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private void createTable(Db db, String url, String table) throws SQLException {
        String idType = db == Db.ORACLE ? "NUMBER(19)" : "BIGINT";
        String numberType = db == Db.ORACLE ? "NUMBER(10)" : "INT";
        String textType = db == Db.ORACLE ? "VARCHAR2(30)" : "VARCHAR(30)";
        String timestampType = db == Db.MYSQL ? "DATETIME" : "TIMESTAMP";
        execute(db, url, "CREATE TABLE " + qualified(db, table)
            + " (ID_COL " + idType + " NOT NULL PRIMARY KEY"
            + ", PART_NUM " + numberType
            + ", PART_STR " + textType
            + ", PART_DATE DATE"
            + ", PART_TS " + timestampType
            + ", DATA_COL " + textType + " NOT NULL)");

        try (Connection conn = openForSetup(db, url);
             PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO " + qualified(db, table)
                     + " (ID_COL, PART_NUM, PART_STR, PART_DATE, PART_TS, DATA_COL)"
                     + " VALUES (?, ?, ?, ?, ?, ?)")) {
            for (int i = 1; i <= ROW_COUNT; i++) {
                ps.setLong(1, i);
                if (i % 7 == 0) {
                    ps.setNull(2, Types.INTEGER);
                } else {
                    ps.setInt(2, i);
                }
                if (i % 9 == 0) {
                    ps.setNull(3, Types.VARCHAR);
                } else {
                    ps.setString(3, String.valueOf((char) ('a' + (i % 20)))
                        + String.format(Locale.ROOT, "%02d", i));
                }
                if (i % 13 == 0) {
                    ps.setNull(4, Types.DATE);
                } else {
                    ps.setDate(4, Date.valueOf(BASE_DATE.plusDays(i)));
                }
                if (i % 11 == 0) {
                    ps.setNull(5, Types.TIMESTAMP);
                } else {
                    ps.setTimestamp(5, Timestamp.valueOf(BASE_TIME.plusMinutes(i)));
                }
                ps.setString(6, "row-" + i);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /**
     * 校验日期/时间字面量：Oracle 使用 TO_DATE/TO_TIMESTAMP，其余数据库使用标准带引号字符串。
     */
    private void assertTemporalLiteral(Db db, Field field, List<String> queries) {
        String upper = String.join("\n", queries).toUpperCase(Locale.ROOT);
        if (db == Db.ORACLE) {
            if (field == Field.DATE) {
                assertTrue(upper.contains("TO_DATE('") && upper.contains("'YYYY-MM-DD'"),
                    db + " DATE 分区应使用 TO_DATE 字面量: " + queries);
            } else {
                assertTrue(upper.contains("TO_TIMESTAMP('") && upper.contains("'YYYY-MM-DD HH24:MI:SS'"),
                    db + " TIMESTAMP 分区应使用 TO_TIMESTAMP 字面量: " + queries);
            }
            return;
        }
        assertFalse(upper.contains("TO_DATE("), db + " 不应使用 Oracle TO_DATE: " + queries);
        assertFalse(upper.contains("TO_TIMESTAMP("), db + " 不应使用 Oracle TO_TIMESTAMP: " + queries);
        if (field == Field.DATE) {
            assertTrue(queries.stream().anyMatch(sql -> sql.matches(".*'\\d{4}-\\d{2}-\\d{2}'.*")),
                db + " DATE 分区应使用带引号的日期字符串: " + queries);
        } else {
            assertTrue(queries.stream().anyMatch(
                    sql -> sql.matches(".*'\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}'.*")),
                db + " TIMESTAMP 分区应使用带引号的日期时间字符串: " + queries);
        }
    }

    private static boolean upperContains(String sql, String text) {
        return sql.toUpperCase(Locale.ROOT).contains(text.toUpperCase(Locale.ROOT));
    }

    private static Object getIgnoreCase(JSONObject row, String name) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private DatasourceInfo datasource(Db db, String url) {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType(db.typeCode);
        datasource.setUrl(url);
        datasource.setDriver(db.driver);
        datasource.setDbschema(db.schema);
        if (db.username != null) {
            datasource.setUsername(db.username);
            datasource.setPassword(db.password);
        }
        return datasource;
    }

    private String url(Db db) {
        return db == Db.DUCKDB
            ? "jdbc:duckdb:" + tempDir.resolve("cfg-part-" + System.nanoTime() + ".duckdb").toAbsolutePath()
            : db.url;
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

    private String qualified(Db db, String table) {
        return db.schema + "." + table;
    }

    private String tableName(String base, Db db) {
        return db == Db.ORACLE ? base.toUpperCase(Locale.ROOT) : base.toLowerCase(Locale.ROOT);
    }

    private static class CapturingInput extends StreamJdbcInput {

        private final List<String> queries = new CopyOnWriteArrayList<>();
        private final Map<Integer, JSONObject> rows = new ConcurrentHashMap<>();
        private final AtomicInteger totalRows = new AtomicInteger();

        @Override
        protected void migrateDataByQuery(Connection srcConn, TableMeta srcTable, String tableIncrColumn,
                                          String srcQuery) throws SQLException {
            queries.add(srcQuery);
            super.migrateDataByQuery(srcConn, srcTable, tableIncrColumn, srcQuery);
        }

        @Override
        protected void emitBatch(List<JSONObject> batchRecords, TableMeta srcTable) {
            for (JSONObject record : batchRecords) {
                Object id = getIgnoreCase(record, "ID_COL");
                rows.put(((Number) id).intValue(), record);
                totalRows.incrementAndGet();
            }
        }
    }

    enum Field {
        NUM("NUM", "PART_NUM"),
        STR("STR", "PART_STR"),
        DATE("DATE", "PART_DATE"),
        TIMESTAMP("TS", "PART_TS");

        private final String code;
        private final String column;

        Field(String code, String column) {
            this.code = code;
            this.column = column;
        }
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
