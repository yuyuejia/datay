package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * MySQL → Oracle 批量任务 update（UPSERT）写入模式验证。
 *
 * <p>覆盖两类目标表：</p>
 * <ul>
 *   <li>目标表由历史任务/手工创建、没有主键约束，但上游元数据带主键；</li>
 *   <li>目标表已有主键约束。</li>
 * </ul>
 *
 * <p>两类场景都必须按主键更新已有行，不能退化为普通 INSERT 产生重复数据。</p>
 */
public class MysqlToOracleUpdateModeIntegrationTest {

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";
    private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final String MYSQL_SCHEMA = "test";

    private static final String ORACLE_URL = "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1";
    private static final String ORACLE_USER = "datay";
    private static final String ORACLE_PASSWORD = "datay123";
    private static final String ORACLE_DRIVER = "oracle.jdbc.OracleDriver";
    private static final String ORACLE_SCHEMA = "DATAY";

    private static final String SOURCE_TABLE = "m2o_upd_src";
    private static final String TARGET_TABLE = "m2o_upd_tgt";

    @BeforeEach
    public void checkDatabases() {
        assumeTrue(canConnect(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD), "本地 MySQL 不可用，跳过 MySQL→Oracle update 验证");
        assumeTrue(canConnect(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD), "本地 Oracle 不可用，跳过 MySQL→Oracle update 验证");
    }

    @AfterEach
    public void tearDown() {
        try {
            execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + SOURCE_TABLE);
        } catch (Exception ignored) {}
        dropOracleQuotedTable(TARGET_TABLE);
        dropOracleTable(TARGET_TABLE);
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
    }

    @Test
    @Timeout(240000)
    public void targetWithoutPrimaryKeyShouldStillUpdateExistingRows() throws Exception {
        prepareSourceTable();

        // 历史目标表：有数据但没有主键约束，上游主键信息只能从 FlowFile 元数据回填
        dropOracleQuotedTable(TARGET_TABLE);
        execute(
            ORACLE_URL,
            ORACLE_USER,
            ORACLE_PASSWORD,
            "CREATE TABLE " + quotedTable() + " (\"id\" NUMBER(19), \"name\" VARCHAR2(100))"
        );
        execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, "INSERT INTO " + quotedTable() + " VALUES (1, 'first')");
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "UPDATE test." + SOURCE_TABLE + " SET name = 'second' WHERE id = 1");

        new ETLFlowTask().runJob(job());

        assertEquals(1, oracleCount(), "update 模式不应产生重复行");
        assertEquals("second", oracleName(1L), "update 模式应更新已有行");
    }

    @Test
    @Timeout(240000)
    public void targetWithPrimaryKeyShouldUpdateExistingRows() throws Exception {
        prepareSourceTable();
        dropOracleQuotedTable(TARGET_TABLE);

        // 首次：目标表不存在，由任务自动建表并带上主键
        new ETLFlowTask().runJob(job());
        assertEquals(1, oracleCount(), "首次执行后应写入 1 行");

        // 源端更新后再次执行：目标表已存在且有主键，应按主键更新
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "UPDATE test." + SOURCE_TABLE + " SET name = 'second' WHERE id = 1");
        new ETLFlowTask().runJob(job());

        assertEquals(1, oracleCount(), "update 模式不应产生重复行");
        assertEquals("second", oracleName(1L), "update 模式应更新已有行");
    }

    private void prepareSourceTable() throws SQLException {
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + SOURCE_TABLE);
        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "CREATE TABLE test." + SOURCE_TABLE + " (id BIGINT PRIMARY KEY, name VARCHAR(100))"
        );
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "INSERT INTO test." + SOURCE_TABLE + " VALUES (1, 'first')");
    }

    private String quotedTable() {
        return ORACLE_SCHEMA + ".\"" + TARGET_TABLE + "\"";
    }

    private long oracleCount() throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + quotedTable())
        ) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private String oracleName(long id) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("SELECT \"name\" FROM " + quotedTable() + " WHERE \"id\" = " + id)
        ) {
            assertTrue(rs.next(), "未找到 id=" + id + " 的记录");
            return rs.getString(1);
        }
    }

    private String job() {
        return """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "type": "mysql",
                    "url": "%s",
                    "driver": "%s",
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
                    "type": "oracle",
                    "url": "%s",
                    "driver": "%s",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
                  "table": "%s",
                  "namingStrategy": "SOURCE",
                  "model": "update"
                }
              ],
              "connections": [
                { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            MYSQL_URL,
            MYSQL_DRIVER,
            MYSQL_USER,
            MYSQL_PASSWORD,
            MYSQL_SCHEMA,
            MYSQL_SCHEMA,
            SOURCE_TABLE,
            ORACLE_URL,
            ORACLE_DRIVER,
            ORACLE_USER,
            ORACLE_PASSWORD,
            ORACLE_SCHEMA,
            ORACLE_SCHEMA,
            TARGET_TABLE
        );
    }

    private boolean canConnect(String url, String user, String password) {
        try (Connection ignored = DriverManager.getConnection(url, user, password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void execute(String url, String user, String password, String sql) throws SQLException {
        try (Connection conn = DriverManager.getConnection(url, user, password); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private void dropOracleQuotedTable(String table) {
        try {
            execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, "DROP TABLE " + ORACLE_SCHEMA + ".\"" + table + "\"");
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }

    private void dropOracleTable(String table) {
        try {
            execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, "DROP TABLE " + ORACLE_SCHEMA + "." + table);
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }
}
