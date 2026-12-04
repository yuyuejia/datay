package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 「数据源输出」update（UPSERT）模式在常见数据库上的真实验证。
 *
 * <p>覆盖 MySQL、PostgreSQL、SQL Server、达梦、Doris：目标表预置两条旧数据，
 * 再以 update 模式写入「更新已有行 + 新增一行」，校验已有行被更新、新行被插入、
 * 未涉及的旧行保持不变，且不会产生重复数据。</p>
 *
 * <p>目标库不可达时自动跳过对应用例。</p>
 */
public class StreamJdbcOutputUpdateModeDatabaseIntegrationTest extends ComponentTestBase {

    private static final DbCase MYSQL = new DbCase(
        "MySQL",
        "MYSQL",
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
        "root",
        "1234qwer",
        "test",
        "sjdo_upd_mysql",
        "CREATE TABLE test.sjdo_upd_mysql (id BIGINT PRIMARY KEY, name VARCHAR(100))",
        "test.sjdo_upd_mysql"
    );

    private static final DbCase POSTGRESQL = new DbCase(
        "PostgreSQL",
        "POSTGRESQL",
        "jdbc:postgresql://127.0.0.1:5432/testdb",
        "admin",
        "123456",
        "public",
        "sjdo_upd_pg",
        "CREATE TABLE public.sjdo_upd_pg (id BIGINT PRIMARY KEY, name VARCHAR(100))",
        "public.sjdo_upd_pg"
    );

    private static final DbCase SQLSERVER = new DbCase(
        "SQL Server",
        "SQLSERVER",
        "jdbc:sqlserver://127.0.0.1:14333;databaseName=datay_cdc;encrypt=true;trustServerCertificate=true;loginTimeout=5",
        "datay",
        "Datay123456!",
        "dbo",
        "SJDO_UPD_SQLSERVER",
        "CREATE TABLE dbo.SJDO_UPD_SQLSERVER (id BIGINT PRIMARY KEY, name NVARCHAR(100))",
        "dbo.SJDO_UPD_SQLSERVER"
    );

    private static final DbCase DM = new DbCase(
        "达梦",
        "DM",
        "jdbc:dm://127.0.0.1:5236",
        "DATAY",
        "Datay123456",
        "DATAY",
        "SJDO_UPD_DM",
        "CREATE TABLE DATAY.SJDO_UPD_DM (id BIGINT PRIMARY KEY, name VARCHAR(100))",
        "DATAY.SJDO_UPD_DM"
    );

    private static final String DORIS_ADMIN_URL = "jdbc:mysql://127.0.0.1:9030/?useSSL=false&allowPublicKeyRetrieval=true";
    private static final String DORIS_SCHEMA = "datay_upd_it";
    private static final String DORIS_TABLE = "sjdo_upd_doris";

    @AfterEach
    public void closePools() {
        for (DbCase db : new DbCase[] { MYSQL, POSTGRESQL, SQLSERVER, DM }) {
            DBUtils.closePool(db.url(), db.user());
        }
        DBUtils.closePool(DORIS_ADMIN_URL, "root");
        DBUtils.closePool(
            "jdbc:mysql://127.0.0.1:9030/" + DORIS_SCHEMA + "?useSSL=false&allowPublicKeyRetrieval=true",
            "root"
        );
    }

    @Test
    @Timeout(180000)
    public void mysqlUpdateModeUpsertsExistingRows() throws Exception {
        verifyUpdate(MYSQL);
    }

    @Test
    @Timeout(180000)
    public void postgresqlUpdateModeUpsertsExistingRows() throws Exception {
        verifyUpdate(POSTGRESQL);
    }

    @Test
    @Timeout(180000)
    public void sqlServerUpdateModeUpsertsExistingRows() throws Exception {
        verifyUpdate(SQLSERVER);
    }

    @Test
    @Timeout(180000)
    public void dmUpdateModeUpsertsExistingRows() throws Exception {
        verifyUpdate(DM);
    }

    @Test
    @Timeout(180000)
    public void sqlServerUpdateModeWithoutTargetPrimaryKeyUsesMerge() throws Exception {
        DatasourceInfo datasource = datasource("SQLSERVER", SQLSERVER.url(), SQLSERVER.user(), SQLSERVER.password(), "dbo");
        assumeTrue(canConnect(datasource), "SQL Server 不可用，跳过 update 验证");

        String qualified = "dbo.SJDO_UPD_NOPK_SQLSERVER";
        executeIgnore(datasource, "DROP TABLE " + qualified);
        execute(datasource, "CREATE TABLE " + qualified + " (id BIGINT, name NVARCHAR(100))");
        seed(datasource, qualified);
        try {
            runUpdate(datasource, "dbo", "SJDO_UPD_NOPK_SQLSERVER", sourceTableWithIdPk("SJDO_UPD_NOPK_SQLSERVER"));

            assertEquals(3, countBySql(datasource, "SELECT COUNT(*) FROM " + qualified), "SQL Server 无主键表 update 后行数应正确");
            assertEquals("updated-1", queryStringBySql(datasource, "SELECT name FROM " + qualified + " WHERE id = 1"));
            assertEquals("new-3", queryStringBySql(datasource, "SELECT name FROM " + qualified + " WHERE id = 3"));
        } finally {
            executeIgnore(datasource, "DROP TABLE " + qualified);
            DBUtils.closePool(datasource.getUrl(), datasource.getUsername());
        }
    }

    @Test
    @Timeout(180000)
    public void dmUpdateModeWithoutTargetPrimaryKeyUsesMerge() throws Exception {
        DatasourceInfo datasource = datasource("DM", DM.url(), DM.user(), DM.password(), "DATAY");
        assumeTrue(canConnect(datasource), "达梦 不可用，跳过 update 验证");

        String qualified = "DATAY.SJDO_UPD_NOPK_DM";
        executeIgnore(datasource, "DROP TABLE " + qualified);
        execute(datasource, "CREATE TABLE " + qualified + " (id BIGINT, name VARCHAR(100))");
        seed(datasource, qualified);
        try {
            runUpdate(datasource, "DATAY", "SJDO_UPD_NOPK_DM", sourceTableWithIdPk("SJDO_UPD_NOPK_DM"));

            assertEquals(3, countBySql(datasource, "SELECT COUNT(*) FROM " + qualified), "达梦无主键表 update 后行数应正确");
            assertEquals("updated-1", queryStringBySql(datasource, "SELECT name FROM " + qualified + " WHERE id = 1"));
            assertEquals("new-3", queryStringBySql(datasource, "SELECT name FROM " + qualified + " WHERE id = 3"));
        } finally {
            executeIgnore(datasource, "DROP TABLE " + qualified);
            DBUtils.closePool(datasource.getUrl(), datasource.getUsername());
        }
    }

    @Test
    @Timeout(180000)
    public void dorisUpdateModeUpsertsExistingRows() throws Exception {
        DatasourceInfo admin = datasource("DORIS", DORIS_ADMIN_URL, "root", "", null);
        assumeTrue(canConnect(admin), "Doris 不可用，跳过 update 验证");

        String qualified = DORIS_SCHEMA + "." + DORIS_TABLE;
        DatasourceInfo datasource = datasource(
            "DORIS",
            "jdbc:mysql://127.0.0.1:9030/" + DORIS_SCHEMA + "?useSSL=false&allowPublicKeyRetrieval=true",
            "root",
            "",
            DORIS_SCHEMA
        );
        try {
            execute(admin, "CREATE DATABASE IF NOT EXISTS " + DORIS_SCHEMA);
            executeIgnore(admin, "DROP TABLE IF EXISTS " + qualified);
            execute(
                admin,
                "CREATE TABLE " + qualified + " (id BIGINT, name VARCHAR(100)) " +
                "UNIQUE KEY(id) DISTRIBUTED BY HASH(id) BUCKETS 1 " +
                "PROPERTIES (\"replication_num\" = \"1\")"
            );
            seed(admin, qualified);

            runUpdate(datasource, DORIS_SCHEMA, DORIS_TABLE);

            assertEquals(3, countBySql(admin, "SELECT COUNT(*) FROM " + qualified), "Doris update 后行数应正确");
            assertEquals("updated-1", queryStringBySql(admin, "SELECT name FROM " + qualified + " WHERE id = 1"));
            assertEquals("old-2", queryStringBySql(admin, "SELECT name FROM " + qualified + " WHERE id = 2"));
            assertEquals("new-3", queryStringBySql(admin, "SELECT name FROM " + qualified + " WHERE id = 3"));
        } finally {
            executeIgnore(admin, "DROP TABLE IF EXISTS " + qualified);
            DBUtils.closePool(datasource.getUrl(), "root");
            DBUtils.closePool(admin.getUrl(), "root");
        }
    }

    private void verifyUpdate(DbCase db) throws Exception {
        DatasourceInfo datasource = db.datasource();
        assumeTrue(canConnect(datasource), db.name() + " 不可用，跳过 update 验证");

        executeIgnore(db, "DROP TABLE " + db.qualifiedTable());
        execute(db, db.createDdl());
        seed(datasource, db.qualifiedTable());

        try {
            runUpdate(datasource, db.schema(), db.table());

            assertEquals(3, count(datasource, db.qualifiedTable()), db.name() + " update 后行数应正确");
            assertEquals("updated-1", queryString(datasource, "SELECT name FROM " + db.qualifiedTable() + " WHERE id = 1"));
            assertEquals("old-2", queryString(datasource, "SELECT name FROM " + db.qualifiedTable() + " WHERE id = 2"));
            assertEquals("new-3", queryString(datasource, "SELECT name FROM " + db.qualifiedTable() + " WHERE id = 3"));
            assertTrue(exists(datasource, "SELECT 1 FROM " + db.qualifiedTable() + " WHERE id = 1"), db.name() + " 应保留更新后的行");
        } finally {
            executeIgnore(db, "DROP TABLE " + db.qualifiedTable());
        }
    }

    private void seed(DatasourceInfo datasource, String qualifiedTable) throws Exception {
        execute(datasource, "INSERT INTO " + qualifiedTable + " (id, name) VALUES (1, 'old-1')");
        execute(datasource, "INSERT INTO " + qualifiedTable + " (id, name) VALUES (2, 'old-2')");
    }

    private void runUpdate(DatasourceInfo datasource, String schema, String table) throws Exception {
        runUpdate(datasource, schema, table, null);
    }

    private void runUpdate(DatasourceInfo datasource, String schema, String table, TableMeta sourceMeta) throws Exception {
        StreamJdbcOutput sink = new StreamJdbcOutput();
        initComponent(sink, "sink", "sink");
        sink.setDatasource(datasource);
        sink.setSchema(schema);
        sink.setTable(table);
        sink.setModel("update");

        JSONArray records = new JSONArray();
        records.add(record(1L, "updated-1"));
        records.add(record(3L, "new-3"));

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(records);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, table);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, schema);
        if (sourceMeta != null) {
            flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, sourceMeta);
        }
        sink.execute(flowFile);
    }

    private TableMeta sourceTableWithIdPk(String table) {
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        ColumnMeta name = new ColumnMeta("name", "VARCHAR");
        TableMeta meta = new TableMeta(table, List.of(id, name));
        meta.setDbType("MYSQL");
        return meta;
    }

    private JSONObject record(long id, String name) {
        JSONObject record = new JSONObject();
        record.put("id", id);
        record.put("name", name);
        return record;
    }

    private DatasourceInfo datasource(String type, String url, String user, String password, String schema) {
        DatasourceInfo info = new DatasourceInfo();
        info.setType(type);
        info.setUrl(url);
        info.setUsername(user);
        info.setPassword(password);
        info.setDbschema(schema);
        return info;
    }

    private boolean canConnect(DatasourceInfo datasource) {
        try (Connection ignored = DBUtils.getConnection(datasource)) {
            return true;
        } catch (Exception e) {
            DBUtils.closePool(datasource.getUrl(), datasource.getUsername());
            return false;
        }
    }

    private void execute(DbCase db, String sql) throws Exception {
        execute(db.datasource(), sql);
    }

    private void execute(DatasourceInfo datasource, String sql) throws Exception {
        try (Connection conn = DBUtils.getConnection(datasource); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private void executeIgnore(DbCase db, String sql) {
        executeIgnore(db.datasource(), sql);
    }

    private void executeIgnore(DatasourceInfo datasource, String sql) {
        try {
            execute(datasource, sql);
        } catch (Exception ignored) {
            // 清理语句失败不影响验证结果
        }
    }

    private int count(DatasourceInfo datasource, String qualifiedTable) throws Exception {
        return countBySql(datasource, "SELECT COUNT(*) FROM " + qualifiedTable);
    }

    private int countBySql(DatasourceInfo datasource, String sql) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(sql)
        ) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private boolean exists(DatasourceInfo datasource, String sql) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(sql)
        ) {
            return rs.next();
        }
    }

    private String queryString(DatasourceInfo datasource, String sql) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(sql)
        ) {
            assertTrue(rs.next(), "未找到预期数据：" + sql);
            return rs.getString(1);
        }
    }

    private String queryStringBySql(DatasourceInfo datasource, String sql) throws Exception {
        return queryString(datasource, sql);
    }

    private record DbCase(
        String name,
        String type,
        String url,
        String user,
        String password,
        String schema,
        String table,
        String createDdl,
        String qualifiedTable
    ) {
        DatasourceInfo datasource() {
            DatasourceInfo info = new DatasourceInfo();
            info.setType(type);
            info.setUrl(url);
            info.setUsername(user);
            info.setPassword(password);
            info.setDbschema(schema);
            return info;
        }
    }
}
