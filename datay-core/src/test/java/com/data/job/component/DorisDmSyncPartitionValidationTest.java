package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Doris / 达梦（DM）分区全量同步验证。
 *
 * <p>覆盖：</p>
 * <ul>
 *   <li>DM → Doris：分区（splitSize=50、parallelism=4）与整表；</li>
 *   <li>Doris → DM：分区与整表；</li>
 *   <li>DM → DM、Doris → Doris：分区自同步。</li>
 * </ul>
 *
 * <p>Doris 使用 MySQL 协议，目标端由 {@code DorisDataSourceProvider} 自动走 Stream Load；
 * 源端通过数据源类型识别 Doris Provider，从 {@code SHOW CREATE TABLE} 的 UNIQUE KEY 解析主键，
 * 因此可以按单列主键分区。任一环境不可用时测试自动跳过。</p>
 */
public class DorisDmSyncPartitionValidationTest extends ComponentTestBase {

    private static final String DORIS_HOST = "127.0.0.1";
    private static final String DORIS_PORT = "9030";
    private static final String DORIS_USER = "root";
    private static final String DORIS_PASSWORD = "";
    private static final String DORIS_DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final String DORIS_DB = "datay_dm_verify";
    private static final String DORIS_FE_ENDPOINT = "http://127.0.0.1:8030";
    private static final String DORIS_QUERY =
        "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8"
            + "&connectTimeout=5000&socketTimeout=60000";
    private static final String DORIS_ADMIN_URL =
        "jdbc:mysql://" + DORIS_HOST + ":" + DORIS_PORT + "/" + DORIS_QUERY;
    private static final String DORIS_URL =
        "jdbc:mysql://" + DORIS_HOST + ":" + DORIS_PORT + "/" + DORIS_DB + DORIS_QUERY;

    private static final String DM_URL = "jdbc:dm://127.0.0.1:5236";
    private static final String DM_USER = "DATAY";
    private static final String DM_PASSWORD = "Datay123456";
    private static final String DM_SCHEMA = "DATAY";

    private static final int ROW_COUNT = 203;

    private final List<String> dorisTables = new ArrayList<>();
    private final List<String> dmTables = new ArrayList<>();

    @BeforeEach
    void checkEnvironment() throws Exception {
        assumeTrue(canConnect(dorisAdminDatasource()), "Doris 不可用，跳过");
        assumeTrue(canConnect(dmDatasource()), "达梦不可用，跳过");
        try (Connection conn = DBUtils.getConnection(dorisAdminDatasource());
             Statement st = conn.createStatement()) {
            st.execute("CREATE DATABASE IF NOT EXISTS " + DORIS_DB);
        }
    }

    @AfterEach
    void cleanup() {
        for (String table : dorisTables) {
            try (Connection conn = DBUtils.getConnection(dorisAdminDatasource());
                 Statement st = conn.createStatement()) {
                st.execute("DROP TABLE IF EXISTS " + DORIS_DB + "." + table);
            } catch (Exception ignored) {
            }
        }
        for (String table : dmTables) {
            try (Connection conn = DBUtils.getConnection(dmDatasource());
                 Statement st = conn.createStatement()) {
                st.execute("DROP TABLE " + DM_SCHEMA + "." + table);
            } catch (Exception ignored) {
            }
        }
        DBUtils.closePool(DORIS_ADMIN_URL, DORIS_USER);
        DBUtils.closePool(DORIS_URL, DORIS_USER);
        DBUtils.closePool(DM_URL, DM_USER);
    }

    @Test
    @Timeout(300000)
    void dmToDorisPartitioned() throws Exception {
        String source = dmTable("PD_DM_D2D_SRC_P");
        String target = dorisTable("pd_dm_d2d_tgt_p");
        createDmSource(source);
        createDorisTarget(target);
        runJob(dmConfig(), DM_SCHEMA, source,
            dorisConfig(), DORIS_DB, target, 50, 4);
        verifyDoris(target);
    }

    @Test
    @Timeout(300000)
    void dmToDorisWholeTable() throws Exception {
        String source = dmTable("PD_DM_D2D_SRC_W");
        String target = dorisTable("pd_dm_d2d_tgt_w");
        createDmSource(source);
        createDorisTarget(target);
        runJob(dmConfig(), DM_SCHEMA, source,
            dorisConfig(), DORIS_DB, target, 1_000_000, 1);
        verifyDoris(target);
    }

    @Test
    @Timeout(300000)
    void dorisToDmPartitioned() throws Exception {
        String source = dorisTable("pd_doris_d2d_src_p");
        String target = dmTable("PD_DORIS_D2D_TGT_P");
        createDorisSource(source);
        createDmTarget(target);
        runJob(dorisConfig(), DORIS_DB, source,
            dmConfig(), DM_SCHEMA, target, 50, 4);
        verifyDm(target);
    }

    @Test
    @Timeout(300000)
    void dorisToDmWholeTable() throws Exception {
        String source = dorisTable("pd_doris_d2d_src_w");
        String target = dmTable("PD_DORIS_D2D_TGT_W");
        createDorisSource(source);
        createDmTarget(target);
        runJob(dorisConfig(), DORIS_DB, source,
            dmConfig(), DM_SCHEMA, target, 1_000_000, 1);
        verifyDm(target);
    }

    @Test
    @Timeout(300000)
    void dmToDmPartitioned() throws Exception {
        String source = dmTable("PD_DM_SELF_SRC");
        String target = dmTable("PD_DM_SELF_TGT");
        createDmSource(source);
        createDmTarget(target);
        runJob(dmConfig(), DM_SCHEMA, source,
            dmConfig(), DM_SCHEMA, target, 50, 4);
        verifyDm(target);
    }

    @Test
    @Timeout(300000)
    void dorisToDorisPartitioned() throws Exception {
        String source = dorisTable("pd_doris_self_src");
        String target = dorisTable("pd_doris_self_tgt");
        createDorisSource(source);
        createDorisTarget(target);
        runJob(dorisConfig(), DORIS_DB, source,
            dorisConfig(), DORIS_DB, target, 50, 4);
        verifyDoris(target);
    }

    private void runJob(String sourceConfig, String sourceSchema, String sourceTable,
                        String targetConfig, String targetSchema, String targetTable,
                        int splitSize, int parallelism) throws Exception {
        String job = """
            {
              "units": [
                {
                  ".id": "source",
                  ".name": "StreamJdbcInput",
                  "sourceId": {%s},
                  "schema": "%s",
                  "table": "%s",
                  "parallelism": "%d",
                  "splitSize": %d
                },
                {
                  ".id": "sink",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {%s},
                  "schema": "%s",
                  "table": "%s",
                  "model": "overwrite"
                }
              ],
              "connections": [
                { "sourceId": "source", "targetId": "sink", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            sourceConfig, sourceSchema, sourceTable, parallelism, splitSize,
            targetConfig, targetSchema, targetTable
        );
        new ETLFlowTask().runJob(job);
    }

    private String dorisConfig() {
        return "\"type\":\"doris\","
            + "\"url\":\"" + DORIS_URL + "\","
            + "\"driver\":\"" + DORIS_DRIVER + "\","
            + "\"username\":\"" + DORIS_USER + "\","
            + "\"password\":\"" + DORIS_PASSWORD + "\","
            + "\"dbschema\":\"" + DORIS_DB + "\","
            + "\"extraParams\":{\"fe_endpoint\":\"" + DORIS_FE_ENDPOINT + "\"}";
    }

    private String dmConfig() {
        return "\"type\":\"dm\","
            + "\"url\":\"" + DM_URL + "\","
            + "\"username\":\"" + DM_USER + "\","
            + "\"password\":\"" + DM_PASSWORD + "\","
            + "\"dbschema\":\"" + DM_SCHEMA + "\"";
    }

    private void createDorisSource(String table) throws SQLException {
        createDorisTarget(table);
        insertIntoDoris(table);
    }

    private void createDorisTarget(String table) throws SQLException {
        dorisTables.add(table);
        try (Connection conn = DBUtils.getConnection(dorisAdminDatasource());
             Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + DORIS_DB + "." + table);
            st.execute("CREATE TABLE " + DORIS_DB + "." + table + " ("
                + "id BIGINT, user_name VARCHAR(100), amount_col DECIMAL(18,4), remark VARCHAR(100)"
                + ") UNIQUE KEY(id) DISTRIBUTED BY HASH(id) BUCKETS 1 "
                + "PROPERTIES('replication_num'='1')");
        }
    }

    private void insertIntoDoris(String table) throws SQLException {
        try (Connection conn = DBUtils.getConnection(dorisAdminDatasource());
             Statement st = conn.createStatement()) {
            for (int start = 1; start <= ROW_COUNT; start += 50) {
                int end = Math.min(ROW_COUNT, start + 49);
                StringBuilder sql = new StringBuilder("INSERT INTO " + DORIS_DB + "." + table
                    + " (id, user_name, amount_col, remark) VALUES ");
                for (int i = start; i <= end; i++) {
                    if (i > start) {
                        sql.append(',');
                    }
                    sql.append('(').append(i).append(',')
                        .append(literal(nameFor(i))).append(',')
                        .append(amountFor(i)).append(',')
                        .append(remarkFor(i) == null ? "NULL" : literal(remarkFor(i)))
                        .append(')');
                }
                st.execute(sql.toString());
            }
        }
    }

    private void createDmSource(String table) throws SQLException {
        createDmTarget(table);
        insertIntoDm(table);
    }

    private void createDmTarget(String table) throws SQLException {
        dmTables.add(table);
        try (Connection conn = DBUtils.getConnection(dmDatasource());
             Statement st = conn.createStatement()) {
            try {
                st.execute("DROP TABLE " + DM_SCHEMA + "." + table);
            } catch (SQLException ignored) {
            }
            st.execute("CREATE TABLE " + DM_SCHEMA + "." + table + " ("
                + "ID BIGINT PRIMARY KEY, USER_NAME VARCHAR(100), "
                + "AMOUNT_COL DECIMAL(18,4), REMARK VARCHAR(100))");
        }
    }

    private void insertIntoDm(String table) throws SQLException {
        try (Connection conn = DBUtils.getConnection(dmDatasource());
             PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO " + DM_SCHEMA + "." + table
                     + " (ID, USER_NAME, AMOUNT_COL, REMARK) VALUES (?,?,?,?)")) {
            for (int i = 1; i <= ROW_COUNT; i++) {
                ps.setLong(1, i);
                ps.setString(2, nameFor(i));
                ps.setBigDecimal(3, amountFor(i));
                ps.setString(4, remarkFor(i));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void verifyDoris(String table) throws SQLException {
        try (Connection conn = DBUtils.getConnection(dorisAdminDatasource());
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, user_name, amount_col, remark FROM "
                 + DORIS_DB + "." + table + " ORDER BY id")) {
            verifyRows(rs, "Doris");
        }
    }

    private void verifyDm(String table) throws SQLException {
        try (Connection conn = DBUtils.getConnection(dmDatasource());
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT ID, USER_NAME, AMOUNT_COL, REMARK FROM "
                 + DM_SCHEMA + "." + table + " ORDER BY ID")) {
            verifyRows(rs, "达梦");
        }
    }

    private void verifyRows(ResultSet rs, String label) throws SQLException {
        int expectedId = 1;
        while (rs.next()) {
            assertEquals(expectedId, rs.getLong(1), label + " 主键不连续，期望 " + expectedId);
            assertEquals(nameFor(expectedId), rs.getString(2), label + " 主键 " + expectedId + " 的 USER_NAME 不一致");
            assertEquals(0, amountFor(expectedId).compareTo(rs.getBigDecimal(3)),
                label + " 主键 " + expectedId + " 的 AMOUNT_COL 不一致");
            assertEquals(remarkFor(expectedId), rs.getString(4),
                label + " 主键 " + expectedId + " 的 REMARK 不一致");
            expectedId++;
        }
        assertEquals(ROW_COUNT + 1, expectedId, label + " 目标表应完整写入 " + ROW_COUNT + " 行且不重复");
    }

    private static String nameFor(int id) {
        return "用户-" + id + "-中文";
    }

    private static BigDecimal amountFor(int id) {
        long cents = (id % 2 == 0 ? 1 : -1) * (id * 137L + 7);
        return BigDecimal.valueOf(cents, 2);
    }

    private static String remarkFor(int id) {
        if (id % 7 == 0) {
            return null;
        }
        if (id % 11 == 0) {
            return "Quote-'\"-备注-" + id;
        }
        return "备注-" + id + "-中文";
    }

    private static String literal(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private DatasourceInfo dorisAdminDatasource() {
        DatasourceInfo ds = new DatasourceInfo();
        ds.setType("doris");
        ds.setUrl(DORIS_ADMIN_URL);
        ds.setDriver(DORIS_DRIVER);
        ds.setUsername(DORIS_USER);
        ds.setPassword(DORIS_PASSWORD);
        return ds;
    }

    private DatasourceInfo dmDatasource() {
        DatasourceInfo ds = new DatasourceInfo();
        ds.setType("dm");
        ds.setUrl(DM_URL);
        ds.setUsername(DM_USER);
        ds.setPassword(DM_PASSWORD);
        ds.setDbschema(DM_SCHEMA);
        return ds;
    }

    private boolean canConnect(DatasourceInfo ds) {
        try (Connection ignored = DBUtils.getConnection(ds)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String dorisTable(String name) {
        return name.toLowerCase(java.util.Locale.ROOT);
    }

    private String dmTable(String name) {
        return name.toUpperCase(java.util.Locale.ROOT);
    }
}
