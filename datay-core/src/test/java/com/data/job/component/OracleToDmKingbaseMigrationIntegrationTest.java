package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import com.data.status.LocalFileStatusStorageStrategy;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Oracle → 达梦 / 人大金仓 KingbaseES 迁移端到端验证。
 *
 * <p>覆盖三类核心迁移能力：</p>
 * <ul>
 *   <li><b>自动建表</b>：目标表不存在时，由 {@code StreamJdbcOutput} 按源表元数据生成目标方言 DDL；</li>
 *   <li><b>类型转换</b>：NUMBER / VARCHAR2 / CHAR / CLOB / BLOB / DATE / TIMESTAMP 的真实落库类型与数据回读；</li>
 *   <li><b>增量追平</b>：基于 {@code incrColumn} 水位，首次全量后停机期间新增数据，
 *       再次运行只补新增行并追平。</li>
 * </ul>
 *
 * <p>依赖本地真实数据库，默认在无实例时自动跳过；联调时单独执行：</p>
 * <pre>
 * JAVA_HOME="$(/usr/libexec/java_home -v 17)" \
 *   mvn -pl datay-core test -Dtest=OracleToDmKingbaseMigrationIntegrationTest
 * </pre>
 */
public class OracleToDmKingbaseMigrationIntegrationTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String ORACLE_DRIVER = "oracle.jdbc.OracleDriver";
    private static final String ORACLE_SCHEMA = "DATAY";

    private static final String DM_URL = System.getProperty("dm.url", "jdbc:dm://127.0.0.1:5236");
    private static final String DM_USER = System.getProperty("dm.user", "DATAY");
    private static final String DM_PASSWORD = System.getProperty("dm.password", "Datay123456");
    private static final String DM_DRIVER = "dm.jdbc.driver.DmDriver";
    private static final String DM_SCHEMA = "DATAY";

    private static final String KINGBASE_URL = System.getProperty(
        "kingbase.url",
        "jdbc:kingbase8://127.0.0.1:54321/test"
    );
    private static final String KINGBASE_USER = System.getProperty("kingbase.user", "system");
    private static final String KINGBASE_PASSWORD = System.getProperty("kingbase.password", "Kingbase123");
    private static final String KINGBASE_DRIVER = "com.kingbase8.Driver";
    private static final String KINGBASE_SCHEMA = "public";

    private static final String SOURCE_TABLE = "ORA2X_MIG_SRC";
    private static final String INCREMENT_TABLE = "ORA2X_INCR_SRC";
    private static final String DM_TARGET_TABLE = "ORA2DM_MIG_TGT";
    private static final String KINGBASE_TARGET_TABLE = "ora2kb_mig_tgt";

    private static final String CONTENT = "Oracle 迁移验证\n第二行中文";
    private static final String LONG_CONTENT = "中文内容".repeat(1500);
    private static final byte[] PAYLOAD = new byte[] { 0, 1, 2, 3, 127, -1, -128 };
    private static final byte[] LARGE_PAYLOAD = largePayload(5000);
    private static final LocalDate CREATED_DATE = LocalDate.of(2026, 12, 15);
    private static final LocalDateTime UPDATED_AT = LocalDateTime.of(2026, 12, 15, 10, 30, 45, 123_000);

    @TempDir
    Path statusDir;

    @BeforeEach
    void checkOracle() {
        assumeTrue(canConnect(oracleInfo()), "本地 Oracle 不可用，跳过 Oracle 迁移验证");
    }

    @AfterEach
    void tearDown() {
        dropOracleTable(SOURCE_TABLE);
        dropOracleTable(INCREMENT_TABLE);
        dropTargetTable(dmInfo(), DM_TARGET_TABLE);
        dropTargetTable(kingbaseInfo(), KINGBASE_TARGET_TABLE);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
        DBUtils.closePool(DM_URL, DM_USER);
        DBUtils.closePool(KINGBASE_URL, KINGBASE_USER);
    }

    @Test
    @Timeout(240000)
    void autoCreatesDmTableWithConvertedTypesAndFullData() throws Exception {
        assumeTrue(canConnect(dmInfo()), "本地达梦不可用，跳过 Oracle→达梦 验证");
        prepareSourceTable();

        dropTargetTable(dmInfo(), DM_TARGET_TABLE);
        assertFalse(tableExists(dmInfo(), DM_SCHEMA, DM_TARGET_TABLE), "迁移前达梦目标表不应存在");
        runJob(fullJob(dmInfo(), DM_SCHEMA, DM_TARGET_TABLE), "verify-ora2dm-full");
        assertTrue(tableExists(dmInfo(), DM_SCHEMA, DM_TARGET_TABLE), "全量迁移后应自动建表达梦目标表");

        verifyDmColumnTypes();
        verifyDmData();
    }

    @Test
    @Timeout(240000)
    void autoCreatesKingbaseTableWithConvertedTypesAndFullData() throws Exception {
        assumeTrue(canConnect(kingbaseInfo()), "本地 Kingbase 不可用，跳过 Oracle→Kingbase 验证");
        prepareSourceTable();

        dropTargetTable(kingbaseInfo(), KINGBASE_TARGET_TABLE);
        assertFalse(
            tableExists(kingbaseInfo(), KINGBASE_SCHEMA, KINGBASE_TARGET_TABLE),
            "迁移前 Kingbase 目标表不应存在"
        );
        runJob(
            fullJob(kingbaseInfo(), KINGBASE_SCHEMA, KINGBASE_TARGET_TABLE),
            "verify-ora2kingbase-full"
        );
        assertTrue(
            tableExists(kingbaseInfo(), KINGBASE_SCHEMA, KINGBASE_TARGET_TABLE),
            "全量迁移后应自动建表 Kingbase 目标表"
        );

        verifyKingbaseColumnTypes();
        verifyKingbaseData();
    }

    @Test
    @Timeout(240000)
    void incrementalSyncCatchesUpNewRowsToDm() throws Exception {
        assumeTrue(canConnect(dmInfo()), "本地达梦不可用，跳过 Oracle→达梦 增量验证");
        verifyIncrementalCatchUp(dmInfo(), DM_SCHEMA, DM_TARGET_TABLE, "verify-ora2dm-incr");
    }

    @Test
    @Timeout(240000)
    void incrementalSyncCatchesUpNewRowsToKingbase() throws Exception {
        assumeTrue(canConnect(kingbaseInfo()), "本地 Kingbase 不可用，跳过 Oracle→Kingbase 增量验证");
        verifyIncrementalCatchUp(
            kingbaseInfo(),
            KINGBASE_SCHEMA,
            KINGBASE_TARGET_TABLE,
            "verify-ora2kingbase-incr"
        );
    }

    // ------------------------------------------------------------------ 增量追平

    private void verifyIncrementalCatchUp(
        DatasourceInfo target,
        String targetSchema,
        String targetTable,
        String jobCode
    ) throws Exception {
        prepareIncrementTable();
        dropTargetTable(target, targetTable);

        // 首次运行：没有历史水位，读取现有 3 行并建表
        runJob(incrementJob(target, targetSchema, targetTable), jobCode);
        assertEquals(3, countRows(target, targetSchema, targetTable), "首次增量运行应同步现有 3 行");

        // 模拟停机期间源端新增数据，水位不会自动推进
        insertIncrementRows(4, 5);

        // 再次运行：只读取 id > 3 的增量数据，追加到目标表
        runJob(incrementJob(target, targetSchema, targetTable), jobCode);
        assertEquals(5, countRows(target, targetSchema, targetTable), "增量运行后应追平到 5 行，不能重复读取旧数据");

        try (
            Connection conn = DBUtils.getConnection(target);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT id, name, amount FROM " + qualified(target, targetSchema, targetTable) + " ORDER BY id"
            )
        ) {
            for (long expectedId = 1; expectedId <= 5; expectedId++) {
                assertTrue(rs.next(), "目标表应包含 id=" + expectedId);
                assertEquals(expectedId, rs.getLong("id"));
                assertEquals("row-" + expectedId, rs.getString("name"));
                assertEquals(
                    0,
                    new BigDecimal(expectedId + ".2500").compareTo(rs.getBigDecimal("amount")),
                    "id=" + expectedId + " 金额不一致"
                );
            }
            assertFalse(rs.next(), "目标表不应有重复行");
        }

        // 无新增时再次运行，水位不应回退，也不应产生重复数据
        runJob(incrementJob(target, targetSchema, targetTable), jobCode);
        assertEquals(5, countRows(target, targetSchema, targetTable), "无新增时增量运行后行数应保持不变");
    }

    // ------------------------------------------------------------------ 源数据准备

    private void prepareSourceTable() throws SQLException {
        dropOracleTable(SOURCE_TABLE);
        executeOracle(
            "CREATE TABLE " +
            ORACLE_SCHEMA +
            "." +
            SOURCE_TABLE +
            " (" +
            "ID NUMBER(10) PRIMARY KEY, " +
            "NAME VARCHAR2(100), " +
            "AMOUNT NUMBER(18,4), " +
            "QTY NUMBER(5), " +
            "CODE CHAR(10), " +
            "CONTENT CLOB, " +
            "PAYLOAD BLOB, " +
            "CREATED_DATE DATE, " +
            "UPDATED_AT TIMESTAMP(6)" +
            ")"
        );
        executeOracle(
            "COMMENT ON TABLE " + ORACLE_SCHEMA + "." + SOURCE_TABLE + " IS 'Oracle 迁移类型验证表'"
        );
        executeOracle(
            "COMMENT ON COLUMN " + ORACLE_SCHEMA + "." + SOURCE_TABLE + ".NAME IS '名称'"
        );

        String insert =
            "INSERT INTO " +
            ORACLE_SCHEMA +
            "." +
            SOURCE_TABLE +
            " (ID, NAME, AMOUNT, QTY, CODE, CONTENT, PAYLOAD, CREATED_DATE, UPDATED_AT)" +
            " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (
            Connection conn = DBUtils.getConnection(oracleInfo());
            PreparedStatement ps = conn.prepareStatement(insert)
        ) {
            ps.setLong(1, 1L);
            ps.setString(2, "张三-Oracle");
            ps.setBigDecimal(3, new BigDecimal("1234.5678"));
            ps.setInt(4, 12);
            ps.setString(5, "ABC");
            ps.setString(6, CONTENT);
            ps.setBytes(7, PAYLOAD);
            ps.setDate(8, java.sql.Date.valueOf(CREATED_DATE));
            ps.setTimestamp(9, Timestamp.valueOf(UPDATED_AT));
            ps.executeUpdate();

            ps.setLong(1, 2L);
            ps.setString(2, "null-row");
            ps.setNull(3, java.sql.Types.DECIMAL);
            ps.setNull(4, java.sql.Types.INTEGER);
            ps.setNull(5, java.sql.Types.CHAR);
            ps.setNull(6, java.sql.Types.CLOB);
            ps.setNull(7, java.sql.Types.BLOB);
            ps.setNull(8, java.sql.Types.DATE);
            ps.setNull(9, java.sql.Types.TIMESTAMP);
            ps.executeUpdate();

            ps.setLong(1, 3L);
            ps.setString(2, "long-row");
            ps.setBigDecimal(3, new BigDecimal("9.9900"));
            ps.setInt(4, 1);
            ps.setString(5, "LONG");
            ps.setString(6, LONG_CONTENT);
            ps.setBytes(7, LARGE_PAYLOAD);
            ps.setDate(8, java.sql.Date.valueOf(CREATED_DATE));
            ps.setTimestamp(9, Timestamp.valueOf(UPDATED_AT));
            ps.executeUpdate();
        }
    }

    private void prepareIncrementTable() throws SQLException {
        dropOracleTable(INCREMENT_TABLE);
        executeOracle(
            "CREATE TABLE " +
            ORACLE_SCHEMA +
            "." +
            INCREMENT_TABLE +
            " (ID NUMBER(10) PRIMARY KEY, NAME VARCHAR2(100), AMOUNT NUMBER(18,4))"
        );
        insertIncrementRows(1, 2, 3);
    }

    private void insertIncrementRows(int... ids) throws SQLException {
        String insert =
            "INSERT INTO " + ORACLE_SCHEMA + "." + INCREMENT_TABLE + " (ID, NAME, AMOUNT) VALUES (?, ?, ?)";
        try (
            Connection conn = DBUtils.getConnection(oracleInfo());
            PreparedStatement ps = conn.prepareStatement(insert)
        ) {
            for (int id : ids) {
                ps.setLong(1, id);
                ps.setString(2, "row-" + id);
                ps.setBigDecimal(3, new BigDecimal(id + ".2500"));
                ps.executeUpdate();
            }
        }
    }

    // ------------------------------------------------------------------ 类型与数据校验

    private void verifyDmColumnTypes() throws SQLException {
        Map<String, ColumnType> types = columnTypes(
            dmInfo(),
            "SELECT COLUMN_NAME, DATA_TYPE, DATA_LENGTH, DATA_PRECISION, DATA_SCALE FROM ALL_TAB_COLUMNS "
                + "WHERE OWNER = ? AND TABLE_NAME = ? ORDER BY COLUMN_ID",
            DM_SCHEMA,
            DM_TARGET_TABLE,
            true
        );
        assertFalse(types.isEmpty(), "达梦目标表应已创建并返回列元数据");

        assertNumeric(types, "ID");
        assertCharacter(types, "NAME", "VARCHAR", "VARCHAR2");
        assertNumeric(types, "AMOUNT");
        assertEquals(18, types.get("AMOUNT").precision, "AMOUNT 精度应保留");
        assertEquals(4, types.get("AMOUNT").scale, "AMOUNT 小数位应保留");
        assertNumeric(types, "QTY");
        assertEquals("CHAR", types.get("CODE").dataType, "CHAR 应映射为达梦 CHAR");
        assertEquals("CLOB", types.get("CONTENT").dataType, "CLOB 应保留为达梦 CLOB");
        assertEquals("BLOB", types.get("PAYLOAD").dataType, "BLOB 应保留为达梦 BLOB");
        assertEquals("DATE", types.get("CREATED_DATE").dataType, "DATE 应映射为达梦 DATE");
        assertTrue(
            types.get("UPDATED_AT").dataType.startsWith("TIMESTAMP"),
            "TIMESTAMP 应映射为达梦 TIMESTAMP，实际：" + types.get("UPDATED_AT")
        );
    }

    private void verifyKingbaseColumnTypes() throws SQLException {
        Map<String, ColumnType> types = columnTypes(
            kingbaseInfo(),
            "SELECT column_name, data_type, character_maximum_length, numeric_precision, numeric_scale "
                + "FROM information_schema.columns WHERE table_schema = ? AND table_name = ? ORDER BY ordinal_position",
            KINGBASE_SCHEMA,
            KINGBASE_TARGET_TABLE,
            false
        );
        assertFalse(types.isEmpty(), "Kingbase 目标表应已创建并返回列元数据");

        assertNumeric(types, "id");
        assertCharacter(types, "name", "character varying", "varchar");
        assertNumeric(types, "amount");
        assertEquals(18, types.get("amount").precision, "amount 精度应保留");
        assertEquals(4, types.get("amount").scale, "amount 小数位应保留");
        assertNumeric(types, "qty");
        assertEquals("CHARACTER", types.get("code").dataType.toUpperCase(Locale.ROOT), "CHAR 应映射为 Kingbase character");
        assertEquals("TEXT", types.get("content").dataType.toUpperCase(Locale.ROOT), "CLOB 应映射为 Kingbase text");
        assertEquals("BYTEA", types.get("payload").dataType.toUpperCase(Locale.ROOT), "BLOB 应映射为 Kingbase bytea");
        assertEquals("DATE", types.get("created_date").dataType.toUpperCase(Locale.ROOT), "DATE 应映射为 Kingbase date");
        assertTrue(
            types.get("updated_at").dataType.toUpperCase(Locale.ROOT).startsWith("TIMESTAMP"),
            "TIMESTAMP 应映射为 Kingbase timestamp，实际：" + types.get("updated_at")
        );
    }

    private void verifyDmData() throws SQLException {
        try (
            Connection conn = DBUtils.getConnection(dmInfo());
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT ID, NAME, AMOUNT, QTY, CODE, CONTENT, PAYLOAD, CREATED_DATE, UPDATED_AT FROM " +
                DM_SCHEMA +
                "." +
                DM_TARGET_TABLE +
                " ORDER BY ID"
            )
        ) {
            assertTrue(rs.next(), "达梦目标表应有第 1 行");
            assertEquals(1L, rs.getLong("ID"));
            assertEquals("张三-Oracle", rs.getString("NAME"));
            assertEquals(0, new BigDecimal("1234.5678").compareTo(rs.getBigDecimal("AMOUNT")));
            assertEquals(12, rs.getInt("QTY"));
            assertEquals("ABC", rs.getString("CODE").trim());
            assertEquals(CONTENT, rs.getString("CONTENT"));
            assertArrayEquals(PAYLOAD, rs.getBytes("PAYLOAD"));
            assertEquals(CREATED_DATE, rs.getDate("CREATED_DATE").toLocalDate());
            assertEquals(UPDATED_AT, rs.getTimestamp("UPDATED_AT").toLocalDateTime());

            assertTrue(rs.next(), "达梦目标表应有第 2 行");
            assertEquals(2L, rs.getLong("ID"));
            assertEquals("null-row", rs.getString("NAME"));
            assertNull(rs.getBigDecimal("AMOUNT"));
            assertNull(rs.getString("CONTENT"));
            assertNull(rs.getBytes("PAYLOAD"));
            assertNull(rs.getDate("CREATED_DATE"));
            assertNull(rs.getTimestamp("UPDATED_AT"));

            assertTrue(rs.next(), "达梦目标表应有第 3 行");
            assertEquals(3L, rs.getLong("ID"));
            assertEquals("long-row", rs.getString("NAME"));
            assertEquals(LONG_CONTENT, rs.getString("CONTENT"));
            assertArrayEquals(LARGE_PAYLOAD, rs.getBytes("PAYLOAD"));
            assertFalse(rs.next(), "达梦目标表应只有 3 行");
        }
    }

    private void verifyKingbaseData() throws SQLException {
        try (
            Connection conn = DBUtils.getConnection(kingbaseInfo());
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT id, name, amount, qty, code, content, payload, created_date, updated_at FROM " +
                KINGBASE_SCHEMA +
                "." +
                KINGBASE_TARGET_TABLE +
                " ORDER BY id"
            )
        ) {
            assertTrue(rs.next(), "Kingbase 目标表应有第 1 行");
            assertEquals(1L, rs.getLong("id"));
            assertEquals("张三-Oracle", rs.getString("name"));
            assertEquals(0, new BigDecimal("1234.5678").compareTo(rs.getBigDecimal("amount")));
            assertEquals(12, rs.getInt("qty"));
            assertEquals("ABC", rs.getString("code").trim());
            assertEquals(CONTENT, rs.getString("content"));
            assertArrayEquals(PAYLOAD, rs.getBytes("payload"));
            assertEquals(CREATED_DATE, rs.getDate("created_date").toLocalDate());
            assertEquals(UPDATED_AT, rs.getTimestamp("updated_at").toLocalDateTime());

            assertTrue(rs.next(), "Kingbase 目标表应有第 2 行");
            assertEquals(2L, rs.getLong("id"));
            assertEquals("null-row", rs.getString("name"));
            assertNull(rs.getBigDecimal("amount"));
            assertNull(rs.getString("content"));
            assertNull(rs.getBytes("payload"));
            assertNull(rs.getDate("created_date"));
            assertNull(rs.getTimestamp("updated_at"));

            assertTrue(rs.next(), "Kingbase 目标表应有第 3 行");
            assertEquals(3L, rs.getLong("id"));
            assertEquals("long-row", rs.getString("name"));
            assertEquals(LONG_CONTENT, rs.getString("content"));
            assertArrayEquals(LARGE_PAYLOAD, rs.getBytes("payload"));
            assertFalse(rs.next(), "Kingbase 目标表应只有 3 行");
        }
    }

    private Map<String, ColumnType> columnTypes(
        DatasourceInfo info,
        String sql,
        String schema,
        String table,
        boolean upperCaseNames
    ) throws SQLException {
        Map<String, ColumnType> types = new LinkedHashMap<>();
        try (
            Connection conn = DBUtils.getConnection(info);
            PreparedStatement ps = conn.prepareStatement(sql)
        ) {
            ps.setString(1, schema);
            ps.setString(2, upperCaseNames ? table.toUpperCase(Locale.ROOT) : table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    types.put(
                        upperCaseNames ? name.toUpperCase(Locale.ROOT) : name.toLowerCase(Locale.ROOT),
                        new ColumnType(rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5))
                    );
                }
            }
        }
        return types;
    }

    private static void assertNumeric(Map<String, ColumnType> types, String column) {
        ColumnType type = types.get(column);
        assertNotNull(type, column + " 列应存在，实际列：" + types.keySet());
        String dataType = type.dataType.toUpperCase(Locale.ROOT);
        assertTrue(
            "NUMBER".equals(dataType) ||
            "NUMERIC".equals(dataType) ||
            "DECIMAL".equals(dataType) ||
            "BIGINT".equals(dataType) ||
            "INTEGER".equals(dataType) ||
            "INT".equals(dataType) ||
            "SMALLINT".equals(dataType) ||
            "INT2".equals(dataType) ||
            "INT4".equals(dataType) ||
            "INT8".equals(dataType),
            column + " 应映射为数值类型，实际：" + type
        );
    }

    private static void assertCharacter(Map<String, ColumnType> types, String column, String... expected) {
        ColumnType type = types.get(column);
        assertNotNull(type, column + " 列应存在，实际列：" + types.keySet());
        boolean matched = false;
        for (String candidate : expected) {
            if (candidate.equalsIgnoreCase(type.dataType)) {
                matched = true;
                break;
            }
        }
        assertTrue(matched, column + " 应映射为 " + String.join("/", expected) + "，实际：" + type);
    }

    // ------------------------------------------------------------------ Job 构建与执行

    private String fullJob(DatasourceInfo target, String targetSchema, String targetTable) {
        return job(target, targetSchema, targetTable, null, "overwrite");
    }

    private String incrementJob(DatasourceInfo target, String targetSchema, String targetTable) {
        return job(target, targetSchema, targetTable, "{\"" + INCREMENT_TABLE + "\":\"ID\"}", "append");
    }

    private String job(
        DatasourceInfo target,
        String targetSchema,
        String targetTable,
        String incrColumn,
        String model
    ) {
        boolean increment = incrColumn != null;
        JSONObject input = new JSONObject();
        input.put(".id", "StreamJdbcInput");
        input.put(".name", "StreamJdbcInput");
        input.put("sourceId", datasourceJson(oracleInfo()));
        input.put("schema", ORACLE_SCHEMA);
        input.put("table", increment ? INCREMENT_TABLE : SOURCE_TABLE);
        if (increment) {
            input.put("incrColumn", incrColumn);
        }

        JSONObject output = new JSONObject();
        output.put(".id", "StreamJdbcOutput");
        output.put(".name", "StreamJdbcOutput");
        output.put("sourceId", datasourceJson(target));
        output.put("schema", targetSchema);
        output.put("table", targetTable);
        output.put("model", model);

        JSONObject connection = new JSONObject();
        connection.put("sourceId", "StreamJdbcInput");
        connection.put("targetId", "StreamJdbcOutput");
        connection.put("sourcePort", 0);

        JSONArray units = new JSONArray();
        units.add(input);
        units.add(output);
        JSONArray connections = new JSONArray();
        connections.add(connection);

        JSONObject job = new JSONObject();
        job.put("units", units);
        job.put("connections", connections);
        job.put("version", "1.0.0");
        return job.toJSONString();
    }

    private void runJob(String job, String jobCode) throws Exception {
        ETLFlowTask task = new ETLFlowTask();
        task.getContext().setJobCode(jobCode);
        task.getContext().setStatusStorageStrategy(new LocalFileStatusStorageStrategy(statusDir.toString()));
        task.runJob(job);
    }

    // ------------------------------------------------------------------ 连接与工具

    private static DatasourceInfo oracleInfo() {
        return info("oracle", ORACLE_URL, ORACLE_DRIVER, ORACLE_USER, ORACLE_PASSWORD, ORACLE_SCHEMA);
    }

    private static DatasourceInfo dmInfo() {
        return info("dm", DM_URL, DM_DRIVER, DM_USER, DM_PASSWORD, DM_SCHEMA);
    }

    private static DatasourceInfo kingbaseInfo() {
        return info(
            "kingbase",
            KINGBASE_URL,
            KINGBASE_DRIVER,
            KINGBASE_USER,
            KINGBASE_PASSWORD,
            KINGBASE_SCHEMA
        );
    }

    private static DatasourceInfo info(
        String type,
        String url,
        String driver,
        String user,
        String password,
        String schema
    ) {
        DatasourceInfo info = new DatasourceInfo();
        info.setType(type);
        info.setUrl(url);
        info.setDriver(driver);
        info.setUsername(user);
        info.setPassword(password);
        info.setDbschema(schema);
        return info;
    }

    private static JSONObject datasourceJson(DatasourceInfo info) {
        JSONObject json = new JSONObject();
        json.put("type", info.getType());
        json.put("url", info.getUrl());
        json.put("driver", info.getDriver());
        json.put("dbschema", info.getDbschema());
        json.put("username", info.getUsername());
        json.put("password", info.getPassword());
        return json;
    }

    private boolean canConnect(DatasourceInfo info) {
        try (Connection ignored = DBUtils.getConnection(info)) {
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            DBUtils.closePool(info.getUrl(), info.getUsername());
        }
    }

    private boolean tableExists(DatasourceInfo info, String schema, String table) throws SQLException {
        try (Connection conn = DBUtils.getConnection(info)) {
            return DBUtils.tableExists(conn, schema, table);
        }
    }

    private int countRows(DatasourceInfo info, String schema, String table) throws SQLException {
        try (
            Connection conn = DBUtils.getConnection(info);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT COUNT(*) FROM " + qualified(info, schema, table)
            )
        ) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private void executeOracle(String sql) throws SQLException {
        try (Connection conn = DBUtils.getConnection(oracleInfo()); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private void dropOracleTable(String table) {
        try {
            executeOracle("DROP TABLE " + ORACLE_SCHEMA + "." + table);
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }

    private void dropTargetTable(DatasourceInfo info, String table) {
        try (Connection conn = DBUtils.getConnection(info); Statement statement = conn.createStatement()) {
            if ("dm".equalsIgnoreCase(info.getType())) {
                statement.execute("DROP TABLE " + info.getDbschema() + "." + table.toUpperCase(Locale.ROOT));
            } else {
                statement.execute("DROP TABLE IF EXISTS " + qualified(info, info.getDbschema(), table));
            }
        } catch (Exception ignored) {
            // 目标库可能不可用或表不存在
        }
    }

    private static String qualified(DatasourceInfo info, String schema, String table) {
        if ("dm".equalsIgnoreCase(info.getType())) {
            return schema + "." + table.toUpperCase(Locale.ROOT);
        }
        return schema + "." + table;
    }

    private static byte[] largePayload(int size) {
        byte[] bytes = new byte[size];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i % 251);
        }
        return bytes;
    }

    private static final class ColumnType {

        private final String dataType;
        private final int length;
        private final int precision;
        private final int scale;

        private ColumnType(String dataType, int length, int precision, int scale) {
            this.dataType = dataType;
            this.length = length;
            this.precision = precision;
            this.scale = scale;
        }

        @Override
        public String toString() {
            return dataType + "(length=" + length + ", precision=" + precision + ", scale=" + scale + ")";
        }
    }
}
