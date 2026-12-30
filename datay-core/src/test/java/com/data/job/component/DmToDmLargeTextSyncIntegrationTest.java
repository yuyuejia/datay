package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 达梦 → 达梦大文本字段同步验证。
 *
 * <p>覆盖 {@code CLOB}、{@code TEXT}、{@code LONGVARCHAR} 三种达梦长文本列，包含
 * NULL、空字符串、中文/多行/引号/制表符/反斜杠及超过 1MB 的超长文本；同时验证自动建表、
 * 分区读取、覆盖写入以及带主键的更新（MERGE INTO）路径。任一达梦环境不可用时自动跳过。</p>
 */
public class DmToDmLargeTextSyncIntegrationTest extends ComponentTestBase {

    private static final String SRC_URL = System.getProperty("dm.src.url", "jdbc:dm://127.0.0.1:5236");
    private static final String TGT_URL = System.getProperty("dm.tgt.url", "jdbc:dm://127.0.0.1:5237");
    private static final String DM_USER = System.getProperty("dm.user", "DATAY");
    private static final String DM_PASSWORD = System.getProperty("dm.password", "Datay123456");
    private static final String DM_SCHEMA = "DATAY";

    @BeforeEach
    void checkEnvironment() {
        assumeTrue(canConnect(datasource(SRC_URL)), "源达梦不可用，跳过: " + SRC_URL);
        assumeTrue(canConnect(datasource(TGT_URL)), "目标达梦不可用，跳过: " + TGT_URL);
    }

    @AfterEach
    void cleanup() {
        dropQuietly(SRC_URL, "DT_DM_BIGTEXT_SRC");
        dropQuietly(TGT_URL, "DT_DM_BIGTEXT_TGT");
        DBUtils.closePool(SRC_URL, DM_USER);
        DBUtils.closePool(TGT_URL, DM_USER);
    }

    @Test
    @Timeout(300000)
    void dmToDmOverwritePreservesLargeText() throws Exception {
        String source = "DT_DM_BIGTEXT_SRC";
        String target = "DT_DM_BIGTEXT_TGT";
        dropQuietly(SRC_URL, source);
        dropQuietly(TGT_URL, target);
        createSourceTable(source);
        Map<Long, LargeTextRow> expected = insertLargeTextRows(source);

        runJob(datasourceConfig(SRC_URL), DM_SCHEMA, source,
            datasourceConfig(TGT_URL), DM_SCHEMA, target, "overwrite", 2, 2);

        verifyTarget(target, expected);
    }

    @Test
    @Timeout(300000)
    void dmToDmUpdateMergePreservesLargeText() throws Exception {
        String source = "DT_DM_BIGTEXT_SRC";
        String target = "DT_DM_BIGTEXT_TGT";
        dropQuietly(SRC_URL, source);
        dropQuietly(TGT_URL, target);
        createSourceTable(source);
        Map<Long, LargeTextRow> expected = insertLargeTextRows(source);

        runJob(datasourceConfig(SRC_URL), DM_SCHEMA, source,
            datasourceConfig(TGT_URL), DM_SCHEMA, target, "overwrite", 2, 2);
        verifyTarget(target, expected);

        // 修改源端全部大文本列（包括超长文本）后以 update(MERGE INTO) 模式重新同步
        String updated = "更新后-" + repeat("中文ABC\n'quoted'\t€", 80_000) + "-END";
        try (Connection conn = DBUtils.getConnection(datasource(SRC_URL));
             PreparedStatement ps = conn.prepareStatement(
                 "UPDATE " + DM_SCHEMA + "." + source
                     + " SET CLOB_COL = ?, TEXT_COL = ?, LONG_COL = ? WHERE ID = ?")) {
            ps.setString(1, updated);
            ps.setString(2, updated);
            ps.setString(3, updated);
            ps.setLong(4, 5L);
            assertEquals(1, ps.executeUpdate());
        }
        LargeTextRow row5 = expected.get(5L);
        row5.clob = updated;
        row5.text = updated;
        row5.longVarchar = updated;

        runJob(datasourceConfig(SRC_URL), DM_SCHEMA, source,
            datasourceConfig(TGT_URL), DM_SCHEMA, target, "update", 1_000_000, 1);
        verifyTarget(target, expected);
    }

    private void createSourceTable(String table) throws SQLException {
        try (Connection conn = DBUtils.getConnection(datasource(SRC_URL));
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE " + DM_SCHEMA + "." + table + " ("
                + "ID BIGINT PRIMARY KEY, "
                + "CLOB_COL CLOB, "
                + "TEXT_COL TEXT, "
                + "LONG_COL LONGVARCHAR, "
                + "NOTE VARCHAR(200))");
        }
    }

    private Map<Long, LargeTextRow> insertLargeTextRows(String table) throws SQLException {
        Map<Long, LargeTextRow> rows = new LinkedHashMap<>();
        rows.put(1L, new LargeTextRow(null, null, null, "all-null"));
        rows.put(2L, new LargeTextRow("", "", "", "empty"));
        rows.put(3L, new LargeTextRow(
            "短文本-中文\n第二行\t'单引号' \"双引号\" \\反斜杠 €",
            "TEXT-短文本-中文\n第二行\t'单引号' \"双引号\" \\反斜杠 €",
            "LONG-短文本-中文\n第二行\t'单引号' \"双引号\" \\反斜杠 €",
            "short"));
        rows.put(4L, new LargeTextRow(
            buildMixedText("CLOB", 200_000),
            buildMixedText("TEXT", 200_000),
            buildMixedText("LONG", 200_000),
            "200k"));
        rows.put(5L, new LargeTextRow(
            buildMixedText("CLOB", 1_000_000),
            buildMixedText("TEXT", 1_000_000),
            buildMixedText("LONG", 1_000_000),
            "1m"));
        rows.put(6L, new LargeTextRow(
            repeat("边", 32_767),
            repeat("界", 32_768),
            repeat("A", 32_769),
            "boundary"));

        try (Connection conn = DBUtils.getConnection(datasource(SRC_URL));
             PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO " + DM_SCHEMA + "." + table
                     + " (ID, CLOB_COL, TEXT_COL, LONG_COL, NOTE) VALUES (?,?,?,?,?)")) {
            for (Map.Entry<Long, LargeTextRow> entry : rows.entrySet()) {
                LargeTextRow row = entry.getValue();
                ps.setLong(1, entry.getKey());
                ps.setString(2, row.clob);
                ps.setString(3, row.text);
                ps.setString(4, row.longVarchar);
                ps.setString(5, row.note);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        return rows;
    }

    private void verifyTarget(String table, Map<Long, LargeTextRow> expected) throws SQLException {
        assertTargetLargeTextColumnTypes(table);
        Map<Long, LargeTextRow> sourceRows = readRows(SRC_URL, "DT_DM_BIGTEXT_SRC");
        Map<Long, LargeTextRow> targetRows = readRows(TGT_URL, table);
        assertEquals(sourceRows.size(), targetRows.size(), "目标表行数与源表不一致: " + table);
        assertEquals(expected.keySet(), targetRows.keySet(), "目标表主键集合不一致");

        for (Map.Entry<Long, LargeTextRow> entry : expected.entrySet()) {
            Long id = entry.getKey();
            LargeTextRow exp = entry.getValue();
            LargeTextRow src = sourceRows.get(id);
            LargeTextRow tgt = targetRows.get(id);
            assertNotNull(src, "源表缺少行 " + id);
            assertNotNull(tgt, "目标表缺少行 " + id);
            assertTextEquals("ID=" + id + " NOTE", exp.note, tgt.note);
            assertTextEquals("ID=" + id + " CLOB_COL", src.clob, tgt.clob);
            assertTextEquals("ID=" + id + " TEXT_COL", src.text, tgt.text);
            assertTextEquals("ID=" + id + " LONG_COL", src.longVarchar, tgt.longVarchar);
            if (exp.clob != null && !exp.clob.isEmpty()) {
                assertTextEquals("ID=" + id + " CLOB_COL 期望值", exp.clob, tgt.clob);
                assertTextEquals("ID=" + id + " TEXT_COL 期望值", exp.text, tgt.text);
                assertTextEquals("ID=" + id + " LONG_COL 期望值", exp.longVarchar, tgt.longVarchar);
            }
        }
    }

    private void assertTargetLargeTextColumnTypes(String table) throws SQLException {
        try (Connection conn = DBUtils.getConnection(datasource(TGT_URL));
             ResultSet rs = conn.getMetaData().getColumns(null, DM_SCHEMA, table, null)) {
            Map<String, String> types = new LinkedHashMap<>();
            while (rs.next()) {
                types.put(rs.getString("COLUMN_NAME").toUpperCase(Locale.ROOT), rs.getString("TYPE_NAME"));
            }
            assertLargeTextType("CLOB_COL", types.get("CLOB_COL"));
            assertLargeTextType("TEXT_COL", types.get("TEXT_COL"));
            assertLargeTextType("LONG_COL", types.get("LONG_COL"));
        }
    }

    private static void assertLargeTextType(String column, String actualType) {
        String type = actualType == null ? "" : actualType.toUpperCase(Locale.ROOT);
        assertTrue(
            type.equals("CLOB") || type.equals("TEXT") || type.equals("LONGVARCHAR"),
            "自动建表 " + column + " 目标类型应为大文本类型，实际为: " + actualType
        );
    }

    private Map<Long, LargeTextRow> readRows(String url, String table) throws SQLException {
        Map<Long, LargeTextRow> rows = new LinkedHashMap<>();
        try (Connection conn = DBUtils.getConnection(datasource(url));
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT ID, CLOB_COL, TEXT_COL, LONG_COL, NOTE FROM "
                 + DM_SCHEMA + "." + table + " ORDER BY ID")) {
            while (rs.next()) {
                rows.put(rs.getLong(1), new LargeTextRow(
                    readText(rs, 2), readText(rs, 3), readText(rs, 4), readText(rs, 5)));
            }
        }
        return rows;
    }

    private static String readText(ResultSet rs, int index) throws SQLException {
        Object value = rs.getObject(index);
        if (value == null) {
            return null;
        }
        if (value instanceof Clob) {
            Clob clob = (Clob) value;
            return clob.getSubString(1, (int) clob.length());
        }
        return value.toString();
    }

    private void runJob(String sourceConfig, String sourceSchema, String sourceTable,
                        String targetConfig, String targetSchema, String targetTable,
                        String model, int splitSize, int parallelism) throws Exception {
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
                  "model": "%s"
                }
              ],
              "connections": [
                { "sourceId": "source", "targetId": "sink", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            sourceConfig, sourceSchema, sourceTable, parallelism, splitSize,
            targetConfig, targetSchema, targetTable, model
        );
        new ETLFlowTask().runJob(job);
    }

    private String datasourceConfig(String url) {
        return "\"type\":\"dm\","
            + "\"url\":\"" + url + "\","
            + "\"username\":\"" + DM_USER + "\","
            + "\"password\":\"" + DM_PASSWORD + "\","
            + "\"dbschema\":\"" + DM_SCHEMA + "\"";
    }

    private DatasourceInfo datasource(String url) {
        DatasourceInfo ds = new DatasourceInfo();
        ds.setType("dm");
        ds.setUrl(url);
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

    private void dropQuietly(String url, String table) {
        try (Connection conn = DBUtils.getConnection(datasource(url));
             Statement st = conn.createStatement()) {
            st.execute("DROP TABLE " + DM_SCHEMA + "." + table);
        } catch (Exception ignored) {
        }
    }

    private static String buildMixedText(String prefix, int length) {
        StringBuilder sb = new StringBuilder(length + 64);
        sb.append(prefix).append("-头-\n");
        String unit = "中文abc123-'\"\\\t€\n";
        while (sb.length() + unit.length() < length) {
            sb.append(unit);
        }
        while (sb.length() < length) {
            sb.append('x');
        }
        return sb.toString();
    }

    private static String repeat(String unit, int count) {
        StringBuilder sb = new StringBuilder(unit.length() * count);
        for (int i = 0; i < count; i++) {
            sb.append(unit);
        }
        return sb.toString();
    }

    private static void assertTextEquals(String label, String expected, String actual) {
        if (expected == null || actual == null) {
            assertEquals(expected, actual, label + " 为 NULL 状态不一致");
            return;
        }
        if (expected.length() != actual.length()) {
            assertEquals(expected.length(), actual.length(), label + " 长度不一致");
        }
        if (!expected.equals(actual)) {
            int index = 0;
            int max = Math.min(expected.length(), actual.length());
            while (index < max && expected.charAt(index) == actual.charAt(index)) {
                index++;
            }
            int start = Math.max(0, index - 20);
            assertEquals(
                expected.substring(start, Math.min(expected.length(), index + 20)),
                actual.substring(start, Math.min(actual.length(), index + 20)),
                label + " 在第 " + index + " 个字符处内容不一致"
            );
        }
    }

    private static final class LargeTextRow {
        String clob;
        String text;
        String longVarchar;
        String note;

        LargeTextRow(String clob, String text, String longVarchar, String note) {
            this.clob = clob;
            this.text = text;
            this.longVarchar = longVarchar;
            this.note = note;
        }
    }
}
