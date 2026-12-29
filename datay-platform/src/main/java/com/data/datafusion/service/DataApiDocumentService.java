package com.data.datafusion.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.datafusion.domain.AnalysisDataset;
import com.data.datafusion.domain.DataApi;
import com.data.datafusion.service.dto.AnalysisDatasetDTO;
import com.data.datafusion.service.dto.DataApiDTO;
import com.data.datafusion.service.dto.DataApiDocumentDTO;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 数据服务文档生成。
 *
 * <p>根据服务配置推导第三方对接所需的请求参数、返回字段与错误码，并渲染为 Markdown 或
 * OpenAPI 3.0 文档。生成过程只读取配置和数据源元数据，不执行服务自身的业务查询。</p>
 */
@Service
public class DataApiDocumentService {

    private static final Logger LOG = LoggerFactory.getLogger(DataApiDocumentService.class);

    private static final Pattern UNSAFE_FILE_NAME = Pattern.compile("[^A-Za-z0-9._-]");

    private static final List<DataApiDocumentDTO.ErrorCode> ERROR_CODES = List.of(
        new DataApiDocumentDTO.ErrorCode(400, "请求参数错误或服务配置不合法"),
        new DataApiDocumentDTO.ErrorCode(401, "访问令牌无效或缺失"),
        new DataApiDocumentDTO.ErrorCode(404, "服务不存在、未发布或已停用"),
        new DataApiDocumentDTO.ErrorCode(500, "服务配置错误或执行失败"),
        new DataApiDocumentDTO.ErrorCode(502, "上游接口调用失败")
    );

    private static final String AUTH_DESCRIPTION =
        "复用账号的 MCP Token，两种方式任选其一：① Header `Authorization: Bearer mcp_xxx`；② Query `access_token=mcp_xxx`。";

    private final DataApiService dataApiService;

    private final DataSourceService dataSourceService;

    private final AnalysisDatasetService analysisDatasetService;

    private final ObjectMapper objectMapper;

    public DataApiDocumentService(
        DataApiService dataApiService,
        DataSourceService dataSourceService,
        AnalysisDatasetService analysisDatasetService,
        ObjectMapper objectMapper
    ) {
        this.dataApiService = dataApiService;
        this.dataSourceService = dataSourceService;
        this.analysisDatasetService = analysisDatasetService;
        this.objectMapper = objectMapper;
    }

    /**
     * 生成数据服务文档文件。
     *
     * @param id      数据服务 ID
     * @param format  文档格式
     * @param baseUrl 当前站点访问地址
     * @return 文档文件；服务不存在时返回空
     */
    public Optional<DocumentFile> generate(String id, DocumentFormat format, String baseUrl) {
        return dataApiService
            .findOne(id)
            .map(api -> {
                DataApiDocumentDTO document = buildDocument(api, baseUrl);
                byte[] content = format == DocumentFormat.OPENAPI
                    ? renderOpenApi(document)
                    : renderMarkdown(document).getBytes(StandardCharsets.UTF_8);
                return new DocumentFile(fileName(api, format), contentType(format), content);
            });
    }

    /**
     * 根据服务配置构建文档模型。
     *
     * @param api     数据服务
     * @param baseUrl 当前站点访问地址
     * @return 文档模型
     */
    public DataApiDocumentDTO buildDocument(DataApiDTO api, String baseUrl) {
        DocumentParts parts = switch (sourceType(api)) {
            case DataApi.SOURCE_TYPE_TABLE -> buildTableParts(api);
            case DataApi.SOURCE_TYPE_DATASET -> buildDatasetParts(api);
            case DataApi.SOURCE_TYPE_API -> buildApiParts(api);
            default -> buildSqlParts(api);
        };
        List<DataApiDocumentDTO.Parameter> parameters = new ArrayList<>(parts.parameters());
        if (DataApi.SOURCE_TYPE_TABLE.equals(sourceType(api))) {
            appendPagination(parameters, "20", "1000");
        } else if (DataApi.SOURCE_TYPE_DATASET.equals(sourceType(api)) || DataApi.SOURCE_TYPE_SQL.equals(sourceType(api))) {
            appendPagination(parameters, "1000", "10000");
        }
        DataApiDocumentDTO document = new DataApiDocumentDTO(
            api.getName(),
            api.getCode(),
            api.getDescription(),
            api.getStatus(),
            sourceType(api),
            api.getDatasetType(),
            trimTrailingSlash(baseUrl),
            parameters,
            parts.responseFields(),
            ERROR_CODES,
            List.of(),
            parts.responseNote()
        );
        return new DataApiDocumentDTO(
            document.name(),
            document.code(),
            document.description(),
            document.status(),
            document.sourceType(),
            document.datasetType(),
            document.baseUrl(),
            document.parameters(),
            document.responseFields(),
            document.errorCodes(),
            buildExamples(document),
            document.responseNote()
        );
    }

    /**
     * 渲染 Markdown 文档。
     *
     * @param document 文档模型
     * @return Markdown 文本
     */
    public String renderMarkdown(DataApiDocumentDTO document) {
        StringBuilder markdown = new StringBuilder();
        markdown.append("# ").append(text(document.name())).append(" API 文档\n\n");
        markdown.append("> 服务编码：`").append(text(document.code())).append("`  \n");
        markdown.append("> 状态：").append("ENABLED".equals(document.status()) ? "启用" : "停用").append("  \n");
        markdown.append("> 来源：").append(sourceTypeLabel(document.sourceType())).append("\n\n");
        if (StringUtils.hasText(document.description())) {
            markdown.append(document.description().trim()).append("\n\n");
        }

        markdown.append("## 1. 请求信息\n\n");
        markdown.append("| 项目 | 内容 |\n| --- | --- |\n");
        markdown.append("| 请求地址 | `").append(serviceUrl(document)).append("` |\n");
        markdown.append("| 请求方法 | GET / POST |\n");
        markdown.append("| 鉴权方式 | ").append(AUTH_DESCRIPTION).append(" |\n");
        markdown.append("| 响应格式 | `application/json` |\n\n");

        markdown.append("## 2. 请求参数\n\n");
        if (document.parameters().isEmpty()) {
            markdown.append("无业务参数。\n\n");
        } else {
            markdown.append("| 参数 | 位置 | 类型 | 必填 | 说明 | 示例 |\n");
            markdown.append("| --- | --- | --- | --- | --- | --- |\n");
            for (DataApiDocumentDTO.Parameter parameter : document.parameters()) {
                markdown
                    .append("| `")
                    .append(cell(parameter.name()))
                    .append("` | ")
                    .append(cell(locationLabel(parameter.location())))
                    .append(" | ")
                    .append(cell(parameter.type()))
                    .append(" | ")
                    .append(parameter.required() ? "是" : "否")
                    .append(" | ")
                    .append(cell(parameter.description()))
                    .append(" | ")
                    .append(cell(parameter.example()))
                    .append(" |\n");
            }
            markdown.append("\n> POST 调用时可把参数放在 JSON Body 中，Query 参数也会被读取。\n\n");
        }

        markdown.append("## 3. 返回结果\n\n");
        if (StringUtils.hasText(document.responseNote())) {
            markdown.append(document.responseNote()).append("\n\n");
        }
        markdown.append("### 返回结构\n\n```json\n");
        markdown.append(responseExample(document)).append("\n```\n\n");
        if (!document.responseFields().isEmpty()) {
            markdown.append("### 返回字段\n\n");
            markdown.append("| 字段 | 类型 | 说明 |\n| --- | --- | --- |\n");
            for (DataApiDocumentDTO.Field field : document.responseFields()) {
                markdown
                    .append("| `")
                    .append(cell(field.name()))
                    .append("` | ")
                    .append(cell(field.type()))
                    .append(" | ")
                    .append(cell(field.description()))
                    .append(" |\n");
            }
            markdown.append("\n");
        }

        markdown.append("## 4. 错误码\n\n");
        markdown.append("| 错误码 | 说明 |\n| --- | --- |\n");
        for (DataApiDocumentDTO.ErrorCode errorCode : document.errorCodes()) {
            markdown.append("| ").append(errorCode.code()).append(" | ").append(cell(errorCode.meaning())).append(" |\n");
        }
        markdown.append("\n> 业务执行失败时响应体固定包含 `code`、`message`、`data`，`code` 为 0 表示成功。\n\n");

        markdown.append("## 5. 调用示例\n\n");
        for (DataApiDocumentDTO.Example example : document.examples()) {
            markdown.append("### ").append(example.title()).append("\n\n");
            markdown.append("```").append(example.language()).append("\n");
            markdown.append(example.content()).append("\n```\n\n");
        }
        return markdown.toString();
    }

    /**
     * 渲染 OpenAPI 3.0 文档。
     *
     * @param document 文档模型
     * @return OpenAPI JSON 字节
     */
    public byte[] renderOpenApi(DataApiDocumentDTO document) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("openapi", "3.0.3");
        root.put("info", openApiInfo(document));
        if (StringUtils.hasText(document.baseUrl())) {
            root.put("servers", List.of(Map.of("url", document.baseUrl())));
        }
        root.put(
            "tags",
            List.of(Map.of("name", sourceTypeLabel(document.sourceType()), "description", text(document.description())))
        );
        Map<String, Object> paths = new LinkedHashMap<>();
        Map<String, Object> pathItem = new LinkedHashMap<>();
        pathItem.put("get", openApiOperation(document, "GET"));
        pathItem.put("post", openApiOperation(document, "POST"));
        paths.put("/open-api/data/{code}", pathItem);
        root.put("paths", paths);
        root.put("components", openApiComponents());
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(root);
        } catch (Exception e) {
            throw new IllegalStateException("生成 OpenAPI 文档失败", e);
        }
    }

    private DocumentParts buildTableParts(DataApiDTO api) {
        Map<String, ColumnMeta> columns = loadTableColumns(api);
        List<DataApiDocumentDTO.Parameter> parameters = new ArrayList<>();
        List<DataApiDocumentDTO.Field> fields = new ArrayList<>();
        List<String> selectedColumns = normalizedColumns(api.getSelectedColumns());
        if (!columns.isEmpty()) {
            for (ColumnMeta column : columns.values()) {
                parameters.add(
                    new DataApiDocumentDTO.Parameter(
                        column.getName(),
                        "query",
                        column.getType(),
                        false,
                        tableFilterDescription(column),
                        ""
                    )
                );
            }
            if (selectedColumns.isEmpty()) {
                columns.values().forEach(column -> fields.add(toField(column)));
            } else {
                for (String selected : selectedColumns) {
                    ColumnMeta column = columns.get(selected);
                    fields.add(column == null ? new DataApiDocumentDTO.Field(selected, "string", "") : toField(column));
                }
            }
        } else {
            for (String selected : selectedColumns) {
                parameters.add(new DataApiDocumentDTO.Parameter(selected, "query", "string", false, "按该字段等值过滤", ""));
                fields.add(new DataApiDocumentDTO.Field(selected, "string", ""));
            }
        }
        String note = "`data` 为分页查询结果行数组，`columns` 为返回字段名；`pageSize` 默认 20，最大 1000。";
        return new DocumentParts(parameters, fields, note);
    }

    private DocumentParts buildSqlParts(DataApiDTO api) {
        List<DataApiDocumentDTO.Parameter> parameters = new ArrayList<>();
        for (DataApiExecuteService.SqlPlaceholder placeholder : new LinkedHashSet<>(
            DataApiExecuteService.extractSqlPlaceholders(api.getSqlText())
        )) {
            parameters.add(
                new DataApiDocumentDTO.Parameter(
                    placeholder.name(),
                    "query",
                    "string",
                    false,
                    sqlParameterDescription(placeholder),
                    ""
                )
            );
        }
        return new DocumentParts(
            parameters,
            List.of(),
            "`data` 为分页查询结果行数组，`columns` 为实际返回字段名；`pageSize` 默认 1000，最大 10000。"
        );
    }

    private DocumentParts buildDatasetParts(DataApiDTO api) {
        AnalysisDatasetDTO dataset = findDataset(api);
        String datasetType = dataset != null ? dataset.getType() : api.getDatasetType();
        List<DataApiDocumentDTO.Field> fields = dataset == null ? List.of() : parseDatasetFields(dataset.getFields());
        List<DataApiDocumentDTO.Parameter> parameters = new ArrayList<>();
        String note;
        if (AnalysisDataset.TYPE_SQL.equalsIgnoreCase(datasetType)) {
            for (String name : datasetSqlParameterNames(dataset)) {
                parameters.add(new DataApiDocumentDTO.Parameter(name, "query", "string", true, datasetParameterDescription(name), ""));
            }
            note = "`data` 为数据集查询结果行数组，`columns` 为返回字段名；`pageSize` 默认 1000，最大 10000。";
        } else {
            parameters.add(
                new DataApiDocumentDTO.Parameter("start", "query", "string", false, "覆盖指标数据集时间范围的开始时间", "2026-01-01")
            );
            parameters.add(
                new DataApiDocumentDTO.Parameter("end", "query", "string", false, "覆盖指标数据集时间范围的结束时间", "2026-12-31")
            );
            note = "指标数据集按保存的指标、维度与时间范围执行；`start` / `end` 可覆盖时间范围，`pageSize` 默认 1000，最大 10000。";
        }
        return new DocumentParts(parameters, fields, note);
    }

    private DocumentParts buildApiParts(DataApiDTO api) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        try {
            JSONObject config = JSON.parseObject(api.getApiConfig());
            if (config != null) {
                collectPlaceholders(names, config.getString("url"));
                collectPlaceholders(names, config.getString("body"));
                JSONObject headers = config.getJSONObject("headers");
                if (headers != null) {
                    collectPlaceholders(names, headers.toJSONString());
                }
                JSONObject preProcess = config.getJSONObject("preProcess");
                if (preProcess != null && preProcess.getBooleanValue("enabled", false)) {
                    collectPlaceholders(names, preProcess.getString("url"));
                    collectPlaceholders(names, preProcess.getString("body"));
                    JSONObject preHeaders = preProcess.getJSONObject("headers");
                    if (preHeaders != null) {
                        collectPlaceholders(names, preHeaders.toJSONString());
                    }
                }
            }
        } catch (Exception e) {
            LOG.warn("解析 API 服务配置失败，文档将只展示通用信息：{}", e.getMessage());
        }
        names.remove("token");
        List<DataApiDocumentDTO.Parameter> parameters = new ArrayList<>();
        for (String name : names) {
            parameters.add(
                new DataApiDocumentDTO.Parameter(name, "query", "string", true, "上游请求占位符 `${" + name + "}`，调用时需传入", "")
            );
        }
        return new DocumentParts(
            parameters,
            List.of(),
            "`data` 为上游接口按提取路径返回的数据，`columns` 为上游数据为对象或对象数组时的字段名。"
        );
    }

    private Map<String, ColumnMeta> loadTableColumns(DataApiDTO api) {
        if (!StringUtils.hasText(api.getDataSourceId()) || !StringUtils.hasText(api.getTableName())) {
            return Map.of();
        }
        Optional<DataSourceDTO> dataSource = dataSourceService.findOne(api.getDataSourceId());
        if (dataSource.isEmpty()) {
            return Map.of();
        }
        DatasourceInfo datasourceInfo = DataSourceQueryService.toDatasourceInfo(dataSource.get());
        try (Connection connection = DBUtils.getConnection(datasourceInfo)) {
            TableMeta tableMeta = DBUtils.getTableMetaData(connection, api.getSchemaName(), api.getTableName());
            Map<String, ColumnMeta> columns = new LinkedHashMap<>();
            if (tableMeta != null && tableMeta.columns() != null) {
                for (ColumnMeta column : tableMeta.columns()) {
                    if (column != null && StringUtils.hasText(column.getName())) {
                        columns.put(column.getName(), column);
                    }
                }
            }
            return columns;
        } catch (Exception e) {
            LOG.warn("读取数据表元数据失败，文档将回退为已配置字段：{}", e.getMessage());
            return Map.of();
        }
    }

    private AnalysisDatasetDTO findDataset(DataApiDTO api) {
        if (!StringUtils.hasText(api.getDatasetId())) {
            return null;
        }
        return analysisDatasetService.findOne(api.getDatasetId()).orElse(null);
    }

    private List<String> datasetSqlParameterNames(AnalysisDatasetDTO dataset) {
        if (dataset == null || !StringUtils.hasText(dataset.getDefinition())) {
            return List.of();
        }
        try {
            JSONObject definition = JSON.parseObject(dataset.getDefinition());
            LinkedHashSet<String> names = new LinkedHashSet<>();
            JSONArray rawParams = definition.getJSONArray("params");
            if (rawParams != null) {
                for (Object item : rawParams) {
                    String name = item instanceof JSONObject object ? object.getString("name") : String.valueOf(item);
                    if (StringUtils.hasText(name)) {
                        names.add(name.trim());
                    }
                }
            }
            if (names.isEmpty()) {
                names.addAll(DataApiExecuteService.extractParameterNames(definition.getString("sql")));
            }
            return new ArrayList<>(names);
        } catch (Exception e) {
            LOG.warn("解析数据集参数失败，文档将不展示数据集参数：{}", e.getMessage());
            return List.of();
        }
    }

    private List<DataApiDocumentDTO.Field> parseDatasetFields(String fieldsJson) {
        if (!StringUtils.hasText(fieldsJson)) {
            return List.of();
        }
        try {
            JSONObject fields = JSON.parseObject(fieldsJson);
            JSONArray columns = fields.getJSONArray("columns");
            if (columns == null) {
                return List.of();
            }
            List<DataApiDocumentDTO.Field> result = new ArrayList<>();
            for (Object item : columns) {
                if (!(item instanceof JSONObject column)) {
                    continue;
                }
                String name = column.getString("name");
                if (!StringUtils.hasText(name)) {
                    continue;
                }
                String description = column.getString("description");
                if (!StringUtils.hasText(description)) {
                    description = column.getString("label");
                }
                result.add(
                    new DataApiDocumentDTO.Field(name, column.getString("type"), StringUtils.hasText(description) ? description : "")
                );
            }
            return result;
        } catch (Exception e) {
            LOG.warn("解析数据集字段失败，文档将不展示返回字段：{}", e.getMessage());
            return List.of();
        }
    }

    private static void collectPlaceholders(Set<String> names, String template) {
        names.addAll(DataApiExecuteService.extractParameterNames(template));
    }

    private static void appendPagination(List<DataApiDocumentDTO.Parameter> parameters, String defaultSize, String maxSize) {
        Set<String> existing = new LinkedHashSet<>();
        parameters.forEach(parameter -> existing.add(parameter.name()));
        if (!existing.contains("pageNum")) {
            parameters.add(new DataApiDocumentDTO.Parameter("pageNum", "query", "integer", false, "页码，从 1 开始", "1"));
        }
        if (!existing.contains("pageSize")) {
            parameters.add(
                new DataApiDocumentDTO.Parameter(
                    "pageSize",
                    "query",
                    "integer",
                    false,
                    "每页条数，默认 " + defaultSize + "，最大 " + maxSize,
                    defaultSize
                )
            );
        }
    }

    private List<DataApiDocumentDTO.Example> buildExamples(DataApiDocumentDTO document) {
        String url = serviceUrl(document);
        List<String> queryPairs = exampleQueryPairs(document);
        String headerUrl = appendQuery(url, queryPairs, false);
        String queryTokenUrl = appendQuery(url, queryPairs, true);
        List<DataApiDocumentDTO.Example> examples = new ArrayList<>();
        examples.add(
            new DataApiDocumentDTO.Example(
                "curl（Header 鉴权，GET）",
                "bash",
                "curl \"" + headerUrl + "\" \\\n  -H \"Authorization: Bearer mcp_xxx\""
            )
        );
        examples.add(
            new DataApiDocumentDTO.Example("curl（Query 鉴权，GET）", "bash", "curl \"" + queryTokenUrl + "\"")
        );
        if (!document.parameters().isEmpty()) {
            examples.add(
                new DataApiDocumentDTO.Example(
                    "curl（Header 鉴权，POST JSON）",
                    "bash",
                    "curl -X POST \""
                        + url
                        + "\" \\\n  -H \"Authorization: Bearer mcp_xxx\" \\\n  -H \"Content-Type: application/json\" \\\n  -d '"
                        + exampleJson(document)
                        + "'"
                )
            );
        }
        return examples;
    }

    private List<String> exampleQueryPairs(DataApiDocumentDTO document) {
        List<String> pairs = new ArrayList<>();
        int businessParams = 0;
        for (DataApiDocumentDTO.Parameter parameter : document.parameters()) {
            if ("pageNum".equals(parameter.name()) || "pageSize".equals(parameter.name())) {
                continue;
            }
            if (businessParams >= 3) {
                break;
            }
            pairs.add(parameter.name() + "=" + exampleValue(parameter));
            businessParams++;
        }
        for (DataApiDocumentDTO.Parameter parameter : document.parameters()) {
            if ("pageNum".equals(parameter.name()) || "pageSize".equals(parameter.name())) {
                pairs.add(parameter.name() + "=" + exampleValue(parameter));
            }
        }
        return pairs;
    }

    private String exampleJson(DataApiDocumentDTO document) {
        Map<String, Object> body = new LinkedHashMap<>();
        int count = 0;
        for (DataApiDocumentDTO.Parameter parameter : document.parameters()) {
            if (count++ >= 5) {
                break;
            }
            body.put(parameter.name(), exampleValue(parameter));
        }
        try {
            return objectMapper.writeValueAsString(body).replace("\\", "\\\\").replace("'", "'\\''");
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String exampleValue(DataApiDocumentDTO.Parameter parameter) {
        return StringUtils.hasText(parameter.example()) ? parameter.example() : "value";
    }

    private static String appendQuery(String url, List<String> pairs, boolean includeToken) {
        List<String> allPairs = new ArrayList<>(pairs);
        if (includeToken) {
            allPairs.add("access_token=mcp_xxx");
        }
        if (allPairs.isEmpty()) {
            return url;
        }
        return url + "?" + String.join("&", allPairs);
    }

    private String responseExample(DataApiDocumentDTO document) {
        List<String> columnNames = new ArrayList<>();
        Map<String, Object> row = new LinkedHashMap<>();
        for (DataApiDocumentDTO.Field field : document.responseFields()) {
            if (columnNames.size() >= 5) {
                break;
            }
            columnNames.add(field.name());
            row.put(field.name(), "value");
        }
        if (columnNames.isEmpty()) {
            columnNames.add("field1");
            row.put("field1", "value");
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("code", 0);
        response.put("message", "success");
        response.put("data", List.of(row));
        response.put("columns", columnNames);
        response.put("total", 1);
        if (hasParameter(document, "pageNum")) {
            response.put("pageNum", 1);
        }
        if (hasParameter(document, "pageSize")) {
            response.put("pageSize", exampleInt(document, "pageSize", 20));
        }
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(response);
        } catch (Exception e) {
            return "{\"code\":0,\"message\":\"success\",\"data\":[],\"columns\":[]}";
        }
    }

    private Map<String, Object> openApiInfo(DataApiDocumentDTO document) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("title", text(document.name()) + " API");
        info.put("description", text(document.description()));
        info.put("version", "1.0.0");
        return info;
    }

    private Map<String, Object> openApiOperation(DataApiDocumentDTO document, String method) {
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("tags", List.of(sourceTypeLabel(document.sourceType())));
        operation.put("summary", text(document.name()) + " - " + method);
        operation.put("description", text(document.description()));
        operation.put("operationId", text(document.code()) + "_" + method.toLowerCase(Locale.ROOT));
        List<Map<String, Object>> parameters = new ArrayList<>();
        parameters.add(
            Map.of(
                "name",
                "code",
                "in",
                "path",
                "required",
                true,
                "description",
                "服务编码",
                "schema",
                Map.of("type", "string", "example", text(document.code()))
            )
        );
        if ("GET".equals(method)) {
            for (DataApiDocumentDTO.Parameter parameter : document.parameters()) {
                parameters.add(openApiParameter(parameter));
            }
        }
        operation.put("parameters", parameters);
        if ("POST".equals(method) && !document.parameters().isEmpty()) {
            operation.put("requestBody", openApiRequestBody(document));
        }
        operation.put("security", List.of(Map.of("bearerAuth", List.of()), Map.of("accessTokenAuth", List.of())));
        operation.put("responses", openApiResponses(document));
        return operation;
    }

    private Map<String, Object> openApiParameter(DataApiDocumentDTO.Parameter parameter) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", parameter.name());
        result.put("in", "query");
        result.put("required", parameter.required());
        result.put("description", parameter.description());
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", openApiType(parameter.type()));
        if (StringUtils.hasText(parameter.example())) {
            schema.put("example", parameter.example());
        }
        result.put("schema", schema);
        return result;
    }

    private Map<String, Object> openApiRequestBody(DataApiDocumentDTO document) {
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (DataApiDocumentDTO.Parameter parameter : document.parameters()) {
            Map<String, Object> property = new LinkedHashMap<>();
            property.put("type", openApiType(parameter.type()));
            property.put("description", parameter.description());
            properties.put(parameter.name(), property);
            if (parameter.required()) {
                required.add(parameter.name());
            }
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("required", false);
        body.put("content", Map.of("application/json", Map.of("schema", schema)));
        return body;
    }

    private Map<String, Object> openApiResponses(DataApiDocumentDTO document) {
        Map<String, Object> responses = new LinkedHashMap<>();
        responses.put("200", openApiResponse("调用结果；执行失败时 HTTP 状态可能非 200，业务错误码见响应体 code", "ApiResponse"));
        for (DataApiDocumentDTO.ErrorCode errorCode : document.errorCodes()) {
            responses.put(
                String.valueOf(errorCode.code()),
                openApiResponse(errorCode.meaning(), "ApiError")
            );
        }
        return responses;
    }

    private Map<String, Object> openApiResponse(String description, String schemaName) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("description", description);
        response.put(
            "content",
            Map.of("application/json", Map.of("schema", Map.of("$ref", "#/components/schemas/" + schemaName)))
        );
        return response;
    }

    private Map<String, Object> openApiComponents() {
        Map<String, Object> components = new LinkedHashMap<>();
        components.put(
            "securitySchemes",
            Map.of(
                "bearerAuth",
                Map.of("type", "http", "scheme", "bearer", "bearerFormat", "JWT", "description", "MCP Token"),
                "accessTokenAuth",
                Map.of("type", "apiKey", "in", "query", "name", "access_token", "description", "MCP Token")
            )
        );
        Map<String, Object> apiResponseProperties = new LinkedHashMap<>();
        apiResponseProperties.put("code", Map.of("type", "integer", "example", 0));
        apiResponseProperties.put("message", Map.of("type", "string", "example", "success"));
        apiResponseProperties.put("data", Map.of("description", "业务数据，可能是对象数组、单对象或标量"));
        apiResponseProperties.put("columns", Map.of("type", "array", "items", Map.of("type", "string")));
        apiResponseProperties.put("total", Map.of("type", "integer", "example", 1));
        apiResponseProperties.put("pageNum", Map.of("type", "integer", "example", 1));
        apiResponseProperties.put("pageSize", Map.of("type", "integer", "example", 20));
        Map<String, Object> apiResponse = new LinkedHashMap<>();
        apiResponse.put("type", "object");
        apiResponse.put("properties", apiResponseProperties);
        Map<String, Object> apiErrorProperties = new LinkedHashMap<>();
        apiErrorProperties.put("code", Map.of("type", "integer", "example", 400));
        apiErrorProperties.put("message", Map.of("type", "string", "example", "参数错误"));
        apiErrorProperties.put("data", Map.of("nullable", true));
        Map<String, Object> apiError = new LinkedHashMap<>();
        apiError.put("type", "object");
        apiError.put("properties", apiErrorProperties);
        components.put(
            "schemas",
            Map.of("ApiResponse", apiResponse, "ApiError", apiError)
        );
        return components;
    }

    private static String openApiType(String type) {
        String normalized = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if (normalized.contains("bool") || normalized.contains("bit")) {
            return "boolean";
        }
        if (normalized.contains("int")) {
            return "integer";
        }
        if (
            normalized.contains("decimal") ||
            normalized.contains("numeric") ||
            normalized.contains("number") ||
            normalized.contains("double") ||
            normalized.contains("float") ||
            normalized.contains("real")
        ) {
            return "number";
        }
        return "string";
    }

    private static boolean hasParameter(DataApiDocumentDTO document, String name) {
        return document.parameters().stream().anyMatch(parameter -> name.equals(parameter.name()));
    }

    private static int exampleInt(DataApiDocumentDTO document, String name, int defaultValue) {
        return document
            .parameters()
            .stream()
            .filter(parameter -> name.equals(parameter.name()))
            .map(parameter -> parameter.example())
            .filter(StringUtils::hasText)
            .map(value -> {
                try {
                    return Integer.parseInt(value.trim());
                } catch (NumberFormatException e) {
                    return defaultValue;
                }
            })
            .findFirst()
            .orElse(defaultValue);
    }

    private static DataApiDocumentDTO.Field toField(ColumnMeta column) {
        return new DataApiDocumentDTO.Field(column.getName(), column.getType(), text(column.getComment()));
    }

    private static String tableFilterDescription(ColumnMeta column) {
        return StringUtils.hasText(column.getComment())
            ? "按该字段等值过滤：" + column.getComment().trim()
            : "按该字段等值过滤";
    }

    private static String sqlParameterDescription(DataApiExecuteService.SqlPlaceholder placeholder) {
        if (placeholder.textReplacement()) {
            return "SQL 文本替换占位符 `#{" + placeholder.name() + "}`，原样替换为传入值，未传或空值时替换为空文本";
        }
        return "SQL 占位符 `${" + placeholder.name() + "}`，未传时按 SQL NULL 绑定";
    }

    private static String datasetParameterDescription(String name) {
        return "数据集 SQL 占位符 `${" + name + "}`，调用时必须传入";
    }

    private static List<String> normalizedColumns(List<String> selectedColumns) {
        if (selectedColumns == null || selectedColumns.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String column : selectedColumns) {
            if (StringUtils.hasText(column)) {
                result.add(column.trim());
            }
        }
        return new ArrayList<>(result);
    }

    private static String sourceType(DataApiDTO api) {
        return StringUtils.hasText(api.getSourceType()) ? api.getSourceType().trim().toUpperCase(Locale.ROOT) : "";
    }

    private static String sourceTypeLabel(String sourceType) {
        if (DataApi.SOURCE_TYPE_TABLE.equals(sourceType)) {
            return "数据表";
        }
        if (DataApi.SOURCE_TYPE_SQL.equals(sourceType)) {
            return "自定义 SQL";
        }
        if (DataApi.SOURCE_TYPE_DATASET.equals(sourceType)) {
            return "分析数据集";
        }
        if (DataApi.SOURCE_TYPE_API.equals(sourceType)) {
            return "已有 API";
        }
        return "数据服务";
    }

    private static String serviceUrl(DataApiDocumentDTO document) {
        return trimTrailingSlash(document.baseUrl()) + "/open-api/data/" + text(document.code());
    }

    private static String fileName(DataApiDTO api, DocumentFormat format) {
        String raw = StringUtils.hasText(api.getCode()) ? api.getCode() : api.getId();
        String safe = UNSAFE_FILE_NAME.matcher(raw == null ? "" : raw).replaceAll("_").replaceAll("^_+|_+$", "");
        if (!StringUtils.hasText(safe)) {
            safe = "data-api";
        }
        return safe + (format == DocumentFormat.OPENAPI ? "-openapi.json" : "-api.md");
    }

    private static String contentType(DocumentFormat format) {
        return format == DocumentFormat.OPENAPI ? "application/json;charset=UTF-8" : "text/markdown;charset=UTF-8";
    }

    private static String trimTrailingSlash(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        return value.replaceAll("/+$", "");
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static String cell(String value) {
        return text(value).replace("|", "\\|").replace("\r", " ").replace("\n", " ");
    }

    private static String locationLabel(String location) {
        return "query".equals(location) ? "Query" : text(location);
    }

    /**
     * 文档格式。
     */
    public enum DocumentFormat {
        MARKDOWN,
        OPENAPI;

        /**
         * 解析调用方传入的格式参数。
         *
         * @param value 格式参数
         * @return 文档格式
         */
        public static DocumentFormat from(String value) {
            if (!StringUtils.hasText(value) || "markdown".equalsIgnoreCase(value) || "md".equalsIgnoreCase(value)) {
                return MARKDOWN;
            }
            if ("openapi".equalsIgnoreCase(value) || "json".equalsIgnoreCase(value)) {
                return OPENAPI;
            }
            throw new IllegalArgumentException("不支持的文档格式：" + value + "，可选 markdown / openapi");
        }
    }

    /**
     * 生成的文档文件。
     *
     * @param fileName    文件名
     * @param contentType HTTP Content-Type
     * @param content     文件内容
     */
    public record DocumentFile(String fileName, String contentType, byte[] content) {}

    private record DocumentParts(
        List<DataApiDocumentDTO.Parameter> parameters,
        List<DataApiDocumentDTO.Field> responseFields,
        String responseNote
    ) {}
}
