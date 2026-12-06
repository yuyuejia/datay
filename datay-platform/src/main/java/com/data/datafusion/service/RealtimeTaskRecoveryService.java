package com.data.datafusion.service;

import com.data.datafusion.config.DeploymentProperties;
import com.data.datafusion.config.SkipTenantFilter;
import com.data.datafusion.domain.ETLTask;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.ETLTaskRepository;
import com.data.datafusion.repository.JobInstanceRepository;
import com.data.datafusion.security.TenantContext;
import com.data.datafusion.service.cluster.LeaderElection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 实时任务启动对账服务。
 *
 * <p>实时任务（{@link TaskConstants#ETL_TASK_KIND_STREAM}）是常驻任务，运行态只存在于执行
 * worker 的进程内存中。应用重启后数据库里的任务实例可能仍停留在 {@code RUNNING}，但线程早已
 * 停止。本服务在 master 启动完成后做一次对账：</p>
 *
 * <ol>
 *     <li>查询所有 {@code RUNNING} 的顶层任务实例；</li>
 *     <li>只保留对应的 ETL 实时任务；</li>
 *     <li>本机实例查询执行线程池，其他节点按 {@code execNode} 调用 worker 的运行状态接口；</li>
 *     <li>确认已经停止的实例标记为 {@code INTERRUPTED}，并重新投递实时任务。</li>
 * </ol>
 *
 * <p>只在 master（集群模式下为 Leader master）启动时执行一次，避免 worker 或多个 master
 * 重复恢复。重新投递沿用原 Job 编码，因此 CDC 位点等状态仍可续用。</p>
 */
@Service
@SkipTenantFilter
public class RealtimeTaskRecoveryService {

    private static final Logger LOG = LoggerFactory.getLogger(RealtimeTaskRecoveryService.class);

    private static final String RECOVERY_MESSAGE = "master 启动对账：执行节点未运行该实例，已自动恢复";

    private final DeploymentProperties deploymentProperties;

    private final JobInstanceRepository jobInstanceRepository;

    private final ETLTaskRepository etlTaskRepository;

    private final ETLTaskService etlTaskService;

    private final JobInstanceService jobInstanceService;

    private final WorkerLogForwardService workerLogForwardService;

    @Autowired(required = false)
    private LeaderElection leaderElection;

    @Value("${development.stream.recovery.enabled:true}")
    private boolean enabled = true;

    /** 远程 worker 状态查询失败时的重试次数。 */
    @Value("${development.stream.recovery.remote-retry-times:3}")
    private int remoteRetryTimes = 3;

    /** 远程 worker 状态查询重试间隔（毫秒）。 */
    @Value("${development.stream.recovery.remote-retry-interval-ms:1000}")
    private long remoteRetryIntervalMs = 1000L;

    private final AtomicBoolean recovered = new AtomicBoolean(false);

    public RealtimeTaskRecoveryService(
        DeploymentProperties deploymentProperties,
        JobInstanceRepository jobInstanceRepository,
        ETLTaskRepository etlTaskRepository,
        ETLTaskService etlTaskService,
        JobInstanceService jobInstanceService,
        WorkerLogForwardService workerLogForwardService
    ) {
        this.deploymentProperties = deploymentProperties;
        this.jobInstanceRepository = jobInstanceRepository;
        this.etlTaskRepository = etlTaskRepository;
        this.etlTaskService = etlTaskService;
        this.jobInstanceService = jobInstanceService;
        this.workerLogForwardService = workerLogForwardService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        recover();
    }

    /**
     * 执行一次启动对账。包级可见，便于单元测试直接触发。
     */
    void recover() {
        if (!enabled) {
            LOG.info("实时任务启动对账已关闭，跳过");
            return;
        }
        if (!deploymentProperties.isSchedulerEnabled()) {
            LOG.debug("当前节点不具备调度能力，跳过实时任务启动对账");
            return;
        }
        if (deploymentProperties.isClusterMode()) {
            if (leaderElection == null || !leaderElection.isMaster()) {
                LOG.info("当前节点不是 Leader master，跳过实时任务启动对账");
                return;
            }
        }
        if (!recovered.compareAndSet(false, true)) {
            return;
        }

        // 先查出实时任务的 Job 编码，再按编码查实例，避免 dp_job_instance.job_code 与
        // dp_etl_task.job_id 跨表比较时因排序规则不同触发 Illegal mix of collations。
        List<String> streamJobCodes = etlTaskRepository.findJobIdsByType(TaskConstants.ETL_TASK_KIND_STREAM);
        if (streamJobCodes == null || streamJobCodes.isEmpty()) {
            LOG.info("实时任务启动对账完成，没有运行中的流式任务实例");
            return;
        }

        List<JobInstance> runningInstances = jobInstanceRepository.findTopLevelInstancesByStatusAndJobCodes(
            TaskConstants.TASK_STATUS_RUNNING,
            streamJobCodes
        );
        if (runningInstances == null || runningInstances.isEmpty()) {
            LOG.info("实时任务启动对账完成，没有运行中的流式任务实例");
            return;
        }

        Map<String, List<JobInstance>> groups = new LinkedHashMap<>();
        for (JobInstance instance : runningInstances) {
            if (instance == null || !StringUtils.hasText(instance.getJobCode())) {
                continue;
            }
            String groupKey = tenantKey(instance.getTenantId()) + "|" + instance.getJobCode();
            groups.computeIfAbsent(groupKey, key -> new ArrayList<>()).add(instance);
        }

        int recoveredCount = 0;
        for (List<JobInstance> instances : groups.values()) {
            if (recoverGroup(instances)) {
                recoveredCount++;
            }
        }
        LOG.info("实时任务启动对账完成，检查任务组 {} 个，恢复 {} 个", groups.size(), recoveredCount);
    }

    /**
     * 对单个实时任务的多条 RUNNING 实例做对账。
     *
     * @return 是否重新投递了任务
     */
    private boolean recoverGroup(List<JobInstance> instances) {
        JobInstance first = instances.get(0);
        String jobCode = first.getJobCode();
        Long tenantId = parseTenantId(first.getTenantId());
        if (tenantId == null) {
            LOG.warn("任务实例缺少有效租户，跳过启动对账: jobCode={}, instanceCode={}", jobCode, first.getInstanceCode());
            return false;
        }

        TenantContext.setTenantId(tenantId);
        try {
            ETLTask task = etlTaskRepository.findByJobId(jobCode).orElse(null);
            if (task == null) {
                LOG.warn("实时任务实例对应的任务不存在，跳过启动对账: jobCode={}", jobCode);
                return false;
            }
            if (!TaskConstants.ETL_TASK_KIND_STREAM.equalsIgnoreCase(task.getType())) {
                return false;
            }
            if (deploymentProperties.isClusterMode() && instances.stream().anyMatch(i -> !StringUtils.hasText(i.getExecNode()))) {
                LOG.warn("集群模式下任务实例缺少执行节点，跳过启动对账: jobCode={}", jobCode);
                return false;
            }
            if (hasNewerPendingInstance(jobCode, instances)) {
                LOG.info("实时任务已有更新的待执行实例，跳过启动对账: jobCode={}", jobCode);
                return false;
            }

            boolean alive = false;
            for (JobInstance instance : instances) {
                Boolean running = resolveRunningState(instance);
                if (Boolean.TRUE.equals(running)) {
                    alive = true;
                    break;
                }
            }
            if (alive) {
                LOG.info("实时任务仍在执行节点运行，无需恢复: jobCode={}", jobCode);
                return false;
            }

            markInterrupted(instances);
            etlTaskService.executeOnce(task.getId());
            LOG.info(
                "已恢复实时任务: taskId={}, jobCode={}, staleInstances={}",
                task.getId(),
                jobCode,
                instances.size()
            );
            return true;
        } catch (Exception e) {
            LOG.error("实时任务启动对账失败: jobCode={}", jobCode, e);
            return false;
        } finally {
            TenantContext.clear();
        }
    }

    /**
     * 同一任务是否已经存在比这些 RUNNING 实例更新的待执行实例。
     *
     * <p>避免上一次恢复已经投递、但 worker 尚未取走的实例被再次投递。</p>
     */
    private boolean hasNewerPendingInstance(String jobCode, List<JobInstance> runningInstances) {
        JobInstance latest = jobInstanceRepository.findFirstByJobCodeOrderByCreateTimeDesc(jobCode).orElse(null);
        if (latest == null || runningInstances.stream().anyMatch(instance -> Objects.equals(instance.getId(), latest.getId()))) {
            return false;
        }
        String status = latest.getStatus();
        return isPendingStatus(status);
    }

    private boolean isPendingStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return false;
        }
        return switch (status.trim().toUpperCase()) {
            case "APPENDING", "STARTING", "WAITING", "RUNNING" -> true;
            default -> false;
        };
    }

    /**
     * 解析实例是否仍在运行。远程查询失败时按配置重试，仍无法确认则返回 null。
     */
    private Boolean resolveRunningState(JobInstance instance) {
        int attempts = Math.max(1, remoteRetryTimes);
        for (int attempt = 1; attempt <= attempts; attempt++) {
            Boolean running = workerLogForwardService.isInstanceRunning(instance);
            if (running != null) {
                return running;
            }
            if (attempt < attempts && !sleepBeforeRetry()) {
                return null;
            }
        }
        LOG.warn(
            "无法确认任务实例运行状态，按已停止处理: jobCode={}, instanceCode={}, execNode={}",
            instance.getJobCode(),
            instance.getInstanceCode(),
            instance.getExecNode()
        );
        return null;
    }

    private boolean sleepBeforeRetry() {
        try {
            Thread.sleep(remoteRetryIntervalMs);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void markInterrupted(List<JobInstance> instances) {
        long now = System.currentTimeMillis();
        for (JobInstance instance : instances) {
            instance.setStatus(TaskConstants.TASK_STATUS_INTERRUPTED);
            instance.setEndTime(String.valueOf(now));
            instance.setJobMessage(RECOVERY_MESSAGE);
            jobInstanceService.save(instance);
        }
    }

    private Long parseTenantId(String tenantId) {
        if (!StringUtils.hasText(tenantId)) {
            return null;
        }
        try {
            return Long.valueOf(tenantId.trim());
        } catch (NumberFormatException e) {
            LOG.warn("任务实例租户 id 非法，跳过启动对账: {}", tenantId);
            return null;
        }
    }

    private String tenantKey(String tenantId) {
        return tenantId == null ? "" : tenantId;
    }
}
