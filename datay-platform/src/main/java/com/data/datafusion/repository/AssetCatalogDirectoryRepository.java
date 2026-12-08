package com.data.datafusion.repository;

import com.data.datafusion.domain.AssetCatalogDirectory;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the {@link AssetCatalogDirectory} entity.
 */
@SuppressWarnings("unused")
@Repository
public interface AssetCatalogDirectoryRepository extends JpaRepository<AssetCatalogDirectory, String> {
    List<AssetCatalogDirectory> findByParentIdOrderBySortOrderAsc(String parentId);

    List<AssetCatalogDirectory> findByParentIdIsNullOrderBySortOrderAsc();

    Optional<AssetCatalogDirectory> findFirstByNameAndParentId(String name, String parentId);

    Optional<AssetCatalogDirectory> findFirstByNameAndParentIdIsNull(String name);

    boolean existsByParentId(String parentId);
}
