package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.QueryResult;
import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.job.component.StreamJdbcOutput;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import com.data.metadata.util.DriverStore;
import com.data.status.StatusStorageStrategy;
import java.io.File;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Vertica 端到端集成测试，默认跳过。
 *
 * <p>先启动本地 Vertica 实例（见 {@code datay-core/src/test/docker/vertica/README.md}），
 * 并上传 vertica-jdbc 驱动到 {@code drivers/vertica/default/}，再通过环境变量开启：
 * <pre>
 * VERTICA_IT_URL=jdbc:vertica://127.0.0.1:5433/VMart \
 * VERTICA_IT_USER=dbadmin \
 * VERTICA_IT_PASSWORD=Datay123456 \
 * mvn -pl datay-core test -Dtest=VerticaIntegrationTest
 * </pre>
 *
 * <p>覆盖连接、元数据浏览、自动建表、参数化查询、ETL 写入（append/overwrite/delete）
 * 以及 Vertica → DuckDB 的完整 ETL 同步链路。</p>
 */
class VerticaIntegrationTest {

    private static final String SCHEMA = "public";
    private static final String CRUD_TABLE = "datay_vertica_it";
    private static final String ETL_TABLE = "datay_vertica_etl_it";
    private static final String FLOW_TABLE = "datay_vertica_flow_it";

    private DatasourceInfo info;

    @BeforeEach
    void setUp() throws Exception {
        String url = System.getenv("VERTICA_IT_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未设置 VERTICA_IT_URL，跳过 Vertica 集成测试");
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled(DBType.VERTICA),
            "Vertica JDBC 驱动未安装，请先上传 vertica-jdbc jar 到 drivers/vertica/default/"
        );

        info = new DatasourceInfo();
        info.setType(DBType.VERTICA.name());
        info.setUrl(url);
        info.setUsername(envOrDefault("VERTICA_IT_USER", "dbadmin"));
        info.setPassword(envOrDefault("VERTICA_IT_PASSWORD", "Datay123456"));
        info.setDbschema(SCHEMA);

        cleanup();
    }

    @AfterEach
    void tearDown() {
        if (info != null) {
            cleanup();
            DBUtils.closePool(info.getUrl(), info.getUsername());
        }
    }

    @Test
    @Timeout(180000)
    void connectsBrowsesMetadataAndExecutesCrud() throws Exception {
        DataSourceProvider provider = DataSourceProviderFactory.provider("VERTICA");
        assertNotNull(provider, "VERTICA Provider 应已注册");
        assertSame(provider, DataSourceProviderFactory.providerForUrl(info.getUrl()), "应按 vertica URL 识别 Provider");

        try (DataSourceConnection connection = DataSourceProviderFactory.connect(info)) {
            assertTrue(connection.testConnection(), "连通性测试应通过");

            List<String> schemas = connection.getSchemas();
            String actualSchema = schemas
                .stream()
                .filter(schema -> SCHEMA.equalsIgnoreCase(schema))
                .findFirst()
                .orElse(null);
            assertNotNull(actualSchema, "schema 列表应包含 public，实际：" + schemas);

            TableMeta table = crudTable();
            connection.executeUpdate(DatabaseConverter.generateTableDDL(DBType.VERTICA.name(), table), List.of());
            assertTrue(
                connection.getTables(actualSchema, 200, CRUD_TABLE).stream()
                    .anyMatch(item -> CRUD_TABLE.equalsIgnoreCase(item.getTable())),
                "自动建表后目标表应存在"
            );

            verifyTableMetadata(connection, actualSchema, table);
            verifyInsert(connection, table);
            verifySelectWithParameters(connection, table);
            verifyDelete(connection, table);
        }
    }

    @Test
    @Timeout(120000)
    void rejectsUpsertBecauseVerticaHasNoOnConflict() {
        TableMeta table = crudTable();
        UnsupportedOperationException exception = assertThrows(
            UnsupportedOperationException.class,
            () -> DatabaseConverter.generateWriteSQL(DBType.VERTICA.name(), table, "update"),
            "Vertica 不支持 ON CONFLICT，update 模式应明确拒绝"
        );
        assertTrue(exception.getMessage().contains("UPSERT"));
        assertInstanceOf(
            UnsupportedOperationException.class,
            exception
        );
    }

    @Test
    @Timeout(180000)
    void streamJdbcOutputCreatesTableAndWritesRecords() throws Exception {
        TableMeta sourceMeta = sourceTableMeta();

        // append：目标表不存在时自动建表并写入
        runSink(sourceMeta, "append", records(
            record(1, "alpha", "12.50", true, "2026-11-20 10:00:00"),
            record(2, "beta", "20.00", false, "2026-11-20 11:00:00")
        ));
        assertEquals(2, countRows(ETL_TABLE), "append 后应写入 2 行");

        // overwrite：TRUNCATE 后写入新一批数据
        runSink(sourceMeta, "overwrite", records(
            record(5, "epsilon", "5.00", true, "2026-11-21 10:00:00")
        ));
        assertEquals(1, countRows(ETL_TABLE), "overwrite 后应只剩 1 行");

        // auto + DELETE 事件：按主键删除
        FlowFile deleteFlow = new FlowFile();
        deleteFlow.setJsonArray(records(record(5, "epsilon", "5.00", true, "2026-11-21 10:00:00")));
        deleteFlow.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, sourceMeta);
        deleteFlow.setAttribute(FlowFile.ATTRIBUTE_TABLE, sourceMeta.getTable());
        deleteFlow.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "DELETE");
        StreamJdbcOutput deleteSink = newStreamJdbcOutput("auto");
        deleteSink.execute(deleteFlow);

        assertEquals(0, countRows(ETL_TABLE), "DELETE 后目标表应为空");
    }

    @Test
    @Timeout(180000)
    void createsWideTableForCommonTypes() throws Exception {
        String tableName = "datay_vertica_types_it";
        TableMeta table = new TableMeta(tableName, new ArrayList<>());
        table.setSchema(SCHEMA);
        table.addColumn(column("id", "INTEGER", false, true));
        table.addColumn(column("c_smallint", "SMALLINT", true, false));
        table.addColumn(column("c_bigint", "BIGINT", true, false));
        ColumnMeta numeric = column("c_numeric", "NUMERIC", true, false);
        numeric.setPrecision(18);
        numeric.setScale(4);
        table.addColumn(numeric);
        table.addColumn(column("c_double", "DOUBLE PRECISION", true, false));
        ColumnMeta varchar = column("c_varchar", "VARCHAR", true, false);
        varchar.setLength(128);
        table.addColumn(varchar);
        table.addColumn(column("c_text", "TEXT", true, false));
        table.addColumn(column("c_boolean", "BOOLEAN", true, false));
        table.addColumn(column("c_date", "DATE", true, false));
        table.addColumn(column("c_timestamp", "TIMESTAMP", true, false));

        try (
            DataSourceConnection connection = DataSourceProviderFactory.connect(info);
            Connection jdbc = jdbc()
        ) {
            connection.executeUpdate(DatabaseConverter.generateTableDDL(DBType.VERTICA.name(), table), List.of());

            String insertSql = DatabaseConverter.generateWriteSQL(DBType.VERTICA.name(), table, "append");
            try (PreparedStatement statement = jdbc.prepareStatement(insertSql)) {
                for (int i = 0; i < table.columns().size(); i++) {
                    ColumnMeta column = table.columns().get(i);
                    Object value = switch (column.getName()) {
                        case "id" -> 1;
                        case "c_smallint" -> (short) 7;
                        case "c_bigint" -> 1234567890123L;
                        case "c_numeric" -> new BigDecimal("12345.6789");
                        case "c_double" -> 3.1415926d;
                        case "c_varchar" -> "Vertica 集成测试";
                        case "c_text" -> "LONG VARCHAR 长文本内容";
                        case "c_boolean" -> true;
                        case "c_date" -> java.time.LocalDate.of(2026, 11, 20);
                        case "c_timestamp" -> LocalDateTime.of(2026, 11, 20, 12, 34, 56);
                        default -> null;
                    };
                    DatabaseConverter.bindParameter(DBType.VERTICA.name(), statement, i + 1, column, value);
                }
                statement.executeUpdate();
            }

            try (
                Statement statement = jdbc.createStatement();
                ResultSet rs = statement.executeQuery(
                    "SELECT c_smallint, c_bigint, c_numeric, c_double, c_varchar, c_text, c_boolean, c_date, c_timestamp"
                        + " FROM " + qualified(tableName) + " WHERE id = 1"
                )
            ) {
                assertTrue(rs.next(), "宽表应写入 1 行");
                assertEquals(7, rs.getInt("c_smallint"));
                assertEquals(1234567890123L, rs.getLong("c_bigint"));
                assertEquals("12345.6789", rs.getBigDecimal("c_numeric").toPlainString());
                assertEquals(3.1415926d, rs.getDouble("c_double"), 1e-9);
                assertEquals("Vertica 集成测试", rs.getString("c_varchar"));
                assertEquals("LONG VARCHAR 长文本内容", rs.getString("c_text"));
                assertTrue(rs.getBoolean("c_boolean"));
                assertEquals("2026-11-20", rs.getDate("c_date").toString());
                assertTrue(rs.getTimestamp("c_timestamp").toString().startsWith("2026-11-20 12:34:56"));
            }
        }
    }

    @Test
    @Timeout(240000)
    void streamJdbcInputSyncsVerticaToDuckDB() throws Exception {
        prepareFlowSource();
        File duckDbFile = new File("target/vertica-etl-" + System.nanoTime() + ".duckdb");
        String duckDbUrl = "jdbc:duckdb:" + duckDbFile.getAbsolutePath();

        String job = flowJobJson(duckDbUrl);
        ETLFlowTask task = newTask(new InMemoryStatusStorage(), "vertica-etl-" + System.nanoTime());
        task.runJob(job);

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
            assertEquals(20, rs.getInt(2), "ETL 同步后主键不应重复");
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

    // ------------------------------------------------------------------ 元数据与 CRUD 校验

    private void verifyTableMetadata(DataSourceConnection connection, String schema, TableMeta table) throws Exception {
        List<TableMeta> tables = connection.getTables(schema, 200, table.getTable());
        List<String> names = tables.stream().map(TableMeta::getTable).toList();
        assertTrue(
            names.stream().anyMatch(name -> table.getTable().equalsIgnoreCase(name)),
            "表清单应包含 " + table.getTable() + "，实际：" + names
        );

        TableMeta meta = connection.getTableMeta(schema, table.getTable());
        assertEquals(table.getTable(), meta.getTable(), "表名应一致");
        ColumnMeta id = findColumn(meta, "id");
        assertTrue(id.isPrimaryKey(), "id 应被识别为主键");
        ColumnMeta amount = findColumn(meta, "amount");
        assertEquals(12, amount.getPrecision(), "NUMERIC 精度应回读为 12");
        assertEquals(2, amount.getScale(), "NUMERIC 小数位应回读为 2");

        TableMeta detail = connection.getTableDetail(schema, table.getTable());
        assertEquals("Vertica 集成测试表", detail.getComment(), "表注释应回读");
        assertFalse(detail.columns().isEmpty(), "字段元数据不应为空");
    }

    private void verifyInsert(DataSourceConnection connection, TableMeta table) throws Exception {
        executeAppend(connection, table, 1, "alpha", new BigDecimal("10.25"), true, LocalDateTime.of(2026, 11, 20, 8, 0, 0));
        executeAppend(connection, table, 2, "beta", new BigDecimal("20.50"), false, LocalDateTime.of(2026, 11, 20, 9, 0, 0));
        assertEquals(2, countRows(CRUD_TABLE), "append 后应写入 2 行");
    }

    private void verifySelectWithParameters(DataSourceConnection connection, TableMeta table) throws Exception {
        QueryResult result = connection.executeQuery(
            "SELECT id, name, amount FROM " + qualified(table.getTable()) + " WHERE id = ?",
            List.of(1),
            10
        );
        assertEquals(1, result.getRows().size(), "按主键查询应返回 1 行");
        Map<String, Object> row = result.getRows().get(0);
        assertEquals("alpha", row.get("name"));
    }

    private void verifyDelete(DataSourceConnection connection, TableMeta table) throws Exception {
        String deleteSql = DatabaseConverter.generateWriteSQL(DBType.VERTICA.name(), table, "delete");
        try (Connection jdbc = jdbc(); PreparedStatement statement = jdbc.prepareStatement(deleteSql)) {
            DatabaseConverter.bindParameter(DBType.VERTICA.name(), statement, 1, findColumn(table, "id"), 2);
            assertEquals(1, statement.executeUpdate(), "DELETE 应影响 1 行");
        }
        assertEquals(1, countRows(CRUD_TABLE), "DELETE 后应剩 1 行");
    }

    // ------------------------------------------------------------------ ETL Sink

    private void runSink(TableMeta sourceMeta, String model, JSONArray records) {
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(records);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, sourceMeta);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, sourceMeta.getTable());
        flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, SCHEMA);

        StreamJdbcOutput sink = newStreamJdbcOutput(model);
        sink.execute(flowFile);
    }

    private StreamJdbcOutput newStreamJdbcOutput(String model) {
        StreamJdbcOutput sink = new StreamJdbcOutput();
        sink.setId("vertica-it-sink");
        sink.setName("VerticaIT");
        sink.setActiveThreads(new AtomicInteger(1));
        sink.setTaskLogger(new TaskLogger("vertica-it", "vertica-it-instance"));
        sink.setDatasource(info);
        sink.setSchema(SCHEMA);
        sink.setTable(ETL_TABLE);
        sink.setModel(model);
        return sink;
    }

    // ------------------------------------------------------------------ ETL Source → DuckDB

    private void prepareFlowSource() throws SQLException {
        try (Connection jdbc = jdbc(); Statement statement = jdbc.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + qualified(FLOW_TABLE));
            statement.execute(
                "CREATE TABLE " + qualified(FLOW_TABLE)
                    + " (id INTEGER PRIMARY KEY, name VARCHAR(64), amount NUMERIC(12,2))"
            );
        }
        try (
            Connection jdbc = jdbc();
            PreparedStatement statement = jdbc.prepareStatement(
                "INSERT INTO " + qualified(FLOW_TABLE) + " (id, name, amount) VALUES (?, ?, ?)"
            )
        ) {
            for (int i = 1; i <= 20; i++) {
                statement.setInt(1, i);
                statement.setString(2, "row-" + i);
                statement.setBigDecimal(3, BigDecimal.valueOf(i).multiply(new BigDecimal("1.50")));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private String flowJobJson(String duckDbUrl) {
        return "{\n" +
            "  \"units\": [\n" +
            "    {\".id\":\"n1\",\".name\":\"StreamJdbcInput\",\"schema\":\"" + SCHEMA + "\",\"table\":\"" + FLOW_TABLE + "\"," +
            "     \"parallelism\":\"1\"," +
            "     \"sourceId\":{\"type\":\"VERTICA\",\"url\":\"" + info.getUrl() + "\",\"driver\":\"" +
            DBType.VERTICA.getDriverClassName() + "\",\"username\":\"" + info.getUsername() + "\",\"password\":\"" +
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

    // ------------------------------------------------------------------ 表与数据工具

    private TableMeta crudTable() {
        TableMeta table = new TableMeta(CRUD_TABLE);
        table.setSchema(SCHEMA);
        table.setComment("Vertica 集成测试表");
        ColumnMeta id = column("id", "INTEGER", false, true);
        id.setComment("主键");
        ColumnMeta name = column("name", "VARCHAR", false, false);
        name.setLength(100);
        name.setComment("名称");
        ColumnMeta amount = column("amount", "NUMERIC", true, false);
        amount.setPrecision(12);
        amount.setScale(2);
        ColumnMeta active = column("active", "BOOLEAN", true, false);
        ColumnMeta createdAt = column("created_at", "TIMESTAMP", true, false);
        table.addColumn(id);
        table.addColumn(name);
        table.addColumn(amount);
        table.addColumn(active);
        table.addColumn(createdAt);
        return table;
    }

    private TableMeta sourceTableMeta() {
        TableMeta table = new TableMeta(ETL_TABLE);
        table.setDbType(DBType.DUCKDB.name());
        table.setSchema(SCHEMA);
        ColumnMeta id = column("id", "INTEGER", false, true);
        ColumnMeta name = column("name", "VARCHAR", false, false);
        name.setLength(100);
        ColumnMeta amount = column("amount", "DECIMAL", true, false);
        amount.setPrecision(12);
        amount.setScale(2);
        ColumnMeta active = column("active", "BOOLEAN", true, false);
        ColumnMeta createdAt = column("created_at", "TIMESTAMP", true, false);
        table.addColumn(id);
        table.addColumn(name);
        table.addColumn(amount);
        table.addColumn(active);
        table.addColumn(createdAt);
        return table;
    }

    private static JSONObject record(int id, String name, String amount, boolean active, String createdAt) {
        JSONObject record = new JSONObject();
        record.put("id", id);
        record.put("name", name);
        record.put("amount", amount);
        record.put("active", active);
        record.put("created_at", createdAt);
        return record;
    }

    private static JSONArray records(JSONObject... records) {
        JSONArray array = new JSONArray();
        for (JSONObject record : records) {
            array.add(record);
        }
        return array;
    }

    private static ColumnMeta column(String name, String type, boolean nullable, boolean primaryKey) {
        ColumnMeta column = new ColumnMeta(name, type);
        column.setNullable(nullable);
        column.setPrimaryKey(primaryKey);
        return column;
    }

    private void executeAppend(
        DataSourceConnection connection,
        TableMeta table,
        int id,
        String name,
        BigDecimal amount,
        boolean active,
        LocalDateTime createdAt
    ) throws Exception {
        String insertSql = DatabaseConverter.generateWriteSQL(DBType.VERTICA.name(), table, "append");
        try (Connection jdbc = jdbc(); PreparedStatement statement = jdbc.prepareStatement(insertSql)) {
            bindCrudValues(statement, id, name, amount, active, createdAt);
            statement.executeUpdate();
        }
    }

    private Connection jdbc() throws SQLException {
        return DBUtils.getConnection(info);
    }

    private static void bindCrudValues(
        PreparedStatement statement,
        int id,
        String name,
        BigDecimal amount,
        boolean active,
        LocalDateTime createdAt
    ) throws SQLException {
        DatabaseConverter.bindParameter(DBType.VERTICA.name(), statement, 1, new ColumnMeta("id", "INTEGER"), id);
        DatabaseConverter.bindParameter(DBType.VERTICA.name(), statement, 2, new ColumnMeta("name", "VARCHAR"), name);
        DatabaseConverter.bindParameter(DBType.VERTICA.name(), statement, 3, new ColumnMeta("amount", "NUMERIC"), amount);
        DatabaseConverter.bindParameter(DBType.VERTICA.name(), statement, 4, new ColumnMeta("active", "BOOLEAN"), active);
        DatabaseConverter.bindParameter(
            DBType.VERTICA.name(),
            statement,
            5,
            new ColumnMeta("created_at", "TIMESTAMP"),
            createdAt
        );
    }

    private int countRows(String table) throws SQLException {
        try (
            Connection connection = DBUtils.getConnection(info);
            Statement statement = connection.createStatement();
            ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + qualified(table))
        ) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private void cleanup() {
        if (info == null) {
            return;
        }
        try (Connection connection = DBUtils.getConnection(info); Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + qualified(CRUD_TABLE));
            statement.execute("DROP TABLE IF EXISTS " + qualified(ETL_TABLE));
            statement.execute("DROP TABLE IF EXISTS " + qualified("datay_vertica_types_it"));
            statement.execute("DROP TABLE IF EXISTS " + qualified(FLOW_TABLE));
        } catch (Exception ignored) {
            // 容器未启动时不阻断测试跳过逻辑
        }
    }

    private static String qualified(String table) {
        return SCHEMA + "." + table;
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
