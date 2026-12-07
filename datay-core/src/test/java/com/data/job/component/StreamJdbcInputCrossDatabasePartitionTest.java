package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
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
 * MySQL / Oracle / PostgreSQL / DuckDB 作为源端时的 splitSize 分区读取验证。
 *
 * <p>每张源表 203 行、单列主键、splitSize=50，预期生成 5 个分区。4 个并发线程共享同一个
 * 分区 SQL 队列，验证每条 SQL 只执行一次、每行恰好读取一次，并逐行校验字符串、DECIMAL
 * 和 NULL 值。</p>
 */
class StreamJdbcInputCrossDatabasePartitionTest extends ComponentTestBase {

    private static final int ROW_COUNT = 203;
    private static final int SPLIT_SIZE = 50;
    private static final int WORKERS = 4;
    private static final int EXPECTED_PARTITIONS = 5;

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

    static Stream<Arguments> sources() {
        return Stream.of(
            Arguments.of(Db.MYSQL),
            Arguments.of(Db.ORACLE),
            Arguments.of(Db.POSTGRESQL),
            Arguments.of(Db.DUCKDB)
        );
    }

    @AfterEach
    void closePools() {
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        DBUtils.closePool(PG_URL, PG_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sources")
    @Timeout(180000)
    void partitionedReadReturnsEachRowExactlyOnce(Db db) throws Exception {
        assumeTrue(canConnect(db), db + " 不可用，跳过");

        String table = tableName("PS_READ_" + db.shortCode + "_SRC", db);
        String url = url(db);
        try {
            dropQuietly(db, url, table);
            createTable(db, url, table, true);

            CapturingInput input = new CapturingInput();
            initComponent(input, "ps-read-" + db.shortCode, "StreamJdbcInput");
            DatasourceInfo datasource = datasource(db, url);
            input.setDatasource(datasource);
            input.setSchema(db.schema);
            input.setTable(table);
            input.setParallelism(WORKERS);
            input.setSplitSize(SPLIT_SIZE);

            runWorkers(input, WORKERS);

            assertEquals(EXPECTED_PARTITIONS, input.queries.size(),
                db + " 203 行按 splitSize=50 应生成 5 个分区查询，实际: " + input.queries);
            input.queries.forEach(sql -> assertTrue(sql.toUpperCase(Locale.ROOT).contains("ID_COL >="),
                db + " 分区 SQL 应包含主键区间: " + sql));

            assertEquals(ROW_COUNT, input.totalRows.get(),
                db + " 读取总行数应等于源表行数（不能重复读取）");
            assertEquals(ROW_COUNT, input.rows.size(),
                db + " 应读取到 203 个不同主键");

            for (int id = 1; id <= ROW_COUNT; id++) {
                JSONObject row = input.rows.get(id);
                assertNotNull(row, db + " 缺少主键 " + id);
                assertEquals(nameFor(id), getIgnoreCase(row, "USER_NAME"), db + " 主键 " + id + " 名称不一致");
                BigDecimal actualAmount = toDecimal(getIgnoreCase(row, "AMOUNT_COL"));
                assertEquals(0, amountFor(id).compareTo(actualAmount),
                    db + " 主键 " + id + " 金额不一致，期望 " + amountFor(id) + "，实际 " + actualAmount);
                assertEquals(remarkFor(id), getIgnoreCase(row, "REMARK"), db + " 主键 " + id + " 备注不一致");
            }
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

    private void createTable(Db db, String url, String table, boolean primaryKey) throws SQLException {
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

    private static Object getIgnoreCase(JSONObject row, String name) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static BigDecimal toDecimal(Object value) {
        return value instanceof BigDecimal decimal ? decimal : new BigDecimal(String.valueOf(value));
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
            ? "jdbc:duckdb:" + tempDir.resolve("ps-read-" + System.nanoTime() + ".duckdb").toAbsolutePath()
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
