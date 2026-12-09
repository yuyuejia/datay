package com.data.job.component;

import com.data.job.DatasourceInfo;
import com.data.job.component.cdc.BinlogEvent;
import com.data.job.component.cdc.BinlogEventHandler;
import com.data.job.component.cdc.CdcMiningException;
import com.data.job.component.cdc.DmLogMinerCollector;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 达梦 CDC 数据丢失场景回归测试，直接驱动真实的 {@link DmLogMinerCollector}。
 *
 * <p>覆盖以下曾经会丢数据或静默卡死的场景：</p>
 * <ul>
 *   <li>事务的 DML 落在上一个挖掘窗口、提交落在下一个窗口（正常运行时跨窗口提交）；</li>
 *   <li>同一事务修改多张表，第一张表已落库后进程崩溃，重启后其余表不能丢；</li>
 *   <li>单个大事务完整下发；</li>
 *   <li>位点对应的归档日志被清理时快速失败，而不是静默跳过。</li>
 * </ul>
 *
 * <p>前置条件与 {@code DmCdcToDuckDBTest} 相同：归档模式、逻辑日志、{@code DBMS_LOGMNR}
 * 以及相关系统视图查询权限；不满足时测试自动跳过。</p>
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class DmCdcScenarioVerificationTest {

    private static final String DM_URL = System.getProperty("dm.url", "jdbc:dm://127.0.0.1:5236");
    private static final String DM_USER = System.getProperty("dm.user", "DATAY");
    private static final String DM_PASSWORD = System.getProperty("dm.password", "Datay123456");
    private static final String SCHEMA = System.getProperty("dm.schema", "DATAY");

    private static final long POLL_INTERVAL_MS = 500L;
    private static final long ARCHIVE_SWITCH_INTERVAL_MS = 1000L;

    /**
     * 大事务行数。默认值兼顾回归测试耗时；可执行
     * {@code -Ddm.scenario.largeRows=20000} 做更深度验证。
     */
    private static final int LARGE_ROWS = Integer.getInteger("dm.scenario.largeRows", 3_000);

    @Test
    @Order(1)
    public void crossWindowUncommittedTransactionShouldNotBeLost() throws Exception {
        assumeTrue(supportsLogMiner(), "本地达梦未开启归档/逻辑日志或账号权限不足，跳过测试");
        assumeTrue(supportsTransactionView(), "缺少 V$TRX 查询权限，跳过测试");

        String table = "CDC_SCEN_WINDOW";
        try {
            reset(table);
            archiveSwitch();
            long startScn = currentLsn();

            RecordingHandler handler = new RecordingHandler();
            DmLogMinerCollector collector = newCollector(table, startScn, handler);
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread thread = startCollector(collector, error);
            Connection uncommitted = null;
            try {
                // 事务 A 的 DML 先进入日志但暂不提交
                uncommitted = dmConnection();
                uncommitted.setAutoCommit(false);
                try (Statement st = uncommitted.createStatement()) {
                    st.execute(
                        "INSERT INTO " + qualified(table) + " (ID, V) VALUES (1, 'uncommitted-A')"
                    );
                }
                Thread.sleep(300);

                // 事务 B 随后提交，推动采集器越过 A 的 DML SCN
                execute("INSERT INTO " + qualified(table) + " (ID, V) VALUES (2, 'committed-B')");
                await(
                    () -> handler.count(table) >= 1,
                    90_000,
                    "已提交事务 B 未在超时内采集到"
                );
                Thread.sleep(2_500);

                uncommitted.commit();
                uncommitted = null;
                await(
                    () -> handler.containsValue(table, "uncommitted-A"),
                    90_000,
                    "跨窗口未提交事务 A 在提交后丢失"
                );
            } finally {
                closeQuietly(uncommitted);
                stopCollector(collector, thread, error);
            }
        } finally {
            reset(table);
        }
    }

    @Test
    @Order(2)
    public void restartAfterPartialMultiTableTransactionShouldRecoverRemainingTables() throws Exception {
        assumeTrue(supportsLogMiner(), "本地达梦未开启归档/逻辑日志或账号权限不足，跳过测试");
        assumeTrue(supportsTransactionView(), "缺少 V$TRX 查询权限，跳过测试");

        String t1 = "CDC_SCEN_T1";
        String t2 = "CDC_SCEN_T2";
        try {
            reset(t1, t2);
            archiveSwitch();
            long startScn = currentLsn();

            RecordingHandler firstRun = new RecordingHandler();
            DmLogMinerCollector collector = newCollector(t1 + "|" + t2, startScn, firstRun);
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread thread = startCollector(collector, error);
            try {
                Thread.sleep(800);

                // 同一事务依次写入 T1、T2 后提交
                try (Connection tx = dmConnection()) {
                    tx.setAutoCommit(false);
                    try (Statement st = tx.createStatement()) {
                        st.execute("INSERT INTO " + qualified(t1) + " (ID, V) VALUES (1, 't1')");
                        Thread.sleep(300);
                        st.execute("INSERT INTO " + qualified(t2) + " (ID, V) VALUES (1, 't2')");
                    }
                    tx.commit();
                }

                await(
                    () -> firstRun.count(t1) >= 1 && firstRun.count(t2) >= 1,
                    90_000,
                    () -> "首次运行未同时采集到跨表事务: t1=" + firstRun.count(t1) + ", t2=" + firstRun.count(t2)
                        + ", events=" + firstRun.snapshot()
                );

                BinlogEvent t1Event = firstRun.first(t1);
                assertNotNull(t1Event, "未记录 T1 事件");
                // 模拟 T1 批次已持久化、T2 尚未持久化时进程退出
                long persistedResume = t1Event.getResumeFromScn() != null
                    ? t1Event.getResumeFromScn()
                    : t1Event.getBinlogPosition();
                Map<String, Long> persistedHighWatermarks = t1Event.getMaxProcessedScnByTable() == null
                    ? new LinkedHashMap<>()
                    : new LinkedHashMap<>(t1Event.getMaxProcessedScnByTable());
                stopCollector(collector, thread, error);

                RecordingHandler secondRun = new RecordingHandler();
                DmLogMinerCollector restarted = newCollector(t1 + "|" + t2, persistedResume, secondRun);
                restarted.setMaxProcessedScnByTable(persistedHighWatermarks);
                AtomicReference<Throwable> restartError = new AtomicReference<>();
                Thread restartThread = startCollector(restarted, restartError);
                try {
                    await(
                        () -> secondRun.count(t2) >= 1,
                        90_000,
                        "重启后同一事务中尚未落库的 T2 丢失"
                    );
                    // 至少一次语义：T1 可能被重复下发，但绝不能丢
                    assertTrue(
                        secondRun.count(t1) >= 1,
                        "重启后 T1 未被重新覆盖，说明低水位没有回退"
                    );
                } finally {
                    stopCollector(restarted, restartThread, restartError);
                }
            } finally {
                stopCollector(collector, thread, error);
            }
        } finally {
            reset(t1, t2);
        }
    }

    @Test
    @Order(4)
    public void largeTransactionShouldBeMinedCompletely() throws Exception {
        assumeTrue(supportsLogMiner(), "本地达梦未开启归档/逻辑日志或账号权限不足，跳过测试");
        assumeTrue(supportsTransactionView(), "缺少 V$TRX 查询权限，跳过测试");

        String table = "CDC_SCEN_BIG";
        try {
            reset(table);
            archiveSwitch();
            long startScn = currentLsn();

            RecordingHandler handler = new RecordingHandler();
            DmLogMinerCollector collector = newCollector(table, startScn, handler);
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread thread = startCollector(collector, error);
            try {
                long insertStart = System.currentTimeMillis();
                try (Connection tx = dmConnection()) {
                    tx.setAutoCommit(false);
                    try (PreparedStatement ps = tx.prepareStatement(
                        "INSERT INTO " + qualified(table) + " (ID, V) VALUES (?, ?)"
                    )) {
                        for (int i = 1; i <= LARGE_ROWS; i++) {
                            ps.setInt(1, i);
                            ps.setString(2, "row-" + i);
                            ps.addBatch();
                            if (i % 1000 == 0) {
                                ps.executeBatch();
                            }
                        }
                        ps.executeBatch();
                    }
                    tx.commit();
                }
                System.out.printf(
                    "LARGE_TXN_INSERT rows=%d insertMs=%d%n",
                    LARGE_ROWS,
                    System.currentTimeMillis() - insertStart
                );

                await(
                    () -> handler.count(table) >= LARGE_ROWS,
                    240_000,
                    () -> "大事务未在超时内完整采集，expected=" + LARGE_ROWS +
                        ", actual=" + handler.count(table) +
                        ", distinct=" + handler.distinctIds(table)
                );
                assertEquals(LARGE_ROWS, handler.count(table), "大事务事件数不完整");
                assertEquals(LARGE_ROWS, handler.distinctIds(table), "大事务事件存在缺失或重复的事务");
            } finally {
                stopCollector(collector, thread, error);
            }
        } finally {
            reset(table);
        }
    }

    @Test
    @Order(3)
    public void missingCheckpointArchiveShouldFailFast() throws Exception {
        assumeTrue(supportsLogMiner(), "本地达梦未开启归档/逻辑日志或账号权限不足，跳过测试");

        String table = "CDC_SCEN_MISS";
        try {
            reset(table);
            archiveSwitch();
            long earliest = earliestArchiveFirstChange();
            assertTrue(earliest > 1, "无法读取最早归档 SCN");
            long invalidScn = Math.max(1, earliest - 5000);

            RecordingHandler handler = new RecordingHandler();
            DmLogMinerCollector collector = newCollector(table, invalidScn, handler);
            collector.setResumeFromScn(invalidScn);
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread thread = startCollector(collector, error);
            try {
                await(() -> error.get() != null, 15_000, "位点失效时采集器没有快速失败");
                assertTrue(
                    error.get() instanceof CdcMiningException,
                    "位点失效应以 CdcMiningException 失败，实际: " + error.get()
                );
                String message = error.get().getMessage();
                assertTrue(
                    message != null && message.contains(String.valueOf(earliest)),
                    "错误信息应包含最早可用归档 SCN：" + message
                );
            } finally {
                stopCollector(collector, thread, error);
            }
        } finally {
            reset(table);
        }
    }

    private DmLogMinerCollector newCollector(
        String tableNamePattern,
        long resumeFromScn,
        BinlogEventHandler handler
    ) {
        DmLogMinerCollector collector = new DmLogMinerCollector(
            datasource(),
            SCHEMA,
            tableNamePattern,
            null,
            POLL_INTERVAL_MS,
            true,
            ARCHIVE_SWITCH_INTERVAL_MS,
            true,
            handler
        );
        collector.setResumeFromScn(resumeFromScn);
        return collector;
    }

    private static final class RecordingHandler implements BinlogEventHandler {

        private final List<BinlogEvent> events = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void handleEvent(BinlogEvent event) {
            events.add(event);
        }

        @Override
        public void handleError(BinlogEvent event, Exception exception) {
            // 测试仅关注是否丢数据，挖掘错误由采集器日志体现
        }

        private long count(String table) {
            synchronized (events) {
                return events.stream().filter(e -> table.equalsIgnoreCase(e.getTable())).count();
            }
        }

        private BinlogEvent first(String table) {
            synchronized (events) {
                return events
                    .stream()
                    .filter(e -> table.equalsIgnoreCase(e.getTable()))
                    .findFirst()
                    .orElse(null);
            }
        }

        private boolean containsValue(String table, String value) {
            synchronized (events) {
                return events
                    .stream()
                    .filter(e -> table.equalsIgnoreCase(e.getTable()))
                    .filter(e -> e.getAfterData() != null)
                    .anyMatch(e -> e.getAfterData().values().stream().anyMatch(v -> value.equals(String.valueOf(v))));
            }
        }

        private long distinctIds(String table) {
            synchronized (events) {
                return events
                    .stream()
                    .filter(e -> table.equalsIgnoreCase(e.getTable()))
                    .filter(e -> e.getAfterData() != null)
                    .map(e -> e.getAfterData().get("ID"))
                    .filter(java.util.Objects::nonNull)
                    .map(String::valueOf)
                    .distinct()
                    .count();
            }
        }

        private List<BinlogEvent> snapshot() {
            synchronized (events) {
                return new ArrayList<>(events);
            }
        }
    }

    private Thread startCollector(DmLogMinerCollector collector, AtomicReference<Throwable> error) {
        Thread thread = new Thread(() -> {
            try {
                collector.start();
            } catch (Throwable e) {
                error.set(e);
            }
        }, "dm-cdc-scenario-collector");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private void stopCollector(
        DmLogMinerCollector collector,
        Thread thread,
        AtomicReference<Throwable> error
    ) throws InterruptedException {
        collector.stop();
        thread.join(15_000);
        if (thread.isAlive()) {
            thread.interrupt();
            thread.join(5_000);
        }
        Throwable throwable = error.get();
        if (
            throwable != null &&
            !(throwable instanceof CdcMiningException) &&
            !isCancellation(throwable)
        ) {
            throw new AssertionError("采集器异常结束: " + throwable.getMessage(), throwable);
        }
    }

    private boolean supportsLogMiner() {
        try (Connection conn = dmConnection()) {
            String archMode;
            try (
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT ARCH_MODE FROM V$DATABASE")
            ) {
                if (!rs.next()) {
                    return false;
                }
                archMode = rs.getString(1);
            }
            if (!("Y".equalsIgnoreCase(archMode) || "1".equals(archMode))) {
                return false;
            }
            if (paraInt(conn, "RLOG_APPEND_LOGIC") < 2) {
                return false;
            }
            if (paraInt(conn, "RLOG_IGNORE_TABLE_SET") != 1) {
                return false;
            }
            if (paraInt(conn, "LOGMNR_DELAY_ANALYZE") == 1) {
                return false;
            }
            try (Statement st = conn.createStatement()) {
                st.execute("ALTER SYSTEM ARCHIVE LOG CURRENT");
            }
            try (
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                    "SELECT MIN(FIRST_CHANGE#) FROM V$ARCHIVED_LOG WHERE NAME IS NOT NULL"
                )
            ) {
                return rs.next() && rs.getLong(1) > 0;
            }
        } catch (Exception e) {
            return false;
        }
    }

    private boolean supportsTransactionView() {
        try (Connection conn = dmConnection(); Statement st = conn.createStatement()) {
            st.executeQuery("SELECT MIN(START_LSN) FROM V$TRX WHERE START_LSN > 0").close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private int paraInt(Connection conn, String name) throws Exception {
        try (
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT PARA_VALUE FROM V$DM_INI WHERE PARA_NAME = '" + name.replace("'", "''") + "'"
            )
        ) {
            if (!rs.next()) {
                return -1;
            }
            String value = rs.getString(1);
            if (value == null) {
                return -1;
            }
            String trimmed = value.trim();
            int space = trimmed.indexOf(' ');
            if (space > 0) {
                trimmed = trimmed.substring(0, space);
            }
            return Integer.parseInt(trimmed);
        }
    }

    private void reset(String... tables) throws Exception {
        try (Connection conn = dmConnection(); Statement st = conn.createStatement()) {
            for (String table : tables) {
                try {
                    st.execute("DROP TABLE " + qualified(table));
                } catch (Exception ignored) {
                }
            }
            for (String table : tables) {
                st.execute(
                    "CREATE TABLE " + qualified(table) + " (ID INT PRIMARY KEY, V VARCHAR(200))"
                );
            }
        }
    }

    private void archiveSwitch() throws Exception {
        execute("ALTER SYSTEM ARCHIVE LOG CURRENT");
    }

    private long currentLsn() throws Exception {
        try (
            Connection conn = dmConnection();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("SELECT CUR_LSN FROM V$RLOG")
        ) {
            assertTrue(rs.next(), "无法读取 V$RLOG.CUR_LSN");
            return rs.getLong(1);
        }
    }

    private long earliestArchiveFirstChange() throws Exception {
        try (
            Connection conn = dmConnection();
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT MIN(FIRST_CHANGE#) FROM V$ARCHIVED_LOG WHERE NAME IS NOT NULL"
            )
        ) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection conn = dmConnection(); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private Connection dmConnection() throws Exception {
        return DBUtils.getConnection(datasource());
    }

    private DatasourceInfo datasource() {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("dm");
        datasource.setUrl(DM_URL);
        datasource.setUsername(DM_USER);
        datasource.setPassword(DM_PASSWORD);
        datasource.setDbschema(SCHEMA);
        return datasource;
    }

    private String qualified(String table) {
        return SCHEMA + "." + table;
    }

    private void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (Exception ignored) {
        }
    }

    private void await(BooleanSupplier condition, long timeoutMillis, String message) throws InterruptedException {
        await(condition, timeoutMillis, () -> message);
    }

    private void await(BooleanSupplier condition, long timeoutMillis, java.util.function.Supplier<String> message)
        throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(200);
        }
        assertTrue(false, message.get());
    }

    private static boolean isCancellation(Throwable throwable) {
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
