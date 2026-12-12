package com.data.datafusion.repository;

import com.data.datafusion.domain.DataQualityReportInstance;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

@Repository
public interface DataQualityReportInstanceRepository
    extends JpaRepository<DataQualityReportInstance, String>, JpaSpecificationExecutor<DataQualityReportInstance> {
    Page<DataQualityReportInstance> findByReportIdOrderByGeneratedTimeDesc(String reportId, Pageable pageable);

    Optional<DataQualityReportInstance> findFirstByReportIdOrderByGeneratedTimeDesc(String reportId);

    List<DataQualityReportInstance> findByReportIdOrderByGeneratedTimeDesc(String reportId);

    void deleteByReportId(String reportId);
}
