package com.data.job.component.cdc;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * 使用真实 MySQL Binlog 验证 DDL 采集开关。
 *
 * <p>需要本地 MySQL 开启 {@code log_bin}、{@code binlog_format=ROW}，并具备复制权限。
 * 不满足时自动跳过。</p>
 */
class MySQLBinlogCollectorDdlSwitchIntegrationTest {

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";

    @Test
    void shouldControlDdlEventWithRealMysql() throws Exception {
        assumeTrue(mysqlReplicationReady(), "本地 MySQL 未开启 binlog ROW 或账号无复制权限，跳过测试");

        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String disabledTable = "ddl_off_" + suffix;
        String enabledTable = "ddl_on_" + suffix;
        try {
            createTable(disabledTable);
            ScenarioResult disabled = runScenario(disabledTable, false, randomServerId());
            assertTrue(
                disabled.events.stream().noneMatch(this::isDdlEvent),
                "关闭 DDL 采集后不应下发 QUERY 事件，实际事件: " + disabled.events
            );
            assertTrue(disabled.checkpoints.get() > 0, "关闭 DDL 采集后仍应推进 binlog 位点");

            createTable(enabledTable);
            ScenarioResult enabled = runScenario(enabledTable, true, randomServerId());
            assertTrue(
                enabled.events.stream().anyMatch(event -> isDdlEvent(event) && event.getQuery().contains(enabledTable)),
                "开启 DDL 采集后应收到包含目标表的 QUERY 事件，实际事件: " + enabled.events
            );
        } finally {
            dropTable(disabledTable);
            dropTable(enabledTable);
        }
    }

    private ScenarioResult runScenario(String table, boolean collectDdl, long serverId) throws Exception {
        List<BinlogEvent> events = new CopyOnWriteArrayList<>();
        AtomicInteger checkpoints = new AtomicInteger();
        MySQLBinlogCollector collector = new MySQLBinlogCollector(
            datasource(),
            new BinlogEventHandler() {
                @Override
                public void handleEvent(BinlogEvent event) {
                    events.add(event);
                }

                @Override
                public void handleError(BinlogEvent event, Exception exception) {}

                @Override
                public void checkpoint(String binlogFile, String position) {
                    checkpoints.incrementAndGet();
                }
            }
        );
        collector.setServerId(serverId);
        collector.setDatabaseNamePattern(Pattern.compile("^test$"));
        collector.setTableNamePattern(Pattern.compile("^" + Pattern.quote(table) + "$"));
        collector.setCollectDdl(collectDdl);
        collector.setReconnectMaxAttempts(0);
        collector.setReconnectIntervalMs(200);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<?> future = executor.submit(collector::start);
        try {
            awaitTrue(collector::isRunning, 30000, "等待 Binlog 采集器连接 MySQL 超时");
            Thread.sleep(500);
            int checkpointBefore = checkpoints.get();

            executeMysql("ALTER TABLE test." + table + " ADD COLUMN extra_col INT DEFAULT 0");

            if (collectDdl) {
                awaitTrue(
                    () -> events.stream().anyMatch(this::isDdlEvent),
                    15000,
                    "开启 DDL 采集后未收到 QUERY 事件"
                );
            } else {
                awaitTrue(
                    () -> checkpoints.get() > checkpointBefore,
                    15000,
                    "关闭 DDL 采集后未观察到 DDL 位点推进"
                );
                Thread.sleep(1000);
            }
            return new ScenarioResult(events, checkpoints);
        } finally {
            collector.stop();
            try {
                future.get(10, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
            executor.shutdownNow();
        }
    }

    private boolean isDdlEvent(BinlogEvent event) {
        return event.getEventType() == BinlogEvent.EventType.QUERY
            && event.getQuery() != null
            && event.getQuery().toUpperCase().contains("ALTER TABLE");
    }

    private void createTable(String table) throws Exception {
        executeMysql("DROP TABLE IF EXISTS test." + table);
        executeMysql("CREATE TABLE test." + table + " (id BIGINT PRIMARY KEY, name VARCHAR(50))");
    }

    private void dropTable(String table) {
        try {
            executeMysql("DROP TABLE IF EXISTS test." + table);
        } catch (Exception ignored) {
        }
    }

    private void executeMysql(String sql) throws Exception {
        try (Connection conn = openMysql(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private boolean mysqlReplicationReady() {
        try (Connection conn = openMysql()) {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SHOW VARIABLES LIKE 'binlog_format'")) {
                if (!rs.next() || !"ROW".equalsIgnoreCase(rs.getString(2))) {
                    return false;
                }
            }
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SHOW VARIABLES LIKE 'log_bin'")) {
                return rs.next() && "ON".equalsIgnoreCase(rs.getString(2));
            }
        } catch (Exception e) {
            return false;
        }
    }

    private Connection openMysql() throws Exception {
        return DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
    }

    private DatasourceInfo datasource() {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("MYSQL");
        datasource.setUrl(MYSQL_URL);
        datasource.setUsername(MYSQL_USER);
        datasource.setPassword(MYSQL_PASSWORD);
        datasource.setDbschema("test");
        return datasource;
    }

    private long randomServerId() {
        return ThreadLocalRandom.current().nextLong(5000, 9000);
    }

    private void awaitTrue(BooleanSupplier condition, long timeoutMillis, String message) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(200);
        }
        assertTrue(false, message);
    }

    private static final class ScenarioResult {

        private final List<BinlogEvent> events;
        private final AtomicInteger checkpoints;

        private ScenarioResult(List<BinlogEvent> events, AtomicInteger checkpoints) {
            this.events = events;
            this.checkpoints = checkpoints;
        }
    }
}
