package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MaterializeFieldDTO;
import com.data.datafusion.service.dto.MaterializeRequestDTO;
import com.data.datafusion.service.dto.MaterializeResponseDTO;
import com.data.datafusion.service.materialize.ClickHouseMaterializeOptions;
import com.data.datafusion.service.materialize.DorisMaterializeOptions;
import com.data.datafusion.service.materialize.DuckLakeMaterializeOptions;
import com.data.datafusion.service.materialize.GreenplumMaterializeOptions;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import com.data.metadata.impl.ClickHouseConverter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 针对真实 ClickHouse 实例的物化 DDL 集成测试。
 *
 * <p>默认跳过，设置 {@code CLICKHOUSE_IT=true} 后执行，连接地址可用
 * {@code CLICKHOUSE_URL} 覆盖（默认 http://127.0.0.1:8123）。</p>
 */
@EnabledIfEnvironmentVariable(named = "CLICKHOUSE_IT", matches = "true")
class ClickHouseMaterializeIntegrationTest {

    private static final String URL = System.getenv().getOrDefault("CLICKHOUSE_URL", "http://127.0.0.1:8123");

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final DataSourceService dataSourceService = mock(DataSourceService.class);

    @Test
    void materializesAdvancedClickHouseOptions() throws Exception {
        DataSourceDTO dataSource = new DataSourceDTO();
        dataSource.setId("ds-ch-it");
        dataSource.setType("CLICKHOUSE");
        dataSource.setUrl("jdbc:clickhouse://127.0.0.1:8123/default");
        when(dataSourceService.findOne("ds-ch-it")).thenReturn(Optional.of(dataSource));

        MaterializeOptionsService optionsService = new MaterializeOptionsService(
            List.of(
                new DorisMaterializeOptions(),
                new ClickHouseMaterializeOptions(),
                new GreenplumMaterializeOptions(),
                new DuckLakeMaterializeOptions()
            )
        );
        DataModelMaterializeService service = new DataModelMaterializeService(dataSourceService, optionsService);

        MaterializeRequestDTO request = new MaterializeRequestDTO();
        request.setDataSourceId("ds-ch-it");
        request.setSchemaName("dw");
        request.setTableName("events");
        request.setFields(
            List.of(
                field("id", "UInt64", true, false),
                field("dt", "DateTime", true, false),
                field("ver", "UInt64", false, false)
            )
        );
        Map<String, String> dbOptions = new LinkedHashMap<>();
        dbOptions.put(ClickHouseConverter.OPTION_ENGINE, "ReplacingMergeTree");
        dbOptions.put(ClickHouseConverter.OPTION_ENGINE_ARGS, "ver");
        dbOptions.put(ClickHouseConverter.OPTION_PARTITION_BY, "toYYYYMM(dt)");
        dbOptions.put(ClickHouseConverter.OPTION_PRIMARY_KEY, "dt,id");
        dbOptions.put(ClickHouseConverter.OPTION_ORDER_BY, "dt,id");
        dbOptions.put(ClickHouseConverter.OPTION_SAMPLE_BY, "id");
        dbOptions.put(ClickHouseConverter.OPTION_TTL, "dt + INTERVAL 30 DAY");
        dbOptions.put(ClickHouseConverter.OPTION_SETTINGS, "index_granularity = 8192");
        request.setDbOptions(dbOptions);

        MaterializeResponseDTO response = service.generateDDL(request);
        System.out.println("=== CLICKHOUSE GENERATED DDL ===");
        System.out.println(response.getDdl());
        assertThat(response.isSuccess()).as(response.getMessage()).isTrue();

        post("CREATE DATABASE IF NOT EXISTS dw");
        post("DROP TABLE IF EXISTS dw.events");
        post(response.getDdl());

        String createTable = post("SHOW CREATE TABLE dw.events");
        System.out.println("=== CLICKHOUSE SHOW CREATE TABLE ===");
        System.out.println(createTable);
        String normalized = createTable.replaceAll("\\s+", " ").toLowerCase();
        assertThat(normalized).contains("engine = replacingmergetree(ver)");
        assertThat(normalized).contains("partition by toyyyymm(dt)");
        assertThat(normalized).contains("primary key");
        assertThat(normalized).contains("order by");
        assertThat(normalized).contains("sample by");
        assertThat(normalized).contains("ttl");
        assertThat(normalized).contains("index_granularity = 8192");

        post(
            "INSERT INTO dw.events (id, dt, ver) VALUES (1, '2030-01-01 00:00:00', 1), (1, '2030-01-01 00:00:00', 2)"
        );
        post("OPTIMIZE TABLE dw.events FINAL");
        assertThat(post("SELECT count() FROM dw.events FINAL").trim()).isEqualTo("1");
        assertThat(post("SELECT ver FROM dw.events FINAL").trim()).isEqualTo("2");

        post("DROP TABLE IF EXISTS dw.events");
    }

    private String post(String sql) throws Exception {
        HttpRequest request = HttpRequest
            .newBuilder(URI.create(URL + "/"))
            .header("Content-Type", "text/plain; charset=utf-8")
            .POST(HttpRequest.BodyPublishers.ofString(sql))
            .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("ClickHouse 请求失败: " + response.body());
        }
        return response.body();
    }

    private MaterializeFieldDTO field(String name, String physicalType, boolean primaryKey, boolean nullable) {
        MaterializeFieldDTO field = new MaterializeFieldDTO();
        field.setFieldName(name);
        field.setLogicalType("STRING");
        field.setPhysicalType(physicalType);
        field.setIsPrimaryKey(primaryKey);
        field.setIsNullable(nullable);
        return field;
    }
}
