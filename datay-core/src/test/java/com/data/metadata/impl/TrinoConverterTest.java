package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class TrinoConverterTest {

    private final TrinoConverter converter = new TrinoConverter();

    @Test
    void normalizesTrinoComplexTypesToVarchar() {
        assertEquals("VARCHAR", normalize("ARRAY(BIGINT)"));
        assertEquals("VARCHAR", normalize("MAP(VARCHAR, BIGINT)"));
        assertEquals("VARCHAR", normalize("ROW(a BIGINT, b VARCHAR)"));
        assertEquals("VARCHAR", normalize("JSON"));
        assertEquals("VARCHAR", normalize("UUID"));
        assertEquals("VARCHAR", normalize("IPADDRESS"));
        assertEquals("VARCHAR", normalize("INTERVAL DAY TO SECOND"));
    }

    @Test
    void normalizesTrinoTimestampVariants() {
        assertEquals("TIMESTAMP", normalize("TIMESTAMP(3)"));
        assertEquals("TIMESTAMP", normalize("TIMESTAMP(3) WITH TIME ZONE"));
        assertEquals("TIME", normalize("TIME(3)"));
        assertEquals("TIME", normalize("TIME(3) WITH TIME ZONE"));
    }

    @Test
    void keepsStandardTrinoTypes() {
        assertEquals("BIGINT", normalize("BIGINT"));
        assertEquals("DECIMAL(10,2)", normalize("DECIMAL(10,2)"));
        assertEquals("VARCHAR(20)", normalize("VARCHAR(20)"));
    }

    @Test
    void mapsCommonTypesToTrinoTypes() {
        assertEquals("INTEGER", toTrino(new ColumnMeta("id", "INT")));
        assertEquals("BIGINT", toTrino(new ColumnMeta("id", "BIGINT")));
        assertEquals("DOUBLE", toTrino(new ColumnMeta("score", "FLOAT")));
        assertEquals("BOOLEAN", toTrino(new ColumnMeta("flag", "BOOLEAN")));
        assertEquals("VARCHAR", toTrino(new ColumnMeta("name", "TEXT")));
        assertEquals("TIMESTAMP", toTrino(new ColumnMeta("created_at", "DATETIME")));
        assertEquals("VARBINARY", toTrino(new ColumnMeta("data", "BLOB")));
        assertEquals("DECIMAL(18,4)", toTrino(new ColumnMeta("amount", "DECIMAL", 0, 18, 4)));
        assertEquals("VARCHAR", toTrino(new ColumnMeta("custom", "GEOMETRY")));
    }

    @Test
    void generatesAnsiDdlAndInsertSql() {
        TableMeta table = sampleTable(false);

        assertEquals(
            "CREATE TABLE \"hive\".\"default\".\"orders\" (\n  \"id\" BIGINT,\n  \"name\" VARCHAR\n)",
            converter.generateTableDDL(table)
        );
        assertEquals(
            "INSERT INTO \"hive\".\"default\".\"orders\" (\"id\", \"name\") VALUES (?, ?)",
            converter.generateInsertSQL(table)
        );
    }

    @Test
    void generatesDeleteSqlUsingPrimaryKey() {
        TableMeta table = sampleTable(true);

        assertEquals(
            "DELETE FROM \"hive\".\"default\".\"orders\" WHERE \"id\" = ?",
            converter.generateDeleteSQL(table)
        );
    }

    @Test
    void rejectsUnsupportedUpsertAndReplace() {
        TableMeta table = sampleTable(false);

        assertThrows(UnsupportedOperationException.class, () -> converter.generateUpsertSQL(table));
        assertThrows(UnsupportedOperationException.class, () -> converter.generateReplaceSQL(table));
    }

    @Test
    void reportsSupportedTypes() {
        assertTrue(converter.getSupportedTypes().contains("TIMESTAMP"));
        assertTrue(converter.getSupportedTypes().contains("DECIMAL"));
        assertTrue(converter.getSupportedTypes().contains("VARCHAR"));
    }

    private String normalize(String type) {
        return converter.normalizeSourceColumn(new ColumnMeta("value", type), "MYSQL").getType();
    }

    private String toTrino(ColumnMeta column) {
        return converter.toTargetColumnType(column).getType();
    }

    private static TableMeta sampleTable(boolean primaryKey) {
        TableMeta table = new TableMeta("orders", new ArrayList<>());
        table.setCatalog("hive");
        table.setSchema("default");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(primaryKey);
        table.columns().add(id);
        table.columns().add(new ColumnMeta("name", "VARCHAR"));
        return table;
    }
}
