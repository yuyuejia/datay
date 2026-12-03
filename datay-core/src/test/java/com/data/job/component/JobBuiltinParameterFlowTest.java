package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import com.data.metadata.util.DBUtils;
import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 端到端验证任务内置参数：GenerateFlowFile → SqlSink，值来自 ExecutionContext。
 */
class JobBuiltinParameterFlowTest {

    @Test
    @Timeout(60000)
    void jobBuiltinParametersResolveInTaskFlow() throws Exception {
        String dbFile = "./target/job-builtin-" + UUID.randomUUID() + ".duckdb";
        String url = "jdbc:duckdb:" + new File(dbFile).getAbsolutePath();
        try {
            try (Connection conn = DriverManager.getConnection(url); Statement statement = conn.createStatement()) {
                statement.execute("CREATE TABLE job_context (job_code VARCHAR, instance_code VARCHAR)");
            }

            String job = "{\n" +
                "  \"units\": [\n" +
                "    {\".id\":\"gen\",\".name\":\"GenerateFlowFile\",\"dataFormat\":\"JSON_OBJECT\"," +
                "\"inputData\":\"{\\\"job\\\":\\\"#{JOB_CODE}\\\",\\\"instance\\\":\\\"#{JOB_INSTANCE_CODE}\\\"}\"},\n" +
                "    {\".id\":\"sink\",\".name\":\"SqlSink\",\"sql\":" +
                "\"INSERT INTO job_context (job_code, instance_code) VALUES (${job}, ${instance})\"," +
                "\"sourceId\":{\"url\":\"" + url + "\",\"driver\":\"org.duckdb.DuckDBDriver\"," +
                "\"username\":\"\",\"password\":\"\",\"dbschema\":\"main\"}}\n" +
                "  ],\n" +
                "  \"connections\": [{\"sourceId\":\"gen\",\"targetId\":\"sink\",\"sourcePort\":0}],\n" +
                "  \"version\": \"1.0.0\"\n" +
                "}";

            TaskInstance instance = new TaskInstance();
            instance.setId("job-builtin-flow");
            instance.setInstanceCode("job-builtin-instance-" + UUID.randomUUID());
            instance.setJobCode("job-builtin-code");
            instance.setJobName("job-builtin-flow");
            new ETLFlowTask(instance, null).runJob(job);

            try (Connection conn = DBUtils.getConnection(url, "", ""); Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT job_code, instance_code FROM job_context")) {
                assertTrue(rs.next(), "SqlSink 应写入一行");
                assertEquals("job-builtin-code", rs.getString("job_code"));
                assertEquals(instance.getInstanceCode(), rs.getString("instance_code"));
            }
        } finally {
            DBUtils.closePool(url, null);
            new File(dbFile).delete();
            new File(dbFile + ".wal").delete();
        }
    }
}
