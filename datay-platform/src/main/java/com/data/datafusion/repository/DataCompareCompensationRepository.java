package com.data.datafusion.repository;

import com.data.datafusion.domain.DataCompareCompensation;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface DataCompareCompensationRepository extends JpaRepository<DataCompareCompensation, String> {
    Optional<DataCompareCompensation> findFirstByRequestId(String requestId);
}
