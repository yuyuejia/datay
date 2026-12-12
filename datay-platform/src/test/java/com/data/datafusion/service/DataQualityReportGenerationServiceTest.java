package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.DataQualityReport;
import com.data.datafusion.domain.DataQualityReportInstance;
import com.data.datafusion.domain.DataQualityRule;
import com.data.datafusion.domain.DataQualityTask;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.repository.DataQualityReportInstanceRepository;
import com.data.datafusion.repository.DataQualityRuleRepository;
import com.data.datafusion.repository.DataQualityTaskRepository;
import com.data.datafusion.repository.JobInstanceRepository;
import com.data.datafusion.service.dto.DataQualityDimensionDTO;
import com.data.datafusion.service.dto.DataQualityReportSummaryDTO;
import com.data.datafusion.service.dto.DataQualityResultDTO;
import com.data.datafusion.service.dto.DataQualityRuleResultDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 质量报告聚合逻辑单元测试。
 */
@ExtendWith(MockitoExtension.class)
class DataQualityReportGenerationServiceTest {

    @Mock
    private DataQualityTaskRepository taskRepository;

    @Mock
    private DataQualityRuleRepository ruleRepository;

    @Mock
    private JobInstanceRepository jobInstanceRepository;

    @Mock
    private DataQualityResultService resultService;

    @Mock
    private DataQualityReportInstanceRepository instanceRepository;

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    private DataQualityReportGenerationService service() {
        return new DataQualityReportGenerationService(
            taskRepository,
            ruleRepository,
            jobInstanceRepository,
            resultService,
            instanceRepository,
            objectMapper
        );
    }

    @Test
    void shouldAggregateLatestTaskResultAndFailedRules() throws Exception {
        DataQualityTask task = task("t1", "订单质量", "job1");
        DataQualityReport report = report("r1", "订单日报", "[\"t1\"]");
        JobInstance instance = instance("i1", "INST-1", "SUCCESSFUL");
        DataQualityResultDTO result = result("FAIL", 1, 0, 1, 100L);
        result.setRules(List.of(rule("RULE_PASS", "PASS", 0L, "NOT_NULL"), rule("RULE_FAIL", "FAIL", 3L, "RANGE")));

        when(taskRepository.findAllById(List.of("t1"))).thenReturn(List.of(task));
        when(jobInstanceRepository.findByJobCodeAndCreateTimeBetweenOrderByCreateTimeDesc(eq("job1"), any(), any())).thenReturn(
            List.of(instance)
        );
        when(resultService.toDto(instance)).thenReturn(result);
        when(instanceRepository.save(any(DataQualityReportInstance.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DataQualityReportInstance generated = service().generate(report);

        assertThat(generated.getOverallStatus()).isEqualTo("FAIL");
        assertThat(generated.getStatus()).isEqualTo(DataQualityReportInstance.STATUS_SUCCESSFUL);
        assertThat(generated.getTenantId()).isEqualTo("tenant1");

        DataQualityReportSummaryDTO summary = objectMapper.readValue(generated.getSummaryJson(), DataQualityReportSummaryDTO.class);
        assertThat(summary.getTotalTasks()).isEqualTo(1);
        assertThat(summary.getExecutedTasks()).isEqualTo(1);
        assertThat(summary.getFailTasks()).isEqualTo(1);
        assertThat(summary.getFailRules()).isEqualTo(1);
        assertThat(summary.getPassRules()).isEqualTo(1);
        assertThat(summary.getPassRate()).isEqualTo(0.5D);

        Map<String, DataQualityDimensionDTO> dimensions = new LinkedHashMap<>();
        summary.getDimensions().forEach(dimension -> dimensions.put(dimension.getDimension(), dimension));
        assertThat(dimensions).hasSize(6);
        assertThat(dimensions.get("COMPLETENESS").getCovered()).isTrue();
        assertThat(dimensions.get("COMPLETENESS").getPassRate()).isEqualTo(1.0D);
        assertThat(dimensions.get("ACCURACY").getCovered()).isTrue();
        assertThat(dimensions.get("ACCURACY").getPassRate()).isEqualTo(0.0D);
        assertThat(dimensions.get("ACCURACY").getFailRules()).isEqualTo(1);
        assertThat(dimensions.get("VALIDITY").getCovered()).isFalse();
        assertThat(dimensions.get("VALIDITY").getPassRate()).isNull();
        assertThat(dimensions.get("UNIQUENESS").getCovered()).isFalse();

        Map<?, ?> payload = objectMapper.readValue(generated.getPayloadJson(), Map.class);
        assertThat((List<?>) payload.get("failedRules")).hasSize(1);
        assertThat((List<?>) payload.get("tasks")).hasSize(1);
    }

    @Test
    void shouldCountNotRunTaskWhenNoInstanceInWindow() throws Exception {
        DataQualityTask task = task("t1", "订单质量", "job1");
        DataQualityReport report = report("r1", "订单日报", "[\"t1\"]");

        when(taskRepository.findAllById(List.of("t1"))).thenReturn(List.of(task));
        when(jobInstanceRepository.findByJobCodeAndCreateTimeBetweenOrderByCreateTimeDesc(eq("job1"), any(), any())).thenReturn(List.of());
        when(instanceRepository.save(any(DataQualityReportInstance.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DataQualityReportInstance generated = service().generate(report);

        DataQualityReportSummaryDTO summary = objectMapper.readValue(generated.getSummaryJson(), DataQualityReportSummaryDTO.class);
        assertThat(summary.getNotRunTasks()).isEqualTo(1);
        assertThat(summary.getExecutedTasks()).isZero();
        assertThat(generated.getOverallStatus()).isEqualTo("UNKNOWN");
    }

    @Test
    void shouldPreferDimensionSnapshotInTaskBinding() throws Exception {
        DataQualityTask task = task("t1", "订单质量", "job1");
        task.setRuleConfigs("[{\"ruleId\":\"rule-1\",\"ruleCode\":\"RULE_PASS\",\"ruleType\":\"NOT_NULL\",\"dimension\":\"TIMELINESS\"}]");
        DataQualityReport report = report("r1", "订单日报", "[\"t1\"]");
        JobInstance instance = instance("i1", "INST-1", "SUCCESSFUL");
        DataQualityResultDTO result = result("PASS", 1, 0, 0, 10L);
        result.setRules(List.of(rule("RULE_PASS", "PASS", 0L, "NOT_NULL")));

        when(taskRepository.findAllById(List.of("t1"))).thenReturn(List.of(task));
        when(jobInstanceRepository.findByJobCodeAndCreateTimeBetweenOrderByCreateTimeDesc(eq("job1"), any(), any())).thenReturn(
            List.of(instance)
        );
        when(resultService.toDto(instance)).thenReturn(result);
        when(instanceRepository.save(any(DataQualityReportInstance.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Map<String, DataQualityDimensionDTO> dimensions = dimensionMap(readSummary(service().generate(report)));
        assertThat(dimensions.get("TIMELINESS").getCovered()).isTrue();
        assertThat(dimensions.get("TIMELINESS").getPassRate()).isEqualTo(1.0D);
        assertThat(dimensions.get("COMPLETENESS").getCovered()).isFalse();
    }

    @Test
    void shouldFallbackToRuleLibraryDimensionForHistoricalTask() throws Exception {
        DataQualityTask task = task("t1", "订单质量", "job1");
        task.setRuleConfigs("[{\"ruleId\":\"rule-1\",\"ruleCode\":\"RULE_PASS\",\"ruleType\":\"NOT_NULL\"}]");
        DataQualityRule rule = new DataQualityRule();
        rule.setRuleCode("RULE_PASS");
        rule.setDimension("UNIQUENESS");
        DataQualityReport report = report("r1", "订单日报", "[\"t1\"]");
        JobInstance instance = instance("i1", "INST-1", "SUCCESSFUL");
        DataQualityResultDTO result = result("PASS", 1, 0, 0, 10L);
        result.setRules(List.of(rule("RULE_PASS", "PASS", 0L, "NOT_NULL")));

        when(taskRepository.findAllById(List.of("t1"))).thenReturn(List.of(task));
        when(ruleRepository.findAllById(List.of("rule-1"))).thenReturn(List.of(rule));
        when(jobInstanceRepository.findByJobCodeAndCreateTimeBetweenOrderByCreateTimeDesc(eq("job1"), any(), any())).thenReturn(
            List.of(instance)
        );
        when(resultService.toDto(instance)).thenReturn(result);
        when(instanceRepository.save(any(DataQualityReportInstance.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Map<String, DataQualityDimensionDTO> dimensions = dimensionMap(readSummary(service().generate(report)));
        assertThat(dimensions.get("UNIQUENESS").getCovered()).isTrue();
        assertThat(dimensions.get("UNIQUENESS").getPassRate()).isEqualTo(1.0D);
        assertThat(dimensions.get("COMPLETENESS").getCovered()).isFalse();
    }

    private DataQualityReportSummaryDTO readSummary(DataQualityReportInstance instance) throws Exception {
        return objectMapper.readValue(instance.getSummaryJson(), DataQualityReportSummaryDTO.class);
    }

    private Map<String, DataQualityDimensionDTO> dimensionMap(DataQualityReportSummaryDTO summary) {
        Map<String, DataQualityDimensionDTO> dimensions = new LinkedHashMap<>();
        summary.getDimensions().forEach(dimension -> dimensions.put(dimension.getDimension(), dimension));
        return dimensions;
    }

    private DataQualityTask task(String id, String name, String jobId) {
        DataQualityTask task = new DataQualityTask();
        task.setId(id);
        task.setTaskName(name);
        task.setJobId(jobId);
        task.setSchemaName("public");
        task.setTableName("orders");
        return task;
    }

    private DataQualityReport report(String id, String name, String taskIds) {
        DataQualityReport report = new DataQualityReport();
        report.setId(id);
        report.setReportName(name);
        report.setTaskIds(taskIds);
        report.setWindowType(DataQualityReport.WINDOW_LAST_7_DAYS);
        report.setTenantId("tenant1");
        return report;
    }

    private JobInstance instance(String id, String code, String status) {
        JobInstance instance = new JobInstance();
        instance.setId(id);
        instance.setInstanceCode(code);
        instance.setStatus(status);
        instance.setCreateTime(ZonedDateTime.now().minusHours(2));
        return instance;
    }

    private DataQualityResultDTO result(String overallStatus, int passRules, int warnRules, int failRules, long checkedRows) {
        DataQualityResultDTO result = new DataQualityResultDTO();
        result.setOverallStatus(overallStatus);
        result.setPassRules(passRules);
        result.setWarnRules(warnRules);
        result.setFailRules(failRules);
        result.setTotalRules(passRules + warnRules + failRules);
        result.setCheckedRows(checkedRows);
        result.setStartTime(ZonedDateTime.now().minusHours(2));
        return result;
    }

    private DataQualityRuleResultDTO rule(String key, String status, long invalidRows, String ruleType) {
        DataQualityRuleResultDTO rule = new DataQualityRuleResultDTO();
        rule.setRuleKey(key);
        rule.setRuleName(key);
        rule.setRuleType(ruleType);
        rule.setStatus(status);
        rule.setCheckedRows(100L);
        rule.setInvalidRows(invalidRows);
        rule.setInvalidRatio(0.03D);
        return rule;
    }
}
