package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * StarRocks → Doris 全量同步与并发性能验证。
 *
 * <p>默认跳过，设置 {@code STARROCKS_DORIS_IT=true} 后运行。连接信息可通过系统属性覆盖：</p>
 * <pre>
 * -Ddatay.test.starrocks.host / port / user / password / database
 * -Ddatay.test.doris.host / port / user / password / database
 * -Ddatay.test.rowCount / splitSize
 * </pre>
 *
 * <p>验证内容：</p>
 * <ol>
 *   <li>StarRocks 通过 MySQL 协议不返回主键元数据时，Provider 能从 {@code SHOW CREATE TABLE} 补全主键；</li>
 *   <li>StreamJdbcInput → StreamJdbcOutput 全链路写入 Doris，数据量与关键字段正确；</li>
 *   <li>parallelism=1 / 4 / 8 的端到端耗时与吞吐对比。</li>
 * </ol>
 */
@EnabledIfEnvironmentVariable(named = "STARROCKS_DORIS_IT", matches = "true")
class StarRocksToDorisSyncTest {

    private static final String SR_HOST = prop("datay.test.starrocks.host", "127.0.0.1");
    private static final int SR_PORT = Integer.parseInt(prop("datay.test.starrocks.port", "19030"));
    private static final String SR_USER = prop("datay.test.starrocks.user", "root");
    private static final String SR_PASSWORD = prop("datay.test.starrocks.password", "");
    private static final String SR_DB = prop("datay.test.starrocks.database", "datay_sr_doris");

    private static final String DORIS_HOST = prop("datay.test.doris.host", "127.0.0.1");
    private static final int DORIS_PORT = Integer.parseInt(prop("datay.test.doris.port", "9030"));
    private static final String DORIS_USER = prop("datay.test.doris.user", "root");
    private static final String DORIS_PASSWORD = prop("datay.test.doris.password", "");
    private static final String DORIS_DB = prop("datay.test.doris.database", "datay_sr_doris");
    private static final String DORIS_FE_ENDPOINT = prop("datay.test.doris.feEndpoint", "http://127.0.0.1:8030");

    private static final String JDBC_OPTS =
        "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8"
            + "&connectTimeout=10000&socketTimeout=300000&rewriteBatchedStatements=true";
    private static final String SR_ADMIN_URL = "jdbc:mysql://" + SR_HOST + ":" + SR_PORT + "/" + JDBC_OPTS;
    private static final String SR_URL = "jdbc:mysql://" + SR_HOST + ":" + SR_PORT + "/" + SR_DB + JDBC_OPTS;
    private static final String DORIS_ADMIN_URL = "jdbc:mysql://" + DORIS_HOST + ":" + DORIS_PORT + "/" + JDBC_OPTS;
    private static final String DORIS_URL = "jdbc:mysql://" + DORIS_HOST + ":" + DORIS_PORT + "/" + DORIS_DB + JDBC_OPTS;
    private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";

    private static final String SOURCE_TABLE = "sr_doris_src";
    private static final int ROW_COUNT = Integer.parseInt(prop("datay.test.rowCount", "300000"));
    private static final int SPLIT_SIZE = Integer.parseInt(prop("datay.test.splitSize", "20000"));
    /** 0 表示写入端与读取端使用相同并发数，便于单独验证读取并发/写入并发的影响。 */
    private static final int OUTPUT_PARALLELISM = Integer.parseInt(prop("datay.test.outputParallelism", "0"));
    private static final int[] PARALLELISMS = parseParallelisms(prop("datay.test.parallelisms", "1,4,8"));

    @BeforeAll
    static void prepare() throws Exception {
        try (Connection ignored = DriverManager.getConnection(SR_ADMIN_URL, SR_USER, SR_PASSWORD)) {
            // 连接可用即可
        } catch (SQLException e) {
            assumeTrue(false, "StarRocks 不可用，跳过：" + e.getMessage());
        }
        try (Connection ignored = DriverManager.getConnection(DORIS_ADMIN_URL, DORIS_USER, DORIS_PASSWORD)) {
            // 连接可用即可
        } catch (SQLException e) {
            assumeTrue(false, "Doris 不可用，跳过：" + e.getMessage());
        }

        prepareStarRocks();
        prepareDoris();
        verifyStarRocksPrimaryKeyMetadata();
    }

    @AfterAll
    static void cleanup() throws Exception {
        try (Connection conn = DriverManager.getConnection(DORIS_ADMIN_URL, DORIS_USER, DORIS_PASSWORD);
             Statement st = conn.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DORIS_DB);
        } catch (Exception ignored) {
        }
        DBUtils.closePool(DORIS_ADMIN_URL, DORIS_USER);
        DBUtils.closePool(DORIS_URL, DORIS_USER);
        DBUtils.closePool(SR_ADMIN_URL, SR_USER);
        DBUtils.closePool(SR_URL, SR_USER);
    }

    @Test
    @Timeout(1800000)
    void starRocksToDorisFullSyncWithParallelism() throws Exception {
        System.out.println("STARROCKS_DORIS_DATASET rows=" + ROW_COUNT + " splitSize=" + SPLIT_SIZE);

        List<RunResult> results = new ArrayList<>();
        for (int parallelism : PARALLELISMS) {
            String targetTable = "sr_doris_tgt_p" + parallelism;
            recreateDorisTarget(targetTable);

            long start = System.nanoTime();
            runJob(parallelism, targetTable);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            verifyDoris(targetTable);
            double rowsPerSec = elapsedMs == 0 ? 0 : ROW_COUNT * 1000.0 / elapsedMs;
            results.add(new RunResult(parallelism, elapsedMs, rowsPerSec));
            int sinkParallelism = OUTPUT_PARALLELISM > 0 ? OUTPUT_PARALLELISM : parallelism;
            System.out.printf(
                "STARROCKS_DORIS_PERF inputParallelism=%d outputParallelism=%d rows=%d elapsedMs=%d rowsPerSec=%.1f%n",
                parallelism,
                sinkParallelism,
                ROW_COUNT,
                elapsedMs,
                rowsPerSec
            );
        }

        // 并发必须保持数据完整且带来吞吐提升；容器环境波动较大，这里只做宽松校验。
        RunResult single = results.get(0);
        RunResult highest = results.get(results.size() - 1);
        assertTrue(single.rowsPerSec > 0, "单线程吞吐应大于 0");
        assertTrue(
            highest.elapsedMs <= single.elapsedMs * 1.5,
            "最高并发耗时不应明显慢于单线程：single=" + single.elapsedMs + "ms, highest=" + highest.elapsedMs + "ms"
        );
    }

    private static void prepareStarRocks() throws SQLException {
        try (Connection conn = DriverManager.getConnection(SR_ADMIN_URL, SR_USER, SR_PASSWORD);
             Statement st = conn.createStatement()) {
            st.execute("CREATE DATABASE IF NOT EXISTS " + SR_DB);
            st.execute("DROP TABLE IF EXISTS " + SR_DB + "." + SOURCE_TABLE);
            st.execute(
                "CREATE TABLE " + SR_DB + "." + SOURCE_TABLE + " ("
                    + "id BIGINT NOT NULL, "
                    + "user_name VARCHAR(100), "
                    + "amount_col DECIMAL(18,4), "
                    + "qty INT, "
                    + "remark VARCHAR(200), "
                    + "created_at DATETIME"
                    + ") PRIMARY KEY(id) DISTRIBUTED BY HASH(id) BUCKETS 4 "
                    + "PROPERTIES('replication_num'='1')"
            );
        }
        insertSourceRows();
    }

    private static void insertSourceRows() throws SQLException {
        try (Connection conn = DriverManager.getConnection(SR_URL, SR_USER, SR_PASSWORD);
             Statement st = conn.createStatement()) {
            // 分批多值 INSERT，避免单条 SQL 过大
            int batchSize = 1000;
            for (int start = 1; start <= ROW_COUNT; start += batchSize) {
                int end = Math.min(ROW_COUNT, start + batchSize - 1);
                StringBuilder sql = new StringBuilder("INSERT INTO ").append(SOURCE_TABLE)
                    .append(" (id,user_name,amount_col,qty,remark,created_at) VALUES ");
                for (int i = start; i <= end; i++) {
                    if (i > start) {
                        sql.append(',');
                    }
                    sql.append('(').append(i).append(',')
                        .append(literal(nameFor(i))).append(',')
                        .append(amountFor(i).toPlainString()).append(',')
                        .append(qtyFor(i)).append(',')
                        .append(remarkFor(i) == null ? "NULL" : literal(remarkFor(i))).append(',')
                        .append(literal(createdAtFor(i).toString()))
                        .append(')');
                }
                st.execute(sql.toString());
            }
        }
    }

    private static void prepareDoris() throws SQLException {
        try (Connection conn = DriverManager.getConnection(DORIS_ADMIN_URL, DORIS_USER, DORIS_PASSWORD);
             Statement st = conn.createStatement()) {
            st.execute("CREATE DATABASE IF NOT EXISTS " + DORIS_DB);
        }
    }

    private static void recreateDorisTarget(String table) throws SQLException {
        try (Connection conn = DriverManager.getConnection(DORIS_ADMIN_URL, DORIS_USER, DORIS_PASSWORD);
             Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + DORIS_DB + "." + table);
            st.execute(
                "CREATE TABLE " + DORIS_DB + "." + table + " ("
                    + "id BIGINT, "
                    + "user_name VARCHAR(100), "
                    + "amount_col DECIMAL(18,4), "
                    + "qty INT, "
                    + "remark VARCHAR(200), "
                    + "created_at DATETIME"
                    + ") UNIQUE KEY(id) DISTRIBUTED BY HASH(id) BUCKETS 4 "
                    + "PROPERTIES('replication_num'='1')"
            );
        }
    }

    private static void verifyStarRocksPrimaryKeyMetadata() throws SQLException {
        DatasourceInfo ds = new DatasourceInfo();
        ds.setType("starrocks");
        ds.setUrl(SR_URL);
        ds.setDriver(MYSQL_DRIVER);
        ds.setUsername(SR_USER);
        ds.setPassword(SR_PASSWORD);
        ds.setDbschema(SR_DB);

        try (Connection conn = DBUtils.getConnection(ds)) {
            TableMeta meta = DBUtils.getTableMetaData(ds, conn, SR_DB, SOURCE_TABLE);
            assertNotNull(meta, "StarRocks 表元数据不应为空");
            List<String> primaryKeys = new ArrayList<>();
            for (ColumnMeta column : meta.columns()) {
                if (column.isPrimaryKey()) {
                    primaryKeys.add(column.getName());
                }
            }
            assertEquals(List.of("id"), primaryKeys, "StarRocks Provider 应补全单列主键 id");
        } finally {
            DBUtils.closePool(SR_URL, SR_USER);
        }
    }

    private void runJob(int parallelism, String targetTable) throws Exception {
        String job = """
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
            starRocksConfig(),
            SR_DB,
            SOURCE_TABLE,
            parallelism,
            SPLIT_SIZE,
            dorisConfig(),
            DORIS_DB,
            targetTable,
            OUTPUT_PARALLELISM > 0 ? OUTPUT_PARALLELISM : parallelism
        );
        new ETLFlowTask().runJob(job);
    }

    private static String starRocksConfig() {
        return "\"type\":\"starrocks\","
            + "\"url\":\"" + SR_URL + "\","
            + "\"driver\":\"" + MYSQL_DRIVER + "\","
            + "\"username\":\"" + SR_USER + "\","
            + "\"password\":\"" + SR_PASSWORD + "\","
            + "\"dbschema\":\"" + SR_DB + "\"";
    }

    private static String dorisConfig() {
        return "\"type\":\"doris\","
            + "\"url\":\"" + DORIS_URL + "\","
            + "\"driver\":\"" + MYSQL_DRIVER + "\","
            + "\"username\":\"" + DORIS_USER + "\","
            + "\"password\":\"" + DORIS_PASSWORD + "\","
            + "\"dbschema\":\"" + DORIS_DB + "\","
            + "\"extraParams\":{\"fe_endpoint\":\"" + DORIS_FE_ENDPOINT + "\"}";
    }

    private static void verifyDoris(String table) throws SQLException {
        try (Connection conn = DriverManager.getConnection(DORIS_URL, DORIS_USER, DORIS_PASSWORD);
             Statement st = conn.createStatement()) {
            try (
                ResultSet rs = st.executeQuery(
                    "SELECT COUNT(*), COUNT(DISTINCT id), MIN(id), MAX(id), SUM(id), SUM(qty) FROM "
                        + DORIS_DB
                        + "."
                        + table
                )
            ) {
                assertTrue(rs.next(), "Doris 聚合查询应返回结果");
                assertEquals(ROW_COUNT, rs.getLong(1), "目标表总行数不一致");
                assertEquals(ROW_COUNT, rs.getLong(2), "目标表主键去重后行数不一致");
                assertEquals(1L, rs.getLong(3), "目标表最小 id 不一致");
                assertEquals(ROW_COUNT, rs.getLong(4), "目标表最大 id 不一致");
                assertEquals(sumIds(), rs.getLong(5), "目标表 id 汇总不一致");
                assertEquals(sumQty(), rs.getLong(6), "目标表 qty 汇总不一致");
            }

            // 抽样校验中文、NULL、特殊字符与 decimal
            for (int id : new int[] { 1, 7, 11, ROW_COUNT }) {
                try (ResultSet rs = st.executeQuery(
                    "SELECT user_name, amount_col, qty, remark FROM " + DORIS_DB + "." + table + " WHERE id = " + id
                )) {
                    assertTrue(rs.next(), "目标表缺少 id=" + id);
                    assertEquals(nameFor(id), rs.getString(1), "id=" + id + " 的 user_name 不一致");
                    assertEquals(0, amountFor(id).compareTo(rs.getBigDecimal(2)), "id=" + id + " 的 amount_col 不一致");
                    assertEquals(qtyFor(id), rs.getInt(3), "id=" + id + " 的 qty 不一致");
                    assertEquals(remarkFor(id), rs.getString(4), "id=" + id + " 的 remark 不一致");
                }
            }
        }
    }

    private static long sumIds() {
        return (long) ROW_COUNT * (ROW_COUNT + 1) / 2;
    }

    private static long sumQty() {
        long full = ROW_COUNT / 1000L;
        long remainder = ROW_COUNT % 1000L;
        long base = 1000L * 999L / 2L;
        return full * base + remainder * (remainder - 1L) / 2L;
    }

    private static String nameFor(int id) {
        return "用户-" + id + "-中文";
    }

    private static BigDecimal amountFor(int id) {
        long cents = (id % 2 == 0 ? 1 : -1) * (id * 137L + 7);
        return BigDecimal.valueOf(cents, 2);
    }

    private static int qtyFor(int id) {
        return id % 1000;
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

    private static Timestamp createdAtFor(int id) {
        return Timestamp.valueOf(LocalDateTime.of(2026, 1, 1, 0, 0).plusSeconds(id));
    }

    private static String literal(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private static String prop(String key, String defaultValue) {
        String value = System.getProperty(key);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private static int[] parseParallelisms(String value) {
        String[] parts = value.split(",");
        int[] result = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            result[i] = Integer.parseInt(parts[i].trim());
        }
        return result;
    }

    private record RunResult(int parallelism, long elapsedMs, double rowsPerSec) {}
}
