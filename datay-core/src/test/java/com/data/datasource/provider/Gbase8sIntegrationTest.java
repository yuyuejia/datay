package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.QueryResult;
import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.job.component.StreamJdbcOutput;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import com.data.metadata.util.DriverStore;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * GBase 8s 端到端集成测试，默认跳过。
 *
 * <p>先用 Docker 启动本地实例（见 {@code datay-core/src/test/docker/gbase8s/README.md}），
 * 再把官方 JDBC 驱动放到 {@code drivers/gbase8s/default/}，通过环境变量开启：
 * <pre>
 * GBASE8S_IT_URL="jdbc:gbasedbt-sqli://127.0.0.1:19088/testdb:GBASEDBTSERVER=gbase01;DB_LOCALE=zh_CN.utf8;CLIENT_LOCALE=zh_CN.utf8" \
 * GBASE8S_IT_USER=gbasedbt \
 * GBASE8S_IT_PASSWORD='GBase123$%' \
 * mvn -pl datay-core test -Dtest=Gbase8sIntegrationTest
 * </pre>
 *
 * <p>覆盖连接、元数据浏览、自动建表、类型映射、参数化查询、BYTE/TEXT 读写，以及
 * GBase 8s 不支持 LOB MERGE 时写入层退化的逐行 UPDATE + INSERT 路径。</p>
 */
class Gbase8sIntegrationTest {

    private static final String SCHEMA = "gbasedbt";
    private static final String CRUD_TABLE = "datay_gbase8s_it";
    private static final String LOB_TABLE = "datay_gbase8s_lob_it";
    private static final String MERGE_TABLE = "datay_gbase8s_merge_it";

    private DatasourceInfo info;

    @BeforeEach
    void setUp() throws Exception {
        String url = System.getenv("GBASE8S_IT_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未设置 GBASE8S_IT_URL，跳过 GBase 8s 集成测试");
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled(DBType.GBASE8S),
            "GBase 8s JDBC 驱动未安装，请先上传 gbasedbtjdbc jar 到 drivers/gbase8s/default/"
        );

        info = new DatasourceInfo();
        info.setType(DBType.GBASE8S.name());
        info.setUrl(url);
        info.setUsername(envOrDefault("GBASE8S_IT_USER", "gbasedbt"));
        info.setPassword(envOrDefault("GBASE8S_IT_PASSWORD", "GBase123$%"));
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
        DataSourceProvider provider = DataSourceProviderFactory.provider("GBASE8S");
        assertNotNull(provider, "GBASE8S Provider 应已注册");
        assertSame(
            provider,
            DataSourceProviderFactory.providerForUrl(info.getUrl()),
            "应按 jdbc:gbasedbt-sqli URL 识别 Provider"
        );

        try (DataSourceConnection connection = DataSourceProviderFactory.connect(info)) {
            assertTrue(connection.testConnection(), "连通性测试应通过");

            List<String> schemas = connection.getSchemas();
            String actualSchema = schemas
                .stream()
                .filter(schema -> SCHEMA.equalsIgnoreCase(schema))
                .findFirst()
                .orElse(null);
            assertNotNull(actualSchema, "schema 列表应包含 " + SCHEMA + "，实际：" + schemas);

            TableMeta source = crudTable();
            TableMeta target = DatabaseConverter.convert(DBType.DUCKDB.name(), DBType.GBASE8S.name(), source);
            target.setDbType(DBType.GBASE8S.name());
            target.setSchema(actualSchema);

            connection.executeUpdate(DatabaseConverter.generateTableDDL(DBType.GBASE8S.name(), target), List.of());
            assertTrue(
                connection.getTables(actualSchema, 200, CRUD_TABLE).stream()
                    .anyMatch(item -> CRUD_TABLE.equalsIgnoreCase(item.getTable())),
                "自动建表后目标表应存在"
            );

            verifyTableMetadata(connection, actualSchema, target);
            executeAppend(target, 1L, "gbase-8s", "GBase 8s 长文本", new byte[] { 1, 2, 3, 4 });
            verifySelect(connection, target, 1L);
            verifyDelete(target, 1L);
            assertEquals(0, countRows(CRUD_TABLE), "DELETE 后目标表应为空");
        }
    }

    @Test
    @Timeout(180000)
    void streamsPlainTableWithMergeUpsert() throws Exception {
        TableMeta source = mergeSourceTable();

        runSink(source, "update", plainRecords(1L, "alpha", new BigDecimal("10.00")));
        assertEquals(1, countRows(MERGE_TABLE), "首次 update 应插入缺失行");
        assertPlainRow(1L, "alpha", new BigDecimal("10.00"));

        runSink(source, "update", plainRecords(1L, "alpha-updated", new BigDecimal("20.00")));
        assertEquals(1, countRows(MERGE_TABLE), "重复主键应通过 MERGE 更新而不是新增");
        assertPlainRow(1L, "alpha-updated", new BigDecimal("20.00"));

        runSink(source, "update", plainRecords(2L, "beta", new BigDecimal("30.00")));
        assertEquals(2, countRows(MERGE_TABLE), "新主键应插入");
        assertPlainRow(2L, "beta", new BigDecimal("30.00"));
    }

    @Test
    @Timeout(240000)
    void streamsLobTableWithUpdateFallback() throws Exception {
        TableMeta source = lobSourceTable();

        runSink(source, "update", lobRecords(1L, "alpha", "text-alpha", new byte[] { 1, 2, 3 }));
        assertEquals(1, countRows(LOB_TABLE), "首次 update 应插入缺失行");
        assertLobRow(1L, "alpha", "text-alpha", new byte[] { 1, 2, 3 });

        runSink(source, "update", lobRecords(1L, "alpha-updated", "text-updated", new byte[] { 4, 5, 6 }));
        assertEquals(1, countRows(LOB_TABLE), "重复主键应更新而不是新增");
        assertLobRow(1L, "alpha-updated", "text-updated", new byte[] { 4, 5, 6 });

        runSink(source, "update", lobRecords(2L, "beta", "text-beta", new byte[] { 7, 8 }));
        assertEquals(2, countRows(LOB_TABLE), "新主键应插入");
        assertLobRow(2L, "beta", "text-beta", new byte[] { 7, 8 });

        FlowFile deleteFlow = new FlowFile();
        deleteFlow.setJsonArray(lobRecords(2L, "beta", "text-beta", new byte[] { 7, 8 }));
        deleteFlow.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, source);
        deleteFlow.setAttribute(FlowFile.ATTRIBUTE_TABLE, LOB_TABLE);
        deleteFlow.setAttribute(FlowFile.ATTRIBUTE_DATABASE, SCHEMA);
        deleteFlow.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "DELETE");
        newSink("auto", source.getTable()).execute(deleteFlow);
        assertEquals(1, countRows(LOB_TABLE), "DELETE 后应剩 1 行");
    }

    // ------------------------------------------------------------------ 校验

    private void verifyTableMetadata(DataSourceConnection connection, String schema, TableMeta table) throws Exception {
        List<String> names = connection.getTables(schema, 200, CRUD_TABLE).stream().map(TableMeta::getTable).toList();
        assertTrue(
            names.stream().anyMatch(name -> CRUD_TABLE.equalsIgnoreCase(name)),
            "表清单应包含 " + CRUD_TABLE + "，实际：" + names
        );

        TableMeta meta = connection.getTableMeta(schema, CRUD_TABLE);
        assertEquals(CRUD_TABLE, meta.getTable().toLowerCase(), "表名应一致");
        assertTrue(findColumn(meta, "id").isPrimaryKey(), "id 应被识别为主键");
        assertEquals("BYTE", baseType(findColumn(meta, "payload")), "二进制列应回读为 BYTE");
        assertEquals("TEXT", baseType(findColumn(meta, "content")), "长文本列应回读为 TEXT");
        assertEquals("LVARCHAR", baseType(findColumn(meta, "note")), "超长字符列应回读为 LVARCHAR");
    }

    private void executeAppend(TableMeta table, long id, String name, String content, byte[] payload)
        throws Exception {
        String insertSql = DatabaseConverter.generateWriteSQL(DBType.GBASE8S.name(), table, "append");
        try (Connection jdbc = jdbc(); PreparedStatement statement = jdbc.prepareStatement(insertSql)) {
            for (int i = 0; i < table.columns().size(); i++) {
                ColumnMeta column = table.columns().get(i);
                Object value = switch (column.getName()) {
                    case "id" -> id;
                    case "name" -> name;
                    case "amount" -> new BigDecimal("12345.6789");
                    case "active" -> true;
                    case "created_at" -> LocalDateTime.of(2026, 12, 14, 10, 30, 45);
                    case "content" -> content;
                    case "payload" -> payload;
                    case "note" -> "note-" + id;
                    default -> null;
                };
                DatabaseConverter.bindParameter(DBType.GBASE8S.name(), statement, i + 1, column, value);
            }
            assertEquals(1, statement.executeUpdate(), "INSERT 应影响 1 行");
        }
    }

    private void verifySelect(DataSourceConnection connection, TableMeta table, long id) throws Exception {
        QueryResult result = connection.executeQuery(
            "SELECT FIRST 5 id, name, amount, active, content, note FROM " +
                qualified(table.getTable()) +
                " WHERE id = ?",
            List.of(id),
            10
        );
        assertEquals(1, result.getRows().size(), "按主键查询应返回 1 行");
        Map<String, Object> row = result.getRows().get(0);
        assertEquals("gbase-8s", row.get("name"));
        assertEquals(0, new BigDecimal("12345.6789").compareTo((BigDecimal) row.get("amount")));
        assertEquals(Boolean.TRUE, row.get("active"));
        assertEquals("GBase 8s 长文本", row.get("content"));
        assertEquals("note-" + id, row.get("note"));

        try (
            Connection jdbc = jdbc();
            PreparedStatement statement = jdbc.prepareStatement(
                "SELECT payload FROM " + qualified(table.getTable()) + " WHERE id = ?"
            )
        ) {
            statement.setLong(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                assertTrue(rs.next(), "按主键查询 BYTE 列应返回 1 行");
                assertArrayEquals(new byte[] { 1, 2, 3, 4 }, rs.getBytes(1), "BYTE 列内容应一致");
            }
        }
    }

    private void verifyDelete(TableMeta table, long id) throws Exception {
        String deleteSql = DatabaseConverter.generateWriteSQL(DBType.GBASE8S.name(), table, "delete");
        try (Connection jdbc = jdbc(); PreparedStatement statement = jdbc.prepareStatement(deleteSql)) {
            DatabaseConverter.bindParameter(
                DBType.GBASE8S.name(),
                statement,
                1,
                findColumn(table, "id"),
                id
            );
            assertEquals(1, statement.executeUpdate(), "DELETE 应影响 1 行");
        }
    }

    private void assertLobRow(long id, String name, String content, byte[] payload) throws Exception {
        try (
            Connection jdbc = jdbc();
            PreparedStatement statement = jdbc.prepareStatement(
                "SELECT name, content, payload FROM " + qualified(LOB_TABLE) + " WHERE id = ?"
            )
        ) {
            statement.setLong(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                assertTrue(rs.next(), "应查询到主键 " + id + " 的行");
                assertEquals(name, rs.getString(1), "name 应一致");
                assertEquals(content, rs.getString(2), "TEXT 内容应一致");
                assertArrayEquals(payload, rs.getBytes(3), "BYTE 内容应一致");
            }
        }
    }

    private void assertPlainRow(long id, String name, BigDecimal amount) throws Exception {
        try (
            Connection jdbc = jdbc();
            PreparedStatement statement = jdbc.prepareStatement(
                "SELECT name, amount FROM " + qualified(MERGE_TABLE) + " WHERE id = ?"
            )
        ) {
            statement.setLong(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                assertTrue(rs.next(), "应查询到主键 " + id + " 的行");
                assertEquals(name, rs.getString(1), "name 应一致");
                assertEquals(0, amount.compareTo(rs.getBigDecimal(2)), "amount 应一致");
            }
        }
    }

    // ------------------------------------------------------------------ ETL Sink

    private void runSink(TableMeta sourceMeta, String model, JSONArray records) {
        newSink(model, sourceMeta.getTable()).execute(flow(sourceMeta, records));
    }

    private StreamJdbcOutput newSink(String model, String sourceTable) {
        StreamJdbcOutput sink = new StreamJdbcOutput();
        sink.setId("gbase8s-it-sink");
        sink.setName("Gbase8sIT");
        sink.setActiveThreads(new AtomicInteger(1));
        sink.setTaskLogger(new TaskLogger("gbase8s-it", "gbase8s-it-instance"));
        sink.setDatasource(info);
        sink.setSchema(SCHEMA);
        sink.setTable(sourceTable);
        sink.setModel(model);
        return sink;
    }

    private static FlowFile flow(TableMeta sourceMeta, JSONArray records) {
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(records);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, sourceMeta);
        flowFile.setAttribute(FlowFile.ATTRIBUTE_TABLE, sourceMeta.getTable());
        flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, SCHEMA);
        return flowFile;
    }

    // ------------------------------------------------------------------ 表与数据

    private TableMeta crudTable() {
        TableMeta table = new TableMeta(CRUD_TABLE);
        table.setDbType(DBType.DUCKDB.name());
        table.setSchema(SCHEMA);
        ColumnMeta id = column("id", "BIGINT", false, true);
        ColumnMeta name = column("name", "VARCHAR", false, false);
        name.setLength(100);
        ColumnMeta amount = column("amount", "DECIMAL", true, false);
        amount.setPrecision(18);
        amount.setScale(4);
        ColumnMeta active = column("active", "BOOLEAN", true, false);
        ColumnMeta createdAt = column("created_at", "TIMESTAMP", true, false);
        ColumnMeta content = column("content", "TEXT", true, false);
        ColumnMeta payload = column("payload", "BINARY", true, false);
        ColumnMeta note = column("note", "VARCHAR", true, false);
        note.setLength(1000);
        table.addColumn(id);
        table.addColumn(name);
        table.addColumn(amount);
        table.addColumn(active);
        table.addColumn(createdAt);
        table.addColumn(content);
        table.addColumn(payload);
        table.addColumn(note);
        return table;
    }

    private TableMeta lobSourceTable() {
        TableMeta table = new TableMeta(LOB_TABLE);
        table.setDbType(DBType.DUCKDB.name());
        table.setSchema(SCHEMA);
        ColumnMeta id = column("id", "BIGINT", false, true);
        ColumnMeta name = column("name", "VARCHAR", false, false);
        name.setLength(100);
        ColumnMeta content = column("content", "TEXT", true, false);
        ColumnMeta payload = column("payload", "BINARY", true, false);
        table.addColumn(id);
        table.addColumn(name);
        table.addColumn(content);
        table.addColumn(payload);
        return table;
    }

    private TableMeta mergeSourceTable() {
        TableMeta table = new TableMeta(MERGE_TABLE);
        table.setDbType(DBType.DUCKDB.name());
        table.setSchema(SCHEMA);
        ColumnMeta id = column("id", "BIGINT", false, true);
        ColumnMeta name = column("name", "VARCHAR", false, false);
        name.setLength(100);
        ColumnMeta amount = column("amount", "DECIMAL", true, false);
        amount.setPrecision(18);
        amount.setScale(4);
        table.addColumn(id);
        table.addColumn(name);
        table.addColumn(amount);
        return table;
    }

    private static JSONArray lobRecords(long id, String name, String content, byte[] payload) {
        JSONObject record = new JSONObject();
        record.put("id", id);
        record.put("name", name);
        record.put("content", content);
        record.put("payload", payload);
        JSONArray array = new JSONArray();
        array.add(record);
        return array;
    }

    private static JSONArray plainRecords(long id, String name, BigDecimal amount) {
        JSONObject record = new JSONObject();
        record.put("id", id);
        record.put("name", name);
        record.put("amount", amount);
        JSONArray array = new JSONArray();
        array.add(record);
        return array;
    }

    private static ColumnMeta column(String name, String type, boolean nullable, boolean primaryKey) {
        ColumnMeta column = new ColumnMeta(name, type);
        column.setNullable(nullable);
        column.setPrimaryKey(primaryKey);
        return column;
    }

    private static String baseType(ColumnMeta column) {
        return DatabaseConverter.stripTypeParameters(column.getType().toUpperCase()).trim();
    }

    private static ColumnMeta findColumn(TableMeta table, String name) {
        return table
            .columns()
            .stream()
            .filter(column -> name.equalsIgnoreCase(column.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("未找到字段：" + name + "，实际：" + table.columns()));
    }

    private Connection jdbc() throws Exception {
        return DBUtils.getConnection(info);
    }

    private int countRows(String table) throws Exception {
        try (
            Connection connection = jdbc();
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
            statement.execute("DROP TABLE IF EXISTS " + qualified(LOB_TABLE));
            statement.execute("DROP TABLE IF EXISTS " + qualified(MERGE_TABLE));
        } catch (Exception ignored) {
            // 容器未启动时不阻断测试跳过逻辑
        }
    }

    private static String qualified(String table) {
        return SCHEMA + "." + table;
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
