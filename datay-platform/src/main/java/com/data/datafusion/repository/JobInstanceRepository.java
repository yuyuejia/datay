package com.data.datafusion.repository;

import com.data.datafusion.config.SkipTenantFilter;
import com.data.datafusion.domain.JobInstance;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the JobInstance entity.
 */
@SuppressWarnings("unused")
@Repository
public interface JobInstanceRepository extends JpaRepository<JobInstance, String>, JpaSpecificationExecutor<JobInstance> {
    @Query(
        value = "SELECT i.* FROM dp_job_instance i where i.status = :status  and i.job_code = :parentJobCode order by i.end_time DESC limit 1",
        nativeQuery = true
    )
    JobInstance findLastInstance(@Param("parentJobCode") String parentJobCode, @Param("status") String taskStatusSuccessful);

    @SkipTenantFilter
    Optional<JobInstance> findByInstanceCode(String instanceCode);

    /**
     * 利用现有状态和时间字段进行条件更新，避免旧事件覆盖并发写入的新状态。
     */
    @SkipTenantFilter
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update JobInstance i
           set i.status = :status, i.startTime = :startTime, i.endTime = :endTime,
               i.execNode = :execNode, i.jobMessage = :jobMessage
         where i.id = :id
           and coalesce(i.tenantId, '~') = :tenantId
           and coalesce(i.status, '~') = :previousStatus
           and coalesce(i.startTime, '~') = :previousStart
           and coalesce(i.endTime, '~') = :previousEnd
        """)
    int updateStatusIfCurrent(
        @Param("id") String id,
        @Param("tenantId") String tenantId,
        @Param("previousStatus") String previousStatus,
        @Param("previousStart") String previousStart,
        @Param("previousEnd") String previousEnd,
        @Param("status") String status,
        @Param("startTime") String startTime,
        @Param("endTime") String endTime,
        @Param("execNode") String execNode,
        @Param("jobMessage") String jobMessage
    );

    @SkipTenantFilter
    List<JobInstance> findByStatus(String status);

    /**
     * 查询指定状态、且 Job 编码属于给定集合的顶层任务实例。
     *
     * <p>用于 master 启动对账时只获取运行中的实时任务，避免把所有批量任务的
     * RUNNING 实例也加载出来再过滤。这里通过参数传入实时任务的 Job 编码，
     * 避免与 {@code dp_etl_task} 做跨表字符串比较，进而规避历史库中两表排序规则
     * 不一致导致的 “Illegal mix of collations” 错误。</p>
     *
     * @param status   任务状态
     * @param jobCodes 任务类型匹配的 Job 编码集合
     * @return 任务实例列表
     */
    @SkipTenantFilter
    @Query(
        """
        select i from JobInstance i
        where i.status = :status
          and i.parentInstanceCode is null
          and i.jobCode in :jobCodes
        order by i.createTime asc
        """
    )
    List<JobInstance> findTopLevelInstancesByStatusAndJobCodes(
        @Param("status") String status,
        @Param("jobCodes") Collection<String> jobCodes
    );

    /**
     * 根据任务代码和状态查询任务实例
     *
     * @param jobCode 任务代码
     * @param status  任务状态
     * @return 任务实例列表
     */
    List<JobInstance> findByJobCodeAndStatus(String jobCode, String status);

    Page<JobInstance> findAllByJobCode(String jobCode, Pageable pageable);

    Page<JobInstance> findByJobCodeOrderByCreateTimeDesc(String jobCode, Pageable pageable);

    Optional<JobInstance> findFirstByJobCodeOrderByCreateTimeDesc(String jobCode);

    /**
     * 查询指定任务在时间窗口内的执行实例，按创建时间倒序，用于质量报告聚合。
     */
    List<JobInstance> findByJobCodeAndCreateTimeBetweenOrderByCreateTimeDesc(String jobCode, ZonedDateTime start, ZonedDateTime end);

    /** 租户过滤器生效的实例编码查询，用于数据比对结果访问。 */
    Optional<JobInstance> findFirstByInstanceCode(String instanceCode);

    /**
     * 查询所有顶层任务实例（不含 DAG 编排生成的子任务实例）。
     */
    Page<JobInstance> findByParentInstanceCodeIsNull(Pageable pageable);

    /**
     * 按状态查询顶层任务实例（不含 DAG 编排生成的子任务实例）。
     */
    Page<JobInstance> findByParentInstanceCodeIsNullAndStatus(String status, Pageable pageable);

    /**
     * 按父实例代码查询 DAG 编排产生的子任务实例。
     */
    List<JobInstance> findByParentInstanceCodeOrderByIdAsc(String parentInstanceCode);

    /**
     * 查询指定时间范围内任务实例的轻量投影，用于首页执行负载统计。
     *
     * <p>只选择时间、状态、类型三个字段，避免加载 {@code job_context} 等大字段。
     * 使用 JPQL 查询，实体的租户过滤器会自动生效。</p>
     */
    @Query(
        """
        select i.createTime as createTime, i.status as status, i.type as type
        from JobInstance i
        where i.createTime >= :start and i.createTime < :end
        """
    )
    List<JobLoadPoint> findExecutionLoadPoints(@Param("start") ZonedDateTime start, @Param("end") ZonedDateTime end);

    /** 执行负载统计的投影接口。 */
    interface JobLoadPoint {
        ZonedDateTime getCreateTime();

        String getStatus();

        String getType();
    }
}
