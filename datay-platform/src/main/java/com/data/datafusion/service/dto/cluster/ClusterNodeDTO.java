package com.data.datafusion.service.dto.cluster;

import java.util.ArrayList;
import java.util.List;

/**
 * 集群节点信息，既作为心跳注册表存储结构，也作为集群管理页面的返回结构。
 */
public class ClusterNodeDTO {

    public static final String STATUS_ONLINE = "ONLINE";
    public static final String STATUS_OFFLINE = "OFFLINE";

    /** 节点唯一标识，默认 host:port */
    private String nodeId;

    /** 节点地址 host:port */
    private String address;

    /** 部署角色：standalone / master / worker */
    private List<String> roles = new ArrayList<>();

    /** 是否单机部署节点 */
    private boolean standalone;

    /** 是否为当前主 Master（单机节点固定为 true） */
    private boolean leader;

    /** 在线状态：ONLINE / OFFLINE，查询时根据心跳时间实时计算 */
    private String status;

    /** 进程启动时间（毫秒时间戳） */
    private long startedAt;

    /** 最近一次心跳时间（毫秒时间戳） */
    private long lastHeartbeat;

    /** 正在执行的任务数 */
    private int runningTasks;

    /** 活跃执行线程数 */
    private int activeThreads;

    /** 配置的执行线程数上限 */
    private int threadCount;

    /** 当前排队任务数 */
    private int queueSize;

    /** 配置的队列容量 */
    private int queueCapacity;

    /** 系统最近 1 分钟平均负载，无法获取时为 -1 */
    private double systemLoad;

    /** JVM 已使用内存（字节） */
    private long memoryUsedBytes;

    /** JVM 最大可用内存（字节） */
    private long memoryMaxBytes;

    public ClusterNodeDTO copy() {
        ClusterNodeDTO copy = new ClusterNodeDTO();
        copy.setNodeId(nodeId);
        copy.setAddress(address);
        copy.setRoles(roles == null ? new ArrayList<>() : new ArrayList<>(roles));
        copy.setStandalone(standalone);
        copy.setLeader(leader);
        copy.setStatus(status);
        copy.setStartedAt(startedAt);
        copy.setLastHeartbeat(lastHeartbeat);
        copy.setRunningTasks(runningTasks);
        copy.setActiveThreads(activeThreads);
        copy.setThreadCount(threadCount);
        copy.setQueueSize(queueSize);
        copy.setQueueCapacity(queueCapacity);
        copy.setSystemLoad(systemLoad);
        copy.setMemoryUsedBytes(memoryUsedBytes);
        copy.setMemoryMaxBytes(memoryMaxBytes);
        return copy;
    }

    public String getNodeId() {
        return nodeId;
    }

    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }

    public List<String> getRoles() {
        return roles;
    }

    public void setRoles(List<String> roles) {
        this.roles = roles == null ? new ArrayList<>() : roles;
    }

    public boolean isStandalone() {
        return standalone;
    }

    public void setStandalone(boolean standalone) {
        this.standalone = standalone;
    }

    public boolean isLeader() {
        return leader;
    }

    public void setLeader(boolean leader) {
        this.leader = leader;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public long getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(long startedAt) {
        this.startedAt = startedAt;
    }

    public long getLastHeartbeat() {
        return lastHeartbeat;
    }

    public void setLastHeartbeat(long lastHeartbeat) {
        this.lastHeartbeat = lastHeartbeat;
    }

    public int getRunningTasks() {
        return runningTasks;
    }

    public void setRunningTasks(int runningTasks) {
        this.runningTasks = runningTasks;
    }

    public int getActiveThreads() {
        return activeThreads;
    }

    public void setActiveThreads(int activeThreads) {
        this.activeThreads = activeThreads;
    }

    public int getThreadCount() {
        return threadCount;
    }

    public void setThreadCount(int threadCount) {
        this.threadCount = threadCount;
    }

    public int getQueueSize() {
        return queueSize;
    }

    public void setQueueSize(int queueSize) {
        this.queueSize = queueSize;
    }

    public int getQueueCapacity() {
        return queueCapacity;
    }

    public void setQueueCapacity(int queueCapacity) {
        this.queueCapacity = queueCapacity;
    }

    public double getSystemLoad() {
        return systemLoad;
    }

    public void setSystemLoad(double systemLoad) {
        this.systemLoad = systemLoad;
    }

    public long getMemoryUsedBytes() {
        return memoryUsedBytes;
    }

    public void setMemoryUsedBytes(long memoryUsedBytes) {
        this.memoryUsedBytes = memoryUsedBytes;
    }

    public long getMemoryMaxBytes() {
        return memoryMaxBytes;
    }

    public void setMemoryMaxBytes(long memoryMaxBytes) {
        this.memoryMaxBytes = memoryMaxBytes;
    }
}
