package com.data.datafusion.web.rest;

import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.service.DataModelLineageService;
import com.data.datafusion.service.DataModelMaterializeService;
import com.data.datafusion.service.DataModelPreviewService;
import com.data.datafusion.service.DataModelService;
import com.data.datafusion.service.DataSourceService;
import com.data.datafusion.service.DimensionValueService;
import com.data.datafusion.service.ModelFieldService;
import com.data.datafusion.service.TimeDimensionDataService;
import com.data.datafusion.service.dto.DataModelDTO;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MaterializeFieldDTO;
import com.data.datafusion.service.dto.MaterializeOptionDTO;
import com.data.datafusion.service.dto.MaterializeOptionsDTO;
import com.data.datafusion.service.dto.MaterializeRequestDTO;
import com.data.datafusion.service.dto.MaterializeResponseDTO;
import com.data.datafusion.service.dto.ModelFieldDTO;
import com.data.datafusion.service.dto.ModelLineageDTO;
import com.data.datafusion.service.dto.ModelPreviewDTO;
import com.data.datafusion.service.dto.TimeDataRequestDTO;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import com.data.datafusion.web.rest.errors.BadRequestAlertException;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.impl.LogicConverter;
import com.data.metadata.util.DBUtils;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tech.jhipster.web.util.HeaderUtil;
import tech.jhipster.web.util.ResponseUtil;

@RestController
@RequestMapping("/api/data-models")
public class DataModelResource {

    private static final Logger LOG = LoggerFactory.getLogger(DataModelResource.class);

    private static final String ENTITY_NAME = "dataModel";

    @Value("${jhipster.clientApp.name}")
    private String applicationName;

    private final DataModelService dataModelService;
    private final DataModelRepository dataModelRepository;
    private final ModelFieldService modelFieldService;
    private final DataModelMaterializeService materializeService;
    private final DataSourceService dataSourceService;
    private final TimeDimensionDataService timeDimensionDataService;
    private final DimensionValueService dimensionValueService;
    private final DataModelPreviewService dataModelPreviewService;
    private final DataModelLineageService dataModelLineageService;
    private final MaterializeOptionsService materializeOptionsService;

    public DataModelResource(
        DataModelService dataModelService,
        DataModelRepository dataModelRepository,
        ModelFieldService modelFieldService,
        DataModelMaterializeService materializeService,
        DataSourceService dataSourceService,
        TimeDimensionDataService timeDimensionDataService,
        DimensionValueService dimensionValueService,
        DataModelPreviewService dataModelPreviewService,
        DataModelLineageService dataModelLineageService,
        MaterializeOptionsService materializeOptionsService
    ) {
        this.dataModelService = dataModelService;
        this.dataModelRepository = dataModelRepository;
        this.modelFieldService = modelFieldService;
        this.materializeService = materializeService;
        this.dataSourceService = dataSourceService;
        this.timeDimensionDataService = timeDimensionDataService;
        this.dimensionValueService = dimensionValueService;
        this.dataModelPreviewService = dataModelPreviewService;
        this.dataModelLineageService = dataModelLineageService;
        this.materializeOptionsService = materializeOptionsService;
    }

    @PostMapping("")
    public ResponseEntity<DataModelDTO> createDataModel(@RequestBody DataModelDTO dataModelDTO) throws URISyntaxException {
        LOG.debug("REST request to save DataModel : {}", dataModelDTO);
        if (dataModelDTO.getId() != null) {
            throw new BadRequestAlertException("A new dataModel cannot already have an ID", ENTITY_NAME, "idexists");
        }
        dataModelDTO = dataModelService.save(dataModelDTO);
        return ResponseEntity.created(new URI("/api/data-models/" + dataModelDTO.getId()))
            .headers(HeaderUtil.createEntityCreationAlert(applicationName, false, ENTITY_NAME, dataModelDTO.getId().toString()))
            .body(dataModelDTO);
    }

    @PutMapping("/{id}")
    public ResponseEntity<DataModelDTO> updateDataModel(
        @PathVariable(value = "id", required = false) final String id,
        @RequestBody DataModelDTO dataModelDTO
    ) throws URISyntaxException {
        LOG.debug("REST request to update DataModel : {}, {}", id, dataModelDTO);
        if (dataModelDTO.getId() == null) {
            throw new BadRequestAlertException("Invalid id", ENTITY_NAME, "idnull");
        }
        if (!Objects.equals(id, dataModelDTO.getId())) {
            throw new BadRequestAlertException("Invalid ID", ENTITY_NAME, "idinvalid");
        }
        if (!dataModelRepository.existsById(id)) {
            throw new BadRequestAlertException("Entity not found", ENTITY_NAME, "idnotfound");
        }
        dataModelDTO = dataModelService.update(dataModelDTO);
        return ResponseEntity.ok()
            .headers(HeaderUtil.createEntityUpdateAlert(applicationName, false, ENTITY_NAME, dataModelDTO.getId().toString()))
            .body(dataModelDTO);
    }

    @PatchMapping(value = "/{id}", consumes = { "application/json", "application/merge-patch+json" })
    public ResponseEntity<DataModelDTO> partialUpdateDataModel(
        @PathVariable(value = "id", required = false) final String id,
        @RequestBody DataModelDTO dataModelDTO
    ) throws URISyntaxException {
        LOG.debug("REST request to partial update DataModel : {}, {}", id, dataModelDTO);
        if (dataModelDTO.getId() == null) {
            throw new BadRequestAlertException("Invalid id", ENTITY_NAME, "idnull");
        }
        if (!Objects.equals(id, dataModelDTO.getId())) {
            throw new BadRequestAlertException("Invalid ID", ENTITY_NAME, "idinvalid");
        }
        if (!dataModelRepository.existsById(id)) {
            throw new BadRequestAlertException("Entity not found", ENTITY_NAME, "idnotfound");
        }
        Optional<DataModelDTO> result = dataModelService.partialUpdate(dataModelDTO);
        return ResponseUtil.wrapOrNotFound(
            result,
            HeaderUtil.createEntityUpdateAlert(applicationName, false, ENTITY_NAME, dataModelDTO.getId().toString())
        );
    }

    @GetMapping("")
    public ResponseEntity<List<DataModelDTO>> getAllDataModels() {
        LOG.debug("REST request to get all DataModels");
        List<DataModelDTO> list = dataModelService.findAll();
        return ResponseEntity.ok().body(list);
    }

    @GetMapping("/by-directory")
    public ResponseEntity<List<DataModelDTO>> getDataModelsByDirectory(@RequestParam String directoryId) {
        LOG.debug("REST request to get DataModels by directoryId : {}", directoryId);
        List<DataModelDTO> list = dataModelService.findByDirectoryId(directoryId);
        return ResponseEntity.ok().body(list);
    }

    @GetMapping("/by-type")
    public ResponseEntity<List<DataModelDTO>> getDataModelsByType(@RequestParam String modelType) {
        LOG.debug("REST request to get DataModels by modelType : {}", modelType);
        List<DataModelDTO> list = dataModelService.findByModelType(modelType);
        return ResponseEntity.ok().body(list);
    }

    @GetMapping("/{id}")
    public ResponseEntity<DataModelDTO> getDataModel(@PathVariable("id") String id) {
        LOG.debug("REST request to get DataModel : {}", id);
        Optional<DataModelDTO> dataModelDTO = dataModelService.findOne(id);
        return ResponseUtil.wrapOrNotFound(dataModelDTO);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteDataModel(@PathVariable("id") String id) {
        LOG.debug("REST request to delete DataModel : {}", id);
        modelFieldService.deleteByModelId(id);
        dataModelService.delete(id);
        return ResponseEntity.noContent()
            .headers(HeaderUtil.createEntityDeletionAlert(applicationName, false, ENTITY_NAME, id.toString()))
            .build();
    }

    @GetMapping("/{id}/fields")
    public ResponseEntity<List<ModelFieldDTO>> getModelFields(@PathVariable("id") String id) {
        LOG.debug("REST request to get ModelFields for DataModel : {}", id);
        List<ModelFieldDTO> fields = modelFieldService.findByModelId(id);
        return ResponseEntity.ok().body(fields);
    }

    @GetMapping("/{id}/values")
    public ResponseEntity<Map<String, Object>> getDimensionValues(
        @PathVariable("id") String id,
        @RequestParam("fieldName") String fieldName,
        @RequestParam(value = "keyword", required = false) String keyword,
        @RequestParam(value = "page", required = false, defaultValue = "1") Integer page,
        @RequestParam(value = "size", required = false, defaultValue = "20") Integer size
    ) {
        LOG.debug("REST request to get dimension values for DataModel : {}, field : {}", id, fieldName);
        try {
            return ResponseEntity.ok().body(dimensionValueService.pageValues(id, fieldName, keyword, page, size));
        } catch (IllegalArgumentException e) {
            throw new BadRequestAlertException(e.getMessage(), ENTITY_NAME, "dimensionValueError");
        }
    }

    @GetMapping("/{id}/preview")
    public ResponseEntity<ModelPreviewDTO> previewModelData(
        @PathVariable("id") String id,
        @RequestParam(value = "limit", required = false, defaultValue = "100") Integer limit
    ) {
        LOG.debug("REST request to preview DataModel data : {}, limit : {}", id, limit);
        try {
            return ResponseEntity.ok().body(dataModelPreviewService.preview(id, limit));
        } catch (IllegalArgumentException e) {
            throw new BadRequestAlertException(e.getMessage(), ENTITY_NAME, "previewError");
        }
    }

    @GetMapping("/{id}/lineage")
    public ResponseEntity<ModelLineageDTO> getModelLineage(@PathVariable("id") String id) {
        LOG.debug("REST request to get DataModel lineage : {}", id);
        try {
            return ResponseEntity.ok().body(dataModelLineageService.build(id));
        } catch (IllegalArgumentException e) {
            throw new BadRequestAlertException(e.getMessage(), ENTITY_NAME, "lineageError");
        }
    }

    @PostMapping("/{id}/fields")
    public ResponseEntity<List<ModelFieldDTO>> saveModelFields(
        @PathVariable("id") String id,
        @RequestBody List<ModelFieldDTO> modelFieldDTOs
    ) {
        LOG.debug("REST request to save ModelFields for DataModel : {}", id);
        for (ModelFieldDTO field : modelFieldDTOs) {
            field.setModelId(id);
            field.setId(null);
        }
        try {
            modelFieldService.validateDimensionRoles(modelFieldDTOs);
        } catch (IllegalArgumentException e) {
            throw new BadRequestAlertException(e.getMessage(), ENTITY_NAME, "invalidModelField");
        }
        modelFieldService.deleteByModelId(id);
        try {
            List<ModelFieldDTO> saved = modelFieldService.saveAll(modelFieldDTOs);
            return ResponseEntity.ok().body(saved);
        } catch (IllegalArgumentException e) {
            throw new BadRequestAlertException(e.getMessage(), ENTITY_NAME, "invalidModelField");
        }
    }

    @GetMapping("/materialize-types")
    public ResponseEntity<List<String>> getSupportedPhysicalTypes(@RequestParam String dataSourceId) {
        LOG.debug("REST request to get supported physical types for DataSource : {}", dataSourceId);
        Optional<DataSourceDTO> dsOpt = dataSourceService.findOne(dataSourceId);
        if (dsOpt.isEmpty()) {
            throw new BadRequestAlertException("数据源不存在", ENTITY_NAME, "datasource not found");
        }
        String dbType = DBUtils.getDBType(dsOpt.get().getType(), dsOpt.get().getUrl());
        List<String> types = DatabaseConverter.getSupportedTypes(dbType);
        return ResponseEntity.ok().body(types);
    }

    @GetMapping("/logical-types")
    public ResponseEntity<List<Map<String, String>>> getSupportedLogicalTypes() {
        LOG.debug("REST request to get supported logical field types");
        List<String> typeNames = DatabaseConverter.getSupportedTypes("common");
        List<Map<String, String>> result = new ArrayList<>();
        for (String typeName : typeNames) {
            Map<String, String> item = new HashMap<>();
            item.put("type", typeName);
            String label = LogicConverter.LOGIC_TYPE_LABELS.getOrDefault(typeName, typeName);
            item.put("label", label + "(" + typeName + ")");
            result.add(item);
        }
        return ResponseEntity.ok().body(result);
    }

    @GetMapping("/{id}/materialize-options")
    public ResponseEntity<MaterializeOptionsDTO> getMaterializeOptions(
        @PathVariable("id") String id,
        @RequestParam String dataSourceId
    ) {
        LOG.debug("REST request to get materialize options for DataModel : {} and DataSource : {}", id, dataSourceId);
        Optional<DataSourceDTO> dsOpt = dataSourceService.findOne(dataSourceId);
        if (dsOpt.isEmpty()) {
            throw new BadRequestAlertException("数据源不存在", ENTITY_NAME, "datasource not found");
        }
        String dbType = DBUtils.getDBType(dsOpt.get().getType(), dsOpt.get().getUrl());
        List<MaterializeOptionDTO> options = materializeOptionsService.describe(dbType);

        Map<String, String> values = new LinkedHashMap<>();
        for (MaterializeOptionDTO option : options) {
            values.put(option.getKey(), option.getDefaultValue() != null ? option.getDefaultValue() : "");
        }
        // 只有目标数据源与上次物化一致时才回填已保存配置，避免把其他数据库的参数套到新数据源上。
        dataModelService
            .findOne(id)
            .filter(model -> Objects.equals(model.getDataSourceId(), dataSourceId))
            .map(DataModelDTO::getMaterializeOptions)
            .filter(saved -> saved != null && !saved.isEmpty())
            .ifPresent(values::putAll);

        MaterializeOptionsDTO response = new MaterializeOptionsDTO();
        response.setDbType(dbType);
        response.setOptions(options);
        response.setValues(values);
        return ResponseEntity.ok().body(response);
    }

    @GetMapping("/{id}/materialize-fields")
    public ResponseEntity<List<MaterializeFieldDTO>> getMaterializeFields(
        @PathVariable("id") String id,
        @RequestParam String dataSourceId
    ) {
        LOG.debug("REST request to get materialize fields for DataModel : {} and DataSource : {}", id, dataSourceId);
        List<ModelFieldDTO> modelFields = modelFieldService.findByModelId(id);

        String dbType = "mysql";
        Optional<DataSourceDTO> dsDTO = dataSourceService.findOne(dataSourceId);
        if (dsDTO.isPresent()) {
            dbType = DBUtils.getDBType(dsDTO.get().getType(), dsDTO.get().getUrl());
        }

        List<MaterializeFieldDTO> fields = materializeService.prepareMaterializeFields(modelFields, dbType);
        return ResponseEntity.ok().body(fields);
    }

    @PostMapping("/{id}/materialize-check")
    public ResponseEntity<MaterializeResponseDTO> checkMaterialize(
        @PathVariable("id") String id,
        @RequestBody MaterializeRequestDTO request
    ) {
        LOG.debug("REST request to check materialize status for DataModel : {}", id);
        MaterializeResponseDTO response = materializeService.checkTableExists(request);
        return ResponseEntity.ok().body(response);
    }

    @PostMapping("/{id}/materialize-ddl")
    public ResponseEntity<MaterializeResponseDTO> generateMaterializeDDL(
        @PathVariable("id") String id,
        @RequestBody MaterializeRequestDTO request
    ) {
        LOG.debug("REST request to generate materialize DDL for DataModel : {}", id);
        applySavedDbOptions(id, request);
        MaterializeResponseDTO response = materializeService.generateDDL(request);
        return ResponseEntity.ok().body(response);
    }

    @PostMapping("/{id}/materialize")
    public ResponseEntity<MaterializeResponseDTO> materialize(
        @PathVariable("id") String id,
        @RequestBody MaterializeRequestDTO request
    ) {
        LOG.debug("REST request to materialize DataModel : {} to table : {}", id, request.getTableName());
        applySavedDbOptions(id, request);
        MaterializeResponseDTO response = materializeService.materialize(request);
        if (response.isSuccess()) {
            dataModelService.findOne(id).ifPresent(existing -> {
                existing.setDataSourceId(request.getDataSourceId());
                existing.setSchemaName(request.getSchemaName());
                existing.setTableName(request.getTableName());
                existing.setMaterializeOptions(
                    request.getDbOptions() == null ? new LinkedHashMap<>() : new LinkedHashMap<>(request.getDbOptions())
                );
                dataModelService.partialUpdate(existing);
            });
            if (Boolean.TRUE.equals(request.getGenerateData())) {
                try {
                    TimeDataRequestDTO dataRequest = new TimeDataRequestDTO();
                    dataRequest.setDataSourceId(request.getDataSourceId());
                    dataRequest.setSchemaName(request.getSchemaName());
                    dataRequest.setTableName(request.getTableName());
                    dataRequest.setStart(request.getDataStart());
                    dataRequest.setEnd(request.getDataEnd());
                    dataRequest.setOverwrite(true);
                    int rows = timeDimensionDataService.generate(id, dataRequest);
                    response.setDataRows(rows);
                    response.setMessage(response.getMessage() + "，已生成预置数据 " + rows + " 行");
                } catch (RuntimeException e) {
                    LOG.warn("生成时间维度预置数据失败: {}", e.getMessage());
                    response.setMessage(response.getMessage() + "；生成预置数据失败：" + e.getMessage());
                }
            }
            return ResponseEntity.ok().body(response);
        } else {
            return ResponseEntity.badRequest().body(response);
        }
    }

    @PostMapping("/{id}/generate-time-data")
    public ResponseEntity<?> generateTimeData(@PathVariable("id") String id, @RequestBody TimeDataRequestDTO request) {
        LOG.debug("REST request to generate time dimension data for DataModel : {}", id);
        try {
            int rows = timeDimensionDataService.generate(id, request);
            return ResponseEntity.ok().body(Map.of("rows", rows));
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new BadRequestAlertException(e.getMessage(), ENTITY_NAME, "timeDataError");
        }
    }

    /**
     * 请求未显式携带数据库配置时，沿用模型上次物化保存的配置（仅当目标数据源一致）。
     */
    private void applySavedDbOptions(String modelId, MaterializeRequestDTO request) {
        if (request.getDbOptions() != null) {
            return;
        }
        dataModelService
            .findOne(modelId)
            .filter(model -> Objects.equals(model.getDataSourceId(), request.getDataSourceId()))
            .map(DataModelDTO::getMaterializeOptions)
            .filter(saved -> saved != null && !saved.isEmpty())
            .ifPresent(saved -> request.setDbOptions(new LinkedHashMap<>(saved)));
    }
}