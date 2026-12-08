package com.data.datafusion.repository;

import com.data.datafusion.domain.AssetTagAssignment;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the {@link AssetTagAssignment} entity.
 */
@SuppressWarnings("unused")
@Repository
public interface AssetTagAssignmentRepository extends JpaRepository<AssetTagAssignment, String> {
    List<AssetTagAssignment> findByAssetNodeIdOrderByCreateTimeAsc(String assetNodeId);

    List<AssetTagAssignment> findByTagIdOrderByAssetNodeIdAsc(String tagId);

    List<AssetTagAssignment> findByTagIdAndAssetNodeIdIn(String tagId, Collection<String> assetNodeIds);

    Page<AssetTagAssignment> findByTagValueIdOrderByAssetNodeIdAsc(String tagValueId, Pageable pageable);

    void deleteByAssetNodeId(String assetNodeId);

    @Query("select count(distinct a.assetNodeId) from AssetTagAssignment a where a.tagId = :tagId")
    long countDistinctAssetsByTagId(@Param("tagId") String tagId);

    @Query("select count(distinct a.assetNodeId) from AssetTagAssignment a where a.tagValueId = :tagValueId")
    long countDistinctAssetsByTagValueId(@Param("tagValueId") String tagValueId);
}
