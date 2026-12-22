package com.data.datafusion.service;

import static com.data.datafusion.job.TaskConstants.TASK_STATUS_OFFLINE;
import static com.data.datafusion.job.TaskConstants.TASK_STATUS_ONLINE;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.data.datafusion.domain.ETLEdge;
import com.data.datafusion.domain.ETLNode;
import com.data.datafusion.domain.ETLTask;
import com.data.datafusion.domain.ETLTaskDirectory;
import com.data.datafusion.domain.Job;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.ETLEdgeRepository;
import com.data.datafusion.repository.ETLNodeRepository;
import com.data.datafusion.repository.ETLTaskDirectoryRepository;
import com.data.datafusion.repository.ETLTaskRepository;
import com.data.datafusion.security.SecurityUtils;
import com.data.datafusion.service.dto.*;
import com.data.datafusion.service.etl.ETLNodeTranslationContext;
import com.data.datafusion.service.etl.ETLNodeTranslator;
import com.data.datafusion.service.etl.ETLNodeTranslatorRegistry;
import com.data.datafusion.service.mapper.ETLEdgeMapper;
import com.data.datafusion.service.mapper.ETLNodeMapper;
import com.data.datafusion.service.mapper.ETLTaskMapper;
import com.data.job.ComponentFactory;
import com.data.job.ComponentFieldDescriptor;
import com.data.job.ETLFlowTask;
import com.data.job.ExceptionUtils;
import com.data.job.TaskInstance;
import com.data.job.TaskLogger;
import com.data.metadata.util.DBUtils;
import jakarta.persistence.criteria.Predicate;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Service Implementation for managing {@link com.data.datafusion.domain.ETLTask}.
 */
@Service
@Transactional
public class ETLTaskService {

    private static final Logger LOG = LoggerFactory.getLogger(ETLTaskService.class);

    // 调试运行的整体超时时间（秒）
    private static final long DEBUG_TIMEOUT_SECONDS = 60;

    private final ETLTaskRepository eTLTaskRepository;

    private final ETLTaskDirectoryRepository eTLTaskDirectoryRepository;

    private final ETLNodeRepository eTLNodeRepository;

    private final ETLEdgeRepository etlEdgeRepository;

    private final ETLTaskMapper eTLTaskMapper;

    private final ETLNodeMapper eTLNodeMapper;

    private final ETLEdgeMapper etlEdgeMapper;

    private final JobService jobService;

    private final DataSourceService dataSourceService;

    private final ETLNodeTranslatorRegistry etlNodeTranslatorRegistry;

    public ETLTaskService(
        ETLTaskRepository eTLTaskRepository,
        ETLTaskDirectoryRepository eTLTaskDirectoryRepository,
        ETLNodeRepository eTLNodeRepository,
        ETLEdgeRepository etlEdgeRepository,
        ETLTaskMapper eTLTaskMapper,
        ETLNodeMapper eTLNodeMapper,
        ETLEdgeMapper etlEdgeMapper,
        JobService jobService,
        DataSourceService dataSourceService,
        ETLNodeTranslatorRegistry etlNodeTranslatorRegistry
    ) {
        this.eTLTaskRepository = eTLTaskRepository;
        this.eTLTaskDirectoryRepository = eTLTaskDirectoryRepository;
        this.eTLNodeRepository = eTLNodeRepository;
        this.etlEdgeRepository = etlEdgeRepository;
        this.eTLTaskMapper = eTLTaskMapper;
        this.eTLNodeMapper = eTLNodeMapper;
        this.etlEdgeMapper = etlEdgeMapper;
        this.jobService = jobService;
        this.dataSourceService = dataSourceService;
        this.etlNodeTranslatorRegistry = etlNodeTranslatorRegistry;
    }

    /**
     * Save a eTLTask.
     *
     * @param eTLTaskDTO the entity to save.
     * @return the persisted entity.
     */
    public ETLTaskDTO save(ETLTaskDTO eTLTaskDTO) {
        LOG.debug("Request to save ETLTask : {}", eTLTaskDTO);
        fillTimestampsIfAbsent(eTLTaskDTO);
        normalizeScheduling(eTLTaskDTO);
        normalizeTaskDirectory(eTLTaskDTO);
        ETLTask eTLTask = eTLTaskMapper.toEntity(eTLTaskDTO);
        normalizeScheduling(eTLTask);
        Job job = saveETLJob(eTLTaskDTO);
        eTLTask.setJobId(job.getId());
        eTLTask = eTLTaskRepository.save(eTLTask);
        eTLTaskDTO.setId(eTLTask.getId());
        updateNodesAndEdges(eTLTaskDTO);
        return eTLTaskMapper.toDto(eTLTask);
    }

    /**
     * 仅保存任务定义（含节点与连线），不生成调度 Job。
     *
     * <p>用于导入等「引用的数据源 / 模型可能尚未匹配」的场景：此时无法生成可执行的 Job，
     * 先落库为离线任务，待用户修复引用后再经保存 / 上线流程生成 Job。
     *
     * @param eTLTaskDTO the entity to save.
     * @return the persisted entity.
     */
    public ETLTaskDTO saveWithoutJob(ETLTaskDTO eTLTaskDTO) {
        LOG.debug("Request to save ETLTask without job : {}", eTLTaskDTO);
        fillTimestampsIfAbsent(eTLTaskDTO);
        normalizeScheduling(eTLTaskDTO);
        normalizeTaskDirectory(eTLTaskDTO);
        ETLTask eTLTask = eTLTaskMapper.toEntity(eTLTaskDTO);
        normalizeScheduling(eTLTask);
        eTLTask.setJobId(eTLTaskDTO.getJobId());
        eTLTask = eTLTaskRepository.save(eTLTask);
        eTLTaskDTO.setId(eTLTask.getId());
        updateNodesAndEdges(eTLTaskDTO);
        return eTLTaskMapper.toDto(eTLTask);
    }

    /**
     * 创建任务时补齐时间字段，避免不同入口（界面、导入、MCP、应用包）遗漏创建时间。
     */
    private static void fillTimestampsIfAbsent(ETLTaskDTO eTLTaskDTO) {
        ZonedDateTime now = ZonedDateTime.now();
        if (eTLTaskDTO.getCreateTime() == null) {
            eTLTaskDTO.setCreateTime(now);
        }
        if (eTLTaskDTO.getUpdateTime() == null) {
            eTLTaskDTO.setUpdateTime(now);
        }
    }

    /**
     * Update a eTLTask.
     *
     * @param eTLTaskDTO the entity to save.
     * @return the persisted entity.
     */
    public ETLTaskDTO update(ETLTaskDTO eTLTaskDTO) {
        LOG.debug("Request to update ETLTask : {}", eTLTaskDTO);
        preserveSchedulingFromExisting(eTLTaskDTO);
        normalizeScheduling(eTLTaskDTO);
        normalizeTaskDirectory(eTLTaskDTO);
        ETLTask eTLTask = eTLTaskMapper.toEntity(eTLTaskDTO);
        normalizeScheduling(eTLTask);
        updateNodesAndEdges(eTLTaskDTO);
        Job job = saveETLJob(eTLTaskDTO);
        eTLTask.setJobId(job.getId());
        eTLTask = eTLTaskRepository.save(eTLTask);
        return eTLTaskMapper.toDto(eTLTask);
    }

    public void updateNodesAndEdges(ETLTaskDTO eTLTaskDTO) {
        List<ETLNode> etlNodeList = eTLNodeMapper.toEntity(eTLTaskDTO.getNodes());
        List<ETLEdge> etlEdgeList = etlEdgeMapper.toEntity(eTLTaskDTO.getEdges());
        eTLNodeRepository.deleteAllByTaskId(String.valueOf(eTLTaskDTO.getId()));
        etlEdgeRepository.deleteAllByTaskId(String.valueOf(eTLTaskDTO.getId()));
        for (ETLNode etlNode : etlNodeList) {
            etlNode.setId(null);
            etlNode.setTaskId(String.valueOf(eTLTaskDTO.getId()));
        }
        for (ETLEdge etlEdge : etlEdgeList) {
            etlEdge.setId(null);
            etlEdge.setTaskId(String.valueOf(eTLTaskDTO.getId()));
        }
        eTLNodeRepository.saveAll(etlNodeList);
        etlEdgeRepository.saveAll(etlEdgeList);
    }

    public Job saveETLJob(ETLTaskDTO eTLTaskDTO) {
        Job job = new Job();
        job.setId(eTLTaskDTO.getJobId());
        job.setJobName(eTLTaskDTO.getTaskName());
        job.setType(TaskConstants.TASK_TYPE_ETL);
        job.setCron(eTLTaskDTO.getCron());
        job.setRetryCount(eTLTaskDTO.getRetryCount() == null ? 0 : eTLTaskDTO.getRetryCount());
        job.setTimeoutSeconds(eTLTaskDTO.getTimeoutSeconds() == null ? 0 : eTLTaskDTO.getTimeoutSeconds());
        job.setPriority(
            TaskConstants.isValidPriority(eTLTaskDTO.getPriority()) ? eTLTaskDTO.getPriority() : TaskConstants.DEFAULT_PRIORITY
        );
        job.setStatus(eTLTaskDTO.getStatus());
        job.setJobContext(generateETLJobJson(eTLTaskDTO));
        job.setCreateTime(eTLTaskDTO.getCreateTime());
        job.setUpdateTime(ZonedDateTime.now());
        // 设置租户ID，防止更新时merge操作覆盖tenant_id为空
        String tenantId = eTLTaskDTO.getTenantId();
        job.setTenantId(
            tenantId != null && !tenantId.isBlank() ? tenantId : SecurityUtils.getCurrentTenantIdString().orElse(null)
        );
        job = jobService.save(job);
        return job;
    }

    public String generateETLJobJson(ETLTaskDTO etlTaskDTO) {
        // 获取源和目标数据源
        List<ETLNode> etlNodeList = eTLNodeMapper.toEntity(etlTaskDTO.getNodes());
        List<ETLEdge> etlEdgeList = etlEdgeMapper.toEntity(etlTaskDTO.getEdges());
        if (etlNodeList == null) {
            return null;
        }

        Map<String, Object> etlJobJson = new LinkedHashMap<>();
        List<Map<String, Object>> units = new ArrayList<>();
        List<Map<String, Object>> connections = new ArrayList<>();
        for (ETLNode etlNode : etlNodeList) {
            Map<String, Object> unit = new LinkedHashMap<>();
            unit.put(".id", etlNode.getCode());
            unit.put(".name", etlNode.getType());
            JSONObject config = JSONUtil.parseObj(etlNode.getConfig());
            // 并发数：设计器配置在 config.parallelism，传递给引擎作为 unit 级并发属性
            Object parallelism = config.get("parallelism");
            if (parallelism != null && !parallelism.toString().isBlank()) {
                unit.put("parallelism", parallelism.toString());
            }
            ETLNodeTranslator translator = etlNodeTranslatorRegistry.get(etlNode.getType());
            if (translator != null) {
                // 设计器组件 -> 引擎组件：由注册的翻译器展开为后端可执行的任务定义
                translator.translate(new ETLNodeTranslationContext(etlNode, config, unit));
                units.add(unit);
                continue;
            }
            for (String key : config.keySet()) {
                unit.put(key, config.get(key));
            }
            resolveDatasourceFields(unit, config, etlNode.getType());
            units.add(unit);
        }
        for (ETLEdge etlEdge : etlEdgeList) {
            Map<String, Object> connection = new LinkedHashMap<>();
            connection.put("sourceId", etlEdge.getSource());
            connection.put("targetId", etlEdge.getTarget());
            connection.put("sourcePort", 0);
            // 连线标签透传给引擎，供路由类组件（如 RouteOnAttribute）按标签分流
            if (etlEdge.getName() != null && !etlEdge.getName().trim().isEmpty()) {
                connection.put("label", etlEdge.getName().trim());
            }
            // 连线队列容量透传给引擎；未配置时由引擎按默认值 10 处理
            Integer queueCapacity = parseQueueCapacity(etlEdge.getConfig());
            if (queueCapacity != null) {
                connection.put("queueCapacity", queueCapacity);
            }
            connections.add(connection);
        }
        // 生成最终的 JSON 结构
        etlJobJson.put("units", units);
        etlJobJson.put("connections", connections);
        etlJobJson.put("version", "1.0.0");

        return JSONUtil.toJsonStr(etlJobJson);
    }

    /**
     * 根据组件字段元数据解析所有 {@code DATASOURCE} 类型字段。
     * <p>
     * 设计器保存的是数据源 ID，引擎需要的是完整连接信息。这里对组件中声明的
     * {@link com.data.job.ComponentFieldType#DATASOURCE} 字段统一执行展开，并把数据源
     * 关联的 Schema 字段写入 {@code dbschema}。旧组件或插件元数据尚未加载时，继续兼容
     * 约定的 {@code sourceId} 字段。
     *
     * @param unit          引擎节点定义
     * @param config        设计器节点配置
     * @param componentType 组件编码
     */
    private void resolveDatasourceFields(Map<String, Object> unit, JSONObject config, String componentType) {
        Map<String, String> datasourceFields = new LinkedHashMap<>();
        for (ComponentFieldDescriptor field : ComponentFactory.getFields(componentType)) {
            if ("DATASOURCE".equalsIgnoreCase(field.getType())) {
                String schemaField = field.getSchemaField();
                datasourceFields.put(field.getKey(), schemaField == null || schemaField.isBlank() ? "schema" : schemaField);
            }
        }
        // 兼容没有字段元数据的旧组件，以及插件尚未加载时保存的任务
        datasourceFields.putIfAbsent("sourceId", "schema");

        for (Map.Entry<String, String> entry : datasourceFields.entrySet()) {
            String key = entry.getKey();
            Object rawValue = config.get(key);
            if (rawValue == null) {
                continue;
            }
            if (rawValue instanceof Map<?, ?>) {
                unit.put(key, rawValue);
                continue;
            }
            String dataSourceId = rawValue.toString().trim();
            if (dataSourceId.isEmpty()) {
                if ("sourceId".equals(key)) {
                    throw new IllegalArgumentException("数据源不存在: " + dataSourceId);
                }
                continue;
            }
            DataSourceDTO source = dataSourceService
                .findOne(dataSourceId)
                .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + dataSourceId));
            unit.put(key, toDatasourceMap(source, config, entry.getValue()));
        }
    }

    private Map<String, Object> toDatasourceMap(DataSourceDTO source, JSONObject config, String schemaField) {
        Map<String, Object> datasource = new LinkedHashMap<>();
        datasource.put("type", source.getType());
        datasource.put("version", source.getVersion());
        datasource.put("url", source.getUrl());
        datasource.put("driver", DBUtils.getDriverClassName(source.getUrl()));
        datasource.put("username", source.getUsername());
        datasource.put("password", source.getPassword());
        datasource.put("hostname", source.getHostname());
        datasource.put("port", source.getPort());
        datasource.put("extraParams", source.getExtraParams());
        Object schema = config.get(schemaField);
        datasource.put("dbschema", schema == null ? "" : schema.toString());
        return datasource;
    }

    /**
     * 解析连线配置中的队列容量。
     *
     * <p>连线 config 为 JSON 字符串，格式如 {@code {"queueCapacity": 20}}。缺失或非法时返回 {@code null}，
     * 由引擎使用默认容量。
     *
     * @param edgeConfig 连线配置 JSON
     * @return 合法的队列容量，未配置时返回 null
     */
    private Integer parseQueueCapacity(String edgeConfig) {
        if (edgeConfig == null || edgeConfig.isBlank()) {
            return null;
        }
        try {
            Integer queueCapacity = JSONUtil.parseObj(edgeConfig).getInt("queueCapacity", null);
            return queueCapacity != null && queueCapacity > 0 ? queueCapacity : null;
        } catch (Exception e) {
            LOG.warn("解析连线配置失败，忽略队列容量设置: {}", edgeConfig, e);
            return null;
        }
    }

    /**
     * Partially update a eTLTask.
     *
     * @param eTLTaskDTO the entity to update partially.
     * @return the persisted entity.
     */
    public Optional<ETLTaskDTO> partialUpdate(ETLTaskDTO eTLTaskDTO) {
        LOG.debug("Request to partially update ETLTask : {}", eTLTaskDTO);

        return eTLTaskRepository
            .findById(eTLTaskDTO.getId())
            .map(existingETLTask -> {
                // directoryId 允许显式传空字符串表示移动到未分类；null 表示本次不修改
                if (eTLTaskDTO.getDirectoryId() != null) {
                    if (StringUtils.hasText(eTLTaskDTO.getDirectoryId())) {
                        String directoryId = eTLTaskDTO.getDirectoryId().trim();
                        validateTaskDirectory(directoryId, existingETLTask.getType());
                        existingETLTask.setDirectoryId(directoryId);
                    } else {
                        existingETLTask.setDirectoryId(null);
                    }
                }
                eTLTaskMapper.partialUpdate(existingETLTask, eTLTaskDTO);

                return existingETLTask;
            })
            .map(eTLTaskRepository::save)
            .map(eTLTaskMapper::toDto);
    }

    /**
     * Get all the eTLTasks.
     *
     * @param pageable the pagination information.
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<ETLTaskDTO> findAll(Pageable pageable) {
        LOG.debug("Request to get all ETLTasks");
        return eTLTaskRepository.findAll(pageable).map(eTLTaskMapper::toDto);
    }

    /**
     * Get all the eTLTasks with an optional keyword search.
     *
     * @param pageable the pagination information.
     * @param search   the optional keyword used to filter by task name or description.
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<ETLTaskDTO> findAll(Pageable pageable, String search) {
        return findAll(pageable, search, null);
    }

    /**
     * Get all the eTLTasks with an optional keyword search and task type filter.
     *
     * @param pageable the pagination information.
     * @param search   the optional keyword used to filter by task name or description.
     * @param type     the optional task type: {@code STREAM} for real-time tasks, {@code BATCH} for batch tasks.
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<ETLTaskDTO> findAll(Pageable pageable, String search, String type) {
        return findAll(pageable, search, type, null, false);
    }

    /**
     * Get all the eTLTasks with optional keyword, task type and directory filters.
     *
     * @param pageable      the pagination information.
     * @param search        the optional keyword used to filter by task name or description.
     * @param type          the optional task type: {@code STREAM} for real-time tasks, {@code BATCH} for batch tasks.
     * @param directoryId   the optional directory ID; includes all descendant directories.
     * @param uncategorized when true and no directory is specified, only tasks without a directory are returned.
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<ETLTaskDTO> findAll(Pageable pageable, String search, String type, String directoryId, boolean uncategorized) {
        LOG.debug(
            "Request to get all ETLTasks with search: {}, type: {}, directoryId: {}, uncategorized: {}",
            search,
            type,
            directoryId,
            uncategorized
        );
        Specification<ETLTask> specification = buildSearchSpecification(search);
        if (StringUtils.hasText(type)) {
            String normalizedType = type.trim().toUpperCase(Locale.ROOT);
            if (TaskConstants.ETL_TASK_KIND_STREAM.equals(normalizedType)) {
                specification = specification.and((root, query, criteriaBuilder) ->
                    criteriaBuilder.equal(criteriaBuilder.upper(root.get("type")), normalizedType)
                );
            } else if (TaskConstants.ETL_TASK_KIND_BATCH.equals(normalizedType)) {
                // 历史任务的 type 为空，默认归入批量任务。
                specification = specification.and((root, query, criteriaBuilder) ->
                    criteriaBuilder.or(
                        criteriaBuilder.isNull(root.get("type")),
                        criteriaBuilder.notEqual(criteriaBuilder.upper(root.get("type")), TaskConstants.ETL_TASK_KIND_STREAM)
                    )
                );
                // 数据集持久化生成的是内部任务，只在数据集持久化配置中刷新状态/手动执行，不在批量任务列表展示。
                List<String> datasetJobIds = jobService.findIdsByType(TaskConstants.TASK_TYPE_DATASET);
                if (!datasetJobIds.isEmpty()) {
                    specification = specification.and((root, query, criteriaBuilder) ->
                        criteriaBuilder.or(
                            criteriaBuilder.isNull(root.get("jobId")),
                            criteriaBuilder.not(root.get("jobId").in(datasetJobIds))
                        )
                    );
                }
            }
        }
        if (StringUtils.hasText(directoryId)) {
            Set<String> directoryIds = collectDirectorySubtreeIds(directoryId);
            specification = specification.and((root, query, criteriaBuilder) ->
                directoryIds.isEmpty()
                    ? criteriaBuilder.disjunction()
                    : root.get("directoryId").in(directoryIds)
            );
        } else if (uncategorized) {
            specification = specification.and((root, query, criteriaBuilder) -> criteriaBuilder.isNull(root.get("directoryId")));
        }
        return eTLTaskRepository.findAll(specification, pageable).map(eTLTaskMapper::toDto);
    }

    /**
     * 收集目录及其子孙目录 ID。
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
            eTLTaskDirectoryRepository.findByParentIdOrderBySortOrderAsc(current).forEach(child -> queue.add(child.getId()));
        }
        return ids;
    }

    /**
     * 移动任务到指定目录；{@code directoryId} 为空表示移动到未分类。
     */
    public ETLTaskDTO moveToDirectory(String id, String directoryId) {
        ETLTask task = eTLTaskRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("ETL 任务不存在: " + id));
        validateTaskDirectory(directoryId, task.getType());
        task.setDirectoryId(StringUtils.hasText(directoryId) ? directoryId : null);
        task.setUpdateTime(ZonedDateTime.now());
        return eTLTaskMapper.toDto(eTLTaskRepository.save(task));
    }

    private void normalizeTaskDirectory(ETLTaskDTO dto) {
        dto.setDirectoryId(StringUtils.hasText(dto.getDirectoryId()) ? dto.getDirectoryId().trim() : null);
        validateTaskDirectory(dto.getDirectoryId(), dto.getType());
    }

    private void validateTaskDirectory(String directoryId, String taskType) {
        if (!StringUtils.hasText(directoryId)) {
            return;
        }
        ETLTaskDirectory directory = eTLTaskDirectoryRepository
            .findById(directoryId)
            .orElseThrow(() -> new IllegalArgumentException("目录不存在: " + directoryId));
        String expectedType = TaskConstants.ETL_TASK_KIND_STREAM.equalsIgnoreCase(taskType)
            ? TaskConstants.ETL_TASK_KIND_STREAM
            : TaskConstants.ETL_TASK_KIND_BATCH;
        if (!expectedType.equals(directory.getTaskType())) {
            throw new IllegalArgumentException("目录与任务类型不匹配: " + directoryId);
        }
    }

    private Specification<ETLTask> buildSearchSpecification(String search) {
        if (search == null || search.trim().isEmpty()) {
            return Specification.where(null);
        }
        String keyword = search.trim().toLowerCase();
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            for (String field : new String[] { "taskName", "taskDesc" }) {
                predicates.add(criteriaBuilder.like(criteriaBuilder.lower(root.get(field)), "%" + keyword + "%"));
            }
            return criteriaBuilder.or(predicates.toArray(new Predicate[0]));
        };
    }

    /**
     * Get one eTLTask by id.
     *
     * @param id the id of the entity.
     * @return the entity.
     */
    @Transactional(readOnly = true)
    public Optional<ETLTaskDTO> findOne(String id) {
        LOG.debug("Request to get ETLTask : {}", id);
        Optional<ETLTaskDTO> etlTaskDto = eTLTaskRepository.findById(id).map(eTLTaskMapper::toDto);
        if (etlTaskDto.isEmpty()) {
            return Optional.empty();
        }
        etlTaskDto
            .get()
            .setNodes(eTLNodeRepository.findAllByTaskId(String.valueOf(id)).map(eTLNodeMapper::toDto).orElse(Collections.emptyList()));
        etlTaskDto
            .get()
            .setEdges(etlEdgeRepository.findAllByTaskId(String.valueOf(id)).map(etlEdgeMapper::toDto).orElse(Collections.emptyList()));
        return etlTaskDto;
    }

    /**
     * Delete the eTLTask by id.
     *
     * @param id the id of the entity.
     */
    public void delete(String id) {
        LOG.debug("Request to delete ETLTask : {}", id);
        eTLTaskRepository
            .findById(id)
            .ifPresent(eTLTask -> {
                if (eTLTask.getJobId() != null) {
                    jobService.delete(eTLTask.getJobId());
                }
                eTLNodeRepository.deleteAllByTaskId(String.valueOf(id));
                etlEdgeRepository.deleteAllByTaskId(String.valueOf(id));
            });
        eTLTaskRepository.deleteById(id);
    }

    /**
     * 将ETLTask设置为在线状态，重新生成job并加入调度
     *
     * @param id ETLTask的ID
     * @return 更新后的ETLTaskDTO
     */
    public ETLTaskDTO online(String id) {
        return online(id, null, null, null, null);
    }

    public ETLTaskDTO online(String id, String cron) {
        return online(id, cron, null, null, null);
    }

    public ETLTaskDTO online(String id, String cron, Integer retryCount, Integer timeoutSeconds) {
        return online(id, cron, retryCount, timeoutSeconds, null);
    }

    /**
     * 将ETLTask设置为在线状态，并按指定（或任务已有的）调度配置加入调度。
     *
     * <p>上线时允许同时更新任务的 Cron、重试次数、超时时间和优先级：任务与对应 Job 会一并保存，
     * 避免只改了任务定义、Job 仍使用旧配置的情况。
     *
     * @param id             ETLTask的ID
     * @param cron           新的 Cron 表达式，为空时沿用任务已有配置
     * @param retryCount     新的重试次数，为 null 时沿用任务已有配置
     * @param timeoutSeconds 新的超时时间（秒），为 null 时沿用任务已有配置
     * @param priority       新的优先级，为 null 时沿用任务已有配置
     * @return 更新后的ETLTaskDTO
     */
    public ETLTaskDTO online(String id, String cron, Integer retryCount, Integer timeoutSeconds, Integer priority) {
        return online(id, cron, retryCount, timeoutSeconds, priority, null);
    }

    /**
     * 将 ETLTask 设置为在线状态，并按指定（或任务已有的）调度配置加入调度，同时替换上游依赖。
     *
     * @param id             ETLTask的ID
     * @param cron           新的 Cron 表达式，为空时沿用任务已有配置
     * @param retryCount     新的重试次数，为 null 时沿用任务已有配置
     * @param timeoutSeconds 新的超时时间（秒），为 null 时沿用任务已有配置
     * @param priority       新的优先级，为 null 时沿用任务已有配置
     * @param dependencies   新的上游依赖；为 null 时保持已有依赖不变
     * @return 更新后的ETLTaskDTO
     */
    public ETLTaskDTO online(
        String id,
        String cron,
        Integer retryCount,
        Integer timeoutSeconds,
        Integer priority,
        List<JobDependDTO> dependencies
    ) {
        LOG.debug(
            "Request to online ETLTask : {}, cron : {}, retryCount : {}, timeoutSeconds : {}, priority : {}, depends : {}",
            id,
            cron,
            retryCount,
            timeoutSeconds,
            priority,
            dependencies
        );
        return eTLTaskRepository
            .findById(id)
            .map(etlTask -> {
                String effectiveCron = StringUtils.hasText(cron) ? cron.trim() : etlTask.getCron();
                if (StringUtils.hasText(cron)) {
                    etlTask.setCron(effectiveCron);
                }

                int effectiveRetryCount = retryCount != null ? retryCount : (etlTask.getRetryCount() == null ? 0 : etlTask.getRetryCount());
                int effectiveTimeoutSeconds = timeoutSeconds != null
                    ? timeoutSeconds
                    : (etlTask.getTimeoutSeconds() == null ? 0 : etlTask.getTimeoutSeconds());
                int effectivePriority = TaskConstants.isValidPriority(priority)
                    ? priority
                    : (TaskConstants.isValidPriority(etlTask.getPriority())
                            ? etlTask.getPriority()
                            : TaskConstants.DEFAULT_PRIORITY);
                etlTask.setRetryCount(effectiveRetryCount);
                etlTask.setTimeoutSeconds(effectiveTimeoutSeconds);
                etlTask.setPriority(effectivePriority);

                // 更新状态与更新时间
                etlTask.setStatus(TASK_STATUS_ONLINE);
                etlTask.setUpdateTime(ZonedDateTime.now());

                // 重新生成job并加入调度
                String jobId = etlTask.getJobId();
                Job job = jobService
                    .findOneJob(jobId)
                    .orElseThrow(() -> new RuntimeException("Job not found with id: " + jobId));
                if (StringUtils.hasText(effectiveCron)) {
                    job.setCron(effectiveCron);
                }
                job.setRetryCount(effectiveRetryCount);
                job.setTimeoutSeconds(effectiveTimeoutSeconds);
                job.setPriority(effectivePriority);
                job.setStatus(TASK_STATUS_ONLINE);
                job.setUpdateTime(ZonedDateTime.now());
                jobService.save(job);
                if (dependencies == null) {
                    jobService.online(job, false);
                } else {
                    jobService.online(job, false, dependencies);
                }

                // 保存更新后的ETLTask
                ETLTask saved = eTLTaskRepository.save(etlTask);
                return eTLTaskMapper.toDto(saved);
            })
            .orElseThrow(() -> new RuntimeException("ETLTask not found with id: " + id));
    }

    /**
     * 将ETLTask设置为离线状态，取消任务调度
     *
     * @param id ETLTask的ID
     * @return 更新后的ETLTaskDTO
     */
    public ETLTaskDTO offline(String id) {
        LOG.debug("Request to offline ETLTask : {}", id);
        return eTLTaskRepository
            .findById(id)
            .map(etlTask -> {
                // 更新状态与更新时间
                etlTask.setStatus(TASK_STATUS_OFFLINE);
                etlTask.setUpdateTime(ZonedDateTime.now());

                // 取消任务调度
                if (etlTask.getJobId() != null) {
                    Job job = jobService.findOneJob(etlTask.getJobId()).get();
                    job.setUpdateTime(ZonedDateTime.now());
                    jobService.offline(job);
                }

                // 保存更新后的ETLTask
                etlTask = eTLTaskRepository.save(etlTask);
                return eTLTaskMapper.toDto(etlTask);
            })
            .orElseThrow(() -> new RuntimeException("ETLTask not found with id: " + id));
    }

    /**
     * 立即执行ETL任务一次。
     * 如果任务尚未生成对应的 Job 定义（jobId 为空，或 Job 的 jobContext 为空），
     * 则先基于任务设计图（nodes/edges）生成 Job 定义并保存，再执行。
     *
     * @param id ETLTask的ID
     * @return 本次创建的实例，供前端直接打开该实例的日志
     */
    public JobInstance executeOnce(String id) {
        LOG.debug("Request to executeOnce ETLTask : {}", id);
        ETLTask etlTask = eTLTaskRepository.findById(id).orElseThrow(() -> new RuntimeException("ETLTask not found with id: " + id));

        Job job;
        if (etlTask.getJobId() == null) {
            LOG.info("ETLTask {} has no jobId, generating job definition before execution", id);
            ETLTaskDTO taskDto = buildTaskDTO(etlTask);
            job = saveETLJob(taskDto);
            etlTask.setJobId(job.getId());
            eTLTaskRepository.save(etlTask);
        } else {
            Optional<Job> jobOpt = jobService.findOneJob(etlTask.getJobId());
            if (jobOpt.isEmpty()) {
                LOG.info("ETLTask {} job {} not found, regenerating job definition before execution", id, etlTask.getJobId());
                ETLTaskDTO taskDto = buildTaskDTO(etlTask);
                job = saveETLJob(taskDto);
                etlTask.setJobId(job.getId());
                eTLTaskRepository.save(etlTask);
            } else {
                job = jobOpt.get();
                if (job.getJobContext() == null || job.getJobContext().trim().isEmpty()) {
                    LOG.info("ETLTask {} job {} has empty jobContext, regenerating before execution", id, job.getId());
                    ETLTaskDTO taskDto = buildTaskDTO(etlTask);
                    taskDto.setJobId(job.getId());
                    taskDto.setUpdateTime(ZonedDateTime.now());
                    job = saveETLJob(taskDto);
                }
            }
        }

        return jobService.executeOnce(job);
    }

    private ETLTaskDTO buildTaskDTO(ETLTask etlTask) {
        ETLTaskDTO dto = eTLTaskMapper.toDto(etlTask);
        List<ETLNodeDTO> nodes = eTLNodeRepository.findAllByTaskId(String.valueOf(etlTask.getId())).map(eTLNodeMapper::toDto).orElse(Collections.emptyList());
        List<ETLEdgeDTO> edges = etlEdgeRepository.findAllByTaskId(String.valueOf(etlTask.getId())).map(etlEdgeMapper::toDto).orElse(Collections.emptyList());
        dto.setNodes(nodes);
        dto.setEdges(edges);
        return dto;
    }

    /**
     * 调试运行 ETL 任务。
     * <p>
     * 调试运行时：
     * <ul>
     *     <li>源组件最多读取 rowLimit 条数据；</li>
     *     <li>所有数据输出（sink）组件只读取数据、不写入目标库；</li>
     *     <li>不加载、也不保存增量同步状态；</li>
     *     <li>当指定 targetNodeId 时，只运行该节点及其上游依赖。</li>
     * </ul>
     * 返回各组件输出的采样数据，供设计器展示上游数据以便配置下游组件。
     *
     * @param request 调试请求（任务图、采样行数、目标节点）
     * @return 各节点采样结果
     */
    public ETLDebugResultDTO debug(ETLDebugDTO request) {
        ETLDebugResultDTO result = new ETLDebugResultDTO();
        long startTime = System.currentTimeMillis();
        TaskLogger taskLogger = null;
        try {
            if (request == null || request.getTask() == null) {
                throw new IllegalArgumentException("调试请求不能为空");
            }
            String jobJson = generateETLJobJson(request.getTask());
            if (jobJson == null) {
                throw new IllegalArgumentException("任务未配置任何节点，无法调试运行");
            }

            int rowLimit = request.getRowLimit() == null || request.getRowLimit() <= 0 ? 100 : request.getRowLimit();
            String instanceCode = "debug_" + System.currentTimeMillis();

            TaskInstance taskInstance = new TaskInstance();
            taskInstance.setJobCode("debug");
            taskInstance.setInstanceCode(instanceCode);
            taskInstance.setJobContext(jobJson);
            taskInstance.setType(TaskConstants.TASK_TYPE_ETL);

            taskLogger = new TaskLogger("debug", instanceCode);
            ETLFlowTask flowTask = new ETLFlowTask(taskInstance, taskLogger);
            flowTask.getContext().setDebugMode(true);
            flowTask.getContext().setDebugRowLimit(rowLimit);
            flowTask.getContext().setDebugTargetNodeId(
                request.getTargetNodeId() == null || request.getTargetNodeId().trim().isEmpty() ? null : request.getTargetNodeId()
            );

            // 调试运行整体超时保护，避免异常源组件导致请求线程长期阻塞
            ExecutorService debugExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "etl-debug-" + instanceCode);
                thread.setDaemon(true);
                return thread;
            });
            try {
                Future<?> future = debugExecutor.submit(() -> {
                    try {
                        flowTask.runJob(jobJson);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                future.get(DEBUG_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                result.setNodes(flowTask.getContext().getDebugResults());
            } catch (TimeoutException e) {
                flowTask.cancel();
                result.setError("调试运行超时（" + DEBUG_TIMEOUT_SECONDS + " 秒），已中止");
            } catch (ExecutionException e) {
                throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
            } finally {
                debugExecutor.shutdownNow();
            }
        } catch (Exception e) {
            LOG.error("ETL 调试运行失败", e);
            String message = e.getMessage();
            if (message == null || message.trim().isEmpty()) {
                message = ExceptionUtils.describe(e);
            }
            result.setError(message);
        } finally {
            if (taskLogger != null) {
                try {
                    taskLogger.closeLogFile();
                } catch (Exception ignore) {
                    // ignore close failure
                }
            }
            result.setElapsedMs(System.currentTimeMillis() - startTime);
        }
        return result;
    }

    /**
     * 更新 ETL 任务时，编辑页不再提交调度设置。对于未提交的字段沿用数据库中的
     * 现有配置，避免仅修改任务内容时把已配置的 Cron、重试次数或超时时间清空。
     */
    private void preserveSchedulingFromExisting(ETLTaskDTO dto) {
        if (dto.getId() == null) {
            return;
        }
        eTLTaskRepository
            .findById(dto.getId())
            .ifPresent(existing -> {
                if (dto.getRetryCount() == null) {
                    dto.setRetryCount(existing.getRetryCount());
                }
                if (dto.getTimeoutSeconds() == null) {
                    dto.setTimeoutSeconds(existing.getTimeoutSeconds());
                }
                if (dto.getPriority() == null) {
                    dto.setPriority(existing.getPriority());
                }
                if (!StringUtils.hasText(dto.getCron())) {
                    dto.setCron(existing.getCron());
                }
            });
    }

    private void normalizeScheduling(ETLTaskDTO dto) {
        if (dto.getRetryCount() == null) {
            dto.setRetryCount(0);
        }
        if (dto.getTimeoutSeconds() == null) {
            dto.setTimeoutSeconds(0);
        }
        if (!TaskConstants.isValidPriority(dto.getPriority())) {
            dto.setPriority(TaskConstants.DEFAULT_PRIORITY);
        }
    }

    private void normalizeScheduling(ETLTask etlTask) {
        if (etlTask.getRetryCount() == null) {
            etlTask.setRetryCount(0);
        }
        if (etlTask.getTimeoutSeconds() == null) {
            etlTask.setTimeoutSeconds(0);
        }
        if (!TaskConstants.isValidPriority(etlTask.getPriority())) {
            etlTask.setPriority(TaskConstants.DEFAULT_PRIORITY);
        }
    }
}
