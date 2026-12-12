package com.data.datafusion.web.rest;

import com.data.datafusion.service.DataQualityWorkOrderService;
import com.data.datafusion.service.dto.DataQualityWorkOrderActionDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderLogDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderSummaryDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderUserOptionDTO;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import tech.jhipster.web.util.HeaderUtil;
import tech.jhipster.web.util.PaginationUtil;

/**
 * 数据质量问题工单接口。
 */
@RestController
@RequestMapping("/api/data-quality-work-orders")
public class DataQualityWorkOrderResource {

    private static final Logger LOG = LoggerFactory.getLogger(DataQualityWorkOrderResource.class);

    private static final String ENTITY_NAME = "dataQualityWorkOrder";

    @Value("${jhipster.clientApp.name}")
    private String applicationName;

    private final DataQualityWorkOrderService workOrderService;

    public DataQualityWorkOrderResource(DataQualityWorkOrderService workOrderService) {
        this.workOrderService = workOrderService;
    }

    @GetMapping("")
    public ResponseEntity<List<DataQualityWorkOrderDTO>> getAllWorkOrders(
        @RequestParam(value = "search", required = false) String search,
        @RequestParam(value = "status", required = false) String status,
        @RequestParam(value = "severity", required = false) String severity,
        @RequestParam(value = "assignee", required = false) String assignee,
        @RequestParam(value = "assetNodeId", required = false) String assetNodeId,
        @RequestParam(value = "source", required = false) String source,
        @RequestParam(value = "mine", required = false) Boolean mine,
        @RequestParam(value = "overdue", required = false) Boolean overdue,
        @org.springdoc.core.annotations.ParameterObject Pageable pageable
    ) {
        Page<DataQualityWorkOrderDTO> page = workOrderService.findAll(
            pageable,
            search,
            status,
            severity,
            assignee,
            assetNodeId,
            source,
            mine,
            overdue
        );
        HttpHeaders headers = PaginationUtil.generatePaginationHttpHeaders(ServletUriComponentsBuilder.fromCurrentRequest(), page);
        return ResponseEntity.ok().headers(headers).body(page.getContent());
    }

    @GetMapping("/summary")
    public ResponseEntity<DataQualityWorkOrderSummaryDTO> summary() {
        return ResponseEntity.ok(workOrderService.summary());
    }

    @GetMapping("/candidates")
    public ResponseEntity<List<DataQualityWorkOrderUserOptionDTO>> candidates() {
        return ResponseEntity.ok(workOrderService.candidates());
    }

    @GetMapping("/assets/{assetNodeId:.+}")
    public ResponseEntity<List<DataQualityWorkOrderDTO>> getByAsset(@PathVariable("assetNodeId") String assetNodeId) {
        return ResponseEntity.ok(workOrderService.findByAsset(assetNodeId));
    }

    @PostMapping("")
    public ResponseEntity<DataQualityWorkOrderDTO> createWorkOrder(@RequestBody DataQualityWorkOrderDTO dto) throws URISyntaxException {
        if (dto.id() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "新建质量工单不能携带 ID");
        }
        DataQualityWorkOrderDTO result = execute(() -> workOrderService.create(dto));
        LOG.debug("REST request to create data quality work order: {}", result.orderNo());
        return ResponseEntity.created(new URI("/api/data-quality-work-orders/" + result.id()))
            .headers(HeaderUtil.createEntityCreationAlert(applicationName, false, ENTITY_NAME, result.orderNo()))
            .body(result);
    }

    @GetMapping("/{id}")
    public ResponseEntity<DataQualityWorkOrderDTO> getWorkOrder(@PathVariable("id") String id) {
        return workOrderService
            .findOne(id)
            .map(ResponseEntity::ok)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "质量工单不存在: " + id));
    }

    @GetMapping("/{id}/logs")
    public ResponseEntity<List<DataQualityWorkOrderLogDTO>> getLogs(@PathVariable("id") String id) {
        return ResponseEntity.ok(execute(() -> workOrderService.findLogs(id)));
    }

    @PutMapping("/{id}")
    public ResponseEntity<DataQualityWorkOrderDTO> updateWorkOrder(
        @PathVariable("id") String id,
        @RequestBody DataQualityWorkOrderDTO dto
    ) {
        return ResponseEntity.ok()
            .headers(HeaderUtil.createEntityUpdateAlert(applicationName, false, ENTITY_NAME, id))
            .body(execute(() -> workOrderService.update(id, dto)));
    }

    @PostMapping("/{id}/assign")
    public ResponseEntity<DataQualityWorkOrderDTO> assign(
        @PathVariable("id") String id,
        @RequestBody(required = false) DataQualityWorkOrderActionDTO action
    ) {
        return ResponseEntity.ok(execute(() -> workOrderService.assign(id, safeAction(action))));
    }

    @PostMapping("/{id}/accept")
    public ResponseEntity<DataQualityWorkOrderDTO> accept(
        @PathVariable("id") String id,
        @RequestBody(required = false) DataQualityWorkOrderActionDTO action
    ) {
        return ResponseEntity.ok(execute(() -> workOrderService.accept(id, safeAction(action))));
    }

    @PostMapping("/{id}/submit")
    public ResponseEntity<DataQualityWorkOrderDTO> submit(
        @PathVariable("id") String id,
        @RequestBody(required = false) DataQualityWorkOrderActionDTO action
    ) {
        return ResponseEntity.ok(execute(() -> workOrderService.submit(id, safeAction(action))));
    }

    @PostMapping("/{id}/verify")
    public ResponseEntity<DataQualityWorkOrderDTO> verify(
        @PathVariable("id") String id,
        @RequestBody(required = false) DataQualityWorkOrderActionDTO action
    ) {
        return ResponseEntity.ok(execute(() -> workOrderService.verify(id, safeAction(action))));
    }

    @PostMapping("/{id}/close")
    public ResponseEntity<DataQualityWorkOrderDTO> close(
        @PathVariable("id") String id,
        @RequestBody(required = false) DataQualityWorkOrderActionDTO action
    ) {
        return ResponseEntity.ok(execute(() -> workOrderService.close(id, safeAction(action))));
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<DataQualityWorkOrderDTO> cancel(
        @PathVariable("id") String id,
        @RequestBody(required = false) DataQualityWorkOrderActionDTO action
    ) {
        return ResponseEntity.ok(execute(() -> workOrderService.cancel(id, safeAction(action))));
    }

    @PostMapping("/{id}/reopen")
    public ResponseEntity<DataQualityWorkOrderDTO> reopen(
        @PathVariable("id") String id,
        @RequestBody(required = false) DataQualityWorkOrderActionDTO action
    ) {
        return ResponseEntity.ok(execute(() -> workOrderService.reopen(id, safeAction(action))));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteWorkOrder(@PathVariable("id") String id) {
        execute(() -> {
            workOrderService.delete(id);
            return null;
        });
        return ResponseEntity.noContent()
            .headers(HeaderUtil.createEntityDeletionAlert(applicationName, false, ENTITY_NAME, id))
            .build();
    }

    private DataQualityWorkOrderActionDTO safeAction(DataQualityWorkOrderActionDTO action) {
        return action == null ? new DataQualityWorkOrderActionDTO(null, null, null, null, null, null, null, null) : action;
    }

    private <T> T execute(Supplier<T> action) {
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }
}
