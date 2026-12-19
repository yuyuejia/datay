package com.data.datafusion.job.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.alibaba.fastjson2.JSONObject;
import com.data.datafusion.service.dto.DataSourceDTO;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SqlTaskContextAssemblerTest {

    @Test
    void keepsExtraParamsAndCustomDriverClassForGenericJdbc() {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setType("JDBC");
        dto.setUrl("jdbc:custom://localhost/db");
        dto.setUsername("user");
        dto.setPassword("secret");
        dto.setSchemaName("main");
        dto.setExtraParams(
            Map.of(
                "jdbc.driverClass",
                "com.example.Driver",
                "jdbc.driverJar",
                "drivers/jdbc/ds1/default/custom.jar",
                "jdbc.testQuery",
                "SELECT 1"
            )
        );

        JSONObject connection = SqlTaskContextAssembler.buildConnectionContext(dto, null);
        assertEquals("JDBC", connection.getString("type"));
        assertEquals("main", connection.getString("dbschema"));
        assertEquals("com.example.Driver", connection.getString("driver"));
        JSONObject extra = connection.getJSONObject("extraParams");
        assertEquals("com.example.Driver", extra.getString("jdbc.driverClass"));
        assertEquals("drivers/jdbc/ds1/default/custom.jar", extra.getString("jdbc.driverJar"));
        assertEquals("SELECT 1", extra.getString("jdbc.testQuery"));
    }

    @Test
    void explicitSchemaOverridesDataSourceSchema() {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setType("MYSQL");
        dto.setSchemaName("default_schema");
        JSONObject connection = SqlTaskContextAssembler.buildConnectionContext(dto, "task_schema");
        assertEquals("task_schema", connection.getString("dbschema"));
    }
}
