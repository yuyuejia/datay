package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.DBType;
import com.data.metadata.util.DBUtils;
import com.data.metadata.util.DriverStore;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.sql.Blob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * GBase 8s → DuckDB / Oracle / MySQL / PostgreSQL 全量同步验证。
 *
 * <p>使用真实的 {@link ETLFlowTask} 链路，覆盖 GBase 8s 源端读取、目标表自动创建、
 * 中文 / 数值 / 布尔 / 时间 / TEXT / BYTE 类型写入以及 NULL 值。</p>
 *
 * <p>目标库不可用时对应测试自动跳过。GBase 8s 实例和驱动要求见
 * {@code datay-core/src/test/docker/gbase8s/README.md}。</p>
 */
class Gbase8sToTargetsIntegrationTest {

    private static final String GBASE_URL =
        "jdbc:gbasedbt-sqli://127.0.0.1:19088/testdb:GBASEDBTSERVER=gbase01;DB_LOCALE=zh_CN.utf8;CLIENT_LOCALE=zh_CN.utf8";
    private static final String GBASE_USER = "gbasedbt";
    private static final String GBASE_PASSWORD = "GBase123$%";
    private static final String GBASE_DRIVER = "com.gbasedbt.jdbc.Driver";
    private static final String GBASE_SCHEMA = "gbasedbt";
    private static final String SOURCE_TABLE = "gbase_sync_src";
    private static final String TARGET_TABLE = "gbase_sync_tgt";

    private static final String CONTENT = "GBase 8s 同步验证\n第二行";
    private static final String NOTE = "备注-中文-1000";
    private static final byte[] PAYLOAD = new byte[] { 0, 1, 2, 3, 127, -1, -128 };
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 15, 10, 30, 45, 123_450_000);
    private static final LocalDateTime CREATED_AT_2 = LocalDateTime.of(2026, 1, 1, 0, 0, 0);

    private static final Target DUCKDB = new Target(
        "DUCKDB",
        "jdbc:duckdb:./target/gbase8s_to_duckdb_verify.duckdb",
        "org.duckdb.DuckDBDriver",
        null,
        null,
        "main",
        TARGET_TABLE
    );
    private static final Target ORACLE = new Target(
        "ORACLE",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1",
        "oracle.jdbc.OracleDriver",
        "datay",
        "datay123",
        "DATAY",
        "GBASE_SYNC_TGT"
    );
    private static final Target MYSQL = new Target(
        "MYSQL",
        "jdbc:mysql://127.0.0.1:13306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
        "com.mysql.cj.jdbc.Driver",
        "root",
        "Datay@12345",
        "test",
        TARGET_TABLE
    );
    private static final Target POSTGRESQL = new Target(
        "POSTGRESQL",
        "jdbc:postgresql://127.0.0.1:15432/datay",
        "org.postgresql.Driver",
        "datay",
        "datay123",
        "public",
        TARGET_TABLE
    );

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(DriverStore.isDriverInstalled(DBType.GBASE8S), "GBase 8s JDBC 驱动未安装");
        assumeTrue(canConnect(gbaseInfo()), "GBase 8s 实例不可用，跳过同步验证");
        prepareSource();
    }

    @AfterEach
    void tearDown() {
        dropSourceQuietly();
        DBUtils.closePool(GBASE_URL, GBASE_USER);
    }

    @Test
    @Timeout(300000)
    void syncsToDuckDb() throws Exception {
        assumeTrue(canConnect(DUCKDB.info()), "DuckDB 不可用，跳过 GBase → DuckDB 验证");
        verifySync(DUCKDB);
    }

    @Test
    @Timeout(300000)
    void syncsToOracle() throws Exception {
        assumeTrue(canConnect(ORACLE.info()), "Oracle 不可用，跳过 GBase → Oracle 验证");
        verifySync(ORACLE);
    }

    @Test
    @Timeout(300000)
    void syncsToMySql() throws Exception {
        assumeTrue(canConnect(MYSQL.info()), "MySQL 不可用，跳过 GBase → MySQL 验证");
        verifySync(MYSQL);
    }

    @Test
    @Timeout(300000)
    void syncsToPostgreSql() throws Exception {
        assumeTrue(canConnect(POSTGRESQL.info()), "PostgreSQL 不可用，跳过 GBase → PostgreSQL 验证");
        verifySync(POSTGRESQL);
    }

    private void verifySync(Target target) throws Exception {
        try {
            dropTargetQuietly(target);
            new ETLFlowTask().runJob(job(target));
            verifyTarget(target);
        } finally {
            dropTargetQuietly(target);
            DBUtils.closePool(target.url(), target.user());
        }
    }

    private void prepareSource() throws Exception {
        try (Connection connection = DBUtils.getConnection(gbaseInfo()); Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + GBASE_SCHEMA + "." + SOURCE_TABLE);
            statement.execute(
                "CREATE TABLE " +
                GBASE_SCHEMA +
                "." +
                SOURCE_TABLE +
                " (" +
                "id BIGINT NOT NULL, " +
                "name VARCHAR(100), " +
                "amount DECIMAL(18,4), " +
                "active BOOLEAN, " +
                "created_at DATETIME YEAR TO FRACTION(5), " +
                "content TEXT, " +
                "payload BYTE, " +
                "note LVARCHAR(1000), " +
                "PRIMARY KEY (id) CONSTRAINT pk_gbase_sync_src" +
                ")"
            );
        }

        String insert =
            "INSERT INTO " +
            GBASE_SCHEMA +
            "." +
            SOURCE_TABLE +
            " (id, name, amount, active, created_at, content, payload, note) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection connection = DBUtils.getConnection(gbaseInfo()); PreparedStatement ps = connection.prepareStatement(insert)) {
            ps.setLong(1, 1L);
            ps.setString(2, "张三-GBase");
            ps.setBigDecimal(3, new BigDecimal("1234.5600"));
            ps.setBoolean(4, true);
            ps.setTimestamp(5, Timestamp.valueOf(CREATED_AT));
            ps.setString(6, CONTENT);
            ps.setBytes(7, PAYLOAD);
            ps.setString(8, NOTE);
            ps.addBatch();

            ps.setLong(1, 2L);
            ps.setString(2, "李四");
            ps.setNull(3, Types.DECIMAL);
            ps.setBoolean(4, false);
            ps.setTimestamp(5, Timestamp.valueOf(CREATED_AT_2));
            ps.setNull(6, Types.CLOB);
            ps.setNull(7, Types.BLOB);
            ps.setNull(8, Types.VARCHAR);
            ps.addBatch();

            ps.executeBatch();
        }
    }

    private void verifyTarget(Target target) throws Exception {
        String sql =
            "SELECT id, name, amount, active, created_at, content, payload, note FROM " + target.qualifiedTable() + " ORDER BY id";
        try (
            Connection connection = DBUtils.getConnection(target.info());
            PreparedStatement statement = connection.prepareStatement(sql);
            ResultSet rs = statement.executeQuery()
        ) {
            assertTrue(rs.next(), target.type() + " 目标表应有第 1 行");
            assertEquals(1L, rs.getLong("id"));
            assertEquals("张三-GBase", rs.getString("name"));
            assertEquals(0, new BigDecimal("1234.5600").compareTo(rs.getBigDecimal("amount")));
            assertTrue(asBoolean(rs.getObject("active")), "第 1 行 active 应为 true");
            assertEquals(
                CREATED_AT.truncatedTo(ChronoUnit.SECONDS),
                rs.getTimestamp("created_at").toLocalDateTime().truncatedTo(ChronoUnit.SECONDS)
            );
            assertEquals(CONTENT, rs.getString("content"));
            assertArrayEquals(PAYLOAD, readBytes(rs, "payload"));
            assertEquals(NOTE, rs.getString("note"));

            assertTrue(rs.next(), target.type() + " 目标表应有第 2 行");
            assertEquals(2L, rs.getLong("id"));
            assertEquals("李四", rs.getString("name"));
            assertNull(rs.getBigDecimal("amount"));
            assertFalse(asBoolean(rs.getObject("active")), "第 2 行 active 应为 false");
            assertEquals(
                CREATED_AT_2.truncatedTo(ChronoUnit.SECONDS),
                rs.getTimestamp("created_at").toLocalDateTime().truncatedTo(ChronoUnit.SECONDS)
            );
            assertNull(rs.getString("content"));
            assertNull(readBytes(rs, "payload"));
            assertNull(rs.getString("note"));
            assertFalse(rs.next(), target.type() + " 目标表不应有多余行");
        }
    }

    private String job(Target target) {
        JSONObject input = new JSONObject();
        input.put(".id", "StreamJdbcInput");
        input.put(".name", "StreamJdbcInput");
        input.put("sourceId", datasourceJson(gbaseInfo()));
        input.put("schema", GBASE_SCHEMA);
        input.put("table", SOURCE_TABLE);

        JSONObject output = new JSONObject();
        output.put(".id", "StreamJdbcOutput");
        output.put(".name", "StreamJdbcOutput");
        output.put("sourceId", datasourceJson(target.info()));
        output.put("schema", target.schema());
        output.put("table", target.table());
        output.put("model", "overwrite");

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

    private static JSONObject datasourceJson(DatasourceInfo info) {
        JSONObject json = new JSONObject();
        json.put("type", info.getType());
        json.put("url", info.getUrl());
        json.put("driver", info.getDriver());
        json.put("dbschema", info.getDbschema());
        if (info.getUsername() != null) {
            json.put("username", info.getUsername());
        }
        if (info.getPassword() != null) {
            json.put("password", info.getPassword());
        }
        return json;
    }

    private static DatasourceInfo gbaseInfo() {
        return info(DBType.GBASE8S.name(), GBASE_URL, GBASE_DRIVER, GBASE_USER, GBASE_PASSWORD, GBASE_SCHEMA);
    }

    private static DatasourceInfo info(String type, String url, String driver, String user, String password, String schema) {
        DatasourceInfo info = new DatasourceInfo();
        info.setType(type);
        info.setUrl(url);
        info.setDriver(driver);
        info.setUsername(user);
        info.setPassword(password);
        info.setDbschema(schema);
        return info;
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

    private void dropTargetQuietly(Target target) {
        try (Connection connection = DBUtils.getConnection(target.info()); Statement statement = connection.createStatement()) {
            if ("ORACLE".equals(target.type())) {
                try {
                    statement.execute("DROP TABLE " + target.qualifiedTable());
                } catch (SQLException ignored) {
                    // 表可能不存在
                }
            } else {
                statement.execute("DROP TABLE IF EXISTS " + target.qualifiedTable());
            }
        } catch (Exception ignored) {
            // 目标库可能不可用
        }
    }

    private void dropSourceQuietly() {
        try (Connection connection = DBUtils.getConnection(gbaseInfo()); Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + GBASE_SCHEMA + "." + SOURCE_TABLE);
        } catch (Exception ignored) {
            // 实例可能不可用
        }
    }

    private static boolean asBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    /**
     * DuckDB JDBC 不支持 ResultSet#getBytes，BLOB 通过 getObject 返回 ByteBuffer；
     * 其余目标库仍可能返回 byte[] 或 Blob，这里统一转为 byte[]。
     */
    private static byte[] readBytes(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        if (value == null) {
            return null;
        }
        if (value instanceof byte[] bytes) {
            return bytes;
        }
        if (value instanceof ByteBuffer buffer) {
            ByteBuffer copy = buffer.duplicate();
            byte[] bytes = new byte[copy.remaining()];
            copy.get(bytes);
            return bytes;
        }
        if (value instanceof Blob blob) {
            return blob.getBytes(1, (int) blob.length());
        }
        throw new SQLFeatureNotSupportedException("不支持的二进制返回类型: " + value.getClass().getName());
    }

    private record Target(String type, String url, String driver, String user, String password, String schema, String table) {
        DatasourceInfo info() {
            return Gbase8sToTargetsIntegrationTest.info(type, url, driver, user, password, schema);
        }

        String qualifiedTable() {
            return schema + "." + table;
        }
    }
}
