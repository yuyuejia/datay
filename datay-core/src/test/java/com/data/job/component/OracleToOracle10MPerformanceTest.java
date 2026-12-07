package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.ETLFlowTask;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Oracle -> Oracle 1000 万行大表同步性能验证（默认不运行）。
 *
 * <p>运行方式：</p>
 * <pre>
 * # 首次会创建并加载 1000 万行源表，然后执行整表扫描场景
 * mvn -pl datay-core -Dtest=OracleToOracle10MPerformanceTest \
 *     -Doracle.perf.10m=true -Doracle.perf.scenario=whole test
 *
 * # 分区场景（4 线程，splitSize=1000000，共 10 个分区）
 * mvn -pl datay-core -Dtest=OracleToOracle10MPerformanceTest \
 *     -Doracle.perf.10m=true -Doracle.perf.scenario=partitioned test
 * </pre>
 *
 * <p>每次运行前建议刷新 Oracle buffer cache，确保两种场景都尽量从冷缓存开始：</p>
 * <pre>
 * ALTER SYSTEM FLUSH BUFFER_CACHE;
 * </pre>
 *
 * <p>源表加载完成后会保留，后续运行不会重复加载；需要重建时设置
 * {@code -Doracle.perf.reload=true}。</p>
 */
@Timeout(value = 2, unit = TimeUnit.HOURS)
public class OracleToOracle10MPerformanceTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url", "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1");
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");

    private static final String SCHEMA = "DATAY";
    private static final String SOURCE_TABLE = "PERF_10M_SRC";
    private static final String TARGET_TABLE = "PERF_10M_TGT";
    private static final int ROWS = Integer.getInteger("oracle.perf.rows", 10_000_000);
    private static final int PARTITION_SPLIT_SIZE = Integer.getInteger("oracle.perf.splitSize", 1_000_000);
    private static final int PARTITION_WORKERS = Integer.getInteger("oracle.perf.parallelism", 4);
    private static final int SINK_PARALLELISM = Integer.getInteger("oracle.perf.sinkParallelism", 1);
    private static final int BATCH_SIZE = Integer.getInteger("oracle.perf.batchSize", 10_000);

    private static final Path RESULT_FILE = Paths.get("target", "oracle-10m-perf.txt");

    @BeforeAll
    static void prepareSource() throws Exception {
        assumeTrue(Boolean.getBoolean("oracle.perf.10m"),
            "1000 万行性能测试默认关闭，设置 -Doracle.perf.10m=true 后运行");

        if (Boolean.getBoolean("oracle.perf.reload") || !tableExists(SOURCE_TABLE)) {
            loadSourceTable();
        }
        // 这里只检查表是否存在，不做全表统计，避免在正式计时前把源表读入 buffer cache。
        // 源表行数/唯一性会在同步完成后与目标表一起校验。
        System.out.printf("PERF_SOURCE_READY table=%s%n", SOURCE_TABLE);
    }

    @Test
    void sync() throws Exception {
        String scenario = System.getProperty("oracle.perf.scenario", "whole").toLowerCase(Locale.ROOT);
        switch (scenario) {
            case "whole" -> runScenario("whole-table", 1, ROWS * 2);
            case "partitioned" -> runScenario("partitioned", PARTITION_WORKERS, PARTITION_SPLIT_SIZE);
            case "both" -> {
                runScenario("whole-table", 1, ROWS * 2);
                runScenario("partitioned", PARTITION_WORKERS, PARTITION_SPLIT_SIZE);
            }
            default -> throw new IllegalArgumentException(
                "不支持 oracle.perf.scenario=" + scenario + "，可选 whole / partitioned / both");
        }
    }

    private void runScenario(String name, int parallelism, int splitSize) throws Exception {
        dropTable(TARGET_TABLE);

        String job = jobJson(parallelism, splitSize, SINK_PARALLELISM);
        long start = System.nanoTime();
        new ETLFlowTask().runJob(job);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        // 计时结束后再读取源表统计，避免计时前把源表块读入 buffer cache。
        Stats sourceStats = readStats(SOURCE_TABLE);
        Stats targetStats = readStats(TARGET_TABLE);
        assertEquals(ROWS, sourceStats.count, "源表行数应为 " + ROWS);
        assertEquals(ROWS, sourceStats.distinctIds, "源表主键应唯一");
        assertStatsEquals(sourceStats, targetStats);

        double rowsPerSec = sourceStats.count * 1000.0 / Math.max(elapsedMs, 1);
        String line = String.format(
            Locale.ROOT,
            "%s scenario=%s rows=%d parallelism=%d splitSize=%d sinkParallelism=%d batchSize=%d elapsedMs=%d rowsPerSec=%.1f "
                + "count=%d distinct=%d sumId=%s sumAmount=%s nonNullRemark=%d checksum=%s%n",
            LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
            name, sourceStats.count, parallelism, splitSize, SINK_PARALLELISM, BATCH_SIZE, elapsedMs, rowsPerSec,
            targetStats.count, targetStats.distinctIds, targetStats.sumId.toPlainString(),
            targetStats.sumAmount.toPlainString(), targetStats.nonNullRemarks,
            targetStats.checksum.toPlainString()
        );

        Files.createDirectories(RESULT_FILE.getParent());
        Files.writeString(RESULT_FILE, line, StandardCharsets.UTF_8,
            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        System.out.print("PERF_RESULT " + line);
    }

    private static void loadSourceTable() throws Exception {
        long start = System.nanoTime();
        try (Connection conn = openConnection(); Statement st = conn.createStatement()) {
            try {
                st.execute("DROP TABLE " + qualified(SOURCE_TABLE) + " PURGE");
            } catch (SQLException ignored) {
                // 表不存在
            }

            st.execute("CREATE TABLE " + qualified(SOURCE_TABLE) + " ("
                + "ID_COL NUMBER(19) NOT NULL, "
                + "USER_NAME VARCHAR2(100) NOT NULL, "
                + "AMOUNT_COL NUMBER(18,4) NOT NULL, "
                + "REMARK VARCHAR2(100)"
                + ") NOLOGGING");

            // Oracle Free 默认 PGA 较小，单次 CONNECT BY 1000 万行会 ORA-30009；
            // 按 100 万行一批直接路径写入，内存占用可控。
            int batchSize = 1_000_000;
            int batches = (ROWS + batchSize - 1) / batchSize;
            for (int batch = 0; batch < batches; batch++) {
                int offset = batch * batchSize;
                int currentRows = Math.min(batchSize, ROWS - offset);
                st.execute("INSERT /*+ APPEND */ INTO " + qualified(SOURCE_TABLE)
                    + " (ID_COL, USER_NAME, AMOUNT_COL, REMARK) "
                    + "SELECT LEVEL + " + offset + ", "
                    + "'name-' || (LEVEL + " + offset + ") || '-中文', "
                    + "ROUND((CASE WHEN MOD(LEVEL + " + offset + ", 2) = 0 THEN 1 ELSE -1 END) "
                    + "* (MOD(LEVEL + " + offset + ", 1000) * 137 + 7) / 100, 4), "
                    + "CASE WHEN MOD(LEVEL + " + offset + ", 7) = 0 THEN NULL "
                    + "ELSE 'remark-' || (LEVEL + " + offset + ") || '-中文' END "
                    + "FROM DUAL CONNECT BY LEVEL <= " + currentRows);
                st.execute("COMMIT");
            }

            // 先建唯一索引，再把索引挂到主键约束上，通常比直接 ADD PRIMARY KEY 更可控。
            st.execute("CREATE UNIQUE INDEX " + SCHEMA + ".PK_" + SOURCE_TABLE
                + " ON " + qualified(SOURCE_TABLE) + " (ID_COL) NOLOGGING");
            st.execute("ALTER TABLE " + qualified(SOURCE_TABLE)
                + " ADD CONSTRAINT PK_" + SOURCE_TABLE + " PRIMARY KEY (ID_COL) "
                + "USING INDEX " + SCHEMA + ".PK_" + SOURCE_TABLE);

            // 分区 SQL 能否走主键索引依赖优化器统计信息；测试里主动收集，避免得到失真的性能数据。
            st.execute("BEGIN DBMS_STATS.GATHER_TABLE_STATS('" + SCHEMA + "', '"
                + SOURCE_TABLE + "', cascade => TRUE); END;");
        }

        long count = countRows(SOURCE_TABLE);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        System.out.printf("PERF_SOURCE_LOADED rows=%d elapsedMs=%d rowsPerSec=%.1f%n",
            count, elapsedMs, count * 1000.0 / Math.max(elapsedMs, 1));
        assertEquals(ROWS, count, "源表加载行数不正确");
    }

    private String jobJson(int parallelism, int splitSize, int sinkParallelism) {
        String datasource = "\"type\":\"oracle\","
            + "\"url\":\"" + ORACLE_URL + "\","
            + "\"driver\":\"oracle.jdbc.OracleDriver\","
            + "\"dbschema\":\"" + SCHEMA + "\","
            + "\"username\":\"" + ORACLE_USER + "\","
            + "\"password\":\"" + ORACLE_PASSWORD + "\"";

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
                  "splitSize": %d,
                  "batchSize": %d
                },
                {
                  ".id": "sink",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {%s},
                  "schema": "%s",
                  "table": "%s",
                  "model": "overwrite",
                  "parallelism": "%d"
                }
              ],
              "connections": [
                { "sourceId": "source", "targetId": "sink", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            datasource, SCHEMA, SOURCE_TABLE, parallelism, splitSize, BATCH_SIZE,
            datasource, SCHEMA, TARGET_TABLE, sinkParallelism
        );
    }

    private static Stats readStats(String table) throws SQLException {
        String sql = "SELECT COUNT(*), COUNT(DISTINCT ID_COL), SUM(ID_COL), SUM(AMOUNT_COL), "
            + "COUNT(REMARK), MIN(ID_COL), MAX(ID_COL), "
            + "SUM(ORA_HASH(TO_CHAR(ID_COL) || '|' || USER_NAME || '|' || TO_CHAR(AMOUNT_COL) || '|' || NVL(REMARK, '~'))) "
            + "FROM " + qualified(table);
        try (Connection conn = openConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            assertTrue(rs.next(), "统计查询无结果: " + table);
            return new Stats(
                rs.getLong(1),
                rs.getLong(2),
                rs.getBigDecimal(3),
                rs.getBigDecimal(4),
                rs.getLong(5),
                rs.getLong(6),
                rs.getLong(7),
                rs.getBigDecimal(8)
            );
        }
    }

    private static void assertStatsEquals(Stats expected, Stats actual) {
        assertEquals(expected.count, actual.count, "目标表行数不一致");
        assertEquals(expected.distinctIds, actual.distinctIds, "目标表主键去重数不一致");
        assertEquals(0, expected.sumId.compareTo(actual.sumId), "目标表 ID 汇总不一致");
        assertEquals(0, expected.sumAmount.compareTo(actual.sumAmount), "目标表金额汇总不一致");
        assertEquals(expected.nonNullRemarks, actual.nonNullRemarks, "目标表非空备注数不一致");
        assertEquals(expected.minId, actual.minId, "目标表最小 ID 不一致");
        assertEquals(expected.maxId, actual.maxId, "目标表最大 ID 不一致");
        assertEquals(0, expected.checksum.compareTo(actual.checksum), "目标表内容校验和不一致");
    }

    private static boolean tableExists(String table) throws SQLException {
        try (Connection conn = openConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT COUNT(*) FROM user_tables WHERE table_name = '"
                     + table.toUpperCase(Locale.ROOT) + "'")) {
            return rs.next() && rs.getLong(1) > 0;
        }
    }

    private static long countRows(String table) throws SQLException {
        try (Connection conn = openConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + qualified(table))) {
            return rs.next() ? rs.getLong(1) : -1;
        } catch (SQLException e) {
            if (e.getErrorCode() == 942) {
                return -1;
            }
            throw e;
        }
    }

    private static void dropTable(String table) throws SQLException {
        try (Connection conn = openConnection(); Statement st = conn.createStatement()) {
            try {
                st.execute("DROP TABLE " + qualified(table) + " PURGE");
            } catch (SQLException e) {
                if (e.getErrorCode() != 942) {
                    throw e;
                }
            }
        }
    }

    private static String qualified(String table) {
        return SCHEMA + "." + table;
    }

    private static Connection openConnection() throws SQLException {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
    }

    private record Stats(
        long count,
        long distinctIds,
        BigDecimal sumId,
        BigDecimal sumAmount,
        long nonNullRemarks,
        long minId,
        long maxId,
        BigDecimal checksum
    ) {
    }
}
