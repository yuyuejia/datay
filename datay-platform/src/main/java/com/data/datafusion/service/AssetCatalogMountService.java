package com.data.datafusion.service;

import com.data.datafusion.domain.AssetCatalogDirectory;
import com.data.datafusion.domain.AssetCatalogMount;
import com.data.datafusion.repository.AssetCatalogDirectoryRepository;
import com.data.datafusion.repository.AssetCatalogMountRepository;
import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.AssetCatalogLocationDTO;
import com.data.datafusion.service.dto.AssetCatalogMountDTO;
import com.data.datafusion.service.dto.AssetCatalogMountRequest;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import com.data.datafusion.service.mapper.AssetCatalogMountMapper;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 资产目录业务视角挂载服务。
 */
@Service
@Transactional
public class AssetCatalogMountService {

    private static final Logger LOG = LoggerFactory.getLogger(AssetCatalogMountService.class);

    private final AssetCatalogMountRepository mountRepository;
    private final AssetCatalogDirectoryRepository directoryRepository;
    private final AssetCatalogMountMapper mountMapper;
    private final DataMapQueryService dataMapQueryService;

    public AssetCatalogMountService(
        AssetCatalogMountRepository mountRepository,
        AssetCatalogDirectoryRepository directoryRepository,
        AssetCatalogMountMapper mountMapper,
        DataMapQueryService dataMapQueryService
    ) {
        this.mountRepository = mountRepository;
        this.directoryRepository = directoryRepository;
        this.mountMapper = mountMapper;
        this.dataMapQueryService = dataMapQueryService;
    }

    @Transactional(readOnly = true)
    public List<AssetCatalogMountDTO> listByDirectory(String directoryId) {
        String normalized = normalizeId(directoryId);
        List<AssetCatalogMount> mounts = normalized == null
            ? mountRepository.findByDirectoryIdIsNullOrderBySortOrderAsc()
            : mountRepository.findByDirectoryIdOrderBySortOrderAsc(normalized);
        return mounts.stream().map(mountMapper::toDto).toList();
    }

    public List<AssetCatalogMountDTO> mount(String directoryId, List<AssetCatalogMountRequest> requests) {
        String normalizedDirectoryId = normalizeId(directoryId);
        validateDirectory(normalizedDirectoryId);
        if (requests == null || requests.isEmpty()) {
            return listByDirectory(normalizedDirectoryId);
        }

        ZonedDateTime now = ZonedDateTime.now();
        List<AssetCatalogMount> result = new ArrayList<>();
        for (AssetCatalogMountRequest request : requests) {
            if (request == null || request.assetNodeId() == null || request.assetNodeId().isBlank()) {
                continue;
            }
            String assetNodeId = request.assetNodeId().trim();
            Optional<AssetCatalogMount> existing = findExisting(normalizedDirectoryId, assetNodeId);
            if (existing.isPresent()) {
                result.add(existing.get());
                continue;
            }
            DataMapNodeDTO node = dataMapQueryService
                .findNode(assetNodeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "资产不存在: " + assetNodeId));

            AssetCatalogMount mount = new AssetCatalogMount();
            mount.setDirectoryId(normalizedDirectoryId);
            mount.setAssetType(firstNonBlank(request.assetType(), node.type()));
            mount.setAssetNodeId(assetNodeId);
            mount.setAssetRefId(refId(assetNodeId));
            mount.setDisplayName(node.name());
            mount.setSortOrder(nextSortOrder(normalizedDirectoryId));
            mount.setCreateTime(now);
            mount.setUpdateTime(now);
            result.add(mountRepository.save(mount));
        }
        LOG.debug("挂载 {} 个资产到目录 {}", result.size(), normalizedDirectoryId);
        return result.stream().map(mountMapper::toDto).toList();
    }

    public void unmount(String mountId) {
        AssetCatalogMount mount = mountRepository
            .findById(mountId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "挂载记录不存在: " + mountId));
        mountRepository.delete(mount);
    }

    public AssetCatalogMountDTO move(String mountId, String directoryId, Integer sortOrder) {
        AssetCatalogMount mount = mountRepository
            .findById(mountId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "挂载记录不存在: " + mountId));
        String targetDirectoryId = normalizeId(directoryId);
        validateDirectory(targetDirectoryId);
        findExisting(targetDirectoryId, mount.getAssetNodeId())
            .filter(existing -> !Objects.equals(existing.getId(), mount.getId()))
            .ifPresent(existing -> {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目标目录已挂载该资产");
            });
        mount.setDirectoryId(targetDirectoryId);
        mount.setSortOrder(sortOrder == null ? nextSortOrder(targetDirectoryId) : sortOrder);
        mount.setUpdateTime(ZonedDateTime.now());
        return mountMapper.toDto(mountRepository.save(mount));
    }

    @Transactional(readOnly = true)
    public List<AssetCatalogLocationDTO> locations(String assetNodeId) {
        List<AssetCatalogMount> mounts = mountRepository.findByAssetNodeIdOrderByUpdateTimeDesc(assetNodeId);
        if (mounts.isEmpty()) {
            return List.of();
        }
        Collection<String> directoryIds = mounts
            .stream()
            .map(AssetCatalogMount::getDirectoryId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
        Map<String, AssetCatalogDirectory> directories = directoryRepository
            .findAllById(directoryIds)
            .stream()
            .collect(Collectors.toMap(AssetCatalogDirectory::getId, Function.identity(), (left, right) -> left));
        return mounts
            .stream()
            .map(mount -> {
                AssetCatalogDirectory directory = mount.getDirectoryId() == null
                    ? null
                    : directories.get(mount.getDirectoryId());
                return new AssetCatalogLocationDTO(
                    mount.getId(),
                    mount.getDirectoryId(),
                    directory == null ? "未分类" : directory.getName()
                );
            })
            .toList();
    }

    private Optional<AssetCatalogMount> findExisting(String directoryId, String assetNodeId) {
        return directoryId == null
            ? mountRepository.findFirstByDirectoryIdIsNullAndAssetNodeId(assetNodeId)
            : mountRepository.findFirstByDirectoryIdAndAssetNodeId(directoryId, assetNodeId);
    }

    private void validateDirectory(String directoryId) {
        if (directoryId != null && !directoryRepository.existsById(directoryId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目录不存在: " + directoryId);
        }
    }

    private int nextSortOrder(String directoryId) {
        List<AssetCatalogMount> siblings = directoryId == null
            ? mountRepository.findByDirectoryIdIsNullOrderBySortOrderAsc()
            : mountRepository.findByDirectoryIdOrderBySortOrderAsc(directoryId);
        return siblings.stream()
            .map(AssetCatalogMount::getSortOrder)
            .filter(Objects::nonNull)
            .max(Integer::compareTo)
            .orElse(0) + 10;
    }

    private String normalizeId(String id) {
        return id == null || id.isBlank() ? null : id.trim();
    }

    private String refId(String nodeId) {
        if (nodeId == null) {
            return null;
        }
        int index = nodeId.indexOf(':');
        return index >= 0 ? nodeId.substring(index + 1) : nodeId;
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
