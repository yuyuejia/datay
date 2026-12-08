package com.data.datafusion.web.rest;

import com.data.datafusion.service.AssetTagService;
import com.data.datafusion.service.dto.AssetTagAssetPageDTO;
import com.data.datafusion.service.dto.AssetTagDTO;
import com.data.datafusion.service.dto.AssetTagSaveDTO;
import com.data.datafusion.service.dto.AssetTagValueBatchSaveDTO;
import com.data.datafusion.service.dto.AssetTagValueDTO;
import com.data.datafusion.service.dto.AssetTagValueSaveDTO;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * 资产标签维护接口。
 */
@RestController
@RequestMapping("/api/asset-tags")
public class AssetTagResource {

    private static final Logger LOG = LoggerFactory.getLogger(AssetTagResource.class);

    private static final String EDIT_AUTHORITIES =
        "hasAnyAuthority('ROLE_ADMIN','ROLE_TENANT_ADMIN','ROLE_ASSET_CATALOG_EDITOR')";

    private final AssetTagService tagService;

    public AssetTagResource(AssetTagService tagService) {
        this.tagService = tagService;
    }

    @GetMapping
    public ResponseEntity<List<AssetTagDTO>> list() {
        return ResponseEntity.ok(tagService.listTags());
    }

    @PostMapping
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<AssetTagDTO> create(@RequestBody AssetTagSaveDTO dto) {
        LOG.debug("REST request to create asset tag: {}", dto);
        return ResponseEntity.ok(tagService.createTag(dto));
    }

    @PutMapping("/{id}")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<AssetTagDTO> update(@PathVariable("id") String id, @RequestBody AssetTagSaveDTO dto) {
        return ResponseEntity.ok(tagService.updateTag(id, dto));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<Void> delete(@PathVariable("id") String id) {
        tagService.deleteTag(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/values")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<AssetTagValueDTO> createValue(
        @PathVariable("id") String id,
        @RequestBody AssetTagValueSaveDTO dto
    ) {
        return ResponseEntity.ok(tagService.createValue(id, dto));
    }

    @PostMapping("/{id}/values/batch")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<List<AssetTagValueDTO>> createValues(
        @PathVariable("id") String id,
        @RequestBody AssetTagValueBatchSaveDTO dto
    ) {
        return ResponseEntity.ok(tagService.createValues(id, dto));
    }

    @PutMapping("/{id}/values/{valueId}")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<AssetTagValueDTO> updateValue(
        @PathVariable("id") String id,
        @PathVariable("valueId") String valueId,
        @RequestBody AssetTagValueSaveDTO dto
    ) {
        return ResponseEntity.ok(tagService.updateValue(id, valueId, dto));
    }

    @DeleteMapping("/{id}/values/{valueId}")
    @PreAuthorize(EDIT_AUTHORITIES)
    public ResponseEntity<Void> deleteValue(
        @PathVariable("id") String id,
        @PathVariable("valueId") String valueId
    ) {
        tagService.deleteValue(id, valueId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/assets")
    public ResponseEntity<AssetTagAssetPageDTO> assets(
        @RequestParam(value = "tagId", required = false) String tagId,
        @RequestParam(value = "valueId", required = false) String valueId,
        @RequestParam(value = "page", defaultValue = "0") int page,
        @RequestParam(value = "size", defaultValue = "10") int size
    ) {
        return ResponseEntity.ok(tagService.listAssets(tagId, valueId, page, size));
    }
}
