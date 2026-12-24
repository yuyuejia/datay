package com.data.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class KeyDmlSqlBuilderTest {

    @Test
    void shouldBuildPostgresInsertWithQuotedSchemaAndColumns() {
        TableMeta table = table("postgresql", "public", "ods_order");
        List<ColumnMeta> columns = List.of(new ColumnMeta("id", "INTEGER"), new ColumnMeta("name", "VARCHAR"));

        String sql = KeyDmlSqlBuilder.insert("postgresql", table, columns);

        assertEquals("INSERT INTO \"public\".\"ods_order\" (\"id\", \"name\") VALUES (?, ?)", sql);
    }

    @Test
    void shouldBuildMysqlUpdateWithNormalizedKeyPredicate() {
        TableMeta table = table("mysql", "quickstart", "ods_order");
        List<ColumnMeta> updateColumns = List.of(new ColumnMeta("name", "VARCHAR"));
        List<ColumnMeta> keyColumns = List.of(new ColumnMeta("id", "VARCHAR"));

        String sql = KeyDmlSqlBuilder.update("mysql", table, updateColumns, keyColumns, true, true);

        assertEquals("UPDATE `quickstart`.`ods_order` SET `name` = ? WHERE LOWER(TRIM(CAST(`id` AS CHAR))) = ?", sql);
    }

    @Test
    void shouldBuildOracleDeleteWithToCharPredicate() {
        TableMeta table = table("oracle", "APP", "T_ORDER");
        List<ColumnMeta> keyColumns = List.of(new ColumnMeta("ID", "NUMBER"));

        String sql = KeyDmlSqlBuilder.delete("oracle", table, keyColumns, false, true);

        assertEquals("DELETE FROM \"APP\".\"T_ORDER\" WHERE LOWER(TO_CHAR(\"ID\")) = ?", sql);
    }

    @Test
    void shouldBuildSqlServerInsertWithQuotedSchemaAndColumns() {
        TableMeta table = table("sqlserver", "dbo", "ods_order");
        List<ColumnMeta> columns = List.of(new ColumnMeta("id", "int"), new ColumnMeta("name", "nvarchar"));

        String sql = KeyDmlSqlBuilder.insert("sqlserver", table, columns);

        assertEquals("INSERT INTO \"dbo\".\"ods_order\" (\"id\", \"name\") VALUES (?, ?)", sql);
    }

    @Test
    void shouldRejectEmptyColumns() {
        TableMeta table = table("postgresql", "public", "ods_order");
        IllegalArgumentException insertError = assertThrows(
            IllegalArgumentException.class,
            () -> KeyDmlSqlBuilder.insert("postgresql", table, List.of())
        );
        assertTrue(insertError.getMessage().contains("至少需要一个字段"));

        IllegalArgumentException updateError = assertThrows(
            IllegalArgumentException.class,
            () -> KeyDmlSqlBuilder.update("postgresql", table, List.of(), List.of(new ColumnMeta("id", "INTEGER")), false, false)
        );
        assertTrue(updateError.getMessage().contains("至少需要一个更新字段"));

        IllegalArgumentException deleteError = assertThrows(
            IllegalArgumentException.class,
            () -> KeyDmlSqlBuilder.delete("postgresql", table, List.of(), false, false)
        );
        assertTrue(deleteError.getMessage().contains("至少需要一个定位字段"));
    }

    private static TableMeta table(String dbType, String schema, String name) {
        TableMeta table = new TableMeta(schema, name);
        table.setDbType(dbType);
        return table;
    }
}
