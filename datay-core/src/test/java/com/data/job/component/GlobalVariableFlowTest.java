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
 * 端到端验证跨节点全局变量：
 * GenerateFlowFile → GlobalVariable → SqlSink，下游节点读取上游节点设置的 token。
 */
class GlobalVariableFlowTest {

    @Test
    @Timeout(60000)
    void globalVariableSetByUpstreamNodeIsAvailableInDownstreamNode() throws Exception {
        String dbFile = "./target/global-variable-flow-" + UUID.randomUUID() + ".duckdb";
        String url = "jdbc:duckdb:" + new File(dbFile).getAbsolutePath();
        try {
            try (Connection conn = DriverManager.getConnection(url); Statement statement = conn.createStatement()) {
                statement.execute("CREATE TABLE global_var_flow (token VARCHAR, access_token VARCHAR)");
            }

            String job = """
                {
                  "units": [
                    {
                      ".id": "gen",
                      ".name": "GenerateFlowFile",
                      "dataFormat": "JSON_OBJECT",
                      "inputData": "{\\"access_token\\":\\"node-token\\"}"
                    },
                    {
                      ".id": "gv",
                      ".name": "GlobalVariable",
                      "variables": [
                        { "name": "token", "value": "${access_token}" }
                      ]
                    },
                    {
                      ".id": "sink",
                      ".name": "SqlSink",
                      "sql": "INSERT INTO global_var_flow (token, access_token) VALUES (${token}, ${access_token})",
                      "sourceId": {
                        "url": "%s",
                        "driver": "org.duckdb.DuckDBDriver",
                        "username": "",
                        "password": "",
                        "dbschema": "main"
                      }
                    }
                  ],
                  "connections": [
                    { "sourceId": "gen", "targetId": "gv", "sourcePort": 0 },
                    { "sourceId": "gv", "targetId": "sink", "sourcePort": 0 }
                  ],
                  "version": "1.0.0"
                }
                """.formatted(url);

            TaskInstance instance = new TaskInstance();
            instance.setId("global-variable-flow");
            instance.setInstanceCode("global-variable-instance-" + UUID.randomUUID());
            instance.setJobCode("global-variable-code");
            instance.setJobName("global-variable-flow");
            new ETLFlowTask(instance, null).runJob(job);

            try (Connection conn = DBUtils.getConnection(url, "", "");
                 Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT token, access_token FROM global_var_flow")) {
                assertTrue(rs.next(), "下游 SqlSink 应写入一行");
                assertEquals("node-token", rs.getString("token"), "下游节点应读取到全局变量 token");
                assertEquals("node-token", rs.getString("access_token"));
            }
        } finally {
            DBUtils.closePool(url, null);
            new File(dbFile).delete();
            new File(dbFile + ".wal").delete();
        }
    }
}
