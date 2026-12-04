package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.metadata.util.DBUtils;
import java.io.File;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 验证「数据源输出」组件 overwrite 模式使用 Provider 返回的清表语句：
 * 支持 TRUNCATE 的目标库（如 DuckDB）应清空整表后再写入本批数据。
 */
public class StreamJdbcOutputOverwriteClearTest extends ComponentTestBase {

    private static final String DUCK_URL = "jdbc:duckdb:./target/overwrite_clear.db";
    private static final String DUCK_FILE = "./target/overwrite_clear.db";
    private static final String TABLE = "overwrite_clear_t";

    private DatasourceInfo datasource;

    @BeforeEach
    public void setUp() throws Exception {
        DBUtils.closePool(DUCK_URL, null);
        deleteDuckFiles();

        datasource = new DatasourceInfo();
        datasource.setUrl(DUCK_URL);
        datasource.setType("DUCKDB");

        try (Connection conn = DBUtils.getConnection(datasource); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE main." + TABLE + " (id BIGINT PRIMARY KEY, name VARCHAR)");
            st.execute("INSERT INTO main." + TABLE + " VALUES (1, 'old-1'), (2, 'old-2')");
        }
    }

    @AfterEach
    public void tearDown() {
        DBUtils.closePool(DUCK_URL, null);
        deleteDuckFiles();
    }

    @Test
    @Timeout(120000)
    public void overwriteClearsExistingRowsBeforeWriting() throws Exception {
        StreamJdbcOutput sink = new StreamJdbcOutput();
        initComponent(sink, "sink", "sink");
        sink.setDatasource(datasource);
        sink.setSchema("main");
        sink.setTable(TABLE);
        sink.setModel("overwrite");

        JSONObject record = new JSONObject();
        record.put("id", 10L);
        record.put("name", "new-10");
        JSONArray records = new JSONArray();
        records.add(record);

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(records);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "INSERT");
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, TABLE);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, "main");
        sink.execute(flowFile);

        try (Connection conn = DBUtils.getConnection(datasource);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, name FROM main." + TABLE + " ORDER BY id")) {
            assertTrue(rs.next(), "overwrite 后应有新写入的数据");
            assertEquals(10L, rs.getLong("id"));
            assertEquals("new-10", rs.getString("name"));
            assertFalse(rs.next(), "overwrite 应先清空旧的整表数据，只保留本批数据");
        }
    }

    private void deleteDuckFiles() {
        for (String suffix : new String[] { "", ".wal" }) {
            File file = new File(DUCK_FILE + suffix);
            if (file.exists()) {
                file.delete();
            }
        }
    }
}
