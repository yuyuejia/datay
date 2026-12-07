package com.data.datasource.provider.milvus;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.data.datasource.DataSourceConnection;
import com.data.datasource.QueryResult;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.IndexMeta;
import com.data.metadata.TableMeta;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Milvus 的非 JDBC 连接实现，基于 Milvus RESTful API v2。
 *
 * <p>查询语句使用 JSON 信封：
 * <pre>{@code
 * // 标量查询
 * {"database":"default","collection":"docs","filter":"","outputFields":["id","text"],"limit":100}
 *
 * // 向量检索
 * {"collection":"docs","search":{"vectors":[[0.1,0.2]],"annsField":"embedding","limit":10}}
 * }</pre>
 *
 * <p>连接参数：{@code url} 可为 {@code http(s)://host:port}、{@code milvus://host:port}
 * 或仅 {@code host:port}；认证支持用户名/密码（拼接为 {@code username:password}）或
 * {@code extraParams.milvus.token}（API Key / 已编码 Token）。可选
 * {@code milvus.scheme}、{@code milvus.timeout_seconds}、{@code milvus.path_prefix}。
 *
 * <p>Milvus 大部分错误以 HTTP 200 + 非 0 {@code code} 返回，因此本实现同时检查
 * HTTP 状态码与响应体 {@code code}。
 */
public class MilvusConnection implements DataSourceConnection {

    private static final int DEFAULT_TIMEOUT_SECONDS = 30;
    private static final int DEFAULT_QUERY_LIMIT = 100;
    private static final int MAX_QUERY_WINDOW = 16384;

    private final String baseUrl;
    private final HttpClient httpClient;
    private final Duration timeout;
    private final String authorization;
    private final String defaultDatabase;

    /** collection 描述缓存，避免 ETL 每个批次重复 describe。 */
    private final Map<String, JSONObject> descriptionCache = new ConcurrentHashMap<>();

    public MilvusConnection(DatasourceInfo info) {
        Map<String, String> extra = info == null || info.getExtraParams() == null
            ? Collections.emptyMap()
            : info.getExtraParams();
        this.baseUrl = resolveBaseUrl(info, extra);
        this.timeout = Duration.ofSeconds(Math.max(1, parseInt(extra.get("milvus.timeout_seconds"), DEFAULT_TIMEOUT_SECONDS)));
        this.authorization = resolveAuthorization(info, extra);
        this.defaultDatabase = resolveDefaultDatabase(info, extra);
        this.httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    // ------------------------------------------------------------------ query

    @Override
    public QueryResult executeQuery(String statement, List<Object> params, int maxRows) throws Exception {
        if (statement == null || statement.trim().isEmpty()) {
            throw new IllegalArgumentException("Milvus 查询语句不能为空");
        }
        JSONObject envelope;
        try {
            envelope = JSONUtil.parseObj(statement.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("Milvus 查询语句必须是 JSON 信封，例如 {\"collection\":\"docs\",\"limit\":100}", e);
        }
        if (envelope == null) {
            throw new IllegalArgumentException("Milvus 查询语句不能为空");
        }

        Object searchNode = envelope.get("search");
        if (searchNode != null) {
            return search(envelope, searchNode, maxRows);
        }
        return scalarQuery(envelope, maxRows);
    }

    private QueryResult scalarQuery(JSONObject envelope, int maxRows) throws Exception {
        String c = firstNonBlank(str(envelope, "collection"), str(envelope, "collectionName"));
        if (c == null) {
            throw new IllegalArgumentException("Milvus 标量查询缺少 collection");
        }
        String database = resolveDatabase(firstNonBlank(str(envelope, "database"), str(envelope, "dbName")));
        String filter = str(envelope, "filter");
        List<String> outputFields = parseStringArray(envelope.get("outputFields"));
        if (outputFields.isEmpty()) {
            outputFields = List.of("*");
        }

        int offset = Math.max(0, intValue(envelope.get("offset"), 0));
        int limit = resolveLimit(envelope.get("limit"), maxRows, DEFAULT_QUERY_LIMIT);
        if (offset >= MAX_QUERY_WINDOW) {
            throw new IllegalArgumentException("Milvus 查询 offset 不能超过 " + MAX_QUERY_WINDOW);
        }
        limit = Math.min(limit, MAX_QUERY_WINDOW - offset);

        JSONObject body = new JSONObject();
        body.set("dbName", database);
        body.set("collectionName", c);
        body.set("filter", filter == null ? "" : filter);
        body.set("outputFields", outputFields);
        body.set("limit", limit);
        if (offset > 0) {
            body.set("offset", offset);
        }
        copyIfPresent(envelope, body, "consistencyLevel");
        copyIfPresent(envelope, body, "partitionNames");
        copyIfPresent(envelope, body, "orderByFields");
        copyIfPresent(envelope, body, "groupByFields");
        copyIfPresent(envelope, body, "exprParams");

        Object data = requestData("/v2/vectordb/entities/query", body);
        JSONArray rows = asArray(data);
        Set<String> columnSet = new LinkedHashSet<>();
        for (String field : outputFields) {
            if (!"*".equals(field)) {
                columnSet.add(field);
            }
        }
        List<Map<String, Object>> normalizedRows = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            if (maxRows > 0 && normalizedRows.size() >= maxRows) {
                break;
            }
            JSONObject entity = asObject(rows.get(i));
            if (entity == null) {
                continue;
            }
            columnSet.addAll(entity.keySet());
            normalizedRows.add(normalizeObject(entity));
        }
        if (columnSet.isEmpty()) {
            columnSet.addAll(outputFields);
        }
        return new QueryResult(new ArrayList<>(columnSet), normalizedRows, normalizedRows.size());
    }

    private QueryResult search(JSONObject envelope, Object searchNode, int maxRows) throws Exception {
        JSONObject search = asObject(searchNode);
        if (search == null) {
            throw new IllegalArgumentException("Milvus search 必须是 JSON 对象");
        }
        String c = firstNonBlank(str(envelope, "collection"), str(envelope, "collectionName"), str(search, "collection"));
        if (c == null) {
            throw new IllegalArgumentException("Milvus 向量检索缺少 collection");
        }
        String database = resolveDatabase(
            firstNonBlank(str(envelope, "database"), str(envelope, "dbName"), str(search, "database"))
        );
        String annsField = firstNonBlank(str(search, "annsField"), str(search, "anns_field"), str(envelope, "annsField"));
        if (annsField == null) {
            throw new IllegalArgumentException("Milvus 向量检索缺少 search.annsField");
        }

        Object vectorsNode = search.containsKey("vectors") ? search.get("vectors") : search.get("data");
        if (vectorsNode == null) {
            vectorsNode = envelope.get("vectors");
        }
        JSONArray vectors = normalizeVectors(vectorsNode);
        if (vectors == null || vectors.isEmpty()) {
            throw new IllegalArgumentException("Milvus 向量检索缺少 search.vectors");
        }

        int offset = Math.max(0, intValue(search.get("offset"), 0));
        int limit = resolveLimit(firstNonNull(search.get("limit"), envelope.get("limit")), maxRows, 10);
        if (offset >= MAX_QUERY_WINDOW) {
            throw new IllegalArgumentException("Milvus 检索 offset 不能超过 " + MAX_QUERY_WINDOW);
        }
        limit = Math.min(limit, MAX_QUERY_WINDOW - offset);

        List<String> outputFields = parseStringArray(search.get("outputFields"));
        if (outputFields.isEmpty()) {
            outputFields = parseStringArray(envelope.get("outputFields"));
        }
        if (outputFields.isEmpty()) {
            outputFields = List.of("*");
        }

        JSONObject body = new JSONObject();
        body.set("dbName", database);
        body.set("collectionName", c);
        body.set("data", vectors);
        body.set("annsField", annsField);
        body.set("filter", firstNonBlank(str(search, "filter"), str(envelope, "filter"), ""));
        body.set("outputFields", outputFields);
        body.set("limit", limit);
        if (offset > 0) {
            body.set("offset", offset);
        }
        copyIfPresent(search, body, "searchParams");
        copyIfPresent(search, body, "consistencyLevel");
        copyIfPresent(search, body, "partitionNames");
        copyIfPresent(search, body, "groupingField");

        Object metricType = search.get("metricType");
        if (metricType != null && body.get("searchParams") == null) {
            JSONObject searchParams = new JSONObject();
            searchParams.set("metricType", metricType);
            body.set("searchParams", searchParams);
        }

        Object data = requestData("/v2/vectordb/entities/search", body);
        JSONArray dataArray = asArray(data);
        boolean grouped = isGroupedHits(dataArray);
        int groupCount = grouped ? dataArray.size() : 1;

        Set<String> columnSet = new LinkedHashSet<>();
        if (grouped && groupCount > 1) {
            columnSet.add("queryIndex");
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int groupIndex = 0; groupIndex < groupCount; groupIndex++) {
            JSONArray hits = grouped ? asArray(dataArray.get(groupIndex)) : dataArray;
            for (int i = 0; i < hits.size(); i++) {
                if (maxRows > 0 && rows.size() >= maxRows) {
                    break;
                }
                JSONObject hit = asObject(hits.get(i));
                if (hit == null) {
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                if (grouped && groupCount > 1) {
                    row.put("queryIndex", groupIndex);
                }
                row.put("id", normalizeValue(hit.get("id")));
                if (hit.containsKey("distance")) {
                    row.put("distance", normalizeValue(hit.get("distance")));
                } else if (hit.containsKey("score")) {
                    row.put("score", normalizeValue(hit.get("score")));
                }
                JSONObject entity = asObject(hit.get("entity"));
                if (entity != null) {
                    for (String key : entity.keySet()) {
                        row.put(key, normalizeValue(entity.get(key)));
                    }
                } else {
                    for (String key : hit.keySet()) {
                        if (!"id".equals(key) && !"distance".equals(key) && !"score".equals(key)) {
                            row.put(key, normalizeValue(hit.get(key)));
                        }
                    }
                }
                columnSet.addAll(row.keySet());
                rows.add(row);
            }
            if (maxRows > 0 && rows.size() >= maxRows) {
                break;
            }
        }
        if (columnSet.isEmpty()) {
            columnSet.add("id");
            columnSet.add("distance");
        }
        return new QueryResult(new ArrayList<>(columnSet), rows, rows.size());
    }

    @Override
    public int executeUpdate(String statement, List<Object> params) {
        throw new UnsupportedOperationException("Milvus 数据源通过 ETL 组件写入，不支持任意 SQL 写操作");
    }

    // ------------------------------------------------------------------ metadata

    @Override
    public List<String> getSchemas() throws Exception {
        Object data = requestData("/v2/vectordb/databases/list", new JSONObject());
        JSONArray array = asArray(data);
        List<String> databases = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            Object item = array.get(i);
            String name = item instanceof JSONObject obj
                ? firstNonBlank(str(obj, "name"), str(obj, "databaseName"))
                : item == null ? null : String.valueOf(item);
            if (name != null && !name.isBlank()) {
                databases.add(name);
            }
        }
        return databases;
    }

    @Override
    public List<TableMeta> getTables(String schema, Integer limit, String search) throws Exception {
        String database = resolveDatabase(schema);
        JSONObject body = new JSONObject();
        body.set("dbName", database);
        Object data = requestData("/v2/vectordb/collections/list", body);
        JSONArray array = asArray(data);
        String keyword = search == null || search.isBlank() ? null : search.trim().toLowerCase(Locale.ROOT);
        List<TableMeta> tables = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            Object item = array.get(i);
            String name = item instanceof JSONObject obj
                ? firstNonBlank(str(obj, "name"), str(obj, "collectionName"))
                : item == null ? null : String.valueOf(item);
            if (name == null || name.isBlank()) {
                continue;
            }
            if (keyword != null && !name.toLowerCase(Locale.ROOT).contains(keyword)) {
                continue;
            }
            if (limit != null && limit > 0 && tables.size() >= limit) {
                break;
            }
            TableMeta table = new TableMeta(name);
            table.setDbType(MilvusDataSourceProvider.TYPE);
            table.setSchema(database);
            table.setTableType("COLLECTION");
            tables.add(table);
        }
        return tables;
    }

    /**
     * 判断 collection 是否存在。
     */
    public boolean hasCollection(String database, String collection) throws Exception {
        JSONObject body = new JSONObject();
        body.set("dbName", resolveDatabase(database));
        body.set("collectionName", collection);
        Object data = requestData("/v2/vectordb/collections/has", body);
        if (data instanceof Boolean value) {
            return value;
        }
        JSONObject object = asObject(data);
        if (object == null) {
            return false;
        }
        return booleanValue(firstNonNull(object.get("has"), object.get("exists")), false);
    }

    /**
     * 若 collection 不存在则按给定 schema 自动创建并建立向量索引，最后触发 load。
     */
    public void ensureCollection(String database, String collection, MilvusCollectionSpec spec) throws Exception {
        String db = resolveDatabase(database);
        if (hasCollection(db, collection)) {
            return;
        }
        if (spec == null) {
            throw new IllegalArgumentException("Milvus 自动建集合缺少 schema 描述");
        }
        if (spec.getDimension() <= 0) {
            throw new IllegalArgumentException("Milvus 自动建集合需要向量维度，请配置 dimension 或由上游提供 _embedding_dimension 属性");
        }
        if (spec.getDimension() > 32768) {
            throw new IllegalArgumentException("Milvus 向量维度不能超过 32768，当前: " + spec.getDimension());
        }
        String primaryKeyField = requireFieldName(spec.getPrimaryKeyField(), "primaryKeyField");
        String vectorField = requireFieldName(spec.getVectorField(), "vectorField");
        String primaryKeyType = spec.getPrimaryKeyType() == null ? "VARCHAR" : spec.getPrimaryKeyType().trim().toUpperCase(Locale.ROOT);
        if (!"VARCHAR".equals(primaryKeyType) && !"INT64".equals(primaryKeyType)) {
            throw new IllegalArgumentException("Milvus 主键类型仅支持 VARCHAR 或 INT64: " + spec.getPrimaryKeyType());
        }
        if (spec.isAutoId() && !"INT64".equals(primaryKeyType)) {
            throw new IllegalArgumentException("Milvus autoId 主键必须使用 INT64 类型");
        }
        int varcharMaxLength = Math.max(1, Math.min(spec.getVarcharMaxLength(), 65535));

        JSONArray fields = new JSONArray();
        JSONObject primary = new JSONObject();
        primary.set("fieldName", primaryKeyField);
        primary.set("dataType", "INT64".equals(primaryKeyType) ? "Int64" : "VarChar");
        primary.set("isPrimary", true);
        if ("VARCHAR".equals(primaryKeyType)) {
            JSONObject params = new JSONObject();
            params.set("max_length", varcharMaxLength);
            primary.set("elementTypeParams", params);
        } else {
            primary.set("elementTypeParams", new JSONObject());
        }
        fields.add(primary);

        JSONObject vector = new JSONObject();
        vector.set("fieldName", vectorField);
        vector.set("dataType", "FloatVector");
        JSONObject vectorParams = new JSONObject();
        vectorParams.set("dim", spec.getDimension());
        vector.set("elementTypeParams", vectorParams);
        fields.add(vector);

        for (Map.Entry<String, String> entry : spec.getScalarFields().entrySet()) {
            String name = entry.getKey();
            if (name == null || name.isBlank() || name.equals(primaryKeyField) || name.equals(vectorField)) {
                continue;
            }
            requireFieldName(name, "scalarField");
            String type = normalizeMilvusType(entry.getValue());
            JSONObject scalar = new JSONObject();
            scalar.set("fieldName", name);
            scalar.set("dataType", type);
            if ("VarChar".equals(type)) {
                JSONObject params = new JSONObject();
                params.set("max_length", varcharMaxLength);
                scalar.set("elementTypeParams", params);
            }
            fields.add(scalar);
        }

        JSONObject schema = new JSONObject();
        schema.set("autoId", spec.isAutoId());
        schema.set("enableDynamicField", spec.isEnableDynamicField());
        schema.set("fields", fields);

        JSONArray indexParams = new JSONArray();
        JSONObject index = new JSONObject();
        index.set("fieldName", vectorField);
        index.set("indexName", vectorField + "_idx");
        index.set("metricType", spec.getMetricType() == null ? "COSINE" : spec.getMetricType().trim().toUpperCase(Locale.ROOT));
        index.set("indexType", spec.getIndexType() == null ? "AUTOINDEX" : spec.getIndexType().trim().toUpperCase(Locale.ROOT));
        indexParams.add(index);

        JSONObject body = new JSONObject();
        body.set("collectionName", collection);
        body.set("schema", schema);
        body.set("indexParams", indexParams);

        try {
            requestData("/v2/vectordb/collections/create", body);
        } catch (IOException e) {
            if (!isAlreadyExists(e)) {
                throw e;
            }
        }
        descriptionCache.remove(db + "\u0000" + collection);
        ensureLoaded(db, collection);
    }

    /**
     * 校验每行向量长度是否与 collection 向量字段维度一致。
     */
    public void validateVectorDimensions(String database, String collection, List<Map<String, Object>> rows, String vectorField) throws Exception {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        JSONObject description = describeCollection(resolveDatabase(database), collection);
        JSONArray fields = asArray(description.get("fields"));
        JSONObject target = null;
        for (int i = 0; i < fields.size(); i++) {
            JSONObject field = asObject(fields.get(i));
            if (field == null) {
                continue;
            }
            String name = str(field, "name");
            String type = fieldType(field);
            if (vectorField != null && !vectorField.isBlank()) {
                if (vectorField.equals(name)) {
                    target = field;
                    break;
                }
            } else if (type != null && type.toLowerCase(Locale.ROOT).contains("vector")) {
                target = field;
                break;
            }
        }
        if (target == null) {
            return;
        }
        String name = str(target, "name");
        String type = fieldType(target);
        JSONObject params = asObject(firstNonNull(target.get("params"), target.get("elementTypeParams")));
        int expected = params == null ? 0 : intValue(firstNonNull(params.get("dim"), params.get("dimension")), 0);
        if (expected <= 0 || name == null) {
            return;
        }
        for (Map<String, Object> row : rows) {
            if (row == null || !row.containsKey(name)) {
                continue;
            }
            Object normalized = normalizeForWrite(row.get(name), type);
            int actual = vectorLength(normalized);
            if (actual > 0 && actual != expected) {
                throw new IllegalArgumentException(
                    "Milvus 向量维度不一致：collection=" + collection + "，field=" + name + "，期望=" + expected + "，实际=" + actual
                );
            }
        }
    }

    private static String requireFieldName(String value, String label) {
        String name = value == null ? "" : value.trim();
        if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Milvus " + label + " 不合法: " + value);
        }
        return name;
    }

    private static String normalizeMilvusType(String type) {
        if (type == null || type.isBlank()) {
            return "VarChar";
        }
        String normalized = type.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "bool", "boolean" -> "Bool";
            case "int8", "int16", "int32", "int64", "bigint", "int", "long" -> "Int64";
            case "float", "double", "decimal", "numeric" -> "Double";
            case "json", "array" -> "JSON";
            case "text" -> "VarChar";
            default -> "VarChar";
        };
    }

    private static boolean isAlreadyExists(Throwable error) {
        Throwable current = error;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && message.toLowerCase(Locale.ROOT).contains("already exist")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static int vectorLength(Object value) {
        if (value instanceof Collection<?> collection) {
            return collection.size();
        }
        if (value != null && value.getClass().isArray()) {
            return java.lang.reflect.Array.getLength(value);
        }
        return -1;
    }

    @Override
    public TableMeta getTableMeta(String schema, String table) throws Exception {
        String database = resolveDatabase(schema);
        JSONObject description = describeCollection(database, table);
        TableMeta tableMeta = new TableMeta(table);
        tableMeta.setDbType(MilvusDataSourceProvider.TYPE);
        tableMeta.setSchema(database);
        tableMeta.setTableType("COLLECTION");
        tableMeta.setComment(str(description, "description"));

        boolean autoId = booleanValue(firstNonNull(description.get("autoId"), description.get("auto_id")), false);
        boolean dynamicField = booleanValue(
            firstNonNull(description.get("enableDynamicField"), description.get("enable_dynamic_field")),
            false
        );
        String primaryKey = null;
        List<ColumnMeta> columns = new ArrayList<>();
        JSONArray fields = asArray(description.get("fields"));
        for (int i = 0; i < fields.size(); i++) {
            JSONObject field = asObject(fields.get(i));
            if (field == null) {
                continue;
            }
            String name = str(field, "name");
            if (name == null || name.isBlank()) {
                continue;
            }
            String rawType = fieldType(field);
            JSONObject params = asObject(field.get("params"));
            ColumnMeta column = new ColumnMeta(name, mapFieldType(rawType));
            column.setNullable(booleanValue(field.get("nullable"), true));
            boolean primary = isPrimaryKey(field);
            column.setPrimaryKey(primary);
            if (primary) {
                primaryKey = name;
            }
            applyFieldParams(column, params);
            column.setComment(fieldComment(rawType, params));
            columns.add(column);
        }
        tableMeta.setColumns(columns);

        List<IndexMeta> indexes = new ArrayList<>();
        JSONArray indexArray = asArray(description.get("indexes"));
        for (int i = 0; i < indexArray.size(); i++) {
            JSONObject indexNode = asObject(indexArray.get(i));
            if (indexNode == null) {
                continue;
            }
            String fieldName = firstNonBlank(
                str(indexNode, "fieldName"),
                str(indexNode, "field_name"),
                str(indexNode, "field")
            );
            String indexName = firstNonBlank(
                str(indexNode, "indexName"),
                str(indexNode, "index_name"),
                str(indexNode, "name"),
                fieldName
            );
            IndexMeta index = new IndexMeta(indexName);
            index.addColumn(fieldName);
            String indexType = firstNonBlank(str(indexNode, "indexType"), str(indexNode, "index_type"));
            String metricType = firstNonBlank(str(indexNode, "metricType"), str(indexNode, "metric_type"));
            if (indexType != null && metricType != null) {
                index.setType(indexType + " (" + metricType + ")");
            } else if (indexType != null) {
                index.setType(indexType);
            } else if (metricType != null) {
                index.setType(metricType);
            }
            indexes.add(index);
        }
        tableMeta.setIndexes(indexes);

        Integer rowCount = null;
        try {
            rowCount = getRowCount(database, table);
        } catch (Exception ignored) {
            // 统计信息不可用时不影响表结构浏览
        }
        tableMeta.putOption("milvus.autoId", String.valueOf(autoId));
        tableMeta.putOption("milvus.enableDynamicField", String.valueOf(dynamicField));
        if (primaryKey != null) {
            tableMeta.putOption("milvus.primaryKey", primaryKey);
        }
        if (rowCount != null) {
            tableMeta.putOption("milvus.rowCount", String.valueOf(rowCount));
        }
        String consistency = str(description, "consistencyLevel");
        if (consistency != null) {
            tableMeta.putOption("milvus.consistencyLevel", consistency);
        }
        Object load = description.get("load");
        if (load != null) {
            tableMeta.putOption("milvus.loaded", String.valueOf(booleanValue(load, false)));
        }
        return tableMeta;
    }

    /**
     * 自动识别 collection 的主键字段，供 ETL 游标分页使用。
     */
    public String getPrimaryKeyField(String database, String collection) throws Exception {
        JSONObject description = describeCollection(resolveDatabase(database), collection);
        JSONArray fields = asArray(description.get("fields"));
        for (int i = 0; i < fields.size(); i++) {
            JSONObject field = asObject(fields.get(i));
            if (field != null && isPrimaryKey(field)) {
                return str(field, "name");
            }
        }
        return null;
    }

    /**
     * 返回 collection 的主键是否为 autoId，用于 ETL 写入时决定是否省略主键字段。
     */
    public boolean isAutoId(String database, String collection) throws Exception {
        JSONObject description = describeCollection(resolveDatabase(database), collection);
        return booleanValue(firstNonNull(description.get("autoId"), description.get("auto_id")), false);
    }

    public int getRowCount(String database, String collection) throws Exception {
        JSONObject body = new JSONObject();
        body.set("dbName", resolveDatabase(database));
        body.set("collectionName", collection);
        Object data = requestData("/v2/vectordb/collections/get_stats", body);
        JSONObject object = asObject(data);
        if (object == null) {
            return 0;
        }
        return intValue(firstNonNull(object.get("rowCount"), object.get("row_count"), object.get("numEntities")), 0);
    }

    public String getLoadState(String database, String collection) throws Exception {
        JSONObject body = new JSONObject();
        body.set("dbName", resolveDatabase(database));
        body.set("collectionName", collection);
        Object data = requestData("/v2/vectordb/collections/get_load_state", body);
        JSONObject object = asObject(data);
        if (object == null) {
            return null;
        }
        return firstNonBlank(str(object, "loadState"), str(object, "load_state"), str(object, "state"));
    }

    public void loadCollection(String database, String collection) throws Exception {
        JSONObject body = new JSONObject();
        body.set("dbName", resolveDatabase(database));
        body.set("collectionName", collection);
        requestData("/v2/vectordb/collections/load", body);
    }

    /**
     * 若 collection 尚未加载则执行 load。部分 Milvus 版本在 load 请求后需要短暂等待才能查询，
     * 因此该方法只负责触发加载，不阻塞等待。
     */
    public void ensureLoaded(String database, String collection) throws Exception {
        if (!isLoaded(database, collection)) {
            loadCollection(database, collection);
        }
    }

    public boolean isLoaded(String database, String collection) {
        try {
            String state = getLoadState(database, collection);
            return state != null && state.toLowerCase(Locale.ROOT).contains("loaded") && !state.toLowerCase(Locale.ROOT).contains("not");
        } catch (Exception e) {
            return false;
        }
    }

    public void flushCollection(String database, String collection) throws Exception {
        JSONObject body = new JSONObject();
        body.set("dbName", resolveDatabase(database));
        body.set("collectionName", collection);
        requestData("/v2/vectordb/collections/flush", body);
    }

    public void truncateCollection(String database, String collection) throws Exception {
        JSONObject body = new JSONObject();
        body.set("dbName", resolveDatabase(database));
        body.set("collectionName", collection);
        try {
            requestData("/v2/vectordb/collections/truncate", body);
        } catch (IOException e) {
            if (!isHttpNotFound(e)) {
                throw e;
            }
            // Milvus 2.4 / 2.5 的 REST v2 没有 truncate 端点，退化为删除全部实体。
            deleteAllEntities(database, collection);
        }
    }

    /**
     * 删除 collection 中的全部实体，用于不支持 truncate 的 Milvus 版本。
     */
    private int deleteAllEntities(String database, String collection) throws Exception {
        String db = resolveDatabase(database);
        JSONObject description = describeCollection(db, collection);
        String primaryKey = readPrimaryKey(description);
        if (primaryKey == null) {
            throw new IOException("Milvus collection 缺少主键，无法清空: " + collection);
        }
        String primaryKeyType = readFieldTypes(description).get(primaryKey);
        String filter = isNumericType(primaryKeyType)
            ? primaryKey + " >= -9223372036854775807"
            : primaryKey + " != \"\"";

        JSONObject body = new JSONObject();
        body.set("dbName", db);
        body.set("collectionName", collection);
        body.set("filter", filter);
        Object data = requestData("/v2/vectordb/entities/delete", body);
        waitUntilEmpty(db, collection, primaryKey);

        JSONObject result = asObject(data);
        return result == null ? 0 : intValue(result.get("deleteCount"), 0);
    }

    /**
     * delete 在 Bounded 一致性下可能短暂不可见，写入前用 Strong 一致性确认 collection 已清空。
     */
    private void waitUntilEmpty(String db, String collection, String primaryKey) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            JSONObject query = new JSONObject();
            query.set("dbName", db);
            query.set("collectionName", collection);
            query.set("filter", "");
            query.set("outputFields", List.of(primaryKey));
            query.set("limit", 1);
            query.set("consistencyLevel", "Strong");
            JSONArray rows = asArray(requestData("/v2/vectordb/entities/query", query));
            if (rows.isEmpty()) {
                return;
            }
            Thread.sleep(200);
        }
        throw new IOException("Milvus collection 清空后仍有残留数据: " + collection);
    }

    private static boolean isHttpNotFound(Throwable error) {
        Throwable current = error;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && (message.contains("[404]") || message.contains("404 page not found"))) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean isNumericType(String fieldType) {
        if (fieldType == null) {
            return false;
        }
        String normalized = fieldType.replace("_", "").toLowerCase(Locale.ROOT);
        return normalized.startsWith("int") || "bigint".equals(normalized) || "long".equals(normalized);
    }

    // ------------------------------------------------------------------ write

    /**
     * 批量写入实体。{@code mode} 为 {@code UPSERT} 时调用 upsert，否则调用 insert。
     *
     * <p>autoId collection 会自动省略主键字段；非动态字段 collection 会过滤掉 schema 之外的字段，
     * 避免上游多余列导致整批写入失败。
     *
     * @return 实际写入条数
     */
    public int insertEntities(String database, String collection, List<Map<String, Object>> rows, String mode) throws Exception {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        String db = resolveDatabase(database);
        JSONObject description = describeCollection(db, collection);
        boolean autoId = booleanValue(firstNonNull(description.get("autoId"), description.get("auto_id")), false);
        boolean dynamicField = booleanValue(
            firstNonNull(description.get("enableDynamicField"), description.get("enable_dynamic_field")),
            false
        );
        Map<String, String> fieldTypes = readFieldTypes(description);
        String primaryKey = readPrimaryKey(description);

        boolean upsert = "UPSERT".equalsIgnoreCase(mode == null ? "" : mode.trim());
        if (upsert && autoId) {
            throw new IllegalArgumentException("Milvus autoId collection 不支持 upsert，请使用 APPEND 模式或改用非 autoId 主键");
        }

        JSONArray data = new JSONArray();
        for (Map<String, Object> row : rows) {
            if (row == null || row.isEmpty()) {
                continue;
            }
            JSONObject entity = new JSONObject();
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                String key = entry.getKey();
                if (key == null || key.isBlank()) {
                    continue;
                }
                if (autoId && key.equals(primaryKey)) {
                    continue;
                }
                if (!fieldTypes.containsKey(key) && !dynamicField) {
                    continue;
                }
                Object value = normalizeForWrite(entry.getValue(), fieldTypes.get(key));
                if (value != null) {
                    entity.set(key, value);
                }
            }
            if (!entity.isEmpty()) {
                data.add(entity);
            }
        }
        if (data.isEmpty()) {
            return 0;
        }

        JSONObject body = new JSONObject();
        body.set("dbName", db);
        body.set("collectionName", collection);
        body.set("data", data);
        String path = upsert ? "/v2/vectordb/entities/upsert" : "/v2/vectordb/entities/insert";
        Object response = requestData(path, body);
        JSONObject responseObject = asObject(response);
        Integer count = responseObject == null ? null : intObject(responseObject.get("insertCount"));
        return count == null ? data.size() : count;
    }

    // ------------------------------------------------------------------ http

    private JSONObject describeCollection(String database, String collection) throws Exception {
        String key = database + "\u0000" + collection;
        JSONObject cached = descriptionCache.get(key);
        if (cached != null) {
            return cached;
        }
        JSONObject body = new JSONObject();
        body.set("dbName", database);
        body.set("collectionName", collection);
        Object data = requestData("/v2/vectordb/collections/describe", body);
        JSONObject object = asObject(data);
        if (object == null) {
            throw new IOException("Milvus collection 不存在或无法读取描述: " + collection);
        }
        descriptionCache.put(key, object);
        return object;
    }

    private Object requestData(String path, JSONObject body) throws Exception {
        String response = request(path, body == null ? "{}" : body.toString());
        if (response == null || response.isBlank()) {
            return null;
        }
        String trimmed = response.trim();
        if (trimmed.startsWith("[")) {
            return JSONUtil.parseArray(trimmed);
        }
        JSONObject object = JSONUtil.parseObj(trimmed);
        Integer code = intObject(object.get("code"));
        if (code != null && code != 0) {
            String message = firstNonBlank(str(object, "message"), str(object, "msg"), object.toString());
            throw new IOException("Milvus 请求失败 [code=" + code + "]: " + message);
        }
        return object.get("data");
    }

    private String request(String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest
            .newBuilder()
            .uri(URI.create(baseUrl + path))
            .timeout(timeout)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("Request-Timeout", String.valueOf(Math.max(1, timeout.toSeconds())))
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() >= 400) {
            throw new IOException("Milvus 请求失败 [" + response.statusCode() + "] " + path + ": " + response.body());
        }
        return response.body();
    }

    private static String resolveBaseUrl(DatasourceInfo info, Map<String, String> extra) {
        String scheme = firstNonBlank(extra.get("milvus.scheme"), "http").toLowerCase(Locale.ROOT);
        String url = info == null ? null : trimToNull(info.getUrl());
        String base;
        if (url != null && url.toLowerCase(Locale.ROOT).startsWith("milvus://")) {
            base = scheme + "://" + url.substring("milvus://".length());
        } else if (url != null && (url.toLowerCase(Locale.ROOT).startsWith("http://") || url.toLowerCase(Locale.ROOT).startsWith("https://"))) {
            base = url;
        } else if (url != null && url.startsWith("//")) {
            base = scheme + ":" + url;
        } else if (url != null) {
            base = scheme + "://" + url.replaceAll("^/+", "");
        } else if (info != null && info.getHostname() != null && !info.getHostname().isBlank()) {
            String port = info.getPort() != null && !info.getPort().isBlank() ? ":" + info.getPort() : "";
            base = scheme + "://" + info.getHostname().trim() + port;
        } else {
            throw new IllegalArgumentException("Milvus 数据源缺少连接地址（url 或 hostname）");
        }
        String pathPrefix = trimToNull(extra.get("milvus.path_prefix"));
        if (pathPrefix != null) {
            base = base + "/" + pathPrefix.replaceAll("^/+", "").replaceAll("/+$", "");
        }
        return base.replaceAll("/+$", "");
    }

    private static String resolveAuthorization(DatasourceInfo info, Map<String, String> extra) {
        String token = firstNonBlank(extra.get("milvus.token"), extra.get("milvus.api_key"));
        if (token != null) {
            return token.regionMatches(true, 0, "Bearer ", 0, 7) ? token : "Bearer " + token;
        }
        if (info != null && info.getUsername() != null && !info.getUsername().isBlank()) {
            String credentials = info.getUsername().trim() + ":" + (info.getPassword() == null ? "" : info.getPassword());
            return "Bearer " + credentials;
        }
        return null;
    }

    private static String resolveDefaultDatabase(DatasourceInfo info, Map<String, String> extra) {
        String configured = trimToNull(extra.get("milvus.database"));
        if (configured != null) {
            return configured;
        }
        if (info != null && info.getDbschema() != null && !info.getDbschema().isBlank()) {
            return info.getDbschema().trim();
        }
        return MilvusDataSourceProvider.DEFAULT_DATABASE;
    }

    private String resolveDatabase(String database) {
        String value = trimToNull(database);
        return value == null ? defaultDatabase : value;
    }

    // ------------------------------------------------------------------ parsing helpers

    private static Map<String, String> readFieldTypes(JSONObject description) {
        Map<String, String> types = new LinkedHashMap<>();
        JSONArray fields = asArray(description.get("fields"));
        for (int i = 0; i < fields.size(); i++) {
            JSONObject field = asObject(fields.get(i));
            if (field == null) {
                continue;
            }
            String name = str(field, "name");
            if (name != null) {
                types.put(name, fieldType(field));
            }
        }
        return types;
    }

    private static boolean isPrimaryKey(JSONObject field) {
        Object value = firstNonNull(
            field.get("primaryKey"),
            field.get("primary_key"),
            field.get("isPrimaryKey"),
            field.get("is_primary_key")
        );
        return booleanValue(value, false);
    }

    private static String readPrimaryKey(JSONObject description) {
        JSONArray fields = asArray(description.get("fields"));
        for (int i = 0; i < fields.size(); i++) {
            JSONObject field = asObject(fields.get(i));
            if (field != null && isPrimaryKey(field)) {
                return str(field, "name");
            }
        }
        return null;
    }

    private static String fieldType(JSONObject field) {
        Object raw = field.get("type");
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            return fieldTypeName(number.intValue());
        }
        return String.valueOf(raw);
    }

    private static String fieldTypeName(int code) {
        return switch (code) {
            case 1 -> "Bool";
            case 2 -> "Int8";
            case 3 -> "Int16";
            case 4 -> "Int32";
            case 5 -> "Int64";
            case 10 -> "Float";
            case 11 -> "Double";
            case 20 -> "String";
            case 21 -> "VarChar";
            case 22 -> "Array";
            case 23 -> "JSON";
            case 100 -> "BinaryVector";
            case 101 -> "FloatVector";
            case 102 -> "Float16Vector";
            case 103 -> "BFloat16Vector";
            case 104 -> "SparseFloatVector";
            default -> String.valueOf(code);
        };
    }

    private static String mapFieldType(String milvusType) {
        if (milvusType == null || milvusType.isBlank()) {
            return "VARCHAR";
        }
        String normalized = milvusType.replace("_", "").toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "bool", "boolean" -> "BOOLEAN";
            case "int8" -> "TINYINT";
            case "int16" -> "SMALLINT";
            case "int32" -> "INT";
            case "int64" -> "BIGINT";
            case "float" -> "FLOAT";
            case "double" -> "DOUBLE";
            case "string", "varchar" -> "VARCHAR";
            case "json" -> "JSON";
            case "array" -> "ARRAY";
            case "floatvector" -> "FLOAT_VECTOR";
            case "binaryvector" -> "BINARY_VECTOR";
            case "float16vector" -> "FLOAT16_VECTOR";
            case "bfloat16vector" -> "BFLOAT16_VECTOR";
            case "sparsefloatvector" -> "SPARSE_FLOAT_VECTOR";
            default -> milvusType.toUpperCase(Locale.ROOT);
        };
    }

    private static void applyFieldParams(ColumnMeta column, JSONObject params) {
        if (params == null) {
            return;
        }
        Integer dim = intObject(firstNonNull(params.get("dim"), params.get("dimension")));
        if (dim != null) {
            column.setLength(dim);
        }
        Integer maxLength = intObject(firstNonNull(params.get("max_length"), params.get("maxLength")));
        if (maxLength != null) {
            column.setLength(maxLength);
        }
    }

    private static String fieldComment(String rawType, JSONObject params) {
        List<String> parts = new ArrayList<>();
        if (rawType != null) {
            parts.add("Milvus " + rawType);
        }
        if (params != null) {
            for (String key : params.keySet()) {
                parts.add(key + "=" + params.get(key));
            }
        }
        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    private static Object normalizeForWrite(Object value, String fieldType) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> || value instanceof Collection<?> || value.getClass().isArray()) {
            return normalizeValue(value);
        }
        if (value instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.isEmpty()) {
                return "";
            }
            String normalizedType = fieldType == null ? "" : fieldType.replace("_", "").toLowerCase(Locale.ROOT);
            boolean structured =
                normalizedType.endsWith("vector") ||
                "json".equals(normalizedType) ||
                "array".equals(normalizedType) ||
                "sparsefloatvector".equals(normalizedType);
            if (structured && (trimmed.startsWith("[") || trimmed.startsWith("{"))) {
                try {
                    if (trimmed.startsWith("[")) {
                        return JSONUtil.parseArray(trimmed);
                    }
                    return JSONUtil.parseObj(trimmed);
                } catch (Exception ignored) {
                    return text;
                }
            }
        }
        return coerceScalar(value, fieldType);
    }

    /**
     * 将上游常见的字符串数值 / 布尔值转换为 Milvus 标量字段要求的 JSON 类型。
     */
    private static Object coerceScalar(Object value, String fieldType) {
        if (value == null || fieldType == null) {
            return value;
        }
        String type = fieldType.replace("_", "").toLowerCase(Locale.ROOT);
        if ("varchar".equals(type) || "string".equals(type)) {
            return value instanceof String ? value : String.valueOf(value);
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return value;
        }
        try {
            return switch (type) {
                case "int8", "int16", "int32", "int64" -> Long.valueOf(text);
                case "float", "double" -> Double.valueOf(text);
                case "bool", "boolean" -> "1".equals(text) || Boolean.parseBoolean(text);
                default -> value;
            };
        } catch (NumberFormatException e) {
            return value;
        }
    }

    private static Object normalizeValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof JSONObject object) {
            return normalizeObject(object);
        }
        if (value instanceof JSONArray array) {
            List<Object> list = new ArrayList<>(array.size());
            for (int i = 0; i < array.size(); i++) {
                list.add(normalizeValue(array.get(i)));
            }
            return list;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), normalizeValue(entry.getValue()));
            }
            return result;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> result = new ArrayList<>(collection.size());
            for (Object item : collection) {
                result.add(normalizeValue(item));
            }
            return result;
        }
        if (value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            List<Object> result = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                result.add(normalizeValue(java.lang.reflect.Array.get(value, i)));
            }
            return result;
        }
        return value;
    }

    private static Map<String, Object> normalizeObject(JSONObject object) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : object.keySet()) {
            result.put(key, normalizeValue(object.get(key)));
        }
        return result;
    }

    private static JSONArray normalizeVectors(Object node) {
        if (node == null) {
            return null;
        }
        JSONArray array;
        if (node instanceof JSONArray jsonArray) {
            array = jsonArray;
        } else if (node instanceof Collection<?> collection) {
            array = new JSONArray(collection);
        } else if (node instanceof String text) {
            try {
                array = JSONUtil.parseArray(text);
            } catch (Exception e) {
                throw new IllegalArgumentException("Milvus search.vectors 必须是向量数组", e);
            }
        } else {
            throw new IllegalArgumentException("Milvus search.vectors 必须是向量数组");
        }
        if (array.isEmpty()) {
            return array;
        }
        Object first = array.get(0);
        if (first instanceof Number) {
            JSONArray wrapped = new JSONArray();
            wrapped.add(array);
            return wrapped;
        }
        return array;
    }

    private static boolean isGroupedHits(JSONArray array) {
        if (array == null || array.isEmpty()) {
            return false;
        }
        Object first = array.get(0);
        return first instanceof JSONArray || first instanceof Collection<?>;
    }

    private static List<String> parseStringArray(Object node) {
        List<String> values = new ArrayList<>();
        if (node == null) {
            return values;
        }
        if (node instanceof JSONArray array) {
            for (int i = 0; i < array.size(); i++) {
                addString(values, array.get(i));
            }
            return values;
        }
        if (node instanceof Collection<?> collection) {
            for (Object item : collection) {
                addString(values, item);
            }
            return values;
        }
        String text = String.valueOf(node).trim();
        if (text.isEmpty()) {
            return values;
        }
        if (text.startsWith("[")) {
            try {
                return parseStringArray(JSONUtil.parseArray(text));
            } catch (Exception ignored) {
                return values;
            }
        }
        for (String part : text.split(",")) {
            addString(values, part);
        }
        return values;
    }

    private static void addString(List<String> values, Object node) {
        if (node == null) {
            return;
        }
        String value = String.valueOf(node).trim();
        if (!value.isEmpty()) {
            values.add(value);
        }
    }

    private static void copyIfPresent(JSONObject source, JSONObject target, String key) {
        Object value = source.get(key);
        if (value != null) {
            target.set(key, value);
        }
    }

    private static int resolveLimit(Object limitNode, int maxRows, int defaultValue) {
        int limit = intValue(limitNode, defaultValue);
        if (limit <= 0) {
            limit = maxRows > 0 ? maxRows : defaultValue;
        }
        if (maxRows > 0) {
            limit = Math.min(limit, maxRows);
        }
        return Math.max(1, Math.min(limit, MAX_QUERY_WINDOW));
    }

    private static JSONObject asObject(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof JSONObject object) {
            return object;
        }
        if (value instanceof Map<?, ?> map) {
            return new JSONObject(map);
        }
        if (value instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.startsWith("{")) {
                try {
                    return JSONUtil.parseObj(trimmed);
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static JSONArray asArray(Object value) {
        if (value == null) {
            return new JSONArray();
        }
        if (value instanceof JSONArray array) {
            return array;
        }
        if (value instanceof Collection<?> collection) {
            return new JSONArray(collection);
        }
        if (value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            JSONArray array = new JSONArray();
            for (int i = 0; i < length; i++) {
                array.add(java.lang.reflect.Array.get(value, i));
            }
            return array;
        }
        if (value instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.startsWith("[")) {
                try {
                    return JSONUtil.parseArray(trimmed);
                } catch (Exception ignored) {
                    return new JSONArray();
                }
            }
        }
        JSONArray array = new JSONArray();
        array.add(value);
        return array;
    }

    private static String str(JSONObject object, String key) {
        if (object == null) {
            return null;
        }
        Object value = object.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static boolean booleanValue(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private static Integer intObject(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int intValue(Object value, int defaultValue) {
        Integer parsed = intObject(value);
        return parsed == null ? defaultValue : parsed;
    }

    private static int parseInt(String value, int defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static Object firstNonNull(Object... values) {
        if (values == null) {
            return null;
        }
        for (Object value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Override
    public boolean testConnection() throws Exception {
        requestData("/v2/vectordb/collections/list", new JSONObject());
        return true;
    }
}