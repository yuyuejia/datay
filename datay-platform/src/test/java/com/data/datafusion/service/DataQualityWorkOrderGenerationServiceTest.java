package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 质检任务生成质量工单：失败规则识别、权责资产解析、去重和自动开关。
 */
@ExtendWith(MockitoExtension.class)
class DataQualityWorkOrderGenerationServiceTest {

    @Mock
    private DataQualityTaskRepository taskRepository;

    @Mock
    private DataQualityResultService resultService;

    @Mock
    private DataQualityWorkOrderRepository workOrderRepository;

    @Mock
    private DataQualityWorkOrderService workOrderService;

    @Mock
    private DataMapQueryService dataMapQueryService;

    @Mock
    private TenantRepository tenantRepository;

    private DataQualityWorkOrderGenerationService service;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        service = new DataQualityWorkOrderGenerationService(
            taskRepository,
            resultService,
            workOrderRepository,
            workOrderService,
            dataMapQueryService,
            tenantRepository
        );
        lenient()
            .when(workOrderRepository.existsBySourceAndSourceRefIdAndStatusNotIn(eq(DataQualityWorkOrder.SOURCE_QUALITY_TASK), anyString(), any()))
            .thenReturn(false);
        lenient().when(workOrderService.create(any(DataQualityWorkOrderDTO.class))).thenReturn(null);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void manualGenerationCreatesOneConsolidatedWorkOrderForTask() {
        DataQualityTask task = task(false);
        DataQualityResultDTO result = result(
            "FAILED",
            "FAIL",
            rule("rule-unique", "订单号唯一", "UNIQUE", "ERROR", "FAIL"),
            rule("rule-not-null", "客户编号非空", "NOT_NULL", "WARN", "FAIL"),
            rule("rule-pass", "订单金额范围", "RANGE", "ERROR", "PASS")
        );
        when(taskRepository.findById("task-1")).thenReturn(Optional.of(task));
        when(resultService.findOne("inst-1")).thenReturn(Optional.of(result));
        when(dataMapQueryService.findNode(anyString())).thenReturn(Optional.of(tableNode()));

        DataQualityWorkOrderGenerationDTO summary = service.generateForTask("task-1", "inst-1");

        assertThat(summary.generated()).isEqualTo(1);
        assertThat(summary.skipped()).isZero();
        assertThat(summary.failed()).isZero();
        ArgumentCaptor<DataQualityWorkOrderDTO> captor = ArgumentCaptor.forClass(DataQualityWorkOrderDTO.class);
        verify(workOrderService).create(captor.capture());
        DataQualityWorkOrderDTO payload = captor.getValue();
        assertThat(payload.assetNodeId()).isEqualTo("table:ds-1:public.orders");
        assertThat(payload.source()).isEqualTo(DataQualityWorkOrder.SOURCE_QUALITY_TASK);
        assertThat(payload.sourceRefId()).isEqualTo("task-1");
        assertThat(payload.sourceRefName()).isEqualTo("订单质量检核");
        assertThat(payload.sourceRefKey()).isEqualTo("task-1::__TASK__");
        assertThat(payload.severity()).isEqualTo("HIGH");
        assertThat(payload.title()).contains("检核未通过（2 条规则）");
        assertThat(payload.description())
            .contains("共 2 条规则不达标")
            .contains("订单号唯一")
            .contains("客户编号非空")
            .contains("维度 唯一性")
            .contains("维度 完整性")
            .contains("无效行 8/100")
            .doesNotContain("订单金额范围");
    }

    @Test
    void manualGenerationSkipsWhenTaskAlreadyHasOpenWorkOrder() {
        DataQualityTask task = task(false);
        DataQualityResultDTO result = result("FAILED", "FAIL", rule("rule-unique", "订单号唯一", "UNIQUE", "ERROR", "FAIL"));
        when(taskRepository.findById("task-1")).thenReturn(Optional.of(task));
        when(resultService.findOne("inst-1")).thenReturn(Optional.of(result));
        when(dataMapQueryService.findNode(anyString())).thenReturn(Optional.of(tableNode()));
        when(
            workOrderRepository.existsBySourceAndSourceRefIdAndStatusNotIn(
                eq(DataQualityWorkOrder.SOURCE_QUALITY_TASK),
                eq("task-1"),
                any()
            )
        ).thenReturn(true);

        DataQualityWorkOrderGenerationDTO summary = service.generateForTask("task-1", "inst-1");

        assertThat(summary.generated()).isZero();
        assertThat(summary.skipped()).isEqualTo(1);
        verify(workOrderService, never()).create(any(DataQualityWorkOrderDTO.class));
        assertThat(summary.messages()).anyMatch(message -> message.contains("已有未关闭的质量工单"));
    }

    @Test
    void manualGenerationWithoutFailedRulesReturnsMessage() {
        DataQualityTask task = task(false);
        DataQualityResultDTO result = result("SUCCESSFUL", "PASS", rule("rule-unique", "订单号唯一", "UNIQUE", "ERROR", "PASS"));
        when(taskRepository.findById("task-1")).thenReturn(Optional.of(task));
        when(resultService.findOne("inst-1")).thenReturn(Optional.of(result));

        DataQualityWorkOrderGenerationDTO summary = service.generateForTask("task-1", "inst-1");

        assertThat(summary.generated()).isZero();
        assertThat(summary.messages()).anyMatch(message -> message.contains("无需生成"));
        verifyNoInteractions(dataMapQueryService, workOrderService);
    }

    @Test
    void executionFailureCreatesTaskLevelWorkOrderWhenNoRuleResultExists() {
        DataQualityTask task = task(false);
        DataQualityResultDTO result = result("FAILED", "FAIL");
        result.setJobMessage("源表读取失败: connection refused");
        when(taskRepository.findById("task-1")).thenReturn(Optional.of(task));
        when(resultService.findOne("inst-1")).thenReturn(Optional.of(result));
        when(dataMapQueryService.findNode(anyString())).thenReturn(Optional.of(tableNode()));

        DataQualityWorkOrderGenerationDTO summary = service.generateForTask("task-1", "inst-1");

        assertThat(summary.generated()).isEqualTo(1);
        ArgumentCaptor<DataQualityWorkOrderDTO> captor = ArgumentCaptor.forClass(DataQualityWorkOrderDTO.class);
        verify(workOrderService).create(captor.capture());
        assertThat(captor.getValue().sourceRefKey()).isEqualTo("task-1::__TASK__");
        assertThat(captor.getValue().title()).contains("任务执行失败");
        assertThat(captor.getValue().description()).contains("connection refused");
    }

    @Test
    void automaticGenerationOnlyRunsForEnabledTask() {
        DataQualityTask disabled = task(false);
        when(taskRepository.findByJobId("job-1")).thenReturn(Optional.of(disabled));

        service.generateForInstanceAsync("inst-1", "job-1", "1");

        verifyNoInteractions(resultService, dataMapQueryService, workOrderService);
        assertThat(TenantContext.getTenantId()).isNull();
    }

    @Test
    void automaticGenerationRunsForEnabledTaskWithTenantCode() {
        DataQualityTask enabled = task(true);
        DataQualityResultDTO result = result("FAILED", "FAIL", rule("rule-unique", "订单号唯一", "UNIQUE", "ERROR", "FAIL"));
        when(tenantRepository.findById(1L)).thenReturn(Optional.of(tenant("system")));
        when(resultService.findByJobInstanceId("inst-1")).thenAnswer(invocation -> {
            // 文件存储按 tenant code 生成目录，异步建单线程必须补齐 code。
            assertThat(TenantContext.getTenantCode()).isEqualTo("system");
            return Optional.of(result);
        });
        when(taskRepository.findByJobId("job-1")).thenReturn(Optional.of(enabled));
        when(dataMapQueryService.findNode(anyString())).thenReturn(Optional.of(tableNode()));

        service.generateForInstanceAsync("inst-1", "job-1", "1");

        ArgumentCaptor<DataQualityWorkOrderDTO> captor = ArgumentCaptor.forClass(DataQualityWorkOrderDTO.class);
        verify(workOrderService).create(captor.capture());
        assertThat(captor.getValue().sourceRefKey()).isEqualTo("task-1::__TASK__");
        assertThat(TenantContext.getTenantId()).isNull();
        assertThat(TenantContext.getTenantCode()).isNull();
    }

    private DataQualityTask task(boolean autoCreateWorkOrder) {
        DataQualityTask task = new DataQualityTask();
        task.setId("task-1");
        task.setTaskName("订单质量检核");
        task.setDataSourceId("ds-1");
        task.setSchemaName("public");
        task.setTableName("orders");
        task.setFailOnWarn(false);
        task.setAutoCreateWorkOrder(autoCreateWorkOrder);
        return task;
    }

    private DataQualityResultDTO result(String status, String overallStatus, DataQualityRuleResultDTO... rules) {
        DataQualityResultDTO result = new DataQualityResultDTO();
        result.setId("inst-1");
        result.setTaskId("task-1");
        result.setTaskName("订单质量检核");
        result.setInstanceCode("code-1");
        result.setStatus(status);
        result.setOverallStatus(overallStatus);
        result.setStartTime(ZonedDateTime.now());
        result.setRules(List.of(rules));
        return result;
    }

    private DataQualityRuleResultDTO rule(
        String key,
        String name,
        String type,
        String severity,
        String status
    ) {
        DataQualityRuleResultDTO rule = new DataQualityRuleResultDTO();
        rule.setRuleKey(key);
        rule.setRuleName(name);
        rule.setRuleType(type);
        rule.setSeverity(severity);
        rule.setStatus(status);
        rule.setCheckedRows(100L);
        rule.setInvalidRows(8L);
        rule.setInvalidRatio(0.08);
        rule.setMaxInvalidRows(0L);
        rule.setMaxInvalidRatio(0.0);
        rule.setMessage("无效行数 8/100，超过阈值");
        return rule;
    }

    private Tenant tenant(String code) {
        Tenant tenant = new Tenant();
        tenant.setId(1L);
        tenant.setCode(code);
        tenant.setName("系统租户");
        return tenant;
    }

    private DataMapNodeDTO tableNode() {
        return new DataMapNodeDTO(
            "table:ds-1:public.orders",
            "TABLE",
            "orders",
            "orders",
            "订单表",
            "public.orders",
            "ds-1",
            "订单库",
            "public",
            "orders",
            1,
            "ACTIVE",
            null,
            0,
            Map.of()
        );
    }
}
