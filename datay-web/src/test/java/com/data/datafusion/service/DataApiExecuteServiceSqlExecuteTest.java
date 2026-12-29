package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.DataApi;
import com.data.datafusion.mcp.McpTokenService;
import com.data.datafusion.repository.TenantRepository;
import com.data.datafusion.repository.UserRepository;
import com.data.datafusion.service.dto.DataApiDTO;
import com.data.datafusion.service.dto.DataSourceDTO;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 数据服务 SQL 来源真实执行验证：使用 DuckDB 覆盖历史 {@code ${param}} 服务与新增 {@code #{param}} 文本替换服务。
 */
class DataApiExecuteServiceSqlExecuteTest {

    @TempDir
    static Path tempDir;

    private static String duckDbUrl;

    private DataApiService dataApiService;

    private DataSourceService dataSourceService;

    private DataApiExecuteService service;

    @BeforeAll
    static void initDatabase() throws Exception {
        duckDbUrl = "jdbc:duckdb:" + tempDir.resolve("dataapi_test.duckdb").toAbsolutePath();
        try (Connection connection = DriverManager.getConnection(duckDbUrl); Statement stmt = connection.createStatement()) {
            stmt.execute("CREATE TABLE orders (id INTEGER, name VARCHAR, status VARCHAR)");
            stmt.execute("INSERT INTO orders VALUES (1, 'A', 'PAID'), (2, 'B', 'PAID'), (3, 'C', 'NEW')");
        }
    }

    @BeforeEach
    void setUp() {
        dataApiService = mock(DataApiService.class);
        dataSourceService = mock(DataSourceService.class);
        DataSourceDTO dataSource = new DataSourceDTO();
        dataSource.setId("ds-1");
        dataSource.setType("DUCKDB");
        dataSource.setUrl(duckDbUrl);
        dataSource.setUsername("");
        dataSource.setPassword("");
        when(dataSourceService.findOne("ds-1")).thenReturn(Optional.of(dataSource));
        service = new DataApiExecuteService(
            mock(McpTokenService.class),
            mock(TenantRepository.class),
            dataApiService,
            dataSourceService,
            mock(AnalysisDatasetService.class),
            mock(UserRepository.class),
            mock(DataApiCallLogService.class),
            new DataApiScriptPreProcessService(3000)
        );
    }

    @Test
    void shouldExecuteLegacySqlApiWithPreparedParametersAndPagination() {
        registerApi(
            "legacy_sql",
            "select * from orders where status = ${status} order by id"
        );

        Map<String, Object> result = service.invokeApiInCurrentTenant(
            "legacy_sql",
            Map.of("status", "PAID", "pageNum", "1", "pageSize", "1")
        );

        assertThat(result.get("code")).isEqualTo(0);
        assertThat(result.get("total")).isEqualTo(2L);
        assertThat(result.get("pageNum")).isEqualTo(1);
        assertThat(result.get("pageSize")).isEqualTo(1);
        List<Map<String, Object>> rows = rows(result);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("id")).isEqualTo(1);
        assertThat(rows.get(0).get("name")).isEqualTo("A");
    }

    @Test
    void shouldBindNullWhenLegacySqlParameterMissing() {
        registerApi(
            "legacy_sql_null",
            "select * from orders where (${status} is null or status = ${status}) order by id"
        );

        Map<String, Object> all = service.invokeApiInCurrentTenant("legacy_sql_null", Map.of());
        assertThat(all.get("total")).isEqualTo(3L);

        Map<String, Object> filtered = service.invokeApiInCurrentTenant(
            "legacy_sql_null",
            Map.of("status", "PAID")
        );
        assertThat(filtered.get("total")).isEqualTo(2L);
    }

    @Test
    void shouldExecuteNewSqlApiWithTextReplacementTableName() {
        registerApi(
            "table_param_sql",
            "select * from #{tableName} where status = ${status} order by id"
        );

        Map<String, Object> result = service.invokeApiInCurrentTenant(
            "table_param_sql",
            Map.of("tableName", "orders", "status", "PAID")
        );

        assertThat(result.get("code")).isEqualTo(0);
        assertThat(result.get("total")).isEqualTo(2L);
        assertThat(rows(result)).extracting(row -> row.get("id")).containsExactly(1, 2);
    }

    @Test
    void shouldReplaceMissingTextPlaceholderWithEmptyTextAndExecute() {
        registerApi(
            "text_empty_sql",
            "select * from orders where name like '#{prefix}%' order by id"
        );

        Map<String, Object> result = service.invokeApiInCurrentTenant("text_empty_sql", Map.of());

        assertThat(result.get("code")).isEqualTo(0);
        assertThat(result.get("total")).isEqualTo(3L);
        assertThat(rows(result)).extracting(row -> row.get("id")).containsExactly(1, 2, 3);
    }

    @Test
    void shouldKeepBindingOrderAndTypesWhenMixingPlaceholders() {
        registerApi(
            "mixed_sql",
            "select * from #{tableName} where id = ${id} and status = ${status} order by id"
        );

        Map<String, Object> result = service.invokeApiInCurrentTenant(
            "mixed_sql",
            Map.of("tableName", "orders", "id", "2", "status", "PAID")
        );

        assertThat(result.get("total")).isEqualTo(1L);
        assertThat(rows(result).get(0).get("id")).isEqualTo(2);
    }

    @Test
    void shouldFailExecutionWhenTextPlaceholderIsMissingForTableName() {
        registerApi(
            "missing_table_sql",
            "select * from #{tableName} where status = ${status}"
        );

        // 表名缺失时按需求替换为空文本并继续执行，由数据库返回 SQL 语法错误。
        assertThatThrownBy(() ->
                service.invokeApiInCurrentTenant("missing_table_sql", Map.of("status", "PAID"))
            )
            .isInstanceOf(DataApiAccessException.class)
            .hasMessageContaining("服务执行失败");
    }

    @Test
    void shouldDebugNewSqlApiBeforeSaving() {
        DataApiDTO api = new DataApiDTO();
        api.setSourceType(DataApi.SOURCE_TYPE_SQL);
        api.setDataSourceId("ds-1");
        api.setSqlText("select * from #{tableName} where status = ${status} order by id");

        Map<String, Object> result = service.debugInvoke(
            api,
            Map.of("tableName", "orders", "status", "NEW")
        );

        assertThat(result.get("code")).isEqualTo(0);
        assertThat(result.get("total")).isEqualTo(1L);
        assertThat(rows(result)).extracting(row -> row.get("id")).containsExactly(3);
    }

    @Test
    void shouldExecuteLegacyTableApiWithColumnFilterAndPagination() {
        DataApiDTO api = new DataApiDTO();
        api.setId("api-table");
        api.setCode("legacy_table");
        api.setName("表服务");
        api.setSourceType(DataApi.SOURCE_TYPE_TABLE);
        api.setStatus(DataApi.STATUS_ENABLED);
        api.setDataSourceId("ds-1");
        api.setSchemaName("main");
        api.setTableName("orders");
        when(dataApiService.findByCode("legacy_table")).thenReturn(Optional.of(api));

        Map<String, Object> params = new HashMap<>();
        params.put("status", "PAID");
        params.put("pageNum", "2");
        params.put("pageSize", "1");
        Map<String, Object> result = service.invokeApiInCurrentTenant("legacy_table", params);

        assertThat(result.get("code")).isEqualTo(0);
        assertThat(result.get("total")).isEqualTo(2L);
        assertThat(rows(result)).extracting(row -> row.get("id")).containsExactly(2);
    }

    private void registerApi(String code, String sql) {
        DataApiDTO api = new DataApiDTO();
        api.setId("api-" + code);
        api.setCode(code);
        api.setName(code);
        api.setSourceType(DataApi.SOURCE_TYPE_SQL);
        api.setStatus(DataApi.STATUS_ENABLED);
        api.setDataSourceId("ds-1");
        api.setSqlText(sql);
        when(dataApiService.findByCode(code)).thenReturn(Optional.of(api));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("data");
    }
}
