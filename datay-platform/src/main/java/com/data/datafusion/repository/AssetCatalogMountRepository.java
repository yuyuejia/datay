package com.data.datafusion.repository;

import com.data.datafusion.domain.AssetCatalogMount;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the {@link AssetCatalogMount} entity.
 */
@SuppressWarnings("unused")
@Repository
public interface AssetCatalogMountRepository extends JpaRepository<AssetCatalogMount, String> {
    List<AssetCatalogMount> findByDirectoryIdOrderBySortOrderAsc(String directoryId);

    List<AssetCatalogMount> findByDirectoryIdIsNullOrderBySortOrderAsc();

    List<AssetCatalogMount> findByDirectoryId(String directoryId);

    List<AssetCatalogMount> findByAssetNodeIdOrderByUpdateTimeDesc(String assetNodeId);

    Optional<AssetCatalogMount> findFirstByDirectoryIdAndAssetNodeId(String directoryId, String assetNodeId);

    Optional<AssetCatalogMount> findFirstByDirectoryIdIsNullAndAssetNodeId(String assetNodeId);

    long countByDirectoryId(String directoryId);
}
