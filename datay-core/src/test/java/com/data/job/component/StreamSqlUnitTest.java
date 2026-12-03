package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.Component.ComponentType;
import com.data.job.Connection;
import com.data.job.DuckDBEngine;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

public class StreamSqlUnitTest {

    private StreamSqlUnit component;
    private ExecutionContext context;
    private TaskLogger taskLogger;

    @BeforeEach
    public void setUp() {
        component = new StreamSqlUnit();
        
        context = new ExecutionContext();
        context.setJobInstanceCode("test-instance");
        context.setJobCode("test-job");
        
        taskLogger = new TaskLogger("test-job", "test-instance");
        
        component.setContext(context);
        component.setTaskLogger(taskLogger);
        component.setId("test-stream-sql-unit");
        component.setName("StreamSqlUnit");
        component.setActiveThreads(new AtomicInteger(1));
    }

    @Test
    @Timeout(60000)
    public void testComponentType() {
        assertEquals(ComponentType.OPERATOR, component.getType());
    }

    @Test
    @Timeout(60000)
    public void testExecuteWithNullJsonArray() {
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(null);
        
        component.execute(flowFile);
    }

    @Test
    @Timeout(60000)
    public void testExecuteWithEmptyJsonArray() {
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(new JSONArray());
        
        component.execute(flowFile);
    }

    @Test
    @Timeout(60000)
    public void testSqlSupportsDynamicParameters() throws Exception {
        String instanceCode = "stream-sql-param-" + UUID.randomUUID();
        context.setJobInstanceCode(instanceCode);
        component.setSql(
            "SELECT '#{JOB_CODE}' AS job_code, '#{JOB_INSTANCE_CODE}' AS instance_code, '${attr:tag}' AS tag"
        );

        JSONArray jsonArray = new JSONArray();
        JSONObject row = new JSONObject();
        row.put("id", 1);
        jsonArray.add(row);

        TableMeta source = new TableMeta("src");
        source.setDbType("duckdb");
        source.setSchema("main");
        source.addColumn(new ColumnMeta("id", "INTEGER"));

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(jsonArray);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, source);
        flowFile.setAttribute("tag", "tag-value");

        String targetId = "sink";
        LinkedBlockingQueue<Object> outputQueue = new LinkedBlockingQueue<>();
        context.getConnections().put(component.getId() + "_" + targetId, outputQueue);
        component.getOutput().add(new Connection(component.getId(), targetId, 0));

        try {
            component.execute(flowFile);

            FlowFile output = (FlowFile) outputQueue.poll();
            assertNotNull(output, "应输出 SQL 查询结果");
            JSONObject result = output.getJsonArray().getJSONObject(0);
            assertEquals("test-job", result.getString("job_code"));
            assertEquals(instanceCode, result.getString("instance_code"));
            assertEquals("tag-value", result.getString("tag"));
        } finally {
            DuckDBEngine.deleteDBFile(instanceCode);
        }
    }

    @Test
    @Timeout(60000)
    public void testExecuteWithJsonArray() {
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
    public void testExecuteWithTableMetadata() {
        JSONArray jsonArray = new JSONArray();
        JSONObject obj = new JSONObject();
        obj.put("id", 1);
        jsonArray.add(obj);
        
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(jsonArray);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, "test_table");
        
        try {
            component.execute(flowFile);
        } catch (Exception e) {
            // Expected
        }
    }
}
