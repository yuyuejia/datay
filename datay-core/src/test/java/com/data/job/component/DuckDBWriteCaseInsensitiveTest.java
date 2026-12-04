package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DuckDBEngine;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * 验证 DuckDBWrite 写入已存在的手工表时，按字段名忽略大小写匹配。
 *
 * <p>回归场景：Oracle 源端字段为大写（ID/USER_NAME），目标表为手工创建的小写
 * NOT NULL 字段（id/user_name）。精确匹配会取到 null，触发
 * {@code Failed to append: NOT NULL constraint failed}。</p>
 */
public class DuckDBWriteCaseInsensitiveTest {

    @TempDir
    Path tempDir;

    @AfterEach
    public void tearDown() {
        DuckDBEngine.close(tempDir.resolve("case.duckdb").toString());
        DuckDBEngine.close(tempDir.resolve("default.duckdb").toString());
    }

    @Test
    @Timeout(60000)
    public void writesUppercaseSourceKeysToLowercaseManualTarget() throws Exception {
        Path dbFile = tempDir.resolve("case.duckdb");
        execute(dbFile, "CREATE TABLE main.tmp_tgt (id BIGINT NOT NULL, user_name VARCHAR NOT NULL)");

        DuckDBWrite component = component("tmp_tgt", dbFile);
        JSONArray records = new JSONArray();
        JSONObject row = new JSONObject();
        row.put("ID", 1L);
        row.put("USER_NAME", "alice");
        records.add(row);
        component.execute(flowFile(records));

        DuckDBEngine.close(dbFile.toString());
        try (
            Connection conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery("select id, user_name from main.tmp_tgt")
        ) {
            assertTrue(rs.next(), "应写入一行数据");
            assertEquals(1L, rs.getLong("id"));
            assertEquals("alice", rs.getString("user_name"));
            assertFalse(rs.next(), "应只有一行数据");
        }
    }

    @Test
    @Timeout(60000)
    public void usesTargetDefaultForColumnMissingFromSource() throws Exception {
        Path dbFile = tempDir.resolve("default.duckdb");
        execute(
            dbFile,
            "CREATE TABLE main.tmp_tgt (id BIGINT NOT NULL, user_name VARCHAR NOT NULL, status VARCHAR DEFAULT 'new')"
        );

        DuckDBWrite component = component("tmp_tgt", dbFile);
        JSONArray records = new JSONArray();
        JSONObject row = new JSONObject();
        row.put("ID", 1L);
        row.put("USER_NAME", "alice");
        records.add(row);
        component.execute(flowFile(records));

        DuckDBEngine.close(dbFile.toString());
        try (
            Connection conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery("select status from main.tmp_tgt")
        ) {
            assertTrue(rs.next());
            assertEquals("new", rs.getString("status"), "目标表独有字段应使用默认值，而不是写入 NULL");
        }
    }

    private DuckDBWrite component(String table, Path dbFile) {
        DuckDBWrite component = new DuckDBWrite();
        ExecutionContext context = new ExecutionContext();
        context.setJobInstanceCode("duckdb-write-case-test");
        context.setJobCode("duckdb-write-case-test");
        component.setContext(context);
        component.setTaskLogger(new TaskLogger("duckdb-write-case-test", "duckdb-write-case-test"));
        component.setId("tmp-write");
        component.setName("DuckDBWrite");
        component.setActiveThreads(new AtomicInteger(1));
        component.setTable(table);
        component.setModel("append");
        component.setDbFile(dbFile.toString());
        return component;
    }

    private FlowFile flowFile(JSONArray records) {
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(records);
        return flowFile;
    }

    private void execute(Path dbFile, String sql) throws Exception {
        DuckDBEngine.close(dbFile.toString());
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }
}
