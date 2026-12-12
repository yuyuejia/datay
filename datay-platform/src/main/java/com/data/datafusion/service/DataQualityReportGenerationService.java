package com.data.datafusion.service;

import com.data.datafusion.domain.DataQualityReport;
import com.data.datafusion.domain.DataQualityReportInstance;
import com.data.datafusion.domain.DataQualityRule;
import com.data.datafusion.domain.DataQualityTask;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.DataQualityReportInstanceRepository;
import com.data.datafusion.repository.DataQualityRuleRepository;
import com.data.datafusion.repository.DataQualityTaskRepository;
import com.data.datafusion.repository.JobInstanceRepository;
import com.data.datafusion.service.dto.DataQualityDimensionDTO;
import com.data.datafusion.service.dto.DataQualityReportRuleRowDTO;
import com.data.datafusion.service.dto.DataQualityReportSummaryDTO;
import com.data.datafusion.service.dto.DataQualityReportTaskRowDTO;
import com.data.datafusion.service.dto.DataQualityReportTrendPointDTO;
import com.data.datafusion.service.dto.DataQualityResultDTO;
import com.data.datafusion.service.dto.DataQualityRuleResultDTO;
import com.data.datafusion.service.quality.QualityDimension;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 质量报告聚合服务。
 *
 * <p>按报告配置的质量任务与统计窗口，聚合每个任务窗口内最近一次执行结果，生成报告快照。</p>
 */
@Service
@Transactional
public class DataQualityReportGenerationService {

    private static final Logger LOG = LoggerFactory.getLogger(DataQualityReportGenerationService.class);

    private static final DateTimeFormatter TITLE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final DateTimeFormatter CODE_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final DataQualityTaskRepository taskRepository;

    private final DataQualityRuleRepository ruleRepository;

    private final JobInstanceRepository jobInstanceRepository;

    private final DataQualityResultService resultService;

    private final DataQualityReportInstanceRepository instanceRepository;

    private final ObjectMapper objectMapper;

    public DataQualityReportGenerationService(
        DataQualityTaskRepository taskRepository,
        DataQualityRuleRepository ruleRepository,
        JobInstanceRepository jobInstanceRepository,
        DataQualityResultService resultService,
        DataQualityReportInstanceRepository instanceRepository,
        ObjectMapper objectMapper
    ) {
        this.taskRepository = taskRepository;
        this.ruleRepository = ruleRepository;
        this.jobInstanceRepository = jobInstanceRepository;
        this.resultService = resultService;
        this.instanceRepository = instanceRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * 生成一份质量报告快照。
     *
     * @param report 报告定义
     * @return 已保存的报告快照
     */
    public DataQualityReportInstance generate(DataQualityReport report) {
        ZonedDateTime periodEnd = ZonedDateTime.now();
        ZonedDateTime periodStart = resolvePeriodStart(report, periodEnd);

        List<String> taskIds = parseTaskIds(report.getTaskIds());
        Map<String, DataQualityTask> taskMap = new LinkedHashMap<>();
        taskRepository.findAllById(taskIds).forEach(task -> taskMap.put(task.getId(), task));

        DataQualityReportSummaryDTO summary = new DataQualityReportSummaryDTO();
        List<DataQualityReportTaskRowDTO> taskRows = new ArrayList<>();
        List<DataQualityReportRuleRowDTO> failedRules = new ArrayList<>();
        Map<String, TrendAccumulator> trendMap = new TreeMap<>();
        Map<String, DimensionAccumulator> dimensionMap = new LinkedHashMap<>();
        for (QualityDimension dimension : QualityDimension.values()) {
            dimensionMap.put(dimension.getCode(), new DimensionAccumulator(dimension));
        }

        summary.setTotalTasks(taskIds.size());
        for (String taskId : taskIds) {
            DataQualityTask task = taskMap.get(taskId);
            if (task == null) {
                taskRows.add(deletedTaskRow(taskId));
                summary.setNotRunTasks(summary.getNotRunTasks() + 1);
                continue;
            }
            DataQualityReportTaskRowDTO row = aggregateTask(task, periodStart, periodEnd, failedRules, dimensionMap);
            taskRows.add(row);
            accumulateSummary(summary, row);
            accumulateTrend(trendMap, row);
        }

        summary.setDimensions(buildDimensions(dimensionMap));

        if (summary.getExecutedTasks() == 0) {
            summary.setPassRate(0.0D);
        } else if (summary.getTotalRules() > 0) {
            summary.setPassRate(roundRatio(summary.getPassRules(), summary.getTotalRules()));
        } else {
            summary.setPassRate(roundRatio(summary.getPassTasks(), summary.getExecutedTasks()));
        }

        List<DataQualityReportTrendPointDTO> trend = buildTrend(trendMap);
        failedRules.sort(
            Comparator.comparing((DataQualityReportRuleRowDTO row) -> "FAIL".equalsIgnoreCase(row.getStatus()) ? 0 : 1).thenComparing(
                row -> row.getInvalidRows() == null ? 0L : row.getInvalidRows(),
                Comparator.reverseOrder()
            )
        );

        DataQualityReportInstance instance = new DataQualityReportInstance();
        instance.setReportId(report.getId());
        instance.setInstanceCode(buildInstanceCode(periodEnd));
        instance.setTitle(report.getReportName() + " · " + periodEnd.format(TITLE_TIME));
        instance.setPeriodStart(periodStart);
        instance.setPeriodEnd(periodEnd);
        instance.setStatus(DataQualityReportInstance.STATUS_SUCCESSFUL);
        instance.setOverallStatus(resolveOverallStatus(summary));
        instance.setGeneratedTime(periodEnd);
        instance.setTenantId(report.getTenantId());
        try {
            instance.setSummaryJson(objectMapper.writeValueAsString(summary));
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("tasks", taskRows);
            payload.put("failedRules", failedRules);
            payload.put("trend", trend);
            instance.setPayloadJson(objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            throw new IllegalStateException("生成质量报告快照失败: " + e.getMessage(), e);
        }
        return instanceRepository.save(instance);
    }

    private DataQualityReportTaskRowDTO aggregateTask(
        DataQualityTask task,
        ZonedDateTime periodStart,
        ZonedDateTime periodEnd,
        List<DataQualityReportRuleRowDTO> failedRules,
        Map<String, DimensionAccumulator> dimensionMap
    ) {
        DataQualityReportTaskRowDTO row = new DataQualityReportTaskRowDTO();
        row.setTaskId(task.getId());
        row.setTaskName(task.getTaskName());
        row.setDataSourceId(task.getDataSourceId());
        row.setSchemaName(task.getSchemaName());
        row.setTableName(task.getTableName());
        row.setJobId(task.getJobId());

        List<JobInstance> instances = task.getJobId() == null || task.getJobId().isBlank()
            ? List.of()
            : jobInstanceRepository.findByJobCodeAndCreateTimeBetweenOrderByCreateTimeDesc(task.getJobId(), periodStart, periodEnd);
        row.setRunCount(instances.size());
        if (instances.isEmpty()) {
            row.setStatus("NOT_RUN");
            row.setOverallStatus("NOT_RUN");
            return row;
        }

        JobInstance latest = instances.get(0);
        row.setJobInstanceId(latest.getId());
        row.setInstanceCode(latest.getInstanceCode());
        row.setStatus(latest.getStatus());
        row.setStartTime(latest.getCreateTime());
        try {
            DataQualityResultDTO result = resultService.toDto(latest);
            if (result.getStartTime() != null) {
                row.setStartTime(result.getStartTime());
            }
            row.setOverallStatus(resolveOverallStatus(result, latest));
            applyRuleStats(row, result, task, failedRules, dimensionMap, resolveTaskDimensions(task));
        } catch (Exception e) {
            LOG.warn("读取质量任务执行结果失败: taskId={}, instanceId={}, error={}", task.getId(), latest.getId(), e.getMessage());
            row.setOverallStatus(resolveOverallStatus(null, latest));
        }
        return row;
    }

    private void applyRuleStats(
        DataQualityReportTaskRowDTO row,
        DataQualityResultDTO result,
        DataQualityTask task,
        List<DataQualityReportRuleRowDTO> failedRules,
        Map<String, DimensionAccumulator> dimensionMap,
        Map<String, QualityDimension> taskDimensions
    ) {
        List<DataQualityRuleResultDTO> rules = result.getRules() == null ? List.of() : result.getRules();
        row.setTotalRules(rules.size());
        row.setPassRules(result.getPassRules() == null ? 0 : result.getPassRules());
        row.setWarnRules(result.getWarnRules() == null ? 0 : result.getWarnRules());
        row.setFailRules(result.getFailRules() == null ? 0 : result.getFailRules());
        row.setCheckedRows(result.getCheckedRows() == null ? 0L : result.getCheckedRows());

        long invalidRows = 0L;
        for (DataQualityRuleResultDTO rule : rules) {
            if (rule.getInvalidRows() != null) {
                invalidRows += rule.getInvalidRows();
            }
            String status = rule.getStatus() == null ? "" : rule.getStatus().trim().toUpperCase(Locale.ROOT);
            QualityDimension ruleDimension = taskDimensions.get(rule.getRuleKey());
            if (ruleDimension == null) {
                ruleDimension = QualityDimension.fromRuleType(rule.getRuleType());
            }
            DimensionAccumulator dimension = dimensionMap.get(ruleDimension.getCode());
            if (dimension != null) {
                dimension.totalRules++;
                if ("PASS".equals(status)) {
                    dimension.passRules++;
                } else if ("WARN".equals(status)) {
                    dimension.warnRules++;
                } else if ("FAIL".equals(status)) {
                    dimension.failRules++;
                }
            }
            if (!"PASS".equals(status) && !status.isBlank()) {
                DataQualityReportRuleRowDTO ruleRow = new DataQualityReportRuleRowDTO();
                ruleRow.setTaskId(task.getId());
                ruleRow.setTaskName(task.getTaskName());
                ruleRow.setSchemaName(task.getSchemaName());
                ruleRow.setTableName(task.getTableName());
                ruleRow.setRuleKey(rule.getRuleKey());
                ruleRow.setRuleName(rule.getRuleName());
                ruleRow.setColumnName(rule.getColumnName());
                ruleRow.setRuleType(rule.getRuleType());
                ruleRow.setSeverity(rule.getSeverity());
                ruleRow.setCheckedRows(rule.getCheckedRows());
                ruleRow.setInvalidRows(rule.getInvalidRows());
                ruleRow.setInvalidRatio(rule.getInvalidRatio());
                ruleRow.setStatus(status);
                ruleRow.setMessage(rule.getMessage());
                failedRules.add(ruleRow);
            }
        }
        row.setInvalidRows(invalidRows);
    }

    private void accumulateSummary(DataQualityReportSummaryDTO summary, DataQualityReportTaskRowDTO row) {
        if ("NOT_RUN".equalsIgnoreCase(row.getOverallStatus())) {
            summary.setNotRunTasks(summary.getNotRunTasks() + 1);
            return;
        }
        summary.setExecutedTasks(summary.getExecutedTasks() + 1);
        if ("FAIL".equalsIgnoreCase(row.getOverallStatus())) {
            summary.setFailTasks(summary.getFailTasks() + 1);
        } else if ("WARN".equalsIgnoreCase(row.getOverallStatus())) {
            summary.setWarnTasks(summary.getWarnTasks() + 1);
        } else if ("PASS".equalsIgnoreCase(row.getOverallStatus())) {
            summary.setPassTasks(summary.getPassTasks() + 1);
        }
        summary.setTotalRules(summary.getTotalRules() + safe(row.getTotalRules()));
        summary.setPassRules(summary.getPassRules() + safe(row.getPassRules()));
        summary.setWarnRules(summary.getWarnRules() + safe(row.getWarnRules()));
        summary.setFailRules(summary.getFailRules() + safe(row.getFailRules()));
        summary.setCheckedRows(summary.getCheckedRows() + safe(row.getCheckedRows()));
        summary.setInvalidRows(summary.getInvalidRows() + safe(row.getInvalidRows()));
    }

    private void accumulateTrend(Map<String, TrendAccumulator> trendMap, DataQualityReportTaskRowDTO row) {
        if (row.getStartTime() == null || "NOT_RUN".equalsIgnoreCase(row.getOverallStatus())) {
            return;
        }
        String date = row.getStartTime().toLocalDate().toString();
        TrendAccumulator accumulator = trendMap.computeIfAbsent(date, key -> new TrendAccumulator());
        accumulator.totalTasks++;
        if ("PASS".equalsIgnoreCase(row.getOverallStatus())) {
            accumulator.passTasks++;
        } else if ("WARN".equalsIgnoreCase(row.getOverallStatus())) {
            accumulator.warnTasks++;
        } else if ("FAIL".equalsIgnoreCase(row.getOverallStatus())) {
            accumulator.failTasks++;
        }
        accumulator.failedRules += safe(row.getFailRules());
    }

    private List<DataQualityReportTrendPointDTO> buildTrend(Map<String, TrendAccumulator> trendMap) {
        List<DataQualityReportTrendPointDTO> trend = new ArrayList<>();
        trendMap.forEach((date, accumulator) -> {
            DataQualityReportTrendPointDTO point = new DataQualityReportTrendPointDTO();
            point.setDate(date);
            point.setTotalTasks(accumulator.totalTasks);
            point.setPassTasks(accumulator.passTasks);
            point.setWarnTasks(accumulator.warnTasks);
            point.setFailTasks(accumulator.failTasks);
            point.setFailedRules(accumulator.failedRules);
            point.setPassRate(accumulator.totalTasks == 0 ? 0.0D : roundRatio(accumulator.passTasks, accumulator.totalTasks));
            trend.add(point);
        });
        return trend;
    }

    /**
     * 解析任务绑定的规则维度。
     *
     * <p>优先使用任务快照中的 dimension；历史任务没有快照维度时，按 ruleId 从规则库补齐；
     * 规则库中已删除的规则最终按规则类型回退。</p>
     */
    private Map<String, QualityDimension> resolveTaskDimensions(DataQualityTask task) {
        Map<String, QualityDimension> dimensions = new LinkedHashMap<>();
        String json = task.getRuleConfigs();
        if (json == null || json.isBlank()) {
            return dimensions;
        }
        List<String> missingRuleIds = new ArrayList<>();
        try {
            JsonNode root = objectMapper.readTree(json);
            if (root == null || !root.isArray()) {
                return dimensions;
            }
            for (JsonNode node : root) {
                String ruleCode = node.path("ruleCode").asText(null);
                String dimensionCode = node.path("dimension").asText(null);
                if (ruleCode != null && dimensionCode != null && !dimensionCode.isBlank()) {
                    try {
                        dimensions.put(ruleCode, QualityDimension.of(dimensionCode));
                    } catch (IllegalArgumentException ignored) {
                        // 非法历史维度由规则类型回退处理。
                    }
                } else {
                    String ruleId = node.path("ruleId").asText(null);
                    if (ruleId != null && !ruleId.isBlank()) {
                        missingRuleIds.add(ruleId);
                    }
                }
            }
        } catch (Exception e) {
            LOG.warn("解析质量任务规则维度失败: taskId={}, error={}", task.getId(), e.getMessage());
            return dimensions;
        }
        if (!missingRuleIds.isEmpty()) {
            for (DataQualityRule rule : ruleRepository.findAllById(missingRuleIds)) {
                if (rule.getRuleCode() == null || rule.getDimension() == null || rule.getDimension().isBlank()) {
                    continue;
                }
                try {
                    dimensions.putIfAbsent(rule.getRuleCode(), QualityDimension.of(rule.getDimension()));
                } catch (IllegalArgumentException ignored) {
                    // 非法历史维度由规则类型回退处理。
                }
            }
        }
        return dimensions;
    }

    private List<DataQualityDimensionDTO> buildDimensions(Map<String, DimensionAccumulator> dimensionMap) {
        List<DataQualityDimensionDTO> dimensions = new ArrayList<>();
        for (DimensionAccumulator accumulator : dimensionMap.values()) {
            dimensions.add(accumulator.toDto());
        }
        return dimensions;
    }

    private DataQualityReportTaskRowDTO deletedTaskRow(String taskId) {
        DataQualityReportTaskRowDTO row = new DataQualityReportTaskRowDTO();
        row.setTaskId(taskId);
        row.setTaskName("任务已删除");
        row.setStatus("NOT_RUN");
        row.setOverallStatus("NOT_RUN");
        return row;
    }

    private ZonedDateTime resolvePeriodStart(DataQualityReport report, ZonedDateTime periodEnd) {
        String windowType = report.getWindowType() == null ? DataQualityReport.WINDOW_LAST_7_DAYS : report.getWindowType();
        return switch (windowType) {
            case DataQualityReport.WINDOW_LAST_1_DAY -> periodEnd.minusDays(1);
            case DataQualityReport.WINDOW_LAST_30_DAYS -> periodEnd.minusDays(30);
            case DataQualityReport.WINDOW_LAST_RUN -> instanceRepository
                .findFirstByReportIdOrderByGeneratedTimeDesc(report.getId())
                .map(DataQualityReportInstance::getPeriodEnd)
                .orElse(periodEnd.minusDays(1));
            case DataQualityReport.WINDOW_CUSTOM -> periodEnd.minusDays(
                Math.max(1, report.getWindowDays() == null ? 7 : report.getWindowDays())
            );
            default -> periodEnd.minusDays(7);
        };
    }

    static List<String> parseTaskIds(String taskIdsJson) {
        if (taskIdsJson == null || taskIdsJson.isBlank()) {
            return List.of();
        }
        try {
            ObjectMapper mapper = new ObjectMapper();
            return mapper.readValue(taskIdsJson, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private String resolveOverallStatus(DataQualityResultDTO result, JobInstance instance) {
        if (result != null && result.getOverallStatus() != null && !result.getOverallStatus().isBlank()) {
            return result.getOverallStatus();
        }
        String status = instance == null ? null : instance.getStatus();
        if (TaskConstants.TASK_STATUS_SUCCESSFUL.equalsIgnoreCase(status)) {
            return "PASS";
        }
        if (TaskConstants.TASK_STATUS_FAILED.equalsIgnoreCase(status) || TaskConstants.TASK_STATUS_TIMEOUT.equalsIgnoreCase(status)) {
            return "FAIL";
        }
        if (TaskConstants.TASK_STATUS_RUNNING.equalsIgnoreCase(status) || TaskConstants.TASK_STATUS_APPENDING.equalsIgnoreCase(status)) {
            return "RUNNING";
        }
        return "UNKNOWN";
    }

    private String resolveOverallStatus(DataQualityReportSummaryDTO summary) {
        if (summary.getFailTasks() > 0 || summary.getFailRules() > 0) {
            return "FAIL";
        }
        if (summary.getWarnTasks() > 0 || summary.getWarnRules() > 0) {
            return "WARN";
        }
        if (summary.getPassTasks() > 0) {
            return "PASS";
        }
        return "UNKNOWN";
    }

    private String buildInstanceCode(ZonedDateTime time) {
        return "QR" + time.format(CODE_TIME) + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
    }

    private static double roundRatio(long numerator, long denominator) {
        if (denominator <= 0) {
            return 0.0D;
        }
        return Math.round(((double) numerator / denominator) * 10000.0D) / 10000.0D;
    }

    private static int safe(Integer value) {
        return value == null ? 0 : value;
    }

    private static long safe(Long value) {
        return value == null ? 0L : value;
    }

    private static class TrendAccumulator {

        private int totalTasks;

        private int passTasks;

        private int warnTasks;

        private int failTasks;

        private int failedRules;
    }

    private static class DimensionAccumulator {

        private final QualityDimension dimension;

        private int totalRules;

        private int passRules;

        private int warnRules;

        private int failRules;

        private DimensionAccumulator(QualityDimension dimension) {
            this.dimension = dimension;
        }

        private DataQualityDimensionDTO toDto() {
            DataQualityDimensionDTO dto = new DataQualityDimensionDTO();
            dto.setDimension(dimension.getCode());
            dto.setLabel(dimension.getLabel());
            dto.setTotalRules(totalRules);
            dto.setPassRules(passRules);
            dto.setWarnRules(warnRules);
            dto.setFailRules(failRules);
            dto.setCovered(totalRules > 0);
            dto.setPassRate(totalRules > 0 ? roundRatio(passRules, totalRules) : null);
            return dto;
        }
    }
}
