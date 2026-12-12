package com.data.datafusion.web.rest;

import com.data.datafusion.repository.DataQualityReportRepository;
import com.data.datafusion.service.DataQualityReportService;
import com.data.datafusion.service.dto.DataQualityReportDTO;
import com.data.datafusion.service.dto.DataQualityReportInstanceDTO;
import com.data.datafusion.web.rest.errors.BadRequestAlertException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import tech.jhipster.web.util.HeaderUtil;
import tech.jhipster.web.util.PaginationUtil;
import tech.jhipster.web.util.ResponseUtil;

/**
 * REST controller for managing data quality reports.
 */
@RestController
@RequestMapping("/api/data-quality-reports")
public class DataQualityReportResource {

    private static final Logger LOG = LoggerFactory.getLogger(DataQualityReportResource.class);

    private static final String ENTITY_NAME = "dataQualityReport";

    @Value("${jhipster.clientApp.name}")
    private String applicationName;

    private final DataQualityReportService reportService;

    private final DataQualityReportRepository reportRepository;

    public DataQualityReportResource(DataQualityReportService reportService, DataQualityReportRepository reportRepository) {
        this.reportService = reportService;
        this.reportRepository = reportRepository;
    }

    @PostMapping("")
    public ResponseEntity<DataQualityReportDTO> createReport(@RequestBody DataQualityReportDTO dto) throws Exception {
        if (dto.getId() != null) {
            throw new BadRequestAlertException("A new data quality report cannot already have an ID", ENTITY_NAME, "idexists");
        }
        DataQualityReportDTO result;
        try {
            result = reportService.save(dto);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
        return ResponseEntity.created(new URI("/api/data-quality-reports/" + result.getId()))
            .headers(HeaderUtil.createEntityCreationAlert(applicationName, false, ENTITY_NAME, result.getId()))
            .body(result);
    }

    @PutMapping("/{id}")
    public ResponseEntity<DataQualityReportDTO> updateReport(@PathVariable("id") String id, @RequestBody DataQualityReportDTO dto) {
        if (dto.getId() == null) {
            throw new BadRequestAlertException("Invalid id", ENTITY_NAME, "idnull");
        }
        if (!Objects.equals(id, dto.getId())) {
            throw new BadRequestAlertException("Invalid ID", ENTITY_NAME, "idinvalid");
        }
        if (!reportRepository.existsById(id)) {
            throw new BadRequestAlertException("Entity not found", ENTITY_NAME, "idnotfound");
        }
        try {
            return ResponseEntity.ok()
                .headers(HeaderUtil.createEntityUpdateAlert(applicationName, false, ENTITY_NAME, id))
                .body(reportService.update(dto));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    @GetMapping("")
    public ResponseEntity<List<DataQualityReportDTO>> getAllReports(
        @RequestParam(value = "search", required = false) String search,
        @org.springdoc.core.annotations.ParameterObject Pageable pageable
    ) {
        Page<DataQualityReportDTO> page = reportService.findAll(pageable, search);
        HttpHeaders headers = PaginationUtil.generatePaginationHttpHeaders(ServletUriComponentsBuilder.fromCurrentRequest(), page);
        return ResponseEntity.ok().headers(headers).body(page.getContent());
    }

    @GetMapping("/{id}")
    public ResponseEntity<DataQualityReportDTO> getReport(@PathVariable("id") String id) {
        Optional<DataQualityReportDTO> dto = reportService.findOne(id);
        return ResponseUtil.wrapOrNotFound(dto);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteReport(@PathVariable("id") String id) {
        try {
            reportService.delete(id);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage(), e);
        }
        return ResponseEntity.noContent().headers(HeaderUtil.createEntityDeletionAlert(applicationName, false, ENTITY_NAME, id)).build();
    }

    /**
     * 立即生成质量报告快照。
     */
    @PostMapping("/{id}/generate")
    public ResponseEntity<DataQualityReportInstanceDTO> generateReport(@PathVariable("id") String id) {
        try {
            DataQualityReportInstanceDTO result = reportService.generate(id);
            LOG.info("质量报告已生成: reportId={}, instanceId={}", id, result.getId());
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    @GetMapping("/{id}/instances")
    public ResponseEntity<List<DataQualityReportInstanceDTO>> getInstances(
        @PathVariable("id") String id,
        @org.springdoc.core.annotations.ParameterObject Pageable pageable
    ) {
        Page<DataQualityReportInstanceDTO> page = reportService.findInstances(id, pageable);
        HttpHeaders headers = PaginationUtil.generatePaginationHttpHeaders(ServletUriComponentsBuilder.fromCurrentRequest(), page);
        return ResponseEntity.ok().headers(headers).body(page.getContent());
    }

    @GetMapping("/instances/{instanceId}")
    public ResponseEntity<DataQualityReportInstanceDTO> getInstance(@PathVariable("instanceId") String instanceId) {
        return ResponseUtil.wrapOrNotFound(reportService.findInstance(instanceId));
    }

    @GetMapping("/instances/{instanceId}/export")
    public ResponseEntity<Resource> exportInstance(@PathVariable("instanceId") String instanceId) {
        try {
            byte[] content = reportService.exportCsv(instanceId);
            String fileName = "data-quality-report-" + instanceId + ".csv";
            String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
            return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .body(new ByteArrayResource(content));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage(), e);
        }
    }
}
