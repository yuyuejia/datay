package com.data.datafusion.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONPath;
import com.data.datafusion.config.SkipTenantFilter;
import com.data.datafusion.domain.AnalysisDataset;
import com.data.datafusion.domain.DataApi;
import com.data.datafusion.domain.DataApiCallLog;
import com.data.datafusion.domain.Tenant;
import com.data.datafusion.domain.User;
import com.data.datafusion.mcp.McpTokenService;
import com.data.datafusion.repository.TenantRepository;
import com.data.datafusion.repository.UserRepository;
import com.data.datafusion.security.DomainUserDetailsService.UserWithId;
import com.data.datafusion.security.TenantContext;
import com.data.datafusion.service.dto.AnalysisDatasetDTO;
import com.data.datafusion.service.dto.DataApiDTO;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import com.data.job.DatasourceInfo;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

/**
 * 数据服务对外调用入口。
 *
 * <p>复用用户的 {@code mcp_token} 鉴权：令牌所属用户默认租户下配置的“数据服务”才会被解析和执行。
 * 表来源类型支持按列等值过滤与分页；SQL 来源类型把 {@code ${param}} 占位符替换为预编译参数后只读分页执行
 * （未传的参数按 SQL {@code NULL} 绑定），{@code #{param}} 占位符按原样文本替换（未传或空值替换为空文本）；
 * 分析数据集来源复用数据集查询链路，并继承 Token 用户的行级数据权限。</p>
 */
@Service
@SkipTenantFilter
public class DataApiExecuteService {

    private static final Logger LOG = LoggerFactory.getLogger(DataApiExecuteService.class);

    private static final String PLACEHOLDER_PREFIX = "${";

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\}");

    /**
     * 自定义 SQL 占位符：{@code ${param}} 为预编译参数，{@code #{param}} 为原样文本替换参数。
     */
    private static final Pattern SQL_PLACEHOLDER_PATTERN = Pattern.compile(
        "\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\}|#\\{([A-Za-z_][A-Za-z0-9_]*)\\}"
    );

    /** SQL 占位符定义，{@code textReplacement} 为 {@code true} 表示 {@code #{param}} 文本替换。 */
    public record SqlPlaceholder(String name, boolean textReplacement) {

        /** 返回原始占位符文本，如 {@code ${id}} 或 {@code #{tableName}}。 */
        public String expression() {
            return (textReplacement ? "#{" : "${") + name + "}";
        }
    }

    /** 自定义 SQL 渲染结果：替换占位符后的 SQL 以及按出现顺序排列的预编译参数名。 */
    record RenderedSql(String sql, List<String> bindParameterNames) {}

    private static final int DEFAULT_PAGE_SIZE = 20;

    private static final int MAX_PAGE_SIZE = 1000;

    private static final int DEFAULT_SQL_PAGE_SIZE = 1000;

    private static final int MAX_SQL_ROWS = 10000;

    private static final int DEFAULT_HTTP_TIMEOUT = 30000;

    private static final int MAX_HTTP_TIMEOUT = 300000;

    /** 调试回显时需要脱敏的响应头。 */
    private static final Set<String> SENSITIVE_RESPONSE_HEADERS = Set.of(
        "authorization",
        "proxy-authenticate",
        "set-cookie",
        "set-cookie2"
    );

    /** JDK HttpClient 禁止设置的受限请求头，遇到时跳过而不是抛出异常。 */
    private static final Set<String> RESTRICTED_HEADERS = Set.of(
        "connection",
        "content-length",
        "expect",
        "host",
        "upgrade"
    );

    private static final Pattern DML_KEYWORD = Pattern.compile(
        "(?i)\\b(update|delete|insert|drop|alter|truncate|merge|create|replace|grant|revoke|rename|set)\\b"
    );

    /** 提取 SQL 的首个关键字，忽略前导空白以及行注释、块注释。 */
    private static final Pattern FIRST_KEYWORD = Pattern.compile(
        "^\\s*(?:(?:--[^\\n]*\\n|/\\*[\\s\\S]*?\\*/)\\s*)*([A-Za-z]+)"
    );

    private final McpTokenService mcpTokenService;

    private final TenantRepository tenantRepository;

    private final DataApiService dataApiService;

    private final DataSourceService dataSourceService;

    private final AnalysisDatasetService analysisDatasetService;

    private final UserRepository userRepository;

    private final DataApiCallLogService callLogService;

    private final DataApiScriptPreProcessService scriptPreProcessService;

    /** 前置处理 Token 缓存，键为「服务 ID + 前置配置」，值为 Token 与过期时间。 */
    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();

    public DataApiExecuteService(
        McpTokenService mcpTokenService,
        TenantRepository tenantRepository,
        DataApiService dataApiService,
        DataSourceService dataSourceService,
        AnalysisDatasetService analysisDatasetService,
        UserRepository userRepository,
        DataApiCallLogService callLogService,
        DataApiScriptPreProcessService scriptPreProcessService
    ) {
        this.mcpTokenService = mcpTokenService;
        this.tenantRepository = tenantRepository;
        this.dataApiService = dataApiService;
        this.dataSourceService = dataSourceService;
        this.analysisDatasetService = analysisDatasetService;
        this.userRepository = userRepository;
        this.callLogService = callLogService;
        this.scriptPreProcessService = scriptPreProcessService;
    }

    /**
     * 使用用户的 mcp_token 调用指定编码的数据服务。
     *
     * @param token  用户令牌，形如 {@code mcp_<userId>_<random>}。
     * @param code   服务编码。
     * @param params 调用参数（键为参数名，值为参数值）。表模式中与表字段同名的参数将做等值过滤，
     *               并识别 {@code pageNum}/{@code pageSize} 分页参数；SQL 模式中用于绑定 SQL 里的占位符，
     *               并支持 {@code pageNum}/{@code pageSize} 分页；
     *               数据集模式中用于绑定数据集 SQL 参数或覆盖指标时间范围。
     * @return 统一返回体 {@code {code, message, data, columns, total, pageNum, pageSize}}。
     */
    public Map<String, Object> invokeApi(String token, String code, Map<String, Object> params) {
        return invokeApi(token, code, params, DataApiCallMeta.internal());
    }

    /**
     * 使用用户的 mcp_token 调用指定编码的数据服务，并携带调用入口信息用于记录日志。
     *
     * @param token  用户令牌。
     * @param code   服务编码。
     * @param params 调用参数。
     * @param meta   调用入口信息（来源、请求方法、IP 等）。
     * @return 统一返回体。
     */
    public Map<String, Object> invokeApi(String token, String code, Map<String, Object> params, DataApiCallMeta meta) {
        User user = mcpTokenService
            .authenticateUser(token)
            .orElseThrow(() -> new DataApiAccessException(401, "无效或缺失的访问令牌"));

        Long tenantId = tenantRepository
            .findDefaultTenantByUserId(user.getId())
            .map(Tenant::getId)
            .orElseThrow(() -> new DataApiAccessException(401, "用户未关联任何租户"));

        Authentication previousAuthentication = SecurityContextHolder.getContext().getAuthentication();
        TenantContext.setTenantId(tenantId);
        try {
            bindUserSecurityContext(user);
            return invokeApiInCurrentTenant(code, params, meta);
        } finally {
            TenantContext.clear();
            if (previousAuthentication == null) {
                SecurityContextHolder.clearContext();
            } else {
                SecurityContextHolder.getContext().setAuthentication(previousAuthentication);
            }
        }
    }

    /**
     * 把 Token 所属用户及角色写入 SecurityContext，使数据集行级权限在对外 API 调用中生效。
     */
    private void bindUserSecurityContext(User user) {
        userRepository
            .findOneWithAuthoritiesById(user.getId())
            .map(UserWithId::fromUser)
            .ifPresent(principal ->
                SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities())
                )
            );
    }

    /**
     * 在调用方已生效的 {@link TenantContext} 中执行指定编码的数据服务。
     *
     * <p>供 MCP Harness 这类「令牌已在更外层完成鉴权、租户已按 {@code X-Tenant-Id}/{@code X-Tenant-Code}
     * 解析」的入口复用，避免为了再次解析用户而回传明文令牌。</p>
     *
     * @param code   服务编码。
     * @param params 调用参数，允许为 {@code null}。
     * @return 统一返回体 {@code {code, message, data, columns, total, pageNum, pageSize}}。
     */
    public Map<String, Object> invokeApiInCurrentTenant(String code, Map<String, Object> params) {
        return invokeApiInCurrentTenant(code, params, DataApiCallMeta.internal());
    }

    /**
     * 在调用方已生效的 {@link TenantContext} 中执行指定编码的数据服务，并记录调用日志。
     *
     * @param code   服务编码。
     * @param params 调用参数，允许为 {@code null}。
     * @param meta   调用入口信息，允许为 {@code null}。
     * @return 统一返回体 {@code {code, message, data, columns, total, pageNum, pageSize}}。
     */
    public Map<String, Object> invokeApiInCurrentTenant(String code, Map<String, Object> params, DataApiCallMeta meta) {
        Map<String, Object> effectiveParams = params == null ? Map.of() : params;
        long startNanos = System.nanoTime();
        DataApiDTO api = null;
        try {
            api = dataApiService
                .findByCode(code)
                .orElseThrow(() -> new DataApiAccessException(404, "服务不存在或未发布：" + code));
            if (!DataApi.STATUS_ENABLED.equals(api.getStatus())) {
                throw new DataApiAccessException(404, "服务不存在或未发布：" + code);
            }

            Map<String, Object> result = doInvokeApi(api, effectiveParams);
            callLogService.record(
                api,
                code,
                meta,
                effectiveParams,
                DataApiCallLog.STATUS_SUCCESS,
                200,
                null,
                elapsedMs(startNanos),
                resultRows(result)
            );
            return result;
        } catch (DataApiAccessException e) {
            callLogService.record(
                api,
                code,
                meta,
                effectiveParams,
                DataApiCallLog.STATUS_FAILED,
                e.getStatus(),
                e.getMessage(),
                elapsedMs(startNanos),
                null
            );
            throw e;
        } catch (Exception e) {
            callLogService.record(
                api,
                code,
                meta,
                effectiveParams,
                DataApiCallLog.STATUS_FAILED,
                500,
                errorMessage(e),
                elapsedMs(startNanos),
                null
            );
            throw e;
        }
    }

    /**
     * 调试当前编辑中的服务配置。
     *
     * <p>与正式调用使用同一执行链路，但不要求服务已保存、不检查启用状态，也不会写入调用日志。
     * 「已有 API」来源会额外返回上游 HTTP 状态、响应头和原始响应体，便于排查请求配置与
     * JSONPath 提取路径。</p>
     *
     * @param api    当前编辑中的服务配置。
     * @param params 调试参数。
     * @return 统一返回体，执行失败时通过 {@code code/message} 返回，HTTP 状态固定为 200。
     */
    public Map<String, Object> debugInvoke(DataApiDTO api, Map<String, Object> params) {
        long startNanos = System.nanoTime();
        Map<String, Object> result;
        try {
            dataApiService.validateSourceConfig(api);
            result = doInvokeApi(api, params == null ? Map.of() : params, true);
        } catch (DataApiAccessException e) {
            result = debugError(e.getStatus(), e.getMessage(), null);
        } catch (IllegalArgumentException e) {
            result = debugError(400, e.getMessage(), null);
        } catch (Exception e) {
            LOG.error("Failed to debug data api: {}", api == null ? null : api.getCode(), e);
            result = debugError(500, "调试失败：" + errorMessage(e), null);
        }
        result.put("durationMs", elapsedMs(startNanos));
        return result;
    }

    private Map<String, Object> doInvokeApi(DataApiDTO api, Map<String, Object> params) {
        return doInvokeApi(api, params, false);
    }

    private Map<String, Object> doInvokeApi(DataApiDTO api, Map<String, Object> params, boolean debug) {
        if (DataApi.SOURCE_TYPE_API.equals(api.getSourceType())) {
            return invokeFromApi(api, params, debug);
        }
        if (DataApi.SOURCE_TYPE_DATASET.equals(api.getSourceType())) {
            return invokeFromDataset(api, params);
        }

        DataSourceDTO dataSource = dataSourceService
            .findOne(api.getDataSourceId())
            .orElseThrow(() -> new DataApiAccessException(500, "服务绑定的数据源不存在"));

        DatasourceInfo datasourceInfo = DataSourceQueryService.toDatasourceInfo(dataSource);
        if (DataApi.SOURCE_TYPE_TABLE.equals(api.getSourceType())) {
            return invokeFromTable(api, datasourceInfo, params);
        }
        return invokeFromSql(api, datasourceInfo, params);
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0, (System.nanoTime() - startNanos) / 1_000_000);
    }

    private static Long resultRows(Map<String, Object> result) {
        if (result == null) {
            return null;
        }
        Object total = result.get("total");
        if (total instanceof Number number) {
            return number.longValue();
        }
        Object data = result.get("data");
        if (data instanceof java.util.Collection<?> collection) {
            return (long) collection.size();
        }
        return null;
    }

    private static String errorMessage(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return message.length() > 2000 ? message.substring(0, 2000) + "..." : message;
    }

    /**
     * 提取模板中引用的参数名，支持 {@code ${param}} 与 {@code #{param}} 两种占位符。
     *
     * <p>SQL 语句与 API 配置（URL / 请求头 / 请求体）共用同一套占位符语法，
     * 因此管理类工具可以据此告诉 Agent「调这个服务需要传哪些参数」。</p>
     *
     * @param templates 待扫描的模板文本，允许为 {@code null}。
     * @return 去重后按首次出现顺序排列的参数名。
     */
    public static List<String> extractParameterNames(String... templates) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (templates != null) {
            for (String template : templates) {
                for (SqlPlaceholder placeholder : extractSqlPlaceholders(template)) {
                    names.add(placeholder.name());
                }
            }
        }
        return new ArrayList<>(names);
    }

    /**
     * 按出现顺序提取模板中的 SQL 占位符定义（含占位符类型），允许重复。
     *
     * @param template 待扫描的模板文本，允许为 {@code null}。
     * @return 占位符定义列表。
     */
    public static List<SqlPlaceholder> extractSqlPlaceholders(String template) {
        List<SqlPlaceholder> placeholders = new ArrayList<>();
        if (template == null || template.isEmpty()) {
            return placeholders;
        }
        Matcher matcher = SQL_PLACEHOLDER_PATTERN.matcher(template);
        while (matcher.find()) {
            if (matcher.group(1) != null) {
                placeholders.add(new SqlPlaceholder(matcher.group(1), false));
            } else {
                placeholders.add(new SqlPlaceholder(matcher.group(2), true));
            }
        }
        return placeholders;
    }

    // ------------------------------------------------------------------ table

    private Map<String, Object> invokeFromTable(DataApiDTO api, DatasourceInfo datasourceInfo, Map<String, Object> params) {
        String schema = api.getSchemaName();
        String table = api.getTableName();
        try (Connection connection = DBUtils.getConnection(datasourceInfo)) {
            String dbType = resolveDbType(datasourceInfo);
            TableMeta tableMeta = DBUtils.getTableMetaData(connection, schema, table);
            Map<String, ColumnMeta> columnMap = new LinkedHashMap<>();
            for (ColumnMeta column : tableMeta.columns()) {
                columnMap.put(column.getName(), column);
            }

            String qualifiedTable = qualifyTable(dbType, schema, table);
            List<String> conditions = new ArrayList<>();
            List<Object> bindValues = new ArrayList<>();

            for (Map.Entry<String, Object> entry : params.entrySet()) {
                String paramName = entry.getKey();
                if (paramName == null || isReservedTableParam(paramName)) {
                    continue;
                }
                ColumnMeta column = columnMap.get(paramName);
                if (column == null) {
                    continue;
                }
                String rawValue = toStringValue(entry.getValue());
                if (rawValue == null || rawValue.isEmpty()) {
                    continue;
                }
                conditions.add(quoteIdent(dbType, column.getName()) + " = ?");
                bindValues.add(convertByColumnType(column, rawValue));
            }

            int pageNum = parsePositiveInt(toStringValue(params.get("pageNum")), 1);
            int pageSize = Math.min(Math.max(parsePositiveInt(toStringValue(params.get("pageSize")), DEFAULT_PAGE_SIZE), 1), MAX_PAGE_SIZE);
            long maxOffset = Integer.MAX_VALUE - pageSize;
            if (((long) pageNum - 1) * pageSize > maxOffset) {
                pageNum = (int) (maxOffset / pageSize) + 1;
            }
            int offset = (pageNum - 1) * pageSize;

            String where = conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);

            long total = 0;
            try (
                PreparedStatement countStmt = connection.prepareStatement("SELECT COUNT(*) FROM " + qualifiedTable + where);
            ) {
                bindParameters(countStmt, bindValues);
                try (ResultSet rs = countStmt.executeQuery()) {
                    if (rs.next()) {
                        total = rs.getLong(1);
                    }
                }
            }

            String projection = buildSelectProjection(dbType, api.getSelectedColumns());
            String baseSelect = "SELECT " + projection + " FROM " + qualifiedTable + where;
            String pageSql = buildPagedSelect(dbType, baseSelect, pageSize, offset);
            List<Object> pageParams = new ArrayList<>(bindValues);
            if (isOracle(dbType)) {
                pageParams.add((long) pageNum * pageSize);
                pageParams.add((long) offset);
            } else {
                pageParams.add(pageSize);
                pageParams.add(offset);
            }

            Map<String, Object> readResult;
            try (
                PreparedStatement dataStmt = connection.prepareStatement(pageSql);
            ) {
                bindParameters(dataStmt, pageParams);
                try (ResultSet rs = dataStmt.executeQuery()) {
                    readResult = readResultSet(rs, MAX_PAGE_SIZE);
                }
            }

            return buildSuccess(readResult, total, pageNum, pageSize);
        } catch (SQLException e) {
            LOG.error("Failed to execute table data api {} ({}).{}", api.getCode(), schema, table, e);
            throw new DataApiAccessException(500, "服务执行失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------- sql

    /**
     * 执行自定义 SQL 数据服务。
     *
     * <p>SQL 中的 {@code ${param}} 占位符会被替换为 JDBC 预编译参数；调用方未传该参数，
     * 或传入空值时，按 SQL {@code NULL} 绑定，而不是报错，便于 {@code param IS NULL}、
     * {@code COALESCE(param, ...)} 等写法在缺参时继续执行。</p>
     *
     * <p>{@code #{param}} 占位符不做预编译，调用方传入的值会原样替换为 SQL 文本
     * （适用于表名等无法用 JDBC 参数绑定的位置）；未传或空值时替换为空文本。</p>
     *
     * <p>默认按 {@code pageNum}/{@code pageSize} 分页执行，SQL 会被包裹一层子查询后追加分页条件，
     * 同时查询总行数并随响应返回。</p>
     */
    private Map<String, Object> invokeFromSql(DataApiDTO api, DatasourceInfo datasourceInfo, Map<String, Object> params) {
        RenderedSql rendered = renderSql(api.getSqlText(), params);

        List<Object> bindValues = new ArrayList<>();
        for (String name : rendered.bindParameterNames()) {
            Object value = params.get(name);
            if (value == null || toStringValue(value).isEmpty()) {
                // 未传参（或传空值）时以 SQL NULL 绑定，交由 SQL 自身的逻辑处理。
                bindValues.add(null);
            } else {
                bindValues.add(toBindableValue(value));
            }
        }

        int pageNum = parsePositiveInt(toStringValue(params.get("pageNum")), 1);
        int pageSize = Math.min(
            Math.max(parsePositiveInt(toStringValue(params.get("pageSize")), DEFAULT_SQL_PAGE_SIZE), 1),
            MAX_SQL_ROWS
        );
        long maxOffset = Integer.MAX_VALUE - pageSize;
        if ((long) (pageNum - 1) * pageSize > maxOffset) {
            pageNum = (int) (maxOffset / pageSize) + 1;
        }
        int offset = (pageNum - 1) * pageSize;

        String sql = stripTrailingSemicolon(rendered.sql());
        try (Connection connection = DBUtils.getConnection(datasourceInfo)) {
            String dbType = resolveDbType(datasourceInfo);

            long total = 0;
            try (
                PreparedStatement countStmt = connection.prepareStatement("SELECT COUNT(*) FROM (" + sql + ") __datay_count");
            ) {
                bindParameters(countStmt, bindValues);
                try (ResultSet rs = countStmt.executeQuery()) {
                    if (rs.next()) {
                        total = rs.getLong(1);
                    }
                }
            }

            String baseSelect = "SELECT * FROM (" + sql + ") __datay_page";
            String pageSql = buildPagedSelect(dbType, baseSelect, pageSize, offset);
            List<Object> pageParams = new ArrayList<>(bindValues);
            if (isOracle(dbType)) {
                pageParams.add((long) pageNum * pageSize);
                pageParams.add((long) offset);
            } else {
                pageParams.add(pageSize);
                pageParams.add(offset);
            }

            Map<String, Object> readResult;
            try (PreparedStatement stmt = connection.prepareStatement(pageSql)) {
                bindParameters(stmt, pageParams);
                try (ResultSet rs = stmt.executeQuery()) {
                    readResult = readResultSet(rs, MAX_SQL_ROWS);
                }
            }
            return buildSuccess(readResult, total, pageNum, pageSize);
        } catch (SQLException e) {
            LOG.error("Failed to execute sql data api {}: {}", api.getCode(), sql, e);
            throw new DataApiAccessException(500, "服务执行失败：" + e.getMessage());
        }
    }

    /**
     * 渲染自定义 SQL 模板：{@code ${param}} 转为 JDBC {@code ?} 占位符并记录参数名，
     * {@code #{param}} 用调用参数值原样文本替换（未传或空值替换为空文本）。
     */
    static RenderedSql renderSql(String template, Map<String, Object> params) {
        String originalSql = template == null ? "" : template;
        Map<String, Object> actualParams = params == null ? Map.of() : params;
        List<String> bindParameterNames = new ArrayList<>();
        StringBuilder parsedSql = new StringBuilder();
        Matcher matcher = SQL_PLACEHOLDER_PATTERN.matcher(originalSql);
        int lastEnd = 0;
        while (matcher.find()) {
            parsedSql.append(originalSql, lastEnd, matcher.start());
            if (matcher.group(1) != null) {
                bindParameterNames.add(matcher.group(1));
                parsedSql.append("?");
            } else {
                String value = toStringValue(actualParams.get(matcher.group(2)));
                parsedSql.append(value == null ? "" : value);
            }
            lastEnd = matcher.end();
        }
        parsedSql.append(originalSql.substring(lastEnd));
        return new RenderedSql(parsedSql.toString(), bindParameterNames);
    }

    private static String stripTrailingSemicolon(String sql) {
        if (sql == null) {
            return "";
        }
        String result = sql.trim();
        while (result.endsWith(";")) {
            result = result.substring(0, result.length() - 1).trim();
        }
        return result;
    }

    // --------------------------------------------------------------- dataset

    /**
     * 执行已发布的分析数据集。
     *
     * <p>数据集定义在每次调用时读取最新版本；SQL 数据集的 {@code ${param}} 参数必须全部传入，
     * 指标数据集可通过 start/end 覆盖时间范围。分页参数与表来源保持一致。</p>
     */
    private Map<String, Object> invokeFromDataset(DataApiDTO api, Map<String, Object> params) {
        String datasetId = api.getDatasetId();
        if (datasetId == null || datasetId.isBlank()) {
            throw new DataApiAccessException(500, "服务未绑定分析数据集");
        }
        AnalysisDatasetDTO dataset = analysisDatasetService
            .findOne(datasetId)
            .orElseThrow(() -> new DataApiAccessException(404, "数据集不存在或未发布：" + datasetId));
        if (!AnalysisDataset.STATUS_ENABLED.equals(dataset.getStatus())) {
            throw new DataApiAccessException(404, "数据集已停用：" + dataset.getName());
        }

        int pageNum = parsePositiveInt(toStringValue(params.get("pageNum")), 1);
        int pageSize = Math.min(Math.max(parsePositiveInt(toStringValue(params.get("pageSize")), 1000), 1), 10000);
        long maxOffset = Integer.MAX_VALUE - pageSize;
        if ((long) (pageNum - 1) * pageSize > maxOffset) {
            pageNum = (int) (maxOffset / pageSize) + 1;
        }

        try {
            Map<String, Object> readResult = analysisDatasetService.executeForApi(datasetId, params, pageNum, pageSize);
            long total = readResult.get("rows") instanceof List<?> rows ? rows.size() : 0;
            return buildSuccess(readResult, total, pageNum, pageSize);
        } catch (IllegalArgumentException e) {
            throw new DataApiAccessException(400, e.getMessage());
        } catch (SQLException e) {
            LOG.error("Failed to execute dataset data api {} ({}): {}", api.getCode(), datasetId, e.getMessage(), e);
            throw new DataApiAccessException(500, "服务执行失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------- api

    /**
     * 代理调用已注册的 HTTP API。
     *
     * <p>支持三种前置处理方式：不启用；调用前置接口获取 Token；执行 JavaScript 脚本。
     * URL、请求头、请求体中均可使用 {@code ${param}} 占位符，调用方同名参数会在转发前替换；
     * 前置接口获取到的 Token 以 {@code ${token}} 引用，脚本返回的对象则整体合并进参数上下文。</p>
     */
    private Map<String, Object> invokeFromApi(DataApiDTO api, Map<String, Object> params, boolean debug) {
        JSONObject config = parseApiConfig(api.getApiConfig());
        String url = config.getString("url");
        if (url == null || url.isBlank()) {
            throw new DataApiAccessException(500, "API 服务未配置请求地址");
        }

        Map<String, Object> context = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            if ("access_token".equals(entry.getKey())) {
                continue;
            }
            String value = toStringValue(entry.getValue());
            if (value != null) {
                context.put(entry.getKey(), value);
            }
        }

        String body = config.getString("body");
        String method = normalizeHttpMethod(config.getString("method"), body);
        JSONObject headers = new JSONObject();
        JSONObject configuredHeaders = config.getJSONObject("headers");
        if (configuredHeaders != null) {
            headers.putAll(configuredHeaders);
        }

        int timeout = clampTimeout(config.getIntValue("timeout", DEFAULT_HTTP_TIMEOUT));
        boolean sslVerify = config.getBooleanValue("sslVerify", true);

        JSONObject preProcess = config.getJSONObject("preProcess");
        Map<String, Object> preProcessDebug = null;
        if (preProcess != null && preProcess.getBooleanValue("enabled", false)) {
            String preProcessType = preProcess.getString("type");
            if ("script".equalsIgnoreCase(preProcessType)) {
                long preProcessStartNanos = System.nanoTime();
                Map<String, Object> scriptOutput = scriptPreProcessService.execute(
                    preProcess.getString("script"),
                    context
                );
                context.putAll(scriptOutput);
                if (debug) {
                    preProcessDebug = new LinkedHashMap<>();
                    preProcessDebug.put("type", "script");
                    preProcessDebug.put("output", scriptOutput);
                    preProcessDebug.put("durationMs", elapsedMs(preProcessStartNanos));
                }
            } else {
                context.put("token", resolvePreProcessToken(api, preProcess, context, !debug, sslVerify));
            }
        }

        url = substitutePlaceholders(url, context, "请求地址");
        body = substitutePlaceholders(body, context, "请求体");
        headers = substituteHeaders(headers, context);

        long upstreamStartNanos = System.nanoTime();
        HttpResponse<String> response = sendHttpRequest(method, url, headers, body, timeout, sslVerify);
        Map<String, Object> upstream = debug
            ? buildUpstreamInfo(response, elapsedMs(upstreamStartNanos))
            : null;
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String message = "上游接口调用失败（HTTP " + response.statusCode() + "）：" + truncate(response.body());
            if (!debug) {
                throw new DataApiAccessException(502, message);
            }
            return debugError(502, message, upstream, preProcessDebug);
        }
        try {
            Map<String, Object> result = buildApiResult(response.body(), config.getString("jsonPath"));
            if (debug) {
                result.put("upstream", upstream);
                if (preProcessDebug != null) {
                    result.put("preProcess", preProcessDebug);
                }
            }
            return result;
        } catch (DataApiAccessException e) {
            if (!debug) {
                throw e;
            }
            return debugError(e.getStatus(), e.getMessage(), upstream, preProcessDebug);
        }
    }

    private String resolvePreProcessToken(
        DataApiDTO api,
        JSONObject preProcess,
        Map<String, Object> context,
        boolean useCache,
        boolean mainSslVerify
    ) {
        int ttlSeconds = useCache ? Math.max(0, preProcess.getIntValue("cacheTtlSeconds", 0)) : 0;
        String cacheKey = api.getId() + "|" + preProcess.toJSONString();
        if (ttlSeconds > 0) {
            CachedToken cached = tokenCache.get(cacheKey);
            if (cached != null && cached.expireAt() > System.currentTimeMillis()) {
                return cached.value();
            }
        }

        String url = preProcess.getString("url");
        if (url == null || url.isBlank()) {
            throw new DataApiAccessException(500, "前置处理未配置请求地址");
        }
        String body = preProcess.getString("body");
        String method = normalizeHttpMethod(preProcess.getString("method"), body);
        JSONObject headers = new JSONObject();
        JSONObject configuredHeaders = preProcess.getJSONObject("headers");
        if (configuredHeaders != null) {
            headers.putAll(configuredHeaders);
        }

        String resolvedUrl = substitutePlaceholders(url, context, "前置请求地址");
        String resolvedBody = substitutePlaceholders(body, context, "前置请求体");
        JSONObject resolvedHeaders = substituteHeaders(headers, context);

        int timeout = clampTimeout(preProcess.getIntValue("timeout", DEFAULT_HTTP_TIMEOUT));
        // 前置取 Token 同样受主请求的 SSL 证书校验配置影响；旧配置单独关闭过前置校验证书时继续生效。
        boolean sslVerify = mainSslVerify && preProcess.getBooleanValue("sslVerify", true);

        HttpResponse<String> response = sendHttpRequest(method, resolvedUrl, resolvedHeaders, resolvedBody, timeout, sslVerify);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new DataApiAccessException(
                502,
                "前置接口调用失败（HTTP " + response.statusCode() + "）：" + truncate(response.body())
            );
        }

        String token = extractToken(response.body(), preProcess.getString("tokenPath"));
        if (token == null || token.isBlank()) {
            throw new DataApiAccessException(502, "未能从前置接口响应中提取 Token");
        }
        if (ttlSeconds > 0) {
            tokenCache.put(cacheKey, new CachedToken(token, System.currentTimeMillis() + ttlSeconds * 1000L));
        }
        return token;
    }

    private static String extractToken(String responseBody, String tokenPath) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        if (tokenPath == null || tokenPath.isBlank()) {
            return responseBody.trim();
        }
        try {
            Object value = JSONPath.eval(JSON.parse(responseBody), tokenPath);
            return value == null ? null : String.valueOf(value);
        } catch (Exception e) {
            throw new DataApiAccessException(502, "Token 提取路径无效：" + tokenPath);
        }
    }

    private HttpResponse<String> sendHttpRequest(
        String method,
        String url,
        JSONObject headers,
        String body,
        int timeout,
        boolean sslVerify
    ) {
        validateHttpUrl(url);
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder().uri(URI.create(url)).timeout(Duration.ofMillis(timeout));
            if (headers != null) {
                for (Map.Entry<String, Object> entry : headers.entrySet()) {
                    String name = entry.getKey();
                    Object value = entry.getValue();
                    if (name == null || value == null || RESTRICTED_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    builder.header(name, String.valueOf(value));
                }
            }
            HttpRequest.BodyPublisher publisher = (body == null || body.isEmpty())
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8);
            builder.method(method, publisher);
            HttpClient client = buildHttpClient(timeout, sslVerify);
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (DataApiAccessException e) {
            throw e;
        } catch (Exception e) {
            LOG.error("Failed to call registered api: {} {}", method, url, e);
            throw new DataApiAccessException(502, "调用上游接口失败：" + e.getMessage());
        }
    }

    private static HttpClient buildHttpClient(int timeout, boolean sslVerify) {
        HttpClient.Builder builder = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(Math.min(timeout, 30000)))
            .followRedirects(HttpClient.Redirect.NORMAL);
        if (!sslVerify) {
            SSLParameters sslParameters = new SSLParameters();
            sslParameters.setEndpointIdentificationAlgorithm("");
            builder.sslContext(trustAllSslContext()).sslParameters(sslParameters);
        }
        return builder.build();
    }

    private static SSLContext trustAllSslContext() {
        try {
            TrustManager[] trustAll = new TrustManager[] {
                new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {
                        // 信任所有客户端证书
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType) {
                        // 信任所有服务端证书
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                },
            };
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, trustAll, new SecureRandom());
            return sslContext;
        } catch (Exception e) {
            throw new DataApiAccessException(500, "初始化 HTTPS 上下文失败：" + e.getMessage());
        }
    }

    private static void validateHttpUrl(String url) {
        if (url == null || url.isBlank()) {
            throw new DataApiAccessException(500, "API 服务未配置请求地址");
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new DataApiAccessException(400, "非法的 API 地址：" + url);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new DataApiAccessException(400, "仅支持 http/https 协议的 API 地址");
        }
    }

    private static Map<String, Object> buildApiResult(String responseBody, String jsonPath) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", 0);
        result.put("message", "success");

        boolean hasPath = jsonPath != null && !jsonPath.isBlank();
        List<String> columns = new ArrayList<>();
        Object data = null;
        long total = 0;

        Object root = null;
        boolean parsedJson = false;
        if (responseBody != null && !responseBody.isBlank()) {
            try {
                root = JSON.parse(responseBody);
                parsedJson = true;
            } catch (Exception e) {
                if (hasPath) {
                    throw new DataApiAccessException(502, "响应内容不是合法 JSON，无法按路径提取数据");
                }
                data = responseBody;
                total = 1;
            }
        }

        if (parsedJson) {
            Object value = root;
            if (hasPath) {
                try {
                    value = JSONPath.eval(root, jsonPath);
                } catch (Exception e) {
                    throw new DataApiAccessException(502, "数据提取路径无效：" + jsonPath);
                }
                if (value == null) {
                    throw new DataApiAccessException(502, "数据提取路径未匹配到数据：" + jsonPath);
                }
            }
            data = value;
            if (value instanceof JSONArray array) {
                total = array.size();
                if (!array.isEmpty() && array.get(0) instanceof JSONObject first) {
                    columns.addAll(first.keySet());
                }
            } else if (value instanceof JSONObject object) {
                total = 1;
                columns.addAll(object.keySet());
            } else {
                total = 1;
            }
        } else if (hasPath) {
            throw new DataApiAccessException(502, "响应内容为空，无法按路径提取数据");
        }

        result.put("data", data);
        result.put("columns", columns);
        result.put("total", total);
        return result;
    }

    private static JSONObject parseApiConfig(String apiConfig) {
        if (apiConfig == null || apiConfig.isBlank()) {
            throw new DataApiAccessException(500, "API 服务未配置");
        }
        try {
            return JSON.parseObject(apiConfig);
        } catch (Exception e) {
            throw new DataApiAccessException(500, "API 服务配置解析失败：" + e.getMessage());
        }
    }

    private static String substitutePlaceholders(String template, Map<String, Object> context, String label) {
        if (template == null || template.isEmpty()) {
            return template;
        }
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(template);
        StringBuilder builder = new StringBuilder();
        List<String> missing = new ArrayList<>();
        while (matcher.find()) {
            String name = matcher.group(1);
            Object value = context.get(name);
            if (value == null) {
                missing.add(name);
                matcher.appendReplacement(builder, Matcher.quoteReplacement(matcher.group(0)));
            } else {
                matcher.appendReplacement(builder, Matcher.quoteReplacement(placeholderValue(value)));
            }
        }
        matcher.appendTail(builder);
        if (!missing.isEmpty()) {
            throw new DataApiAccessException(400, label + "缺少参数：" + String.join(", ", missing));
        }
        return builder.toString();
    }

    private static String placeholderValue(Object value) {
        if (value instanceof Map || value instanceof Collection || value instanceof Object[]) {
            return JSON.toJSONString(value);
        }
        return String.valueOf(value);
    }

    private static JSONObject substituteHeaders(JSONObject headers, Map<String, Object> context) {
        JSONObject result = new JSONObject();
        if (headers == null) {
            return result;
        }
        for (Map.Entry<String, Object> entry : headers.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            Object value = entry.getValue();
            result.put(
                entry.getKey(),
                value == null ? null : substitutePlaceholders(String.valueOf(value), context, "请求头")
            );
        }
        return result;
    }

    private static String normalizeHttpMethod(String method, String body) {
        if (method == null || method.isBlank()) {
            return body == null || body.isBlank() ? "GET" : "POST";
        }
        return method.trim().toUpperCase(Locale.ROOT);
    }

    private static int clampTimeout(int timeout) {
        if (timeout <= 0) {
            return DEFAULT_HTTP_TIMEOUT;
        }
        return Math.min(timeout, MAX_HTTP_TIMEOUT);
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 500 ? value.substring(0, 500) + "..." : value;
    }

    /**
     * 构造调试错误返回体；HTTP 状态由控制器统一返回 200，错误码放在 {@code code} 中。
     */
    private static Map<String, Object> debugError(int code, String message, Map<String, Object> upstream) {
        return debugError(code, message, upstream, null);
    }

    private static Map<String, Object> debugError(
        int code,
        String message,
        Map<String, Object> upstream,
        Map<String, Object> preProcess
    ) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", code);
        result.put("message", message == null || message.isBlank() ? "调试失败" : message);
        result.put("data", null);
        result.put("columns", List.of());
        result.put("total", 0);
        if (upstream != null) {
            result.put("upstream", upstream);
        }
        if (preProcess != null) {
            result.put("preProcess", preProcess);
        }
        return result;
    }

    /**
     * 把上游响应转换为调试信息，完整回显响应体，敏感响应头做脱敏处理。
     */
    private static Map<String, Object> buildUpstreamInfo(HttpResponse<String> response, long durationMs) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("status", response.statusCode());

        Map<String, Object> headers = new LinkedHashMap<>();
        response
            .headers()
            .map()
            .forEach((name, values) -> {
                String key = name == null ? "" : name;
                if (SENSITIVE_RESPONSE_HEADERS.contains(key.toLowerCase(Locale.ROOT))) {
                    headers.put(key, List.of("***"));
                } else {
                    headers.put(key, values);
                }
            });
        info.put("headers", headers);

        info.put("body", response.body());
        info.put("durationMs", durationMs);
        return info;
    }

    /** 缓存的前置处理 Token。 */
    private record CachedToken(String value, long expireAt) {}

    private void assertReadOnlySql(String sql) {
        if (sql == null || sql.trim().isEmpty()) {
            throw new DataApiAccessException(400, "自定义 SQL 不能为空");
        }
        String trimmed = sql.trim();
        Matcher keywordMatcher = FIRST_KEYWORD.matcher(trimmed);
        String firstWord = keywordMatcher.find() ? keywordMatcher.group(1).toUpperCase() : "";
        boolean readableFirstKeyword =
            firstWord.equals("SELECT") ||
            firstWord.equals("WITH") ||
            firstWord.equals("SHOW") ||
            firstWord.equals("EXPLAIN") ||
            firstWord.equals("DESC") ||
            firstWord.equals("DESCRIBE");
        if (!readableFirstKeyword || DML_KEYWORD.matcher(trimmed).find()) {
            throw new DataApiAccessException(400, "自定义 SQL 仅支持 SELECT 等只读查询");
        }
    }

    // ---------------------------------------------------------------- helpers

    private Map<String, Object> buildSuccess(Map<String, Object> readResult, long total, int pageNum, int pageSize) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", 0);
        result.put("message", "success");
        result.put("data", readResult.get("rows"));
        result.put("columns", readResult.get("columns"));
        if (readResult.get("columnLabels") != null) {
            result.put("columnLabels", readResult.get("columnLabels"));
        }
        result.put("total", total);
        if (pageNum > 0) {
            result.put("pageNum", pageNum);
            result.put("pageSize", pageSize);
        }
        return result;
    }

    private Map<String, Object> readResultSet(ResultSet rs, int maxRows) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int columnCount = meta.getColumnCount();
        List<String> columns = new ArrayList<>();
        for (int i = 1; i <= columnCount; i++) {
            columns.add(meta.getColumnLabel(i));
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        int rowCount = 0;
        while (rs.next() && rowCount < maxRows) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= columnCount; i++) {
                row.put(meta.getColumnLabel(i), convertCell(rs.getObject(i)));
            }
            rows.add(row);
            rowCount++;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("columns", columns);
        result.put("rows", rows);
        return result;
    }

    private static Object convertCell(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.sql.Timestamp || value instanceof java.sql.Date || value instanceof java.sql.Time) {
            return value.toString();
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.doubleValue();
        }
        if (value instanceof byte[]) {
            return "[BLOB]";
        }
        if (value instanceof java.sql.Clob clob) {
            try {
                return clob.getSubString(1, (int) clob.length());
            } catch (SQLException e) {
                return null;
            }
        }
        if (value instanceof java.sql.Blob) {
            return "[BLOB]";
        }
        return value;
    }

    private static void bindParameters(PreparedStatement stmt, List<Object> values) throws SQLException {
        for (int i = 0; i < values.size(); i++) {
            stmt.setObject(i + 1, values.get(i));
        }
    }

    private static Object convertByColumnType(ColumnMeta column, String rawValue) {
        String type = column.getType() == null ? "" : column.getType().toUpperCase();
        if (type.contains("BOOL")) {
            return toBoolean(rawValue);
        }
        if (type.contains("INT") || type.contains("NUM") || type.contains("DEC") || type.contains("FLOAT") || type.contains("DOUBLE") || type.contains("REAL")) {
            try {
                if (
                    type.contains("FLOAT") ||
                    type.contains("DOUBLE") ||
                    type.contains("REAL") ||
                    type.contains("DEC") ||
                    type.contains("NUM")
                ) {
                    return Double.parseDouble(rawValue);
                }
                return Long.parseLong(rawValue);
            } catch (NumberFormatException e) {
                return rawValue;
            }
        }
        return rawValue;
    }

    private static Object toBindableValue(Object value) {
        if (value instanceof Number || value instanceof Boolean) {
            return value;
        }
        String text = toStringValue(value);
        if (text == null || text.isEmpty()) {
            return text;
        }
        if ("true".equalsIgnoreCase(text) || "false".equalsIgnoreCase(text)) {
            return Boolean.valueOf(text);
        }
        if (text.matches("-?\\d+")) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        if (text.matches("-?\\d+\\.\\d+([eE][+-]?\\d+)?")) {
            try {
                return Double.parseDouble(text);
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return text;
    }

    private static Boolean toBoolean(String value) {
        return "1".equals(value) || "true".equalsIgnoreCase(value) || "yes".equalsIgnoreCase(value);
    }

    private static String toStringValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof String[] array) {
            return array.length == 0 ? null : array[0];
        }
        return String.valueOf(value);
    }

    private static int parsePositiveInt(String value, int defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static boolean isReservedTableParam(String paramName) {
        return "pageNum".equals(paramName) || "pageSize".equals(paramName) || "access_token".equals(paramName);
    }

    /**
     * 根据服务配置生成表查询的字段投影。
     *
     * <p>未配置返回字段时使用 {@code *}，保持旧服务行为不变；配置了字段时按用户选择顺序
     * 引用字段名，字段是否存在交由数据库执行时判断，执行失败按普通 SQL 错误返回。</p>
     *
     * @param dbType          数据库类型，用于标识符引用。
     * @param selectedColumns 服务配置的返回字段。
     * @return SQL 查询字段列表。
     */
    static String buildSelectProjection(String dbType, List<String> selectedColumns) {
        if (selectedColumns == null || selectedColumns.isEmpty()) {
            return "*";
        }
        List<String> projection = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String selected : selectedColumns) {
            if (selected == null) {
                continue;
            }
            String column = selected.trim();
            if (column.isEmpty() || !seen.add(column)) {
                continue;
            }
            projection.add(quoteIdent(dbType, column));
        }
        return projection.isEmpty() ? "*" : String.join(", ", projection);
    }

    private static String buildPagedSelect(String dbType, String baseSelect, int pageSize, int offset) {
        if (isOracle(dbType)) {
            return "SELECT * FROM (SELECT t.*, ROWNUM rn FROM (" + baseSelect + ") t WHERE ROWNUM <= ?) WHERE rn > ?";
        }
        return baseSelect + " LIMIT ? OFFSET ?";
    }

    private static boolean isOracle(String dbType) {
        return "ORACLE".equals(dbType);
    }

    private static String resolveDbType(DatasourceInfo datasourceInfo) {
        String fromUrl = DBUtils.getDBType(datasourceInfo.getUrl());
        if (fromUrl != null && !fromUrl.isBlank()) {
            return fromUrl.toUpperCase();
        }
        return datasourceInfo.getType() == null ? "MYSQL" : datasourceInfo.getType().toUpperCase();
    }

    private static String qualifyTable(String dbType, String schema, String table) {
        String quotedTable = quoteIdent(dbType, table);
        if (schema != null && !schema.trim().isEmpty()) {
            return quoteIdent(dbType, schema.trim()) + "." + quotedTable;
        }
        return quotedTable;
    }

    private static String quoteIdent(String dbType, String ident) {
        if (ident == null) {
            return "";
        }
        if (
            "MYSQL".equals(dbType) ||
            "DORIS".equals(dbType) ||
            "CLICKHOUSE".equals(dbType) ||
            "TDENGINE".equals(dbType)
        ) {
            return "`" + ident.replace("`", "``") + "`";
        }
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }
}
