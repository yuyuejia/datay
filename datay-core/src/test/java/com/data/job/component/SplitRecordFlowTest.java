package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import com.data.job.TaskLogger;
import com.data.metadata.util.DBUtils;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 端到端验证 SplitRecord 在真实 ETL 流程中的 JSON_ARRAY 拆分能力。
 *
 * <p>通过 GenerateFlowFile 产生真实 JSON_ARRAY FlowFile，经 SplitRecord 拆分或分批后
 * 交给下游组件处理，最终写入 DuckDB 并校验每条记录的数据、序号与总数。</p>
 */
class SplitRecordFlowTest {

    @Test
    @Timeout(60000)
    void splitsJsonArrayInRealFlow() throws Exception {
        String dbFile = "./target/split-record-json-" + UUID.randomUUID() + ".duckdb";
        String url = "jdbc:duckdb:" + new File(dbFile).getAbsolutePath();
        try {
            try (Connection conn = DriverManager.getConnection(url); Statement statement = conn.createStatement()) {
                statement.execute(
                    "CREATE TABLE split_json (id BIGINT, name VARCHAR, record_index BIGINT, record_total BIGINT)"
                );
            }

            String job = """
                {
                  "units": [
                    {
                      ".id": "gen",
                      ".name": "GenerateFlowFile",
                      "dataFormat": "JSON_ARRAY",
                      "inputData": "[{\\"id\\":1,\\"name\\":\\"alice\\"},{\\"id\\":2,\\"name\\":\\"bob\\"},{\\"id\\":3,\\"name\\":\\"carol\\"}]"
                    },
                    {
                      ".id": "split",
                      ".name": "SplitRecord"
                    },
                    {
                      ".id": "sink",
                      ".name": "SqlSink",
                      "sql": "INSERT INTO split_json (id, name, record_index, record_total) VALUES (${id}, ${name}, ${attr:_recordIndex}, ${attr:_recordTotal})",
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
                    { "sourceId": "gen", "targetId": "split", "sourcePort": 0 },
                    { "sourceId": "split", "targetId": "sink", "sourcePort": 0 }
                  ],
                  "version": "1.0.0"
                }
                """.formatted(url);

            runJob(job);

            try (Connection conn = DBUtils.getConnection(url, "", "");
                 Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery(
                     "SELECT id, name, record_index, record_total FROM split_json ORDER BY record_index")) {
                List<String> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(
                        rs.getLong("id") + "|" + rs.getString("name") + "|" +
                        rs.getLong("record_index") + "|" + rs.getLong("record_total")
                    );
                }
                assertEquals(
                    List.of("1|alice|0|3", "2|bob|1|3", "3|carol|2|3"),
                    rows
                );
                assertFalse(rs.next());
            }
        } finally {
            DBUtils.closePool(url, null);
            new File(dbFile).delete();
            new File(dbFile + ".wal").delete();
        }
    }

    @Test
    @Timeout(60000)
    void batchesJsonArrayInRealFlow() throws Exception {
        String dbFile = "./target/split-record-json-batch-" + UUID.randomUUID() + ".duckdb";
        String url = "jdbc:duckdb:" + new File(dbFile).getAbsolutePath();
        try {
            try (Connection conn = DriverManager.getConnection(url); Statement statement = conn.createStatement()) {
                statement.execute(
                    "CREATE TABLE split_json_batch (id BIGINT, record_index BIGINT, record_total BIGINT, record_count BIGINT)"
                );
            }

            String job = """
                {
                  "units": [
                    {
                      ".id": "gen",
                      ".name": "GenerateFlowFile",
                      "dataFormat": "JSON_ARRAY",
                      "inputData": "[{\\"id\\":1},{\\"id\\":2},{\\"id\\":3},{\\"id\\":4},{\\"id\\":5}]"
                    },
                    {
                      ".id": "split",
                      ".name": "SplitRecord",
                      "batchSize": 2
                    },
                    {
                      ".id": "sink",
                      ".name": "SqlSink",
                      "sql": "INSERT INTO split_json_batch (id, record_index, record_total, record_count) VALUES (${id}, ${attr:_recordIndex}, ${attr:_recordTotal}, ${attr:_recordCount})",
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
                    { "sourceId": "gen", "targetId": "split", "sourcePort": 0 },
                    { "sourceId": "split", "targetId": "sink", "sourcePort": 0 }
                  ],
                  "version": "1.0.0"
                }
                """.formatted(url);

            runJob(job);

            try (Connection conn = DBUtils.getConnection(url, "", "");
                 Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery(
                     "SELECT id, record_index, record_total, record_count FROM split_json_batch ORDER BY id")) {
                List<String> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(
                        rs.getLong("id") + "|" + rs.getLong("record_index") + "|" +
                        rs.getLong("record_total") + "|" + rs.getLong("record_count")
                    );
                }
                assertEquals(
                    List.of("1|0|5|2", "2|0|5|2", "3|2|5|2", "4|2|5|2", "5|4|5|1"),
                    rows
                );
            }
        } finally {
            DBUtils.closePool(url, null);
            new File(dbFile).delete();
            new File(dbFile + ".wal").delete();
        }
    }

    @Test
    @Timeout(60000)
    void passesThroughNonJsonArrayInRealFlow() throws Exception {
        String jobCode = "split-record-pass-" + UUID.randomUUID();
        String instanceCode = "instance-" + UUID.randomUUID();
        Path logFile = Path.of(
            System.getProperty("user.dir"),
            "log",
            jobCode,
            instanceCode + TaskLogger.LOG_FILE_SUFFIX
        );
        TaskLogger logger = new TaskLogger(jobCode, instanceCode);
        try {
            String job = """
                {
                  "units": [
                    {
                      ".id": "gen",
                      ".name": "GenerateFlowFile",
                      "dataFormat": "TEXT",
                      "inputData": "line-1\\nline-2"
                    },
                    {
                      ".id": "split",
                      ".name": "SplitRecord",
                      "batchSize": 10
                    },
                    {
                      ".id": "log",
                      ".name": "LogFlowFile",
                      "logDataContent": true
                    }
                  ],
                  "connections": [
                    { "sourceId": "gen", "targetId": "split", "sourcePort": 0 },
                    { "sourceId": "split", "targetId": "log", "sourcePort": 0 }
                  ],
                  "version": "1.0.0"
                }
                """;
            TaskInstance instance = new TaskInstance();
            instance.setId("split-record-pass-flow");
            instance.setInstanceCode(instanceCode);
            instance.setJobCode(jobCode);
            instance.setJobName("split-record-pass-flow");
            new ETLFlowTask(instance, logger).runJob(job);
            logger.flush();

            String logs = Files.readString(logFile);
            assertEquals(1, countOccurrences(logs, "接收到FlowFile:"));
            assertTrue(logs.contains("数据内容: line-1\nline-2"), logs);
            assertTrue(logs.contains("仅支持 JSON_ARRAY，当前数据格式 TEXT，原样透传"), logs);
        } finally {
            logger.closeLogFile();
            Files.deleteIfExists(logFile);
            try {
                Files.deleteIfExists(logFile.getParent());
            } catch (Exception ignored) {
                // 目录可能非空，忽略清理失败
            }
        }
    }

    private static int countOccurrences(String text, String target) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(target, index)) >= 0) {
            count++;
            index += target.length();
        }
        return count;
    }

    private static void runJob(String job) throws Exception {
        TaskInstance instance = new TaskInstance();
        instance.setId("split-record-flow");
        instance.setInstanceCode("split-record-instance-" + UUID.randomUUID());
        instance.setJobCode("split-record-flow");
        instance.setJobName("split-record-flow");
        new ETLFlowTask(instance, null).runJob(job);
    }
}
