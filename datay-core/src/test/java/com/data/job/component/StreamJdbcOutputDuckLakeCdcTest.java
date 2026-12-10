package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * DuckLake CDC 写入验证：DuckLake 没有主键/唯一约束，UPDATE / DELETE 必须依赖变更前镜像。
 *
 * <p>回归场景：UPDATE 曾退化为 {@code INSERT OR REPLACE}，因目标表无唯一约束而新增一行；
 * DELETE 按全列 {@code = ?} 匹配，遇到 NULL 列时删除不到数据。</p>
 */
class StreamJdbcOutputDuckLakeCdcTest {

    @Test
    void updateReplacesRowInsteadOfInsertingDuplicate() throws Exception {
        DuckLakeFixture fixture = new DuckLakeFixture();
        try {
            fixture.output.execute(flow("INSERT", record(1L, "alice", "10.5000"), null));
            fixture.output.execute(flow("UPDATE", record(1L, "alice2", "11.1100"), record(1L, "alice", "10.5000")));

            assertEquals(1, fixture.countRows(), "UPDATE 应按变更前镜像替换旧行，不能新增重复行");
            assertEquals("alice2", fixture.queryString("select name from ducklake.main.t"));
            assertEquals("11.1100", fixture.queryString("select cast(amount as varchar) from ducklake.main.t"));
        } finally {
            fixture.close();
        }
    }

    @Test
    void deleteMatchesRowsContainingNullColumns() throws Exception {
        DuckLakeFixture fixture = new DuckLakeFixture();
        try {
            JSONObject row = record(2L, null, "20.0000");
            fixture.output.execute(flow("INSERT", row, null));
            assertEquals(1, fixture.countRows());

            fixture.output.execute(flow("DELETE", row, null));
            assertEquals(0, fixture.countRows(), "含 NULL 列的变更前镜像也应能正确删除");
        } finally {
            fixture.close();
        }
    }

    @Test
    void autoCreatedTableUsesUpstreamPrimaryKeyForUpdateAndDelete() throws Exception {
        DuckLakeFixture fixture = new DuckLakeFixture(false);
        try {
            com.data.metadata.TableMeta sourceMeta = sourceTableMeta();
            fixture.output.execute(flowWithMeta("INSERT", record(4L, "dave", "40.0000"), null, sourceMeta));
            assertEquals(1, fixture.countRows());

            fixture.output.execute(flow("UPDATE", record(4L, "dave2", "44.0000"), record(4L, "dave", "40.0000")));
            assertEquals(1, fixture.countRows(), "UPDATE 应按上游主键替换旧行");
            assertEquals("dave2", fixture.queryString("select name from ducklake.main.t"));

            fixture.output.execute(flow("DELETE", record(4L, "dave2", "44.0000"), null));
            assertEquals(0, fixture.countRows(), "DELETE 应按上游主键删除");
        } finally {
            fixture.close();
        }
    }

    private FlowFile flowWithMeta(String eventType, JSONObject row, JSONObject before,
                                  TableMeta sourceMeta) {
        FlowFile flowFile = flow(eventType, row, before);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, sourceMeta);
        return flowFile;
    }

    private TableMeta sourceTableMeta() {
        TableMeta table = new TableMeta("T");
        table.setSchema("DATAY");
        table.setDbType(DBType.ORACLE.name());
        ColumnMeta id = new ColumnMeta("ID", "NUMBER", 10, 10, 0);
        id.setPrimaryKey(true);
        table.columns().add(id);
        table.columns().add(new ColumnMeta("NAME", "VARCHAR2", 100, 0, 0));
        table.columns().add(new ColumnMeta("AMOUNT", "NUMBER", 22, 18, 4));
        return table;
    }

    private FlowFile flow(String eventType, JSONObject row, JSONObject before) {
        JSONObject record = new JSONObject();
        record.putAll(row);
        if (before != null) {
            record.put("__before", new JSONObject(before));
        }
        JSONArray rows = new JSONArray();
        rows.add(record);

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(rows);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, eventType);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, "t");
        flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, "main");
        return flowFile;
    }

    private JSONObject record(long id, String name, String amount) {
        JSONObject record = new JSONObject();
        record.put("ID", id);
        record.put("NAME", name);
        record.put("AMOUNT", amount);
        return record;
    }

    /**
     * 每个用例独立的 DuckLake 元数据/数据目录与本地 DuckDB scratch 库。
     */
    private static final class DuckLakeFixture {

        private final Path base;
        private final DatasourceInfo datasource;
        private final StreamJdbcOutput output;

        private DuckLakeFixture() throws Exception {
            this(true);
        }

        private DuckLakeFixture(boolean createTable) throws Exception {
            base = Files.createTempDirectory("ducklake-cdc-");
            String meta = base.resolve("meta.ducklake").toString();
            String dataDir = base.resolve("data").toString();
            if (createTable) {
                createLakeTable(meta, dataDir);
            }

            datasource = duckLakeDatasource(meta, dataDir);
            String instanceCode = "ducklake-cdc-" + UUID.randomUUID();
            ExecutionContext context = new ExecutionContext();
            context.setJobInstanceCode(instanceCode);
            context.setJobCode("ducklake-cdc");
            output = new StreamJdbcOutput();
            output.setContext(context);
            output.setTaskLogger(new TaskLogger("ducklake-cdc", instanceCode));
            output.setId("sink");
            output.setName("sink");
            output.setActiveThreads(new AtomicInteger(1));
            output.setDatasource(datasource);
            output.setTable("t");
            output.setSchema("main");
            output.setModel("auto");
            output.upstreamFinish = true;
        }

        private int countRows() throws Exception {
            return Integer.parseInt(queryString("select count(*) from ducklake.main.t"));
        }

        private String queryString(String sql) throws Exception {
            try (
                Connection conn = DBUtils.getConnection(datasource);
                Statement statement = conn.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)
            ) {
                return resultSet.next() ? resultSet.getString(1) : null;
            }
        }

        private void close() {
            try {
                DBUtils.closePool(DBUtils.resolveDuckLakeJdbcUrl(datasource), null);
            } catch (Exception ignored) {
            }
        }

        private static void createLakeTable(String meta, String dataDir) {
            try (Connection conn = DriverManager.getConnection("jdbc:duckdb:")) {
                Statement statement = conn.createStatement();
                try {
                    statement.execute("LOAD ducklake");
                } catch (Exception e) {
                    statement.execute("INSTALL ducklake");
                    statement.execute("LOAD ducklake");
                }
                statement.execute("ATTACH 'ducklake:" + meta + "' AS ducklake (data_path '" + dataDir + "')");
                statement.execute("CREATE TABLE ducklake.main.t (id BIGINT, name VARCHAR, amount DECIMAL(18,4))");
            } catch (Exception e) {
                Assumptions.assumeTrue(false, "DuckLake 扩展不可用，跳过测试: " + e.getMessage());
            }
        }

        private static DatasourceInfo duckLakeDatasource(String meta, String dataDir) {
            DatasourceInfo datasource = new DatasourceInfo();
            datasource.setType("DUCKLAKE");
            datasource.setUrl("ducklake:" + meta);
            datasource.setDbschema("main");
            Map<String, String> extraParams = new HashMap<>();
            extraParams.put("s3.data_path", dataDir);
            datasource.setExtraParams(extraParams);
            return datasource;
        }
    }
}
