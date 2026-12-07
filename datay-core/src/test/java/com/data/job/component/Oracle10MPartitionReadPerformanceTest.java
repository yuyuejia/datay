package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.metadata.TableMeta;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Oracle 1000 万行源表只读吞吐验证（默认不运行）。
 *
 * <p>该测试只执行 {@link StreamJdbcInput}，不写目标表，用于区分“源端分区读取”与
 * “目标端写入”的瓶颈。运行前建议执行 {@code ALTER SYSTEM FLUSH BUFFER_CACHE}。</p>
 *
 * <pre>
 * # 整表读取
 * mvn -pl datay-core -Dtest=Oracle10MPartitionReadPerformanceTest \
 *     -Doracle.perf.10m=true -Doracle.perf.read.scenario=whole test
 *
 * # 分区读取（4 线程，splitSize=1000000）
 * mvn -pl datay-core -Dtest=Oracle10MPartitionReadPerformanceTest \
 *     -Doracle.perf.10m=true -Doracle.perf.read.scenario=partitioned \
 *     -Doracle.perf.parallelism=4 test
 * </pre>
 */
@Timeout(value = 2, unit = TimeUnit.HOURS)
public class Oracle10MPartitionReadPerformanceTest extends ComponentTestBase {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url", "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1");
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");

    private static final String SCHEMA = "DATAY";
    private static final String TABLE = "PERF_10M_SRC";
    private static final int ROWS = Integer.getInteger("oracle.perf.rows", 10_000_000);
    private static final int SPLIT_SIZE = Integer.getInteger("oracle.perf.splitSize", 1_000_000);
    private static final int WORKERS = Integer.getInteger("oracle.perf.parallelism", 4);

    private static final Path RESULT_FILE = Paths.get("target", "oracle-10m-read-perf.txt");

    @BeforeAll
    static void checkSourceTable() throws Exception {
        assumeTrue(Boolean.getBoolean("oracle.perf.10m"),
            "1000 万行只读性能测试默认关闭，设置 -Doracle.perf.10m=true 后运行");
        assertTrue(tableExists(), "源表 " + SCHEMA + "." + TABLE + " 不存在，请先运行写入性能测试加载数据");
    }

    @Test
    void read() throws Exception {
        String scenario = System.getProperty("oracle.perf.read.scenario", "whole").toLowerCase(Locale.ROOT);
        boolean whole = "whole".equals(scenario);
        if (!whole && !"partitioned".equals(scenario)) {
            throw new IllegalArgumentException(
                "不支持 oracle.perf.read.scenario=" + scenario + "，可选 whole / partitioned");
        }

        int parallelism = whole ? 1 : WORKERS;
        int splitSize = whole ? ROWS * 2 : SPLIT_SIZE;

        CountingInput input = new CountingInput();
        initComponent(input, "perf-read-" + scenario, "StreamJdbcInput");
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("oracle");
        datasource.setUrl(ORACLE_URL);
        datasource.setDriver("oracle.jdbc.OracleDriver");
        datasource.setDbschema(SCHEMA);
        datasource.setUsername(ORACLE_USER);
        datasource.setPassword(ORACLE_PASSWORD);
        input.setDatasource(datasource);
        input.setSchema(SCHEMA);
        input.setTable(TABLE);
        input.setParallelism(parallelism);
        input.setSplitSize(splitSize);

        long start = System.nanoTime();
        runWorkers(input, Math.max(1, parallelism));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertEquals(ROWS, input.rows.get(), "读取总行数应为 " + ROWS);
        if (whole) {
            assertEquals(1, input.queries.size(), "整表场景应只有 1 条查询");
        } else {
            int expectedPartitions = (int) Math.ceil(ROWS / (double) SPLIT_SIZE);
            assertEquals(expectedPartitions, input.queries.size(),
                "分区场景应生成 " + expectedPartitions + " 条分区查询");
        }

        double rowsPerSec = ROWS * 1000.0 / Math.max(elapsedMs, 1);
        String line = String.format(
            Locale.ROOT,
            "%s scenario=%s rows=%d parallelism=%d splitSize=%d queries=%d elapsedMs=%d rowsPerSec=%.1f%n",
            LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
            scenario, ROWS, parallelism, splitSize, input.queries.size(), elapsedMs, rowsPerSec
        );

        Files.createDirectories(RESULT_FILE.getParent());
        Files.writeString(RESULT_FILE, line, StandardCharsets.UTF_8,
            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        System.out.print("PERF_READ_RESULT " + line);
    }

    private void runWorkers(CountingInput input, int workers) throws Exception {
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
                future.get(2, TimeUnit.HOURS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static boolean tableExists() throws SQLException {
        try (Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT COUNT(*) FROM user_tables WHERE table_name = '" + TABLE + "'")) {
            return rs.next() && rs.getLong(1) > 0;
        }
    }

    private static class CountingInput extends StreamJdbcInput {

        private final List<String> queries = new CopyOnWriteArrayList<>();
        private final AtomicLong rows = new AtomicLong();

        @Override
        protected void migrateDataByQuery(Connection srcConn, TableMeta srcTable, String tableIncrColumn,
                                          String srcQuery) throws SQLException {
            queries.add(srcQuery);
            super.migrateDataByQuery(srcConn, srcTable, tableIncrColumn, srcQuery);
        }

        @Override
        protected void emitBatch(List<JSONObject> batchRecords, TableMeta srcTable) {
            rows.addAndGet(batchRecords.size());
        }
    }
}
