package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.AnalysisDashboard;
import com.data.datafusion.domain.AnalysisDataset;
import com.data.datafusion.domain.DataApi;
import com.data.datafusion.domain.ETLTaskDirectory;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.AnalysisDashboardRepository;
import com.data.datafusion.repository.AnalysisDatasetRepository;
import com.data.datafusion.repository.DataApiRepository;
import com.data.datafusion.repository.ETLTaskDirectoryRepository;
import com.data.datafusion.service.dashboard.AnalysisDatasetResolver;
import com.data.datafusion.service.dashboard.DatasetQueryOptions;
import com.data.datafusion.service.dashboard.DatasetQueryService;
import com.data.datafusion.service.dto.AnalysisDatasetDTO;
import com.data.datafusion.service.mapper.AnalysisDatasetMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * {@link AnalysisDatasetService} 数据集校验与删除保护的单元测试。
 */
class AnalysisDatasetServiceTest {

    private AnalysisDatasetRepository repository;
    private AnalysisDashboardRepository dashboardRepository;
    private DataApiRepository dataApiRepository;
    private AnalysisDatasetResolver resolver;
    private DatasetQueryService queryService;
    private RoleDatasetScopeService roleDatasetScopeService;
    private DatasetPersistenceService datasetPersistenceService;
    private ETLTaskDirectoryRepository etlTaskDirectoryRepository;
    private AnalysisDatasetService service;

    @BeforeEach
    void setUp() {
        repository = mock(AnalysisDatasetRepository.class);
        dashboardRepository = mock(AnalysisDashboardRepository.class);
        dataApiRepository = mock(DataApiRepository.class);
        resolver = mock(AnalysisDatasetResolver.class);
        queryService = mock(DatasetQueryService.class);
        roleDatasetScopeService = mock(RoleDatasetScopeService.class);
        datasetPersistenceService = mock(DatasetPersistenceService.class);
        etlTaskDirectoryRepository = mock(ETLTaskDirectoryRepository.class);
        service = new AnalysisDatasetService(
            repository,
            dashboardRepository,
            dataApiRepository,
            mock(AnalysisDatasetMapper.class),
            resolver,
            queryService,
            roleDatasetScopeService,
            new ObjectMapper(),
            datasetPersistenceService,
            etlTaskDirectoryRepository
        );
    }

    @Test
    void shouldRejectDeleteWhenDatasetReferenced() {
        AnalysisDashboard dashboard = new AnalysisDashboard();
        dashboard.setSpec("{\"datasets\":[{\"id\":\"ds1\",\"refId\":\"lib-1\"}]}");
        when(dashboardRepository.findAll()).thenReturn(List.of(dashboard));
        when(resolver.collectRefIds(any())).thenReturn(Set.of("lib-1"));

        assertThatThrownBy(() -> service.delete("lib-1"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("1 个看板引用");
        verify(repository, never()).deleteById(anyString());
    }

    @Test
    void shouldRejectDeleteWhenDatasetPublishedAsApi() {
        when(dashboardRepository.findAll()).thenReturn(List.of());
        DataApi api = new DataApi();
        api.setId("api-1");
        api.setCode("orders_api");
        when(dataApiRepository.findByDatasetId("lib-1")).thenReturn(Optional.of(api));

        assertThatThrownBy(() -> service.delete("lib-1"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("已发布为数据服务");
        verify(repository, never()).deleteById(anyString());
    }

    @Test
    void shouldDeleteUnreferencedDataset() {
        when(dashboardRepository.findAll()).thenReturn(List.of());
        when(resolver.collectRefIds(any())).thenReturn(Set.of());

        service.delete("lib-1");

        verify(repository).deleteById("lib-1");
        verify(roleDatasetScopeService).deleteByDatasetId("lib-1");
    }

    @Test
    void shouldNormalizeMetricDefinitionWithFiltersAndTimeRange() {
        AnalysisDatasetDTO dto = new AnalysisDatasetDTO();
        dto.setName("销售");
        dto.setType("metric");
        dto.setDefinition(
            "{\"metricQuery\":{\"metricCodes\":[\"sales_amount\"]," +
            "\"filterConfig\":{\"conditions\":[{\"type\":\"DIMENSION\",\"dimensionModelCode\":\"dim_store\"," +
            "\"dimensionFieldName\":\"region\",\"operator\":\"EQ\",\"value\":\"华东\"}]}," +
            "\"timeRange\":{\"start\":\"2026-01-01\",\"end\":\"2026-12-31\"}}}"
        );

        AnalysisDatasetDTO result = service.validateDefinition(dto);

        assertThat(result.getType()).isEqualTo(AnalysisDataset.TYPE_METRIC);
        assertThat(result.getDefinition())
            .contains("\"metricQuery\"")
            .contains("sales_amount")
            .contains("\"filterConfig\"")
            .contains("dim_store")
            .contains("\"timeRange\"")
            .contains("2026-12-31");
    }

    @Test
    void shouldDedupeMetricDimensionsByModelAndRole() throws Exception {
        AnalysisDatasetDTO dto = new AnalysisDatasetDTO();
        dto.setName("区域销售");
        dto.setType("METRIC");
        dto.setDefinition(
            "{\"metricQuery\":{\"metricCodes\":[\"sales_amount\"],\"dimensions\":[" +
            "{\"dimensionModelCode\":\"dim_region\",\"dimensionFieldNames\":[\"region_name\"]}," +
            "{\"dimensionModelCode\":\"dim_region\",\"dimensionFieldNames\":[\"region_code\"]}," +
            "{\"dimensionModelCode\":\"dim_region\",\"dimensionRole\":\"sales_region\"}" +
            "]}}"
        );

        AnalysisDatasetDTO result = service.validateDefinition(dto);
        JsonNode dimensions = new ObjectMapper().readTree(result.getDefinition()).path("metricQuery").path("dimensions");

        assertThat(dimensions).hasSize(2);
        assertThat(dimensions.get(0).path("dimensionModelCode").asText()).isEqualTo("dim_region");
        assertThat(dimensions.get(0).path("dimensionFieldNames")).hasSize(2);
        assertThat(dimensions.get(1).path("dimensionRole").asText()).isEqualTo("sales_region");
    }

    @Test
    void shouldMoveDatasetIntoAnalysisDatasetDirectory() {
        AnalysisDataset dataset = new AnalysisDataset();
        dataset.setId("ds-1");
        dataset.setName("订单明细");
        ETLTaskDirectory directory = new ETLTaskDirectory().id("dir-1").taskType(TaskConstants.TASK_TYPE_ANALYSIS_DATASET);
        when(repository.findById("ds-1")).thenReturn(Optional.of(dataset));
        when(etlTaskDirectoryRepository.findById("dir-1")).thenReturn(Optional.of(directory));
        when(repository.save(any(AnalysisDataset.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.moveToDirectory("ds-1", "dir-1");

        assertThat(dataset.getDirectoryId()).isEqualTo("dir-1");
    }

    @Test
    void shouldRejectDirectoryOfAnotherTaskTypeWhenMovingDataset() {
        AnalysisDataset dataset = new AnalysisDataset();
        dataset.setId("ds-1");
        ETLTaskDirectory directory = new ETLTaskDirectory().id("dir-1").taskType(TaskConstants.TASK_TYPE_DATA_API);
        when(repository.findById("ds-1")).thenReturn(Optional.of(dataset));
        when(etlTaskDirectoryRepository.findById("dir-1")).thenReturn(Optional.of(directory));

        assertThatThrownBy(() -> service.moveToDirectory("ds-1", "dir-1"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("目录与数据集类型不匹配");
    }

    @Test
    void shouldRejectNonReadOnlySql() {
        AnalysisDatasetDTO dto = new AnalysisDatasetDTO();
        dto.setName("删除数据");
        dto.setType("SQL");
        dto.setDataSourceId("source-1");
        dto.setDefinition("{\"sql\":\"DELETE FROM orders\"}");

        assertThatThrownBy(() -> service.validateDefinition(dto)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldApplyDatasetScopeWhenPreviewingSavedDataset() throws Exception {
        AnalysisDataset entity = new AnalysisDataset();
        entity.setId("ds-1");
        entity.setName("订单明细");
        entity.setType(AnalysisDataset.TYPE_SQL);
        entity.setDataSourceId("source-1");
        entity.setDefinition("{\"sql\":\"SELECT region FROM orders\"}");
        when(repository.findById("ds-1")).thenReturn(Optional.of(entity));
        when(resolver.parseDefinition(anyString())).thenReturn(Map.of("sql", "SELECT region FROM orders"));
        when(queryService.query(any(), any(), any(), any(), eq("ds-1"), any(DatasetQueryOptions.class))).thenReturn(
            Map.of("columns", List.of("region"), "rows", List.of())
        );

        service.preview("ds-1", Map.of());

        ArgumentCaptor<DatasetQueryOptions> options = ArgumentCaptor.forClass(DatasetQueryOptions.class);
        verify(queryService).query(any(), eq("source-1"), eq(List.of()), eq(Map.of()), eq("ds-1"), options.capture());
        assertThat(options.getValue().limit()).isEqualTo(100);
    }

    @Test
    void shouldNotApplyDatasetScopeWhenPreviewingUnsavedDefinition() throws Exception {
        AnalysisDatasetDTO dto = new AnalysisDatasetDTO();
        dto.setName("订单明细");
        dto.setType(AnalysisDataset.TYPE_SQL);
        dto.setDataSourceId("source-1");
        dto.setDefinition("{\"sql\":\"SELECT region FROM orders\"}");
        when(resolver.parseDefinition(anyString())).thenReturn(Map.of("sql", "SELECT region FROM orders"));
        when(queryService.query(any(), any(), any(), any(), isNull(), any(DatasetQueryOptions.class))).thenReturn(
            Map.of("columns", List.of("region"), "rows", List.of())
        );

        service.previewDefinition(dto, Map.of());

        verify(queryService).query(any(), eq("source-1"), eq(List.of()), eq(Map.of()), isNull(), any(DatasetQueryOptions.class));
    }

    @Test
    void shouldCacheInferredColumnTypesOnPreview() throws Exception {
        AnalysisDataset entity = new AnalysisDataset();
        entity.setId("ds-1");
        entity.setName("订单明细");
        entity.setType(AnalysisDataset.TYPE_SQL);
        entity.setDataSourceId("source-1");
        entity.setDefinition("{\"sql\":\"SELECT region, amount FROM orders\"}");
        entity.setFields("{\"columns\":[{\"name\":\"amount\",\"description\":\"成交金额\",\"type\":\"number\",\"primaryKey\":true}]}");
        when(repository.findById("ds-1")).thenReturn(Optional.of(entity));
        when(resolver.parseDefinition(anyString())).thenReturn(Map.of("sql", "SELECT region, amount FROM orders"));
        when(queryService.query(any(), any(), any(), any(), any(), any(DatasetQueryOptions.class))).thenReturn(
            Map.of(
                "columns",
                List.of("region", "amount", "quantity"),
                "rows",
                List.of(Map.of("region", "华东", "amount", 12.5, "quantity", 2)),
                "columnLabels",
                Map.of("region", "区域")
            )
        );

        service.preview("ds-1", Map.of());

        JsonNode fields = new ObjectMapper().readTree(entity.getFields());
        assertThat(fields.get("columns").get(0).get("name").asText()).isEqualTo("region");
        assertThat(fields.get("columns").get(0).get("type").asText()).isEqualTo("string");
        assertThat(fields.get("columns").get(1).get("name").asText()).isEqualTo("amount");
        assertThat(fields.get("columns").get(1).get("type").asText()).isEqualTo("number");
        assertThat(fields.get("columns").get(1).get("description").asText()).isEqualTo("成交金额");
        assertThat(fields.get("columns").get(1).get("primaryKey").asBoolean()).isTrue();
        assertThat(fields.get("columns").get(2).get("name").asText()).isEqualTo("quantity");
        assertThat(fields.get("columns").get(2).get("description").asText()).isEqualTo("quantity");
        assertThat(fields.get("columnLabels").get("region").asText()).isEqualTo("区域");
        assertThat(fields.get("columnLabels").get("amount").asText()).isEqualTo("成交金额");
        assertThat(fields.get("columnLabels").get("quantity").asText()).isEqualTo("quantity");
        verify(repository).save(entity);
    }
}
