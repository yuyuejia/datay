package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * DuckDB 不支持 MySQL 风格的 {@code CREATE TABLE ... COMMENT='...'}，
 * 带表注释的源表自动建表曾报 {@code Parser Error: syntax error at or near "COMMENT"}。
 * 表注释必须建表后单独用 {@code COMMENT ON TABLE ... IS '...'} 设置。
 */
class DuckDBConverterTableCommentTest {

    @Test
    void emitsCommentOnTableInsteadOfMysqlCommentSuffix() {
        TableMeta table = new TableMeta("t_jcsj_ck_fhz_fw");
        table.setSchema("main");
        table.setComment("基础数据-存款分户账");
        table.addColumn(new ColumnMeta("ID", "BIGINT"));
        table.addColumn(new ColumnMeta("NAME", "VARCHAR"));

        String ddl = new DuckDBConverter().generateTableDDL(table);

        assertFalse(ddl.contains("COMMENT='"), ddl);
        assertTrue(ddl.contains("COMMENT ON TABLE main.t_jcsj_ck_fhz_fw IS '基础数据-存款分户账'"), ddl);
    }

    @Test
    void rejectsTableWithoutColumnsWithClearMessage() {
        TableMeta table = new TableMeta("sixdevice");
        table.setSchema("main");

        IllegalArgumentException error = assertThrows(
            IllegalArgumentException.class,
            () -> new DuckDBConverter().generateTableDDL(table)
        );

        assertTrue(error.getMessage().contains("未包含任何列"), error.getMessage());
        assertTrue(error.getMessage().contains("main.sixdevice"), error.getMessage());
    }

    @Test
    void generatedDdlIsAcceptedByDuckDB() throws Exception {
        TableMeta table = new TableMeta("t_jcsj_ck_fhz_fw");
        table.setSchema("main");
        table.setComment("基础数据-存款分户账");
        table.addColumn(new ColumnMeta("ID", "BIGINT"));
        table.addColumn(new ColumnMeta("NAME", "VARCHAR"));

        String ddl = new DuckDBConverter().generateTableDDL(table);

        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:"); Statement st = conn.createStatement()) {
            st.executeUpdate(ddl);
            try (ResultSet rs = st.executeQuery(
                "SELECT comment FROM duckdb_tables() WHERE table_name = 't_jcsj_ck_fhz_fw'")) {
                assertTrue(rs.next(), "表未创建成功");
                assertEquals("基础数据-存款分户账", rs.getString(1));
            }
        }
    }
}
