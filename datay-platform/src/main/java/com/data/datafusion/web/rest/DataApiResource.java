package com.data.datafusion.web.rest;

import com.data.datafusion.service.DataApiDocumentService;
import com.data.datafusion.service.DataApiExecuteService;
import com.data.datafusion.service.DataApiService;
import com.data.datafusion.service.dto.DataApiDTO;
import com.data.datafusion.service.dto.DataApiDebugRequestDTO;
import com.data.datafusion.web.rest.errors.BadRequestAlertException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import tech.jhipster.web.util.HeaderUtil;
import tech.jhipster.web.util.PaginationUtil;
import tech.jhipster.web.util.ResponseUtil;

/**
 * REST controller for managing {@link com.data.datafusion.domain.DataApi}.
 */
@RestController
@RequestMapping("/api/data-apis")
public class DataApiResource {

    private static final Logger LOG = LoggerFactory.getLogger(DataApiResource.class);

    private static final String ENTITY_NAME = "dataApi";

    @Value("${jhipster.clientApp.name}")
    private String applicationName;

    private final DataApiService dataApiService;

    private final DataApiExecuteService dataApiExecuteService;

    private final DataApiDocumentService dataApiDocumentService;

    public DataApiResource(
        DataApiService dataApiService,
        DataApiExecuteService dataApiExecuteService,
        DataApiDocumentService dataApiDocumentService
    ) {
        this.dataApiService = dataApiService;
        this.dataApiExecuteService = dataApiExecuteService;
        this.dataApiDocumentService = dataApiDocumentService;
    }

    /**
     * {@code POST  /api/data-apis/debug} : debug an unsaved dataApi configuration.
     *
     * <p>调试不落库、不检查启用状态、不写调用日志；执行失败时仍返回 HTTP 200，
     * 由响应体中的 {@code code/message} 表示错误。</p>
     */
    @PostMapping("/debug")
    public ResponseEntity<Map<String, Object>> debugDataApi(@RequestBody(required = false) DataApiDebugRequestDTO request) {
        LOG.debug("REST request to debug DataApi");
        if (request == null || request.getDataApi() == null) {
            throw new BadRequestAlertException("调试请求缺少服务配置", ENTITY_NAME, "invalidDebugRequest");
        }
        return ResponseEntity.ok(dataApiExecuteService.debugInvoke(request.getDataApi(), request.getParams()));
    }

    /**
     * {@code POST  /api/data-apis} : Create a new dataApi.
     */
    @PostMapping("")
    public ResponseEntity<DataApiDTO> createDataApi(@RequestBody DataApiDTO dataApiDTO) throws URISyntaxException {
        LOG.debug("REST request to save DataApi : {}", dataApiDTO);
        if (dataApiDTO.getId() != null) {
            throw new BadRequestAlertException("A new dataApi cannot already have an ID", ENTITY_NAME, "idexists");
        }
        try {
            dataApiDTO = dataApiService.save(dataApiDTO);
        } catch (IllegalArgumentException e) {
            throw new BadRequestAlertException(e.getMessage(), ENTITY_NAME, "invalidDataApi");
        }
        return ResponseEntity.created(new URI("/api/data-apis/" + dataApiDTO.getId()))
            .headers(HeaderUtil.createEntityCreationAlert(applicationName, false, ENTITY_NAME, dataApiDTO.getId().toString()))
            .body(dataApiDTO);
    }

    /**
     * {@code PUT  /api/data-apis/:id} : Updates an existing dataApi.
     */
    @PutMapping("/{id}")
    public ResponseEntity<DataApiDTO> updateDataApi(
        @PathVariable(value = "id", required = false) final String id,
        @RequestBody DataApiDTO dataApiDTO
    ) {
        LOG.debug("REST request to update DataApi : {}, {}", id, dataApiDTO);
        if (dataApiDTO.getId() == null) {
            throw new BadRequestAlertException("Invalid id", ENTITY_NAME, "idnull");
        }
        if (!id.equals(dataApiDTO.getId())) {
            throw new BadRequestAlertException("Invalid ID", ENTITY_NAME, "idinvalid");
        }
        Optional<DataApiDTO> result;
        try {
            result = dataApiService.update(id, dataApiDTO);
        } catch (IllegalArgumentException e) {
            throw new BadRequestAlertException(e.getMessage(), ENTITY_NAME, "invalidDataApi");
        }
        return ResponseUtil.wrapOrNotFound(
            result,
            HeaderUtil.createEntityUpdateAlert(applicationName, false, ENTITY_NAME, dataApiDTO.getId().toString())
        );
    }

    /**
     * {@code GET  /api/data-apis} : get all the dataApis.
     */
    @GetMapping("")
    public ResponseEntity<List<DataApiDTO>> getAllDataApis(
        @org.springdoc.core.annotations.ParameterObject Pageable pageable,
        @RequestParam(value = "search", required = false) String search,
        @RequestParam(value = "directoryId", required = false) String directoryId,
        @RequestParam(value = "uncategorized", required = false, defaultValue = "false") boolean uncategorized
    ) {
        LOG.debug(
            "REST request to get a page of DataApis with search: {}, directoryId: {}, uncategorized: {}",
            search,
            directoryId,
            uncategorized
        );
        Page<DataApiDTO> page = dataApiService.findAll(pageable, search, directoryId, uncategorized);
        HttpHeaders headers = PaginationUtil.generatePaginationHttpHeaders(ServletUriComponentsBuilder.fromCurrentRequest(), page);
        return ResponseEntity.ok().headers(headers).body(page.getContent());
    }

    /**
     * {@code GET  /api/data-apis/by-dataset/:datasetId} : get the dataApi published for a dataset.
     */
    @GetMapping("/by-dataset/{datasetId}")
    public ResponseEntity<DataApiDTO> getDataApiByDataset(@PathVariable("datasetId") String datasetId) {
        LOG.debug("REST request to get DataApi by dataset : {}", datasetId);
        return ResponseUtil.wrapOrNotFound(dataApiService.findByDatasetId(datasetId));
    }

    /**
     * {@code GET  /api/data-apis/:id} : get the "id" dataApi.
     */
    @GetMapping("/{id}")
    public ResponseEntity<DataApiDTO> getDataApi(@PathVariable("id") String id) {
        LOG.debug("REST request to get DataApi : {}", id);
        Optional<DataApiDTO> dataApiDTO = dataApiService.findOne(id);
        return ResponseUtil.wrapOrNotFound(dataApiDTO);
    }

    /**
     * {@code GET  /api/data-apis/:id/document} : export the API document as Markdown or OpenAPI JSON.
     *
     * @param id     the id of the dataApi.
     * @param format the document format, {@code markdown} (default) or {@code openapi}.
     * @return the document file as an attachment.
     */
    @GetMapping("/{id}/document")
    public ResponseEntity<byte[]> exportDocument(
        @PathVariable("id") String id,
        @RequestParam(value = "format", required = false, defaultValue = "markdown") String format
    ) {
        LOG.debug("REST request to export DataApi document : {}, format={}", id, format);
        DataApiDocumentService.DocumentFormat documentFormat;
        try {
            documentFormat = DataApiDocumentService.DocumentFormat.from(format);
        } catch (IllegalArgumentException e) {
            throw new BadRequestAlertException(e.getMessage(), ENTITY_NAME, "invalidDocumentFormat");
        }
        return dataApiDocumentService
            .generate(id, documentFormat, resolveBaseUrl())
            .map(file ->
                ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(file.contentType()))
                    .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.fileName(), StandardCharsets.UTF_8).build().toString()
                    )
                    .body(file.content())
            )
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据服务不存在: " + id));
    }

    private static String resolveBaseUrl() {
        try {
            return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
        } catch (IllegalStateException e) {
            return "";
        }
    }

    /**
     * {@code PATCH  /api/data-apis/:id/directory} : move the dataApi to a directory.
     *
     * @param id   the id of the dataApi.
     * @param body the request body containing {@code directoryId}; null means uncategorized.
     */
    @PatchMapping("/{id}/directory")
    public ResponseEntity<DataApiDTO> moveDataApiToDirectory(@PathVariable("id") String id, @RequestBody java.util.Map<String, String> body) {
        LOG.debug("REST request to move DataApi to directory : {}, {}", id, body);
        String directoryId = body == null ? null : body.get("directoryId");
        try {
            return ResponseEntity.ok().body(dataApiService.moveToDirectory(id, directoryId));
        } catch (IllegalArgumentException e) {
            throw new BadRequestAlertException(e.getMessage(), ENTITY_NAME, "invalidDirectory");
        }
    }

    /**
     * {@code DELETE  /api/data-apis/:id} : delete the "id" dataApi.
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteDataApi(@PathVariable("id") String id) {
        LOG.debug("REST request to delete DataApi : {}", id);
        dataApiService.delete(id);
        return ResponseEntity.noContent()
            .headers(HeaderUtil.createEntityDeletionAlert(applicationName, false, ENTITY_NAME, id.toString()))
            .build();
    }
}
