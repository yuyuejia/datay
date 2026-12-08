package com.data.datafusion.repository;

import com.data.datafusion.domain.AssetTag;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the {@link AssetTag} entity.
 */
@SuppressWarnings("unused")
@Repository
public interface AssetTagRepository extends JpaRepository<AssetTag, String> {
    List<AssetTag> findAllByOrderBySortOrderAscTagKeyAsc();

    Optional<AssetTag> findByTagKeyIgnoreCase(String tagKey);
}
