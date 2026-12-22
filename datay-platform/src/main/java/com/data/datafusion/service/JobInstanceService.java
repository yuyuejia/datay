package com.data.datafusion.service;

import com.alibaba.fastjson2.JSONObject;
import com.data.datafusion.config.SkipTenantFilter;
import com.data.datafusion.config.StatusStorageConfig;
import com.data.datafusion.domain.Job;
import com.data.datafusion.domain.JobDepend;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.DataQualityTaskContextAssembler;
import com.data.datafusion.job.JobContextContributor;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.job.dag.Flow;
import com.data.datafusion.job.dag.FlowInstance;
import com.data.datafusion.job.DatasetTaskContextAssembler;
import com.data.datafusion.job.sql.SqlTaskContextAssembler;
import com.data.datafusion.repository.JobInstanceRepository;
import com.data.datafusion.repository.JobRepository;
import com.data.datafusion.security.TenantContext;
import com.data.datafusion.service.dto.JobExecutionLoadDTO;
import com.data.datafusion.service.dto.JobInstanceDTO;
import com.data.datafusion.service.jobevent.EventServiceFactory;
import com.data.datafusion.service.jobevent.JobStatusEvent;
import com.data.datafusion.service.jobevent.JobStatusSnapshot;
import com.data.datafusion.service.mapper.JobInstanceMapper;
import jakarta.persistence.criteria.Predicate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Service Implementation for managing {@link com.data.datafusion.domain.JobInstance}.
 */
@Service
@Transactional
public class JobInstanceService {

    private static final Logger LOG = LoggerFactory.getLogger(JobInstanceService.class);

    /**
     * 历史依赖数据缺少 last_interval 时使用的默认有效窗口：24 小时。
     */
    private static final long DEFAULT_DEPEND_LAST_INTERVAL_MS = 24L * 60 * 60 * 1000;

    /** 执行负载统计的最小小时数。 */
    private static final int MIN_LOAD_HOURS = 1;

    /** 执行负载统计的最大小时数（7 天），避免一次查询过大的时间范围。 */
    private static final int MAX_LOAD_HOURS = 168;

    private static final DateTimeFormatter HOUR_LABEL_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    public static ConcurrentHashMap<String, JobInstance> waitingJob = new ConcurrentHashMap<String, JobInstance>();

    private final JobInstanceRepository jobInstanceRepository;

    @Autowired
    JobDependService jobDependService;

    @Autowired(required = false)
    StatusStorageConfigService statusStorageConfigService;

    private final JobRepository jobRepository;

    private final JobInstanceMapper jobInstanceMapper;

    @Autowired(required = false)
    private List<JobContextContributor> jobContextContributors = List.of();

    public JobInstanceService(
        JobInstanceRepository jobInstanceRepository,
        JobRepository jobRepository,
        JobInstanceMapper jobInstanceMapper
    ) {
        this.jobInstanceRepository = jobInstanceRepository;
        this.jobRepository = jobRepository;
        this.jobInstanceMapper = jobInstanceMapper;
    }


    /**
     * Save a jobInstance.
     *
     * @param jobInstanceDTO the entity to save.
     * @return the persisted entity.
     */
    public JobInstanceDTO save(JobInstanceDTO jobInstanceDTO) {
        LOG.debug("Request to save JobInstance : {}", jobInstanceDTO);
        JobInstance jobInstance = jobInstanceMapper.toEntity(jobInstanceDTO);
        normalizeScheduling(jobInstance);
        jobInstance = jobInstanceRepository.save(jobInstance);
        return jobInstanceMapper.toDto(jobInstance);
    }

    /**
     * 每次状态回写独立提交。返回 null 表示事件已过期、重复或最终状态已确定。
     */
    @SkipTenantFilter
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public JobInstance applyJobStatus(JobStatusSnapshot event) {
        JobInstance current = jobInstanceRepository.findByInstanceCode(event.instanceCode())
            .orElseThrow(() -> new IllegalArgumentException("任务实例不存在: " + event.instanceCode()));
        if (StringUtils.hasText(event.tenantId()) && !event.tenantId().equals(current.getTenantId())) {
            throw new IllegalArgumentException("任务状态事件租户不匹配: " + event.instanceCode());
        }

        Long previousStart = JobStatusSnapshot.parseTime(current.getStartTime());
        Long previousEnd = JobStatusSnapshot.parseTime(current.getEndTime());
        Long incomingStart = event.startTime();
        Long incomingEnd = event.endTime();
        boolean running = TaskConstants.TASK_STATUS_RUNNING.equals(event.status());
        // DAG 重试可能再次生成尚未开始执行的子任务中断事件。逻辑时间可区分前后两轮。
        boolean interruptedBeforeStart = TaskConstants.TASK_STATUS_INTERRUPTED.equals(event.status()) && incomingStart == null;
        Long attemptTime = interruptedBeforeStart ? incomingEnd : incomingStart;
        boolean laterAttempt = attemptTime != null &&
            (previousStart == null || attemptTime > previousStart) &&
            (previousEnd == null || attemptTime > previousEnd);
        boolean dagInterruption = JobStatusSnapshot.isTerminal(current.getStatus()) &&
            Objects.equals(current.getParentInstanceCode(), event.parentInstanceCode());
        boolean newDagAttempt = StringUtils.hasText(current.getParentInstanceCode()) &&
            laterAttempt && (!interruptedBeforeStart || dagInterruption);

        if (JobStatusSnapshot.isTerminal(current.getStatus()) && !newDagAttempt) {
            return null;
        }
        if (previousStart != null && ((incomingStart != null && incomingStart < previousStart) ||
            (incomingEnd != null && incomingEnd < previousStart))) {
            return null;
        }
        if (running && TaskConstants.TASK_STATUS_RUNNING.equals(current.getStatus()) &&
            Objects.equals(previousStart, incomingStart)) {
            return null;
        }

        String start = incomingStart == null ? current.getStartTime() : incomingStart.toString();
        if (interruptedBeforeStart && newDagAttempt) {
            start = null;
        }
        String end = incomingEnd == null ? null : incomingEnd.toString();
        String node = StringUtils.hasText(event.execNode()) ? event.execNode() : current.getExecNode();
        String message = newDagAttempt ? null : current.getJobMessage();
        if (StringUtils.hasText(event.jobMessage())) {
            message = event.jobMessage();
        }

        int updated = jobInstanceRepository.updateStatusIfCurrent(
            current.getId(), Objects.toString(current.getTenantId(), "~"),
            Objects.toString(current.getStatus(), "~"),
            Objects.toString(current.getStartTime(), "~"),
            Objects.toString(current.getEndTime(), "~"),
            event.status(), start, end, node, message
        );
        if (updated == 0) {
            throw new OptimisticLockingFailureException("任务实例状态已变化: " + event.instanceCode());
        }
        current.setStatus(event.status());
        current.setStartTime(start);
        current.setEndTime(end);
        current.setExecNode(node);
        current.setJobMessage(message);
        return current;
    }
    public JobInstance save(JobInstance jobInstance) {
        normalizeScheduling(jobInstance);
        jobInstance = jobInstanceRepository.save(jobInstance);
        return jobInstance;
    }

    /**
     * Update a jobInstance.
     *
     * @param jobInstanceDTO the entity to save.
     * @return the persisted entity.
     */
    public JobInstanceDTO update(JobInstanceDTO jobInstanceDTO) {
        LOG.debug("Request to update JobInstance : {}", jobInstanceDTO);
        JobInstance jobInstance = jobInstanceMapper.toEntity(jobInstanceDTO);
        normalizeScheduling(jobInstance);
        jobInstance = jobInstanceRepository.save(jobInstance);
        return jobInstanceMapper.toDto(jobInstance);
    }

    /**
     * Partially update a jobInstance.
     *
     * @param jobInstanceDTO the entity to update partially.
     * @return the persisted entity.
     */
    public Optional<JobInstanceDTO> partialUpdate(JobInstanceDTO jobInstanceDTO) {
        LOG.debug("Request to partially update JobInstance : {}", jobInstanceDTO);

        return jobInstanceRepository
            .findById(jobInstanceDTO.getId())
            .map(existingJobInstance -> {
                jobInstanceMapper.partialUpdate(existingJobInstance, jobInstanceDTO);

                return existingJobInstance;
            })
            .map(jobInstanceRepository::save)
            .map(jobInstanceMapper::toDto);
    }

    /**
     * Get all the jobInstances.
     *
     * @param pageable the pagination information.
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<JobInstanceDTO> findAll(Pageable pageable) {
        return findAll(pageable, null, null, null);
    }

    /**
     * Get all the jobInstances filtered by status.
     *
     * @param pageable the pagination information.
     * @param status   the optional status to filter by (nullable).
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<JobInstanceDTO> findAll(Pageable pageable, String status) {
        return findAll(pageable, status, null, null);
    }

    /**
     * Get all the top-level jobInstances filtered by status and create time range.
     *
     * @param pageable  the pagination information.
     * @param status    the optional status to filter by (nullable).
     * @param startTime the optional inclusive lower bound of create time (nullable).
     * @param endTime   the optional inclusive upper bound of create time (nullable).
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<JobInstanceDTO> findAll(Pageable pageable, String status, ZonedDateTime startTime, ZonedDateTime endTime) {
        LOG.debug(
            "Request to get all JobInstances (exclude DAG sub tasks), status: {}, startTime: {}, endTime: {}",
            status,
            startTime,
            endTime
        );
        Specification<JobInstance> specification = (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(criteriaBuilder.isNull(root.get("parentInstanceCode")));
            if (StringUtils.hasText(status)) {
                predicates.add(criteriaBuilder.equal(root.get("status"), status.trim()));
            }
            if (startTime != null) {
                predicates.add(criteriaBuilder.greaterThanOrEqualTo(root.get("createTime"), startTime));
            }
            if (endTime != null) {
                predicates.add(criteriaBuilder.lessThanOrEqualTo(root.get("createTime"), endTime));
            }
            return criteriaBuilder.and(predicates.toArray(new Predicate[0]));
        };
        return jobInstanceRepository.findAll(specification, pageable).map(jobInstanceMapper::toDto);
    }

    /**
     * 统计最近指定小时内的任务实例执行负载。
     *
     * <p>以调用方时区的整点为桶边界，包含当前未结束的小时；每个小时统计实例创建数量，
     * 并分别给出任务状态和任务类型的分布。统计范围包含 DAG 编排产生的子任务实例。</p>
     *
     * @param hours 统计小时数，范围 1~168
     * @param zone  调用方时区，为空时使用服务器默认时区
     * @return 按小时聚合的执行负载
     */
    @Transactional(readOnly = true)
    public JobExecutionLoadDTO getExecutionLoad(int hours, ZoneId zone) {
        if (hours < MIN_LOAD_HOURS || hours > MAX_LOAD_HOURS) {
            throw new IllegalArgumentException("统计小时数需在 " + MIN_LOAD_HOURS + "~" + MAX_LOAD_HOURS + " 之间");
        }

        ZoneId targetZone = zone == null ? ZoneId.systemDefault() : zone;
        ZonedDateTime endExclusive = ZonedDateTime.now(targetZone).truncatedTo(ChronoUnit.HOURS).plusHours(1);
        ZonedDateTime start = endExclusive.minusHours(hours);

        Map<ZonedDateTime, JobExecutionLoadDTO.HourBucket> buckets = new LinkedHashMap<>();
        for (int i = 0; i < hours; i++) {
            ZonedDateTime bucketStart = start.plusHours(i);
            JobExecutionLoadDTO.HourBucket bucket = new JobExecutionLoadDTO.HourBucket();
            bucket.setStart(bucketStart);
            bucket.setEnd(bucketStart.plusHours(1));
            bucket.setLabel(HOUR_LABEL_FORMATTER.format(bucketStart));
            buckets.put(bucketStart, bucket);
        }

        long totalCount = 0;
        for (JobInstanceRepository.JobLoadPoint point : jobInstanceRepository.findExecutionLoadPoints(start, endExclusive)) {
            if (point.getCreateTime() == null) {
                continue;
            }
            ZonedDateTime bucketStart = point
                .getCreateTime()
                .withZoneSameInstant(targetZone)
                .truncatedTo(ChronoUnit.HOURS);
            JobExecutionLoadDTO.HourBucket bucket = buckets.get(bucketStart);
            if (bucket == null) {
                continue;
            }
            bucket.setTotal(bucket.getTotal() + 1);
            bucket.getStatusCounts().merge(normalizeDistributionKey(point.getStatus()), 1L, Long::sum);
            bucket.getTypeCounts().merge(normalizeDistributionKey(point.getType()), 1L, Long::sum);
            totalCount++;
        }

        JobExecutionLoadDTO result = new JobExecutionLoadDTO();
        result.setHours(hours);
        result.setStartTime(start);
        result.setEndTime(endExclusive);
        result.setTotalCount(totalCount);
        result.setBuckets(new ArrayList<>(buckets.values()));
        return result;
    }

    private static String normalizeDistributionKey(String value) {
        return StringUtils.hasText(value) ? value : "UNKNOWN";
    }

    /**
     * 查询某个 DAG 编排实例下的子任务实例列表。
     *
     * @param parentInstanceCode DAG 顶层实例代码
     * @return 子任务实例列表
     */
    @Transactional(readOnly = true)
    public List<JobInstanceDTO> findSubInstances(String parentInstanceCode) {
        return findSubInstances(parentInstanceCode, false);
    }

    /**
     * 查询某个 DAG 编排实例下的子任务实例列表。
     *
     * @param parentInstanceCode DAG 顶层实例代码
     * @param recursive          是否递归返回所有后代实例
     * @return 子任务实例列表
     */
    @Transactional(readOnly = true)
    public List<JobInstanceDTO> findSubInstances(String parentInstanceCode, boolean recursive) {
        LOG.debug("Request to get sub JobInstances by parentInstanceCode: {}, recursive: {}", parentInstanceCode, recursive);
        if (!recursive) {
            return jobInstanceRepository
                .findByParentInstanceCodeOrderByIdAsc(parentInstanceCode)
                .stream()
                .map(jobInstanceMapper::toDto)
                .collect(Collectors.toList());
        }
        List<JobInstance> descendants = new ArrayList<>();
        collectSubInstances(parentInstanceCode, descendants, new HashSet<>());
        return descendants.stream().map(jobInstanceMapper::toDto).collect(Collectors.toList());
    }

    private void collectSubInstances(String parentInstanceCode, List<JobInstance> descendants, Set<String> visited) {
        for (JobInstance child : jobInstanceRepository.findByParentInstanceCodeOrderByIdAsc(parentInstanceCode)) {
            if (StringUtils.hasText(child.getInstanceCode()) && !visited.add(child.getInstanceCode())) {
                continue;
            }
            descendants.add(child);
            if (StringUtils.hasText(child.getInstanceCode())) {
                collectSubInstances(child.getInstanceCode(), descendants, visited);
            }
        }
    }

    @Transactional(readOnly = true)
    public Page<JobInstanceDTO> findAllByJobCode(String jobCode, Pageable pageable) {
        LOG.debug("Request to get JobInstances by jobCode: {}", jobCode);
        return jobInstanceRepository.findAllByJobCode(jobCode, pageable).map(this::toDtoWithParentJobName);
    }

    /**
     * 转换为 DTO，并补充父任务名称（DAG 编排产生的子任务实例）。
     */
    private JobInstanceDTO toDtoWithParentJobName(JobInstance jobInstance) {
        JobInstanceDTO dto = jobInstanceMapper.toDto(jobInstance);
        if (StringUtils.hasText(jobInstance.getParentInstanceCode())) {
            jobInstanceRepository
                .findByInstanceCode(jobInstance.getParentInstanceCode())
                .ifPresent(parent -> dto.setParentJobName(parent.getJobName()));
        }
        return dto;
    }

    /**
     * Get one jobInstance by id.
     *
     * @param id the id of the entity.
     * @return the entity.
     */
    @Transactional(readOnly = true)
    public Optional<JobInstanceDTO> findOne(String id) {
        LOG.debug("Request to get JobInstance : {}", id);
        return jobInstanceRepository.findById(id).map(jobInstanceMapper::toDto);
    }

    public JobInstance findOneJobInstance(String id) {
        return jobInstanceRepository.findById(id).orElse(null);
    }

    public JobInstance findOneJobInstanceByInstanceCode(String instanceCode) {
        return jobInstanceRepository.findByInstanceCode(instanceCode).orElse(null);
    }

    /**
     * Delete the jobInstance by id.
     *
     * @param id the id of the entity.
     */
    public void delete(String id) {
        LOG.debug("Request to delete JobInstance : {}", id);
        jobInstanceRepository.deleteById(id);
    }

    public JobInstance findLastInstance(String parentJobCode) {
        return jobInstanceRepository.findLastInstance(parentJobCode, TaskConstants.TASK_STATUS_SUCCESSFUL);
    }

    public List<JobInstance> findByStatus(String status) {
        return jobInstanceRepository.findByStatus(status);
    }

    /**
     * 根据任务代码和状态查询任务实例
     *
     * @param jobCode 任务代码
     * @param status  任务状态
     * @return 任务实例列表
     */
    public List<JobInstance> findByJobCodeAndStatus(String jobCode, String status) {
        return jobInstanceRepository.findByJobCodeAndStatus(jobCode, status);
    }

    public void startInstance(JobInstance jobInstance) {
        //设置当前任务实例状态为appending，并保存
        jobInstance.setStatus(TaskConstants.TASK_STATUS_APPENDING);
        save(jobInstance);
        if (jobInstance.getStatusStorageConfig() == null) {
            // 随任务事件下发给 worker，避免 worker 执行时再读取 dp_service_config。
            jobInstance.setStatusStorageConfig(resolveStatusStorageConfig(jobInstance));
        }
        //如果任务类型是DAG，获取DAG里面的任务节点，并生成子任务的实例并保存.
        //TODO 切换到任务编排里面取生成具体任务定义
        if (jobInstance.getType().equals(TaskConstants.TASK_TYPE_DAG)) {
            FlowInstance flowInstance = buildFlowInstance(jobInstance);
            jobInstance.setJobContext(JSONObject.toJSONString(flowInstance));
        }
        //发送任务执行事件，worker会接收并执行。
        //必须在事务提交后再投递启动事件：否则执行 worker 会在实例落库前就变更状态，
        //而状态事件处理线程按 instanceCode 回查数据库时读不到该实例，导致运行状态丢失，实例一直停留在 APPENDING。
        JobStatusEvent startJobEvent = new JobStatusEvent();
        startJobEvent.setJobInstance(jobInstance);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        EventServiceFactory.getEventService().pushStartJobEvent(startJobEvent);
                    }
                }
            );
        } else {
            EventServiceFactory.getEventService().pushStartJobEvent(startJobEvent);
        }
    }

    /**
     * 记录“调度阶段”失败（构建实例、解析编排、组装数据源等），避免异常在落库前抛出后
     * 既不产生实例、也无法在任务实例列表和告警中看到失败原因。
     *
     * <p>使用独立事务：调用方的 {@link #startInstance(JobInstance)} 可能因构建子实例失败而回滚，
     * 这里需要在其回滚后仍然把父实例保存为 {@code FAILED}。</p>
     *
     * @param jobCode     Quartz 任务编码（任务 ID）。
     * @param jobInstance 已构建的实例，允许为 {@code null}。
     * @param error       调度阶段异常。
     * @return 已保存（或尽力保存）的失败实例。
     */
    @SkipTenantFilter
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public JobInstance recordDispatchFailure(String jobCode, JobInstance jobInstance, Throwable error) {
        JobInstance failed = jobInstance;
        try {
            if (failed == null) {
                failed = new JobInstance();
                failed.setJobCode(jobCode);
                failed.setJobName(jobCode);
                failed.setInstanceCode(buildInstanceCode(jobCode));
                failed.setCreateTime(ZonedDateTime.now());
                if (StringUtils.hasText(jobCode)) {
                    // 调度线程可能尚未设置租户上下文，这里直接按任务所属租户落库，保证实例可见。
                    Job job = jobRepository.findById(jobCode).orElse(null);
                    if (job != null) {
                        failed.setJobName(job.getJobName());
                        failed.setType(job.getType());
                        failed.setProject(job.getProject());
                        failed.setTenantId(job.getTenantId());
                        failed.setRetryCount(job.getRetryCount());
                        failed.setTimeoutSeconds(job.getTimeoutSeconds());
                        failed.setPriority(normalizePriority(job.getPriority()));
                    }
                }
            }
            if (failed.getCreateTime() == null) {
                failed.setCreateTime(ZonedDateTime.now());
            }
            if (!StringUtils.hasText(failed.getJobCode())) {
                failed.setJobCode(jobCode);
            }
            if (!StringUtils.hasText(failed.getJobName())) {
                failed.setJobName(failed.getJobCode());
            }
            if (!StringUtils.hasText(failed.getInstanceCode())) {
                failed.setInstanceCode(buildInstanceCode(jobCode));
            }
            if (failed.getTenantId() == null && TenantContext.getTenantId() != null) {
                failed.setTenantId(String.valueOf(TenantContext.getTenantId()));
            }
            long now = System.currentTimeMillis();
            if (!StringUtils.hasText(failed.getStartTime())) {
                failed.setStartTime(String.valueOf(now));
            }
            failed.setEndTime(String.valueOf(now));
            failed.setStatus(TaskConstants.TASK_STATUS_FAILED);
            failed.setJobMessage(dispatchFailureMessage(error));
            return save(failed);
        } catch (Exception recordError) {
            LOG.error("记录调度失败实例失败: jobCode={}", jobCode, recordError);
            return failed;
        }
    }

    private static String dispatchFailureMessage(Throwable error) {
        String message = error == null ? null : error.getMessage();
        if (message == null || message.isBlank()) {
            message = error == null ? "未知错误" : error.getClass().getSimpleName();
        }
        String detail = message.length() > 2000 ? message.substring(0, 2000) + "..." : message;
        return "调度触发失败：" + detail;
    }

    /**
     * 解析任务所属租户的状态存储配置。解析失败时返回 null，由 worker 回退到数据库读取，
     * 不影响任务投递本身。
     */
    private StatusStorageConfig resolveStatusStorageConfig(JobInstance jobInstance) {
        if (statusStorageConfigService == null) {
            return null;
        }
        try {
            String tenantId = jobInstance.getTenantId();
            Long currentTenantId = TenantContext.getTenantId();
            if (tenantId != null && currentTenantId != null && tenantId.trim().equals(String.valueOf(currentTenantId))) {
                return statusStorageConfigService.getConfig();
            }
            return statusStorageConfigService.getConfigForTenant(tenantId);
        } catch (Exception e) {
            LOG.warn(
                "解析状态存储配置失败，worker 将回退数据库读取: instanceCode={}",
                jobInstance.getInstanceCode(),
                e
            );
            return null;
        }
    }

    public FlowInstance buildFlowInstance(JobInstance jobInstance) {
        Set<String> dagPath = new LinkedHashSet<>();
        if (StringUtils.hasText(jobInstance.getJobCode())) {
            dagPath.add(jobInstance.getJobCode());
        }
        return buildFlowInstance(jobInstance, dagPath, 0);
    }

    private FlowInstance buildFlowInstance(JobInstance jobInstance, Set<String> dagPath, int depth) {
        Flow flow = parseDagFlow(jobInstance);
        FlowInstance flowInstance = new FlowInstance();
        flowInstance.setJobDepends(flow.getJobDepends());
        int parentPriority = normalizePriority(jobInstance.getPriority());
        for (Job job : flow.getJobs()) {
            JobInstance subJobInstance = buildJobInstance(job.getId());
            subJobInstance.setSubJob(true);
            subJobInstance.setParentInstanceCode(jobInstance.getInstanceCode());
            // DAG 以父任务优先级为准，子任务统一继承，避免节点优先级影响整体编排调度。
            subJobInstance.setPriority(parentPriority);
            subJobInstance.setStatus(TaskConstants.TASK_STATUS_APPENDING);
            subJobInstance.setCreateTime(ZonedDateTime.now());

            // 子编排需要递归展开，把自身的任务实例树写入 jobContext，供 DAGTask 执行时直接使用。
            if (TaskConstants.TASK_TYPE_DAG.equalsIgnoreCase(subJobInstance.getType())) {
                int nestedDepth = depth + 1;
                if (nestedDepth > TaskConstants.MAX_DAG_NESTING_DEPTH) {
                    throw new IllegalStateException(
                        "任务编排嵌套层级不能超过 " + TaskConstants.MAX_DAG_NESTING_DEPTH + " 层: " + subJobInstance.getJobCode()
                    );
                }
                if (!dagPath.add(subJobInstance.getJobCode())) {
                    throw new IllegalStateException(
                        "任务编排存在循环嵌套: " + String.join(" -> ", dagPath) + " -> " + subJobInstance.getJobCode()
                    );
                }
                try {
                    FlowInstance nestedFlowInstance = buildFlowInstance(subJobInstance, dagPath, nestedDepth);
                    subJobInstance.setJobContext(JSONObject.toJSONString(nestedFlowInstance));
                } finally {
                    dagPath.remove(subJobInstance.getJobCode());
                }
            }

            save(subJobInstance);
            flowInstance.getJobInstances().add(subJobInstance);
        }
        return flowInstance;
    }

    private Flow parseDagFlow(JobInstance jobInstance) {
        try {
            Flow flow = JSONObject.parseObject(jobInstance.getJobContext(), Flow.class);
            if (flow == null || flow.getJobs() == null) {
                throw new IllegalStateException("任务编排没有可执行的子任务: " + jobInstance.getJobCode());
            }
            return flow;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("编排内容解析失败: " + jobInstance.getJobCode(), e);
        }
    }

    public void waitingInstance(JobInstance jobInstance) {
        //如果存在多个同一个任务的等待实例，设置为之前的任务为超时状态
        List<JobInstance> lastJobInstances = jobInstanceRepository.findByJobCodeAndStatus(
            jobInstance.getJobCode(),
            TaskConstants.TASK_STATUS_WAITING
        );
        for (JobInstance lastJobInstance : lastJobInstances) {
            lastJobInstance.setStartTime(String.valueOf(System.currentTimeMillis()));
            lastJobInstance.setEndTime(String.valueOf(System.currentTimeMillis()));
            lastJobInstance.setStatus(TaskConstants.TASK_STATUS_TIMEOUT);
            save(lastJobInstance);
        }
        jobInstance.setStatus(TaskConstants.TASK_STATUS_WAITING);
        save(jobInstance);
        //        waitingJob.put(jobInstance.getJobCode(), jobInstance);
    }

    public boolean checkDependIsNullOrSuccess(JobInstance currentJobInstance) {
        List<JobDepend> jobDependList = jobDependService.findByChildJobCode(currentJobInstance.getJobCode());
        if (jobDependList.isEmpty()) {
            return true;
        }
        boolean isDependSuccess = true;
        for (JobDepend jobDepend : jobDependList) {
            JobInstance jobInstance = findLastInstance(jobDepend.getParentJobCode());
            if (jobInstance == null) {
                isDependSuccess = false;
                break;
            }
            long lastInterval = jobDepend.getLastInterval() == null
                ? DEFAULT_DEPEND_LAST_INTERVAL_MS
                : jobDepend.getLastInterval();
            if (
                currentJobInstance.getCreateTime().toInstant().toEpochMilli() - jobInstance.getCreateTime().toInstant().toEpochMilli() >
                lastInterval
            ) {
                isDependSuccess = false;
                break;
            }
        }
        return isDependSuccess;
    }

    public JobInstance buildJobInstance(String jobId) {
        Job job = jobRepository.findById(jobId).orElseThrow(() -> new IllegalStateException("任务不存在或已删除: " + jobId));
        JobInstance jobInstance = new JobInstance();
        jobInstance.setJobName(job.getJobName());
        jobInstance.setInstanceCode(buildInstanceCode(job.getId()));
        jobInstance.setType(job.getType());
        jobInstance.setJobCode(String.valueOf(job.getId()));
        jobInstance.setTenantId(job.getTenantId());
        jobInstance.setRetryCount(job.getRetryCount() == null ? 0 : job.getRetryCount());
        jobInstance.setTimeoutSeconds(job.getTimeoutSeconds() == null ? 0 : job.getTimeoutSeconds());
        jobInstance.setPriority(normalizePriority(job.getPriority()));
        if (TaskConstants.TASK_TYPE_SQL.equals(job.getType())) {
            jobInstance.setJobContext(SqlTaskContextAssembler.assemble(job.getJobContext(), job.getTenantId()));
        } else if (TaskConstants.TASK_TYPE_DATASET.equals(job.getType())) {
            jobInstance.setJobContext(DatasetTaskContextAssembler.assemble(job.getJobContext(), job.getTenantId()));
        } else if (TaskConstants.TASK_TYPE_DATA_QUALITY.equals(job.getType())) {
            jobInstance.setJobContext(
                DataQualityTaskContextAssembler.assemble(job.getJobContext(), jobInstance.getInstanceCode())
            );
        } else {
            jobInstance.setJobContext(assembleJobContext(job.getJobContext(), job.getType(), jobInstance.getInstanceCode()));
        }
        //        jobInstance.setParameter();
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
     * 生成任务实例编码。追加随机后缀，避免同一毫秒内构建多个实例（尤其是嵌套编排复用同一子编排）时编码重复。
     */
    private String buildInstanceCode(String jobId) {
        return jobId + "-" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private void normalizeScheduling(JobInstance jobInstance) {
        if (jobInstance.getRetryCount() == null) {
            jobInstance.setRetryCount(0);
        }
        if (jobInstance.getTimeoutSeconds() == null) {
            jobInstance.setTimeoutSeconds(0);
        }
        jobInstance.setPriority(normalizePriority(jobInstance.getPriority()));
    }

    private int normalizePriority(Integer priority) {
        return TaskConstants.isValidPriority(priority) ? priority : TaskConstants.DEFAULT_PRIORITY;
    }
}
