package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.DataModel;
import com.data.datafusion.domain.DimensionRole;
import com.data.datafusion.domain.Metric;
import com.data.datafusion.domain.ModelField;
import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.repository.DimensionRoleRepository;
import com.data.datafusion.repository.MetricRepository;
import com.data.datafusion.repository.ModelFieldRepository;
import com.data.datafusion.service.dataset.DatasetScopeCondition;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MetricQueryDTO;
import com.data.datafusion.service.dto.MetricQueryFieldDTO;
import com.data.datafusion.service.dto.MetricQueryTimeRangeDTO;
import com.data.datafusion.service.metric.MetricFilterCondition;
import com.data.datafusion.service.metric.ScopedDimension;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * {@link MetricQueryService} 查询 SQL 生成的单元测试。
 */
class MetricQueryServiceTest {

    private MetricRepository metricRepository;
    private DataModelRepository dataModelRepository;
    private ModelFieldRepository modelFieldRepository;
    private DimensionRoleRepository dimensionRoleRepository;
    private RoleDataScopeService roleDataScopeService;
    private DataSourceQueryService dataSourceQueryService;
    private DataSourceService dataSourceService;
    private MetricQueryService metricQueryService;

    private Metric salesAmount;
    private Metric salesQuantity;
    private Metric avgPrice;
    private DataModel factModel;

    @BeforeEach
    void setUp() {
        metricRepository = mock(MetricRepository.class);
        dataModelRepository = mock(DataModelRepository.class);
        modelFieldRepository = mock(ModelFieldRepository.class);
        dimensionRoleRepository = mock(DimensionRoleRepository.class);
        roleDataScopeService = mock(RoleDataScopeService.class);
        dataSourceQueryService = mock(DataSourceQueryService.class);
        dataSourceService = mock(DataSourceService.class);
        metricQueryService = new MetricQueryService(
            metricRepository,
            dataModelRepository,
            modelFieldRepository,
            dimensionRoleRepository,
            dataSourceService,
            dataSourceQueryService,
            new ObjectMapper(),
            roleDataScopeService
        );

        factModel = new DataModel();
        factModel.setId("3101");
        factModel.setCode("fact_sales_order_item");
        factModel.setModelType("DWD");
        factModel.setName("销售订单明细事实表");
        factModel.setSchemaName("main");
        factModel.setTableName("fact_sales_order_item");
        factModel.setTimeFieldName("order_date_sk");

        DataModel dimProduct = new DataModel();
        dimProduct.setId("3003");
        dimProduct.setCode("dim_product");
        dimProduct.setName("商品维度");
        dimProduct.setSchemaName("main");
        dimProduct.setTableName("dim_product");

        ModelField orderStatus = new ModelField();
        orderStatus.setFieldName("order_status");
        ModelField productSk = new ModelField();
        productSk.setFieldName("product_sk");
        productSk.setDimensionModelId("3003");
        ModelField customerSk = new ModelField();
        customerSk.setFieldName("customer_sk");
        customerSk.setDimensionModelId("3001");
        ModelField orderDateSk = new ModelField();
        orderDateSk.setFieldName("order_date_sk");
        ModelField category = new ModelField();
        category.setFieldName("category_l1");
        ModelField productPk = new ModelField();
        productPk.setFieldName("product_sk");
        productPk.setIsPrimaryKey(true);

        DataModel dimCustomer = new DataModel();
        dimCustomer.setId("3001");
        dimCustomer.setCode("dim_customer");
        dimCustomer.setName("客户维度");
        dimCustomer.setSchemaName("main");
        dimCustomer.setTableName("dim_customer");

        when(dataModelRepository.findById("3101")).thenReturn(Optional.of(factModel));
        when(dataModelRepository.findById("3003")).thenReturn(Optional.of(dimProduct));
        when(dataModelRepository.findById("3001")).thenReturn(Optional.of(dimCustomer));
        when(dataModelRepository.findFirstByCode("dim_product")).thenReturn(Optional.of(dimProduct));
        when(dataModelRepository.findFirstByCode("dim_customer")).thenReturn(Optional.of(dimCustomer));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3101"))
            .thenReturn(List.of(orderStatus, productSk, customerSk, orderDateSk));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3003")).thenReturn(List.of(productPk, category));

        salesAmount = atomic("2610", "sales_amount", "SUM(amount)");
        salesQuantity = atomic("2611", "sales_quantity", "SUM(quantity)");
        avgPrice = new Metric();
        avgPrice.setId("2615");
        avgPrice.setCode("avg_selling_price");
        avgPrice.setName("平均销售价格");
        avgPrice.setMetricType(Metric.TYPE_DERIVED);
        avgPrice.setFormula("${sales_amount} / ${sales_quantity}");

        when(metricRepository.findAll()).thenReturn(List.of(salesAmount, salesQuantity, avgPrice));
        when(metricRepository.findByCode("sales_amount")).thenReturn(Optional.of(salesAmount));
        when(metricRepository.findByCode("sales_quantity")).thenReturn(Optional.of(salesQuantity));
        when(metricRepository.findByCode("avg_selling_price")).thenReturn(Optional.of(avgPrice));
    }

    private Metric atomic(String id, String code, String formula) {
        Metric metric = new Metric();
        metric.setId(id);
        metric.setCode(code);
        metric.setName(code);
        metric.setMetricType(Metric.TYPE_ATOMIC);
        metric.setFactModelId("3101");
        metric.setFormula(formula);
        return metric;
    }

    @Test
    void shouldBuildAtomicSqlWithDimensionFilterAndTimeRange() {
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));

        MetricQueryFieldDTO dimension = new MetricQueryFieldDTO();
        dimension.setFactFieldName("product_sk");
        dimension.setDimensionModelCode("dim_product");
        dimension.setDimensionFieldName("category_l1");
        dto.setDimensions(List.of(dimension));
        dto.setFilterConfig(
            "{\"conditions\":[{\"type\":\"DIMENSION\",\"dimensionModelCode\":\"dim_product\",\"dimensionFieldName\":\"category_l1\",\"operator\":\"EQ\",\"value\":\"电子产品\",\"logic\":\"AND\"}]}"
        );
        MetricQueryTimeRangeDTO timeRange = new MetricQueryTimeRangeDTO();
        timeRange.setStart("20240101");
        timeRange.setEnd("20241231");
        dto.setTimeRange(timeRange);

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("d0.category_l1 AS category_l1");
        assertThat(sql).doesNotContain("category_l1_1");
        assertThat(sql).contains("AS sales_amount");
        assertThat(sql).contains("FROM main.fact_sales_order_item f");
        assertThat(sql).contains("LEFT JOIN main.dim_product d0 ON f.product_sk = d0.product_sk");
        assertThat(sql).contains("GROUP BY d0.category_l1");
        assertThat(sql).doesNotContain("GROUP BY d0.product_sk");
        assertThat(sql).contains("d0.category_l1 = '电子产品'");
        assertThat(sql).contains("f.order_date_sk BETWEEN 20240101 AND 20241231");
    }

    @Test
    void shouldDefaultToPrimaryKeyWhenNoDisplayField() {
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryFieldDTO dimension = new MetricQueryFieldDTO();
        dimension.setDimensionModelCode("dim_product");
        dto.setDimensions(List.of(dimension));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("d0.product_sk AS product_sk");
        assertThat(sql).contains("GROUP BY d0.product_sk");
    }

    @Test
    void shouldBuildDerivedSqlBySubstitutingReferencedMetrics() {
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("avg_selling_price"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("AS avg_selling_price");
        assertThat(sql).contains("(SUM(amount))");
        assertThat(sql).contains("(SUM(quantity))");
        assertThat(sql).doesNotContain("${");
    }

    @Test
    void shouldIgnoreTimeRangeWhenFactModelHasNoTimeField() {
        DataModel noTimeFact = new DataModel();
        noTimeFact.setId("3101");
        noTimeFact.setModelType("DWD");
        noTimeFact.setSchemaName("main");
        noTimeFact.setTableName("fact_sales_order_item");
        when(dataModelRepository.findById("3101")).thenReturn(Optional.of(noTimeFact));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryTimeRangeDTO timeRange = new MetricQueryTimeRangeDTO();
        timeRange.setStart("20240101");
        timeRange.setEnd("20241231");
        dto.setTimeRange(timeRange);

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).doesNotContain("BETWEEN");
        assertThat(sql).doesNotContain("order_date_sk");
    }

    @Test
    void shouldNormalizeNumericTimeFieldDateValues() {
        DataModel factModel = new DataModel();
        factModel.setId("3101");
        factModel.setModelType("DWD");
        factModel.setSchemaName("main");
        factModel.setTableName("fact_sales_order_item");
        factModel.setTimeFieldName("order_date_sk");
        when(dataModelRepository.findById("3101")).thenReturn(Optional.of(factModel));

        ModelField orderDateSk = new ModelField();
        orderDateSk.setFieldName("order_date_sk");
        orderDateSk.setFieldType("BIGINT");
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3101")).thenReturn(List.of(orderDateSk));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryTimeRangeDTO timeRange = new MetricQueryTimeRangeDTO();
        timeRange.setStart("2024-01-01");
        timeRange.setEnd("2024-12-31");
        dto.setTimeRange(timeRange);

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("f.order_date_sk BETWEEN 20240101 AND 20241231");
    }

    @Test
    void shouldConvertTimeRangeByFieldType() {
        DataModel factModel = new DataModel();
        factModel.setId("3101");
        factModel.setModelType("DWD");
        factModel.setSchemaName("main");
        factModel.setTableName("fact_sales_order_item");
        factModel.setTimeFieldName("order_date");
        when(dataModelRepository.findById("3101")).thenReturn(Optional.of(factModel));

        ModelField orderDate = new ModelField();
        orderDate.setFieldName("order_date");
        orderDate.setFieldType("DATE");
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3101")).thenReturn(List.of(orderDate));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryTimeRangeDTO timeRange = new MetricQueryTimeRangeDTO();
        timeRange.setStart("2024-01-01 00:00:00");
        timeRange.setEnd("2024-12-31 23:59:59");
        dto.setTimeRange(timeRange);

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("f.order_date BETWEEN '2024-01-01' AND '2024-12-31'");
    }

    @Test
    void shouldBuildMultiFactSqlWithCommonDimensions() {
        DataModel orderFact = new DataModel();
        orderFact.setId("3100");
        orderFact.setModelType("DWD");
        orderFact.setName("销售订单事实表");
        orderFact.setSchemaName("main");
        orderFact.setTableName("fact_sales_order");

        ModelField orderProductSk = new ModelField();
        orderProductSk.setFieldName("product_sk");
        orderProductSk.setDimensionModelId("3003");
        ModelField orderAmount = new ModelField();
        orderAmount.setFieldName("order_amount");

        Metric orderMetric = atomic("2700", "order_amount_metric", "SUM(order_amount)");
        orderMetric.setFactModelId("3100");

        when(dataModelRepository.findById("3100")).thenReturn(Optional.of(orderFact));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3100")).thenReturn(List.of(orderProductSk, orderAmount));
        when(metricRepository.findAll()).thenReturn(List.of(salesAmount, salesQuantity, avgPrice, orderMetric));
        when(metricRepository.findByCode("order_amount_metric")).thenReturn(Optional.of(orderMetric));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount", "order_amount_metric"));
        MetricQueryFieldDTO dimension = new MetricQueryFieldDTO();
        dimension.setDimensionModelCode("dim_product");
        dimension.setDimensionFieldName("category_l1");
        dto.setDimensions(List.of(dimension));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("FULL OUTER JOIN");
        assertThat(sql).contains("COALESCE");
        assertThat(sql).contains("t0.key_0 = t1.key_0");
        assertThat(sql).contains("dim_0_category_l1");
        assertThat(sql).contains("t0.sales_amount");
        assertThat(sql).contains("t1.order_amount_metric");
        assertThat(sql).contains("main.fact_sales_order_item");
        assertThat(sql).contains("main.fact_sales_order");
    }

    @Test
    void shouldAggregateHierarchyDimensionByLevel() {
        DataModel dimRegion = new DataModel();
        dimRegion.setId("4000");
        dimRegion.setCode("dim_region");
        dimRegion.setName("地区维度");
        dimRegion.setSchemaName("main");
        dimRegion.setTableName("dim_region");
        dimRegion.setDimensionKind("HIERARCHY");
        dimRegion.setLevelCount(2);

        ModelField regionSk = new ModelField();
        regionSk.setFieldName("region_sk");
        regionSk.setDimensionModelId("4000");

        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3101")).thenReturn(List.of(regionSk));
        when(dataModelRepository.findFirstByCode("dim_region")).thenReturn(Optional.of(dimRegion));
        when(dataModelRepository.findById("4000")).thenReturn(Optional.of(dimRegion));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("4000"))
            .thenReturn(
                List.of(
                    hierarchyField("level1_id", "LEVEL_ID", 1, false),
                    hierarchyField("level1_name", "LEVEL_NAME", 1, false),
                    hierarchyField("level2_id", "LEVEL_ID", 2, false),
                    hierarchyField("level2_name", "LEVEL_NAME", 2, false),
                    hierarchyField("member_id", "MEMBER_ID", null, true),
                    hierarchyField("member_name", "MEMBER_NAME", null, false),
                    hierarchyField("hierarchy", "HIERARCHY", null, false)
                )
            );

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryFieldDTO dimension = new MetricQueryFieldDTO();
        dimension.setDimensionModelCode("dim_region");
        dimension.setLevelIndex(1);
        dto.setDimensions(List.of(dimension));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("LEFT JOIN main.dim_region d0 ON f.region_sk = d0.member_id");
        assertThat(sql).contains("d0.level1_name AS level1_name");
        assertThat(sql).contains("GROUP BY d0.level1_id, d0.level1_name");

        MetricQueryFieldDTO multiFieldDimension = new MetricQueryFieldDTO();
        multiFieldDimension.setDimensionModelCode("dim_region");
        multiFieldDimension.setDimensionFieldNames(List.of("level1_name", "level2_name"));
        dto.setDimensions(List.of(multiFieldDimension));

        String multiFieldSql = metricQueryService.buildSqlFor(dto);
        assertThat(multiFieldSql).contains("d0.level1_name AS level1_name");
        assertThat(multiFieldSql).contains("d0.level2_name AS level2_name");
        assertThat(multiFieldSql).contains("GROUP BY d0.level1_name, d0.level2_name");
    }

    @Test
    void shouldRecognizeHierarchyLevelFieldForDimensionFilter() {
        DataModel dimCategory = new DataModel();
        dimCategory.setId("4001");
        dimCategory.setCode("dim_category");
        dimCategory.setName("商品分类维度");
        dimCategory.setSchemaName("main");
        dimCategory.setTableName("dim_category");
        dimCategory.setDimensionKind("HIERARCHY");
        dimCategory.setLevelCount(2);

        when(dataModelRepository.findFirstByCode("dim_category")).thenReturn(Optional.of(dimCategory));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("4001"))
            .thenReturn(
                List.of(
                    hierarchyField("level1_id", "LEVEL_ID", 1, false),
                    hierarchyField("level1_name", "LEVEL_NAME", 1, false),
                    hierarchyField("level2_id", "LEVEL_ID", 2, false),
                    hierarchyField("level2_name", "LEVEL_NAME", 2, false),
                    hierarchyField("member_id", "MEMBER_ID", null, true),
                    hierarchyField("member_name", "MEMBER_NAME", null, false)
                )
            );

        assertThat(metricQueryService.isDimensionLevelField("dim_category", 2, "level2_name")).isTrue();
        assertThat(metricQueryService.isDimensionLevelField("dim_category", 2, "level2_id")).isTrue();
        assertThat(metricQueryService.isDimensionLevelField("dim_category", 2, "level1_name")).isFalse();
        assertThat(metricQueryService.isDimensionLevelField("dim_category", 2, "member_name")).isFalse();
        assertThat(metricQueryService.isDimensionLevelField("dim_category", null, "level2_name")).isFalse();
        assertThat(metricQueryService.isDimensionLevelField("missing_dim", 2, "level2_name")).isFalse();
    }

    @Test
    void shouldGroupByTimeDimensionPeriodFields() {
        DataModel dimDate = new DataModel();
        dimDate.setId("3000");
        dimDate.setCode("dim_date");
        dimDate.setName("日期维度");
        dimDate.setSchemaName("main");
        dimDate.setTableName("dim_date");

        ModelField dateSk = new ModelField();
        dateSk.setFieldName("date_sk");
        dateSk.setIsPrimaryKey(true);
        ModelField year = new ModelField();
        year.setFieldName("year");
        ModelField month = new ModelField();
        month.setFieldName("month");

        ModelField orderDateSk = new ModelField();
        orderDateSk.setFieldName("order_date_sk");
        orderDateSk.setDimensionModelId("3000");

        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3101")).thenReturn(List.of(orderDateSk));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3000")).thenReturn(List.of(dateSk, year, month));
        when(dataModelRepository.findFirstByCode("dim_date")).thenReturn(Optional.of(dimDate));
        when(dataModelRepository.findById("3000")).thenReturn(Optional.of(dimDate));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryFieldDTO dimension = new MetricQueryFieldDTO();
        dimension.setDimensionModelCode("dim_date");
        dimension.setDimensionFieldNames(List.of("year", "month"));
        dto.setDimensions(List.of(dimension));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("LEFT JOIN main.dim_date d0 ON f.order_date_sk = d0.date_sk");
        assertThat(sql).contains("d0.year AS year");
        assertThat(sql).contains("d0.month AS month");
        assertThat(sql).contains("GROUP BY d0.year, d0.month");

        Map<String, Object> meta = metricQueryService.queryMeta(dto);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dimensions = (List<Map<String, Object>>) meta.get("dimensions");
        assertThat(dimensions.get(0)).containsEntry("isTimeDimension", true);
        @SuppressWarnings("unchecked")
        List<String> periodFields = (List<String>) dimensions.get(0).get("periodFields");
        assertThat(periodFields).contains("year", "month");
    }

    @Test
    void shouldExposeDimensionDisplayFieldInMeta() {
        DataModel dimStore = new DataModel();
        dimStore.setId("3002");
        dimStore.setCode("dim_store");
        dimStore.setName("门店维度");
        dimStore.setDimensionKind("NORMAL");
        dimStore.setDisplayFieldName("store_name");
        when(dataModelRepository.findById("3002")).thenReturn(Optional.of(dimStore));
        when(dataModelRepository.findFirstByCode("dim_store")).thenReturn(Optional.of(dimStore));

        ModelField storeSk = new ModelField();
        storeSk.setFieldName("store_sk");
        storeSk.setDimensionModelId("3002");
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3101")).thenReturn(List.of(storeSk));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3002")).thenReturn(
            List.of(modelField("store_sk", true, null, null), modelField("store_name", false, null, null))
        );

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryFieldDTO dimension = new MetricQueryFieldDTO();
        dimension.setDimensionModelCode("dim_store");
        dto.setDimensions(List.of(dimension));

        Map<String, Object> meta = metricQueryService.queryMeta(dto);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dimensions = (List<Map<String, Object>>) meta.get("dimensions");
        assertThat(dimensions.get(0)).containsEntry("displayFieldName", "store_name");
        assertThat(dimensions.get(0)).containsEntry("recommendedDisplayField", "store_name");
    }

    @Test
    void shouldAggregateSingleFactBySelectedDimensionFields() {
        DataModel dimDate = new DataModel();
        dimDate.setId("3000");
        dimDate.setCode("dim_date");
        dimDate.setName("日期维度");
        dimDate.setSchemaName("main");
        dimDate.setTableName("dim_date");

        ModelField orderDateSk = new ModelField();
        orderDateSk.setFieldName("order_date_sk");
        orderDateSk.setDimensionModelId("3000");

        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3101")).thenReturn(List.of(orderDateSk));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3000"))
            .thenReturn(
                List.of(
                    modelField("date_sk", true, null, null),
                    modelField("year", false, null, null),
                    modelField("month", false, null, null)
                )
            );
        when(dataModelRepository.findFirstByCode("dim_date")).thenReturn(Optional.of(dimDate));
        when(dataModelRepository.findById("3000")).thenReturn(Optional.of(dimDate));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryFieldDTO dimension = new MetricQueryFieldDTO();
        dimension.setDimensionModelCode("dim_date");
        dimension.setDimensionFieldNames(List.of("year", "month"));
        dto.setDimensions(List.of(dimension));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("d0.year AS year");
        assertThat(sql).contains("d0.month AS month");
        assertThat(sql).contains("GROUP BY d0.year, d0.month");
        assertThat(sql).doesNotContain("GROUP BY d0.date_sk");
    }

    private ModelField modelField(String name, boolean primaryKey, String role, Integer levelIndex) {
        ModelField field = new ModelField();
        field.setFieldName(name);
        field.setIsPrimaryKey(primaryKey);
        field.setFieldRole(role);
        field.setLevelIndex(levelIndex);
        return field;
    }

    @Test
    void shouldAggregateTimeDimensionByLevel() {
        DataModel dimTime = new DataModel();
        dimTime.setId("3000");
        dimTime.setCode("dim_time");
        dimTime.setName("时间维度");
        dimTime.setSchemaName("main");
        dimTime.setTableName("dim_time");
        dimTime.setDimensionKind("TIME");
        dimTime.setTimeLevels("YEAR,MONTH");

        ModelField orderDateSk = new ModelField();
        orderDateSk.setFieldName("order_date_sk");
        orderDateSk.setDimensionModelId("3000");

        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3101")).thenReturn(List.of(orderDateSk));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3000"))
            .thenReturn(
                List.of(
                    hierarchyField("year_id", "LEVEL_ID", 1, false),
                    hierarchyField("year_name", "LEVEL_NAME", 1, false),
                    hierarchyField("month_id", "LEVEL_ID", 2, false),
                    hierarchyField("month_name", "LEVEL_NAME", 2, false),
                    hierarchyField("date_key", "MEMBER_ID", null, true),
                    hierarchyField("hierarchy", "HIERARCHY", null, false)
                )
            );
        when(dataModelRepository.findFirstByCode("dim_time")).thenReturn(Optional.of(dimTime));
        when(dataModelRepository.findById("3000")).thenReturn(Optional.of(dimTime));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryFieldDTO dimension = new MetricQueryFieldDTO();
        dimension.setDimensionModelCode("dim_time");
        dimension.setLevelIndex(2);
        dto.setDimensions(List.of(dimension));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("LEFT JOIN main.dim_time d0 ON f.order_date_sk = d0.date_key");
        assertThat(sql).contains("d0.month_name AS month_name");
        assertThat(sql).contains("GROUP BY d0.month_id, d0.month_name");

        Map<String, Object> meta = metricQueryService.queryMeta(dto);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dimensions = (List<Map<String, Object>>) meta.get("dimensions");
        assertThat(dimensions.get(0)).containsEntry("isHierarchy", true).containsEntry("dimensionKind", "TIME");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> levels = (List<Map<String, Object>>) dimensions.get(0).get("levels");
        assertThat(levels.get(1)).containsEntry("granularity", "MONTH").containsEntry("label", "月");
        assertThat(levels.get(1)).containsEntry("idField", "month_id").containsEntry("nameField", "month_name");
    }

    private ModelField hierarchyField(String name, String role, Integer levelIndex, boolean primaryKey) {
        ModelField field = new ModelField();
        field.setFieldName(name);
        field.setFieldRole(role);
        field.setLevelIndex(levelIndex);
        field.setIsPrimaryKey(primaryKey);
        return field;
    }

    @Test
    void shouldBuildRolePlayingDateDimensions() {
        DataModel factModel = new DataModel();
        factModel.setId("3101");
        factModel.setCode("fact_case");
        factModel.setModelType("DWD");
        factModel.setName("带多个日期角色的事实表");
        factModel.setSchemaName("main");
        factModel.setTableName("fact_case");
        factModel.setTimeFieldName("order_date_key");

        DataModel dimDate = new DataModel();
        dimDate.setId("3200");
        dimDate.setCode("dim_date");
        dimDate.setName("日期维度");
        dimDate.setModelType("DIMENSION");
        dimDate.setDimensionKind("TIME");
        dimDate.setSchemaName("main");
        dimDate.setTableName("dim_date");

        ModelField orderDateKey = new ModelField();
        orderDateKey.setFieldName("order_date_key");
        orderDateKey.setDimensionModelId("3200");
        orderDateKey.setDimensionRole("ORDER_DATE");
        ModelField payDateKey = new ModelField();
        payDateKey.setFieldName("pay_date_key");
        payDateKey.setDimensionModelId("3200");
        payDateKey.setDimensionRole("PAY_DATE");
        ModelField amount = new ModelField();
        amount.setFieldName("amount");
        ModelField dateKey = new ModelField();
        dateKey.setFieldName("date_key");
        dateKey.setIsPrimaryKey(true);
        ModelField year = new ModelField();
        year.setFieldName("year");
        ModelField month = new ModelField();
        month.setFieldName("month");

        when(dataModelRepository.findById("3101")).thenReturn(Optional.of(factModel));
        when(dataModelRepository.findById("3200")).thenReturn(Optional.of(dimDate));
        when(dataModelRepository.findFirstByCode("dim_date")).thenReturn(Optional.of(dimDate));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3101")).thenReturn(List.of(orderDateKey, payDateKey, amount));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3200")).thenReturn(List.of(dateKey, year, month));
        when(dimensionRoleRepository.existsByDimensionModelIdAndCodeIgnoreCase("3200", "ORDER_DATE")).thenReturn(true);
        when(dimensionRoleRepository.existsByDimensionModelIdAndCodeIgnoreCase("3200", "PAY_DATE")).thenReturn(true);

        DimensionRole orderRole = new DimensionRole();
        orderRole.setDimensionModelId("3200");
        orderRole.setCode("ORDER_DATE");
        orderRole.setName("下单日期");
        DimensionRole payRole = new DimensionRole();
        payRole.setDimensionModelId("3200");
        payRole.setCode("PAY_DATE");
        payRole.setName("支付日期");
        when(dimensionRoleRepository.findByDimensionModelIdOrderBySortOrderAscCodeAsc("3200")).thenReturn(List.of(orderRole, payRole));

        MetricQueryFieldDTO orderDimension = new MetricQueryFieldDTO();
        orderDimension.setDimensionModelCode("dim_date");
        orderDimension.setDimensionRole("ORDER_DATE");
        orderDimension.setDimensionFieldNames(List.of("year", "month"));
        MetricQueryFieldDTO payDimension = new MetricQueryFieldDTO();
        payDimension.setDimensionModelCode("dim_date");
        payDimension.setDimensionRole("PAY_DATE");
        payDimension.setDimensionFieldNames(List.of("year", "month"));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        dto.setDimensions(List.of(orderDimension, payDimension));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("LEFT JOIN main.dim_date d0 ON f.order_date_key = d0.date_key");
        assertThat(sql).contains("LEFT JOIN main.dim_date d1 ON f.pay_date_key = d1.date_key");
        assertThat(sql).contains("d0.year AS year__ORDER_DATE");
        assertThat(sql).contains("d1.year AS year__PAY_DATE");
        assertThat(sql).contains("d0.month AS month__ORDER_DATE");
        assertThat(sql).contains("d1.month AS month__PAY_DATE");

        Map<String, Object> meta = metricQueryService.queryMeta(dto);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dimensions = (List<Map<String, Object>>) meta.get("dimensions");
        assertThat(dimensions.get(0)).containsEntry("dimensionModelCode", "dim_date");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> roles = (List<Map<String, Object>>) dimensions.get(0).get("roles");
        assertThat(roles).extracting(role -> role.get("code")).containsExactly("ORDER_DATE", "PAY_DATE");
    }

    @Test
    void shouldTreatSameDimensionWithDifferentRolesAsCommonDimension() {
        DataModel orderFact = new DataModel();
        orderFact.setId("3300");
        orderFact.setModelType("DWD");
        orderFact.setName("下单事实");
        orderFact.setSchemaName("main");
        orderFact.setTableName("fact_order");
        ModelField orderDateKey = new ModelField();
        orderDateKey.setFieldName("order_date_key");
        orderDateKey.setDimensionModelId("3200");
        orderDateKey.setDimensionRole("ORDER_DATE");
        ModelField orderAmount = new ModelField();
        orderAmount.setFieldName("order_amount");

        DataModel payFact = new DataModel();
        payFact.setId("3301");
        payFact.setModelType("DWD");
        payFact.setName("支付事实");
        payFact.setSchemaName("main");
        payFact.setTableName("fact_pay");
        ModelField payDateKey = new ModelField();
        payDateKey.setFieldName("pay_date_key");
        payDateKey.setDimensionModelId("3200");
        payDateKey.setDimensionRole("PAY_DATE");
        ModelField payAmount = new ModelField();
        payAmount.setFieldName("pay_amount");

        DataModel dimDate = new DataModel();
        dimDate.setId("3200");
        dimDate.setCode("dim_date");
        dimDate.setName("日期维度");
        dimDate.setModelType("DIMENSION");
        dimDate.setDimensionKind("TIME");
        dimDate.setSchemaName("main");
        dimDate.setTableName("dim_date");
        ModelField dateKey = new ModelField();
        dateKey.setFieldName("date_key");
        dateKey.setIsPrimaryKey(true);
        ModelField year = new ModelField();
        year.setFieldName("year");

        Metric orderMetric = atomic("2710", "order_amount_metric", "SUM(order_amount)");
        orderMetric.setFactModelId("3300");
        Metric payMetric = atomic("2711", "pay_amount_metric", "SUM(pay_amount)");
        payMetric.setFactModelId("3301");

        when(dataModelRepository.findById("3300")).thenReturn(Optional.of(orderFact));
        when(dataModelRepository.findById("3301")).thenReturn(Optional.of(payFact));
        when(dataModelRepository.findById("3200")).thenReturn(Optional.of(dimDate));
        when(dataModelRepository.findFirstByCode("dim_date")).thenReturn(Optional.of(dimDate));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3300")).thenReturn(List.of(orderDateKey, orderAmount));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3301")).thenReturn(List.of(payDateKey, payAmount));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3200")).thenReturn(List.of(dateKey, year));
        when(metricRepository.findAll()).thenReturn(List.of(orderMetric, payMetric));
        when(metricRepository.findByCode("order_amount_metric")).thenReturn(Optional.of(orderMetric));
        when(metricRepository.findByCode("pay_amount_metric")).thenReturn(Optional.of(payMetric));

        MetricQueryFieldDTO dimension = new MetricQueryFieldDTO();
        dimension.setDimensionModelCode("dim_date");
        dimension.setDimensionFieldNames(List.of("year"));
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("order_amount_metric", "pay_amount_metric"));
        dto.setDimensions(List.of(dimension));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("f.order_date_key = d0.date_key");
        assertThat(sql).contains("f.pay_date_key = d0.date_key");
    }

    @Test
    void shouldReturnAssociatedDimensionsInQueryMeta() {
        MetricQueryDTO request = new MetricQueryDTO();
        request.setMetricCodes(List.of("sales_amount"));
        Map<String, Object> meta = metricQueryService.queryMeta(request);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dimensions = (List<Map<String, Object>>) meta.get("dimensions");
        assertThat(dimensions).hasSize(2);
        assertThat(dimensions.get(0))
            .containsEntry("dimensionModelCode", "dim_product")
            .containsEntry("dimensionModelName", "商品维度")
            .containsEntry("factFieldName", "product_sk");
        assertThat(dimensions.get(1)).containsEntry("dimensionModelCode", "dim_customer").containsEntry("factFieldName", "customer_sk");
    }

    @Test
    void shouldApplyRoleDataScopeAndCombineWithUserConditions() {
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(
            List.of(scopedDimension("3003", scopeCondition("category_l1", "IN", "电子产品,图书")))
        );

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryFieldDTO dimension = new MetricQueryFieldDTO();
        dimension.setDimensionModelCode("dim_product");
        dimension.setDimensionFieldName("category_l1");
        dto.setDimensions(List.of(dimension));
        dto.setFilterConfig(
            "{\"conditions\":[{\"type\":\"DIMENSION\",\"dimensionModelCode\":\"dim_product\",\"dimensionFieldName\":\"category_l1\",\"operator\":\"EQ\",\"value\":\"图书\",\"logic\":\"AND\"}]}"
        );

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("d0.category_l1 IN ('电子产品', '图书')");
        assertThat(sql).contains("d0.category_l1 = '图书'");
        assertThat(sql.indexOf("IN ('电子产品")).isLessThan(sql.indexOf("= '图书'"));
        assertThat(sql).contains(") AND ((");
    }

    @Test
    void shouldOrWithinDimensionAndAndAcrossDimensions() {
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(
            List.of(
                scopedDimension(
                    "3003",
                    scopeCondition("category_l1", "IN", "A"),
                    scopeCondition("category_l1", "IN", "B")
                ),
                scopedDimension("3001", scopeCondition("city", "EQ", "北京"))
            )
        );

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("d0.category_l1 IN ('A')");
        assertThat(sql).contains(") OR (");
        assertThat(sql).contains("d0.category_l1 IN ('B')");
        assertThat(sql).contains("d1.city = '北京'");
    }

    @Test
    void shouldSkipScopeWhenFactHasNoControlledDimension() {
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(
            List.of(scopedDimension("9999", scopeCondition("region", "EQ", "华东")))
        );

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).doesNotContain("region");
        assertThat(sql).doesNotContain("WHERE");
    }

    @Test
    void shouldDenyScopeWhenMissingDimensionPolicyIsDeny() {
        ReflectionTestUtils.setField(metricQueryService, "missingDimensionPolicy", "DENY");
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(
            List.of(scopedDimension("9999", scopeCondition("region", "EQ", "华东")))
        );

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));

        assertThatThrownBy(() -> metricQueryService.buildSqlFor(dto))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("缺少受控维度");
    }

    @Test
    void shouldApplyRoleDataScopeToEveryFactSubquery() {
        DataModel orderFact = new DataModel();
        orderFact.setId("3100");
        orderFact.setModelType("DWD");
        orderFact.setName("销售订单事实表");
        orderFact.setSchemaName("main");
        orderFact.setTableName("fact_sales_order");
        ModelField orderProductSk = new ModelField();
        orderProductSk.setFieldName("product_sk");
        orderProductSk.setDimensionModelId("3003");
        ModelField orderAmount = new ModelField();
        orderAmount.setFieldName("order_amount");

        Metric orderMetric = atomic("2700", "order_amount_metric", "SUM(order_amount)");
        orderMetric.setFactModelId("3100");

        when(dataModelRepository.findById("3100")).thenReturn(Optional.of(orderFact));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3100")).thenReturn(List.of(orderProductSk, orderAmount));
        when(metricRepository.findAll()).thenReturn(List.of(salesAmount, salesQuantity, avgPrice, orderMetric));
        when(metricRepository.findByCode("order_amount_metric")).thenReturn(Optional.of(orderMetric));
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(
            List.of(scopedDimension("3003", scopeCondition("category_l1", "IN", "电子产品")))
        );

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount", "order_amount_metric"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(countOccurrences(sql, "d0.category_l1 IN ('电子产品')")).isEqualTo(2);
    }

    @Test
    void shouldWrapMetricDatasetPlanSqlWithDatasetScopeConditions() throws Exception {
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        DataSourceDTO dataSource = new DataSourceDTO();
        dataSource.setId("source-1");
        dataSource.setType("MYSQL");
        MetricQueryService.QueryPlan plan = new MetricQueryService.QueryPlan(
            "SELECT region, sales_amount FROM fact_sales",
            dataSource,
            Map.of("region", "区域")
        );
        MetricQueryService spyService = spy(metricQueryService);
        doReturn(plan).when(spyService).plan(dto);
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(Map.of("columns", List.of(), "rows", List.of()));
        DatasetScopeCondition condition = new DatasetScopeCondition();
        condition.setFieldName("region");
        condition.setOperator("EQ");
        condition.setValue("华东");

        Map<String, Object> result = spyService.query(dto, List.of(condition));

        String scopedSql = "SELECT * FROM (SELECT region, sales_amount FROM fact_sales) dp_dataset WHERE ((region = '华东'))";
        verify(dataSourceQueryService).executeQuery(eq(dataSource), eq(scopedSql));
        assertThat(result).containsEntry("sql", scopedSql).containsEntry("columnLabels", Map.of("region", "区域"));
    }

    @Test
    void shouldFederateMetricsFromDifferentDataSources() throws Exception {
        DataModel firstFact = new DataModel();
        firstFact.setId("3101");
        firstFact.setName("销售订单明细事实表");
        firstFact.setSchemaName("main");
        firstFact.setTableName("fact_sales_order_item");
        firstFact.setDataSourceId("source-1");
        when(dataModelRepository.findById("3101")).thenReturn(Optional.of(firstFact));

        DataModel secondFact = new DataModel();
        secondFact.setId("3102");
        secondFact.setName("电商销售事实表");
        secondFact.setSchemaName("main");
        secondFact.setTableName("fact_sales_order");
        secondFact.setDataSourceId("source-2");
        when(dataModelRepository.findById("3102")).thenReturn(Optional.of(secondFact));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3102")).thenReturn(List.of());

        Metric secondSales = atomic("2612", "ecommerce_sales_amount", "SUM(order_amount)");
        secondSales.setFactModelId("3102");
        when(metricRepository.findAll()).thenReturn(List.of(salesAmount, secondSales));
        when(metricRepository.findByCode("ecommerce_sales_amount")).thenReturn(Optional.of(secondSales));

        DataSourceDTO firstSource = new DataSourceDTO();
        firstSource.setId("source-1");
        firstSource.setType("DUCKDB");
        firstSource.setSchemaName("main");
        DataSourceDTO secondSource = new DataSourceDTO();
        secondSource.setId("source-2");
        secondSource.setType("DUCKDB");
        secondSource.setSchemaName("main");
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(firstSource));
        when(dataSourceService.findOne("source-2")).thenReturn(Optional.of(secondSource));
        when(dataSourceQueryService.executeQuery(any(), any())).thenAnswer(invocation -> {
            DataSourceDTO source = invocation.getArgument(0);
            String alias = "source-1".equals(source.getId()) ? "m0" : "m1";
            double value = "source-1".equals(source.getId()) ? 100.0 : 400.0;
            return Map.of("columns", List.of(alias), "rows", List.of(Map.of(alias, value)));
        });

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount", "ecommerce_sales_amount"));

        Map<String, Object> result = metricQueryService.queryDataset(dto, List.of(), null);

        assertThat(result).containsEntry("federated", true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("sales_amount", 100.0).containsEntry("ecommerce_sales_amount", 400.0);
    }

    @Test
    void shouldExpandPureDateBoundariesForDateTimeField() {
        configureFactTimeField("order_time", "DATETIME");

        MetricQueryDTO dto = timeRangeDto("2026-12-29", "2026-12-29");

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains(
            "f.order_time BETWEEN '2026-12-29 00:00:00' AND '2026-12-29 23:59:59.999999'"
        );
    }

    @Test
    void shouldKeepExplicitTimeBoundaryForDateTimeField() {
        configureFactTimeField("order_time", "TIMESTAMP");

        MetricQueryDTO dto = timeRangeDto("2026-12-29 08:00:00", "2026-12-29 12:30:00");

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains(
            "f.order_time BETWEEN '2026-12-29 08:00:00' AND '2026-12-29 12:30:00'"
        );
    }

    @Test
    void shouldKeepDateGranularityForDateField() {
        configureFactTimeField("order_date", "DATE");

        MetricQueryDTO dto = timeRangeDto("2026-12-29", "2026-12-29");

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("f.order_date BETWEEN '2026-12-29' AND '2026-12-29'");
    }

    @Test
    void shouldRejectInvertedOrInvalidTimeRange() {
        configureFactTimeField("order_time", "DATETIME");

        assertThatThrownBy(() -> metricQueryService.buildSqlFor(timeRangeDto("2026-12-30", "2026-12-29")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不能晚于");
        assertThatThrownBy(() -> metricQueryService.buildSqlFor(timeRangeDto("2026/12/29", "2026-12-29")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("格式无效");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldReturnEffectiveTimeRangeInQueryResult() throws Exception {
        configureFactTimeField("order_time", "DATETIME");
        factModel.setDataSourceId("source-1");
        DataSourceDTO dataSource = new DataSourceDTO();
        dataSource.setId("source-1");
        dataSource.setType("DUCKDB");
        dataSource.setUrl("jdbc:duckdb:/tmp/effective-time.duckdb");
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(dataSource));
        when(dataSourceQueryService.executeQuery(any(), any())).thenReturn(Map.of("columns", List.of(), "rows", List.of()));

        Map<String, Object> result = metricQueryService.query(timeRangeDto("2026-12-29", "2026-12-29"));

        Map<String, Object> effective = (Map<String, Object>) result.get("effectiveTimeRange");
        assertThat(effective)
            .containsEntry("start", "2026-12-29 00:00:00")
            .containsEntry("end", "2026-12-29 23:59:59.999999")
            .containsEntry("timeField", "order_time")
            .containsEntry("fieldType", "DATETIME");
    }

    @Test
    void shouldNormalizeBusinessFilterBetweenOnDateTimeField() {
        configureFactTimeField("order_time", "DATETIME");

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        dto.setFilterConfig(timeFactFilterConfig("order_time", "BETWEEN", "2026-12-29").replace(
            "\"value\":\"2026-12-29\"",
            "\"value\":\"2026-12-29\",\"valueEnd\":\"2026-12-29\""
        ));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains(
            "f.order_time BETWEEN '2026-12-29 00:00:00' AND '2026-12-29 23:59:59.999999'"
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldKeepSameNamedTimeFieldsFromDifferentFactTablesInMeta() {
        DataModel firstFact = new DataModel();
        firstFact.setId("3401");
        firstFact.setName("订单事实");
        firstFact.setSchemaName("main");
        firstFact.setTableName("fact_order");
        firstFact.setTimeFieldName("order_date");
        DataModel secondFact = new DataModel();
        secondFact.setId("3402");
        secondFact.setName("支付事实");
        secondFact.setSchemaName("main");
        secondFact.setTableName("fact_payment");
        secondFact.setTimeFieldName("order_date");

        ModelField firstOrderDate = new ModelField();
        firstOrderDate.setFieldName("order_date");
        firstOrderDate.setFieldType("DATETIME");
        ModelField secondOrderDate = new ModelField();
        secondOrderDate.setFieldName("order_date");
        secondOrderDate.setFieldType("TIMESTAMP");

        Metric firstMetric = atomic("2810", "order_metric", "SUM(order_amount)");
        firstMetric.setFactModelId("3401");
        Metric secondMetric = atomic("2811", "payment_metric", "SUM(payment_amount)");
        secondMetric.setFactModelId("3402");

        when(dataModelRepository.findById("3401")).thenReturn(Optional.of(firstFact));
        when(dataModelRepository.findById("3402")).thenReturn(Optional.of(secondFact));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3401")).thenReturn(List.of(firstOrderDate));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3402")).thenReturn(List.of(secondOrderDate));
        when(metricRepository.findAll()).thenReturn(List.of(firstMetric, secondMetric));
        when(metricRepository.findByCode("order_metric")).thenReturn(Optional.of(firstMetric));
        when(metricRepository.findByCode("payment_metric")).thenReturn(Optional.of(secondMetric));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("order_metric", "payment_metric"));

        Map<String, Object> meta = metricQueryService.queryMeta(dto);
        List<Map<String, Object>> timeFields = (List<Map<String, Object>>) meta.get("timeFields");
        assertThat(timeFields).hasSize(2);
        assertThat(timeFields)
            .anySatisfy(item ->
                assertThat(item)
                    .containsEntry("factTable", "main.fact_order")
                    .containsEntry("fieldName", "order_date")
                    .containsEntry("fieldType", "DATETIME")
            )
            .anySatisfy(item ->
                assertThat(item)
                    .containsEntry("factTable", "main.fact_payment")
                    .containsEntry("fieldName", "order_date")
                    .containsEntry("fieldType", "TIMESTAMP")
            );
    }

    private void configureFactTimeField(String fieldName, String fieldType) {
        factModel.setTimeFieldName(fieldName);
        ModelField field = new ModelField();
        field.setFieldName(fieldName);
        field.setFieldType(fieldType);
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3101")).thenReturn(List.of(field));
    }

    private static MetricQueryDTO timeRangeDto(String start, String end) {
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        MetricQueryTimeRangeDTO timeRange = new MetricQueryTimeRangeDTO();
        timeRange.setStart(start);
        timeRange.setEnd(end);
        dto.setTimeRange(timeRange);
        return dto;
    }

    private static int countOccurrences(String text, String token) {
        int count = 0;
        int index = text.indexOf(token);
        while (index >= 0) {
            count++;
            index = text.indexOf(token, index + token.length());
        }
        return count;
    }

    private static ScopedDimension scopedDimension(String dimensionModelId, MetricFilterCondition... conditions) {
        ScopedDimension scoped = new ScopedDimension();
        scoped.setDimensionModelId(dimensionModelId);
        scoped.setConditions(List.of(conditions));
        return scoped;
    }

    private static MetricFilterCondition scopeCondition(String fieldName, String operator, String value) {
        MetricFilterCondition condition = new MetricFilterCondition();
        condition.setType(MetricFilterCondition.TYPE_DIMENSION);
        condition.setDimensionFieldName(fieldName);
        condition.setOperator(operator);
        condition.setValue(value);
        return condition;
    }

    /** 让事实表绑定到指定 JDBC URL 的数据源，用于验证不同数据库的聚合过滤改写。 */
    private void stubDataSource(String url) {
        String dataSourceId = "source-1";
        factModel.setDataSourceId(dataSourceId);
        DataSourceDTO dataSource = new DataSourceDTO();
        dataSource.setId(dataSourceId);
        dataSource.setUrl(url);
        when(dataSourceService.findOne(dataSourceId)).thenReturn(Optional.of(dataSource));
    }

    private static String factFilterConfig(String fieldName, String operator, String value) {
        return (
            "{\"conditions\":[{\"type\":\"FACT_FIELD\",\"factFieldName\":\"" +
            fieldName +
            "\",\"operator\":\"" +
            operator +
            "\",\"value\":\"" +
            value +
            "\",\"logic\":\"AND\"}]}"
        );
    }

    private static String dimensionFilterConfig(String dimensionModelId, String fieldName, String operator, String value) {
        return (
            "{\"conditions\":[{\"type\":\"DIMENSION\",\"dimensionModelId\":\"" +
            dimensionModelId +
            "\",\"dimensionFieldName\":\"" +
            fieldName +
            "\",\"operator\":\"" +
            operator +
            "\",\"value\":\"" +
            value +
            "\",\"logic\":\"AND\"}]}"
        );
    }

    private static String timeFactFilterConfig(String fieldName, String operator, String value) {
        return (
            "{\"conditions\":[{\"type\":\"TIME\",\"factFieldName\":\"" +
            fieldName +
            "\",\"operator\":\"" +
            operator +
            "\",\"value\":\"" +
            value +
            "\",\"logic\":\"AND\"}]}"
        );
    }

    @Test
    void shouldApplyMetricFactFilterWithAggregateFilterOnSupportedDatabase() {
        stubDataSource("jdbc:duckdb:/tmp/metric-query.duckdb");
        salesAmount.setFilterConfig(factFilterConfig("order_status", "EQ", "PAID"));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("SUM(amount) FILTER (WHERE (f.order_status = 'PAID'))");
    }

    @Test
    void shouldRewriteMetricFactFilterAsConditionalAggregateOnUnsupportedDatabase() {
        stubDataSource("jdbc:mysql://localhost:3306/demo");
        salesAmount.setFilterConfig(factFilterConfig("order_status", "EQ", "PAID"));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("SUM(CASE WHEN (f.order_status = 'PAID') THEN amount END)");
        assertThat(sql).doesNotContain("FILTER");
        assertThat(sql).doesNotContain("WHERE");
    }

    @Test
    void shouldApplyMetricFactFilterAsConditionalAggregateWithoutDataSource() {
        salesAmount.setFilterConfig(factFilterConfig("order_status", "EQ", "PAID"));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("SUM(CASE WHEN (f.order_status = 'PAID') THEN amount END)");
    }

    @Test
    void shouldRewriteCountStarAndDistinctAggregates() {
        stubDataSource("jdbc:mysql://localhost:3306/demo");
        salesAmount.setFormula("COUNT(DISTINCT customer_sk)");
        salesAmount.setFilterConfig(factFilterConfig("order_status", "EQ", "PAID"));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("COUNT(DISTINCT CASE WHEN (f.order_status = 'PAID') THEN customer_sk END)");

        salesAmount.setFormula("COUNT(*)");
        String countSql = metricQueryService.buildSqlFor(dto);
        assertThat(countSql).contains("COUNT(CASE WHEN (f.order_status = 'PAID') THEN 1 END)");
    }

    @Test
    void shouldRewriteAggregatesNestedInScalarFunctions() {
        stubDataSource("jdbc:mysql://localhost:3306/demo");
        salesAmount.setFormula("ROUND(SUM(amount), 2)");
        salesAmount.setFilterConfig(factFilterConfig("order_status", "EQ", "PAID"));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("ROUND(SUM(CASE WHEN (f.order_status = 'PAID') THEN amount END), 2)");
    }

    @Test
    void shouldRewriteMetricDimensionFilterAsConditionalAggregateOnUnsupportedDatabase() {
        stubDataSource("jdbc:mysql://localhost:3306/demo");
        salesAmount.setFilterConfig(dimensionFilterConfig("3003", "category_l1", "EQ", "电子产品"));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("LEFT JOIN main.dim_product d0 ON f.product_sk = d0.product_sk");
        assertThat(sql).contains("SUM(CASE WHEN (d0.category_l1 = '电子产品') THEN amount END)");
    }

    @Test
    void shouldApplyMetricFilterOnlyToReferencedAtomicMetric() {
        stubDataSource("jdbc:mysql://localhost:3306/demo");
        salesAmount.setFilterConfig(factFilterConfig("order_status", "EQ", "PAID"));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("avg_selling_price"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("SUM(CASE WHEN (f.order_status = 'PAID') THEN amount END)");
        assertThat(sql).contains("(SUM(quantity))");
        assertThat(sql).doesNotContain("SUM(CASE WHEN (f.order_status = 'PAID') THEN quantity END)");
    }

    @Test
    void shouldApplyQueryLevelFactConditionInWhereClause() {
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        dto.setFilterConfig(factFilterConfig("order_status", "EQ", "PAID"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("WHERE ((f.order_status = 'PAID'))");
        assertThat(sql).doesNotContain("FILTER");
        assertThat(sql).doesNotContain("CASE WHEN");
    }

    @Test
    void shouldApplyQueryLevelTimeFactConditionInWhereClause() {
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        dto.setFilterConfig(timeFactFilterConfig("order_date_sk", "GE", "20240101"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(sql).contains("WHERE ((f.order_date_sk >= 20240101))");
    }

    @Test
    void shouldRejectQueryLevelFactConditionForUnknownField() {
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        dto.setFilterConfig(factFilterConfig("not_exist", "EQ", "PAID"));

        assertThatThrownBy(() -> metricQueryService.buildSqlFor(dto))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("业务限定字段不存在于所选事实表：not_exist");
    }

    @Test
    void shouldApplyQueryLevelFactConditionToMultiFactSubqueries() {
        DataModel orderFact = new DataModel();
        orderFact.setId("3100");
        orderFact.setModelType("DWD");
        orderFact.setName("销售订单事实表");
        orderFact.setSchemaName("main");
        orderFact.setTableName("fact_sales_order");

        ModelField orderProductSk = new ModelField();
        orderProductSk.setFieldName("product_sk");
        orderProductSk.setDimensionModelId("3003");
        ModelField orderStatus = new ModelField();
        orderStatus.setFieldName("order_status");
        ModelField orderAmount = new ModelField();
        orderAmount.setFieldName("order_amount");

        Metric orderMetric = atomic("2700", "order_amount_metric", "SUM(order_amount)");
        orderMetric.setFactModelId("3100");

        when(dataModelRepository.findById("3100")).thenReturn(Optional.of(orderFact));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3100")).thenReturn(List.of(orderProductSk, orderStatus, orderAmount));
        when(metricRepository.findAll()).thenReturn(List.of(salesAmount, salesQuantity, avgPrice, orderMetric));
        when(metricRepository.findByCode("order_amount_metric")).thenReturn(Optional.of(orderMetric));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount", "order_amount_metric"));
        dto.setFilterConfig(factFilterConfig("order_status", "EQ", "PAID"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(countOccurrences(sql, "f.order_status = 'PAID'")).isEqualTo(2);
    }

    @Test
    void shouldSkipQueryLevelFactConditionForFactWithoutField() {
        DataModel orderFact = new DataModel();
        orderFact.setId("3100");
        orderFact.setModelType("DWD");
        orderFact.setName("销售订单事实表");
        orderFact.setSchemaName("main");
        orderFact.setTableName("fact_sales_order");

        ModelField orderAmount = new ModelField();
        orderAmount.setFieldName("order_amount");

        Metric orderMetric = atomic("2700", "order_amount_metric", "SUM(order_amount)");
        orderMetric.setFactModelId("3100");

        when(dataModelRepository.findById("3100")).thenReturn(Optional.of(orderFact));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("3100")).thenReturn(List.of(orderAmount));
        when(metricRepository.findAll()).thenReturn(List.of(salesAmount, salesQuantity, avgPrice, orderMetric));
        when(metricRepository.findByCode("order_amount_metric")).thenReturn(Optional.of(orderMetric));

        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount", "order_amount_metric"));
        dto.setFilterConfig(factFilterConfig("order_status", "EQ", "PAID"));

        String sql = metricQueryService.buildSqlFor(dto);
        assertThat(countOccurrences(sql, "f.order_status = 'PAID'")).isEqualTo(1);
    }

    @Test
    void shouldPreferHierarchyLevelMatchingGroupField() {
        MetricQueryFieldDTO level1 = new MetricQueryFieldDTO();
        level1.setDimensionModelCode("dim_region");
        level1.setDimensionFieldNames(List.of("level1_name"));
        level1.setLevelIndex(1);
        MetricQueryFieldDTO level2 = new MetricQueryFieldDTO();
        level2.setDimensionModelCode("dim_region");
        level2.setDimensionFieldNames(List.of("level2_name"));
        level2.setLevelIndex(2);

        List<MetricQueryFieldDTO> selected = metricQueryService.preferDimensionsForFields(
            List.of(level1, level2),
            List.of("level2_name")
        );

        assertThat(selected).hasSize(1);
        assertThat(selected.get(0).getDimensionFieldNames()).containsExactly("level2_name");
    }
}
