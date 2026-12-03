package com.data.datafusion.repository;

import com.data.datafusion.config.SkipTenantFilter;
import com.data.datafusion.domain.ETLTask;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the ETLTask entity.
 */
@SuppressWarnings("unused")
@Repository
public interface ETLTaskRepository extends JpaRepository<ETLTask, String>, JpaSpecificationExecutor<ETLTask> {
    Optional<ETLTask> findByJobId(String jobId);

    /**
     * 查询指定类型任务的 Job 编码。
     *
     * <p>启动对账需要按任务类型筛出实时任务实例。这里拆成独立查询而不是在
     * JobInstance 查询里跨表子查询，是因为历史库中 {@code dp_job_instance.job_code}
     * 和 {@code dp_etl_task.job_id} 的排序规则可能不一致，跨表字符串比较会触发
     * MySQL 的 “Illegal mix of collations” 错误。</p>
     *
     * @param taskType 任务类型（如 STREAM）
     * @return Job 编码列表
     */
    @SkipTenantFilter
    @Query("select t.jobId from ETLTask t where upper(t.type) = :taskType and t.jobId is not null")
    List<String> findJobIdsByType(@Param("taskType") String taskType);

    Optional<ETLTask> findFirstByTaskCode(String taskCode);

    Optional<ETLTask> findFirstByTaskName(String taskName);

    List<ETLTask> findByDirectoryId(String directoryId);

    List<ETLTask> findByJobContextContaining(String jobContext);
}
