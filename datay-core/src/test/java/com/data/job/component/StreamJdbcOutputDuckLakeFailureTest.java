package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.metadata.util.DBUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * 复现 StreamJdbcOutput（DuckLake 数据源）写入 NOT NULL 字段失败：
 * 必须抛出异常，不能报告成功，也不能落任何数据。
 */
class StreamJdbcOutputDuckLakeFailureTest {

    @Test
    void notNullFailureIsPropagatedAndNoRowsWritten() throws Exception {
        Path base = Files.createTempDirectory("ducklake-not-null-");
        String meta = base.resolve("meta.ducklake").toString();
        String dataDir = base.resolve("data").toString();
        createLakeTable(meta, dataDir);

        DatasourceInfo datasource = duckLakeDatasource(meta, dataDir);
        String instanceCode = "ducklake-not-null-" + UUID.randomUUID();

        ExecutionContext context = new ExecutionContext();
        context.setJobInstanceCode(instanceCode);
        context.setJobCode("ducklake-not-null");
        StreamJdbcOutput output = new StreamJdbcOutput();
        output.setContext(context);
        output.setTaskLogger(new TaskLogger("ducklake-not-null", instanceCode));
        output.setId("sink");
        output.setName("sink");
        output.setActiveThreads(new AtomicInteger(1));
        output.setDatasource(datasource);
        output.setTable("not_null_target");
        output.setSchema("main");
        output.setModel("append");
        output.upstreamFinish = true;

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(rows(null));

        RuntimeException exception = assertThrows(
            RuntimeException.class,
            () -> output.execute(flowFile),
            "NOT NULL 写入失败必须抛出异常，不能报告成功"
        );
        assertInstanceOf(SQLException.class, exception.getCause(), "应保留 DuckDB 的写入约束异常");
        assertEquals(0, countRows(datasource), "写入失败时不应落任何数据");
    }

    private JSONArray rows(String name) {
        JSONObject record = new JSONObject();
        record.put("id", 1L);
        record.put("name", name);
        JSONArray records = new JSONArray();
        records.add(record);
        return records;
    }

    private DatasourceInfo duckLakeDatasource(String meta, String dataDir) {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("DUCKLAKE");
        datasource.setUrl("ducklake:" + meta);
        datasource.setDbschema("main");
        Map<String, String> extraParams = new HashMap<>();
        extraParams.put("s3.data_path", dataDir);
        datasource.setExtraParams(extraParams);
        return datasource;
    }

    private void createLakeTable(String meta, String dataDir) {
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:")) {
            Statement statement = conn.createStatement();
            try {
                statement.execute("LOAD ducklake");
            } catch (Exception e) {
                statement.execute("INSTALL ducklake");
                statement.execute("LOAD ducklake");
            }
            statement.execute("ATTACH 'ducklake:" + meta + "' AS ducklake (data_path '" + dataDir + "')");
            statement.execute("CREATE TABLE ducklake.main.not_null_target (id BIGINT, name VARCHAR NOT NULL)");
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "DuckLake 扩展不可用，跳过测试: " + e.getMessage());
        }
    }

    private long countRows(DatasourceInfo datasource) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement statement = conn.createStatement();
            ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM ducklake.main.not_null_target")
        ) {
            return resultSet.next() ? resultSet.getLong(1) : -1;
        }
    }
}
