package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.data.datafusion.domain.DataSync;
import com.data.datafusion.domain.DataSyncTableConfig;
import com.data.datafusion.domain.Job;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.DataSyncRepository;
import com.data.datafusion.repository.DataSyncTableConfigRepository;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.DataSyncDTO;
import com.data.datafusion.service.dto.DataSyncTableConfigDTO;
import com.data.datafusion.service.mapper.DataSyncMapper;
import com.data.datafusion.service.mapper.DataSyncTableConfigMapper;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DataSyncServiceTest {

    @Test
    void generateETLJobJsonKeepsRenamedTargetTableMapping() {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src"))
            .thenReturn(Optional.of(datasource("src", "jdbc:mysql://localhost:3306/src", "src_schema")));
        when(dataSourceService.findOne("tgt"))
            .thenReturn(Optional.of(datasource("tgt", "jdbc:mysql://localhost:3306/tgt", "tgt_schema")));

        DataSyncService service = new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );

        DataSyncDTO dataSyncDTO = new DataSyncDTO();
        dataSyncDTO.setSource("src");
        dataSyncDTO.setTarget("tgt");
        dataSyncDTO.setType("FULL_SYNC");
        dataSyncDTO.setSelectedTables(
            List.of(
                table("orders", "orders_new", "src_schema", "tgt_schema"),
                table("users", "users", "src_schema", "tgt_schema")
            )
        );

        JSONObject jobJson = JSONUtil.parseObj(service.generateETLJobJson(dataSyncDTO));
        JSONArray units = jobJson.getJSONArray("units");
        JSONObject output = units.getJSONObject(1);

        // 目标表重命名需要随任务下发给 StreamJdbcOutput，否则数据仍会写入源表名
        assertThat(output.getStr(".name")).isEqualTo("StreamJdbcOutput");
        assertThat(output.getStr("table")).isEmpty();
        java.util.Map<String, Object> tableMapping = output.getJSONObject("tableMapping");
        assertThat(tableMapping).containsEntry("orders", "orders_new").doesNotContainKey("users");
    }

    @Test
    void generateETLJobJsonAppliesNamingStrategyToTargetTables() {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src"))
            .thenReturn(Optional.of(datasource("src", "jdbc:mysql://localhost:3306/src", "src_schema")));
        when(dataSourceService.findOne("tgt"))
            .thenReturn(Optional.of(datasource("tgt", "jdbc:mysql://localhost:3306/tgt", "tgt_schema")));

        DataSyncService service = new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );

        DataSyncDTO dataSyncDTO = new DataSyncDTO();
        dataSyncDTO.setSource("src");
        dataSyncDTO.setTarget("tgt");
        dataSyncDTO.setType("FULL_SYNC");
        dataSyncDTO.setNamingStrategy("UPPER");
        dataSyncDTO.setSelectedTables(
            List.of(
                table("orders", "orders_new", "src_schema", "tgt_schema"),
                table("users", "users", "src_schema", "tgt_schema")
            )
        );

        JSONObject jobJson = JSONUtil.parseObj(service.generateETLJobJson(dataSyncDTO));
        JSONObject output = jobJson.getJSONArray("units").getJSONObject(1);

        assertThat(output.getStr("namingStrategy")).isEqualTo("UPPER");
        java.util.Map<String, Object> tableMapping = output.getJSONObject("tableMapping");
        assertThat(tableMapping).containsEntry("orders", "ORDERS_NEW").containsEntry("users", "USERS");
    }

    @Test
    void generateETLJobJsonKeepsManualMixedCaseTargetWhenStrategyIsSource() {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src"))
            .thenReturn(Optional.of(datasource("src", "jdbc:mysql://localhost:3306/src", "src_schema")));
        when(dataSourceService.findOne("tgt"))
            .thenReturn(Optional.of(datasource("tgt", "jdbc:mysql://localhost:3306/tgt", "tgt_schema")));

        DataSyncService service = new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );

        DataSyncDTO dataSyncDTO = new DataSyncDTO();
        dataSyncDTO.setSource("src");
        dataSyncDTO.setTarget("tgt");
        dataSyncDTO.setType("FULL_SYNC");
        dataSyncDTO.setNamingStrategy("SOURCE");
        dataSyncDTO.setSelectedTables(List.of(table("order_detail", "OrderDetailTarget", "src_schema", "tgt_schema")));

        JSONObject output = JSONUtil
            .parseObj(service.generateETLJobJson(dataSyncDTO))
            .getJSONArray("units")
            .getJSONObject(1);

        assertThat(output.getStr("namingStrategy")).isEqualTo("SOURCE");
        java.util.Map<String, Object> tableMapping = output.getJSONObject("tableMapping");
        // SOURCE 策略下手工输入的目标表名必须按原大小写下发，不能被转成小写
        assertThat(tableMapping).containsEntry("order_detail", "OrderDetailTarget");
    }

    @Test
    void generateETLJobJsonKeepsPerTableFieldMapping() {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src"))
            .thenReturn(Optional.of(datasource("src", "jdbc:mysql://localhost:3306/src", "src_schema")));
        when(dataSourceService.findOne("tgt"))
            .thenReturn(Optional.of(datasource("tgt", "jdbc:mysql://localhost:3306/tgt", "tgt_schema")));

        DataSyncService service = new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );

        DataSyncTableConfigDTO orders = table("orders", "orders_new", "src_schema", "tgt_schema");
        orders.setColumeConfig("{\"fieldMapping\":[{\"source\":\"id\",\"target\":\"order_id\"}],\"dbOptions\":{\"doris.buckets\":\"8\"}}");
        DataSyncDTO dataSyncDTO = new DataSyncDTO();
        dataSyncDTO.setSource("src");
        dataSyncDTO.setTarget("tgt");
        dataSyncDTO.setType("FULL_SYNC");
        dataSyncDTO.setSelectedTables(List.of(orders));

        JSONObject jobJson = JSONUtil.parseObj(service.generateETLJobJson(dataSyncDTO));
        JSONObject output = jobJson.getJSONArray("units").getJSONObject(1);
        JSONObject tableHeaderMap = output.getJSONObject("tableHeaderMap");
        assertThat((java.util.Map<String, Object>) tableHeaderMap).containsKey("orders");
        assertThat(tableHeaderMap.getJSONArray("orders").getJSONObject(0).getStr("source")).isEqualTo("id");
        assertThat(tableHeaderMap.getJSONArray("orders").getJSONObject(0).getStr("target")).isEqualTo("order_id");
    }

    @Test
    void generateETLJobJsonPassesReadAndWriteParallelismSeparately() {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src"))
            .thenReturn(Optional.of(datasource("src", "jdbc:mysql://localhost:3306/src", "src_schema")));
        when(dataSourceService.findOne("tgt"))
            .thenReturn(Optional.of(datasource("tgt", "jdbc:mysql://localhost:3306/tgt", "tgt_schema")));

        DataSyncService service = new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );

        DataSyncDTO dataSyncDTO = new DataSyncDTO();
        dataSyncDTO.setSource("src");
        dataSyncDTO.setTarget("tgt");
        dataSyncDTO.setType("FULL_SYNC");
        dataSyncDTO.setReadParallelism(4);
        dataSyncDTO.setWriteParallelism(8);
        dataSyncDTO.setSelectedTables(List.of(table("orders", "orders", "src_schema", "tgt_schema")));

        JSONArray units = JSONUtil.parseObj(service.generateETLJobJson(dataSyncDTO)).getJSONArray("units");

        // 源端按主键分区并发读取，目标端使用独立的写入并发数
        assertThat(units.getJSONObject(0).getStr("parallelism")).isEqualTo("4");
        assertThat(units.getJSONObject(1).getStr("parallelism")).isEqualTo("8");
    }

    @Test
    void generateETLJobJsonFallsBackToOneWhenParallelismMissing() {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src"))
            .thenReturn(Optional.of(datasource("src", "jdbc:mysql://localhost:3306/src", "src_schema")));
        when(dataSourceService.findOne("tgt"))
            .thenReturn(Optional.of(datasource("tgt", "jdbc:mysql://localhost:3306/tgt", "tgt_schema")));

        DataSyncService service = new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );

        DataSyncDTO dataSyncDTO = new DataSyncDTO();
        dataSyncDTO.setSource("src");
        dataSyncDTO.setTarget("tgt");
        dataSyncDTO.setType("FULL_SYNC");
        dataSyncDTO.setSelectedTables(List.of(table("orders", "orders", "src_schema", "tgt_schema")));

        JSONArray units = JSONUtil.parseObj(service.generateETLJobJson(dataSyncDTO)).getJSONArray("units");

        // 历史任务未配置并发数时保持单线程行为
        assertThat(units.getJSONObject(0).getStr("parallelism")).isEqualTo("1");
        assertThat(units.getJSONObject(1).getStr("parallelism")).isEqualTo("1");
    }

    @Test
    void generateETLJobJsonPassesPerTablePartitionColumn() {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src"))
            .thenReturn(Optional.of(datasource("src", "jdbc:mysql://localhost:3306/src", "src_schema")));
        when(dataSourceService.findOne("tgt"))
            .thenReturn(Optional.of(datasource("tgt", "jdbc:mysql://localhost:3306/tgt", "tgt_schema")));

        DataSyncService service = new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );

        DataSyncTableConfigDTO orders = table("orders", "orders", "src_schema", "tgt_schema");
        orders.setColumeConfig("{\"partitionColumn\":\"update_time\"}");
        DataSyncTableConfigDTO users = table("users", "users", "src_schema", "tgt_schema");
        DataSyncDTO dataSyncDTO = new DataSyncDTO();
        dataSyncDTO.setSource("src");
        dataSyncDTO.setTarget("tgt");
        dataSyncDTO.setType("FULL_SYNC");
        dataSyncDTO.setSelectedTables(List.of(orders, users));

        JSONObject input = JSONUtil.parseObj(service.generateETLJobJson(dataSyncDTO)).getJSONArray("units").getJSONObject(0);

        java.util.Map<String, Object> partitionColumn = input.getJSONObject("partitionColumn");
        assertThat(partitionColumn).containsEntry("orders", "update_time").doesNotContainKey("users");
    }

    @Test
    void omitsPartitionColumnWhenNotConfigured() {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src"))
            .thenReturn(Optional.of(datasource("src", "jdbc:mysql://localhost:3306/src", "src_schema")));
        when(dataSourceService.findOne("tgt"))
            .thenReturn(Optional.of(datasource("tgt", "jdbc:mysql://localhost:3306/tgt", "tgt_schema")));

        DataSyncService service = new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );

        DataSyncDTO dataSyncDTO = new DataSyncDTO();
        dataSyncDTO.setSource("src");
        dataSyncDTO.setTarget("tgt");
        dataSyncDTO.setType("FULL_SYNC");
        dataSyncDTO.setSelectedTables(List.of(table("orders", "orders", "src_schema", "tgt_schema")));

        JSONObject input = JSONUtil.parseObj(service.generateETLJobJson(dataSyncDTO)).getJSONArray("units").getJSONObject(0);

        assertThat(input.containsKey("partitionColumn")).isFalse();
    }

    @Test
    void extractsPartitionColumnFromTableConfig() {
        assertThat(DataSyncService.extractPartitionColumn("{\"partitionColumn\":\" update_time \"}")).isEqualTo("update_time");
        assertThat(DataSyncService.extractPartitionColumn("{\"fieldMapping\":[]}")).isNull();
        assertThat(DataSyncService.extractPartitionColumn(null)).isNull();
        assertThat(DataSyncService.extractPartitionColumn("not-json")).isNull();
    }

    @Test
    void extractsDbOptionsFromTableConfig() {
        java.util.Map<String, String> options = DataSyncService.extractDbOptions(
            "{\"fieldMapping\":[],\"dbOptions\":{\"doris.buckets\":\"8\",\"doris.tableModel\":\"UNIQUE\"}}"
        );
        assertThat(options).containsEntry("doris.buckets", "8").containsEntry("doris.tableModel", "UNIQUE");
        assertThat(DataSyncService.extractDbOptions(null)).isEmpty();
        assertThat(DataSyncService.extractDbOptions("not-json")).isEmpty();
    }

    @Test
    void resolvesTargetCatalogForDuckLakeDdl() {
        assertThat(DataSyncService.resolveTargetCatalog("DUCKLAKE", false)).isEqualTo("ducklake");
        assertThat(DataSyncService.resolveTargetCatalog("ducklake", false)).isEqualTo("ducklake");
        assertThat(DataSyncService.resolveTargetCatalog("MYSQL", false)).isNull();
        assertThat(DataSyncService.resolveTargetCatalog("DUCKLAKE", true)).isEqualTo("quack");
    }

    @Test
    void updateClearsStaleTableConfigIdsBeforeRecreating() {
        DataSyncRepository dataSyncRepository = mock(DataSyncRepository.class);
        DataSyncTableConfigRepository tableConfigRepository = mock(DataSyncTableConfigRepository.class);
        DataSyncTableConfigMapper tableConfigMapper = mock(DataSyncTableConfigMapper.class);
        DataSyncMapper dataSyncMapper = mock(DataSyncMapper.class);

        DataSync dataSync = new DataSync();
        dataSync.setId("sync-1");
        DataSyncDTO dataSyncDTO = new DataSyncDTO();
        dataSyncDTO.setId("sync-1");
        DataSyncTableConfigDTO table = table("orders", "orders", "src_schema", "tgt_schema");
        table.setId("stale-id");
        dataSyncDTO.setSelectedTables(new ArrayList<>(List.of(table)));

        when(dataSyncMapper.toEntity(any(DataSyncDTO.class))).thenReturn(dataSync);
        when(dataSyncRepository.save(any(DataSync.class))).thenReturn(dataSync);
        when(dataSyncMapper.toDto(any(DataSync.class))).thenReturn(new DataSyncDTO());
        when(tableConfigMapper.toEntity(anyList())).thenReturn(List.of(new DataSyncTableConfig()));
        when(tableConfigMapper.toDto(anyList())).thenReturn(List.of());
        when(tableConfigRepository.saveAll(anyList())).thenReturn(List.of());

        new DataSyncService(
            dataSyncRepository,
            mock(DataSourceService.class),
            tableConfigMapper,
            dataSyncMapper,
            tableConfigRepository,
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        ).update(dataSyncDTO);

        // 先删后建后旧主键已不存在，继续携带会让 saveAll 走 merge 并抛出 StaleObjectStateException
        assertThat(table.getId()).isNull();
        assertThat(table.getSyncTask()).isEqualTo("sync-1");
        verify(tableConfigRepository).deleteAllBySyncTask("sync-1");
    }

    @Test
    void onlineRegistersJobWithValidatedCron() {
        DataSyncRepository repository = mock(DataSyncRepository.class);
        DataSyncTableConfigRepository tableConfigRepository = mock(DataSyncTableConfigRepository.class);
        DataSyncTableConfigMapper tableConfigMapper = mock(DataSyncTableConfigMapper.class);
        DataSyncMapper mapper = mock(DataSyncMapper.class);
        JobService jobService = mock(JobService.class);

        DataSync dataSync = new DataSync();
        dataSync.setId("sync-1");
        dataSync.setType("FULL_SYNC");
        dataSync.setJobCode("job-1");
        dataSync.setStatus(TaskConstants.TASK_STATUS_OFFLINE);
        Job job = new Job();
        job.setId("job-1");

        when(repository.findById("sync-1")).thenReturn(Optional.of(dataSync));
        when(repository.save(any(DataSync.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(jobService.findOneJob("job-1")).thenReturn(Optional.of(job));
        when(jobService.save(any(Job.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(mapper.toDto(any(DataSync.class))).thenAnswer(invocation -> {
            DataSync entity = invocation.getArgument(0);
            DataSyncDTO dto = new DataSyncDTO();
            dto.setId(entity.getId());
            dto.setCron(entity.getCron());
            dto.setStatus(entity.getStatus());
            return dto;
        });
        when(tableConfigMapper.toDto(anyList())).thenReturn(List.of());

        DataSyncService service = new DataSyncService(
            repository,
            mock(DataSourceService.class),
            tableConfigMapper,
            mapper,
            tableConfigRepository,
            jobService,
            mock(MaterializeOptionsService.class)
        );

        DataSyncDTO result = service.online("sync-1", " 0 0 2 * * ? ");

        assertThat(result.getStatus()).isEqualTo(TaskConstants.TASK_STATUS_ONLINE);
        assertThat(result.getCron()).isEqualTo("0 0 2 * * ?");
        assertThat(job.getCron()).isEqualTo("0 0 2 * * ?");
        assertThat(job.getStatus()).isEqualTo(TaskConstants.TASK_STATUS_ONLINE);
        verify(jobService).online(job, false);
    }

    @Test
    void onlineRejectsInvalidCronAndSchemaOnlyTask() {
        DataSyncRepository repository = mock(DataSyncRepository.class);
        DataSync dataSync = new DataSync();
        dataSync.setId("sync-1");
        dataSync.setType("FULL_SYNC");
        when(repository.findById("sync-1")).thenReturn(Optional.of(dataSync));

        DataSyncService service = new DataSyncService(
            repository,
            mock(DataSourceService.class),
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.online("sync-1", "")).isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> service.online("sync-1", "not-a-cron"))
            .isInstanceOf(IllegalArgumentException.class);

        dataSync.setType("SCHEMA_ONLY");
        org.assertj.core.api.Assertions
            .assertThatThrownBy(() -> service.online("sync-1", "0 0 2 * * ?"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void offlineCancelsScheduledJob() {
        DataSyncRepository repository = mock(DataSyncRepository.class);
        DataSyncTableConfigMapper tableConfigMapper = mock(DataSyncTableConfigMapper.class);
        DataSyncMapper mapper = mock(DataSyncMapper.class);
        JobService jobService = mock(JobService.class);

        DataSync dataSync = new DataSync();
        dataSync.setId("sync-1");
        dataSync.setJobCode("job-1");
        dataSync.setStatus(TaskConstants.TASK_STATUS_ONLINE);
        Job job = new Job();
        job.setId("job-1");
        job.setStatus(TaskConstants.TASK_STATUS_ONLINE);

        when(repository.findById("sync-1")).thenReturn(Optional.of(dataSync));
        when(repository.save(any(DataSync.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(jobService.findOneJob("job-1")).thenReturn(Optional.of(job));
        when(mapper.toDto(any(DataSync.class))).thenAnswer(invocation -> {
            DataSync entity = invocation.getArgument(0);
            DataSyncDTO dto = new DataSyncDTO();
            dto.setId(entity.getId());
            dto.setStatus(entity.getStatus());
            return dto;
        });
        when(tableConfigMapper.toDto(anyList())).thenReturn(List.of());

        DataSyncService service = new DataSyncService(
            repository,
            mock(DataSourceService.class),
            tableConfigMapper,
            mapper,
            mock(DataSyncTableConfigRepository.class),
            jobService,
            mock(MaterializeOptionsService.class)
        );

        DataSyncDTO result = service.offline("sync-1");

        assertThat(result.getStatus()).isEqualTo(TaskConstants.TASK_STATUS_OFFLINE);
        verify(jobService).offline(job);
    }

    private static DataSourceDTO datasource(String id, String url, String schemaName) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setId(id);
        dto.setType("mysql");
        dto.setUrl(url);
        dto.setSchemaName(schemaName);
        return dto;
    }

    private static DataSyncTableConfigDTO table(String srcTable, String desTable, String srcSchema, String desSchema) {
        DataSyncTableConfigDTO dto = new DataSyncTableConfigDTO();
        dto.setSrcTableName(srcTable);
        dto.setDesTableName(desTable);
        dto.setSrcSchemaName(srcSchema);
        dto.setDesSchemaName(desSchema);
        return dto;
    }
}
