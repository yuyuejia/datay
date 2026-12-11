package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DuckDBEngine;
import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import com.data.job.TaskLogger;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIf;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 真实 MySQL → Join → MySQL 验证：Join 组件是否保留源表 {@code VARCHAR(n)} 长度。
 *
 * <p>覆盖三种常见的 selectColumns 写法：</p>
 * <ol>
 *   <li>别名与源字段同名（{@code t.col AS col}）：保留原始长度；</li>
 *   <li>别名与源字段不同名（{@code t.col AS alias}）：按 select 项解析出源字段，保留原始长度；</li>
 *   <li>{@code SELECT *}：按 DuckDB 的列顺序和重名规则（{@code remark_1}）保留各来源长度。</li>
 * </ol>
 *
 * <p>同时覆盖主表和维表存在同名字段但长度不同时，按表限定符取正确长度。</p>
 *
 * <p>默认在本地 MySQL 不可用时跳过。</p>
 */
@EnabledIf("mysqlAvailable")
class JoinMysqlVarcharLengthIntegrationTest {

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/?useSSL=false&allowPublicKeyRetrieval=true"
            + "&rewriteBatchedStatements=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";
    private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final String SCHEMA = "test";

    private static final String MAIN = "jvl_main";
    private static final String DIM = "jvl_dim";
    private static final String OUT_SAME_NAME = "jvl_out_same_name";
    private static final String OUT_ALIASED = "jvl_out_aliased";
    private static final String OUT_STAR = "jvl_out_star";
    private static final String OUT_DUP = "jvl_out_dup";

    private String instanceCode;

    static boolean mysqlAvailable() {
        try (Connection ignored = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        instanceCode = "join-varchar-it-" + System.nanoTime();
        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
             Statement stmt = conn.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + OUT_SAME_NAME);
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + OUT_ALIASED);
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + OUT_STAR);
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + OUT_DUP);
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + MAIN);
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + DIM);

            stmt.execute("CREATE TABLE " + SCHEMA + "." + MAIN + " (" +
                "id INT PRIMARY KEY, " +
                "user_id INT, " +
                "title VARCHAR(37), " +
                "note VARCHAR(200), " +
                "code VARCHAR(8), " +
                "remark VARCHAR(50)" +
                ")");
            stmt.execute("CREATE TABLE " + SCHEMA + "." + DIM + " (" +
                "id INT PRIMARY KEY, " +
                "display_name VARCHAR(123), " +
                "description VARCHAR(500), " +
                "flag VARCHAR(3), " +
                "remark VARCHAR(300)" +
                ")");
        }

        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD)) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO " + SCHEMA + "." + MAIN +
                    " (id, user_id, title, note, code, remark) VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setInt(1, 1);
                ps.setInt(2, 10);
                ps.setString(3, "标题一");
                ps.setString(4, "备注一");
                ps.setString(5, "C001");
                ps.setString(6, "主表备注一");
                ps.addBatch();
                ps.setInt(1, 2);
                ps.setInt(2, 20);
                ps.setString(3, "标题二");
                ps.setString(4, "备注二");
                ps.setString(5, "C002");
                ps.setString(6, "主表备注二");
                ps.addBatch();
                // 第 3 行没有匹配的维表，用于验证 LEFT JOIN 后维度字段为 NULL
                ps.setInt(1, 3);
                ps.setInt(2, 99);
                ps.setString(3, "标题三");
                ps.setString(4, "备注三");
                ps.setString(5, "C003");
                ps.setString(6, "主表备注三");
                ps.addBatch();
                ps.executeBatch();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO " + SCHEMA + "." + DIM +
                    " (id, display_name, description, flag, remark) VALUES (?, ?, ?, ?, ?)")) {
                ps.setInt(1, 10);
                ps.setString(2, "客户甲");
                ps.setString(3, "描述甲");
                ps.setString(4, "A");
                ps.setString(5, "维表备注甲");
                ps.addBatch();
                ps.setInt(1, 20);
                ps.setString(2, "客户乙");
                ps.setString(3, "描述乙");
                ps.setString(4, "B");
                ps.setString(5, "维表备注乙");
                ps.addBatch();
                ps.executeBatch();
            }
            conn.commit();
            conn.setAutoCommit(true);
        }
    }

    @AfterEach
    void tearDown() {
        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
             Statement stmt = conn.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + OUT_SAME_NAME);
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + OUT_ALIASED);
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + OUT_STAR);
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + OUT_DUP);
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + MAIN);
            stmt.execute("DROP TABLE IF EXISTS " + SCHEMA + "." + DIM);
        } catch (Exception ignored) {
            // 清理失败不覆盖测试结果
        }
        if (instanceCode != null) {
            DuckDBEngine.deleteDBFile(instanceCode);
        }
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
    }

    @Test
    @Timeout(180_000)
    void sameNameAliasesPreserveVarcharLengths() throws Exception {
        String selectColumns =
            MAIN + ".id AS id, " +
                MAIN + ".title AS title, " +
                MAIN + ".note AS note, " +
                MAIN + ".code AS code, " +
                DIM + ".display_name AS display_name, " +
                DIM + ".description AS description, " +
                DIM + ".flag AS flag, " +
                // 主表和维表都有 remark，但长度不同；显式限定维表后应取维表的 300，而不是主表的 50
                DIM + ".remark AS remark";

        runJob(OUT_SAME_NAME, selectColumns);

        Map<String, ColumnInfo> columns = targetColumns(OUT_SAME_NAME);
        assertVarchar(columns, "title", 37);
        assertVarchar(columns, "note", 200);
        assertVarchar(columns, "code", 8);
        assertVarchar(columns, "display_name", 123);
        assertVarchar(columns, "description", 500);
        assertVarchar(columns, "flag", 3);
        assertVarchar(columns, "remark", 300);

        assertRowCount(OUT_SAME_NAME, 3);
        assertEquals("标题一", querySingleString(OUT_SAME_NAME, "id", "title", 1));
        assertEquals("客户甲", querySingleString(OUT_SAME_NAME, "id", "display_name", 1));
        assertEquals("维表备注甲", querySingleString(OUT_SAME_NAME, "id", "remark", 1));
        assertEquals(null, querySingleString(OUT_SAME_NAME, "id", "display_name", 3),
            "LEFT JOIN 未匹配行维度字段应为 NULL");
    }

    @Test
    @Timeout(180_000)
    void renamedAliasesPreserveVarcharLengths() throws Exception {
        String selectColumns =
            MAIN + ".id AS order_id, " +
                MAIN + ".title AS headline, " +
                MAIN + ".note AS memo, " +
                MAIN + ".code AS shortcut, " +
                MAIN + ".remark AS main_remark, " +
                DIM + ".display_name AS customer_name, " +
                DIM + ".description AS detail, " +
                DIM + ".flag AS marker, " +
                DIM + ".remark AS dim_remark";

        runJob(OUT_ALIASED, selectColumns);

        Map<String, ColumnInfo> columns = targetColumns(OUT_ALIASED);
        assertVarchar(columns, "headline", 37);
        assertVarchar(columns, "memo", 200);
        assertVarchar(columns, "shortcut", 8);
        assertVarchar(columns, "main_remark", 50);
        assertVarchar(columns, "customer_name", 123);
        assertVarchar(columns, "detail", 500);
        assertVarchar(columns, "marker", 3);
        assertVarchar(columns, "dim_remark", 300);

        assertRowCount(OUT_ALIASED, 3);
        assertEquals("标题一", querySingleString(OUT_ALIASED, "order_id", "headline", 1));
        assertEquals("客户甲", querySingleString(OUT_ALIASED, "order_id", "customer_name", 1));
        assertEquals("维表备注甲", querySingleString(OUT_ALIASED, "order_id", "dim_remark", 1));
        assertEquals(null, querySingleString(OUT_ALIASED, "order_id", "customer_name", 3));
    }

    @Test
    @Timeout(180_000)
    void starSelectPreservesVarcharLengthsAndDuplicateColumns() throws Exception {
        // 不配置 selectColumns，等价于 SELECT *；DuckDB 会把重名字段改名为 remark_1 等
        runJob(OUT_STAR, null);

        Map<String, ColumnInfo> columns = targetColumns(OUT_STAR);
        assertVarchar(columns, "title", 37);
        assertVarchar(columns, "note", 200);
        assertVarchar(columns, "code", 8);
        assertVarchar(columns, "remark", 50);
        assertVarchar(columns, "display_name", 123);
        assertVarchar(columns, "description", 500);
        assertVarchar(columns, "flag", 3);
        assertVarchar(columns, "remark_1", 300);

        assertRowCount(OUT_STAR, 3);
        assertEquals("客户甲", querySingleString(OUT_STAR, "id", "display_name", 1));
        assertEquals(null, querySingleString(OUT_STAR, "id", "display_name", 3));
    }

    @Test
    @Timeout(180_000)
    void duplicateExplicitAliasesAreDeduplicated() throws Exception {
        // 显式写两个同名别名时，DuckDB 会把第二个输出列改名为 remark_1
        String selectColumns =
            MAIN + ".remark AS remark, " +
                DIM + ".remark AS remark, " +
                MAIN + ".title AS title, " +
                DIM + ".description AS description";

        runJob(OUT_DUP, selectColumns);

        Map<String, ColumnInfo> columns = targetColumns(OUT_DUP);
        assertVarchar(columns, "remark", 50);
        assertVarchar(columns, "remark_1", 300);
        assertVarchar(columns, "title", 37);
        assertVarchar(columns, "description", 500);

        assertRowCount(OUT_DUP, 3);
        assertEquals("主表备注一", querySingleStringByKey(OUT_DUP, "title", "标题一", "remark"));
        assertEquals("维表备注甲", querySingleStringByKey(OUT_DUP, "title", "标题一", "remark_1"));
    }

    private void runJob(String targetTable, String selectColumns) throws Exception {
        JSONObject mainInput = unit("main_input", "StreamJdbcInput");
        mainInput.put("sourceId", datasource());
        mainInput.put("schema", SCHEMA);
        mainInput.put("table", MAIN);
        mainInput.put("batchSize", 100);

        JSONObject dimInput = unit("dim_input", "StreamJdbcInput");
        dimInput.put("sourceId", datasource());
        dimInput.put("schema", SCHEMA);
        dimInput.put("table", DIM);
        dimInput.put("batchSize", 100);

        JSONObject join = unit("join", "Join");
        join.put("outputTable", "join_result_" + targetTable);
        join.put("fromTable", MAIN);
        join.put("selectColumns", selectColumns);
        JSONArray joins = new JSONArray();
        JSONObject joinConfig = new JSONObject();
        joinConfig.put("type", "LEFT");
        joinConfig.put("table", DIM);
        joinConfig.put("leftTable", MAIN);
        joinConfig.put("leftField", "user_id");
        joinConfig.put("rightField", "id");
        joins.add(joinConfig);
        join.put("joins", joins);

        JSONObject sink = unit("sink", "StreamJdbcOutput");
        sink.put("sourceId", datasource());
        sink.put("schema", SCHEMA);
        sink.put("table", targetTable);
        sink.put("model", "overwrite");

        JSONArray units = new JSONArray();
        units.add(mainInput);
        units.add(dimInput);
        units.add(join);
        units.add(sink);

        JSONArray connections = new JSONArray();
        connections.add(connection("main_input", "join"));
        connections.add(connection("dim_input", "join"));
        connections.add(connection("join", "sink"));

        JSONObject job = new JSONObject();
        job.put("units", units);
        job.put("connections", connections);
        job.put("version", "1.0.0");

        String jobJson = job.toJSONString();
        TaskInstance taskInstance = new TaskInstance();
        taskInstance.setJobCode("join-varchar-it");
        taskInstance.setInstanceCode(instanceCode);
        taskInstance.setJobContext(jobJson);
        taskInstance.setType("ETL");

        TaskLogger taskLogger = new TaskLogger("join-varchar-it", instanceCode);
        ETLFlowTask flowTask = new ETLFlowTask(taskInstance, taskLogger);
        flowTask.runJob(jobJson);
    }

    private void assertVarchar(Map<String, ColumnInfo> columns, String name, int expectedLength) {
        ColumnInfo info = columns.get(name);
        assertNotNull(info, "目标表缺少字段: " + name + "，实际字段: " + columns.keySet());
        assertEquals("varchar", info.dataType, "字段 " + name + " 类型应为 varchar");
        assertEquals(Long.valueOf(expectedLength), info.maxLength,
            "字段 " + name + " 长度应保留为 " + expectedLength + "，实际: " + info.maxLength);
    }

    private Map<String, ColumnInfo> targetColumns(String table) throws Exception {
        Map<String, ColumnInfo> result = new LinkedHashMap<>();
        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
             PreparedStatement ps = conn.prepareStatement(
                 "SELECT COLUMN_NAME, DATA_TYPE, CHARACTER_MAXIMUM_LENGTH " +
                     "FROM information_schema.columns " +
                     "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION")) {
            ps.setString(1, SCHEMA);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.put(rs.getString(1),
                        new ColumnInfo(rs.getString(2), rs.getObject(3) == null ? null : rs.getLong(3)));
                }
            }
        }
        return result;
    }

    private void assertRowCount(String table, int expected) throws Exception {
        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + SCHEMA + "." + table)) {
            rs.next();
            assertEquals(expected, rs.getInt(1));
        }
    }

    private String querySingleString(String table, String idColumn, String column, int id) throws Exception {
        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
             PreparedStatement ps = conn.prepareStatement(
                 "SELECT " + column + " FROM " + SCHEMA + "." + table + " WHERE " + idColumn + " = ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return rs.getString(1);
            }
        }
    }

    private String querySingleStringByKey(String table, String keyColumn, String keyValue, String column)
        throws Exception {
        try (Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
             PreparedStatement ps = conn.prepareStatement(
                 "SELECT " + column + " FROM " + SCHEMA + "." + table + " WHERE " + keyColumn + " = ?")) {
            ps.setString(1, keyValue);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return rs.getString(1);
            }
        }
    }

    private JSONObject datasource() {
        JSONObject datasource = new JSONObject();
        datasource.put("type", "mysql");
        datasource.put("url", MYSQL_URL);
        datasource.put("driver", MYSQL_DRIVER);
        datasource.put("username", MYSQL_USER);
        datasource.put("password", MYSQL_PASSWORD);
        datasource.put("dbschema", SCHEMA);
        return datasource;
    }

    private JSONObject unit(String id, String name) {
        JSONObject unit = new JSONObject();
        unit.put(".id", id);
        unit.put(".name", name);
        return unit;
    }

    private JSONObject connection(String sourceId, String targetId) {
        JSONObject connection = new JSONObject();
        connection.put("sourceId", sourceId);
        connection.put("targetId", targetId);
        connection.put("sourcePort", 0);
        return connection;
    }

    private static final class ColumnInfo {
        private final String dataType;
        private final Long maxLength;

        private ColumnInfo(String dataType, Long maxLength) {
            this.dataType = dataType;
            this.maxLength = maxLength;
        }
    }
}
