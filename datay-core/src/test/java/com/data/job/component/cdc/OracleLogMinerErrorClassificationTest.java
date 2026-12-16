package com.data.job.component.cdc;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LogMiner 错误识别单元测试。
 *
 * <p>Oracle 在 PDB 内由 {@code START_LOGMNR} 自动注册日志时，若归档日志存在多个副本，
 * 会先抛 {@code ORA-00604}（递归 SQL 级别 1），真正的 {@code ORA-01289} 只出现在
 * 异常文本或 {@code getNextException()} 链中，最后才是 {@code ORA-06512} 的 PL/SQL 栈。
 * 这里固定住这几种真实的异常形态，避免回归后任务变成每秒刷错误日志。</p>
 */
public class OracleLogMinerErrorClassificationTest {

    @Test
    public void duplicateLogFileIsRecognizedWhenWrappedByOra00604() {
        SQLException wrapped = new SQLException(
            "ORA-00604: 递归 SQL 级别 1 出现错误。请检查后续错误。\n" +
                "ORA-01289: 无法添加重复的日志文件 /tmp/arch2/1_6516.dbf\n" +
                "ORA-06512: 在 \"SYS.DBMS_LOGMNR\", line 78\n" +
                "ORA-06512: 在 line 1",
            "99999",
            604
        );
        assertTrue(OracleLogMinerCollector.isDuplicateLogFile(wrapped));
    }

    @Test
    public void duplicateLogFileIsRecognizedByErrorCode() {
        assertTrue(OracleLogMinerCollector.isDuplicateLogFile(new SQLException("duplicate", "99999", 1289)));
    }

    @Test
    public void duplicateLogFileIsRecognizedFromNextExceptionChain() {
        SQLException general = new SQLException("ORA-00604: 递归 SQL 级别 1 出现错误。", "99999", 604);
        general.setNextException(new SQLException("ORA-01289: 无法添加重复的日志文件", "99999", 604));
        assertTrue(OracleLogMinerCollector.isDuplicateLogFile(general));
    }

    @Test
    public void duplicateLogFileIsRecognizedFromCauseChain() {
        SQLException wrapped = new SQLException(
            "ORA-00604: 递归 SQL 级别 1 出现错误。\nORA-06512: 在 \"SYS.DBMS_LOGMNR\", line 68",
            "99999",
            604
        );
        wrapped.setNextException(new SQLException("ORA-01289: 无法添加重复的日志文件", "99999", 1289));
        assertTrue(OracleLogMinerCollector.isDuplicateLogFile(new RuntimeException("start logminer failed", wrapped)));
    }

    @Test
    public void otherMiningErrorsAreNotTreatedAsDuplicate() {
        SQLException missing = new SQLException("ORA-01291: 缺少日志文件", "99999", 1291);
        assertFalse(OracleLogMinerCollector.isDuplicateLogFile(missing));
        assertFalse(OracleLogMinerCollector.isDuplicateLogFile(new RuntimeException("boom")));
    }

    @Test
    public void missingLogFileIsRecognizedWhenWrapped() {
        SQLException wrapped = new SQLException(
            "ORA-00604: 递归 SQL 级别 1 出现错误。\n" +
                "ORA-01291: 缺少日志文件\n" +
                "ORA-06512: 在 \"SYS.DBMS_LOGMNR\", line 68",
            "99999",
            604
        );
        assertTrue(OracleLogMinerCollector.isMissingLogError(wrapped));
        assertTrue(OracleLogMinerCollector.isMissingLogError(new RuntimeException(wrapped)));
        assertTrue(OracleLogMinerCollector.isFatalMiningError(new RuntimeException(wrapped)));
    }

    @Test
    public void outOfMemoryAndSystemErrorsAreFatal() {
        assertTrue(OracleLogMinerCollector.isFatalMiningError(
            new SQLException("ORA-01341: LogMiner out-of-memory", "99999", 1341)));
        assertTrue(OracleLogMinerCollector.isFatalMiningError(
            new SQLException("ORA-01280: LogMiner system error", "99999", 1280)));
        assertFalse(OracleLogMinerCollector.isFatalMiningError(
            new SQLException("ORA-00942: 表或视图不存在", "99999", 942)));
    }
}
