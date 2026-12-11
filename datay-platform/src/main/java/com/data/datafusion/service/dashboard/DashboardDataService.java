package com.data.datafusion.service.dashboard;

import com.data.datafusion.domain.AnalysisDashboard;
import com.data.datafusion.domain.DataModel;
import com.data.datafusion.repository.AnalysisDashboardRepository;
import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.security.SecurityUtils;
import com.data.datafusion.service.DimensionValueService;
import com.data.datafusion.service.dataset.DatasetScopeSqlBuilder;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 看板数据查询服务。
 *
 * <p>按看板 spec 中的数据集定义执行查询。数据集既可以是内嵌定义，也可以是对
 * {@link com.data.datafusion.domain.AnalysisDataset} 的引用，引用会在执行前解析为最新定义。
 * 实际的指标 / SQL 执行由 {@link DatasetQueryService} 完成。
 */
@Service
public class DashboardDataService {

    private static final Logger LOG = LoggerFactory.getLogger(DashboardDataService.class);

    /** 已保存看板的批量查询结果缓存；设计页预览不缓存，避免草稿互相污染。 */
    private static final long QUERY_CACHE_TTL_MS = 30_000L;
    private static final int QUERY_CACHE_MAX_ENTRIES = 256;

    /** 图表明细下钻的临时筛选器前缀与请求约束。 */
    private static final String DRILL_FILTER_PREFIX = "__drill_";
    private static final String LINKAGE_FILTER_PREFIX = "__linkage_";
    private static final int MAX_LINKAGE_CONDITIONS = 20;
    private static final int MAX_DRILL_DIMENSIONS = 10;
    private static final int DEFAULT_DRILL_LIMIT = 50;
    private static final int MAX_DRILL_LIMIT = 500;
    private static final int MAX_DRILL_OFFSET = 1_000_000;

    private final Map<String, CacheEntry> queryCache = Collections.synchronizedMap(
        new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                return size() > QUERY_CACHE_MAX_ENTRIES;
            }
        }
    );

    private final AnalysisDashboardRepository dashboardRepository;
    private final DashboardSpecValidator specValidator;
    private final AnalysisDatasetResolver datasetResolver;
    private final DatasetQueryService datasetQueryService;
    private final DimensionValueService dimensionValueService;
    private final DataModelRepository dataModelRepository;

    public DashboardDataService(
        AnalysisDashboardRepository dashboardRepository,
        DashboardSpecValidator specValidator,
        AnalysisDatasetResolver datasetResolver,
        DatasetQueryService datasetQueryService,
        DimensionValueService dimensionValueService,
        DataModelRepository dataModelRepository
    ) {
        this.dashboardRepository = dashboardRepository;
        this.specValidator = specValidator;
        this.datasetResolver = datasetResolver;
        this.datasetQueryService = datasetQueryService;
        this.dimensionValueService = dimensionValueService;
        this.dataModelRepository = dataModelRepository;
    }

    /**
     * 执行看板的某个数据集。
     *
     * @param dashboardId  看板 id
     * @param datasetId    数据集 id（看板本地别名）
     * @param filterValues 运行时筛选器值，键为筛选器 id；缺省时回退到 spec 中的 defaultValue
     * @return {@code columns} / {@code rows} / {@code affectedRows} / {@code sql}
     */
    @Transactional(readOnly = true)
    public Map<String, Object> queryDataset(String dashboardId, String datasetId, Map<String, Object> filterValues) throws SQLException {
        AnalysisDashboard dashboard = dashboardRepository
            .findById(dashboardId)
            .orElseThrow(() -> new IllegalArgumentException("看板不存在：" + dashboardId));
        Map<String, Object> spec = datasetResolver.resolveSpec(specValidator.parse(dashboard.getSpec()));
        return queryDataset(spec, dashboard.getDataSourceId(), datasetId, filterValues);
    }

    /**
     * 基于内存中的看板 spec 执行数据集，用于设计页未保存时的实时预览。
     */
    public Map<String, Object> queryDataset(
        Map<String, Object> spec,
        String fallbackDataSourceId,
        String datasetId,
        Map<String, Object> filterValues
    ) throws SQLException {
        Map<String, Object> resolved = datasetResolver.resolveSpec(spec);
        return executeDataset(resolved, fallbackDataSourceId, datasetId, filterValues);
    }

    /**
     * 批量执行看板的多个数据集；单个数据集失败不影响其他结果。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> queryDatasets(String dashboardId, List<String> datasetIds, Map<String, Object> filterValues) {
        AnalysisDashboard dashboard = dashboardRepository
            .findById(dashboardId)
            .orElseThrow(() -> new IllegalArgumentException("看板不存在：" + dashboardId));
        Map<String, Object> spec = datasetResolver.resolveSpec(specValidator.parse(dashboard.getSpec()));
        Map<String, Object> result = queryAll(spec, dashboard.getDataSourceId(), datasetIds, List.of(), filterValues);
        result.remove("widgets");
        result.remove("widgetErrors");
        return result;
    }

    /**
     * 基于内存 spec 批量执行数据集，供设计器预览复用。
     */
    public Map<String, Object> queryDatasets(
        Map<String, Object> spec,
        String fallbackDataSourceId,
        List<String> datasetIds,
        Map<String, Object> filterValues
    ) {
        Map<String, Object> result = queryAll(spec, fallbackDataSourceId, datasetIds, List.of(), filterValues);
        result.remove("widgets");
        result.remove("widgetErrors");
        return result;
    }

    /**
     * 批量执行数据集原始查询与组件级查询（带 encode.sort/limit）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> queryWidgets(
        String dashboardId,
        List<String> datasetIds,
        List<Map<String, Object>> queries,
        Map<String, Object> filterValues
    ) {
        String cacheKey = queryCacheKey(dashboardId, datasetIds, queries, filterValues);
        Map<String, Object> cached = cachedResult(cacheKey);
        if (cached != null) {
            LOG.debug("Dashboard query cache hit: {}", dashboardId);
            return cached;
        }
        AnalysisDashboard dashboard = dashboardRepository
            .findById(dashboardId)
            .orElseThrow(() -> new IllegalArgumentException("看板不存在：" + dashboardId));
        Map<String, Object> spec = datasetResolver.resolveSpec(specValidator.parse(dashboard.getSpec()));
        Map<String, Object> result = queryAll(spec, dashboard.getDataSourceId(), datasetIds, queries, filterValues);
        putCachedResult(cacheKey, result);
        return result;
    }

    /** 清除某个看板的查询缓存；看板保存/删除后可主动调用。 */
    public void evictDashboardCache(String dashboardId) {
        if (dashboardId == null || dashboardId.isBlank()) {
            return;
        }
        synchronized (queryCache) {
            queryCache.keySet().removeIf(key -> key.startsWith(dashboardId + "|"));
        }
    }

    /** 清空全部查询缓存，供测试或运维手动刷新使用。 */
    public void clearQueryCache() {
        queryCache.clear();
    }

    private Map<String, Object> cachedResult(String key) {
        CacheEntry entry = queryCache.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.expiresAt() < System.currentTimeMillis()) {
            queryCache.remove(key);
            return null;
        }
        return entry.result();
    }

    private void putCachedResult(String key, Map<String, Object> result) {
        if (result == null || hasErrors(result.get("errors")) || hasErrors(result.get("widgetErrors"))) {
            return;
        }
        queryCache.put(key, new CacheEntry(result, System.currentTimeMillis() + QUERY_CACHE_TTL_MS));
    }

    private boolean hasErrors(Object raw) {
        return raw instanceof Map<?, ?> map && !map.isEmpty();
    }

    private String queryCacheKey(
        String dashboardId,
        List<String> datasetIds,
        List<Map<String, Object>> queries,
        Map<String, Object> filterValues
    ) {
        List<String> ids = datasetIds == null ? new ArrayList<>() : new ArrayList<>(datasetIds);
        Collections.sort(ids);
        List<String> queryParts = new ArrayList<>();
        for (Map<String, Object> query : queries == null ? List.<Map<String, Object>>of() : queries) {
            queryParts.add(
                String.join(
                    "|",
                    String.valueOf(query.get("id")),
                    String.valueOf(query.get("datasetId")),
                    String.valueOf(query.get("sortField")),
                    String.valueOf(query.get("sortOrder")),
                    String.valueOf(query.get("limit")),
                    String.valueOf(query.get("offset")),
                    String.valueOf(query.get("groupFields")),
                    String.valueOf(query.get("aggregations")),
                    String.valueOf(query.get("conditions"))
                )
            );
        }
        Collections.sort(queryParts);
        Map<String, Object> filters = filterValues == null ? Map.of() : new TreeMap<>(filterValues);
        // 用户作用域放在末尾：{@link #evictDashboardCache(String)} 按 dashboardId 前缀清理缓存。
        return dashboardId + "|" + ids + "|" + queryParts + "|" + filters + "|" + cacheUserScope();
    }

    /**
     * 缓存结果按调用者隔离。
     *
     * <p>数据集执行结果已经带上调用者视角的可见性（字段脱敏/裁剪、行级数据权限），
     * 同一份缓存不能再被其他用户复用，否则管理员查到的明文或他人的行级范围会泄漏给
     * 后续访问者。未认证上下文（例如内部调用）使用固定作用域。</p>
     */
    private String cacheUserScope() {
        return SecurityUtils.getCurrentUserLogin().orElse("__anonymous__");
    }

    private record CacheEntry(Map<String, Object> result, long expiresAt) {}

    public Map<String, Object> queryWidgets(
        Map<String, Object> spec,
        String fallbackDataSourceId,
        List<String> datasetIds,
        List<Map<String, Object>> queries,
        Map<String, Object> filterValues
    ) {
        return queryAll(spec, fallbackDataSourceId, datasetIds, queries, filterValues);
    }

    /**
     * 图表明细下钻：按点击维度过滤数据集，并去掉组件级分组聚合。
     *
     * <p>请求体包含 {@code datasetId}、{@code dimensions}、{@code filterValues} 以及分页/排序参数。
     * 明细查询复用数据集筛选链路，只追加点击维度的等值/IN 条件，不修改数据集本身。</p>
     */
    @Transactional(readOnly = true)
    public Map<String, Object> drillDataset(String dashboardId, Map<String, Object> body) throws SQLException {
        AnalysisDashboard dashboard = dashboardRepository
            .findById(dashboardId)
            .orElseThrow(() -> new IllegalArgumentException("看板不存在：" + dashboardId));
        Map<String, Object> spec = specValidator.parse(dashboard.getSpec());
        return drillDataset(spec, dashboard.getDataSourceId(), body);
    }

    /**
     * 基于内存中的看板 spec 执行图表明细下钻，供设计页未保存预览使用。
     */
    public Map<String, Object> drillDataset(
        Map<String, Object> spec,
        String fallbackDataSourceId,
        Map<String, Object> body
    ) throws SQLException {
        Map<String, Object> request = body == null ? Map.of() : body;
        Map<String, Object> resolved = datasetResolver.resolveSpec(spec);
        String datasetId = DatasetQueryService.asString(request.get("datasetId"));
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("下钻数据集不能为空");
        }
        Map<String, Object> dataset = findDataset(resolved, datasetId);

        List<Map<String, Object>> dimensions = DatasetQueryService.asMapList(request.get("dimensions"));
        if (dimensions.isEmpty()) {
            throw new IllegalArgumentException("下钻维度不能为空");
        }
        if (dimensions.size() > MAX_DRILL_DIMENSIONS) {
            throw new IllegalArgumentException("下钻维度最多 " + MAX_DRILL_DIMENSIONS + " 个");
        }
        List<Map<String, Object>> filters = new ArrayList<>(asMapList(resolved.get("filters")));
        Map<String, Object> filterValues = sanitizeTransientFilterValues(request.get("filterValues"));
        int index = 0;
        for (Map<String, Object> dimension : dimensions) {
            String rawField = DatasetQueryService.asString(dimension.get("field"));
            if (rawField == null || rawField.isBlank()) {
                throw new IllegalArgumentException("下钻维度字段不能为空");
            }
            String field = DatasetScopeSqlBuilder.requireIdentifier(rawField);
            List<String> values = DatasetQueryService.asStringList(dimension.get("values"));
            if (values.isEmpty()) {
                throw new IllegalArgumentException("下钻维度 " + field + " 缺少取值");
            }
            String filterId = DRILL_FILTER_PREFIX + index++;
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("datasetId", datasetId);
            target.put("field", field);
            target.put("mode", FilterTargetResolver.MODE_SERVER);
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put("id", filterId);
            filter.put("type", DashboardSpecValidator.FILTER_SELECT);
            filter.put("targets", List.of(target));
            filters.add(filter);
            filterValues.put(filterId, values.size() == 1 ? values.get(0) : values);
        }
        Map<String, Object> drillSpec = new LinkedHashMap<>(resolved);
        drillSpec.put("filters", filters);
        return executeDataset(dataset, drillSpec, fallbackDataSourceId, filterValues, drillOptions(request));
    }

    /** 过滤掉调用方可能伪造的临时下钻 / 联动条件，避免覆盖服务端生成的条件。 */
    private Map<String, Object> sanitizeTransientFilterValues(Object raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                String key = String.valueOf(entry.getKey());
                if (!key.startsWith(DRILL_FILTER_PREFIX) && !key.startsWith(LINKAGE_FILTER_PREFIX)) {
                    result.put(key, entry.getValue());
                }
            }
        }
        return result;
    }

    /**
     * 把组件查询携带的联动条件转换为数据集筛选器。
     *
     * <p>这些条件只对当前查询生效：SQL 数据集会包一层外层 WHERE，指标数据集按维度过滤；
     * 字段名经过标识符校验，避免把任意 SQL 片段带进查询。</p>
     */
    private void appendLinkageConditions(
        Map<String, Object> query,
        String datasetId,
        List<Map<String, Object>> filters,
        Map<String, Object> filterValues
    ) {
        List<Map<String, Object>> conditions = asMapList(query.get("conditions"));
        if (conditions.size() > MAX_LINKAGE_CONDITIONS) {
            throw new IllegalArgumentException("联动条件最多 " + MAX_LINKAGE_CONDITIONS + " 个");
        }
        int index = 0;
        for (Map<String, Object> condition : conditions) {
            String rawField = DatasetQueryService.asString(condition.get("field"));
            if (rawField == null || rawField.isBlank()) {
                continue;
            }
            String field = DatasetScopeSqlBuilder.requireIdentifier(rawField);
            List<String> values = DatasetQueryService.asStringList(condition.get("values"));
            if (values.isEmpty()) {
                continue;
            }
            String filterId = LINKAGE_FILTER_PREFIX + index++;
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("datasetId", datasetId);
            target.put("field", field);
            target.put("mode", FilterTargetResolver.MODE_SERVER);
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put("id", filterId);
            filter.put("type", DashboardSpecValidator.FILTER_SELECT);
            filter.put("targets", List.of(target));
            filters.add(filter);
            filterValues.put(filterId, values.size() == 1 ? values.get(0) : values);
        }
    }

    /** 下钻查询不携带分组与聚合，只保留排序和分页。 */
    private DatasetQueryOptions drillOptions(Map<String, Object> request) {
        Long limit = DatasetQueryService.asLong(request.get("limit"));
        int rowLimit = limit == null ? DEFAULT_DRILL_LIMIT : (int) Math.max(1, Math.min(limit, MAX_DRILL_LIMIT));
        Long offset = DatasetQueryService.asLong(request.get("offset"));
        int rowOffset = offset == null ? 0 : (int) Math.max(0, Math.min(offset, MAX_DRILL_OFFSET));
        String sortField = DatasetQueryService.asString(request.get("sortField"));
        if (sortField != null && !sortField.isBlank()) {
            sortField = DatasetScopeSqlBuilder.requireIdentifier(sortField);
        } else {
            sortField = null;
        }
        String sortOrder = DatasetQueryService.asString(request.get("sortOrder"));
        if (sortOrder != null && !"asc".equalsIgnoreCase(sortOrder) && !"desc".equalsIgnoreCase(sortOrder)) {
            throw new IllegalArgumentException("排序方向只能是 asc 或 desc：" + sortOrder);
        }
        return new DatasetQueryOptions(sortField, sortOrder, rowLimit, rowOffset, List.of(), List.of());
    }

    private Map<String, Object> queryAll(
        Map<String, Object> spec,
        String fallbackDataSourceId,
        List<String> datasetIds,
        List<Map<String, Object>> queries,
        Map<String, Object> filterValues
    ) {
        Map<String, Object> resolved = datasetResolver.resolveSpec(spec);
        boolean hasQueries = queries != null && !queries.isEmpty();
        List<String> requested = datasetIds == null || (datasetIds.isEmpty() && !hasQueries)
            ? asMapList(resolved.get("datasets")).stream().map(dataset -> DatasetQueryService.asString(dataset.get("id"))).toList()
            : datasetIds;
        Map<String, Object> datasetsResult = new LinkedHashMap<>();
        Map<String, Object> errors = new LinkedHashMap<>();
        Map<String, Object> widgetResult = new LinkedHashMap<>();
        Map<String, Object> widgetErrors = new LinkedHashMap<>();
        Map<String, Map<String, Object>> datasetById = new LinkedHashMap<>();
        for (Map<String, Object> dataset : asMapList(resolved.get("datasets"))) {
            String id = DatasetQueryService.asString(dataset.get("id"));
            if (id != null && !id.isBlank()) {
                datasetById.put(id, dataset);
            }
        }
        for (String datasetId : requested) {
            if (datasetId == null || datasetId.isBlank()) {
                continue;
            }
            Map<String, Object> dataset = datasetById.get(datasetId);
            if (dataset == null) {
                errors.put(datasetId, "数据集不存在：" + datasetId);
                continue;
            }
            try {
                datasetsResult.put(
                    datasetId,
                    executeDataset(dataset, resolved, fallbackDataSourceId, filterValues, DatasetQueryOptions.NONE)
                );
            } catch (SQLException | RuntimeException e) {
                errors.put(datasetId, e.getMessage() == null ? "查询失败" : e.getMessage());
            }
        }
        for (Map<String, Object> query : queries == null ? List.<Map<String, Object>>of() : queries) {
            String queryId = DatasetQueryService.asString(query.get("id"));
            String datasetId = DatasetQueryService.asString(query.get("datasetId"));
            if (queryId == null || queryId.isBlank() || datasetId == null || datasetId.isBlank()) {
                continue;
            }
            Map<String, Object> dataset = datasetById.get(datasetId);
            if (dataset == null) {
                widgetErrors.put(queryId, "数据集不存在：" + datasetId);
                continue;
            }
            try {
                DatasetQueryOptions options = queryOptions(query);
                // 联动条件只作用于当前组件查询，不写入数据集或看板筛选器。
                Map<String, Object> queryFilterValues = sanitizeTransientFilterValues(filterValues);
                List<Map<String, Object>> queryFilters = new ArrayList<>(asMapList(resolved.get("filters")));
                appendLinkageConditions(query, datasetId, queryFilters, queryFilterValues);
                Map<String, Object> querySpec = new LinkedHashMap<>(resolved);
                querySpec.put("filters", queryFilters);
                widgetResult.put(queryId, executeDataset(dataset, querySpec, fallbackDataSourceId, queryFilterValues, options));
            } catch (SQLException | RuntimeException e) {
                widgetErrors.put(queryId, e.getMessage() == null ? "查询失败" : e.getMessage());
            }
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("datasets", datasetsResult);
        response.put("widgets", widgetResult);
        if (!errors.isEmpty()) {
            response.put("errors", errors);
        }
        if (!widgetErrors.isEmpty()) {
            response.put("widgetErrors", widgetErrors);
        }
        return response;
    }

    private DatasetQueryOptions queryOptions(Map<String, Object> query) {
        Long limit = DatasetQueryService.asLong(query.get("limit"));
        Long offset = DatasetQueryService.asLong(query.get("offset"));
        String sortOrder = DatasetQueryService.asString(query.get("sortOrder"));
        if (sortOrder != null && !"asc".equalsIgnoreCase(sortOrder) && !"desc".equalsIgnoreCase(sortOrder)) {
            throw new IllegalArgumentException("排序方向只能是 asc 或 desc：" + sortOrder);
        }
        List<String> groupFields = DatasetQueryService.asStringList(query.get("groupFields"));
        List<DatasetQueryOptions.Aggregation> aggregations = new ArrayList<>();
        for (Map<String, Object> item : DatasetQueryService.asMapList(query.get("aggregations"))) {
            String field = DatasetQueryService.asString(item.get("field"));
            if (field == null || field.isBlank()) {
                continue;
            }
            String agg = DatasetQueryService.asString(item.get("agg"));
            aggregations.add(new DatasetQueryOptions.Aggregation(field.trim(), agg == null ? "sum" : agg.trim()));
        }
        return new DatasetQueryOptions(
            DatasetQueryService.asString(query.get("sortField")),
            sortOrder,
            limit == null ? null : limit.intValue(),
            offset == null ? null : offset.intValue(),
            groupFields,
            aggregations
        );
    }

    private Map<String, Object> executeDataset(
        Map<String, Object> resolved,
        String fallbackDataSourceId,
        String datasetId,
        Map<String, Object> filterValues
    ) throws SQLException {
        return executeDataset(
            findDataset(resolved, datasetId),
            resolved,
            fallbackDataSourceId,
            filterValues,
            DatasetQueryOptions.NONE
        );
    }

    private Map<String, Object> executeDataset(
        Map<String, Object> dataset,
        Map<String, Object> resolved,
        String fallbackDataSourceId,
        Map<String, Object> filterValues,
        DatasetQueryOptions options
    ) throws SQLException {
        String datasetScopeId = DatasetQueryService.asString(dataset.get("refId"));
        return datasetQueryService.query(
            dataset,
            fallbackDataSourceId,
            asMapList(resolved.get("filters")),
            filterValues,
            datasetScopeId,
            options
        );
    }

    /**
     * 加载筛选器选项：动态维度成员或静态值。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> loadFilterOptions(String dashboardId, String filterId, String keyword, Integer limit) {
        AnalysisDashboard dashboard = dashboardRepository
            .findById(dashboardId)
            .orElseThrow(() -> new IllegalArgumentException("看板不存在：" + dashboardId));
        Map<String, Object> spec = datasetResolver.resolveSpec(specValidator.parse(dashboard.getSpec()));
        return loadFilterOptions(spec, filterId, keyword, limit);
    }

    /**
     * 基于内存中的看板 spec 加载筛选器选项。
     */
    public Map<String, Object> loadFilterOptions(Map<String, Object> spec, String filterId, String keyword, Integer limit) {
        Map<String, Object> filter = findFilter(spec, filterId);
        Map<String, Object> options = DatasetQueryService.asMap(filter.get("options"));
        int size = limit == null ? 50 : Math.max(1, Math.min(limit, 100));
        for (Map<String, Object> target : FilterTargetResolver.targets(filter)) {
            Map<String, Object> pushdown = FilterTargetResolver.pushdown(target);
            if (!"metricDimension".equals(DatasetQueryService.asString(pushdown.get("kind")))) {
                continue;
            }
            String modelCode = DatasetQueryService.asString(pushdown.get("dimensionModelCode"));
            String fieldName = DatasetQueryService.asString(pushdown.get("dimensionFieldName"));
            if (modelCode == null || fieldName == null) {
                throw new IllegalArgumentException("筛选器 " + filterId + " 未配置维度字段");
            }
            DataModel model = dataModelRepository
                .findFirstByCode(modelCode)
                .orElseThrow(() -> new IllegalArgumentException("维度模型不存在：" + modelCode));
            return dimensionValueService.pageValues(model.getId(), fieldName, keyword, 1, size);
        }
        for (Map<String, Object> target : FilterTargetResolver.targets(filter)) {
            String field = FilterTargetResolver.field(target);
            String datasetId = DatasetQueryService.asString(target.get("datasetId"));
            if (field == null || datasetId == null || datasetId.isBlank()) {
                continue;
            }
            Map<String, Object> dataset = findDataset(spec, datasetId);
            String refId = DatasetQueryService.asString(dataset.get("refId"));
            if (refId == null || refId.isBlank()) {
                continue;
            }
            try {
                return datasetQueryService.loadFieldValues(refId, field, keyword, 1, size);
            } catch (SQLException | RuntimeException e) {
                LOG.warn("加载筛选器字段选项失败 {}.{}: {}", datasetId, field, e.getMessage());
            }
        }
        List<String> staticValues = DatasetQueryService.asStringList(options.get("values"));
        List<String> filtered = new ArrayList<>();
        for (String value : staticValues) {
            if (keyword == null || keyword.isBlank() || value.toLowerCase().contains(keyword.toLowerCase())) {
                filtered.add(value);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("values", filtered);
        result.put("total", filtered.size());
        return result;
    }

    // ---------------------------------------------------------------- helpers

    private Map<String, Object> findDataset(Map<String, Object> spec, String datasetId) {
        for (Map<String, Object> dataset : asMapList(spec.get("datasets"))) {
            if (datasetId.equals(DatasetQueryService.asString(dataset.get("id")))) {
                return dataset;
            }
        }
        throw new IllegalArgumentException("数据集不存在：" + datasetId);
    }

    private Map<String, Object> findFilter(Map<String, Object> spec, String filterId) {
        for (Map<String, Object> filter : asMapList(spec.get("filters"))) {
            if (filterId.equals(DatasetQueryService.asString(filter.get("id")))) {
                return filter;
            }
        }
        throw new IllegalArgumentException("筛选器不存在：" + filterId);
    }

    public static Map<String, Object> asMap(Object raw) {
        return DatasetQueryService.asMap(raw);
    }

    public static List<Map<String, Object>> asMapList(Object raw) {
        return DatasetQueryService.asMapList(raw);
    }

    public static Long asLong(Object raw) {
        return DatasetQueryService.asLong(raw);
    }

    public static String neutralizeEmptyParams(String sql, Map<String, Object> namedParams) {
        return DatasetQueryService.neutralizeEmptyParams(sql, namedParams);
    }

    public static String renderSql(String sql, Map<String, Object> namedParams) {
        return DatasetQueryService.renderSql(sql, namedParams);
    }
}
