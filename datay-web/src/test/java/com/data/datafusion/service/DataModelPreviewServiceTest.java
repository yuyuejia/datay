package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.DataModel;
import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.ModelPreviewDTO;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

class DataModelPreviewServiceTest {

    private DataModelRepository dataModelRepository;
    private DataSourceService dataSourceService;
    private DataSourceQueryService dataSourceQueryService;
    private DataModelPreviewService service;

    @BeforeEach
    void setUp() {
        dataModelRepository = mock(DataModelRepository.class);
        dataSourceService = mock(DataSourceService.class);
        dataSourceQueryService = mock(DataSourceQueryService.class);
        service = new DataModelPreviewService(dataModelRepository, dataSourceService, dataSourceQueryService);
    }

    @Test
    void shouldPreviewPhysicalTableWithLimit() throws SQLException {
        DataModel model = model("1", "main", "fact_sales");
        DataSourceDTO dataSource = dataSource("ds1", "MYSQL", "jdbc:mysql://localhost:3306/demo");
        when(dataModelRepository.findById("1")).thenReturn(Optional.of(model));
        when(dataSourceService.findOne("ds1")).thenReturn(Optional.of(dataSource));
        when(dataSourceQueryService.executeQuery(any(), anyString()))
            .thenReturn(Map.of("columns", List.of("id", "amount"), "rows", List.of(Map.of("id", 1, "amount", 2))));

        ModelPreviewDTO result = service.preview("1", 10);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sql.capture());
        assertThat(sql.getValue()).isEqualTo("SELECT * FROM `main`.`fact_sales` LIMIT 10");
        assertThat(result.columns()).containsExactly("id", "amount");
        assertThat(result.rows()).hasSize(1);
        assertThat(result.table()).isEqualTo("main.fact_sales");
        assertThat(result.dataSourceName()).isEqualTo("测试数据源");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("previewDialects")
    void shouldPreviewMaterializedTableAcrossDialects(
        String name,
        String type,
        String url,
        String expectedSql
    ) throws SQLException {
        DataModel model = model("1", "preview_demo", "model_preview_events");
        DataSourceDTO dataSource = dataSource("ds1", type, url);
        when(dataModelRepository.findById("1")).thenReturn(Optional.of(model));
        when(dataSourceService.findOne("ds1")).thenReturn(Optional.of(dataSource));
        when(dataSourceQueryService.executeQuery(any(), anyString()))
            .thenReturn(Map.of("columns", List.of("id"), "rows", List.of(Map.of("id", 1))));

        service.preview("1", 10);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sql.capture());
        assertThat(sql.getValue()).isEqualTo(expectedSql);
    }

    private static Stream<Arguments> previewDialects() {
        return Stream.of(
            Arguments.of(
                "MySQL",
                "MYSQL",
                "jdbc:mysql://localhost:3306/demo",
                "SELECT * FROM `preview_demo`.`model_preview_events` LIMIT 10"
            ),
            Arguments.of(
                "PostgreSQL",
                "POSTGRESQL",
                "jdbc:postgresql://localhost:5432/demo",
                "SELECT * FROM \"preview_demo\".\"model_preview_events\" LIMIT 10"
            ),
            Arguments.of(
                "DuckDB",
                "DUCKDB",
                "jdbc:duckdb:/tmp/preview.duckdb",
                "SELECT * FROM \"preview_demo\".\"model_preview_events\" LIMIT 10"
            ),
            Arguments.of(
                "ClickHouse",
                "CLICKHOUSE",
                "jdbc:clickhouse://localhost:8123/default",
                "SELECT * FROM `preview_demo`.`model_preview_events` LIMIT 10"
            ),
            Arguments.of(
                "SQL Server",
                "SQLSERVER",
                "jdbc:sqlserver://localhost:1433;databaseName=demo",
                "SELECT TOP 10 * FROM [preview_demo].[model_preview_events]"
            ),
            Arguments.of(
                "Oracle",
                "ORACLE",
                "jdbc:oracle:thin:@//localhost:1521/demo",
                "SELECT * FROM \"preview_demo\".\"model_preview_events\" WHERE ROWNUM <= 10"
            ),
            Arguments.of(
                "Polaris",
                "POLARIS",
                "polaris://localhost:8181/quickstart_catalog",
                "SELECT * FROM \"polaris\".\"preview_demo\".\"model_preview_events\" LIMIT 10"
            )
        );
    }

    @Test
    void shouldPreviewDuckLakeTableWithCatalogAndLegacySchema() throws SQLException {
        DataModel model = model("1", "ducklake.game_demo", "dim_exchange_rate");
        DataSourceDTO dataSource = dataSource("ds1", "DUCKLAKE", "ducklake:/tmp/demo.ducklake");
        when(dataModelRepository.findById("1")).thenReturn(Optional.of(model));
        when(dataSourceService.findOne("ds1")).thenReturn(Optional.of(dataSource));
        when(dataSourceQueryService.executeQuery(any(), anyString()))
            .thenReturn(Map.of("columns", List.of("id"), "rows", List.of(Map.of("id", 1))));

        ModelPreviewDTO result = service.preview("1", 10);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sql.capture());
        assertThat(sql.getValue()).isEqualTo("SELECT * FROM \"ducklake\".\"game_demo\".\"dim_exchange_rate\" LIMIT 10");
        assertThat(result.table()).isEqualTo("ducklake.game_demo.dim_exchange_rate");
    }

    @Test
    void shouldAddDuckLakeCatalogWhenSchemaIsPlain() throws SQLException {
        DataModel model = model("1", "game_demo", "dim_exchange_rate");
        DataSourceDTO dataSource = dataSource("ds1", "DUCKLAKE", "ducklake:/tmp/demo.ducklake");
        when(dataModelRepository.findById("1")).thenReturn(Optional.of(model));
        when(dataSourceService.findOne("ds1")).thenReturn(Optional.of(dataSource));
        when(dataSourceQueryService.executeQuery(any(), anyString()))
            .thenReturn(Map.of("columns", List.of("id"), "rows", List.of(Map.of("id", 1))));

        ModelPreviewDTO result = service.preview("1", 10);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sql.capture());
        assertThat(sql.getValue()).isEqualTo("SELECT * FROM \"ducklake\".\"game_demo\".\"dim_exchange_rate\" LIMIT 10");
        assertThat(result.table()).isEqualTo("ducklake.game_demo.dim_exchange_rate");
    }

    @Test
    void shouldPreviewMongoCollectionWithJsonEnvelope() throws SQLException {
        DataModel model = model("1", "demo", "events");
        DataSourceDTO dataSource = dataSource("ds1", "MONGODB", "mongodb://localhost:27017/demo");
        when(dataModelRepository.findById("1")).thenReturn(Optional.of(model));
        when(dataSourceService.findOne("ds1")).thenReturn(Optional.of(dataSource));
        when(dataSourceQueryService.executeQuery(any(), anyString()))
            .thenReturn(Map.of("columns", List.of("_id"), "rows", List.of(Map.of("_id", "1"))));

        ModelPreviewDTO result = service.preview("1", 10);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sql.capture());
        assertThat(sql.getValue()).isEqualTo(
            "{\"database\":\"demo\",\"collection\":\"events\",\"filter\":{},\"limit\":10}"
        );
        assertThat(result.table()).isEqualTo("demo.events");
    }

    @Test
    void shouldRejectModelWithoutPhysicalTable() {
        DataModel model = model("1", null, null);
        when(dataModelRepository.findById("1")).thenReturn(Optional.of(model));

        assertThatThrownBy(() -> service.preview("1", 10))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("尚未绑定物理表");
    }

    private DataModel model(String id, String schema, String table) {
        DataModel model = new DataModel();
        model.setId(id);
        model.setCode("fact_sales");
        model.setSchemaName(schema);
        model.setTableName(table);
        model.setDataSourceId("ds1");
        return model;
    }

    private DataSourceDTO dataSource(String id, String type, String url) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setId(id);
        dto.setName("测试数据源");
        dto.setType(type);
        dto.setUrl(url);
        return dto;
    }
}
