package com.data.datafusion.service;

import com.data.datafusion.domain.AnalysisDashboard;
import com.data.datafusion.domain.AnalysisDataset;
import com.data.datafusion.domain.DataApi;
import com.data.datafusion.domain.ETLTaskDirectory;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.AnalysisDashboardRepository;
import com.data.datafusion.repository.AnalysisDatasetRepository;
import com.data.datafusion.repository.DataApiRepository;
import com.data.datafusion.repository.ETLTaskDirectoryRepository;
import com.data.datafusion.service.dashboard.AnalysisDatasetResolver;
import com.data.datafusion.service.dashboard.DashboardSqlGuard;
import com.data.datafusion.service.dashboard.DatasetQueryOptions;
import com.data.datafusion.service.dashboard.DatasetQueryService;
import com.data.datafusion.service.dto.AnalysisDatasetDTO;
import com.data.datafusion.service.mapper.AnalysisDatasetMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.SQLException;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 分析数据集管理：指标数据集与 SQL 数据集的增删改查、定义校验和预览。
 */
@Service
@Transactional
public class AnalysisDatasetService {

    private static final Logger LOG = LoggerFactory.getLogger(AnalysisDatasetService.class);

    /** 数据集预览固定返回行数，避免一次加载过多数据。 */
    private static final int PREVIEW_ROWS = 100;

    private final AnalysisDatasetRepository repository;
    private final AnalysisDashboardRepository dashboardRepository;
    private final DataApiRepository dataApiRepository;
    private final AnalysisDatasetMapper mapper;
    private final AnalysisDatasetResolver datasetResolver;
    private final DatasetQueryService datasetQueryService;
    private final RoleDatasetScopeService roleDatasetScopeService;
    private final ObjectMapper objectMapper;
    private final DatasetPersistenceService datasetPersistenceService;
    private final ETLTaskDirectoryRepository etlTaskDirectoryRepository;

    public AnalysisDatasetService(
        AnalysisDatasetRepository repository,
        AnalysisDashboardRepository dashboardRepository,
        DataApiRepository dataApiRepository,
        AnalysisDatasetMapper mapper,
        AnalysisDatasetResolver datasetResolver,
        DatasetQueryService datasetQueryService,
        RoleDatasetScopeService roleDatasetScopeService,
        ObjectMapper objectMapper,
        DatasetPersistenceService datasetPersistenceService,
        ETLTaskDirectoryRepository etlTaskDirectoryRepository
    ) {
        this.repository = repository;
        this.dashboardRepository = dashboardRepository;
        this.dataApiRepository = dataApiRepository;
        this.mapper = mapper;
        this.datasetResolver = datasetResolver;
        this.datasetQueryService = datasetQueryService;
        this.roleDatasetScopeService = roleDatasetScopeService;
        this.objectMapper = objectMapper;
        this.datasetPersistenceService = datasetPersistenceService;
        this.etlTaskDirectoryRepository = etlTaskDirectoryRepository;
    }

    public AnalysisDatasetDTO save(AnalysisDatasetDTO dto) {
        validate(dto);
        String code = resolveCode(dto.getCode(), null);
        ZonedDateTime now = ZonedDateTime.now();
        dto.setId(null);
        dto.setTenantId(null);
        dto.setCode(code);
        dto.setType(normalizeType(dto.getType()));
        dto.setCreateTime(now);
        dto.setUpdateTime(now);
        if (dto.getStatus() == null || dto.getStatus().isBlank()) {
            dto.setStatus(AnalysisDataset.STATUS_ENABLED);
        }
        dto.setDefinition(normalizeDefinition(dto.getType(), dto.getDefinition(), dto.getDataSourceId()));
        if (dto.getPersistEnabled() == null) {
            dto.setPersistEnabled(Boolean.FALSE);
        }
        // 新建时忽略客户端提交的运行时状态，避免伪造 READY 结果或绑定已有任务。
        dto.setPersistStatus(AnalysisDataset.PERSIST_STATUS_DISABLED);
        dto.setPersistLastRunTime(null);
        dto.setPersistLastSuccessTime(null);
        dto.setPersistLastError(null);
        dto.setPersistDefinitionHash(null);
        dto.setPersistEtlTaskId(null);
        dto.setPersistJobId(null);
        dto.setPersistRowCount(null);
        normalizeDirectory(dto);
        datasetPersistenceService.validateConfig(dto);
        AnalysisDataset entity = repository.save(mapper.toEntity(dto));
        entity = datasetPersistenceService.sync(entity);
        return mapper.toDto(entity);
    }

    public Optional<AnalysisDatasetDTO> update(String id, AnalysisDatasetDTO dto) {
        validate(dto);
        return repository
            .findById(id)
            .map(existing -> {
                dto.setId(id);
                dto.setTenantId(existing.getTenantId());
                dto.setType(normalizeType(dto.getType()));
                dto.setCreateTime(existing.getCreateTime());
                dto.setUpdateTime(ZonedDateTime.now());
                dto.setCode(resolveCode(dto.getCode() == null || dto.getCode().isBlank() ? existing.getCode() : dto.getCode(), id));
                if (dto.getStatus() == null || dto.getStatus().isBlank()) {
                    dto.setStatus(existing.getStatus() == null ? AnalysisDataset.STATUS_ENABLED : existing.getStatus());
                }
                String definition = normalizeDefinition(dto.getType(), dto.getDefinition(), dto.getDataSourceId());
                if (dto.getFields() == null) {
                    // 未显式提交字段信息时：定义未变则沿用旧缓存，定义变化则等待下次预览重建。
                    dto.setFields(definition.equals(existing.getDefinition()) ? existing.getFields() : null);
                }
                dto.setDefinition(definition);
                if (dto.getPersistEnabled() == null) {
                    copyPersistenceFields(existing, dto);
                } else {
                    // 状态、摘要、时间与任务绑定只由服务端维护，不能信任客户端提交值。
                    copyPersistenceRuntimeState(existing, dto);
                }
                // directoryId 为 null 表示保持原目录不变；空字符串表示移动到未分类。
                if (dto.getDirectoryId() == null) {
                    dto.setDirectoryId(existing.getDirectoryId());
                }
                normalizeDirectory(dto);
                datasetPersistenceService.validateConfig(dto);
                AnalysisDataset entity = repository.save(mapper.toEntity(dto));
                entity = datasetPersistenceService.sync(entity);
                return mapper.toDto(entity);
            });
    }

    @Transactional(readOnly = true)
    public Page<AnalysisDatasetDTO> findAll(Pageable pageable, String search) {
        return findAll(pageable, search, null);
    }

    /**
     * 分页查询数据集，可按名称/编码/描述搜索，并按目录（包含所有子孙目录）筛选。
     */
    @Transactional(readOnly = true)
    public Page<AnalysisDatasetDTO> findAll(Pageable pageable, String search, String directoryId) {
        Specification<AnalysisDataset> specification = buildSearchSpecification(search);
        if (StringUtils.hasText(directoryId)) {
            Set<String> directoryIds = collectDirectorySubtreeIds(directoryId);
            specification = specification.and((root, query, criteriaBuilder) ->
                directoryIds.isEmpty()
                    ? criteriaBuilder.disjunction()
                    : root.get("directoryId").in(directoryIds)
            );
        }
        Page<AnalysisDatasetDTO> page = repository.findAll(specification, pageable).map(mapper::toDto);
        fillPublishedInfo(page.getContent());
        return page;
    }

    /**
     * 收集目录及其所有子孙目录 ID。
     */
    private Set<String> collectDirectorySubtreeIds(String directoryId) {
        Set<String> ids = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(directoryId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            if (!ids.add(current)) {
                continue;
            }
            etlTaskDirectoryRepository.findByParentIdOrderBySortOrderAsc(current).forEach(child -> queue.add(child.getId()));
        }
        return ids;
    }

    @Transactional(readOnly = true)
    public List<AnalysisDatasetDTO> findAllSimple() {
        List<AnalysisDatasetDTO> result = repository.findAll().stream().map(mapper::toDto).collect(Collectors.toList());
        fillPublishedInfo(result);
        return result;
    }

    @Transactional(readOnly = true)
    public Optional<AnalysisDatasetDTO> findOne(String id) {
        return repository.findById(id).map(mapper::toDto).map(dto -> {
            fillPublishedInfo(List.of(dto));
            return dto;
        });
    }

    @Transactional(readOnly = true)
    public Optional<AnalysisDatasetDTO> findByCode(String code) {
        return repository.findByCode(code).map(mapper::toDto).map(dto -> {
            fillPublishedInfo(List.of(dto));
            return dto;
        });
    }

    public void delete(String id) {
        long references = countReferences(id);
        if (references > 0) {
            throw new IllegalArgumentException("数据集正被 " + references + " 个看板引用，请先解除引用后再删除");
        }
        dataApiRepository
            .findByDatasetId(id)
            .ifPresent(api -> {
                throw new IllegalArgumentException("数据集已发布为数据服务：" + api.getCode() + "，请先删除数据服务后再删除数据集");
            });
        // 数据集权限规则依附于数据集，删除数据集时一并清理，避免残留孤儿规则
        roleDatasetScopeService.deleteByDatasetId(id);
        repository.findById(id).ifPresent(datasetPersistenceService::cleanup);
        repository.deleteById(id);
    }

    /**
     * 移动数据集到指定目录；{@code directoryId} 为空表示移动到未分类。
     */
    public AnalysisDatasetDTO moveToDirectory(String id, String directoryId) {
        AnalysisDataset dataset = repository.findById(id).orElseThrow(() -> new IllegalArgumentException("数据集不存在: " + id));
        String normalizedDirectoryId = StringUtils.hasText(directoryId) ? directoryId.trim() : null;
        validateDirectory(normalizedDirectoryId);
        dataset.setDirectoryId(normalizedDirectoryId);
        dataset.setUpdateTime(ZonedDateTime.now());
        return mapper.toDto(repository.save(dataset));
    }

    private void normalizeDirectory(AnalysisDatasetDTO dto) {
        dto.setDirectoryId(StringUtils.hasText(dto.getDirectoryId()) ? dto.getDirectoryId().trim() : null);
        validateDirectory(dto.getDirectoryId());
    }

    /**
     * 校验数据集要归属的目录存在且属于分析数据集目录树。
     */
    private void validateDirectory(String directoryId) {
        if (!StringUtils.hasText(directoryId)) {
            return;
        }
        ETLTaskDirectory directory = etlTaskDirectoryRepository
            .findById(directoryId)
            .orElseThrow(() -> new IllegalArgumentException("目录不存在: " + directoryId));
        if (!TaskConstants.TASK_TYPE_ANALYSIS_DATASET.equals(directory.getTaskType())) {
            throw new IllegalArgumentException("目录与数据集类型不匹配: " + directoryId);
        }
    }

    /**
     * 执行已保存数据集，供对外发布的数据服务复用。
     *
     * <p>SQL 数据集的 {@code ${param}} 参数由调用方传入；指标数据集支持 start/end 覆盖时间范围。
     * 行级权限由 {@link DatasetQueryService} 根据当前 SecurityContext 自动应用。</p>
     */
    @Transactional(readOnly = true)
    public Map<String, Object> executeForApi(String id, Map<String, Object> params, int pageNum, int pageSize) throws SQLException {
        AnalysisDataset entity = repository
            .findById(id)
            .orElseThrow(() -> new IllegalArgumentException("数据集不存在：" + id));
        int effectivePageSize = Math.max(1, Math.min(pageSize, 10000));
        int effectivePageNum = Math.max(1, pageNum);
        long offset = (long) (effectivePageNum - 1) * effectivePageSize;
        DatasetQueryOptions options = new DatasetQueryOptions(
            null,
            null,
            effectivePageSize,
            offset > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) offset
        );
        return datasetQueryService.queryForApi(entity.getId(), params == null ? Map.of() : params, options);
    }

    private DatasetQueryOptions previewQueryOptions() {
        return new DatasetQueryOptions(null, null, PREVIEW_ROWS, 0);
    }

    /**
     * 预览已保存数据集。结果列会缓存到 fields 字段，供设计器做字段选择。
     */
    public Map<String, Object> preview(String id, Map<String, Object> filterValues) throws SQLException {
        AnalysisDataset entity = repository
            .findById(id)
            .orElseThrow(() -> new IllegalArgumentException("数据集不存在：" + id));
        Map<String, Object> dataset = toQueryDataset(entity);
        Map<String, Object> result = datasetQueryService.query(
            dataset,
            entity.getDataSourceId(),
            List.of(),
            filterValues,
            entity.getId(),
            previewQueryOptions()
        );
        cacheFields(entity, result);
        return result;
    }

    /**
     * 预览未保存的数据集定义，用于数据集编辑器实时查看结果。
     */
    public Map<String, Object> previewDefinition(AnalysisDatasetDTO dto, Map<String, Object> filterValues) throws SQLException {
        validate(dto);
        String type = normalizeType(dto.getType());
        String definition = normalizeDefinition(type, dto.getDefinition(), dto.getDataSourceId());
        Map<String, Object> dataset = buildQueryDataset("__preview__", type, definition, dto.getDataSourceId());
        return datasetQueryService.query(dataset, dto.getDataSourceId(), List.of(), filterValues, null, previewQueryOptions());
    }

    /**
     * 校验并规范化定义，返回规范化后的 DTO（不落库）。
     */
    public AnalysisDatasetDTO validateDefinition(AnalysisDatasetDTO dto) {
        validate(dto);
        dto.setType(normalizeType(dto.getType()));
        dto.setDefinition(normalizeDefinition(dto.getType(), dto.getDefinition(), dto.getDataSourceId()));
        datasetPersistenceService.validateConfig(dto);
        return dto;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> persistenceStatus(String id) {
        return datasetPersistenceService.status(id);
    }

    public Map<String, Object> runPersistence(String id) {
        return datasetPersistenceService.run(id);
    }

    public AnalysisDatasetDTO syncPersistenceTask(String id) {
        return mapper.toDto(datasetPersistenceService.syncTask(id));
    }

    private void validate(AnalysisDatasetDTO dto) {
        if (dto == null) {
            throw new IllegalArgumentException("数据集不能为空");
        }
        if (dto.getName() == null || dto.getName().isBlank()) {
            throw new IllegalArgumentException("数据集名称不能为空");
        }
        String type = normalizeType(dto.getType());
        if (!AnalysisDataset.TYPE_METRIC.equals(type) && !AnalysisDataset.TYPE_SQL.equals(type)) {
            throw new IllegalArgumentException("数据集类型只支持 METRIC 或 SQL");
        }
        if (
            dto.getStatus() != null &&
            !dto.getStatus().isBlank() &&
            !AnalysisDataset.STATUS_ENABLED.equals(dto.getStatus()) &&
            !AnalysisDataset.STATUS_DISABLED.equals(dto.getStatus())
        ) {
            throw new IllegalArgumentException("状态只能是 ENABLED 或 DISABLED");
        }
        if (dto.getDefinition() == null || dto.getDefinition().isBlank()) {
            throw new IllegalArgumentException("数据集定义不能为空");
        }
    }

    private String normalizeType(String type) {
        return type == null ? AnalysisDataset.TYPE_METRIC : type.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 校验并规范化定义 JSON：
     * <ul>
     *   <li>METRIC：必须有 metricQuery，且 metricCodes 非空；</li>
     *   <li>SQL：必须有 sql，且为单条只读查询；SQL 数据集必须绑定数据源。</li>
     * </ul>
     */
    private String normalizeDefinition(String rawType, String definitionJson, String dataSourceId) {
        String type = normalizeType(rawType);
        Map<String, Object> definition = parseDefinition(definitionJson);
        if (AnalysisDataset.TYPE_SQL.equals(type)) {
            Object sqlValue = definition.get("sql");
            String sql = sqlValue == null ? null : String.valueOf(sqlValue);
            if (sql == null || sql.isBlank()) {
                throw new IllegalArgumentException("SQL 数据集必须提供 sql");
            }
            definition.put("sql", DashboardSqlGuard.requireReadOnly(sql));
            String effectiveDataSourceId = dataSourceId;
            if (effectiveDataSourceId == null || effectiveDataSourceId.isBlank()) {
                effectiveDataSourceId = DatasetQueryService.asString(definition.get("dataSourceId"));
            }
            if (effectiveDataSourceId == null || effectiveDataSourceId.isBlank()) {
                throw new IllegalArgumentException("SQL 数据集必须绑定数据源");
            }
            definition.put("dataSourceId", effectiveDataSourceId);
            if (!(definition.get("params") instanceof List<?>)) {
                definition.put("params", new ArrayList<>());
            }
        } else {
            Map<String, Object> metricQuery = definition.get("metricQuery") instanceof Map<?, ?> map
                ? DatasetQueryService.asMap(map)
                : definition;
            List<String> metricCodes = DatasetQueryService.asStringList(metricQuery.get("metricCodes"));
            if (metricCodes.isEmpty()) {
                throw new IllegalArgumentException("指标数据集必须至少选择一个指标");
            }
            metricQuery.put("metricCodes", metricCodes);
            metricQuery.put("dimensions", normalizeMetricDimensions(metricQuery.get("dimensions")));
            Map<String, Object> normalized = new LinkedHashMap<>();
            normalized.put("metricQuery", metricQuery);
            definition = normalized;
        }
        try {
            return objectMapper.writeValueAsString(definition);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("数据集定义序列化失败：" + e.getOriginalMessage());
        }
    }

    /**
     * 指标数据集维度去重：同一维度模型 + 角色只能选择一次。
     * AI 生成或人工配置可能重复声明，这里保留首次出现并合并展示字段，避免查询期报“维度重复选择”。
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> normalizeMetricDimensions(Object raw) {
        List<Map<String, Object>> result = new ArrayList<>();
        Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
        for (Object item : raw instanceof List<?> list ? list : List.of()) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            Map<String, Object> dimension = new LinkedHashMap<>((Map<String, Object>) map);
            String code = trimToNull(DatasetQueryService.asString(dimension.get("dimensionModelCode")));
            String role = trimToNull(DatasetQueryService.asString(dimension.get("dimensionRole")));
            String key = (code == null ? "" : code) + "#" + (role == null ? "" : role.toLowerCase(Locale.ROOT));
            Map<String, Object> existing = byKey.get(key);
            if (existing == null) {
                byKey.put(key, dimension);
                result.add(dimension);
                continue;
            }
            List<String> fields = new ArrayList<>(DatasetQueryService.asStringList(existing.get("dimensionFieldNames")));
            for (String field : DatasetQueryService.asStringList(dimension.get("dimensionFieldNames"))) {
                if (!fields.contains(field)) {
                    fields.add(field);
                }
            }
            if (!fields.isEmpty()) {
                existing.put("dimensionFieldNames", fields);
            }
            if (existing.get("levelIndex") == null && dimension.get("levelIndex") != null) {
                existing.put("levelIndex", dimension.get("levelIndex"));
            }
        }
        return result;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private Map<String, Object> parseDefinition(String definitionJson) {
        if (definitionJson == null || definitionJson.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> map = objectMapper.readValue(definitionJson, new TypeReference<>() {});
            return map == null ? new LinkedHashMap<>() : map;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("数据集定义不是合法 JSON：" + e.getOriginalMessage());
        }
    }

    private Map<String, Object> toQueryDataset(AnalysisDataset entity) {
        Map<String, Object> dataset = buildQueryDataset(
            entity.getId(),
            entity.getType(),
            entity.getDefinition(),
            entity.getDataSourceId()
        );
        if (entity.getFields() != null && !entity.getFields().isBlank()) {
            dataset.put("fields", entity.getFields());
        }
        putPersistenceMetadata(entity, dataset);
        return dataset;
    }

    private void putPersistenceMetadata(AnalysisDataset entity, Map<String, Object> dataset) {
        dataset.put("persistEnabled", Boolean.TRUE.equals(entity.getPersistEnabled()));
        dataset.put("persistStatus", entity.getPersistStatus());
        dataset.put("persistTargetDataSourceId", entity.getPersistTargetDataSourceId());
        dataset.put("persistTargetSchema", entity.getPersistTargetSchema());
        dataset.put("persistTargetTable", entity.getPersistTargetTable());
        dataset.put("persistWriteMode", entity.getPersistWriteMode());
        dataset.put("persistDefinitionHash", entity.getPersistDefinitionHash());
    }

    private void copyPersistenceFields(AnalysisDataset existing, AnalysisDatasetDTO dto) {
        dto.setPersistEnabled(existing.getPersistEnabled());
        dto.setPersistTargetDataSourceId(existing.getPersistTargetDataSourceId());
        dto.setPersistTargetSchema(existing.getPersistTargetSchema());
        dto.setPersistTargetTable(existing.getPersistTargetTable());
        dto.setPersistWriteMode(existing.getPersistWriteMode());
        dto.setPersistCron(existing.getPersistCron());
        copyPersistenceRuntimeState(existing, dto);
    }

    private void copyPersistenceRuntimeState(AnalysisDataset existing, AnalysisDatasetDTO dto) {
        dto.setPersistStatus(existing.getPersistStatus());
        dto.setPersistLastRunTime(existing.getPersistLastRunTime());
        dto.setPersistLastSuccessTime(existing.getPersistLastSuccessTime());
        dto.setPersistLastError(existing.getPersistLastError());
        dto.setPersistDefinitionHash(existing.getPersistDefinitionHash());
        dto.setPersistEtlTaskId(existing.getPersistEtlTaskId());
        dto.setPersistJobId(existing.getPersistJobId());
        dto.setPersistRowCount(existing.getPersistRowCount());
    }

    private Map<String, Object> buildQueryDataset(String id, String type, String definitionJson, String dataSourceId) {
        Map<String, Object> definition = datasetResolver.parseDefinition(definitionJson);
        Map<String, Object> dataset = new LinkedHashMap<>();
        dataset.put("id", id);
        dataset.put("type", normalizeType(type));
        if (AnalysisDataset.TYPE_SQL.equals(normalizeType(type))) {
            dataset.put("sql", definition.get("sql"));
            String effectiveDataSourceId = dataSourceId;
            if (effectiveDataSourceId == null || effectiveDataSourceId.isBlank()) {
                effectiveDataSourceId = DatasetQueryService.asString(definition.get("dataSourceId"));
            }
            dataset.put("dataSourceId", effectiveDataSourceId);
        } else {
            Object metricQuery = definition.get("metricQuery");
            dataset.put("metricQuery", metricQuery instanceof Map<?, ?> ? metricQuery : definition);
        }
        return dataset;
    }

    @SuppressWarnings("unchecked")
    private void cacheFields(AnalysisDataset entity, Map<String, Object> result) {
        Object columns = result.get("columns");
        if (!(columns instanceof List<?> columnList)) {
            return;
        }
        List<Map<String, Object>> rows = result.get("rows") instanceof List<?> rowList
            ? (List<Map<String, Object>>) rowList
            : List.of();
        Map<String, Map<String, Object>> existingColumns = parseExistingFieldColumns(entity.getFields());
        Map<String, String> labels = new LinkedHashMap<>();
        addColumnLabels(labels, existingColumns);
        addColumnLabels(labels, result.get("columnLabels"));
        try {
            List<Map<String, Object>> fieldsColumns = new ArrayList<>();
            for (Object rawColumn : columnList) {
                if (rawColumn == null) {
                    continue;
                }
                String name = rawColumn instanceof Map<?, ?> map ? DatasetQueryService.asString(map.get("name")) : String.valueOf(rawColumn);
                if (name == null || name.isBlank()) {
                    continue;
                }
                Map<String, Object> existing = existingColumns.getOrDefault(name, Map.of());
                Map<String, Object> column = new LinkedHashMap<>();
                column.put("name", name);
                String existingType = DatasetQueryService.asString(existing.get("type"));
                column.put("type", existingType == null || existingType.isBlank() ? inferColumnType(rows, name) : existingType);
                copyIfPresent(column, existing, "description");
                copyIfPresent(column, existing, "label");
                if (Boolean.TRUE.equals(existing.get("primaryKey"))) {
                    column.put("primaryKey", true);
                }
                String description = DatasetQueryService.asString(column.get("description"));
                if (description == null || description.isBlank()) {
                    String inherited = labels.get(name);
                    description = inherited != null && !inherited.isBlank() ? inherited : name;
                    column.put("description", description);
                }
                labels.put(name, description);
                fieldsColumns.add(column);
            }
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("columns", fieldsColumns);
            fields.put("columnLabels", labels.isEmpty() ? null : labels);
            entity.setFields(objectMapper.writeValueAsString(fields));
            entity.setUpdateTime(ZonedDateTime.now());
            repository.save(entity);
        } catch (JsonProcessingException e) {
            LOG.warn("缓存数据集字段失败: {}", e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> parseExistingFieldColumns(String fieldsJson) {
        if (fieldsJson == null || fieldsJson.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> fields = objectMapper.readValue(fieldsJson, new TypeReference<Map<String, Object>>() {});
            Object rawColumns = fields == null ? null : fields.get("columns");
            if (!(rawColumns instanceof List<?> columns)) {
                return Map.of();
            }
            Map<String, Map<String, Object>> result = new LinkedHashMap<>();
            for (Object rawColumn : columns) {
                if (rawColumn instanceof Map<?, ?> map) {
                    String name = DatasetQueryService.asString(map.get("name"));
                    if (name != null && !name.isBlank()) {
                        result.put(name, new LinkedHashMap<>((Map<String, Object>) map));
                    }
                } else if (rawColumn != null) {
                    result.put(String.valueOf(rawColumn), Map.of());
                }
            }
            return result;
        } catch (JsonProcessingException | IllegalArgumentException e) {
            return Map.of();
        }
    }

    private void addColumnLabels(Map<String, String> target, Map<String, Map<String, Object>> columns) {
        for (Map.Entry<String, Map<String, Object>> entry : columns.entrySet()) {
            String description = DatasetQueryService.asString(entry.getValue().get("description"));
            String label = DatasetQueryService.asString(entry.getValue().get("label"));
            if (description != null && !description.isBlank()) {
                target.put(entry.getKey(), description);
            } else if (label != null && !label.isBlank()) {
                target.put(entry.getKey(), label);
            }
        }
    }

    private void addColumnLabels(Map<String, String> target, Object rawLabels) {
        if (!(rawLabels instanceof Map<?, ?> labels)) {
            return;
        }
        for (Map.Entry<?, ?> entry : labels.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                target.putIfAbsent(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
            }
        }
    }

    private void copyIfPresent(Map<String, Object> target, Map<String, Object> source, String key) {
        Object value = source.get(key);
        if (value != null && !String.valueOf(value).isBlank()) {
            target.put(key, value);
        }
    }

    /**
     * 预览结果不携带 JDBC 元数据时，用首个非空值推断列类型。
     * 数值类型字段会被设计器优先选作图表数值字段。
     */
    private String inferColumnType(List<Map<String, Object>> rows, String column) {
        for (Map<String, Object> row : rows) {
            Object value = row.get(column);
            if (value == null) {
                continue;
            }
            if (value instanceof Number) {
                return "number";
            }
            if (value instanceof Boolean) {
                return "boolean";
            }
            if (value instanceof String text) {
                return looksLikeDate(text) ? "date" : "string";
            }
            return "string";
        }
        return "unknown";
    }

    private boolean looksLikeDate(String value) {
        return value.matches("\\d{4}-\\d{2}-\\d{2}([ T].*)?") || value.matches("\\d{4}/\\d{2}/\\d{2}.*");
    }

    /**
     * 批量填充数据集对应的已发布数据服务信息。
     */
    private void fillPublishedInfo(List<AnalysisDatasetDTO> dtos) {
        if (dtos == null || dtos.isEmpty()) {
            return;
        }
        List<String> datasetIds = dtos
            .stream()
            .map(AnalysisDatasetDTO::getId)
            .filter(id -> id != null && !id.isBlank())
            .distinct()
            .collect(Collectors.toList());
        if (datasetIds.isEmpty()) {
            return;
        }
        Map<String, DataApi> apis = dataApiRepository
            .findByDatasetIdIn(datasetIds)
            .stream()
            .collect(Collectors.toMap(DataApi::getDatasetId, api -> api, (first, second) -> first));
        for (AnalysisDatasetDTO dto : dtos) {
            DataApi api = apis.get(dto.getId());
            if (api != null) {
                dto.setPublishedApiId(api.getId());
                dto.setPublishedApiCode(api.getCode());
                dto.setPublishedApiStatus(api.getStatus());
            }
        }
    }

    private long countReferences(String datasetId) {
        long count = 0;
        for (AnalysisDashboard dashboard : dashboardRepository.findAll()) {
            Map<String, Object> spec;
            try {
                spec = objectMapper.readValue(dashboard.getSpec(), new TypeReference<>() {});
            } catch (Exception e) {
                continue;
            }
            if (datasetResolver.collectRefIds(spec).contains(datasetId)) {
                count++;
            }
        }
        return count;
    }

    private String resolveCode(String requested, String excludeId) {
        String candidate = requested == null ? null : requested.trim();
        if (candidate == null || candidate.isBlank()) {
            candidate = "dataset_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        }
        if (!candidate.matches("[A-Za-z0-9_\\-]+")) {
            throw new IllegalArgumentException("数据集编码只能包含字母、数字、下划线和中划线");
        }
        Optional<AnalysisDataset> conflict = excludeId == null
            ? repository.findByCode(candidate)
            : repository.findByCodeAndIdNot(candidate, excludeId);
        if (conflict.isPresent()) {
            throw new IllegalArgumentException("数据集编码已存在：" + candidate);
        }
        return candidate;
    }

    private Specification<AnalysisDataset> buildSearchSpecification(String search) {
        return (root, query, cb) -> {
            if (search == null || search.trim().isEmpty()) {
                return cb.conjunction();
            }
            String keyword = "%" + search.trim().toLowerCase() + "%";
            List<jakarta.persistence.criteria.Predicate> predicates = new ArrayList<>();
            for (String field : new String[] { "name", "code", "description" }) {
                predicates.add(cb.like(cb.lower(root.get(field)), keyword));
            }
            return cb.or(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        };
    }
}
