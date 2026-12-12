package com.data.datafusion.repository;

import com.data.datafusion.domain.DataQualityReport;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

@Repository
public interface DataQualityReportRepository
    extends JpaRepository<DataQualityReport, String>, JpaSpecificationExecutor<DataQualityReport> {}
