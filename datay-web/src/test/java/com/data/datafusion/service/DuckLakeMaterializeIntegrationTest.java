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
import com.data.metadata.impl.DuckLakeConverter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 针对本地 DuckDB + ducklake 扩展的物化 DDL 集成测试。
 *
 * <p>默认跳过，设置 {@code DUCKLAKE_IT=true} 后执行。首次运行需要联网安装 ducklake 扩展。</p>
 */
@EnabledIfEnvironmentVariable(named = "DUCKLAKE_IT", matches = "true")
class DuckLakeMaterializeIntegrationTest {

    @Test
    void materializesAdvancedDuckLakeOptions() throws Exception {
        Path dir = Files.createTempDirectory("datay-ducklake-it");
        try (Connection connection = DriverManager.getConnection("jdbc:duckdb:"); Statement statement = connection.createStatement()) {
            statement.execute("INSTALL ducklake");
            statement.execute("LOAD ducklake");
            statement.execute(
                "ATTACH 'ducklake:" + dir.resolve("meta.ducklake") + "' AS ducklake (DATA_PATH '" + dir.resolve("data") + "')"
            );
            statement.execute("CREATE SCHEMA ducklake.dw");

            DataSourceDTO dataSource = new DataSourceDTO();
            dataSource.setId("ds-dl-it");
            dataSource.setType("DUCKLAKE");
            dataSource.setUrl("ducklake:" + dir.resolve("meta.ducklake"));
            DataSourceService dataSourceService = mock(DataSourceService.class);
            when(dataSourceService.findOne("ds-dl-it")).thenReturn(Optional.of(dataSource));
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
            request.setDataSourceId("ds-dl-it");
            request.setSchemaName("dw");
            request.setTableName("events");
            request.setFields(List.of(field("id", "BIGINT"), field("payload", "VARCHAR")));
            Map<String, String> dbOptions = new LinkedHashMap<>();
            dbOptions.put(DuckLakeConverter.OPTION_PARQUET_COMPRESSION, "zstd");
            dbOptions.put(DuckLakeConverter.OPTION_PARQUET_COMPRESSION_LEVEL, "5");
            dbOptions.put(DuckLakeConverter.OPTION_PARQUET_ROW_GROUP_SIZE, "1000");
            dbOptions.put(DuckLakeConverter.OPTION_TARGET_FILE_SIZE, "512MB");
            dbOptions.put(DuckLakeConverter.OPTION_DATA_INLINING_ROW_LIMIT, "0");
            dbOptions.put(DuckLakeConverter.OPTION_SORT_ON_INSERT, "true");
            dbOptions.put(DuckLakeConverter.OPTION_PER_THREAD_OUTPUT, "false");
            dbOptions.put(DuckLakeConverter.OPTION_AUTO_COMPACT, "false");
            dbOptions.put(DuckLakeConverter.OPTION_HIVE_FILE_PATTERN, "false");
            request.setDbOptions(dbOptions);

            MaterializeResponseDTO response = service.generateDDL(request);
            System.out.println("=== DUCKLAKE GENERATED SCRIPT ===");
            System.out.println(response.getDdl());
            assertThat(response.isSuccess()).as(response.getMessage()).isTrue();

            statement.execute(response.getDdl());

            Map<String, String> options = new LinkedHashMap<>();
            try (
                ResultSet resultSet = statement.executeQuery(
                    "SELECT option_name, value FROM ducklake.options() " +
                    "WHERE scope = 'TABLE' AND scope_entry = 'dw.events' ORDER BY option_name"
                )
            ) {
                while (resultSet.next()) {
                    options.put(resultSet.getString(1), resultSet.getString(2));
                }
            }
            System.out.println("=== DUCKLAKE TABLE OPTIONS ===");
            System.out.println(options);
            assertThat(options)
                .containsEntry("parquet_compression", "zstd")
                .containsEntry("parquet_compression_level", "5")
                .containsEntry("parquet_row_group_size", "1000")
                .containsEntry("target_file_size", "512000000")
                .containsEntry("data_inlining_row_limit", "0")
                .containsEntry("sort_on_insert", "true")
                .containsEntry("per_thread_output", "false")
                .containsEntry("auto_compact", "false")
                .containsEntry("hive_file_pattern", "false");

            statement.execute("INSERT INTO ducklake.dw.events VALUES (1, 'a')");
            try (ResultSet resultSet = statement.executeQuery("SELECT count(*) FROM ducklake.dw.events")) {
                resultSet.next();
                assertThat(resultSet.getLong(1)).isEqualTo(1L);
            }
        } finally {
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception ignored) {
                        // 临时目录清理失败不影响测试结果
                    }
                });
            }
        }
    }

    private MaterializeFieldDTO field(String name, String physicalType) {
        MaterializeFieldDTO field = new MaterializeFieldDTO();
        field.setFieldName(name);
        field.setLogicalType("STRING");
        field.setPhysicalType(physicalType);
        return field;
    }
}
