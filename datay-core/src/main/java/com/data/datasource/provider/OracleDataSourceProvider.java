package com.data.datasource.provider;

import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Oracle 数据源 Provider，复用 {@link JdbcDataSourceProvider} 的 JDBC 标准能力。
 *
 * <p>Oracle 的 schema 即用户，表元数据以 {@code (null, schema, table)} 组合读取；
 * 连通性测试使用 {@code SELECT 1 FROM DUAL}。
 */
@DataSourceRegister("oracle")
public class OracleDataSourceProvider extends JdbcDataSourceProvider {

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return descriptorOf(DBType.ORACLE);
    }

    @Override
    public Map<String, String> dataSourceProperties() {
        Map<String, String> props = new LinkedHashMap<>();
        props.put("oracle.jdbc.ReadTimeout", "30000");
        props.put("oracle.net.CONNECT_TIMEOUT", "10000");
        // Oracle JDBC 默认不返回 REMARKS，开启后 DatabaseMetaData 才能读取表/字段注释
        props.put("oracle.jdbc.remarksReporting", "true");
        return props;
    }

    @Override
    public String getTestQuery() {
        return "SELECT 1 FROM DUAL";
    }

    /**
     * Oracle 会把未加引号的标识符折叠为大写；混合大小写源表需要加双引号。
     */
    @Override
    public String quoteSourceTableName(String tableName) {
        if (tableName == null || tableName.isBlank() || tableName.matches("[A-Z_][A-Z0-9_$#]*")) {
            return tableName;
        }
        return quoteSourceIdentifier(tableName);
    }

    /**
     * Oracle 的 {@code TIMESTAMP WITH [LOCAL] TIME ZONE} 在旧驱动下返回
     * {@code oracle.sql.TIMESTAMPTZ}/{@code TIMESTAMPLTZ} 专有类型，默认 toString 是对象地址。
     * 这里统一读取为 {@link OffsetDateTime}（或退回 {@link java.sql.Timestamp}），让查询预览可读。
     */
    @Override
    public Object readQueryValue(ResultSet rs, int index, int sqlType, String typeName) throws SQLException {
        if (isTimestampWithTimeZone(sqlType, typeName)) {
            try {
                return rs.getObject(index, OffsetDateTime.class);
            } catch (SQLException | AbstractMethodError | UnsupportedOperationException ignored) {
                // 旧版驱动不支持 java.time，退回标准时间读取
            }
            try {
                return rs.getTimestamp(index);
            } catch (SQLException ignored) {
                // 继续走通用读取
            }
        }
        return super.readQueryValue(rs, index, sqlType, typeName);
    }

    /**
     * Oracle JDBC 默认把 {@code CLOB} 读成 {@link java.sql.Clob}，直接参与 JSON 序列化或
     * DuckDB 写入时会变成对象地址（如 {@code oracle.sql.CLOB@1a2b}），导致数据比对出现假差异。
     * 这里统一转成字符串，BLOB 仍保留为 JDBC Blob，由下游按二进制读取。
     */
    @Override
    public Object normalizeReadValue(ColumnMeta column, Object value) {
        if (value instanceof java.sql.Clob) {
            return clobToString((java.sql.Clob) value);
        }
        if (value != null && value.getClass().getName().startsWith("oracle.sql.")) {
            // oracle.sql.TIMESTAMP / DATE 等专有 Datum 直接参与 JSON 序列化会变成二进制，
            // 写入 MySQL 等目标库时被当作字节串，报 Incorrect datetime value。
            // 统一转成标准 java.sql.Timestamp，保证跨库写入和比对拿到可读时间。
            Object normalized = oracleDatumToTimestamp(value);
            if (normalized != null) {
                return normalized;
            }
        }
        return value;
    }

    private static Object oracleDatumToTimestamp(Object value) {
        // TIMESTAMPTZ/TIMESTAMPLTZ 没有无参的 timestampValue()/stringValue(Connection)，
        // 直接反射会失败并保留 oracle.sql.* 专有对象，导致下游 DuckDB 等写入失败。
        String className = value.getClass().getName();
        if (className.endsWith("TIMESTAMPTZ") || className.endsWith("TIMESTAMPLTZ")) {
            Object offsetDateTime = invokeNoArg(value, "toOffsetDateTime", "offsetDateTimeValue");
            if (offsetDateTime != null) {
                return offsetDateTime;
            }
            Object localDateTime = invokeNoArg(value, "toLocalDateTime", "localDateTimeValue");
            if (localDateTime != null) {
                return localDateTime;
            }
        }
        try {
            Method timestampValue = value.getClass().getMethod("timestampValue");
            Object timestamp = timestampValue.invoke(value);
            if (timestamp instanceof java.sql.Timestamp) {
                return timestamp;
            }
        } catch (ReflectiveOperationException ignored) {
            // 继续尝试 stringValue
        }
        try {
            Method stringValue = value.getClass().getMethod("stringValue");
            Object text = stringValue.invoke(value);
            if (text instanceof String) {
                return text;
            }
        } catch (ReflectiveOperationException ignored) {
            // 保持原值
        }
        return null;
    }

    /**
     * 反射调用无参方法，按给定顺序返回第一个非空结果。
     */
    private static Object invokeNoArg(Object target, String... methodNames) {
        for (String methodName : methodNames) {
            try {
                Method method = target.getClass().getMethod(methodName);
                Object result = method.invoke(target);
                if (result != null) {
                    return result;
                }
            } catch (ReflectiveOperationException ignored) {
                // 尝试下一个方法
            }
        }
        return null;
    }

    private static String clobToString(java.sql.Clob clob) {
        try {
            long length = clob.length();
            if (length <= 0) {
                return "";
            }
            if (length <= Integer.MAX_VALUE) {
                return clob.getSubString(1, (int) length);
            }
        } catch (SQLException ignored) {
            // 超长或驱动限制时退回流式读取
        }
        try (java.io.Reader reader = clob.getCharacterStream()) {
            StringBuilder builder = new StringBuilder();
            char[] buffer = new char[8192];
            int read;
            while ((read = reader.read(buffer)) != -1) {
                builder.append(buffer, 0, read);
            }
            return builder.toString();
        } catch (Exception e) {
            return clob.toString();
        }
    }

    private static boolean isTimestampWithTimeZone(int sqlType, String typeName) {
        if (sqlType == Types.TIMESTAMP_WITH_TIMEZONE) {
            return true;
        }
        if (typeName == null) {
            return false;
        }
        String normalized = typeName.toUpperCase(Locale.ROOT);
        return normalized.contains("TIMESTAMP WITH TIME ZONE") || normalized.contains("TIMESTAMP WITH LOCAL TIME ZONE");
    }

    /**
     * Oracle 未加引号的标识符会折叠为大写，而 JDBC 元数据查询是大小写敏感的。
     * 表搜索框输入小写关键字时，先按原样查询，再补一次大写查询并合并结果，
     * 兼容默认大写对象与显式小写引号对象。
     */
    @Override
    public List<TableMeta> getTables(Connection conn, String schema, Integer limit, String search) throws SQLException {
        if (search == null || search.isEmpty()) {
            return super.getTables(conn, schema, limit, search);
        }
        Map<String, TableMeta> merged = new LinkedHashMap<>();
        for (TableMeta table : super.getTables(conn, schema, limit, search)) {
            merged.putIfAbsent(tableKey(table), table);
        }
        String upperSearch = search.toUpperCase(Locale.ROOT);
        if (!upperSearch.equals(search)) {
            for (TableMeta table : super.getTables(conn, schema, limit, upperSearch)) {
                merged.putIfAbsent(tableKey(table), table);
            }
        }
        List<TableMeta> tables = new ArrayList<>(merged.values());
        if (limit != null && limit > 0 && tables.size() > limit) {
            return new ArrayList<>(tables.subList(0, limit));
        }
        return tables;
    }

    private static String tableKey(TableMeta table) {
        return (table.getSchema() == null ? "" : table.getSchema()) + "." + table.getTable();
    }

    /**
     * Oracle 11g 不支持 {@code FETCH FIRST} / {@code LIMIT}，使用 {@code ROWNUM} 包装以兼容各版本。
     */
    @Override
    public String applyRowLimit(String sql, int limit) {
        return wrapWithRownumRowLimit(sql, limit);
    }

    @Override
    protected String previewSelectSql(String qualifiedTable, int limit) {
        return "SELECT * FROM " + qualifiedTable + " WHERE ROWNUM <= " + limit;
    }

    @Override
    public TableMeta getTableMeta(Connection conn, String schema, String table) throws SQLException {
        TableMeta tableMeta = readTableMetaWithCaseFallback(conn, schema, table);
        tableMeta.setDbType(typeName());
        return tableMeta;
    }

    @Override
    public TableMeta getTableDetail(Connection conn, String schema, String table) throws SQLException {
        TableMeta tableMeta = readTableMetaWithCaseFallback(conn, schema, table);
        tableMeta.setDbType(typeName());
        tableMeta.setComment(JdbcMetadata.getTableComment(conn, null, tableMeta.getSchema(), tableMeta.getTable()));
        tableMeta.setIndexes(JdbcMetadata.getTableIndexes(conn, null, tableMeta.getSchema(), tableMeta.getTable()));
        return tableMeta;
    }

    @Override
    public boolean tableExists(Connection conn, String schema, String table) throws SQLException {
        if (table == null || table.isBlank()) {
            return false;
        }
        for (String schemaCandidate : identifierCandidates(schema)) {
            for (String tableCandidate : identifierCandidates(table)) {
                if (JdbcDataSourceProvider.tableExists(conn, null, schemaCandidate, tableCandidate)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Oracle 未加引号的标识符会折叠为大写，但 JDBC 元数据查询区分大小写。
     * 因此对表结构读取也按「原值 -> 大写」依次尝试，兼容 MySQL 等源库传过来的小写表名。
     */
    private TableMeta readTableMetaWithCaseFallback(Connection conn, String schema, String table) throws SQLException {
        SQLException lastError = null;
        for (String schemaCandidate : identifierCandidates(schema)) {
            for (String tableCandidate : identifierCandidates(table)) {
                try {
                    return JdbcMetadata.readTableMeta(conn, null, schemaCandidate, tableCandidate);
                } catch (SQLException e) {
                    // 当前大小写组合不存在时继续尝试，全部失败后抛出最后一次异常
                    lastError = e;
                }
            }
        }
        if (lastError != null) {
            throw lastError;
        }
        throw new SQLException("Table " + table + " not found.");
    }

    private static List<String> identifierCandidates(String identifier) {
        List<String> candidates = new ArrayList<>(2);
        candidates.add(identifier);
        if (identifier != null && !identifier.isEmpty()) {
            String upper = identifier.toUpperCase(Locale.ROOT);
            if (!upper.equals(identifier)) {
                candidates.add(upper);
            }
        }
        return candidates;
    }
}
