package com.data.job.component.cdc;

/**
 * Oracle LogMiner 不可恢复的挖掘错误。
 *
 * <p>例如位点对应的归档日志已被清理（ORA-01291），或大事务导致 LogMiner 内存不足
 * （ORA-01341）。这类错误重试不会恢复，必须让任务失败并给出明确提示，避免任务
 * 表面上一直在运行、实际却不再推进位点。</p>
 */
public class CdcMiningException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public CdcMiningException(String message) {
        super(message);
    }

    public CdcMiningException(String message, Throwable cause) {
        super(message, cause);
    }
}
