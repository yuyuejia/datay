package com.data.datafusion.web.rest;

import com.data.datafusion.service.DataCompareCompensationService;
import com.data.datafusion.service.DataCompareResultFilePackager;
import com.data.datafusion.service.DataCompareResultFilePackager.PackagedFile;
import com.data.datafusion.service.DataCompareResultService;
import com.data.datafusion.service.dto.DataCompareCompensationDTO;
import com.data.datafusion.service.dto.DataCompareCompensationPreviewDTO;
import com.data.datafusion.service.dto.DataCompareCompensationRequest;
import com.data.datafusion.service.dto.DataCompareResultDTO;
import com.data.datafusion.service.dto.DataCompareTableResultDTO;
import com.data.file.FileStorageStrategy;
import jakarta.servlet.http.HttpServletResponse;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tech.jhipster.web.util.ResponseUtil;

/**
 * REST controller for data compare results.
 *
 * <p>执行结果以 JobInstance.id 为主关联键；文件由 ETL 中的 DuckDBSql 组件写入本地或 MinIO。</p>
 */
@RestController
@RequestMapping("/api/data-compare-results")
public class DataCompareResultResource {

    private static final Logger LOG = LoggerFactory.getLogger(DataCompareResultResource.class);

    private final DataCompareResultService resultService;

    private final DataCompareCompensationService compensationService;

    private final FileStorageStrategy fileStorageStrategy;

    private final DataCompareResultFilePackager filePackager;

    public DataCompareResultResource(
        DataCompareResultService resultService,
        DataCompareCompensationService compensationService,
        FileStorageStrategy fileStorageStrategy,
        DataCompareResultFilePackager filePackager
    ) {
        this.resultService = resultService;
        this.compensationService = compensationService;
        this.fileStorageStrategy = fileStorageStrategy;
        this.filePackager = filePackager;
    }

    @GetMapping("/{id}")
    public ResponseEntity<DataCompareResultDTO> getResult(@PathVariable("id") String id) {
        return ResponseUtil.wrapOrNotFound(resultService.findOne(id));
    }

    @GetMapping("/{id}/preview")
    public ResponseEntity<Map<String, Object>> previewResult(
        @PathVariable("id") String id,
        @RequestParam(value = "limit", defaultValue = "100") int limit,
        @RequestParam(value = "tableIndex", defaultValue = "0") int tableIndex,
        @RequestParam(value = "diffType", required = false) String diffType
    ) {
        try {
            return ResponseEntity.ok(resultService.preview(id, limit, tableIndex, diffType));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    @PostMapping("/{id}/compensation/preview")
    public ResponseEntity<DataCompareCompensationPreviewDTO> previewCompensation(
        @PathVariable("id") String id,
        @RequestBody DataCompareCompensationRequest request
    ) {
        try {
            return ResponseEntity.ok(compensationService.preview(id, request));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    @PostMapping("/{id}/compensation/execute")
    public ResponseEntity<DataCompareCompensationDTO> executeCompensation(
        @PathVariable("id") String id,
        @RequestBody DataCompareCompensationRequest request
    ) {
        try {
            return ResponseEntity.ok(compensationService.execute(id, request));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    @GetMapping("/{id}/compensation/{compensationId}")
    public ResponseEntity<DataCompareCompensationDTO> getCompensation(
        @PathVariable("id") String id,
        @PathVariable("compensationId") String compensationId
    ) {
        try {
            return ResponseEntity.ok(compensationService.get(id, compensationId));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    /**
     * 按 JobInstance.id 查询结果。
     */
    @GetMapping("/by-instance-id/{jobInstanceId}")
    public ResponseEntity<DataCompareResultDTO> getResultByInstanceId(@PathVariable("jobInstanceId") String jobInstanceId) {
        return ResponseUtil.wrapOrNotFound(resultService.findByJobInstanceId(jobInstanceId));
    }

    @GetMapping("/by-instance-code/{instanceCode}")
    public ResponseEntity<DataCompareResultDTO> getResultByInstanceCode(@PathVariable("instanceCode") String instanceCode) {
        return ResponseUtil.wrapOrNotFound(resultService.findByInstanceCode(instanceCode));
    }

    /**
     * 按 JobInstance.id 下载差异结果文件。
     */
    @GetMapping("/by-instance-id/{jobInstanceId}/download")
    public ResponseEntity<Resource> downloadResultByInstanceId(
        @PathVariable("jobInstanceId") String jobInstanceId,
        @RequestParam(value = "tableIndex", defaultValue = "0") int tableIndex
    ) {
        DataCompareResultDTO result = resultService
            .findByJobInstanceId(jobInstanceId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到任务执行实例对应的数据比对结果: " + jobInstanceId));
        return download(result, false, tableIndex);
    }

    /**
     * 按 JobInstance.id 下载汇总文件。
     */
    @GetMapping("/by-instance-id/{jobInstanceId}/summary")
    public ResponseEntity<Resource> downloadSummaryByInstanceId(
        @PathVariable("jobInstanceId") String jobInstanceId,
        @RequestParam(value = "tableIndex", defaultValue = "0") int tableIndex
    ) {
        DataCompareResultDTO result = resultService
            .findByJobInstanceId(jobInstanceId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到任务执行实例对应的数据比对结果: " + jobInstanceId));
        return download(result, true, tableIndex);
    }

    /**
     * 按 JobInstance.id 下载本次执行所有表的差异结果文件，按表打包为 ZIP。
     */
    @GetMapping("/by-instance-id/{jobInstanceId}/download/all")
    public void downloadAllResultsByInstanceId(
        @PathVariable("jobInstanceId") String jobInstanceId,
        HttpServletResponse response
    ) {
        DataCompareResultDTO result = resultService
            .findByJobInstanceId(jobInstanceId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到任务执行实例对应的数据比对结果: " + jobInstanceId));
        downloadAllAsZip(result, false, response);
    }

    /**
     * 按 JobInstance.id 下载本次执行所有表的汇总文件，按表打包为 ZIP。
     */
    @GetMapping("/by-instance-id/{jobInstanceId}/summary/all")
    public void downloadAllSummariesByInstanceId(
        @PathVariable("jobInstanceId") String jobInstanceId,
        HttpServletResponse response
    ) {
        DataCompareResultDTO result = resultService
            .findByJobInstanceId(jobInstanceId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到任务执行实例对应的数据比对结果: " + jobInstanceId));
        downloadAllAsZip(result, true, response);
    }

    private void downloadAllAsZip(DataCompareResultDTO result, boolean summary, HttpServletResponse response) {
        List<PackagedFile> files = filePackager.resolveFiles(result, summary);
        if (files.isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                summary ? "未找到可下载的数据比对汇总文件" : "未找到可下载的数据比对差异文件"
            );
        }
        String fileName = (summary ? "summary_" : "diff_result_") + safeFileToken(result.getJobInstanceId()) + ".zip";
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, attachmentHeader(fileName));
        try {
            filePackager.writeZip(files, response.getOutputStream());
        } catch (Exception e) {
            LOG.error("打包下载数据比对结果文件失败: jobInstanceId={}, summary={}", result.getJobInstanceId(), summary, e);
            if (!response.isCommitted()) {
                throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    summary ? "下载数据比对汇总文件失败" : "下载数据比对差异文件失败",
                    e
                );
            }
        }
    }

    private static String safeFileToken(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String attachmentHeader(String fileName) {
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        return "attachment; filename=\"" + encoded + "\"; filename*=UTF-8''" + encoded;
    }

    private ResponseEntity<Resource> download(DataCompareResultDTO result, boolean summary, int tableIndex) {
        DataCompareTableResultDTO table = null;
        if (result.getTables() != null && !result.getTables().isEmpty()) {
            int index = Math.max(0, Math.min(tableIndex, result.getTables().size() - 1));
            table = result.getTables().get(index);
        }
        String path = table == null
            ? (summary ? result.getSummaryPath() : result.getResultPath())
            : (summary ? table.getSummaryPath() : table.getResultPath());
        String format = table == null ? result.getResultFormat() : table.getResultFormat();
        if (path == null || path.isBlank()) {
            return ResponseEntity.notFound().build();
        }
        try {
            InputStream inputStream = fileStorageStrategy.download(path);
            Resource resource = new InputStreamResource(inputStream);
            String fileName = path.contains("/") ? path.substring(path.lastIndexOf("/") + 1) : path;
            String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
            MediaType mediaType = summary || "CSV".equalsIgnoreCase(format)
                ? MediaType.parseMediaType("text/csv; charset=UTF-8")
                : MediaType.APPLICATION_OCTET_STREAM;
            return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + encoded + "\"; filename*=UTF-8''" + encoded)
                .body(resource);
        } catch (Exception e) {
            LOG.error("下载数据比对结果文件失败: {}", path, e);
            return ResponseEntity.notFound().build();
        }
    }
}
