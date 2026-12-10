package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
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
 * 回归验证：同一 DuckLake 元数据已在数据源连接池挂载时，DuckLakeWrite 仍可正常写入。
 *
 * <p>修复前 DuckLakeWrite 使用任务实例的 DuckDB scratch 库并手工 ATTACH，
 * 同一进程内会与数据源连接池的挂载冲突：
 * {@code Unique file handle conflict: Cannot attach ... already attached}。</p>
 */
class DuckLakeWriteAttachConflictTest {

    @Test
    void writeWhileMetadataIsAlreadyAttachedByDatasourcePool() throws Exception {
        Path base = Files.createTempDirectory("ducklake-write-attach-");
        String meta = base.resolve("meta.ducklake").toString();
        String dataDir = base.resolve("data").toString();
        createLakeTable(meta, dataDir);

        DatasourceInfo datasource = duckLakeDatasource(meta, dataDir);
        String instanceCode = "ducklake-attach-" + UUID.randomUUID();

        // 模拟元数据浏览/查询已经通过数据源连接池挂载了同一个 DuckLake
        try (Connection browsing = DBUtils.getConnection(datasource)) {
            DuckLakeWrite writer = new DuckLakeWrite();
            ExecutionContext context = new ExecutionContext();
            context.setJobInstanceCode(instanceCode);
            context.setJobCode("ducklake-attach");
            writer.setContext(context);
            writer.setTaskLogger(new TaskLogger("ducklake-attach", instanceCode));
            writer.setId("DuckLakeWrite");
            writer.setName("DuckLakeWrite");
            writer.setActiveThreads(new AtomicInteger(1));
            writer.setDatasource(datasource);
            writer.setTable("t");
            writer.setSchema("main");
            writer.setModel("append");
            writer.upstreamFinish = true;

            FlowFile flowFile = new FlowFile();
            JSONObject record = new JSONObject();
            record.put("id", 1L);
            record.put("name", "alice");
            JSONArray rows = new JSONArray();
            rows.add(record);
            flowFile.setJsonArray(rows);

            writer.execute(flowFile);

            assertEquals(1, countRows(datasource), "已有挂载时 DuckLakeWrite 仍应写入成功");
        } finally {
            DBUtils.closePool(DBUtils.resolveDuckLakeJdbcUrl(datasource), null);
        }
    }

    private int countRows(DatasourceInfo datasource) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery("select count(*) from ducklake.main.t")
        ) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private DatasourceInfo duckLakeDatasource(String meta, String dataDir) {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("ducklake");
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
            statement.execute("CREATE TABLE ducklake.main.t (id BIGINT, name VARCHAR)");
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "DuckLake 扩展不可用，跳过测试: " + e.getMessage());
        }
    }
}
