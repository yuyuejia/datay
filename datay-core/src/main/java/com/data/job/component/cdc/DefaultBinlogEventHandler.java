package com.data.job.component.cdc;

import com.alibaba.fastjson2.JSONArray;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.TableMeta;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;

/**
 * 默认的Binlog事件处理器
 * 将Binlog事件转换为FlowFile并发送到下游组件
 * 支持事件合并机制：当相邻的两个事件操作的表和操作类型相同时，合并afterData到一个flowfile
 */
public class DefaultBinlogEventHandler implements BinlogEventHandler {

    private static final Logger log = LoggerFactory.getLogger(DefaultBinlogEventHandler.class);

    private final FlowComponent component;
    private final BlockingQueue<BinlogEvent> queue;
    /** 是否在输出数据行中追加事件类型和时间戳。 */
    private final boolean includeEventMeta;

    // 事件合并缓冲区
    private List<BinlogEvent> eventBuffer = new ArrayList<>();
    private static final int MAX_MERGE_RECORDS = 10000; // 最大合并记录数

    // 当前缓冲区的表信息和操作类型
    private String currentDatabase;
    private String currentTable;
    private BinlogEvent.EventType currentEventType;

    // 最近一次处理的事件表信息，用于发送位点 checkpoint 时携带合法的表元数据
    private String lastDatabase;
    private String lastTable;
    private TableMeta lastTableMeta;

    public DefaultBinlogEventHandler(FlowComponent component, BlockingQueue<BinlogEvent> queue) {
        this(component, queue, false);
    }

    public DefaultBinlogEventHandler(FlowComponent component, BlockingQueue<BinlogEvent> queue, boolean includeEventMeta) {
        this.component = component;
        this.queue = queue;
        this.includeEventMeta = includeEventMeta;
    }

    @Override
    public synchronized void handleEvent(BinlogEvent event) {
        try {
            rememberTable(event);
            // 检查是否可以合并到当前缓冲区
            if (canMergeWithBuffer(event)) {
                // 合并到缓冲区
                eventBuffer.add(event);

                // 检查是否达到最大合并记录数
                if (eventBuffer.size() >= MAX_MERGE_RECORDS) {
                    flushBuffer();
                }
            } else {
                // 先刷新缓冲区中的事件
                if (!eventBuffer.isEmpty()) {
                    flushBuffer();
                }

                // 如果是可合并的事件类型，开始新的缓冲区
                if (isMergeableEventType(event.getEventType())) {
                    startNewBuffer(event);
                    eventBuffer.add(event);
                } else {
                    // 不可合并的事件类型，直接发送
                    FlowFile flowFile = convertToFlowFile(event);
                    component.writeRecords(flowFile);
//                    component.setStatus("binlogPosition", flowFile.getAttribute("_binlogPosition"));
//                    component.setStatus("binlogFile", flowFile.getAttribute("_binlogFile"));
//                    component.getContext().saveStatus();
                }
            }
        } catch (Exception e) {
            handleError(event, e);
        }
    }

    /**
     * 记录最近一次事件的表信息，供 checkpoint 使用。
     */
    private void rememberTable(BinlogEvent event) {
        if (event == null) {
            return;
        }
        lastDatabase = event.getDatabase();
        lastTable = event.getTable();
        lastTableMeta = event.getTableMeta();
    }

    /**
     * 检查事件是否可以合并到当前缓冲区
     */
    private boolean canMergeWithBuffer(BinlogEvent event) {
        // 检查事件类型是否可合并
        if (!isMergeableEventType(event.getEventType())) {
            return false;
        }

        // 检查表信息和操作类型是否匹配
        return (
            event.getDatabase().equals(currentDatabase) && event.getTable().equals(currentTable) && event.getEventType() == currentEventType
        );
    }

    /**
     * 检查事件类型是否可合并
     * INSERT和UPDATE事件可以合并，其他类型不可合并
     */
    private boolean isMergeableEventType(BinlogEvent.EventType eventType) {
        return (
            eventType == BinlogEvent.EventType.INSERT ||
            eventType == BinlogEvent.EventType.UPDATE ||
            eventType == BinlogEvent.EventType.DELETE
        );
    }

    /**
     * 开始新的事件缓冲区
     */
    private void startNewBuffer(BinlogEvent firstEvent) {
        currentDatabase = firstEvent.getDatabase();
        currentTable = firstEvent.getTable();
        currentEventType = firstEvent.getEventType();
        eventBuffer.clear();
    }

    /**
     * 刷新缓冲区，将合并的事件发送到下游
     */
    private void flushBuffer() {
        if (eventBuffer.isEmpty()) {
            return;
        }

        try {
            // 创建合并后的FlowFile
            FlowFile mergedFlowFile = createMergedFlowFile();
            // 发送到下游组件
            component.writeRecords(mergedFlowFile);
            log.debug(
                "成功发送合并事件，合并记录数: {}, 表: {}.{}, 操作类型: {}",
                eventBuffer.size(),
                currentDatabase,
                currentTable,
                currentEventType
            );
//            component.setStatus("binlogPosition", mergedFlowFile.getAttribute("_binlogPosition"));
//            component.setStatus("binlogFile", mergedFlowFile.getAttribute("_binlogFile"));
//            component.getContext().saveStatus();

            // 清空缓冲区
            eventBuffer.clear();
        } catch (Exception e) {
            log.error("发送合并事件失败: {}", e.getMessage(), e);
            // 这里可以添加重试逻辑或错误处理
        }
    }

    /**
     * 创建合并后的FlowFile
     */
    private FlowFile createMergedFlowFile() {
        if (eventBuffer.isEmpty()) {
            throw new IllegalStateException("事件缓冲区为空");
        }

        // 使用第一个事件作为基础信息
        BinlogEvent firstEvent = eventBuffer.get(0);
        FlowFile mergedFlowFile = new FlowFile();

        // 设置合并事件的基本信息
        mergedFlowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, firstEvent.getEventType().name());
        mergedFlowFile.setAttribute(
            FlowFile.ATTRIBUTE_TABLE_METADATA,
            includeEventMeta ? CdcEventMeta.appendColumns(firstEvent.getTableMeta()) : firstEvent.getTableMeta()
        );
        mergedFlowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, firstEvent.getDatabase());
        mergedFlowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, firstEvent.getTable());
        mergedFlowFile.setAttribute(FlowFile.ATTRIBUTE_ERROR_IGNORE, "true");
        mergedFlowFile.setAttribute(FlowFile.ATTRIBUTE_TIMESTAMP, firstEvent.getTimestamp());

        // 合并所有事件的数据：DELETE 取变更前镜像，INSERT/UPDATE 取变更后镜像
        JSONArray mergedData = new JSONArray();
        for (BinlogEvent event : eventBuffer) {
            if (event.getBinlogFileName() != null) {
                mergedFlowFile.setStatus(component.getId() + "." + "binlogFile", event.getBinlogFileName());
            }
            if (event.getBinlogPosition() != null) {
                mergedFlowFile.setStatus(component.getId() + "." + "binlogPosition", event.getBinlogPosition());
            }
            if (event.getResumeToken() != null) {
                mergedFlowFile.setStatus(component.getId() + "." + "resumeToken", event.getResumeToken());
            }
            if (event.getResumeFromScn() != null) {
                mergedFlowFile.setStatus(component.getId() + "." + "resumeFromScn", event.getResumeFromScn());
            }
            if (event.getMaxProcessedScnByTable() != null && !event.getMaxProcessedScnByTable().isEmpty()) {
                mergedFlowFile.setStatus(
                    component.getId() + "." + "maxProcessedScn",
                    new LinkedHashMap<>(event.getMaxProcessedScnByTable())
                );
            }

            if (firstEvent.getEventType() == BinlogEvent.EventType.DELETE) {
                if (event.getBeforeData() != null) {
                    if (includeEventMeta) {
                        CdcEventMeta.appendRecord(event.getBeforeData(), event.getEventType().name(), event.getTimestamp());
                    }
                    mergedData.add(event.getBeforeData());
                }
                continue;
            }
            if (event.getAfterData() != null) {
                // 如果是UPDATE操作，还需要处理beforeData
                if (firstEvent.getEventType() == BinlogEvent.EventType.UPDATE && event.getBeforeData() != null) {
                    event.getAfterData().put("__before", event.getBeforeData());
                }
                if (includeEventMeta) {
                    CdcEventMeta.appendRecord(event.getAfterData(), event.getEventType().name(), event.getTimestamp());
                }

                mergedData.add(event.getAfterData());
            }
        }
        mergedFlowFile.setJsonArray(mergedData);
        return mergedFlowFile;
    }

    /**
     * 将单个Binlog事件转换为FlowFile（用于不可合并的事件）
     */
    private FlowFile convertToFlowFile(BinlogEvent event) {
        FlowFile flowFile = new FlowFile();

        // 设置事件基本信息
        flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, event.getEventType().name());
        flowFile.setAttribute(
            FlowFile.ATTRIBUTE_TABLE_METADATA,
            includeEventMeta ? CdcEventMeta.appendColumns(event.getTableMeta()) : event.getTableMeta()
        );
        flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, event.getDatabase());
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, event.getTable());
        flowFile.setAttribute(FlowFile.ATTRIBUTE_ERROR_IGNORE, "true");
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TIMESTAMP, event.getTimestamp());
        flowFile.setAttribute("_xid", event.getXid());
        if (event.getBinlogFileName() != null) {
            flowFile.setStatus(component.getId() + "." + "binlogFile", event.getBinlogFileName());
        }
        if (event.getBinlogPosition() != null) {
            flowFile.setStatus(component.getId() + "." + "binlogPosition", event.getBinlogPosition());
        }
        if (event.getResumeToken() != null) {
            flowFile.setStatus(component.getId() + "." + "resumeToken", event.getResumeToken());
        }
        if (event.getResumeFromScn() != null) {
            flowFile.setStatus(component.getId() + "." + "resumeFromScn", event.getResumeFromScn());
        }
        if (event.getMaxProcessedScnByTable() != null && !event.getMaxProcessedScnByTable().isEmpty()) {
            flowFile.setStatus(
                component.getId() + "." + "maxProcessedScn",
                new LinkedHashMap<>(event.getMaxProcessedScnByTable())
            );
        }
//        flowFile.setAttribute("_binlogFile", event.getBinlogFileName());
//        flowFile.setAttribute("_binlogPosition", event.getBinlogPosition());


        // 根据事件类型设置数据
        switch (event.getEventType()) {
            case INSERT:
                appendEventMeta(event.getAfterData(), event);
                flowFile.setJsonArray(new JSONArray(event.getAfterData()));
                break;
            case UPDATE:
                if (event.getBeforeData() != null) {
                    event.getAfterData().put("__before", event.getBeforeData());
                }
                appendEventMeta(event.getAfterData(), event);
                flowFile.setJsonArray(new JSONArray(event.getAfterData()));
                break;
            case DELETE:
                appendEventMeta(event.getBeforeData(), event);
                flowFile.setJsonArray(new JSONArray(event.getBeforeData()));
                break;
            case QUERY:
                flowFile.setTextData(event.getQuery());
                flowFile.setAttribute(FlowFile.ATTRIBUTE_QUERY, event.getQuery());
                break;
            case XID:
                flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "QUERY");
                flowFile.setAttribute(FlowFile.ATTRIBUTE_QUERY, "COMMIT");
                flowFile.setTextData("COMMIT");
                break;
            default:
                flowFile.setTextData(event.getQuery());
        }

        return flowFile;
    }

    /**
     * 按配置在行数据中追加事件类型和时间戳。
     * <p>时间戳直接使用 Binlog 事件头中的时间，不使用本地当前时间。
     */
    private void appendEventMeta(Map<String, Object> record, BinlogEvent event) {
        if (includeEventMeta && record != null) {
            CdcEventMeta.appendRecord(record, event.getEventType().name(), event.getTimestamp());
        }
    }

    @Override
    public void handleError(BinlogEvent event, Exception exception) {
        log.error("处理Binlog事件失败: {}, 错误信息: {}", event, exception.getMessage(), exception);
        // 可以根据需要实现重试逻辑或错误处理策略
    }

    /**
     * 强制刷新缓冲区（用于程序退出或异常情况）
     */
    public synchronized void flush() {
        if (!eventBuffer.isEmpty()) {
            flushBuffer();
        }
    }

    /**
     * 发送位点 checkpoint。
     *
     * <p>先刷新事件缓冲区，再发送一个空数据 FlowFile。空数据保证下游 Sink 不会真正写库，
     * 但 FlowComponent 仍会把这个 FlowFile 上的状态持久化。携带最近一次事件的表元数据，
     * 便于中间处理组件识别数据行结构；若还没有处理过事件，则发送无数据 FlowFile。
     */
    @Override
    public synchronized void checkpoint(String position) {
        if (position == null || position.isEmpty()) {
            return;
        }
        flush();

        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute(FlowFile.ATTRIBUTE_ERROR_IGNORE, "true");
        if (lastTableMeta != null) {
            flowFile.setJsonArray(new JSONArray());
            flowFile.setAttribute(
                FlowFile.ATTRIBUTE_TABLE_METADATA,
                includeEventMeta ? CdcEventMeta.appendColumns(lastTableMeta) : lastTableMeta
            );
            flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, lastTable);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, lastDatabase);
        }
        flowFile.setStatus(component.getId() + "." + "binlogPosition", position);
        component.writeRecords(flowFile);
    }

    /**
     * 持久化 MySQL binlog 文件名 + 位点（只在事务提交 / DDL 后调用）。
     */
    @Override
    public synchronized void checkpoint(String binlogFile, String position) {
        if ((binlogFile == null || binlogFile.isEmpty()) && (position == null || position.isEmpty())) {
            return;
        }
        flush();

        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute(FlowFile.ATTRIBUTE_ERROR_IGNORE, "true");
        if (lastTableMeta != null) {
            flowFile.setJsonArray(new JSONArray());
            flowFile.setAttribute(
                FlowFile.ATTRIBUTE_TABLE_METADATA,
                includeEventMeta ? CdcEventMeta.appendColumns(lastTableMeta) : lastTableMeta
            );
            flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, lastTable);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, lastDatabase);
        }
        if (binlogFile != null && !binlogFile.isEmpty()) {
            flowFile.setStatus(component.getId() + "." + "binlogFile", binlogFile);
        }
        if (position != null && !position.isEmpty()) {
            flowFile.setStatus(component.getId() + "." + "binlogPosition", position);
        }
        component.writeRecords(flowFile);
    }

    /**
     * 持久化 Oracle LogMiner 的「低水位 + 每表高水位」检查点。
     *
     * <p>空窗口也需要推进低水位，否则任务长时间没有目标表变更时，恢复位点会一直停在
     * 很早的 SCN，重启后重复扫描大量日志。</p>
     */
    @Override
    public synchronized void checkpoint(long resumeFromScn, Map<String, Long> maxProcessedScnByTable) {
        flush();

        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute(FlowFile.ATTRIBUTE_ERROR_IGNORE, "true");
        if (lastTableMeta != null) {
            flowFile.setJsonArray(new JSONArray());
            flowFile.setAttribute(
                FlowFile.ATTRIBUTE_TABLE_METADATA,
                includeEventMeta ? CdcEventMeta.appendColumns(lastTableMeta) : lastTableMeta
            );
            flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, lastTable);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, lastDatabase);
        }

        Long maxProcessedScn = null;
        if (maxProcessedScnByTable != null) {
            for (Long scn : maxProcessedScnByTable.values()) {
                if (scn != null && (maxProcessedScn == null || scn > maxProcessedScn)) {
                    maxProcessedScn = scn;
                }
            }
        }
        // binlogPosition 保留「已处理到的最大提交 SCN」语义，便于监控和历史兼容；
        // resumeFromScn 是新增长事务保护位点，恢复时优先使用它。
        flowFile.setStatus(
            component.getId() + "." + "binlogPosition",
            maxProcessedScn != null ? maxProcessedScn : resumeFromScn
        );
        flowFile.setStatus(component.getId() + "." + "resumeFromScn", resumeFromScn);
        if (maxProcessedScnByTable != null && !maxProcessedScnByTable.isEmpty()) {
            flowFile.setStatus(
                component.getId() + "." + "maxProcessedScn",
                new LinkedHashMap<>(maxProcessedScnByTable)
            );
        }
        component.writeRecords(flowFile);
    }
}
