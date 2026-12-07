package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.Test;

class VerticaConverterTest {

    @Test
    void registersVerticaConverter() {
        assertNotNull(DatabaseConverter.getConverter("VERTICA"));
        assertInstanceOf(VerticaConverter.class, DatabaseConverter.getConverter("vertica"));
    }

    @Test
    void fallsBackUnsupportedPostgresqlTypes() {
        assertEquals(
            "VARBINARY",
            DatabaseConverter.convert("mysql", "vertica", new ColumnMeta("b", "BLOB", 0, 0, 0)).getType()
        );
        assertEquals(
            "VARBINARY",
            DatabaseConverter.convert("postgresql", "vertica", new ColumnMeta("b", "BYTEA", 0, 0, 0)).getType()
        );
        assertEquals(
            "LONG VARCHAR",
            DatabaseConverter.convert("postgresql", "vertica", new ColumnMeta("j", "JSON", 0, 0, 0)).getType()
        );
        assertEquals(
            "LONG VARCHAR",
            DatabaseConverter.convert("postgresql", "vertica", new ColumnMeta("j", "JSONB", 0, 0, 0)).getType()
        );
        assertEquals(
            "LONG VARCHAR",
            DatabaseConverter.convert("postgresql", "vertica", new ColumnMeta("x", "XML", 0, 0, 0)).getType()
        );
        assertEquals(
            "NUMERIC",
            DatabaseConverter.convert("postgresql", "vertica", new ColumnMeta("m", "MONEY", 0, 0, 0)).getType()
        );
    }

    @Test
    void keepsStandardTypesAndPrecision() {
        ColumnMeta source = new ColumnMeta("amount", "DECIMAL", 0, 18, 2);
        ColumnMeta target = DatabaseConverter.convert("mysql", "vertica", source);
        assertEquals("NUMERIC", target.getType());
        assertEquals(18, target.getPrecision());
        assertEquals(2, target.getScale());

        assertEquals(
            "INTEGER",
            DatabaseConverter.convert("mysql", "vertica", new ColumnMeta("id", "INTEGER", 0, 0, 0)).getType()
        );
    }

    @Test
    void normalizesVerticaSourceTypesForOtherTargets() {
        assertEquals(
            "TEXT",
            DatabaseConverter.convert("vertica", "mysql", new ColumnMeta("note", "LONG VARCHAR", 0, 0, 0)).getType()
        );
        assertEquals(
            "VARBINARY",
            DatabaseConverter.convert("vertica", "mysql", new ColumnMeta("payload", "LONG VARBINARY", 0, 0, 0)).getType()
        );
    }

    @Test
    void generatesVerticaCompatibleDdl() {
        TableMeta table = new TableMeta("orders");
        table.setSchema("public");
        ColumnMeta id = new ColumnMeta("id", "INTEGER");
        id.setPrimaryKey(true);
        table.addColumn(id);
        table.addColumn(new ColumnMeta("name", "VARCHAR", 64, 0, 0));

        String ddl = new VerticaConverter().generateTableDDL(table);

        assertTrue(ddl.contains("CREATE TABLE public.orders"));
        assertTrue(ddl.contains("\"id\" INTEGER"));
        assertTrue(ddl.contains("\"name\" VARCHAR(64)"));
        assertTrue(ddl.contains("PRIMARY KEY (\"id\")"));
    }

    @Test
    void rejectsUpsertAndReplaceBecauseOnConflictIsUnsupported() {
        TableMeta table = new TableMeta("orders");
        table.setSchema("public");
        ColumnMeta id = new ColumnMeta("id", "INTEGER");
        id.setPrimaryKey(true);
        table.addColumn(id);
        table.addColumn(new ColumnMeta("name", "VARCHAR", 64, 0, 0));

        VerticaConverter converter = new VerticaConverter();
        assertThrows(UnsupportedOperationException.class, () -> converter.generateUpsertSQL(table));
        assertThrows(UnsupportedOperationException.class, () -> converter.generateReplaceSQL(table));
    }
}
