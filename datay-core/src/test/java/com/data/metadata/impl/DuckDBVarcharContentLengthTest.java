package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * DuckDB 无界 VARCHAR 同步到其他数据库时，按数据实际长度推断目标字段长度的测试。
 */
class DuckDBVarcharContentLengthTest {

    @Test
    void infersVarcharLengthFromContentBeforeTargetConversion() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb::memory:")) {
            try (Statement statement = conn.createStatement()) {
                statement.execute(
                    "CREATE TABLE source ("
                        + "short_text VARCHAR, medium_text VARCHAR, long_text VARCHAR, huge_text VARCHAR, empty_text VARCHAR)"
                );
                statement.execute(
                    "INSERT INTO source VALUES ("
                        + "'abc', "
                        + "repeat('x', 300), "
                        + "repeat('y', 2000), "
                        + "repeat('z', 17000), "
                        + "'')"
                );
            }

            TableMeta table = new TableMeta("source");
            table.setSchema("main");
            table.addColumn(varchar("short_text", 0));
            table.addColumn(varchar("medium_text", 0));
            table.addColumn(varchar("long_text", 0));
            table.addColumn(varchar("huge_text", 0));
            table.addColumn(varchar("empty_text", 0));

            DatabaseConverter.enrichSourceTableMeta("duckdb", conn, "main", "source", table);

            assertEquals(255, findColumn(table, "short_text").getLength());
            // 255~1024 之间按 256 向上取整，给目标字段保留少量增长空间
            assertEquals(512, findColumn(table, "medium_text").getLength());
            assertEquals(2000, findColumn(table, "long_text").getLength());
            assertEquals(17000, findColumn(table, "huge_text").getLength());
            // 全空列无法推断长度，保持无界，仍按大文本类型处理
            assertEquals(0, findColumn(table, "empty_text").getLength());

            ColumnMeta mysqlShort = DatabaseConverter.convert("duckdb", "mysql", findColumn(table, "short_text"));
            assertEquals("VARCHAR", mysqlShort.getType());
            assertEquals(255, mysqlShort.getLength());

            ColumnMeta postgresMedium = DatabaseConverter.convert(
                "duckdb",
                "postgresql",
                findColumn(table, "medium_text")
            );
            assertEquals("VARCHAR", postgresMedium.getType());
            assertEquals(512, postgresMedium.getLength());

            ColumnMeta mysqlLong = DatabaseConverter.convert("duckdb", "mysql", findColumn(table, "long_text"));
            assertEquals("VARCHAR", mysqlLong.getType());
            assertEquals(2000, mysqlLong.getLength());

            // 超过 MySQL/PostgreSQL 的 VARCHAR 合理上限时，仍按原逻辑降级为大文本
            assertEquals("LONGTEXT", DatabaseConverter.convert("duckdb", "mysql", findColumn(table, "huge_text")).getType());
            assertEquals("TEXT", DatabaseConverter.convert("duckdb", "postgresql", findColumn(table, "huge_text")).getType());
            assertTrue(DatabaseConverter.convert("duckdb", "mysql", findColumn(table, "empty_text")).getType().equals("LONGTEXT"));
        }
    }

    private static ColumnMeta varchar(String name, int length) {
        ColumnMeta column = new ColumnMeta(name, "VARCHAR");
        column.setLength(length);
        column.setPrecision(length);
        return column;
    }

    private static ColumnMeta findColumn(TableMeta table, String name) {
        for (ColumnMeta column : table.columns()) {
            if (column.getName() != null && column.getName().equalsIgnoreCase(name)) {
                return column;
            }
        }
        throw new AssertionError("列不存在: " + name);
    }
}
