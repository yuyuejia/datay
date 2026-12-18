package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.hutool.json.JSONUtil;
import com.data.datafusion.domain.DataQualityRule;
import com.data.datafusion.domain.DataQualityTask;
import com.data.datafusion.domain.Job;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.repository.DataQualityTaskRepository;
import com.data.datafusion.service.FileStorageConfigService.FileStorageConfig;
import com.data.datafusion.service.dto.DataQualityResultDTO;
import com.data.datafusion.service.dto.DataQualityRuleBindingDTO;
import com.data.datafusion.service.dto.DataQualityTaskDTO;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.mapper.DataQualityTaskMapper;
import com.data.file.FileStorageStrategy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 质检任务与规则库快照同步：规则库更新 CUSTOM_SQL 后，任务展示与执行都应使用最新 SQL。
 */
@ExtendWith(MockitoExtension.class)
class DataQualityTaskServiceTest {

    private static final String RULE_ID = "rule-custom";

    private static final String OLD_SQL = "SELECT COUNT(*) AS invalid_rows FROM orders WHERE id = 0";

    private static final String NEW_SQL = "SELECT COUNT(*) AS invalid_rows FROM orders WHERE amount < 0";

    @Mock
    private DataQualityTaskRepository taskRepository;

    @Mock
    private DataQualityTaskMapper taskMapper;

    @Mock
    private DataQualityRuleService ruleService;

    @Mock
    private DataQualityResultService resultService;

    @Mock
    private DataSourceService dataSourceService;

    @Mock
    private JobService jobService;

    @Mock
    private JobInstanceService jobInstanceService;

    @Mock
    private FileStorageConfigService fileStorageConfigService;

    @Mock
    private FileStorageStrategy fileStorageStrategy;

    private DataQualityTaskService service;

    @BeforeEach
    void setUp() {
        service = new DataQualityTaskService(
            taskRepository,
            taskMapper,
            ruleService,
            resultService,
            dataSourceService,
            jobService,
            jobInstanceService,
            fileStorageConfigService,
            fileStorageStrategy
        );
        lenient().when(dataSourceService.findOne("ds-1")).thenReturn(Optional.of(dataSource()));
        lenient().when(fileStorageConfigService.getConfig()).thenReturn(storageConfig());
        lenient().when(taskRepository.save(any(DataQualityTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(jobService.save(any(Job.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void shouldDisplayLatestCustomSqlAfterRuleLibraryUpdated() {
        DataQualityTask task = taskWithCustomSql(OLD_SQL);
        when(taskRepository.findById("task-1")).thenReturn(Optional.of(task));
        when(resultService.findLatestByTaskId("task-1")).thenReturn(Optional.empty());
        when(taskMapper.toDto(any(DataQualityTask.class))).thenAnswer(invocation -> new DataQualityTaskDTO());
        when(ruleService.findEntity(RULE_ID)).thenReturn(Optional.of(updatedCustomSqlRule()));

        DataQualityTaskDTO dto = service.findOne("task-1").orElseThrow();

        assertThat(dto.getRules()).hasSize(1);
        assertThat(dto.getRules().get(0).getConfig()).containsEntry("sql", NEW_SQL);
    }

    @Test
    void shouldUseLatestCustomSqlWhenSavingTaskJobContext() {
        when(ruleService.findEntity(RULE_ID)).thenReturn(Optional.of(updatedCustomSqlRule()));
        when(taskMapper.toEntity(any(DataQualityTaskDTO.class))).thenAnswer(invocation -> taskFromDto(invocation.getArgument(0)));
        when(taskMapper.toDto(any(DataQualityTask.class))).thenAnswer(invocation -> new DataQualityTaskDTO());

        DataQualityTaskDTO dto = new DataQualityTaskDTO();
        dto.setId("task-1");
        dto.setTaskName("订单自定义 SQL 检核");
        dto.setDataSourceId("ds-1");
        dto.setSchemaName("public");
        dto.setTableName("orders");
        dto.setOutputDir("data-quality");
        dto.setOutputFormat("CSV");
        dto.setSampleLimit(100);
        dto.setFailOnWarn(false);
        dto.setAutoCreateWorkOrder(false);
        dto.setRules(List.of(customSqlBinding(OLD_SQL)));

        service.save(dto);

        ArgumentCaptor<DataQualityTask> taskCaptor = ArgumentCaptor.forClass(DataQualityTask.class);
        verify(taskRepository, org.mockito.Mockito.atLeastOnce()).save(taskCaptor.capture());
        DataQualityTask savedTask = taskCaptor.getAllValues().get(taskCaptor.getAllValues().size() - 1);
        assertThat(savedTask.getRuleConfigs()).contains(NEW_SQL).doesNotContain(OLD_SQL);

        ArgumentCaptor<Job> jobCaptor = ArgumentCaptor.forClass(Job.class);
        verify(jobService, org.mockito.Mockito.atLeastOnce()).save(jobCaptor.capture());
        Job savedJob = jobCaptor.getAllValues().get(jobCaptor.getAllValues().size() - 1);
        assertThat(savedJob.getJobContext()).contains(NEW_SQL).doesNotContain(OLD_SQL);
    }

    @Test
    void shouldRefreshTaskSnapshotAndScheduledJobContextWhenRuleUpdated() {
        DataQualityTask task = taskWithCustomSql(OLD_SQL);
        task.setJobId("job-1");
        when(taskRepository.findAll()).thenReturn(List.of(task));
        when(ruleService.findEntity(RULE_ID)).thenReturn(Optional.of(updatedCustomSqlRule()));
        Job job = new Job();
        job.setId("job-1");
        job.setJobContext("{\"units\":[]}");
        when(jobService.findOneJob("job-1")).thenReturn(Optional.of(job));

        service.refreshTasksReferencingRule(RULE_ID);

        assertThat(task.getRuleConfigs()).contains(NEW_SQL).doesNotContain(OLD_SQL);
        assertThat(job.getJobContext()).contains(NEW_SQL).doesNotContain(OLD_SQL);
    }

    @Test
    void shouldExecuteWithLatestCustomSqlAndWriteItIntoSavedJobContext() throws Exception {
        Path database = Files.createTempDirectory("dq-custom-sql-").resolve("orders.duckdb");
        try (
            Connection connection = DriverManager.getConnection("jdbc:duckdb:" + database);
            Statement statement = connection.createStatement()
        ) {
            statement.execute("CREATE TABLE orders (id BIGINT, amount DOUBLE)");
            statement.execute("INSERT INTO orders VALUES (1, 10), (2, -8)");
        }
        DataSourceDTO duckDb = new DataSourceDTO();
        duckDb.setType("DUCKDB");
        duckDb.setName("订单库");
        duckDb.setUrl("jdbc:duckdb:" + database);
        duckDb.setSchemaName("main");
        when(dataSourceService.findOne("ds-1")).thenReturn(Optional.of(duckDb));
        when(ruleService.findEntity(RULE_ID)).thenReturn(Optional.of(updatedCustomSqlRule()));

        DataQualityTask task = taskWithCustomSql(OLD_SQL);
        task.setSchemaName("main");
        when(taskRepository.findById("task-1")).thenReturn(Optional.of(task));
        when(jobService.save(any(Job.class))).thenAnswer(invocation -> {
            Job saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId("job-1");
            }
            return saved;
        });
        when(jobInstanceService.buildJobInstance("job-1")).thenAnswer(invocation -> {
            JobInstance instance = new JobInstance();
            instance.setId("instance-1");
            instance.setInstanceCode("code-1");
            return instance;
        });
        when(jobInstanceService.save(any(JobInstance.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(resultService.findByJobInstanceId("instance-1")).thenReturn(Optional.of(new DataQualityResultDTO()));

        service.execute("task-1");

        ArgumentCaptor<Job> jobCaptor = ArgumentCaptor.forClass(Job.class);
        verify(jobService, org.mockito.Mockito.atLeastOnce()).save(jobCaptor.capture());
        assertThat(jobCaptor.getAllValues()).allSatisfy(job -> {
            if (job.getJobContext() != null && !job.getJobContext().isBlank()) {
                assertThat(job.getJobContext()).contains(NEW_SQL).doesNotContain(OLD_SQL);
            }
        });
        ArgumentCaptor<JobInstance> instanceCaptor = ArgumentCaptor.forClass(JobInstance.class);
        verify(jobInstanceService, org.mockito.Mockito.atLeastOnce()).save(instanceCaptor.capture());
        JobInstance finalInstance = instanceCaptor.getAllValues().get(instanceCaptor.getAllValues().size() - 1);
        assertThat(finalInstance.getJobContext()).contains(NEW_SQL).doesNotContain(OLD_SQL);
    }

    @Test
    void shouldKeepTaskSnapshotWhenCustomSqlRuleWasDeleted() {
        DataQualityTask task = taskWithCustomSql(OLD_SQL);
        when(taskRepository.findById("task-1")).thenReturn(Optional.of(task));
        when(resultService.findLatestByTaskId("task-1")).thenReturn(Optional.empty());
        when(taskMapper.toDto(any(DataQualityTask.class))).thenAnswer(invocation -> new DataQualityTaskDTO());
        when(ruleService.findEntity(RULE_ID)).thenReturn(Optional.empty());

        DataQualityTaskDTO dto = service.findOne("task-1").orElseThrow();

        assertThat(dto.getRules().get(0).getConfig()).containsEntry("sql", OLD_SQL);
    }

    @Test
    void shouldPreserveTaskLevelOverrideForNonCustomSqlRule() {
        DataQualityTask task = new DataQualityTask();
        task.setId("task-1");
        task.setRuleConfigs(
            JSONUtil.toJsonStr(
                List.of(
                    new DataQualityRuleBindingDTO() {
                        {
                            setRuleId("rule-range");
                            setRuleType("RANGE");
                            setRuleName("金额范围");
                            setSeverity("ERROR");
                            Map<String, Object> config = new LinkedHashMap<>();
                            config.put("min", 10);
                            config.put("max", 20);
                            setConfig(config);
                        }
                    }
                )
            )
        );
        when(taskRepository.findById("task-1")).thenReturn(Optional.of(task));
        when(resultService.findLatestByTaskId("task-1")).thenReturn(Optional.empty());
        when(taskMapper.toDto(any(DataQualityTask.class))).thenAnswer(invocation -> new DataQualityTaskDTO());
        DataQualityRule rule = new DataQualityRule();
        rule.setId("rule-range");
        rule.setRuleType("RANGE");
        rule.setRuleName("金额范围");
        rule.setSeverity("ERROR");
        rule.setDefaultConfig("{\"min\":0,\"max\":100}");
        when(ruleService.findEntity("rule-range")).thenReturn(Optional.of(rule));

        DataQualityTaskDTO dto = service.findOne("task-1").orElseThrow();

        assertThat(dto.getRules().get(0).getConfig()).containsEntry("min", 10).containsEntry("max", 20);
    }

    private DataQualityTask taskWithCustomSql(String sql) {
        DataQualityTask task = new DataQualityTask();
        task.setId("task-1");
        task.setTaskName("订单自定义 SQL 检核");
        task.setDataSourceId("ds-1");
        task.setSchemaName("public");
        task.setTableName("orders");
        task.setOutputDir("data-quality");
        task.setOutputFormat("CSV");
        task.setSampleLimit(100);
        task.setFailOnWarn(false);
        task.setRuleConfigs(JSONUtil.toJsonStr(List.of(customSqlBinding(sql))));
        return task;
    }

    private DataQualityTask taskFromDto(DataQualityTaskDTO dto) {
        DataQualityTask task = new DataQualityTask();
        task.setId(dto.getId());
        task.setTaskName(dto.getTaskName());
        task.setDataSourceId(dto.getDataSourceId());
        task.setSchemaName(dto.getSchemaName());
        task.setTableName(dto.getTableName());
        task.setWhereClause(dto.getWhereClause());
        task.setOutputDir(dto.getOutputDir());
        task.setOutputFormat(dto.getOutputFormat());
        task.setSampleLimit(dto.getSampleLimit());
        task.setFailOnWarn(dto.getFailOnWarn());
        task.setAutoCreateWorkOrder(dto.getAutoCreateWorkOrder());
        return task;
    }

    private DataQualityRuleBindingDTO customSqlBinding(String sql) {
        DataQualityRuleBindingDTO binding = new DataQualityRuleBindingDTO();
        binding.setRuleId(RULE_ID);
        binding.setRuleCode("DQ_CUSTOM_SQL_TEST");
        binding.setRuleName("订单自定义 SQL");
        binding.setRuleLevel("TABLE");
        binding.setRuleType("CUSTOM_SQL");
        binding.setSeverity("ERROR");
        binding.setMaxInvalidRows(0L);
        binding.setMaxInvalidRatio(0.0D);
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("sql", sql);
        binding.setConfig(config);
        return binding;
    }

    private DataQualityRule updatedCustomSqlRule() {
        DataQualityRule rule = new DataQualityRule();
        rule.setId(RULE_ID);
        rule.setRuleCode("DQ_CUSTOM_SQL_TEST");
        rule.setRuleName("订单自定义 SQL");
        rule.setRuleLevel("TABLE");
        rule.setRuleType("CUSTOM_SQL");
        rule.setDimension("CONSISTENCY");
        rule.setSeverity("ERROR");
        rule.setDefaultConfig("{\"sql\":\"" + NEW_SQL + "\"}");
        return rule;
    }

    private DataSourceDTO dataSource() {
        DataSourceDTO dataSource = new DataSourceDTO();
        dataSource.setType("MYSQL");
        dataSource.setName("订单库");
        dataSource.setUrl("jdbc:mysql://localhost:3306/orders");
        dataSource.setUsername("u");
        dataSource.setPassword("p");
        dataSource.setSchemaName("public");
        return dataSource;
    }

    private FileStorageConfig storageConfig() {
        FileStorageConfig storage = new FileStorageConfig();
        storage.type = "local";
        storage.localBasePath = "./data/files";
        return storage;
    }
}
