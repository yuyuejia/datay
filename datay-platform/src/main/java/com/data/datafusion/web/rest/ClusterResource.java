package com.data.datafusion.web.rest;

import com.data.datafusion.service.cluster.ClusterNodeRegistry;
import com.data.datafusion.service.dto.cluster.ClusterOverviewDTO;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 集群管理接口：查看 master / worker 节点状态。
 */
@RestController
@RequestMapping("/api/admin/cluster")
public class ClusterResource {

    private final ClusterNodeRegistry clusterNodeRegistry;

    public ClusterResource(ClusterNodeRegistry clusterNodeRegistry) {
        this.clusterNodeRegistry = clusterNodeRegistry;
    }

    /**
     * {@code GET /api/admin/cluster/nodes} : 获取集群概览与节点列表。
     */
    @GetMapping("/nodes")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<ClusterOverviewDTO> nodes() {
        return ResponseEntity.ok(clusterNodeRegistry.getOverview());
    }
}
