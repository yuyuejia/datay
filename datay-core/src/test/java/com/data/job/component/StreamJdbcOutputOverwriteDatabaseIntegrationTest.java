package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.metadata.util.DBUtils;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 「数据源输出」overwrite 模式在常见关系型数据库上的清表验证。
 *
 * <p>覆盖 MySQL、PostgreSQL、Oracle、SQL Server、达梦：预先写入旧数据，
 * 再以 overwrite 模式写入新数据，校验旧数据被整体清空且新数据正确落库。</p>
 *
 * <p>目标库不可达时自动跳过对应用例。</p>
 */
public class StreamJdbcOutputOverwriteDatabaseIntegrationTest extends ComponentTestBase {

    private static final DbCase MYSQL = new DbCase(
        "MySQL",
        "MYSQL",
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
        "root",
        "1234qwer",
        "test",
        "sjdo_ow_mysql",
        "BIGINT",
        "VARCHAR(100)",
        "test.sjdo_ow_mysql"
    );

    private static final DbCase POSTGRESQL = new DbCase(
        "PostgreSQL",
        "POSTGRESQL",
        "jdbc:postgresql://127.0.0.1:5432/testdb",
        "admin",
        "123456",
        "public",
        "sjdo_ow_pg",
        "BIGINT",
        "VARCHAR(100)",
        "public.sjdo_ow_pg"
    );

    private static final DbCase ORACLE = new DbCase(
        "Oracle",
        "ORACLE",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1",
        "datay",
        "datay123",
        "DATAY",
        "SJDO_OW_ORACLE",
        "NUMBER(19)",
        "VARCHAR2(100)",
        "DATAY.SJDO_OW_ORACLE"
    );

    private static final DbCase SQLSERVER = new DbCase(
        "SQL Server",
        "SQLSERVER",
        "jdbc:sqlserver://127.0.0.1:14333;databaseName=datay_cdc;encrypt=true;trustServerCertificate=true;loginTimeout=5",
        "datay",
        "Datay123456!",
        "dbo",
        "SJDO_OW_SQLSERVER",
        "BIGINT",
        "NVARCHAR(100)",
        "dbo.SJDO_OW_SQLSERVER"
    );

    private static final DbCase DM = new DbCase(
        "达梦",
        "DM",
        "jdbc:dm://127.0.0.1:5236",
        "DATAY",
        "Datay123456",
        "DATAY",
        "SJDO_OW_DM",
        "BIGINT",
        "VARCHAR(100)",
        "DATAY.SJDO_OW_DM"
    );

    private static final String DORIS_URL = "jdbc:mysql://127.0.0.1:9030/?useSSL=false&allowPublicKeyRetrieval=true";
    private static final String DORIS_SCHEMA = "datay_ow_it";
    private static final String DORIS_TABLE = "sjdo_ow_doris";
    private static final String DORIS_USER = "root";
    private static final String DORIS_PASSWORD = "";

    @AfterEach
    public void closePools() {
        for (DbCase db : new DbCase[] { MYSQL, POSTGRESQL, ORACLE, SQLSERVER, DM }) {
            DBUtils.closePool(db.url(), db.user());
        }
    }

    @Test
    @Timeout(180000)
    public void mysqlOverwriteClearsExistingRows() throws Exception {
        verifyOverwrite(MYSQL);
    }

    @Test
    @Timeout(180000)
    public void postgresqlOverwriteClearsExistingRows() throws Exception {
        verifyOverwrite(POSTGRESQL);
    }

    @Test
    @Timeout(180000)
    public void oracleOverwriteClearsExistingRows() throws Exception {
        verifyOverwrite(ORACLE);
    }

    @Test
    @Timeout(180000)
    public void sqlServerOverwriteClearsExistingRows() throws Exception {
        verifyOverwrite(SQLSERVER);
    }

    @Test
    @Timeout(180000)
    public void dmOverwriteClearsExistingRows() throws Exception {
        verifyOverwrite(DM);
    }

    @Test
    @Timeout(180000)
    public void dorisOverwriteClearsExistingRows() throws Exception {
        DatasourceInfo admin = datasource("DORIS", DORIS_URL, DORIS_USER, DORIS_PASSWORD, null);
        assumeTrue(canConnect(admin), "Doris 不可用，跳过 overwrite 验证");

        DatasourceInfo datasource = datasource(
            "DORIS",
            "jdbc:mysql://127.0.0.1:9030/" + DORIS_SCHEMA + "?useSSL=false&allowPublicKeyRetrieval=true",
            DORIS_USER,
            DORIS_PASSWORD,
            DORIS_SCHEMA
        );
        String qualified = DORIS_SCHEMA + "." + DORIS_TABLE;

        try {
            execute(admin, "CREATE DATABASE IF NOT EXISTS " + DORIS_SCHEMA);
            executeIgnore(admin, "DROP TABLE IF EXISTS " + qualified);
            execute(
                admin,
                "CREATE TABLE " + qualified + " (id BIGINT, name VARCHAR(100)) " +
                "ENGINE=OLAP DUPLICATE KEY(id) " +
                "DISTRIBUTED BY HASH(id) BUCKETS 1 " +
                "PROPERTIES (\"replication_num\" = \"1\")"
            );
            execute(admin, "INSERT INTO " + qualified + " VALUES (1, 'old-1'), (2, 'old-2')");

            StreamJdbcOutput sink = new StreamJdbcOutput();
            initComponent(sink, "sink", "sink");
            sink.setDatasource(datasource);
            sink.setSchema(DORIS_SCHEMA);
            sink.setTable(DORIS_TABLE);
            sink.setModel("overwrite");

            JSONObject record = new JSONObject();
            record.put("id", 10L);
            record.put("name", "new-10");
            JSONArray records = new JSONArray();
            records.add(record);

            FlowFile flowFile = new FlowFile();
            flowFile.setJsonArray(records);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "INSERT");
            flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, DORIS_TABLE);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, DORIS_SCHEMA);
            sink.execute(flowFile);

            assertEquals(1, countBySql(admin, "SELECT COUNT(*) FROM " + qualified), "Doris overwrite 后只应保留本批数据");
            assertEquals("new-10", queryStringBySql(admin, "SELECT name FROM " + qualified + " WHERE id = 10"));
            assertFalse(
                existsBySql(admin, "SELECT 1 FROM " + qualified + " WHERE id IN (1, 2)"),
                "Doris 旧数据应被清空"
            );
        } finally {
            executeIgnore(admin, "DROP TABLE IF EXISTS " + qualified);
            DBUtils.closePool(datasource.getUrl(), DORIS_USER);
            DBUtils.closePool(admin.getUrl(), DORIS_USER);
        }
    }

    private void verifyOverwrite(DbCase db) throws Exception {
        DatasourceInfo datasource = db.datasource();
        assumeTrue(canConnect(datasource), db.name() + " 不可用，跳过 overwrite 验证");

        executeIgnore(db, "DROP TABLE " + db.qualifiedTable());
        execute(db, "CREATE TABLE " + db.qualifiedTable() + " (id " + db.idType() + " PRIMARY KEY, name " + db.nameType() + ")");
        execute(db, "INSERT INTO " + db.qualifiedTable() + " (id, name) VALUES (1, 'old-1')");
        execute(db, "INSERT INTO " + db.qualifiedTable() + " (id, name) VALUES (2, 'old-2')");

        try {
            StreamJdbcOutput sink = new StreamJdbcOutput();
            initComponent(sink, "sink", "sink");
            sink.setDatasource(datasource);
            sink.setSchema(db.schema());
            sink.setTable(db.table());
            sink.setModel("overwrite");

            JSONObject record = new JSONObject();
            record.put("id", 10L);
            record.put("name", "new-10");
            JSONArray records = new JSONArray();
            records.add(record);

            FlowFile flowFile = new FlowFile();
            flowFile.setJsonArray(records);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "INSERT");
            flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, db.table());
            flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, db.schema());
            sink.execute(flowFile);

            assertEquals(1, count(datasource, db), db.name() + " overwrite 后只应保留本批数据");
            assertEquals("new-10", queryString(datasource, db, "SELECT name FROM " + db.qualifiedTable() + " WHERE id = 10"));
            assertFalse(exists(datasource, db, 1L), db.name() + " 旧数据 id=1 应被清空");
            assertFalse(exists(datasource, db, 2L), db.name() + " 旧数据 id=2 应被清空");
        } finally {
            executeIgnore(db, "DROP TABLE " + db.qualifiedTable());
        }
    }

    private boolean canConnect(DatasourceInfo datasource) {
        try (Connection ignored = DBUtils.getConnection(datasource)) {
            return true;
        } catch (Exception e) {
            DBUtils.closePool(datasource.getUrl(), datasource.getUsername());
            return false;
        }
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

    private void execute(DbCase db, String sql) throws Exception {
        execute(db.datasource(), sql);
    }

    private void execute(DatasourceInfo datasource, String sql) throws Exception {
        try (Connection conn = DBUtils.getConnection(datasource); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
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

    private boolean existsBySql(DatasourceInfo datasource, String sql) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(sql)
        ) {
            return rs.next();
        }
    }

    private String queryStringBySql(DatasourceInfo datasource, String sql) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(sql)
        ) {
            assertTrue(rs.next(), "未找到预期数据：" + sql);
            return rs.getString(1);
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

    private int count(DatasourceInfo datasource, DbCase db) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + db.qualifiedTable())
        ) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private boolean exists(DatasourceInfo datasource, DbCase db, long id) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("SELECT 1 FROM " + db.qualifiedTable() + " WHERE id = " + id)
        ) {
            return rs.next();
        }
    }

    private String queryString(DatasourceInfo datasource, DbCase db, String sql) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(sql)
        ) {
            assertTrue(rs.next(), db.name() + " 未找到预期数据：" + sql);
            return rs.getString(1);
        }
    }

    private record DbCase(
        String name,
        String type,
        String url,
        String user,
        String password,
        String schema,
        String table,
        String idType,
        String nameType,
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
