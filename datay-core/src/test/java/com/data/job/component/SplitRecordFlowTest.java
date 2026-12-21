package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import com.data.metadata.util.DBUtils;
import java.io.File;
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
 * 端到端验证 SplitRecord 在真实 ETL 流程中的拆分能力。
 *
 * <p>通过 GenerateFlowFile 产生真实 FlowFile，经 SplitRecord 拆分后交给下游组件处理，
 * 最终写入 DuckDB 并校验每条记录的数据、序号与总数。</p>
 */
class SplitRecordFlowTest {

    @Test
    @Timeout(60000)
    void splitsMultilineTextInRealFlow() throws Exception {
        String dbFile = "./target/split-record-text-" + UUID.randomUUID() + ".duckdb";
        String url = "jdbc:duckdb:" + new File(dbFile).getAbsolutePath();
        try {
            try (Connection conn = DriverManager.getConnection(url); Statement statement = conn.createStatement()) {
                statement.execute("CREATE TABLE split_text (line VARCHAR, record_index BIGINT, record_total BIGINT)");
            }

            String job = """
                {
                  "units": [
                    {
                      ".id": "gen",
                      ".name": "GenerateFlowFile",
                      "dataFormat": "TEXT",
                      "inputData": "line-1\\nline-2\\nline-3"
                    },
                    {
                      ".id": "split",
                      ".name": "SplitRecord",
                      "recordSeparator": "\\\\n",
                      "trim": false,
                      "skipEmpty": true
                    },
                    {
                      ".id": "convert",
                      ".name": "DataFormatConvert",
                      "sourceFormat": "TEXT",
                      "hasHeader": false,
                      "columnNames": "line"
                    },
                    {
                      ".id": "sink",
                      ".name": "SqlSink",
                      "sql": "INSERT INTO split_text (line, record_index, record_total) VALUES (${line}, ${attr:_recordIndex}, ${attr:_recordTotal})",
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
                    { "sourceId": "split", "targetId": "convert", "sourcePort": 0 },
                    { "sourceId": "convert", "targetId": "sink", "sourcePort": 0 }
                  ],
                  "version": "1.0.0"
                }
                """.formatted(url);

            runJob(job);

            try (Connection conn = DBUtils.getConnection(url, "", "");
                 Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery(
                     "SELECT line, record_index, record_total FROM split_text ORDER BY record_index")) {
                List<String> lines = new ArrayList<>();
                List<Long> indexes = new ArrayList<>();
                List<Long> totals = new ArrayList<>();
                while (rs.next()) {
                    lines.add(rs.getString("line"));
                    indexes.add(rs.getLong("record_index"));
                    totals.add(rs.getLong("record_total"));
                }
                assertEquals(List.of("line-1", "line-2", "line-3"), lines);
                assertEquals(List.of(0L, 1L, 2L), indexes);
                assertEquals(List.of(3L, 3L, 3L), totals);
            }
        } finally {
            DBUtils.closePool(url, null);
            new File(dbFile).delete();
            new File(dbFile + ".wal").delete();
        }
    }

    @Test
    @Timeout(60000)
    void splitsCsvWithHeaderInRealFlow() throws Exception {
        String dbFile = "./target/split-record-csv-" + UUID.randomUUID() + ".duckdb";
        String url = "jdbc:duckdb:" + new File(dbFile).getAbsolutePath();
        try {
            try (Connection conn = DriverManager.getConnection(url); Statement statement = conn.createStatement()) {
                statement.execute(
                    "CREATE TABLE split_csv (id VARCHAR, name VARCHAR, record_index BIGINT, record_total BIGINT)"
                );
            }

            String job = """
                {
                  "units": [
                    {
                      ".id": "gen",
                      ".name": "GenerateFlowFile",
                      "dataFormat": "CSV",
                      "hasHeader": true,
                      "delimiter": ",",
                      "inputData": "id,name\\n1,alice\\n2,bob"
                    },
                    {
                      ".id": "split",
                      ".name": "SplitRecord",
                      "hasHeader": true
                    },
                    {
                      ".id": "convert",
                      ".name": "DataFormatConvert",
                      "sourceFormat": "CSV",
                      "hasHeader": true
                    },
                    {
                      ".id": "sink",
                      ".name": "SqlSink",
                      "sql": "INSERT INTO split_csv (id, name, record_index, record_total) VALUES (${id}, ${name}, ${attr:_recordIndex}, ${attr:_recordTotal})",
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
                    { "sourceId": "split", "targetId": "convert", "sourcePort": 0 },
                    { "sourceId": "convert", "targetId": "sink", "sourcePort": 0 }
                  ],
                  "version": "1.0.0"
                }
                """.formatted(url);

            runJob(job);

            try (Connection conn = DBUtils.getConnection(url, "", "");
                 Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery(
                     "SELECT id, name, record_index, record_total FROM split_csv ORDER BY record_index")) {
                List<String> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(
                        rs.getString("id") + "|" + rs.getString("name") + "|" +
                        rs.getLong("record_index") + "|" + rs.getLong("record_total")
                    );
                }
                assertEquals(List.of("1|alice|0|2", "2|bob|1|2"), rows);
            }
        } finally {
            DBUtils.closePool(url, null);
            new File(dbFile).delete();
            new File(dbFile + ".wal").delete();
        }
    }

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
    void batchesMultilineTextInRealFlow() throws Exception {
        String dbFile = "./target/split-record-batch-" + UUID.randomUUID() + ".duckdb";
        String url = "jdbc:duckdb:" + new File(dbFile).getAbsolutePath();
        try {
            try (Connection conn = DriverManager.getConnection(url); Statement statement = conn.createStatement()) {
                statement.execute(
                    "CREATE TABLE split_batch (line VARCHAR, record_index BIGINT, record_total BIGINT, record_count BIGINT)"
                );
            }

            String job = """
                {
                  "units": [
                    {
                      ".id": "gen",
                      ".name": "GenerateFlowFile",
                      "dataFormat": "TEXT",
                      "inputData": "line-1\\nline-2\\nline-3\\nline-4\\nline-5"
                    },
                    {
                      ".id": "split",
                      ".name": "SplitRecord",
                      "batchSize": 2
                    },
                    {
                      ".id": "convert",
                      ".name": "DataFormatConvert",
                      "sourceFormat": "TEXT",
                      "hasHeader": false,
                      "columnNames": "line"
                    },
                    {
                      ".id": "sink",
                      ".name": "SqlSink",
                      "sql": "INSERT INTO split_batch (line, record_index, record_total, record_count) VALUES (${line}, ${attr:_recordIndex}, ${attr:_recordTotal}, ${attr:_recordCount})",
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
                    { "sourceId": "split", "targetId": "convert", "sourcePort": 0 },
                    { "sourceId": "convert", "targetId": "sink", "sourcePort": 0 }
                  ],
                  "version": "1.0.0"
                }
                """.formatted(url);

            runJob(job);

            try (Connection conn = DBUtils.getConnection(url, "", "");
                 Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery(
                     "SELECT line, record_index, record_total, record_count FROM split_batch ORDER BY line")) {
                List<String> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(
                        rs.getString("line") + "|" + rs.getLong("record_index") + "|" +
                        rs.getLong("record_total") + "|" + rs.getLong("record_count")
                    );
                }
                assertEquals(
                    List.of(
                        "line-1|0|5|2",
                        "line-2|0|5|2",
                        "line-3|2|5|2",
                        "line-4|2|5|2",
                        "line-5|4|5|1"
                    ),
                    rows
                );
            }
        } finally {
            DBUtils.closePool(url, null);
            new File(dbFile).delete();
            new File(dbFile + ".wal").delete();
        }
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
