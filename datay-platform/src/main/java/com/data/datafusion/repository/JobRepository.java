package com.data.datafusion.repository;

import com.data.datafusion.config.SkipTenantFilter;
import com.data.datafusion.domain.Job;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.*;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the Job entity.
 */
@SuppressWarnings("unused")
@Repository
public interface JobRepository extends JpaRepository<Job, String>, JpaSpecificationExecutor<Job> {
    /**
     * 调度启动初始化需要加载所有租户的 ONLINE 任务，不能按当前线程租户过滤。
     */
    @SkipTenantFilter
    List<Job> findByStatus(String status);

    List<Job> findByTypeAndJobContextContaining(String type, String jobContext);

    List<Job> findByTypeOrderByIdAsc(String type);

    List<Job> findByDirectoryId(String directoryId);

    Optional<Job> findFirstByJobName(String jobName);
}
