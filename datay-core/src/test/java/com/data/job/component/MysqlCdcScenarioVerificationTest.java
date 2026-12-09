package com.data.job.component;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * MySQL CDC 场景验证：
 *
 * <ul>
 *   <li>大事务完整同步，并验证完成后重启不会重复/漏数；</li>
 *   <li>大事务执行到一半停止后重启，任务应快速失败（重复 INSERT）而不是静默卡住；</li>
 *   <li>长时间停采但 binlog 仍保留时能够追平；</li>
 *   <li>位点对应的 binlog 文件丢失时任务失败。</li>
 * </ul>
 */
public class MysqlCdcScenarioVerificationTest {

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";

    private static final String BIG_TABLE = "cdc_scenario_big";
    private static final String DOWNTIME_TABLE = "cdc_scenario_downtime";
    private static final String POS_TABLE = "cdc_scenario_pos";

    private static final int BIG_ROWS = Integer.getInteger("mysql.scenario.largeRows", 100_000);
    private static final int STOP_ROWS = Integer.getInteger("mysql.scenario.stopRows", 300_000);
    private static final int DOWNTIME_BATCHES = Integer.getInteger("mysql.scenario.downtimeBatches", 5);
    private static final long DOWNTIME_DELAY_MS = Long.getLong("mysql.scenario.downtimeDelayMs", 300L);

    @Test
    public void largeTransactionShouldCompleteAndRestartSafely() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW 格式或缺少复制权限，跳过测试");
        String jobCode = "mysql-cdc-large-complete";
        String duckFile = "./target/mysql-cdc-large-complete.db";
        reset(BIG_TABLE, duckFile, jobCode);
        executeMysql("INSERT INTO " + BIG_TABLE + " (id, name, amount) VALUES (1, 'baseline', 0)");

        CdcJob job = new CdcJob(jobCode, jobJson(BIG_TABLE, duckFile, true, 6101, 5, 1000));
        job.start(true);
        try {
            await(() -> countDuck(duckFile, BIG_TABLE) == 1, 60000, "基line 同步超时");
            insertLargeTransaction(BIG_TABLE, BIG_ROWS);
            await(() -> countDuck(duckFile, BIG_TABLE) == BIG_ROWS + 1, 300000, "大事务同步超时");
            assertAggregatesEqual(BIG_TABLE, duckFile);
            System.out.printf("MYSQL_LARGE_COMPLETE_OK rows=%d%n", BIG_ROWS + 1);
        } finally {
            job.stop();
        }
        job.assertNoError();

        // 等待 XID 事务边界检查点落盘后再重启
        Thread.sleep(1500);
        CdcJob restarted = new CdcJob(jobCode, jobJson(BIG_TABLE, duckFile, true, 6101, 5, 1000));
        restarted.start(false);
        try {
            Thread.sleep(5000);
            assertEquals(BIG_ROWS + 1, countDuck(duckFile, BIG_TABLE), "完成后重启行数不应变化");
            assertAggregatesEqual(BIG_TABLE, duckFile);
            System.out.println("MYSQL_LARGE_RESTART_OK");
        } finally {
            restarted.stop();
        }
        restarted.assertNoError();
    }

    @Test
    public void largeTransactionStoppedMidwayShouldFailVisibly() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW 格式或缺少复制权限，跳过测试");
        String jobCode = "mysql-cdc-large-stop";
        String duckFile = "./target/mysql-cdc-large-stop.db";
        reset(BIG_TABLE, duckFile, jobCode);
        executeMysql("INSERT INTO " + BIG_TABLE + " (id, name, amount) VALUES (1, 'baseline', 0)");

        CdcJob first = new CdcJob(jobCode, jobJson(BIG_TABLE, duckFile, true, 6102, 5, 1000));
        first.start(true);
        int partial;
        try {
            await(() -> countDuck(duckFile, BIG_TABLE) == 1, 60000, "基线同步超时");
            insertLargeTransaction(BIG_TABLE, STOP_ROWS);
            long deadline = System.currentTimeMillis() + 60000;
            while (System.currentTimeMillis() < deadline) {
                int current = countDuck(duckFile, BIG_TABLE);
                if (current > 1 && current < STOP_ROWS + 1) {
                    break;
                }
                Thread.sleep(5);
            }
            first.stop();
            partial = countDuck(duckFile, BIG_TABLE);
        } finally {
            first.stop();
        }
        assertTrue(partial > 1, "大事务未开始同步，无法验证中途停止场景");
        assertTrue(partial < STOP_ROWS + 1, "大事务在停止前已经完成，测试未覆盖中途停止场景");
        System.out.printf("MYSQL_LARGE_STOP_OK partialRows=%d%n", partial);

        CdcJob second = new CdcJob(jobCode, jobJson(BIG_TABLE, duckFile, true, 6102, 5, 1000));
        second.start(false);
        try {
            // 期望：从最近事务边界重放，重复 INSERT 由数据库报错，任务失败，而不是静默卡住
            await(second::isDone, 60000, "大事务中途停止重启后任务未失败（可能静默卡住）");
            Throwable error = second.error();
            assertNotNull(error, "重启任务应因重复 INSERT 失败");
            String message = messages(error);
            System.out.println("[MYSQL_LARGE_STOP_ERROR] " + message);
            assertTrue(
                message.contains("Duplicate key") ||
                message.contains("主键") ||
                message.contains("constraint") ||
                message.contains("数据迁移失败"),
                "重启应产生可见的重复写入错误：" + message
            );
        } finally {
            second.stop();
        }
    }

    @Test
    public void longDowntimeWithRetainedBinlogsShouldCatchUp() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW 格式或缺少复制权限，跳过测试");
        String jobCode = "mysql-cdc-long-downtime";
        String duckFile = "./target/mysql-cdc-long-downtime.db";
        reset(DOWNTIME_TABLE, duckFile, jobCode);
        executeMysql("INSERT INTO " + DOWNTIME_TABLE + " (id, name, amount) VALUES (1, 'baseline', 0)");

        String json = jobJson(DOWNTIME_TABLE, duckFile, true, 6103, 5, 1000);
        CdcJob first = new CdcJob(jobCode, json);
        first.start(true);
        try {
            await(() -> countDuck(duckFile, DOWNTIME_TABLE) == 1, 60000, "停机前基线同步超时");
        } finally {
            first.stop();
        }
        first.assertNoError();
        Thread.sleep(500);

        // 停采期间产生多个事务
        try (Connection conn = mysql()) {
            for (int batch = 0; batch < DOWNTIME_BATCHES; batch++) {
                conn.setAutoCommit(false);
                int offset = 1000 + batch * 1000;
                try (Statement st = conn.createStatement()) {
                    st.execute("SET SESSION cte_max_recursion_depth=2000");
                    st.execute(
                        "INSERT INTO " + DOWNTIME_TABLE + " (id, name, amount) " +
                        "WITH RECURSIVE seq AS (SELECT 1 n UNION ALL SELECT n + 1 FROM seq WHERE n < 1000) " +
                        "SELECT " + (offset - 1) + " + n, CONCAT('down-', " + (offset - 1) + " + n), " +
                        "ROUND(MOD(n, 100) * 1.25, 4) FROM seq"
                    );
                    st.execute("UPDATE " + DOWNTIME_TABLE + " SET amount = amount + 1, name = CONCAT('upd-', id) WHERE MOD(id, 11) = " + batch);
                    st.execute("DELETE FROM " + DOWNTIME_TABLE + " WHERE id > 1000 AND MOD(id, 17) = " + batch);
                }
                conn.commit();
                Thread.sleep(DOWNTIME_DELAY_MS);
            }
        }
        Thread.sleep(2000);

        CdcJob second = new CdcJob(jobCode, json);
        second.start(false);
        try {
            int expected = countMysql(DOWNTIME_TABLE);
            await(() -> countDuck(duckFile, DOWNTIME_TABLE) == expected, 180000, "长时间停采后重启未追平");
            assertAggregatesEqual(DOWNTIME_TABLE, duckFile);
            System.out.printf("MYSQL_LONG_DOWNTIME_OK rows=%d%n", expected);
        } finally {
            second.stop();
        }
        second.assertNoError();
    }

    @Test
    public void missingBinlogFileShouldFailFast() throws Exception {
        assumeTrue(supportsRowBinlog(), "本地 MySQL 未开启 binlog ROW 格式或缺少复制权限，跳过测试");
        String jobCode = "mysql-cdc-missing-binlog";
        String duckFile = "./target/mysql-cdc-missing-binlog.db";
        reset(POS_TABLE, duckFile, jobCode);
        executeMysql("INSERT INTO " + POS_TABLE + " (id, name, amount) VALUES (1, 'baseline', 0)");

        String json = jobJson(POS_TABLE, duckFile, true, 6104, 1, 10);
        CdcJob first = new CdcJob(jobCode, json);
        first.start(true);
        try {
            await(() -> countDuck(duckFile, POS_TABLE) == 1, 60000, "位点测试基线同步超时");
        } finally {
            first.stop();
        }
        first.assertNoError();
        Thread.sleep(500);

        // 模拟位点对应的 binlog 文件已被清理
        Path statusPath = Path.of(System.getProperty("user.dir"), "log", "status_" + jobCode + ".json");
        JSONObject status = JSON.parseObject(Files.readString(statusPath, StandardCharsets.UTF_8));
        status.put("MySQLBinlogInput.binlogFile", "binlog.999999");
        status.put("MySQLBinlogInput.binlogPosition", 4L);
        Files.writeString(statusPath, status.toJSONString(), StandardCharsets.UTF_8);

        CdcJob second = new CdcJob(jobCode, json);
        second.start(false);
        try {
            await(second::isDone, 30000, "binlog 文件丢失时任务未在超时内失败");
            Throwable error = second.error();
            assertNotNull(error, "任务应失败");
            String message = messages(error);
            System.out.println("[MYSQL_MISSING_BINLOG_ERROR] " + message);
            assertTrue(
                message.contains("最大重连次数") ||
                message.contains("binlog") ||
                message.contains("Could not find"),
                "错误信息应说明 binlog 位点不可用：" + message
            );
        } finally {
            second.stop();
        }
    }

    private void insertLargeTransaction(String table, int rows) throws Exception {
        try (Connection conn = mysql(); Statement st = conn.createStatement()) {
            st.execute("SET SESSION cte_max_recursion_depth=" + (rows + 1000));
            conn.setAutoCommit(false);
            st.execute(
                "INSERT INTO " + table + " (id, name, amount) " +
                "WITH RECURSIVE seq AS (SELECT 1 n UNION ALL SELECT n + 1 FROM seq WHERE n < " + rows + ") " +
                "SELECT 1000 + n, CONCAT('big-', 1000 + n), ROUND(MOD(n, 1000) * 1.37, 4) FROM seq"
            );
            conn.commit();
        }
    }

    private void reset(String table, String duckFile, String jobCode) throws Exception {
        closeDuck(duckFile);
        new File(duckFile).delete();
        new File(duckFile + ".wal").delete();
        Files.deleteIfExists(Path.of(System.getProperty("user.dir"), "log", "status_" + jobCode + ".json"));
        try (Connection conn = mysql(); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + table);
            st.execute("CREATE TABLE " + table + " (id BIGINT PRIMARY KEY, name VARCHAR(100), amount DECIMAL(18,4))");
        }
    }

    private String jobJson(
        String table,
        String duckFile,
        boolean snapshot,
        long serverId,
        int reconnectMaxAttempts,
        long reconnectIntervalMs
    ) {
        return """
            {
              "units": [
                {
                  ".id": "MySQLBinlogInput",
                  ".name": "MySQLBinlogInput",
                  "sourceId": {
                    "type": "mysql",
                    "url": "%s",
                    "driver": "com.mysql.cj.jdbc.Driver",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "test"
                  },
                  "databaseNamePattern": "test",
                  "tableNamePattern": "%s",
                  "serverId": %d,
                  "snapshot": %s,
                  "reconnectMaxAttempts": %d,
                  "reconnectIntervalMs": %d
                },
                {
                  ".id": "StreamJdbcOutput",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {
                    "type": "duckdb",
                    "url": "jdbc:duckdb:%s",
                    "driver": "org.duckdb.DuckDBDriver",
                    "dbschema": "main"
                  },
                  "schema": "main",
                  "table": "",
                  "model": "auto"
                }
              ],
              "connections": [
                { "sourceId": "MySQLBinlogInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            table,
            serverId,
            snapshot,
            reconnectMaxAttempts,
            reconnectIntervalMs,
            duckFile
        );
    }

    private boolean supportsRowBinlog() {
        try (Connection conn = mysql()) {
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
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("show grants for current_user()")) {
                StringBuilder grants = new StringBuilder();
                while (rs.next()) {
                    grants.append(rs.getString(1)).append(' ');
                }
                String text = grants.toString().toUpperCase();
                return text.contains("REPLICATION SLAVE") || text.contains("ALL PRIVILEGES");
            }
        } catch (Exception e) {
            return false;
        }
    }

    private void assertAggregatesEqual(String table, String duckFile) {
        List<String> source = mysqlAggregates(table);
        List<String> target = duckAggregates(duckFile, table);
        assertEquals(source, target, "源/目标聚合结果不一致");
    }

    private List<String> mysqlAggregates(String table) {
        try (
            Connection conn = mysql();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT COUNT(*), COALESCE(SUM(id),0), COALESCE(SUM(CAST(amount * 10000 AS SIGNED)),0), " +
                "COUNT(DISTINCT id), MIN(id), MAX(id) FROM " +
                table
            )
        ) {
            rs.next();
            return List.of(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)
            );
        } catch (Exception e) {
            throw new AssertionError("源表聚合查询失败: " + e.getMessage(), e);
        }
    }

    private List<String> duckAggregates(String duckFile, String table) {
        try (
            Connection conn = duck(duckFile);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT COUNT(*), COALESCE(SUM(id),0), COALESCE(SUM(CAST(amount * 10000 AS BIGINT)),0), " +
                "COUNT(DISTINCT id), MIN(id), MAX(id) FROM main." +
                table
            )
        ) {
            rs.next();
            return List.of(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)
            );
        } catch (Exception e) {
            throw new AssertionError("目标表聚合查询失败: " + e.getMessage(), e);
        }
    }

    private int countMysql(String table) {
        return queryMysqlInt("select count(*) from " + table);
    }

    private int countDuck(String duckFile, String table) {
        Integer count = queryDuckInt(duckFile, "select count(*) from main." + table);
        return count == null ? -1 : count;
    }

    private int queryMysqlInt(String sql) {
        try (Connection conn = mysql(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    private Integer queryDuckInt(String duckFile, String sql) {
        try (Connection conn = duck(duckFile); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void executeMysql(String sql) throws Exception {
        try (Connection conn = mysql(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private Connection mysql() throws Exception {
        return DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
    }

    private Connection duck(String duckFile) throws Exception {
        DatasourceInfo duck = new DatasourceInfo();
        duck.setType("duckdb");
        duck.setUrl("jdbc:duckdb:" + duckFile);
        return DBUtils.getConnection(duck);
    }

    private void closeDuck(String duckFile) {
        try {
            DBUtils.closePool("jdbc:duckdb:" + duckFile, null);
        } catch (Exception ignored) {
        }
    }

    private void await(BooleanSupplier condition, long timeoutMillis, String message) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(200);
        }
        assertTrue(false, message);
    }

    private static String messages(Throwable throwable) {
        StringBuilder builder = new StringBuilder();
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current.getMessage() != null) {
                builder.append(current.getMessage()).append(" <- ");
            }
        }
        return builder.toString();
    }

    private static boolean isCancellation(Throwable throwable) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current instanceof InterruptedException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.contains("InterruptedException")) {
                return true;
            }
        }
        return false;
    }

    private static TaskInstance taskInstance(String jobCode) {
        TaskInstance instance = new TaskInstance();
        instance.setId(jobCode);
        instance.setInstanceCode(jobCode);
        instance.setJobCode(jobCode);
        instance.setJobName(jobCode);
        return instance;
    }

    private static final class CdcJob {

        private final String jobCode;
        private final String json;
        private final AtomicReference<Throwable> error = new AtomicReference<>();
        private ETLFlowTask runner;
        private ExecutorService executor;
        private Future<?> future;

        private CdcJob(String jobCode, String json) {
            this.jobCode = jobCode;
            this.json = json;
        }

        private void start(boolean resetStatus) throws Exception {
            if (resetStatus) {
                Files.deleteIfExists(Path.of(System.getProperty("user.dir"), "log", "status_" + jobCode + ".json"));
            }
            runner = new ETLFlowTask(taskInstance(jobCode), null);
            executor = Executors.newSingleThreadExecutor();
            future = executor.submit(() -> {
                try {
                    runner.runJob(json);
                } catch (Throwable e) {
                    error.set(e);
                }
            });
            Thread.sleep(300);
        }

        private boolean isDone() {
            return future != null && future.isDone();
        }

        private Throwable error() {
            return error.get();
        }

        private void stop() {
            if (runner != null) {
                runner.cancel();
            }
            if (future != null) {
                try {
                    future.get(15, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            }
            if (executor != null) {
                executor.shutdownNow();
            }
        }

        private void assertNoError() {
            Throwable throwable = error.get();
            if (throwable != null && !isCancellation(throwable)) {
                throw new AssertionError("CDC 任务异常结束: " + messages(throwable), throwable);
            }
        }
    }
}
