package com.data.datasource.provider.milvus;

import cn.hutool.json.JSONObject;
import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.PreviewStatement;
import com.data.job.DatasourceInfo;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TypeConverter;
import java.util.List;

/**
 * Milvus 向量数据库数据源提供者（非 JDBC）。
 *
 * <p>通过 Milvus RESTful API v2 访问（默认 {@code http://host:19530}）：
 * <ul>
 *   <li>元数据：{@code /v2/vectordb/databases/list} 列数据库，
 *       {@code /v2/vectordb/collections/list} 列集合，
 *       {@code /v2/vectordb/collections/describe} 读取字段与索引；</li>
 *   <li>查询：JSON 信封提交标量查询（{@code entities/query}）或向量检索（{@code entities/search}）；</li>
 *   <li>写入：{@code entities/insert} / {@code entities/upsert} / {@code collections/truncate}。</li>
 * </ul>
 *
 * <p>database 映射为 schema，collection 映射为 table，field 映射为 column。
 * 不引入 gRPC / protobuf 依赖，避免与平台其它向量/Arrow 组件产生版本冲突。
 */
@DataSourceRegister("milvus")
public class MilvusDataSourceProvider implements DataSourceProvider {

    public static final String TYPE = "MILVUS";

    /** Milvus 默认数据库名。 */
    public static final String DEFAULT_DATABASE = "default";

    @Override
    public String providerId() {
        return "milvus";
    }

    @Override
    public List<DataSourceTypeDescriptor> descriptors() {
        return List.of(
            new DataSourceTypeDescriptor()
                .setType(TYPE)
                .setDisplayName("Milvus")
                .setJdbc(false)
                .setDefaultPort("19530")
                .setVendor("Zilliz")
                .setSupportedVersions(List.of("2.4", "2.5", "2.6"))
                .setCategories(List.of("vector"))
                .setIcon("milvus")
                .setCapabilities(java.util.Map.of("query", true, "write", true, "vector", true))
        );
    }

    @Override
    public boolean supports(String type) {
        return TYPE.equalsIgnoreCase(type);
    }

    @Override
    public boolean supportsUrl(String url) {
        if (url == null) {
            return false;
        }
        String normalized = url.trim().toLowerCase();
        // 仅在 URL 带 milvus:// 协议时参与自动识别；http(s) 端点由用户显式选择 MILVUS 类型，
        // 避免与 Elasticsearch / InfluxDB 等同样使用 HTTP 的数据源产生歧义。
        return normalized.startsWith("milvus://");
    }

    @Override
    public DataSourceConnection connect(DatasourceInfo info) {
        return new MilvusConnection(info);
    }

    /**
     * Milvus 预览以 JSON 信封提交标量查询，不使用 SQL。
     */
    @Override
    public PreviewStatement buildPreviewStatement(DatasourceInfo info, String schema, String table, int limit) {
        JSONObject envelope = new JSONObject();
        String database = resolveDatabase(info, schema);
        if (database != null && !database.isBlank()) {
            envelope.set("database", database);
        }
        envelope.set("collection", table);
        envelope.set("filter", "");
        envelope.set("limit", limit);
        String displayTable = database == null || database.isBlank() ? table : database + "." + table;
        return new PreviewStatement(envelope.toString(), displayTable);
    }

    @Override
    public TypeConverter typeConverter(String type) {
        return DatabaseConverter.getCommonConverter();
    }

    private static String resolveDatabase(DatasourceInfo info, String schema) {
        if (schema != null && !schema.isBlank()) {
            return schema.trim();
        }
        if (info != null && info.getDbschema() != null && !info.getDbschema().isBlank()) {
            return info.getDbschema().trim();
        }
        return DEFAULT_DATABASE;
    }
}