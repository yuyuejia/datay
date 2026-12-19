package com.data.datasource.provider;

import com.alibaba.fastjson2.JSONArray;
import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.duckdb.DuckDbExtensions;
import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;
import com.data.metadata.util.ConnectionPoolManager;
import com.data.metadata.util.DBUtils;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * DuckLake 数据源 Provider。
 *
 * <p>在 {@link DuckDbDataSourceProvider} 的元数据能力之上，负责 DuckLake 特有的连接初始化：
 * 每个 DuckLake 使用独立的本地 DuckDB 文件（避免同一元数据重复挂载），并串行执行
 * {@code ATTACH 'ducklake:...'}；同时按需创建 S3 Secret。
 */
@DataSourceRegister("ducklake")
public class DuckLakeDataSourceProvider extends DuckDbDataSourceProvider {

    // 每个 DuckLake 元数据路径对应一把锁，保证同一数据源的 ATTACH 串行执行
    private static final Map<String, ReentrantLock> DUCKLAKE_LOCKS = new ConcurrentHashMap<>();

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return descriptorOf(DBType.DUCKLAKE);
    }

    @Override
    protected List<String> urlPrefixes() {
        return List.of("ducklake:");
    }

    @Override
    public String resolveJdbcUrl(String url) {
        if (url != null && url.startsWith("ducklake:")) {
            // DuckLake 由 DBUtils.resolveDuckLakeJdbcUrl 解析为独立本地文件；
            // 直接调用连接池时复用同一解析逻辑，避免回退到共享内存实例。
            DatasourceInfo info = new DatasourceInfo();
            info.setUrl(url);
            return DBUtils.resolveDuckLakeJdbcUrl(info);
        }
        return url;
    }

    /**
     * DuckLake 表健康监控：读取 DuckLake 元数据表，统计文件、删除标记、分区与快照。
     */
    @Override
    public Map<String, Object> getTableHealth(Connection conn, String catalog, String schema, String table)
        throws SQLException {
        Map<String, Object> unsupported = new LinkedHashMap<>();
        unsupported.put("supported", false);
        unsupported.put("message", "表健康监控目前仅支持 DuckLake 表");
        if (!isDuckLakeConnection(conn)) {
            return unsupported;
        }
        if (catalog != null && !catalog.isBlank() && !DUCKLAKE_CATALOG.equalsIgnoreCase(catalog)) {
            return unsupported;
        }
        return DuckLakeTableHealthAnalyzer.INSTANCE.analyze(conn, DUCKLAKE_CATALOG, schema, table);
    }

    @Override
    public List<Map<String, Object>> getTableMaintenanceActions(
        Connection conn,
        String catalog,
        String schema,
        String table
    ) throws SQLException {
        if (!isDuckLakeTable(conn, catalog)) {
            return List.of();
        }
        return DuckLakeMaintenanceExecutor.actions();
    }

    @Override
    public Map<String, Object> executeTableMaintenance(
        Connection conn,
        String catalog,
        String schema,
        String table,
        String action,
        Map<String, Object> params
    ) throws SQLException {
        if (!isDuckLakeTable(conn, catalog)) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", false);
            result.put("message", "当前数据源不支持 DuckLake 运维操作");
            result.put("rows", List.of());
            return result;
        }
        return DuckLakeMaintenanceExecutor.INSTANCE.execute(conn, DUCKLAKE_CATALOG, schema, table, action, params);
    }

    private boolean isDuckLakeTable(Connection conn, String catalog) throws SQLException {
        if (!isDuckLakeConnection(conn)) {
            return false;
        }
        return catalog == null || catalog.isBlank() || DUCKLAKE_CATALOG.equalsIgnoreCase(catalog);
    }

    @Override
    public List<Map<String, Object>> getCatalogMaintenanceActions(Connection conn) throws SQLException {
        if (!isDuckLakeConnection(conn)) {
            return List.of();
        }
        return DuckLakeMaintenanceExecutor.catalogActions();
    }

    @Override
    public Map<String, Object> executeCatalogMaintenance(
        Connection conn,
        String action,
        Map<String, Object> params
    ) throws SQLException {
        if (!isDuckLakeConnection(conn)) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", false);
            result.put("message", "当前数据源不支持 DuckLake Catalog 级运维操作");
            result.put("rows", List.of());
            return result;
        }
        return DuckLakeMaintenanceExecutor.INSTANCE.executeCatalog(conn, action, params);
    }

    @Override
    public Connection openConnection(DatasourceInfo info) throws SQLException {
        // 本地 scratch 库无需用户名密码：DuckDB 会拒绝以不同 user 配置打开同一文件
        Connection conn = ConnectionPoolManager.getConnection(DBUtils.resolveDuckLakeJdbcUrl(info), null, null);
        try {
            setupDuckLakeConnection(conn, info);
            return conn;
        } catch (SQLException | RuntimeException e) {
            try {
                conn.close();
            } catch (Exception ignored) {
                // ignore
            }
            throw e;
        }
    }

    /**
     * DuckLake 写入统一由 {@link DuckLakeTableWriter} 处理。
     *
     * <p>DuckLake 没有主键/唯一约束：INSERT 使用 Appender；
     * UPDATE / DELETE 必须使用 CDC 变更前镜像或上游主键定位旧行，
     * 不能依赖 {@code INSERT OR REPLACE} / {@code ON CONFLICT}。</p>
     */
    @Override
    public boolean supportsTableWrite(DatasourceInfo info, TableMeta table, String eventType) {
        return table != null && DuckLakeTableWriter.INSTANCE.supports(eventType);
    }

    @Override
    public String writeTable(DatasourceInfo info, Connection connection, TableMeta table, JSONArray records,
                             String eventType, Map<String, String> columnMapping) throws SQLException {
        return DuckLakeTableWriter.INSTANCE.write(connection, table, records, eventType, columnMapping);
    }

    private static void setupDuckLakeConnection(Connection conn, DatasourceInfo datasourceInfo) throws SQLException {
        Map<String, String> extraParams = datasourceInfo.getExtraParams();
        String ducklakeFilePath = DBUtils.resolveDuckLakeMetadataLocation(datasourceInfo);

        // 同一 DuckLake 的连接可能来自同一连接池的多个连接，ATTACH 为库级操作，需串行处理
        ReentrantLock lock = DUCKLAKE_LOCKS.computeIfAbsent(ducklakeFilePath, key -> new ReentrantLock());
        lock.lock();
        try {
            Statement stmt;

            stmt = conn.createStatement();
            try { DuckDbExtensions.install(stmt, "ducklake"); } catch (Exception ignored) {}
            try { stmt.execute("LOAD ducklake"); } catch (Exception ignored) {}
            try { stmt.close(); } catch (Exception ignored) {}

            if (extraParams != null) {
                String store = extraParams.get("s3.data_path");
                if (store != null && store.startsWith("s3://")) {
                    String keyId = extraParams.get("s3.key_id");
                    String secret = extraParams.get("s3.secret");
                    String endpoint = extraParams.get("s3.endpoint");
                    String urlStyle = extraParams.get("s3.url_style");
                    String useSslValue = extraParams.get("s3.use_ssl");

                    if (keyId != null && secret != null && endpoint != null) {
                        com.data.metadata.util.S3EndpointUtils.NormalizedEndpoint normalized =
                            com.data.metadata.util.S3EndpointUtils.normalize(endpoint, useSslValue);
                        boolean useSsl = Boolean.TRUE.equals(normalized.useSsl());
                        String style = urlStyle == null || urlStyle.isBlank() ? "path" : urlStyle.trim();
                        stmt = conn.createStatement();
                        String s3Secret = String.format(
                            "CREATE OR REPLACE SECRET (TYPE s3, KEY_ID '%s', SECRET '%s', ENDPOINT '%s', url_style '%s', USE_SSL %s);",
                            keyId,
                            secret,
                            normalized.endpoint(),
                            style,
                            useSsl
                        );
                        stmt.execute(s3Secret);
                        try { stmt.close(); } catch (Exception ignored) {}
                    }
                }
            }

            // DuckLake 必须以 "ducklake:" 形式挂载，否则会被当成普通 DuckDB 库，暴露 ducklake_* 元数据表
            String attachedType = getAttachedDatabaseType(conn, DUCKLAKE_CATALOG);
            if (!"ducklake".equalsIgnoreCase(attachedType)) {
                // 兼容历史错误挂载：已作为普通 duckdb 库挂载时先卸载再重新按时挂载
                if (attachedType != null) {
                    stmt = conn.createStatement();
                    try { stmt.execute("DETACH " + DUCKLAKE_CATALOG + ";"); } catch (Exception ignored) {}
                    try { stmt.close(); } catch (Exception ignored) {}
                }

                StringBuilder attachSql = new StringBuilder(
                    String.format("ATTACH 'ducklake:%s' AS %s", JdbcMetadata.escapeSqlString(ducklakeFilePath), DUCKLAKE_CATALOG)
                );
                String store = extraParams != null ? extraParams.get("s3.data_path") : null;
                if (store != null && !store.trim().isEmpty()) {
                    attachSql.append(" (data_path '").append(JdbcMetadata.escapeSqlString(store)).append("')");
                }
                attachSql.append(";");

                stmt = conn.createStatement();
                stmt.execute(attachSql.toString());
                try { stmt.close(); } catch (Exception ignored) {}
            }
        } finally {
            lock.unlock();
        }
    }

    private static String getAttachedDatabaseType(Connection conn, String catalog) throws SQLException {
        try (
            Statement stmt = conn.createStatement();
            ResultSet rs = stmt.executeQuery(
                String.format("SELECT type FROM duckdb_databases() WHERE database_name = '%s'", catalog)
            )
        ) {
            return rs.next() ? rs.getString(1) : null;
        }
    }
}
