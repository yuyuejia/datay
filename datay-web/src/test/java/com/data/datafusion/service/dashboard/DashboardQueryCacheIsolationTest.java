package com.data.datafusion.service.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.AnalysisDashboard;
import com.data.datafusion.domain.AnalysisDataset;
import com.data.datafusion.repository.AnalysisDashboardRepository;
import com.data.datafusion.repository.AnalysisDatasetRepository;
import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.service.DimensionValueService;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 看板批量查询结果缓存的用户隔离测试。
 *
 * <p>缓存保存的是「按调用者视角处理过」的结果：字段可能已脱敏/裁剪，行可能已按角色数据权限过滤。
 * 因此缓存键必须带上当前用户，否则管理员查到的明文或他人的行级范围会在 TTL 内被后续访问者复用。</p>
 */
class DashboardQueryCacheIsolationTest {

    private AnalysisDashboardRepository dashboardRepository;

    private DatasetQueryService datasetQueryService;

    private DashboardDataService dashboardDataService;

    @BeforeEach
    void setUp() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        dashboardRepository = mock(AnalysisDashboardRepository.class);
        datasetQueryService = mock(DatasetQueryService.class);

        AnalysisDatasetResolver resolver = new AnalysisDatasetResolver(mock(AnalysisDatasetRepository.class), objectMapper);
        DashboardSpecValidator validator = new DashboardSpecValidator(objectMapper, resolver);

        Map<String, Object> dataset = new LinkedHashMap<>();
        dataset.put("id", "ds1");
        dataset.put("type", "SQL");
        dataset.put("sql", "SELECT region, phone FROM customers");
        dataset.put("dataSourceId", "source-1");
        Map<String, Object> widget = new LinkedHashMap<>();
        widget.put("id", "w1");
        widget.put("type", "table");
        widget.put("layout", Map.of("x", 0, "y", 0, "w", 12, "h", 6));
        widget.put("datasetId", "ds1");
        Map<String, Object> rawSpec = Map.of(
            "version", 2,
            "title", "缓存隔离看板",
            "datasets", List.of(dataset),
            "widgets", List.of(widget)
        );
        String spec = objectMapper.writeValueAsString(validator.validateAndNormalize(objectMapper.writeValueAsString(rawSpec)));

        AnalysisDashboard dashboard = new AnalysisDashboard();
        dashboard.setId("dashboard-1");
        dashboard.setDataSourceId("source-1");
        dashboard.setSpec(spec);
        when(dashboardRepository.findById("dashboard-1")).thenReturn(Optional.of(dashboard));

        when(
            datasetQueryService.query(
                anyMap(),
                anyString(),
                anyList(),
                anyMap(),
                any(),
                any(DatasetQueryOptions.class)
            )
        )
            .thenAnswer(invocation -> maskedResult(currentLogin()));

        dashboardDataService = new DashboardDataService(
            dashboardRepository,
            validator,
            resolver,
            datasetQueryService,
            mock(DimensionValueService.class),
            mock(DataModelRepository.class)
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void cacheMustNotSharedBetweenUsers() throws Exception {
        authenticate("alice");
        Map<String, Object> aliceResult = dashboardDataService.queryWidgets("dashboard-1", List.of(), List.of(), Map.of());
        assertThat(phoneOf(aliceResult)).isEqualTo("138****alice");

        authenticate("bob");
        Map<String, Object> bobResult = dashboardDataService.queryWidgets("dashboard-1", List.of(), List.of(), Map.of());
        assertThat(phoneOf(bobResult)).isEqualTo("138****bob");

        verify(datasetQueryService, times(2)).query(anyMap(), anyString(), anyList(), anyMap(), any(), any(DatasetQueryOptions.class));
    }

    @Test
    void sameUserStillHitsCache() throws Exception {
        authenticate("alice");
        dashboardDataService.queryWidgets("dashboard-1", List.of(), List.of(), Map.of());
        Map<String, Object> cached = dashboardDataService.queryWidgets("dashboard-1", List.of(), List.of(), Map.of());

        assertThat(phoneOf(cached)).isEqualTo("138****alice");
        verify(datasetQueryService, times(1)).query(anyMap(), anyString(), anyList(), anyMap(), any(), any(DatasetQueryOptions.class));
    }

    @Test
    void anonymousCallersUseSeparateScope() throws Exception {
        SecurityContextHolder.clearContext();
        Map<String, Object> anonymous = dashboardDataService.queryWidgets("dashboard-1", List.of(), List.of(), Map.of());
        assertThat(phoneOf(anonymous)).isEqualTo("138****0000");

        authenticate("alice");
        Map<String, Object> alice = dashboardDataService.queryWidgets("dashboard-1", List.of(), List.of(), Map.of());
        assertThat(phoneOf(alice)).isEqualTo("138****alice");
        verify(datasetQueryService, times(2)).query(anyMap(), anyString(), anyList(), anyMap(), any(), any(DatasetQueryOptions.class));
    }

    private Map<String, Object> maskedResult(String login) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("region", "华东");
        row.put("phone", "138****" + login);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("columns", List.of("region", "phone"));
        result.put("rows", new ArrayList<>(List.of(row)));
        result.put("affectedRows", 0);
        return result;
    }

    @SuppressWarnings("unchecked")
    private String phoneOf(Map<String, Object> response) {
        Map<String, Object> datasets = (Map<String, Object>) response.get("datasets");
        Map<String, Object> dataset = (Map<String, Object>) datasets.get("ds1");
        List<Map<String, Object>> rows = (List<Map<String, Object>>) dataset.get("rows");
        return String.valueOf(rows.get(0).get("phone"));
    }

    private String currentLogin() {
        return SecurityContextHolder.getContext().getAuthentication() == null
            ? "0000"
            : String.valueOf(SecurityContextHolder.getContext().getAuthentication().getPrincipal());
    }

    private void authenticate(String login) {
        SecurityContextHolder.getContext()
            .setAuthentication(
                new UsernamePasswordAuthenticationToken(login, "pwd", Arrays.asList(new SimpleGrantedAuthority("ROLE_USER")))
            );
    }
}
