package com.data.datafusion.service;

import com.data.datafusion.domain.AssetCatalogAttribute;
import com.data.datafusion.repository.AssetCatalogAttributeRepository;
import com.data.datafusion.security.SecurityUtils;
import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.AssetCatalogAttributeDTO;
import com.data.datafusion.service.dto.AssetTagAssignmentDTO;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import com.data.datafusion.service.mapper.AssetCatalogAttributeMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 资产管理属性服务。
 */
@Service
@Transactional
public class AssetCatalogAttributeService {

    private static final Logger LOG = LoggerFactory.getLogger(AssetCatalogAttributeService.class);

    private static final Set<String> SECURITY_LEVELS = Set.of("PUBLIC", "INTERNAL", "CONFIDENTIAL", "SECRET");
    private static final Set<String> LIFECYCLE_STATUSES = Set.of(
        "DRAFT",
        "ACTIVE",
        "MAINTENANCE",
        "DEPRECATED",
        "ARCHIVED"
    );

    private final AssetCatalogAttributeRepository attributeRepository;
    private final AssetCatalogAttributeMapper attributeMapper;
    private final DataMapQueryService dataMapQueryService;
    private final ObjectMapper objectMapper;
    private final AssetTagService assetTagService;

    public AssetCatalogAttributeService(
        AssetCatalogAttributeRepository attributeRepository,
        AssetCatalogAttributeMapper attributeMapper,
        DataMapQueryService dataMapQueryService,
        ObjectMapper objectMapper,
        AssetTagService assetTagService
    ) {
        this.attributeRepository = attributeRepository;
        this.attributeMapper = attributeMapper;
        this.dataMapQueryService = dataMapQueryService;
        this.objectMapper = objectMapper;
        this.assetTagService = assetTagService;
    }

    @Transactional(readOnly = true)
    public AssetCatalogAttributeDTO get(String assetNodeId) {
        AssetCatalogAttributeDTO dto = attributeRepository
            .findFirstByAssetNodeId(assetNodeId)
            .map(attributeMapper::toDto)
            .orElseGet(() -> defaultDto(assetNodeId));
        populateTags(dto);
        return dto;
    }

    public AssetCatalogAttributeDTO save(String assetNodeId, AssetCatalogAttributeDTO dto) {
        DataMapNodeDTO node = dataMapQueryService
            .findNode(assetNodeId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在: " + assetNodeId));

        validateEnum(dto.getSecurityLevel(), SECURITY_LEVELS, "密级");
        validateEnum(dto.getLifecycleStatus(), LIFECYCLE_STATUSES, "生命周期状态");
        validateJson(dto.getTags(), true, "标签");
        validateJson(dto.getCustomAttributes(), false, "自定义属性");

        AssetCatalogAttribute entity = attributeRepository.findFirstByAssetNodeId(assetNodeId).orElseGet(AssetCatalogAttribute::new);
        boolean created = entity.getId() == null;
        entity.setAssetNodeId(assetNodeId);
        entity.setAssetType(firstNonBlank(dto.getAssetType(), node.type()));
        entity.setOwner(trimToNull(dto.getOwner()));
        entity.setSteward(trimToNull(dto.getSteward()));
        entity.setDescription(trimToNull(dto.getDescription()));
        entity.setBusinessDefinition(trimToNull(dto.getBusinessDefinition()));
        entity.setTags(trimToNull(dto.getTags()));
        entity.setSecurityLevel(normalizeEnum(dto.getSecurityLevel()));
        entity.setLifecycleStatus(normalizeEnum(dto.getLifecycleStatus()));
        entity.setCustomAttributes(trimToNull(dto.getCustomAttributes()));
        entity.setUpdateBy(SecurityUtils.getCurrentUserLogin().orElse("system"));
        ZonedDateTime now = ZonedDateTime.now();
        if (created) {
            entity.setCreateTime(now);
        }
        entity.setUpdateTime(now);
        AssetCatalogAttributeDTO saved = attributeMapper.toDto(attributeRepository.save(entity));
        assetTagService.replaceAssetAssignments(assetNodeId, entity.getAssetType(), dto.getTagValueIds());
        populateTags(saved);
        LOG.debug("保存资产 {} 的管理属性", assetNodeId);
        return saved;
    }

    private void populateTags(AssetCatalogAttributeDTO dto) {
        if (dto.getAssetNodeId() == null || dto.getAssetNodeId().isBlank()) {
            dto.setTagAssignments(List.of());
            dto.setTagValueIds(List.of());
            return;
        }
        List<AssetTagAssignmentDTO> assignments = assetTagService.assignments(dto.getAssetNodeId());
        dto.setTagAssignments(assignments);
        dto.setTagValueIds(assignments.stream().map(AssetTagAssignmentDTO::tagValueId).toList());
    }

    private AssetCatalogAttributeDTO defaultDto(String assetNodeId) {
        AssetCatalogAttributeDTO dto = new AssetCatalogAttributeDTO();
        dto.setAssetNodeId(assetNodeId);
        return dto;
    }

    private void validateEnum(String value, Set<String> allowed, String label) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (!allowed.contains(value.trim().toUpperCase(Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "取值不合法: " + value);
        }
    }

    private void validateJson(String value, boolean array, String label) {
        if (value == null || value.isBlank()) {
            return;
        }
        try {
            JsonNode node = objectMapper.readTree(value);
            if (array && !node.isArray()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "必须是 JSON 数组");
            }
            if (!array && !node.isObject()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "必须是 JSON 对象");
            }
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "不是合法的 JSON", e);
        }
    }

    private String normalizeEnum(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
