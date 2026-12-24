package com.data.datafusion.service.dto.cluster;

import java.util.ArrayList;
import java.util.List;

/**
 * 集群概览与节点列表。
 */
public class ClusterOverviewDTO {

    /** 当前部署模式，如 standalone / master / worker / master,worker */
    private String deploymentMode;

    /** 当前响应请求的节点标识 */
    private String currentNodeId;

    /** 生成时间（毫秒时间戳） */
    private long generatedAt;

    private int totalNodes;

    private int onlineNodes;

    private int masterCount;

    private int onlineMasterCount;

    private int workerCount;

    private int onlineWorkerCount;

    /** 当前主 Master 节点标识，无 Leader 时为 null */
    private String leaderNodeId;

    private List<ClusterNodeDTO> nodes = new ArrayList<>();

    public String getDeploymentMode() {
        return deploymentMode;
    }

    public void setDeploymentMode(String deploymentMode) {
        this.deploymentMode = deploymentMode;
    }

    public String getCurrentNodeId() {
        return currentNodeId;
    }

    public void setCurrentNodeId(String currentNodeId) {
        this.currentNodeId = currentNodeId;
    }

    public long getGeneratedAt() {
        return generatedAt;
    }

    public void setGeneratedAt(long generatedAt) {
        this.generatedAt = generatedAt;
    }

    public int getTotalNodes() {
        return totalNodes;
    }

    public void setTotalNodes(int totalNodes) {
        this.totalNodes = totalNodes;
    }

    public int getOnlineNodes() {
        return onlineNodes;
    }

    public void setOnlineNodes(int onlineNodes) {
        this.onlineNodes = onlineNodes;
    }

    public int getMasterCount() {
        return masterCount;
    }

    public void setMasterCount(int masterCount) {
        this.masterCount = masterCount;
    }

    public int getOnlineMasterCount() {
        return onlineMasterCount;
    }

    public void setOnlineMasterCount(int onlineMasterCount) {
        this.onlineMasterCount = onlineMasterCount;
    }

    public int getWorkerCount() {
        return workerCount;
    }

    public void setWorkerCount(int workerCount) {
        this.workerCount = workerCount;
    }

    public int getOnlineWorkerCount() {
        return onlineWorkerCount;
    }

    public void setOnlineWorkerCount(int onlineWorkerCount) {
        this.onlineWorkerCount = onlineWorkerCount;
    }

    public String getLeaderNodeId() {
        return leaderNodeId;
    }

    public void setLeaderNodeId(String leaderNodeId) {
        this.leaderNodeId = leaderNodeId;
    }

    public List<ClusterNodeDTO> getNodes() {
        return nodes;
    }

    public void setNodes(List<ClusterNodeDTO> nodes) {
        this.nodes = nodes == null ? new ArrayList<>() : nodes;
    }
}
