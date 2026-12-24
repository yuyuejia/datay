package com.data.datafusion.service;

import com.alibaba.fastjson2.JSONObject;
import com.data.datafusion.domain.ETLTaskDirectory;
import com.data.datafusion.domain.Job;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.DatasetTaskContextAssembler;
import com.data.datafusion.job.DataCompareTaskContextAssembler;
import com.data.datafusion.job.DataQualityTaskContextAssembler;
import com.data.datafusion.job.JobContextContributor;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.job.dag.Flow;
import com.data.datafusion.job.sql.SqlTaskContextAssembler;
import com.data.datafusion.repository.ETLTaskDirectoryRepository;
import com.data.datafusion.repository.JobRepository;
import com.data.datafusion.service.dto.JobDependDTO;
import com.data.datafusion.service.dto.JobDTO;
import com.data.datafusion.service.jobevent.EventServiceFactory;
import com.data.datafusion.service.mapper.JobMapper;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

/**
 * Service Implementation for managing {@link com.data.datafusion.domain.Job}.
 */
@Service
@Transactional
public class JobService {

    private static final Logger LOG = LoggerFactory.getLogger(JobService.class);

    private final JobRepository jobRepository;

    private final ETLTaskDirectoryRepository directoryRepository;

    private final JobMapper jobMapper;
    private final JobInstanceService jobInstanceService;
    private final JobDependService jobDependService;

    @Autowired(required = false)
    private List<JobContextContributor> jobContextContributors = List.of();

    public JobService(
        JobRepository jobRepository,
        ETLTaskDirectoryRepository directoryRepository,
        JobMapper jobMapper,
        JobInstanceService jobInstanceService,
        JobDependService jobDependService
    ) {
        this.jobRepository = jobRepository;
        this.directoryRepository = directoryRepository;
        this.jobMapper = jobMapper;
        this.jobInstanceService = jobInstanceService;
        this.jobDependService = jobDependService;
    }

    /**
     * Save a job.
     *
     * @param jobDTO the entity to save.
     * @return the persisted entity.
     */
    public JobDTO save(JobDTO jobDTO) {
        LOG.debug("Request to save Job : {}", jobDTO);
        normalizeScheduling(jobDTO);
        validateJobDirectory(jobDTO);
        validateDagNesting(jobDTO);
        Job job = jobMapper.toEntity(jobDTO);
        normalizeScheduling(job);
        job = jobRepository.save(job);
        return jobMapper.toDto(job);
    }

    public Job save(Job job) {
        LOG.debug("Request to save Job : {}", job);
        normalizeScheduling(job);
        job = jobRepository.save(job);
        return job;
    }

    public void online(Job job, boolean executeOnce) {
        online(job, executeOnce, null);
    }

    /**
     * 将任务上线，并同步替换其上游依赖。
     *
     * @param job          待上线的任务
     * @param executeOnce  是否在上线后立即执行一次
     * @param dependencies 新的上游依赖；为 {@code null} 表示不修改已有依赖，空列表表示清空依赖
     */
    public void online(Job job, boolean executeOnce, List<JobDependDTO> dependencies) {
        if (dependencies != null) {
            jobDependService.replaceChildDependencies(job.getId(), dependencies);
        }
        normalizeScheduling(job);
        job.setStatus(TaskConstants.TASK_STATUS_ONLINE);
        job.setUpdateTime(ZonedDateTime.now());
        jobRepository.save(job);
        publishSchedulingEventAfterCommit("addJob", job, target -> EventServiceFactory.getEventService().addJob(target));
        if (executeOnce) {
            executeOnce(job);
        }
    }

    public void offline(Job job) {
        job.setStatus(TaskConstants.TASK_STATUS_OFFLINE);
        job.setUpdateTime(ZonedDateTime.now());
        jobRepository.save(job);
        publishSchedulingEventAfterCommit("deleteJob", job, target -> EventServiceFactory.getEventService().deleteJob(target));
    }

    // 立即执行一次，返回本次创建的实例
    public JobInstance executeOnce(Job job) {
        JobInstance jobInstance = new JobInstance();
        jobInstance.setJobName(job.getJobName());
        jobInstance.setInstanceCode(job.getId() + "-" + System.currentTimeMillis());
        jobInstance.setType(job.getType());
        jobInstance.setJobCode(String.valueOf(job.getId()));
        jobInstance.setTenantId(job.getTenantId());
        jobInstance.setRetryCount(job.getRetryCount() == null ? 0 : job.getRetryCount());
        jobInstance.setTimeoutSeconds(job.getTimeoutSeconds() == null ? 0 : job.getTimeoutSeconds());
        jobInstance.setPriority(TaskConstants.isValidPriority(job.getPriority()) ? job.getPriority() : TaskConstants.DEFAULT_PRIORITY);
        jobInstance.setCreateTime(ZonedDateTime.now());

        try {
            if (TaskConstants.TASK_TYPE_SQL.equals(job.getType())) {
                jobInstance.setJobContext(SqlTaskContextAssembler.assemble(job.getJobContext(), job.getTenantId()));
            } else if (TaskConstants.TASK_TYPE_DATASET.equals(job.getType())) {
                jobInstance.setJobContext(DatasetTaskContextAssembler.assemble(job.getJobContext(), job.getTenantId()));
            } else if (TaskConstants.TASK_TYPE_DATA_QUALITY.equals(job.getType())) {
                jobInstance.setJobContext(
                    DataQualityTaskContextAssembler.assemble(job.getJobContext(), jobInstance.getInstanceCode())
                );
            } else if (TaskConstants.TASK_TYPE_DATA_COMPARE.equals(job.getType())) {
                jobInstance.setJobContext(
                    DataCompareTaskContextAssembler.assemble(job.getJobContext(), jobInstance.getInstanceCode())
                );
            } else {
                jobInstance.setJobContext(assembleJobContext(job.getJobContext(), job.getType(), jobInstance.getInstanceCode()));
            }
            jobInstanceService.startInstance(jobInstance);
        } catch (Exception e) {
            // 手工运行也要留下可观测的失败实例，而不是只返回一个 500。
            LOG.error("手工运行任务失败: jobId={}, jobName={}", job.getId(), job.getJobName(), e);
            jobInstanceService.recordDispatchFailure(String.valueOf(job.getId()), jobInstance, e);
            throw e;
        }
        return jobInstance;
    }

    private String assembleJobContext(String jobContext, String jobType, String instanceCode) {
        if (jobContext == null || jobContext.isBlank()) {
            return jobContext;
        }
        for (JobContextContributor contributor : jobContextContributors) {
            if (contributor.supports(jobType)) {
                return contributor.assemble(jobContext, instanceCode);
            }
        }
        return jobContext;
    }

    /**
     * Update a job.
     *
     * @param jobDTO the entity to save.
     * @return the persisted entity.
     */
    public JobDTO update(JobDTO jobDTO) {
        LOG.debug("Request to update Job : {}", jobDTO);
        Job existing = jobDTO.getId() == null ? null : jobRepository.findById(jobDTO.getId()).orElse(null);
        String previousStatus = existing == null ? null : existing.getStatus();
        String previousCron = existing == null ? null : existing.getCron();
        preserveSchedulingFromExisting(jobDTO, existing);
        normalizeScheduling(jobDTO);
        validateJobDirectory(jobDTO);
        validateDagNesting(jobDTO);
        Job job = jobMapper.toEntity(jobDTO);
        normalizeScheduling(job);
        job = jobRepository.save(job);
        rescheduleIfNeeded(previousStatus, previousCron, job);
        return jobMapper.toDto(job);
    }

    /**
     * Partially update a job.
     *
     * @param jobDTO the entity to update partially.
     * @return the persisted entity.
     */
    public Optional<JobDTO> partialUpdate(JobDTO jobDTO) {
        LOG.debug("Request to partially update Job : {}", jobDTO);

        return jobRepository
            .findById(jobDTO.getId())
            .map(existingJob -> {
                String previousStatus = existingJob.getStatus();
                String previousCron = existingJob.getCron();
                jobMapper.partialUpdate(existingJob, jobDTO);
                normalizeScheduling(existingJob);
                Job saved = jobRepository.save(existingJob);
                rescheduleIfNeeded(previousStatus, previousCron, saved);
                return saved;
            })
            .map(jobMapper::toDto);
    }

    /**
     * 按任务类型获取 Job ID，用于列表过滤等不需要完整 DTO 的场景。
     */
    @Transactional(readOnly = true)
    public List<String> findIdsByType(String type) {
        return jobRepository.findByTypeOrderByIdAsc(type).stream().map(Job::getId).toList();
    }

    /**
     * Get all the jobs.
     *
     * @param pageable the pagination information.
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<JobDTO> findAll(Pageable pageable) {
        LOG.debug("Request to get all Jobs");
        return jobRepository.findAll(pageable).map(jobMapper::toDto);
    }

    /**
     * Get all the jobs filtered by job type and search keyword.
     *
     * @param pageable the pagination information.
     * @param search   the optional keyword used to filter by job name or type (nullable).
     * @param type     the job type to include (nullable).
     * @param typeNot  the job type to exclude (nullable).
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<JobDTO> findAll(Pageable pageable, String search, String type, String typeNot) {
        return findAll(pageable, search, type, typeNot, null);
    }

    /**
     * Get all the jobs filtered by job type, search keyword and directory.
     *
     * @param pageable    the pagination information.
     * @param search      the optional keyword used to filter by job name or type (nullable).
     * @param type        the job type to include (nullable).
     * @param typeNot     the job type to exclude (nullable).
     * @param directoryId the optional directory ID to filter by (nullable).
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<JobDTO> findAll(Pageable pageable, String search, String type, String typeNot, String directoryId) {
        LOG.debug(
            "Request to get all Jobs with search: {}, type: {}, typeNot: {}, directoryId: {}",
            search,
            type,
            typeNot,
            directoryId
        );
        Specification<Job> specification = Specification.where(null);
        if (StringUtils.hasText(type)) {
            specification = specification.and((root, query, criteriaBuilder) -> criteriaBuilder.equal(root.get("type"), type));
        }
        if (StringUtils.hasText(typeNot)) {
            specification = specification.and((root, query, criteriaBuilder) -> criteriaBuilder.notEqual(root.get("type"), typeNot));
        }
        if (StringUtils.hasText(directoryId)) {
            Set<String> directoryIds = collectDirectorySubtreeIds(directoryId);
            specification = specification.and((root, query, criteriaBuilder) ->
                directoryIds.isEmpty()
                    ? criteriaBuilder.disjunction()
                    : root.get("directoryId").in(directoryIds)
            );
        }
        if (StringUtils.hasText(search)) {
            String pattern = "%" + search.trim() + "%";
            specification = specification.and((root, query, criteriaBuilder) ->
                criteriaBuilder.or(
                    criteriaBuilder.like(root.get("jobName"), pattern),
                    criteriaBuilder.like(root.get("type"), pattern)
                )
            );
        }
        return jobRepository.findAll(specification, pageable).map(jobMapper::toDto);
    }

    /**
     * 校验任务要归属的目录存在且与任务类型一致。目前仅任务编排（DAG）、SQL 任务和 Shell 任务支持目录。
     */
    private void validateJobDirectory(JobDTO jobDTO) {
        if (!StringUtils.hasText(jobDTO.getDirectoryId())) {
            return;
        }
        String jobType = jobDTO.getType();
        if (!supportsDirectory(jobType)) {
            throw new IllegalArgumentException("只有任务编排、SQL 任务和 Shell 任务支持目录: " + jobDTO.getId());
        }
        ETLTaskDirectory directory = directoryRepository
            .findById(jobDTO.getDirectoryId())
            .orElseThrow(() -> new IllegalArgumentException("目录不存在: " + jobDTO.getDirectoryId()));
        if (!jobType.equalsIgnoreCase(directory.getTaskType())) {
            throw new IllegalArgumentException("目录与任务类型不匹配: " + jobDTO.getDirectoryId());
        }
    }

    private boolean supportsDirectory(String jobType) {
        return (
            TaskConstants.TASK_TYPE_DAG.equalsIgnoreCase(jobType) ||
            TaskConstants.TASK_TYPE_SQL.equalsIgnoreCase(jobType) ||
            TaskConstants.TASK_TYPE_SHELL.equalsIgnoreCase(jobType)
        );
    }

    /**
     * 校验任务编排的嵌套关系，禁止直接嵌套自身、间接循环嵌套以及超过最大嵌套深度。
     */
    private void validateDagNesting(JobDTO jobDTO) {
        if (!TaskConstants.TASK_TYPE_DAG.equalsIgnoreCase(jobDTO.getType()) || !StringUtils.hasText(jobDTO.getJobContext())) {
            return;
        }
        Flow flow = parseDagFlow(jobDTO.getJobContext(), jobDTO.getId());
        if (flow == null || flow.getJobs() == null) {
            return;
        }
        Set<String> path = new LinkedHashSet<>();
        if (StringUtils.hasText(jobDTO.getId())) {
            path.add(jobDTO.getId());
        }
        Map<String, Job> jobCache = new HashMap<>();
        for (Job child : flow.getJobs()) {
            validateNestedDag(child.getId(), path, jobCache, 1);
        }
    }

    private void validateNestedDag(String jobId, Set<String> path, Map<String, Job> jobCache, int depth) {
        if (!StringUtils.hasText(jobId)) {
            return;
        }
        if (depth > TaskConstants.MAX_DAG_NESTING_DEPTH) {
            throw new IllegalArgumentException("任务编排嵌套层级不能超过 " + TaskConstants.MAX_DAG_NESTING_DEPTH + " 层");
        }
        Job job = jobCache.computeIfAbsent(jobId, id -> jobRepository.findById(id).orElse(null));
        if (job == null) {
            throw new IllegalArgumentException("编排引用的任务不存在: " + jobId);
        }
        if (!TaskConstants.TASK_TYPE_DAG.equalsIgnoreCase(job.getType())) {
            return;
        }
        if (!path.add(jobId)) {
            throw new IllegalArgumentException("任务编排存在循环嵌套: " + String.join(" -> ", path) + " -> " + jobId);
        }
        try {
            if (!StringUtils.hasText(job.getJobContext())) {
                return;
            }
            Flow nestedFlow = parseDagFlow(job.getJobContext(), jobId);
            if (nestedFlow == null || nestedFlow.getJobs() == null) {
                return;
            }
            for (Job nestedChild : nestedFlow.getJobs()) {
                validateNestedDag(nestedChild.getId(), path, jobCache, depth + 1);
            }
        } finally {
            path.remove(jobId);
        }
    }

    private Flow parseDagFlow(String jobContext, String jobId) {
        try {
            return JSONObject.parseObject(jobContext, Flow.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("编排内容解析失败: " + jobId, e);
        }
    }

    /**
     * 收集目录及其子孙目录 ID，使目录筛选包含子目录。
     */
    private Set<String> collectDirectorySubtreeIds(String directoryId) {
        Set<String> ids = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(directoryId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            if (!ids.add(current)) {
                continue;
            }
            directoryRepository.findByParentIdOrderBySortOrderAsc(current).forEach(child -> queue.add(child.getId()));
        }
        return ids;
    }

    /**
     * 移动任务到指定目录；{@code directoryId} 为空表示移动到根目录。
     */
    public JobDTO moveToDirectory(String id, String directoryId) {
        Job job = jobRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("任务不存在: " + id));
        if (!supportsDirectory(job.getType())) {
            throw new IllegalArgumentException("只有任务编排、SQL 任务和 Shell 任务支持目录移动: " + id);
        }
        if (StringUtils.hasText(directoryId)) {
            ETLTaskDirectory directory = directoryRepository
                .findById(directoryId)
                .orElseThrow(() -> new IllegalArgumentException("目录不存在: " + directoryId));
            if (!job.getType().equalsIgnoreCase(directory.getTaskType())) {
                throw new IllegalArgumentException("目录与任务类型不匹配: " + directoryId);
            }
        }
        job.setDirectoryId(StringUtils.hasText(directoryId) ? directoryId.trim() : null);
        job.setUpdateTime(ZonedDateTime.now());
        return jobMapper.toDto(jobRepository.save(job));
    }

    /**
     * Get one job by id.
     *
     * @param id the id of the entity.
     * @return the entity.
     */
    @Transactional(readOnly = true)
    public Optional<JobDTO> findOne(String id) {
        LOG.debug("Request to get JobDTO : {}", id);
        return jobRepository.findById(id).map(jobMapper::toDto);
    }

    /**
     * Delete the job by id.
     *
     * @param id the id of the entity.
     */
    public void delete(String id) {
        LOG.debug("Request to delete Job : {}", id);
        Job job = jobRepository.findById(id).get();
        jobDependService.deleteByChildJobCode(id);
        jobDependService.deleteByParentJobCode(id);
        jobRepository.deleteById(id);
        publishSchedulingEventAfterCommit("deleteJob", job, target -> EventServiceFactory.getEventService().deleteJob(target));
    }

    @Transactional(readOnly = true)
    public Optional<Job> findOneJob(String id) {
        LOG.debug("Request to get Job : {}", id);
        return jobRepository.findById(id);
    }

    /**
     * 更新任务时，编辑页不再提交调度设置。对于未提交的字段沿用数据库中的现有配置，
     * 避免仅修改任务内容时把已配置的 Cron、重试次数、超时时间或优先级清空。
     */
    private void preserveSchedulingFromExisting(JobDTO jobDTO, Job existing) {
        if (existing == null) {
            return;
        }
        if (jobDTO.getRetryCount() == null) {
            jobDTO.setRetryCount(existing.getRetryCount());
        }
        if (jobDTO.getTimeoutSeconds() == null) {
            jobDTO.setTimeoutSeconds(existing.getTimeoutSeconds());
        }
        if (jobDTO.getPriority() == null) {
            jobDTO.setPriority(existing.getPriority());
        }
        if (!StringUtils.hasText(jobDTO.getCron())) {
            jobDTO.setCron(existing.getCron());
        }
    }

    /**
     * 任务已上线时，定时表达式变化或状态从下线变为上线需要同步刷新 Quartz 触发器。
     *
     * <p>否则只修改保存任务内容时，Quartz 仍按旧触发器执行，或者新上线的任务完全没有触发器。</p>
     */
    private void rescheduleIfNeeded(String previousStatus, String previousCron, Job saved) {
        if (saved == null || !TaskConstants.TASK_STATUS_ONLINE.equals(saved.getStatus())) {
            return;
        }
        boolean wasOnline = TaskConstants.TASK_STATUS_ONLINE.equals(previousStatus);
        boolean cronChanged = !Objects.equals(previousCron, saved.getCron());
        if (wasOnline && !cronChanged) {
            return;
        }
        publishSchedulingEventAfterCommit("addJob", saved, target -> EventServiceFactory.getEventService().addJob(target));
    }

    /**
     * 调度变更事件必须在事务提交后发布：
     * 否则事件处理线程可能在任务状态/定时配置落库前就注册 Quartz 触发器，
     * 甚至在外层事务回滚（例如数据集保存失败）后留下指向不存在任务的幽灵触发器。
     */
    private void publishSchedulingEventAfterCommit(String action, Job job, Consumer<Job> publisher) {
        Runnable publish = () -> {
            try {
                publisher.accept(job);
            } catch (Exception e) {
                // 调度刷新失败不能影响已提交的业务数据；Quartz 重新初始化时仍会从数据库恢复 ONLINE 任务。
                LOG.warn("发布调度事件失败: action={}, jobId={}, cron={}", action, job.getId(), job.getCron(), e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        publish.run();
                    }
                }
            );
        } else {
            publish.run();
        }
    }

    private void normalizeScheduling(JobDTO jobDTO) {
        if (jobDTO.getRetryCount() == null) {
            jobDTO.setRetryCount(0);
        }
        if (jobDTO.getTimeoutSeconds() == null) {
            jobDTO.setTimeoutSeconds(0);
        }
        if (!TaskConstants.isValidPriority(jobDTO.getPriority())) {
            jobDTO.setPriority(TaskConstants.DEFAULT_PRIORITY);
        }
    }

    private void normalizeScheduling(Job job) {
        if (job.getRetryCount() == null) {
            job.setRetryCount(0);
        }
        if (job.getTimeoutSeconds() == null) {
            job.setTimeoutSeconds(0);
        }
        if (!TaskConstants.isValidPriority(job.getPriority())) {
            job.setPriority(TaskConstants.DEFAULT_PRIORITY);
        }
    }
}
