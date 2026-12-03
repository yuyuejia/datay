package com.data.datafusion.service.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.service.DataSourceQueryService;
import com.data.datafusion.service.DatasetPersistenceService;
import com.data.datafusion.service.DataSourceService;
import com.data.datafusion.service.MetricQueryService;
import com.data.datafusion.service.RoleDataScopeService;
import com.data.datafusion.service.RoleDatasetScopeService;
import com.data.datafusion.service.dataset.DatasetScopeCondition;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MetricQueryDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * {@link DatasetQueryService} 数据集行级数据权限应用的单元测试。
 */
class DatasetQueryServiceTest {

    private MetricQueryService metricQueryService;
    private DataSourceService dataSourceService;
    private DataSourceQueryService dataSourceQueryService;
    private RoleDatasetScopeService roleDatasetScopeService;
    private RoleDataScopeService roleDataScopeService;
    private DatasetPersistenceService datasetPersistenceService;
    private AnalysisDatasetResolver datasetResolver;
    private DatasetQueryService datasetQueryService;

    @BeforeEach
    void setUp() {
        metricQueryService = mock(MetricQueryService.class);
        dataSourceService = mock(DataSourceService.class);
        dataSourceQueryService = mock(DataSourceQueryService.class);
        roleDatasetScopeService = mock(RoleDatasetScopeService.class);
        roleDataScopeService = mock(RoleDataScopeService.class);
        datasetPersistenceService = mock(DatasetPersistenceService.class);
        datasetResolver = mock(AnalysisDatasetResolver.class);
        datasetQueryService = new DatasetQueryService(
            metricQueryService,
            dataSourceService,
            dataSourceQueryService,
            roleDatasetScopeService,
            roleDataScopeService,
            datasetPersistenceService,
            datasetResolver,
            new ObjectMapper()
        );
    }

    @Test
    void shouldWrapSqlDatasetWithScopePredicate() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of(condition("region", "EQ", "华东")));
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(new LinkedHashMap<>(Map.of("columns", List.of(), "rows", List.of())));

        datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1");

        verify(dataSourceQueryService)
            .executeQuery(
                any(),
                eq("SELECT * FROM (SELECT region, amount FROM orders) dp_dataset WHERE ((region = '华东'))")
            );
    }

    @Test
    void shouldPassScopeConditionsToMetricQuery() throws Exception {
        Map<String, Object> dataset = metricDataset();
        List<DatasetScopeCondition> conditions = List.of(condition("region", "EQ", "华东"));
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(conditions);
        when(metricQueryService.queryDataset(any(), anyList(), any())).thenReturn(
            new LinkedHashMap<>(Map.of("columns", List.of(), "rows", List.of()))
        );

        datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1");

        verify(metricQueryService).queryDataset(any(), eq(conditions), any());
    }

    @Test
    void shouldNotApplyScopeWhenDatasetIdIsNull() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        when(roleDatasetScopeService.resolveConditions(null)).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(new LinkedHashMap<>(Map.of("columns", List.of(), "rows", List.of())));

        Map<String, Object> result = datasetQueryService.query(dataset, null, List.of(), Map.of(), null);

        verify(dataSourceQueryService).executeQuery(any(), eq("SELECT region, amount FROM orders"));
        assertThat(result.get("sql")).isEqualTo("SELECT region, amount FROM orders");
    }

    @Test
    void shouldWrapSqlDatasetWithAllScopeConditionsUsingOr() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(
            List.of(condition("region", "EQ", "华东"), condition("region", "EQ", "华南"))
        );
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(new LinkedHashMap<>(Map.of("columns", List.of(), "rows", List.of())));

        datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1");

        verify(dataSourceQueryService)
            .executeQuery(
                any(),
                eq("SELECT * FROM (SELECT region, amount FROM orders) dp_dataset WHERE ((region = '华东') OR (region = '华南'))")
            );
    }

    @Test
    void shouldRejectElasticsearchWhenScopeConditionsExist() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        DataSourceDTO elasticsearch = dataSource();
        elasticsearch.setType("ELASTICSEARCH");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of(condition("region", "EQ", "华东")));
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(elasticsearch));

        assertThatThrownBy(() -> datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Elasticsearch 数据源暂不支持数据集行级数据权限");
        verify(dataSourceQueryService, never()).executeQuery(any(), any());
    }

    @Test
    void shouldExecuteElasticsearchWhenNoScopeConditionsExist() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        DataSourceDTO elasticsearch = dataSource();
        elasticsearch.setType("ELASTICSEARCH");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(elasticsearch));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(new LinkedHashMap<>(Map.of("columns", List.of(), "rows", List.of())));

        datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1");

        verify(dataSourceQueryService).executeQuery(any(), eq("SELECT region, amount FROM orders"));
    }

    @Test
    void shouldRejectScopeConditionForUnknownDatasetFieldBeforeExecution() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of(condition("unknown", "EQ", "华东")));

        assertThatThrownBy(() -> datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("数据集权限字段不存在：unknown");
        verify(dataSourceService, never()).findOne(any());
        verify(dataSourceQueryService, never()).executeQuery(any(), any());
    }

    @Test
    void shouldRejectInvalidScopeOperatorBeforeExecution() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of(condition("region", "BAD", "华东")));

        assertThatThrownBy(() -> datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不支持的数据集权限运算符");
        verify(dataSourceQueryService, never()).executeQuery(any(), any());
    }

    @Test
    void shouldPushGroupedAggregationToSqlDataset() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(
            new LinkedHashMap<>(Map.of("columns", List.of("region", "amount"), "rows", List.of()))
        );
        DatasetQueryOptions options = new DatasetQueryOptions(
            "amount",
            "desc",
            10,
            0,
            List.of("region"),
            List.of(new DatasetQueryOptions.Aggregation("amount", "sum"))
        );

        Map<String, Object> result = datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1", options);

        verify(dataSourceQueryService)
            .executeQuery(
                any(),
                eq(
                    "SELECT * FROM (SELECT region, SUM(amount) AS amount FROM (SELECT region, amount FROM orders) dp_agg GROUP BY region) dp_sort ORDER BY amount DESC LIMIT 10"
                )
            );
        assertThat(result).containsEntry("aggregated", true);
    }

    @Test
    void shouldPushGlobalAggregationWithoutGroupFields() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(
            new LinkedHashMap<>(Map.of("columns", List.of("amount"), "rows", List.of()))
        );
        DatasetQueryOptions options = new DatasetQueryOptions(
            null,
            null,
            null,
            0,
            List.of(),
            List.of(new DatasetQueryOptions.Aggregation("amount", "avg"))
        );

        Map<String, Object> result = datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1", options);

        verify(dataSourceQueryService)
            .executeQuery(
                any(),
                eq("SELECT ROUND(CAST(AVG(amount) AS DECIMAL(38,10)), 2) AS amount FROM (SELECT region, amount FROM orders) dp_agg")
            );
        assertThat(result).containsEntry("aggregated", true);
    }

    @Test
    void shouldPushDirectFieldFilterToSqlDataset() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(
            new LinkedHashMap<>(Map.of("columns", List.of("region", "amount"), "rows", List.of()))
        );
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "select",
            "targets",
            List.of(Map.of("datasetId", "ds-1", "field", "region", "mode", "client"))
        );

        datasetQueryService.query(dataset, null, List.of(filter), Map.of("f1", "华东"), "lib-1");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sql.capture());
        assertThat(sql.getValue()).contains("region = '华东'");
    }

    @Test
    void shouldPushDirectMetricFieldFilterToDimensionCondition() throws Exception {
        Map<String, Object> dataset = metricDataset();
        dataset.put(
            "metricQuery",
            Map.of(
                "metricCodes",
                List.of("sales_amount"),
                "dimensions",
                List.of(Map.of("dimensionModelCode", "dim_region", "dimensionFieldNames", List.of("region_name")))
            )
        );
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(metricQueryService.query(any(), anyList())).thenReturn(
            new LinkedHashMap<>(Map.of("columns", List.of(), "rows", List.of()))
        );
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "select",
            "targets",
            List.of(Map.of("datasetId", "ds-local", "field", "region_name", "mode", "client"))
        );

        datasetQueryService.query(dataset, null, List.of(filter), Map.of("f1", "华东"), "lib-1");

        ArgumentCaptor<MetricQueryDTO> dto = ArgumentCaptor.forClass(MetricQueryDTO.class);
        verify(metricQueryService).queryDataset(dto.capture(), anyList(), any());
        assertThat(dto.getValue().getFilterConfig())
            .contains("dim_region")
            .contains("region_name")
            .contains("华东");
    }

    @Test
    void shouldPushDirectMetricDateRangeFieldToDimensionCondition() throws Exception {
        Map<String, Object> dataset = metricDataset();
        dataset.put(
            "metricQuery",
            Map.of(
                "metricCodes",
                List.of("sales_amount"),
                "dimensions",
                List.of(Map.of("dimensionModelCode", "dim_date", "dimensionFieldName", "month_name"))
            )
        );
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(metricQueryService.queryDataset(any(), anyList(), any())).thenReturn(rows());
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "dateRange",
            "targets",
            List.of(Map.of("datasetId", "ds-local", "field", "month_name", "mode", "server"))
        );

        datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", Map.of("start", "2025-01-01", "end", "2025-12-31")),
            "lib-1"
        );

        ArgumentCaptor<MetricQueryDTO> dto = ArgumentCaptor.forClass(MetricQueryDTO.class);
        verify(metricQueryService).queryDataset(dto.capture(), anyList(), any());
        assertThat(dto.getValue().getFilterConfig())
            .contains("dim_date")
            .contains("month_name")
            .contains("BETWEEN")
            .contains("2025-01")
            .contains("2025-12")
            .doesNotContain("2025-01-01");
    }

    @Test
    void shouldResolveHierarchyLevelFieldForMetricFieldFilter() throws Exception {
        Map<String, Object> dataset = metricDataset();
        dataset.put(
            "metricQuery",
            Map.of(
                "metricCodes",
                List.of("sales_amount"),
                "dimensions",
                List.of(Map.of("dimensionModelCode", "qs_dim_product_category", "levelIndex", 2))
            )
        );
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(metricQueryService.isDimensionLevelField("qs_dim_product_category", 2, "level2_name")).thenReturn(true);
        when(metricQueryService.queryDataset(any(), anyList(), any())).thenReturn(rows());
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "multiSelect",
            "targets",
            List.of(Map.of("datasetId", "ds-local", "field", "level2_name", "mode", "server"))
        );

        datasetQueryService.query(dataset, null, List.of(filter), Map.of("f1", List.of("厨房电器")), "lib-1");

        ArgumentCaptor<MetricQueryDTO> dto = ArgumentCaptor.forClass(MetricQueryDTO.class);
        verify(metricQueryService).queryDataset(dto.capture(), anyList(), any());
        assertThat(dto.getValue().getFilterConfig())
            .contains("qs_dim_product_category")
            .contains("level2_name")
            .contains("厨房电器");
    }

    @Test
    void shouldLoadSqlDatasetFieldValues() throws Exception {
        when(datasetResolver.resolveDataset(any())).thenReturn(sqlDataset());
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any()))
            .thenReturn(rows(Map.of("dp_value", "华东"), Map.of("dp_value", "华南")))
            .thenReturn(rows(Map.of("cnt", 2)));

        Map<String, Object> result = datasetQueryService.loadFieldValues("lib-1", "region", "华", 1, 20);

        assertThat(result.get("values")).isEqualTo(List.of("华东", "华南"));
        assertThat(result.get("total")).isEqualTo(2L);
        verify(dataSourceQueryService)
            .executeQuery(
                any(),
                eq(
                    "SELECT DISTINCT region AS dp_value FROM (SELECT region, amount FROM orders) dp_values" +
                    " WHERE region IS NOT NULL AND region LIKE '%华%' ORDER BY dp_value LIMIT 20 OFFSET 0"
                )
            );
    }

    @Test
    void shouldLoadMetricDatasetFieldValues() throws Exception {
        when(datasetResolver.resolveDataset(any())).thenReturn(metricDataset());
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(metricQueryService.plan(any()))
            .thenReturn(new MetricQueryService.QueryPlan("SELECT region, sales_amount FROM fact_sales", dataSource(), Map.of()));
        when(dataSourceQueryService.executeQuery(any(), any()))
            .thenReturn(rows(Map.of("dp_value", "华东")))
            .thenReturn(rows(Map.of("cnt", 1)));

        Map<String, Object> result = datasetQueryService.loadFieldValues("lib-1", "region", null, 1, 20);

        assertThat(result.get("values")).isEqualTo(List.of("华东"));
        assertThat(result.get("total")).isEqualTo(1L);
        verify(metricQueryService).plan(any());
    }

    @Test
    void shouldRejectUnknownFieldWhenLoadingFieldValues() {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("fields", "{\"columns\":[{\"name\":\"region\"}]}");
        when(datasetResolver.resolveDataset(any())).thenReturn(dataset);

        assertThatThrownBy(() -> datasetQueryService.loadFieldValues("lib-1", "unknown", null, 1, 20))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("数据集字段不存在");
    }


    @Test
    void shouldKeepScopeWhenApplyingColumnFilterSortAndLimit() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of(condition("region", "EQ", "华东")));
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows());
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("datasetId", "ds-1");
        target.put("field", "amount");
        target.put("mode", "server");
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("id", "amount_filter");
        filter.put("type", "numberRange");
        filter.put("targets", List.of(target));
        Map<String, Object> filterValues = Map.of("amount_filter", Map.of("min", 100, "max", 200));

        datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            filterValues,
            "lib-1",
            new DatasetQueryOptions("amount", "desc", 10, null)
        );

        org.mockito.ArgumentCaptor<String> sqlCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sqlCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertThat(sql).contains("dp_dataset WHERE ((region = '华东'))");
        assertThat(sql).contains("dp_filter WHERE ((amount BETWEEN 100 AND 200))");
        assertThat(sql).contains("dp_sort ORDER BY amount DESC LIMIT 10");
        assertThat(sql.indexOf("dp_dataset")).isLessThan(sql.indexOf("dp_filter"));
        assertThat(sql.indexOf("dp_filter")).isLessThan(sql.indexOf("dp_sort"));
    }


    @Test
    void shouldApplySplitRangeFieldsForSqlDataset() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("sql", "SELECT start_date, end_date, amount FROM orders");
        dataset.put("fields", "{\"columns\":[{\"name\":\"start_date\"},{\"name\":\"end_date\"},{\"name\":\"amount\"}]}");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows());
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("datasetId", "ds-1");
        target.put("field", "start_date");
        target.put("fieldEnd", "end_date");
        target.put("mode", "server");
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "dateRange",
            "targets",
            List.of(target)
        );

        datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", Map.of("start", "2025-01-01", "end", "2025-12-31")),
            "lib-1"
        );

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sqlCaptor.capture());
        assertThat(sqlCaptor.getValue())
            .contains("dp_filter WHERE ((start_date >= '2025-01-01') AND (end_date <= '2025-12-31'))");
    }

    @Test
    void shouldApplyDateTimeRangeForSqlDataset() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("sql", "SELECT created_at, amount FROM orders");
        dataset.put("fields", "{\"columns\":[{\"name\":\"created_at\"},{\"name\":\"amount\"}]}");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows());
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "dateRange",
            "targets",
            List.of(Map.of("datasetId", "ds-1", "field", "created_at", "mode", "server"))
        );

        datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", Map.of("start", "2025-01-01 08:30:00", "end", "2025-12-31 18:45:59")),
            "lib-1"
        );

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sqlCaptor.capture());
        assertThat(sqlCaptor.getValue())
            .contains(
                "dp_filter WHERE ((created_at BETWEEN '2025-01-01 08:30:00' AND '2025-12-31 18:45:59'))"
            );
    }

    @Test
    void shouldApplyDateTimeToSplitRangeFields() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("sql", "SELECT start_time, end_time, amount FROM orders");
        dataset.put("fields", "{\"columns\":[{\"name\":\"start_time\"},{\"name\":\"end_time\"},{\"name\":\"amount\"}]}");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows());
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("datasetId", "ds-1");
        target.put("field", "start_time");
        target.put("fieldEnd", "end_time");
        target.put("mode", "server");
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "dateRange",
            "targets",
            List.of(target)
        );

        datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", Map.of("start", "2025-01-01 08:30:00", "end", "2025-12-31 18:45:59")),
            "lib-1"
        );

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sqlCaptor.capture());
        assertThat(sqlCaptor.getValue())
            .contains(
                "dp_filter WHERE ((start_time >= '2025-01-01 08:30:00') AND (end_time <= '2025-12-31 18:45:59'))"
            );
    }

    @Test
    void shouldUseSingleFieldBetweenWhenStartAndEndFieldsAreSame() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("sql", "SELECT order_date, amount FROM orders");
        dataset.put("fields", "{\"columns\":[{\"name\":\"order_date\"},{\"name\":\"amount\"}]}");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows());
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "dateRange",
            "targets",
            List.of(
                Map.of(
                    "datasetId",
                    "ds-1",
                    "field",
                    "order_date",
                    "fieldEnd",
                    "order_date",
                    "mode",
                    "server"
                )
            )
        );

        datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", Map.of("start", "2025-01-01", "end", "2025-12-31")),
            "lib-1"
        );

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sqlCaptor.capture());
        assertThat(sqlCaptor.getValue())
            .contains("dp_filter WHERE ((order_date BETWEEN '2025-01-01' AND '2025-12-31'))");
    }

    @Test
    void shouldBindSqlParamStartAndEndForRangeFilter() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put(
            "sql",
            "SELECT * FROM orders WHERE start_date >= '${start_date}' AND end_date <= '${end_date}'"
        );
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows());
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "dateRange",
            "targets",
            List.of(
                Map.of(
                    "datasetId",
                    "ds-1",
                    "mode",
                    "server",
                    "pushdown",
                    Map.of("kind", "sqlParam", "param", "start_date", "paramEnd", "end_date")
                )
            )
        );

        datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", Map.of("start", "2025-01-01", "end", "2025-12-31")),
            "lib-1"
        );

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sqlCaptor.capture());
        assertThat(sqlCaptor.getValue())
            .contains("start_date >= '2025-01-01'")
            .contains("end_date <= '2025-12-31'");
    }

    @Test
    void shouldBindDateTimeSqlParamsForRangeFilter() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put(
            "sql",
            "SELECT * FROM orders WHERE created_at >= '${start_time}' AND created_at <= '${end_time}'"
        );
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows());
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "dateRange",
            "targets",
            List.of(
                Map.of(
                    "datasetId",
                    "ds-1",
                    "mode",
                    "server",
                    "pushdown",
                    Map.of("kind", "sqlParam", "param", "start_time", "paramEnd", "end_time")
                )
            )
        );

        datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", Map.of("start", "2025-01-01 08:30:00", "end", "2025-12-31 18:45:59")),
            "lib-1"
        );

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sqlCaptor.capture());
        assertThat(sqlCaptor.getValue())
            .contains("created_at >= '2025-01-01 08:30:00'")
            .contains("created_at <= '2025-12-31 18:45:59'");
    }

    @Test
    void shouldKeepMetricScopeWhenApplyingLimit() throws Exception {
        Map<String, Object> dataset = metricDataset();
        List<DatasetScopeCondition> conditions = List.of(condition("region", "EQ", "华东"));
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(conditions);
        when(metricQueryService.queryDataset(any(), anyList(), any())).thenReturn(rows());

        datasetQueryService.query(
            dataset,
            null,
            List.of(),
            Map.of(),
            "lib-1",
            new DatasetQueryOptions(null, null, 10, null)
        );

        ArgumentCaptor<DatasetQueryOptions> options = ArgumentCaptor.forClass(DatasetQueryOptions.class);
        verify(metricQueryService).queryDataset(any(), eq(conditions), options.capture());
        assertThat(options.getValue().limit()).isEqualTo(10);
    }

    @Test
    void shouldBindApiSqlParametersAndApplyPagination() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("sql", "SELECT region, amount FROM orders WHERE status = '${status}'");
        when(datasetResolver.resolveDataset(Map.of("refId", "lib-1"))).thenReturn(dataset);
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource()));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows());

        datasetQueryService.queryForApi(
            "lib-1",
            Map.of("status", "PAID"),
            new DatasetQueryOptions(null, null, 10, 0)
        );

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(any(), sql.capture());
        assertThat(sql.getValue()).contains("WHERE status = 'PAID'").contains("LIMIT 10");
    }

    @Test
    void shouldRejectMissingApiSqlParameter() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("sql", "SELECT region FROM orders WHERE status = '${status}'");
        when(datasetResolver.resolveDataset(Map.of("refId", "lib-1"))).thenReturn(dataset);
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());

        assertThatThrownBy(() -> datasetQueryService.queryForApi("lib-1", Map.of(), DatasetQueryOptions.NONE))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("缺少参数：status");
        verify(dataSourceQueryService, never()).executeQuery(any(), any());
    }

    @Test
    void shouldOverrideMetricTimeRangeForApi() throws Exception {
        Map<String, Object> dataset = metricDataset();
        when(datasetResolver.resolveDataset(Map.of("refId", "lib-1"))).thenReturn(dataset);
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(metricQueryService.queryDataset(any(), anyList(), any())).thenReturn(rows());

        datasetQueryService.queryForApi(
            "lib-1",
            Map.of("start", "2026-01-01", "end", "2026-12-31"),
            DatasetQueryOptions.NONE
        );

        ArgumentCaptor<MetricQueryDTO> dto = ArgumentCaptor.forClass(MetricQueryDTO.class);
        verify(metricQueryService).queryDataset(dto.capture(), anyList(), any());
        assertThat(dto.getValue().getTimeRange().getStart()).isEqualTo("2026-01-01");
        assertThat(dto.getValue().getTimeRange().getEnd()).isEqualTo("2026-12-31");
    }

    @Test
    void shouldReadPersistedSqlDatasetWhenReady() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("persistEnabled", true);
        dataset.put("persistTargetDataSourceId", "target-1");
        dataset.put("persistTargetSchema", "main");
        dataset.put("persistTargetTable", "result_table");
        DataSourceDTO target = new DataSourceDTO();
        target.setId("target-1");
        target.setType("DUCKDB");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(List.of());
        when(datasetPersistenceService.isPersistedUsable("ds-1")).thenReturn(true);
        when(dataSourceService.findOne("target-1")).thenReturn(Optional.of(target));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows(Map.of("region", "华东")));

        Map<String, Object> result = datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1");

        assertThat(result).containsEntry("persisted", true);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(eq(target), sql.capture());
        assertThat(sql.getValue()).contains("SELECT * FROM \"main\".\"result_table\"");
    }

    @Test
    void shouldReadPersistedSqlDatasetUsingRefIdWhenDashboardAliasDiffers() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("id", "ds-local");
        dataset.put("refId", "lib-1");
        dataset.put("persistEnabled", true);
        dataset.put("persistTargetDataSourceId", "target-1");
        dataset.put("persistTargetSchema", "main");
        dataset.put("persistTargetTable", "result_table");
        DataSourceDTO target = new DataSourceDTO();
        target.setId("target-1");
        target.setType("DUCKDB");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(List.of());
        when(datasetPersistenceService.isPersistedUsable("lib-1")).thenReturn(true);
        when(datasetPersistenceService.isPersistedUsable("ds-local")).thenReturn(false);
        when(dataSourceService.findOne("target-1")).thenReturn(Optional.of(target));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows(Map.of("region", "华东")));

        Map<String, Object> result = datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1");

        assertThat(result).containsEntry("persisted", true);
        verify(datasetPersistenceService).isPersistedUsable("lib-1");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(eq(target), sql.capture());
        assertThat(sql.getValue()).contains("SELECT * FROM \"main\".\"result_table\"");
    }

    @Test
    void shouldReadPersistedMetricDatasetWithDirectFieldFilter() throws Exception {
        Map<String, Object> dataset = metricDataset();
        dataset.put("fields", "{\"columns\":[{\"name\":\"level2_name\"},{\"name\":\"qs_sales_amount\"}]}");
        dataset.put("persistEnabled", true);
        dataset.put("persistTargetDataSourceId", "target-1");
        dataset.put("persistTargetSchema", "main");
        dataset.put("persistTargetTable", "result_table");
        DataSourceDTO target = new DataSourceDTO();
        target.setId("target-1");
        target.setType("DUCKDB");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(List.of());
        when(datasetPersistenceService.isPersistedUsable("lib-1")).thenReturn(true);
        when(dataSourceService.findOne("target-1")).thenReturn(Optional.of(target));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows(Map.of("level2_name", "厨房电器")));
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "multiSelect",
            "targets",
            List.of(Map.of("datasetId", "ds-local", "field", "level2_name", "mode", "server"))
        );

        Map<String, Object> result = datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", List.of("厨房电器")),
            "lib-1"
        );

        assertThat(result).containsEntry("persisted", true);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(eq(target), sql.capture());
        assertThat(sql.getValue())
            .contains("SELECT * FROM \"main\".\"result_table\"")
            .contains("dp_filter WHERE ((level2_name = '厨房电器'))");
        verify(metricQueryService, never()).queryDataset(any(), anyList(), any());
    }

    @Test
    void shouldReadPersistedMetricDatasetWithDateTimeRangeFieldFilter() throws Exception {
        Map<String, Object> dataset = metricDataset();
        dataset.put("fields", "{\"columns\":[{\"name\":\"month_name\"},{\"name\":\"qs_sales_amount\"}]}");
        dataset.put("persistEnabled", true);
        dataset.put("persistTargetDataSourceId", "target-1");
        dataset.put("persistTargetSchema", "main");
        dataset.put("persistTargetTable", "result_table");
        DataSourceDTO target = new DataSourceDTO();
        target.setId("target-1");
        target.setType("DUCKDB");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(List.of());
        when(datasetPersistenceService.isPersistedUsable("lib-1")).thenReturn(true);
        when(dataSourceService.findOne("target-1")).thenReturn(Optional.of(target));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows(Map.of("month_name", "2025-01")));
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "dateRange",
            "targets",
            List.of(Map.of("datasetId", "ds-local", "field", "month_name", "mode", "server"))
        );

        Map<String, Object> result = datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", Map.of("start", "2025-01-01 08:30:00", "end", "2025-12-31 18:45:59")),
            "lib-1"
        );

        assertThat(result).containsEntry("persisted", true);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(eq(target), sql.capture());
        assertThat(sql.getValue())
            .contains("SELECT * FROM \"main\".\"result_table\"")
            .contains("dp_filter WHERE ((month_name BETWEEN '2025-01' AND '2025-12'))");
        verify(metricQueryService, never()).queryDataset(any(), anyList(), any());
    }

    @Test
    void shouldReadPersistedSqlDatasetWithDirectFieldFilter() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("persistEnabled", true);
        dataset.put("persistTargetDataSourceId", "target-1");
        dataset.put("persistTargetSchema", "main");
        dataset.put("persistTargetTable", "result_table");
        DataSourceDTO target = new DataSourceDTO();
        target.setId("target-1");
        target.setType("DUCKDB");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(List.of());
        when(datasetPersistenceService.isPersistedUsable("ds-1")).thenReturn(true);
        when(dataSourceService.findOne("target-1")).thenReturn(Optional.of(target));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows(Map.of("region", "华东")));
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "multiSelect",
            "targets",
            List.of(Map.of("datasetId", "ds-1", "field", "region", "mode", "server"))
        );

        Map<String, Object> result = datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", List.of("华东")),
            "lib-1"
        );

        assertThat(result).containsEntry("persisted", true);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(eq(target), sql.capture());
        assertThat(sql.getValue())
            .contains("SELECT * FROM \"main\".\"result_table\"")
            .contains("dp_filter WHERE ((region = '华东'))");
    }

    @Test
    void shouldReadPersistedSqlDatasetWithSplitRangeFields() throws Exception {
        Map<String, Object> dataset = sqlDataset();
        dataset.put("fields", "{\"columns\":[{\"name\":\"start_date\"},{\"name\":\"end_date\"}]}");
        dataset.put("persistEnabled", true);
        dataset.put("persistTargetDataSourceId", "target-1");
        dataset.put("persistTargetSchema", "main");
        dataset.put("persistTargetTable", "result_table");
        DataSourceDTO target = new DataSourceDTO();
        target.setId("target-1");
        target.setType("DUCKDB");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(List.of());
        when(datasetPersistenceService.isPersistedUsable("ds-1")).thenReturn(true);
        when(dataSourceService.findOne("target-1")).thenReturn(Optional.of(target));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(rows());
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "dateRange",
            "targets",
            List.of(
                Map.of(
                    "datasetId",
                    "ds-1",
                    "field",
                    "start_date",
                    "fieldEnd",
                    "end_date",
                    "mode",
                    "server"
                )
            )
        );

        Map<String, Object> result = datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", Map.of("start", "2025-01-01", "end", "2025-12-31")),
            "lib-1"
        );

        assertThat(result).containsEntry("persisted", true);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(dataSourceQueryService).executeQuery(eq(target), sql.capture());
        assertThat(sql.getValue())
            .contains("dp_filter WHERE ((start_date >= '2025-01-01') AND (end_date <= '2025-12-31'))");
    }

    @Test
    void shouldFallbackLiveForMetricTimePushdown() throws Exception {
        Map<String, Object> dataset = metricDataset();
        dataset.put("fields", "{\"columns\":[{\"name\":\"level2_name\"}]}");
        dataset.put("persistEnabled", true);
        dataset.put("persistTargetDataSourceId", "target-1");
        dataset.put("persistTargetSchema", "main");
        dataset.put("persistTargetTable", "result_table");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(List.of());
        when(metricQueryService.queryDataset(any(), anyList(), any())).thenReturn(rows());
        Map<String, Object> filter = Map.of(
            "id",
            "f1",
            "type",
            "dateRange",
            "targets",
            List.of(Map.of("datasetId", "ds-local", "mode", "server", "pushdown", Map.of("kind", "metricTime")))
        );

        datasetQueryService.query(
            dataset,
            null,
            List.of(filter),
            Map.of("f1", Map.of("start", "2025-01-01 08:30:00", "end", "2025-12-31 18:45:59")),
            "lib-1"
        );

        verify(datasetPersistenceService, never()).isPersistedUsable("lib-1");
        ArgumentCaptor<MetricQueryDTO> dtoCaptor = ArgumentCaptor.forClass(MetricQueryDTO.class);
        verify(metricQueryService).queryDataset(dtoCaptor.capture(), anyList(), any());
        assertThat(dtoCaptor.getValue().getTimeRange().getStart()).isEqualTo("2025-01-01 08:30:00");
        assertThat(dtoCaptor.getValue().getTimeRange().getEnd()).isEqualTo("2025-12-31 18:45:59");
    }

    @Test
    void shouldFallbackLiveForScopedMetricDataset() throws Exception {
        Map<String, Object> dataset = metricDataset();
        dataset.put("persistEnabled", true);
        dataset.put("persistTargetDataSourceId", "target-1");
        dataset.put("persistTargetTable", "result_table");
        when(roleDatasetScopeService.resolveConditions("lib-1")).thenReturn(List.of());
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(
            List.of(new com.data.datafusion.service.metric.ScopedDimension())
        );
        when(metricQueryService.queryDataset(any(), anyList(), any())).thenReturn(rows());

        datasetQueryService.query(dataset, null, List.of(), Map.of(), "lib-1");

        verify(datasetPersistenceService, never()).isPersistedUsable("ds-local");
        verify(metricQueryService).queryDataset(any(), anyList(), any());
    }

    @SafeVarargs
    private Map<String, Object> rows(Map<String, Object>... rowItems) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("columns", List.of());
        result.put("rows", List.of(rowItems));
        return result;
    }

    private Map<String, Object> sqlDataset() {
        Map<String, Object> dataset = new LinkedHashMap<>();
        dataset.put("id", "ds-1");
        dataset.put("type", "SQL");
        dataset.put("sql", "SELECT region, amount FROM orders");
        dataset.put("dataSourceId", "source-1");
        dataset.put("fields", "{\"columns\":[{\"name\":\"region\"},{\"name\":\"amount\"}]}");
        return dataset;
    }

    private Map<String, Object> metricDataset() {
        Map<String, Object> dataset = new LinkedHashMap<>();
        dataset.put("id", "ds-local");
        dataset.put("refId", "lib-1");
        dataset.put("type", "METRIC");
        dataset.put("fields", "{\"columns\":[{\"name\":\"region\"}]}");
        dataset.put("metricQuery", Map.of("metricCodes", List.of("sales_amount")));
        return dataset;
    }

    private DataSourceDTO dataSource() {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setId("source-1");
        dto.setType("MYSQL");
        return dto;
    }

    private DatasetScopeCondition condition(String fieldName, String operator, String value) {
        DatasetScopeCondition condition = new DatasetScopeCondition();
        condition.setFieldName(fieldName);
        condition.setOperator(operator);
        condition.setValue(value);
        return condition;
    }
}
