package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 验证 DuckDB Appender 写入完成确认：约束失败必须抛出异常，不能 close 时静默丢弃数据。
 */
class DuckDbAppenderWriterTest {

    @Test
    void appendFlushesAndReportsConstraintFailure() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:duckdb:")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE target_table (id BIGINT NOT NULL, name VARCHAR)");
            }

            TableMeta table = tableMeta();
            assertThrows(
                SQLException.class,
                () -> DuckDbAppenderWriter.append(connection, table, rows(null, "alice"), null),
                "NOT NULL 约束失败必须在 flush 时抛出，不能报告写入成功"
            );
            assertEquals(0, countRows(connection), "写入失败时不应落任何数据");
        }
    }

    @Test
    void appendFlushesAllRows() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:duckdb:")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE target_table (id BIGINT NOT NULL, name VARCHAR)");
            }

            TableMeta table = tableMeta();
            assertTrue(DuckDbAppenderWriter.append(connection, table, rows(1L, "alice"), null));
            assertEquals(1, countRows(connection), "flush 后应能立即读到已写入的数据");
        }
    }

    @Test
    void appendMatchesSourceColumnNamesIgnoringCase() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:duckdb:")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE target_table (id BIGINT NOT NULL, name VARCHAR NOT NULL)");
            }

            TableMeta table = tableMeta();
            JSONArray records = new JSONArray();
            JSONObject record = new JSONObject();
            // 模拟 Oracle 等源端返回大写字段名，而目标表是手工创建的小写字段
            record.put("ID", 1L);
            record.put("NAME", "alice");
            records.add(record);

            assertTrue(DuckDbAppenderWriter.append(connection, table, records, null));

            try (
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT id, name FROM target_table")
            ) {
                assertTrue(resultSet.next());
                assertEquals(1L, resultSet.getLong("id"));
                assertEquals("alice", resultSet.getString("name"));
            }
        }
    }

    @Test
    void appendUsesColumnDefaultWhenSourceColumnMissing() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:duckdb:")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute(
                    "CREATE TABLE target_table (id BIGINT NOT NULL, name VARCHAR NOT NULL, status VARCHAR DEFAULT 'new')"
                );
            }

            TableMeta table = tableMeta();
            ColumnMeta status = new ColumnMeta("status", "VARCHAR");
            status.setDefaultValue("'new'");
            table.addColumn(status);

            assertTrue(DuckDbAppenderWriter.append(connection, table, rows(1L, "alice"), null));

            try (
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT status FROM target_table")
            ) {
                assertTrue(resultSet.next());
                assertEquals("new", resultSet.getString("status"), "缺失字段应使用目标表默认值，而不是写入 NULL");
            }
        }
    }

    @Test
    void appendUsesDefaultForUnmappedTargetOnlyColumn() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:duckdb:")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute(
                    "CREATE TABLE target_table (id BIGINT NOT NULL, name VARCHAR NOT NULL, status VARCHAR NOT NULL DEFAULT 'new')"
                );
            }

            TableMeta table = tableMeta();
            ColumnMeta status = new ColumnMeta("status", "VARCHAR");
            status.setNullable(false);
            status.setDefaultValue("'new'");
            table.addColumn(status);

            // 配置了字段映射，但映射中没有目标表独有的 status 字段
            Map<String, String> mapping = Map.of("id", "ID", "name", "NAME");
            assertTrue(DuckDbAppenderWriter.append(connection, table, rows(1L, "alice"), mapping));

            try (
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT status FROM target_table")
            ) {
                assertTrue(resultSet.next());
                assertEquals("new", resultSet.getString("status"), "未映射但有默认值的字段应使用默认值");
            }
        }
    }

    private TableMeta tableMeta() {
        TableMeta table = new TableMeta("target_table");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.addColumn(new ColumnMeta("name", "VARCHAR"));
        return table;
    }

    private JSONArray rows(Long id, String name) {
        JSONObject record = new JSONObject();
        record.put("id", id);
        record.put("name", name);
        JSONArray records = new JSONArray();
        records.add(record);
        return records;
    }

    private int countRows(Connection connection) throws SQLException {
        try (
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM target_table")
        ) {
            return resultSet.next() ? resultSet.getInt(1) : -1;
        }
    }
}
