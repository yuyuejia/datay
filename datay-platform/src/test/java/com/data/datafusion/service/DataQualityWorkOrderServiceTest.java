package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.AssetCatalogAttribute;
import com.data.datafusion.domain.DataQualityWorkOrder;
import com.data.datafusion.domain.DataQualityWorkOrderLog;
import com.data.datafusion.repository.AssetCatalogAttributeRepository;
import com.data.datafusion.repository.DataQualityWorkOrderLogRepository;
import com.data.datafusion.repository.DataQualityWorkOrderRepository;
import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.DataQualityWorkOrderActionDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderSummaryDTO;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

/**
 * 质量工单核心逻辑单元测试：数据权责解析、状态流转与闭环统计。
 */
@ExtendWith(MockitoExtension.class)
class DataQualityWorkOrderServiceTest {

    @Mock
    private DataQualityWorkOrderRepository workOrderRepository;

    @Mock
    private DataQualityWorkOrderLogRepository logRepository;

    @Mock
    private AssetCatalogAttributeRepository attributeRepository;

    @Mock
    private DataMapQueryService dataMapQueryService;

    @Mock
    private TenantUserOptionService tenantUserOptionService;

    private DataQualityWorkOrderService service;

    @BeforeEach
    void setUp() {
        service = new DataQualityWorkOrderService(
            workOrderRepository,
            logRepository,
            attributeRepository,
            dataMapQueryService,
            tenantUserOptionService
        );
        authenticate("alice");
        lenient().when(logRepository.findByOrderIdOrderByCreateTimeAsc(anyString())).thenReturn(List.of());
        lenient()
            .when(workOrderRepository.save(any(DataQualityWorkOrder.class)))
            .thenAnswer(invocation -> {
                DataQualityWorkOrder entity = invocation.getArgument(0);
                if (entity.getId() == null) {
                    entity.setId("wo-1");
                }
                return entity;
            });
        lenient().when(workOrderRepository.findLatestOrderNos(anyString(), any())).thenReturn(List.of());
    }

    private void authenticate(String login) {
        SecurityContextHolder
            .getContext()
            .setAuthentication(new UsernamePasswordAuthenticationToken(login, "n/a", List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void createSnapshotsOwnershipAndAutoAssignsDataSteward() {
        when(dataMapQueryService.findNode("table:orders")).thenReturn(Optional.of(tableNode()));
        AssetCatalogAttribute attributes = new AssetCatalogAttribute();
        attributes.setOwner("alice");
        attributes.setSteward("bob");
        when(attributeRepository.findFirstByAssetNodeId("table:orders")).thenReturn(Optional.of(attributes));

        DataQualityWorkOrderDTO created = service.create(createDto());

        assertThat(created.id()).isEqualTo("wo-1");
        assertThat(created.status()).isEqualTo(DataQualityWorkOrder.STATUS_ASSIGNED);
        assertThat(created.assignee()).isEqualTo("bob");
        assertThat(created.dataOwner()).isEqualTo("alice");
        assertThat(created.dataSteward()).isEqualTo("bob");
        assertThat(created.verifier()).isEqualTo("alice");
        assertThat(created.reporter()).isEqualTo("alice");
        assertThat(created.assetName()).isEqualTo("orders");
        assertThat(created.assetPath()).isEqualTo("订单库 / public / orders");
        assertThat(created.orderNo()).startsWith("QO");
        assertThat(created.dueTime()).isNotNull();
        verify(logRepository, times(2)).save(any(DataQualityWorkOrderLog.class));
    }

    @Test
    void createWithoutOwnershipGoesToPendingForManualAssignment() {
        when(dataMapQueryService.findNode("table:orders")).thenReturn(Optional.of(tableNode()));
        when(attributeRepository.findFirstByAssetNodeId("table:orders")).thenReturn(Optional.empty());

        DataQualityWorkOrderDTO created = service.create(createDto());

        assertThat(created.status()).isEqualTo(DataQualityWorkOrder.STATUS_PENDING);
        assertThat(created.assignee()).isNull();
        assertThat(created.dataOwner()).isNull();
        assertThat(created.dataSteward()).isNull();
        assertThat(created.verifier()).isEqualTo("alice");
    }

    @Test
    void acceptSubmitAndVerifyClosesTheLoop() {
        DataQualityWorkOrder order = existingOrder(DataQualityWorkOrder.STATUS_ASSIGNED, "alice", "alice", "alice");
        when(workOrderRepository.findById("wo-1")).thenReturn(Optional.of(order));

        DataQualityWorkOrderDTO accepted = service.accept("wo-1", action(null, null, null, null));
        assertThat(accepted.status()).isEqualTo(DataQualityWorkOrder.STATUS_PROCESSING);
        assertThat(accepted.acceptTime()).isNotNull();

        DataQualityWorkOrderDTO submitted = service.submit(
            "wo-1",
            new DataQualityWorkOrderActionDTO(null, null, "已核对", "上游重跑导致重复写入", "清理重复数据并补充唯一约束", null, null, null)
        );
        assertThat(submitted.status()).isEqualTo(DataQualityWorkOrder.STATUS_PENDING_VERIFY);
        assertThat(submitted.fixAction()).isEqualTo("清理重复数据并补充唯一约束");
        assertThat(submitted.submitTime()).isNotNull();

        DataQualityWorkOrderDTO verified = service.verify(
            "wo-1",
            new DataQualityWorkOrderActionDTO(null, null, null, null, null, "复核通过", true, null)
        );
        assertThat(verified.status()).isEqualTo(DataQualityWorkOrder.STATUS_CLOSED);
        assertThat(verified.closeTime()).isNotNull();
        assertThat(verified.resolveTime()).isNotNull();
        assertThat(verified.verifyComment()).isEqualTo("复核通过");
        verify(logRepository, times(3)).save(any(DataQualityWorkOrderLog.class));
    }

    @Test
    void verifyRejectReturnsToProcessingWithComment() {
        DataQualityWorkOrder order = existingOrder(DataQualityWorkOrder.STATUS_PENDING_VERIFY, "alice", "alice", "alice");
        when(workOrderRepository.findById("wo-1")).thenReturn(Optional.of(order));

        DataQualityWorkOrderDTO rejected = service.verify(
            "wo-1",
            new DataQualityWorkOrderActionDTO(null, null, null, null, null, "仍有 12 条重复数据", false, null)
        );

        assertThat(rejected.status()).isEqualTo(DataQualityWorkOrder.STATUS_PROCESSING);
        assertThat(rejected.verifyComment()).isEqualTo("仍有 12 条重复数据");
        assertThat(rejected.submitTime()).isNull();
    }

    @Test
    void assignRejectsBlankAssignee() {
        DataQualityWorkOrder order = existingOrder(DataQualityWorkOrder.STATUS_PENDING, null, "alice", "alice");
        when(workOrderRepository.findById("wo-1")).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.assign("wo-1", action(null, null, null, null)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("请选择处理人");
    }

    @Test
    void dataStewardCannotAssignOrCloseWorkOrder() {
        authenticate("bob");
        DataQualityWorkOrder order = existingOrder(DataQualityWorkOrder.STATUS_ASSIGNED, "bob", "alice", "alice");
        when(workOrderRepository.findById("wo-1")).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.assign("wo-1", action("bob", null, "自行改派", null)))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(error ->
                assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN)
            );
    }

    @Test
    void verifierCanVerifyButCannotCloseOrAssign() {
        authenticate("carol");
        DataQualityWorkOrder order = existingOrder(DataQualityWorkOrder.STATUS_PENDING_VERIFY, "bob", "alice", "carol");
        when(workOrderRepository.findById("wo-1")).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.close("wo-1", action(null, null, "verifier close", null)))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(error ->
                assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN)
            );

        DataQualityWorkOrderDTO verified = service.verify(
            "wo-1",
            new DataQualityWorkOrderActionDTO(null, null, null, null, null, "复核通过", true, null)
        );
        assertThat(verified.status()).isEqualTo(DataQualityWorkOrder.STATUS_CLOSED);
    }

    @Test
    void unrelatedUserCannotAcceptWorkOrder() {
        authenticate("viewer");
        DataQualityWorkOrder order = existingOrder(DataQualityWorkOrder.STATUS_ASSIGNED, "bob", "alice", "alice");
        when(workOrderRepository.findById("wo-1")).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.accept("wo-1", action(null, null, null, null)))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(error ->
                assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN)
            );
    }

    @Test
    void summaryCountsStatusOverdueAndAverageResolveHours() {
        DataQualityWorkOrder pending = existingOrder(DataQualityWorkOrder.STATUS_PENDING, null, "alice", "alice");
        pending.setDueTime(ZonedDateTime.now().minusDays(1));
        DataQualityWorkOrder closed = existingOrder(DataQualityWorkOrder.STATUS_CLOSED, "alice", "alice", "alice");
        closed.setCreateTime(ZonedDateTime.now().minusHours(10));
        closed.setResolveTime(ZonedDateTime.now().minusHours(4));
        DataQualityWorkOrder processing = existingOrder(DataQualityWorkOrder.STATUS_PROCESSING, "alice", "alice", "alice");
        when(workOrderRepository.findAll()).thenReturn(List.of(pending, closed, processing));

        DataQualityWorkOrderSummaryDTO summary = service.summary();

        assertThat(summary.total()).isEqualTo(3);
        assertThat(summary.pending()).isEqualTo(1);
        assertThat(summary.processing()).isEqualTo(1);
        assertThat(summary.closed()).isEqualTo(1);
        assertThat(summary.overdue()).isEqualTo(1);
        assertThat(summary.myPending()).isEqualTo(1);
        assertThat(summary.avgResolveHours()).isEqualTo(6.0);
        assertThat(summary.bySeverity()).containsEntry("HIGH", 3L);
    }

    private DataQualityWorkOrderDTO createDto() {
        return new DataQualityWorkOrderDTO(
            null, // id
            null, // orderNo
            "订单表主键重复", // title
            "发现订单表 order_id 存在重复", // description
            null, // assetType
            "table:orders", // assetNodeId
            null, // assetName
            null, // assetPath
            null, // dataOwner
            null, // dataSteward
            "HIGH", // severity
            null, // source
            null, // sourceRefId
            null, // sourceRefName
            null, // sourceRefKey
            null, // status
            null, // assignee
            null, // verifier
            null, // reporter
            null, // dueTime
            null, // assignTime
            null, // acceptTime
            null, // submitTime
            null, // resolveTime
            null, // closeTime
            null, // rootCause
            null, // fixAction
            null, // verifyComment
            null, // createTime
            null, // updateTime
            null, // creater
            null, // updater
            null, // overdue
            null, // ageHours
            null // logs
        );
    }

    private DataQualityWorkOrderActionDTO action(String assignee, String verifier, String comment, String fixAction) {
        return new DataQualityWorkOrderActionDTO(assignee, verifier, comment, null, fixAction, null, null, null);
    }

    private DataQualityWorkOrder existingOrder(String status, String assignee, String owner, String verifier) {
        DataQualityWorkOrder order = new DataQualityWorkOrder();
        order.setId("wo-1");
        order.setTenantId("1");
        order.setOrderNo("QO20261212-0001");
        order.setTitle("订单表主键重复");
        order.setDescription("发现订单表 order_id 存在重复");
        order.setAssetType("TABLE");
        order.setAssetNodeId("table:orders");
        order.setAssetName("orders");
        order.setAssetPath("订单库 / public / orders");
        order.setDataOwner(owner);
        order.setDataSteward(assignee);
        order.setSeverity("HIGH");
        order.setSource(DataQualityWorkOrder.SOURCE_ASSET_CATALOG);
        order.setStatus(status);
        order.setAssignee(assignee);
        order.setVerifier(verifier);
        order.setReporter("alice");
        order.setDueTime(ZonedDateTime.now().plusDays(1));
        order.setCreateTime(ZonedDateTime.now().minusHours(2));
        order.setUpdateTime(ZonedDateTime.now());
        order.setCreater("alice");
        return order;
    }

    private DataMapNodeDTO tableNode() {
        return new DataMapNodeDTO(
            "table:orders",
            "TABLE",
            "orders",
            "orders",
            "订单表",
            "orders.table:orders",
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
