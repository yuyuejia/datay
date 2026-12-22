package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.job.DatasourceInfo;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DataSourceQueryServiceTest {

    @Test
    void toDatasourceInfoKeepsVersion() {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setType("INFLUXDB");
        dto.setVersion("3.x");
        dto.setUrl("http://localhost:8181");
        dto.setSchemaName("mydb");
        dto.setExtraParams(Map.of("influx.token", "tok"));

        DatasourceInfo info = DataSourceQueryService.toDatasourceInfo(dto);

        assertThat(info.getType()).isEqualTo("INFLUXDB");
        assertThat(info.getVersion()).isEqualTo("3.x");
        assertThat(info.getDbschema()).isEqualTo("mydb");
        assertThat(info.getExtraParams()).containsEntry("influx.token", "tok");
    }
}
