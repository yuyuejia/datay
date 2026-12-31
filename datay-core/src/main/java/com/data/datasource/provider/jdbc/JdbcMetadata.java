package com.data.datasource.provider.jdbc;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.IndexMeta;
import com.data.metadata.TableMeta;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 与具体数据库类型无关的 JDBC 元数据读取原语。
 *
 * <p>从原 {@code DBUtils} 中抽取的通用实现，不含任何 {@code mysql/oracle/duckdb...} 类型判断；
 * 各数据源 Provider 负责按自身特性选择 catalog/schema/table 组合或表类型，再调用本类完成读取。
 */
public final class JdbcMetadata {

    private JdbcMetadata() {}

    public static String escapeSqlString(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    /**
     * 读取 catalog 列表。
     */
    public static List<String> getCatalogs(Connection conn) throws SQLException {
        List<String> catalogs = new ArrayList<>();
        try (ResultSet rs = conn.getMetaData().getCatalogs()) {
            while (rs.next()) {
                catalogs.add(rs.getString("TABLE_CAT"));
            }
        }
        return catalogs;
    }

    /**
     * 读取 schema 列表（标准 {@link DatabaseMetaData#getSchemas()}）。
     */
    public static List<String> readSchemas(Connection conn) throws SQLException {
        List<String> schemas = new ArrayList<>();
        try (ResultSet rs = conn.getMetaData().getSchemas()) {
            while (rs.next()) {
                schemas.add(rs.getString("TABLE_SCHEM"));
            }
        }
        return schemas;
    }

    /**
     * 按指定 catalog/schema 与表类型读取表清单。
     *
     * @param populateCatalog 是否用结果中的 {@code TABLE_CAT} 回填 {@link TableMeta#setCatalog}；
     *                        仅对 DuckDB 这类把 catalog 作为逻辑库的驱动需要
     */
    public static List<TableMeta> readTableList(
        Connection conn,
        String catalog,
        String schema,
        String[] tableTypes,
        Integer limit,
        String search,
        boolean populateCatalog
    ) throws SQLException {
        DatabaseMetaData metaData = conn.getMetaData();
        List<TableMeta> tables = new ArrayList<>();
        String tableNamePattern = (search != null && !search.isEmpty()) ? "%" + search + "%" : null;

        try (ResultSet rs = metaData.getTables(catalog, schema, tableNamePattern, tableTypes)) {
            while (rs.next()) {
                if (limit != null && tables.size() >= limit) {
                    break;
                }
                TableMeta tableMeta = new TableMeta(rs.getString("TABLE_NAME"));
                tableMeta.setTableType(rs.getString("TABLE_TYPE"));
                String tableComment = rs.getString("REMARKS");
                if (tableComment != null) {
                    tableMeta.setComment(tableComment);
                }
                if (populateCatalog) {
                    String tableCatalog = rs.getString("TABLE_CAT");
                    if (tableCatalog != null && !tableCatalog.isEmpty()) {
                        tableMeta.setCatalog(tableCatalog);
                    }
                }
                String tableSchema = rs.getString("TABLE_SCHEM");
                if (tableSchema != null && !tableSchema.isEmpty()) {
                    tableMeta.setSchema(tableSchema);
                }
                tables.add(tableMeta);
            }
        }
        return tables;
    }

    /**
     * 读取指定 catalog/schema 下包含指定字段名的表清单（字段名忽略大小写）。
     * 这是标准 JDBC 元数据的通用实现；具体数据源可覆写为更高效的系统表查询。
     */
    public static List<String> readTableNamesWithColumn(Connection conn, String catalog, String schema, String columnName)
        throws SQLException {
        if (columnName == null || columnName.isBlank()) {
            return new ArrayList<>();
        }
        Set<String> tables = new java.util.LinkedHashSet<>();
        DatabaseMetaData metaData = conn.getMetaData();
        try (ResultSet rs = metaData.getColumns(catalog, schema, "%", "%")) {
            while (rs.next()) {
                String name = rs.getString("COLUMN_NAME");
                if (name == null || !columnName.equalsIgnoreCase(name)) {
                    continue;
                }
                String table = rs.getString("TABLE_NAME");
                if (table != null && !table.isEmpty()) {
                    tables.add(table);
                }
            }
        }
        return new ArrayList<>(tables);
    }

    /**
     * 读取表结构（字段、主键、注释、默认值等）。
     */
    public static TableMeta readTableMeta(Connection conn, String catalog, String schema, String table) throws SQLException {
        DatabaseMetaData metaData = conn.getMetaData();
        List<ColumnMeta> columns = new ArrayList<>();

        Set<String> primaryKeys = new HashSet<>();
        try (ResultSet pkRs = metaData.getPrimaryKeys(catalog, schema, table)) {
            while (pkRs.next()) {
                primaryKeys.add(pkRs.getString("COLUMN_NAME"));
            }
        } catch (SQLException | RuntimeException e) {
            // 部分驱动（如 TDengine）不支持主键元数据，或直接返回 null（会被连接池代理包装为 NPE）。
            // 主键不是读取表结构的必要条件，忽略后继续读取字段。
        }

        String tablePattern = escapePattern(metaData, table);
        try (ResultSet rs = metaData.getColumns(catalog, schema, tablePattern, null)) {
            while (rs.next()) {
                if (!matchesTable(rs, table)) {
                    continue;
                }
                String name = rs.getString("COLUMN_NAME");
                String type = rs.getString("TYPE_NAME");
                int size = rs.getInt("COLUMN_SIZE");
                // 多数驱动（DM/MySQL/Oracle/PG 等）的 IS_NULLABLE 为字符串 "YES"/"NO"
                String nullableFlag = rs.getString("IS_NULLABLE");
                boolean isNullable =
                    nullableFlag == null ||
                    !("NO".equalsIgnoreCase(nullableFlag) || "0".equals(nullableFlag) || "false".equalsIgnoreCase(nullableFlag));
                String remarks = rs.getString("REMARKS");
                int decimalDigits = rs.getInt("DECIMAL_DIGITS");
                String defaultValue = rs.getString("COLUMN_DEF");

                int precision = -1;
                int scale = -1;
                String baseType = DatabaseConverter.stripTypeParameters(type == null ? "" : type.toUpperCase());
                if (
                    "NUMBER".equals(baseType) ||
                    "DECIMAL".equals(baseType) ||
                    "NUMERIC".equals(baseType) ||
                    "MONEY".equals(baseType) ||
                    "SMALLMONEY".equals(baseType) ||
                    "FLOAT".equals(baseType) ||
                    "DOUBLE".equals(baseType)
                ) {
                    precision = size;
                    scale = decimalDigits;
                    // 部分驱动（如 DuckDB）只在 TYPE_NAME 中携带精度/小数位，如 DECIMAL(18,4)
                    int[] parsed = DatabaseConverter.parseTypePrecisionScale(type == null ? "" : type.toUpperCase());
                    if (parsed != null) {
                        if (precision <= 0) {
                            precision = parsed[0];
                        }
                        if (scale < 0) {
                            scale = parsed[1];
                        }
                    }
                } else if (
                    baseType.startsWith("DATETIME") ||
                    baseType.startsWith("TIMESTAMP") ||
                    "TIME".equals(baseType)
                ) {
                    // 时间类型的 DECIMAL_DIGITS 表示小数秒精度，如 DATETIME2(7) / DATETIME(3) / TIME(6)
                    precision = size;
                    scale = decimalDigits;
                    // MySQL Connector/J 对 DATETIME(3)/TIME(3) 返回 DECIMAL_DIGITS=0，
                    // 但 COLUMN_SIZE 会保留小数秒：DATETIME(p)=19+1+p，TIME(p)=8+1+p。
                    // 缺少 scale 时从 COLUMN_SIZE 兜底，避免目标 MySQL 丢失毫秒并发生进位。
                    if (scale <= 0 && size > 0) {
                        int derivedScale = resolveTemporalScale(baseType, size);
                        if (derivedScale > 0) {
                            scale = derivedScale;
                        }
                    }
                }

                ColumnMeta column = new ColumnMeta(name, type, size, precision, scale);
                column.setNullable(isNullable);
                column.setComment(remarks);
                column.setDefaultValue(defaultValue);
                column.setPrimaryKey(primaryKeys.contains(name));
                try {
                    column.setAutoIncrement("YES".equalsIgnoreCase(rs.getString("IS_AUTOINCREMENT")));
                } catch (SQLException | RuntimeException ignored) {
                    // 部分驱动不提供 IS_AUTOINCREMENT，自增信息按未知处理
                }
                columns.add(column);
            }
        }
        if (columns.isEmpty()) {
            throw new SQLException("Table " + table + " not found.");
        }
        TableMeta tableMeta = new TableMeta(table, columns);
        if (schema != null) {
            tableMeta.setSchema(schema);
        } else if (catalog != null) {
            tableMeta.setSchema(catalog);
        }
        return tableMeta;
    }

    /**
     * 从时间类型的 COLUMN_SIZE 推导小数秒精度。
     *
     * <p>MySQL Connector/J 对 {@code DATETIME(3)} / {@code TIME(3)} 返回
     * {@code DECIMAL_DIGITS=0}，但 {@code COLUMN_SIZE} 分别保留为 23 / 12。这里只在
     * 类型名精确为 DATETIME/TIMESTAMP/TIME 时兜底，避免影响带时区类型。
     */
    static int resolveTemporalScale(String baseType, int size) {
        if ("TIME".equals(baseType)) {
            return size > 9 ? Math.min(size - 9, 9) : 0;
        }
        if ("DATETIME".equals(baseType) || "DATETIMEV2".equals(baseType) || "TIMESTAMP".equals(baseType)) {
            return size > 20 ? Math.min(size - 20, 9) : 0;
        }
        return 0;
    }

    /**
     * 转义 JDBC 元数据检索模式中的通配符。
     *
     * <p>{@link DatabaseMetaData#getColumns}、{@link DatabaseMetaData#getTables} 等方法的表名参数是
     * LIKE 模式，{@code _} 和 {@code %} 会被驱动当作通配符。例如查询 {@code t_relevant_rg_pkg} 时，
     * MySQL 会同时返回 {@code t_relevant_rg2pkg} 的字段，合并后自动建表会出现
     * {@code Duplicate column name 'id'}。这里按驱动声明的转义符转义表名，确保按精确表名检索。</p>
     */
    static String escapePattern(DatabaseMetaData metaData, String name) throws SQLException {
        if (name == null || name.isEmpty() || metaData == null) {
            return name;
        }
        String escape;
        try {
            escape = metaData.getSearchStringEscape();
        } catch (SQLException | RuntimeException e) {
            escape = null;
        }
        if (escape == null || escape.isEmpty()) {
            // 驱动未声明转义符时无法转义模式，后续仍会按结果中的 TABLE_NAME 做精确过滤
            return name;
        }
        if (name.contains(escape)) {
            name = name.replace(escape, escape + escape);
        }
        return name.replace("_", escape + "_").replace("%", escape + "%");
    }

    /**
     * 校验 JDBC 元数据结果行是否属于目标表，避免驱动忽略转义符时把名称相似的表混入。
     */
    private static boolean matchesTable(ResultSet rs, String table) throws SQLException {
        if (table == null) {
            return true;
        }
        String actualTable = rs.getString("TABLE_NAME");
        return actualTable == null || actualTable.equalsIgnoreCase(table);
    }

    /**
     * 读取表注释。
     */
    public static String getTableComment(Connection conn, String catalog, String schema, String table) {
        try {
            DatabaseMetaData metaData = conn.getMetaData();
            String tablePattern = escapePattern(metaData, table);
            try (
                ResultSet rs = metaData.getTables(
                    catalog,
                    schema,
                    tablePattern,
                    new String[] { "TABLE", "VIEW", "FOREIGN TABLE" }
                )
            ) {
                while (rs.next()) {
                    String tableName = rs.getString("TABLE_NAME");
                    if (tableName != null && tableName.equalsIgnoreCase(table)) {
                        return rs.getString("REMARKS");
                    }
                }
            }
        } catch (SQLException | RuntimeException e) {
            // ignore remarks failure
        }
        return null;
    }

    /**
     * 读取表索引信息。
     */
    public static List<IndexMeta> getTableIndexes(Connection conn, String catalog, String schema, String table) throws SQLException {
        Map<String, IndexMeta> indexMap = new LinkedHashMap<>();
        try (ResultSet rs = conn.getMetaData().getIndexInfo(catalog, schema, table, false, false)) {
            while (rs.next()) {
                String indexName = rs.getString("INDEX_NAME");
                if (indexName == null) {
                    continue;
                }
                String columnName = rs.getString("COLUMN_NAME");
                boolean nonUnique = rs.getBoolean("NON_UNIQUE");
                short indexType = rs.getShort("TYPE");
                IndexMeta indexMeta = indexMap.get(indexName);
                if (indexMeta == null) {
                    indexMeta = new IndexMeta(indexName);
                    indexMeta.setUnique(!nonUnique);
                    indexMeta.setType(resolveIndexType(indexType));
                    indexMap.put(indexName, indexMeta);
                }
                indexMeta.addColumn(columnName);
            }
        } catch (SQLException | RuntimeException e) {
            // 部分驱动不支持索引元数据（或返回 null），忽略并返回已有结果
        }
        return new ArrayList<>(indexMap.values());
    }

    private static String resolveIndexType(short indexType) {
        switch (indexType) {
            case DatabaseMetaData.tableIndexClustered:
                return "clustered";
            case DatabaseMetaData.tableIndexHashed:
                return "hashed";
            case DatabaseMetaData.tableIndexStatistic:
                return "statistic";
            case DatabaseMetaData.tableIndexOther:
            default:
                return "other";
        }
    }
}
