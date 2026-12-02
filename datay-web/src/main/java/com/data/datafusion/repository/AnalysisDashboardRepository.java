package com.data.datafusion.repository;

import com.data.datafusion.domain.AnalysisDashboard;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the {@link AnalysisDashboard} entity.
 */
@SuppressWarnings("unused")
@Repository
public interface AnalysisDashboardRepository extends JpaRepository<AnalysisDashboard, String>, JpaSpecificationExecutor<AnalysisDashboard> {
    Optional<AnalysisDashboard> findByCode(String code);

    Optional<AnalysisDashboard> findByCodeAndIdNot(String code, String id);

    java.util.List<AnalysisDashboard> findAllByDataSourceId(String dataSourceId);

    List<AnalysisDashboard> findByDirectoryId(String directoryId);
}
