package com.data.datafusion.service;

import com.data.datafusion.domain.AssetCatalogDirectory;
import com.data.datafusion.domain.AssetCatalogMount;
import com.data.datafusion.repository.AssetCatalogDirectoryRepository;
import com.data.datafusion.repository.AssetCatalogMountRepository;
import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.AssetCatalogDirectoryDTO;
import com.data.datafusion.service.dto.AssetCatalogTreeNodeDTO;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import com.data.datafusion.service.mapper.AssetCatalogDirectoryMapper;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 资产目录业务视角目录服务：目录树维护、移动、删除与挂载节点装配。
 */
@Service
@Transactional
public class AssetCatalogDirectoryService {

    private static final Logger LOG = LoggerFactory.getLogger(AssetCatalogDirectoryService.class);

    private final AssetCatalogDirectoryRepository directoryRepository;
    private final AssetCatalogMountRepository mountRepository;
    private final AssetCatalogDirectoryMapper directoryMapper;
    private final DataMapQueryService dataMapQueryService;

    public AssetCatalogDirectoryService(
        AssetCatalogDirectoryRepository directoryRepository,
        AssetCatalogMountRepository mountRepository,
        AssetCatalogDirectoryMapper directoryMapper,
        DataMapQueryService dataMapQueryService
    ) {
        this.directoryRepository = directoryRepository;
        this.mountRepository = mountRepository;
        this.directoryMapper = directoryMapper;
        this.dataMapQueryService = dataMapQueryService;
    }

    @Transactional(readOnly = true)
    public List<AssetCatalogDirectoryDTO> findAll() {
        return directoryRepository.findAll().stream().map(directoryMapper::toDto).collect(Collectors.toList());
    }

    public AssetCatalogDirectoryDTO save(AssetCatalogDirectoryDTO dto) {
        String name = normalizeName(dto.getName());
        String parentId = normalizeId(dto.getParentId());
        validateParent(parentId);
        validateName(name, parentId, null);

        AssetCatalogDirectory entity = new AssetCatalogDirectory();
        entity.setName(name);
        entity.setParentId(parentId);
        entity.setDescription(dto.getDescription());
        entity.setSortOrder(dto.getSortOrder() == null ? nextSortOrder(parentId) : dto.getSortOrder());
        ZonedDateTime now = ZonedDateTime.now();
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        return directoryMapper.toDto(directoryRepository.save(entity));
    }

    public AssetCatalogDirectoryDTO update(AssetCatalogDirectoryDTO dto) {
        if (dto.getId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目录 ID 不能为空");
        }
        AssetCatalogDirectory entity = directoryRepository
            .findById(dto.getId())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "目录不存在: " + dto.getId()));
        String name = normalizeName(dto.getName());
        String parentId = dto.getParentId() == null ? entity.getParentId() : normalizeId(dto.getParentId());
        validateParent(parentId);
        ensureNotDescendant(entity.getId(), parentId);
        validateName(name, parentId, entity.getId());

        entity.setName(name);
        entity.setParentId(parentId);
        entity.setDescription(dto.getDescription());
        if (dto.getSortOrder() != null) {
            entity.setSortOrder(dto.getSortOrder());
        }
        entity.setUpdateTime(ZonedDateTime.now());
        return directoryMapper.toDto(directoryRepository.save(entity));
    }

    public AssetCatalogDirectoryDTO move(String id, String parentId, Integer sortOrder) {
        AssetCatalogDirectory entity = directoryRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "目录不存在: " + id));
        String targetParentId = normalizeId(parentId);
        if (Objects.equals(id, targetParentId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目录不能移动到自身下");
        }
        validateParent(targetParentId);
        ensureNotDescendant(id, targetParentId);

        entity.setParentId(targetParentId);
        entity.setSortOrder(sortOrder == null ? nextSortOrder(targetParentId) : sortOrder);
        entity.setUpdateTime(ZonedDateTime.now());
        return directoryMapper.toDto(directoryRepository.save(entity));
    }

    /**
     * 删除目录：子目录与挂载资产移动到父目录，避免误删业务归属。
     */
    public void delete(String id) {
        AssetCatalogDirectory entity = directoryRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "目录不存在: " + id));
        String parentId = entity.getParentId();
        ZonedDateTime now = ZonedDateTime.now();
        List<AssetCatalogDirectory> children = directoryRepository.findByParentIdOrderBySortOrderAsc(id);
        children.forEach(child -> {
            child.setParentId(parentId);
            child.setUpdateTime(now);
        });
        directoryRepository.saveAll(children);

        List<AssetCatalogMount> mounts = mountRepository.findByDirectoryId(id);
        mounts.forEach(mount -> {
            mount.setDirectoryId(parentId);
            mount.setUpdateTime(now);
        });
        mountRepository.saveAll(mounts);
        directoryRepository.delete(entity);
        LOG.debug("删除资产目录 {}，子目录与挂载移动到父目录 {}", id, parentId);
    }

    @Transactional(readOnly = true)
    public List<AssetCatalogTreeNodeDTO> tree() {
        List<AssetCatalogDirectory> directories = directoryRepository.findAll();
        List<AssetCatalogMount> mounts = mountRepository.findAll();

        Map<String, List<AssetCatalogDirectory>> childrenByParent = new HashMap<>();
        for (AssetCatalogDirectory directory : directories) {
            childrenByParent.computeIfAbsent(directory.getParentId(), key -> new ArrayList<>()).add(directory);
        }
        childrenByParent.values().forEach(this::sortDirectories);

        Map<String, List<AssetCatalogMount>> mountsByDirectory = new HashMap<>();
        for (AssetCatalogMount mount : mounts) {
            mountsByDirectory.computeIfAbsent(mount.getDirectoryId(), key -> new ArrayList<>()).add(mount);
        }
        mountsByDirectory.values().forEach(this::sortMounts);

        Map<String, DataMapNodeDTO> mountNodes = resolveMountNodes(mounts);
        List<AssetCatalogTreeNodeDTO> roots = buildTree(
            null,
            childrenByParent,
            mountsByDirectory,
            mountNodes,
            new HashSet<>()
        );

        List<AssetCatalogMount> rootMounts = mountsByDirectory.getOrDefault(null, List.of());
        if (!rootMounts.isEmpty()) {
            List<AssetCatalogTreeNodeDTO> uncategorizedChildren = rootMounts
                .stream()
                .map(mount -> toMountNode(mount, mountNodes))
                .toList();
            roots.add(
                new AssetCatalogTreeNodeDTO(
                    "business:uncategorized",
                    "UNCATEGORIZED",
                    "未分类",
                    null,
                    null,
                    null,
                    null,
                    "inbox",
                    null,
                    uncategorizedChildren.size(),
                    0,
                    true,
                    Map.of(),
                    uncategorizedChildren
                )
            );
        }
        return roots;
    }

    private List<AssetCatalogTreeNodeDTO> buildTree(
        String parentId,
        Map<String, List<AssetCatalogDirectory>> childrenByParent,
        Map<String, List<AssetCatalogMount>> mountsByDirectory,
        Map<String, DataMapNodeDTO> mountNodes,
        Set<String> visited
    ) {
        List<AssetCatalogTreeNodeDTO> result = new ArrayList<>();
        for (AssetCatalogDirectory directory : childrenByParent.getOrDefault(parentId, List.of())) {
            if (!visited.add(directory.getId())) {
                continue;
            }
            List<AssetCatalogTreeNodeDTO> children = buildTree(
                directory.getId(),
                childrenByParent,
                mountsByDirectory,
                mountNodes,
                visited
            );
            for (AssetCatalogMount mount : mountsByDirectory.getOrDefault(directory.getId(), List.of())) {
                children.add(toMountNode(mount, mountNodes));
            }
            long count = children.stream().mapToLong(AssetCatalogTreeNodeDTO::count).sum();
            result.add(
                new AssetCatalogTreeNodeDTO(
                    "directory:" + directory.getId(),
                    "DIRECTORY",
                    directory.getName(),
                    null,
                    null,
                    directory.getId(),
                    directory.getParentId(),
                    "folder",
                    directory.getDescription(),
                    count,
                    directory.getSortOrder() == null ? 0 : directory.getSortOrder(),
                    true,
                    Map.of(),
                    children
                )
            );
        }
        return result;
    }

    private AssetCatalogTreeNodeDTO toMountNode(AssetCatalogMount mount, Map<String, DataMapNodeDTO> mountNodes) {
        DataMapNodeDTO node = mount.getAssetNodeId() == null ? null : mountNodes.get(mount.getAssetNodeId());
        String label = node != null && node.name() != null
            ? node.name()
            : firstNonBlank(mount.getDisplayName(), mount.getAssetRefId(), mount.getAssetNodeId());
        String assetType = node != null && node.type() != null ? node.type() : mount.getAssetType();
        return new AssetCatalogTreeNodeDTO(
            "mount:" + mount.getId(),
            "ASSET",
            label,
            assetType,
            mount.getAssetNodeId(),
            mount.getId(),
            mount.getDirectoryId(),
            null,
            null,
            1,
            mount.getSortOrder() == null ? 0 : mount.getSortOrder(),
            false,
            Map.of(),
            null
        );
    }

    private Map<String, DataMapNodeDTO> resolveMountNodes(List<AssetCatalogMount> mounts) {
        Collection<String> nodeIds = mounts
            .stream()
            .map(AssetCatalogMount::getAssetNodeId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
        if (nodeIds.isEmpty()) {
            return Map.of();
        }
        try {
            return dataMapQueryService
                .findNodes(nodeIds)
                .stream()
                .collect(Collectors.toMap(DataMapNodeDTO::id, Function.identity(), (left, right) -> left));
        } catch (Exception e) {
            LOG.warn("解析资产目录挂载名称失败，使用挂载快照名称: {}", e.getMessage());
            return Map.of();
        }
    }

    private void sortDirectories(List<AssetCatalogDirectory> directories) {
        directories.sort(
            Comparator.comparingInt((AssetCatalogDirectory item) -> item.getSortOrder() == null ? 0 : item.getSortOrder())
                .thenComparing(item -> firstNonBlank(item.getName(), ""))
        );
    }

    private void sortMounts(List<AssetCatalogMount> mounts) {
        mounts.sort(
            Comparator.comparingInt((AssetCatalogMount item) -> item.getSortOrder() == null ? 0 : item.getSortOrder())
                .thenComparing(item -> firstNonBlank(item.getDisplayName(), item.getAssetNodeId()))
        );
    }

    private int nextSortOrder(String parentId) {
        List<AssetCatalogDirectory> siblings = parentId == null
            ? directoryRepository.findByParentIdIsNullOrderBySortOrderAsc()
            : directoryRepository.findByParentIdOrderBySortOrderAsc(parentId);
        return siblings.stream()
            .map(AssetCatalogDirectory::getSortOrder)
            .filter(Objects::nonNull)
            .max(Integer::compareTo)
            .orElse(0) + 10;
    }

    private void validateParent(String parentId) {
        if (parentId != null && !directoryRepository.existsById(parentId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "父目录不存在: " + parentId);
        }
    }

    private void validateName(String name, String parentId, String excludeId) {
        AssetCatalogDirectory existing = (parentId == null
            ? directoryRepository.findFirstByNameAndParentIdIsNull(name)
            : directoryRepository.findFirstByNameAndParentId(name, parentId)).orElse(null);
        if (existing != null && !Objects.equals(existing.getId(), excludeId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "同级目录下已存在同名目录: " + name);
        }
    }

    private void ensureNotDescendant(String id, String targetParentId) {
        String cursor = targetParentId;
        Set<String> guard = new HashSet<>();
        while (cursor != null) {
            if (!guard.add(cursor)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目录层级存在循环引用");
            }
            if (cursor.equals(id)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目录不能移动到自身或子目录下");
            }
            cursor = directoryRepository.findById(cursor).map(AssetCatalogDirectory::getParentId).orElse(null);
        }
    }

    private String normalizeName(String name) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目录名称不能为空");
        }
        return name.trim();
    }

    private String normalizeId(String id) {
        return id == null || id.isBlank() ? null : id.trim();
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
