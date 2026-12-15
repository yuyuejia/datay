package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.AllDataType;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class IotdbConverterTest {

    @Test
    void mapsCommonTypesToIotdbTableTypes() {
        IotdbConverter converter = new IotdbConverter();

        assertEquals("TIMESTAMP", converter.toTargetColumnType(new ColumnMeta("ts", AllDataType.DATETIME.name())).getType());
        assertEquals("STRING", converter.toTargetColumnType(new ColumnMeta("name", AllDataType.VARCHAR.name())).getType());
        assertEquals("TEXT", converter.toTargetColumnType(new ColumnMeta("content", AllDataType.TEXT.name())).getType());
        assertEquals("INT32", converter.toTargetColumnType(new ColumnMeta("age", AllDataType.INT.name())).getType());
        assertEquals("INT64", converter.toTargetColumnType(new ColumnMeta("id", AllDataType.BIGINT.name())).getType());
        assertEquals("FLOAT", converter.toTargetColumnType(new ColumnMeta("ratio", AllDataType.FLOAT.name())).getType());
        assertEquals("DOUBLE", converter.toTargetColumnType(new ColumnMeta("amount", AllDataType.DECIMAL.name())).getType());
        assertEquals("BOOLEAN", converter.toTargetColumnType(new ColumnMeta("flag", AllDataType.BOOLEAN.name())).getType());
        assertEquals("BLOB", converter.toTargetColumnType(new ColumnMeta("data", AllDataType.BLOB.name())).getType());
    }

    @Test
    void clearsSourcePrimaryKeyFlag() {
        ColumnMeta source = new ColumnMeta("id", "BIGINT");
        source.setPrimaryKey(true);
        assertFalse(new IotdbConverter().toTargetColumnType(source).isPrimaryKey());
    }

    @Test
    void mapsUnknownTypesToStringByDefault() {
        assertEquals("STRING", new IotdbConverter().toTargetColumnType(new ColumnMeta("custom", "GEOMETRY")).getType());
    }

    @Test
    void mapsIotdbSourceTypesToCommonTypes() {
        IotdbConverter converter = new IotdbConverter();
        assertEquals("INT", converter.normalizeSourceColumn(new ColumnMeta("age", "INT32"), "MYSQL").getType());
        assertEquals("BIGINT", converter.normalizeSourceColumn(new ColumnMeta("id", "INT64"), "MYSQL").getType());
        assertEquals("VARCHAR", converter.normalizeSourceColumn(new ColumnMeta("name", "STRING"), "MYSQL").getType());
        assertEquals("TEXT", converter.normalizeSourceColumn(new ColumnMeta("content", "TEXT"), "MYSQL").getType());
        assertEquals("TIMESTAMP", converter.normalizeSourceColumn(new ColumnMeta("ts", "TIMESTAMP"), "MYSQL").getType());
    }

    @Test
    void generatesTableDdlWithTimeColumnFirst() {
        TableMeta table = new TableMeta("meters", new ArrayList<>());
        table.setSchema("power");
        ColumnMeta name = new ColumnMeta("name", "VARCHAR");
        ColumnMeta value = new ColumnMeta("value", "DOUBLE");
        ColumnMeta ts = new ColumnMeta("ts", "TIMESTAMP");
        table.columns().add(name);
        table.columns().add(value);
        table.columns().add(ts);

        assertEquals(
            "CREATE TABLE \"power\".\"meters\" (\n" +
            "  \"ts\" TIMESTAMP TIME,\n" +
            "  \"name\" STRING FIELD,\n" +
            "  \"value\" DOUBLE FIELD\n" +
            ")",
            new IotdbConverter().generateTableDDL(table)
        );
    }

    @Test
    void generatesColumnDdl() {
        assertEquals("\"name\" STRING", new IotdbConverter().generateColumnDDL(new ColumnMeta("name", "VARCHAR")));
    }

    @Test
    void rejectsTableWithoutTimeOrPayloadColumns() {
        TableMeta noTime = new TableMeta("meters", new ArrayList<>());
        noTime.columns().add(new ColumnMeta("value", "DOUBLE"));
        assertThrows(IllegalArgumentException.class, () -> new IotdbConverter().generateTableDDL(noTime));

        TableMeta timeOnly = new TableMeta("meters", new ArrayList<>());
        timeOnly.columns().add(new ColumnMeta("ts", "TIMESTAMP"));
        assertThrows(IllegalArgumentException.class, () -> new IotdbConverter().generateTableDDL(timeOnly));
    }

    @Test
    void generatesInsertUpsertReplaceAndDeleteSql() {
        TableMeta table = new TableMeta("meters", new ArrayList<>());
        table.setSchema("power");
        table.columns().add(new ColumnMeta("ts", "TIMESTAMP"));
        table.columns().add(new ColumnMeta("name", "STRING"));
        table.columns().add(new ColumnMeta("value", "DOUBLE"));

        IotdbConverter converter = new IotdbConverter();
        String insert = "INSERT INTO \"power\".\"meters\" (\"ts\", \"name\", \"value\") VALUES (?, ?, ?)";
        assertEquals(insert, converter.generateInsertSQL(table));
        assertEquals(insert, converter.generateUpsertSQL(table));
        assertEquals(insert, converter.generateReplaceSQL(table));
        assertEquals("DELETE FROM \"power\".\"meters\" WHERE \"ts\" = ?", converter.generateDeleteSQL(table));
    }

    @Test
    void normalizesTextByteArray() {
        ColumnMeta column = new ColumnMeta("name", "STRING");
        Object normalized = new IotdbConverter().normalizeSourceValue(column, "温度".getBytes(StandardCharsets.UTF_8));
        assertEquals("温度", normalized);
    }

    @Test
    void reportsSupportedTypes() {
        assertTrue(new IotdbConverter().getSupportedTypes().contains("TIMESTAMP"));
        assertTrue(new IotdbConverter().getSupportedTypes().contains("STRING"));
        assertTrue(new IotdbConverter().getSupportedTypes().contains("BLOB"));
    }
}
