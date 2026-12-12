package com.data.datafusion.service;

import com.data.datafusion.domain.DataQualityReport;
import com.data.datafusion.domain.DataQualityReportInstance;
import com.data.datafusion.domain.DataQualityTask;
import com.data.datafusion.repository.DataQualityReportInstanceRepository;
import com.data.datafusion.repository.DataQualityReportRepository;
import com.data.datafusion.repository.DataQualityTaskRepository;
import com.data.datafusion.security.SecurityUtils;
import com.data.datafusion.service.dto.DataQualityDimensionDTO;
import com.data.datafusion.service.dto.DataQualityReportDTO;
import com.data.datafusion.service.dto.DataQualityReportInstanceDTO;
import com.data.datafusion.service.dto.DataQualityReportRuleRowDTO;
import com.data.datafusion.service.dto.DataQualityReportSummaryDTO;
import com.data.datafusion.service.dto.DataQualityReportTaskRowDTO;
import com.data.datafusion.service.dto.DataQualityReportTrendPointDTO;
import com.data.datafusion.service.mapper.DataQualityReportMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.criteria.Predicate;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 数据质量报告服务。
 */
@Service
@Transactional
public class DataQualityReportService {

    private static final Logger LOG = LoggerFactory.getLogger(DataQualityReportService.class);

    private static final int MAX_TASKS = 200;

    private static final Set<String> WINDOW_TYPES = Set.of(
        DataQualityReport.WINDOW_LAST_1_DAY,
        DataQualityReport.WINDOW_LAST_7_DAYS,
        DataQualityReport.WINDOW_LAST_30_DAYS,
        DataQualityReport.WINDOW_LAST_RUN,
        DataQualityReport.WINDOW_CUSTOM
    );

    private static final DateTimeFormatter CSV_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final DataQualityReportRepository reportRepository;

    private final DataQualityReportInstanceRepository instanceRepository;

    private final DataQualityTaskRepository taskRepository;

    private final DataQualityReportMapper reportMapper;

    private final DataQualityReportGenerationService generationService;

    private final ObjectMapper objectMapper;

    public DataQualityReportService(
        DataQualityReportRepository reportRepository,
        DataQualityReportInstanceRepository instanceRepository,
        DataQualityTaskRepository taskRepository,
        DataQualityReportMapper reportMapper,
        DataQualityReportGenerationService generationService,
        ObjectMapper objectMapper
    ) {
        this.reportRepository = reportRepository;
        this.instanceRepository = instanceRepository;
        this.taskRepository = taskRepository;
        this.reportMapper = reportMapper;
        this.generationService = generationService;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public Page<DataQualityReportDTO> findAll(Pageable pageable, String search) {
        return reportRepository.findAll(buildSearchSpecification(search), pageable).map(report -> toDto(report, true));
    }

    @Transactional(readOnly = true)
    public Optional<DataQualityReportDTO> findOne(String id) {
        return reportRepository.findById(id).map(report -> toDto(report, true));
    }

    public DataQualityReportDTO save(DataQualityReportDTO dto) {
        normalize(dto);
        validate(dto);
        DataQualityReport entity = reportMapper.toEntity(dto);
        entity.setId(null);
        entity.setTaskIds(writeJson(dto.getTaskIds()));
        entity.setContentConfig(writeJson(dto.getContentConfig()));
        ZonedDateTime now = ZonedDateTime.now();
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        entity.setCreater(SecurityUtils.getCurrentUserLogin().orElse(null));
        entity.setEnabled(dto.getEnabled() == null ? Boolean.TRUE : dto.getEnabled());
        return toDto(reportRepository.save(entity), true);
    }

    public DataQualityReportDTO update(DataQualityReportDTO dto) {
        DataQualityReport existing = reportRepository
            .findById(dto.getId())
            .orElseThrow(() -> new IllegalArgumentException("质量报告不存在: " + dto.getId()));
        normalize(dto);
        validate(dto);
        DataQualityReport entity = reportMapper.toEntity(dto);
        entity.setId(existing.getId());
        entity.setTaskIds(writeJson(dto.getTaskIds()));
        entity.setContentConfig(writeJson(dto.getContentConfig()));
        entity.setCreateTime(existing.getCreateTime());
        entity.setUpdateTime(ZonedDateTime.now());
        entity.setCreater(existing.getCreater());
        entity.setTenantId(existing.getTenantId());
        entity.setEnabled(dto.getEnabled() == null ? existing.getEnabled() : dto.getEnabled());
        return toDto(reportRepository.save(entity), true);
    }

    public void delete(String id) {
        if (!reportRepository.existsById(id)) {
            throw new IllegalArgumentException("质量报告不存在: " + id);
        }
        instanceRepository.deleteByReportId(id);
        reportRepository.deleteById(id);
    }

    /**
     * 立即生成质量报告快照。
     */
    public DataQualityReportInstanceDTO generate(String id) {
        DataQualityReport report = reportRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("质量报告不存在: " + id));
        DataQualityReportInstance instance = generationService.generate(report);
        return toInstanceDto(instance, true, report.getReportName());
    }

    @Transactional(readOnly = true)
    public Page<DataQualityReportInstanceDTO> findInstances(String reportId, Pageable pageable) {
        DataQualityReport report = reportRepository
            .findById(reportId)
            .orElseThrow(() -> new IllegalArgumentException("质量报告不存在: " + reportId));
        return instanceRepository
            .findByReportIdOrderByGeneratedTimeDesc(reportId, pageable)
            .map(instance -> toInstanceDto(instance, false, report.getReportName()));
    }

    @Transactional(readOnly = true)
    public Optional<DataQualityReportInstanceDTO> findInstance(String instanceId) {
        return instanceRepository
            .findById(instanceId)
            .map(instance -> toInstanceDto(instance, true, resolveReportName(instance.getReportId())));
    }

    /**
     * 将报告快照导出为 CSV。
     */
    @Transactional(readOnly = true)
    public byte[] exportCsv(String instanceId) {
        DataQualityReportInstanceDTO dto = instanceRepository
            .findById(instanceId)
            .map(instance -> toInstanceDto(instance, true, resolveReportName(instance.getReportId())))
            .orElseThrow(() -> new IllegalArgumentException("质量报告快照不存在: " + instanceId));
        return buildCsv(dto).getBytes(StandardCharsets.UTF_8);
    }

    private DataQualityReportDTO toDto(DataQualityReport entity, boolean includeLastInstance) {
        DataQualityReportDTO dto = reportMapper.toDto(entity);
        dto.setTaskIds(parseTaskIds(entity.getTaskIds()));
        dto.setContentConfig(parseContentConfig(entity.getContentConfig()));
        dto.setTaskCount(dto.getTaskIds().size());
        if (includeLastInstance && entity.getId() != null) {
            instanceRepository
                .findFirstByReportIdOrderByGeneratedTimeDesc(entity.getId())
                .ifPresent(instance -> {
                    dto.setLastGeneratedTime(instance.getGeneratedTime());
                    dto.setLastOverallStatus(instance.getOverallStatus());
                    dto.setLastInstance(toInstanceDto(instance, false, entity.getReportName()));
                });
        }
        return dto;
    }

    private String resolveReportName(String reportId) {
        return reportRepository.findById(reportId).map(DataQualityReport::getReportName).orElse(null);
    }

    private DataQualityReportInstanceDTO toInstanceDto(DataQualityReportInstance entity, boolean includePayload, String reportName) {
        DataQualityReportInstanceDTO dto = new DataQualityReportInstanceDTO();
        dto.setId(entity.getId());
        dto.setReportId(entity.getReportId());
        dto.setReportName(reportName);
        dto.setInstanceCode(entity.getInstanceCode());
        dto.setTitle(entity.getTitle());
        dto.setPeriodStart(entity.getPeriodStart());
        dto.setPeriodEnd(entity.getPeriodEnd());
        dto.setStatus(entity.getStatus());
        dto.setOverallStatus(entity.getOverallStatus());
        dto.setGeneratedTime(entity.getGeneratedTime());
        dto.setTenantId(entity.getTenantId());
        dto.setSummary(
            readJson(entity.getSummaryJson(), new TypeReference<DataQualityReportSummaryDTO>() {}, new DataQualityReportSummaryDTO())
        );
        if (includePayload) {
            readPayload(entity.getPayloadJson(), dto);
        }
        return dto;
    }

    private void readPayload(String payloadJson, DataQualityReportInstanceDTO dto) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(payloadJson);
            if (root == null) {
                return;
            }
            dto.setTasks(readNode(root.get("tasks"), new TypeReference<List<DataQualityReportTaskRowDTO>>() {}, new ArrayList<>()));
            dto.setFailedRules(
                readNode(root.get("failedRules"), new TypeReference<List<DataQualityReportRuleRowDTO>>() {}, new ArrayList<>())
            );
            dto.setTrend(readNode(root.get("trend"), new TypeReference<List<DataQualityReportTrendPointDTO>>() {}, new ArrayList<>()));
        } catch (Exception e) {
            LOG.warn("解析质量报告快照失败: {}", e.getMessage());
        }
    }

    private <T> T readNode(JsonNode node, TypeReference<T> type, T fallback) {
        if (node == null || node.isNull()) {
            return fallback;
        }
        try {
            return objectMapper.convertValue(node, type);
        } catch (Exception e) {
            LOG.warn("解析质量报告快照节点失败: {}", e.getMessage());
            return fallback;
        }
    }

    private <T> T readJson(String json, TypeReference<T> type, T fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            LOG.warn("解析质量报告 JSON 失败: {}", e.getMessage());
            return fallback;
        }
    }

    private List<String> parseTaskIds(String json) {
        List<String> taskIds = readJson(json, new TypeReference<List<String>>() {}, new ArrayList<>());
        List<String> result = new ArrayList<>();
        for (String taskId : taskIds) {
            if (taskId != null && !taskId.isBlank() && !result.contains(taskId)) {
                result.add(taskId);
            }
        }
        return result;
    }

    private Map<String, Object> parseContentConfig(String json) {
        return readJson(json, new TypeReference<Map<String, Object>>() {}, new java.util.LinkedHashMap<>());
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? new java.util.LinkedHashMap<>() : value);
        } catch (Exception e) {
            throw new IllegalArgumentException("质量报告配置序列化失败: " + e.getMessage(), e);
        }
    }

    private void normalize(DataQualityReportDTO dto) {
        if (dto.getWindowType() == null || dto.getWindowType().isBlank()) {
            dto.setWindowType(DataQualityReport.WINDOW_LAST_7_DAYS);
        }
        if (dto.getWindowType() != null) {
            dto.setWindowType(dto.getWindowType().trim().toUpperCase(Locale.ROOT));
        }
        if (dto.getEnabled() == null) {
            dto.setEnabled(Boolean.TRUE);
        }
        Set<String> distinct = new LinkedHashSet<>();
        if (dto.getTaskIds() != null) {
            for (String taskId : dto.getTaskIds()) {
                if (taskId != null && !taskId.isBlank()) {
                    distinct.add(taskId.trim());
                }
            }
        }
        dto.setTaskIds(new ArrayList<>(distinct));
    }

    private void validate(DataQualityReportDTO dto) {
        if (dto.getReportName() == null || dto.getReportName().isBlank()) {
            throw new IllegalArgumentException("报告名称不能为空");
        }
        if (!WINDOW_TYPES.contains(dto.getWindowType())) {
            throw new IllegalArgumentException("统计窗口不合法: " + dto.getWindowType());
        }
        if (DataQualityReport.WINDOW_CUSTOM.equals(dto.getWindowType())) {
            if (dto.getWindowDays() == null || dto.getWindowDays() <= 0) {
                throw new IllegalArgumentException("自定义统计天数必须大于 0");
            }
        }
        if (dto.getTaskIds() == null || dto.getTaskIds().isEmpty()) {
            throw new IllegalArgumentException("请至少选择一个质量任务");
        }
        if (dto.getTaskIds().size() > MAX_TASKS) {
            throw new IllegalArgumentException("单个报告最多支持 " + MAX_TASKS + " 个质量任务");
        }
        List<DataQualityTask> tasks = taskRepository.findAllById(dto.getTaskIds());
        if (tasks.isEmpty()) {
            throw new IllegalArgumentException("部分质量任务不存在或已删除，请重新选择");
        }
        // 已删除的任务不再保留在报告中，避免历史引用导致报告无法编辑。
        if (tasks.size() != dto.getTaskIds().size()) {
            dto.setTaskIds(tasks.stream().map(DataQualityTask::getId).toList());
        }
    }

    private Specification<DataQualityReport> buildSearchSpecification(String search) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (search != null && !search.isBlank()) {
                String pattern = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(
                    cb.or(cb.like(cb.lower(root.get("reportName")), pattern), cb.like(cb.lower(root.get("reportDesc")), pattern))
                );
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private String buildCsv(DataQualityReportInstanceDTO dto) {
        StringBuilder sb = new StringBuilder("\uFEFF");
        DataQualityReportSummaryDTO summary = dto.getSummary();
        appendRow(sb, "报告名称", dto.getReportName(), "报告标题", dto.getTitle());
        appendRow(
            sb,
            "统计窗口",
            formatTime(dto.getPeriodStart()) + " ~ " + formatTime(dto.getPeriodEnd()),
            "生成时间",
            formatTime(dto.getGeneratedTime())
        );
        appendRow(sb, "整体状态", statusText(dto.getOverallStatus()), "任务总数", summary.getTotalTasks());
        appendRow(sb, "已执行任务", summary.getExecutedTasks(), "未执行任务", summary.getNotRunTasks());
        appendRow(sb, "通过任务", summary.getPassTasks(), "告警任务", summary.getWarnTasks());
        appendRow(sb, "失败任务", summary.getFailTasks(), "规则通过率", formatRatio(summary.getPassRate()));
        appendRow(sb, "规则总数", summary.getTotalRules(), "通过规则", summary.getPassRules());
        appendRow(sb, "告警规则", summary.getWarnRules(), "失败规则", summary.getFailRules());
        appendRow(sb, "检核行数", summary.getCheckedRows(), "异常行数", summary.getInvalidRows());
        if (summary.getDimensions() != null && !summary.getDimensions().isEmpty()) {
            sb.append('\n');
            sb.append("六维度通过率\n");
            sb.append("维度,规则数,通过,告警,失败,通过率,覆盖状态\n");
            for (DataQualityDimensionDTO dimension : summary.getDimensions()) {
                sb
                    .append(csv(dimension.getLabel()))
                    .append(',')
                    .append(dimension.getTotalRules())
                    .append(',')
                    .append(dimension.getPassRules())
                    .append(',')
                    .append(dimension.getWarnRules())
                    .append(',')
                    .append(dimension.getFailRules())
                    .append(',')
                    .append(csv(formatRatio(dimension.getPassRate())))
                    .append(',')
                    .append(Boolean.TRUE.equals(dimension.getCovered()) ? "已覆盖" : "无规则")
                    .append('\n');
            }
        }
        sb.append('\n');
        sb.append("任务明细\n");
        sb.append("任务名称,数据源ID,Schema,表,最近执行时间,状态,规则数,通过,告警,失败,检核行数,异常行数,执行次数\n");
        for (DataQualityReportTaskRowDTO row : dto.getTasks()) {
            sb
                .append(csv(row.getTaskName()))
                .append(',')
                .append(csv(row.getDataSourceId()))
                .append(',')
                .append(csv(row.getSchemaName()))
                .append(',')
                .append(csv(row.getTableName()))
                .append(',')
                .append(csv(formatTime(row.getStartTime())))
                .append(',')
                .append(csv(statusText(row.getOverallStatus())))
                .append(',')
                .append(row.getTotalRules())
                .append(',')
                .append(row.getPassRules())
                .append(',')
                .append(row.getWarnRules())
                .append(',')
                .append(row.getFailRules())
                .append(',')
                .append(row.getCheckedRows())
                .append(',')
                .append(row.getInvalidRows())
                .append(',')
                .append(row.getRunCount())
                .append('\n');
        }
        sb.append('\n');
        sb.append("失败/告警规则\n");
        sb.append("任务,Schema,表,规则,字段,类型,严重级别,检核行数,异常行数,异常率,状态,说明\n");
        for (DataQualityReportRuleRowDTO rule : dto.getFailedRules()) {
            sb
                .append(csv(rule.getTaskName()))
                .append(',')
                .append(csv(rule.getSchemaName()))
                .append(',')
                .append(csv(rule.getTableName()))
                .append(',')
                .append(csv(rule.getRuleName()))
                .append(',')
                .append(csv(rule.getColumnName()))
                .append(',')
                .append(csv(rule.getRuleType()))
                .append(',')
                .append(csv(rule.getSeverity()))
                .append(',')
                .append(rule.getCheckedRows())
                .append(',')
                .append(rule.getInvalidRows())
                .append(',')
                .append(csv(formatRatio(rule.getInvalidRatio())))
                .append(',')
                .append(csv(statusText(rule.getStatus())))
                .append(',')
                .append(csv(rule.getMessage()))
                .append('\n');
        }
        return sb.toString();
    }

    private void appendRow(StringBuilder sb, Object... values) {
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(csv(values[i]));
        }
        sb.append('\n');
    }

    private String csv(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value);
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return '"' + text.replace("\"", "\"\"") + '"';
        }
        return text;
    }

    private String formatTime(ZonedDateTime time) {
        return time == null ? "" : time.format(CSV_TIME);
    }

    private String formatRatio(Double ratio) {
        if (ratio == null) {
            return "-";
        }
        return String.format(Locale.ROOT, "%.2f%%", ratio * 100.0D);
    }

    private String statusText(String status) {
        if (status == null) {
            return "-";
        }
        return switch (status.toUpperCase(Locale.ROOT)) {
            case "PASS" -> "通过";
            case "WARN" -> "告警";
            case "FAIL" -> "不通过";
            case "NOT_RUN" -> "未执行";
            case "RUNNING" -> "运行中";
            case "UNKNOWN" -> "未知";
            default -> status;
        };
    }
}
