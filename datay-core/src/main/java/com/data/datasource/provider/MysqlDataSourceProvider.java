package com.data.datasource.provider;

import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.IndexMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.MysqlConverter;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * MySQL 数据源 Provider，复用 {@link JdbcDataSourceProvider} 的 JDBC 标准能力。
 *
 * <p>MySQL 以 catalog 作为「数据库」概念：schema 清单取自 catalog，表清单以 schema 参数作为 catalog。
 */
@DataSourceRegister("mysql")
public class MysqlDataSourceProvider extends JdbcDataSourceProvider {

    private static final MysqlConverter CONVERTER = new MysqlConverter();

    /** MySQL 可安全裸写的标识符字符集；含连字符等特殊字符时需要使用反引号引用。 */
    private static final String SAFE_IDENTIFIER_PATTERN = "[A-Za-z0-9_$]+";

    /** MySQL 可生成的索引类型；COLUMNAR/SE_SPECIFIC 等列存专用索引不参与目标建表。 */
    private static final Set<String> SUPPORTED_INDEX_TYPES = Set.of("BTREE", "FULLTEXT", "SPATIAL", "HASH", "RTREE");

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return descriptorOf(DBType.MYSQL);
    }

    /**
     * MySQL 数据库名/表名允许包含连字符（如 {@code ry-vue}），未加反引号会被解析成减法表达式。
     */
    @Override
    public String quoteSourceTableName(String tableName) {
        return quoteMysqlIdentifierIfNeeded(tableName);
    }

    @Override
    public String quoteSourceSchemaName(String schemaName) {
        return quoteMysqlIdentifierIfNeeded(schemaName);
    }

    private String quoteMysqlIdentifierIfNeeded(String identifier) {
        if (identifier == null || identifier.isBlank() || identifier.matches(SAFE_IDENTIFIER_PATTERN)) {
            return identifier;
        }
        return backtickIdentifier(identifier);
    }

    /**
     * MySQL 的 YEAR 在 Connector/J 默认配置下以 {@link java.sql.Date} 返回。
     * 直接绑定到目标 YEAR 列会被驱动当成日期字符串，触发
     * {@code Data truncated for column 'c_year'}。这里复用源端方言归一化，
     * 把 YEAR 还原为年份整数。
     */
    @Override
    public Object normalizeReadValue(ColumnMeta column, Object value) {
        return CONVERTER.normalizeSourceValue(column, value);
    }

    /**
     * MySQL 的 {@code DATETIME} 无时区，{@code TIMESTAMP} 是有时区语义的瞬时值。
     * Connector/J 对 {@code TIMESTAMP} 调用 {@link ResultSet#getObject(int)} 返回
     * {@link java.sql.Timestamp}，其 {@code toLocalDateTime()} 按 JVM 默认时区展开：
     * 当 JVM 时区与 JDBC URL 的 {@code serverTimezone}/{@code connectionTimeZone} 不一致时，
     * 同步后会整体偏移（如服务器 +08:00、容器 JVM UTC 时 12:34 变 04:34）。
     * 这里统一读取为 {@link LocalDateTime}，由驱动按连接时区还原源库墙上时间，
     * 与 {@code DATETIME} 的读取结果及目标端写入语义保持一致。
     */
    @Override
    public Object readSourceValue(ResultSet rs, int index, int sqlType, String typeName, ColumnMeta column)
        throws SQLException {
        if (isDateTimeType(sqlType, typeName, column)) {
            Object value = readLocalDateTime(rs, index);
            if (value != null) {
                return value;
            }
        }
        return super.readSourceValue(rs, index, sqlType, typeName, column);
    }

    @Override
    public Object readQueryValue(ResultSet rs, int index, int sqlType, String typeName) throws SQLException {
        if (isDateTimeType(sqlType, typeName, null)) {
            Object value = readLocalDateTime(rs, index);
            if (value != null) {
                return value;
            }
        }
        return super.readQueryValue(rs, index, sqlType, typeName);
    }

    private static boolean isDateTimeType(int sqlType, String typeName, ColumnMeta column) {
        if (sqlType == Types.TIMESTAMP) {
            return true;
        }
        String name = typeName != null ? typeName : (column == null ? null : column.getType());
        if (name == null) {
            return false;
        }
        String upper = name.trim().toUpperCase(Locale.ROOT);
        return (
            "TIMESTAMP".equals(upper) ||
            upper.startsWith("TIMESTAMP(") ||
            "DATETIME".equals(upper) ||
            upper.startsWith("DATETIME(")
        );
    }

    private static Object readLocalDateTime(ResultSet rs, int index) {
        try {
            return rs.getObject(index, LocalDateTime.class);
        } catch (SQLException | AbstractMethodError | UnsupportedOperationException ignored) {
            // 旧版驱动或特殊列不支持 java.time 时回退通用读取
            return null;
        }
    }

    @Override
    public String normalizeTargetTableName(DatasourceInfo info, String tableName) {
        // MySQL 默认使用小写表名；DDL 与后续 DML 必须保持一致
        return tableName == null ? null : tableName.toLowerCase(Locale.ROOT);
    }

    @Override
    protected String quotePreviewIdentifier(String identifier) {
        return backtickIdentifier(identifier);
    }

    @Override
    public Map<String, String> dataSourceProperties() {
        Map<String, String> props = new LinkedHashMap<>();
        props.put("cachePrepStmts", "true");
        props.put("prepStmtCacheSize", "250");
        props.put("prepStmtCacheSqlLimit", "2048");
        props.put("useServerPrepStmts", "false");
        props.put("useLocalSessionState", "true");
        props.put("rewriteBatchedStatements", "true");
        props.put("cacheResultSetMetadata", "true");
        props.put("cacheServerConfiguration", "true");
        props.put("elideSetAutoCommits", "true");
        props.put("maintainTimeStats", "false");
        return props;
    }

    @Override
    public List<String> getSchemas(Connection conn) throws SQLException {
        return JdbcMetadata.getCatalogs(conn);
    }

    /**
     * 表清单同时包含普通表和视图：MySQL 的视图对迁移/预览同样可读，
     * 用户在表列表中需要能看到并选择视图。
     */
    @Override
    public List<TableMeta> getTables(Connection conn, String schema, Integer limit, String search) throws SQLException {
        return JdbcMetadata.readTableList(conn, schema, null, new String[] { "TABLE", "VIEW" }, limit, search, false);
    }

    /**
     * 一次查询 information_schema 获取包含指定字段的基表，避免大库发现时逐表读取字段。
     */
    @Override
    public List<String> getTableNamesWithColumn(Connection conn, String schema, String columnName) throws SQLException {
        List<String> tables = new ArrayList<>();
        if (schema == null || schema.isBlank() || columnName == null || columnName.isBlank()) {
            return tables;
        }
        String sql =
            "select distinct c.TABLE_NAME " +
            "from information_schema.COLUMNS c " +
            "join information_schema.TABLES t " +
            "  on t.TABLE_SCHEMA = c.TABLE_SCHEMA and t.TABLE_NAME = c.TABLE_NAME " +
            "where c.TABLE_SCHEMA = ? and lower(c.COLUMN_NAME) = lower(?) " +
            "  and t.TABLE_TYPE = 'BASE TABLE' " +
            "order by c.TABLE_NAME";
        try (PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, schema);
            statement.setString(2, columnName);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
        }
        return tables;
    }

    @Override
    public TableMeta getTableMeta(Connection conn, String schema, String table) throws SQLException {
        TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, schema, null, table);
        tableMeta.setDbType(typeName());
        tableMeta.setIndexes(readTableIndexes(conn, schema, table));
        normalizeTinyInt1Columns(conn, schema, table, tableMeta);
        CONVERTER.enrichSourceTableMeta(conn, schema, table, tableMeta);
        return tableMeta;
    }

    @Override
    public TableMeta getTableDetail(Connection conn, String schema, String table) throws SQLException {
        TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, schema, null, table);
        tableMeta.setDbType(typeName());
        tableMeta.setComment(JdbcMetadata.getTableComment(conn, schema, null, table));
        tableMeta.setIndexes(readTableIndexes(conn, schema, table));
        normalizeTinyInt1Columns(conn, schema, table, tableMeta);
        CONVERTER.enrichSourceTableMeta(conn, schema, table, tableMeta);
        return tableMeta;
    }

    /**
     * 从 information_schema.statistics 读取 MySQL 索引，保留前缀长度
     * （SUB_PART）与索引类型（FULLTEXT/SPATIAL），避免自动建表时丢失前缀
     * 导致 "Specified key was too long" 或索引类型退化。
     * 同时跳过 COLUMNAR/SE_SPECIFIC 等无法在目标 MySQL 建表的专用索引。
     */
    static List<IndexMeta> readTableIndexes(Connection conn, String schema, String table) throws SQLException {
        Map<String, IndexMeta> indexMap = new LinkedHashMap<>();
        String sql =
            "select INDEX_NAME, NON_UNIQUE, COLUMN_NAME, SUB_PART, INDEX_TYPE " +
            "from information_schema.statistics " +
            "where TABLE_SCHEMA = ? and TABLE_NAME = ? " +
            "order by INDEX_NAME, SEQ_IN_INDEX";
        try (PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, schema);
            statement.setString(2, table);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String indexName = rs.getString("INDEX_NAME");
                    String columnName = rs.getString("COLUMN_NAME");
                    String indexType = rs.getString("INDEX_TYPE");
                    if (indexName == null || columnName == null || !isSupportedIndexType(indexType)) {
                        continue;
                    }
                    IndexMeta indexMeta = indexMap.get(indexName);
                    if (indexMeta == null) {
                        indexMeta = new IndexMeta(indexName);
                        indexMeta.setUnique(rs.getInt("NON_UNIQUE") == 0);
                        indexMeta.setType(indexType);
                        indexMap.put(indexName, indexMeta);
                    }
                    int subPart = rs.getInt("SUB_PART");
                    indexMeta.addColumn(columnName, rs.wasNull() ? null : subPart);
                }
            }
        } catch (SQLException ignored) {
            return JdbcMetadata.getTableIndexes(conn, schema, null, table);
        }
        return new ArrayList<>(indexMap.values());
    }

    private static boolean isSupportedIndexType(String indexType) {
        if (indexType == null || indexType.isBlank()) {
            return false;
        }
        return SUPPORTED_INDEX_TYPES.contains(indexType.trim().toUpperCase(Locale.ROOT));
    }

    /**
     * MySQL Connector/J 默认会把 {@code TINYINT(1)} 元数据报告为 {@code BIT(1)}。
     * 数据迁移需要把它统一成 {@code TINYINT(1)}（0/1 整数语义），同时保留真正的
     * {@code BIT(1)} 列。这里借助 information_schema 的 COLUMN_TYPE 做精确还原。
     */
    private static void normalizeTinyInt1Columns(Connection conn, String schema, String table, TableMeta tableMeta) {
        if (schema == null || table == null || tableMeta == null) {
            return;
        }
        Map<String, String> columnTypes = new HashMap<>();
        try (
            PreparedStatement statement = conn.prepareStatement(
                "select COLUMN_NAME, COLUMN_TYPE from information_schema.columns where TABLE_SCHEMA = ? and TABLE_NAME = ?"
            )
        ) {
            statement.setString(1, schema);
            statement.setString(2, table);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    columnTypes.put(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT), rs.getString("COLUMN_TYPE"));
                }
            }
        } catch (SQLException ignored) {
            // 元数据增强失败时保持 JDBC 原始结果，不影响迁移主流程
            return;
        }
        for (ColumnMeta column : tableMeta.columns()) {
            if (column.getName() == null || !"BIT".equalsIgnoreCase(column.getType())) {
                continue;
            }
            String columnType = columnTypes.get(column.getName().toLowerCase(Locale.ROOT));
            if (columnType != null && columnType.toLowerCase(Locale.ROOT).startsWith("tinyint(1)")) {
                column.setType("TINYINT");
                column.setLength(1);
            }
        }
    }
}
