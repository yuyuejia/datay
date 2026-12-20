package com.data.job.component.cdc;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Oracle 日志挖掘（LogMiner）采集器。
 *
 * <p>基于 Oracle 内置的 {@code DBMS_LOGMNR} 包，通过 JDBC 读取重做日志（在线 + 归档），
 * 把 {@code INSERT/UPDATE/DELETE} 变更转换为通用 {@link BinlogEvent} 交给 {@link BinlogEventHandler}
 * 下发下游。无需部署 Debezium/GoldenGate/XStream 等额外组件。
 *
 * <p>前置要求（见组件文档）：
 * <ul>
 *   <li>数据库处于 {@code ARCHIVELOG} 模式；</li>
 *   <li>开启补充日志：{@code ALTER DATABASE ADD SUPPLEMENTAL LOG DATA (ALL) COLUMNS;}；</li>
 *   <li>采集账号具备 {@code LOGMINING} 角色、{@code SELECT ANY TRANSACTION} 权限，以及
 *       {@code DBMS_LOGMNR}/{@code DBMS_LOGMNR_D} 的执行权限。</li>
 * </ul>
 *
 * <p>断点续传使用「已提交事务的最大 {@code COMMIT_SCN}」作为位点（持久化为 {@code binlogPosition}），
 * 任务重启自动从位点续采。
 */
public class OracleLogMinerCollector {

    private static final Logger log = LoggerFactory.getLogger(OracleLogMinerCollector.class);

    /** 空轮询间隔，避免无变更时频繁查询。 */
    private static final long IDLE_SLEEP_MS = 50L;

    /** 默认最大重连次数：连续失败超过该次数后终止任务。 */
    public static final int DEFAULT_RECONNECT_MAX_ATTEMPTS = 5;

    /** 默认重连间隔（毫秒）。 */
    public static final long DEFAULT_RECONNECT_INTERVAL_MS = 3000L;

    /**
     * 单个挖掘窗口允许的最大 SCN 跨度，默认约 5 分钟 redo（Oracle SCN 增长速率随负载变化）。
     *
     * <p>窗口超过该上限时按批次推进，避免一次查询在超大 SCN 区间上扫描/排序过久，
     * 最终触发 {@code oracle.jdbc.ReadTimeout}。长事务回放不能拆分事务，不受该上限约束。</p>
     */
    public static final long DEFAULT_MAX_WINDOW_SCN_SPAN = 5_000_000L;

    /**
     * 安全重叠窗口最小值（毫秒），实际取 max(该值, 两个轮询周期)，上限 60 秒。
     *
     * <p>事务的提交 SCN 可能晚于其 DML SCN：如果事务在上一轮 ENDSCN 之前写入、在之后提交，
     * 下一轮从 ENDSCN + 1 开始会漏掉它。这里每轮回退固定时间重新覆盖最近的重做日志，
     * 配合每表高水位过滤已处理事务，既不会漏掉跨窗口提交，也不会重复下发。
     * 持续时间超过该窗口的事务由 V$TRANSACTION 活动事务跟踪兜底。</p>
     */
    private static final long SAFETY_OVERLAP_MILLIS = 2000L;
    private static final long MAX_SAFETY_OVERLAP_MILLIS = 60_000L;

    /** 归档日志切换瞬间可能短暂报 ORA-01291，最多重试次数；超过后按不可恢复错误失败。 */
    private static final int MISSING_LOG_RETRY_MAX = 3;
    private static final long MISSING_LOG_RETRY_INTERVAL_MS = 1000L;

    /** LogMiner 查询每次从服务端取回的行数，避免一次性拉取过大的结果集。 */
    private static final int MINING_FETCH_SIZE = 1000;

    private static final String[] UNSUPPORTED_TYPE_KEYWORDS = { "LOB", "BFILE", "LONG", "ROWID", "XMLTYPE" };

    private final DatasourceInfo datasourceInfo;
    private final String schemaName;
    private final Pattern tableNamePattern;
    /** 显式选择的表名（大写）；非空时优先于 {@link #tableNamePattern}。 */
    private volatile Set<String> targetTableNames;
    private final long pollIntervalMs;
    /** 安全重叠窗口长度，至少 2 秒，并覆盖两个轮询周期。 */
    private final long safetyOverlapMillis;
    private final BinlogEventHandler eventHandler;

    /** 断点续采起点（SCN），为空表示从当前 SCN 开始。 */
    private Long startScn;

    /**
     * 安全恢复位点（SCN 包含）。
     *
     * <p>与 {@link #startScn} 的区别：startScn 是旧的排他位点（实际从 startScn + 1 开始），
     * resumeFromScn 是新的安全低水位，直接从该 SCN 开始挖掘，用于长事务场景。</p>
     */
    private Long resumeFromScn;

    /** 每个源表已经处理到的最大提交 SCN（高水位），用于恢复时过滤重复事务。 */
    private final Map<String, Long> maxProcessedScnByTable = new ConcurrentHashMap<>();

    /** 上一轮观察到的活动事务 START_SCN，用于检测长事务结束并触发重放。 */
    private final Set<Long> previousActiveTransactionStarts = new LinkedHashSet<>();

    /** 已结束但尚未重放的长事务起点。 */
    private volatile Long pendingReplayFromScn;

    /** V$TRANSACTION 不可用时只告警一次，避免刷日志。 */
    private volatile boolean activeTransactionTrackingUnavailable = false;

    /** 最近一次持久化的低水位，避免空窗口重复写状态。 */
    private volatile long lastCheckpointScn = Long.MIN_VALUE;

    /** 最近一次持久化的每表高水位指纹，低水位不变但高水位推进时也需要保存。 */
    private int lastCheckpointFingerprint = 0;

    /**
     * 本次挖掘会话允许的最小起点。
     *
     * <p>首次启动 / 快照完成后的起点不能被安全重叠窗口拉回到快照边界之前，
     * 否则会把快照已经写入目标端的数据再次下发，导致 ORA-00001。</p>
     */
    private volatile long minMiningStartScn = 0L;

    /** 连续缺少日志文件的重试计数。 */
    private int missingLogRetries = 0;

    /** 当前正在挖掘的窗口起点，连接中断时用于安全回退（包含固定重叠窗口）。 */
    private volatile long currentWindowStartScn = 0L;

    /** 采集的表范围（快照范围以此为准）。 */
    private final List<CdcSnapshotReader.TableRef> targetTables = new ArrayList<>();

    /** 表名 -> 表元数据缓存。 */
    private final Map<String, TableMeta> tableMetaCache = new ConcurrentHashMap<>();

    private volatile boolean running = false;
    private volatile boolean prepared = false;

    /** 是否收到停止请求；用于区分「手动停止」和「连接异常」。 */
    private volatile boolean stopped = false;

    /**
     * 本次连接建立后是否成功完成过挖掘窗口。
     *
     * <p>重连计数只在实际推进过数据后清零：连接建立后每次都在同一大窗口上查询超时，
     * 或连接存活很久但始终无法完成任何窗口，都不算连接已恢复，否则
     * {@code reconnectMaxAttempts} 会被持续重置而无限重试。</p>
     */
    private boolean madeProgressSinceConnect = false;

    /** 单个挖掘窗口允许的最大 SCN 跨度；0 表示不限制。 */
    private volatile long maxWindowScnSpan = DEFAULT_MAX_WINDOW_SCN_SPAN;

    /** 连续重连失败的最大次数，超过后任务失败。 */
    private volatile int reconnectMaxAttempts = DEFAULT_RECONNECT_MAX_ATTEMPTS;

    /** 两次重连之间的等待时间（毫秒）。 */
    private volatile long reconnectIntervalMs = DEFAULT_RECONNECT_INTERVAL_MS;

    /** 是否将匹配表的 DDL 作为 QUERY 事件下发；默认关闭。 */
    private volatile boolean collectDdl = false;

    /** 挖掘会话连接（LogMiner 会话与连接绑定，必须在同一连接上开始/查询/结束）。 */
    private Connection miningConnection;

    /** 下一个要挖掘的起始 SCN（内存内推进，避免重复挖掘）。 */
    private long nextStartScn = 0L;

    /** 本次采集已提交的最大 SCN，用于持久化位点。 */
    private long lastCommittedScn = 0L;

    /** 采集连接是否位于可插入数据库（PDB）内部。 */
    private boolean inPdb = false;

    public OracleLogMinerCollector(
        DatasourceInfo datasourceInfo,
        String schemaName,
        String tableNamePattern,
        Long startScn,
        long pollIntervalMs,
        BinlogEventHandler eventHandler
    ) {
        this.datasourceInfo = datasourceInfo;
        this.schemaName = schemaName;
        this.tableNamePattern = (tableNamePattern == null || tableNamePattern.trim().isEmpty())
            ? null
            : Pattern.compile(tableNamePattern, Pattern.CASE_INSENSITIVE);
        this.pollIntervalMs = pollIntervalMs > 0 ? pollIntervalMs : 1000L;
        long twoPolls = this.pollIntervalMs > MAX_SAFETY_OVERLAP_MILLIS / 2
            ? MAX_SAFETY_OVERLAP_MILLIS
            : this.pollIntervalMs * 2;
        this.safetyOverlapMillis = Math.max(SAFETY_OVERLAP_MILLIS, twoPolls);
        this.startScn = startScn;
        this.eventHandler = eventHandler;
    }

    /**
     * 设置显式选择的表名，非空时优先于构造参数中的 {@code tableNamePattern}。
     */
    public void setTargetTableNames(Collection<String> tableNames) {
        if (tableNames == null || tableNames.isEmpty()) {
            this.targetTableNames = null;
            return;
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String name : tableNames) {
            if (name == null || name.trim().isEmpty()) {
                continue;
            }
            normalized.add(name.trim().toUpperCase(Locale.ROOT));
        }
        this.targetTableNames = normalized.isEmpty() ? null : normalized;
    }

    /**
     * 判断表是否属于采集范围：显式选择表优先，其次回退到正则，均未配置时表示全部表。
     */
    boolean matchesTargetTable(String table) {
        if (table == null) {
            return false;
        }
        Set<String> explicitNames = targetTableNames;
        if (explicitNames != null && !explicitNames.isEmpty()) {
            return explicitNames.contains(table.toUpperCase(Locale.ROOT));
        }
        return tableNamePattern == null || tableNamePattern.matcher(table).matches();
    }

    /**
     * 校验源库配置、解析采集表范围，并返回当前 SCN。
     * <p>用于「先全量快照、后增量」场景：必须先取增量起点，保证快照窗口内的变更不丢。
     */
    public long prepare() {
        try (Connection conn = DBUtils.getConnection(datasourceInfo)) {
            validateSource(conn);
            resolveTargetTables(conn);
            prepared = true;
            long scn = currentScn(conn);
            log.info("Oracle CDC 准备完成，表范围={}，当前 SCN={}", targetTables, scn);
            return scn;
        } catch (SQLException e) {
            throw new RuntimeException("初始化 Oracle LogMiner 失败: " + e.getMessage(), e);
        }
    }

    /**
     * 启动日志挖掘采集，该方法会阻塞当前线程直到 {@link #stop()} 被调用。
     *
     * <p>连接失败（初始连接失败或挖掘过程中断）会按 {@link #reconnectMaxAttempts}
     * 自动重连；连续失败次数超过上限后抛出 {@link CdcConnectionException}，
     * 由上层 ETL 流程把任务状态置为 {@code FAILED}。手动停止不会触发重连。
     */
    public void start() {
        if (running) {
            log.warn("Oracle LogMiner 采集器已经在运行中");
            return;
        }
        if (stopped) {
            return;
        }

        int failedAttempts = 0;
        while (!stopped && !Thread.currentThread().isInterrupted()) {
            running = true;
            madeProgressSinceConnect = false;
            try {
                runOnce();
            } catch (Exception e) {
                if (stopped) {
                    break;
                }
                if (!CdcConnectionErrors.isConnectionFailure(e)) {
                    running = false;
                    if (e instanceof CdcMiningException miningException) {
                        throw miningException;
                    }
                    throw new RuntimeException("启动 Oracle LogMiner 采集器失败: " + e.getMessage(), e);
                }
                log.error("Oracle LogMiner 连接异常: {}", e.getMessage(), e);
                // 已提交的事务位点不能丢，重连后从下一个安全窗口继续挖掘。
                // 不能直接使用最大提交 SCN，否则会跳过尚未提交的长事务。
                long reconnectScn = nextStartScn;
                if (currentWindowStartScn > 0) {
                    reconnectScn = Math.min(reconnectScn, currentWindowStartScn);
                }
                if (pendingReplayFromScn != null && pendingReplayFromScn > 0) {
                    reconnectScn = Math.min(reconnectScn, pendingReplayFromScn);
                }
                for (Long activeStart : previousActiveTransactionStarts) {
                    if (activeStart != null && activeStart > 0) {
                        reconnectScn = Math.min(reconnectScn, activeStart);
                    }
                }
                if (reconnectScn > 0) {
                    resumeFromScn = Math.max(reconnectScn, minMiningStartScn);
                    startScn = null;
                } else if (lastCommittedScn > 0) {
                    startScn = lastCommittedScn;
                }
            }

            if (stopped) {
                break;
            }

            // 只有本次连接真正完成过窗口（推进过数据或确认过空窗口）才重置失败计数；
            // 仅凭连接存活时长会把「连接成功但同一大窗口反复查询超时」误判为已恢复。
            failedAttempts = nextFailedAttempts(failedAttempts, madeProgressSinceConnect);

            if (failedAttempts > reconnectMaxAttempts) {
                running = false;
                int performedReconnects = Math.max(0, failedAttempts - 1);
                String reason =
                    "Oracle LogMiner 连接异常，重连 " +
                    performedReconnects +
                    " 次后仍未恢复（最大重连次数 " +
                    reconnectMaxAttempts +
                    "），任务终止";
                log.error(reason);
                throw new CdcConnectionException(reason);
            }

            long waitMillis = Math.max(0L, reconnectIntervalMs);
            log.warn(
                "Oracle LogMiner 连接已断开，{} ms 后进行第 {}/{} 次重连",
                waitMillis,
                failedAttempts,
                reconnectMaxAttempts
            );
            if (!sleepBeforeReconnect(waitMillis)) {
                break;
            }
        }

        if (stopped || Thread.currentThread().isInterrupted()) {
            running = false;
        }
    }

    /**
     * 建立一次挖掘会话并持续轮询，直到连接中断或收到停止请求。
     */
    private void runOnce() throws Exception {
        try {
            miningConnection = DBUtils.getConnection(datasourceInfo);
            miningConnection.setAutoCommit(true);
            setupSession(miningConnection);
            if (!prepared) {
                validateSource(miningConnection);
                resolveTargetTables(miningConnection);
                prepared = true;
            }

            long begin;
            if (resumeFromScn != null && resumeFromScn > 0) {
                // 新位点语义：从低水位（包含）开始，配合每表高水位过滤已处理事务
                begin = resumeFromScn;
            } else if (startScn != null && startScn > 0) {
                // 兼容历史位点 / 用户显式 startScn：旧语义为排他位点
                begin = startScn + 1;
            } else {
                begin = currentScn(miningConnection) + 1;
            }
            nextStartScn = begin;
            minMiningStartScn = begin;
            initializeLastCommittedScn();
            ensureLogCoverage(miningConnection, nextStartScn);
            log.info(
                "Oracle LogMiner 已启动，schema={}，表范围={}，起始 SCN={}，轮询间隔={}ms，单窗口上限={}SCN",
                schemaName,
                targetTables,
                begin,
                pollIntervalMs,
                maxWindowScnSpan
            );

            pollLoop();
        } finally {
            closeQuietly();
        }
    }

    /**
     * 重连等待，期间可被 {@link #stop()} 快速打断。
     *
     * @return true 表示等待结束且未收到停止请求
     */
    private boolean sleepBeforeReconnect(long millis) {
        long remaining = millis;
        while (remaining > 0 && !stopped) {
            long sleep = Math.min(remaining, 200L);
            try {
                Thread.sleep(sleep);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            remaining -= sleep;
        }
        return !stopped;
    }

    private void pollLoop() throws Exception {
        while (running && !stopped && !Thread.currentThread().isInterrupted()) {
            long endScn;
            try {
                endScn = currentScn(miningConnection);
            } catch (SQLException e) {
                if (CdcConnectionErrors.isConnectionFailure(e)) {
                    throw e;
                }
                log.warn("读取当前 SCN 失败，稍后重试：{}", e.getMessage());
                sleep();
                continue;
            }

            // 记录当前活动事务，并检测上一轮活动、本轮已结束的事务。
            // 长事务提交后需要从它的 START_SCN 重挖一次，才能取回提交前写入的 DML。
            Set<Long> currentActive = activeTransactionStartScns(miningConnection);
            scheduleReplayForEndedTransactions(currentActive);

            long windowStart = nextStartScn;
            if (pendingReplayFromScn != null && pendingReplayFromScn < minMiningStartScn) {
                // 早于本次会话最小起点的活动事务不能回放，否则会重复下发快照边界之前的数据
                pendingReplayFromScn = null;
            }
            if (pendingReplayFromScn != null && pendingReplayFromScn > 0 && pendingReplayFromScn < windowStart) {
                log.info(
                    "检测到长事务已结束，挖掘起点从 {} 回退到 {} 重新覆盖该事务",
                    windowStart,
                    pendingReplayFromScn
                );
                windowStart = pendingReplayFromScn;
            }
            // 固定时间重叠：覆盖「DML 在上一窗口、提交在下一窗口」的事务，避免跨窗口提交丢失。
            Long overlapScn = safetyOverlapScn(miningConnection);
            if (overlapScn != null && overlapScn > 0) {
                long clampedOverlap = Math.max(overlapScn, minMiningStartScn);
                if (clampedOverlap < windowStart) {
                    windowStart = clampedOverlap;
                }
            }

            if (endScn < windowStart) {
                persistCheckpoint(windowEndCheckpointScn(windowStart, currentActive));
                sleep();
                continue;
            }

            // 长事务回放必须把事务起点到提交点放在同一个 LogMiner 会话里，否则早期 DML 会被
            // STARTSCN 过滤掉并丢数据；普通窗口才按 SCN 跨度分批，避免超大窗口查询超时。
            boolean longTransactionReplay = pendingReplayFromScn != null && pendingReplayFromScn > 0;
            long windowEnd = resolveWindowEnd(windowStart, endScn, maxWindowScnSpan, longTransactionReplay);
            boolean windowCapped = windowEnd < endScn;
            if (windowCapped) {
                log.debug(
                    "单窗口 SCN 跨度超过上限 {}，本轮批次区间 [{}, {}]，当前 SCN={}",
                    maxWindowScnSpan,
                    windowStart,
                    windowEnd,
                    endScn
                );
            } else if (longTransactionReplay && maxWindowScnSpan > 0 && endScn - windowStart + 1 > maxWindowScnSpan) {
                log.info(
                    "长事务回放 SCN 区间 [{}, {}] 超过单窗口上限 {}，为保证事务完整本轮不分批",
                    windowStart,
                    windowEnd,
                    maxWindowScnSpan
                );
            }
            MiningWindowResult windowResult = null;
            currentWindowStartScn = windowStart;
            try {
                log.debug("挖掘 SCN 区间 [{} , {}]", windowStart, windowEnd);
                try {
                    startLogMiner(miningConnection, windowStart, windowEnd);
                } catch (SQLException e) {
                    throw withWindowContext(e, windowStart, windowEnd);
                }
                try {
                    windowResult = mineWindow(miningConnection, windowStart, windowEnd);
                } finally {
                    endLogMiner(miningConnection);
                }
                eventHandler.flush();
                // 整窗数据成功下发后才提交每表高水位；中途停止会从低水位重新覆盖该窗口。
                if (windowResult != null) {
                    if (windowResult.maxCommit > 0) {
                        lastCommittedScn = Math.max(lastCommittedScn, windowResult.maxCommit);
                    }
                    if (!windowResult.maxCommitByTable.isEmpty()) {
                        maxProcessedScnByTable.putAll(windowResult.maxCommitByTable);
                    }
                }
                missingLogRetries = 0;
                madeProgressSinceConnect = true;
            } catch (Exception e) {
                // CdcMiningException 已经是不可恢复错误（归档日志多副本/缺失、LogMiner 内存不足等），
                // 直接向上抛出，避免外层把它当作瞬时错误每秒重试造成日志刷屏。
                if (e instanceof CdcMiningException miningException) {
                    throw miningException;
                }
                if (CdcConnectionErrors.isConnectionFailure(e)) {
                    throw e;
                }
                if (isMissingLogError(e)) {
                    missingLogRetries++;
                    if (missingLogRetries <= MISSING_LOG_RETRY_MAX) {
                        log.warn(
                            "挖掘 SCN 区间 [{}, {}] 暂时缺少日志文件（第 {}/{} 次重试）：{}",
                            windowStart,
                            windowEnd,
                            missingLogRetries,
                            MISSING_LOG_RETRY_MAX,
                            e.getMessage()
                        );
                        Thread.sleep(MISSING_LOG_RETRY_INTERVAL_MS);
                        continue;
                    }
                    throw new CdcMiningException(
                        "Oracle LogMiner 连续 " +
                        MISSING_LOG_RETRY_MAX +
                        " 次缺少日志文件（SCN 区间 [" +
                        windowStart +
                        ", " +
                        windowEnd +
                        "]）：" +
                        e.getMessage() +
                        "。位点对应的归档日志可能已被清理，请补充归档日志或重新初始化同步。",
                        e
                    );
                }
                missingLogRetries = 0;
                if (isFatalMiningError(e)) {
                    throw new CdcMiningException(
                        "Oracle LogMiner 挖掘 SCN 区间 [" +
                        windowStart +
                        ", " +
                        windowEnd +
                        "] 失败：" +
                        e.getMessage() +
                        "。常见原因：位点对应的归档日志已被清理，或大事务导致 LogMiner 内存不足；" +
                        "请检查归档日志保留策略、MAX_SGA_SIZE，或调整 startScn / 重新初始化同步。",
                        e
                    );
                }
                log.error("挖掘 SCN 区间 [{}, {}] 失败：{}", windowStart, windowEnd, e.getMessage(), e);
                eventHandler.handleError(null, e);
                sleep();
                continue;
            }

            // 本轮已经覆盖了等待重放的长事务，清除重放标记（低水位由下面的 checkpoint 推进）
            if (pendingReplayFromScn != null && windowStart <= pendingReplayFromScn) {
                pendingReplayFromScn = null;
            }

            // 普通窗口前进；分批窗口保留一部分重叠以覆盖跨批次的短事务，
            // 更长的事务仍由 V$TRANSACTION 活动事务跟踪在提交后重放。
            if (windowCapped) {
                nextStartScn = nextWindowStartAfterCappedWindow(windowEnd, minMiningStartScn, maxWindowScnSpan);
            } else {
                nextStartScn = windowEnd + 1;
            }
            persistCheckpoint(windowEndCheckpointScn(windowStart, currentActive));
            currentWindowStartScn = 0L;
            sleep();
        }
        log.info("Oracle LogMiner 读取循环结束");
    }

    /**
     * 计算可以安全持久化的低水位：
     * 本窗口起点（含固定时间重叠）、尚未重放的长事务起点、当前仍活动的长事务起点，三者取最小。
     */
    private long windowEndCheckpointScn(long windowStart, Set<Long> currentActive) {
        long checkpointScn = windowStart;
        if (pendingReplayFromScn != null && pendingReplayFromScn > 0) {
            checkpointScn = Math.min(checkpointScn, pendingReplayFromScn);
        }
        if (currentActive != null) {
            for (Long start : currentActive) {
                if (start != null && start > 0) {
                    checkpointScn = Math.min(checkpointScn, start);
                }
            }
        }
        return Math.max(checkpointScn, minMiningStartScn);
    }

    private void persistCheckpoint(long checkpointScn) {
        int fingerprint = maxProcessedScnByTable.hashCode();
        if (checkpointScn == lastCheckpointScn && fingerprint == lastCheckpointFingerprint) {
            return;
        }
        eventHandler.checkpoint(checkpointScn, new LinkedHashMap<>(maxProcessedScnByTable));
        lastCheckpointScn = checkpointScn;
        lastCheckpointFingerprint = fingerprint;
    }

    /**
     * 对比上一轮和本轮的活动事务：上一轮存在、本轮消失，说明事务已提交或回滚。
     * 如果其 START_SCN 早于当前挖掘起点，则需要从该 SCN 重挖一次。
     */
    private void scheduleReplayForEndedTransactions(Set<Long> currentActive) {
        if (currentActive == null) {
            previousActiveTransactionStarts.clear();
            return;
        }
        for (Long start : previousActiveTransactionStarts) {
            if (
                start != null &&
                start > 0 &&
                start >= minMiningStartScn &&
                // 使用 <=：重连时窗口起点可能正好被回退到该事务的 START_SCN，
                // 事务在断线期间结束的情况下也要触发完整回放，避免窗口分批把事务拆开。
                start <= nextStartScn &&
                !currentActive.contains(start) &&
                (pendingReplayFromScn == null || start < pendingReplayFromScn)
            ) {
                pendingReplayFromScn = start;
            }
        }
        previousActiveTransactionStarts.clear();
        previousActiveTransactionStarts.addAll(currentActive);
    }

    /**
     * 挖掘当前 LogMiner 会话内目标表的已提交变更。
     *
     * <p>每表的高水位在整张表扫描完成后才返回，由调用方在 flush 成功后统一提交。
     * 这样任务在事务中途停止时，高水位不会前移，重启后会从低水位重新覆盖该事务；
     * 目标端通过 INSERT/UPSERT 保证重复应用幂等。</p>
     *
     * @param windowStart 本窗口的低水位（包含），用于恢复时回退挖掘起点
     * @param windowEnd   本窗口的高水位（包含），仅用于失败日志定位
     */
    private MiningWindowResult mineWindow(Connection conn, long windowStart, long windowEnd) throws SQLException {
        MiningWindowResult result = new MiningWindowResult();
        for (CdcSnapshotReader.TableRef ref : targetTables) {
            TableMeta tableMeta = resolveTableMeta(ref.getSchema(), ref.getTable());
            if (tableMeta == null || tableMeta.columns().isEmpty()) {
                continue;
            }
            long tableMax;
            try {
                tableMax = mineTable(conn, tableMeta, windowStart);
            } catch (SQLException e) {
                throw withTableContext(e, ref.getSchema(), ref.getTable(), windowStart, windowEnd);
            }
            result.maxCommit = Math.max(result.maxCommit, tableMax);
            if (tableMax > 0) {
                result.maxCommitByTable.put(ref.getSchema() + "." + ref.getTable(), tableMax);
            }
        }
        return result;
    }

    private long mineTable(Connection conn, TableMeta tableMeta, long windowStart) throws SQLException {
        List<ColumnMeta> columns = supportedColumns(tableMeta);
        if (columns.isEmpty()) {
            log.warn("表 {}.{} 没有可采集的列，已跳过", tableMeta.getSchema(), tableMeta.getTable());
            return 0L;
        }

        String schema = tableMeta.getSchema();
        String table = tableMeta.getTable();
        String tableKey = schema + "." + table;
        long tableHighWatermark = maxProcessedScnByTable.getOrDefault(tableKey, 0L);
        StringBuilder select = new StringBuilder(
            "SELECT SCN, COMMIT_SCN, OPERATION, ROW_ID, TIMESTAMP AS EVT_TS, SQL_REDO"
        );
        for (int i = 0; i < columns.size(); i++) {
            String qualified = schema + "." + table + "." + columns.get(i).getName();
            select
                .append(", CASE WHEN DBMS_LOGMNR.COLUMN_PRESENT(REDO_VALUE, '")
                .append(qualified)
                .append("') = 1 THEN DBMS_LOGMNR.MINE_VALUE(REDO_VALUE, '")
                .append(qualified)
                .append("') ELSE DBMS_LOGMNR.MINE_VALUE(UNDO_VALUE, '")
                .append(qualified)
                .append("') END AS A")
                .append(i);
            select.append(", DBMS_LOGMNR.MINE_VALUE(UNDO_VALUE, '").append(qualified).append("') AS B").append(i);
        }
        select
            .append(" FROM V$LOGMNR_CONTENTS WHERE SEG_OWNER = ? AND TABLE_NAME = ?")
            .append(" AND OPERATION IN ('INSERT','UPDATE','DELETE'");
        if (collectDdl) {
            select.append(",'DDL'");
        }
        select
            .append(") AND NVL(CSF,0) = 0")
            // 恢复时从低水位重挖，通过每表高水位跳过已经处理过的事务
            .append(" AND NVL(COMMIT_SCN, SCN) > ?");
        // COMMITTED_DATA_ONLY 会按事务提交顺序分组返回整个事务，不需要在服务端对
        // V$LOGMNR_CONTENTS 做 ORDER BY；阻塞排序会推迟首行返回，大窗口下容易触发
        // oracle.jdbc.ReadTimeout。直接按 LogMiner 的提交顺序流式读取即可。

        long maxCommit = 0L;
        try (PreparedStatement ps = conn.prepareStatement(select.toString())) {
            ps.setString(1, schema);
            ps.setString(2, table);
            ps.setLong(3, tableHighWatermark);
            // 分批从服务端取回结果，避免一次拉取过大的结果集导致长时间停顿。
            ps.setFetchSize(MINING_FETCH_SIZE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String operation = rs.getString("OPERATION");
                    if (operation == null) {
                        continue;
                    }
                    long commitScn = rs.getLong("COMMIT_SCN");
                    if (rs.wasNull()) {
                        commitScn = rs.getLong("SCN");
                    }

                    if ("DDL".equalsIgnoreCase(operation)) {
                        if (!collectDdl) {
                            continue;
                        }
                        String ddl = rs.getString("SQL_REDO");
                        if (ddl == null || ddl.isBlank()) {
                            continue;
                        }
                        BinlogEvent ddlEvent = new BinlogEvent(BinlogEvent.EventType.QUERY, schema, table);
                        ddlEvent.setTimestamp(resolveTimestamp(rs));
                        ddlEvent.setBinlogFileName("ORACLE");
                        ddlEvent.setBinlogPosition(commitScn);
                        ddlEvent.setResumeFromScn(windowStart);
                        ddlEvent.setMaxProcessedScnByTable(new LinkedHashMap<>(maxProcessedScnByTable));
                        ddlEvent.setQuery(ddl);
                        eventHandler.handleEvent(ddlEvent);
                        // DDL 可能改变列结构，下一轮重新解析表元数据
                        tableMetaCache.remove(tableKey);
                        if (commitScn > maxCommit) {
                            maxCommit = commitScn;
                        }
                        continue;
                    }

                    BinlogEvent.EventType eventType = toEventType(operation);
                    if (eventType == null) {
                        continue;
                    }

                    JSONObject after = new JSONObject();
                    JSONObject before = new JSONObject();
                    for (int i = 0; i < columns.size(); i++) {
                        ColumnMeta column = columns.get(i);
                        after.put(column.getName(), normalizeValue(column, rs.getString("A" + i)));
                        before.put(column.getName(), normalizeValue(column, rs.getString("B" + i)));
                    }

                    BinlogEvent event = new BinlogEvent(eventType, schema, table);
                    event.setTableMeta(tableMeta);
                    event.setTimestamp(resolveTimestamp(rs));
                    event.setBinlogFileName("ORACLE");
                    event.setBinlogPosition(commitScn);
                    // 低水位用于长事务恢复；高水位在本窗口 flush 成功后统一提交
                    event.setResumeFromScn(windowStart);
                    event.setMaxProcessedScnByTable(new LinkedHashMap<>(maxProcessedScnByTable));
                    if (eventType == BinlogEvent.EventType.DELETE) {
                        event.setBeforeData(before);
                    } else if (eventType == BinlogEvent.EventType.UPDATE) {
                        event.setBeforeData(before);
                        event.setAfterData(after);
                    } else {
                        event.setAfterData(after);
                    }
                    eventHandler.handleEvent(event);

                    if (commitScn > maxCommit) {
                        maxCommit = commitScn;
                    }
                }
            }
        }
        log.debug("表 {}.{} 挖掘完成，最大已提交 SCN={}", schema, table, maxCommit);
        return maxCommit;
    }

    /**
     * 规范化 MINE_VALUE 返回的字符串值。
     *
     * <p>MINE_VALUE 对 NUMBER/DECIMAL 返回的值可能省略末尾 0（如 {@code NUMBER(10,2)} 的
     * {@code 10.5}），而目标 DECIMAL 列要求小数位固定，故按列定义的 scale 补齐，避免写入失败。
     */
    private Object normalizeValue(ColumnMeta column, String raw) {
        if (raw == null) {
            return null;
        }
        String type = column.getType();
        if (type == null) {
            return raw;
        }
        String upper = type.toUpperCase();
        if (upper.contains("NUMBER") || upper.contains("DECIMAL") || upper.contains("NUMERIC")) {
            try {
                java.math.BigDecimal decimal = new java.math.BigDecimal(raw.trim());
                int scale = Math.max(column.getScale(), 0);
                decimal = decimal.setScale(scale, java.math.RoundingMode.HALF_UP);
                return decimal.toPlainString();
            } catch (NumberFormatException ignored) {
                return raw;
            }
        }
        // Oracle DATE 本身包含时分秒，迁移到 DuckDB TIMESTAMP 时需要完整保留；
        // 若目标列仍是 DATE，则由目标写入层按列类型截断到日期部分。
        if ("DATE".equals(upper)) {
            String normalized = raw.trim();
            int space = normalized.indexOf(' ');
            return space > 0 ? normalized.substring(0, space) + "T" + normalized.substring(space + 1).trim() : normalized;
        }
        // Oracle TIME/TIMESTAMP 的 MINE_VALUE 文本为 "yyyy-MM-dd HH:mm:ss[.FF]"，
        // 转为 ISO-8601（T 分隔）以便下游按标准格式解析。
        if (upper.contains("TIMESTAMP") || upper.contains("DATETIME")) {
            return raw.trim().replace(' ', 'T');
        }
        return raw;
    }

    private long resolveTimestamp(ResultSet rs) {
        try {
            java.sql.Timestamp ts = rs.getTimestamp("EVT_TS");
            if (ts != null) {
                return ts.getTime();
            }
        } catch (SQLException ignored) {
        }
        return System.currentTimeMillis();
    }

    private BinlogEvent.EventType toEventType(String operation) {
        switch (operation.toUpperCase()) {
            case "INSERT":
                return BinlogEvent.EventType.INSERT;
            case "UPDATE":
                return BinlogEvent.EventType.UPDATE;
            case "DELETE":
                return BinlogEvent.EventType.DELETE;
            default:
                return null;
        }
    }

    /**
     * 过滤 MINE_VALUE 不支持的列类型（LOB/LONG/ROWID 等）。
     */
    private List<ColumnMeta> supportedColumns(TableMeta tableMeta) {
        List<ColumnMeta> result = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            if (column.getName() == null || column.getName().trim().isEmpty()) {
                continue;
            }
            if (isSupportedColumn(column)) {
                result.add(column);
            } else {
                log.warn(
                    "表 {}.{} 列 {} 类型 {} 暂不支持 LogMiner 取值，已忽略该列",
                    tableMeta.getSchema(),
                    tableMeta.getTable(),
                    column.getName(),
                    column.getType()
                );
            }
        }
        return result;
    }

    private boolean isSupportedColumn(ColumnMeta column) {
        String type = column.getType();
        if (type == null) {
            return true;
        }
        String upper = type.toUpperCase();
        for (String keyword : UNSUPPORTED_TYPE_KEYWORDS) {
            if (upper.contains(keyword)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 校验源库是否满足 LogMiner 前置条件（ARCHIVELOG + 补充日志）。
     */
    private void validateSource(Connection conn) throws SQLException {
        String logMode;
        String suppMin;
        String suppAll;
        try (PreparedStatement ps = conn.prepareStatement(
            "SELECT LOG_MODE, SUPPLEMENTAL_LOG_DATA_MIN, SUPPLEMENTAL_LOG_DATA_ALL FROM V$DATABASE"
        )) {
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("无法读取 V$DATABASE，请检查采集账号权限");
                }
                logMode = rs.getString(1);
                suppMin = rs.getString(2);
                suppAll = rs.getString(3);
            }
        }
        if (!"ARCHIVELOG".equalsIgnoreCase(logMode)) {
            throw new SQLException("数据库未开启归档模式（ARCHIVELOG），无法使用 LogMiner 采集");
        }
        boolean minOn = suppMin != null && !"NO".equalsIgnoreCase(suppMin);
        boolean allOn = suppAll != null && !"NO".equalsIgnoreCase(suppAll);
        if (!minOn) {
            throw new SQLException(
                "数据库未开启最小补充日志，请执行：ALTER DATABASE ADD SUPPLEMENTAL LOG DATA; 及 ALTER DATABASE ADD SUPPLEMENTAL LOG DATA (ALL) COLUMNS;"
            );
        }
        if (!allOn) {
            log.warn("数据库未开启 ALL COLUMNS 补充日志，UPDATE 事件可能缺失未变更列，建议：ALTER DATABASE ADD SUPPLEMENTAL LOG DATA (ALL) COLUMNS;");
        }
        detectPdb(conn);
    }

    /**
     * 检测当前连接是否位于可插入数据库（PDB）内部。PDB 中不允许 ADD_LOGFILE。
     */
    private void detectPdb(Connection conn) {
        try (
            PreparedStatement ps = conn.prepareStatement(
                "SELECT SYS_CONTEXT('USERENV','CON_NAME'), SYS_CONTEXT('USERENV','CDB_NAME') FROM DUAL"
            );
            ResultSet rs = ps.executeQuery()
        ) {
            if (rs.next()) {
                String conName = rs.getString(1);
                String cdbName = rs.getString(2);
                // CDB 根容器的 CON_NAME 为 CDB$ROOT、CDB_NAME 为 CDB 名称，二者不相等；
                // 不能只用 CON_NAME != CDB_NAME 判断，否则会把根容器误判为 PDB。
                boolean inRoot = conName != null && "CDB$ROOT".equalsIgnoreCase(conName);
                inPdb = !inRoot && cdbName != null && !cdbName.isEmpty() && conName != null && !conName.equalsIgnoreCase(cdbName);
                log.info("Oracle 容器信息：CON_NAME={}，CDB_NAME={}，PDB={}", conName, cdbName, inPdb);
            }
        } catch (SQLException e) {
            log.debug("检测 PDB 环境失败，按非 PDB 处理：{}", e.getMessage());
        }
    }

    private long currentScn(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT CURRENT_SCN FROM V$DATABASE"); ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return rs.getLong(1);
            }
        }
        throw new SQLException("无法读取 CURRENT_SCN");
    }

    /**
     * 设置会话 NLS 格式，保证 MINE_VALUE 返回的日期/时间字符串可被下游解析。
     */
    private void setupSession(Connection conn) throws SQLException {
        try (java.sql.Statement st = conn.createStatement()) {
            st.execute("ALTER SESSION SET NLS_DATE_FORMAT = 'YYYY-MM-DD HH24:MI:SS'");
            st.execute("ALTER SESSION SET NLS_TIMESTAMP_FORMAT = 'YYYY-MM-DD HH24:MI:SS.FF6'");
            st.execute("ALTER SESSION SET NLS_TIMESTAMP_TZ_FORMAT = 'YYYY-MM-DD HH24:MI:SS.FF6 TZH:TZM'");
        }
    }

    /**
     * 注册待挖掘的重做日志文件（在线 + 与区间重叠的归档日志），并启动 LogMiner。
     */
    private void startLogMiner(Connection conn, long startScn, long endScn) throws SQLException {
        // 清理上一轮可能残留的挖掘会话，避免重复注册日志文件（ORA-01289）
        endLogMiner(conn);
        // 非 PDB：显式注册日志文件，ADD_LOGFILE 只能在根容器执行。
        // PDB 内部不允许 DBMS_LOGMNR.ADD_LOGFILE（ORA-65040），此时交由 START_LOGMNR 自动定位所需日志。
        if (!inPdb) {
            addLogFiles(conn, startScn, endScn);
        }
        try {
            executeStartLogMiner(conn, startScn, endScn);
        } catch (SQLException e) {
            if (!isDuplicateLogFile(e)) {
                throw e;
            }
            // START_LOGMNR 在 PDB 内会自动注册区间内的重做日志；若同一 THREAD#/SEQUENCE#
            // 存在多个归档副本（FRA + LOG_ARCHIVE_DEST_n、Data Guard 等），Oracle 会重复注册，
            // 抛 ORA-01289，并被包装成 ORA-00604（递归 SQL）+ ORA-06512 返回。
            // PDB 内无法通过 ADD_LOGFILE 控制副本，重试必然失败，直接给出可操作的错误信息。
            if (inPdb) {
                throw duplicatedArchivedLogError(conn, startScn, endScn, e);
            }
            // 非 PDB：先清理残留的挖掘会话，重新按 THREAD#/SEQUENCE# 去重注册后再试一次
            log.warn("LogMiner 日志文件重复注册（ORA-01289），清理挖掘会话后重试一次：{}", e.getMessage());
            endLogMiner(conn);
            addLogFiles(conn, startScn, endScn);
            try {
                executeStartLogMiner(conn, startScn, endScn);
            } catch (SQLException retryError) {
                if (isDuplicateLogFile(retryError)) {
                    throw duplicatedArchivedLogError(conn, startScn, endScn, retryError);
                }
                throw retryError;
            }
        }
    }

    private void executeStartLogMiner(Connection conn, long startScn, long endScn) throws SQLException {
        String sql =
            "BEGIN DBMS_LOGMNR.START_LOGMNR(" +
            "STARTSCN => ?, ENDSCN => ?, " +
            "OPTIONS => DBMS_LOGMNR.DICT_FROM_ONLINE_CATALOG + DBMS_LOGMNR.COMMITTED_DATA_ONLY); END;";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, startScn);
            ps.setLong(2, endScn);
            ps.execute();
        }
    }

    /**
     * 生成「归档日志存在多副本导致 ORA-01289」的可操作错误信息。
     *
     * <p>PDB 内 LogMiner 只能由 {@code START_LOGMNR} 自动注册日志，无法像根容器那样
     * 用 {@code ADD_LOGFILE} 控制注册的文件；同一份归档日志存在多个副本时必然
     * 重复注册，重试无法恢复，必须让任务失败并提示处理方式。</p>
     */
    private CdcMiningException duplicatedArchivedLogError(
        Connection conn,
        long startScn,
        long endScn,
        SQLException cause
    ) {
        String duplicates = describeDuplicateArchivedLogs(conn, startScn, endScn);
        String detail = duplicates.isEmpty() ? "" : "重复的归档日志：" + duplicates + "（同一份日志存在多个副本）。";
        String hint = inPdb
            ? "当前采集连接位于 PDB，LogMiner 由 START_LOGMNR 自动注册日志，无法跳过重复副本；" +
                "请优先用 RMAN 清理重复归档副本（CROSSCHECK/DELETE ARCHIVELOG），或只保留一个归档目标。" +
                "根容器采集要求使用 common user，且表的元数据在根容器字典中可见；PDB 本地用户不能直接改连根容器。"
            : "请确认每个 THREAD#/SEQUENCE# 只注册一个日志文件，清理重复的归档副本后重试。";
        String resumeHint =
            " 该错误期间起始 SCN 不会推进、结束 SCN 持续增大；修复后任务会从同一起始 SCN 追平，" +
                "请确认该 SCN 之后的归档日志仍然保留（否则会报 ORA-01291 缺少日志文件）。";
        return new CdcMiningException(
            "Oracle LogMiner 启动失败（ORA-01289 重复日志文件），挖掘 SCN 区间 [" +
                startScn +
                ", " +
                endScn +
                "]。" +
                detail +
                hint +
                resumeHint +
                " 原始错误：" +
                cause.getMessage(),
            cause
        );
    }

    /**
     * 查询挖掘区间内存在多个副本的归档日志，用于 ORA-01289 诊断。
     */
    private String describeDuplicateArchivedLogs(Connection conn, long startScn, long endScn) {
        String sql =
            "SELECT THREAD#, SEQUENCE#, COUNT(*) AS COPIES FROM V$ARCHIVED_LOG " +
            "WHERE DELETED = 'NO' AND NAME IS NOT NULL " +
            "AND FIRST_CHANGE# <= ? AND (NEXT_CHANGE# IS NULL OR NEXT_CHANGE# >= ?) " +
            "GROUP BY THREAD#, SEQUENCE# HAVING COUNT(*) > 1 ORDER BY THREAD#, SEQUENCE#";
        StringBuilder result = new StringBuilder();
        int found = 0;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, endScn);
            ps.setLong(2, startScn);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next() && found < 5) {
                    if (found > 0) {
                        result.append("；");
                    }
                    result
                        .append("THREAD#=")
                        .append(rs.getLong(1))
                        .append("/SEQUENCE#=")
                        .append(rs.getLong(2))
                        .append(" 有 ")
                        .append(rs.getLong(3))
                        .append(" 份");
                    found++;
                }
            }
        } catch (SQLException e) {
            log.debug("查询重复归档日志失败：{}", e.getMessage());
            return "";
        }
        return result.toString();
    }

    private void addLogFiles(Connection conn, long startScn, long endScn) throws SQLException {
        // 同一个日志可能同时以「在线文件」和「归档文件」出现，同一个日志组也可能有多个成员；
        // LogMiner 按 THREAD#/SEQUENCE# 判定重复，所以这里按日志序号去重，每个日志只注册一个文件。
        Map<String, LogFileRef> logs = new LinkedHashMap<>();

        // 优先使用归档日志；尚未归档的 CURRENT 在线日志在下面的查询中补充
        try (
            PreparedStatement ps = conn.prepareStatement(
                "SELECT NAME, THREAD#, SEQUENCE#, FIRST_CHANGE# FROM V$ARCHIVED_LOG " +
                "WHERE DELETED = 'NO' AND NAME IS NOT NULL " +
                "AND FIRST_CHANGE# <= ? AND (NEXT_CHANGE# IS NULL OR NEXT_CHANGE# >= ?) " +
                "ORDER BY FIRST_CHANGE#"
            )
        ) {
            ps.setLong(1, endScn);
            ps.setLong(2, startScn);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LogFileRef logFile = new LogFileRef(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4));
                    logs.putIfAbsent(logFile.key(), logFile);
                }
            }
        }

        // 在线重做日志（含尚未归档的最新变更）；同一日志组只取一个可用成员。
        // V$LOGFILE.STATUS 对正常成员可能为 NULL，只排除 INVALID/STALE/DELETED，
        // 避免选到新增但尚未同步完成的成员导致 ORA-01291。
        try (
            PreparedStatement ps = conn.prepareStatement(
                "SELECT f.MEMBER, l.THREAD#, l.SEQUENCE#, l.FIRST_CHANGE# FROM V$LOGFILE f, V$LOG l " +
                "WHERE f.GROUP# = l.GROUP# AND l.STATUS IN ('CURRENT','ACTIVE') " +
                "AND (f.STATUS IS NULL OR f.STATUS = 'VALID') " +
                "ORDER BY l.FIRST_CHANGE#"
            );
            ResultSet rs = ps.executeQuery()
        ) {
            while (rs.next()) {
                LogFileRef logFile = new LogFileRef(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4));
                logs.putIfAbsent(logFile.key(), logFile);
            }
        }

        if (logs.isEmpty()) {
            throw new SQLException("未找到可用的重做日志文件，无法启动 LogMiner（请确认数据库处于 ARCHIVELOG 模式）");
        }

        List<LogFileRef> sorted = new ArrayList<>(logs.values());
        sorted.sort(Comparator.comparingLong(LogFileRef::firstChange));
        boolean first = true;
        for (LogFileRef logFile : sorted) {
            addLogFile(conn, logFile.path(), first);
            first = false;
        }
    }

    /**
     * 同一个重做日志的唯一标识：日志线程号 + 日志序列号。
     */
    private record LogFileRef(String path, long thread, long sequence, long firstChange) {
        private String key() {
            return thread + ":" + sequence;
        }
    }

    private void addLogFile(Connection conn, String path, boolean first) throws SQLException {
        String option = first ? "DBMS_LOGMNR.NEW" : "DBMS_LOGMNR.ADDFILE";
        String sql = "BEGIN DBMS_LOGMNR.ADD_LOGFILE(LOGFILENAME => ?, OPTIONS => " + option + "); END;";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, path);
            ps.execute();
        } catch (SQLException e) {
            // ORA-01289：同一日志文件已经注册。Oracle 可能把该错误包装在
            // ORA-00604（error occurred at recursive SQL level 1）中，需检查异常链和错误文本。
            if (isDuplicateLogFile(e)) {
                log.debug("日志文件已注册，忽略：{}", path);
                return;
            }
            throw e;
        }
    }

    static boolean isDuplicateLogFile(Throwable exception) {
        for (Throwable current = exception; current != null; current = current.getCause()) {
            if (current instanceof SQLException sqlException) {
                for (SQLException node = sqlException; node != null; node = node.getNextException()) {
                    if (node.getErrorCode() == 1289) {
                        return true;
                    }
                    String message = node.getMessage();
                    if (message != null && message.contains("ORA-01289")) {
                        return true;
                    }
                }
            }
            String message = current.getMessage();
            if (message != null && message.contains("ORA-01289")) {
                return true;
            }
        }
        return false;
    }

    private void endLogMiner(Connection conn) {
        try (PreparedStatement ps = conn.prepareStatement("BEGIN DBMS_LOGMNR.END_LOGMNR; END;")) {
            ps.execute();
        } catch (SQLException e) {
            log.debug("结束 LogMiner 会话失败（忽略）：{}", e.getMessage());
        }
    }

    /**
     * 解析采集表范围：显式选择的表优先，其次按 {@code tableNamePattern} 过滤，均未配置时表示全部表。
     */
    private void resolveTargetTables(Connection conn) throws SQLException {
        targetTables.clear();
        Set<String> explicitNames = targetTableNames;
        boolean explicitSelection = explicitNames != null && !explicitNames.isEmpty();
        List<TableMeta> tables = DBUtils.getBaseTableList(conn, schemaName);
        LinkedHashSet<String> names = new LinkedHashSet<>();
        Set<String> matchedExplicit = new LinkedHashSet<>();
        for (TableMeta tableMeta : tables) {
            String table = tableMeta.getTable();
            if (table == null || table.trim().isEmpty()) {
                continue;
            }
            if (!matchesTargetTable(table)) {
                continue;
            }
            names.add(table);
            if (explicitSelection) {
                matchedExplicit.add(table.trim().toUpperCase(Locale.ROOT));
            }
        }
        if (explicitSelection) {
            List<String> missing = new ArrayList<>();
            for (String name : explicitNames) {
                if (!matchedExplicit.contains(name)) {
                    missing.add(name);
                }
            }
            if (!missing.isEmpty()) {
                throw new SQLException(
                    "未在 schema [" + schemaName + "] 中找到所选表：" + missing + "，请检查表选择配置或 schema 是否正确"
                );
            }
        }
        for (String name : names) {
            targetTables.add(new CdcSnapshotReader.TableRef(schemaName, name));
        }
        if (targetTables.isEmpty()) {
            throw new SQLException(
                explicitSelection
                    ? "所选表在 schema [" + schemaName + "] 下均不可用，请检查表选择配置"
                    : "未在 schema [" + schemaName + "] 中找到匹配表，请检查 tableNamePattern 配置"
            );
        }
    }

    private TableMeta resolveTableMeta(String schema, String table) {
        String key = schema + "." + table;
        return tableMetaCache.computeIfAbsent(key, k -> {
            try (Connection conn = DBUtils.getConnection(datasourceInfo)) {
                return DBUtils.getTableMetaData(conn, schema, table);
            } catch (SQLException e) {
                log.warn("读取表 {}.{} 元数据失败：{}", schema, table, e.getMessage());
                return null;
            }
        });
    }

    /**
     * 用已持久化的每表高水位初始化监控用的 lastCommittedScn。
     */
    private void initializeLastCommittedScn() {
        long max = 0L;
        for (Long scn : maxProcessedScnByTable.values()) {
            if (scn != null && scn > max) {
                max = scn;
            }
        }
        if (max > lastCommittedScn) {
            lastCommittedScn = max;
        }
    }

    /**
     * 返回当前最早活动事务的 START_SCN。
     *
     * <p>用于快照场景：快照只读取已提交数据，快照期间仍在运行的长事务在之后提交时，
     * 其 DML 可能早于快照一致 SCN。增量起点需要回退到该事务的起始 SCN，才能补放它的变更。</p>
     */
    public Long getOldestActiveTransactionStartScn() {
        try (Connection conn = DBUtils.getConnection(datasourceInfo)) {
            Set<Long> starts = activeTransactionStartScns(conn);
            if (starts == null || starts.isEmpty()) {
                return null;
            }
            long min = Long.MAX_VALUE;
            for (Long start : starts) {
                if (start != null && start > 0 && start < min) {
                    min = start;
                }
            }
            return min == Long.MAX_VALUE ? null : min;
        } catch (Exception e) {
            log.debug("读取快照期间活动事务 START_SCN 失败：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 计算固定时间重叠窗口的起始 SCN（当前时间回退 {@link #SAFETY_OVERLAP_MILLIS}）。
     * <p>无法计算时返回 {@code null}，退化为普通窗口推进。</p>
     */
    private Long safetyOverlapScn(Connection conn) {
        String sql =
            "SELECT TIMESTAMP_TO_SCN(SYSTIMESTAMP - NUMTODSINTERVAL(? / 1000, 'SECOND')) FROM DUAL";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, safetyOverlapMillis);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    long scn = rs.getLong(1);
                    return rs.wasNull() ? null : scn;
                }
            }
        } catch (SQLException e) {
            log.debug("计算安全重叠 SCN 失败，本轮不启用重叠窗口：{}", e.getMessage());
        }
        return null;
    }

    /**
     * 当前 PDB/实例中的活动事务 START_SCN 集合。
     *
     * <p>长事务未提交时，挖掘起点不能推进到该 SCN 之后，否则事务提交时其更早的 DML
     * 记录会被 LogMiner 的 STARTSCN 过滤掉。返回 {@code null} 表示当前无法读取
     * V$TRANSACTION（例如未授权），此时退化为普通行为。</p>
     */
    private Set<Long> activeTransactionStartScns(Connection conn) {
        if (activeTransactionTrackingUnavailable) {
            return null;
        }
        try {
            return queryActiveStarts(
                conn,
                "SELECT DISTINCT START_SCN FROM V$TRANSACTION WHERE CON_ID = SYS_CONTEXT('USERENV','CON_ID')"
            );
        } catch (SQLException e) {
            if (isMissingTransactionView(e)) {
                warnTransactionTrackingUnavailable(e);
                return null;
            }
            // Oracle 11g 等没有 CON_ID 列时退回不带 CON_ID 的查询
            try {
                return queryActiveStarts(conn, "SELECT DISTINCT START_SCN FROM V$TRANSACTION");
            } catch (SQLException fallback) {
                if (isMissingTransactionView(fallback)) {
                    warnTransactionTrackingUnavailable(fallback);
                } else {
                    log.debug("读取活动事务 START_SCN 失败，长事务保护本次跳过：{}", fallback.getMessage());
                }
                return null;
            }
        }
    }

    private Set<Long> queryActiveStarts(Connection conn, String sql) throws SQLException {
        Set<Long> starts = new LinkedHashSet<>();
        try (PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long startScn = rs.getLong(1);
                if (!rs.wasNull() && startScn > 0) {
                    starts.add(startScn);
                }
            }
        }
        return starts;
    }

    private boolean isMissingTransactionView(SQLException e) {
        // ORA-00942: table or view does not exist（多数情况是缺少 V_$TRANSACTION 授权）
        return e.getErrorCode() == 942;
    }

    private void warnTransactionTrackingUnavailable(SQLException e) {
        if (activeTransactionTrackingUnavailable) {
            return;
        }
        activeTransactionTrackingUnavailable = true;
        log.warn(
            "无法读取 V$TRANSACTION（{}），长事务位点保护未启用；请为采集账号执行：GRANT SELECT ON SYS.V_$TRANSACTION TO <采集账号>;",
            e.getMessage()
        );
    }

    /**
     * 启动前检查位点是否仍被归档/在线日志覆盖。
     * <p>中间缺口仍由 START_LOGMNR 的 ORA-01291 兜底，这里提前拦截最常见的“日志已过期”场景。</p>
     */
    private void ensureLogCoverage(Connection conn, long requiredScn) {
        if (requiredScn <= 0) {
            return;
        }
        String sql =
            "SELECT MIN(FIRST_CHANGE#) FROM (" +
            "SELECT FIRST_CHANGE# FROM V$ARCHIVED_LOG WHERE DELETED = 'NO' AND NAME IS NOT NULL " +
            "UNION ALL " +
            "SELECT FIRST_CHANGE# FROM V$LOG WHERE FIRST_CHANGE# IS NOT NULL)";
        try (PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                return;
            }
            long earliest = rs.getLong(1);
            if (rs.wasNull() || earliest <= 0) {
                return;
            }
            if (requiredScn < earliest) {
                throw new CdcMiningException(
                    "起始 SCN " +
                    requiredScn +
                    " 早于当前可用的最早日志 SCN " +
                    earliest +
                    "，位点对应的归档日志可能已被清理。请补充归档日志，或调整 startScn / 重新初始化同步。"
                );
            }
        } catch (CdcMiningException e) {
            throw e;
        } catch (SQLException e) {
            log.debug("检查归档日志覆盖范围失败，跳过预检查：{}", e.getMessage());
        }
    }

    /**
     * 是否为缺少日志文件（ORA-01291 / ORA-01292）。
     * <p>日志切换瞬间可能短暂出现，先重试；持续出现才按不可恢复错误失败。</p>
     */
    static boolean isMissingLogError(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException sqlException) {
                int code = sqlException.getErrorCode();
                if (code == 1291 || code == 1292) {
                    return true;
                }
                String message = sqlException.getMessage();
                if (message != null && (message.contains("ORA-01291") || message.contains("ORA-01292"))) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 判断 LogMiner 异常是否属于不可重试的致命错误。
     *
     * <ul>
     *   <li>ORA-01289：同一日志被重复注册（通常是归档日志存在多副本）；</li>
     *   <li>ORA-01291 / ORA-01292：缺少日志文件，通常是归档日志被清理；</li>
     *   <li>ORA-01341：大事务导致 LogMiner 内存不足；</li>
     *   <li>ORA-01280：LogMiner 系统错误。</li>
     * </ul>
     */
    static boolean isFatalMiningError(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException sqlException) {
                int code = sqlException.getErrorCode();
                if (code == 1289 || code == 1291 || code == 1292 || code == 1341 || code == 1280) {
                    return true;
                }
                String message = sqlException.getMessage();
                if (
                    message != null &&
                    (message.contains("ORA-01289") ||
                        message.contains("ORA-01291") ||
                        message.contains("ORA-01292") ||
                        message.contains("ORA-01341") ||
                        message.contains("ORA-01280"))
                ) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 计算本轮实际挖掘窗口的结束 SCN。
     *
     * <p>普通窗口超过上限时截断为一个批次；长事务回放必须包含事务起点到提交点，
     * 不能按 SCN 拆分，因此保持完整窗口。</p>
     */
    static long resolveWindowEnd(
        long windowStart,
        long currentScn,
        long maxWindowScnSpan,
        boolean longTransactionReplay
    ) {
        if (longTransactionReplay || maxWindowScnSpan <= 0 || windowStart > currentScn) {
            return currentScn;
        }
        if (currentScn - windowStart + 1 <= maxWindowScnSpan) {
            return currentScn;
        }
        return windowStart + maxWindowScnSpan - 1;
    }

    /**
     * 分批窗口处理成功后计算下一次窗口起点。
     *
     * <p>保留一半窗口跨度作为重叠，覆盖跨越批次边界的短事务；持续时间更长的事务
     * 由 V$TRANSACTION 活动事务跟踪在提交后重放。</p>
     */
    static long nextWindowStartAfterCappedWindow(long windowEnd, long minMiningStartScn, long maxWindowScnSpan) {
        long overlap = Math.max(1L, maxWindowScnSpan / 2);
        return Math.max(minMiningStartScn, windowEnd - overlap + 1);
    }

    /**
     * 计算一次连接失败后的连续失败次数。
     *
     * <p>只有本次连接期间真正完成过窗口（有推进）时才清零重试计数；仅在连接存活
     * 一段时间后断线并不代表已经恢复，否则每个“连接成功后查询超时”的循环都会
     * 重置计数，导致永远不会达到 {@code reconnectMaxAttempts}。</p>
     */
    static int nextFailedAttempts(int failedAttempts, boolean madeProgress) {
        return (madeProgress ? 0 : failedAttempts) + 1;
    }

    /**
     * 为表级查询异常补充表名和窗口上下文，同时保留原始 SQLState/错误码及 cause 链，
     * 使重连判定和错误分类仍能识别原始 Oracle 错误。
     */
    static SQLException withTableContext(
        SQLException error,
        String schema,
        String table,
        long windowStart,
        long windowEnd
    ) {
        return withContext(
            error,
            "挖掘表 " + schema + "." + table + " 失败（SCN 区间 [" + windowStart + ", " + windowEnd + "]）："
        );
    }

    /**
     * 为挖掘会话级异常补充 SCN 窗口上下文。
     */
    static SQLException withWindowContext(SQLException error, long windowStart, long windowEnd) {
        return withContext(error, "挖掘 SCN 区间 [" + windowStart + ", " + windowEnd + "] 失败：");
    }

    private static SQLException withContext(SQLException error, String prefix) {
        SQLException contextual = new SQLException(
            prefix + error.getMessage(),
            error.getSQLState(),
            error.getErrorCode(),
            error
        );
        if (error.getNextException() != null) {
            contextual.setNextException(error.getNextException());
        }
        return contextual;
    }

    public void setStartScn(Long startScn) {
        this.startScn = startScn;
    }

    /**
     * 设置安全恢复位点（低水位，SCN 包含）。
     */
    public void setResumeFromScn(Long resumeFromScn) {
        this.resumeFromScn = resumeFromScn;
    }

    /**
     * 设置每个源表已经处理到的最大提交 SCN（高水位）。
     */
    public void setMaxProcessedScnByTable(Map<String, Long> processedScnByTable) {
        this.maxProcessedScnByTable.clear();
        if (processedScnByTable != null) {
            for (Map.Entry<String, Long> entry : processedScnByTable.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    this.maxProcessedScnByTable.put(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    public Map<String, Long> getMaxProcessedScnByTable() {
        return new LinkedHashMap<>(maxProcessedScnByTable);
    }

    public Long getResumeFromScn() {
        return resumeFromScn;
    }

    /**
     * 返回采集覆盖的表范围（须先调用 {@link #prepare()}）。
     */
    public List<CdcSnapshotReader.TableRef> getTargetTables() {
        return new ArrayList<>(targetTables);
    }

    public long getLastCommittedScn() {
        return lastCommittedScn;
    }

    public boolean isRunning() {
        return running;
    }

    public void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        running = false;
        try {
            eventHandler.flush();
        } catch (Exception e) {
            log.warn("停止时刷新事件缓冲失败：{}", e.getMessage());
        }
        closeQuietly();
        log.info("Oracle LogMiner 采集器已停止");
    }

    /**
     * 设置连续重连失败的最大次数，超过后 {@link #start()} 抛出连接异常。
     */
    public void setReconnectMaxAttempts(int maxAttempts) {
        if (maxAttempts < 0) {
            throw new IllegalArgumentException("reconnectMaxAttempts 不能小于 0，当前值: " + maxAttempts);
        }
        this.reconnectMaxAttempts = maxAttempts;
    }

    /**
     * 设置两次重连之间的等待时间（毫秒），小于 0 时按 0 处理。
     */
    public void setReconnectIntervalMs(long intervalMs) {
        this.reconnectIntervalMs = Math.max(0L, intervalMs);
    }

    public int getReconnectMaxAttempts() {
        return reconnectMaxAttempts;
    }

    public long getReconnectIntervalMs() {
        return reconnectIntervalMs;
    }

    /**
     * 设置单个普通挖掘窗口允许的最大 SCN 跨度；0 表示不限制。
     *
     * <p>超限窗口会被拆成多个批次；长事务回放（必须覆盖事务整个生命周期）不分批。</p>
     */
    public void setMaxWindowScnSpan(long maxWindowScnSpan) {
        this.maxWindowScnSpan = maxWindowScnSpan <= 0 ? 0 : Math.max(2L, maxWindowScnSpan);
    }

    public long getMaxWindowScnSpan() {
        return maxWindowScnSpan;
    }

    public boolean isCollectDdl() {
        return collectDdl;
    }

    public void setCollectDdl(boolean collectDdl) {
        this.collectDdl = collectDdl;
    }

    /**
     * 一个挖掘窗口的处理结果。
     */
    private static final class MiningWindowResult {

        private long maxCommit;
        private final Map<String, Long> maxCommitByTable = new LinkedHashMap<>();
    }

    private void sleep() throws InterruptedException {
        Thread.sleep(Math.max(IDLE_SLEEP_MS, pollIntervalMs));
    }

    private void closeQuietly() {
        if (miningConnection != null) {
            try {
                miningConnection.close();
            } catch (Exception ignored) {
            }
            miningConnection = null;
        }
    }
}
