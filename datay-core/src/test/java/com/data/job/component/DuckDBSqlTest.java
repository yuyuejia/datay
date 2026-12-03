package com.data.job.component;

import com.data.job.Component;
import com.data.job.ComponentFactory;
import com.data.job.DuckDBEngine;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class DuckDBSqlTest {

    @Test
    public void testResolveOutputTableDefaults() {
        DuckDBSql component = new DuckDBSql();
        assertEquals("duckdb_query_result", component.resolveOutputTable());
    }

    @Test
    public void testResolveOutputTableUsesConfiguredValue() {
        DuckDBSql component = new DuckDBSql();
        component.setOutputTable("my_result");
        assertEquals("my_result", component.resolveOutputTable());
        assertEquals("my_result", component.getOutputTable());
    }

    @Test
    public void testResolveOutputTableFallsBackWhenBlank() {
        DuckDBSql component = new DuckDBSql();
        component.setOutputTable("   ");
        assertEquals("duckdb_query_result", component.resolveOutputTable());
    }

    @Test
    public void testMaskSensitiveSql() {
        assertEquals("***（包含敏感凭证的 SQL 已隐藏）***", DuckDBSql.maskSensitiveSql("CREATE SECRET s (TYPE s3, SECRET 'abc')"));
        assertEquals("***（包含敏感凭证的 SQL 已隐藏）***", DuckDBSql.maskSensitiveSql("SET s3_secret_access_key='abc'"));
        assertEquals("COPY (SELECT * FROM dc_result) TO 'x.csv' (FORMAT CSV, HEADER);", DuckDBSql.maskSensitiveSql("COPY (SELECT * FROM dc_result) TO 'x.csv' (FORMAT CSV, HEADER);"));
    }

    @Test
    public void testExecuteCopyStatementsToLocalFile(@TempDir Path tempDir) throws Exception {
        String instanceCode = "duckdb-sql-copy-" + System.currentTimeMillis();
        Path output = tempDir.resolve("diff.csv");
        DuckDBSql component = new DuckDBSql();
        ExecutionContext context = new ExecutionContext();
        context.setJobInstanceCode(instanceCode);
        context.setJobCode("test-job");
        component.setContext(context);
        component.setTaskLogger(new TaskLogger("test-job", instanceCode));
        component.setId("export_sql");
        component.setName("DuckDBSql");
        component.setActiveThreads(new AtomicInteger(1));
        component.upstreamFinish = true;
        component.setSql(
            "CREATE TABLE dc_result (diff_type VARCHAR, key__id BIGINT);" +
            "INSERT INTO dc_result VALUES ('VALUE_DIFF', 1);" +
            "COPY (SELECT * FROM dc_result) TO '" + output.toString().replace("'", "''") + "' (FORMAT CSV, HEADER);"
        );
        try {
            component.execute(new FlowFile());
            assertTrue(Files.exists(output));
            assertTrue(Files.readString(output).contains("VALUE_DIFF"));
        } finally {
            DuckDBEngine.deleteDBFile(instanceCode);
        }
    }

    @Test
    public void testSqlSupportsDynamicParameters() throws Exception {
        String instanceCode = "duckdb-sql-param-" + System.currentTimeMillis();
        DuckDBSql component = new DuckDBSql();
        ExecutionContext context = new ExecutionContext();
        context.setJobInstanceCode(instanceCode);
        context.setJobCode("sql-job-code");
        component.setContext(context);
        component.setTaskLogger(new TaskLogger("sql-job-code", instanceCode));
        component.setId("param_sql");
        component.setName("DuckDBSql");
        component.setActiveThreads(new AtomicInteger(1));
        component.upstreamFinish = true;
        component.setSql(
            "CREATE TABLE param_result AS SELECT " +
            "'#{JOB_CODE}' AS job_code, '#{JOB_INSTANCE_CODE}' AS instance_code, '${attr:tag}' AS tag"
        );
        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute("tag", "tag-value");

        try {
            component.execute(flowFile);

            try (
                Connection conn = DuckDBEngine.getInstance().getConnection(instanceCode);
                Statement statement = conn.createStatement();
                ResultSet rs = statement.executeQuery(
                    "SELECT job_code, instance_code, tag FROM main.param_result"
                )
            ) {
                assertTrue(rs.next());
                assertEquals("sql-job-code", rs.getString("job_code"));
                assertEquals(instanceCode, rs.getString("instance_code"));
                assertEquals("tag-value", rs.getString("tag"));
            }
        } finally {
            DuckDBEngine.deleteDBFile(instanceCode);
        }
    }

    @Test
    public void testVarcharLengthPreservedFromUpstreamMetadata() throws Exception {
        String instanceCode = "duckdb-sql-varchar-" + System.currentTimeMillis();
        try {
            try (Connection conn = DuckDBEngine.getInstance().getConnection(instanceCode); Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE src (id INTEGER, name VARCHAR)");
                st.execute("INSERT INTO src VALUES (1, 'alice')");
            }

            DuckDBSql component = new DuckDBSql();
            ExecutionContext context = new ExecutionContext();
            context.setJobInstanceCode(instanceCode);
            context.setJobCode("test-job");
            component.setContext(context);
            component.setTaskLogger(new TaskLogger("test-job", instanceCode));
            component.setId("sql_varchar");
            component.setName("DuckDBSql");
            component.setActiveThreads(new AtomicInteger(1));
            component.setOutputTable("varchar_result");
            component.setSql("SELECT id, name FROM main.src");
            component.getOutput().add(new com.data.job.Connection("sql_varchar", "sink", 0));
            LinkedBlockingQueue<Object> outputQueue = new LinkedBlockingQueue<>();
            context.getConnections().put("sql_varchar_sink", outputQueue);

            TableMeta source = new TableMeta("src");
            source.addColumn(new ColumnMeta("id", "INTEGER"));
            ColumnMeta name = new ColumnMeta("name", "VARCHAR");
            name.setLength(50);
            name.setPrecision(50);
            source.addColumn(name);

            FlowFile metaFile = new FlowFile();
            metaFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, source);
            // 第一次执行仅记录上游元数据（upstreamFinish=false 时不会执行 SQL）
            component.execute(metaFile);

            component.upstreamFinish = true;
            component.execute(new FlowFile());

            FlowFile out = (FlowFile) outputQueue.poll();
            assertNotNull(out, "应输出 SELECT 结果");
            TableMeta outputMeta = (TableMeta) out.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
            assertNotNull(outputMeta);
            ColumnMeta outputName = findColumn(outputMeta, "name");
            assertNotNull(outputName);
            assertEquals(50, outputName.getLength(), "应保留上游 VARCHAR 长度");
        } finally {
            DuckDBEngine.deleteDBFile(instanceCode);
        }
    }

    private ColumnMeta findColumn(TableMeta meta, String name) {
        for (ColumnMeta column : meta.columns()) {
            if (column.getName() != null && column.getName().equalsIgnoreCase(name)) {
                return column;
            }
        }
        return null;
    }

    @Test
    public void testFactoryBindsOutputTable() {
        Map<String, Object> params = new HashMap<>();
        params.put(".id", "sql1");
        params.put(".name", "DuckDBSql");
        params.put("sql", "SELECT 1");
        params.put("outputTable", "configured_result");

        Component component = ComponentFactory.create("DuckDBSql", params);

        assertTrue(component instanceof DuckDBSql);
        assertEquals("configured_result", ((DuckDBSql) component).resolveOutputTable());
    }
}
