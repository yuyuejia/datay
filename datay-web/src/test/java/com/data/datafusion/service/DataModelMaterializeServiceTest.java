package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import com.data.datafusion.service.materialize.DorisMaterializeOptions;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import com.data.job.DatasourceInfo;
import com.data.metadata.impl.DorisConverter;
import com.data.metadata.util.DBUtils;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class DataModelMaterializeServiceTest {

    private final DataSourceService dataSourceService = mock(DataSourceService.class);
    private final DorisMaterializeOptions dorisOptions = new DorisMaterializeOptions();
    private final MaterializeOptionsService optionsService = new MaterializeOptionsService(List.of(dorisOptions));
    private final DataModelMaterializeService service = new DataModelMaterializeService(dataSourceService, optionsService);

    @Test
    void appliesAllDorisOptionsToGeneratedDdl() {
        stubDataSource("ds-doris", "DORIS", "jdbc:mysql://127.0.0.1:9030/dw");

        MaterializeRequestDTO request = dummyRequest("ds-doris");
        Map<String, String> dbOptions = new LinkedHashMap<>();
        dbOptions.put(DorisConverter.OPTION_TABLE_MODEL, " unique ");
        dbOptions.put(DorisConverter.OPTION_KEY_COLUMNS, " date_key, region_id ");
        dbOptions.put(DorisConverter.OPTION_DISTRIBUTION_TYPE, " hash ");
        dbOptions.put(DorisConverter.OPTION_DISTRIBUTION_COLUMNS, " date_key, region_id ");
        dbOptions.put(DorisConverter.OPTION_BUCKETS, " 8 ");
        dbOptions.put(DorisConverter.OPTION_REPLICATION_NUM, " 3 ");
        dbOptions.put(DorisConverter.OPTION_STORAGE_MEDIUM, " hdd ");
        dbOptions.put(DorisConverter.OPTION_STORAGE_COOLDOWN_TIME, " 2027-01-01 00:00:00 ");
        dbOptions.put(DorisConverter.OPTION_COMPRESSION, " zstd ");
        dbOptions.put(DorisConverter.OPTION_MERGE_ON_WRITE, " TRUE ");
        dbOptions.put(DorisConverter.OPTION_LIGHT_SCHEMA_CHANGE, " false ");
        dbOptions.put(
            DorisConverter.OPTION_PARTITION_BY,
            " RANGE(`date_key`) (PARTITION p202401 VALUES LESS THAN (20240201)) "
        );
        dbOptions.put(DorisConverter.OPTION_EXTRA_PROPERTIES, "enable_profile = true\ncustom_prop = a\"b");
        request.setDbOptions(dbOptions);

        MaterializeResponseDTO response = service.generateDDL(request);

        assertThat(response.isSuccess()).isTrue();
        String ddl = response.getDdl();
        assertThat(ddl).contains("UNIQUE KEY (`date_key`, `region_id`)");
        assertThat(ddl).contains(
            "PARTITION BY RANGE(`date_key`) (PARTITION p202401 VALUES LESS THAN (20240201))"
        );
        assertThat(ddl.indexOf("PARTITION BY")).isLessThan(ddl.indexOf("DISTRIBUTED BY"));
        assertThat(ddl).contains("DISTRIBUTED BY HASH(date_key, region_id) BUCKETS 8");
        assertThat(ddl).contains("\"replication_num\" = \"3\"");
        assertThat(ddl).contains("\"storage_medium\" = \"HDD\"");
        assertThat(ddl).contains("\"storage_cooldown_time\" = \"2027-01-01 00:00:00\"");
        assertThat(ddl).contains("\"compression\" = \"ZSTD\"");
        assertThat(ddl).contains("\"enable_unique_key_merge_on_write\" = \"true\"");
        assertThat(ddl).contains("\"light_schema_change\" = \"false\"");
        assertThat(ddl).contains("\"enable_profile\" = \"true\"");
        assertThat(ddl).contains("\"custom_prop\" = \"a\\\"b\"");
    }

    @Test
    void materializeExecutesDdlWithAdvancedOptions() throws Exception {
        stubDataSource("ds-doris", "DORIS", "jdbc:mysql://127.0.0.1:9030/dw");
        MaterializeRequestDTO request = dummyRequest("ds-doris");
        Map<String, String> dbOptions = new LinkedHashMap<>();
        dbOptions.put(DorisConverter.OPTION_TABLE_MODEL, "UNIQUE");
        dbOptions.put(DorisConverter.OPTION_KEY_COLUMNS, "date_key");
        dbOptions.put(DorisConverter.OPTION_BUCKETS, "6");
        dbOptions.put(DorisConverter.OPTION_REPLICATION_NUM, "2");
        request.setDbOptions(dbOptions);

        try (MockedStatic<DBUtils> mocked = mockStatic(DBUtils.class)) {
            Connection connection = mock(Connection.class);
            List<String> executed = new ArrayList<>();
            mocked.when(() -> DBUtils.getDBType(anyString(), anyString())).thenReturn("doris");
            mocked.when(() -> DBUtils.getConnection(any(DatasourceInfo.class))).thenReturn(connection);
            mocked.when(() -> DBUtils.tableExists(any(Connection.class), any(), any(), any())).thenReturn(false);
            mocked
                .when(() -> DBUtils.execute(any(Connection.class), anyString()))
                .thenAnswer(invocation -> {
                    executed.add(invocation.getArgument(1));
                    return 1;
                });

            MaterializeResponseDTO response = service.materialize(request);

            assertThat(response.isSuccess()).isTrue();
            assertThat(executed).hasSize(1);
            assertThat(executed.get(0)).contains("UNIQUE KEY (`date_key`)");
            assertThat(executed.get(0)).contains("BUCKETS 6");
            assertThat(executed.get(0)).contains("\"replication_num\" = \"2\"");
        }
    }

    @Test
    void descriptorCoversAllConverterOptionsAndHasNoTableComment() {
        List<String> keys = dorisOptions.describe().stream().map(MaterializeOptionDTO::getKey).toList();

        assertThat(keys)
            .containsExactlyInAnyOrder(
                DorisConverter.OPTION_TABLE_MODEL,
                DorisConverter.OPTION_KEY_COLUMNS,
                DorisConverter.OPTION_DISTRIBUTION_TYPE,
                DorisConverter.OPTION_DISTRIBUTION_COLUMNS,
                DorisConverter.OPTION_BUCKETS,
                DorisConverter.OPTION_REPLICATION_NUM,
                DorisConverter.OPTION_STORAGE_MEDIUM,
                DorisConverter.OPTION_STORAGE_COOLDOWN_TIME,
                DorisConverter.OPTION_COMPRESSION,
                DorisConverter.OPTION_MERGE_ON_WRITE,
                DorisConverter.OPTION_LIGHT_SCHEMA_CHANGE,
                DorisConverter.OPTION_EXTRA_PROPERTIES,
                DorisConverter.OPTION_PARTITION_BY
            );
        assertThat(keys).doesNotContain("doris.tableComment");
        assertThat(dorisOptions.describe())
            .allSatisfy(option -> {
                assertThat(option.getLabel()).isNotBlank();
                assertThat(option.getType()).isIn("select", "fields", "text", "number", "textarea", "switch");
            });
    }

    @Test
    void materializeOptionsServiceOnlyDescribesSupportedDatabases() {
        assertThat(optionsService.supports("DORIS")).isTrue();
        assertThat(optionsService.supports("mysql")).isFalse();
        assertThat(optionsService.describe("mysql")).isEmpty();
        assertThat(optionsService.describe("DORIS")).isNotEmpty();
    }

    @Test
    void normalizeTrimsAndUppercasesEnums() {
        Map<String, String> normalized = dorisOptions.normalize(
            Map.of(
                DorisConverter.OPTION_TABLE_MODEL,
                " duplicate ",
                DorisConverter.OPTION_STORAGE_MEDIUM,
                " ssd ",
                DorisConverter.OPTION_COMPRESSION,
                " lz4 ",
                DorisConverter.OPTION_MERGE_ON_WRITE,
                " FALSE ",
                DorisConverter.OPTION_BUCKETS,
                " auto ",
                DorisConverter.OPTION_DISTRIBUTION_TYPE,
                " random "
            )
        );

        assertThat(normalized)
            .containsEntry(DorisConverter.OPTION_TABLE_MODEL, "DUPLICATE")
            .containsEntry(DorisConverter.OPTION_STORAGE_MEDIUM, "SSD")
            .containsEntry(DorisConverter.OPTION_COMPRESSION, "LZ4")
            .containsEntry(DorisConverter.OPTION_MERGE_ON_WRITE, "false")
            .containsEntry(DorisConverter.OPTION_BUCKETS, "AUTO")
            .containsEntry(DorisConverter.OPTION_DISTRIBUTION_TYPE, "RANDOM");
    }

    @Test
    void normalizeRejectsInvalidValues() {
        assertThatThrownBy(() -> dorisOptions.normalize(Map.of(DorisConverter.OPTION_TABLE_MODEL, "AGGREGATE")))
            .hasMessageContaining("表模型");
        assertThatThrownBy(() -> dorisOptions.normalize(Map.of(DorisConverter.OPTION_DISTRIBUTION_TYPE, "BROADCAST")))
            .hasMessageContaining("分桶方式");
        assertThatThrownBy(() -> dorisOptions.normalize(Map.of(DorisConverter.OPTION_BUCKETS, "0")))
            .hasMessageContaining("分桶数");
        assertThatThrownBy(() -> dorisOptions.normalize(Map.of(DorisConverter.OPTION_REPLICATION_NUM, "x")))
            .hasMessageContaining("副本数");
        assertThatThrownBy(() -> dorisOptions.normalize(Map.of(DorisConverter.OPTION_STORAGE_COOLDOWN_TIME, "2027-01-01")))
            .hasMessageContaining("冷却时间");
        assertThatThrownBy(() -> dorisOptions.normalize(Map.of(DorisConverter.OPTION_MERGE_ON_WRITE, "yes")))
            .hasMessageContaining("Merge-on-Write");
        assertThatThrownBy(() -> dorisOptions.normalize(Map.of(DorisConverter.OPTION_COMPRESSION, "GZIP")))
            .hasMessageContaining("压缩算法");
        assertThatThrownBy(() ->
            dorisOptions.normalize(Map.of(DorisConverter.OPTION_PARTITION_BY, "RANGE(id) (); DROP TABLE t"))
        )
            .hasMessageContaining("分区表达式");
    }

    @Test
    void reportsInvalidDorisOption() {
        stubDataSource("ds-doris", "DORIS", "jdbc:mysql://127.0.0.1:9030/dw");
        MaterializeRequestDTO request = dummyRequest("ds-doris");
        request.setDbOptions(Map.of(DorisConverter.OPTION_KEY_COLUMNS, "missing_column"));

        MaterializeResponseDTO response = service.generateDDL(request);

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getMessage()).contains("missing_column");
    }

    @Test
    void nonDorisDataSourceIgnoresDorisOptions() {
        stubDataSource("ds-mysql", "MYSQL", "jdbc:mysql://127.0.0.1:3306/dw");
        MaterializeRequestDTO request = dummyRequest("ds-mysql");
        request.setDbOptions(Map.of(DorisConverter.OPTION_BUCKETS, "99", DorisConverter.OPTION_TABLE_MODEL, "DUPLICATE"));

        MaterializeResponseDTO response = service.generateDDL(request);

        assertThat(response.isSuccess()).isTrue();
        assertThat(response.getDdl()).doesNotContain("BUCKETS");
        assertThat(response.getDdl()).doesNotContain("DUPLICATE KEY");
    }

    private void stubDataSource(String id, String type, String url) {
        DataSourceDTO dataSource = new DataSourceDTO();
        dataSource.setId(id);
        dataSource.setType(type);
        dataSource.setUrl(url);
        when(dataSourceService.findOne(id)).thenReturn(Optional.of(dataSource));
    }

    private MaterializeRequestDTO dummyRequest(String dataSourceId) {
        MaterializeRequestDTO request = new MaterializeRequestDTO();
        request.setDataSourceId(dataSourceId);
        request.setSchemaName("dw");
        request.setTableName("dim_date");
        request.setFields(
            List.of(
                field("date_key", "BIGINT", true),
                field("region_id", "VARCHAR", false),
                field("year_name", "VARCHAR", false)
            )
        );
        return request;
    }

    private MaterializeFieldDTO field(String name, String physicalType, boolean primaryKey) {
        MaterializeFieldDTO field = new MaterializeFieldDTO();
        field.setFieldName(name);
        field.setLogicalType(name.endsWith("_key") ? "STRING" : physicalType);
        field.setPhysicalType(physicalType);
        field.setIsPrimaryKey(primaryKey);
        return field;
    }
}
