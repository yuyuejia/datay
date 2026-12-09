package com.data.job.component.cdc;

import java.util.Map;

/**
 * Binlog事件处理器接口
 * 用于处理从MySQL Binlog中解析出的事件
 */
public interface BinlogEventHandler {
    /**
     * 处理Binlog事件
     * @param event Binlog事件
     */
    void handleEvent(BinlogEvent event);

    /**
     * 处理异常
     * @param event 发生异常的事件
     * @param exception 异常信息
     */
    void handleError(BinlogEvent event, Exception exception);

    /**
     * 强制刷新缓冲区（用于事务提交、程序退出或异常情况）。
     * <p>默认无缓冲实现，具体处理器可覆盖。
     */
    default void flush() {}

    /**
     * 推进并持久化采集位点。
     *
     * <p>SQL Server 等以「变更窗口」为单位采集的实现，需要在一个窗口内所有表都处理完成后
     * 才推进位点，避免同一事务修改多张表时某张表尚未发出但位点已前移导致丢数据。
     * 默认实现为空，具体处理器可覆盖。
     *
     * @param position 位点值（如 SQL Server 的十六进制 LSN）
     */
    default void checkpoint(String position) {}

    /**
     * 同时持久化 binlog 文件名和位点。
     *
     * <p>MySQL 的位点只有在事务提交（XID）或 DDL 之后才是安全恢复点；事务中间的
     * 位点会缺少 TABLE_MAP，重启后无法继续解析行事件。</p>
     *
     * @param binlogFile binlog 文件名
     * @param position   binlog 位点
     */
    default void checkpoint(String binlogFile, String position) {
        checkpoint(position);
    }

    /**
     * 以「低水位 + 每表高水位」的形式持久化 Oracle LogMiner 检查点。
     *
     * <p>低水位用于存在长事务时回退挖掘起点，高水位用于恢复时跳过已经处理过的事务，
     * 避免长事务提交后其更早的 DML 记录被 STARTSCN 过滤掉。</p>
     *
     * @param resumeFromScn 安全恢复位点（SCN 包含）
     * @param maxProcessedScnByTable 每个源表已经处理到的最大提交 SCN
     */
    default void checkpoint(long resumeFromScn, Map<String, Long> maxProcessedScnByTable) {}
}
