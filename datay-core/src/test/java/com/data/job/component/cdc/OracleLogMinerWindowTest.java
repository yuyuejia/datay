package com.data.job.component.cdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.DatasourceInfo;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/**
 * Oracle LogMiner 窗口分批、重连计数和失败上下文日志的单元测试。
 */
class OracleLogMinerWindowTest {

    @Test
    void windowIsCappedAtConfiguredScnSpan() {
        assertEquals(1099L, OracleLogMinerCollector.resolveWindowEnd(1000L, 5000L, 100L, false));
        assertEquals(1099L, OracleLogMinerCollector.resolveWindowEnd(1000L, 1099L, 100L, false));
        assertEquals(1099L, OracleLogMinerCollector.resolveWindowEnd(1000L, 1100L, 100L, false));
    }

    @Test
    void windowIsNotCappedWhenWithinLimitOrLimitDisabled() {
        assertEquals(1050L, OracleLogMinerCollector.resolveWindowEnd(1000L, 1050L, 100L, false));
        assertEquals(5000L, OracleLogMinerCollector.resolveWindowEnd(1000L, 5000L, 0L, false));
        assertEquals(900L, OracleLogMinerCollector.resolveWindowEnd(1000L, 900L, 100L, false));
    }

    @Test
    void longTransactionReplayIsNeverCapped() {
        assertEquals(5000L, OracleLogMinerCollector.resolveWindowEnd(1000L, 5000L, 100L, true));
    }

    @Test
    void nextWindowStartKeepsHalfOfTheWindowAsOverlap() {
        assertEquals(1501L, OracleLogMinerCollector.nextWindowStartAfterCappedWindow(1600L, 0L, 200L));
        assertEquals(1550L, OracleLogMinerCollector.nextWindowStartAfterCappedWindow(1600L, 1550L, 200L));
    }

    @Test
    void cappedWindowsMakeProgressWithOverlap() {
        long windowStart = 1000L;
        long currentScn = 5000L;
        long maxSpan = 100L;

        long firstEnd = OracleLogMinerCollector.resolveWindowEnd(windowStart, currentScn, maxSpan, false);
        long nextStart = OracleLogMinerCollector.nextWindowStartAfterCappedWindow(firstEnd, 0L, maxSpan);
        long secondEnd = OracleLogMinerCollector.resolveWindowEnd(nextStart, currentScn, maxSpan, false);

        assertEquals(1099L, firstEnd);
        assertEquals(1050L, nextStart);
        assertEquals(1149L, secondEnd);
        assertTrue(secondEnd > firstEnd, "下一批窗口必须向前推进");
    }

    @Test
    void retryCountOnlyResetsAfterSuccessfulProgress() {
        assertEquals(1, OracleLogMinerCollector.nextFailedAttempts(0, false));
        assertEquals(2, OracleLogMinerCollector.nextFailedAttempts(1, false));
        assertEquals(4, OracleLogMinerCollector.nextFailedAttempts(3, false));
        assertEquals(5, OracleLogMinerCollector.nextFailedAttempts(4, false));
        assertEquals(1, OracleLogMinerCollector.nextFailedAttempts(4, true));
    }

    @Test
    void maxWindowSpanCanBeDisabledAndSmallValuesAreBounded() {
        OracleLogMinerCollector collector = new OracleLogMinerCollector(
            new DatasourceInfo(),
            "DATAY",
            null,
            null,
            1000L,
            new NoopHandler()
        );

        collector.setMaxWindowScnSpan(0L);
        assertEquals(0L, collector.getMaxWindowScnSpan());

        collector.setMaxWindowScnSpan(1L);
        assertEquals(2L, collector.getMaxWindowScnSpan());
    }

    @Test
    void tableContextPreservesSqlStateErrorCodeAndCause() {
        SQLException original = new SQLException("IO Error: Socket read timed out", "08006", 17002);

        SQLException contextual = OracleLogMinerCollector.withTableContext(
            original,
            "DB_ODS",
            "XF_EBSS_STAFF_INFO",
            100L,
            200L
        );

        assertTrue(contextual.getMessage().contains("DB_ODS.XF_EBSS_STAFF_INFO"), contextual.getMessage());
        assertTrue(contextual.getMessage().contains("[100, 200]"), contextual.getMessage());
        assertTrue(contextual.getMessage().contains("Socket read timed out"), contextual.getMessage());
        assertEquals("08006", contextual.getSQLState());
        assertEquals(17002, contextual.getErrorCode());
        assertSame(original, contextual.getCause());
        assertTrue(CdcConnectionErrors.isConnectionFailure(contextual));
    }

    @Test
    void errorClassificationStillWorksAfterContextWrapping() {
        SQLException missingLog = new SQLException("ORA-01291: missing logfile", "99999", 1291);

        SQLException contextual = OracleLogMinerCollector.withWindowContext(missingLog, 100L, 200L);

        assertTrue(contextual.getMessage().contains("[100, 200]"), contextual.getMessage());
        assertTrue(OracleLogMinerCollector.isMissingLogError(contextual));
        assertTrue(OracleLogMinerCollector.isFatalMiningError(contextual));
    }

    /** 测试用事件处理器。 */
    private static final class NoopHandler implements BinlogEventHandler {

        @Override
        public void handleEvent(BinlogEvent event) {}

        @Override
        public void handleError(BinlogEvent event, Exception exception) {}
    }
}
