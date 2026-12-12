package com.data.datafusion.repository;

import com.data.datafusion.domain.DataQualityWorkOrderLog;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the {@link DataQualityWorkOrderLog} entity.
 */
@Repository
public interface DataQualityWorkOrderLogRepository extends JpaRepository<DataQualityWorkOrderLog, String> {
    List<DataQualityWorkOrderLog> findByOrderIdOrderByCreateTimeAsc(String orderId);

    void deleteByOrderId(String orderId);
}
