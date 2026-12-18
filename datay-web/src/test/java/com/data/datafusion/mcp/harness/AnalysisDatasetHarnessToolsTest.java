package com.data.datafusion.mcp.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.AnalysisDataset;
import com.data.datafusion.service.AnalysisDatasetService;
import com.data.datafusion.service.dto.AnalysisDatasetDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

/**
 * 分析数据集工具族的行为测试。
 *
 * <p>重点覆盖：definition 同时兼容对象与 JSON 字符串、更新时部分字段合并且保留未提交字段、
 * 修改定义时清空字段缓存、删除前校验数据集存在，以及读写标记与分组。
 */
class AnalysisDatasetHarnessToolsTest {

    private AnalysisDatasetService datasetService;
    private AnalysisDatasetHarnessTools tools;

    @BeforeEach
    void setUp() {
        datasetService = mock(AnalysisDatasetService.class);
        tools = new AnalysisDatasetHarnessTools(datasetService, new ObjectMapper());
    }

    @Test
    void shouldExposeCrudToolsWithExpectedSafetyFlags() {
        assertThat(tools.analysisDatasetListHarnessTool().name()).isEqualTo("analysis_dataset_list");
        assertThat(tools.analysisDatasetGetHarnessTool().name()).isEqualTo("analysis_dataset_get");
        assertThat(tools.analysisDatasetCreateHarnessTool().name()).isEqualTo("analysis_dataset_create");
        assertThat(tools.analysisDatasetUpdateHarnessTool().name()).isEqualTo("analysis_dataset_update");
        assertThat(tools.analysisDatasetDeleteHarnessTool().name()).isEqualTo("analysis_dataset_delete");

        assertThat(tools.analysisDatasetListHarnessTool().mutating()).isFalse();
        assertThat(tools.analysisDatasetGetHarnessTool().mutating()).isFalse();
        assertThat(tools.analysisDatasetCreateHarnessTool().mutating()).isTrue();
        assertThat(tools.analysisDatasetUpdateHarnessTool().mutating()).isTrue();
        assertThat(tools.analysisDatasetDeleteHarnessTool().mutating()).isTrue();

        List.of(
            tools.analysisDatasetListHarnessTool(),
            tools.analysisDatasetGetHarnessTool(),
            tools.analysisDatasetCreateHarnessTool(),
            tools.analysisDatasetUpdateHarnessTool(),
            tools.analysisDatasetDeleteHarnessTool()
        ).forEach(tool -> {
            assertThat(tool.group()).isEqualTo("analysis");
            assertThat(tool.parametersSchema()).containsEntry("type", "object");
        });
    }

    @Test
    void shouldListDatasetsWithoutDefinitionOrFields() throws Exception {
        AnalysisDatasetDTO dto = dataset("ds-1", "订单分析", "SQL");
        dto.setDefinition("{\"sql\":\"SELECT 1\"}");
        dto.setFields("{\"columns\":[]}");
        when(datasetService.findAll(any(Pageable.class), eq("订单"), eq("dir-1")))
            .thenReturn(new PageImpl<>(List.of(dto)));

        Map<String, Object> page = asMap(
            tools
                .analysisDatasetListHarnessTool()
                .execute(Map.of("search", "订单", "directoryId", "dir-1", "size", 500), context())
        );

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(datasetService).findAll(pageable.capture(), eq("订单"), eq("dir-1"));
        assertThat(pageable.getValue().getPageNumber()).isZero();
        assertThat(pageable.getValue().getPageSize()).isEqualTo(200);
        assertThat(page).containsEntry("totalElements", 1L);
        Map<String, Object> item = asMap(asList(page.get("items")).get(0));
        assertThat(item).containsEntry("id", "ds-1").containsEntry("type", "SQL").containsEntry("code", "ds_1");
        assertThat(item).doesNotContainKeys("definition", "fields");
    }

    @Test
    void shouldGetDatasetDetailIncludingDefinitionAndFields() throws Exception {
        AnalysisDatasetDTO dto = dataset("ds-1", "订单分析", "SQL");
        dto.setDefinition("{\"sql\":\"SELECT 1\"}");
        dto.setFields("{\"columns\":[\"a\"]}");
        when(datasetService.findOne("ds-1")).thenReturn(Optional.of(dto));

        Map<String, Object> result = asMap(tools.analysisDatasetGetHarnessTool().execute(Map.of("id", "ds-1"), context()));

        assertThat(result)
            .containsEntry("id", "ds-1")
            .containsEntry("definition", "{\"sql\":\"SELECT 1\"}")
            .containsEntry("fields", "{\"columns\":[\"a\"]}");
    }

    @Test
    void shouldRejectGetForUnknownDataset() {
        when(datasetService.findOne("404")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tools.analysisDatasetGetHarnessTool().execute(Map.of("id", "404"), context()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("分析数据集不存在");
    }

    @Test
    void shouldCreateDatasetAndSerializeObjectDefinition() throws Exception {
        when(datasetService.save(any())).thenAnswer(invocation -> {
            AnalysisDatasetDTO dto = invocation.getArgument(0);
            dto.setId("ds-9");
            return dto;
        });

        Object result = tools
            .analysisDatasetCreateHarnessTool()
            .execute(
                Map.of(
                    "name", "门店销售",
                    "code", "store_sales",
                    "type", "METRIC",
                    "directoryId", "dir-1",
                    "definition",
                    Map.of(
                        "metricQuery",
                        Map.of(
                            "metricCodes", List.of("sales_amount"),
                            "dimensions", List.of(Map.of("dimensionModelCode", "dim_store", "dimensionFieldNames", List.of("city_name")))
                        )
                    )
                ),
                context()
            );

        ArgumentCaptor<AnalysisDatasetDTO> captor = ArgumentCaptor.forClass(AnalysisDatasetDTO.class);
        verify(datasetService).save(captor.capture());
        AnalysisDatasetDTO sent = captor.getValue();
        assertThat(sent.getName()).isEqualTo("门店销售");
        assertThat(sent.getCode()).isEqualTo("store_sales");
        assertThat(sent.getType()).isEqualTo(AnalysisDataset.TYPE_METRIC);
        assertThat(sent.getDirectoryId()).isEqualTo("dir-1");
        assertThat(sent.getDefinition()).contains("\"metricCodes\":[\"sales_amount\"]").contains("\"dim_store\"");
        assertThat(asMap(result)).containsEntry("id", "ds-9").containsEntry("definition", sent.getDefinition());
    }

    @Test
    void shouldCreateSqlDatasetWithStringDefinitionAndDataSource() throws Exception {
        when(datasetService.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        tools
            .analysisDatasetCreateHarnessTool()
            .execute(
                Map.of(
                    "name", "订单明细",
                    "type", "SQL",
                    "dataSourceId", "ds-1",
                    "definition", "{\"sql\":\"SELECT * FROM orders\"}"
                ),
                context()
            );

        ArgumentCaptor<AnalysisDatasetDTO> captor = ArgumentCaptor.forClass(AnalysisDatasetDTO.class);
        verify(datasetService).save(captor.capture());
        assertThat(captor.getValue().getDefinition()).isEqualTo("{\"sql\":\"SELECT * FROM orders\"}");
        assertThat(captor.getValue().getDataSourceId()).isEqualTo("ds-1");
    }

    @Test
    void shouldRejectInvalidDefinitionType() {
        assertThatThrownBy(() ->
            tools
                .analysisDatasetCreateHarnessTool()
                .execute(Map.of("name", "bad", "definition", 123), context())
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("definition");
    }

    @Test
    void shouldPartialUpdateDatasetWithoutWipingUnspecifiedFields() throws Exception {
        AnalysisDatasetDTO existing = existingMetricDataset();
        when(datasetService.findOne("ds-1")).thenReturn(Optional.of(existing));
        when(datasetService.update(eq("ds-1"), any())).thenAnswer(invocation -> Optional.of(invocation.getArgument(1)));

        Object result = tools
            .analysisDatasetUpdateHarnessTool()
            .execute(Map.of("id", "ds-1", "description", "口径调整"), context());

        ArgumentCaptor<AnalysisDatasetDTO> captor = ArgumentCaptor.forClass(AnalysisDatasetDTO.class);
        verify(datasetService).update(eq("ds-1"), captor.capture());
        AnalysisDatasetDTO sent = captor.getValue();

        assertThat(sent.getDescription()).isEqualTo("口径调整");
        assertThat(sent.getName()).isEqualTo("门店销售");
        assertThat(sent.getCode()).isEqualTo("store_sales");
        assertThat(sent.getType()).isEqualTo(AnalysisDataset.TYPE_METRIC);
        assertThat(sent.getDefinition()).isEqualTo(existing.getDefinition());
        assertThat(sent.getDirectoryId()).isEqualTo("dir-1");
        assertThat(sent.getStatus()).isEqualTo(AnalysisDataset.STATUS_ENABLED);
        // 未提交 fields 时置空，由服务层判断定义未变则沿用旧缓存
        assertThat(sent.getFields()).isNull();
        assertThat(asMap(result)).containsEntry("id", "ds-1");
    }

    @Test
    void shouldUpdateDefinitionAsObjectAndAllowClearingDirectory() throws Exception {
        AnalysisDatasetDTO existing = existingMetricDataset();
        when(datasetService.findOne("ds-1")).thenReturn(Optional.of(existing));
        when(datasetService.update(eq("ds-1"), any())).thenAnswer(invocation -> Optional.of(invocation.getArgument(1)));

        tools
            .analysisDatasetUpdateHarnessTool()
            .execute(
                Map.of(
                    "id", "ds-1",
                    "directoryId", "",
                    "status", AnalysisDataset.STATUS_DISABLED,
                    "definition", Map.of("metricQuery", Map.of("metricCodes", List.of("order_amount")))
                ),
                context()
            );

        ArgumentCaptor<AnalysisDatasetDTO> captor = ArgumentCaptor.forClass(AnalysisDatasetDTO.class);
        verify(datasetService).update(eq("ds-1"), captor.capture());
        AnalysisDatasetDTO sent = captor.getValue();
        assertThat(sent.getDirectoryId()).isEmpty();
        assertThat(sent.getStatus()).isEqualTo(AnalysisDataset.STATUS_DISABLED);
        assertThat(sent.getDefinition()).contains("order_amount");
        assertThat(sent.getFields()).isNull();
    }

    @Test
    void shouldRejectUpdateForUnknownDataset() {
        when(datasetService.findOne("404")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tools.analysisDatasetUpdateHarnessTool().execute(Map.of("id", "404", "name", "x"), context()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("分析数据集不存在");
    }

    @Test
    void shouldDeleteDatasetAndReportWhatWasRemoved() throws Exception {
        when(datasetService.findOne("ds-1")).thenReturn(Optional.of(existingMetricDataset()));

        Map<String, Object> result = asMap(tools.analysisDatasetDeleteHarnessTool().execute(Map.of("id", "ds-1"), context()));

        verify(datasetService).delete("ds-1");
        assertThat(result).containsEntry("success", true).containsEntry("deletedId", "ds-1").containsEntry("code", "store_sales");
    }

    private static AnalysisDatasetDTO dataset(String id, String name, String type) {
        AnalysisDatasetDTO dto = new AnalysisDatasetDTO();
        dto.setId(id);
        dto.setName(name);
        dto.setCode(name.equals("订单分析") ? "ds_1" : "store_sales");
        dto.setType(type);
        dto.setStatus(AnalysisDataset.STATUS_ENABLED);
        return dto;
    }

    private static AnalysisDatasetDTO existingMetricDataset() {
        AnalysisDatasetDTO dto = dataset("ds-1", "门店销售", AnalysisDataset.TYPE_METRIC);
        dto.setDescription("原始描述");
        dto.setDirectoryId("dir-1");
        dto.setDefinition("{\"metricQuery\":{\"metricCodes\":[\"sales_amount\"]}}");
        dto.setFields("{\"columns\":[\"sales_amount\"]}");
        dto.setPersistEnabled(Boolean.FALSE);
        return dto;
    }

    private static DatayHarnessContext context() {
        return new DatayHarnessContext(null, 1L, "t1");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object value) {
        return (List<Object>) value;
    }
}
