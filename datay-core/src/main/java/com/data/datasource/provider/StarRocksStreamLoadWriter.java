package com.data.datasource.provider;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONWriter;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.StarRocksConverter;
import org.apache.http.client.methods.HttpPut;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * StarRocks Stream Load 写入器。
 *
 * <p>复用 {@link DorisStreamLoadWriter} 的 HTTP 连接、批量序列化和响应校验逻辑，
 * 并针对 StarRocks 做两处适配：</p>
 * <ul>
 *   <li>删除通过 {@code columns: key1,key2,__op='delete'} 声明，而不是 Doris 的
 *       {@code merge_type=DELETE}，仅 PRIMARY KEY 表支持该语义；</li>
 *   <li>StarRocks 的 JSON Stream Load 不支持 BINARY/VARBINARY，遇到包含二进制列的表
 *       时由 Provider 回退到通用 JDBC 写入，保证数据正确。</li>
 * </ul>
 */
public final class StarRocksStreamLoadWriter extends DorisStreamLoadWriter {

    public static final StarRocksStreamLoadWriter INSTANCE = new StarRocksStreamLoadWriter();

    private StarRocksStreamLoadWriter() {
        super("StarRocks");
    }

    @Override
    protected void applyDeleteHeaders(HttpPut put, List<String> targetColumns, String mergeType) throws IOException {
        if (targetColumns == null || targetColumns.isEmpty()) {
            throw new IOException("StarRocks StreamLoad DELETE 缺少主键列，无法构造 __op='delete' 请求");
        }
        StringBuilder columns = new StringBuilder();
        for (String column : targetColumns) {
            if (columns.length() > 0) {
                columns.append(',');
            }
            columns.append('`').append(column.replace("`", "``")).append('`');
        }
        columns.append(",__op='delete'");
        put.setHeader("columns", columns.toString());
    }

    /**
     * StarRocks JSON Stream Load 会把字符串原样写入 JSON 列（变成 JSON 字符串），
     * 而 JDBC setString 会按 JSON 文本解析。因此这里把 JSON 列值还原为原始 JSON 结构再写入。
     */
    @Override
    protected boolean writeCustomValue(JSONWriter writer, String rawType, Object value) {
        if (!isJsonType(rawType)) {
            return false;
        }
        if (value == null) {
            writer.writeNull();
            return true;
        }
        String json;
        if (value instanceof byte[] bytes) {
            json = new String(bytes, StandardCharsets.UTF_8);
        } else {
            // PostgreSQL JSONB 等驱动会返回 PGobject，其 toString() 才是真实 JSON 文本，
            // 直接 writeAny 会被当成普通 Bean 输出 type/value 包装对象。
            json = value.toString();
        }
        try {
            writer.writeAny(JSON.parse(json));
        } catch (RuntimeException e) {
            writer.writeString(json);
        }
        return true;
    }

    private boolean isJsonType(String rawType) {
        if (rawType == null) {
            return false;
        }
        String type = rawType.trim().toUpperCase(Locale.ROOT);
        int parameterStart = type.indexOf('(');
        if (parameterStart > 0) {
            type = type.substring(0, parameterStart).trim();
        }
        return "JSON".equals(type) || "JSONB".equals(type);
    }

    @Override
    protected boolean supportsGzipCompression() {
        // StarRocks Stream Load 支持 Content-Encoding: gzip；Doris 2.x JSON Stream Load 不支持。
        return true;
    }

    @Override
    protected boolean supportsColumnType(ColumnMeta column) {
        if (column == null) {
            return true;
        }
        String type = column.getType() == null ? "" : column.getType().trim().toUpperCase(Locale.ROOT);
        int parameterStart = type.indexOf('(');
        if (parameterStart > 0) {
            type = type.substring(0, parameterStart).trim();
        }
        return !(type.startsWith("BINARY") || type.startsWith("VARBINARY") || type.startsWith("BLOB"));
    }

    @Override
    public boolean supports(TableMeta table, String eventType) {
        if (!super.supports(table, eventType)) {
            return false;
        }
        String type = eventType == null ? "" : eventType.trim().toUpperCase(Locale.ROOT);
        if ("UPDATE".equals(type) || "DELETE".equals(type)) {
            // StarRocks UNIQUE KEY 表不支持 Stream Load 的 __op='delete'（会被当成整行 upsert），
            // 这类表继续回退通用 JDBC 的 REPLACE/DELETE。
            String tableModel = table.getOptions() == null
                ? null
                : table.getOptions().get(StarRocksConverter.OPTION_TABLE_MODEL);
            if (tableModel != null && "UNIQUE".equalsIgnoreCase(tableModel.trim())) {
                return false;
            }
        }
        return true;
    }
}
