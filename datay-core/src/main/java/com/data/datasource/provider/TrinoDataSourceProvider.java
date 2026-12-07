package com.data.datasource.provider;

import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;
import com.data.metadata.util.JdbcValueNormalizer;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Trino 数据源 Provider。
 *
 * <p>Trino 的库表层级为 {@code catalog → schema → table}。JDBC 元数据查询需要显式传入
 * catalog，否则驱动可能扫描全部 catalog，既慢又容易返回不符合预期的结果。因此本 Provider
 * 在 catalog 缺省时统一回退到连接当前 catalog（{@link Connection#getCatalog()}）。
 *
 * <p>首版聚焦数据查询与 ETL 读取；写入能力取决于底层 connector，平台仅提供标准 ANSI
 * DDL/INSERT 兜底，UPSERT/REPLACE 由 {@code TrinoConverter} 明确拒绝。
 */
@DataSourceRegister("trino")
public class TrinoDataSourceProvider extends JdbcDataSourceProvider {

    private static final String[] TABLE_TYPES = new String[] { "TABLE", "VIEW", "MATERIALIZED VIEW" };

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return descriptorOf(DBType.TRINO)
            .setDefaultPort("8080")
            .setCategory("analytical")
            .setVendor("Trino");
    }

    @Override
    public String getTestQuery() {
        return "SELECT 1";
    }

    // ------------------------------------------------------------------ 元数据

    @Override
    public List<String> getCatalogs(Connection conn) throws SQLException {
        return JdbcMetadata.getCatalogs(conn);
    }

    @Override
    public List<String> getSchemas(Connection conn) throws SQLException {
        return getSchemas(conn, currentCatalog(conn));
    }

    @Override
    public List<String> getSchemas(Connection conn, String catalog) throws SQLException {
        String effectiveCatalog = effectiveCatalog(conn, catalog);
        List<String> schemas = new ArrayList<>();
        try (ResultSet rs = effectiveCatalog == null
            ? conn.getMetaData().getSchemas()
            : conn.getMetaData().getSchemas(effectiveCatalog, null)) {
            while (rs.next()) {
                String schema = rs.getString("TABLE_SCHEM");
                if (schema != null && !schema.isBlank()) {
                    schemas.add(schema);
                }
            }
        }
        return schemas;
    }

    @Override
    public List<TableMeta> getTables(Connection conn, String schema, Integer limit, String search) throws SQLException {
        return getTables(conn, currentCatalog(conn), schema, limit, search);
    }

    @Override
    public List<TableMeta> getTables(Connection conn, String catalog, String schema, Integer limit, String search)
        throws SQLException {
        return JdbcMetadata.readTableList(conn, effectiveCatalog(conn, catalog), schema, TABLE_TYPES, limit, search, true);
    }

    @Override
    public TableMeta getTableMeta(Connection conn, String schema, String table) throws SQLException {
        return getTableMeta(conn, currentCatalog(conn), schema, table);
    }

    @Override
    public TableMeta getTableMeta(Connection conn, String catalog, String schema, String table) throws SQLException {
        String effectiveCatalog = effectiveCatalog(conn, catalog);
        TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, effectiveCatalog, schema, table);
        tableMeta.setDbType(typeName());
        tableMeta.setCatalog(effectiveCatalog);
        return tableMeta;
    }

    @Override
    public TableMeta getTableDetail(Connection conn, String schema, String table) throws SQLException {
        return getTableDetail(conn, currentCatalog(conn), schema, table);
    }

    @Override
    public TableMeta getTableDetail(Connection conn, String catalog, String schema, String table) throws SQLException {
        String effectiveCatalog = effectiveCatalog(conn, catalog);
        TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, effectiveCatalog, schema, table);
        tableMeta.setDbType(typeName());
        tableMeta.setCatalog(effectiveCatalog);
        tableMeta.setComment(JdbcMetadata.getTableComment(conn, effectiveCatalog, schema, table));
        tableMeta.setIndexes(JdbcMetadata.getTableIndexes(conn, effectiveCatalog, schema, table));
        return tableMeta;
    }

    @Override
    public String getTableComment(Connection conn, String catalog, String schema, String table) {
        return JdbcMetadata.getTableComment(conn, effectiveCatalog(conn, catalog), schema, table);
    }

    @Override
    public boolean tableExists(Connection conn, String schema, String table) throws SQLException {
        return tableExists(conn, effectiveCatalog(conn, null), schema, table);
    }

    // ------------------------------------------------------------------ 读取值归一化

    @Override
    public Object normalizeReadValue(ColumnMeta column, Object value) {
        return JdbcValueNormalizer.normalize(value);
    }

    // ------------------------------------------------------------------ 工具方法

    private static String currentCatalog(Connection conn) {
        try {
            return trimToNull(conn.getCatalog());
        } catch (SQLException e) {
            return null;
        }
    }

    private static String effectiveCatalog(Connection conn, String catalog) {
        String normalized = trimToNull(catalog);
        return normalized != null ? normalized : currentCatalog(conn);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
