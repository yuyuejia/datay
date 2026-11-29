package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MaterializeFieldDTO;
import com.data.datafusion.service.dto.MaterializeOptionDTO;
import com.data.datafusion.service.dto.MaterializeRequestDTO;
import com.data.datafusion.service.dto.MaterializeResponseDTO;
import com.data.datafusion.service.materialize.ClickHouseMaterializeOptions;
import com.data.datafusion.service.materialize.DorisMaterializeOptions;
import com.data.datafusion.service.materialize.DuckLakeMaterializeOptions;
import com.data.datafusion.service.materialize.GreenplumMaterializeOptions;
import com.data.datafusion.service.materialize.MaterializeOptionsProvider;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import com.data.datafusion.service.materialize.YmatrixMaterializeOptions;
import com.data.job.DatasourceInfo;
import com.data.metadata.impl.ClickHouseConverter;
import com.data.metadata.impl.DuckLakeConverter;
import com.data.metadata.impl.GreenplumConverter;
import com.data.metadata.impl.YmatrixConverter;
import com.data.metadata.util.DBUtils;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * ClickHouse / Greenplum / DuckLake 物化高级配置的 Service 层验证。
 */
class ExtendedMaterializeOptionsTest {

    private final DataSourceService dataSourceService = mock(DataSourceService.class);
    private final ClickHouseMaterializeOptions clickHouseOptions = new ClickHouseMaterializeOptions();
    private final GreenplumMaterializeOptions greenplumOptions = new GreenplumMaterializeOptions();
    private final DuckLakeMaterializeOptions duckLakeOptions = new DuckLakeMaterializeOptions();
    private final YmatrixMaterializeOptions ymatrixOptions = new YmatrixMaterializeOptions();
    private final MaterializeOptionsService optionsService = new MaterializeOptionsService(
        List.of(
            new DorisMaterializeOptions(),
            clickHouseOptions,
            greenplumOptions,
            duckLakeOptions,
            ymatrixOptions
        )
    );
    private final DataModelMaterializeService service = new DataModelMaterializeService(dataSourceService, optionsService);

    @Test
    void clickHouseOptionsAreAppliedToDdl() {
        stub("ds-ch", "CLICKHOUSE", "jdbc:clickhouse://127.0.0.1:8123/default");
        MaterializeRequestDTO request = request("ds-ch", "events");
        request.setFields(List.of(field("id", "UInt64", true), field("dt", "DateTime", false), field("ver", "UInt64", false)));
        Map<String, String> dbOptions = new LinkedHashMap<>();
        dbOptions.put(ClickHouseConverter.OPTION_ENGINE, " rePlacingMergeTree ");
        dbOptions.put(ClickHouseConverter.OPTION_ENGINE_ARGS, "ver");
        dbOptions.put(ClickHouseConverter.OPTION_ON_CLUSTER, "cluster_a");
        dbOptions.put(ClickHouseConverter.OPTION_PARTITION_BY, "toYYYYMM(dt)");
        dbOptions.put(ClickHouseConverter.OPTION_PRIMARY_KEY, "dt,id");
        dbOptions.put(ClickHouseConverter.OPTION_ORDER_BY, "dt,id");
        dbOptions.put(ClickHouseConverter.OPTION_SAMPLE_BY, "id");
        dbOptions.put(ClickHouseConverter.OPTION_TTL, "dt + INTERVAL 30 DAY");
        dbOptions.put(ClickHouseConverter.OPTION_SETTINGS, "index_granularity = 8192\nmax_partitions_to_read = 100");
        request.setDbOptions(dbOptions);

        MaterializeResponseDTO response = service.generateDDL(request);

        assertThat(response.isSuccess()).as(response.getMessage()).isTrue();
        assertThat(response.getDdl()).contains("ON CLUSTER cluster_a");
        assertThat(response.getDdl()).contains("ENGINE = ReplacingMergeTree(ver)");
        assertThat(response.getDdl()).contains("PARTITION BY toYYYYMM(dt)");
        assertThat(response.getDdl()).contains("PRIMARY KEY (`dt`, `id`)");
        assertThat(response.getDdl()).contains("ORDER BY (`dt`, `id`)");
        assertThat(response.getDdl()).contains("SAMPLE BY `id`");
        assertThat(response.getDdl()).contains("TTL dt + INTERVAL 30 DAY");
        assertThat(response.getDdl()).contains("SETTINGS index_granularity = 8192, max_partitions_to_read = 100");
    }

    @Test
    void clickHouseNullableFlagIsAppliedToDdl() {
        stub("ds-ch", "CLICKHOUSE", "jdbc:clickhouse://127.0.0.1:8123/default");
        MaterializeRequestDTO request = request("ds-ch", "events");
        MaterializeFieldDTO dt = field("dt", "DateTime", false);
        dt.setIsNullable(false);
        request.setFields(List.of(field("id", "UInt64", true), dt));

        MaterializeResponseDTO response = service.generateDDL(request);

        assertThat(response.isSuccess()).as(response.getMessage()).isTrue();
        assertThat(response.getDdl()).contains("`dt` DateTime");
        assertThat(response.getDdl()).doesNotContain("Nullable(DateTime)");
    }

    @Test
    void greenplumOptionsAreAppliedToDdl() {
        stub("ds-gp", "GREENPLUM", "jdbc:postgresql://127.0.0.1:5432/dw");
        MaterializeRequestDTO request = request("ds-gp", "orders");
        MaterializeFieldDTO amount = field("amount", "DECIMAL", false);
        amount.setFieldPrecision(18);
        amount.setFieldScale(2);
        request.setFields(List.of(field("id", "BIGINT", true), field("region_id", "BIGINT", false), amount));
        Map<String, String> dbOptions = new LinkedHashMap<>();
        dbOptions.put(GreenplumConverter.OPTION_DISTRIBUTION_POLICY, "hash");
        dbOptions.put(GreenplumConverter.OPTION_DISTRIBUTION_COLUMNS, "region_id,id");
        dbOptions.put(GreenplumConverter.OPTION_STORAGE_MODE, "ao_column");
        dbOptions.put(GreenplumConverter.OPTION_COMPRESS_TYPE, "zstd");
        dbOptions.put(GreenplumConverter.OPTION_COMPRESS_LEVEL, "5");
        dbOptions.put(GreenplumConverter.OPTION_BLOCK_SIZE, "65536");
        request.setDbOptions(dbOptions);

        MaterializeResponseDTO response = service.generateDDL(request);

        assertThat(response.isSuccess()).as(response.getMessage()).isTrue();
        assertThat(response.getDdl()).contains(
            "WITH (appendoptimized=true, orientation=column, compresstype=ZSTD, compresslevel=5, blocksize=65536)"
        );
        assertThat(response.getDdl()).contains("DISTRIBUTED BY (\"region_id\", \"id\")");
    }

    @Test
    void duckLakeOptionsAreAppliedToDdl() {
        stub("ds-dl", "DUCKLAKE", "ducklake:/tmp/datay-it.ducklake");
        MaterializeRequestDTO request = request("ds-dl", "events");
        request.setFields(List.of(field("id", "BIGINT", false), field("payload", "VARCHAR", false)));
        Map<String, String> dbOptions = new LinkedHashMap<>();
        dbOptions.put(DuckLakeConverter.OPTION_PARQUET_COMPRESSION, " ZSTD ");
        dbOptions.put(DuckLakeConverter.OPTION_PARQUET_COMPRESSION_LEVEL, "5");
        dbOptions.put(DuckLakeConverter.OPTION_PARQUET_ROW_GROUP_SIZE, "1000");
        dbOptions.put(DuckLakeConverter.OPTION_TARGET_FILE_SIZE, "512MB");
        dbOptions.put(DuckLakeConverter.OPTION_DATA_INLINING_ROW_LIMIT, "0");
        dbOptions.put(DuckLakeConverter.OPTION_SORT_ON_INSERT, " TRUE ");
        dbOptions.put(DuckLakeConverter.OPTION_AUTO_COMPACT, "false");
        dbOptions.put(DuckLakeConverter.OPTION_HIVE_FILE_PATTERN, "false");
        request.setDbOptions(dbOptions);

        MaterializeResponseDTO response = service.generateDDL(request);

        assertThat(response.isSuccess()).as(response.getMessage()).isTrue();
        assertThat(response.getDdl()).startsWith("CREATE TABLE ducklake.dw.events");
        assertThat(response.getDdl())
            .contains("CALL ducklake.set_option('parquet_compression', 'zstd', schema => 'dw', table_name => 'events')");
        assertThat(response.getDdl())
            .contains("CALL ducklake.set_option('parquet_compression_level', 5, schema => 'dw', table_name => 'events')");
        assertThat(response.getDdl())
            .contains("CALL ducklake.set_option('parquet_row_group_size', 1000, schema => 'dw', table_name => 'events')");
        assertThat(response.getDdl())
            .contains("CALL ducklake.set_option('target_file_size', '512MB', schema => 'dw', table_name => 'events')");
        assertThat(response.getDdl())
            .contains("CALL ducklake.set_option('data_inlining_row_limit', 0, schema => 'dw', table_name => 'events')");
        assertThat(response.getDdl())
            .contains("CALL ducklake.set_option('sort_on_insert', true, schema => 'dw', table_name => 'events')");
        assertThat(response.getDdl())
            .contains("CALL ducklake.set_option('auto_compact', false, schema => 'dw', table_name => 'events')");
        assertThat(response.getDdl())
            .contains("CALL ducklake.set_option('hive_file_pattern', false, schema => 'dw', table_name => 'events')");
    }

    @Test
    void descriptorsCoverDialectOptions() {
        assertDescriptorKeys(
            clickHouseOptions,
            ClickHouseConverter.OPTION_ENGINE,
            ClickHouseConverter.OPTION_ENGINE_ARGS,
            ClickHouseConverter.OPTION_ON_CLUSTER,
            ClickHouseConverter.OPTION_ORDER_BY,
            ClickHouseConverter.OPTION_PRIMARY_KEY,
            ClickHouseConverter.OPTION_PARTITION_BY,
            ClickHouseConverter.OPTION_SAMPLE_BY,
            ClickHouseConverter.OPTION_TTL,
            ClickHouseConverter.OPTION_SETTINGS
        );
        assertDescriptorKeys(
            greenplumOptions,
            GreenplumConverter.OPTION_DISTRIBUTION_POLICY,
            GreenplumConverter.OPTION_DISTRIBUTION_COLUMNS,
            GreenplumConverter.OPTION_STORAGE_MODE,
            GreenplumConverter.OPTION_COMPRESS_TYPE,
            GreenplumConverter.OPTION_COMPRESS_LEVEL,
            GreenplumConverter.OPTION_BLOCK_SIZE
        );
        assertDescriptorKeys(
            duckLakeOptions,
            DuckLakeConverter.OPTION_PARQUET_COMPRESSION,
            DuckLakeConverter.OPTION_PARQUET_COMPRESSION_LEVEL,
            DuckLakeConverter.OPTION_PARQUET_ROW_GROUP_SIZE,
            DuckLakeConverter.OPTION_TARGET_FILE_SIZE,
            DuckLakeConverter.OPTION_DATA_INLINING_ROW_LIMIT,
            DuckLakeConverter.OPTION_SORT_ON_INSERT,
            DuckLakeConverter.OPTION_PER_THREAD_OUTPUT,
            DuckLakeConverter.OPTION_AUTO_COMPACT,
            DuckLakeConverter.OPTION_HIVE_FILE_PATTERN
        );
        assertDescriptorKeys(
            ymatrixOptions,
            YmatrixConverter.OPTION_STORAGE_ENGINE,
            YmatrixConverter.OPTION_ORDER_BY,
            YmatrixConverter.OPTION_UNIQUE_MODE,
            YmatrixConverter.OPTION_DISTRIBUTION_POLICY,
            YmatrixConverter.OPTION_DISTRIBUTION_COLUMNS,
            YmatrixConverter.OPTION_COMPRESSION_TYPE,
            YmatrixConverter.OPTION_COMPRESSION_LEVEL,
            YmatrixConverter.OPTION_AUTO_MODE,
            YmatrixConverter.OPTION_COMPRESS_THRESHOLD,
            YmatrixConverter.OPTION_ENCODE_CHAIN,
            YmatrixConverter.OPTION_ROWSTORE_SIZE,
            YmatrixConverter.OPTION_PREFER_LOAD_MODE,
            YmatrixConverter.OPTION_LEVEL_SIZE_AMPLIFIER,
            YmatrixConverter.OPTION_NBUCKETS,
            YmatrixConverter.OPTION_EXTRA_MARS3_OPTIONS
        );
        assertThat(optionsService.supports("CLICKHOUSE")).isTrue();
        assertThat(optionsService.supports("GREENPLUM")).isTrue();
        assertThat(optionsService.supports("DUCKLAKE")).isTrue();
        assertThat(optionsService.supports("YMATRIX")).isTrue();
        assertThat(optionsService.supports("mysql")).isFalse();
    }

    @Test
    void ymatrixOptionsAreAppliedToDdl() {
        stub("ds-ym", "YMATRIX", "jdbc:postgresql://127.0.0.1:5432/dw");
        MaterializeRequestDTO request = request("ds-ym", "metrics");
        request.setFields(
            List.of(field("id", "BIGINT", true), field("dev_id", "BIGINT", false), field("ts", "TIMESTAMP", false))
        );
        Map<String, String> dbOptions = new LinkedHashMap<>();
        dbOptions.put(YmatrixConverter.OPTION_STORAGE_ENGINE, "mars3");
        dbOptions.put(YmatrixConverter.OPTION_DISTRIBUTION_POLICY, "hash");
        dbOptions.put(YmatrixConverter.OPTION_DISTRIBUTION_COLUMNS, "dev_id");
        dbOptions.put(YmatrixConverter.OPTION_ORDER_BY, "ts,dev_id");
        dbOptions.put(YmatrixConverter.OPTION_COMPRESSION_TYPE, "zstd");
        dbOptions.put(YmatrixConverter.OPTION_COMPRESSION_LEVEL, "3");
        dbOptions.put(YmatrixConverter.OPTION_COMPRESS_THRESHOLD, "1200");
        dbOptions.put(YmatrixConverter.OPTION_UNIQUE_MODE, "true");
        dbOptions.put(YmatrixConverter.OPTION_ROWSTORE_SIZE, "64");
        dbOptions.put(YmatrixConverter.OPTION_PREFER_LOAD_MODE, "bulk");
        dbOptions.put(YmatrixConverter.OPTION_LEVEL_SIZE_AMPLIFIER, "8");
        dbOptions.put(YmatrixConverter.OPTION_NBUCKETS, "2");
        request.setDbOptions(dbOptions);

        MaterializeResponseDTO response = service.generateDDL(request);

        assertThat(response.isSuccess()).as(response.getMessage()).isTrue();
        assertThat(response.getDdl()).startsWith("CREATE TABLE dw.metrics");
        assertThat(response.getDdl()).doesNotContain("CREATE EXTENSION");
        assertThat(response.getDdl())
            .contains(
                "USING MARS3 WITH (compresstype=ZSTD, compresslevel=3, compress_threshold=1200, uniquemode=true, " +
                "mars3options='rowstore_size=64,prefer_load_mode=bulk,level_size_amplifier=8,nbuckets=2')"
            );
        assertThat(response.getDdl()).contains("DISTRIBUTED BY (\"dev_id\") ORDER BY (\"ts\", \"dev_id\")");
    }

    @Test
    void duckLakePostCreateStatementsAreExecuted() throws Exception {
        stub("ds-dl", "DUCKLAKE", "ducklake:/tmp/datay-it.ducklake");
        MaterializeRequestDTO request = request("ds-dl", "events");
        request.setFields(List.of(field("id", "BIGINT", false), field("payload", "VARCHAR", false)));
        Map<String, String> dbOptions = new LinkedHashMap<>();
        dbOptions.put(DuckLakeConverter.OPTION_PARQUET_COMPRESSION, "zstd");
        dbOptions.put(DuckLakeConverter.OPTION_SORT_ON_INSERT, "true");
        request.setDbOptions(dbOptions);

        try (MockedStatic<DBUtils> mocked = mockStatic(DBUtils.class)) {
            Connection connection = mock(Connection.class);
            List<String> executed = new ArrayList<>();
            mocked.when(() -> DBUtils.getDBType(anyString(), anyString())).thenReturn("ducklake");
            mocked.when(() -> DBUtils.getConnection(any(DatasourceInfo.class))).thenReturn(connection);
            mocked.when(() -> DBUtils.tableExists(any(Connection.class), any(), any(), any())).thenReturn(false);
            mocked
                .when(() -> DBUtils.execute(any(Connection.class), anyString()))
                .thenAnswer(invocation -> {
                    executed.add(invocation.getArgument(1));
                    return 1;
                });

            MaterializeResponseDTO response = service.materialize(request);

            assertThat(response.isSuccess()).as(response.getMessage()).isTrue();
            assertThat(executed).hasSize(3);
            assertThat(executed.get(0)).startsWith("CREATE TABLE ducklake.dw.events");
            assertThat(executed.get(1))
                .isEqualTo("CALL ducklake.set_option('parquet_compression', 'zstd', schema => 'dw', table_name => 'events')");
            assertThat(executed.get(2))
                .isEqualTo("CALL ducklake.set_option('sort_on_insert', true, schema => 'dw', table_name => 'events')");
        }
    }

    @Test
    void invalidExtendedOptionsAreReported() {
        stub("ds-ch", "CLICKHOUSE", "jdbc:clickhouse://127.0.0.1:8123/default");
        MaterializeRequestDTO clickHouse = request("ds-ch", "events");
        clickHouse.setFields(List.of(field("id", "UInt64", true)));
        clickHouse.setDbOptions(Map.of(ClickHouseConverter.OPTION_ENGINE, "Log"));
        assertThat(service.generateDDL(clickHouse).isSuccess()).isFalse();

        stub("ds-gp", "GREENPLUM", "jdbc:postgresql://127.0.0.1:5432/dw");
        MaterializeRequestDTO greenplum = request("ds-gp", "orders");
        greenplum.setFields(List.of(field("id", "BIGINT", true)));
        greenplum.setDbOptions(
            Map.of(
                GreenplumConverter.OPTION_STORAGE_MODE,
                "AO_ROW",
                GreenplumConverter.OPTION_COMPRESS_TYPE,
                "RLE_TYPE"
            )
        );
        MaterializeResponseDTO greenplumResponse = service.generateDDL(greenplum);
        assertThat(greenplumResponse.isSuccess()).isFalse();
        assertThat(greenplumResponse.getMessage()).contains("RLE_TYPE");

        stub("ds-dl", "DUCKLAKE", "ducklake:/tmp/datay-it.ducklake");
        MaterializeRequestDTO duckLake = request("ds-dl", "events");
        duckLake.setFields(List.of(field("id", "BIGINT", false)));
        duckLake.setDbOptions(Map.of(DuckLakeConverter.OPTION_PARQUET_COMPRESSION, "gzip2"));
        MaterializeResponseDTO duckLakeResponse = service.generateDDL(duckLake);
        assertThat(duckLakeResponse.isSuccess()).isFalse();
        assertThat(duckLakeResponse.getMessage()).contains("gzip2");
    }

    private void assertDescriptorKeys(MaterializeOptionsProvider provider, String... expectedKeys) {
        List<String> keys = provider.describe().stream().map(MaterializeOptionDTO::getKey).toList();
        assertThat(keys).containsExactlyInAnyOrder(expectedKeys);
        assertThat(provider.describe())
            .allSatisfy(option -> {
                assertThat(option.getLabel()).isNotBlank();
                assertThat(option.getType()).isIn("select", "fields", "text", "number", "textarea", "switch");
            });
    }

    private void stub(String id, String type, String url) {
        DataSourceDTO dataSource = new DataSourceDTO();
        dataSource.setId(id);
        dataSource.setType(type);
        dataSource.setUrl(url);
        when(dataSourceService.findOne(id)).thenReturn(Optional.of(dataSource));
    }

    private MaterializeRequestDTO request(String dataSourceId, String tableName) {
        MaterializeRequestDTO request = new MaterializeRequestDTO();
        request.setDataSourceId(dataSourceId);
        request.setSchemaName("dw");
        request.setTableName(tableName);
        return request;
    }

    private MaterializeFieldDTO field(String name, String physicalType, boolean primaryKey) {
        MaterializeFieldDTO field = new MaterializeFieldDTO();
        field.setFieldName(name);
        field.setLogicalType("STRING");
        field.setPhysicalType(physicalType);
        field.setIsPrimaryKey(primaryKey);
        return field;
    }
}
