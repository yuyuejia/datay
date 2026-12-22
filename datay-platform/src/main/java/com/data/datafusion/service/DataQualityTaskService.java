package com.data.datafusion.service;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.data.datafusion.domain.DataQualityRule;
import com.data.datafusion.domain.DataQualityTask;
import com.data.datafusion.domain.Job;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.DataQualityTaskRepository;
import com.data.datafusion.security.SecurityUtils;
import com.data.datafusion.security.TenantContext;
import com.data.datafusion.service.FileStorageConfigService.FileStorageConfig;
import com.data.datafusion.service.dto.DataQualityResultDTO;
import com.data.datafusion.service.dto.DataQualityRuleBindingDTO;
import com.data.datafusion.service.dto.DataQualityTaskDTO;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.mapper.DataQualityTaskMapper;
import com.data.datafusion.service.quality.QualityDimension;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.provider.JdbcDataSourceProvider;
import com.data.file.FileStorageStrategy;
import com.data.job.DatasourceInfo;
import com.data.job.quality.DataQualityRuleCompiler;
import com.data.job.quality.QualityRuleType;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import jakarta.persistence.criteria.Predicate;
import java.sql.Connection;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.quartz.CronExpression;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 数据质量检核任务服务。
 *
 * <p>任务保存时把规则绑定快照为 JSON；执行时创建 JobInstance，并生成
 * {@code StreamJdbcInput -> DataQualityCheck} 的 ETL 任务。</p>
 */
@Service
@Transactional
public class DataQualityTaskService {

    private static final Logger LOG = LoggerFactory.getLogger(DataQualityTaskService.class);

    private static final String DEFAULT_OUTPUT_DIR = "data-quality";

    private static final Pattern IDENTIFIER = Pattern.compile("^[\\p{L}_][\\p{L}\\p{N}_$]*$");

    private final DataQualityTaskRepository taskRepository;

    private final DataQualityTaskMapper taskMapper;

    private final DataQualityRuleService ruleService;

    private final DataQualityResultService resultService;

    private final DataSourceService dataSourceService;

    private final JobService jobService;

    private final JobInstanceService jobInstanceService;

    private final FileStorageConfigService fileStorageConfigService;

    private final FileStorageStrategy fileStorageStrategy;

    private final DataQualityRuleCompiler ruleCompiler = new DataQualityRuleCompiler();

    public DataQualityTaskService(
        DataQualityTaskRepository taskRepository,
        DataQualityTaskMapper taskMapper,
        DataQualityRuleService ruleService,
        DataQualityResultService resultService,
        DataSourceService dataSourceService,
        JobService jobService,
        JobInstanceService jobInstanceService,
        FileStorageConfigService fileStorageConfigService,
        FileStorageStrategy fileStorageStrategy
    ) {
        this.taskRepository = taskRepository;
        this.taskMapper = taskMapper;
        this.ruleService = ruleService;
        this.resultService = resultService;
        this.dataSourceService = dataSourceService;
        this.jobService = jobService;
        this.jobInstanceService = jobInstanceService;
        this.fileStorageConfigService = fileStorageConfigService;
        this.fileStorageStrategy = fileStorageStrategy;
    }

    public DataQualityTaskDTO save(DataQualityTaskDTO dto) {
        normalize(dto);
        if (dto.getAutoCreateWorkOrder() == null) {
            dto.setAutoCreateWorkOrder(Boolean.FALSE);
        }
        validateTaskConfig(dto);
        DataQualityTask task = taskMapper.toEntity(dto);
        task.setRuleConfigs(JSONUtil.toJsonStr(dto.getRules()));
        task.setStatus(TaskConstants.TASK_STATUS_OFFLINE);
        task.setCreateTime(ZonedDateTime.now());
        task.setUpdateTime(ZonedDateTime.now());
        if (task.getCreater() == null) {
            task.setCreater(SecurityUtils.getCurrentUserLogin().orElse(null));
        }
        if (task.getTenantId() == null || task.getTenantId().isBlank()) {
            task.setTenantId(SecurityUtils.getCurrentTenantIdString().orElse(null));
        }
        // 先保存任务拿到 id，再生成包含任务输出目录的 JobContext。
        task = taskRepository.save(task);
        Job job = saveJob(task);
        job.setJobContext(buildSavedJobContext(task).toString());
        job.setUpdateTime(ZonedDateTime.now());
        job = jobService.save(job);
        task.setJobId(job.getId());
        task = taskRepository.save(task);
        ensureTaskDirectory(task);
        return toDto(task);
    }

    public DataQualityTaskDTO update(DataQualityTaskDTO dto) {
        normalize(dto);
        validateTaskConfig(dto);
        DataQualityTask existing = taskRepository
            .findById(dto.getId())
            .orElseThrow(() -> new IllegalArgumentException("数据质量任务不存在: " + dto.getId()));
        if (dto.getAutoCreateWorkOrder() == null) {
            // 旧客户端 / 资产包导入未携带该字段时保留已有配置。
            dto.setAutoCreateWorkOrder(Boolean.TRUE.equals(existing.getAutoCreateWorkOrder()));
        }
        String previousStatus = existing.getStatus();
        String previousCron = existing.getCron();
        // 旧客户端 / 资产包导入不携带调度配置时保留已有 Cron，避免编辑任务意外停掉定时调度。
        if (dto.getCron() == null || dto.getCron().isBlank()) {
            dto.setCron(existing.getCron());
        }
        DataQualityTask task = taskMapper.toEntity(dto);
        task.setRuleConfigs(JSONUtil.toJsonStr(dto.getRules()));
        task.setJobId(existing.getJobId());
        task.setStatus(existing.getStatus() == null ? TaskConstants.TASK_STATUS_OFFLINE : existing.getStatus());
        task.setLastStatus(existing.getLastStatus());
        task.setLastRunTime(existing.getLastRunTime());
        task.setCreateTime(existing.getCreateTime());
        task.setUpdateTime(ZonedDateTime.now());
        task.setCreater(existing.getCreater());
        if (task.getTenantId() == null || task.getTenantId().isBlank()) {
            task.setTenantId(existing.getTenantId());
        }
        task = taskRepository.save(task);
        // 规则、过滤条件等变更后必须同步刷新 Job 的执行上下文，
        // 否则定时调度 / DAG 触发复制的仍是上一次保存或手工执行时的旧配置。
        Job job = saveJob(task);
        job.setJobContext(buildSavedJobContext(task).toString());
        job.setUpdateTime(ZonedDateTime.now());
        job = jobService.save(job);
        task.setJobId(job.getId());
        task = taskRepository.save(task);
        ensureTaskDirectory(task);
        // 已上线任务修改了 Cron 时同步刷新 Quartz 触发器；规则等其它内容变化不需要重建触发器。
        if (TaskConstants.TASK_STATUS_ONLINE.equals(previousStatus) && !Objects.equals(previousCron, task.getCron())) {
            jobService.online(job, false);
        }
        return toDto(task);
    }

    /**
     * 规则库更新后同步刷新引用该规则的质检任务快照与调度执行上下文，
     * 避免已上线任务继续按旧规则（尤其是自定义 SQL）执行。
     */
    public void refreshTasksReferencingRule(String ruleId) {
        if (ruleId == null || ruleId.isBlank()) {
            return;
        }
        for (DataQualityTask task : taskRepository.findAll()) {
            if (!referencesRule(task, ruleId)) {
                continue;
            }
            try {
                List<DataQualityRuleBindingDTO> rules = resolveRules(task);
                task.setRuleConfigs(JSONUtil.toJsonStr(rules));
                task.setUpdateTime(ZonedDateTime.now());
                DataQualityTask refreshedTask = taskRepository.save(task);
                if (refreshedTask.getJobId() != null) {
                    jobService
                        .findOneJob(refreshedTask.getJobId())
                        .ifPresent(job -> {
                            job.setJobContext(buildSavedJobContext(refreshedTask).toString());
                            job.setUpdateTime(ZonedDateTime.now());
                            jobService.save(job);
                        });
                }
                LOG.info("质量规则更新后已刷新质检任务配置: ruleId={}, taskId={}", ruleId, refreshedTask.getId());
            } catch (Exception e) {
                LOG.warn("质量规则更新后刷新质检任务失败: ruleId={}, taskId={}, error={}", ruleId, task.getId(), e.getMessage());
            }
        }
    }

    private boolean referencesRule(DataQualityTask task, String ruleId) {
        if (task.getRuleConfigs() == null || task.getRuleConfigs().isBlank()) {
            return false;
        }
        try {
            JSONArray array = JSONUtil.parseArray(task.getRuleConfigs());
            for (int i = 0; i < array.size(); i++) {
                JSONObject node = array.getJSONObject(i);
                if (node != null && ruleId.equals(node.getStr("ruleId"))) {
                    return true;
                }
            }
        } catch (Exception e) {
            LOG.warn("解析质检任务规则配置失败: taskId={}, error={}", task.getId(), e.getMessage());
        }
        return false;
    }

    @Transactional(readOnly = true)
    public Page<DataQualityTaskDTO> findAll(Pageable pageable, String search) {
        return taskRepository.findAll(buildSearchSpecification(search), pageable).map(this::toDtoWithResult);
    }

    @Transactional(readOnly = true)
    public Optional<DataQualityTaskDTO> findOne(String id) {
        return taskRepository.findById(id).map(this::toDtoWithResult);
    }

    /**
     * 查询某个数据源下的质量任务，用于资产详情的质量信息聚合。
     */
    @Transactional(readOnly = true)
    public List<DataQualityTaskDTO> findByDataSourceId(String dataSourceId) {
        return taskRepository.findByDataSourceId(dataSourceId).stream().map(this::toDtoWithResult).toList();
    }

    /**
     * 查询某个数据源下指定表的物理质量任务。
     */
    @Transactional(readOnly = true)
    public List<DataQualityTaskDTO> findByDataSourceIdAndTableName(String dataSourceId, String tableName) {
        return taskRepository
            .findByDataSourceIdAndTableNameOrderByUpdateTimeDesc(dataSourceId, tableName)
            .stream()
            .map(this::toDtoWithResult)
            .toList();
    }

    private DataQualityTaskDTO toDtoWithResult(DataQualityTask task) {
        DataQualityTaskDTO dto = toDto(task);
        attachLastResult(task, dto);
        return dto;
    }

    public void delete(String id) {
        DataQualityTask task = taskRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("数据质量任务不存在: " + id));
        if (task.getJobId() != null) {
            jobService.findOneJob(task.getJobId()).ifPresent(job -> jobService.delete(job.getId()));
        }
        taskRepository.delete(task);
    }

    /**
     * 立即执行质量任务，返回本次执行实例结果。
     */
    public DataQualityResultDTO execute(String taskId) {
        DataQualityTask task = taskRepository
            .findById(taskId)
            .orElseThrow(() -> new IllegalArgumentException("数据质量任务不存在: " + taskId));

        if (
            task.getJobId() != null &&
            (!jobInstanceService.findByJobCodeAndStatus(task.getJobId(), TaskConstants.TASK_STATUS_RUNNING).isEmpty() ||
                !jobInstanceService.findByJobCodeAndStatus(task.getJobId(), TaskConstants.TASK_STATUS_APPENDING).isEmpty())
        ) {
            throw new IllegalArgumentException("数据质量任务正在执行中，请稍后再试");
        }

        DataSourceDTO dataSource = requireJdbcDataSource(task.getDataSourceId());
        String schema = effectiveSchema(task.getSchemaName(), dataSource);
        validateIdentifier(task.getTableName(), "表名");
        List<DataQualityRuleBindingDTO> rules = resolveRules(task);
        validateRules(rules, dataSource, schema, task.getTableName());

        Job job = task.getJobId() == null ? null : jobService.findOneJob(task.getJobId()).orElse(null);
        if (job == null) {
            job = saveJob(task);
            task.setJobId(job.getId());
        }

        JobInstance instance = jobInstanceService.buildJobInstance(job.getId());
        instance.setCreateTime(ZonedDateTime.now());
        instance = jobInstanceService.save(instance);
        String instanceCode = instance.getInstanceCode();

        JSONObject jobJson = buildExecutionContext(task, dataSource, schema, rules, instanceCode);

        job.setType(TaskConstants.TASK_TYPE_DATA_QUALITY);
        job.setJobContext(jobJson.toString());
        job.setUpdateTime(ZonedDateTime.now());
        job = jobService.save(job);

        instance.setJobContext(jobJson.toString());
        instance = jobInstanceService.save(instance);

        task.setJobId(job.getId());
        task.setLastRunTime(ZonedDateTime.now());
        task.setUpdateTime(ZonedDateTime.now());
        taskRepository.save(task);

        jobInstanceService.startInstance(instance);

        String instanceId = instance.getId();
        LOG.info("数据质量任务已提交: taskId={}, jobInstanceId={}, rules={}", task.getId(), instanceId, rules.size());
        return resultService
            .findByJobInstanceId(instanceId)
            .orElseThrow(() -> new IllegalStateException("数据质量任务实例未创建: " + instanceId));
    }

    /**
     * 将质量任务上线并按 Cron 周期性调度。
     *
     * @param taskId 质量任务 ID
     * @param cron   新的 Cron 表达式；为空时沿用任务已有配置
     * @return 更新后的任务
     */
    public DataQualityTaskDTO online(String taskId, String cron) {
        DataQualityTask task = taskRepository
            .findById(taskId)
            .orElseThrow(() -> new IllegalArgumentException("数据质量任务不存在: " + taskId));

        String normalizedCron = cron == null || cron.isBlank() ? task.getCron() : cron.trim();
        if (normalizedCron == null || normalizedCron.isBlank()) {
            throw new IllegalArgumentException("请设置调度周期（Cron 表达式）");
        }
        if (!CronExpression.isValidExpression(normalizedCron)) {
            throw new IllegalArgumentException("调度周期（Cron 表达式）不合法: " + normalizedCron);
        }

        task.setCron(normalizedCron);
        task.setStatus(TaskConstants.TASK_STATUS_ONLINE);
        task.setUpdateTime(ZonedDateTime.now());
        task = taskRepository.save(task);

        Job job = task.getJobId() == null ? null : jobService.findOneJob(task.getJobId()).orElse(null);
        if (job == null) {
            job = saveJob(task);
        }
        job.setJobContext(buildSavedJobContext(task).toString());
        job.setCron(normalizedCron);
        job.setStatus(TaskConstants.TASK_STATUS_ONLINE);
        job.setUpdateTime(ZonedDateTime.now());
        job = jobService.save(job);
        task.setJobId(job.getId());
        task = taskRepository.save(task);

        jobService.online(job, false);
        LOG.info("数据质量任务已上线调度: taskId={}, cron={}", task.getId(), normalizedCron);
        return toDto(task);
    }

    /**
     * 将质量任务下线并取消周期调度。
     *
     * @param taskId 质量任务 ID
     * @return 更新后的任务
     */
    public DataQualityTaskDTO offline(String taskId) {
        DataQualityTask task = taskRepository
            .findById(taskId)
            .orElseThrow(() -> new IllegalArgumentException("数据质量任务不存在: " + taskId));

        task.setStatus(TaskConstants.TASK_STATUS_OFFLINE);
        task.setUpdateTime(ZonedDateTime.now());
        task = taskRepository.save(task);

        String jobId = task.getJobId();
        String cron = task.getCron();
        if (jobId != null) {
            jobService
                .findOneJob(jobId)
                .ifPresent(job -> {
                    job.setCron(cron);
                    job.setUpdateTime(ZonedDateTime.now());
                    jobService.offline(job);
                });
        }
        LOG.info("数据质量任务已下线调度: taskId={}", task.getId());
        return toDto(task);
    }

    /**
     * 生成质量任务 ETL JobContext。保留 package 可见性以方便单元测试。
     */
    JSONObject buildJobJson(
        DataSourceDTO dataSource,
        String schema,
        String table,
        String where,
        List<DataQualityRuleBindingDTO> rules,
        String outputDir,
        String resultFormat,
        int sampleLimit,
        boolean failOnWarn,
        FileStorageConfig storage,
        String tenantPrefix
    ) {
        Map<String, Object> jobJson = new LinkedHashMap<>();
        List<Map<String, Object>> units = new ArrayList<>();
        List<Map<String, Object>> connections = new ArrayList<>();

        Map<String, Object> input = new LinkedHashMap<>();
        input.put(".id", "dq_input");
        input.put(".name", "StreamJdbcInput");
        input.put("sourceId", toSourceMap(dataSource, schema));
        input.put("schema", schema);
        input.put("table", table);
        input.put("where", normalizeWhere(where));
        input.put("incrColumn", "");
        units.add(input);

        Map<String, Object> check = new LinkedHashMap<>();
        check.put(".id", "dq_check");
        check.put(".name", "DataQualityCheck");
        // 质量检核任务统一使用全量模式：所有数据先落 DuckDB，再执行全量检核。
        check.put("checkMode", "FULL");
        check.put("rules", JSONUtil.parseArray(JSONUtil.toJsonStr(rules)));
        check.put("failOnError", true);
        check.put("failOnWarn", failOnWarn);
        check.put("writeResult", true);
        check.put("sampleLimit", sampleLimit);
        check.put("outputFormat", resultFormat);
        check.put("outputDir", outputDir);
        check.put("resultPrefix", "quality");
        check.put("tenantPrefix", tenantPrefix);
        check.put("storageType", storage.type);
        if ("minio".equalsIgnoreCase(storage.type)) {
            check.put("minioEndpoint", storage.minioEndpoint);
            check.put("minioAccessKey", storage.minioAccessKey);
            check.put("minioSecretKey", storage.minioSecretKey);
            check.put("minioBucketName", storage.minioBucketName);
            check.put("minioUrlStyle", "path");
        } else {
            check.put("localBasePath", storage.localBasePath);
        }
        units.add(check);

        Map<String, Object> connection = new LinkedHashMap<>();
        connection.put("sourceId", "dq_input");
        connection.put("targetId", "dq_check");
        connection.put("sourcePort", 0);
        connections.add(connection);

        jobJson.put("units", units);
        jobJson.put("connections", connections);
        jobJson.put("version", "1.0.0");
        return JSONUtil.parseObj(JSONUtil.toJsonStr(jobJson));
    }

    /**
     * 生成实例无关的 JobContext，用于任务保存 / 更新时落库。
     *
     * <p>定时调度和 DAG 触发会直接复制该上下文；如果只在“立即执行”时构建，保存后修改的规则、
     * 过滤条件等不会生效。实例相关的结果路径由 {@code DataQualityTaskContextAssembler} 在下发时重写。</p>
     */
    private JSONObject buildSavedJobContext(DataQualityTask task) {
        DataSourceDTO dataSource = requireJdbcDataSource(task.getDataSourceId());
        String schema = effectiveSchema(task.getSchemaName(), dataSource);
        List<DataQualityRuleBindingDTO> rules = resolveRules(task);
        return buildExecutionContext(task, dataSource, schema, rules, null);
    }

    private JSONObject buildExecutionContext(
        DataQualityTask task,
        DataSourceDTO dataSource,
        String schema,
        List<DataQualityRuleBindingDTO> rules,
        String instanceCode
    ) {
        String outputDir = joinPath(normalizeOutputDir(task.getOutputDir()), task.getId());
        String resultFormat = normalizeFormat(task.getOutputFormat());
        String summaryPath = joinPath(outputDir, instanceCode, "quality_summary.csv");
        FileStorageConfig storage = fileStorageConfigService.getConfig();
        String tenantPrefix = tenantPrefix();
        int sampleLimit = task.getSampleLimit() == null ? 100 : Math.max(0, task.getSampleLimit());

        JSONObject jobJson = buildJobJson(
            dataSource,
            schema,
            task.getTableName(),
            task.getWhereClause(),
            rules,
            outputDir,
            resultFormat,
            sampleLimit,
            Boolean.TRUE.equals(task.getFailOnWarn()),
            storage,
            tenantPrefix
        );
        attachResultMetadata(jobJson, task, schema, outputDir, resultFormat, summaryPath, instanceCode, rules, sampleLimit);
        return jobJson;
    }

    private void attachResultMetadata(
        JSONObject jobJson,
        DataQualityTask task,
        String schema,
        String outputDir,
        String resultFormat,
        String summaryPath,
        String instanceCode,
        List<DataQualityRuleBindingDTO> rules,
        int sampleLimit
    ) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("taskId", task.getId());
        metadata.put("taskName", task.getTaskName());
        metadata.put("dataSourceId", task.getDataSourceId());
        metadata.put("schemaName", schema);
        metadata.put("tableName", task.getTableName());
        metadata.put("outputDir", outputDir);
        metadata.put("resultFormat", resultFormat);
        metadata.put("summaryPath", summaryPath);
        metadata.put("resultPath", summaryPath);
        metadata.put("detailDir", joinPath(outputDir, instanceCode));
        metadata.put("sampleLimit", sampleLimit);
        metadata.put("failOnWarn", Boolean.TRUE.equals(task.getFailOnWarn()));
        metadata.put("rules", JSONUtil.parseArray(JSONUtil.toJsonStr(rules)));
        jobJson.put("dataQuality", metadata);
    }

    private List<DataQualityRuleBindingDTO> resolveRules(DataQualityTask task) {
        JSONArray array = JSONUtil.parseArray(task.getRuleConfigs() == null ? "[]" : task.getRuleConfigs());
        List<DataQualityRuleBindingDTO> bindings = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            JSONObject node = array.getJSONObject(i);
            if (node == null) {
                continue;
            }
            DataQualityRuleBindingDTO binding = node.toBean(DataQualityRuleBindingDTO.class);
            applyRuleDefaults(binding);
            normalizeBinding(binding);
            bindings.add(binding);
        }
        return bindings;
    }

    private void validateTaskConfig(DataQualityTaskDTO dto) {
        if (dto.getTaskName() == null || dto.getTaskName().isBlank()) {
            throw new IllegalArgumentException("任务名称不能为空");
        }
        if (dto.getDataSourceId() == null || dto.getDataSourceId().isBlank()) {
            throw new IllegalArgumentException("请选择数据源");
        }
        if (dto.getTableName() == null || dto.getTableName().isBlank()) {
            throw new IllegalArgumentException("请选择数据表");
        }
        validateIdentifier(dto.getTableName(), "表名");
        if (dto.getRules() == null || dto.getRules().isEmpty()) {
            throw new IllegalArgumentException("请至少配置一条质量规则");
        }
        List<DataQualityRuleBindingDTO> bindings = new ArrayList<>();
        for (DataQualityRuleBindingDTO binding : dto.getRules()) {
            DataQualityRuleBindingDTO normalized = cloneBinding(binding);
            applyRuleDefaults(normalized);
            normalizeBinding(normalized);
            bindings.add(normalized);
        }
        dto.setRules(bindings);
        try {
            ruleCompiler.compile(JSONUtil.toJsonStr(bindings), "main.dq_source");
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("质量规则配置错误: " + e.getMessage(), e);
        }
    }

    private void validateRules(List<DataQualityRuleBindingDTO> rules, DataSourceDTO dataSource, String schema, String table) {
        Set<String> columns = new HashSet<>(readColumns(dataSource, schema, table));
        for (DataQualityRuleBindingDTO rule : rules) {
            if (!"FIELD".equalsIgnoreCase(rule.getRuleLevel())) {
                continue;
            }
            List<String> ruleColumns = new ArrayList<>();
            if (rule.getColumns() != null && !rule.getColumns().isEmpty()) {
                ruleColumns.addAll(rule.getColumns());
            } else if (rule.getColumn() != null && !rule.getColumn().isBlank()) {
                ruleColumns.add(rule.getColumn());
            }
            for (String column : ruleColumns) {
                if (!columns.contains(column)) {
                    throw new IllegalArgumentException("规则[" + rule.getRuleName() + "]字段不存在: " + column);
                }
            }
        }
    }

    private void applyRuleDefaults(DataQualityRuleBindingDTO binding) {
        if (binding.getRuleId() == null || binding.getRuleId().isBlank()) {
            return;
        }
        Optional<DataQualityRule> ruleOptional = ruleService.findEntity(binding.getRuleId());
        if (ruleOptional.isEmpty()) {
            // 规则库中的规则被删除后，继续使用任务中保存的快照配置。
            return;
        }
        DataQualityRule rule = ruleOptional.get();
        binding.setRuleCode(rule.getRuleCode());
        if (binding.getRuleName() == null || binding.getRuleName().isBlank()) {
            binding.setRuleName(rule.getRuleName());
        }
        binding.setRuleLevel(rule.getRuleLevel());
        binding.setRuleType(rule.getRuleType());
        if (binding.getDimension() == null || binding.getDimension().isBlank()) {
            binding.setDimension(rule.getDimension());
        }
        if (binding.getSeverity() == null || binding.getSeverity().isBlank()) {
            binding.setSeverity(rule.getSeverity());
        }
        if (rule.getDefaultConfig() != null && !rule.getDefaultConfig().isBlank()) {
            JSONObject defaults = JSONUtil.parseObj(rule.getDefaultConfig());
            Map<String, Object> merged = new LinkedHashMap<>(defaults);
            merged.putAll(binding.getConfig());
            if (QualityRuleType.CUSTOM_SQL.getCode().equals(rule.getRuleType()) && defaults.containsKey("sql")) {
                // 自定义 SQL 属于规则库中的规则定义，任务只保存绑定关系与阈值；
                // 规则库更新 SQL 后必须覆盖任务中的旧快照，否则页面展示和实际执行都会使用旧 SQL。
                merged.put("sql", defaults.get("sql"));
            }
            binding.setConfig(merged);
        }
    }

    private void normalizeBinding(DataQualityRuleBindingDTO binding) {
        QualityRuleType type = QualityRuleType.of(binding.getRuleType());
        binding.setRuleType(type.getCode());
        binding.setRuleLevel(type.getLevel().name());
        QualityDimension dimension;
        try {
            dimension = binding.getDimension() == null || binding.getDimension().isBlank()
                ? QualityDimension.fromRuleType(type.getCode())
                : QualityDimension.of(binding.getDimension());
        } catch (IllegalArgumentException e) {
            // 历史任务中的非法维度不影响执行，按规则类型回退。
            dimension = QualityDimension.fromRuleType(type.getCode());
        }
        binding.setDimension(dimension.getCode());
        if (binding.getRuleName() == null || binding.getRuleName().isBlank()) {
            binding.setRuleName(type.getLabel());
        }
        String severity = binding.getSeverity() == null || binding.getSeverity().isBlank()
            ? "ERROR"
            : binding.getSeverity().trim().toUpperCase(Locale.ROOT);
        if (!"ERROR".equals(severity) && !"WARN".equals(severity)) {
            throw new IllegalArgumentException("规则严重级别仅支持 ERROR 或 WARN");
        }
        binding.setSeverity(severity);
        if (binding.getMaxInvalidRows() == null) {
            binding.setMaxInvalidRows(0L);
        }
        if (binding.getMaxInvalidRatio() == null) {
            binding.setMaxInvalidRatio(0.0D);
        }
        if (type.getLevel() == QualityRuleType.QualityRuleLevel.FIELD) {
            boolean hasColumn =
                (binding.getColumn() != null && !binding.getColumn().isBlank()) ||
                (binding.getColumns() != null && !binding.getColumns().isEmpty());
            if (!hasColumn) {
                throw new IllegalArgumentException("字段级规则[" + binding.getRuleName() + "]必须选择字段");
            }
        }
    }

    private DataQualityRuleBindingDTO cloneBinding(DataQualityRuleBindingDTO source) {
        DataQualityRuleBindingDTO target = new DataQualityRuleBindingDTO();
        target.setRuleId(source.getRuleId());
        target.setRuleCode(source.getRuleCode());
        target.setRuleName(source.getRuleName());
        target.setRuleLevel(source.getRuleLevel());
        target.setRuleType(source.getRuleType());
        target.setDimension(source.getDimension());
        target.setColumn(source.getColumn());
        target.setColumns(source.getColumns());
        target.setConfig(source.getConfig());
        target.setSeverity(source.getSeverity());
        target.setMaxInvalidRows(source.getMaxInvalidRows());
        target.setMaxInvalidRatio(source.getMaxInvalidRatio());
        return target;
    }

    private void normalize(DataQualityTaskDTO dto) {
        if (dto.getOutputDir() == null || dto.getOutputDir().isBlank()) {
            dto.setOutputDir(DEFAULT_OUTPUT_DIR);
        }
        if (dto.getOutputFormat() == null || dto.getOutputFormat().isBlank()) {
            dto.setOutputFormat("CSV");
        }
        if (dto.getFailOnWarn() == null) {
            dto.setFailOnWarn(Boolean.FALSE);
        }
        if (dto.getSampleLimit() == null || dto.getSampleLimit() < 0) {
            dto.setSampleLimit(100);
        }
        if (dto.getCron() != null) {
            String normalizedCron = dto.getCron().trim();
            if (normalizedCron.isEmpty()) {
                dto.setCron(null);
            } else {
                if (!CronExpression.isValidExpression(normalizedCron)) {
                    throw new IllegalArgumentException("调度周期（Cron 表达式）不合法: " + normalizedCron);
                }
                dto.setCron(normalizedCron);
            }
        }
    }

    private DataQualityTaskDTO toDto(DataQualityTask task) {
        DataQualityTaskDTO dto = taskMapper.toDto(task);
        if (task.getRuleConfigs() != null && !task.getRuleConfigs().isBlank()) {
            JSONArray array = JSONUtil.parseArray(task.getRuleConfigs());
            List<DataQualityRuleBindingDTO> rules = new ArrayList<>();
            for (int i = 0; i < array.size(); i++) {
                JSONObject node = array.getJSONObject(i);
                if (node != null) {
                    DataQualityRuleBindingDTO binding = node.toBean(DataQualityRuleBindingDTO.class);
                    applyRuleDefaults(binding);
                    rules.add(binding);
                }
            }
            dto.setRules(rules);
        }
        return dto;
    }

    private void attachLastResult(DataQualityTask task, DataQualityTaskDTO dto) {
        resultService
            .findLatestByTaskId(task.getId())
            .ifPresent(lastResult -> {
                dto.setLastResult(lastResult);
                dto.setLastStatus(lastResult.getStatus());
                if (lastResult.getStartTime() != null) {
                    dto.setLastRunTime(lastResult.getStartTime());
                }
            });
    }

    private Job saveJob(DataQualityTask task) {
        Job job = task.getJobId() == null ? new Job() : jobService.findOneJob(task.getJobId()).orElseGet(Job::new);
        job.setJobName(task.getTaskName());
        job.setType(TaskConstants.TASK_TYPE_DATA_QUALITY);
        job.setCron(task.getCron());
        // 新建任务默认下线；已有任务保留 Job 自身的上下线状态，避免编辑任务意外停掉定时调度。
        if (job.getId() == null || job.getStatus() == null) {
            job.setStatus(task.getStatus() == null ? TaskConstants.TASK_STATUS_OFFLINE : task.getStatus());
        }
        job.setUpdateTime(ZonedDateTime.now());
        if (job.getCreateTime() == null) {
            job.setCreateTime(ZonedDateTime.now());
        }
        if (job.getJobContext() == null) {
            job.setJobContext("");
        }
        if (job.getTenantId() == null || job.getTenantId().isBlank()) {
            job.setTenantId(task.getTenantId() != null ? task.getTenantId() : SecurityUtils.getCurrentTenantIdString().orElse(null));
        }
        return jobService.save(job);
    }

    private void ensureTaskDirectory(DataQualityTask task) {
        if (task == null || task.getId() == null) {
            return;
        }
        fileStorageStrategy.mkdir(joinPath(normalizeOutputDir(task.getOutputDir()), task.getId()));
    }

    private List<String> readColumns(DataSourceDTO dataSource, String schema, String table) {
        validateIdentifier(table, "表名");
        DatasourceInfo info = DataSourceQueryService.toDatasourceInfo(dataSource);
        info.setDbschema(schema);
        try (Connection connection = DBUtils.getConnection(info)) {
            TableMeta tableMeta = DBUtils.getTableMetaData(connection, schema, table);
            List<String> columns = new ArrayList<>();
            for (ColumnMeta column : tableMeta.columns()) {
                columns.add(column.getName());
            }
            return columns;
        } catch (Exception e) {
            throw new IllegalArgumentException("读取表字段失败: " + schema + "." + table + " - " + e.getMessage(), e);
        }
    }

    private DataSourceDTO requireJdbcDataSource(String dataSourceId) {
        DataSourceDTO dataSource = dataSourceService
            .findOne(dataSourceId)
            .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + dataSourceId));
        try {
            if (!(DataSourceProviderFactory.provider(dataSource.getType()) instanceof JdbcDataSourceProvider)) {
                throw new IllegalArgumentException("数据质量任务仅支持 JDBC 关系型数据源: " + dataSource.getName());
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            LOG.warn("无法解析数据源类型 {}，按 JDBC 处理", dataSource.getType());
        }
        return dataSource;
    }

    private String effectiveSchema(String configuredSchema, DataSourceDTO dataSource) {
        String schema = configuredSchema;
        if (schema == null || schema.isBlank()) {
            schema = dataSource.getSchemaName();
        }
        if (schema == null || schema.isBlank()) {
            throw new IllegalArgumentException("请选择数据源 schema: " + dataSource.getName());
        }
        return schema.trim();
    }

    private Map<String, Object> toSourceMap(DataSourceDTO source, String schema) {
        Map<String, Object> sourceMap = new LinkedHashMap<>();
        sourceMap.put("type", source.getType());
        sourceMap.put("version", source.getVersion());
        sourceMap.put("url", source.getUrl());
        sourceMap.put("driver", DBUtils.getDriverClassName(source.getUrl()));
        sourceMap.put("username", source.getUsername());
        sourceMap.put("password", source.getPassword());
        sourceMap.put("hostname", source.getHostname());
        sourceMap.put("port", source.getPort());
        sourceMap.put("extraParams", source.getExtraParams());
        sourceMap.put("dbschema", schema);
        return sourceMap;
    }

    private void validateIdentifier(String value, String label) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException(label + "包含非法字符: " + value);
        }
    }

    private String normalizeWhere(String where) {
        return where == null || where.trim().isEmpty() ? "" : where.trim();
    }

    private String normalizeOutputDir(String outputDir) {
        String value = outputDir == null || outputDir.isBlank() ? DEFAULT_OUTPUT_DIR : outputDir.trim();
        value = value.replace('\\', '/');
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private String normalizeFormat(String format) {
        String value = format == null || format.isBlank() ? "CSV" : format.trim().toUpperCase(Locale.ROOT);
        return "PARQUET".equals(value) ? "PARQUET" : "CSV";
    }

    private String tenantPrefix() {
        String code = TenantContext.getTenantCode();
        if (code == null || code.isBlank()) {
            code = SecurityUtils.getCurrentTenantCode().orElse(null);
        }
        if (code == null || code.isBlank()) {
            Long id = TenantContext.getTenantId();
            if (id == null) {
                id = SecurityUtils.getCurrentTenantId().orElse(null);
            }
            if (id != null) {
                code = String.valueOf(id);
            }
        }
        if (code == null || code.isBlank()) {
            code = "default";
        }
        return "tenants/" + code;
    }

    private Specification<DataQualityTask> buildSearchSpecification(String search) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (search != null && !search.isBlank()) {
                String pattern = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(
                    cb.or(
                        cb.like(cb.lower(root.get("taskName")), pattern),
                        cb.like(cb.lower(root.get("taskDesc")), pattern),
                        cb.like(cb.lower(root.get("tableName")), pattern)
                    )
                );
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    static String joinPath(String... parts) {
        StringBuilder result = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.isBlank()) {
                continue;
            }
            String normalized = part.replace('\\', '/');
            while (normalized.startsWith("/")) {
                normalized = normalized.substring(1);
            }
            while (normalized.endsWith("/")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            if (normalized.isEmpty()) {
                continue;
            }
            if (result.length() > 0) {
                result.append('/');
            }
            result.append(normalized);
        }
        return result.toString();
    }
}
