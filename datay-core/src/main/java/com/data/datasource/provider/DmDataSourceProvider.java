package com.data.datasource.provider;

import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;
import java.io.Reader;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * 达梦数据库（DaMeng / DM）数据源 Provider，复用 {@link JdbcDataSourceProvider} 的 JDBC 标准能力。
 *
 * <p>达梦兼容 Oracle 语义，表元数据以 {@code (null, schema, table)} 组合读取。
 */
@DataSourceRegister("dm")
public class DmDataSourceProvider extends JdbcDataSourceProvider {

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return descriptorOf(DBType.DM);
    }

    /**
     * 达梦 JDBC 默认把 {@code CLOB}/{@code TEXT} 读成 {@link java.sql.Clob}
     * （{@code dm.jdbc.driver.DmdbNClob}），直接进入同步记录后在写入参数归一化阶段会退化成
     * {@code value.toString()} 对象地址，导致目标端大文本内容被替换为 {@code dm.jdbc.driver.DmdbNClob@...}。
     * 这里统一转成字符串，保证全量/增量同步和跨库写入拿到完整文本内容。
     */
    @Override
    public Object normalizeReadValue(ColumnMeta column, Object value) {
        if (value instanceof Clob) {
            return clobToString((Clob) value);
        }
        return value;
    }

    private static String clobToString(Clob clob) {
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
        try (Reader reader = clob.getCharacterStream()) {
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

    /**
     * 达梦兼容 Oracle 语义，未加引号的标识符折叠为大写；混合大小写源表需要加双引号。
     */
    @Override
    public String quoteSourceTableName(String tableName) {
        if (tableName == null || tableName.isBlank() || tableName.matches("[A-Z_][A-Z0-9_$#]*")) {
            return tableName;
        }
        return quoteSourceIdentifier(tableName);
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
