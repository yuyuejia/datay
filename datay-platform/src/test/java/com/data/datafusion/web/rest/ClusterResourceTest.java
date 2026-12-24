package com.data.datafusion.web.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.service.cluster.ClusterNodeRegistry;
import com.data.datafusion.service.dto.cluster.ClusterNodeDTO;
import com.data.datafusion.service.dto.cluster.ClusterOverviewDTO;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

public class ClusterResourceTest {

    @Test
    public void nodesReturnsOverviewFromRegistry() {
        ClusterNodeRegistry registry = mock(ClusterNodeRegistry.class);
        ClusterOverviewDTO overview = new ClusterOverviewDTO();
        overview.setDeploymentMode("master,worker");
        ClusterNodeDTO node = new ClusterNodeDTO();
        node.setNodeId("127.0.0.1:8080");
        node.setStatus(ClusterNodeDTO.STATUS_ONLINE);
        overview.setNodes(List.of(node));
        when(registry.getOverview()).thenReturn(overview);

        ClusterResource resource = new ClusterResource(registry);
        ResponseEntity<ClusterOverviewDTO> response = resource.nodes();

        assertNotNull(response.getBody());
        assertEquals(200, response.getStatusCode().value());
        assertEquals("master,worker", response.getBody().getDeploymentMode());
        assertEquals(1, response.getBody().getNodes().size());
    }
}
