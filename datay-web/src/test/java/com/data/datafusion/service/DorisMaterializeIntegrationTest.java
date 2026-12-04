package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MaterializeFieldDTO;
import com.data.datafusion.service.dto.MaterializeRequestDTO;
import com.data.datafusion.service.dto.MaterializeResponseDTO;
import com.data.datafusion.service.materialize.DorisMaterializeOptions;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import com.data.metadata.impl.DorisConverter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 针对真实 Doris 实例的物化集成测试。
 *
 * <p>默认跳过，设置环境变量 {@code DORIS_IT=true} 后执行，连接参数可用
 * {@code DORIS_HOST}/{@code DORIS_PORT} 覆盖（默认 127.0.0.1:9030）。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT", matches = "true")
class DorisMaterializeIntegrationTest {

    private static final String HOST = System.getenv().getOrDefault("DORIS_HOST", "127.0.0.1");
    private static final String PORT = System.getenv().getOrDefault("DORIS_PORT", "9030");
    private static final String ROOT_URL = "jdbc:mysql://" + HOST + ":" + PORT;
    private static final String DB = "datay_it";

    @Test
    void materializesAdvancedDorisOptionsAndAppliesTableSemantics() throws Exception {
        try (Connection root = DriverManager.getConnection(ROOT_URL, "root", ""); Statement statement = root.createStatement()) {
            statement.execute("CREATE DATABASE IF NOT EXISTS " + DB);
            statement.execute("DROP TABLE IF EXISTS " + DB + ".unique_probe");
            statement.execute("DROP TABLE IF EXISTS " + DB + ".duplicate_probe");

            DataModelMaterializeService service = service();

            MaterializeResponseDTO uniqueResponse = service.materialize(uniqueRequest());
            System.out.println("=== UNIQUE MATERIALIZE RESPONSE ===");
            System.out.println(uniqueResponse.getMessage());
            System.out.println(uniqueResponse.getDdl());
            assertThat(uniqueResponse.isSuccess()).as(uniqueResponse.getMessage()).isTrue();
            // 生成 DDL 中应包含 Doris 未在 SHOW CREATE TABLE 中回显的配置
            assertThat(uniqueResponse.getDdl()).contains("\"storage_cooldown_time\" = \"2027-01-01 00:00:00\"");
            assertThat(uniqueResponse.getDdl()).contains("\"light_schema_change\" = \"false\"");
            System.out.println("=== UNIQUE SHOW CREATE TABLE ===");
            System.out.println(showCreate(statement, "unique_probe"));
            assertUniqueTable(showCreate(statement, "unique_probe"));

            // UNIQUE 模型：相同 KEY 的第二次写入应覆盖原行。
            statement.execute(
                "INSERT INTO " + DB + ".unique_probe (date_key, region_id, year_name) VALUES (20240101, 'east', '2024')"
            );
            statement.execute(
                "INSERT INTO " + DB + ".unique_probe (date_key, region_id, year_name) VALUES (20240101, 'east', '2024-updated')"
            );
            assertThat(queryLong(statement, "SELECT COUNT(*) FROM " + DB + ".unique_probe")).isEqualTo(1L);
            assertThat(queryString(statement, "SELECT year_name FROM " + DB + ".unique_probe")).isEqualTo("2024-updated");

            MaterializeResponseDTO duplicateResponse = service.materialize(duplicateRequest());
            System.out.println("=== DUPLICATE MATERIALIZE RESPONSE ===");
            System.out.println(duplicateResponse.getMessage());
            System.out.println(duplicateResponse.getDdl());
            assertThat(duplicateResponse.isSuccess()).as(duplicateResponse.getMessage()).isTrue();
            System.out.println("=== DUPLICATE SHOW CREATE TABLE ===");
            System.out.println(showCreate(statement, "duplicate_probe"));
            assertDuplicateTable(showCreate(statement, "duplicate_probe"));

            // DUPLICATE 模型：相同 KEY 的第二次写入应保留两行。
            statement.execute("INSERT INTO " + DB + ".duplicate_probe (dt, id, message) VALUES ('2024-01-01', 1, 'a')");
            statement.execute("INSERT INTO " + DB + ".duplicate_probe (dt, id, message) VALUES ('2024-01-01', 1, 'b')");
            assertThat(queryLong(statement, "SELECT COUNT(*) FROM " + DB + ".duplicate_probe")).isEqualTo(2L);

            statement.execute("DROP TABLE IF EXISTS " + DB + ".unique_probe");
            statement.execute("DROP TABLE IF EXISTS " + DB + ".duplicate_probe");
        }
    }

    @Test
    @Timeout(180)
    void createsPartitionedTableWithConfiguredClause() throws Exception {
        try (Connection root = DriverManager.getConnection(ROOT_URL, "root", ""); Statement statement = root.createStatement()) {
            statement.execute("CREATE DATABASE IF NOT EXISTS " + DB);
            statement.execute("DROP TABLE IF EXISTS " + DB + ".partition_probe");

            MaterializeRequestDTO request = request("partition_probe");
            request.setFields(List.of(field("dt", "DATE", true), field("id", "BIGINT", false), field("message", "STRING", false)));
            Map<String, String> options = new LinkedHashMap<>();
            options.put(DorisConverter.OPTION_TABLE_MODEL, "DUPLICATE");
            options.put(DorisConverter.OPTION_KEY_COLUMNS, "dt,id");
            options.put(
                DorisConverter.OPTION_PARTITION_BY,
                "RANGE(`dt`) (PARTITION p202401 VALUES [('2024-01-01'), ('2024-02-01')), " +
                "PARTITION p202402 VALUES [('2024-02-01'), ('2024-03-01')))"
            );
            options.put(DorisConverter.OPTION_BUCKETS, "1");
            options.put(DorisConverter.OPTION_REPLICATION_NUM, "1");
            request.setDbOptions(options);

            MaterializeResponseDTO response = service().materialize(request);
            System.out.println("=== PARTITIONED MATERIALIZE RESPONSE ===");
            System.out.println(response.getMessage());
            System.out.println(response.getDdl());
            assertThat(response.isSuccess()).as(response.getMessage()).isTrue();
            assertThat(response.getDdl()).contains("PARTITION BY RANGE(`dt`)");

            String createTable = showCreate(statement, "partition_probe");
            System.out.println("=== PARTITIONED SHOW CREATE TABLE ===");
            System.out.println(createTable);
            assertThat(normalize(createTable)).contains("partition by range(`dt`)");
            assertThat(normalize(createTable)).contains("partition p202401");
            assertThat(normalize(createTable)).contains("partition p202402");

            statement.execute("DROP TABLE IF EXISTS " + DB + ".partition_probe");
        }
    }

    private DataModelMaterializeService service() {
        DataSourceDTO dataSource = new DataSourceDTO();
        dataSource.setId("ds-doris-it");
        dataSource.setType("DORIS");
        dataSource.setUrl("jdbc:mysql://" + HOST + ":" + PORT + "/" + DB);
        dataSource.setUsername("root");
        dataSource.setPassword("");

        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("ds-doris-it")).thenReturn(Optional.of(dataSource));
        return new DataModelMaterializeService(
            dataSourceService,
            new MaterializeOptionsService(List.of(new DorisMaterializeOptions()))
        );
    }

    private MaterializeRequestDTO uniqueRequest() {
        MaterializeRequestDTO request = request("unique_probe");
        request.setFields(
            List.of(
                field("date_key", "BIGINT", true),
                field("region_id", "VARCHAR", false),
                field("year_name", "VARCHAR", false)
            )
        );
        Map<String, String> options = new LinkedHashMap<>();
        options.put(DorisConverter.OPTION_TABLE_MODEL, "UNIQUE");
        options.put(DorisConverter.OPTION_KEY_COLUMNS, "date_key,region_id");
        options.put(DorisConverter.OPTION_DISTRIBUTION_TYPE, "HASH");
        options.put(DorisConverter.OPTION_DISTRIBUTION_COLUMNS, "region_id");
        options.put(DorisConverter.OPTION_BUCKETS, "4");
        options.put(DorisConverter.OPTION_REPLICATION_NUM, "1");
        options.put(DorisConverter.OPTION_STORAGE_MEDIUM, "HDD");
        options.put(DorisConverter.OPTION_STORAGE_COOLDOWN_TIME, "2027-01-01 00:00:00");
        options.put(DorisConverter.OPTION_COMPRESSION, "ZSTD");
        options.put(DorisConverter.OPTION_MERGE_ON_WRITE, "true");
        options.put(DorisConverter.OPTION_LIGHT_SCHEMA_CHANGE, "false");
        options.put(DorisConverter.OPTION_EXTRA_PROPERTIES, "disable_auto_compaction = false");
        request.setDbOptions(options);
        return request;
    }

    private MaterializeRequestDTO duplicateRequest() {
        MaterializeRequestDTO request = request("duplicate_probe");
        request.setFields(
            List.of(field("dt", "DATE", true), field("id", "BIGINT", false), field("message", "STRING", false))
        );
        Map<String, String> options = new LinkedHashMap<>();
        options.put(DorisConverter.OPTION_TABLE_MODEL, "DUPLICATE");
        options.put(DorisConverter.OPTION_KEY_COLUMNS, "dt,id");
        options.put(DorisConverter.OPTION_DISTRIBUTION_TYPE, "RANDOM");
        options.put(DorisConverter.OPTION_BUCKETS, "AUTO");
        options.put(DorisConverter.OPTION_REPLICATION_NUM, "1");
        request.setDbOptions(options);
        return request;
    }

    private MaterializeRequestDTO request(String tableName) {
        MaterializeRequestDTO request = new MaterializeRequestDTO();
        request.setDataSourceId("ds-doris-it");
        request.setSchemaName(DB);
        request.setTableName(tableName);
        request.setOverwrite(true);
        return request;
    }

    private void assertUniqueTable(String createTable) {
        String normalized = normalize(createTable);
        assertThat(normalized).contains("unique key(`date_key`, `region_id`)");
        assertThat(normalized).contains("distributed by hash(`region_id`) buckets 4");
        assertThat(normalized).contains("\"replication_allocation\" = \"tag.location.default: 1\"");
        assertThat(normalized).contains("\"storage_medium\" = \"hdd\"");
        assertThat(normalized).contains("\"compression\" = \"zstd\"");
        assertThat(normalized).contains("\"enable_unique_key_merge_on_write\" = \"true\"");
        assertThat(normalized).contains("\"disable_auto_compaction\" = \"false\"");
    }

    private void assertDuplicateTable(String createTable) {
        String normalized = normalize(createTable);
        assertThat(normalized).contains("duplicate key(`dt`, `id`)");
        assertThat(normalized).contains("distributed by random");
    }

    private String showCreate(Statement statement, String tableName) throws Exception {
        try (ResultSet resultSet = statement.executeQuery("SHOW CREATE TABLE " + DB + "." + tableName)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString(2);
        }
    }

    private long queryLong(Statement statement, String sql) throws Exception {
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getLong(1);
        }
    }

    private String queryString(Statement statement, String sql) throws Exception {
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getString(1);
        }
    }

    private String normalize(String ddl) {
        return ddl.replaceAll("\\s+", " ").trim().toLowerCase();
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
