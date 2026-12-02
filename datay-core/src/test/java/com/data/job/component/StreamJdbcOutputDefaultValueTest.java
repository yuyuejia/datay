package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.io.File;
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
 * 验证目标表存在源表没有的字段（且带默认值）时，数据同步不会把该字段显式写成 NULL。
 */
public class StreamJdbcOutputDefaultValueTest {

    private static final String SOURCE_URL = "jdbc:sqlite:./target/stream-jdbc-output-default-source.db";
    private static final String SOURCE_FILE = "./target/stream-jdbc-output-default-source.db";
    private static final String TARGET_URL = "jdbc:sqlite:./target/stream-jdbc-output-default-target.db";
    private static final String TARGET_FILE = "./target/stream-jdbc-output-default-target.db";

    private static final String SOURCE_TABLE = "src_default_table";
    private static final String TARGET_TABLE = "tgt_default_table";

    @BeforeEach
    public void checkSqlite() {
        assumeTrue(canConnect(SOURCE_URL), "SQLite 不可用，跳过默认值保留验证");
    }

    @AfterEach
    public void tearDown() {
        DBUtils.closePool(SOURCE_URL, null);
        DBUtils.closePool(TARGET_URL, null);
        deleteDatabase(SOURCE_FILE);
        deleteDatabase(TARGET_FILE);
    }

    @Test
    @Timeout(120000)
    public void keepsTargetDefaultWhenSourceColumnMissing() throws Exception {
        prepareSource();
        prepareTarget();

        new ETLFlowTask().runJob(job());

        try (
            Connection conn = DriverManager.getConnection(TARGET_URL);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "select id, user_name, archive_flag from " + TARGET_TABLE + " order by id"
            )
        ) {
            assertTrue(rs.next(), "目标表应有数据");
            assertEquals(1L, rs.getLong("id"));
            assertEquals("alice", rs.getString("user_name"));
            assertEquals("0", rs.getString("archive_flag"), "目标表独有字段应保留默认值，而不是被写成 NULL");

            assertTrue(rs.next(), "目标表应有第二行数据");
            assertEquals(2L, rs.getLong("id"));
            assertEquals("bob", rs.getString("user_name"));
            assertEquals("0", rs.getString("archive_flag"));

            assertFalse(rs.next(), "目标表应只有两行数据");
        }
    }

    @Test
    @Timeout(120000)
    public void autoCreatesTargetTableAndSyncsData() throws Exception {
        prepareSource();
        // 不预建目标表：目标库文件清空，由 StreamJdbcOutput 按源表元数据自动建表
        DBUtils.closePool(TARGET_URL, null);
        deleteDatabase(TARGET_FILE);

        new ETLFlowTask().runJob(job());

        try (
            Connection conn = DriverManager.getConnection(TARGET_URL);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery("select * from " + TARGET_TABLE + " order by id")
        ) {
            // 自动建表应完全按源表结构（id, user_name），不应出现目标端独有字段
            assertEquals(2, rs.getMetaData().getColumnCount(), "自动建表字段数应与源表一致");

            assertTrue(rs.next(), "自动建表后应写入数据");
            assertEquals(1L, rs.getLong("id"));
            assertEquals("alice", rs.getString("user_name"));

            assertTrue(rs.next(), "自动建表后应写入第二行数据");
            assertEquals(2L, rs.getLong("id"));
            assertEquals("bob", rs.getString("user_name"));

            assertFalse(rs.next(), "目标表应只有两行数据");
        }
    }

    private void prepareSource() throws SQLException {
        DBUtils.closePool(SOURCE_URL, null);
        deleteDatabase(SOURCE_FILE);
        try (Connection conn = DriverManager.getConnection(SOURCE_URL); Statement statement = conn.createStatement()) {
            statement.execute("CREATE TABLE " + SOURCE_TABLE + " (id INTEGER PRIMARY KEY, user_name VARCHAR(100))");
            statement.execute("INSERT INTO " + SOURCE_TABLE + " VALUES (1, 'alice'), (2, 'bob')");
        }
    }

    private void prepareTarget() throws SQLException {
        DBUtils.closePool(TARGET_URL, null);
        deleteDatabase(TARGET_FILE);
        try (Connection conn = DriverManager.getConnection(TARGET_URL); Statement statement = conn.createStatement()) {
            statement.execute(
                "CREATE TABLE " +
                TARGET_TABLE +
                " (id INTEGER PRIMARY KEY, user_name VARCHAR(100), archive_flag VARCHAR(10) DEFAULT '0')"
            );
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
                    "type": "sqlite",
                    "url": "%s",
                    "dbschema": "main"
                  },
                  "schema": "main",
                  "table": "%s"
                },
                {
                  ".id": "StreamJdbcOutput",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {
                    "type": "sqlite",
                    "url": "%s",
                    "dbschema": "main"
                  },
                  "schema": "main",
                  "table": "%s",
                  "model": "overwrite"
                }
              ],
              "connections": [
                { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(SOURCE_URL, SOURCE_TABLE, TARGET_URL, TARGET_TABLE);
    }

    private boolean canConnect(String url) {
        try (Connection ignored = DriverManager.getConnection(url)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void deleteDatabase(String path) {
        new File(path).delete();
        new File(path + "-wal").delete();
        new File(path + "-shm").delete();
    }
}
