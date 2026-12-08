package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.QueryResult;
import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import com.data.metadata.util.DriverStore;
import com.data.status.StatusStorageStrategy;
import java.io.File;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Apache Hive 端到端集成测试，默认跳过。
 *
 * <p>先启动本地 HiveServer2（例如 {@code apache/hive:4.0.1}），上传
 * {@code hive-jdbc-4.0.1-standalone.jar} 到 {@code drivers/hive/default/}，并准备测试库表，
 * 再通过环境变量开启：
 * <pre>
 * HIVE_IT_URL='jdbc:hive2://127.0.0.1:10000/datay_hive_it' \
 * HIVE_IT_USER=hive \
 * HIVE_IT_PASSWORD=hive \
 * mvn -pl datay-core test -Dtest=HiveIntegrationTest
 * </pre>
 *
 * <p>覆盖连接、库表元数据、参数化查询，以及 Hive → DuckDB 的 ETL 读取链路。</p>
 */
class HiveIntegrationTest {

    private static final String SCHEMA = "datay_hive_it";
    private static final String FLOW_TABLE = "flow_src";

    private DatasourceInfo info;

    @BeforeEach
    void setUp() {
        String url = System.getenv("HIVE_IT_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未设置 HIVE_IT_URL，跳过 Hive 集成测试");
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled(DBType.HIVE),
            "Hive JDBC 驱动未安装，请先上传 hive-jdbc jar 到 drivers/hive/default/"
        );

        info = new DatasourceInfo();
        info.setType(DBType.HIVE.name());
        info.setUrl(url);
        info.setUsername(envOrDefault("HIVE_IT_USER", "hive"));
        info.setPassword(envOrDefault("HIVE_IT_PASSWORD", "hive"));
        info.setDbschema(SCHEMA);
    }

    @AfterEach
    void tearDown() {
        if (info != null) {
            DBUtils.closePool(info.getUrl(), info.getUsername());
        }
    }

    @Test
    @Timeout(300000)
    void connectsBrowsesMetadataAndQueries() throws Exception {
        DataSourceProvider provider = DataSourceProviderFactory.provider("HIVE");
        assertNotNull(provider, "HIVE Provider 应已注册");
        assertSame(provider, DataSourceProviderFactory.providerForUrl(info.getUrl()), "应按 hive2 URL 识别 Provider");

        try (DataSourceConnection connection = DataSourceProviderFactory.connect(info)) {
            assertTrue(connection.testConnection(), "连通性测试应通过");

            List<String> schemas = connection.getSchemas();
            String actualSchema = schemas
                .stream()
                .filter(schema -> SCHEMA.equalsIgnoreCase(schema))
                .findFirst()
                .orElse(null);
            assertNotNull(actualSchema, "database 列表应包含 " + SCHEMA + "，实际：" + schemas);

            List<TableMeta> tables = connection.getTables(actualSchema, 200, FLOW_TABLE);
            assertTrue(
                tables.stream().anyMatch(table -> FLOW_TABLE.equalsIgnoreCase(table.getTable())),
                "表清单应包含 " + FLOW_TABLE + "，实际：" + tables
            );

            TableMeta meta = connection.getTableMeta(actualSchema, FLOW_TABLE);
            assertEquals(FLOW_TABLE, meta.getTable());
            assertEquals(DBType.HIVE.name(), meta.getDbType());
            assertFalse(meta.columns().isEmpty(), "字段元数据不应为空");
            assertEquals(12, findColumn(meta, "amount").getPrecision(), "DECIMAL(12,2) 精度应回读");
            assertEquals(2, findColumn(meta, "amount").getScale(), "DECIMAL(12,2) 小数位应回读");

            QueryResult count = connection.executeQuery(
                "SELECT COUNT(*) AS cnt FROM " + qualified(FLOW_TABLE),
                null,
                10
            );
            assertEquals(20, ((Number) count.getRows().get(0).get("cnt")).intValue());

            QueryResult all = connection.executeQuery(
                "SELECT id, name, amount, active, created_at FROM " + qualified(FLOW_TABLE),
                null,
                100
            );
            assertEquals(20, all.getRows().size(), "全表查询应返回 20 行");

            QueryResult row = connection.executeQuery(
                "SELECT id, name, amount, active FROM " + qualified(FLOW_TABLE) + " WHERE id = ?",
                List.of(7),
                10
            );
            assertEquals(1, row.getRows().size(), "按 id 过滤应返回 1 行");
            Map<String, Object> actual = row.getRows().get(0);
            assertEquals(7, ((Number) actual.get("id")).intValue());
            assertEquals("row-7", actual.get("name"));
            assertEquals(0, new BigDecimal("10.50").compareTo((BigDecimal) actual.get("amount")));
        }
    }

    @Test
    @Timeout(300000)
    void streamJdbcInputReadsHiveToDuckDB() throws Exception {
        File duckDbFile = new File("target/hive-etl-" + System.nanoTime() + ".duckdb");
        String duckDbUrl = "jdbc:duckdb:" + duckDbFile.getAbsolutePath();

        ETLFlowTask task = newTask(new InMemoryStatusStorage(), "hive-etl-" + System.nanoTime());
        task.runJob(flowJobJson(duckDbUrl));

        try (
            Connection conn = DBUtils.getConnection(duckDbUrl, "", "");
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT COUNT(*), COUNT(DISTINCT id), MIN(id), MAX(id), SUM(id),"
                    + " SUM(CAST(amount AS DECIMAL(12,2))) FROM main." + FLOW_TABLE
            )
        ) {
            assertTrue(rs.next(), "DuckDB 目标表应存在");
            assertEquals(20, rs.getInt(1), "ETL 同步后行数应一致");
            assertEquals(20, rs.getInt(2), "ETL 同步后 id 不应重复");
            assertEquals(1, rs.getInt(3));
            assertEquals(20, rs.getInt(4));
            assertEquals(210L, rs.getLong(5), "id 累计和应完整");
            assertEquals(0, rs.getBigDecimal(6).compareTo(new BigDecimal("315.00")), "amount 累计和应完整");
        } finally {
            DBUtils.closePool(duckDbUrl, "");
            if (duckDbFile.exists()) {
                duckDbFile.delete();
            }
        }
    }

    private String flowJobJson(String duckDbUrl) {
        // Hive JDBC 不支持批量写入；这里改用 JDBC 读取测试库中预置的 20 行数据。
        return "{\n" +
            "  \"units\": [\n" +
            "    {\".id\":\"n1\",\".name\":\"StreamJdbcInput\",\"schema\":\"" + SCHEMA + "\",\"table\":\"" + FLOW_TABLE + "\"," +
            "     \"parallelism\":\"1\"," +
            "     \"sourceId\":{\"type\":\"HIVE\",\"url\":\"" + info.getUrl() + "\",\"driver\":\"" +
            DBType.HIVE.getDriverClassName() + "\",\"username\":\"" + info.getUsername() + "\",\"password\":\"" +
            info.getPassword() + "\",\"dbschema\":\"" + SCHEMA + "\"}},\n" +
            "    {\".id\":\"n2\",\".name\":\"StreamJdbcOutput\",\"schema\":\"main\",\"model\":\"overwrite\"," +
            "     \"sourceId\":{\"type\":\"DUCKDB\",\"url\":\"" + duckDbUrl + "\",\"driver\":\"org.duckdb.DuckDBDriver\"," +
            "\"username\":\"\",\"password\":\"\",\"dbschema\":\"main\"}}\n" +
            "  ],\n" +
            "  \"connections\": [\n" +
            "    {\"sourceId\":\"n1\",\"targetId\":\"n2\",\"sourcePort\":0}\n" +
            "  ]\n" +
            "}";
    }

    private ETLFlowTask newTask(StatusStorageStrategy statusStorage, String jobCode) {
        ETLFlowTask task = new ETLFlowTask();
        task.getContext().setJobCode(jobCode);
        task.setStatusStorageStrategy(statusStorage);
        return task;
    }

    private static class InMemoryStatusStorage implements StatusStorageStrategy {

        private final Map<String, Map<String, Object>> store = new HashMap<>();

        @Override
        public synchronized boolean saveStatus(Map<String, Object> status, String jobCode) {
            store.put(jobCode, new HashMap<>(status));
            return true;
        }

        @Override
        public synchronized Map<String, Object> loadStatus(String jobCode) {
            Map<String, Object> status = store.get(jobCode);
            return status == null ? null : new HashMap<>(status);
        }

        @Override
        public synchronized boolean deleteStatus(String jobCode) {
            store.remove(jobCode);
            return true;
        }

        @Override
        public synchronized List<String> listJobCodes() {
            return new ArrayList<>(store.keySet());
        }

        @Override
        public String getStrategyName() {
            return "InMemory";
        }
    }

    private static String qualified(String table) {
        return "`" + SCHEMA + "`.`" + table + "`";
    }

    private static ColumnMeta findColumn(TableMeta table, String name) {
        return table
            .columns()
            .stream()
            .filter(column -> name.equalsIgnoreCase(column.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("未找到字段：" + name + "，实际：" + table.columns()));
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}