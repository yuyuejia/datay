package com.data.job.component.cdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * 使用真实 Oracle LogMiner 验证小窗口上限下的分批采集与长事务回放。
 *
 * <p>把单窗口 SCN 上限压到 100，使准备阶段产生的 500+ SCN 积压必须跨多个批次完成，
 * 然后验证：</p>
 * <ul>
 *   <li>分批窗口之间保留重叠且不会漏掉任何已提交事务；</li>
 *   <li>真正的分批被执行（事件携带多个不同的窗口起点）；</li>
 *   <li>事务进行期间产生其他提交，长事务提交后仍能完整回放（长事务窗口不拆分）。</li>
 * </ul>
 *
 * <p>本地 Oracle 未开启归档/补充日志或权限不足时自动跳过。</p>
 */
class OracleLogMinerWindowBatchIntegrationTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");
    private static final String TABLE = "CDC_WINDOW_BATCH_SRC";

    private static final long MAX_WINDOW_SCN_SPAN = 100L;
    private static final long REQUIRED_BACKLOG_SCN = 500L;

    @Test
    void cappedWindowsAndLongTransactionReplayShouldNotLoseEvents() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");

        dropTable();
        createTable();

        EventRecorder handler = new EventRecorder();
        OracleLogMinerCollector collector = new OracleLogMinerCollector(
            datasource(),
            SCHEMA,
            TABLE,
            null,
            200L,
            handler
        );
        collector.setMaxWindowScnSpan(MAX_WINDOW_SCN_SPAN);
        long prepareScn = collector.prepare();
        collector.setStartScn(prepareScn);

        Set<Long> expectedIds = ConcurrentHashMap.newKeySet();
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "oracle-window-batch-validate");
            thread.setDaemon(true);
            return thread;
        });
        AtomicReference<Throwable> collectorError = new AtomicReference<>();
        Future<?> collectorFuture = null;

        try {
            // 1. 准备阶段制造超过窗口上限的 SCN 积压：每行单独提交，确保产生大量事务。
            long scnBeforeBacklog = currentScn();
            int nextId = 1;
            long backlogScn;
            do {
                for (int i = 0; i < 50; i++) {
                    insertAutoCommit(nextId, "backlog-" + nextId);
                    expectedIds.add((long) nextId);
                    nextId++;
                }
                backlogScn = currentScn();
            } while (backlogScn - scnBeforeBacklog < REQUIRED_BACKLOG_SCN && nextId < 1000);
            assertTrue(
                backlogScn - scnBeforeBacklog >= REQUIRED_BACKLOG_SCN,
                "未能制造足够的 SCN 积压：" + (backlogScn - scnBeforeBacklog)
            );

            collectorFuture = executor.submit(() -> {
                try {
                    collector.start();
                } catch (Throwable e) {
                    collectorError.set(e);
                }
            });

            await(() -> !handler.seenIds().isEmpty(), 60_000L, "等待 Oracle LogMiner 开始挖掘积压数据超时");

            // 2. 采集启动后继续写入，验证追平后的正常增量。
            for (int i = 0; i < 5; i++) {
                insertAutoCommit(nextId, "live-" + nextId);
                expectedIds.add((long) nextId);
                nextId++;
            }
            await(
                () -> handler.seenIds().containsAll(expectedIds),
                120_000L,
                "分批窗口未完整采集积压/增量数据，缺少 ID：" + missingIds(handler, expectedIds)
            );
            assertTrue(
                handler.windowStarts().size() >= 2,
                "SCN 积压超过窗口上限后应出现多个分批窗口，实际窗口起点：" + handler.windowStarts()
            );
            assertEquals(0, handler.duplicateEvents(), "分批窗口重叠不应重复下发同一变更");
            assertNull(handler.firstError(), "采集处理期间出现异常：" + handler.firstError());
            assertNull(collectorError.get(), "采集线程异常退出：" + collectorError.get());

            // 3. 长事务：事务未提交期间产生大量其他提交，使其 START_SCN 与最终提交点之间
            //    远超单窗口上限；长事务回放不能被分批拆开，否则早期 DML 会丢失。
            long scnBeforeLongTransaction;
            Set<Long> longTransactionIds = ConcurrentHashMap.newKeySet();
            try (Connection longTxn = open()) {
                longTxn.setAutoCommit(false);
                try (PreparedStatement ps = longTxn.prepareStatement(
                    "INSERT INTO " + qualifiedTable() + " (ID, NAME) VALUES (?, ?)"
                )) {
                    for (int i = 0; i < 10; i++) {
                        long id = nextId++;
                        ps.setLong(1, id);
                        ps.setString(2, "long-txn-" + id);
                        ps.addBatch();
                        expectedIds.add(id);
                        longTransactionIds.add(id);
                    }
                    ps.executeBatch();
                }
                scnBeforeLongTransaction = currentScn();

                long otherScn;
                do {
                    for (int i = 0; i < 50; i++) {
                        long id = nextId++;
                        insertAutoCommit(id, "during-long-txn-" + id);
                        expectedIds.add(id);
                    }
                    otherScn = currentScn();
                } while (otherScn - scnBeforeLongTransaction < MAX_WINDOW_SCN_SPAN * 3 && nextId < 1500);
                assertTrue(
                    otherScn - scnBeforeLongTransaction >= MAX_WINDOW_SCN_SPAN * 3,
                    "未能制造足够的长事务回放跨度：" + (otherScn - scnBeforeLongTransaction)
                );

                Set<Long> visibleBeforeCommit = ConcurrentHashMap.newKeySet();
                visibleBeforeCommit.addAll(expectedIds);
                visibleBeforeCommit.removeAll(longTransactionIds);
                await(
                    () -> handler.seenIds().containsAll(visibleBeforeCommit),
                    120_000L,
                    "长事务未提交期间的其他提交未及时同步"
                );
                Thread.sleep(1000L);
                longTxn.commit();
            }

            await(
                () -> handler.seenIds().containsAll(expectedIds),
                180_000L,
                "长事务提交后回放未完整到达，缺少 ID：" + missingIds(handler, expectedIds)
            );
            assertEquals(0, handler.duplicateEvents(), "长事务回放不应重复下发");
            assertNull(handler.firstError(), "长事务回放期间出现异常：" + handler.firstError());
            assertNull(collectorError.get(), "采集线程异常退出：" + collectorError.get());
        } finally {
            collector.stop();
            if (collectorFuture != null) {
                collectorFuture.get(20, TimeUnit.SECONDS);
            }
            executor.shutdownNow();
            dropTable();
        }

        assertNull(collectorError.get(), "采集线程异常退出：" + collectorError.get());
    }

    private String missingIds(EventRecorder handler, Set<Long> expectedIds) {
        Set<Long> missing = ConcurrentHashMap.newKeySet();
        missing.addAll(expectedIds);
        missing.removeAll(handler.seenIds());
        return missing.toString();
    }

    private DatasourceInfo datasource() {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("oracle");
        datasource.setUrl(ORACLE_URL);
        datasource.setUsername(ORACLE_USER);
        datasource.setPassword(ORACLE_PASSWORD);
        datasource.setDbschema(SCHEMA);
        return datasource;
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
            if (!"ARCHIVELOG".equalsIgnoreCase(logMode) || suppMin == null || "NO".equalsIgnoreCase(suppMin)) {
                return false;
            }
            try (Statement st = conn.createStatement()) {
                st.executeQuery("SELECT MIN(START_SCN) FROM V$TRANSACTION").close();
                st.executeQuery("SELECT COUNT(*) FROM V$LOGMNR_CONTENTS WHERE 1 = 0").close();
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void createTable() throws SQLException {
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE " + qualifiedTable() + " (ID NUMBER(18) PRIMARY KEY, NAME VARCHAR2(100))");
        }
    }

    private void dropTable() {
        try (Connection conn = open(); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE " + qualifiedTable() + " PURGE");
        } catch (Exception ignored) {
        }
    }

    private void insertAutoCommit(long id, String name) throws SQLException {
        try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(
            "INSERT INTO " + qualifiedTable() + " (ID, NAME) VALUES (?, ?)"
        )) {
            ps.setLong(1, id);
            ps.setString(2, name);
            ps.executeUpdate();
        }
    }

    private long currentScn() throws SQLException {
        try (Connection conn = open(); Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(
            "SELECT CURRENT_SCN FROM V$DATABASE"
        )) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private Connection open() throws SQLException {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
    }

    private String qualifiedTable() {
        return SCHEMA + "." + TABLE;
    }

    private void await(BooleanSupplier condition, long timeoutMillis, String message) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(200L);
        }
        assertTrue(false, message);
    }

    /** 记录 INSERT 事件 ID、窗口起点和异常，便于验证分批与长事务回放。 */
    private static final class EventRecorder implements BinlogEventHandler {

        private final Set<Long> seenIds = ConcurrentHashMap.newKeySet();
        private final Set<Long> windowStarts = ConcurrentHashMap.newKeySet();
        private final AtomicInteger duplicateEvents = new AtomicInteger();
        private final AtomicReference<Exception> firstError = new AtomicReference<>();

        @Override
        public void handleEvent(BinlogEvent event) {
            if (event.getEventType() != BinlogEvent.EventType.INSERT || event.getAfterData() == null) {
                return;
            }
            Object idValue = event.getAfterData().get("ID");
            if (idValue == null) {
                return;
            }
            long id = Long.parseLong(String.valueOf(idValue));
            if (!seenIds.add(id)) {
                duplicateEvents.incrementAndGet();
            }
            if (event.getResumeFromScn() != null) {
                windowStarts.add(event.getResumeFromScn());
            }
        }

        @Override
        public void handleError(BinlogEvent event, Exception exception) {
            firstError.compareAndSet(null, exception);
        }

        private Set<Long> seenIds() {
            return Set.copyOf(seenIds);
        }

        private Set<Long> windowStarts() {
            return Set.copyOf(windowStarts);
        }

        private int duplicateEvents() {
            return duplicateEvents.get();
        }

        private Exception firstError() {
            return firstError.get();
        }
    }
}
