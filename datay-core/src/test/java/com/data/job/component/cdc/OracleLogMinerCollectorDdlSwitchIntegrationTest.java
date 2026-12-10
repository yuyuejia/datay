package com.data.job.component.cdc;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * 使用真实 Oracle LogMiner 验证 DDL 采集开关。
 *
 * <p>需要本地 Oracle 开启 ARCHIVELOG、补充日志并具备 LOGMINING 权限；不满足时自动跳过。</p>
 */
class OracleLogMinerCollectorDdlSwitchIntegrationTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");

    @Test
    void shouldControlDdlEventWithRealLogMiner() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");

        String offTable = "CDC_DDL_SWITCH_OFF";
        String onTable = "CDC_DDL_SWITCH_ON";
        try {
            createTable(offTable);
            ScenarioResult off = runScenario(offTable, false);
            assertTrue(off.events.stream().noneMatch(this::isDdlEvent), "关闭 DDL 采集后不应收到 QUERY 事件: " + off.events);
            assertNotNull(off.dmlBarrier.get(), "关闭 DDL 采集后应仍能收到后续 DML");

            createTable(onTable);
            ScenarioResult on = runScenario(onTable, true);
            assertTrue(
                on.events.stream().anyMatch(event -> isDdlEvent(event) && event.getQuery().contains("AGE")),
                "开启 DDL 采集后应收到包含 AGE 的 DDL QUERY 事件: " + on.events
            );
            assertNotNull(on.dmlBarrier.get(), "开启 DDL 采集后应继续收到 DML");
        } finally {
            dropTable(offTable);
            dropTable(onTable);
        }
    }

    private ScenarioResult runScenario(String table, boolean collectDdl) throws Exception {
        List<BinlogEvent> events = new CopyOnWriteArrayList<>();
        AtomicReference<BinlogEvent> dmlBarrier = new AtomicReference<>();
        AtomicReference<Throwable> handlerError = new AtomicReference<>();
        OracleLogMinerCollector collector = new OracleLogMinerCollector(
            datasource(),
            SCHEMA,
            table,
            null,
            500L,
            new BinlogEventHandler() {
                @Override
                public void handleEvent(BinlogEvent event) {
                    events.add(event);
                    if (event.getEventType() == BinlogEvent.EventType.INSERT) {
                        dmlBarrier.compareAndSet(null, event);
                    }
                }

                @Override
                public void handleError(BinlogEvent event, Exception exception) {
                    handlerError.compareAndSet(null, exception);
                }
            }
        );
        collector.setCollectDdl(collectDdl);
        long startScn = collector.prepare();
        collector.setStartScn(startScn);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<?> future = executor.submit(collector::start);
        try {
            awaitTrue(collector::isRunning, 30000, "等待 Oracle LogMiner 启动超时");
            Thread.sleep(500);

            execute("ALTER TABLE " + quote(table) + " ADD (AGE NUMBER(10))");
            execute("INSERT INTO " + quote(table) + " (ID, NAME, AGE) VALUES (1, 'row-1', 10)");

            if (collectDdl) {
                awaitTrue(() -> events.stream().anyMatch(this::isDdlEvent), 30000, "开启 DDL 采集后未收到 QUERY 事件");
            }
            awaitTrue(() -> dmlBarrier.get() != null, 30000, "DDL 之后的 INSERT 未同步到采集器");
            assertTrue(handlerError.get() == null, "LogMiner 处理失败: " + handlerError.get());
            return new ScenarioResult(events, dmlBarrier);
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
        dropTable(table);
        execute("CREATE TABLE " + quote(table) + " (ID NUMBER PRIMARY KEY, NAME VARCHAR2(50))");
    }

    private void dropTable(String table) {
        try {
            execute(
                "BEGIN EXECUTE IMMEDIATE 'DROP TABLE " + quote(table) + " PURGE'; EXCEPTION WHEN OTHERS THEN NULL; END;"
            );
        } catch (Exception ignored) {
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private String quote(String table) {
        return SCHEMA + "." + table;
    }

    private boolean supportsLogMiner() {
        try (Connection conn = open()) {
            String logMode;
            String suppMin;
            try (
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT LOG_MODE, SUPPLEMENTAL_LOG_DATA_MIN FROM V$DATABASE")
            ) {
                if (!rs.next()) {
                    return false;
                }
                logMode = rs.getString(1);
                suppMin = rs.getString(2);
            }
            if (!"ARCHIVELOG".equalsIgnoreCase(logMode)) {
                return false;
            }
            if (suppMin == null || "NO".equalsIgnoreCase(suppMin)) {
                return false;
            }
            boolean roleOk = queryInt(conn, "SELECT COUNT(*) FROM SESSION_ROLES WHERE ROLE = 'LOGMINING'") > 0;
            boolean privOk =
                queryInt(conn, "SELECT COUNT(*) FROM SESSION_PRIVS WHERE PRIVILEGE = 'SELECT ANY TRANSACTION'") > 0;
            return roleOk || privOk;
        } catch (Exception e) {
            return false;
        }
    }

    private int queryInt(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private Connection open() throws Exception {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
    }

    private DatasourceInfo datasource() {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("ORACLE");
        datasource.setUrl(ORACLE_URL);
        datasource.setUsername(ORACLE_USER);
        datasource.setPassword(ORACLE_PASSWORD);
        datasource.setDbschema(SCHEMA);
        return datasource;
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
        private final AtomicReference<BinlogEvent> dmlBarrier;

        private ScenarioResult(List<BinlogEvent> events, AtomicReference<BinlogEvent> dmlBarrier) {
            this.events = events;
            this.dmlBarrier = dmlBarrier;
        }
    }
}
