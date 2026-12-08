package com.data.datafusion.repository;

import com.data.datafusion.domain.AssetCatalogAttribute;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the {@link AssetCatalogAttribute} entity.
 */
@SuppressWarnings("unused")
@Repository
public interface AssetCatalogAttributeRepository extends JpaRepository<AssetCatalogAttribute, String> {
    Optional<AssetCatalogAttribute> findFirstByAssetNodeId(String assetNodeId);
}
