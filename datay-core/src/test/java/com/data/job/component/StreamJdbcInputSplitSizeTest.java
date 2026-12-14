package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.Component;
import com.data.job.ComponentFactory;
import com.data.job.DatasourceInfo;
import com.data.metadata.TableMeta;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * StreamJdbcInput splitSize 分区查询测试。
 */
class StreamJdbcInputSplitSizeTest extends ComponentTestBase {

    @TempDir
    Path tempDir;

    private DatasourceInfo datasource;
    private CapturingInput input;

    @BeforeEach
    void setUp() {
        datasource = new DatasourceInfo();
        datasource.setType("DUCKDB");
        datasource.setUrl("jdbc:duckdb:" + tempDir.resolve("stream-jdbc-split.duckdb"));
        datasource.setDbschema("main");

        input = new CapturingInput();
        initComponent(input, "stream-jdbc-split", "StreamJdbcInput");
        input.setDatasource(datasource);
        input.setSchema("main");
    }

    @Test
    void defaultSplitSizeKeepsSmallTableAsSingleQuery() throws Exception {
        String table = "split_default";
        createTable(table, true, 5);
        input.setTable(table);

        input.execute(createStartFlowFile());

        assertEquals(100000, input.getSplitSize(), "splitSize 默认值应为 100000");
        assertEquals(1, input.queries.size(), "小表不需要拆分，应只执行一次整表查询");
        assertEquals(ids(1, 5), input.ids);
    }

    @Test
    void singleThreadExecutesAllPartitionsSequentially() throws Exception {
        String table = "split_single_thread";
        createTable(table, true, 10);
        input.setTable(table);
        input.setSplitSize(3);

        input.execute(createStartFlowFile());

        assertEquals(4, input.queries.size(), "10 行按 splitSize=3 应切成 4 个分区");
        assertEquals(10, input.ids.size());
        assertEquals(new HashSet<>(input.ids).size(), input.ids.size(), "主键不应重复");
        assertTrue(input.queries.stream().allMatch(sql -> sql.contains("id >=")),
            "所有查询都应包含主键区间条件");
    }

    @Test
    void noPrimaryKeyUsesSingleWholeTablePartition() throws Exception {
        String table = "split_no_pk";
        createTable(table, false, 10);
        input.setTable(table);
        input.setSplitSize(1);

        input.execute(createStartFlowFile());

        assertEquals(1, input.queries.size(), "没有主键时整表作为一个分区，只执行一次查询");
        assertEquals(10, input.ids.size());
        assertEquals(new HashSet<>(input.ids).size(), input.ids.size());
    }

    @Test
    void whereConditionIsUsedWhenCountingPartitions() throws Exception {
        String table = "split_where";
        createTable(table, true, 10);
        input.setTable(table);
        input.setWhere("id <= 3");
        input.setSplitSize(1);

        input.execute(createStartFlowFile());

        assertEquals(List.of(1, 2, 3), input.ids);
        assertEquals(3, input.queries.size(), "统计分区数时应叠加 where 条件：3 行按 splitSize=1 应生成 3 个分区");
        assertTrue(input.queries.stream().allMatch(sql -> sql.contains("id <= 3")),
            "分区 SQL 应保留 where 条件");
    }

    @Test
    void incrementalConditionIsUsedWhenCountingPartitions() throws Exception {
        String table = "split_incr";
        createTable(table, true, 10);
        input.setTable(table);
        input.setIncrColumn("id");
        input.setLastIncrValue(table, 7L);
        input.setSplitSize(1);

        input.execute(createStartFlowFile());

        assertEquals(List.of(8, 9, 10), input.ids);
        assertEquals(3, input.queries.size(), "统计分区数时应叠加增量条件：3 行按 splitSize=1 应生成 3 个分区");
        assertTrue(input.queries.stream().allMatch(sql -> sql.contains("id > 7")),
            "分区 SQL 应保留增量条件");
    }

    @Test
    void configuredPartitionColumnIsUsedForSplitting() throws Exception {
        String table = "split_configured_column";
        createTableWithScore(table, true, 10);
        input.setTable(table);
        input.setPartitionColumn("score");
        input.setSplitSize(3);

        input.execute(createStartFlowFile());

        assertEquals(10, input.ids.size());
        assertEquals(4, input.queries.size(), "10 行按 splitSize=3 应切成 4 个分区");
        assertTrue(input.queries.stream().allMatch(sql -> sql.contains("score >=")),
            "应使用配置字段 score 分区: " + input.queries);
    }

    @Test
    void partitionColumnJsonConfigSelectsColumnPerTable() throws Exception {
        String table = "split_configured_json";
        createTableWithScore(table, true, 10);
        input.setTable(table);
        input.setPartitionColumn("{\"" + table + "\":\"score\"}");
        input.setSplitSize(3);

        input.execute(createStartFlowFile());

        assertEquals(10, input.ids.size());
        assertEquals(4, input.queries.size());
        assertTrue(input.queries.stream().allMatch(sql -> sql.contains("score >=")),
            "JSON 配置应解析出表对应的分区字段: " + input.queries);
    }

    @Test
    void componentFactoryBindsNestedPartitionColumnFromJobJson() {
        JSONObject unit = JSONObject.parseObject(
            "{\".name\":\"StreamJdbcInput\",\"partitionColumn\":{\"orders\":\"PART_NUM\"}}");

        StreamJdbcInput created = (StreamJdbcInput) ComponentFactory.create("StreamJdbcInput", unit);

        assertNotNull(created.getPartitionColumn(), "嵌套 partitionColumn 对象应绑定为 JSON 字符串");
        assertTrue(created.getPartitionColumn().contains("PART_NUM"),
            "绑定后的 partitionColumn 应包含配置字段: " + created.getPartitionColumn());
    }

    @Test
    void nullPartitionColumnValuesGetDedicatedPartition() throws Exception {
        String table = "split_configured_null";
        createTableWithNullableScore(table, 10);
        input.setTable(table);
        input.setPartitionColumn("score");
        input.setSplitSize(2);

        input.execute(createStartFlowFile());

        assertEquals(10, input.ids.size(), "NULL 分区字段的行也必须被读取");
        assertEquals(new HashSet<>(input.ids).size(), input.ids.size(), "主键不应重复");
        assertTrue(input.queries.stream().anyMatch(sql -> sql.contains("score IS NULL")),
            "存在 NULL 分区字段值时应生成 NULL 分区: " + input.queries);
    }

    @Test
    void missingConfiguredPartitionColumnFallsBackToPrimaryKey() throws Exception {
        String table = "split_configured_missing";
        createTable(table, true, 10);
        input.setTable(table);
        input.setPartitionColumn("not_exists");
        input.setSplitSize(3);

        input.execute(createStartFlowFile());

        assertEquals(10, input.ids.size());
        assertEquals(4, input.queries.size());
        assertTrue(input.queries.stream().allMatch(sql -> sql.contains("id >=")),
            "配置字段不存在时应回退主键分区: " + input.queries);
        assertTrue(input.queries.stream().noneMatch(sql -> sql.contains("not_exists")));
    }

    @Test
    void invalidSplitSizeFallsBackToDefault() {
        input.setSplitSize(0);
        assertEquals(100000, input.getSplitSize());

        input.setSplitSize("abc");
        assertEquals(100000, input.getSplitSize());

        input.setSplitSize("7");
        assertEquals(7, input.getSplitSize());

        input.setSplitSize(" ");
        assertEquals(7, input.getSplitSize(), "空白字符串应保持原值");
    }

    @Test
    void factoryBindsSplitSize() {
        Map<String, Object> params = new HashMap<>();
        params.put(".id", "factory-split-input");
        params.put(".name", "StreamJdbcInput");
        params.put("splitSize", 5);

        Component numeric = ComponentFactory.create("StreamJdbcInput", params);
        assertEquals(5, ((StreamJdbcInput) numeric).getSplitSize());

        params.put("splitSize", "7");
        Component textual = ComponentFactory.create("StreamJdbcInput", params);
        assertEquals(7, ((StreamJdbcInput) textual).getSplitSize());

        params.remove("splitSize");
        Component fallback = ComponentFactory.create("StreamJdbcInput", params);
        assertEquals(100000, ((StreamJdbcInput) fallback).getSplitSize());
    }

    private void createTable(String table, boolean withPrimaryKey, int rows) throws SQLException {
        try (Connection conn = DriverManager.getConnection(datasource.getUrl());
             Statement statement = conn.createStatement()) {
            statement.execute("CREATE TABLE main." + table + " (id INT"
                + (withPrimaryKey ? " PRIMARY KEY" : "") + ", name VARCHAR)");
        }
        try (Connection conn = DriverManager.getConnection(datasource.getUrl());
             PreparedStatement statement = conn.prepareStatement(
                 "INSERT INTO main." + table + " (id, name) VALUES (?, ?)")) {
            for (int i = 1; i <= rows; i++) {
                statement.setInt(1, i);
                statement.setString(2, "row-" + i);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void createTableWithScore(String table, boolean withPrimaryKey, int rows) throws SQLException {
        try (Connection conn = DriverManager.getConnection(datasource.getUrl());
             Statement statement = conn.createStatement()) {
            statement.execute("CREATE TABLE main." + table + " (id INT"
                + (withPrimaryKey ? " PRIMARY KEY" : "") + ", score INT, name VARCHAR)");
        }
        try (Connection conn = DriverManager.getConnection(datasource.getUrl());
             PreparedStatement statement = conn.prepareStatement(
                 "INSERT INTO main." + table + " (id, score, name) VALUES (?, ?, ?)")) {
            for (int i = 1; i <= rows; i++) {
                statement.setInt(1, i);
                statement.setInt(2, i);
                statement.setString(3, "row-" + i);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    /**
     * score 列每 3 行留一条 NULL，用于验证 NULL 分区不会漏读数据。
     */
    private void createTableWithNullableScore(String table, int rows) throws SQLException {
        try (Connection conn = DriverManager.getConnection(datasource.getUrl());
             Statement statement = conn.createStatement()) {
            statement.execute("CREATE TABLE main." + table + " (id INT PRIMARY KEY, score INT, name VARCHAR)");
        }
        try (Connection conn = DriverManager.getConnection(datasource.getUrl());
             PreparedStatement statement = conn.prepareStatement(
                 "INSERT INTO main." + table + " (id, score, name) VALUES (?, ?, ?)")) {
            for (int i = 1; i <= rows; i++) {
                statement.setInt(1, i);
                if (i % 3 == 0) {
                    statement.setNull(2, Types.INTEGER);
                } else {
                    statement.setInt(2, i);
                }
                statement.setString(3, "row-" + i);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private List<Integer> ids(int start, int end) {
        List<Integer> values = new ArrayList<>();
        for (int i = start; i <= end; i++) {
            values.add(i);
        }
        return values;
    }

    /**
     * 捕获组件实际执行的分区 SQL 与读取到的主键，不向下游发送数据。
     */
    private static class CapturingInput extends StreamJdbcInput {

        private final List<String> queries = new ArrayList<>();
        private final List<Integer> ids = new ArrayList<>();

        @Override
        protected void migrateDataByQuery(Connection srcConn, TableMeta srcTable, String tableIncrColumn,
                                          String srcQuery) throws SQLException {
            queries.add(srcQuery);
            super.migrateDataByQuery(srcConn, srcTable, tableIncrColumn, srcQuery);
        }

        @Override
        protected void emitBatch(List<JSONObject> batchRecords, TableMeta srcTable) {
            for (JSONObject record : batchRecords) {
                ids.add(((Number) record.get("id")).intValue());
            }
        }
    }
}
