package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.Component;
import com.data.job.ComponentFactory;
import com.data.job.DatasourceInfo;
import com.data.metadata.TableMeta;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * StreamJdbcInput 每批行数配置测试。
 */
class StreamJdbcInputBatchSizeTest extends ComponentTestBase {

    @TempDir
    Path tempDir;

    private DatasourceInfo datasource;
    private CapturingInput component;

    @BeforeEach
    void setUp() throws Exception {
        String url = "jdbc:duckdb:" + tempDir.resolve("stream-jdbc-batch.duckdb");
        seedDatabase(url);

        datasource = new DatasourceInfo();
        datasource.setUrl(url);
        datasource.setDriver("org.duckdb.DuckDBDriver");
        datasource.setDbschema("main");
        datasource.setType("DUCKDB");

        component = new CapturingInput();
        initComponent(component, "stream_jdbc_input", "StreamJdbcInput");
        component.setDatasource(datasource);
        component.setSchema("main");
        component.setTable("batch_rows");
    }

    @Test
    void splitsResultAccordingToConfiguredBatchSize() {
        component.setBatchSize(2);

        component.execute(createStartFlowFile());

        assertEquals(List.of(2, 2, 1), component.batchSizes, "5 行按每批 2 行拆分应得到 2、2、1 三个批次");
    }

    @Test
    void defaultBatchSizeKeepsSingleBatch() {
        component.execute(createStartFlowFile());

        assertEquals(List.of(5), component.batchSizes, "默认每批 10000 行，5 行结果应只产生一个批次");
    }

    @Test
    void setterNormalizesInvalidBatchSize() {
        component.setBatchSize(0);
        assertEquals(1, component.getBatchSize());

        component.setBatchSize("3");
        assertEquals(3, component.getBatchSize());

        component.setBatchSize(" ");
        assertEquals(3, component.getBatchSize());

        component.setBatchSize("abc");
        assertEquals(10000, component.getBatchSize());
    }

    @Test
    void legacyPartitionBatchSizeIsAccepted() {
        component.setMaxRowsPerPartition("4");

        assertEquals(4, component.getBatchSize(), "旧配置 maxRowsPerPartition 应兼容为每批行数");
        assertEquals(4, component.getMaxRowsPerPartition());
    }

    @Test
    void factoryBindsBatchSizeAndLegacyAlias() {
        Map<String, Object> params = new HashMap<>();
        params.put(".id", "factory-stream-jdbc-input");
        params.put(".name", "StreamJdbcInput");
        params.put("batchSize", 2);

        Component numeric = ComponentFactory.create("StreamJdbcInput", params);
        assertEquals(2, ((StreamJdbcInput) numeric).getBatchSize());

        params.put("batchSize", "3");
        Component textual = ComponentFactory.create("StreamJdbcInput", params);
        assertEquals(3, ((StreamJdbcInput) textual).getBatchSize());

        params.remove("batchSize");
        params.put("maxRowsPerPartition", "4");
        Component legacy = ComponentFactory.create("StreamJdbcInput", params);
        assertEquals(4, ((StreamJdbcInput) legacy).getBatchSize());
    }

    private static void seedDatabase(String url) throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        try (java.sql.Connection connection = DriverManager.getConnection(url);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE batch_rows (id INT, name VARCHAR)");
            statement.execute("INSERT INTO batch_rows VALUES (1, 'a'), (2, 'b'), (3, 'c'), (4, 'd'), (5, 'e')");
        }
    }

    private static class CapturingInput extends StreamJdbcInput {

        private final List<Integer> batchSizes = new ArrayList<>();

        @Override
        protected void emitBatch(List<JSONObject> batchRecords, TableMeta srcTable) {
            batchSizes.add(batchRecords.size());
        }
    }
}
