package com.data.datafusion.web.rest;

import com.data.datafusion.service.AssetCatalogAttributeService;
import com.data.datafusion.service.AssetCatalogDirectoryService;
import com.data.datafusion.service.AssetCatalogMountService;
import com.data.datafusion.service.AssetCatalogService;
import com.data.datafusion.service.AssetCatalogTechnicalService;
import com.data.datafusion.service.TenantUserOptionService;
import com.data.datafusion.service.dto.AssetCatalogAssetDetailDTO;
import com.data.datafusion.service.dto.AssetCatalogAttributeDTO;
import com.data.datafusion.service.dto.AssetCatalogDirectoryDTO;
import com.data.datafusion.service.dto.AssetCatalogMetaDTO;
import com.data.datafusion.service.dto.AssetCatalogMountDTO;
import com.data.datafusion.service.dto.AssetCatalogMountRequest;
import com.data.datafusion.service.dto.AssetCatalogTreeNodeDTO;
import com.data.datafusion.service.dto.DataQualityTaskDTO;
import com.data.datafusion.service.dto.TenantUserOptionDTO;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * 资产目录接口：技术视角、业务视角、管理属性。
 */
@RestController
@RequestMapping("/api/asset-catalog")
public class AssetCatalogResource {

    private static final Logger LOG = LoggerFactory.getLogger(AssetCatalogResource.class);

    private static final String EDIT_AUTHORITIES =
        "hasAnyAuthority('ROLE_ADMIN','ROLE_TENANT_ADMIN','ROLE_ASSET_CATALOG_EDITOR')";

    private final AssetCatalogTechnicalService technicalService;
    private final AssetCatalogDirectoryService directoryService;
    private final AssetCatalogMountService mountService;
    private final AssetCatalogAttributeService attributeService;
    private final AssetCatalogService assetCatalogService;

    private final TenantUserOptionService tenantUserOptionService;

    public AssetCatalogResource(
        AssetCatalogTechnicalService technicalService,
        AssetCatalogDirectoryService directoryService,
        AssetCatalogMountService mountService,
        AssetCatalogAttributeService attributeService,
        AssetCatalogService assetCatalogService,
        TenantUserOptionService tenantUserOptionService
    ) {
        this.technicalService = technicalService;
        this.directoryService = directoryService;
        this.mountService = mountService;
        this.attributeService = attributeService;
        this.assetCatalogService = assetCatalogService;
        this.tenantUserOptionService = tenantUserOptionService;
    }

    @GetMapping("/meta")
    public ResponseEntity<AssetCatalogMetaDTO> meta() {
        return ResponseEntity.ok(technicalService.meta());
    }

    /**
     * 当前租户用户候选，用于负责人 / 数据责任人选择。
     */
    @GetMapping("/user-options")
    public ResponseEntity<List<TenantUserOptionDTO>> userOptions() {
        return ResponseEntity.ok(tenantUserOptionService.listCurrentTenantUsers());
    }

    @GetMapping("/technical/children")
    public ResponseEntity<List<AssetCatalogTreeNodeDTO>> technicalChildren(
        @RequestParam(value = "nodeKey", required = false, defaultValue = "root") String nodeKey,
        @RequestParam(value = "keyword", required = false) String keyword,
        @RequestParam(value = "limit", required = false) Integer limit
    ) {
        return ResponseEntity.ok(technicalService.children(nodeKey, keyword, limit));
    }

    @GetMapping("/assets/{nodeId:.+}")
    public ResponseEntity<AssetCatalogAssetDetailDTO> detail(@PathVariable("nodeId") String nodeId) {
        try {
            return ResponseEntity.ok(assetCatalogService.detail(nodeId));
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage(), e);
        }
    }

    @GetMapping("/assets/{nodeId:.+}/attributes")
    public ResponseEntity<AssetCatalogAttributeDTO> attributes(@PathVariable("nodeId") String nodeId) {
        return ResponseEntity.ok(attributeService.get(nodeId));
    }

    @GetMapping("/assets/{nodeId:.+}/quality")
    public ResponseEntity<List<DataQualityTaskDTO>> quality(@PathVariable("nodeId") String nodeId) {
        try {
            return ResponseEntity.ok(assetCatalogService.quality(nodeId));
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage(), e);
        }
    }

    @PutMapping("/assets/{nodeId:.+}/attributes")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<AssetCatalogAttributeDTO> saveAttributes(
        @PathVariable("nodeId") String nodeId,
        @RequestBody AssetCatalogAttributeDTO dto
    ) {
        LOG.debug("REST request to save asset catalog attributes: {}", nodeId);
        return ResponseEntity.ok(attributeService.save(nodeId, dto));
    }

    @GetMapping("/business/tree")
    public ResponseEntity<List<AssetCatalogTreeNodeDTO>> businessTree() {
        return ResponseEntity.ok(directoryService.tree());
    }

    @GetMapping("/business/directories")
    public ResponseEntity<List<AssetCatalogDirectoryDTO>> directories() {
        return ResponseEntity.ok(directoryService.findAll());
    }

    @PostMapping("/business/directories")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<AssetCatalogDirectoryDTO> createDirectory(@RequestBody AssetCatalogDirectoryDTO dto) {
        LOG.debug("REST request to create asset catalog directory: {}", dto);
        return ResponseEntity.ok(directoryService.save(dto));
    }

    @PutMapping("/business/directories/{id}")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<AssetCatalogDirectoryDTO> updateDirectory(
        @PathVariable("id") String id,
        @RequestBody AssetCatalogDirectoryDTO dto
    ) {
        dto.setId(id);
        return ResponseEntity.ok(directoryService.update(dto));
    }

    @PutMapping("/business/directories/{id}/move")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<AssetCatalogDirectoryDTO> moveDirectory(
        @PathVariable("id") String id,
        @RequestParam(value = "parentId", required = false) String parentId,
        @RequestParam(value = "sortOrder", required = false) Integer sortOrder
    ) {
        return ResponseEntity.ok(directoryService.move(id, parentId, sortOrder));
    }

    @DeleteMapping("/business/directories/{id}")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<Void> deleteDirectory(@PathVariable("id") String id) {
        directoryService.delete(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/business/mounts")
    public ResponseEntity<List<AssetCatalogMountDTO>> mounts(
        @RequestParam(value = "directoryId", required = false) String directoryId
    ) {
        return ResponseEntity.ok(mountService.listByDirectory(directoryId));
    }

    @PostMapping("/business/mounts")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<List<AssetCatalogMountDTO>> mount(
        @RequestParam(value = "directoryId", required = false) String directoryId,
        @RequestBody List<AssetCatalogMountRequest> requests
    ) {
        LOG.debug("REST request to mount assets to directory: {}", directoryId);
        return ResponseEntity.ok(mountService.mount(directoryId, requests));
    }

    @PutMapping("/business/mounts/{mountId}/move")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<AssetCatalogMountDTO> moveMount(
        @PathVariable("mountId") String mountId,
        @RequestParam(value = "directoryId", required = false) String directoryId,
        @RequestParam(value = "sortOrder", required = false) Integer sortOrder
    ) {
        return ResponseEntity.ok(mountService.move(mountId, directoryId, sortOrder));
    }

    @DeleteMapping("/business/mounts/{mountId}")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<Void> unmount(@PathVariable("mountId") String mountId) {
        mountService.unmount(mountId);
        return ResponseEntity.noContent().build();
    }
}
