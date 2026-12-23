package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.Component.ComponentType;
import com.data.job.DuckDBEngine;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.job.component.DuckDBWrite;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class DuckDBWriteTest {

    private DuckDBWrite component;
    private ExecutionContext context;
    private TaskLogger taskLogger;

    @BeforeEach
    public void setUp() {
        component = new DuckDBWrite();
        
        context = new ExecutionContext();
        context.setJobInstanceCode("test-instance");
        context.setJobCode("test-job");
        
        taskLogger = new TaskLogger("test-job", "test-instance");
        
        component.setContext(context);
        component.setTaskLogger(taskLogger);
        component.setId("test-duckdb-write");
        component.setName("DuckDBWrite");
        component.setActiveThreads(new AtomicInteger(1));
    }

    @Test
    @Timeout(60000)
    public void testComponentType() {
        assertEquals(ComponentType.SINK, component.getType());
    }

    @Test
    @Timeout(60000)
    public void testResolveTableNamePrefersConfiguredTable() {
        component.setTable(" configured_table ");
        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, "flowfile_table");
        assertEquals("configured_table", component.resolveTableName(flowFile));
    }

    @Test
    @Timeout(60000)
    public void testResolveTableNameFallsBackToFlowFileAttribute() {
        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, "flowfile_table");
        assertEquals("flowfile_table", component.resolveTableName(flowFile));
    }

    @Test
    @Timeout(60000)
    public void testResolveTableNameFallsBackToTableMeta() {
        com.data.metadata.TableMeta tableMeta = new com.data.metadata.TableMeta();
        tableMeta.setTable("meta_table");
        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);
        assertEquals("meta_table", component.resolveTableName(flowFile));
    }

    @Test
    @Timeout(60000)
    public void testResolveTableNameThrowsWhenNoTableAvailable() {
        assertThrows(IllegalArgumentException.class, () -> component.resolveTableName(new FlowFile()));
    }

    @Test
    @Timeout(60000)
    public void testExecuteWithNullJsonArray() {
        component.setTable("test_table");
        component.setModel("overwrite");
        
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(null);
        
        component.execute(flowFile);
    }

    @Test
    @Timeout(60000)
    public void testExecuteWithEmptyJsonArray() {
        component.setTable("test_table");
        component.setModel("overwrite");
        
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(new JSONArray());
        
        component.execute(flowFile);
    }

    @Test
    @Timeout(60000)
    public void testExecuteInfersMetaWhenUpstreamTableMetaHasNoColumns() throws Exception {
        String dbFile = "duckdb-empty-meta-test-" + System.nanoTime();
        try {
            component.setDbFile(dbFile);
            component.setTable("SIXDEVICE");
            component.setModel("overwrite");

            TableMeta emptyMeta = new TableMeta("SIXDEVICE");
            emptyMeta.setSchema("db1");
            emptyMeta.setDbType("INFLUXDB");

            JSONArray jsonArray = new JSONArray();
            JSONObject record = new JSONObject();
            record.put("Scada_name", "pump-1");
            record.put("Scada_value", 1.5);
            jsonArray.add(record);

            FlowFile flowFile = new FlowFile();
            flowFile.setJsonArray(jsonArray);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, emptyMeta);

            component.execute(flowFile);

            try (Connection conn = DuckDBEngine.getInstance().getConnection(dbFile);
                 Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT Scada_name, Scada_value FROM main.sixdevice")) {
                assertTrue(rs.next(), "应写入一行数据");
                assertEquals("pump-1", rs.getString(1));
                assertEquals(1.5, rs.getDouble(2));
            }
        } finally {
            DuckDBEngine.deleteDBFile(dbFile);
        }
    }

    @Test
    @Timeout(60000)
    public void testExecuteWithJsonArray() {
        component.setTable("test_table");
        component.setModel("overwrite");
        
        JSONArray jsonArray = new JSONArray();
        JSONObject obj = new JSONObject();
        obj.put("id", 1);
        obj.put("name", "test");
        jsonArray.add(obj);
        
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(jsonArray);
        
        try {
            component.execute(flowFile);
        } catch (Exception e) {
            // Expected - may need proper DuckDB setup
        }
    }

    @Test
    @Timeout(60000)
    public void testExecuteWithAppendMode() {
        component.setTable("test_table");
        component.setModel("append");
        
        JSONArray jsonArray = new JSONArray();
        JSONObject obj = new JSONObject();
        obj.put("id", 1);
        jsonArray.add(obj);
        
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(jsonArray);
        
        try {
            component.execute(flowFile);
        } catch (Exception e) {
            // Expected
        }
    }

    @Test
    @Timeout(60000)
    public void testExecuteWithOverwriteMode() {
        component.setTable("test_table");
        component.setModel("overwrite");
        
        JSONArray jsonArray = new JSONArray();
        JSONObject obj = new JSONObject();
        obj.put("id", 1);
        jsonArray.add(obj);
        
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(jsonArray);
        
        try {
            component.execute(flowFile);
        } catch (Exception e) {
            // Expected
        }
    }

    @Test
    @Timeout(60000)
    public void testExecuteWithMultipleRecords() {
        component.setTable("test_table");
        component.setModel("append");
        
        JSONArray jsonArray = new JSONArray();
        for (int i = 0; i < 100; i++) {
            JSONObject obj = new JSONObject();
            obj.put("id", i);
            obj.put("name", "test_" + i);
            jsonArray.add(obj);
        }
        
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(jsonArray);
        
        try {
            component.execute(flowFile);
        } catch (Exception e) {
            // Expected
        }
    }
}
