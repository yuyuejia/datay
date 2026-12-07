package com.data.datasource.provider;

import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

/**
 * Vertica 列式分析型数据源 Provider。
 *
 * <p>Vertica 的数据库层级为 {@code database → schema → table}，JDBC 元数据以
 * {@code (catalog=null, schema, table)} 组合读取。连接串形如
 * {@code jdbc:vertica://host:5433/database}，驱动类为 {@code com.vertica.jdbc.Driver}。
 *
 * <p>驱动未随平台预置，需由用户上传 {@code vertica-jdbc-*.jar}（见
 * {@code DriverStore}），保存到 {@code drivers/vertica/default/}。
 *
 * <p>写入支持标准 {@code INSERT/DELETE/TRUNCATE}；Vertica 不支持 {@code ON CONFLICT}，
 * UPSERT/REPLACE 由 {@code VerticaConverter} 明确拒绝。
 */
@DataSourceRegister("vertica")
public class VerticaDataSourceProvider extends JdbcDataSourceProvider {

    private static final String[] TABLE_TYPES = new String[] { "TABLE", "VIEW" };

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return descriptorOf(DBType.VERTICA)
            .setDefaultPort("5433")
            .setCategory("analytical")
            .setCategories(List.of("relational", "analytical"))
            .setVendor("Vertica")
            .setIcon("/content/images/vertica.svg")
            .setSqlDialect("postgresql")
            .setSqlFormatterDialect("postgresql");
    }

    @Override
    public String getTestQuery() {
        return "SELECT 1";
    }

    @Override
    public String normalizeTargetTableName(DatasourceInfo info, String tableName) {
        // Vertica 未加引号的标识符折叠为小写，自动建表与后续 DML/元数据回读保持一致
        return tableName == null ? null : tableName.toLowerCase(Locale.ROOT);
    }

    /**
     * Vertica 会把未加引号的标识符折叠为小写；混合大小写源表需要加双引号。
     */
    @Override
    public String quoteSourceTableName(String tableName) {
        if (tableName == null || tableName.isBlank() || tableName.matches("[a-z_][a-z0-9_$]*")) {
            return tableName;
        }
        return quoteSourceIdentifier(tableName);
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
