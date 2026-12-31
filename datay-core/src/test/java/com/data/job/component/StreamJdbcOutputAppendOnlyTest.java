package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.ComponentFactory;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.metadata.util.DBUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 验证 append 仅追加插入已有表且不删除/清空数据，以及 createIfTableNotExists=false 时缺少目标表直接失败。
 */
class StreamJdbcOutputAppendOnlyTest extends ComponentTestBase {

    @Test
    void componentFactoryInjectsCreateIfTableNotExistsFalse() {
        Map<String, Object> params = new HashMap<>();
        params.put("model", "append");
        params.put("createIfTableNotExists", false);
        StreamJdbcOutput sink = (StreamJdbcOutput) ComponentFactory.create("StreamJdbcOutput", params);
        assertFalse(sink.getCreateIfTableNotExists());
    }

    @Test
    void appendInsertsIntoExistingTableWithoutClearingAndRejectsMissingTable() throws Exception {
        Path dbFile = Files.createTempFile("stream-jdbc-output-append-", ".db");
        String url = "jdbc:sqlite:" + dbFile;
        try (Connection conn = DriverManager.getConnection(url); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE append_only_t (id INTEGER PRIMARY KEY, name TEXT)");
            st.execute("INSERT INTO append_only_t VALUES (1, 'old-1')");
        }

        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("sqlite");
        datasource.setUrl(url);
        datasource.setDriver("org.sqlite.JDBC");
        datasource.setDbschema("main");

        StreamJdbcOutput sink = new StreamJdbcOutput();
        initComponent(sink, "sink", "sink");
        sink.setDatasource(datasource);
        sink.setSchema("main");
        sink.setTable("append_only_t");
        sink.setModel("append");
        sink.setDropIfTableExists(false);
        sink.setCreateIfTableNotExists(false);

        JSONObject record = new JSONObject();
        record.put("id", 2L);
        record.put("name", "new-2");
        JSONArray records = new JSONArray();
        records.add(record);

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(records);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, "append_only_t");
        flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, "main");
        sink.execute(flowFile);

        try (Connection conn = DriverManager.getConnection(url);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, name FROM append_only_t ORDER BY id")) {
            assertTrue(rs.next());
            assertEquals(1L, rs.getLong("id"));
            assertEquals("old-1", rs.getString("name"));
            assertTrue(rs.next());
            assertEquals(2L, rs.getLong("id"));
            assertEquals("new-2", rs.getString("name"));
            assertFalse(rs.next());
        }

        sink.setTable("missing_target_t");
        FlowFile missingFlow = new FlowFile();
        missingFlow.setJsonArray(records);
        missingFlow.setAttribute(FlowFile.ATTRIBUTE_TABLE, "missing_target_t");
        missingFlow.setAttribute(FlowFile.ATTRIBUTE_DATABASE, "main");
        RuntimeException error = assertThrows(RuntimeException.class, () -> sink.execute(missingFlow));
        assertTrue(error.getMessage().contains("createIfTableNotExists=false"), error.getMessage());
        try (Connection verifyConn = DriverManager.getConnection(url)) {
            assertFalse(DBUtils.tableExists(verifyConn, "main", "missing_target_t"));
        }

        DBUtils.closePool(url, null);
        Files.deleteIfExists(dbFile);
    }
}
