package com.data.datafusion.repository;

import com.data.datafusion.domain.AssetTagValue;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the {@link AssetTagValue} entity.
 */
@SuppressWarnings("unused")
@Repository
public interface AssetTagValueRepository extends JpaRepository<AssetTagValue, String> {
    List<AssetTagValue> findAllByOrderBySortOrderAscTagValueAsc();

    List<AssetTagValue> findByTagIdOrderBySortOrderAscTagValueAsc(String tagId);

    Optional<AssetTagValue> findByTagIdAndTagValueIgnoreCase(String tagId, String tagValue);

    void deleteByTagId(String tagId);
}
