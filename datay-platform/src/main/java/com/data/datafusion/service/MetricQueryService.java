package com.data.datafusion.service;

import com.data.datafusion.domain.DataModel;
import com.data.datafusion.domain.DimensionRole;
import com.data.datafusion.domain.Metric;
import com.data.datafusion.domain.ModelField;
import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.repository.DimensionRoleRepository;
import com.data.datafusion.repository.MetricRepository;
import com.data.datafusion.repository.ModelFieldRepository;
import com.data.datafusion.service.dashboard.DatasetQueryOptions;
import com.data.datafusion.service.dataset.DatasetAggregationSqlBuilder;
import com.data.datafusion.service.dataset.DatasetScopeCondition;
import com.data.datafusion.service.dataset.DatasetScopeSqlBuilder;
import com.data.datafusion.service.dataset.DatasetSortLimitSqlBuilder;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MetricQueryDTO;
import com.data.datafusion.service.dto.MetricQueryFieldDTO;
import com.data.datafusion.service.dto.MetricQueryTimeRangeDTO;
import com.data.datafusion.service.metric.MetricAggregateFilterRewriter;
import com.data.datafusion.service.metric.MetricFilterCondition;
import com.data.datafusion.service.metric.MetricFilterConfig;
import com.data.datafusion.service.metric.MetricFilterOperator;
import com.data.datafusion.service.metric.ScopedDimension;
import com.data.metadata.util.DBUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 公共指标查询服务：支持多指标，按各指标事实表共同存在的维度分组，
 * 业务限定支持维度、事实字段与时间条件，并支持时间统计范围。
 */
@Service
public class MetricQueryService {

    private static final Logger LOG = LoggerFactory.getLogger(MetricQueryService.class);

    private static final Pattern FORMULA_REF_PATTERN = Pattern.compile("\\$\\{([A-Za-z0-9_\\-]+)}");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("^-?\\d+(\\.\\d+)?$");

    /** 纯自然日：yyyy-MM-dd。 */
    private static final Pattern PURE_DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    /** 日期时间：yyyy-MM-dd HH:mm:ss，兼容 T 分隔与可选小数秒。 */
    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile(
        "^\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}(?::\\d{2}(?:\\.\\d{1,9})?)?$"
    );

    /** 数值型日期键：yyyyMMdd。 */
    private static final Pattern NUMERIC_DATE_PATTERN = Pattern.compile("^\\d{8}$");

    /** 事实表别名，避免与维度表字段重名。 */
    private static final String FACT_ALIAS = "f";

    /** 层级维度类型。 */
    private static final String DIMENSION_KIND_HIERARCHY = "HIERARCHY";

    /** 时间维度类型，与层级维度一样支持按层级（时间粒度）分组。 */
    private static final String DIMENSION_KIND_TIME = "TIME";

    /** 退化维度类型：不存在物理维表，直接使用事实表字段。 */
    private static final String DIMENSION_KIND_DEGENERATE = "DEGENERATE";

    /** 时间维度层级字段的中文标签，用于元数据展示。 */
    private static final Map<String, String> TIME_LEVEL_LABELS = Map.of(
        "YEAR",
        "年",
        "QUARTER",
        "季",
        "MONTH",
        "月",
        "WEEK",
        "周",
        "DAY",
        "日"
    );

    /** 字段角色。 */
    private static final String ROLE_LEVEL_ID = "LEVEL_ID";
    private static final String ROLE_LEVEL_NAME = "LEVEL_NAME";

    /** 可用于时间分组的周期字段（按年/季/月/周/日等）。 */
    private static final Pattern PERIOD_FIELD_PATTERN = Pattern.compile(
        "(?i)^(year|quarter|month|week_of_year|week|day_of_week|day|full_date|date)(_id|_name)?$"
    );

    /** 事实表缺少受控维度时的策略：SKIP 跳过并告警，DENY 直接拒绝查询。 */
    @Value("${datay.security.data-scope.missing-dimension-policy:SKIP}")
    private String missingDimensionPolicy;

    /** 跨源联邦查询在 DuckDB 中默认返回的最大行数，避免交互查询无限制拉取。 */
    @Value("${datay.query.max-rows:10000}")
    private int federatedMaxRows = 10000;

    private final MetricRepository metricRepository;
    private final DataModelRepository dataModelRepository;
    private final ModelFieldRepository modelFieldRepository;
    private final DimensionRoleRepository dimensionRoleRepository;
    private final DataSourceService dataSourceService;
    private final DataSourceQueryService dataSourceQueryService;
    private final ObjectMapper objectMapper;
    private final RoleDataScopeService roleDataScopeService;

    public MetricQueryService(
        MetricRepository metricRepository,
        DataModelRepository dataModelRepository,
        ModelFieldRepository modelFieldRepository,
        DimensionRoleRepository dimensionRoleRepository,
        DataSourceService dataSourceService,
        DataSourceQueryService dataSourceQueryService,
        ObjectMapper objectMapper,
        RoleDataScopeService roleDataScopeService
    ) {
        this.metricRepository = metricRepository;
        this.dataModelRepository = dataModelRepository;
        this.modelFieldRepository = modelFieldRepository;
        this.dimensionRoleRepository = dimensionRoleRepository;
        this.dataSourceService = dataSourceService;
        this.dataSourceQueryService = dataSourceQueryService;
        this.objectMapper = objectMapper;
        this.roleDataScopeService = roleDataScopeService;
    }

    /**
     * 执行公共指标查询，返回 columns / rows / affectedRows / sql。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> query(MetricQueryDTO dto) throws SQLException {
        return query(dto, List.of());
    }

    /**
     * 执行公共指标查询，并在结果集外层叠加数据集行级数据权限条件。
     * <p>
     * 指标数据集本身已包含基于维度成员的数据权限，这里再按数据集输出字段做行级过滤，
     * 从而让指标数据集与 SQL 数据集共用同一套数据集权限语义。
     *
     * @param dto               指标查询请求
     * @param datasetConditions 当前用户在该数据集上生效的行级过滤条件，可为空
     */
    @Transactional(readOnly = true)
    public Map<String, Object> query(MetricQueryDTO dto, List<DatasetScopeCondition> datasetConditions) throws SQLException {
        QueryContext context = prepare(dto);
        if (context.federated) {
            return queryDataset(dto, datasetConditions, DatasetQueryOptions.NONE);
        }
        QueryPlan plan = plan(dto);
        String effectiveSql = DatasetScopeSqlBuilder.wrap(plan.sql(), datasetConditions, null);
        Map<String, Object> result = new LinkedHashMap<>(dataSourceQueryService.executeQuery(plan.dataSource(), effectiveSql));
        result.put("columnLabels", plan.columnLabels());
        result.put("sql", effectiveSql);
        putEffectiveTimeRange(result, context);
        return result;
    }

    /**
     * 执行指标数据集查询。
     *
     * <p>单数据源/单事实表沿用原有 SQL 生成逻辑；跨数据源或跨事实表衍生指标进入联邦路径：
     * 每个事实表单独生成聚合 SQL，执行后写入临时 DuckDB，再按维度键合并并计算衍生公式。
     * 数据集预览、看板查询和指标接口共用该入口。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> queryDataset(
        MetricQueryDTO dto,
        List<DatasetScopeCondition> datasetConditions,
        DatasetQueryOptions options
    ) throws SQLException {
        DatasetQueryOptions effectiveOptions = options == null ? DatasetQueryOptions.NONE : options;
        if (effectiveOptions.groupFields() != null && !effectiveOptions.groupFields().isEmpty()) {
            // 历史数据集可能对同一维度声明多个层级；按组件实际分组的字段选择对应层级。
            dto.setDimensions(preferDimensionsForFields(dto.getDimensions(), effectiveOptions.groupFields()));
        }
        QueryContext context = prepare(dto);
        if (context.federated) {
            FederatedPlan federatedPlan = buildFederatedPlan(context);
            return executeFederated(federatedPlan, context, datasetConditions, effectiveOptions);
        }
        String dataSourceId = validateDataSource(context);
        DataSourceDTO dataSource = dataSourceService
            .findOne(dataSourceId)
            .orElseThrow(() -> new IllegalArgumentException("数据源不存在：" + dataSourceId));
        String sql = buildSql(context);
        String scopedSql = DatasetScopeSqlBuilder.wrap(sql, datasetConditions, null);
        Map<String, String> columnLabels = buildColumnLabels(context);
        String finalSql = DatasetAggregationSqlBuilder.apply(
            dataSource,
            scopedSql,
            effectiveOptions.groupFields(),
            effectiveOptions.aggregations(),
            effectiveOptions.sortField(),
            effectiveOptions.sortOrder(),
            effectiveOptions.limit(),
            effectiveOptions.offset(),
            columnLabels.keySet()
        );
        Map<String, Object> result = new LinkedHashMap<>(dataSourceQueryService.executeQuery(dataSource, finalSql));
        result.put("columnLabels", columnLabels);
        result.put("sql", finalSql);
        putEffectiveTimeRange(result, context);
        return result;
    }

    /**
     * 解析指标查询计划：SQL、目标数据源与列标签。
     * <p>
     * 供数据集取值等需要基于指标查询结果二次查询的场景复用，避免重复构建 SQL。
     * 跨源联邦查询没有单条可执行 SQL，请使用 {@link #queryDataset(MetricQueryDTO, List, DatasetQueryOptions)}。
     */
    @Transactional(readOnly = true)
    public QueryPlan plan(MetricQueryDTO dto) {
        QueryContext context = prepare(dto);
        if (context.federated) {
            throw new IllegalArgumentException("跨源指标查询包含多个来源 SQL，请使用查询接口执行");
        }
        String dataSourceId = validateDataSource(context);
        DataSourceDTO dataSource = dataSourceService
            .findOne(dataSourceId)
            .orElseThrow(() -> new IllegalArgumentException("数据源不存在：" + dataSourceId));
        return new QueryPlan(buildSql(context), dataSource, buildColumnLabels(context));
    }

    /**
     * 指标查询执行计划。
     *
     * @param sql           指标查询 SQL
     * @param dataSource    目标数据源
     * @param columnLabels  输出列标签
     */
    public record QueryPlan(String sql, DataSourceDTO dataSource, Map<String, String> columnLabels) {}

    /**
     * 返回跨源联邦查询计划；非联邦查询返回 {@code null}。
     * <p>用于结果持久化时按来源生成 ETL 节点，不执行查询。
     */
    @Transactional(readOnly = true)
    public FederatedPlan federatedPlan(MetricQueryDTO dto) {
        QueryContext context = prepare(dto);
        if (!context.federated) {
            return null;
        }
        return buildFederatedPlan(context);
    }

    /** 跨源联邦查询计划：每个来源一条 SQL，最终在 DuckDB 中合并。 */
    public record FederatedPlan(
        List<FederatedSource> sources,
        String mergeSql,
        List<String> outputColumns,
        Map<String, String> columnLabels
    ) {}

    /** 单个来源的查询计划。列名统一使用 key_/dim_/mN 内部别名。 */
    public record FederatedSource(
        String table,
        DataSourceDTO dataSource,
        String sql,
        List<FederatedColumn> columns
    ) {}

    /** 联邦来源列定义；metric=true 时按 DOUBLE 建列。 */
    public record FederatedColumn(String name, boolean metric) {}

    /**
     * 同一维度模型 + 角色出现多个声明时，优先选择包含组件分组字段的那一条。
     * 这样历史数据集里的层级重复声明不会因为去重顺序导致分组字段不存在。
     */
    List<MetricQueryFieldDTO> preferDimensionsForFields(
        List<MetricQueryFieldDTO> dimensions,
        List<String> groupFields
    ) {
        if (dimensions == null || dimensions.isEmpty()) {
            return dimensions;
        }
        Set<String> requested = new HashSet<>();
        for (String field : groupFields) {
            if (field != null && !field.isBlank()) {
                requested.add(field.trim());
            }
        }
        Map<String, MetricQueryFieldDTO> selected = new LinkedHashMap<>();
        for (MetricQueryFieldDTO dimension : dimensions) {
            String modelCode = dimension.getDimensionModelCode();
            if (modelCode == null || modelCode.isBlank()) {
                continue;
            }
            String role = normalizeDimensionRole(dimension.getDimensionRole());
            String key = dimensionJoinKey(modelCode.trim(), role);
            MetricQueryFieldDTO existing = selected.get(key);
            if (existing == null) {
                selected.put(key, dimension);
            } else if (!matchesGroupField(existing, requested) && matchesGroupField(dimension, requested)) {
                selected.put(key, dimension);
            }
        }
        return new ArrayList<>(selected.values());
    }

    private boolean matchesGroupField(MetricQueryFieldDTO dimension, Set<String> requested) {
        if (requested.isEmpty()) {
            return false;
        }
        if (dimension.getDimensionFieldNames() != null) {
            for (String field : dimension.getDimensionFieldNames()) {
                if (field != null && requested.contains(field.trim())) {
                    return true;
                }
            }
        }
        String single = dimension.getDimensionFieldName();
        return single != null && requested.contains(single.trim());
    }

    /**
     * 构建列标签：维度展示字段使用字段描述（为空回退字段名），指标使用指标名称（为空回退编码）。
     */
    private Map<String, String> buildColumnLabels(QueryContext context) {
        Map<String, String> labels = new LinkedHashMap<>();
        for (DimSelection dimension : context.dimensions) {
            if (dimension.displayFields == null) {
                continue;
            }
            Map<String, String> descriptions = new LinkedHashMap<>();
            if (isDegenerateDimension(context, dimension.dimensionModelId)) {
                for (List<ModelField> factFields : context.factFields.values()) {
                    for (ModelField field : factFields) {
                        if (dimension.dimensionModelId.equals(field.getDimensionModelId())) {
                            descriptions.putIfAbsent(field.getFieldName(), field.getDescription());
                        }
                    }
                }
            } else {
                for (ModelField field : modelFieldRepository.findByModelIdOrderBySortOrderAsc(dimension.dimensionModelId)) {
                    descriptions.put(field.getFieldName(), field.getDescription());
                }
            }
            for (String fieldName : dimension.displayFields) {
                String description = descriptions.get(fieldName);
                String label = description != null && !description.isBlank() ? description : fieldName;
                if (dimension.dimensionRole != null && !dimension.dimensionRole.isBlank()) {
                    label = label + "（" + dimension.dimensionRole + "）";
                }
                labels.put(dimensionOutputFieldName(fieldName, dimension.dimensionRole), label);
            }
        }
        for (Metric metric : context.metrics) {
            String name = metric.getName();
            labels.put(metric.getCode(), name != null && !name.isBlank() ? name : metric.getCode());
        }
        return labels;
    }

    /**
     * 仅生成查询 SQL，不执行。
     */
    @Transactional(readOnly = true)
    public String buildSqlFor(MetricQueryDTO dto) {
        QueryContext context = prepare(dto);
        if (context.federated) {
            throw new IllegalArgumentException("跨源指标查询包含多个来源 SQL，请使用查询接口执行");
        }
        return buildSql(context);
    }

    /**
     * 判断字段是否为指定层级维度的层级字段（层级名称或层级 ID）。
     * 供看板筛选等场景把直接字段过滤解析为维度过滤条件。
     */
    public boolean isDimensionLevelField(String dimensionModelCode, Integer levelIndex, String fieldName) {
        if (
            dimensionModelCode == null ||
            dimensionModelCode.isBlank() ||
            levelIndex == null ||
            fieldName == null ||
            fieldName.isBlank()
        ) {
            return false;
        }
        DataModel dimensionModel = dataModelRepository.findFirstByCode(dimensionModelCode).orElse(null);
        if (dimensionModel == null || !isHierarchyLike(dimensionModel.getDimensionKind())) {
            return false;
        }
        for (ModelField field : modelFieldRepository.findByModelIdOrderBySortOrderAsc(dimensionModel.getId())) {
            if (
                fieldName.equals(field.getFieldName()) &&
                field.getLevelIndex() != null &&
                field.getLevelIndex().equals(levelIndex)
            ) {
                return true;
            }
        }
        // 字段元数据缺失时沿用层级字段命名规则兜底。
        return (
            fieldName.equals(levelFieldName(dimensionModel.getId(), levelIndex, ROLE_LEVEL_NAME)) ||
            fieldName.equals(levelFieldName(dimensionModel.getId(), levelIndex, ROLE_LEVEL_ID))
        );
    }

    /**
     * 返回查询元数据：指标信息、事实表、共同维度、时间字段。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> queryMeta(MetricQueryDTO dto) {
        QueryContext context = prepare(dto);

        List<Map<String, Object>> metrics = new ArrayList<>();
        for (Metric metric : context.metrics) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", metric.getName());
            item.put("code", metric.getCode());
            item.put("metricType", metric.getMetricType());
            metrics.add(item);
        }

        List<Map<String, Object>> dimensions = new ArrayList<>();
        for (String dimensionModelId : context.commonDimensionModelIds) {
            Map<String, Object> item = new LinkedHashMap<>();
            DataModel dimensionModel = dataModelRepository.findById(dimensionModelId).orElse(null);
            boolean degenerate = dimensionModel != null && DIMENSION_KIND_DEGENERATE.equalsIgnoreCase(dimensionModel.getDimensionKind());
            item.put("dimensionModelCode", dimensionModel == null ? null : dimensionModel.getCode());
            item.put("dimensionModelName", dimensionModel == null ? null : dimensionModel.getName());
            item.put("isDegenerateDimension", degenerate);
            item.put("factFieldName", context.single ? context.factDimensionMaps.get(context.factModels.get(0).getId()).get(dimensionModelId) : null);
            List<Map<String, Object>> roles = new ArrayList<>();
            for (DimensionRole role : dimensionRoleRepository.findByDimensionModelIdOrderBySortOrderAscCodeAsc(dimensionModelId)) {
                Map<String, Object> roleItem = new LinkedHashMap<>();
                roleItem.put("code", role.getCode());
                roleItem.put("name", role.getName());
                roleItem.put("description", role.getDescription());
                roleItem.put("sortOrder", role.getSortOrder());
                if (context.single) {
                    roleItem.put(
                        "factFieldName",
                        context.factDimensionMaps
                            .get(context.factModels.get(0).getId())
                            .get(dimensionJoinKey(dimensionModelId, role.getCode()))
                    );
                }
                roles.add(roleItem);
            }
            item.put("roles", roles);
            boolean hierarchy = dimensionModel != null && isHierarchyLike(dimensionModel.getDimensionKind());
            item.put("isHierarchy", hierarchy);
            item.put("dimensionKind", dimensionModel == null ? null : dimensionModel.getDimensionKind());
            boolean timeKind = dimensionModel != null && DIMENSION_KIND_TIME.equalsIgnoreCase(dimensionModel.getDimensionKind());
            item.put("levelCount", hierarchy ? resolveLevelCount(dimensionModel) : null);
            item.put("isTimeDimension", isTimeDimension(context, dimensionModelId) || timeKind);
            if (degenerate) {
                String defaultField = context.single
                    ? context.factDimensionMaps.get(context.factModels.get(0).getId()).get(dimensionModelId)
                    : null;
                if (defaultField != null) {
                    item.put("displayFieldName", defaultField);
                    item.put("recommendedDisplayField", defaultField);
                }
            } else if (dimensionModel != null) {
                if (dimensionModel.getDisplayFieldName() != null && !dimensionModel.getDisplayFieldName().isBlank()) {
                    item.put("displayFieldName", dimensionModel.getDisplayFieldName());
                }
                item.put("recommendedDisplayField", resolveDisplayField(dimensionModel));
            }
            if (hierarchy) {
                int levelCount = resolveLevelCount(dimensionModel);
                List<Map<String, Object>> levels = new ArrayList<>();
                for (int level = 1; level <= levelCount; level++) {
                    Map<String, Object> levelItem = new LinkedHashMap<>();
                    levelItem.put("levelIndex", level);
                    levelItem.put("idField", levelFieldName(dimensionModelId, level, ROLE_LEVEL_ID));
                    levelItem.put("nameField", levelFieldName(dimensionModelId, level, ROLE_LEVEL_NAME));
                    if (timeKind) {
                        String granularity = timeGranularityCode(dimensionModel, level);
                        levelItem.put("granularity", granularity);
                        levelItem.put("label", TIME_LEVEL_LABELS.getOrDefault(granularity, granularity));
                    }
                    levels.add(levelItem);
                }
                item.put("levels", levels);
            }
            List<Map<String, Object>> dimensionFields = new ArrayList<>();
            List<String> periodFields = new ArrayList<>();
            List<ModelField> metadataFields;
            if (degenerate) {
                LinkedHashMap<String, ModelField> uniqueFactFields = new LinkedHashMap<>();
                for (List<ModelField> factFields : context.factFields.values()) {
                    for (ModelField field : factFields) {
                        if (
                            field.getFieldName() != null &&
                            dimensionModelId.equals(field.getDimensionModelId())
                        ) {
                            uniqueFactFields.putIfAbsent(field.getFieldName(), field);
                        }
                    }
                }
                metadataFields = new ArrayList<>(uniqueFactFields.values());
            } else {
                metadataFields = modelFieldRepository.findByModelIdOrderBySortOrderAsc(dimensionModelId);
            }
            for (ModelField field : metadataFields) {
                Map<String, Object> fieldItem = new LinkedHashMap<>();
                fieldItem.put("fieldName", field.getFieldName());
                fieldItem.put("fieldType", field.getFieldType());
                if (field.getDescription() != null && !field.getDescription().isBlank()) {
                    fieldItem.put("description", field.getDescription());
                }
                dimensionFields.add(fieldItem);
                if (field.getFieldName() != null && PERIOD_FIELD_PATTERN.matcher(field.getFieldName()).matches()) {
                    periodFields.add(field.getFieldName());
                }
            }
            item.put("fields", dimensionFields);
            if (!periodFields.isEmpty()) {
                item.put("periodFields", periodFields);
            }
            dimensions.add(item);
        }

        List<Map<String, Object>> timeFields = new ArrayList<>();
        Set<String> seenTimeFields = new LinkedHashSet<>();
        for (DataModel factModel : context.factModels) {
            String timeField = factModel.getTimeFieldName();
            String factTable = physicalTableName(factModel);
            // 时间字段按“物理事实表 + 字段名”区分，避免不同事实表同名时间字段被误去重。
            String timeFieldKey = factTable + "#" + timeField;
            if (timeField != null && !timeField.isBlank() && seenTimeFields.add(timeFieldKey)) {
                String fieldType = context.factFields
                    .getOrDefault(factModel.getId(), List.of())
                    .stream()
                    .filter(f -> timeField.equals(f.getFieldName()))
                    .findFirst()
                    .map(ModelField::getFieldType)
                    .orElse(null);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("fieldName", timeField);
                item.put("fieldType", fieldType);
                item.put("factTable", factTable);
                timeFields.add(item);
            }
        }

        List<String> factTableNames = new ArrayList<>();
        context.factModels.forEach(fact -> factTableNames.add(physicalTableName(fact)));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("metrics", metrics);
        result.put("factTables", factTableNames);
        result.put("dimensions", dimensions);
        result.put("timeFields", timeFields);
        return result;
    }

    /**
     * 查询上下文：解析指标、事实表、维度连接信息、公共维度与时间字段。
     */
    private QueryContext prepare(MetricQueryDTO dto) {
        QueryContext context = new QueryContext();
        context.metrics = resolveMetrics(dto);
        context.byCode = loadByCode();

        LinkedHashMap<String, DataModel> factMap = new LinkedHashMap<>();
        for (Metric metric : context.metrics) {
            Set<String> factModelIds = new LinkedHashSet<>();
            collectFactModelIds(metric, context.byCode, factModelIds, new HashSet<>());
            if (factModelIds.isEmpty()) {
                throw new IllegalArgumentException("无法确定指标的事实表：" + metric.getName());
            }
            if (factModelIds.size() == 1) {
                context.metricFactModel.put(metric.getId(), factModelIds.iterator().next());
            }
            for (String factModelId : factModelIds) {
                DataModel factModel = dataModelRepository
                    .findById(factModelId)
                    .orElseThrow(() -> new IllegalArgumentException("事实表不存在：" + factModelId));
                factMap.put(factModelId, factModel);
            }
        }
        context.factModels = new ArrayList<>(factMap.values());
        context.single = context.factModels.size() == 1;

        // 只有真正跨数据源时才走 DuckDB 联邦路径；同一数据源的多事实表仍复用既有 SQL 生成逻辑。
        Set<String> dataSourceIds = new LinkedHashSet<>();
        for (DataModel factModel : context.factModels) {
            if (factModel.getDataSourceId() != null) {
                dataSourceIds.add(factModel.getDataSourceId());
            }
        }
        context.federated = dataSourceIds.size() > 1;
        // MySQL/MariaDB 等不支持 FULL OUTER JOIN：同数据源多事实表也走 DuckDB 联邦合并，保证查询可用。
        if (!context.federated && context.factModels.size() > 1) {
            String dataSourceId = context.factModels.get(0).getDataSourceId();
            if (dataSourceId != null) {
                DataSourceDTO dataSource = dataSourceService.findOne(dataSourceId).orElse(null);
                if (dataSource != null && !supportsFullOuterJoin(dataSource.getType())) {
                    context.federated = true;
                }
            }
        }

        for (DataModel factModel : context.factModels) {
            context.factFields.put(factModel.getId(), modelFieldRepository.findByModelIdOrderBySortOrderAsc(factModel.getId()));
            context.factDimensionMaps.put(factModel.getId(), dimensionJoinMap(factModel.getId()));
        }

        // 预解析原子指标所属事实表：多事实表查询和联邦查询都需要。
        prepareAtomicMetrics(context);
        if (context.federated) {
            assignFederatedAliases(context);
        }

        context.commonDimensionModelIds = commonDimensions(context.factModels);
        for (String dimensionModelId : context.commonDimensionModelIds) {
            dataModelRepository.findById(dimensionModelId).ifPresent(model -> context.dimensionModels.put(dimensionModelId, model));
        }

        context.dimensions = new ArrayList<>();
        Set<String> dimensionSelectionKeys = new HashSet<>();
        for (MetricQueryFieldDTO dimension : dto.getDimensions() == null ? List.<MetricQueryFieldDTO>of() : dto.getDimensions()) {
            String dimensionModelCode = dimension.getDimensionModelCode();
            if (dimensionModelCode == null || dimensionModelCode.isBlank()) {
                continue;
            }
            DataModel dimensionModel = dataModelRepository
                .findFirstByCode(dimensionModelCode)
                .orElseThrow(() -> new IllegalArgumentException("维度模型不存在：" + dimensionModelCode));
            String dimensionModelId = dimensionModel.getId();
            if (!context.commonDimensionModelIds.contains(dimensionModelId)) {
                throw new IllegalArgumentException("维度不在所选指标事实表的共同维度中：" + dimensionModelCode);
            }
            String dimensionRole = normalizeDimensionRole(dimension.getDimensionRole());
            validateDimensionRole(dimensionModelId, dimensionRole);
            String selectionKey = dimensionJoinKey(dimensionModelId, dimensionRole);
            if (!dimensionSelectionKeys.add(selectionKey)) {
                // 历史数据/AI 输出可能重复声明同一维度，忽略重复项而不是让整个查询失败。
                LOG.debug("忽略重复维度选择：{} / {}", dimensionModelCode, dimensionRole);
                continue;
            }
            boolean hierarchy = isHierarchyLike(dimensionModel.getDimensionKind());
            boolean degenerate = DIMENSION_KIND_DEGENERATE.equalsIgnoreCase(dimensionModel.getDimensionKind());
            List<String> requestedDisplayFields = requestedDisplayFields(dimension);

            DimSelection selection = new DimSelection();
            selection.dimensionModelId = dimensionModelId;
            selection.dimensionRole = dimensionRole;

            if (degenerate) {
                String fieldName = resolveDegenerateDimensionField(context, dimensionModelId, dimensionRole);
                if (!requestedDisplayFields.isEmpty() && !requestedDisplayFields.contains(fieldName)) {
                    throw new IllegalArgumentException(
                        "退化维度直接使用事实表字段 " + fieldName + "，不支持指定其他展示字段：" + requestedDisplayFields
                    );
                }
                selection.groupKeyFields = List.of(fieldName);
                selection.displayFields = List.of(fieldName);
                context.dimensions.add(selection);
                continue;
            }

            if (hierarchy && requestedDisplayFields.isEmpty()) {
                int levelCount = resolveLevelCount(dimensionModel);
                int level = dimension.getLevelIndex() == null ? levelCount : dimension.getLevelIndex();
                if (level < 1 || level > levelCount) {
                    throw new IllegalArgumentException("层级维度层级序号超出范围：" + level);
                }
                selection.groupKeyFields = List.of(levelFieldName(dimensionModelId, level, ROLE_LEVEL_ID));
                selection.displayFields = List.of(levelFieldName(dimensionModelId, level, ROLE_LEVEL_NAME));
            } else {
                List<String> displayFields = new ArrayList<>(requestedDisplayFields);
                List<String> primaryKeys = primaryKeyFields(dimensionModelId);
                if (displayFields.isEmpty()) {
                    // 未选择显示字段时，默认按维度主键汇总并显示维度主键
                    if (primaryKeys.isEmpty()) {
                        continue;
                    }
                    displayFields.addAll(primaryKeys);
                    selection.groupKeyFields = primaryKeys;
                } else if (context.single) {
                    // 单事实表且指定了显示字段时，按显示字段汇总（维度主键仅用于关联，不参与分组），
                    // 例如按日期维度的 year+month 汇总得到月度粒度，而非按 date_sk 的日粒度
                    selection.groupKeyFields = new ArrayList<>(displayFields);
                } else {
                    // 多事实表需要以维度主键作为跨事实表的关联键
                    selection.groupKeyFields = primaryKeys;
                }
                selection.displayFields = displayFields;
            }
            context.dimensions.add(selection);
        }

        context.conditions = new ArrayList<>();
        MetricFilterConfig config = parseFilterConfig(dto.getFilterConfig());
        if (config != null && !config.isEmpty()) {
            Set<String> factFieldNames = new HashSet<>();
            for (List<ModelField> fields : context.factFields.values()) {
                for (ModelField field : fields) {
                    if (field.getFieldName() != null) {
                        factFieldNames.add(field.getFieldName());
                    }
                }
            }
            for (MetricFilterCondition condition : config.getConditions()) {
                String type = condition.getType();
                if (type == null || type.isBlank()) {
                    throw new IllegalArgumentException("业务限定缺少类型");
                }
                // 事实字段条件直接作用在事实表上，不参与维度关联。
                if (MetricFilterCondition.TYPE_FACT_FIELD.equals(type)) {
                    requireFactConditionField(condition, factFieldNames);
                    context.conditions.add(condition);
                    continue;
                }
                if (
                    !MetricFilterCondition.TYPE_DIMENSION.equals(type) &&
                    !MetricFilterCondition.TYPE_TIME.equals(type)
                ) {
                    throw new IllegalArgumentException("不支持的业务限定类型：" + type);
                }
                String dimensionModelId = condition.getDimensionModelId();
                String dimensionModelCode = condition.getDimensionModelCode();
                if (dimensionModelCode != null && !dimensionModelCode.isBlank()) {
                    dimensionModelId = dataModelRepository
                        .findFirstByCode(dimensionModelCode)
                        .orElseThrow(() -> new IllegalArgumentException("业务限定维度模型不存在：" + dimensionModelCode))
                        .getId();
                    condition.setDimensionModelId(dimensionModelId);
                }
                boolean dimensionScoped =
                    dimensionModelId != null &&
                    condition.getDimensionFieldName() != null &&
                    !condition.getDimensionFieldName().isBlank();
                if (!dimensionScoped) {
                    // 时间条件的日期字段也可以直接来自事实表。
                    if (MetricFilterCondition.TYPE_TIME.equals(type)) {
                        requireFactConditionField(condition, factFieldNames);
                        context.conditions.add(condition);
                    }
                    continue;
                }
                if (!context.commonDimensionModelIds.contains(dimensionModelId)) {
                    throw new IllegalArgumentException("业务限定维度不在所选指标事实表的共同维度中：" + dimensionModelCode);
                }
                condition.setDimensionRole(normalizeDimensionRole(condition.getDimensionRole()));
                validateDimensionRole(dimensionModelId, condition.getDimensionRole());
                context.conditions.add(condition);
            }
        }

        // 基于 RBAC 的维度成员范围：作为强制过滤条件，用户业务限定无法绕过
        context.dataScopes = roleDataScopeService.resolveEffectiveScopes();

        context.timeRange = dto.getTimeRange();
        validateTimeRange(context);
        return context;
    }

    private String validateDataSource(QueryContext context) {
        String dataSourceId = null;
        for (DataModel factModel : context.factModels) {
            if (factModel.getDataSourceId() == null) {
                throw new IllegalArgumentException("事实表未绑定数据源，无法查询：" + factModel.getName());
            }
            if (dataSourceId == null) {
                dataSourceId = factModel.getDataSourceId();
            }
        }
        return dataSourceId;
    }

    /**
     * 判断数据源是否原生支持 FULL OUTER JOIN。不支持时多事实表查询改走 DuckDB 合并。
     */
    private static boolean supportsFullOuterJoin(String dataSourceType) {
        if (dataSourceType == null || dataSourceType.isBlank()) {
            return true;
        }
        String type = dataSourceType.trim().toUpperCase(Locale.ROOT);
        return !(
            "MYSQL".equals(type) ||
            "MARIADB".equals(type) ||
            "TIDB".equals(type) ||
            "CLICKHOUSE".equals(type) ||
            "HIVE".equals(type) ||
            "DORIS".equals(type)
        );
    }

    private void prepareAtomicMetrics(QueryContext context) {
        LinkedHashMap<String, Metric> atomics = new LinkedHashMap<>();
        for (Metric metric : context.metrics) {
            collectAtomicMetrics(metric, context.byCode, atomics);
        }
        context.atomicMetrics = new ArrayList<>(atomics.values());
        for (Metric metric : context.atomicMetrics) {
            String factModelId = metric.getFactModelId();
            if (factModelId == null) {
                throw new IllegalArgumentException("原子指标未绑定事实表：" + metric.getName());
            }
            context.atomicFactModel.put(metric.getCode(), factModelId);
            context.atomicByFact.computeIfAbsent(factModelId, key -> new ArrayList<>()).add(metric);
        }
    }

    private void assignFederatedAliases(QueryContext context) {
        int aliasIndex = 0;
        for (Metric metric : context.atomicMetrics) {
            context.atomicAlias.put(metric.getCode(), "m" + aliasIndex++);
        }
    }

    private void collectAtomicMetrics(Metric metric, Map<String, Metric> byCode, Map<String, Metric> out) {
        if (metric == null) {
            return;
        }
        if (Metric.TYPE_ATOMIC.equals(metric.getMetricType())) {
            out.putIfAbsent(metric.getCode(), metric);
            return;
        }
        Matcher matcher = FORMULA_REF_PATTERN.matcher(metric.getFormula() == null ? "" : metric.getFormula());
        while (matcher.find()) {
            collectAtomicMetrics(byCode.get(matcher.group(1)), byCode, out);
        }
    }

    private FederatedPlan buildFederatedPlan(QueryContext context) {
        List<FederatedSource> sources = new ArrayList<>();
        Map<String, Integer> tableIndexByAtomic = new HashMap<>();
        for (DataModel factModel : context.factModels) {
            List<Metric> atomicMetrics = context.atomicByFact.getOrDefault(factModel.getId(), List.of());
            if (atomicMetrics.isEmpty()) {
                continue;
            }
            if (factModel.getDataSourceId() == null) {
                throw new IllegalArgumentException("事实表未绑定数据源，无法查询：" + factModel.getName());
            }
            DataSourceDTO dataSource = dataSourceService
                .findOne(factModel.getDataSourceId())
                .orElseThrow(() -> new IllegalArgumentException("数据源不存在：" + factModel.getDataSourceId()));
            int sourceIndex = sources.size();
            String table = "src_" + sourceIndex;
            FederatedSource source = buildFederatedSource(context, factModel, atomicMetrics, table, dataSource);
            sources.add(source);
            for (Metric metric : atomicMetrics) {
                tableIndexByAtomic.put(metric.getCode(), sourceIndex);
            }
        }
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("所选指标没有可执行的原子指标");
        }
        String mergeSql = buildFederatedMergeSql(context, sources.size(), tableIndexByAtomic);
        List<String> outputColumns = new ArrayList<>();
        for (DimSelection dimension : context.dimensions) {
            if (dimension.displayFields != null) {
                for (String field : dimension.displayFields) {
                    outputColumns.add(dimensionOutputFieldName(field, dimension.dimensionRole));
                }
            }
        }
        for (Metric metric : context.metrics) {
            outputColumns.add(metric.getCode());
        }
        return new FederatedPlan(sources, mergeSql, outputColumns, buildColumnLabels(context));
    }

    private FederatedSource buildFederatedSource(
        QueryContext context,
        DataModel factModel,
        List<Metric> atomicMetrics,
        String table,
        DataSourceDTO dataSource
    ) {
        StringBuilder joins = new StringBuilder();
        Map<String, String> dimensionAlias = new HashMap<>();
        Map<String, String> dimensionJoin = context.factDimensionMaps.get(factModel.getId());
        List<String> selects = new ArrayList<>();
        List<String> groupBys = new ArrayList<>();
        List<FederatedColumn> columns = new ArrayList<>();
        boolean aggregateFilterSupported = supportsAggregateFilter(factModel);

        for (int i = 0; i < context.dimensions.size(); i++) {
            DimSelection dimension = context.dimensions.get(i);
            String alias = ensureDimensionJoin(
                context,
                resolveDimensionJoinField(dimensionJoin, dimension.dimensionModelId, dimension.dimensionRole),
                dimension.dimensionModelId,
                dimensionAlias,
                joins
            );
            List<String> groupKeys = dimension.groupKeyFields.isEmpty() ? new ArrayList<>() : new ArrayList<>(dimension.groupKeyFields);
            if (groupKeys.isEmpty()) {
                String joinField = resolveDimensionJoinField(dimensionJoin, dimension.dimensionModelId, dimension.dimensionRole);
                if (joinField != null) {
                    groupKeys.add(joinField);
                }
            }
            for (String groupKey : groupKeys) {
                addGroup(groupBys, alias + "." + groupKey);
            }
            if (!groupKeys.isEmpty()) {
                selects.add(alias + "." + groupKeys.get(0) + " AS key_" + i);
                columns.add(new FederatedColumn("key_" + i, false));
            }
            for (String field : dimension.displayFields) {
                String column = alias + "." + field;
                selects.add(column + " AS dim_" + i + "_" + field);
                columns.add(new FederatedColumn("dim_" + i + "_" + field, false));
                addGroup(groupBys, column);
            }
        }
        for (Metric metric : atomicMetrics) {
            String alias = context.atomicAlias.get(metric.getCode());
            selects.add(
                metricExpression(metric.getCode(), context.byCode, new HashSet<>(), filterPredicateProvider(context, factModel, dimensionJoin, dimensionAlias, joins), aggregateFilterSupported) +
                " AS " +
                alias
            );
            columns.add(new FederatedColumn(alias, true));
        }

        String where = buildWhere(context, factModel, dimensionJoin, dimensionAlias, joins);
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", selects));
        sql.append("\nFROM ").append(physicalTableName(factModel)).append(" ").append(FACT_ALIAS);
        sql.append(joins);
        if (!where.isEmpty()) {
            sql.append("\nWHERE ").append(where);
        }
        if (!groupBys.isEmpty()) {
            sql.append("\nGROUP BY ").append(String.join(", ", groupBys));
        }
        LOG.debug("Federated source SQL [{}]: {}", table, sql);
        return new FederatedSource(table, dataSource, sql.toString(), columns);
    }

    private String buildFederatedMergeSql(QueryContext context, int sourceCount, Map<String, Integer> tableIndexByAtomic) {
        List<String> finalSelects = new ArrayList<>();
        for (int i = 0; i < context.dimensions.size(); i++) {
            DimSelection dimension = context.dimensions.get(i);
            for (String field : dimension.displayFields) {
                List<String> parts = new ArrayList<>();
                for (int t = 0; t < sourceCount; t++) {
                    parts.add("t" + t + ".dim_" + i + "_" + field);
                }
                finalSelects.add(
                    (parts.size() == 1 ? parts.get(0) : "COALESCE(" + String.join(", ", parts) + ")") +
                    " AS " +
                    dimensionOutputFieldName(field, dimension.dimensionRole)
                );
            }
        }
        for (Metric metric : context.metrics) {
            finalSelects.add(
                duckdbMetricExpression(metric.getCode(), context.byCode, context.atomicAlias, tableIndexByAtomic, new HashSet<>()) +
                " AS " +
                quoteAlias(metric.getCode())
            );
        }

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", finalSelects));
        sql.append("\nFROM ").append("src_0 t0");
        for (int i = 1; i < sourceCount; i++) {
            sql.append("\nFULL OUTER JOIN src_").append(i).append(" t").append(i).append(" ON ");
            sql.append(federatedJoinCondition(i, context.dimensions.size()));
        }
        LOG.debug("Federated merge SQL: {}", sql);
        return sql.toString();
    }

    private String federatedJoinCondition(int factIndex, int dimCount) {
        if (dimCount == 0) {
            return "1=1";
        }
        List<String> parts = new ArrayList<>();
        for (int d = 0; d < dimCount; d++) {
            List<String> left = new ArrayList<>();
            for (int i = 0; i < factIndex; i++) {
                left.add("t" + i + ".key_" + d);
            }
            String leftExpr = left.size() == 1 ? left.get(0) : "COALESCE(" + String.join(", ", left) + ")";
            parts.add(leftExpr + " IS NOT DISTINCT FROM t" + factIndex + ".key_" + d);
        }
        return String.join(" AND ", parts);
    }

    private String duckdbMetricExpression(
        String code,
        Map<String, Metric> byCode,
        Map<String, String> atomicAlias,
        Map<String, Integer> tableIndexByAtomic,
        Set<String> visiting
    ) {
        Metric metric = byCode.get(code);
        if (metric == null) {
            throw new IllegalArgumentException("指标不存在：" + code);
        }
        if (!visiting.add(code)) {
            throw new IllegalArgumentException("指标公式存在循环引用：" + code);
        }
        String expression;
        if (Metric.TYPE_ATOMIC.equals(metric.getMetricType())) {
            Integer tableIndex = tableIndexByAtomic.get(code);
            if (tableIndex == null) {
                throw new IllegalArgumentException("原子指标没有可用的联邦来源：" + code);
            }
            expression = "t" + tableIndex + "." + atomicAlias.get(code);
        } else {
            String formula = metric.getFormula() == null ? "" : metric.getFormula();
            Matcher matcher = FORMULA_REF_PATTERN.matcher(formula);
            StringBuilder sb = new StringBuilder();
            while (matcher.find()) {
                String refExpr = duckdbMetricExpression(matcher.group(1), byCode, atomicAlias, tableIndexByAtomic, visiting);
                matcher.appendReplacement(sb, Matcher.quoteReplacement(refExpr));
            }
            matcher.appendTail(sb);
            expression = "(" + sb + ")";
        }
        visiting.remove(code);
        return expression;
    }

    private static String quoteAlias(String alias) {
        return "\"" + alias.replace("\"", "\"\"") + "\"";
    }

    private Map<String, Object> executeFederated(
        FederatedPlan plan,
        QueryContext context,
        List<DatasetScopeCondition> datasetConditions,
        DatasetQueryOptions options
    ) throws SQLException {
        try (Connection duckdb = DriverManager.getConnection("jdbc:duckdb:")) {
            for (FederatedSource source : plan.sources()) {
                createFederatedTable(duckdb, source);
                insertFederatedRows(duckdb, source);
            }
            String baseSql = DatasetScopeSqlBuilder.wrap(plan.mergeSql(), datasetConditions, null);
            DataSourceDTO duckdbDataSource = new DataSourceDTO();
            duckdbDataSource.setName("duckdb-federated");
            duckdbDataSource.setType("DUCKDB");
            String finalSql;
            if (options.hasAggregation()) {
                finalSql = DatasetAggregationSqlBuilder.apply(
                    duckdbDataSource,
                    baseSql,
                    options.groupFields(),
                    options.aggregations(),
                    options.sortField(),
                    options.sortOrder(),
                    options.limit(),
                    options.offset(),
                    plan.outputColumns()
                );
            } else {
                int limit = options.limit() == null ? Math.max(1, federatedMaxRows) : options.limit();
                finalSql = DatasetSortLimitSqlBuilder.apply(
                    duckdbDataSource,
                    baseSql,
                    options.sortField(),
                    options.sortOrder(),
                    limit,
                    options.offset(),
                    plan.outputColumns()
                );
            }
            List<String> columns = new ArrayList<>();
            List<Map<String, Object>> rows = new ArrayList<>();
            try (Statement statement = duckdb.createStatement(); ResultSet rs = statement.executeQuery(finalSql)) {
                ResultSetMetaData metadata = rs.getMetaData();
                for (int i = 1; i <= metadata.getColumnCount(); i++) {
                    columns.add(metadata.getColumnLabel(i));
                }
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= metadata.getColumnCount(); i++) {
                        row.put(columns.get(i - 1), rs.getObject(i));
                    }
                    rows.add(row);
                }
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("columns", columns);
            result.put("rows", rows);
            result.put("affectedRows", 0);
            result.put("columnLabels", plan.columnLabels());
            result.put("sql", finalSql);
            result.put("federated", true);
            putEffectiveTimeRange(result, context);
            return result;
        }
    }

    private void createFederatedTable(Connection duckdb, FederatedSource source) throws SQLException {
        StringBuilder ddl = new StringBuilder("CREATE TABLE ").append(source.table()).append(" (");
        for (int i = 0; i < source.columns().size(); i++) {
            FederatedColumn column = source.columns().get(i);
            if (i > 0) {
                ddl.append(", ");
            }
            ddl.append(column.name()).append(column.metric() ? " DOUBLE" : " VARCHAR");
        }
        ddl.append(")");
        try (Statement statement = duckdb.createStatement()) {
            statement.execute(ddl.toString());
        }
    }

    private void insertFederatedRows(Connection duckdb, FederatedSource source) throws SQLException {
        Map<String, Object> sourceResult = dataSourceQueryService.executeQuery(source.dataSource(), source.sql());
        Object rowsObject = sourceResult.get("rows");
        if (!(rowsObject instanceof List<?> rows) || rows.isEmpty()) {
            return;
        }
        StringBuilder sql = new StringBuilder("INSERT INTO ").append(source.table()).append(" VALUES (");
        for (int i = 0; i < source.columns().size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append("?");
        }
        sql.append(")");
        try (PreparedStatement statement = duckdb.prepareStatement(sql.toString())) {
            for (Object rowObject : rows) {
                if (!(rowObject instanceof Map<?, ?> row)) {
                    continue;
                }
                for (int i = 0; i < source.columns().size(); i++) {
                    FederatedColumn column = source.columns().get(i);
                    Object value = rowValue(row, column.name());
                    if (column.metric()) {
                        Double numeric = toDouble(value);
                        if (numeric == null) {
                            statement.setNull(i + 1, java.sql.Types.DOUBLE);
                        } else {
                            statement.setDouble(i + 1, numeric);
                        }
                    } else if (value == null) {
                        statement.setNull(i + 1, java.sql.Types.VARCHAR);
                    } else {
                        String text = column.name().startsWith("key_")
                            ? federatedKeyValue(value)
                            : String.valueOf(value);
                        statement.setString(i + 1, text);
                    }
                }
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    /**
     * 联邦合并键统一为规范化字符串，避免 Oracle 的 2024.0 与 MySQL 的 2024 被当作不同键。
     */
    private static String federatedKeyValue(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal.stripTrailingZeros().toPlainString();
        }
        if (value instanceof Number number) {
            try {
                return new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
            } catch (NumberFormatException e) {
                return String.valueOf(value);
            }
        }
        return String.valueOf(value);
    }

    private static Object rowValue(Map<?, ?> row, String key) {        if (row.containsKey(key)) {
            return row.get(key);
        }
        for (Map.Entry<?, ?> entry : row.entrySet()) {
            if (entry.getKey() != null && key.equalsIgnoreCase(String.valueOf(entry.getKey()))) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static Double toDouble(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String buildSql(QueryContext context) {
        if (context.single) {
            DataModel factModel = context.factModels.get(0);
            List<Metric> metrics = new ArrayList<>(context.metrics);
            return buildSingleFactSql(context, factModel, metrics);
        }
        return buildMultiFactSql(context);
    }

    private String buildSingleFactSql(QueryContext context, DataModel factModel, List<Metric> metrics) {
        StringBuilder joins = new StringBuilder();
        Map<String, String> dimensionAlias = new HashMap<>();
        Map<String, String> dimensionJoin = context.factDimensionMaps.get(factModel.getId());
        List<String> selects = new ArrayList<>();
        List<String> groupBys = new ArrayList<>();
        boolean aggregateFilterSupported = supportsAggregateFilter(factModel);

        for (DimSelection dimension : context.dimensions) {
            String alias = ensureDimensionJoin(
                context,
                resolveDimensionJoinField(dimensionJoin, dimension.dimensionModelId, dimension.dimensionRole),
                dimension.dimensionModelId,
                dimensionAlias,
                joins
            );
            for (String groupKey : dimension.groupKeyFields) {
                addGroup(groupBys, alias + "." + groupKey);
            }
            for (String field : dimension.displayFields) {
                String column = alias + "." + field;
                selects.add(column + " AS " + dimensionOutputFieldName(field, dimension.dimensionRole));
                addGroup(groupBys, column);
            }
        }
        for (Metric metric : metrics) {
            selects.add(
                metricExpression(metric.getCode(), context.byCode, new HashSet<>(), filterPredicateProvider(context, factModel, dimensionJoin, dimensionAlias, joins), aggregateFilterSupported) +
                " AS " +
                metric.getCode()
            );
        }

        String where = buildWhere(context, factModel, dimensionJoin, dimensionAlias, joins);

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", selects));
        sql.append("\nFROM ").append(physicalTableName(factModel)).append(" ").append(FACT_ALIAS);
        sql.append(joins);
        if (!where.isEmpty()) {
            sql.append("\nWHERE ").append(where);
        }
        if (!groupBys.isEmpty()) {
            sql.append("\nGROUP BY ").append(String.join(", ", groupBys));
        }
        LOG.debug("Metric query SQL: {}", sql);
        return sql.toString();
    }

    private String buildMultiFactSql(QueryContext context) {
        List<String> subqueries = new ArrayList<>();
        Map<String, Integer> factIndexByAtomic = new HashMap<>();
        for (int i = 0; i < context.factModels.size(); i++) {
            DataModel factModel = context.factModels.get(i);
            List<Metric> atomicMetrics = context.atomicByFact.getOrDefault(factModel.getId(), List.of());
            for (Metric metric : atomicMetrics) {
                factIndexByAtomic.put(metric.getCode(), i);
            }
            subqueries.add(buildFactSubquery(context, factModel, atomicMetrics));
        }

        List<String> finalSelects = new ArrayList<>();
        for (int i = 0; i < context.dimensions.size(); i++) {
            DimSelection dimension = context.dimensions.get(i);
            for (String field : dimension.displayFields) {
                finalSelects.add(
                    coalesceDimField(i, field, context.factModels.size()) +
                    " AS " +
                    dimensionOutputFieldName(field, dimension.dimensionRole)
                );
            }
        }
        for (Metric metric : context.metrics) {
            finalSelects.add(
                multiFactMetricExpression(metric.getCode(), context.byCode, factIndexByAtomic, new HashSet<>()) +
                " AS " +
                metric.getCode()
            );
        }

        if (finalSelects.isEmpty()) {
            throw new IllegalArgumentException("所选指标没有可执行的原子指标");
        }

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", finalSelects));
        sql.append("\nFROM (").append(subqueries.get(0)).append(") t0");
        for (int i = 1; i < subqueries.size(); i++) {
            sql.append("\nFULL OUTER JOIN (").append(subqueries.get(i)).append(") t").append(i).append(" ON ").append(joinCondition(i, context.dimensions.size()));
        }
        LOG.debug("Metric query SQL: {}", sql);
        return sql.toString();
    }

    /**
     * 多事实表最终查询中的指标表达式：原子指标引用对应事实子查询列，衍生指标递归展开。
     */
    private String multiFactMetricExpression(
        String code,
        Map<String, Metric> byCode,
        Map<String, Integer> factIndexByAtomic,
        Set<String> visiting
    ) {
        Metric metric = byCode.get(code);
        if (metric == null) {
            throw new IllegalArgumentException("指标不存在：" + code);
        }
        if (!visiting.add(code)) {
            throw new IllegalArgumentException("指标公式存在循环引用：" + code);
        }
        String expression;
        if (Metric.TYPE_ATOMIC.equals(metric.getMetricType())) {
            Integer factIndex = factIndexByAtomic.get(code);
            if (factIndex == null) {
                throw new IllegalArgumentException("原子指标没有可执行的事实子查询：" + code);
            }
            expression = "t" + factIndex + "." + code;
        } else {
            String formula = metric.getFormula() == null ? "" : metric.getFormula();
            Matcher matcher = FORMULA_REF_PATTERN.matcher(formula);
            StringBuilder sb = new StringBuilder();
            while (matcher.find()) {
                String refExpr = multiFactMetricExpression(matcher.group(1), byCode, factIndexByAtomic, visiting);
                matcher.appendReplacement(sb, Matcher.quoteReplacement(refExpr));
            }
            matcher.appendTail(sb);
            expression = "(" + sb + ")";
        }
        visiting.remove(code);
        return expression;
    }

    private String buildFactSubquery(QueryContext context, DataModel factModel, List<Metric> metrics) {
        StringBuilder joins = new StringBuilder();
        Map<String, String> dimensionAlias = new HashMap<>();
        Map<String, String> dimensionJoin = context.factDimensionMaps.get(factModel.getId());
        List<String> selects = new ArrayList<>();
        List<String> groupBys = new ArrayList<>();
        boolean aggregateFilterSupported = supportsAggregateFilter(factModel);

        for (int i = 0; i < context.dimensions.size(); i++) {
            DimSelection dimension = context.dimensions.get(i);
            String alias = ensureDimensionJoin(
                context,
                resolveDimensionJoinField(dimensionJoin, dimension.dimensionModelId, dimension.dimensionRole),
                dimension.dimensionModelId,
                dimensionAlias,
                joins
            );
            List<String> groupKeys = dimension.groupKeyFields.isEmpty() ? new ArrayList<>() : new ArrayList<>(dimension.groupKeyFields);
            if (groupKeys.isEmpty()) {
                String joinField = resolveDimensionJoinField(dimensionJoin, dimension.dimensionModelId, dimension.dimensionRole);
                if (joinField != null) {
                    groupKeys.add(joinField);
                }
            }
            for (String groupKey : groupKeys) {
                addGroup(groupBys, alias + "." + groupKey);
            }
            if (!groupKeys.isEmpty()) {
                selects.add(alias + "." + groupKeys.get(0) + " AS key_" + i);
            }
            for (String field : dimension.displayFields) {
                String column = alias + "." + field;
                selects.add(column + " AS dim_" + i + "_" + field);
                addGroup(groupBys, column);
            }
        }
        for (Metric metric : metrics) {
            selects.add(
                metricExpression(metric.getCode(), context.byCode, new HashSet<>(), filterPredicateProvider(context, factModel, dimensionJoin, dimensionAlias, joins), aggregateFilterSupported) +
                " AS " +
                metric.getCode()
            );
        }

        String where = buildWhere(context, factModel, dimensionJoin, dimensionAlias, joins);

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", selects));
        sql.append("\nFROM ").append(physicalTableName(factModel)).append(" ").append(FACT_ALIAS);
        sql.append(joins);
        if (!where.isEmpty()) {
            sql.append("\nWHERE ").append(where);
        }
        if (!groupBys.isEmpty()) {
            sql.append("\nGROUP BY ").append(String.join(", ", groupBys));
        }
        return sql.toString();
    }

    private String buildWhere(
        QueryContext context,
        DataModel factModel,
        Map<String, String> dimensionJoin,
        Map<String, String> dimensionAlias,
        StringBuilder joins
    ) {
        List<String> parts = new ArrayList<>();
        String scopePredicate = buildScopePredicate(context, factModel, dimensionJoin, dimensionAlias, joins);
        if (!scopePredicate.isEmpty()) {
            parts.add("(" + scopePredicate + ")");
        }
        String conditionPredicate = buildConditionPredicate(context, factModel, dimensionJoin, dimensionAlias, joins);
        if (!conditionPredicate.isEmpty()) {
            parts.add("(" + conditionPredicate + ")");
        }
        String timePredicate = buildTimePredicate(context, factModel);
        if (!timePredicate.isEmpty()) {
            parts.add("(" + timePredicate + ")");
        }
        return String.join(" AND ", parts);
    }

    /**
     * 构建当前用户角色的维度成员范围条件：同一维度内多条条件 OR，跨维度 AND。
     * <p>
     * 该条件为用户业务限定的强制前置条件，无法被查询入参绕过。
     */
    private String buildScopePredicate(
        QueryContext context,
        DataModel factModel,
        Map<String, String> dimensionJoin,
        Map<String, String> dimensionAlias,
        StringBuilder joins
    ) {
        if (context.dataScopes == null || context.dataScopes.isEmpty()) {
            return "";
        }
        List<String> groupPredicates = new ArrayList<>();
        for (ScopedDimension scope : context.dataScopes) {
            String dimensionModelId = scope.getDimensionModelId();
            List<String> factFieldNames = new ArrayList<>();
            for (DimSelection dimension : context.dimensions) {
                if (dimensionModelId.equals(dimension.dimensionModelId)) {
                    String field = resolveDimensionJoinField(dimensionJoin, dimension.dimensionModelId, dimension.dimensionRole);
                    if (field != null && !factFieldNames.contains(field)) {
                        factFieldNames.add(field);
                    }
                }
            }
            for (MetricFilterCondition condition : context.conditions) {
                if (dimensionModelId.equals(condition.getDimensionModelId())) {
                    String field = resolveDimensionJoinField(dimensionJoin, condition.getDimensionModelId(), condition.getDimensionRole());
                    if (field != null && !factFieldNames.contains(field)) {
                        factFieldNames.add(field);
                    }
                }
            }
            if (factFieldNames.isEmpty()) {
                String defaultField = dimensionJoin.get(dimensionModelId);
                if (defaultField != null) {
                    factFieldNames.add(defaultField);
                }
            }
            if (factFieldNames.isEmpty()) {
                if ("DENY".equalsIgnoreCase(missingDimensionPolicy)) {
                    throw new IllegalArgumentException(
                        "当前指标事实表缺少受控维度，无法应用数据权限：" + physicalTableName(factModel) + " 缺少维度 " + dimensionModelId
                    );
                }
                LOG.warn(
                    "数据权限维度未与事实表关联，已按 {} 策略跳过：fact={} dimensionModelId={}",
                    missingDimensionPolicy,
                    physicalTableName(factModel),
                    dimensionModelId
                );
                continue;
            }
            // 同一维度可能以多个角色出现；每个实际使用的角色关联都必须应用权限条件，避免通过角色绕过数据权限。
            for (String factFieldName : factFieldNames) {
                String alias = ensureDimensionJoin(context, factFieldName, dimensionModelId, dimensionAlias, joins);
                List<String> inner = new ArrayList<>();
                for (MetricFilterCondition condition : scope.getConditions()) {
                    // 层级维度按层级字段过滤时，自然包含该层级下的所有下级成员，无需额外展开
                    String fieldName = condition.getDimensionFieldName();
                    String column = alias + "." + fieldName;
                    String fieldType = dimensionFieldType(condition.getDimensionModelId(), fieldName);
                    String predicate = buildPredicate(condition, column, fieldType);
                    if (predicate != null) {
                        inner.add("(" + predicate + ")");
                    }
                }
                if (!inner.isEmpty()) {
                    groupPredicates.add("(" + String.join(" OR ", inner) + ")");
                }
            }
        }
        return String.join(" AND ", groupPredicates);
    }

    private String buildConditionPredicate(
        QueryContext context,
        DataModel factModel,
        Map<String, String> dimensionJoin,
        Map<String, String> dimensionAlias,
        StringBuilder joins
    ) {
        StringBuilder predicate = new StringBuilder();
        Set<String> factFieldNames = new HashSet<>();
        for (ModelField field : context.factFields.getOrDefault(factModel.getId(), List.of())) {
            if (field.getFieldName() != null) {
                factFieldNames.add(field.getFieldName());
            }
        }
        for (MetricFilterCondition condition : context.conditions) {
            String column;
            String fieldType;
            if (isDimensionScoped(condition)) {
                String dimensionFieldName = condition.getDimensionFieldName();
                String alias = ensureDimensionJoin(
                    context,
                    resolveDimensionJoinField(dimensionJoin, condition.getDimensionModelId(), condition.getDimensionRole()),
                    condition.getDimensionModelId(),
                    dimensionAlias,
                    joins
                );
                column = alias + "." + dimensionFieldName;
                fieldType = dimensionFieldType(condition.getDimensionModelId(), dimensionFieldName);
            } else {
                String factFieldName = condition.getFactFieldName();
                if (factFieldName == null || !factFieldNames.contains(factFieldName)) {
                    // 多事实表查询时，同一事实字段可能只存在于部分事实表，按缺失跳过。
                    LOG.warn(
                        "业务限定事实字段未与当前事实表关联，已跳过：fact={}, field={}",
                        physicalTableName(factModel),
                        factFieldName
                    );
                    continue;
                }
                column = FACT_ALIAS + "." + factFieldName;
                fieldType = factFieldType(context, factModel, factFieldName);
            }
            String item = buildPredicate(condition, column, fieldType);
            if (item != null) {
                if (predicate.length() == 0) {
                    predicate.append("(").append(item).append(")");
                } else {
                    String logic = "OR".equalsIgnoreCase(condition.getLogic()) ? " OR " : " AND ";
                    predicate.append(logic).append("(").append(item).append(")");
                }
            }
        }
        return predicate.toString();
    }

    private String buildTimePredicate(QueryContext context, DataModel factModel) {
        MetricQueryTimeRangeDTO timeRange = context.timeRange;
        boolean hasStart = timeRange != null && timeRange.getStart() != null && !timeRange.getStart().isBlank();
        boolean hasEnd = timeRange != null && timeRange.getEnd() != null && !timeRange.getEnd().isBlank();
        if (!hasStart && !hasEnd) {
            return "";
        }
        // 时间过滤字段由事实表模型配置的「时间周期字段」决定；未配置时忽略时间过滤并显式告警。
        String timeField = factModel.getTimeFieldName();
        if (timeField == null || timeField.isBlank()) {
            LOG.warn("事实表未配置时间周期字段，已忽略 timeRange：fact={}", physicalTableName(factModel));
            return "";
        }
        ModelField timeFieldMeta = findField(context, factModel, timeField);
        if (timeFieldMeta == null) {
            LOG.warn("事实表时间周期字段元数据缺失，已忽略 timeRange：fact={}, field={}", physicalTableName(factModel), timeField);
            return "";
        }
        String column = FACT_ALIAS + "." + timeField;
        String fieldType = timeFieldMeta.getFieldType();
        String start = normalizeTimeStart(timeRange.getStart(), fieldType);
        String end = normalizeTimeEnd(timeRange.getEnd(), fieldType);
        if (hasStart && hasEnd && start.compareTo(end) > 0) {
            throw new IllegalArgumentException("时间范围非法：起始时间不能晚于结束时间");
        }
        if (hasStart && hasEnd) {
            return column + " BETWEEN " + quote(start) + " AND " + quote(end);
        }
        if (hasStart) {
            return column + " >= " + quote(start);
        }
        return column + " <= " + quote(end);
    }

    private String coalesceDimField(int dimIndex, String field, int factCount) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < factCount; i++) {
            parts.add("t" + i + ".dim_" + dimIndex + "_" + field);
        }
        if (parts.size() == 1) {
            return parts.get(0);
        }
        return "COALESCE(" + String.join(", ", parts) + ")";
    }

    private void addGroup(List<String> groups, String expression) {
        if (!groups.contains(expression)) {
            groups.add(expression);
        }
    }

    private List<String> requestedDisplayFields(MetricQueryFieldDTO dimension) {
        List<String> displayFields = new ArrayList<>();
        if (dimension.getDimensionFieldNames() != null) {
            for (String field : dimension.getDimensionFieldNames()) {
                if (field != null && !field.isBlank()) {
                    displayFields.add(field);
                }
            }
        }
        if (displayFields.isEmpty() && dimension.getDimensionFieldName() != null && !dimension.getDimensionFieldName().isBlank()) {
            displayFields.add(dimension.getDimensionFieldName());
        }
        return displayFields;
    }

    private List<String> primaryKeyFields(String dimensionModelId) {
        List<String> keys = new ArrayList<>();
        for (ModelField field : modelFieldRepository.findByModelIdOrderBySortOrderAsc(dimensionModelId)) {
            if (Boolean.TRUE.equals(field.getIsPrimaryKey())) {
                keys.add(field.getFieldName());
            }
        }
        return keys;
    }

    /**
     * 计算维度的推荐显示字段（仅用于元数据展示，不影响查询）：优先维度配置的默认显示字段，
     * 层级维度取末级名称字段，其余优先业务名称字段（{@code *_name} / {@code name}）。
     */
    private String resolveDisplayField(DataModel dimensionModel) {
        String dimensionModelId = dimensionModel.getId();
        List<ModelField> fields = modelFieldRepository.findByModelIdOrderBySortOrderAsc(dimensionModelId);
        String configured = dimensionModel.getDisplayFieldName();
        if (configured != null && !configured.isBlank() && fields.stream().anyMatch(field -> configured.equals(field.getFieldName()))) {
            return configured;
        }
        if (isHierarchyLike(dimensionModel.getDimensionKind())) {
            int levelCount = resolveLevelCount(dimensionModel);
            if (levelCount > 0) {
                return levelFieldName(dimensionModelId, levelCount, ROLE_LEVEL_NAME);
            }
        }
        for (ModelField field : fields) {
            if (!Boolean.TRUE.equals(field.getIsPrimaryKey()) && isNameField(field.getFieldName())) {
                return field.getFieldName();
            }
        }
        for (ModelField field : fields) {
            if (!Boolean.TRUE.equals(field.getIsPrimaryKey()) && isTextType(field.getFieldType())) {
                return field.getFieldName();
            }
        }
        return null;
    }

    private static boolean isNameField(String fieldName) {
        if (fieldName == null) {
            return false;
        }
        String lower = fieldName.toLowerCase();
        return lower.equals("name") || lower.endsWith("_name");
    }

    private static boolean isTextType(String fieldType) {
        if (fieldType == null) {
            return false;
        }
        String upper = fieldType.toUpperCase();
        return upper.contains("CHAR") || upper.contains("TEXT") || upper.contains("STRING");
    }

    private String levelFieldName(String dimensionModelId, int level, String role) {
        for (ModelField field : modelFieldRepository.findByModelIdOrderBySortOrderAsc(dimensionModelId)) {
            if (role.equalsIgnoreCase(field.getFieldRole()) && field.getLevelIndex() != null && field.getLevelIndex() == level) {
                return field.getFieldName();
            }
        }
        return ROLE_LEVEL_ID.equals(role) ? "level" + level + "_id" : "level" + level + "_name";
    }

    private String joinCondition(int factIndex, int dimCount) {
        if (dimCount == 0) {
            return "1=1";
        }
        List<String> parts = new ArrayList<>();
        for (int d = 0; d < dimCount; d++) {
            List<String> left = new ArrayList<>();
            for (int i = 0; i < factIndex; i++) {
                left.add("t" + i + ".key_" + d);
            }
            String leftExpr = left.size() == 1 ? left.get(0) : "COALESCE(" + String.join(", ", left) + ")";
            parts.add(leftExpr + " = t" + factIndex + ".key_" + d);
        }
        return String.join(" AND ", parts);
    }

    private List<Metric> resolveMetrics(MetricQueryDTO dto) {
        List<String> codes = new ArrayList<>();
        if (dto.getMetricCodes() != null) {
            codes.addAll(dto.getMetricCodes());
        }
        if (codes.isEmpty()) {
            throw new IllegalArgumentException("请选择要查询的指标");
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>(codes);
        List<Metric> metrics = new ArrayList<>();
        for (String code : unique) {
            if (code == null || code.isBlank()) {
                continue;
            }
            metrics.add(metricRepository.findByCode(code).orElseThrow(() -> new IllegalArgumentException("指标不存在：" + code)));
        }
        if (metrics.isEmpty()) {
            throw new IllegalArgumentException("请选择要查询的指标");
        }
        return metrics;
    }

    private void validateDimensionRole(String dimensionModelId, String dimensionRole) {
        if (dimensionRole == null || dimensionRole.isBlank()) {
            return;
        }
        if (!dimensionRoleRepository.existsByDimensionModelIdAndCodeIgnoreCase(dimensionModelId, dimensionRole)) {
            throw new IllegalArgumentException("维度角色未在维度模型中定义：" + dimensionRole);
        }
    }

    private void requireFactConditionField(MetricFilterCondition condition, Set<String> factFieldNames) {
        String factFieldName = condition.getFactFieldName();
        if (factFieldName == null || factFieldName.isBlank()) {
            throw new IllegalArgumentException("业务限定请选择事实表字段");
        }
        if (!factFieldNames.contains(factFieldName)) {
            throw new IllegalArgumentException("业务限定字段不存在于所选事实表：" + factFieldName);
        }
    }

    /** 条件是否作用在关联维度字段上（维度条件，或指定了维度字段的时间条件）。 */
    private static boolean isDimensionScoped(MetricFilterCondition condition) {
        if (MetricFilterCondition.TYPE_DIMENSION.equals(condition.getType())) {
            return true;
        }
        return (
            MetricFilterCondition.TYPE_TIME.equals(condition.getType()) &&
            condition.getDimensionModelId() != null &&
            condition.getDimensionFieldName() != null &&
            !condition.getDimensionFieldName().isBlank()
        );
    }

    private Map<String, Metric> loadByCode() {
        Map<String, Metric> byCode = new HashMap<>();
        for (Metric metric : metricRepository.findAll()) {
            byCode.put(metric.getCode(), metric);
        }
        return byCode;
    }

    private Map<String, String> dimensionJoinMap(String factModelId) {
        Map<String, String> map = new HashMap<>();
        for (ModelField field : modelFieldRepository.findByModelIdOrderBySortOrderAsc(factModelId)) {
            if (field.getDimensionModelId() == null) {
                continue;
            }
            // 默认关联：每个维度模型只保留第一个关联，兼容原有查询逻辑。
            map.putIfAbsent(field.getDimensionModelId(), field.getFieldName());
            String role = normalizeDimensionRole(field.getDimensionRole());
            if (role != null) {
                map.putIfAbsent(dimensionJoinKey(field.getDimensionModelId(), role), field.getFieldName());
            }
        }
        return map;
    }

    /**
     * 维度关联键：默认关联使用维度模型 ID，指定角色时追加角色编码。
     */
    private static String dimensionJoinKey(String dimensionModelId, String dimensionRole) {
        String role = normalizeDimensionRole(dimensionRole);
        return role == null ? dimensionModelId : dimensionModelId + "#" + role;
    }

    /**
     * 解析实际使用的关联键：指定角色存在时用角色关联，否则回退到默认关联。
     * 这样不同事实表对同一维度使用不同角色时，仍可识别为共有维度。
     */
    private static String resolveDimensionJoinKey(Map<String, String> dimensionJoin, String dimensionModelId, String dimensionRole) {
        String roleKey = dimensionJoinKey(dimensionModelId, dimensionRole);
        if (dimensionJoin.containsKey(roleKey)) {
            return roleKey;
        }
        if (dimensionJoin.containsKey(dimensionModelId)) {
            return dimensionModelId;
        }
        return roleKey;
    }

    private static String resolveDimensionJoinField(Map<String, String> dimensionJoin, String dimensionModelId, String dimensionRole) {
        return dimensionJoin.get(resolveDimensionJoinKey(dimensionJoin, dimensionModelId, dimensionRole));
    }

    /**
     * 输出列名：带角色时追加角色后缀，避免同一维度多角色列名冲突。
     */
    public static String dimensionOutputFieldName(String fieldName, String dimensionRole) {
        String role = normalizeDimensionRole(dimensionRole);
        return role == null ? fieldName : fieldName + "__" + role;
    }

    private static String normalizeDimensionRole(String dimensionRole) {
        if (dimensionRole == null || dimensionRole.isBlank()) {
            return null;
        }
        return dimensionRole.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 退化维度不存在物理维表，值直接来自事实表字段。
     * 多事实表查询时要求各事实表使用同名字段，才能作为共同维度合并。
     */
    private String resolveDegenerateDimensionField(QueryContext context, String dimensionModelId, String dimensionRole) {
        Set<String> fieldNames = new LinkedHashSet<>();
        for (DataModel factModel : context.factModels) {
            Map<String, String> dimensionJoin = context.factDimensionMaps.get(factModel.getId());
            String fieldName = resolveDimensionJoinField(dimensionJoin, dimensionModelId, dimensionRole);
            if (fieldName == null) {
                throw new IllegalArgumentException(
                    "退化维度未与事实表建立关联：" + physicalTableName(factModel) + " / " + dimensionModelId
                );
            }
            fieldNames.add(fieldName);
        }
        if (fieldNames.isEmpty()) {
            throw new IllegalArgumentException("退化维度未与所选事实表建立关联：" + dimensionModelId);
        }
        if (fieldNames.size() > 1) {
            throw new IllegalArgumentException(
                "退化维度在不同事实表中的字段名不一致，无法作为共同维度：" + dimensionModelId + " -> " + fieldNames
            );
        }
        return fieldNames.iterator().next();
    }

    private boolean isDegenerateDimension(QueryContext context, String dimensionModelId) {
        DataModel model = context.dimensionModels.get(dimensionModelId);
        if (model == null) {
            model = dataModelRepository.findById(dimensionModelId).orElse(null);
        }
        return model != null && DIMENSION_KIND_DEGENERATE.equalsIgnoreCase(model.getDimensionKind());
    }

    /** 层级维度与时间维度均支持按层级分组。 */
    private static boolean isHierarchyLike(String dimensionKind) {
        return DIMENSION_KIND_HIERARCHY.equalsIgnoreCase(dimensionKind) || DIMENSION_KIND_TIME.equalsIgnoreCase(dimensionKind);
    }

    private int resolveLevelCount(DataModel dimensionModel) {
        if (dimensionModel == null) {
            return 0;
        }
        if (DIMENSION_KIND_TIME.equalsIgnoreCase(dimensionModel.getDimensionKind())) {
            String levels = dimensionModel.getTimeLevels();
            if (levels == null || levels.isBlank()) {
                return 0;
            }
            int count = 0;
            for (String token : levels.split(",")) {
                if (!token.isBlank()) {
                    count++;
                }
            }
            return count;
        }
        return dimensionModel.getLevelCount() == null ? 0 : dimensionModel.getLevelCount();
    }

    private String timeGranularityCode(DataModel dimensionModel, int level) {
        String levels = dimensionModel.getTimeLevels();
        if (levels == null || levels.isBlank()) {
            return null;
        }
        int index = 0;
        for (String token : levels.split(",")) {
            String value = token.trim();
            if (value.isEmpty()) {
                continue;
            }
            index++;
            if (index == level) {
                return value.toUpperCase();
            }
        }
        return null;
    }

    /**
     * 判断维度是否为事实表时间字段所关联的日期/时间维度（用于按年/月/周等时间分组）。
     */
    private boolean isTimeDimension(QueryContext context, String dimensionModelId) {
        for (DataModel factModel : context.factModels) {
            String timeField = factModel.getTimeFieldName();
            if (timeField == null || timeField.isBlank()) {
                continue;
            }
            Map<String, String> joinMap = context.factDimensionMaps.get(factModel.getId());
            if (joinMap == null) {
                continue;
            }
            String defaultJoinField = joinMap.get(dimensionModelId);
            if (timeField.equalsIgnoreCase(defaultJoinField)) {
                return true;
            }
            String rolePrefix = dimensionModelId + "#";
            for (Map.Entry<String, String> entry : joinMap.entrySet()) {
                if (entry.getKey().startsWith(rolePrefix) && timeField.equalsIgnoreCase(entry.getValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<String> commonDimensions(List<DataModel> factModels) {
        if (factModels.isEmpty()) {
            return List.of();
        }
        List<String> common = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ModelField field : modelFieldRepository.findByModelIdOrderBySortOrderAsc(factModels.get(0).getId())) {
            String dimensionModelId = field.getDimensionModelId();
            if (dimensionModelId == null || !seen.add(dimensionModelId)) {
                continue;
            }
            boolean existsInAll = true;
            for (int i = 1; i < factModels.size(); i++) {
                if (!dimensionJoinMap(factModels.get(i).getId()).containsKey(dimensionModelId)) {
                    existsInAll = false;
                    break;
                }
            }
            if (existsInAll) {
                common.add(dimensionModelId);
            }
        }
        return common;
    }

    /**
     * 展开指标表达式。
     *
     * <p>{@code filterPredicateProvider} 用于把「指标级业务限定」下推到原子指标的聚合上：
     * 目标库支持聚合 {@code FILTER} 时使用 {@code FILTER (WHERE ...)}，否则改写为等价的
     * {@code CASE WHEN ... THEN ... END}。衍生指标由各个被引用的原子指标各自带上限定，
     * 从而保证「销售额」与「有效销售额」口径互不污染。
     */
    private String metricExpression(
        String code,
        Map<String, Metric> byCode,
        Set<String> visiting,
        Function<Metric, String> filterPredicateProvider,
        boolean aggregateFilterSupported
    ) {
        Metric metric = byCode.get(code);
        if (metric == null) {
            throw new IllegalArgumentException("指标不存在：" + code);
        }
        if (!visiting.add(code)) {
            throw new IllegalArgumentException("指标公式存在循环引用：" + code);
        }
        String expression;
        if (Metric.TYPE_ATOMIC.equals(metric.getMetricType())) {
            String formula = metric.getFormula() == null || metric.getFormula().isBlank() ? "1" : metric.getFormula().trim();
            String predicate = filterPredicateProvider == null ? null : filterPredicateProvider.apply(metric);
            if (predicate == null || predicate.isBlank()) {
                expression = "(" + formula + ")";
            } else if (!MetricAggregateFilterRewriter.hasAggregateFunction(formula)) {
                LOG.warn("指标业务限定无法下推：公式中未找到聚合函数，metric={}, formula={}", metric.getCode(), formula);
                expression = "(" + formula + ")";
            } else if (aggregateFilterSupported) {
                expression = MetricAggregateFilterRewriter.withFilterClause(formula, predicate);
            } else {
                expression = MetricAggregateFilterRewriter.withConditionalAggregate(formula, predicate);
            }
        } else {
            String formula = metric.getFormula() == null ? "" : metric.getFormula();
            Matcher matcher = FORMULA_REF_PATTERN.matcher(formula);
            StringBuilder sb = new StringBuilder();
            while (matcher.find()) {
                String refExpr = metricExpression(matcher.group(1), byCode, visiting, filterPredicateProvider, aggregateFilterSupported);
                matcher.appendReplacement(sb, Matcher.quoteReplacement(refExpr));
            }
            matcher.appendTail(sb);
            expression = "(" + sb + ")";
        }
        visiting.remove(code);
        return expression;
    }

    /**
     * 指标级业务限定的谓词提供器：把指标的 {@code filterConfig} 翻译成聚合过滤谓词。
     *
     * <p>谓词最终由 {@link MetricAggregateFilterRewriter} 下推到聚合表达式上：支持聚合 FILTER
     * 的数据库生成 {@code FILTER (WHERE ...)}，其它数据库生成等价的 {@code CASE WHEN}，
     * 因此所有数据源上的业务限定都会生效。
     */
    private Function<Metric, String> filterPredicateProvider(
        QueryContext context,
        DataModel factModel,
        Map<String, String> dimensionJoin,
        Map<String, String> dimensionAlias,
        StringBuilder joins
    ) {
        return metric -> {
            if (metric.getFilterConfig() == null || metric.getFilterConfig().isBlank()) {
                return null;
            }
            return metricFilterPredicate(context, metric, factModel, dimensionJoin, dimensionAlias, joins);
        };
    }

    /** 目标库是否支持 {@code 聚合函数 FILTER (WHERE ...)}。 */
    private boolean supportsAggregateFilter(DataModel factModel) {
        if (factModel.getDataSourceId() == null) {
            return false;
        }
        return Optional
            .ofNullable(dataSourceService.findOne(factModel.getDataSourceId()).orElse(null))
            .map(DataSourceDTO::getUrl)
            .filter(url -> url != null && !url.isBlank())
            .map(url -> {
                String type = DBUtils.getDBType(url);
                return "DUCKDB".equalsIgnoreCase(type) || "DUCKLAKE".equalsIgnoreCase(type) ||
                    "POLARIS".equalsIgnoreCase(type) || "POSTGRESQL".equalsIgnoreCase(type) || "KINGBASE".equalsIgnoreCase(type);
            })
            .orElse(false);
    }

    /**
     * 把指标业务限定翻译成谓词：维度条件自动 LEFT JOIN 维度表并在维度字段上过滤，
     * 其余条件（事实表字段 / 事实表时间字段）直接作用在事实表别名上。
     */
    private String metricFilterPredicate(
        QueryContext context,
        Metric metric,
        DataModel factModel,
        Map<String, String> dimensionJoin,
        Map<String, String> dimensionAlias,
        StringBuilder joins
    ) {
        MetricFilterConfig config = parseFilterConfig(metric.getFilterConfig());
        if (config == null || config.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (MetricFilterCondition condition : config.getConditions()) {
            String column;
            String fieldType;
            boolean dimensionScoped = isDimensionScoped(condition);
            if (dimensionScoped) {
                String dimensionModelId = condition.getDimensionModelId();
                if (dimensionModelId == null) {
                    throw new IllegalArgumentException("指标业务限定的维度条件缺少关联维度：" + metric.getCode());
                }
                String dimensionFieldName = condition.getDimensionFieldName();
                String alias = ensureDimensionJoin(
                    context,
                    dimensionJoin == null ? null : dimensionJoin.get(dimensionModelId),
                    dimensionModelId,
                    dimensionAlias,
                    joins
                );
                column = alias + "." + dimensionFieldName;
                fieldType = dimensionFieldType(dimensionModelId, dimensionFieldName);
            } else {
                if (condition.getFactFieldName() == null || condition.getFactFieldName().isBlank()) {
                    throw new IllegalArgumentException("指标业务限定缺少事实表字段：" + metric.getCode());
                }
                column = FACT_ALIAS + "." + condition.getFactFieldName();
                fieldType = factFieldType(context, factModel, condition.getFactFieldName());
            }
            String predicate = buildPredicate(condition, column, fieldType);
            if (predicate == null) {
                continue;
            }
            String logic = parts.isEmpty() ? "" : " " + ("OR".equalsIgnoreCase(condition.getLogic()) ? "OR" : "AND") + " ";
            parts.add(logic + "(" + predicate + ")");
        }
        if (parts.isEmpty()) {
            return null;
        }
        LOG.debug("Metric {} business filter applied: {}", metric.getCode(), String.join("", parts));
        return String.join("", parts);
    }

    private String ensureDimensionJoin(
        QueryContext context,
        String factFieldName,
        String dimensionModelId,
        Map<String, String> dimensionAlias,
        StringBuilder joins
    ) {
        String cacheKey = dimensionModelId + "#" + factFieldName;
        String existing = dimensionAlias.get(cacheKey);
        if (existing != null) {
            return existing;
        }
        if (factFieldName == null) {
            throw new IllegalArgumentException("维度未与所选事实表建立关联：" + dimensionModelId);
        }
        if (isDegenerateDimension(context, dimensionModelId)) {
            dimensionAlias.put(cacheKey, FACT_ALIAS);
            return FACT_ALIAS;
        }
        DataModel dimensionModel = dataModelRepository
            .findById(dimensionModelId)
            .orElseThrow(() -> new IllegalArgumentException("维度模型不存在：" + dimensionModelId));
        List<ModelField> dimensionFields = modelFieldRepository.findByModelIdOrderBySortOrderAsc(dimensionModelId);
        String joinField = dimensionFields
            .stream()
            .filter(f -> Boolean.TRUE.equals(f.getIsPrimaryKey()))
            .map(ModelField::getFieldName)
            .findFirst()
            .orElseGet(() -> dimensionFields.stream().map(ModelField::getFieldName).filter(factFieldName::equals).findFirst().orElse(null));
        String alias = "d" + dimensionAlias.size();
        dimensionAlias.put(cacheKey, alias);
        joins.append("\nLEFT JOIN ").append(physicalTableName(dimensionModel)).append(" ").append(alias);
        if (joinField != null) {
            joins.append(" ON ").append(FACT_ALIAS).append(".").append(factFieldName).append(" = ").append(alias).append(".").append(joinField);
        }
        return alias;
    }

    private String buildPredicate(MetricFilterCondition condition, String column, String fieldType) {
        MetricFilterOperator operator = MetricFilterOperator.fromCode(condition.getOperator());
        if (operator == null) {
            throw new IllegalArgumentException("不支持的业务限定运算符：" + condition.getOperator());
        }
        if (operator.isUnary()) {
            return column + " " + operator.getSymbol();
        }
        if (operator.isRange()) {
            if (condition.getValue() == null || condition.getValueEnd() == null) {
                throw new IllegalArgumentException("BETWEEN 条件需要提供起止值");
            }
            String fieldName = column.substring(column.lastIndexOf('.') + 1);
            String start = normalizeConditionValue(condition.getValue(), fieldType, fieldName);
            String end = normalizeConditionEnd(condition.getValueEnd(), fieldType, fieldName);
            if (start.compareTo(end) > 0) {
                throw new IllegalArgumentException("BETWEEN 条件非法：起始值不能晚于结束值：" + fieldName);
            }
            return column + " BETWEEN " + quote(start) + " AND " + quote(end);
        }
        if (operator == MetricFilterOperator.IN || operator == MetricFilterOperator.NOT_IN) {
            String[] parts = condition.getValue() == null ? new String[0] : condition.getValue().split(",");
            String values = java.util.Arrays.stream(parts)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(this::quote)
                .reduce((a, b) -> a + ", " + b)
                .orElse("");
            return column + " " + operator.getSymbol() + " (" + values + ")";
        }
        if (condition.getValue() == null) {
            throw new IllegalArgumentException("业务限定缺少取值");
        }
        return column + " " + operator.getSymbol() + " " + quote(condition.getValue());
    }

    private String quote(String value) {
        if (value == null) {
            return "NULL";
        }
        String trimmed = value.trim();
        if (NUMBER_PATTERN.matcher(trimmed).matches()) {
            return trimmed;
        }
        return "'" + trimmed.replace("'", "''") + "'";
    }

    /**
     * 时间起始值归一化：DATETIME/TIMESTAMP 的纯日期按自然日起点展开，DATE 与数值型日期键保持日期粒度。
     */
    private String normalizeTimeStart(String value, String fieldType) {
        if (value == null || value.isBlank()) {
            return value;
        }
        String normalized = value.trim().replace('T', ' ');
        String type = fieldType == null ? "" : fieldType.trim().toUpperCase(Locale.ROOT);
        String datePart = extractDatePart(normalized);
        if ("DATE".equals(type)) {
            return datePart;
        }
        if (isNumericFieldType(type)) {
            return datePart.replace("-", "");
        }
        if (NUMERIC_DATE_PATTERN.matcher(normalized).matches() && type.isEmpty()) {
            // 字段元数据缺失时无法判断是数值日期键还是时间戳，保守保留原值。
            return normalized;
        }
        if ((isPureDate(normalized) || NUMERIC_DATE_PATTERN.matcher(normalized).matches()) && shouldExpandPureDate(type)) {
            return datePart + " 00:00:00";
        }
        return normalized;
    }

    /**
     * 时间结束值归一化：DATETIME/TIMESTAMP 的纯日期补齐到当日末尾，避免 BETWEEN 只命中零点。
     */
    private String normalizeTimeEnd(String value, String fieldType) {
        if (value == null || value.isBlank()) {
            return value;
        }
        String normalized = value.trim().replace('T', ' ');
        String type = fieldType == null ? "" : fieldType.trim().toUpperCase(Locale.ROOT);
        String datePart = extractDatePart(normalized);
        if ("DATE".equals(type)) {
            return datePart;
        }
        if (isNumericFieldType(type)) {
            return datePart.replace("-", "");
        }
        if (NUMERIC_DATE_PATTERN.matcher(normalized).matches() && type.isEmpty()) {
            // 字段元数据缺失时无法判断是数值日期键还是时间戳，保守保留原值。
            return normalized;
        }
        if ((isPureDate(normalized) || NUMERIC_DATE_PATTERN.matcher(normalized).matches()) && shouldExpandPureDate(type)) {
            return datePart + " 23:59:59.999999";
        }
        return normalized;
    }

    private String normalizeConditionValue(String value, String fieldType, String fieldName) {
        if (!isTemporalField(fieldType, fieldName)) {
            return value;
        }
        return normalizeTimeStart(value, fieldType);
    }

    private String normalizeConditionEnd(String value, String fieldType, String fieldName) {
        if (!isTemporalField(fieldType, fieldName)) {
            return value;
        }
        return normalizeTimeEnd(value, fieldType);
    }

    private void validateTimeRange(QueryContext context) {
        MetricQueryTimeRangeDTO range = context.timeRange;
        if (range == null) {
            return;
        }
        boolean hasStart = range.getStart() != null && !range.getStart().isBlank();
        boolean hasEnd = range.getEnd() != null && !range.getEnd().isBlank();
        if (!hasStart && !hasEnd) {
            return;
        }
        boolean validated = false;
        for (DataModel factModel : context.factModels) {
            ModelField timeFieldMeta = findTimeFieldMeta(context, factModel);
            String fieldType = timeFieldMeta == null ? null : timeFieldMeta.getFieldType();
            validateTimeEndpoint(range.getStart(), "start", fieldType);
            validateTimeEndpoint(range.getEnd(), "end", fieldType);
            if (hasStart && hasEnd && timeFieldMeta != null) {
                String start = normalizeTimeStart(range.getStart(), fieldType);
                String end = normalizeTimeEnd(range.getEnd(), fieldType);
                if (start.compareTo(end) > 0) {
                    throw new IllegalArgumentException("时间范围非法：起始时间不能晚于结束时间");
                }
            }
            validated = true;
        }
        if (!validated) {
            validateTimeEndpoint(range.getStart(), "start", null);
            validateTimeEndpoint(range.getEnd(), "end", null);
        }
    }

    private void validateTimeEndpoint(String value, String endpoint, String fieldType) {
        if (value == null || value.isBlank()) {
            return;
        }
        String normalized = value.trim().replace('T', ' ');
        try {
            if (PURE_DATE_PATTERN.matcher(normalized).matches()) {
                LocalDate.parse(normalized);
                return;
            }
            if (TIMESTAMP_PATTERN.matcher(normalized).matches()) {
                LocalDate.parse(normalized.substring(0, 10));
                return;
            }
            if (NUMERIC_DATE_PATTERN.matcher(normalized).matches()) {
                LocalDate.parse(normalized.substring(0, 4) + "-" + normalized.substring(4, 6) + "-" + normalized.substring(6, 8));
                return;
            }
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("时间范围" + endpoint + "不是合法日期：" + value);
        }
        boolean numericType = isNumericFieldType(fieldType);
        if (numericType && normalized.matches("\\d+")) {
            return;
        }
        throw new IllegalArgumentException(
            "时间范围" + endpoint + "格式错误：" + value + "，支持 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss"
        );
    }

    private Map<String, Object> effectiveTimeRange(QueryContext context) {
        MetricQueryTimeRangeDTO range = context.timeRange;
        if (range == null || isBlank(range.getStart()) && isBlank(range.getEnd())) {
            return null;
        }
        for (DataModel factModel : context.factModels) {
            ModelField timeFieldMeta = findTimeFieldMeta(context, factModel);
            if (timeFieldMeta == null) {
                continue;
            }
            String fieldType = timeFieldMeta.getFieldType();
            Map<String, Object> effective = new LinkedHashMap<>();
            if (!isBlank(range.getStart())) {
                effective.put("start", normalizeTimeStart(range.getStart(), fieldType));
            }
            if (!isBlank(range.getEnd())) {
                effective.put("end", normalizeTimeEnd(range.getEnd(), fieldType));
            }
            effective.put("timeField", factModel.getTimeFieldName());
            effective.put("fieldType", fieldType);
            return effective;
        }
        return null;
    }

    private void putEffectiveTimeRange(Map<String, Object> result, QueryContext context) {
        Map<String, Object> effective = effectiveTimeRange(context);
        if (effective != null) {
            result.put("effectiveTimeRange", effective);
        }
    }

    private ModelField findTimeFieldMeta(QueryContext context, DataModel factModel) {
        String timeField = factModel.getTimeFieldName();
        if (timeField == null || timeField.isBlank()) {
            return null;
        }
        return findField(context, factModel, timeField);
    }

    private ModelField findField(QueryContext context, DataModel factModel, String fieldName) {
        return context.factFields
            .getOrDefault(factModel.getId(), List.of())
            .stream()
            .filter(f -> fieldName.equals(f.getFieldName()))
            .findFirst()
            .orElse(null);
    }

    private String factFieldType(QueryContext context, DataModel factModel, String fieldName) {
        ModelField field = findField(context, factModel, fieldName);
        return field == null ? null : field.getFieldType();
    }

    private String dimensionFieldType(String dimensionModelId, String fieldName) {
        if (dimensionModelId == null || dimensionModelId.isBlank() || fieldName == null || fieldName.isBlank()) {
            return null;
        }
        List<ModelField> fields = modelFieldRepository.findByModelIdOrderBySortOrderAsc(dimensionModelId);
        if (fields == null) {
            return null;
        }
        for (ModelField field : fields) {
            if (field != null && fieldName.equals(field.getFieldName())) {
                return field.getFieldType();
            }
        }
        return null;
    }

    private boolean isTemporalField(String fieldType, String fieldName) {
        String type = fieldType == null ? "" : fieldType.trim().toUpperCase(Locale.ROOT);
        if (
            "DATE".equals(type) ||
            "DATETIME".equals(type) ||
            "TIMESTAMP".equals(type) ||
            "TIME".equals(type) ||
            type.contains("TIMESTAMP") ||
            type.contains("DATETIME")
        ) {
            return true;
        }
        String name = fieldName == null ? "" : fieldName.toLowerCase(Locale.ROOT);
        return name.contains("date") || name.contains("time") || name.contains("day") || name.endsWith("_at");
    }

    private boolean shouldExpandPureDate(String fieldType) {
        String type = fieldType == null ? "" : fieldType.trim().toUpperCase(Locale.ROOT);
        return type.isEmpty() || (!"DATE".equals(type) && !isNumericFieldType(type));
    }

    private boolean isPureDate(String value) {
        return PURE_DATE_PATTERN.matcher(value).matches();
    }

    private String extractDatePart(String value) {
        if (NUMERIC_DATE_PATTERN.matcher(value).matches()) {
            return value.substring(0, 4) + "-" + value.substring(4, 6) + "-" + value.substring(6, 8);
        }
        return value.length() >= 10 ? value.substring(0, 10) : value;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private boolean isNumericFieldType(String fieldType) {
        if (fieldType == null) {
            return false;
        }
        String type = fieldType.toUpperCase();
        return switch (type) {
            case "TINYINT", "SMALLINT", "INTEGER", "INT", "LONG", "BIGINT", "FLOAT", "DOUBLE", "REAL", "DECIMAL", "NUMERIC", "NUMBER" -> true;
            default -> false;
        };
    }

    private String physicalTableName(DataModel model) {
        List<String> parts = new ArrayList<>();
        if (model.getSchemaName() != null && !model.getSchemaName().isBlank()) {
            parts.add(model.getSchemaName());
        }
        if (model.getTableName() != null && !model.getTableName().isBlank()) {
            parts.add(model.getTableName());
        } else if (model.getCode() != null && !model.getCode().isBlank()) {
            parts.add(model.getCode());
        }
        return String.join(".", parts);
    }

    private String resolveFactModelId(Metric metric, Map<String, Metric> byCode) {
        if (Metric.TYPE_ATOMIC.equals(metric.getMetricType())) {
            if (metric.getFactModelId() == null) {
                throw new IllegalArgumentException("原子指标未绑定事实表：" + metric.getName());
            }
            return metric.getFactModelId();
        }
        Set<String> factModelIds = new LinkedHashSet<>();
        collectFactModelIds(metric, byCode, factModelIds, new HashSet<>());
        if (factModelIds.isEmpty()) {
            throw new IllegalArgumentException("无法确定衍生指标的事实表：" + metric.getName());
        }
        if (factModelIds.size() > 1) {
            throw new IllegalArgumentException("衍生指标引用的原子指标来自多个事实表，暂不支持查询：" + metric.getName());
        }
        return factModelIds.iterator().next();
    }

    private void collectFactModelIds(Metric metric, Map<String, Metric> byCode, Set<String> out, Set<String> visited) {
        if (metric == null || !visited.add(metric.getCode())) {
            return;
        }
        if (Metric.TYPE_ATOMIC.equals(metric.getMetricType())) {
            if (metric.getFactModelId() != null) {
                out.add(metric.getFactModelId());
            }
            return;
        }
        Matcher matcher = FORMULA_REF_PATTERN.matcher(metric.getFormula() == null ? "" : metric.getFormula());
        while (matcher.find()) {
            collectFactModelIds(byCode.get(matcher.group(1)), byCode, out, visited);
        }
    }

    private MetricFilterConfig parseFilterConfig(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, MetricFilterConfig.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("业务限定格式错误：" + e.getOriginalMessage());
        }
    }

    /** 查询上下文。 */
    private static class QueryContext {

        List<Metric> metrics;
        Map<String, Metric> byCode;
        List<DataModel> factModels;
        boolean single;
        boolean federated;
        Map<String, String> metricFactModel = new LinkedHashMap<>();
        List<Metric> atomicMetrics = new ArrayList<>();
        Map<String, String> atomicFactModel = new LinkedHashMap<>();
        Map<String, String> atomicAlias = new LinkedHashMap<>();
        Map<String, List<Metric>> atomicByFact = new LinkedHashMap<>();
        Map<String, List<ModelField>> factFields = new HashMap<>();
        Map<String, Map<String, String>> factDimensionMaps = new HashMap<>();
        Map<String, DataModel> dimensionModels = new LinkedHashMap<>();
        List<String> commonDimensionModelIds = new ArrayList<>();
        List<DimSelection> dimensions = new ArrayList<>();
        List<MetricFilterCondition> conditions = new ArrayList<>();
        List<ScopedDimension> dataScopes = new ArrayList<>();
        MetricQueryTimeRangeDTO timeRange;
    }

    /** 维度选择：维度模型 + 分组键字段 + 展示字段。 */
    private static class DimSelection {

        String dimensionModelId;
        String dimensionRole;
        List<String> groupKeyFields = new ArrayList<>();
        List<String> displayFields;
    }
}
