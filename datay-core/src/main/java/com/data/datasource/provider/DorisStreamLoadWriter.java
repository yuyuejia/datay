package com.data.datasource.provider;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONWriter;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import org.apache.commons.codec.binary.Base64;
import org.apache.http.Header;
import org.apache.http.HttpHeaders;
import org.apache.http.config.SocketConfig;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPut;
import org.apache.http.entity.ByteArrayEntity;
import org.apache.http.entity.ContentType;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.apache.http.util.EntityUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Doris Stream Load 写入器。
 *
 * <p>从 {@code DorisStreamLoad} 组件中抽取的可复用写入能力，供组件本身和
 * {@link DorisDataSourceProvider} 共用，使 {@code StreamJdbcOutput} 在 Doris
 * 目标下自动走 Stream Load。StarRocks 通过 {@link StarRocksStreamLoadWriter}
 * 复用同一套 HTTP 写入流程，并适配其 {@code columns:...,__op='delete'} 删除语法。</p>
 *
 * <p>支持的事件类型：</p>
 * <ul>
 *   <li>{@code INSERT/APPEND/REPLACE/OVERWRITE}：普通导入，UNIQUE KEY 表即 UPSERT；</li>
 *   <li>{@code UPDATE}：写 after 镜像完成 UPSERT；主键变化时先用 {@code merge_type=DELETE}
 *       按 {@code __before} 删除旧主键，再写新行；</li>
 *   <li>{@code DELETE}：{@code merge_type=DELETE}，仅提交主键列，按 Key 匹配删除。</li>
 * </ul>
 */
public class DorisStreamLoadWriter {

    public static final DorisStreamLoadWriter INSTANCE = new DorisStreamLoadWriter();

    /**
     * 写入过程日志出口。组件调用时写入任务日志，Provider 调用时写入应用日志。
     */
    public interface Log {
        void info(String message);

        void warn(String message);
    }

    /**
     * 单批 JSON Lines 的复用缓冲区。缓冲区按线程复用，避免每批分配大对象。
     */
    private static final ThreadLocal<ReusableBuffer> BATCH_BUFFER =
        ThreadLocal.withInitial(() -> new ReusableBuffer(256 * 1024));

    /** Stream Load 重定向次数上限，避免异常 Location 导致死循环。 */
    private static final int MAX_REDIRECTS = 5;

    /** Stream Load 并发连接上限：默认每路由 2 条连接会限制多线程/多任务并行写入吞吐。 */
    private static final int MAX_CONNECTIONS = 128;
    private static final int MAX_CONNECTIONS_PER_ROUTE = 64;

    /**
     * 开启 gzip 压缩的请求体阈值。小批量直接发送避免压缩开销；
     * 大批量压缩后明显减少网络传输与 FE/BE 读取字节数。
     */
    private static final int GZIP_THRESHOLD_BYTES = 64 * 1024;

    /** 压缩输出缓冲按线程复用，避免每批分配大对象。 */
    private static final ThreadLocal<ReusableBuffer> GZIP_BUFFER =
        ThreadLocal.withInitial(() -> new ReusableBuffer(64 * 1024));

    /**
     * 复用同一个 HttpClient 和连接池。Stream Load 可能会被多个组件/任务并发调用。
     */
    private volatile CloseableHttpClient httpClient;

    private final String productName;

    protected DorisStreamLoadWriter() {
        this("Doris");
    }

    protected DorisStreamLoadWriter(String productName) {
        this.productName = productName == null || productName.isBlank() ? "Doris" : productName;
    }

    /**
     * 当前目标表与事件类型是否支持 Stream Load 写入。
     *
     * <p>UPDATE / DELETE 需要目标表存在主键（Doris UNIQUE KEY）。DUPLICATE KEY 表
     * 不支持按 Key 更新的语义，调用方应回退到通用 JDBC 写入。</p>
     */
    public boolean supports(TableMeta table, String eventType) {
        if (table == null || eventType == null) {
            return false;
        }
        if (table.columns() != null) {
            for (ColumnMeta column : table.columns()) {
                if (!supportsColumnType(column)) {
                    return false;
                }
            }
        }
        String type = eventType.trim().toUpperCase(Locale.ROOT);
        switch (type) {
            case "INSERT":
            case "APPEND":
            case "REPLACE":
            case "OVERWRITE":
                return true;
            case "UPDATE":
            case "DELETE":
                return !getPrimaryKeyColumns(table).isEmpty();
            default:
                return false;
        }
    }

    /**
     * 执行 Stream Load 写入。
     *
     * @param datasource   目标 Doris 数据源
     * @param targetTable  目标表元数据
     * @param sourceTable  源表元数据，可为 {@code null}；用于按源字段名做兜底匹配
     * @param records      待写入记录
     * @param eventType    INSERT / APPEND / REPLACE / OVERWRITE / UPDATE / DELETE
     * @param columnMapping 目标字段 -> 源字段映射，可为 {@code null}（按同名字段忽略大小写匹配）
     * @param log          日志出口，可为 {@code null}
     * @return 写入方式描述，便于调用方记录日志
     */
    public String write(DatasourceInfo datasource, TableMeta targetTable, TableMeta sourceTable,
                        JSONArray records, String eventType, Map<String, String> columnMapping, Log log)
        throws IOException {
        if (records == null || records.isEmpty()) {
            return productName + " StreamLoad（无数据）";
        }
        if (targetTable == null) {
            throw new IllegalArgumentException(productName + " StreamLoad 写入缺少目标表元数据");
        }
        String type = eventType == null ? "INSERT" : eventType.trim().toUpperCase(Locale.ROOT);
        switch (type) {
            case "DELETE":
                return writeDelete(datasource, targetTable, sourceTable, records, columnMapping, log);
            case "UPDATE":
                return writeUpdate(datasource, targetTable, sourceTable, records, columnMapping, log);
            default:
                return writeAppend(datasource, targetTable, sourceTable, records, columnMapping, log, type);
        }
    }

    private String writeAppend(DatasourceInfo datasource, TableMeta targetTable, TableMeta sourceTable,
                               JSONArray records, Map<String, String> columnMapping, Log log, String mode)
        throws IOException {
        TablePlan plan = buildTablePlan(datasource, targetTable, sourceTable, records, columnMapping, false, log);
        LoadStats stats = executeStreamLoad(datasource, targetTable, records, plan, null, log);
        return describe(mode, records.size(), stats, 1);
    }

    private String writeDelete(DatasourceInfo datasource, TableMeta targetTable, TableMeta sourceTable,
                               JSONArray records, Map<String, String> columnMapping, Log log)
        throws IOException {
        if (getPrimaryKeyColumns(targetTable).isEmpty()) {
            throw new IOException(
                productName + " StreamLoad DELETE 要求目标表存在主键（PRIMARY/UNIQUE KEY），表：" +
                targetTable.getSchema() + "." + targetTable.getTable()
            );
        }
        TablePlan plan = buildTablePlan(datasource, targetTable, sourceTable, records, columnMapping, true, log);
        if (!plan.passthrough && plan.columns.isEmpty()) {
            throw new IOException(productName + " StreamLoad DELETE 无法匹配到任何主键列，表：" +
                targetTable.getSchema() + "." + targetTable.getTable());
        }
        LoadStats stats = executeStreamLoad(datasource, targetTable, records, plan, "DELETE", log);
        return describe("DELETE", records.size(), stats, 1);
    }

    /**
     * UPDATE 事件：UNIQUE KEY 表普通导入即 UPSERT。
     * <p>CDC 的 UPDATE 可能修改主键，此时 after 镜像会落到新主键上，必须先按
     * {@code __before} 删除旧主键，否则 Doris 会残留旧行。</p>
     */
    private String writeUpdate(DatasourceInfo datasource, TableMeta targetTable, TableMeta sourceTable,
                               JSONArray records, Map<String, String> columnMapping, Log log)
        throws IOException {
        JSONArray deleteRecords = new JSONArray();
        if (!getPrimaryKeyColumns(targetTable).isEmpty()) {
            for (Object item : records) {
                if (!(item instanceof JSONObject record)) {
                    continue;
                }
                JSONObject before = record.getJSONObject("__before");
                if (before != null && primaryKeyChanged(targetTable, record, before, columnMapping)) {
                    deleteRecords.add(before);
                }
            }
        }

        int requests = 0;
        long totalLoaded = 0;
        long totalFiltered = 0;
        if (!deleteRecords.isEmpty()) {
            TablePlan deletePlan = buildTablePlan(
                datasource, targetTable, sourceTable, deleteRecords, columnMapping, true, log
            );
            LoadStats deleteStats = executeStreamLoad(datasource, targetTable, deleteRecords, deletePlan, "DELETE", log);
            requests++;
            totalLoaded += deleteStats.loadedRows;
            totalFiltered += deleteStats.filteredRows;
        }

        TablePlan plan = buildTablePlan(datasource, targetTable, sourceTable, records, columnMapping, false, log);
        LoadStats stats = executeStreamLoad(datasource, targetTable, records, plan, null, log);
        requests++;
        totalLoaded += stats.loadedRows;
        totalFiltered += stats.filteredRows;
        return describe("UPDATE", records.size(), new LoadStats(totalLoaded, totalFiltered), requests);
    }

    private String describe(String mode, int submitted, LoadStats stats, int requests) {
        return String.format(
            "%s StreamLoad（模式=%s, 提交=%d, 写入=%d, 过滤=%d, 请求=%d）",
            productName, mode, submitted, stats.loadedRows, stats.filteredRows, requests
        );
    }

    private LoadStats executeStreamLoad(DatasourceInfo datasource, TableMeta targetTable, JSONArray records,
                                        TablePlan plan, String mergeType, Log log) throws IOException {
        ReusableBuffer body = buildBatchBody(records, plan);
        byte[] payload = body.array();
        int payloadLength = body.size();
        boolean gzip = supportsGzipCompression() && payloadLength >= GZIP_THRESHOLD_BYTES;
        if (gzip) {
            ReusableBuffer compressed = gzip(payload, payloadLength);
            payload = compressed.array();
            payloadLength = compressed.size();
        }
        String url = plan.streamLoadUrl;
        int redirects = 0;
        while (true) {
            HttpPut put = buildStreamLoadRequest(
                url, plan, mergeType, payload, payloadLength, gzip, redirects == 0
            );
            try (CloseableHttpResponse response = getHttpClient().execute(put)) {
                final int statusCode = response.getStatusLine().getStatusCode();
                Header location = response.getFirstHeader(HttpHeaders.LOCATION);
                if (isRedirect(statusCode) && location != null && !location.getValue().isBlank()) {
                    if (++redirects > MAX_REDIRECTS) {
                        throw new IOException("Stream load redirect 次数过多, url=" + plan.streamLoadUrl);
                    }
                    EntityUtils.consumeQuietly(response.getEntity());
                    url = URI.create(url).resolve(location.getValue().trim()).toString();
                    continue;
                }
                String loadResult = "";
                if (response.getEntity() != null) {
                    loadResult = EntityUtils.toString(response.getEntity());
                }
                // statusCode 200 只代表 FE/BE 服务可用，Doris 的 Stream Load 失败（如 data quality、
                // publish timeout、label 冲突）同样会返回 200，真正的结果在响应体的 Status 字段里。
                if (statusCode != 200) {
                    throw new IOException(
                        String.format("Stream load failed, statusCode=%s load result=%s", statusCode, loadResult)
                    );
                }
                return validateResponse(loadResult, records.size(), targetTable, log);
            }
        }
    }

    private HttpPut buildStreamLoadRequest(String url, TablePlan plan, String mergeType,
                                           byte[] payload, int payloadLength, boolean gzip, boolean firstHop)
        throws IOException {
        HttpPut put = new HttpPut(url);
        put.setHeader(HttpHeaders.EXPECT, "100-continue");
        put.setHeader(HttpHeaders.AUTHORIZATION, plan.authorization);
        put.setHeader("format", "json");
        put.setHeader("read_json_by_line", "true");
        if (gzip) {
            put.setHeader(HttpHeaders.CONTENT_ENCODING, "gzip");
        }
        // 不能开启 fuzzy_parse：Doris/StarRocks 会按 JSON key 的位置而不是字段名解析，
        // 而 LEFT JOIN 产生的 NULL 列在 JSON 中会被省略，导致后续字段整体左移。
        // 不允许静默过滤行：一旦有行被过滤，说明数据质量或目标表结构有问题，
        // 必须让批次失败，而不是把少写的数据当成写入成功。
        put.setHeader("max_filter_ratio", "0");
        if (firstHop) {
            // FE 对 Stream Load 返回 307 重定向到 BE，且可能未读取请求体就回复；
            // 配合 Expect: 100-continue 时连接复用会造成下一条请求报文错位，这里让首跳连接不复用。
            put.setHeader(HttpHeaders.CONNECTION, "close");
        }
        if (mergeType != null) {
            List<String> deleteColumns = new ArrayList<>(plan.columns.size());
            for (ColumnPlan column : plan.columns) {
                deleteColumns.add(column.targetName);
            }
            applyDeleteHeaders(put, deleteColumns, mergeType);
        }
        put.setEntity(new ByteArrayEntity(payload, 0, payloadLength, ContentType.APPLICATION_JSON));
        return put;
    }

    /**
     * 使用 BEST_SPEED 级别压缩请求体：大 JSON Lines 文本压缩比高，低级别已能显著减小体积。
     */
    private ReusableBuffer gzip(byte[] data, int length) throws IOException {
        ReusableBuffer out = GZIP_BUFFER.get();
        out.reset();
        try (FastGzipOutputStream gzip = new FastGzipOutputStream(out)) {
            gzip.write(data, 0, length);
        }
        return out;
    }

    private static final class FastGzipOutputStream extends GZIPOutputStream {

        private FastGzipOutputStream(ByteArrayOutputStream out) throws IOException {
            super(out, 8192);
            def.setLevel(Deflater.BEST_SPEED);
        }
    }

    private boolean isRedirect(int statusCode) {
        return statusCode == 301 || statusCode == 302 || statusCode == 303 ||
            statusCode == 307 || statusCode == 308;
    }

    /**
     * 写入删除语义请求头。Doris 使用 {@code merge_type=DELETE}；StarRocks
     * 需要在 {@code columns} 中声明 {@code __op='delete'}，由子类覆写。
     */
    protected void applyDeleteHeaders(HttpPut put, List<String> targetColumns, String mergeType) throws IOException {
        put.setHeader("merge_type", mergeType);
    }

    /**
     * 目标字段类型是否支持 Stream Load 写入。不支持的类型由 Provider 回退通用 JDBC 写入。
     */
    protected boolean supportsColumnType(ColumnMeta column) {
        return true;
    }

    /**
     * 是否允许对大请求体使用 gzip。Doris 2.x 的 JSON Stream Load 不支持压缩请求体，
     * StarRocks 支持 Content-Encoding: gzip，因此仅由 StarRocks 子类开启。
     */
    protected boolean supportsGzipCompression() {
        return false;
    }

    /**
     * 把一批记录序列化为 JSON Lines。缓冲按线程复用，避免每批分配大对象。
     */
    private ReusableBuffer buildBatchBody(JSONArray records, TablePlan plan) throws IOException {
        ReusableBuffer buffer = BATCH_BUFFER.get();
        buffer.reset();
        JSONWriter writer = JSONWriter.ofUTF8();
        try {
            for (int i = 0; i < records.size(); i++) {
                writeRecord(writer, buffer, records.get(i), plan);
            }
        } finally {
            writer.close();
        }
        return buffer;
    }

    private void writeRecord(JSONWriter writer, ReusableBuffer buffer, Object item, TablePlan plan) throws IOException {
        if (plan.passthrough) {
            writer.writeAny(item);
            writer.writeRaw('\n');
            writer.flushTo(buffer);
            return;
        }
        if (!(item instanceof JSONObject record)) {
            writer.writeAny(item);
            writer.writeRaw('\n');
            writer.flushTo(buffer);
            return;
        }
        writer.startObject();
        for (ColumnPlan column : plan.columns) {
            Object value = getRecordValue(record, column.sourceKey);
            if (value == null) {
                continue;
            }
            writer.writeName(column.targetName);
            writer.writeColon();
            if (!writeCustomValue(writer, column.rawType, value)) {
                ValueKind.write(writer, column.kind, column.rawType, value);
            }
        }
        writer.endObject();
        writer.writeRaw('\n');
        writer.flushTo(buffer);
    }

    /**
     * 目标方言对特定列值的自定义 JSON 序列化入口。返回 {@code true} 表示已写入。
     */
    protected boolean writeCustomValue(JSONWriter writer, String rawType, Object value) {
        return false;
    }

    private CloseableHttpClient getHttpClient() {
        CloseableHttpClient client = this.httpClient;
        if (client == null) {
            synchronized (this) {
                client = this.httpClient;
                if (client == null) {
                    PoolingHttpClientConnectionManager connectionManager = new PoolingHttpClientConnectionManager();
                    connectionManager.setMaxTotal(MAX_CONNECTIONS);
                    connectionManager.setDefaultMaxPerRoute(MAX_CONNECTIONS_PER_ROUTE);
                    connectionManager.setDefaultSocketConfig(
                        SocketConfig.custom().setTcpNoDelay(true).build()
                    );
                    client = HttpClients
                        .custom()
                        .setConnectionManager(connectionManager)
                        .disableRedirectHandling()
                        // 避免 Doris/StarRocks/网络异常时永久挂起；正常单批远小于 5 分钟。
                        .setDefaultRequestConfig(
                            RequestConfig.custom()
                                .setConnectTimeout(30_000)
                                .setConnectionRequestTimeout(30_000)
                                .setSocketTimeout(300_000)
                                .build()
                        )
                        // 无 label 的 Stream Load 重试可能重复写入，失败交给任务重跑。
                        .disableAutomaticRetries()
                        .build();
                    this.httpClient = client;
                }
            }
        }
        return client;
    }

    private TablePlan buildTablePlan(DatasourceInfo datasource, TableMeta targetTable, TableMeta sourceTable,
                                     JSONArray records, Map<String, String> columnMapping, boolean keysOnly, Log log) {
        String streamLoadUrl = buildStreamLoadUrl(datasource, targetTable, log);
        String authorization = basicAuthHeader(datasource.getUsername(), datasource.getPassword());
        if (targetTable == null || targetTable.columns() == null || targetTable.columns().isEmpty()) {
            // 目标表元数据为空时保持旧行为：原样序列化源记录。
            return new TablePlan(true, Collections.emptyList(), streamLoadUrl, authorization);
        }

        Map<String, String> sourceKeys = resolveSourceColumns(records, sourceTable);
        List<ColumnMeta> targetColumns = keysOnly ? getPrimaryKeyColumns(targetTable) : targetTable.columns();
        List<ColumnPlan> columns = new ArrayList<>(targetColumns.size());
        for (ColumnMeta targetColumn : targetColumns) {
            String targetName = targetColumn.getName();
            if (targetName == null) {
                continue;
            }
            String sourceKey = resolveSourceKey(targetName, columnMapping, sourceKeys);
            if (sourceKey == null) {
                continue;
            }
            columns.add(new ColumnPlan(
                targetName,
                sourceKey,
                ValueKind.of(targetColumn.getType()),
                targetColumn.getType()
            ));
        }
        return new TablePlan(false, columns, streamLoadUrl, authorization);
    }

    /**
     * 源字段索引：小写字段名 -> 实际字段名。优先使用首批记录的实际 key，再用源表元数据兜底。
     */
    private Map<String, String> resolveSourceColumns(JSONArray records, TableMeta sourceTable) {
        Map<String, String> sourceKeys = new HashMap<>();
        if (records != null && !records.isEmpty() && records.get(0) instanceof JSONObject first) {
            for (String key : first.keySet()) {
                if (key != null && !key.startsWith("__")) {
                    sourceKeys.putIfAbsent(key.toLowerCase(Locale.ROOT), key);
                }
            }
        }
        if (sourceTable != null && sourceTable.columns() != null) {
            for (ColumnMeta column : sourceTable.columns()) {
                if (column.getName() != null) {
                    sourceKeys.putIfAbsent(column.getName().toLowerCase(Locale.ROOT), column.getName());
                }
            }
        }
        return sourceKeys;
    }

    /**
     * 解析目标字段对应的源字段名。配置了 columnMapping 时以配置为准，未命中时回退同名匹配。
     */
    private String resolveSourceKey(String targetName, Map<String, String> columnMapping,
                                    Map<String, String> sourceKeys) {
        if (columnMapping != null && !columnMapping.isEmpty()) {
            String mapped = columnMapping.get(targetName);
            if (mapped != null) {
                return mapped;
            }
            for (Map.Entry<String, String> entry : columnMapping.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetName)) {
                    return entry.getValue();
                }
            }
        }
        return sourceKeys.get(targetName.toLowerCase(Locale.ROOT));
    }

    private String buildStreamLoadUrl(DatasourceInfo datasource, TableMeta targetTable, Log log) {
        String schema = targetTable.getSchema();
        if (schema == null || schema.isBlank()) {
            schema = datasource.getDbschema();
        }
        if (schema == null || schema.isBlank()) {
            throw new IllegalArgumentException(productName + " Stream Load 缺少目标 schema");
        }
        return buildEndpoint(datasource, log) + "/api/" + schema + "/" + targetTable.getTable() + "/_stream_load";
    }

    /**
     * 解析 Doris FE HTTP 端点。未配置 {@code extraParams.fe_endpoint} 时按 JDBC URL 推导：
     * 查询端口 9030 默认对应 HTTP 端口 8030，自定义端口按 {@code 查询端口 - 1000} 推导。
     */
    private String buildEndpoint(DatasourceInfo datasource, Log log) {
        Map<String, String> extraParams = datasource.getExtraParams();
        String endpoint = extraParams == null ? null : extraParams.get("fe_endpoint");
        if (endpoint != null && !endpoint.isBlank()) {
            return trimTrailingSlash(endpoint.trim());
        }

        // JDBC URL 中显式声明的 host/port 优先；只有 URL 未提供对应字段时才回退独立字段，
        // 避免旧 hostname/port 覆盖自定义 URL。URL 显式省略端口时不再混入旧端口。
        DatasourceInfo parsed = DBUtils.parseConnectionUrl(datasource);
        String urlHost = trimToNull(parsed.getHostname());
        String host = urlHost != null ? urlHost : trimToNull(datasource.getHostname());
        String port = urlHost != null ? trimToNull(parsed.getPort()) : trimToNull(datasource.getPort());
        if (port == null && urlHost == null) {
            port = trimToNull(parsed.getPort());
        }

        int httpPort = 8030;
        if (port != null && !port.isBlank()) {
            try {
                int queryPort = Integer.parseInt(port.trim());
                if (queryPort > 1000) {
                    httpPort = queryPort - 1000;
                }
            } catch (NumberFormatException ignored) {
                // 解析失败时使用默认 FE HTTP 端口（Doris/StarRocks 均为 8030）
            }
        }
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException(
                productName + " 数据源缺少主机信息，无法推导 Stream Load 地址，请配置 extraParams.fe_endpoint"
            );
        }
        host = host.trim();
        String derived = "http://" + host + ":" + httpPort;
        if (log != null) {
            log.warn(
                productName + " 数据源未配置 extraParams.fe_endpoint，回退使用 " + derived +
                "，如 FE HTTP 端口不是 " + httpPort + "，请在数据源扩展参数中配置 fe_endpoint"
            );
        }
        return derived;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String trimTrailingSlash(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private String basicAuthHeader(String username, String password) {
        String tobeEncode = (username == null ? "" : username) + ":" + (password == null ? "" : password);
        byte[] encoded = Base64.encodeBase64(tobeEncode.getBytes(StandardCharsets.UTF_8));
        return "Basic " + new String(encoded, StandardCharsets.UTF_8);
    }

    private Object getRecordValue(JSONObject record, String sourceColumnName) {
        if (record == null || sourceColumnName == null) {
            return null;
        }
        if (record.containsKey(sourceColumnName)) {
            return record.get(sourceColumnName);
        }
        for (String key : record.keySet()) {
            if (key.equalsIgnoreCase(sourceColumnName)) {
                return record.get(key);
            }
        }
        return null;
    }

    private boolean primaryKeyChanged(TableMeta targetTable, JSONObject after, JSONObject before,
                                      Map<String, String> columnMapping) {
        for (ColumnMeta column : getPrimaryKeyColumns(targetTable)) {
            String sourceKey = resolveSourceKey(column.getName(), columnMapping, Collections.emptyMap());
            if (sourceKey == null) {
                sourceKey = column.getName();
            }
            Object oldValue = getRecordValue(before, sourceKey);
            Object newValue = getRecordValue(after, sourceKey);
            if (!Objects.equals(stringValue(oldValue), stringValue(newValue))) {
                return true;
            }
        }
        return false;
    }

    private String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    private List<ColumnMeta> getPrimaryKeyColumns(TableMeta table) {
        List<ColumnMeta> primaryKeys = new ArrayList<>();
        if (table == null || table.columns() == null) {
            return primaryKeys;
        }
        for (ColumnMeta column : table.columns()) {
            if (column.isPrimaryKey()) {
                primaryKeys.add(column);
            }
        }
        return primaryKeys;
    }

    /**
     * 校验 Stream Load 响应体并返回真实写入行数。
     *
     * <p>Doris 在 HTTP 200 下也可能返回 {@code Status=Fail}（数据质量、导入超时、label 冲突等），
     * 这些批次实际上没有写入。这里必须解析响应体，失败时抛异常。</p>
     */
    public static LoadStats validateResponse(String responseBody, int recordCount, TableMeta targetTable, Log log)
        throws IOException {
        String table = targetTable == null ? "" : targetTable.getSchema() + "." + targetTable.getTable();
        JSONObject responseJson;
        try {
            responseJson = JSONObject.parseObject(responseBody);
        } catch (Exception e) {
            throw new IOException(
                String.format("StreamLoad 响应无法解析, 目标表=%s, 本批记录数=%d, 响应体=%s", table, recordCount, responseBody),
                e
            );
        }
        if (responseJson == null) {
            throw new IOException(String.format("StreamLoad 响应为空, 目标表=%s, 本批记录数=%d", table, recordCount));
        }

        String status = responseJson.getString("Status");
        if (!"Success".equalsIgnoreCase(status)) {
            throw new IOException(
                String.format(
                    "StreamLoad 写入失败, 目标表=%s, 本批记录数=%d, Status=%s, Message=%s, ErrorURL=%s",
                    table,
                    recordCount,
                    status,
                    responseJson.getString("Message"),
                    responseJson.getString("ErrorURL")
                )
            );
        }

        long totalRows = responseJson.getLongValue("NumberTotalRows");
        long loadedRows = responseJson.getLongValue("NumberLoadedRows");
        long filteredRows = responseJson.getLongValue("NumberFilteredRows");
        long unselectedRows = responseJson.getLongValue("NumberUnselectedRows");
        if (filteredRows > 0 || (totalRows > 0 && loadedRows < totalRows)) {
            if (log != null) {
                log.warn(
                    String.format(
                        "StreamLoad 存在未写入的行, 目标表=%s, 本批记录数=%d, NumberTotalRows=%d, NumberLoadedRows=%d, " +
                        "NumberFilteredRows=%d, NumberUnselectedRows=%d, ErrorURL=%s",
                        table,
                        recordCount,
                        totalRows,
                        loadedRows,
                        filteredRows,
                        unselectedRows,
                        responseJson.getString("ErrorURL")
                    )
                );
            }
        }
        if (log != null) {
            log.info(
                String.format(
                    "已成功写入 %d 条记录到表 %s（NumberLoadedRows=%d, NumberFilteredRows=%d）",
                    recordCount,
                    targetTable == null ? "" : targetTable.getTable(),
                    loadedRows,
                    filteredRows
                )
            );
        }
        return new LoadStats(loadedRows, filteredRows);
    }

    /**
     * 单次 Stream Load 的实际写入统计。
     */
    public static final class LoadStats {

        private final long loadedRows;
        private final long filteredRows;

        LoadStats(long loadedRows, long filteredRows) {
            this.loadedRows = loadedRows;
            this.filteredRows = filteredRows;
        }

        public long getLoadedRows() {
            return loadedRows;
        }

        public long getFilteredRows() {
            return filteredRows;
        }
    }

    private enum ValueKind {
        TEXT,
        INT,
        DECIMAL,
        DATETIME,
        DATE,
        TIME,
        BOOLEAN,
        OTHER;

        static ValueKind of(String fieldType) {
            if (DBUtils.isTextType(fieldType)) {
                return TEXT;
            }
            String type = fieldType == null ? "" : fieldType.trim().toUpperCase(Locale.ROOT);
            int parameterStart = type.indexOf('(');
            if (parameterStart > 0) {
                type = type.substring(0, parameterStart).trim();
            }
            if ("BOOLEAN".equals(type) || "BOOL".equals(type)) {
                return BOOLEAN;
            }
            if ("DATE".equals(type)) {
                return DATE;
            }
            if ("TIME".equals(type)) {
                return TIME;
            }
            if ("DATETIME".equals(type) || type.endsWith("TIMESTAMP")) {
                return DATETIME;
            }
            if (
                "DECIMAL".equals(type) ||
                type.startsWith("DECIMAL") ||
                "NUMERIC".equals(type) ||
                type.startsWith("NUMERIC") ||
                "NUMBER".equals(type)
            ) {
                return DECIMAL;
            }
            if (type.contains("INT")) {
                return INT;
            }
            return OTHER;
        }

        static void write(JSONWriter writer, ValueKind kind, String rawType, Object value) {
            if (value == null) {
                writer.writeNull();
                return;
            }
            switch (kind) {
                case TEXT:
                    if (value instanceof String) {
                        writer.writeString((String) value);
                        return;
                    }
                    if (value instanceof byte[]) {
                        // MySQL Binlog 的字符串列返回 byte[]；文本目标必须按 UTF-8 解码。
                        // 注意 JSONWriter.writeString(byte[]) 的语义是写数组，不是写字符串，
                        // 直接传 byte[] 会得到 ["97","98","99"] 这类内容，导致 Doris 过滤整行。
                        writer.writeString(new String((byte[]) value, StandardCharsets.UTF_8));
                        return;
                    }
                    if (value instanceof Number || value instanceof Boolean) {
                        writer.writeAny(value);
                        return;
                    }
                    writer.writeString(value.toString());
                    return;
                case INT:
                    if (value instanceof Boolean) {
                        writer.writeInt32((Boolean) value ? 1 : 0);
                        return;
                    }
                    if (value instanceof Integer || value instanceof Short || value instanceof Byte) {
                        writer.writeInt32(((Number) value).intValue());
                        return;
                    }
                    if (value instanceof Long) {
                        writer.writeInt64((Long) value);
                        return;
                    }
                    break;
                case DECIMAL:
                    if (value instanceof Boolean) {
                        writer.writeInt32((Boolean) value ? 1 : 0);
                        return;
                    }
                    if (value instanceof BigDecimal) {
                        writer.writeDecimal((BigDecimal) value);
                        return;
                    }
                    if (value instanceof Integer || value instanceof Short || value instanceof Byte) {
                        writer.writeInt32(((Number) value).intValue());
                        return;
                    }
                    if (value instanceof Long) {
                        writer.writeInt64((Long) value);
                        return;
                    }
                    break;
                case DATETIME:
                    if (value instanceof Timestamp) {
                        writer.writeAny(toLocalDateTimeFast((Timestamp) value));
                        return;
                    }
                    if (value instanceof LocalDateTime) {
                        writer.writeAny(value);
                        return;
                    }
                    if (value instanceof java.util.Date) {
                        writer.writeAny(
                            LocalDateTime.ofInstant(((java.util.Date) value).toInstant(), ZoneOffset.UTC)
                        );
                        return;
                    }
                    break;
                case DATE:
                    if (value instanceof LocalDate) {
                        writer.writeAny(value);
                        return;
                    }
                    if (value instanceof java.sql.Date) {
                        writer.writeAny(((java.sql.Date) value).toLocalDate());
                        return;
                    }
                    if (value instanceof Timestamp) {
                        // Oracle DATE 等 JDBC 日期类型返回 Timestamp（本地墙上时间），
                        // 必须按本地时区取日期；不能像 Binlog 的 java.util.Date 那样按 UTC 还原。
                        writer.writeAny(toLocalDateTimeFast((Timestamp) value).toLocalDate());
                        return;
                    }
                    if (value instanceof LocalDateTime) {
                        writer.writeAny(((LocalDateTime) value).toLocalDate());
                        return;
                    }
                    if (value instanceof java.util.Date) {
                        writer.writeAny(
                            LocalDateTime.ofInstant(((java.util.Date) value).toInstant(), ZoneOffset.UTC).toLocalDate()
                        );
                        return;
                    }
                    break;
                case BOOLEAN:
                    if (value instanceof Boolean) {
                        writer.writeBool((Boolean) value);
                        return;
                    }
                    break;
                default:
                    break;
            }
            // 复杂/少见类型回退到原有归一化逻辑，保证行为兼容。
            writer.writeAny(DBUtils.normalizeParameter(rawType, value));
        }
    }

    /**
     * Timestamp 的快速本地时间转换。
     */
    private static LocalDateTime toLocalDateTimeFast(Timestamp value) {
        return value.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime();
    }

    private static final class ColumnPlan {

        private final String targetName;
        private final String sourceKey;
        private final ValueKind kind;
        private final String rawType;

        private ColumnPlan(String targetName, String sourceKey, ValueKind kind, String rawType) {
            this.targetName = targetName;
            this.sourceKey = sourceKey;
            this.kind = kind;
            this.rawType = rawType;
        }
    }

    private static final class TablePlan {

        private final boolean passthrough;
        private final List<ColumnPlan> columns;
        private final String streamLoadUrl;
        private final String authorization;

        private TablePlan(boolean passthrough, List<ColumnPlan> columns, String streamLoadUrl, String authorization) {
            this.passthrough = passthrough;
            this.columns = columns;
            this.streamLoadUrl = streamLoadUrl;
            this.authorization = authorization;
        }
    }

    private static final class ReusableBuffer extends ByteArrayOutputStream {

        private ReusableBuffer(int size) {
            super(size);
        }

        private byte[] array() {
            return this.buf;
        }
    }
}
