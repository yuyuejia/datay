package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.DataModel;
import com.data.datafusion.domain.Metric;
import com.data.datafusion.domain.ModelField;
import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.repository.DimensionRoleRepository;
import com.data.datafusion.repository.MetricRepository;
import com.data.datafusion.repository.ModelFieldRepository;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MetricQueryDTO;
import com.data.datafusion.service.dto.MetricQueryTimeRangeDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 真实 DuckDB 场景验证：用实际表数据验证时间边界修复与业务限定归一化。
 */
class MetricQueryRealScenarioTest {

    private Path dbFile;
    private MetricQueryService service;
    private DataModel fact;
    private ModelFieldRepository modelFieldRepository;
    private ModelField orderTime;
    private ModelField orderDate;
    private ModelField orderDateSk;

    @BeforeEach
    void setUp() throws Exception {
        Path dir = Files.createTempDirectory("datay-real-scenario-");
        dbFile = dir.resolve("scenario.duckdb");
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile); Statement st = conn.createStatement()) {
            st.execute("CREATE SCHEMA IF NOT EXISTS main");
            st.execute(
                "CREATE TABLE main.fact_sales_order_item (" +
                "order_time TIMESTAMP, order_date DATE, order_date_sk BIGINT, amount DECIMAL(18,2))"
            );
            st.execute(
                "INSERT INTO main.fact_sales_order_item VALUES " +
                "('2026-12-29 00:00:00', DATE '2026-12-29', 20261229, 10)," +
                "('2026-12-29 12:30:00', DATE '2026-12-29', 20261229, 20)," +
                "('2026-12-29 23:59:59.999999', DATE '2026-12-29', 20261229, 30)," +
                "('2026-12-30 00:00:00', DATE '2026-12-30', 20261230, 100)"
            );
        }

        fact = new DataModel();
        fact.setId("fact-1");
        fact.setCode("fact_sales_order_item");
        fact.setModelType("DWD");
        fact.setName("销售事实表");
        fact.setSchemaName("main");
        fact.setTableName("fact_sales_order_item");
        fact.setTimeFieldName("order_time");
        fact.setDataSourceId("source-1");

        orderTime = new ModelField();
        orderTime.setFieldName("order_time");
        orderTime.setFieldType("TIMESTAMP");
        orderDate = new ModelField();
        orderDate.setFieldName("order_date");
        orderDate.setFieldType("DATE");
        orderDateSk = new ModelField();
        orderDateSk.setFieldName("order_date_sk");
        orderDateSk.setFieldType("BIGINT");

        MetricRepository metricRepository = mock(MetricRepository.class);
        DataModelRepository dataModelRepository = mock(DataModelRepository.class);
        modelFieldRepository = mock(ModelFieldRepository.class);
        DimensionRoleRepository dimensionRoleRepository = mock(DimensionRoleRepository.class);
        DataSourceService dataSourceService = mock(DataSourceService.class);
        RoleDataScopeService roleDataScopeService = mock(RoleDataScopeService.class);
        when(roleDataScopeService.resolveEffectiveScopes()).thenReturn(List.of());

        Metric metric = new Metric();
        metric.setId("m-1");
        metric.setCode("sales_amount");
        metric.setName("销售金额");
        metric.setMetricType(Metric.TYPE_ATOMIC);
        metric.setFactModelId("fact-1");
        metric.setFormula("SUM(amount)");
        when(metricRepository.findAll()).thenReturn(List.of(metric));
        when(metricRepository.findByCode("sales_amount")).thenReturn(Optional.of(metric));
        when(dataModelRepository.findById("fact-1")).thenReturn(Optional.of(fact));
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("fact-1"))
            .thenReturn(List.of(orderTime, orderDate, orderDateSk));

        DataSourceDTO source = new DataSourceDTO();
        source.setId("source-1");
        source.setName("scenario");
        source.setType("DUCKDB");
        source.setSchemaName("main");
        source.setUrl("jdbc:duckdb:" + dbFile);
        when(dataSourceService.findOne("source-1")).thenReturn(Optional.of(source));
        when(dataSourceService.findOne(any())).thenReturn(Optional.of(source));

        service = new MetricQueryService(
            metricRepository,
            dataModelRepository,
            modelFieldRepository,
            dimensionRoleRepository,
            dataSourceService,
            new DataSourceQueryService(),
            new ObjectMapper(),
            roleDataScopeService
        );
    }

    @AfterEach
    void tearDown() throws Exception {
        if (dbFile != null) {
            Files.deleteIfExists(dbFile);
            Files.deleteIfExists(Path.of(dbFile + ".wal"));
        }
    }

    @Test
    void pureDateRangeShouldHitWholeDayOfRealTimestampTable() throws Exception {
        MetricQueryDTO dto = query("order_time", "SUM(amount)", "2026-12-29", "2026-12-29");

        Map<String, Object> result = service.query(dto);

        assertThat(sum(result)).isEqualByComparingTo("60.00");
        assertThat(String.valueOf(result.get("sql")))
            .contains("f.order_time BETWEEN '2026-12-29 00:00:00' AND '2026-12-29 23:59:59.999999'");
        assertThat(result.get("effectiveTimeRange")).asString().contains("23:59:59.999999");
    }

    @Test
    void explicitTimeCutoffShouldOnlyReturnMorningRows() throws Exception {
        MetricQueryDTO dto = query("order_time", "SUM(amount)", "2026-12-29 00:00:00", "2026-12-29 12:00:00");

        Map<String, Object> result = service.query(dto);

        assertThat(sum(result)).isEqualByComparingTo("10.00");
    }

    @Test
    void dateFieldPureDateShouldKeepDateGranularity() throws Exception {
        MetricQueryDTO dto = query("order_date", "SUM(amount)", "2026-12-29", "2026-12-29");

        Map<String, Object> result = service.query(dto);

        assertThat(sum(result)).isEqualByComparingTo("60.00");
        assertThat(String.valueOf(result.get("sql")))
            .contains("f.order_date BETWEEN '2026-12-29' AND '2026-12-29'");
    }

    @Test
    void numericDateKeyShouldStayNumericAndHitWholeDay() throws Exception {
        MetricQueryDTO dto = query("order_date_sk", "SUM(amount)", "2026-12-29", "2026-12-29");

        Map<String, Object> result = service.query(dto);

        assertThat(sum(result)).isEqualByComparingTo("60.00");
        assertThat(String.valueOf(result.get("sql")))
            .contains("f.order_date_sk BETWEEN 20261229 AND 20261229");
    }

    @Test
    void businessFilterBetweenShouldAlsoHitWholeDay() throws Exception {
        MetricQueryDTO dto = query("order_time", "SUM(amount)", null, null);
        dto.setFilterConfig(
            "{\"conditions\":[{\"type\":\"TIME\",\"factFieldName\":\"order_time\",\"operator\":\"BETWEEN\"," +
            "\"value\":\"2026-12-29\",\"valueEnd\":\"2026-12-29\",\"logic\":\"AND\"}]}"
        );

        Map<String, Object> result = service.query(dto);

        assertThat(sum(result)).isEqualByComparingTo("60.00");
        assertThat(String.valueOf(result.get("sql")))
            .contains("f.order_time BETWEEN '2026-12-29 00:00:00' AND '2026-12-29 23:59:59.999999'");
    }

    private MetricQueryDTO query(String timeField, String formula, String start, String end) {
        fact.setTimeFieldName(timeField);
        ModelField selected = switch (timeField) {
            case "order_date" -> orderDate;
            case "order_date_sk" -> orderDateSk;
            default -> orderTime;
        };
        when(modelFieldRepository.findByModelIdOrderBySortOrderAsc("fact-1"))
            .thenReturn(List.of(selected));
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(List.of("sales_amount"));
        if (start != null || end != null) {
            MetricQueryTimeRangeDTO timeRange = new MetricQueryTimeRangeDTO();
            timeRange.setStart(start);
            timeRange.setEnd(end);
            dto.setTimeRange(timeRange);
        }
        return dto;
    }

    @SuppressWarnings("unchecked")
    private static java.math.BigDecimal sum(Map<String, Object> result) {
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        assertThat(rows).hasSize(1);
        Object value = rows.get(0).values().stream().filter(v -> v != null).findFirst().orElse(null);
        return new java.math.BigDecimal(String.valueOf(value));
    }
}
