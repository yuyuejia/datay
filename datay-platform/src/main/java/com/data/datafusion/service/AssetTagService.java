package com.data.datafusion.service;

import com.data.datafusion.domain.AssetTag;
import com.data.datafusion.domain.AssetTagAssignment;
import com.data.datafusion.domain.AssetTagValue;
import com.data.datafusion.repository.AssetTagAssignmentRepository;
import com.data.datafusion.repository.AssetTagRepository;
import com.data.datafusion.repository.AssetTagValueRepository;
import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.AssetTagAssetDTO;
import com.data.datafusion.service.dto.AssetTagAssetPageDTO;
import com.data.datafusion.service.dto.AssetTagAssignmentDTO;
import com.data.datafusion.service.dto.AssetTagDTO;
import com.data.datafusion.service.dto.AssetTagSaveDTO;
import com.data.datafusion.service.dto.AssetTagValueBatchSaveDTO;
import com.data.datafusion.service.dto.AssetTagValueDTO;
import com.data.datafusion.service.dto.AssetTagValueSaveDTO;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 资产标签定义、标签值与资产关联服务。
 */
@Service
@Transactional
public class AssetTagService {

    private final AssetTagRepository tagRepository;
    private final AssetTagValueRepository valueRepository;
    private final AssetTagAssignmentRepository assignmentRepository;
    private final DataMapQueryService dataMapQueryService;

    public AssetTagService(
        AssetTagRepository tagRepository,
        AssetTagValueRepository valueRepository,
        AssetTagAssignmentRepository assignmentRepository,
        DataMapQueryService dataMapQueryService
    ) {
        this.tagRepository = tagRepository;
        this.valueRepository = valueRepository;
        this.assignmentRepository = assignmentRepository;
        this.dataMapQueryService = dataMapQueryService;
    }

    @Transactional(readOnly = true)
    public List<AssetTagDTO> listTags() {
        List<AssetTag> tags = tagRepository.findAllByOrderBySortOrderAscTagKeyAsc();
        if (tags.isEmpty()) {
            return List.of();
        }
        Map<String, List<AssetTagValue>> valuesByTag = valueRepository
            .findAllByOrderBySortOrderAscTagValueAsc()
            .stream()
            .collect(Collectors.groupingBy(AssetTagValue::getTagId, LinkedHashMap::new, Collectors.toList()));

        return tags
            .stream()
            .map(tag -> {
                List<AssetTagValueDTO> values = valuesByTag
                    .getOrDefault(tag.getId(), List.of())
                    .stream()
                    .map(value -> toValueDto(value, assignmentRepository.countDistinctAssetsByTagValueId(value.getId())))
                    .toList();
                return toTagDto(tag, values, assignmentRepository.countDistinctAssetsByTagId(tag.getId()));
            })
            .toList();
    }

    public AssetTagDTO createTag(AssetTagSaveDTO dto) {
        String tagKey = requireText(dto.tagKey(), "标签 Key 不能为空");
        ensureTagKeyAvailable(tagKey, null);
        AssetTag tag = new AssetTag();
        tag.setTagKey(tagKey);
        tag.setTagName(trimToNull(dto.tagName()));
        tag.setDescription(trimToNull(dto.description()));
        tag.setSortOrder(dto.sortOrder() == null ? nextTagSortOrder() : dto.sortOrder());
        ZonedDateTime now = ZonedDateTime.now();
        tag.setCreateTime(now);
        tag.setUpdateTime(now);
        AssetTag saved = tagRepository.save(tag);
        return toTagDto(saved, List.of(), 0);
    }

    public AssetTagDTO updateTag(String id, AssetTagSaveDTO dto) {
        AssetTag tag = findTag(id);
        String tagKey = requireText(dto.tagKey(), "标签 Key 不能为空");
        ensureTagKeyAvailable(tagKey, id);
        tag.setTagKey(tagKey);
        tag.setTagName(trimToNull(dto.tagName()));
        tag.setDescription(trimToNull(dto.description()));
        if (dto.sortOrder() != null) {
            tag.setSortOrder(dto.sortOrder());
        }
        tag.setUpdateTime(ZonedDateTime.now());
        AssetTag saved = tagRepository.save(tag);
        List<AssetTagValueDTO> values = valueRepository
            .findByTagIdOrderBySortOrderAscTagValueAsc(id)
            .stream()
            .map(value -> toValueDto(value, assignmentRepository.countDistinctAssetsByTagValueId(value.getId())))
            .toList();
        return toTagDto(saved, values, assignmentRepository.countDistinctAssetsByTagId(id));
    }

    public void deleteTag(String id) {
        AssetTag tag = findTag(id);
        long assetCount = assignmentRepository.countDistinctAssetsByTagId(id);
        if (assetCount > 0) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "该标签已关联 " + assetCount + " 个资产，无法删除"
            );
        }
        valueRepository.deleteByTagId(id);
        tagRepository.delete(tag);
    }

    public AssetTagValueDTO createValue(String tagId, AssetTagValueSaveDTO dto) {
        findTag(tagId);
        String tagValue = requireText(dto.tagValue(), "标签值不能为空");
        ensureTagValueAvailable(tagId, tagValue, null);
        AssetTagValue value = new AssetTagValue();
        value.setTagId(tagId);
        value.setTagValue(tagValue);
        value.setDescription(trimToNull(dto.description()));
        value.setSortOrder(dto.sortOrder() == null ? nextValueSortOrder(tagId) : dto.sortOrder());
        ZonedDateTime now = ZonedDateTime.now();
        value.setCreateTime(now);
        value.setUpdateTime(now);
        return toValueDto(valueRepository.save(value), 0);
    }

    public List<AssetTagValueDTO> createValues(String tagId, AssetTagValueBatchSaveDTO dto) {
        findTag(tagId);
        if (dto == null || dto.values() == null || dto.values().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标签值不能为空");
        }

        Map<String, String> uniqueValues = new LinkedHashMap<>();
        for (String rawValue : dto.values()) {
            String value = trimToNull(rawValue);
            if (value != null) {
                uniqueValues.putIfAbsent(value.toLowerCase(Locale.ROOT), value);
            }
        }
        if (uniqueValues.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标签值不能为空");
        }

        Set<String> existingValues = valueRepository
            .findByTagIdOrderBySortOrderAscTagValueAsc(tagId)
            .stream()
            .map(AssetTagValue::getTagValue)
            .filter(Objects::nonNull)
            .map(value -> value.toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
        List<String> duplicates = uniqueValues
            .entrySet()
            .stream()
            .filter(entry -> existingValues.contains(entry.getKey()))
            .map(Map.Entry::getValue)
            .toList();
        if (!duplicates.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "标签值已存在: " + String.join(", ", duplicates)
            );
        }

        int sortOrder = nextValueSortOrder(tagId);
        ZonedDateTime now = ZonedDateTime.now();
        String description = trimToNull(dto.description());
        List<AssetTagValue> values = new ArrayList<>();
        for (String tagValue : uniqueValues.values()) {
            AssetTagValue value = new AssetTagValue();
            value.setTagId(tagId);
            value.setTagValue(tagValue);
            value.setDescription(description);
            value.setSortOrder(sortOrder);
            value.setCreateTime(now);
            value.setUpdateTime(now);
            values.add(value);
            sortOrder += 10;
        }
        return valueRepository.saveAll(values).stream().map(value -> toValueDto(value, 0)).toList();
    }

    public AssetTagValueDTO updateValue(String tagId, String valueId, AssetTagValueSaveDTO dto) {
        AssetTagValue value = findValue(valueId);
        if (!Objects.equals(value.getTagId(), tagId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标签值不属于当前标签");
        }
        String tagValue = requireText(dto.tagValue(), "标签值不能为空");
        ensureTagValueAvailable(tagId, tagValue, valueId);
        value.setTagValue(tagValue);
        value.setDescription(trimToNull(dto.description()));
        if (dto.sortOrder() != null) {
            value.setSortOrder(dto.sortOrder());
        }
        value.setUpdateTime(ZonedDateTime.now());
        AssetTagValue saved = valueRepository.save(value);
        return toValueDto(saved, assignmentRepository.countDistinctAssetsByTagValueId(valueId));
    }

    public void deleteValue(String tagId, String valueId) {
        AssetTagValue value = findValue(valueId);
        if (!Objects.equals(value.getTagId(), tagId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标签值不属于当前标签");
        }
        long assetCount = assignmentRepository.countDistinctAssetsByTagValueId(valueId);
        if (assetCount > 0) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "该标签值已关联 " + assetCount + " 个资产，无法删除"
            );
        }
        valueRepository.delete(value);
    }

    @Transactional(readOnly = true)
    public List<AssetTagAssignmentDTO> assignments(String assetNodeId) {
        List<AssetTagAssignment> assignments = assignmentRepository.findByAssetNodeIdOrderByCreateTimeAsc(assetNodeId);
        if (assignments.isEmpty()) {
            return List.of();
        }
        Map<String, AssetTag> tags = tagRepository
            .findAllById(assignments.stream().map(AssetTagAssignment::getTagId).distinct().toList())
            .stream()
            .collect(Collectors.toMap(AssetTag::getId, Function.identity(), (left, right) -> left));
        Map<String, AssetTagValue> values = valueRepository
            .findAllById(assignments.stream().map(AssetTagAssignment::getTagValueId).distinct().toList())
            .stream()
            .collect(Collectors.toMap(AssetTagValue::getId, Function.identity(), (left, right) -> left));

        return assignments
            .stream()
            .map(assignment -> {
                AssetTag tag = tags.get(assignment.getTagId());
                AssetTagValue value = values.get(assignment.getTagValueId());
                if (tag == null || value == null) {
                    return null;
                }
                return new AssetTagAssignmentDTO(
                    tag.getId(),
                    tag.getTagKey(),
                    tag.getTagName(),
                    value.getId(),
                    value.getTagValue()
                );
            })
            .filter(Objects::nonNull)
            .toList();
    }

    /**
     * 用传入的标签值覆盖资产当前标签关联；传 null 表示不修改，空列表表示清空。
     */
    public void replaceAssetAssignments(String assetNodeId, String assetType, List<String> tagValueIds) {
        if (tagValueIds == null) {
            return;
        }
        assignmentRepository.deleteByAssetNodeId(assetNodeId);
        LinkedHashSet<String> valueIds = tagValueIds
            .stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(value -> !value.isEmpty())
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (valueIds.isEmpty()) {
            return;
        }
        List<AssetTagValue> values = valueRepository.findAllById(valueIds);
        if (values.size() != valueIds.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标签值不存在或已删除");
        }
        Map<String, AssetTag> tags = tagRepository
            .findAllById(values.stream().map(AssetTagValue::getTagId).distinct().toList())
            .stream()
            .collect(Collectors.toMap(AssetTag::getId, Function.identity(), (left, right) -> left));
        ZonedDateTime now = ZonedDateTime.now();
        List<AssetTagAssignment> assignments = new ArrayList<>();
        for (AssetTagValue value : values) {
            if (!tags.containsKey(value.getTagId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标签不存在或已删除");
            }
            AssetTagAssignment assignment = new AssetTagAssignment();
            assignment.setAssetNodeId(assetNodeId);
            assignment.setAssetType(assetType == null || assetType.isBlank() ? "ASSET" : assetType);
            assignment.setTagId(value.getTagId());
            assignment.setTagValueId(value.getId());
            assignment.setCreateTime(now);
            assignment.setUpdateTime(now);
            assignments.add(assignment);
        }
        assignmentRepository.saveAll(assignments);
    }

    @Transactional(readOnly = true)
    public AssetTagAssetPageDTO listAssets(String tagId, String valueId, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        AssetTag tag;
        if (valueId != null && !valueId.isBlank()) {
            AssetTagValue value = valueRepository
                .findById(valueId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "标签值不存在: " + valueId));
            tag = findTag(value.getTagId());
            if (tagId != null && !tagId.isBlank() && !Objects.equals(tag.getId(), tagId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标签值不属于当前标签");
            }
            Page<AssetTagAssignment> assignmentPage = assignmentRepository.findByTagValueIdOrderByAssetNodeIdAsc(
                valueId,
                PageRequest.of(safePage, safeSize)
            );
            List<String> assetIds = assignmentPage
                .getContent()
                .stream()
                .map(AssetTagAssignment::getAssetNodeId)
                .distinct()
                .toList();
            Map<String, List<String>> valuesByAsset = assetIds
                .stream()
                .collect(Collectors.toMap(Function.identity(), id -> List.of(value.getTagValue()), (left, right) -> left, LinkedHashMap::new));
            Map<String, String> typesByAsset = assignmentPage
                .getContent()
                .stream()
                .collect(Collectors.toMap(AssetTagAssignment::getAssetNodeId, AssetTagAssignment::getAssetType, (left, right) -> left));
            return new AssetTagAssetPageDTO(
                buildAssetDtos(assetIds, tag, valuesByAsset, typesByAsset),
                assignmentPage.getTotalElements(),
                safePage,
                safeSize
            );
        }

        if (tagId == null || tagId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请指定标签或标签值");
        }
        tag = findTag(tagId);
        Map<String, AssetTagValue> valueMap = valueRepository
            .findByTagIdOrderBySortOrderAscTagValueAsc(tagId)
            .stream()
            .collect(Collectors.toMap(AssetTagValue::getId, Function.identity(), (left, right) -> left));
        List<AssetTagAssignment> allAssignments = assignmentRepository.findByTagIdOrderByAssetNodeIdAsc(tagId);
        Map<String, List<AssetTagAssignment>> assignmentsByAsset = allAssignments
            .stream()
            .collect(Collectors.groupingBy(AssetTagAssignment::getAssetNodeId, LinkedHashMap::new, Collectors.toList()));
        List<String> allAssetIds = new ArrayList<>(assignmentsByAsset.keySet());
        int from = Math.min(safePage * safeSize, allAssetIds.size());
        int to = Math.min(from + safeSize, allAssetIds.size());
        List<String> assetIds = allAssetIds.subList(from, to);
        Map<String, List<String>> valuesByAsset = new LinkedHashMap<>();
        Map<String, String> typesByAsset = new LinkedHashMap<>();
        for (String assetId : assetIds) {
            List<AssetTagAssignment> assetsAssignments = assignmentsByAsset.getOrDefault(assetId, List.of());
            valuesByAsset.put(
                assetId,
                assetsAssignments
                    .stream()
                    .map(assignment -> valueMap.get(assignment.getTagValueId()))
                    .filter(Objects::nonNull)
                    .map(AssetTagValue::getTagValue)
                    .distinct()
                    .toList()
            );
            assetsAssignments
                .stream()
                .findFirst()
                .ifPresent(assignment -> typesByAsset.put(assetId, assignment.getAssetType()));
        }
        return new AssetTagAssetPageDTO(
            buildAssetDtos(assetIds, tag, valuesByAsset, typesByAsset),
            allAssetIds.size(),
            safePage,
            safeSize
        );
    }

    private List<AssetTagAssetDTO> buildAssetDtos(
        List<String> assetIds,
        AssetTag tag,
        Map<String, List<String>> valuesByAsset,
        Map<String, String> typesByAsset
    ) {
        if (assetIds.isEmpty()) {
            return List.of();
        }
        Map<String, DataMapNodeDTO> nodes = dataMapQueryService
            .findNodes(assetIds)
            .stream()
            .collect(Collectors.toMap(DataMapNodeDTO::id, Function.identity(), (left, right) -> left));
        return assetIds
            .stream()
            .map(assetId -> {
                DataMapNodeDTO node = nodes.get(assetId);
                String assetType = node != null && node.type() != null ? node.type() : typesByAsset.get(assetId);
                return new AssetTagAssetDTO(
                    assetId,
                    assetType,
                    node != null && node.name() != null ? node.name() : assetId,
                    node != null ? node.qualifiedName() : null,
                    node != null ? node.dataSourceName() : null,
                    node != null ? node.schema() : null,
                    node != null ? node.table() : null,
                    tag.getId(),
                    tag.getTagKey(),
                    tag.getTagName(),
                    valuesByAsset.getOrDefault(assetId, List.of())
                );
            })
            .toList();
    }

    private AssetTag findTag(String id) {
        return tagRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "标签不存在: " + id));
    }

    private AssetTagValue findValue(String id) {
        return valueRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "标签值不存在: " + id));
    }

    private void ensureTagKeyAvailable(String tagKey, String excludeId) {
        tagRepository
            .findByTagKeyIgnoreCase(tagKey)
            .filter(existing -> excludeId == null || !Objects.equals(existing.getId(), excludeId))
            .ifPresent(existing -> {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标签 Key 已存在: " + tagKey);
            });
    }

    private void ensureTagValueAvailable(String tagId, String tagValue, String excludeId) {
        valueRepository
            .findByTagIdAndTagValueIgnoreCase(tagId, tagValue)
            .filter(existing -> excludeId == null || !Objects.equals(existing.getId(), excludeId))
            .ifPresent(existing -> {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标签值已存在: " + tagValue);
            });
    }

    private int nextTagSortOrder() {
        return tagRepository
            .findAllByOrderBySortOrderAscTagKeyAsc()
            .stream()
            .map(AssetTag::getSortOrder)
            .filter(Objects::nonNull)
            .max(Integer::compareTo)
            .orElse(0) + 10;
    }

    private int nextValueSortOrder(String tagId) {
        return valueRepository
            .findByTagIdOrderBySortOrderAscTagValueAsc(tagId)
            .stream()
            .map(AssetTagValue::getSortOrder)
            .filter(Objects::nonNull)
            .max(Integer::compareTo)
            .orElse(0) + 10;
    }

    private AssetTagDTO toTagDto(AssetTag tag, List<AssetTagValueDTO> values, long assetCount) {
        return new AssetTagDTO(
            tag.getId(),
            tag.getTagKey(),
            tag.getTagName(),
            tag.getDescription(),
            tag.getSortOrder(),
            assetCount,
            values
        );
    }

    private AssetTagValueDTO toValueDto(AssetTagValue value, long assetCount) {
        return new AssetTagValueDTO(
            value.getId(),
            value.getTagId(),
            value.getTagValue(),
            value.getDescription(),
            value.getSortOrder(),
            assetCount
        );
    }

    private String requireText(String value, String message) {
        String normalized = trimToNull(value);
        if (normalized == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        }
        return normalized;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
