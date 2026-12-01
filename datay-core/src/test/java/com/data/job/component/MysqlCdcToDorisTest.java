package com.data.job.component;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * MySQL CDC → Apache Doris 端到端验证。
 *
 * <p>覆盖事件类型：INSERT（单条与批量合并）、UPDATE（含主键变更）、DELETE、
 * NULL 行、snapshot 全量，以及目标表已存在时的任务重启。</p>
 *
 * <p>覆盖 MySQL 常用字段类型：有/无符号整数、浮点、定点、字符、文本、日期、
 * 日期时间、时间戳、JSON、ENUM、SET、YEAR。目标端走 {@code StreamJdbcOutput}
 * 的 Doris 专用写入（复用 {@code DorisStreamLoad} 的 Stream Load 能力），
 * 因此该测试同时验证新增的 INSERT/UPDATE/DELETE Stream Load 语义。</p>
 *
 * <p>TIME / BIT / BINARY 未纳入断言：Doris 侧没有对应的原生类型，当前映射到
 * VARCHAR，Binlog 返回的 {@code java.sql.Time}/{@code BitSet}/{@code byte[]}
 * 与快照 JDBC 值的文本化语义并不一致，属于既有类型映射问题，需单独评估。</p>
 *
 * <p>前置条件（本机验证环境）：
 * <ul>
 *   <li>MySQL 127.0.0.1:3306，root/1234qwer，{@code log_bin=ON}、
 *       {@code binlog_format=ROW}、{@code binlog_row_image=FULL}；</li>
 *   <li>Doris FE 127.0.0.1:9030，root 无密码，BE 已注册。</li>
 * </ul>
 * 任一环境不可用时测试自动跳过。</p>
 */
public class MysqlCdcToDorisTest {

    private static final String MYSQL_URL = System.getProperty(
        "mysql.url",
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
    );
    private static final String MYSQL_USER = System.getProperty("mysql.user", "root");
    private static final String MYSQL_PASSWORD = System.getProperty("mysql.password", "1234qwer");

    private static final String DORIS_HOST = System.getProperty("doris.host", "127.0.0.1");
    private static final String DORIS_PORT = System.getProperty("doris.port", "9030");
    private static final String DORIS_USER = System.getProperty("doris.user", "root");
    private static final String DORIS_PASSWORD = System.getProperty("doris.password", "");
    private static final String DORIS_DB = System.getProperty("doris.database", "datay_mysql_cdc_doris");
    private static final String DORIS_DRIVER = "com.mysql.cj.jdbc.Driver";

    private static final String DORIS_QUERY =
        "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8";
    private static final String DORIS_ADMIN_URL = "jdbc:mysql://" + DORIS_HOST + ":" + DORIS_PORT + "/" + DORIS_QUERY;
    private static final String DORIS_URL =
        "jdbc:mysql://" + DORIS_HOST + ":" + DORIS_PORT + "/" + DORIS_DB + DORIS_QUERY;

    private static final String TABLE = "cdc_mysql_doris";
    private static final String DORIS_TABLE = "cdc_mysql_doris";

    /**
     * 列定义：{逻辑列名, MySQL 读取表达式, Doris 读取表达式}。
     * 所有表达式归一化为可直接比较的字符串，避开驱动/浮点显示差异。
     */
    private static final String[][] COLUMNS = {
        {"id", "cast(id as char)", "cast(id as char)"},
        {"c_tinyint", "cast(c_tinyint as char)", "cast(c_tinyint as char)"},
        {"c_smallint", "cast(c_smallint as char)", "cast(c_smallint as char)"},
        {"c_mediumint", "cast(c_mediumint as char)", "cast(c_mediumint as char)"},
        {"c_int", "cast(c_int as char)", "cast(c_int as char)"},
        {"c_bigint", "cast(c_bigint as char)", "cast(c_bigint as char)"},
        {"c_utinyint", "cast(c_utinyint as char)", "cast(c_utinyint as char)"},
        {"c_usmallint", "cast(c_usmallint as char)", "cast(c_usmallint as char)"},
        {"c_umediumint", "cast(c_umediumint as char)", "cast(c_umediumint as char)"},
        {"c_uint", "cast(c_uint as char)", "cast(c_uint as char)"},
        {"c_ubigint", "cast(c_ubigint as char)", "cast(c_ubigint as char)"},
        {"c_float", "cast(round(c_float, 4) as char)", "cast(round(c_float, 4) as char)"},
        {"c_double", "cast(round(c_double, 6) as char)", "cast(round(c_double, 6) as char)"},
        {"c_decimal", "cast(c_decimal as char)", "cast(c_decimal as char)"},
        {"c_char", "trim(c_char)", "trim(c_char)"},
        {"c_varchar", "c_varchar", "c_varchar"},
        {"c_text", "c_text", "c_text"},
        {"c_date", "cast(c_date as char)", "cast(c_date as char)"},
        {"c_datetime", "date_format(c_datetime, '%Y-%m-%d %H:%i:%s')", "date_format(c_datetime, '%Y-%m-%d %H:%i:%s')"},
        {"c_timestamp", "date_format(c_timestamp, '%Y-%m-%d %H:%i:%s')", "date_format(c_timestamp, '%Y-%m-%d %H:%i:%s')"},
        {"c_bool", "cast(c_bool as char)", "cast(c_bool as char)"},
        {"c_json_a", "json_unquote(json_extract(c_json, '$.a'))", "json_unquote(json_extract(c_json, '$.a'))"},
        {"c_json_b", "json_unquote(json_extract(c_json, '$.b'))", "json_unquote(json_extract(c_json, '$.b'))"},
        {"c_enum", "c_enum", "c_enum"},
        {"c_set", "c_set", "c_set"},
        {"c_year", "cast(c_year as char)", "cast(c_year as char)"},
    };

    @Test
    public void testInsertUpdateDeleteThroughStreamLoad() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW/FULL，跳过测试");
        assumeTrue(dorisReachable(), "目标 Doris 不可用，跳过测试");
        resetEnvironment();
        Set<Path> logsBefore = jobLogFiles();

        List<String> mismatches = new ArrayList<>();
        JobHandle job = startJob("mysqlCdcToDoris.json");
        try {
            awaitTrue(this::binlogDumpActive, 30000, "等待 MySQL Binlog 采集器就绪超时", job.error);

            // ---------- INSERT：常用字段类型 ----------
            executeMysql(
                "INSERT INTO test." + TABLE + " VALUES (" +
                "1, -5, 1234, 8388607, 123456, 9000000000, " +
                "200, 60000, 16000000, 4000000000, 18446744073709551615, " +
                "1.5, 3.5, 12345.678901, " +
                "'abc', 'hello世界', 'text-value', " +
                "'2024-03-15', '2024-03-15 12:34:56', '2024-03-15 12:34:56', " +
                "1, '{\"a\":1,\"b\":\"中文\"}', 'b', 'x,z', 2024)"
            );
            awaitTrue(() -> targetRowCount() == 1, 60000, "等待 INSERT 同步到 Doris 超时", job.error);
            collectMismatches("INSERT", mismatches);
            assertEquals("hello世界", targetColumnString("c_varchar", 1));
            assertEquals("text-value", targetColumnString("c_text", 1));
            assertEquals("2024-03-15", targetColumnString("c_date", 1));

            // ---------- 批量 INSERT ----------
            executeMysql("INSERT INTO test." + TABLE + " (id, c_varchar, c_int) VALUES (2, 'batch-2', 2), (3, 'batch-3', 3)");
            awaitTrue(() -> targetRowCount() == 3, 45000, "等待批量 INSERT 同步到 Doris 超时", job.error);
            collectMismatches("BATCH INSERT", mismatches);

            // ---------- UPDATE ----------
            executeMysql(
                "UPDATE test." + TABLE + " SET " +
                "c_tinyint=-6, c_smallint=2345, c_mediumint=654321, c_int=654321, c_bigint=8000000000, " +
                "c_utinyint=255, c_usmallint=65535, c_umediumint=16777215, c_uint=4294967295, " +
                "c_ubigint=18446744073709551615, " +
                "c_float=2.25, c_double=2.5, c_decimal=99999.123456, " +
                "c_char='xyz', c_varchar='updated值', c_text='text-updated', " +
                "c_date='2025-01-02', c_datetime='2025-01-02 01:02:03', c_timestamp='2025-01-02 01:02:03', " +
                "c_bool=0, c_json='{\"a\":2,\"b\":\"更新\"}', c_enum='c', c_set='y', c_year=2025 " +
                "WHERE id=1"
            );
            awaitTrue(
                () -> "updated值".equals(targetColumnString("c_varchar", 1)),
                45000,
                "等待 UPDATE 同步到 Doris 超时",
                job.error
            );
            collectMismatches("UPDATE", mismatches);

            // ---------- NULL 行 ----------
            executeMysql("INSERT INTO test." + TABLE + " (id, c_varchar) VALUES (4, 'only-string')");
            awaitTrue(() -> targetRowCount() == 4, 45000, "等待 NULL 行同步到 Doris 超时", job.error);
            assertNull(queryDorisString("select c_decimal from " + DORIS_DB + "." + DORIS_TABLE + " where id = 4"));
            assertNull(queryDorisString("select c_date from " + DORIS_DB + "." + DORIS_TABLE + " where id = 4"));
            assertEquals("only-string", targetColumnString("c_varchar", 4));
            collectMismatches("NULL", mismatches);

            // ---------- UPDATE 主键 ----------
            executeMysql("UPDATE test." + TABLE + " SET id=5, c_varchar='pk-moved' WHERE id=4");
            awaitTrue(
                () -> targetRowCount() == 4 &&
                    "pk-moved".equals(targetColumnString("c_varchar", 5)) &&
                    targetColumnString("c_varchar", 4) == null,
                45000,
                "等待主键 UPDATE 同步到 Doris 超时",
                job.error
            );
            collectMismatches("UPDATE 主键变更", mismatches);

            // ---------- DELETE ----------
            executeMysql("DELETE FROM test." + TABLE + " WHERE id=1");
            awaitTrue(() -> targetRowCount() == 3, 45000, "等待 DELETE 同步到 Doris 超时", job.error);
            collectMismatches("DELETE", mismatches);
        } finally {
            stopJob(job);
        }

        assertJobSucceeded(job);
        assertTrue(mismatches.isEmpty(), "MySQL CDC → Doris 校验失败:\n - " + String.join("\n - ", mismatches));
        String jobLog = readJobLogs(logsBefore);
        assertTrue(
            jobLog.contains("Doris StreamLoad（模式=INSERT"),
            "INSERT 事件未走 Doris StreamLoad，任务日志:\n" + jobLog
        );
        assertTrue(
            jobLog.contains("Doris StreamLoad（模式=UPDATE"),
            "UPDATE 事件未走 Doris StreamLoad，任务日志:\n" + jobLog
        );
        assertTrue(
            jobLog.contains("Doris StreamLoad（模式=DELETE"),
            "DELETE 事件未走 Doris StreamLoad，任务日志:\n" + jobLog
        );
        assertUniqueKeyModel();
    }

    @Test
    public void testSnapshotThenIncremental() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW/FULL，跳过测试");
        assumeTrue(dorisReachable(), "目标 Doris 不可用，跳过测试");
        resetEnvironment();
        Set<Path> logsBefore = jobLogFiles();

        // 启动前写入存量数据，验证 snapshot 全量读取
        executeMysql(
            "INSERT INTO test." + TABLE + " VALUES (" +
            "1, -5, 1234, 8388607, 123456, 9000000000, " +
            "200, 60000, 16000000, 4000000000, 18446744073709551615, " +
            "1.5, 3.5, 12345.678901, " +
            "'abc', 'snapshot-1', 'snapshot-text-1', " +
            "'2024-01-01', '2024-01-01 12:34:56', '2024-01-01 12:34:56', " +
            "1, '{\"a\":1,\"b\":\"快照\"}', 'a', 'x', 2020)"
        );
        executeMysql(
            "INSERT INTO test." + TABLE + " (id, c_varchar, c_int, c_decimal, c_date) VALUES " +
            "(2, 'snapshot-2', 2, 20.250000, '2024-01-02')"
        );

        List<String> mismatches = new ArrayList<>();
        JobHandle job = startJob("mysqlCdcToDorisSnapshot.json");
        try {
            awaitTrue(() -> targetRowCount() == 2, 90000, "等待 snapshot 全量数据导入 Doris 超时", job.error);
            collectMismatches("SNAPSHOT", mismatches);
            assertEquals("snapshot-1", targetColumnString("c_varchar", 1));

            // snapshot 完成后继续验证增量
            executeMysql("INSERT INTO test." + TABLE + " (id, c_varchar, c_int) VALUES (3, 'incremental-3', 3)");
            executeMysql("UPDATE test." + TABLE + " SET c_varchar='snapshot-updated' WHERE id=1");
            awaitTrue(
                () -> targetRowCount() == 3 && "snapshot-updated".equals(targetColumnString("c_varchar", 1)),
                45000,
                "等待 snapshot 后的增量同步到 Doris 超时",
                job.error
            );
            collectMismatches("SNAPSHOT + 增量", mismatches);
        } finally {
            stopJob(job);
        }

        assertJobSucceeded(job);
        assertTrue(mismatches.isEmpty(), "MySQL CDC → Doris snapshot 校验失败:\n - " + String.join("\n - ", mismatches));
        String jobLog = readJobLogs(logsBefore);
        assertTrue(
            jobLog.contains("Doris StreamLoad（模式=INSERT"),
            "snapshot 未走 Doris StreamLoad，任务日志:\n" + jobLog
        );
    }

    /**
     * 目标表已存在时重启任务：不经过自动建表，直接读取 Doris 元数据并解析 UNIQUE KEY 主键。
     */
    @Test
    public void testRestartWithExistingTargetTable() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW/FULL，跳过测试");
        assumeTrue(dorisReachable(), "目标 Doris 不可用，跳过测试");
        resetEnvironment();

        List<String> mismatches = new ArrayList<>();
        JobHandle first = startJob("mysqlCdcToDoris.json");
        try {
            awaitTrue(this::binlogDumpActive, 30000, "等待首次 MySQL Binlog 采集器就绪超时", first.error);
            executeMysql("INSERT INTO test." + TABLE + " (id, c_varchar, c_int) VALUES (1, 'first-1', 1)");
            awaitTrue(() -> targetRowCount() == 1, 45000, "等待首次 INSERT 同步到 Doris 超时", first.error);
            collectMismatches("首次 INSERT", mismatches);
        } finally {
            stopJobWithoutClosingPools(first);
        }
        // 本用例聚焦“目标表已存在”时的元数据绑定与写入；清空位点让第二次任务从当前位点开始，
        // 避免 CDC 位点恰好落在事务中间导致与本次验证无关的 MissingTableMapEventException。
        resetCheckpoint();

        JobHandle second = startJob("mysqlCdcToDoris.json");
        try {
            awaitTrue(this::binlogDumpActive, 30000, "等待重启后的 MySQL Binlog 采集器就绪超时", second.error);
            executeMysql("INSERT INTO test." + TABLE + " (id, c_varchar, c_int) VALUES (2, 'restart-2', 2)");
            executeMysql("UPDATE test." + TABLE + " SET c_varchar='restart-updated' WHERE id=1");
            awaitTrue(
                () -> targetRowCount() == 2 && "restart-updated".equals(targetColumnString("c_varchar", 1)),
                45000,
                "等待重启后的 INSERT/UPDATE 同步到 Doris 超时",
                second.error
            );
            collectMismatches("重启后 INSERT/UPDATE", mismatches);
        } finally {
            stopJob(second);
            DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        }

        assertJobSucceeded(first);
        assertJobSucceeded(second);
        assertTrue(
            mismatches.isEmpty(),
            "目标表已存在时 MySQL CDC → Doris 校验失败:\n - " + String.join("\n - ", mismatches)
        );
        assertUniqueKeyModel();
    }

    /**
     * MySQL CDC DDL（ADD COLUMN）同步到 Doris。
     *
     * <p>DDL 需要把源库名替换为目标库名（{@code test} → {@code datay_mysql_cdc_doris}），
     * 否则 Doris 会报库不存在；同时验证 ADD COLUMN 后后续 INSERT/UPDATE 能写入新列。</p>
     */
    @Test
    public void testDdlAddColumn() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW/FULL，跳过测试");
        assumeTrue(dorisReachable(), "目标 Doris 不可用，跳过测试");
        resetEnvironment();

        List<String> mismatches = new ArrayList<>();
        JobHandle job = startJob("mysqlCdcToDoris.json");
        try {
            awaitTrue(this::binlogDumpActive, 30000, "等待 MySQL Binlog 采集器就绪超时", job.error);
            executeMysql("INSERT INTO test." + TABLE + " (id, c_varchar, c_int) VALUES (1, 'ddl-before', 1)");
            awaitTrue(() -> targetRowCount() == 1, 45000, "等待 DDL 前 INSERT 同步到 Doris 超时", job.error);

            executeMysql(
                "ALTER TABLE test." + TABLE + " ADD COLUMN c_added VARCHAR(20) DEFAULT 'ddl-default'"
            );
            awaitTrue(
                () -> targetHasColumn("c_added"),
                60000,
                "等待 ADD COLUMN 同步到 Doris 超时（源库名可能未替换为目标库名）",
                job.error
            );
            assertEquals("ddl-default", targetColumnString("c_added", 1));

            executeMysql("UPDATE test." + TABLE + " SET c_added='row1-added' WHERE id=1");
            executeMysql(
                "INSERT INTO test." + TABLE + " (id, c_varchar, c_int, c_added) VALUES (2, 'ddl-2', 2, 'row2-added')"
            );
            awaitTrue(
                () -> targetRowCount() == 2 &&
                    "row1-added".equals(targetColumnString("c_added", 1)) &&
                    "row2-added".equals(targetColumnString("c_added", 2)),
                45000,
                "等待 ADD COLUMN 后的 INSERT/UPDATE 同步到 Doris 超时",
                job.error
            );
            collectMismatches("DDL ADD COLUMN", mismatches);
        } finally {
            stopJob(job);
        }

        assertJobSucceeded(job);
        assertTrue(mismatches.isEmpty(), "DDL ADD COLUMN 后校验失败:\\n - " + String.join("\\n - ", mismatches));
    }

    private static class JobHandle {

        private final ETLFlowTask runner = new ETLFlowTask();
        private final ExecutorService executor = Executors.newSingleThreadExecutor();
        private final AtomicReference<Throwable> error = new AtomicReference<>();
        private Future<?> future;
    }

    private JobHandle startJob(String configFile) throws Exception {
        JobHandle handle = new JobHandle();
        String job = new String(
            Files.readAllBytes(Paths.get(System.getProperty("user.dir"), "src/test", configFile))
        );
        handle.future = handle.executor.submit(() -> {
            try {
                handle.runner.runJob(job);
            } catch (Throwable e) {
                handle.error.set(e);
            }
        });
        return handle;
    }

    private void stopJob(JobHandle handle) {
        stopJobWithoutClosingPools(handle);
        DBUtils.closePool(DORIS_URL, DORIS_USER);
        DBUtils.closePool(DORIS_ADMIN_URL, DORIS_USER);
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
    }

    private void stopJobWithoutClosingPools(JobHandle handle) {
        handle.runner.cancel();
        try {
            if (handle.future != null) {
                handle.future.get(15, TimeUnit.SECONDS);
            }
        } catch (Exception ignored) {
        }
        handle.executor.shutdownNow();
    }

    private void assertJobSucceeded(JobHandle handle) {
        Throwable error = handle.error.get();
        if (error != null && !isCancellation(error)) {
            throw new AssertionError("CDC 同步任务异常结束: " + error.getMessage(), error);
        }
    }

    private void collectMismatches(String phase, List<String> mismatches) {
        try {
            Map<Long, Map<String, String>> source = readRows(mysqlConnection(), true);
            Map<Long, Map<String, String>> target;
            try {
                target = readRows(dorisConnection(), false);
            } catch (Exception e) {
                mismatches.add(phase + " 读取 Doris 目标表失败: " + e.getMessage());
                return;
            }
            if (!source.keySet().equals(target.keySet())) {
                mismatches.add(phase + " 主键集合不一致 source=" + source.keySet() + " target=" + target.keySet());
            }
            for (Map.Entry<Long, Map<String, String>> entry : source.entrySet()) {
                Map<String, String> expected = entry.getValue();
                Map<String, String> actual = target.get(entry.getKey());
                if (actual == null) {
                    continue;
                }
                for (String[] column : COLUMNS) {
                    String e = expected.get(column[0]);
                    String a = actual.get(column[0]);
                    if (e == null ? a != null : !e.equals(a)) {
                        mismatches.add(
                            phase + " id=" + entry.getKey() + " 列 [" + column[0] + "] source=" + e + " target=" + a
                        );
                    }
                }
            }
        } catch (Exception e) {
            mismatches.add(phase + " 校验异常: " + e.getMessage());
        }
    }

    private Map<Long, Map<String, String>> readRows(Connection conn, boolean mysql) throws Exception {
        Map<Long, Map<String, String>> rows = new LinkedHashMap<>();
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < COLUMNS.length; i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(mysql ? COLUMNS[i][1] : COLUMNS[i][2]).append(" AS c").append(i);
        }
        sql.append(" FROM ").append(mysql ? "test." + TABLE : DORIS_DB + "." + DORIS_TABLE).append(" ORDER BY id");
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql.toString())) {
            while (rs.next()) {
                Map<String, String> row = new LinkedHashMap<>();
                for (int i = 0; i < COLUMNS.length; i++) {
                    row.put(COLUMNS[i][0], rs.getString("c" + i));
                }
                rows.put(rs.getLong("c0"), row);
            }
        }
        return rows;
    }

    private int targetRowCount() {
        Integer count = queryDorisInt("select count(*) from " + DORIS_DB + "." + DORIS_TABLE);
        return count == null ? -1 : count;
    }

    private Integer queryDorisInt(String sql) {
        try (Connection conn = dorisConnection(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String queryDorisString(String sql) {
        try (Connection conn = dorisConnection(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String targetColumnString(String column, long id) {
        return queryDorisString(
            "select " + column + " from " + DORIS_DB + "." + DORIS_TABLE + " where id = " + id
        );
    }

    private boolean targetHasColumn(String column) {
        try (Connection conn = dorisConnection(); Statement st = conn.createStatement()) {
            try (ResultSet rs = st.executeQuery(
                "select 1 from information_schema.columns where TABLE_SCHEMA = '" +
                DORIS_DB +
                "' and TABLE_NAME = '" +
                DORIS_TABLE +
                "' and COLUMN_NAME = '" +
                column +
                "'"
            )) {
                return rs.next();
            }
        } catch (Exception e) {
            return false;
        }
    }

    private void assertUniqueKeyModel() throws Exception {
        String createSql = showCreateDorisTable();
        assertTrue(
            createSql.toUpperCase().contains("UNIQUE KEY"),
            "Doris 目标表应为 UNIQUE KEY 模型:\n" + createSql
        );
        TableMeta dorisMeta;
        try (Connection conn = dorisConnection()) {
            dorisMeta = DBUtils.getTableMetaData(dorisInfo(DORIS_URL, DORIS_DB), conn, DORIS_DB, DORIS_TABLE);
        }
        assertTrue(
            dorisMeta.columns().stream().anyMatch(c -> "id".equalsIgnoreCase(c.getName()) && c.isPrimaryKey()),
            "Doris 表元数据应从 UNIQUE KEY 中识别出 id 为主键"
        );
    }

    private String showCreateDorisTable() throws Exception {
        try (
            Connection conn = dorisConnection();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + DORIS_DB + "." + DORIS_TABLE)
        ) {
            return rs.next() ? rs.getString(2) : "";
        }
    }

    private boolean supportsRowBinlog() {
        try (Connection conn = openMysql()) {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("show variables like 'binlog_format'")) {
                if (!rs.next() || !"ROW".equalsIgnoreCase(rs.getString(2))) {
                    return false;
                }
            }
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("show variables like 'log_bin'")) {
                if (!rs.next() || !"ON".equalsIgnoreCase(rs.getString(2))) {
                    return false;
                }
            }
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("show variables like 'binlog_row_image'")) {
                return rs.next() && "FULL".equalsIgnoreCase(rs.getString(2));
            }
        } catch (Exception e) {
            return false;
        }
    }

    private boolean dorisReachable() {
        try (Connection conn = dorisAdminConnection()) {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("select 1")) {
                return rs.next();
            }
        } catch (Exception e) {
            return false;
        }
    }

    private void resetEnvironment() throws Exception {
        DBUtils.closePool(DORIS_URL, DORIS_USER);
        DBUtils.closePool(DORIS_ADMIN_URL, DORIS_USER);
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        resetCheckpoint();

        try (Connection conn = dorisAdminConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE DATABASE IF NOT EXISTS " + DORIS_DB);
        }
        try (Connection conn = dorisConnection(); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + DORIS_DB + "." + DORIS_TABLE);
        }

        try (Connection conn = openMysql(); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS test." + TABLE);
            st.execute(
                "CREATE TABLE test." + TABLE + " (" +
                "id BIGINT PRIMARY KEY, " +
                "c_tinyint TINYINT, c_smallint SMALLINT, c_mediumint MEDIUMINT, " +
                "c_int INT, c_bigint BIGINT, " +
                "c_utinyint TINYINT UNSIGNED, c_usmallint SMALLINT UNSIGNED, c_umediumint MEDIUMINT UNSIGNED, " +
                "c_uint INT UNSIGNED, c_ubigint BIGINT UNSIGNED, " +
                "c_float FLOAT, c_double DOUBLE, c_decimal DECIMAL(20,6), " +
                "c_char CHAR(10), c_varchar VARCHAR(200), c_text TEXT, " +
                "c_date DATE, c_datetime DATETIME, c_timestamp TIMESTAMP NULL, " +
                "c_bool TINYINT(1), c_json JSON, c_enum ENUM('a','b','c'), c_set SET('x','y','z'), c_year YEAR" +
                ")"
            );
        }
    }

    private void resetCheckpoint() {
        File statusFile = new File("./log/etl_status.json");
        if (statusFile.exists()) {
            statusFile.delete();
        }
    }

    private boolean binlogDumpActive() {
        try (Connection conn = openMysql(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("show processlist")) {
            while (rs.next()) {
                String command = rs.getString("Command");
                if (command != null && command.toLowerCase().startsWith("binlog dump")) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private void executeMysql(String sql) throws Exception {
        try (Connection conn = openMysql(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private Connection openMysql() throws Exception {
        return DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
    }

    private Connection mysqlConnection() throws Exception {
        return DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
    }

    private Connection dorisAdminConnection() throws Exception {
        return DBUtils.getConnection(dorisInfo(DORIS_ADMIN_URL, null));
    }

    private Connection dorisConnection() throws Exception {
        return DBUtils.getConnection(dorisInfo(DORIS_URL, DORIS_DB));
    }

    private DatasourceInfo dorisInfo(String url, String schema) {
        DatasourceInfo doris = new DatasourceInfo();
        doris.setType("doris");
        doris.setUrl(url);
        doris.setDriver(DORIS_DRIVER);
        doris.setUsername(DORIS_USER);
        doris.setPassword(DORIS_PASSWORD);
        doris.setDbschema(schema);
        return doris;
    }

    private Set<Path> jobLogFiles() {
        Set<Path> files = new LinkedHashSet<>();
        Path dir = Paths.get("log", "test");
        if (!Files.isDirectory(dir)) {
            return files;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.log")) {
            for (Path path : stream) {
                files.add(path);
            }
        } catch (Exception ignored) {
        }
        return files;
    }

    private String readJobLogs(Set<Path> before) {
        StringBuilder content = new StringBuilder();
        Path dir = Paths.get("log", "test");
        if (!Files.isDirectory(dir)) {
            return content.toString();
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.log")) {
            for (Path path : stream) {
                if (before.contains(path)) {
                    continue;
                }
                content.append(new String(Files.readAllBytes(path), java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
        return content.toString();
    }

    private void awaitTrue(BooleanSupplier condition, long timeoutMillis, String message, AtomicReference<Throwable> jobError)
        throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Throwable error = jobError.get();
            if (error != null && !isCancellation(error)) {
                throw new AssertionError(message + "；任务已异常结束: " + error.getMessage(), error);
            }
            Thread.sleep(200);
        }
        assertTrue(false, message);
    }

    private boolean isCancellation(Throwable throwable) {
        while (throwable != null) {
            if (throwable instanceof InterruptedException) {
                return true;
            }
            String message = throwable.getMessage();
            if (message != null && message.contains("InterruptedException")) {
                return true;
            }
            throwable = throwable.getCause();
        }
        return false;
    }
}
