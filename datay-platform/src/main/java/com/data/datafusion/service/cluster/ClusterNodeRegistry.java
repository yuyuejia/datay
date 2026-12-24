package com.data.datafusion.service.cluster;

import com.data.datafusion.config.DeploymentProperties;
import com.data.datafusion.service.dto.cluster.ClusterNodeDTO;
import com.data.datafusion.service.dto.cluster.ClusterOverviewDTO;
import com.data.datafusion.service.jobevent.StartJobEventHandler;
import com.data.datafusion.util.WorkerNodeAddress;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 集群节点注册表：各节点定时上报心跳，集群管理页面据此展示 master / worker 状态。
 *
 * <p>集群模式（master / worker）下节点信息写入 Redis Hash {@value #REDIS_KEY}，
 * 任意节点都可以读取完整集群视图；心跳超时的节点保留一段时间并标记为 {@code OFFLINE}，
 * 超过保留时间后清理。standalone 单机模式不依赖 Redis，仅在进程内保存本机节点信息。</p>
 */
@Component
public class ClusterNodeRegistry {

    private static final Logger log = LoggerFactory.getLogger(ClusterNodeRegistry.class);

    public static final String REDIS_KEY = "datafusion:cluster:nodes";

    /** 每多少次心跳清理一次过期节点，避免每次心跳都全量扫描。 */
    private static final int PRUNE_EVERY_HEARTBEATS = 12;

    private final DeploymentProperties deploymentProperties;

    private final RedissonClient redissonClient;

    private final LeaderElection leaderElection;

    private final ObjectMapper objectMapper;

    private final String nodeId;

    private final long heartbeatIntervalMs;

    private final long offlineTimeoutMs;

    private final long retentionMs;

    private final long startedAt = System.currentTimeMillis();

    private final AtomicLong heartbeatCount = new AtomicLong();

    private final AtomicBoolean redisFailureLogged = new AtomicBoolean(false);

    private volatile ClusterNodeDTO localNode;

    private volatile ScheduledExecutorService scheduler;

    @Autowired
    public ClusterNodeRegistry(
        DeploymentProperties deploymentProperties,
        ObjectProvider<RedissonClient> redissonClientProvider,
        ObjectProvider<LeaderElection> leaderElectionProvider,
        ObjectMapper objectMapper,
        @Value("${development.cluster.heartbeat-interval-ms:5000}") long heartbeatIntervalMs,
        @Value("${development.cluster.offline-timeout-ms:15000}") long offlineTimeoutMs,
        @Value("${development.cluster.retention-ms:1800000}") long retentionMs
    ) {
        this(
            deploymentProperties,
            redissonClientProvider == null ? null : redissonClientProvider.getIfAvailable(),
            leaderElectionProvider == null ? null : leaderElectionProvider.getIfAvailable(),
            objectMapper,
            WorkerNodeAddress.currentExecNode(),
            heartbeatIntervalMs,
            offlineTimeoutMs,
            retentionMs
        );
    }

    ClusterNodeRegistry(
        DeploymentProperties deploymentProperties,
        RedissonClient redissonClient,
        LeaderElection leaderElection,
        ObjectMapper objectMapper,
        String nodeId,
        long heartbeatIntervalMs,
        long offlineTimeoutMs,
        long retentionMs
    ) {
        this.deploymentProperties = deploymentProperties;
        this.redissonClient = redissonClient;
        this.leaderElection = leaderElection;
        this.objectMapper = objectMapper;
        this.nodeId = nodeId;
        this.heartbeatIntervalMs = Math.max(500L, heartbeatIntervalMs);
        this.offlineTimeoutMs = Math.max(1000L, offlineTimeoutMs);
        this.retentionMs = Math.max(this.offlineTimeoutMs, retentionMs);
    }

    @PostConstruct
    public void start() {
        heartbeat();
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "cluster-node-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        scheduler = executor;
        executor.scheduleWithFixedDelay(
            this::safeHeartbeat,
            heartbeatIntervalMs,
            heartbeatIntervalMs,
            TimeUnit.MILLISECONDS
        );
        log.info(
            "集群节点心跳已启动: nodeId={}, roles={}, interval={}ms, offlineTimeout={}ms, redis={}",
            nodeId,
            deploymentProperties.getRoles(),
            heartbeatIntervalMs,
            offlineTimeoutMs,
            redissonClient != null
        );
    }

    @PreDestroy
    public void shutdown() {
        ScheduledExecutorService executor = scheduler;
        scheduler = null;
        if (executor != null) {
            executor.shutdownNow();
        }
        localNode = null;
        if (redissonClient != null) {
            try {
                redissonClient.getMap(REDIS_KEY).remove(nodeId);
            } catch (Exception e) {
                log.debug("节点关闭时移除集群注册信息失败: nodeId={}", nodeId, e);
            }
        }
    }

    /**
     * 上报一次本节点心跳。异常不会抛出，避免调度线程终止。
     */
    public void safeHeartbeat() {
        try {
            heartbeat();
        } catch (Exception e) {
            log.warn("集群节点心跳上报失败: nodeId={}", nodeId, e);
        }
    }

    /**
     * 采集本节点运行指标并写入注册表。
     */
    public void heartbeat() {
        long now = System.currentTimeMillis();
        ClusterNodeDTO node = new ClusterNodeDTO();
        node.setNodeId(nodeId);
        node.setAddress(WorkerNodeAddress.currentExecNode());
        node.setRoles(new ArrayList<>(deploymentProperties.getRoles()));
        node.setStandalone(deploymentProperties.hasRole(DeploymentProperties.MODE_STANDALONE));
        node.setLeader(resolveLeader());
        node.setStatus(ClusterNodeDTO.STATUS_ONLINE);
        node.setStartedAt(startedAt);
        node.setLastHeartbeat(now);
        fillRuntimeMetrics(node);

        localNode = node;

        if (redissonClient == null) {
            return;
        }
        try {
            RMap<String, String> nodes = redissonClient.getMap(REDIS_KEY);
            nodes.put(nodeId, objectMapper.writeValueAsString(node));
            redisFailureLogged.set(false);
            if (heartbeatCount.incrementAndGet() % PRUNE_EVERY_HEARTBEATS == 0) {
                pruneStale(nodes, now);
            }
        } catch (Exception e) {
            if (redisFailureLogged.compareAndSet(false, true)) {
                log.warn("写入集群节点心跳到 Redis 失败: nodeId={}, key={}", nodeId, REDIS_KEY, e);
            } else {
                log.debug("写入集群节点心跳到 Redis 失败: nodeId={}", nodeId, e);
            }
        }
    }

    /**
     * 查询集群概览与所有节点状态。Redis 不可用时至少返回本机节点信息。
     */
    public ClusterOverviewDTO getOverview() {
        return getOverview(System.currentTimeMillis());
    }

    ClusterOverviewDTO getOverview(long now) {
        Map<String, ClusterNodeDTO> collected = new LinkedHashMap<>();

        if (redissonClient != null) {
            try {
                RMap<String, String> nodes = redissonClient.getMap(REDIS_KEY);
                Map<String, String> rawNodes = nodes.readAllMap();
                if (rawNodes != null) {
                    for (Map.Entry<String, String> entry : rawNodes.entrySet()) {
                        ClusterNodeDTO node = parseNode(entry.getValue());
                        if (node != null && node.getNodeId() != null) {
                            collected.put(node.getNodeId(), node);
                        }
                    }
                }
                redisFailureLogged.set(false);
            } catch (Exception e) {
                if (redisFailureLogged.compareAndSet(false, true)) {
                    log.warn("从 Redis 读取集群节点失败，仅返回本机状态: key={}", REDIS_KEY, e);
                }
            }
        }

        ClusterNodeDTO local = localNode;
        if (local != null) {
            collected.put(local.getNodeId(), local.copy());
        }

        List<ClusterNodeDTO> result = new ArrayList<>();
        for (ClusterNodeDTO node : collected.values()) {
            long age = now - node.getLastHeartbeat();
            boolean isSelf = nodeId.equals(node.getNodeId());
            if (!isSelf && age > retentionMs) {
                continue;
            }
            node.setStatus(age <= offlineTimeoutMs ? ClusterNodeDTO.STATUS_ONLINE : ClusterNodeDTO.STATUS_OFFLINE);
            result.add(node);
        }
        result.sort(
            Comparator.comparing((ClusterNodeDTO node) -> isMasterNode(node) ? 0 : 1)
                .thenComparing(node -> node.isStandalone() ? 0 : 1)
                .thenComparing(node -> node.getNodeId() == null ? "" : node.getNodeId())
        );

        ClusterOverviewDTO overview = new ClusterOverviewDTO();
        overview.setDeploymentMode(deploymentProperties.getMode());
        overview.setCurrentNodeId(nodeId);
        overview.setGeneratedAt(now);
        overview.setNodes(result);

        int onlineNodes = 0;
        int masterCount = 0;
        int onlineMasterCount = 0;
        int workerCount = 0;
        int onlineWorkerCount = 0;
        String leaderNodeId = null;
        for (ClusterNodeDTO node : result) {
            boolean online = ClusterNodeDTO.STATUS_ONLINE.equals(node.getStatus());
            if (online) {
                onlineNodes++;
            }
            if (isMasterNode(node)) {
                masterCount++;
                if (online) {
                    onlineMasterCount++;
                }
            }
            if (isWorkerNode(node)) {
                workerCount++;
                if (online) {
                    onlineWorkerCount++;
                }
            }
            if (online && node.isLeader() && leaderNodeId == null) {
                leaderNodeId = node.getNodeId();
            }
        }
        overview.setTotalNodes(result.size());
        overview.setOnlineNodes(onlineNodes);
        overview.setMasterCount(masterCount);
        overview.setOnlineMasterCount(onlineMasterCount);
        overview.setWorkerCount(workerCount);
        overview.setOnlineWorkerCount(onlineWorkerCount);
        overview.setLeaderNodeId(leaderNodeId);
        return overview;
    }

    public String getNodeId() {
        return nodeId;
    }

    private boolean resolveLeader() {
        if (!deploymentProperties.isSchedulerEnabled()) {
            return false;
        }
        if (!deploymentProperties.isClusterMode()) {
            // 单机部署自身承担调度职责
            return true;
        }
        LeaderElection election = leaderElection;
        try {
            return election != null && election.isMaster();
        } catch (Exception e) {
            log.debug("读取 Leader 状态失败: {}", e.getMessage());
            return false;
        }
    }

    private void fillRuntimeMetrics(ClusterNodeDTO node) {
        StartJobEventHandler.WorkerRuntimeStats stats = StartJobEventHandler.runtimeStats();
        node.setRunningTasks(stats.runningTasks());
        node.setActiveThreads(stats.activeThreads());
        node.setThreadCount(stats.threadCount());
        node.setQueueSize(stats.queueSize());
        node.setQueueCapacity(stats.queueCapacity());

        double load = -1d;
        try {
            OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
            double value = os.getSystemLoadAverage();
            if (!Double.isNaN(value) && value >= 0) {
                load = value;
            }
        } catch (Exception e) {
            log.debug("读取系统负载失败: {}", e.getMessage());
        }
        node.setSystemLoad(load);

        Runtime runtime = Runtime.getRuntime();
        node.setMemoryUsedBytes(Math.max(0L, runtime.totalMemory() - runtime.freeMemory()));
        node.setMemoryMaxBytes(Math.max(0L, runtime.maxMemory()));
    }

    private ClusterNodeDTO parseNode(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, ClusterNodeDTO.class);
        } catch (Exception e) {
            log.debug("忽略无法解析的集群节点记录: {}", e.getMessage());
            return null;
        }
    }

    private void pruneStale(RMap<String, String> nodes, long now) {
        try {
            Map<String, String> rawNodes = nodes.readAllMap();
            if (rawNodes == null) {
                return;
            }
            for (Map.Entry<String, String> entry : rawNodes.entrySet()) {
                ClusterNodeDTO node = parseNode(entry.getValue());
                if (node == null || now - node.getLastHeartbeat() > retentionMs) {
                    nodes.remove(entry.getKey());
                }
            }
        } catch (Exception e) {
            log.debug("清理过期集群节点失败: {}", e.getMessage());
        }
    }

    public static boolean isMasterNode(ClusterNodeDTO node) {
        return hasRole(node, DeploymentProperties.MODE_MASTER) || hasRole(node, DeploymentProperties.MODE_STANDALONE);
    }

    public static boolean isWorkerNode(ClusterNodeDTO node) {
        return hasRole(node, DeploymentProperties.MODE_WORKER) || hasRole(node, DeploymentProperties.MODE_STANDALONE);
    }

    private static boolean hasRole(ClusterNodeDTO node, String role) {
        return node != null && node.getRoles() != null && node.getRoles().contains(role);
    }
}
