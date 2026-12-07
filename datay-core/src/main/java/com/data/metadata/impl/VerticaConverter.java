package com.data.metadata.impl;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Vertica 方言转换器。
 *
 * <p>Vertica 的 SQL 语法与 PostgreSQL 非常接近（双引号标识符、{@code LIMIT}、
 * {@code TRUNCATE}、{@code COMMENT ON}），因此复用 {@link PostgresqlConverter}
 * 的数值、字符、时间、布尔映射，仅对 Vertica 不支持的 PostgreSQL 专有类型做降级：
 * <ul>
 *   <li>{@code BYTEA} → {@code VARBINARY}</li>
 *   <li>{@code BIT} → {@code VARBINARY}</li>
 *   <li>{@code MONEY} → {@code NUMERIC}</li>
 *   <li>{@code TEXT}、{@code XML}、{@code JSONB}、{@code CIDR}、{@code INET}、
 *       {@code MACADDR} 以及几何类型 → {@code LONG VARCHAR}</li>
 *   <li>{@code SERIAL}/{@code BIGSERIAL} → {@code INTEGER}/{@code BIGINT}</li>
 * </ul>
 *
 * <p>Vertica 不支持 {@code ON CONFLICT}，因此 UPSERT/REPLACE 明确抛出异常，而不是生成
 * 不可执行的 SQL；写入请使用 INSERT/APPEND/DELETE 或 {@code SqlSink}。
 */
public class VerticaConverter extends PostgresqlConverter {

    @Override
    public ColumnMeta toTargetColumnType(ColumnMeta columnMeta) {
        if (columnMeta == null) {
            return null;
        }
        // PostgreSQL 源端的 BYTEA/JSONB/几何类型等不在通用类型映射表中，
        // 先转换成 PostgreSQL 方言可识别的等价类型，再交给父类做标准映射。
        ColumnMeta target = super.toTargetColumnType(preprocessSourceColumn(columnMeta));
        if (target == null) {
            return null;
        }
        target.setType(toVerticaType(target.getType()));
        return target;
    }

    @Override
    public String generateUpsertSQL(TableMeta tableMeta) {
        throw new UnsupportedOperationException(
            "Vertica 数据源暂不支持 UPSERT 写入：Vertica 不支持 ON CONFLICT，请改用 INSERT/APPEND 或 SqlSink。"
        );
    }

    @Override
    public String generateReplaceSQL(TableMeta tableMeta) {
        throw new UnsupportedOperationException(
            "Vertica 数据源暂不支持 REPLACE 写入：请改用 INSERT/APPEND 或 SqlSink。"
        );
    }

    /**
     * Vertica 对 {@code LONG VARCHAR}、{@code BOOLEAN} 的参数绑定与 PostgreSQL 不同：
     * 前者不在 {@code DBUtils} 的文本类型识别范围内，后者不应使用 PostgreSQL 的
     * {@code Types.OTHER} 绑定。这里统一按 Vertica 驱动可识别的方式下发。
     */
    @Override
    public void bindParameter(PreparedStatement statement, int index, ColumnMeta column, Object value) throws SQLException {
        String type = column.getType() == null ? "" : column.getType().toUpperCase(Locale.ROOT).trim();
        if (type.startsWith("LONG VARCHAR")) {
            if (value == null) {
                statement.setString(index, null);
            } else if (value instanceof byte[] bytes) {
                statement.setString(index, new String(bytes, StandardCharsets.UTF_8));
            } else if (value instanceof Map || value instanceof List) {
                statement.setString(index, com.alibaba.fastjson2.JSON.toJSONString(value));
            } else {
                statement.setString(index, value.toString());
            }
            return;
        }
        if ("BOOLEAN".equals(type) || "BOOL".equals(type)) {
            statement.setObject(index, toBooleanValue(value));
            return;
        }
        super.bindParameter(statement, index, column, value);
    }

    private static Boolean toBooleanValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue() != 0;
        }
        String text = value.toString().trim().toLowerCase(Locale.ROOT);
        return "true".equals(text) || "1".equals(text) || "yes".equals(text) || "t".equals(text);
    }

    @Override
    public ColumnMeta normalizeSourceColumn(ColumnMeta sourceColumn, String targetDbType) {
        ColumnMeta normalized = super.normalizeSourceColumn(sourceColumn, targetDbType);
        if (normalized == null) {
            return null;
        }
        String type = normalized.getType();
        if (type == null || type.isBlank()) {
            return normalized;
        }
        String base = DatabaseConverter.stripTypeParameters(type.trim().toUpperCase(Locale.ROOT));
        String replacement = switch (base) {
            case "LONG VARCHAR" -> "TEXT";
            case "LONG VARBINARY" -> "VARBINARY";
            case "TIMESTAMPTZ" -> "TIMESTAMP WITH TIME ZONE";
            case "GEOMETRY", "GEOGRAPHY" -> "TEXT";
            default -> null;
        };
        return replacement == null ? normalized : copyWithType(normalized, replacement);
    }

    /**
     * 将 PostgreSQL 专有源类型替换为父类能够识别的等价类型，避免父类因查不到映射
     * 而统一退化成 {@code VARCHAR}。
     */
    private static ColumnMeta preprocessSourceColumn(ColumnMeta source) {
        String type = source.getType();
        if (type == null || type.isBlank()) {
            return source;
        }
        String base = DatabaseConverter.stripTypeParameters(type.trim().toUpperCase(Locale.ROOT));
        String replacement;
        switch (base) {
            case "BYTEA":
                replacement = "VARBINARY";
                break;
            case "BIT":
                // 单 bit 在父类中会转成 BOOLEAN，保留原类型；多 bit 降级为二进制。
                if (source.getLength() <= 1) {
                    return source;
                }
                replacement = "VARBINARY";
                break;
            case "MONEY":
                replacement = "NUMERIC";
                break;
            case "XML":
            case "JSONB":
            case "CIDR":
            case "INET":
            case "MACADDR":
            case "POINT":
            case "LINE":
            case "LSEG":
            case "BOX":
            case "PATH":
            case "POLYGON":
            case "CIRCLE":
                replacement = "TEXT";
                break;
            default:
                return source;
        }
        return copyWithType(source, replacement);
    }

    private static ColumnMeta copyWithType(ColumnMeta source, String type) {
        ColumnMeta copy = new ColumnMeta(
            source.getName(),
            type,
            source.getLength(),
            source.getPrecision(),
            source.getScale()
        );
        copy.setNullable(source.isNullable());
        copy.setDefaultValue(source.getDefaultValue());
        copy.setComment(source.getComment());
        copy.setPrimaryKey(source.isPrimaryKey());
        copy.setTypeDefinition(source.getTypeDefinition());
        return copy;
    }

    /**
     * 将 PostgreSQL 方言产出的类型转换为 Vertica 可识别的类型；未知类型原样返回。
     */
    static String toVerticaType(String type) {
        if (type == null || type.isBlank()) {
            return type;
        }
        String upper = type.trim().toUpperCase(Locale.ROOT);
        String base = DatabaseConverter.stripTypeParameters(upper);
        switch (base) {
            case "BYTEA":
            case "BIT":
                return "VARBINARY";
            case "MONEY":
                return "NUMERIC";
            case "TEXT":
                return "LONG VARCHAR";
            case "SERIAL":
            case "SERIAL4":
                return "INTEGER";
            case "SMALLSERIAL":
            case "SERIAL2":
                return "SMALLINT";
            case "BIGSERIAL":
            case "SERIAL8":
                return "BIGINT";
            case "XML":
            case "JSONB":
            case "CIDR":
            case "INET":
            case "MACADDR":
            case "POINT":
            case "LINE":
            case "LSEG":
            case "BOX":
            case "PATH":
            case "POLYGON":
            case "CIRCLE":
                return "LONG VARCHAR";
            default:
                return type;
        }
    }
}
