package com.data.job;

import com.data.status.StatusStorageStrategy;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;

public class ExecutionContext {

    private String jobCode;
    private String jobInstanceCode;

    private StatusStorageStrategy statusStorageStrategy;
    //先进先出堵塞队列
    private Map<String, LinkedBlockingQueue<Object>> connections = new ConcurrentHashMap<>();

    private Map<String, Object> status = new ConcurrentHashMap<>();

    /**
     * 任务运行期全局变量。
     * <p>由「全局变量」组件在运行时写入，供下游组件的动态参数（{@code ${变量名}}）读取。
     * 全局变量只存在于当前任务运行的内存中，不写入检查点状态，任务重启后需重新设置。</p>
     */
    private final Map<String, Object> globalVariables = new ConcurrentHashMap<>();

    /** 当前线程绑定的执行上下文，便于动态参数解析在未显式传入上下文时读取全局变量。 */
    private static final ThreadLocal<ExecutionContext> CURRENT = new ThreadLocal<>();

    // ===== 调试模式相关 =====
    /** 是否处于调试模式 */
    private boolean debugMode = false;
    /** 调试模式下每个源组件采样的最大行数 */
    private int debugRowLimit = 100;
    /** 调试运行的目标节点（为空表示整图运行） */
    private String debugTargetNodeId;
    /** 各组件输出的采样结果，key 为组件 id */
    private final Map<String, DebugResult> debugResults = new ConcurrentHashMap<>();

    public void put(String key, Object value) {
        this.status.put(key, value);
    }

    public Object get(String key) {
        return this.status.get(key);
    }

    public Map<String, LinkedBlockingQueue<Object>> getConnections() {
        return connections;
    }

    public Map<String, Object> getStatus() {
        return status;
    }

    public void setStatus(Map<String, Object> status) {
        this.status = status;
    }

    public Map<String, Object> getStatusMap() {
        return status;
    }

    public void setConnections(Map<String, LinkedBlockingQueue<Object>> connections) {
        this.connections = connections;
    }

    /**
     * 绑定当前线程使用的执行上下文。
     *
     * @param context 执行上下文
     */
    public static void bindCurrent(ExecutionContext context) {
        if (context == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(context);
        }
    }

    /**
     * 解除当前线程绑定的执行上下文。
     */
    public static void unbindCurrent() {
        CURRENT.remove();
    }

    /**
     * 获取当前线程绑定的执行上下文，未绑定时返回 {@code null}。
     */
    public static ExecutionContext getCurrent() {
        return CURRENT.get();
    }

    /**
     * 设置全局变量。
     *
     * @param name  变量名
     * @param value 变量值
     */
    public void putGlobalVariable(String name, Object value) {
        if (name == null || name.trim().isEmpty()) {
            return;
        }
        this.globalVariables.put(name, value);
    }

    /**
     * 读取全局变量，不存在时返回 {@code null}。
     */
    public Object getGlobalVariable(String name) {
        return name == null ? null : this.globalVariables.get(name);
    }

    /**
     * 判断全局变量是否存在。
     */
    public boolean containsGlobalVariable(String name) {
        return name != null && this.globalVariables.containsKey(name);
    }

    /**
     * 获取全部全局变量的只读视图。
     */
    public Map<String, Object> getGlobalVariables() {
        return globalVariables;
    }

    /**
     * 清空全局变量。
     */
    public void clearGlobalVariables() {
        this.globalVariables.clear();
    }

    public String getJobInstanceCode() {
        return jobInstanceCode;
    }

    public void setJobInstanceCode(String jobInstanceCode) {
        this.jobInstanceCode = jobInstanceCode;
    }

    public String getJobCode() {
        return jobCode;
    }

    public void setJobCode(String jobCode) {
        this.jobCode = jobCode;
    }

    /**
     * 位点状态合并落盘的默认最小间隔（毫秒）。
     *
     * <p>CDC 每个事务都会推进一次位点。若每次推进都同步写盘并 fsync，单条数据的处理成本会被
     * 文件落盘主导（实测一次完整检查点约 7～8ms，而目标库写入只要 1～2ms）。因此默认把
     * 200ms 内的多次位点推进合并成一次落盘：位点始终只前进不回退，延迟落盘只会让故障恢复时
     * 多回放一小段数据（at-least-once），不会丢数据。</p>
     *
     * <p>可用 {@code -Ddatay.status.save.interval.ms=0} 关闭合并，恢复逐次落盘。</p>
     */
    private static final String STATUS_SAVE_INTERVAL_PROPERTY = "datay.status.save.interval.ms";
    private static final long DEFAULT_STATUS_SAVE_INTERVAL_MS = 200L;

    /** 串行化“检查是否到了落盘时间 + 记录时间”的动作，避免并发线程同时通过节流判断。 */
    private final Object statusSaveLock = new Object();
    /** 上一次实际落盘的时间（毫秒），0 表示尚未落盘。 */
    private long lastStatusSaveAt = 0L;

    /**
     * 保存增量位点（按 {@link #STATUS_SAVE_INTERVAL_PROPERTY} 合并落盘）。
     *
     * @return 本次是否需要落盘并成功；被合并且未落盘时返回 true（位点仍保存在内存中，后续会落盘）
     */
    public boolean saveStatus() {
        return saveStatus(false);
    }

    /**
     * 保存增量位点。
     *
     * @param force true 表示忽略节流立即落盘（任务结束、手动停止等场景必须使用）
     */
    public boolean saveStatus(boolean force) {
        // 调试模式下不持久化增量状态，避免污染正式运行的水位
        if (debugMode) {
            return true;
        }
        Map<String, Object> currentStatus = getStatus();
        if (currentStatus.isEmpty()) {
            return true;
        }
        long interval = statusSaveIntervalMs();
        if (interval > 0) {
            synchronized (statusSaveLock) {
                long now = System.currentTimeMillis();
                if (!force && now - lastStatusSaveAt < interval) {
                    // 合并到下一次落盘：位点在内存中已是最新值
                    return true;
                }
                lastStatusSaveAt = now;
            }
        }
        return statusStorageStrategy.saveStatus(currentStatus, getJobCode());
    }

    /**
     * 忽略节流，立即落盘当前位点。
     */
    public boolean flushStatus() {
        return saveStatus(true);
    }

    private static long statusSaveIntervalMs() {
        String configured = System.getProperty(STATUS_SAVE_INTERVAL_PROPERTY);
        if (configured == null || configured.trim().isEmpty()) {
            return DEFAULT_STATUS_SAVE_INTERVAL_MS;
        }
        try {
            return Math.max(0L, Long.parseLong(configured.trim()));
        } catch (NumberFormatException e) {
            return DEFAULT_STATUS_SAVE_INTERVAL_MS;
        }
    }

    public void loadStatus() {
        // 调试模式下不加载历史增量状态，始终按初次的样本量读取
        if (debugMode) {
            return;
        }
        Map<String, Object> savedStatus = statusStorageStrategy.loadStatus(getJobCode());
        if (savedStatus != null) {
            // 将恢复的状态设置到ExecutionContext中
            setStatus(savedStatus);
        }
    }

    public void setStatusStorageStrategy(StatusStorageStrategy statusStorageStrategy) {
        this.statusStorageStrategy = statusStorageStrategy;
    }

    public boolean isDebugMode() {
        return debugMode;
    }

    public void setDebugMode(boolean debugMode) {
        this.debugMode = debugMode;
    }

    public int getDebugRowLimit() {
        return debugRowLimit <= 0 ? 100 : debugRowLimit;
    }

    public void setDebugRowLimit(int debugRowLimit) {
        this.debugRowLimit = debugRowLimit;
    }

    public String getDebugTargetNodeId() {
        return debugTargetNodeId;
    }

    public void setDebugTargetNodeId(String debugTargetNodeId) {
        this.debugTargetNodeId = debugTargetNodeId;
    }

    public Map<String, DebugResult> getDebugResults() {
        return debugResults;
    }

    /**
     * 记录组件的输出采样数据（流式路径）。
     */
    public void captureDebugOutput(String nodeId, FlowFile flowFile) {
        if (!debugMode || nodeId == null) {
            return;
        }
        DebugResult result = debugResults.computeIfAbsent(nodeId, key -> new DebugResult());
        result.append(flowFile, getDebugRowLimit());
        // 达到采样上限即视为截断，前端据此提示用户
        if (result.getRows() != null && result.getRows().size() >= getDebugRowLimit()) {
            result.setTruncated(true);
        }
    }

    /**
     * 记录组件的输出采样数据（DuckDB 物化路径：当前节点执行后 DuckDB 中存在的所有表）。
     */
    public void captureDebugOutputTables(String nodeId, List<DebugResult.DebugTable> tables) {
        if (!debugMode || nodeId == null) {
            return;
        }
        DebugResult result = debugResults.computeIfAbsent(nodeId, key -> new DebugResult());
        result.setTablesIfEmpty(tables);
    }

    /**
     * 判断组件是否已经采集到输出数据。
     */
    public boolean hasDebugOutput(String nodeId) {
        DebugResult result = debugResults.get(nodeId);
        if (result == null) {
            return false;
        }
        boolean hasRows = result.getRows() != null && !result.getRows().isEmpty();
        boolean hasTables = result.getTables() != null && !result.getTables().isEmpty();
        return hasRows || hasTables;
    }
}
