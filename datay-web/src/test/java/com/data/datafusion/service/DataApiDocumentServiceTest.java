package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.AnalysisDataset;
import com.data.datafusion.domain.DataApi;
import com.data.datafusion.service.dto.AnalysisDatasetDTO;
import com.data.datafusion.service.dto.DataApiDTO;
import com.data.datafusion.service.dto.DataApiDocumentDTO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link DataApiDocumentService} 单元测试。
 */
class DataApiDocumentServiceTest {

    private DataApiService dataApiService;

    private DataSourceService dataSourceService;

    private AnalysisDatasetService analysisDatasetService;

    private DataApiDocumentService service;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        dataApiService = mock(DataApiService.class);
        dataSourceService = mock(DataSourceService.class);
        analysisDatasetService = mock(AnalysisDatasetService.class);
        when(dataApiService.findOne(anyString())).thenReturn(Optional.empty());
        when(dataSourceService.findOne(anyString())).thenReturn(Optional.empty());
        when(analysisDatasetService.findOne(anyString())).thenReturn(Optional.empty());
        service = new DataApiDocumentService(dataApiService, dataSourceService, analysisDatasetService, objectMapper);
    }

    @Test
    void shouldBuildTableDocumentFromSelectedColumnsWhenMetadataIsUnavailable() {
        DataApiDTO api = baseApi(DataApi.SOURCE_TYPE_TABLE, "order_query", "订单查询");
        api.setSelectedColumns(List.of("id", "status"));

        DataApiDocumentDTO document = service.buildDocument(api, "http://datay.example.com/");

        assertThat(document.baseUrl()).isEqualTo("http://datay.example.com");
        assertThat(document.parameters()).extracting(DataApiDocumentDTO.Parameter::name)
            .containsExactly("id", "status", "pageNum", "pageSize");
        assertThat(document.responseFields()).extracting(DataApiDocumentDTO.Field::name).containsExactly("id", "status");
    }

    @Test
    void shouldBuildSqlDocumentFromPlaceholders() {
        DataApiDTO api = baseApi(DataApi.SOURCE_TYPE_SQL, "order_sql", "SQL 查询");
        api.setSqlText("select * from orders where customer_id = ${customerId} and status = ${status}");

        DataApiDocumentDTO document = service.buildDocument(api, "");

        assertThat(document.parameters()).extracting(DataApiDocumentDTO.Parameter::name)
            .containsExactly("customerId", "status", "pageNum", "pageSize");
        assertThat(document.parameters()).allMatch(parameter -> !parameter.required());
        assertThat(document.responseNote()).contains("分页查询结果行数组").contains("1000").contains("10000");
    }

    @Test
    void shouldBuildSqlDocumentWithTextReplacementParameterDescription() {
        DataApiDTO api = baseApi(DataApi.SOURCE_TYPE_SQL, "order_sql", "SQL 查询");
        api.setSqlText("select * from #{tableName} where id = ${id}");

        DataApiDocumentDTO document = service.buildDocument(api, "");

        assertThat(document.parameters())
            .extracting(DataApiDocumentDTO.Parameter::name)
            .containsExactly("tableName", "id", "pageNum", "pageSize");
        assertThat(document.parameters().get(0).description()).contains("文本替换").contains("#{tableName}");
        assertThat(document.parameters().get(1).description()).contains("SQL NULL").contains("${id}");
    }

    @Test
    void shouldBuildApiDocumentFromConfiguredPlaceholdersWithoutInternalToken() {
        DataApiDTO api = baseApi(DataApi.SOURCE_TYPE_API, "order_api", "已有接口");
        api.setApiConfig(
            "{\"url\":\"https://upstream.example.com/${tenant}/orders\"," +
                "\"headers\":{\"X-User\":\"${user}\",\"Authorization\":\"Bearer ${token}\"}," +
                "\"body\":\"{\\\"orderId\\\":\\\"${orderId}\\\"}\"," +
                "\"preProcess\":{\"enabled\":true,\"url\":\"https://auth.example.com/${tenant}/token\"}}"
        );

        DataApiDocumentDTO document = service.buildDocument(api, "");

        assertThat(document.parameters()).extracting(DataApiDocumentDTO.Parameter::name)
            .containsExactlyInAnyOrder("tenant", "orderId", "user");
        assertThat(document.parameters()).allMatch(DataApiDocumentDTO.Parameter::required);
    }

    @Test
    void shouldBuildSqlDatasetDocumentWithRequiredParametersAndCachedFields() {
        DataApiDTO api = baseApi(DataApi.SOURCE_TYPE_DATASET, "order_dataset", "数据集");
        api.setDatasetId("ds-1");
        api.setDatasetType(AnalysisDataset.TYPE_SQL);
        AnalysisDatasetDTO dataset = new AnalysisDatasetDTO();
        dataset.setType(AnalysisDataset.TYPE_SQL);
        dataset.setDefinition("{\"sql\":\"select * from orders where id = ${orderId}\",\"params\":[{\"name\":\"orderId\"}]}");
        dataset.setFields("{\"columns\":[{\"name\":\"id\",\"type\":\"BIGINT\",\"description\":\"订单 ID\"}]}");
        when(analysisDatasetService.findOne("ds-1")).thenReturn(Optional.of(dataset));

        DataApiDocumentDTO document = service.buildDocument(api, "");

        assertThat(document.parameters()).extracting(DataApiDocumentDTO.Parameter::name)
            .containsExactly("orderId", "pageNum", "pageSize");
        assertThat(document.parameters().get(0).required()).isTrue();
        assertThat(document.responseFields()).containsExactly(new DataApiDocumentDTO.Field("id", "BIGINT", "订单 ID"));
    }

    @Test
    void shouldBuildMetricDatasetDocumentWithTimeRangeParameters() {
        DataApiDTO api = baseApi(DataApi.SOURCE_TYPE_DATASET, "metric_dataset", "指标数据集");
        api.setDatasetId("ds-2");
        api.setDatasetType(AnalysisDataset.TYPE_METRIC);
        AnalysisDatasetDTO dataset = new AnalysisDatasetDTO();
        dataset.setType(AnalysisDataset.TYPE_METRIC);
        dataset.setDefinition("{\"metricQuery\":{\"metricCodes\":[\"order_amount\"]}}");
        when(analysisDatasetService.findOne("ds-2")).thenReturn(Optional.of(dataset));

        DataApiDocumentDTO document = service.buildDocument(api, "");

        assertThat(document.parameters()).extracting(DataApiDocumentDTO.Parameter::name)
            .containsExactly("start", "end", "pageNum", "pageSize");
    }

    @Test
    void shouldRenderMarkdownWithParametersExamplesAndErrorCodes() {
        DataApiDTO api = baseApi(DataApi.SOURCE_TYPE_SQL, "order_sql", "SQL 查询");
        api.setSqlText("select * from orders where customer_id = ${customerId}");

        String markdown = service.renderMarkdown(service.buildDocument(api, "http://datay.example.com"));

        assertThat(markdown).contains("# SQL 查询 API 文档");
        assertThat(markdown).contains("/open-api/data/order_sql");
        assertThat(markdown).contains("customerId");
        assertThat(markdown).contains("401");
        assertThat(markdown).contains("curl（Header 鉴权，GET）");
    }

    @Test
    void shouldRenderValidOpenApiStructure() throws Exception {
        DataApiDTO api = baseApi(DataApi.SOURCE_TYPE_TABLE, "order_query", "订单查询");
        api.setSelectedColumns(List.of("id", "amount"));

        byte[] bytes = service.renderOpenApi(service.buildDocument(api, "http://datay.example.com"));
        JsonNode root = objectMapper.readTree(bytes);

        assertThat(root.path("openapi").asText()).isEqualTo("3.0.3");
        assertThat(root.path("servers").get(0).path("url").asText()).isEqualTo("http://datay.example.com");
        assertThat(root.path("paths").path("/open-api/data/{code}").has("get")).isTrue();
        assertThat(root.path("paths").path("/open-api/data/{code}").has("post")).isTrue();
        assertThat(root.path("components").path("securitySchemes").has("bearerAuth")).isTrue();
        assertThat(root.path("components").path("securitySchemes").has("accessTokenAuth")).isTrue();
        assertThat(root.path("paths").path("/open-api/data/{code}").path("get").path("parameters"))
            .anySatisfy(parameter -> assertThat(parameter.path("name").asText()).isEqualTo("pageNum"));
    }

    @Test
    void shouldSanitizeFileNameAndRenderBytes() {
        DataApiDTO api = baseApi(DataApi.SOURCE_TYPE_SQL, "order query/2026", "订单查询");
        when(dataApiService.findOne("api-1")).thenReturn(Optional.of(api));

        DataApiDocumentService.DocumentFile file = service
            .generate("api-1", DataApiDocumentService.DocumentFormat.MARKDOWN, "")
            .orElseThrow();

        assertThat(file.fileName()).isEqualTo("order_query_2026-api.md");
        assertThat(new String(file.content(), StandardCharsets.UTF_8)).contains("# 订单查询 API 文档");
    }

    @Test
    void shouldParseDocumentFormat() {
        assertThat(DataApiDocumentService.DocumentFormat.from("md")).isEqualTo(DataApiDocumentService.DocumentFormat.MARKDOWN);
        assertThat(DataApiDocumentService.DocumentFormat.from("json")).isEqualTo(DataApiDocumentService.DocumentFormat.OPENAPI);
        assertThat(DataApiDocumentService.DocumentFormat.from(null)).isEqualTo(DataApiDocumentService.DocumentFormat.MARKDOWN);
    }

    private DataApiDTO baseApi(String sourceType, String code, String name) {
        DataApiDTO api = new DataApiDTO();
        api.setId("api-1");
        api.setCode(code);
        api.setName(name);
        api.setDescription("测试服务");
        api.setSourceType(sourceType);
        api.setStatus(DataApi.STATUS_ENABLED);
        return api;
    }
}
