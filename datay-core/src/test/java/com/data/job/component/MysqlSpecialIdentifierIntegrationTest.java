package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.datasource.provider.MysqlDataSourceProvider;
import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.job.FlowFile;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.MysqlConverter;
import com.data.metadata.util.DBUtils;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 使用真实 MySQL 验证含特殊字符（连字符）的库名/表名链路。
 *
 * <p>覆盖 Provider 限定名、StreamJdbcInput 查询 SQL、JDBC 元数据读取、MysqlConverter
 * DDL/DML 以及 StreamJdbcInput → StreamJdbcOutput 端到端同步。默认连接本地 MySQL
 * （127.0.0.1:3307，root/password），可通过系统属性覆盖：</p>
 * <pre>
 * -Ddatay.test.mysql.special.adminUrl
 * -Ddatay.test.mysql.special.url
 * -Ddatay.test.mysql.special.schema
 * -Ddatay.test.mysql.user
 * -Ddatay.test.mysql.password
 * </pre>
 * MySQL 不可用时测试自动跳过。
 */
class MysqlSpecialIdentifierIntegrationTest extends ComponentTestBase {

    private static final String BASE_ADMIN_URL =
        "jdbc:mysql://127.0.0.1:3307/?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8";
    private static final String ADMIN_URL = System.getProperty("datay.test.mysql.special.adminUrl", BASE_ADMIN_URL);
    private static final String USER = System.getProperty("datay.test.mysql.user", "root");
    private static final String PASSWORD = System.getProperty("datay.test.mysql.password", "password");
    private static final String SCHEMA = System.getProperty("datay.test.mysql.special.schema", "datay-special-verify");
    private static final String URL = System.getProperty(
        "datay.test.mysql.special.url",
        "jdbc:mysql://127.0.0.1:3307/" + SCHEMA
            + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8"
    );
    private static final String TARGET_SCHEMA = SCHEMA + "-target";
    private static final String TARGET_URL = "jdbc:mysql://127.0.0.1:3307/" + TARGET_SCHEMA
        + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8";
    private static final String SOURCE_TABLE = "wln_shop_orders";
    private static final String HYPHEN_TABLE = "test-bys";
    private static final String ITEM_TABLE = "wln-shop-items";
    private static final String TARGET_TABLE = "wln-shop-orders-copy";

    @BeforeAll
    static void prepareMysql() throws Exception {
        assumeTrue(canConnect(ADMIN_URL), "MySQL 不可用，跳过含特殊字符标识符的真实 MySQL 验证");

        try (Connection conn = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD); Statement st = conn.createStatement()) {
            st.execute("CREATE DATABASE IF NOT EXISTS " + quote(SCHEMA) + " DEFAULT CHARACTER SET utf8mb4");
            st.execute("CREATE DATABASE IF NOT EXISTS " + quote(TARGET_SCHEMA) + " DEFAULT CHARACTER SET utf8mb4");
            st.execute("DROP TABLE IF EXISTS " + qualified(SCHEMA, SOURCE_TABLE));
            st.execute("DROP TABLE IF EXISTS " + qualified(SCHEMA, HYPHEN_TABLE));
            st.execute("DROP TABLE IF EXISTS " + qualified(SCHEMA, ITEM_TABLE));
            st.execute("DROP TABLE IF EXISTS " + qualified(TARGET_SCHEMA, TARGET_TABLE));
            st.execute(
                "CREATE TABLE " + qualified(SCHEMA, SOURCE_TABLE)
                    + " (id BIGINT PRIMARY KEY, order_no VARCHAR(32) NOT NULL)"
            );
            st.execute(
                "INSERT INTO " + qualified(SCHEMA, SOURCE_TABLE)
                    + " (id, order_no) VALUES (1, 'A001'), (2, 'A002')"
            );
            st.execute(
                "CREATE TABLE " + qualified(SCHEMA, HYPHEN_TABLE)
                    + " (id BIGINT PRIMARY KEY, name VARCHAR(32) NOT NULL)"
            );
            st.execute(
                "INSERT INTO " + qualified(SCHEMA, HYPHEN_TABLE)
                    + " (id, name) VALUES (1, 'alpha'), (2, 'beta')"
            );
        }
    }

    @AfterAll
    static void cleanupMysql() {
        if (!canConnect(ADMIN_URL)) {
            return;
        }
        try (Connection conn = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + qualified(SCHEMA, SOURCE_TABLE));
            st.execute("DROP TABLE IF EXISTS " + qualified(SCHEMA, HYPHEN_TABLE));
            st.execute("DROP TABLE IF EXISTS " + qualified(SCHEMA, ITEM_TABLE));
            st.execute("DROP TABLE IF EXISTS " + qualified(TARGET_SCHEMA, TARGET_TABLE));
        } catch (Exception ignored) {
            // 清理失败不影响验证结果
        }
    }

    @Test
    @Timeout(60_000)
    void streamJdbcInputSqlExecutesAgainstRealMysql() throws Exception {
        DatasourceInfo datasource = mysqlDatasource(URL, SCHEMA);
        StreamJdbcInput input = new StreamJdbcInput();
        initComponent(input, "mysql-special-input", "StreamJdbcInput");
        input.setDatasource(datasource);

        TableMeta table = new TableMeta(SCHEMA, SOURCE_TABLE);
        String qualifiedSourceTable = new MysqlDataSourceProvider()
            .qualifiedSourceTableName(datasource, SCHEMA, SOURCE_TABLE);
        assertEquals(quote(SCHEMA) + "." + SOURCE_TABLE, qualifiedSourceTable);

        String query = input.buildQuery(table, null, new FlowFile(), null);
        assertEquals("SELECT * FROM " + quote(SCHEMA) + "." + SOURCE_TABLE, query);

        String partitionQuery = input.buildQuery(table, null, new FlowFile(), "id >= 2 AND id < 3");
        assertEquals(
            "SELECT * FROM " + quote(SCHEMA) + "." + SOURCE_TABLE + " WHERE (id >= 2 AND id < 3)",
            partitionQuery
        );

        try (Connection conn = DriverManager.getConnection(URL, USER, PASSWORD)) {
            try (Statement st = conn.createStatement(); ResultSet all = st.executeQuery(query)) {
                assertTrue(all.next());
                assertEquals(1L, all.getLong(1));
                assertEquals("A001", all.getString(2));
                assertTrue(all.next());
                assertEquals(2L, all.getLong(1));
                assertEquals("A002", all.getString(2));
                assertFalse(all.next());
            }
            try (Statement st = conn.createStatement(); ResultSet partitioned = st.executeQuery(partitionQuery)) {
                assertTrue(partitioned.next());
                assertEquals(2L, partitioned.getLong(1));
                assertEquals("A002", partitioned.getString(2));
                assertFalse(partitioned.next());
            }
        }
    }

    @Test
    @Timeout(60_000)
    void streamJdbcInputQuotesHyphenatedTableAgainstRealMysql() throws Exception {
        DatasourceInfo datasource = mysqlDatasource(URL, SCHEMA);
        StreamJdbcInput input = new StreamJdbcInput();
        initComponent(input, "mysql-special-table-input", "StreamJdbcInput");
        input.setDatasource(datasource);

        TableMeta table = new TableMeta(SCHEMA, HYPHEN_TABLE);
        String query = input.buildQuery(table, null, new FlowFile(), null);
        assertEquals("SELECT * FROM " + qualified(SCHEMA, HYPHEN_TABLE), query);

        try (
            Connection conn = DriverManager.getConnection(URL, USER, PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(query)
        ) {
            assertTrue(rs.next());
            assertEquals(1L, rs.getLong(1));
            assertEquals("alpha", rs.getString(2));
            assertTrue(rs.next());
            assertEquals(2L, rs.getLong(1));
            assertEquals("beta", rs.getString(2));
            assertFalse(rs.next());
        }
    }

    @Test
    @Timeout(60_000)
    void metadataReaderReadsSpecialSchemaTables() throws Exception {
        DatasourceInfo datasource = mysqlDatasource(URL, SCHEMA);
        MysqlDataSourceProvider provider = new MysqlDataSourceProvider();

        try (Connection conn = DriverManager.getConnection(URL, USER, PASSWORD)) {
            List<TableMeta> tables = provider.getTables(conn, SCHEMA, null, null);
            assertTrue(tables.stream().anyMatch(t -> SOURCE_TABLE.equals(t.getTable())), "应能读取带连字符库中的表");

            TableMeta meta = DBUtils.getTableMetaData(datasource, conn, SCHEMA, SOURCE_TABLE);
            assertNotNull(meta);
            assertEquals(SOURCE_TABLE, meta.getTable());
            assertTrue(meta.columns().stream().anyMatch(c -> "id".equals(c.getName())), "缺少 id 列");
            assertTrue(meta.columns().stream().anyMatch(c -> "order_no".equals(c.getName())), "缺少 order_no 列");
        }
    }

    @Test
    @Timeout(60_000)
    void converterDdlAndDmlExecuteAgainstRealMysql() throws Exception {
        MysqlConverter converter = new MysqlConverter();
        TableMeta table = new TableMeta(ITEM_TABLE);
        table.setSchema(SCHEMA);
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        table.addColumn(id);
        table.addColumn(new ColumnMeta("name", "VARCHAR", 64, 0, 0));

        String ddl = converter.generateTableDDL(table);
        String insert = converter.generateInsertSQL(table);
        String replace = converter.generateReplaceSQL(table);
        String delete = converter.generateDeleteSQL(table);

        assertTrue(ddl.startsWith("CREATE TABLE " + qualified(SCHEMA, ITEM_TABLE) + " ("), ddl);
        assertTrue(insert.startsWith("INSERT INTO " + qualified(SCHEMA, ITEM_TABLE) + " "), insert);
        assertTrue(replace.startsWith("REPLACE INTO " + qualified(SCHEMA, ITEM_TABLE) + " "), replace);
        assertTrue(delete.startsWith("DELETE FROM " + qualified(SCHEMA, ITEM_TABLE) + " "), delete);

        try (Connection conn = DriverManager.getConnection(URL, USER, PASSWORD); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + qualified(SCHEMA, ITEM_TABLE));
            st.execute(ddl);

            try (PreparedStatement insertPs = conn.prepareStatement(insert)) {
                insertPs.setLong(1, 1L);
                insertPs.setString(2, "alpha");
                assertEquals(1, insertPs.executeUpdate());
            }
            try (PreparedStatement replacePs = conn.prepareStatement(replace)) {
                replacePs.setLong(1, 1L);
                replacePs.setString(2, "beta");
                // MySQL REPLACE 先删除再插入，受影响行数为 2
                assertEquals(2, replacePs.executeUpdate());
            }
            try (PreparedStatement selectPs = conn.prepareStatement("SELECT COUNT(*), MAX(`name`) FROM " + qualified(SCHEMA, ITEM_TABLE))) {
                try (ResultSet rs = selectPs.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1));
                    assertEquals("beta", rs.getString(2));
                }
            }
            try (PreparedStatement deletePs = conn.prepareStatement(delete)) {
                deletePs.setLong(1, 1L);
                assertEquals(1, deletePs.executeUpdate());
            }
            try (Statement countSt = conn.createStatement();
                 ResultSet rs = countSt.executeQuery("SELECT COUNT(*) FROM " + qualified(SCHEMA, ITEM_TABLE))) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
        }
    }

    @Test
    @Timeout(120_000)
    void endToEndFlowSyncsBetweenHyphenatedSchemas() throws Exception {
        // 连续执行两次：第一次自动建表，第二次复用已有表并清空重写
        runJob(syncJob());
        assertTargetRows();
        runJob(syncJob());
        assertTargetRows();
    }

    private void runJob(String job) throws Exception {
        new ETLFlowTask().runJob(job);
    }

    private void assertTargetRows() throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(TARGET_URL, USER, PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT id, order_no FROM " + qualified(TARGET_SCHEMA, TARGET_TABLE) + " ORDER BY id"
            )
        ) {
            assertTrue(rs.next());
            assertEquals(1L, rs.getLong(1));
            assertEquals("A001", rs.getString(2));
            assertTrue(rs.next());
            assertEquals(2L, rs.getLong(1));
            assertEquals("A002", rs.getString(2));
            assertFalse(rs.next());
        }
    }

    private String syncJob() {
        return """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "type": "mysql",
                    "url": "%s",
                    "driver": "com.mysql.cj.jdbc.Driver",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
                  "table": "%s"
                },
                {
                  ".id": "StreamJdbcOutput",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {
                    "type": "mysql",
                    "url": "%s",
                    "driver": "com.mysql.cj.jdbc.Driver",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
                  "table": "%s",
                  "model": "overwrite"
                }
              ],
              "connections": [
                { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            URL, USER, PASSWORD, SCHEMA, SCHEMA, SOURCE_TABLE,
            TARGET_URL, USER, PASSWORD, TARGET_SCHEMA, TARGET_SCHEMA, TARGET_TABLE
        );
    }

    private static DatasourceInfo mysqlDatasource(String url, String schema) {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("mysql");
        datasource.setUrl(url);
        datasource.setUsername(USER);
        datasource.setPassword(PASSWORD);
        datasource.setDbschema(schema);
        return datasource;
    }

    private static String quote(String identifier) {
        return "`" + identifier.replace("`", "``") + "`";
    }

    private static String qualified(String schema, String table) {
        return quote(schema) + "." + quote(table);
    }

    private static boolean canConnect(String url) {
        try (Connection ignored = DriverManager.getConnection(url, USER, PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
