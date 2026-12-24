package com.data.datafusion.service.cluster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.config.DeploymentProperties;
import com.data.datafusion.service.dto.cluster.ClusterNodeDTO;
import com.data.datafusion.service.dto.cluster.ClusterOverviewDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;

public class ClusterNodeRegistryTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    public void standaloneNodeIsOnlineMasterAndWorker() {
        DeploymentProperties properties = new DeploymentProperties();
        properties.setMode("standalone");
        ClusterNodeRegistry registry = new ClusterNodeRegistry(
            properties,
            null,
            null,
            objectMapper,
            "127.0.0.1:8080",
            5000,
            15000,
            1800000
        );
        try {
            registry.heartbeat();
            ClusterOverviewDTO overview = registry.getOverview();

            assertEquals("standalone", overview.getDeploymentMode());
            assertEquals("127.0.0.1:8080", overview.getCurrentNodeId());
            assertEquals(1, overview.getTotalNodes());
            assertEquals(1, overview.getOnlineNodes());
            assertEquals(1, overview.getMasterCount());
            assertEquals(1, overview.getOnlineMasterCount());
            assertEquals(1, overview.getWorkerCount());
            assertEquals(1, overview.getOnlineWorkerCount());
            assertEquals("127.0.0.1:8080", overview.getLeaderNodeId());
            ClusterNodeDTO node = overview.getNodes().get(0);
            assertEquals(ClusterNodeDTO.STATUS_ONLINE, node.getStatus());
            assertTrue(node.isStandalone());
            assertTrue(node.isLeader());
            assertTrue(node.getRoles().contains("standalone"));
        } finally {
            registry.shutdown();
        }
    }

    @Test
    public void nodeIsMarkedOfflineAfterHeartbeatTimeout() {
        DeploymentProperties properties = new DeploymentProperties();
        properties.setMode("standalone");
        ClusterNodeRegistry registry = new ClusterNodeRegistry(
            properties,
            null,
            null,
            objectMapper,
            "127.0.0.1:8080",
            5000,
            15000,
            1800000
        );
        try {
            registry.heartbeat();
            long now = System.currentTimeMillis();
            ClusterNodeDTO online = registry.getOverview(now).getNodes().get(0);
            assertEquals(ClusterNodeDTO.STATUS_ONLINE, online.getStatus());

            ClusterOverviewDTO offlineOverview = registry.getOverview(now + 20000);
            ClusterNodeDTO offline = offlineOverview.getNodes().get(0);
            assertEquals(ClusterNodeDTO.STATUS_OFFLINE, offline.getStatus());
            assertEquals(0, offlineOverview.getOnlineNodes());
            assertEquals(0, offlineOverview.getOnlineMasterCount());
            assertEquals(0, offlineOverview.getOnlineWorkerCount());
            assertEquals(null, offlineOverview.getLeaderNodeId());
        } finally {
            registry.shutdown();
        }
    }

    @Test
    public void masterAndWorkerNodesAreRegisteredThroughRedis() {
        Map<String, String> store = new ConcurrentHashMap<>();
        RedissonClient redissonClient = mock(RedissonClient.class);
        @SuppressWarnings("unchecked")
        RMap<String, String> nodeMap = mock(RMap.class);
        doReturn(nodeMap).when(redissonClient).getMap(ClusterNodeRegistry.REDIS_KEY);
        when(nodeMap.put(anyString(), anyString())).thenAnswer(invocation -> store.put(invocation.getArgument(0), invocation.getArgument(1)));
        when(nodeMap.readAllMap()).thenAnswer(invocation -> new HashMap<>(store));

        LeaderElection leaderElection = mock(LeaderElection.class);
        when(leaderElection.isMaster()).thenReturn(true);

        DeploymentProperties masterProperties = new DeploymentProperties();
        masterProperties.setMode("master");
        DeploymentProperties workerProperties = new DeploymentProperties();
        workerProperties.setMode("worker");

        ClusterNodeRegistry masterRegistry = new ClusterNodeRegistry(
            masterProperties,
            redissonClient,
            leaderElection,
            objectMapper,
            "10.0.0.1:8080",
            5000,
            15000,
            1800000
        );
        ClusterNodeRegistry workerRegistry = new ClusterNodeRegistry(
            workerProperties,
            redissonClient,
            leaderElection,
            objectMapper,
            "10.0.0.2:8080",
            5000,
            15000,
            1800000
        );
        try {
            masterRegistry.heartbeat();
            workerRegistry.heartbeat();

            ClusterOverviewDTO overview = workerRegistry.getOverview();
            assertEquals(2, overview.getTotalNodes());
            assertEquals(2, overview.getOnlineNodes());
            assertEquals(1, overview.getMasterCount());
            assertEquals(1, overview.getOnlineMasterCount());
            assertEquals(1, overview.getWorkerCount());
            assertEquals(1, overview.getOnlineWorkerCount());
            assertEquals("10.0.0.1:8080", overview.getLeaderNodeId());

            ClusterNodeDTO master = overview
                .getNodes()
                .stream()
                .filter(node -> "10.0.0.1:8080".equals(node.getNodeId()))
                .findFirst()
                .orElse(null);
            ClusterNodeDTO worker = overview
                .getNodes()
                .stream()
                .filter(node -> "10.0.0.2:8080".equals(node.getNodeId()))
                .findFirst()
                .orElse(null);
            assertNotNull(master);
            assertNotNull(worker);
            assertTrue(master.isLeader());
            assertFalse(worker.isLeader());
            assertEquals(ClusterNodeDTO.STATUS_ONLINE, master.getStatus());
            assertEquals(ClusterNodeDTO.STATUS_ONLINE, worker.getStatus());
        } finally {
            workerRegistry.shutdown();
            masterRegistry.shutdown();
        }
    }
}
