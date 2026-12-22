package com.data.datasource.provider;

import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GBase 8s 事务型数据库 Provider（南大通用，基于 Informix 技术栈）。
 *
 * <p>数据库层级为 {@code database → owner(schema) → table}，JDBC 元数据以
 * {@code (catalog=null, schema, table)} 组合读取。连接串形如
 * {@code jdbc:gbasedbt-sqli://host:9088/database:GBASEDBTSERVER=server;DB_LOCALE=zh_CN.utf8}，
 * 驱动类为 {@code com.gbasedbt.jdbc.Driver}。
 *
 * <p>驱动未随平台预置，需由用户上传 {@code gbasedbtjdbc_3.6.*.jar}（见
 * {@code DriverStore}），保存到 {@code drivers/gbase8s/default/}。
 *
 * <p>GBase 8s 未加引号的标识符折叠为小写；使用双引号标识符时需要连接参数
 * {@code DELIMIDENT=y}，Provider 会在缺省时自动追加。行数限制使用
 * {@code SELECT FIRST n}，不支持 {@code LIMIT}。
 */
@DataSourceRegister("gbase8s")
public class Gbase8sDataSourceProvider extends JdbcDataSourceProvider {

    private static final String[] TABLE_TYPES = new String[] { "TABLE", "VIEW" };

    /** 双引号标识符开关。 */
    static final String DELIMIDENT_PARAM = "DELIMIDENT";

    /** 已携带 {@code :key=value} / {@code ;key=value} / {@code ?key=value} 连接参数的 URL。 */
    private static final Pattern URL_WITH_PARAMS =
        Pattern.compile("(?i)^jdbc:gbasedbt-sqli://[^/:;]+(?::\\d+)?(?:/[^:;?]*)?([:;?].*)?$");

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return descriptorOf(DBType.GBASE8S)
            .setDefaultPort("9088")
            .setCategory("relational")
            .setCategories(List.of("relational"))
            .setVendor("GBase")
            .setIcon("/content/images/gbase8s.svg")
            .setSqlDialect("sql")
            .setSqlFormatterDialect("sql");
    }

    @Override
    public String getTestQuery() {
        return "SELECT 1 FROM systables WHERE tabid = 1";
    }

    /**
     * GBase 8s 使用 {@code SELECT FIRST n} 限制返回行数，不支持 {@code LIMIT}。
     */
    @Override
    public String applyRowLimit(String sql, int limit) {
        if (sql == null || limit <= 0) {
            return sql;
        }
        String trimmed = sql.stripLeading();
        if (trimmed.regionMatches(true, 0, "SELECT", 0, "SELECT".length())
            && (trimmed.length() == "SELECT".length() || Character.isWhitespace(trimmed.charAt("SELECT".length())))) {
            int selectIndex = sql.length() - trimmed.length();
            return sql.substring(0, selectIndex) + trimmed.substring(0, "SELECT".length())
                + " FIRST " + limit + trimmed.substring("SELECT".length());
        }
        // 非 SELECT 开头（如 WITH）使用派生表包装
        return "SELECT FIRST " + limit + " * FROM (" + sql + ") gbase8s_dt";
    }

    @Override
    protected String previewSelectSql(String qualifiedTable, int limit) {
        return "SELECT FIRST " + limit + " * FROM " + qualifiedTable;
    }

    @Override
    public Connection openConnection(DatasourceInfo info) throws SQLException {
        return super.openConnection(withResolvedUrl(info));
    }

    /**
     * 把扩展参数（GBASEDBTSERVER / DB_LOCALE / CLIENT_LOCALE 等）合并进 JDBC URL，
     * 兼容通过 API 保存、未由前端拼接扩展参数的场景。
     */
    @Override
    public String resolveJdbcUrl(String url) {
        return mergeConnectionParams(url, null);
    }

    private DatasourceInfo withResolvedUrl(DatasourceInfo info) {
        if (info == null) {
            return null;
        }
        String merged = mergeConnectionParams(info.getUrl(), info.getExtraParams());
        if (merged == null || merged.equals(info.getUrl())) {
            return info;
        }
        DatasourceInfo copy = new DatasourceInfo();
        copy.setType(info.getType());
        copy.setVersion(info.getVersion());
        copy.setHostname(info.getHostname());
        copy.setPort(info.getPort());
        copy.setUrl(merged);
        copy.setUsername(info.getUsername());
        copy.setPassword(info.getPassword());
        copy.setDriver(info.getDriver());
        copy.setDbschema(info.getDbschema());
        copy.setExtraParams(info.getExtraParams());
        return copy;
    }

    /**
     * 合并连接参数：已存在于 URL 中的键不重复追加，缺少 {@code DELIMIDENT} 时补充 {@code y}。
     */
    static String mergeConnectionParams(String url, Map<String, String> extraParams) {
        if (url == null || url.isBlank()) {
            return url;
        }
        Map<String, String> missing = new LinkedHashMap<>();
        if (extraParams != null) {
            extraParams.forEach((key, value) -> {
                if (key != null && !key.isBlank() && value != null && !value.isBlank()
                    && !key.startsWith("jdbc.") && !hasParam(url, key)) {
                    missing.put(key.trim(), value.trim());
                }
            });
        }
        if (!hasParam(url, DELIMIDENT_PARAM)) {
            missing.putIfAbsent(DELIMIDENT_PARAM, "y");
        }
        if (missing.isEmpty()) {
            return url;
        }
        StringBuilder merged = new StringBuilder(url);
        boolean first = !hasConnectionParams(url);
        for (Map.Entry<String, String> entry : missing.entrySet()) {
            merged.append(first ? ':' : ';').append(entry.getKey()).append('=').append(entry.getValue());
            first = false;
        }
        return merged.toString();
    }

    private static boolean hasConnectionParams(String url) {
        Matcher matcher = URL_WITH_PARAMS.matcher(url);
        return matcher.matches() && matcher.group(1) != null && !matcher.group(1).isEmpty();
    }

    private static boolean hasParam(String url, String key) {
        return Pattern
            .compile("(?i)(?:^|[;:?])" + Pattern.quote(key) + "=")
            .matcher(url)
            .find();
    }

    @Override
    public DatasourceInfo parseConnectionUrl(DatasourceInfo info) {
        if (info == null || info.getUrl() == null || info.getUrl().isBlank()) {
            return null;
        }
        Matcher matcher = Pattern
            .compile("(?i)jdbc:gbasedbt-sqli://([^:/;?]+)(?::(\\d+))?(?:/([^:;?]+))?")
            .matcher(info.getUrl());
        if (!matcher.find()) {
            return null;
        }
        DatasourceInfo parsed = new DatasourceInfo();
        parsed.setType(info.getType());
        parsed.setUrl(info.getUrl());
        parsed.setUsername(info.getUsername());
        parsed.setPassword(info.getPassword());
        parsed.setExtraParams(info.getExtraParams());
        parsed.setDbschema(info.getDbschema());
        parsed.setHostname(matcher.group(1));
        parsed.setPort(matcher.group(2));
        if (matcher.group(3) != null && !matcher.group(3).isBlank()) {
            parsed.setDatabase(matcher.group(3));
        }
        return parsed;
    }

    @Override
    public String normalizeTargetTableName(DatasourceInfo info, String tableName) {
        // GBase 8s 未加引号的标识符折叠为小写，自动建表与后续 DML 保持一致
        return tableName == null ? null : tableName.toLowerCase(Locale.ROOT);
    }

    /**
     * 未加引号的标识符折叠为小写；混合大小写源表需要加双引号。
     */
    @Override
    public String quoteSourceTableName(String tableName) {
        if (tableName == null || tableName.isBlank() || tableName.matches("[a-z_][a-z0-9_$]*")) {
            return tableName;
        }
        return quoteSourceIdentifier(tableName);
    }

    /**
     * 读取 owner（schema）列表。
     *
     * <p>部分 GBase 8s 驱动版本的 {@code DatabaseMetaData.getSchemas()} 返回空结果，
     * 此时回退到 {@code systables.owner}，保证元数据树仍可选择 owner。</p>
     */
    @Override
    public List<String> getSchemas(Connection conn) throws SQLException {
        List<String> schemas;
        try {
            schemas = super.getSchemas(conn);
        } catch (SQLException e) {
            // 驱动未实现 getSchemas() 时回退到 systables
            schemas = List.of();
        }
        if (!schemas.isEmpty()) {
            return schemas;
        }
        List<String> owners = new ArrayList<>();
        try (
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT DISTINCT owner FROM systables WHERE tabid > 99 ORDER BY owner"
            )
        ) {
            while (rs.next()) {
                String owner = rs.getString(1);
                if (owner != null && !owner.isBlank()) {
                    owners.add(owner);
                }
            }
        }
        return owners;
    }

    @Override
    public List<TableMeta> getTables(Connection conn, String schema, Integer limit, String search) throws SQLException {
        return JdbcMetadata.readTableList(conn, null, schema, TABLE_TYPES, limit, search, false);
    }

    @Override
    public TableMeta getTableMeta(Connection conn, String schema, String table) throws SQLException {
        TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, null, schema, table);
        tableMeta.setDbType(typeName());
        return tableMeta;
    }

    @Override
    public TableMeta getTableDetail(Connection conn, String schema, String table) throws SQLException {
        TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, null, schema, table);
        tableMeta.setDbType(typeName());
        tableMeta.setComment(JdbcMetadata.getTableComment(conn, null, schema, table));
        tableMeta.setIndexes(JdbcMetadata.getTableIndexes(conn, null, schema, table));
        return tableMeta;
    }

    @Override
    public boolean tableExists(Connection conn, String schema, String table) throws SQLException {
        return tableExists(conn, null, schema, table);
    }
}
