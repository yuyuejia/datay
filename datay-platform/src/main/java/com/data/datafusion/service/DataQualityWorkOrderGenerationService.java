package com.data.datafusion.service;

import com.data.datafusion.domain.DataQualityTask;
import com.data.datafusion.domain.DataQualityWorkOrder;
import com.data.datafusion.domain.Tenant;
import com.data.datafusion.repository.DataQualityTaskRepository;
import com.data.datafusion.repository.DataQualityWorkOrderRepository;
import com.data.datafusion.repository.TenantRepository;
import com.data.datafusion.security.TenantContext;
import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.DataQualityResultDTO;
import com.data.datafusion.service.dto.DataQualityRuleResultDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderGenerationDTO;
import com.data.datafusion.service.dto.datamap.DataMapAssetTypes;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import com.data.datafusion.service.dto.datamap.DataMapSearchItemDTO;
import com.data.datafusion.service.dto.datamap.DataMapSearchResultDTO;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * 从数据质量检核任务生成质量工单。
 *
 * <p>自动模式在定时/手动执行完成后由任务状态事件触发；手动模式通过任务接口按最近一次
 * 或指定执行结果生成。两类入口使用同一套汇总与去重逻辑：一次执行只生成一张任务级工单，
 * 汇总全部不通过/告警规则；同一任务存在未关闭工单时不重复建单，关闭后再次复发会创建新工单。</p>
 */
@Service
public class DataQualityWorkOrderGenerationService {

    private static final Logger LOG = LoggerFactory.getLogger(DataQualityWorkOrderGenerationService.class);

    private static final String TASK_REF_SUFFIX = "::__TASK__";

    private static final int TITLE_MAX_LENGTH = 255;

    private static final int DESCRIPTION_MAX_LENGTH = 4000;

    private final DataQualityTaskRepository taskRepository;

    private final DataQualityResultService resultService;

    private final DataQualityWorkOrderRepository workOrderRepository;

    private final DataQualityWorkOrderService workOrderService;

    private final DataMapQueryService dataMapQueryService;

    private final TenantRepository tenantRepository;

    public DataQualityWorkOrderGenerationService(
        DataQualityTaskRepository taskRepository,
        DataQualityResultService resultService,
        DataQualityWorkOrderRepository workOrderRepository,
        DataQualityWorkOrderService workOrderService,
        DataMapQueryService dataMapQueryService,
        TenantRepository tenantRepository
    ) {
        this.taskRepository = taskRepository;
        this.resultService = resultService;
        this.workOrderRepository = workOrderRepository;
        this.workOrderService = workOrderService;
        this.dataMapQueryService = dataMapQueryService;
        this.tenantRepository = tenantRepository;
    }

    /**
     * 质检任务执行完成后的自动建单入口。
     *
     * <p>由 JobStatusEventHandler 异步调用，因此需要显式恢复租户上下文；
     * 只有开启 {@code autoCreateWorkOrder} 的任务才会生成工单。</p>
     */
    @Async
    public void generateForInstanceAsync(String jobInstanceId, String jobCode, String tenantId) {
        if (jobInstanceId == null || jobInstanceId.isBlank()) {
            return;
        }
        Long previousTenantId = TenantContext.getTenantId();
        String previousTenantCode = TenantContext.getTenantCode();
        try {
            if (tenantId != null && !tenantId.isBlank()) {
                Long tenantIdValue = Long.valueOf(tenantId);
                TenantContext.setTenantId(tenantIdValue);
                // 文件存储按租户 code 生成 tenants/{code} 前缀，异步线程必须补齐 code，
                // 否则会去错误的 tenants/{id} 目录读取质量结果文件。
                Tenant tenant = tenantRepository.findById(tenantIdValue).orElse(null);
                if (tenant != null) {
                    TenantContext.setTenantCode(tenant.getCode());
                }
            }
            // 先用 jobCode 判断任务是否开启自动建单，避免未开启的任务也去读取质量结果文件。
            DataQualityTask task = jobCode == null ? null : taskRepository.findByJobId(jobCode).orElse(null);
            if (task == null || !Boolean.TRUE.equals(task.getAutoCreateWorkOrder())) {
                return;
            }
            resultService
                .findByJobInstanceId(jobInstanceId)
                .ifPresent(result -> {
                    if (result.getTaskId() != null && !result.getTaskId().equals(task.getId())) {
                        return;
                    }
                    try {
                        generate(task, result, true);
                    } catch (Exception e) {
                        LOG.warn(
                            "质检任务 {} 自动生成质量工单失败（实例 {}）：{}",
                            task.getTaskName(),
                            result.getInstanceCode(),
                            e.getMessage(),
                            e
                        );
                    }
                });
        } catch (Exception e) {
            LOG.error("处理质检任务实例 {} 自动建单时发生异常", jobInstanceId, e);
        } finally {
            if (previousTenantId == null && previousTenantCode == null) {
                TenantContext.clear();
            } else {
                TenantContext.setTenantId(previousTenantId);
                TenantContext.setTenantCode(previousTenantCode);
            }
        }
    }

    /**
     * 手工从质检任务生成质量工单。
     *
     * @param taskId   质检任务 ID
     * @param resultId 指定执行实例 ID；为空时使用最近一次执行结果
     */
    public DataQualityWorkOrderGenerationDTO generateForTask(String taskId, String resultId) {
        DataQualityTask task = taskRepository
            .findById(taskId)
            .orElseThrow(() -> new IllegalArgumentException("数据质量任务不存在: " + taskId));
        DataQualityResultDTO result = resultId == null || resultId.isBlank()
            ? resultService
                .findLatestByTaskId(taskId)
                .orElseThrow(() -> new IllegalArgumentException("该质检任务暂无执行结果，请先执行一次检核"))
            : resultService
                .findOne(resultId)
                .orElseThrow(() -> new IllegalArgumentException("质检执行结果不存在: " + resultId));
        if (result.getTaskId() != null && !result.getTaskId().equals(taskId)) {
            throw new IllegalArgumentException("执行结果不属于当前质检任务");
        }
        String status = result.getStatus() == null ? "" : result.getStatus().toUpperCase(Locale.ROOT);
        if ("RUNNING".equals(status) || "APPENDING".equals(status)) {
            throw new IllegalArgumentException("质检任务正在执行，请等待执行完成后再生成质量工单");
        }
        return generate(task, result, false);
    }

    private synchronized DataQualityWorkOrderGenerationDTO generate(
        DataQualityTask task,
        DataQualityResultDTO result,
        boolean automatic
    ) {
        List<DataQualityWorkOrderDTO> created = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        int generated = 0;
        int skipped = 0;
        int failed = 0;

        List<DataQualityRuleResultDTO> failedRules = actionableRules(task, result);
        boolean executionFailure = failedRules.isEmpty() && isExecutionFailure(result);
        if (failedRules.isEmpty() && !executionFailure) {
            messages.add("本次执行没有不通过或告警规则，无需生成质量工单");
            return summary(task, result, generated, skipped, failed, created, messages);
        }

        Optional<DataMapNodeDTO> assetNode = resolveAssetNode(task);
        if (assetNode.isEmpty()) {
            String message =
                "未在数据地图中找到检核表「" +
                taskTable(task) +
                "」对应的资产，请先刷新数据地图，或在资产目录中维护该资产的数据权责";
            messages.add(message);
            if (!automatic) {
                throw new IllegalArgumentException(message);
            }
            LOG.warn("质检任务 {} 自动建单跳过：{}", task.getTaskName(), message);
            return summary(task, result, generated, skipped, failed, created, messages);
        }

        // 一个质检任务只保留一张未关闭工单；历史按规则拆分的未关闭工单也视为已存在，
        // 避免升级后对同一任务重复建单。
        if (existsOpenTaskWorkOrder(task.getId())) {
            skipped = 1;
            messages.add("该质检任务已有未关闭的质量工单，已跳过");
            logGeneration(task, automatic, generated, skipped, failed);
            return summary(task, result, generated, skipped, failed, created, messages);
        }

        String refKey = task.getId() + TASK_REF_SUFFIX;
        try {
            DataQualityWorkOrderDTO payload = executionFailure
                ? buildExecutionFailureDto(task, result, assetNode.get(), refKey)
                : buildTaskWorkOrderDto(task, result, assetNode.get(), failedRules, refKey);
            DataQualityWorkOrderDTO workOrder = workOrderService.create(payload);
            if (workOrder != null) {
                created.add(workOrder);
            }
            generated = 1;
        } catch (Exception e) {
            failed = 1;
            messages.add("质量工单创建失败：" + e.getMessage());
            LOG.warn("创建质检任务工单失败: taskId={}", task.getId(), e);
        }

        logGeneration(task, automatic, generated, skipped, failed);
        return summary(task, result, generated, skipped, failed, created, messages);
    }

    private void logGeneration(DataQualityTask task, boolean automatic, int generated, int skipped, int failed) {
        if (automatic) {
            LOG.info(
                "质检任务 {} 自动生成质量工单完成：生成 {}，跳过 {}，失败 {}",
                task.getTaskName(),
                generated,
                skipped,
                failed
            );
        }
    }

    private List<DataQualityRuleResultDTO> actionableRules(DataQualityTask task, DataQualityResultDTO result) {
        if (result.getRules() == null || result.getRules().isEmpty()) {
            return List.of();
        }
        boolean includeWarn = Boolean.TRUE.equals(task.getFailOnWarn());
        return result
            .getRules()
            .stream()
            .filter(rule -> rule.getStatus() != null)
            .filter(rule -> {
                String status = rule.getStatus().toUpperCase(Locale.ROOT);
                return "FAIL".equals(status) || (includeWarn && "WARN".equals(status));
            })
            .toList();
    }

    private boolean isExecutionFailure(DataQualityResultDTO result) {
        String status = result.getStatus() == null ? "" : result.getStatus().toUpperCase(Locale.ROOT);
        String overall = result.getOverallStatus() == null ? "" : result.getOverallStatus().toUpperCase(Locale.ROOT);
        return (
            "FAILED".equals(status) ||
            "TIMEOUT".equals(status) ||
            "INTERRUPTED".equals(status) ||
            "FAIL".equals(overall)
        );
    }

    private boolean existsOpenTaskWorkOrder(String taskId) {
        return (
            taskId != null &&
            workOrderRepository.existsBySourceAndSourceRefIdAndStatusNotIn(
                DataQualityWorkOrder.SOURCE_QUALITY_TASK,
                taskId,
                List.of(DataQualityWorkOrder.STATUS_CLOSED, DataQualityWorkOrder.STATUS_CANCELLED)
            )
        );
    }

    private DataQualityWorkOrderDTO buildTaskWorkOrderDto(
        DataQualityTask task,
        DataQualityResultDTO result,
        DataMapNodeDTO assetNode,
        List<DataQualityRuleResultDTO> failedRules,
        String refKey
    ) {
        String title = truncate(
            "【质量检核】" + nullToEmpty(task.getTaskName()) + " - 检核未通过（" + failedRules.size() + " 条规则）",
            TITLE_MAX_LENGTH
        );

        StringBuilder description = new StringBuilder();
        description
            .append("质量检核任务「")
            .append(nullToEmpty(task.getTaskName()))
            .append("」执行未通过，共 ")
            .append(failedRules.size())
            .append(" 条规则不达标。\n");
        appendExecutionInfo(description, task, result);
        description.append("失败规则：\n");
        int index = 1;
        for (DataQualityRuleResultDTO rule : failedRules) {
            appendRuleDetail(description, index++, rule);
        }
        if (hasText(result.getId())) {
            description.append("结果实例 ID：").append(result.getId());
        }

        return new DataQualityWorkOrderDTO(
            null,
            null,
            title,
            truncate(description.toString(), DESCRIPTION_MAX_LENGTH),
            null,
            assetNode.id(),
            null,
            null,
            null,
            null,
            highestSeverity(failedRules),
            DataQualityWorkOrder.SOURCE_QUALITY_TASK,
            task.getId(),
            task.getTaskName(),
            refKey,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );
    }

    private void appendRuleDetail(StringBuilder description, int index, DataQualityRuleResultDTO rule) {
        String ruleName = firstNonBlank(rule.getRuleName(), rule.getRuleKey(), "未命名规则");
        description.append(index).append(". ").append(ruleName);
        if (hasText(rule.getRuleType())) {
            description.append("（").append(rule.getRuleType()).append("）");
        }
        if (hasText(rule.getColumnName())) {
            description.append("，字段 ").append(rule.getColumnName());
        }
        description.append("，维度 ").append(dimensionLabel(rule.getRuleType()));
        description
            .append("：无效行 ")
            .append(valueOrDash(rule.getInvalidRows()))
            .append("/")
            .append(valueOrDash(rule.getCheckedRows()));
        if (rule.getInvalidRatio() != null) {
            description.append("（异常率 ").append(String.format(Locale.ROOT, "%.2f%%", rule.getInvalidRatio() * 100)).append("）");
        }
        if (rule.getMaxInvalidRows() != null || rule.getMaxInvalidRatio() != null) {
            description.append("，阈值 ");
            if (rule.getMaxInvalidRows() != null) {
                description.append("无效行 ≤ ").append(rule.getMaxInvalidRows()).append(" ");
            }
            if (rule.getMaxInvalidRatio() != null) {
                description.append("异常率 ≤ ").append(String.format(Locale.ROOT, "%.2f%%", rule.getMaxInvalidRatio() * 100));
            }
        }
        description.append("\n");
        if (hasText(rule.getMessage())) {
            description.append("   说明：").append(rule.getMessage()).append("\n");
        }
    }

    private String highestSeverity(List<DataQualityRuleResultDTO> failedRules) {
        String highest = "MEDIUM";
        int highestRank = -1;
        for (DataQualityRuleResultDTO rule : failedRules) {
            String severity = severityForRule(rule);
            int rank = severityRank(severity);
            if (rank > highestRank) {
                highestRank = rank;
                highest = severity;
            }
        }
        return highest;
    }

    private int severityRank(String severity) {
        return switch (severity == null ? "" : severity) {
            case "CRITICAL" -> 4;
            case "HIGH" -> 3;
            case "MEDIUM" -> 2;
            case "LOW" -> 1;
            default -> 0;
        };
    }

    private DataQualityWorkOrderDTO buildExecutionFailureDto(
        DataQualityTask task,
        DataQualityResultDTO result,
        DataMapNodeDTO assetNode,
        String refKey
    ) {
        String title = truncate("【质量检核】" + nullToEmpty(task.getTaskName()) + " - 任务执行失败", TITLE_MAX_LENGTH);

        StringBuilder description = new StringBuilder();
        description.append("质量检核任务「").append(nullToEmpty(task.getTaskName())).append("」执行失败，需要排查。\n");
        appendExecutionInfo(description, task, result);
        description.append("执行状态：").append(valueOrDash(result.getStatus())).append("\n");
        if (hasText(result.getJobMessage())) {
            description.append("错误信息：").append(truncate(result.getJobMessage(), 2000)).append("\n");
        }
        if (hasText(result.getId())) {
            description.append("结果实例 ID：").append(result.getId());
        }

        return new DataQualityWorkOrderDTO(
            null,
            null,
            title,
            truncate(description.toString(), DESCRIPTION_MAX_LENGTH),
            null,
            assetNode.id(),
            null,
            null,
            null,
            null,
            "HIGH",
            DataQualityWorkOrder.SOURCE_QUALITY_TASK,
            task.getId(),
            task.getTaskName(),
            refKey,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );
    }

    private void appendExecutionInfo(StringBuilder description, DataQualityTask task, DataQualityResultDTO result) {
        description.append("检核对象：").append(taskTable(task)).append("\n");
        if (hasText(result.getInstanceCode())) {
            description.append("执行实例：").append(result.getInstanceCode()).append("\n");
        }
        if (result.getStartTime() != null) {
            description.append("执行时间：").append(result.getStartTime()).append("\n");
        }
    }

    private DataQualityWorkOrderGenerationDTO summary(
        DataQualityTask task,
        DataQualityResultDTO result,
        int generated,
        int skipped,
        int failed,
        List<DataQualityWorkOrderDTO> created,
        List<String> messages
    ) {
        return new DataQualityWorkOrderGenerationDTO(
            task.getId(),
            task.getTaskName(),
            result.getId(),
            result.getInstanceCode(),
            result.getOverallStatus(),
            generated,
            skipped,
            failed,
            created,
            messages
        );
    }

    private Optional<DataMapNodeDTO> resolveAssetNode(DataQualityTask task) {
        String dataSourceId = task.getDataSourceId();
        String table = task.getTableName();
        if (!hasText(dataSourceId) || !hasText(table)) {
            return Optional.empty();
        }
        String schema = task.getSchemaName();
        String normalizedTable = table.trim().toLowerCase(Locale.ROOT);
        List<String> candidates = new ArrayList<>();
        if (hasText(schema)) {
            candidates.add("table:" + dataSourceId + ":" + schema.trim().toLowerCase(Locale.ROOT) + "." + normalizedTable);
        }
        candidates.add("table:" + dataSourceId + ":" + normalizedTable);
        for (String candidate : candidates) {
            Optional<DataMapNodeDTO> node = dataMapQueryService.findNode(candidate);
            if (node.isPresent()) {
                return node;
            }
        }
        try {
            DataMapSearchResultDTO search = dataMapQueryService.search(
                table.trim(),
                DataMapAssetTypes.TABLE,
                dataSourceId,
                50,
                0
            );
            return search
                .items()
                .stream()
                .map(DataMapSearchItemDTO::node)
                .filter(node -> DataMapAssetTypes.TABLE.equals(node.type()))
                .filter(node ->
                    table.equalsIgnoreCase(node.table()) || table.equalsIgnoreCase(node.name())
                )
                .filter(node ->
                    !hasText(schema) ||
                    !hasText(node.schema()) ||
                    schema.equalsIgnoreCase(node.schema())
                )
                .findFirst();
        } catch (RuntimeException e) {
            LOG.warn("解析质检任务资产节点失败: dataSourceId={}, table={}", dataSourceId, table, e);
            return Optional.empty();
        }
    }

    private String taskTable(DataQualityTask task) {
        String table = nullToEmpty(task.getTableName());
        return hasText(task.getSchemaName()) ? task.getSchemaName() + "." + table : table;
    }

    private String dimensionForRuleType(String ruleType) {
        if (ruleType == null) {
            return "ACCURACY";
        }
        return switch (ruleType.trim().toUpperCase(Locale.ROOT)) {
            case "NOT_NULL", "ROW_COUNT_MIN", "ROW_COUNT_RANGE" -> "COMPLETENESS";
            case "RANGE", "ENUM" -> "ACCURACY";
            case "COMPOSITE_UNIQUE", "CUSTOM_SQL" -> "CONSISTENCY";
            case "FRESHNESS" -> "TIMELINESS";
            case "UNIQUE" -> "UNIQUENESS";
            case "REGEX", "LENGTH" -> "VALIDITY";
            default -> "ACCURACY";
        };
    }

    private String dimensionLabel(String ruleType) {
        return switch (dimensionForRuleType(ruleType)) {
            case "COMPLETENESS" -> "完整性";
            case "ACCURACY" -> "准确性";
            case "CONSISTENCY" -> "一致性";
            case "TIMELINESS" -> "及时性";
            case "UNIQUENESS" -> "唯一性";
            case "VALIDITY" -> "有效性";
            default -> "准确性";
        };
    }

    private String severityForRule(DataQualityRuleResultDTO rule) {
        String severity = rule.getSeverity() == null ? "" : rule.getSeverity().trim().toUpperCase(Locale.ROOT);
        return switch (severity) {
            case "CRITICAL" -> "CRITICAL";
            case "HIGH", "ERROR" -> "HIGH";
            case "WARN", "MEDIUM" -> "MEDIUM";
            case "LOW", "INFO" -> "LOW";
            default -> "FAIL".equalsIgnoreCase(rule.getStatus()) ? "HIGH" : "MEDIUM";
        };
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private static String valueOrDash(Object value) {
        return value == null ? "-" : String.valueOf(value);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
