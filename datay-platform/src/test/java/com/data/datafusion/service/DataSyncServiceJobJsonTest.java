package com.data.datafusion.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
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

/**
 * 验证数据迁移任务生成 ETL Job 时，仅同步数据（DATA_ONLY）会关闭 StreamJdbcOutput 自动建表。
 */
class DataSyncServiceJobJsonTest {

    @Test
    void dataOnlyDisablesAutoCreateTable() {
        JSONObject output = generateOutput("DATA_ONLY");
        assertEquals("overwrite", output.getString("model"));
        assertFalse(output.getBoolean("createIfTableNotExists"));
    }

    @Test
    void fullSyncKeepsAutoCreateTableDefault() {
        JSONObject output = generateOutput("FULL_SYNC");
        assertEquals("overwrite", output.getString("model"));
        assertNull(output.get("createIfTableNotExists"));
    }

    private JSONObject generateOutput(String type) {
        DataSourceDTO source = datasource("src-mysql");
        DataSourceDTO target = datasource("tgt-mysql");
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src-mysql")).thenReturn(Optional.of(source));
        when(dataSourceService.findOne("tgt-mysql")).thenReturn(Optional.of(target));

        DataSyncService service = new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );

        DataSyncDTO sync = new DataSyncDTO();
        sync.setJobName("job-" + type);
        sync.setType(type);
        sync.setSource("src-mysql");
        sync.setTarget("tgt-mysql");
        DataSyncTableConfigDTO table = new DataSyncTableConfigDTO();
        table.setSrcSchemaName("src_db");
        table.setSrcTableName("t_order");
        table.setDesSchemaName("tgt_db");
        table.setDesTableName("t_order");
        List<DataSyncTableConfigDTO> tables = new ArrayList<>();
        tables.add(table);
        sync.setSelectedTables(tables);

        JSONArray units = JSONObject.parseObject(service.generateETLJobJson(sync)).getJSONArray("units");
        return units.getJSONObject(units.size() - 1);
    }

    private DataSourceDTO datasource(String id) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setId(id);
        dto.setName(id);
        dto.setType("MYSQL");
        dto.setUrl("jdbc:mysql://127.0.0.1:3306/test");
        dto.setUsername("root");
        dto.setPassword("root");
        return dto;
    }
}
