package com.data.datafusion.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONObject;
import com.data.datasource.provider.influxdb.InfluxDbConnection;
import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import com.data.status.StatusStorageStrategy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * InfluxDB 3.x -> MySQL 8 同步性能验证。
 *
 * <p>默认不执行；启动真实 InfluxDB 3 Core 与 MySQL 后通过环境变量开启：</p>
 * <pre>
 * DATAY_RUN_INFLUX_MYSQL_PERF=1 PERF_ROWS=200000 \
 * mvn -pl datay-platform -am -Dtest=InfluxDbToMysqlPerformanceIT -Dsurefire.failIfNoSpecifiedTests=false test
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "DATAY_RUN_INFLUX_MYSQL_PERF", matches = "1")
class InfluxDbToMysqlPerformanceIT {

    private static final String INFLUX_URL = env("INFLUXDB_URL", "http://127.0.0.1:18086");
    private static final String MYSQL_URL = env(
        "MYSQL_URL",
        "jdbc:mysql://127.0.0.1:13306/target_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
    );
    private static final String MYSQL_USER = env("MYSQL_USER", "root");
    private static final String MYSQL_PASSWORD = env("MYSQL_PASSWORD", "root");
    private static final String TARGET_SCHEMA = "target_db";
    private static final int ROWS = Integer.parseInt(env("PERF_ROWS", "200000"));
    private static final int REPEATS = Math.max(1, Integer.parseInt(env("PERF_REPEAT", "3")));
    private static final String MEASUREMENT = "cpu_perf";

    @Test
    @Timeout(600000)
    void influxDb3ToMysqlThroughput() throws Exception {
        String database = "perf_test_" + System.currentTimeMillis();
        long seedStart = System.nanoTime();
        seedInfluxDb(database, ROWS);
        long seedMs = elapsedMs(seedStart);
        System.out.printf(
            "[PERF] seed InfluxDB rows=%d elapsed=%dms rate=%.0f rows/s%n",
            ROWS,
            seedMs,
            ROWS * 1000.0 / Math.max(seedMs, 1)
        );

        // 单独测量 InfluxDB 查询 + JSON 解析耗时，用于拆分同步总耗时
        DatasourceInfo sourceInfo = influxSourceInfo(database);
        InfluxDbConnection influx = new InfluxDbConnection(sourceInfo);
        long queryStart = System.nanoTime();
        int queriedRows = influx.executeQuery("SELECT * FROM \"" + MEASUREMENT + "\" ORDER BY time", null, 0).getRows().size();
        long queryMs = elapsedMs(queryStart);
        assertEquals(ROWS, queriedRows, "InfluxDB 查询行数应与写入一致");
        System.out.printf(
            "[PERF] influx query-only rows=%d elapsed=%dms rate=%.0f rows/s%n",
            queriedRows,
            queryMs,
            queriedRows * 1000.0 / Math.max(queryMs, 1)
        );

        List<int[]> configs = List.of(
            new int[] { 1000, 1 },
            new int[] { 5000, 1 },
            new int[] { 10000, 1 },
            new int[] { 5000, 4 },
            new int[] { 10000, 4 }
        );

        // 预热 JVM / 连接池 / MySQL buffer pool，不计入结果
        dropTargetTable();
        long warmupStart = System.nanoTime();
        runJob(buildJobJson(database, 5000, 1));
        long warmupMs = elapsedMs(warmupStart);
        verifyTarget(ROWS);
        System.out.printf("[PERF] warmup batchSize=5000 parallelism=1 elapsed=%dms%n", warmupMs);

        List<String> rows = new ArrayList<>();
        for (int[] config : configs) {
            int batchSize = config[0];
            int parallelism = config[1];
            List<Long> times = new ArrayList<>();
            for (int repeat = 0; repeat < REPEATS; repeat++) {
                // 每轮先清空表，保证测量的是同一数据量下的覆盖写入
                truncateTargetTable();
                long start = System.nanoTime();
                runJob(buildJobJson(database, batchSize, parallelism));
                long elapsed = elapsedMs(start);
                verifyTarget(ROWS);
                times.add(elapsed);
            }
            Collections.sort(times);
            long median = times.get(times.size() / 2);
            long best = times.get(0);
            double rate = ROWS * 1000.0 / Math.max(median, 1);
            System.out.printf(
                "[PERF] batchSize=%-6d parallelism=%-2d runs=%s median=%dms best=%dms rate=%.0f rows/s%n",
                batchSize,
                parallelism,
                times,
                median,
                best,
                rate
            );
            rows.add(String.format("| %d | %d | %d | %d | %.0f |", batchSize, parallelism, median, best, rate));
        }
        System.out.println("[PERF] summary (rows=" + ROWS + ", repeats=" + REPEATS + ", query-only=" + queryMs + "ms)");
        System.out.println("[PERF] | batchSize | outputParallelism | median(ms) | best(ms) | medianRowsPerSec |");
        rows.forEach(System.out::println);
    }

    private static void seedInfluxDb(String database, int rows) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        HttpResponse<String> create = client.send(
            HttpRequest
                .newBuilder(URI.create(INFLUX_URL + "/api/v3/configure/database"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"db\":\"" + database + "\"}"))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertTrue(
            create.statusCode() < 400 || create.statusCode() == 409,
            "创建 InfluxDB 数据库失败: " + create.statusCode() + " " + create.body()
        );

        long baseNanos = 1704067200L * 1_000_000_000L;
        int chunkSize = 20000;
        StringBuilder lines = new StringBuilder(chunkSize * 110);
        for (int i = 0; i < rows; i++) {
            double usage = (i % 1000) / 10.0;
            lines
                .append(MEASUREMENT)
                .append(",host=h")
                .append(i % 10)
                .append(",region=r")
                .append(i % 3)
                .append(" usage=")
                .append(usage)
                .append(",count=")
                .append(i)
                .append("i,active=")
                .append(i % 2 == 0)
                .append(",note=\"n")
                .append(i % 100)
                .append("\" ")
                .append(baseNanos + i * 1_000_000_000L)
                .append('\n');
            if ((i + 1) % chunkSize == 0 || i == rows - 1) {
                HttpResponse<String> write = client.send(
                    HttpRequest
                        .newBuilder(URI.create(INFLUX_URL + "/api/v3/write_lp?db=" + database + "&precision=nanosecond"))
                        .header("Content-Type", "text/plain; charset=utf-8")
                        .POST(HttpRequest.BodyPublishers.ofString(lines.toString()))
                        .build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                assertTrue(write.statusCode() < 400, "写入 InfluxDB 失败: " + write.statusCode() + " " + write.body());
                lines.setLength(0);
            }
        }
    }

    private static DatasourceInfo influxSourceInfo(String database) {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("INFLUXDB");
        info.setVersion("3.x");
        info.setUrl(INFLUX_URL);
        info.setDbschema(database);
        info.setExtraParams(new HashMap<>());
        return info;
    }

    private static String buildJobJson(String database, int batchSize, int outputParallelism) {
        Map<String, Object> etl = new LinkedHashMap<>();
        List<Map<String, Object>> units = new ArrayList<>();
        List<Map<String, Object>> connections = new ArrayList<>();

        Map<String, Object> influxDatasource = new LinkedHashMap<>();
        influxDatasource.put("type", "INFLUXDB");
        influxDatasource.put("version", "3.x");
        influxDatasource.put("url", INFLUX_URL);
        influxDatasource.put("dbschema", database);
        influxDatasource.put("extraParams", new HashMap<>());

        Map<String, Object> input = new LinkedHashMap<>();
        input.put(".id", "in");
        input.put(".name", "InfluxDBInput");
        input.put("sourceId", influxDatasource);
        input.put("measurement", MEASUREMENT);
        input.put("start", "2020-01-01T00:00:00Z");
        input.put("batchSize", batchSize);
        units.add(input);

        Map<String, Object> mysqlDatasource = new LinkedHashMap<>();
        mysqlDatasource.put("type", "MYSQL");
        mysqlDatasource.put("url", MYSQL_URL);
        mysqlDatasource.put("driver", DBUtils.getDriverClassName(MYSQL_URL));
        mysqlDatasource.put("username", MYSQL_USER);
        mysqlDatasource.put("password", MYSQL_PASSWORD);
        mysqlDatasource.put("dbschema", TARGET_SCHEMA);

        Map<String, Object> output = new LinkedHashMap<>();
        output.put(".id", "out");
        output.put(".name", "StreamJdbcOutput");
        output.put("sourceId", mysqlDatasource);
        output.put("schema", TARGET_SCHEMA);
        output.put("table", "");
        output.put("model", "overwrite");
        output.put("namingStrategy", "SOURCE");
        output.put("parallelism", outputParallelism);
        units.add(output);

        Map<String, Object> connection = new LinkedHashMap<>();
        connection.put("sourceId", "in");
        connection.put("sourcePort", 0);
        connection.put("targetId", "out");
        connections.add(connection);

        etl.put("units", units);
        etl.put("connections", connections);
        etl.put("version", "1.0.0");
        return new JSONObject(etl).toJSONString();
    }

    private static void runJob(String jobJson) throws Exception {
        ETLFlowTask task = new ETLFlowTask();
        task.getContext().setJobCode("perf-" + System.nanoTime());
        task.setStatusStorageStrategy(new InMemoryStatusStorage());
        task.runJob(jobJson);
    }

    private static void dropTargetTable() throws Exception {
        try (
            Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement st = conn.createStatement()
        ) {
            st.execute("DROP TABLE IF EXISTS " + TARGET_SCHEMA + "." + MEASUREMENT);
        }
    }

    private static void truncateTargetTable() throws Exception {
        try (
            Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement st = conn.createStatement()
        ) {
            st.execute("TRUNCATE TABLE " + TARGET_SCHEMA + "." + MEASUREMENT);
        }
    }

    private static void verifyTarget(int expectedRows) throws Exception {
        long expectedCountSum = (long) (expectedRows - 1) * expectedRows / 2;
        try (
            Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT COUNT(*), SUM(`count`), MIN(`time`), MAX(`time`) FROM " +
                TARGET_SCHEMA +
                "." +
                MEASUREMENT
            )
        ) {
            assertTrue(rs.next());
            assertEquals(expectedRows, rs.getLong(1), "目标表行数不一致");
            assertEquals(expectedCountSum, rs.getLong(2), "count 字段累计和不一致");
            assertEquals("2024-01-01 00:00:00", rs.getString(3));
            assertEquals(rowsTimestamp(expectedRows - 1), rs.getString(4));
        }
    }

    private static String rowsTimestamp(int rowIndex) {
        long epochSeconds = 1704067200L + rowIndex;
        return java.time.LocalDateTime
            .ofEpochSecond(epochSeconds, 0, java.time.ZoneOffset.UTC)
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static String env(String key, String defaultValue) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private static class InMemoryStatusStorage implements StatusStorageStrategy {

        private final Map<String, Map<String, Object>> store = new HashMap<>();

        @Override
        public synchronized boolean saveStatus(Map<String, Object> status, String jobCode) {
            store.put(jobCode, new HashMap<>(status));
            return true;
        }

        @Override
        public synchronized Map<String, Object> loadStatus(String jobCode) {
            Map<String, Object> status = store.get(jobCode);
            return status == null ? null : new HashMap<>(status);
        }

        @Override
        public synchronized boolean deleteStatus(String jobCode) {
            store.remove(jobCode);
            return true;
        }

        @Override
        public synchronized List<String> listJobCodes() {
            return new ArrayList<>(store.keySet());
        }

        @Override
        public String getStrategyName() {
            return "InMemory";
        }
    }
}
