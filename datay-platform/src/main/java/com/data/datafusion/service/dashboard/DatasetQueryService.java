package com.data.datafusion.service.dashboard;

import com.data.datafusion.service.DataSourceQueryService;
import com.data.datafusion.service.DataSourceService;
import com.data.datafusion.service.DatasetPersistenceService;
import com.data.datafusion.service.MetricQueryService;
import com.data.datafusion.service.RoleDataScopeService;
import com.data.datafusion.service.RoleDatasetScopeService;
import com.data.datafusion.service.dataset.DatasetAggregationSqlBuilder;
import com.data.datafusion.service.dataset.DatasetFieldValueSqlBuilder;
import com.data.datafusion.service.dataset.DatasetFilterSqlBuilder;
import com.data.datafusion.service.dataset.DatasetScopeCondition;
import com.data.datafusion.service.dataset.DatasetScopeSqlBuilder;
import com.data.datafusion.service.dataset.DatasetSortLimitSqlBuilder;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MetricQueryDTO;
import com.data.datafusion.service.dto.MetricQueryFieldDTO;
import com.data.datafusion.service.dto.MetricQueryTimeRangeDTO;
import com.data.datafusion.service.metric.MetricFilterCondition;
import com.data.datafusion.service.metric.MetricFilterConfig;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 数据集执行服务：看板查询与数据集预览共用同一套执行逻辑。
 *
 * <p>指标数据集复用 {@link MetricQueryService}（含 RBAC 数据权限）；SQL 数据集在只读校验后执行。
 * 运行时筛选器值按 binding 合并进查询，客户端无需、也不能直接提交任意 SQL。
 */
@Service
public class DatasetQueryService {

    private static final Logger LOG = LoggerFactory.getLogger(DatasetQueryService.class);

    private static final String BINDING_METRIC_TIME = "metricTime";
    private static final String BINDING_METRIC_DIMENSION = "metricDimension";
    private static final String BINDING_METRIC_FACT = "metricFactField";
    private static final String BINDING_SQL_PARAM = "sqlParam";

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\}");

    private final MetricQueryService metricQueryService;
    private final DataSourceService dataSourceService;
    private final DataSourceQueryService dataSourceQueryService;
    private final RoleDatasetScopeService roleDatasetScopeService;
    private final RoleDataScopeService roleDataScopeService;
    private final DatasetPersistenceService datasetPersistenceService;
    private final AnalysisDatasetResolver datasetResolver;
    private final ObjectMapper objectMapper;

    public DatasetQueryService(
        MetricQueryService metricQueryService,
        DataSourceService dataSourceService,
        DataSourceQueryService dataSourceQueryService,
        RoleDatasetScopeService roleDatasetScopeService,
        RoleDataScopeService roleDataScopeService,
        DatasetPersistenceService datasetPersistenceService,
        AnalysisDatasetResolver datasetResolver,
        ObjectMapper objectMapper
    ) {
        this.metricQueryService = metricQueryService;
        this.dataSourceService = dataSourceService;
        this.dataSourceQueryService = dataSourceQueryService;
        this.roleDatasetScopeService = roleDatasetScopeService;
        this.roleDataScopeService = roleDataScopeService;
        this.datasetPersistenceService = datasetPersistenceService;
        this.datasetResolver = datasetResolver;
        this.objectMapper = objectMapper;
    }

    /**
     * 执行数据集。
     *
     * @param dataset              数据集定义（含 id / type / metricQuery 或 sql / dataSourceId）
     * @param fallbackDataSourceId SQL 数据集未显式绑定数据源时的回退数据源
     * @param filters              看板筛选器定义；数据集预览时传空列表
     * @param filterValues         运行时筛选器值，键为筛选器 id
     * @param datasetScopeId       用于匹配数据集数据权限的持久化数据集 id；为空表示不应用数据集权限
     */
    public Map<String, Object> query(
        Map<String, Object> dataset,
        String fallbackDataSourceId,
        List<Map<String, Object>> filters,
        Map<String, Object> filterValues,
        String datasetScopeId
    ) throws SQLException {
        return query(dataset, fallbackDataSourceId, filters, filterValues, datasetScopeId, DatasetQueryOptions.NONE);
    }

    /**
     * 执行数据集，并可按组件 encode 下推排序与 Top N。
     */
    public Map<String, Object> query(
        Map<String, Object> dataset,
        String fallbackDataSourceId,
        List<Map<String, Object>> filters,
        Map<String, Object> filterValues,
        String datasetScopeId,
        DatasetQueryOptions options
    ) throws SQLException {
        DatasetQueryOptions effectiveOptions = options == null ? DatasetQueryOptions.NONE : options;
        List<DatasetScopeCondition> scopeConditions = roleDatasetScopeService.resolveConditions(datasetScopeId);
        Set<String> scopeFields = scopeConditions.isEmpty() ? Set.of() : resolveDatasetFieldNames(dataset);
        if (!scopeConditions.isEmpty()) {
            // 提前校验字段存在性与运算符，避免把配置错误带到数据库层
            DatasetScopeSqlBuilder.buildPredicate(scopeConditions, scopeFields);
        }
        String type = asString(dataset.get("type"));
        Map<String, Object> result = tryPersistedQuery(
            dataset,
            filters,
            filterValues,
            scopeConditions,
            scopeFields,
            effectiveOptions,
            null
        );
        if (result == null) {
            if (DashboardSpecValidator.DATASET_SQL.equalsIgnoreCase(type)) {
                result = querySqlDataset(
                    fallbackDataSourceId,
                    dataset,
                    filters,
                    filterValues,
                    scopeConditions,
                    scopeFields,
                    effectiveOptions,
                    null
                );
            } else {
                result = queryMetricDataset(dataset, filters, filterValues, scopeConditions, effectiveOptions);
            }
        }
        if (effectiveOptions.hasAggregation() && !Boolean.FALSE.equals(result.get("aggregated"))) {
            result.put("aggregated", true);
        } else if (Boolean.FALSE.equals(result.get("aggregated"))) {
            result.remove("aggregated");
        }
        attachColumnLabels(dataset, result);
        return result;
    }

    /**
     * 执行已保存数据集，供对外发布的数据服务调用。
     *
     * <p>与看板查询的区别在于参数来源：SQL 数据集的 {@code ${param}} 直接由调用方传入，
     * 不再依赖看板筛选器绑定；未传入的声明参数会报错而不是中和为 {@code 1=1}，避免绕过过滤条件。
     * 指标数据集支持 {@code start} / {@code end}（也兼容 {@code startDate} / {@code endDate}）覆盖时间范围。</p>
     */
    public Map<String, Object> queryForApi(String datasetId, Map<String, Object> params, DatasetQueryOptions options) throws SQLException {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("数据集不能为空");
        }
        Map<String, Object> dataset = datasetResolver.resolveDataset(Map.of("refId", datasetId));
        DatasetQueryOptions effectiveOptions = options == null ? DatasetQueryOptions.NONE : options;
        List<DatasetScopeCondition> scopeConditions = roleDatasetScopeService.resolveConditions(datasetId);
        Set<String> scopeFields = scopeConditions.isEmpty() ? Set.of() : resolveDatasetFieldNames(dataset);
        if (!scopeConditions.isEmpty()) {
            DatasetScopeSqlBuilder.buildPredicate(scopeConditions, scopeFields);
        }

        Map<String, Object> effectiveParams = params == null ? Map.of() : params;
        String type = asString(dataset.get("type"));
        Map<String, Object> result = effectiveParams.isEmpty()
            ? tryPersistedQuery(dataset, List.of(), Map.of(), scopeConditions, scopeFields, effectiveOptions, null)
            : null;
        if (result == null) {
            if (DashboardSpecValidator.DATASET_SQL.equalsIgnoreCase(type)) {
                String sql = asString(dataset.get("sql"));
                Map<String, Object> namedParams = collectApiSqlParams(sql, effectiveParams);
                result = querySqlDataset(
                    asString(dataset.get("dataSourceId")),
                    dataset,
                    List.of(),
                    Map.of(),
                    scopeConditions,
                    scopeFields,
                    effectiveOptions,
                    namedParams
                );
            } else {
                result = queryMetricDataset(
                    applyApiTimeRange(dataset, effectiveParams),
                    List.of(),
                    Map.of(),
                    scopeConditions,
                    effectiveOptions
                );
            }
        }
        attachColumnLabels(dataset, result);
        return result;
    }

    /**
     * 校验并收集 API 调用传入的 SQL 参数。所有声明占位符都必须有非空值。
     */
    private Map<String, Object> collectApiSqlParams(String sql, Map<String, Object> params) {
        Map<String, Object> namedParams = new LinkedHashMap<>();
        if (sql == null || sql.isBlank()) {
            return namedParams;
        }
        Set<String> missing = new LinkedHashSet<>();
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(sql);
        while (matcher.find()) {
            String name = matcher.group(1);
            Object value = normalizeApiParam(params.get(name));
            if (isEmptyValue(value)) {
                missing.add(name);
            } else {
                namedParams.put(name, value);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("缺少参数：" + String.join(", ", missing));
        }
        return namedParams;
    }

    /**
     * HTTP Query 重复参数会以数组形式传入，这里统一转成 List，便于 SQL 的 IN 场景渲染。
     */
    private static Object normalizeApiParam(Object value) {
        if (value instanceof String[] array) {
            return Arrays.asList(array);
        }
        if (value instanceof Object[] array) {
            return Arrays.asList(array);
        }
        return value;
    }

    private static Object firstApiValue(Object value) {
        Object normalized = normalizeApiParam(value);
        if (normalized instanceof List<?> list) {
            return list.isEmpty() ? null : list.get(0);
        }
        return normalized;
    }

    /**
     * 指标数据集时间范围覆盖：支持 start/end，兼容 startDate/endDate。
     */
    private Map<String, Object> applyApiTimeRange(Map<String, Object> dataset, Map<String, Object> params) {
        Object start = firstApiValue(params.containsKey("start") ? params.get("start") : params.get("startDate"));
        Object end = firstApiValue(params.containsKey("end") ? params.get("end") : params.get("endDate"));
        if (isEmptyValue(start) && isEmptyValue(end)) {
            return dataset;
        }
        Map<String, Object> result = new LinkedHashMap<>(dataset);
        Map<String, Object> metricQuery = new LinkedHashMap<>(asMap(dataset.get("metricQuery")));
        Map<String, Object> timeRange = new LinkedHashMap<>();
        if (!isEmptyValue(start)) {
            timeRange.put("start", String.valueOf(start));
        }
        if (!isEmptyValue(end)) {
            timeRange.put("end", String.valueOf(end));
        }
        metricQuery.put("timeRange", timeRange);
        result.put("metricQuery", metricQuery);
        return result;
    }

    /**
     * 查询数据集某个输出字段的去重取值，供数据权限条件值、筛选器候选值等场景使用。
     *
     * @param datasetId 已保存数据集 id
     * @param fieldName 数据集输出字段名
     * @param keyword   取值模糊过滤关键字，可为空
     * @param page      页码，从 1 开始
     * @param size      每页条数
     * @return values / total / page / size
     */
    public Map<String, Object> loadFieldValues(
        String datasetId,
        String fieldName,
        String keyword,
        Integer page,
        Integer size
    ) throws SQLException {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("数据集不能为空");
        }
        String column = DatasetScopeSqlBuilder.requireIdentifier(fieldName);
        Map<String, Object> dataset = datasetResolver.resolveDataset(Map.of("refId", datasetId));
        Set<String> fieldNames = resolveDatasetFieldNames(dataset);
        if (!fieldNames.isEmpty() && !fieldNames.contains(column)) {
            throw new IllegalArgumentException("数据集字段不存在：" + column);
        }
        List<DatasetScopeCondition> scopeConditions = roleDatasetScopeService.resolveConditions(datasetId);
        String type = asString(dataset.get("type"));
        if (DashboardSpecValidator.DATASET_SQL.equalsIgnoreCase(type)) {
            String sql = DashboardSqlGuard.requireReadOnly(asString(dataset.get("sql")));
            String dataSourceId = asString(dataset.get("dataSourceId"));
            if (dataSourceId == null || dataSourceId.isBlank()) {
                throw new IllegalArgumentException("SQL 数据集未绑定数据源");
            }
            DataSourceDTO dataSource = dataSourceService
                .findOne(dataSourceId)
                .orElseThrow(() -> new IllegalArgumentException("数据源不存在：" + dataSourceId));
            if (!scopeConditions.isEmpty() && isElasticsearch(dataSource)) {
                throw new IllegalArgumentException("Elasticsearch 数据源暂不支持数据集行级数据权限");
            }
            String effectiveSql = neutralizeEmptyParams(sql, Map.of());
            String renderedSql = renderSql(effectiveSql, Map.of());
            String scopedSql = DatasetScopeSqlBuilder.wrap(renderedSql, scopeConditions, fieldNames);
            return pageFieldValues(dataSource, scopedSql, column, keyword, page, size);
        }
        MetricQueryDTO dto = buildMetricQueryDTO(dataset, List.of(), Map.of());
        MetricQueryService.QueryPlan plan = metricQueryService.plan(dto);
        String scopedSql = DatasetScopeSqlBuilder.wrap(plan.sql(), scopeConditions, fieldNames);
        return pageFieldValues(plan.dataSource(), scopedSql, column, keyword, page, size);
    }

    private Map<String, Object> pageFieldValues(
        DataSourceDTO dataSource,
        String baseSql,
        String fieldName,
        String keyword,
        Integer page,
        Integer size
    ) throws SQLException {
        int pageSize = size == null ? 20 : Math.max(1, Math.min(size, 100));
        int currentPage = page == null || page < 1 ? 1 : page;
        long offset = (long) (currentPage - 1) * pageSize;
        List<String> values = queryFieldValues(
            dataSource,
            DatasetFieldValueSqlBuilder.buildValueQuery(baseSql, fieldName, keyword, pageSize, offset)
        );
        // 总数查询失败时退化为「当前页之前 + 当前页」；当前页已满则至少还有下一页
        long fallbackTotal = offset + values.size();
        if (values.size() >= pageSize) {
            fallbackTotal += 1;
        }
        long total = countFieldValues(dataSource, baseSql, fieldName, keyword, fallbackTotal);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("values", values);
        result.put("total", total);
        result.put("page", currentPage);
        result.put("size", pageSize);
        return result;
    }

    private List<String> queryFieldValues(DataSourceDTO dataSource, String sql) throws SQLException {
        Map<String, Object> result = dataSourceQueryService.executeQuery(dataSource, sql);
        List<String> values = new ArrayList<>();
        if (result.get("rows") instanceof List<?> rows) {
            for (Object row : rows) {
                if (row instanceof Map<?, ?> map && !map.isEmpty()) {
                    Object value = map.values().iterator().next();
                    if (value != null && !String.valueOf(value).isBlank()) {
                        values.add(String.valueOf(value));
                    }
                }
            }
        }
        return values;
    }

    private long countFieldValues(
        DataSourceDTO dataSource,
        String baseSql,
        String fieldName,
        String keyword,
        long fallback
    ) {
        try {
            Map<String, Object> result = dataSourceQueryService.executeQuery(
                dataSource,
                DatasetFieldValueSqlBuilder.buildCountQuery(baseSql, fieldName, keyword)
            );
            if (result.get("rows") instanceof List<?> rows && !rows.isEmpty()) {
                Object row = rows.get(0);
                if (row instanceof Map<?, ?> map && !map.isEmpty()) {
                    Object value = map.values().iterator().next();
                    if (value instanceof Number number) {
                        return number.longValue();
                    }
                    if (value != null) {
                        return Long.parseLong(String.valueOf(value));
                    }
                }
            }
        } catch (Exception e) {
            LOG.warn("统计数据集字段取值数量失败 {}: {}", fieldName, e.getMessage());
        }
        return fallback;
    }

    /**
     * 把数据集字段描述合并到查询结果列标签，供表格表头和图表图例使用。
     */
    @SuppressWarnings("unchecked")
    private void attachColumnLabels(Map<String, Object> dataset, Map<String, Object> result) {
        Object rawFields = dataset.get("fields");
        if (rawFields == null) {
            return;
        }
        Map<String, Object> fields;
        try {
            if (rawFields instanceof Map<?, ?> map) {
                fields = new LinkedHashMap<>((Map<String, Object>) map);
            } else {
                fields = objectMapper.readValue(String.valueOf(rawFields), Map.class);
            }
        } catch (JsonProcessingException | IllegalArgumentException e) {
            return;
        }
        Object rawColumns = fields.get("columns");
        if (!(rawColumns instanceof List<?> columns)) {
            return;
        }
        Map<String, String> labels = new LinkedHashMap<>();
        Map<String, String> types = new LinkedHashMap<>();
        List<String> numericColumns = new ArrayList<>();
        if (result.get("columnLabels") instanceof Map<?, ?> existing) {
            for (Map.Entry<?, ?> entry : existing.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    labels.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                }
            }
        }
        for (Object rawColumn : columns) {
            if (!(rawColumn instanceof Map<?, ?> column)) {
                continue;
            }
            String name = asString(column.get("name"));
            String description = asString(column.get("description"));
            String label = description == null || description.isBlank() ? asString(column.get("label")) : description;
            if (name != null && !name.isBlank() && label != null && !label.isBlank()) {
                labels.put(name, label);
            }
            String type = asString(column.get("type"));
            if (name != null && !name.isBlank() && type != null && !type.isBlank()) {
                types.put(name, type);
                if (isNumericType(type)) {
                    numericColumns.add(name);
                }
            }
        }
        if (!labels.isEmpty()) {
            result.put("columnLabels", labels);
        }
        if (!types.isEmpty()) {
            result.put("columnTypes", types);
        }
        if (!numericColumns.isEmpty()) {
            result.put("numericColumns", numericColumns);
        }
    }

    private boolean isNumericType(String type) {
        return type != null && type.matches("(?i)^(number|numeric|decimal|double|float|real|int|integer|bigint|smallint|tinyint|long|short|byte|money|currency|percent).*$");
    }

    /**
     * 从数据集定义中解析当前输出字段名，用于校验数据权限条件引用的字段是否仍然存在。
     */
    @SuppressWarnings("unchecked")
    private Set<String> resolveDatasetFieldNames(Map<String, Object> dataset) {
        Object rawFields = dataset.get("fields");
        if (rawFields == null) {
            return Set.of();
        }
        Map<String, Object> fields;
        try {
            if (rawFields instanceof Map<?, ?> map) {
                fields = new LinkedHashMap<>((Map<String, Object>) map);
            } else {
                fields = objectMapper.readValue(String.valueOf(rawFields), new TypeReference<Map<String, Object>>() {});
            }
        } catch (JsonProcessingException | IllegalArgumentException e) {
            return Set.of();
        }
        Object rawColumns = fields.get("columns");
        if (!(rawColumns instanceof List<?> columns)) {
            return Set.of();
        }
        Set<String> names = new LinkedHashSet<>();
        for (Object rawColumn : columns) {
            if (rawColumn instanceof Map<?, ?> column) {
                String name = asString(column.get("name"));
                if (name != null && !name.isBlank()) {
                    names.add(name);
                }
            } else if (rawColumn != null && !String.valueOf(rawColumn).isBlank()) {
                names.add(String.valueOf(rawColumn));
            }
        }
        return names;
    }

    /**
     * 尝试读取持久化结果。仅当结果状态为 READY、定义摘要一致、筛选字段都能映射到结果列，
     * 且当前用户没有无法下推的指标级数据范围时使用；任何异常都回退实时查询。
     */
    private Map<String, Object> tryPersistedQuery(
        Map<String, Object> dataset,
        List<Map<String, Object>> filters,
        Map<String, Object> filterValues,
        List<DatasetScopeCondition> scopeConditions,
        Set<String> scopeFields,
        DatasetQueryOptions options,
        Map<String, Object> explicitNamedParams
    ) {
        // 看板 spec 中的 id 是数据集本地别名，持久化状态必须按真实数据集 id（refId）判断。
        String datasetId = asString(dataset.get("refId"));
        if (datasetId == null || datasetId.isBlank()) {
            datasetId = asString(dataset.get("id"));
        }
        if (datasetId == null || datasetId.isBlank() || !Boolean.TRUE.equals(dataset.get("persistEnabled"))) {
            return null;
        }
        if (explicitNamedParams != null && !explicitNamedParams.isEmpty()) {
            return null;
        }
        String type = asString(dataset.get("type"));
        boolean sqlDataset = DashboardSpecValidator.DATASET_SQL.equalsIgnoreCase(type);
        // 指标级 RBAC 尚未物化到结果集时，带数据范围的用户必须回退实时查询，避免越权。
        if (!sqlDataset && !roleDataScopeService.resolveEffectiveScopes().isEmpty()) {
            return null;
        }
        Set<String> datasetFields = resolveDatasetFieldNames(dataset);
        List<DatasetScopeCondition> filterConditions = collectPersistedFilterConditions(
            dataset,
            filters,
            filterValues,
            datasetFields,
            sqlDataset
        );
        // 指标时间、事实字段等无法映射到物化结果列的筛选仍回退实时查询。
        if (filterConditions == null) {
            return null;
        }
        if (!datasetPersistenceService.isPersistedUsable(datasetId)) {
            return null;
        }
        String targetDataSourceId = asString(dataset.get("persistTargetDataSourceId"));
        String targetTable = asString(dataset.get("persistTargetTable"));
        if (targetDataSourceId == null || targetDataSourceId.isBlank() || targetTable == null || targetTable.isBlank()) {
            return null;
        }
        try {
            DataSourceDTO target = dataSourceService
                .findOne(targetDataSourceId)
                .orElseThrow(() -> new IllegalArgumentException("持久化目标数据源不存在：" + targetDataSourceId));
            String baseSql = "SELECT * FROM " + DatasetPersistenceService.qualifiedTable(
                target,
                asString(dataset.get("persistTargetSchema")),
                targetTable
            );
            String scopedSql = DatasetScopeSqlBuilder.wrap(baseSql, scopeConditions, scopeFields);
            String filteredSql = filterConditions.isEmpty()
                ? scopedSql
                : DatasetFilterSqlBuilder.wrap(scopedSql, filterConditions, datasetFields);
            String finalSql = DatasetAggregationSqlBuilder.apply(
                target,
                filteredSql,
                options.groupFields(),
                options.aggregations(),
                options.sortField(),
                options.sortOrder(),
                options.limit(),
                options.offset(),
                datasetFields.isEmpty() ? null : datasetFields
            );
            Map<String, Object> result = new LinkedHashMap<>(dataSourceQueryService.executeQuery(target, finalSql));
            result.put("sql", finalSql);
            result.put("querySql", finalSql);
            result.put("persisted", true);
            return result;
        } catch (Exception e) {
            LOG.debug("读取数据集持久化结果失败，回退实时查询 dataset={}: {}", datasetId, e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------- metric data

    private Map<String, Object> queryMetricDataset(
        Map<String, Object> dataset,
        List<Map<String, Object>> filters,
        Map<String, Object> filterValues,
        List<DatasetScopeCondition> scopeConditions,
        DatasetQueryOptions options
    ) throws SQLException {
        MetricQueryDTO dto = buildMetricQueryDTO(dataset, filters, filterValues);
        return metricQueryService.queryDataset(dto, scopeConditions, options);
    }

    private MetricQueryDTO buildMetricQueryDTO(
        Map<String, Object> dataset,
        List<Map<String, Object>> filters,
        Map<String, Object> filterValues
    ) {
        Map<String, Object> metricQuery = asMap(dataset.get("metricQuery"));
        MetricQueryDTO dto = new MetricQueryDTO();
        dto.setMetricCodes(asStringList(metricQuery.get("metricCodes")));
        dto.setDimensions(parseDimensions(metricQuery.get("dimensions")));
        dto.setTimeRange(parseTimeRange(metricQuery.get("timeRange")));

        List<MetricFilterCondition> conditions = new ArrayList<>();
        MetricFilterConfig existing = parseFilterConfig(metricQuery.get("filterConfig"));
        if (existing != null && existing.getConditions() != null) {
            conditions.addAll(existing.getConditions());
        }

        String datasetId = asString(dataset.get("id"));
        for (Map<String, Object> filter : filters) {
            String filterType = asString(filter.get("type"));
            Object value = effectiveValue(filter, filterValues);
            if (isEmptyValue(value)) {
                continue;
            }
            for (Map<String, Object> target : FilterTargetResolver.targetsFor(filter, datasetId)) {
                Map<String, Object> pushdown = FilterTargetResolver.pushdown(target);
                if (!pushdown.isEmpty()) {
                    String kind = asString(pushdown.get("kind"));
                    if (BINDING_METRIC_TIME.equals(kind)) {
                        String[] range = readRange(value);
                        if (range[0] == null || range[1] == null) {
                            continue;
                        }
                        MetricQueryTimeRangeDTO timeRange = new MetricQueryTimeRangeDTO();
                        timeRange.setStart(range[0]);
                        timeRange.setEnd(range[1]);
                        dto.setTimeRange(timeRange);
                    } else if (BINDING_METRIC_DIMENSION.equals(kind)) {
                        MetricFilterCondition condition = buildDimensionCondition(filterType, pushdown, value);
                        if (condition != null) {
                            conditions.add(condition);
                        }
                    } else if (BINDING_METRIC_FACT.equals(kind)) {
                        MetricFilterCondition condition = buildFactCondition(filterType, pushdown, value);
                        if (condition != null) {
                            conditions.add(condition);
                        }
                    }
                } else {
                    String field = FilterTargetResolver.field(target);
                    if (field != null) {
                        MetricFilterCondition condition = buildMetricFieldCondition(dataset, filterType, field, value);
                        if (condition != null) {
                            conditions.add(condition);
                        }
                    }
                }
            }
        }

        if (!conditions.isEmpty()) {
            try {
                MetricFilterConfig config = new MetricFilterConfig();
                config.setConditions(conditions);
                dto.setFilterConfig(objectMapper.writeValueAsString(config));
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("筛选条件序列化失败：" + e.getOriginalMessage());
            }
        }
        return dto;
    }

    /**
     * 直接字段筛选：在指标数据集的维度声明中找到匹配字段，并转换为维度过滤条件。
     */
    private MetricFilterCondition buildMetricFieldCondition(
        Map<String, Object> dataset,
        String filterType,
        String field,
        Object value
    ) {
        Map<String, Object> metricQuery = asMap(dataset.get("metricQuery"));
        for (Map<String, Object> dimension : asMapList(metricQuery.get("dimensions"))) {
            String modelCode = asString(dimension.get("dimensionModelCode"));
            String dimensionRole = asString(dimension.get("dimensionRole"));
            String singleField = asString(dimension.get("dimensionFieldName"));
            List<String> fieldNames = asStringList(dimension.get("dimensionFieldNames"));
            String conditionField = field;
            boolean matched = field.equals(singleField) || fieldNames.contains(field);
            if (!matched && dimensionRole != null && !dimensionRole.isBlank()) {
                // 结果列会追加角色后缀：year -> year__ORDER_DATE
                String suffix = "__" + dimensionRole.trim().toUpperCase(Locale.ROOT);
                if (field.endsWith(suffix)) {
                    String baseField = field.substring(0, field.length() - suffix.length());
                    matched = fieldNames.contains(baseField) || baseField.equals(singleField);
                    if (matched) {
                        conditionField = baseField;
                    } else {
                        Long levelIndex = asLong(dimension.get("levelIndex"));
                        if (
                            levelIndex != null &&
                            modelCode != null &&
                            !modelCode.isBlank() &&
                            metricQueryService.isDimensionLevelField(modelCode, levelIndex.intValue(), baseField)
                        ) {
                            matched = true;
                            conditionField = baseField;
                        }
                    }
                }
            }
            if (!matched) {
                Long levelIndex = asLong(dimension.get("levelIndex"));
                matched =
                    levelIndex != null &&
                    modelCode != null &&
                    !modelCode.isBlank() &&
                    metricQueryService.isDimensionLevelField(modelCode, levelIndex.intValue(), conditionField);
            }
            if (matched) {
                if (modelCode == null || modelCode.isBlank()) {
                    throw new IllegalArgumentException("指标数据集筛选字段缺少维度模型：" + field);
                }
                return buildDimensionCondition(filterType, modelCode, dimensionRole, conditionField, value);
            }
        }
        throw new IllegalArgumentException(
            "指标数据集筛选字段不是维度字段：" + field + "，请改用 metricDimension/metricFactField pushdown"
        );
    }

    private MetricFilterCondition buildDimensionCondition(String filterType, Map<String, Object> binding, Object value) {
        return buildDimensionCondition(
            filterType,
            asString(binding.get("dimensionModelCode")),
            asString(binding.get("dimensionRole")),
            asString(binding.get("dimensionFieldName")),
            value
        );
    }

    private MetricFilterCondition buildDimensionCondition(
        String filterType,
        String dimensionModelCode,
        String dimensionFieldName,
        Object value
    ) {
        return buildDimensionCondition(filterType, dimensionModelCode, null, dimensionFieldName, value);
    }

    private MetricFilterCondition buildDimensionCondition(
        String filterType,
        String dimensionModelCode,
        String dimensionRole,
        String dimensionFieldName,
        Object value
    ) {
        MetricFilterCondition condition = new MetricFilterCondition();
        condition.setType(MetricFilterCondition.TYPE_DIMENSION);
        condition.setDimensionModelCode(dimensionModelCode);
        condition.setDimensionRole(dimensionRole == null || dimensionRole.isBlank() ? null : dimensionRole);
        condition.setDimensionFieldName(dimensionFieldName);
        if (DashboardSpecValidator.FILTER_INPUT.equals(filterType)) {
            condition.setOperator("LIKE");
            condition.setValue("%" + firstValue(value) + "%");
        } else if (
            DashboardSpecValidator.FILTER_NUMBER_RANGE.equals(filterType) ||
            DashboardSpecValidator.FILTER_DATE_RANGE.equals(filterType)
        ) {
            String[] range = normalizeRangeForField(dimensionFieldName, filterType, readRange(value));
            if (range[0] == null && range[1] == null) {
                return null;
            }
            if (range[0] != null && range[1] != null) {
                condition.setOperator("BETWEEN");
                condition.setValue(range[0]);
                condition.setValueEnd(range[1]);
            } else if (range[0] != null) {
                condition.setOperator("GE");
                condition.setValue(range[0]);
            } else {
                condition.setOperator("LE");
                condition.setValue(range[1]);
            }
        } else {
            List<String> values = asStringList(value);
            if (values.isEmpty()) {
                return null;
            }
            if (values.size() == 1) {
                condition.setOperator("EQ");
                condition.setValue(values.get(0));
            } else {
                condition.setOperator("IN");
                condition.setValue(String.join(",", values));
            }
        }
        return condition;
    }

    private MetricFilterCondition buildFactCondition(String filterType, Map<String, Object> binding, Object value) {
        MetricFilterCondition condition = new MetricFilterCondition();
        condition.setType(MetricFilterCondition.TYPE_FACT_FIELD);
        condition.setFactFieldName(asString(binding.get("factFieldName")));
        if (DashboardSpecValidator.FILTER_NUMBER_RANGE.equals(filterType) || DashboardSpecValidator.FILTER_DATE_RANGE.equals(filterType)) {
            String[] range = readRange(value);
            if (range[0] == null && range[1] == null) {
                return null;
            }
            condition.setOperator("BETWEEN");
            condition.setValue(range[0]);
            condition.setValueEnd(range[1]);
            return condition;
        }
        List<String> values = asStringList(value);
        if (values.isEmpty()) {
            return null;
        }
        if (values.size() == 1) {
            condition.setOperator("EQ");
            condition.setValue(values.get(0));
        } else {
            condition.setOperator("IN");
            condition.setValue(String.join(",", values));
        }
        return condition;
    }

    // ---------------------------------------------------------------- sql data

    private Map<String, Object> querySqlDataset(
        String fallbackDataSourceId,
        Map<String, Object> dataset,
        List<Map<String, Object>> filters,
        Map<String, Object> filterValues,
        List<DatasetScopeCondition> scopeConditions,
        Set<String> scopeFields,
        DatasetQueryOptions options,
        Map<String, Object> explicitNamedParams
    ) throws SQLException {
        String sql = DashboardSqlGuard.requireReadOnly(asString(dataset.get("sql")));
        String dataSourceId = asString(dataset.get("dataSourceId"));
        if (dataSourceId == null || dataSourceId.isBlank()) {
            dataSourceId = fallbackDataSourceId;
        }
        if (dataSourceId == null || dataSourceId.isBlank()) {
            throw new IllegalArgumentException("SQL 数据集未绑定数据源");
        }
        final String resolvedDataSourceId = dataSourceId;
        DataSourceDTO dataSource = dataSourceService
            .findOne(resolvedDataSourceId)
            .orElseThrow(() -> new IllegalArgumentException("数据源不存在：" + resolvedDataSourceId));
        if (!scopeConditions.isEmpty() && isElasticsearch(dataSource)) {
            throw new IllegalArgumentException("Elasticsearch 数据源暂不支持数据集行级数据权限");
        }

        Map<String, Object> namedParams = collectSqlParams(dataset, filters, filterValues);
        if (explicitNamedParams != null) {
            namedParams.putAll(explicitNamedParams);
        }
        String effectiveSql = neutralizeEmptyParams(sql, namedParams);
        String renderedSql = renderSql(effectiveSql, namedParams);
        String scopedSql = DatasetScopeSqlBuilder.wrap(renderedSql, scopeConditions, scopeFields);
        Set<String> datasetFields = resolveDatasetFieldNames(dataset);
        List<DatasetScopeCondition> filterConditions = collectSqlColumnConditions(filters, filterValues, dataset, datasetFields);
        String filteredSql = DatasetFilterSqlBuilder.wrap(scopedSql, filterConditions, datasetFields);
        boolean aggregationFallback = options.hasAggregation() && isElasticsearch(dataSource);
        String sortedSql = aggregationFallback
            ? DatasetSortLimitSqlBuilder.apply(
                dataSource,
                filteredSql,
                options.sortField(),
                options.sortOrder(),
                options.limit(),
                options.offset(),
                datasetFields
            )
            : DatasetAggregationSqlBuilder.apply(
                dataSource,
                filteredSql,
                options.groupFields(),
                options.aggregations(),
                options.sortField(),
                options.sortOrder(),
                options.limit(),
                options.offset(),
                datasetFields
            );

        Map<String, Object> result = new LinkedHashMap<>(dataSourceQueryService.executeQuery(dataSource, sortedSql));
        result.put("sql", sql);
        result.put("querySql", sortedSql);
        if (aggregationFallback) {
            result.put("aggregated", false);
        }
        return result;
    }

    /**
     * 把运行时筛选目标转换为物化结果表可执行的列条件。
     *
     * @return 无法映射到结果列的筛选返回 {@code null}，调用方应回退实时查询
     */
    private List<DatasetScopeCondition> collectPersistedFilterConditions(
        Map<String, Object> dataset,
        List<Map<String, Object>> filters,
        Map<String, Object> filterValues,
        Set<String> datasetFields,
        boolean sqlDataset
    ) {
        if (filters == null || filters.isEmpty()) {
            return List.of();
        }
        String datasetId = asString(dataset.get("id"));
        List<DatasetScopeCondition> conditions = new ArrayList<>();
        for (Map<String, Object> filter : filters) {
            String filterType = asString(filter.get("type"));
            Object value = effectiveValue(filter, filterValues);
            if (isEmptyValue(value)) {
                continue;
            }
            for (Map<String, Object> target : FilterTargetResolver.targetsFor(filter, datasetId)) {
                if (!FilterTargetResolver.isServerTarget(target)) {
                    continue;
                }
                Map<String, Object> pushdown = FilterTargetResolver.pushdown(target);
                String field;
                if (!pushdown.isEmpty()) {
                    String kind = asString(pushdown.get("kind"));
                    if (BINDING_METRIC_DIMENSION.equals(kind)) {
                        field = asString(pushdown.get("dimensionFieldName"));
                        if (field == null || field.isBlank()) {
                            field = FilterTargetResolver.field(target);
                        }
                        if (field == null || field.isBlank()) {
                            return null;
                        }
                    } else {
                        // metricTime / metricFactField / sqlParam 等无法稳定映射到结果列。
                        return null;
                    }
                } else {
                    field = FilterTargetResolver.field(target);
                    if (field == null) {
                        continue;
                    }
                }
                if (!datasetFields.isEmpty() && !datasetFields.contains(field)) {
                    if (sqlDataset) {
                        throw new IllegalArgumentException("数据集筛选字段不存在：" + field);
                    }
                    // 指标维度可能不在当前物化结果中，回退实时查询。
                    return null;
                }
                String fieldEnd = FilterTargetResolver.fieldEnd(target);
                if (isRangeFilterType(filterType) && fieldEnd != null && !fieldEnd.equals(field)) {
                    if (!datasetFields.isEmpty() && !datasetFields.contains(fieldEnd)) {
                        if (sqlDataset) {
                            throw new IllegalArgumentException("数据集筛选结束字段不存在：" + fieldEnd);
                        }
                        return null;
                    }
                    conditions.addAll(buildSplitRangeConditions(filterType, field, fieldEnd, value));
                    continue;
                }
                DatasetScopeCondition condition = buildSqlColumnCondition(filterType, field, value);
                if (condition != null) {
                    conditions.add(condition);
                }
            }
        }
        return conditions;
    }

    /**
     * 把 SQL 数据集的直接字段目标转换为外层筛选条件。
     */
    private List<DatasetScopeCondition> collectSqlColumnConditions(
        List<Map<String, Object>> filters,
        Map<String, Object> filterValues,
        Map<String, Object> dataset,
        Set<String> datasetFields
    ) {
        String datasetId = asString(dataset.get("id"));
        List<DatasetScopeCondition> conditions = new ArrayList<>();
        for (Map<String, Object> filter : filters) {
            String filterType = asString(filter.get("type"));
            Object value = effectiveValue(filter, filterValues);
            if (isEmptyValue(value)) {
                continue;
            }
            for (Map<String, Object> target : FilterTargetResolver.targetsFor(filter, datasetId)) {
                if (!FilterTargetResolver.isServerTarget(target)) {
                    continue;
                }
                String field = FilterTargetResolver.field(target);
                if (field == null) {
                    continue;
                }
                if (!datasetFields.isEmpty() && !datasetFields.contains(field)) {
                    throw new IllegalArgumentException("数据集筛选字段不存在：" + field);
                }
                String fieldEnd = FilterTargetResolver.fieldEnd(target);
                if (isRangeFilterType(filterType) && fieldEnd != null && !fieldEnd.equals(field)) {
                    if (!datasetFields.isEmpty() && !datasetFields.contains(fieldEnd)) {
                        throw new IllegalArgumentException("数据集筛选结束字段不存在：" + fieldEnd);
                    }
                    conditions.addAll(buildSplitRangeConditions(filterType, field, fieldEnd, value));
                    continue;
                }
                DatasetScopeCondition condition = buildSqlColumnCondition(filterType, field, value);
                if (condition != null) {
                    conditions.add(condition);
                }
            }
        }
        return conditions;
    }

    private boolean isRangeFilterType(String filterType) {
        return DashboardSpecValidator.FILTER_DATE_RANGE.equals(filterType) ||
            DashboardSpecValidator.FILTER_NUMBER_RANGE.equals(filterType);
    }

    /**
     * 起止字段不同时为范围筛选生成两个单边条件：起始字段 {@code >= start}，结束字段 {@code <= end}。
     */
    private List<DatasetScopeCondition> buildSplitRangeConditions(String filterType, String field, String fieldEnd, Object value) {
        String[] range = readRange(value);
        List<DatasetScopeCondition> conditions = new ArrayList<>();
        if (range[0] != null) {
            String start = normalizeRangeForField(field, filterType, new String[] { range[0], null })[0];
            if (start != null) {
                conditions.add(buildBoundCondition(field, "GE", start));
            }
        }
        if (range[1] != null) {
            String end = normalizeRangeForField(fieldEnd, filterType, new String[] { null, range[1] })[1];
            if (end != null) {
                conditions.add(buildBoundCondition(fieldEnd, "LE", end));
            }
        }
        return conditions;
    }

    private DatasetScopeCondition buildBoundCondition(String field, String operator, String value) {
        DatasetScopeCondition condition = new DatasetScopeCondition();
        condition.setFieldName(field);
        condition.setOperator(operator);
        condition.setValue(value);
        return condition;
    }

    private DatasetScopeCondition buildSqlColumnCondition(String filterType, String field, Object value) {
        DatasetScopeCondition condition = new DatasetScopeCondition();
        condition.setFieldName(field);
        if (DashboardSpecValidator.FILTER_INPUT.equals(filterType)) {
            condition.setOperator("LIKE");
            condition.setValue("%" + firstValue(value) + "%");
            return condition;
        }
        if (DashboardSpecValidator.FILTER_DATE_RANGE.equals(filterType) || DashboardSpecValidator.FILTER_NUMBER_RANGE.equals(filterType)) {
            String[] range = normalizeRangeForField(field, filterType, readRange(value));
            if (range[0] == null && range[1] == null) {
                return null;
            }
            if (range[0] != null && range[1] != null) {
                condition.setOperator("BETWEEN");
                condition.setValue(range[0]);
                condition.setValueEnd(range[1]);
            } else if (range[0] != null) {
                condition.setOperator("GE");
                condition.setValue(range[0]);
            } else {
                condition.setOperator("LE");
                condition.setValue(range[1]);
            }
            return condition;
        }
        List<String> values = asStringList(value);
        if (values.isEmpty()) {
            return null;
        }
        if (values.size() == 1) {
            condition.setOperator("EQ");
            condition.setValue(values.get(0));
        } else {
            condition.setOperator("IN");
            condition.setValue(String.join(",", values));
        }
        return condition;
    }

    private static boolean isElasticsearch(DataSourceDTO dataSource) {
        return dataSource != null && "ELASTICSEARCH".equalsIgnoreCase(dataSource.getType());
    }

    private Map<String, Object> collectSqlParams(
        Map<String, Object> dataset,
        List<Map<String, Object>> filters,
        Map<String, Object> filterValues
    ) {
        String datasetId = asString(dataset.get("id"));
        Map<String, Object> named = new LinkedHashMap<>();
        for (Map<String, Object> filter : filters) {
            String filterType = asString(filter.get("type"));
            Object value = effectiveValue(filter, filterValues);
            boolean emptyValue = isEmptyValue(value);
            for (Map<String, Object> binding : filterPushdowns(filter, datasetId)) {
                if (!BINDING_SQL_PARAM.equals(asString(binding.get("kind")))) {
                    continue;
                }
                String param = asString(binding.get("param"));
                String paramEnd = asString(binding.get("paramEnd"));
                if (emptyValue) {
                    // 空筛选条件：该占位符在做谓词中和处理，不再参与绑定，等价于「不过滤，取全部」
                    continue;
                }
                if (DashboardSpecValidator.FILTER_DATE_RANGE.equals(filterType) || DashboardSpecValidator.FILTER_NUMBER_RANGE.equals(filterType)) {
                    String[] range = readRange(value);
                    if (range[0] != null) {
                        named.put(param, range[0]);
                    }
                    if (paramEnd != null && !paramEnd.isBlank() && range[1] != null) {
                        named.put(paramEnd, range[1]);
                    }
                } else {
                    named.put(param, value);
                }
            }
        }
        return named;
    }

    /**
     * 空筛选条件的占位符中和：把 {@code col = ${x}} / {@code col IN (${x})} / {@code col BETWEEN ${x} AND ${y}}
     * 等谓词替换为恒真 {@code 1=1}，从而在筛选器未设值时返回全部数据，同时保证 SQL 合法。
     */
    public static String neutralizeEmptyParams(String sql, Map<String, Object> namedParams) {
        Set<String> emptyParams = new LinkedHashSet<>();
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(sql);
        while (matcher.find()) {
            String name = matcher.group(1);
            if (!namedParams.containsKey(name)) {
                emptyParams.add(name);
            }
        }
        String result = neutralizeBetweenPredicates(sql, emptyParams);
        for (String name : emptyParams) {
            result = neutralizeParam(result, name);
        }
        return result;
    }

    /**
     * 先整体中和 BETWEEN：任一端为空时把整个区间条件替换为 {@code 1=1}，
     * 避免先替换一端后留下 {@code AND '${end}'} 这样的非法片段。
     */
    private static String neutralizeBetweenPredicates(String sql, Set<String> emptyParams) {
        Pattern between = Pattern.compile(
            "(?i)([A-Za-z0-9_.\"`]+\\s+BETWEEN\\s+)(['\"]?\\s*%?\\s*\\$\\{(\\w+)\\}\\s*%?\\s*['\"]?)(\\s+AND\\s+)(['\"]?\\s*%?\\s*\\$\\{(\\w+)\\}\\s*%?\\s*['\"]?)"
        );
        Matcher matcher = between.matcher(sql);
        StringBuilder builder = new StringBuilder();
        while (matcher.find()) {
            String first = matcher.group(3);
            String second = matcher.group(6);
            matcher.appendReplacement(
                builder,
                emptyParams.contains(first) || emptyParams.contains(second) ? "1=1" : Matcher.quoteReplacement(matcher.group())
            );
        }
        matcher.appendTail(builder);
        return builder.toString();
    }

    private static String neutralizeParam(String sql, String name) {
        Pattern predicate = Pattern.compile(
            "(?i)([A-Za-z0-9_.\"`]+\\s*(?:NOT\\s+IN\\s*\\(|IN\\s*\\(|NOT\\s+LIKE|LIKE|BETWEEN|<>|!=|>=|<=|=|>|<)\\s*)" +
            "['\"]?\\s*%?\\s*\\$\\{" +
            Pattern.quote(name) +
            "\\}\\s*%?\\s*['\"]?(\\)?)"
        );
        String replaced = predicate.matcher(sql).replaceAll("1=1");
        // 兜底处理连接词后残留的空占位符，避免生成 `AND '1=1'` 这类非法 SQL。
        Pattern conjunction = Pattern.compile(
            "(?i)(?<![A-Za-z])(AND|OR)\\s*['\"]?\\s*%?\\s*\\$\\{" + Pattern.quote(name) + "\\}\\s*%?\\s*['\"]?"
        );
        replaced = conjunction.matcher(replaced).replaceAll(" $1 1=1");
        return replaced.replace("${" + name + "}", "1=1");
    }

    /**
     * 渲染 SQL：把 {@code ${参数名}} 替换为安全的字面量。
     *
     * <p>相比预编译占位符，字面量渲染能正确处理 AI 生成 SQL 中常见的引号包裹
     * （如 {@code '${x}'}、{@code '%${x}%'}）场景，避免 {@code '?'} 落在字符串内导致参数个数不匹配。
     * 字符串值通过转义单引号防止 SQL 注入，数值/布尔保持原样。
     */
    public static String renderSql(String sql, Map<String, Object> namedParams) {
        if (sql == null || sql.isEmpty()) {
            return sql;
        }
        StringBuilder out = new StringBuilder(sql.length());
        boolean inSingle = false;
        boolean inDouble = false;
        int i = 0;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
                out.append(c);
                i++;
                continue;
            }
            if (c == '"' && !inSingle) {
                inDouble = !inDouble;
                out.append(c);
                i++;
                continue;
            }
            if (c == '$' && i + 1 < sql.length() && sql.charAt(i + 1) == '{') {
                int end = sql.indexOf('}', i + 2);
                if (end > 0) {
                    String name = sql.substring(i + 2, end);
                    if (name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                        Object value = namedParams.get(name);
                        out.append(inSingle || inDouble ? rawLiteral(value) : sqlLiteral(value));
                        i = end + 1;
                        continue;
                    }
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static String sqlLiteral(Object value) {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                return "NULL";
            }
            StringBuilder builder = new StringBuilder();
            for (int index = 0; index < list.size(); index++) {
                if (index > 0) {
                    builder.append(", ");
                }
                builder.append(sqlLiteral(list.get(index)));
            }
            return builder.toString();
        }
        return "'" + String.valueOf(value).replace("'", "''") + "'";
    }

    private static String rawLiteral(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof List<?> list) {
            StringBuilder builder = new StringBuilder();
            for (int index = 0; index < list.size(); index++) {
                if (index > 0) {
                    builder.append(",");
                }
                builder.append(String.valueOf(list.get(index)).replace("'", "''"));
            }
            return builder.toString();
        }
        return String.valueOf(value).replace("'", "''");
    }

    // ---------------------------------------------------------------- helpers

    private List<MetricQueryFieldDTO> parseDimensions(Object raw) {
        List<MetricQueryFieldDTO> dimensions = new ArrayList<>();
        for (Map<String, Object> item : asMapList(raw)) {
            String code = asString(item.get("dimensionModelCode"));
            if (code == null || code.isBlank()) {
                continue;
            }
            MetricQueryFieldDTO field = new MetricQueryFieldDTO();
            field.setDimensionModelCode(code);
            String role = asString(item.get("dimensionRole"));
            if (role != null && !role.isBlank()) {
                field.setDimensionRole(role);
            }
            List<String> fieldNames = asStringList(item.get("dimensionFieldNames"));
            if (!fieldNames.isEmpty()) {
                field.setDimensionFieldNames(fieldNames);
            } else {
                String single = asString(item.get("dimensionFieldName"));
                if (single != null && !single.isBlank()) {
                    field.setDimensionFieldName(single);
                }
            }
            Long levelIndex = asLong(item.get("levelIndex"));
            if (levelIndex != null) {
                field.setLevelIndex(levelIndex.intValue());
            }
            dimensions.add(field);
        }
        return dimensions;
    }

    private MetricQueryTimeRangeDTO parseTimeRange(Object raw) {
        String[] range = readRange(raw);
        if (range[0] == null && range[1] == null) {
            return null;
        }
        MetricQueryTimeRangeDTO timeRange = new MetricQueryTimeRangeDTO();
        timeRange.setStart(range[0]);
        timeRange.setEnd(range[1]);
        return timeRange;
    }

    private MetricFilterConfig parseFilterConfig(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            if (raw instanceof String text) {
                if (text.isBlank()) {
                    return null;
                }
                return objectMapper.readValue(text, MetricFilterConfig.class);
            }
            if (raw instanceof Map<?, ?>) {
                return objectMapper.convertValue(raw, MetricFilterConfig.class);
            }
        } catch (JsonProcessingException | IllegalArgumentException e) {
            LOG.warn("解析数据集 filterConfig 失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 从 targets 中提取当前数据集的 pushdown 配置。
     */
    private List<Map<String, Object>> filterPushdowns(Map<String, Object> filter, String datasetId) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> target : FilterTargetResolver.targetsFor(filter, datasetId)) {
            Map<String, Object> pushdown = FilterTargetResolver.pushdown(target);
            if (!pushdown.isEmpty()) {
                result.add(pushdown);
            }
        }
        return result;
    }

    private Object effectiveValue(Map<String, Object> filter, Map<String, Object> filterValues) {
        String id = asString(filter.get("id"));
        if (filterValues != null && filterValues.containsKey(id)) {
            return filterValues.get(id);
        }
        String type = asString(filter.get("type"));
        Object preset = filter.get("defaultPreset");
        if (preset != null && DashboardSpecValidator.FILTER_DATE_RANGE.equals(type)) {
            String granularity = asString(filter.get("dateGranularity"));
            Map<String, String> resolved = DashboardDateRangePreset.resolve(
                asString(preset),
                granularity == null ? DashboardSpecValidator.DATE_GRANULARITY_DATE : granularity,
                LocalDate.now()
            );
            if (resolved != null) {
                return resolved;
            }
        }
        return filter.get("defaultValue");
    }

    private boolean isEmptyValue(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof String text) {
            return text.isBlank();
        }
        if (value instanceof List<?> list) {
            return list.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return map.values().stream().allMatch(this::isEmptyValue);
        }
        return false;
    }

    /**
     * 读取区间值，兼容 {@code {start,end}} / {@code {min,max}} / {@code [a,b]}。
     */
    private String[] readRange(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            String first = firstNonNull(map.get("start"), map.get("min"), map.get("from"));
            String second = firstNonNull(map.get("end"), map.get("max"), map.get("to"));
            return new String[] { blankToNull(first), blankToNull(second) };
        }
        if (raw instanceof List<?> list) {
            String first = list.isEmpty() ? null : String.valueOf(list.get(0));
            String second = list.size() < 2 ? null : String.valueOf(list.get(1));
            return new String[] { blankToNull(first), blankToNull(second) };
        }
        if (raw instanceof String text && text.contains(",")) {
            String[] parts = text.split(",", 2);
            return new String[] { blankToNull(parts[0]), blankToNull(parts[1]) };
        }
        return new String[] { null, null };
    }

    /**
     * 日期范围筛选绑定月份字段时，把日期值收敛到月份粒度。
     *
     * <p>例如 {@code month_name} 的值为 {@code 2025-01}，而日期控件提交
     * {@code 2025-01-01 ~ 2025-12-31}；直接使用 BETWEEN 会把 1 月排除在外。
     */
    private String[] normalizeRangeForField(String field, String filterType, String[] range) {
        if (
            range == null ||
            !DashboardSpecValidator.FILTER_DATE_RANGE.equals(filterType) ||
            field == null ||
            field.isBlank()
        ) {
            return range;
        }
        String name = field.toLowerCase(Locale.ROOT);
        if (!isMonthField(name)) {
            return range;
        }
        return new String[] { normalizeMonthValue(range[0], name), normalizeMonthValue(range[1], name) };
    }

    private boolean isMonthField(String fieldName) {
        if (fieldName.contains("date") || fieldName.contains("time") || fieldName.contains("day")) {
            return false;
        }
        return fieldName.contains("month") || fieldName.equals("ym") || fieldName.endsWith("_ym");
    }

    private String normalizeMonthValue(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            return value;
        }
        String digits = value.replaceAll("\\D", "");
        if (digits.length() < 6) {
            return value;
        }
        String year = digits.substring(0, 4);
        String month = digits.substring(4, 6);
        int monthNumber;
        try {
            monthNumber = Integer.parseInt(month);
        } catch (NumberFormatException e) {
            return value;
        }
        if (monthNumber < 1 || monthNumber > 12) {
            return value;
        }
        boolean numericKey =
            fieldName.endsWith("_id") ||
            fieldName.endsWith("_key") ||
            fieldName.endsWith("_code") ||
            fieldName.endsWith("_no") ||
            fieldName.endsWith("_num") ||
            fieldName.endsWith("_number");
        return numericKey ? year + month : year + "-" + month;
    }

    private String firstValue(Object value) {
        List<String> list = asStringList(value);
        return list.isEmpty() ? "" : list.get(0);
    }

    private static String firstNonNull(Object... values) {
        return Arrays.stream(values).filter(v -> v != null && !String.valueOf(v).isBlank()).map(String::valueOf).findFirst().orElse(null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    public static Map<String, Object> asMap(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> cast = new LinkedHashMap<>((Map<String, Object>) map);
            return cast;
        }
        return new LinkedHashMap<>();
    }

    public static List<Map<String, Object>> asMapList(Object raw) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object element : list) {
                if (element instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> cast = new LinkedHashMap<>((Map<String, Object>) map);
                    result.add(cast);
                }
            }
        }
        return result;
    }

    public static String asString(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    public static Long asLong(Object raw) {
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public static List<String> asStringList(Object raw) {
        List<String> result = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    result.add(String.valueOf(item));
                }
            }
        } else if (raw instanceof String text && !text.isBlank()) {
            result.add(text);
        }
        return result;
    }
}
