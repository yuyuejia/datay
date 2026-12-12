package com.data.datafusion.repository;

import com.data.datafusion.domain.DataQualityWorkOrder;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the {@link DataQualityWorkOrder} entity.
 */
@Repository
public interface DataQualityWorkOrderRepository extends JpaRepository<DataQualityWorkOrder, String>, JpaSpecificationExecutor<DataQualityWorkOrder> {
    List<DataQualityWorkOrder> findByAssetNodeIdOrderByCreateTimeDesc(String assetNodeId);

    boolean existsBySourceAndSourceRefIdAndStatusNotIn(String source, String sourceRefId, Collection<String> statuses);

    @Query("select w.orderNo from DataQualityWorkOrder w where w.orderNo like concat(:prefix, '%') order by w.createTime desc, w.orderNo desc")
    List<String> findLatestOrderNos(@Param("prefix") String prefix, Pageable pageable);
}
