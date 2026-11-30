package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.data.datafusion.repository.DataSyncRepository;
import com.data.datafusion.repository.DataSyncTableConfigRepository;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.DataSyncDTO;
import com.data.datafusion.service.dto.DataSyncTableConfigDTO;
import com.data.datafusion.service.mapper.DataSyncMapper;
import com.data.datafusion.service.mapper.DataSyncTableConfigMapper;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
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
