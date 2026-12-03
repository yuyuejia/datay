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
