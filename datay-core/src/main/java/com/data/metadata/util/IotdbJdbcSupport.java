package com.data.metadata.util;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Apache IoTDB JDBC 连接辅助方法。
 *
 * <p>IoTDB 2.0 的表模型和树模型共用同一套 JDBC 驱动与 URL 前缀，但语义不同：
 * <ul>
 *   <li>表模型必须通过 {@code sql_dialect=table} 打开，标识符使用双引号；</li>
 *   <li>树模型为默认方言（1.3.x 驱动不识别 {@code sql_dialect} 参数），路径标识符使用反引号；</li>
 *   <li>驱动不随平台预置，连接池从 {@code drivers/iotdb/default} 或
 *       {@code drivers/iotdb_tree/default} 加载用户上传的驱动；</li>
 *   <li>官方发布物提供 {@code iotdb-jdbc-<version>-jar-with-dependencies.jar}，可直接上传。</li>
 * </ul>
 *
 * <p>把 URL 判断、方言标记、驱动 JAR 命名和标识符引用集中在这里，供两个 IoTDB Provider
 * 与对应方言转换器复用。
 */
public final class IotdbJdbcSupport {

    public static final String URL_PREFIX = "jdbc:iotdb:";
    public static final String DRIVER_CLASS = "org.apache.iotdb.jdbc.IoTDBDriver";

    public static final String TYPE_TABLE = "IOTDB";
    public static final String TYPE_TREE = "IOTDB_TREE";

    public static final String SQL_DIALECT_PARAM = "sql_dialect";
    public static final String SQL_DIALECT_TABLE = "table";
    public static final String SQL_DIALECT_TREE = "tree";

    public static final String TABLE_URL_TEMPLATE = "jdbc:iotdb://{host}:{port}?sql_dialect=table";
    public static final String TREE_URL_TEMPLATE = "jdbc:iotdb://{host}:{port}/";

    public static final List<String> TABLE_VERSIONS = List.of("2.0.10", "2.0.11", "2.0.12");
    public static final List<String> TREE_VERSIONS = List.of(
        "1.3.0",
        "1.3.1",
        "1.3.2",
        "1.3.3",
        "1.3.4",
        "1.3.4-1",
        "1.3.5",
        "1.3.6",
        "1.3.7",
        "2.0.10",
        "2.0.11",
        "2.0.12"
    );

    private static final Pattern SQL_DIALECT_PATTERN = Pattern.compile(
        "(?i)(?:^|[?&])" + Pattern.quote(SQL_DIALECT_PARAM) + "=([^&#]*)"
    );
    private static final Pattern SIMPLE_IDENTIFIER = Pattern.compile("[A-Za-z0-9_$]+");

    private IotdbJdbcSupport() {}

    /**
     * 是否为 IoTDB JDBC URL（大小写不敏感）。
     */
    public static boolean isIotdbUrl(String url) {
        return url != null && url.regionMatches(true, 0, URL_PREFIX, 0, URL_PREFIX.length());
    }

    /**
     * 返回 URL 中的 {@code sql_dialect} 参数值；未显式指定时返回 {@code null}。
     */
    public static String sqlDialect(String url) {
        if (url == null || url.isEmpty()) {
            return null;
        }
        Matcher matcher = SQL_DIALECT_PATTERN.matcher(url);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    /**
     * 是否为 IoTDB 表模型 URL（必须显式带 {@code sql_dialect=table}）。
     */
    public static boolean isTableModelUrl(String url) {
        return isIotdbUrl(url) && SQL_DIALECT_TABLE.equalsIgnoreCase(sqlDialect(url));
    }

    /**
     * 是否为 IoTDB 树模型 URL（IoTDB 默认方言，未显式指定 {@code sql_dialect=table}）。
     */
    public static boolean isTreeModelUrl(String url) {
        return isIotdbUrl(url) && !SQL_DIALECT_TABLE.equalsIgnoreCase(sqlDialect(url));
    }

    /**
     * 为表模型连接补齐 {@code sql_dialect=table}；显式指定其它方言时拒绝。
     */
    public static String ensureTableDialect(String url) {
        if (url == null || url.isBlank()) {
            return url;
        }
        String dialect = sqlDialect(url);
        if (dialect == null || dialect.isBlank()) {
            return appendParam(url, SQL_DIALECT_PARAM + "=" + SQL_DIALECT_TABLE);
        }
        if (SQL_DIALECT_TABLE.equalsIgnoreCase(dialect)) {
            return url;
        }
        throw new IllegalArgumentException(
            "IoTDB 表模型数据源仅支持 sql_dialect=table 连接，当前 URL 的 sql_dialect=" +
            dialect +
            "；如需树模型请选择 IOTDB_TREE 数据源类型"
        );
    }

    /**
     * 校验树模型连接不使用表模型方言标记。
     */
    public static String ensureTreeDialect(String url) {
        if (url == null || url.isBlank()) {
            return url;
        }
        if (SQL_DIALECT_TABLE.equalsIgnoreCase(sqlDialect(url))) {
            throw new IllegalArgumentException(
                "IoTDB 树模型数据源不能使用 sql_dialect=table；如需表模型请选择 IOTDB 数据源类型"
            );
        }
        return url;
    }

    /**
     * 官方 JDBC 完整驱动包（含依赖）的文件名。
     */
    public static String driverJarName(String version) {
        return "iotdb-jdbc-" + version + "-jar-with-dependencies.jar";
    }

    /**
     * 版本 -> 驱动 JAR 文件名，供数据源页面的驱动上传提示使用。
     */
    public static Map<String, String> driverJars(List<String> versions) {
        Map<String, String> jars = new LinkedHashMap<>();
        for (String version : versions) {
            jars.put(version, driverJarName(version));
        }
        return jars;
    }

    public static List<String> urlPrefixes() {
        return List.of(URL_PREFIX);
    }

    /**
     * 按列标签读取字符串，列标签不存在时回退到指定下标。兼容不同 IoTDB 版本
     * {@code SHOW}/元数据结果列名大小写或命名差异。
     */
    public static String stringValue(ResultSet resultSet, String label, int fallbackIndex) throws SQLException {
        try {
            return resultSet.getString(label);
        } catch (SQLException e) {
            return resultSet.getString(fallbackIndex);
        }
    }

    // ------------------------------------------------------------------ 标识符

    /**
     * 表模型标识符使用双引号（与驱动 {@code getIdentifierQuoteString()} 一致）。
     */
    public static String quoteTableIdentifier(String identifier) {
        return "\"" + (identifier == null ? "" : identifier.replace("\"", "\"\"")) + "\"";
    }

    /**
     * 仅对无法安全裸写的表模型标识符加双引号。
     */
    public static String quoteTableIdentifierIfNeeded(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return identifier;
        }
        return SIMPLE_IDENTIFIER.matcher(identifier).matches() ? identifier : quoteTableIdentifier(identifier);
    }

    /**
     * 拼接表模型的 {@code schema.table} 限定名，各段分别加双引号。
     */
    public static String qualifiedTable(String schema, String table) {
        StringBuilder qualified = new StringBuilder();
        if (schema != null && !schema.isBlank()) {
            qualified.append(quoteTableIdentifier(schema));
        }
        if (table != null && !table.isBlank()) {
            if (qualified.length() > 0) {
                qualified.append('.');
            }
            qualified.append(quoteTableIdentifier(table));
        }
        return qualified.toString();
    }

    /**
     * 树模型路径标识符使用反引号；仅对包含特殊字符的路径段加引号。
     *
     * <p>例如 {@code root.sg.d1} 保持原样，{@code root.sg.dev-1} 生成
     * {@code root.sg.`dev-1`}。通配符段（{@code *}、{@code **}）不加引号。</p>
     */
    public static String quoteTreePath(String path) {
        if (path == null || path.isBlank()) {
            return path;
        }
        String[] segments = path.split("\\.", -1);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                result.append('.');
            }
            result.append(quoteTreeSegment(segments[i]));
        }
        return result.toString();
    }

    /**
     * 引用树模型的单个标识符（例如测量点/列名），不拆分点号。
     */
    public static String quoteTreeIdentifier(String identifier) {
        if (identifier == null || identifier.isEmpty()) {
            return identifier == null ? "" : identifier;
        }
        return quoteTreeSegment(identifier);
    }

    /**
     * 树模型设备路径前缀加 {@code .**} 通配符，例如 {@code root.sg.**}。
     */
    public static String treePattern(String path) {
        if (path == null || path.isBlank()) {
            return path;
        }
        return quoteTreePath(path) + ".**";
    }

    /**
     * 树模型设备的直属测量点通配符，例如 {@code root.sg.d1.*}。
     *
     * <p>{@code *} 只匹配一层，不包含子设备下的测量点。设备元数据读取与覆盖清理都应使用
     * 该范围，避免把子设备的测量点当作本设备的列，或在清理父设备时误删子设备数据。</p>
     */
    public static String treeDirectPattern(String path) {
        if (path == null || path.isBlank()) {
            return path;
        }
        return quoteTreePath(path) + ".*";
    }

    /**
     * 拼接树模型设备路径（schema 为数据库路径，table 为设备相对路径）。
     */
    public static String treeDevicePath(String schema, String table) {
        if (schema == null || schema.isBlank()) {
            return table == null ? "" : table;
        }
        if (table == null || table.isBlank()) {
            return schema;
        }
        return schema + "." + table;
    }

    private static String quoteTreeSegment(String segment) {
        if (segment == null || segment.isEmpty() || "*".equals(segment) || "**".equals(segment)) {
            return segment == null ? "" : segment;
        }
        if (SIMPLE_IDENTIFIER.matcher(segment).matches()) {
            return segment;
        }
        return "`" + segment.replace("`", "``") + "`";
    }

    private static String appendParam(String url, String param) {
        int fragmentIndex = url.indexOf('#');
        String base = fragmentIndex >= 0 ? url.substring(0, fragmentIndex) : url;
        String fragment = fragmentIndex >= 0 ? url.substring(fragmentIndex) : "";
        String separator;
        if (!base.contains("?")) {
            separator = "?";
        } else if (base.endsWith("?") || base.endsWith("&")) {
            separator = "";
        } else {
            separator = "&";
        }
        return base + separator + param + fragment;
    }
}
