package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.AllDataType;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class IotdbTreeConverterTest {

    @Test
    void mapsCommonTypesToIotdbTreeTypes() {
        IotdbTreeConverter converter = new IotdbTreeConverter();

        assertEquals("TIMESTAMP", converter.toTargetColumnType(new ColumnMeta("ts", AllDataType.DATETIME.name())).getType());
        assertEquals("TEXT", converter.toTargetColumnType(new ColumnMeta("name", AllDataType.VARCHAR.name())).getType());
        assertEquals("INT32", converter.toTargetColumnType(new ColumnMeta("age", AllDataType.INT.name())).getType());
        assertEquals("INT64", converter.toTargetColumnType(new ColumnMeta("id", AllDataType.BIGINT.name())).getType());
        assertEquals("DOUBLE", converter.toTargetColumnType(new ColumnMeta("amount", AllDataType.DECIMAL.name())).getType());
        assertEquals("BOOLEAN", converter.toTargetColumnType(new ColumnMeta("flag", AllDataType.BOOLEAN.name())).getType());
        assertEquals("BLOB", converter.toTargetColumnType(new ColumnMeta("data", AllDataType.BLOB.name())).getType());
    }

    @Test
    void clearsSourcePrimaryKeyFlag() {
        ColumnMeta source = new ColumnMeta("id", "BIGINT");
        source.setPrimaryKey(true);
        assertFalse(new IotdbTreeConverter().toTargetColumnType(source).isPrimaryKey());
    }

    @Test
    void generatesAlignedTimeseriesDdl() {
        TableMeta table = treeTable();
        table.columns().add(new ColumnMeta("label", "VARCHAR"));

        assertEquals(
            "CREATE ALIGNED TIMESERIES root.sg.d1(s1 DOUBLE, s2 INT32, label TEXT)",
            new IotdbTreeConverter().generateTableDDL(table)
        );
    }

    @Test
    void quotesSpecialDevicePathInDdl() {
        TableMeta table = new TableMeta("dev-1", new ArrayList<>());
        table.setSchema("root.sg");
        table.columns().add(new ColumnMeta("time", "TIMESTAMP"));
        table.columns().add(new ColumnMeta("s1", "DOUBLE"));

        assertEquals(
            "CREATE ALIGNED TIMESERIES root.sg.`dev-1`(s1 DOUBLE)",
            new IotdbTreeConverter().generateTableDDL(table)
        );
    }

    @Test
    void rejectsDeviceWithoutTimeOrMeasurements() {
        TableMeta noTime = new TableMeta("d1", new ArrayList<>());
        noTime.setSchema("root.sg");
        noTime.columns().add(new ColumnMeta("s1", "DOUBLE"));
        assertThrows(IllegalArgumentException.class, () -> new IotdbTreeConverter().generateTableDDL(noTime));

        TableMeta timeOnly = new TableMeta("d1", new ArrayList<>());
        timeOnly.setSchema("root.sg");
        timeOnly.columns().add(new ColumnMeta("time", "TIMESTAMP"));
        assertThrows(IllegalArgumentException.class, () -> new IotdbTreeConverter().generateTableDDL(timeOnly));
    }

    @Test
    void generatesInsertSqlWithReservedTimeColumn() {
        TableMeta table = new TableMeta("d1", new ArrayList<>());
        table.setSchema("root.sg");
        table.columns().add(new ColumnMeta("time", "TIMESTAMP"));
        table.columns().add(new ColumnMeta("s1", "DOUBLE"));
        table.columns().add(new ColumnMeta("s2", "INT32"));

        IotdbTreeConverter converter = new IotdbTreeConverter();
        String insert = "INSERT INTO root.sg.d1 (time, s1, s2) VALUES (?, ?, ?)";
        assertEquals(insert, converter.generateInsertSQL(table));
        assertEquals(insert, converter.generateUpsertSQL(table));
        assertEquals(insert, converter.generateReplaceSQL(table));
        assertEquals("DELETE FROM root.sg.d1.** WHERE time = ?", converter.generateDeleteSQL(table));
    }

    @Test
    void rendersSourceTimeColumnAsReservedTimeInInsert() {
        TableMeta table = new TableMeta("d1", new ArrayList<>());
        table.setSchema("root.sg");
        table.columns().add(new ColumnMeta("ts", "TIMESTAMP"));
        table.columns().add(new ColumnMeta("s1", "DOUBLE"));

        assertEquals(
            "INSERT INTO root.sg.d1 (time, s1) VALUES (?, ?)",
            new IotdbTreeConverter().generateInsertSQL(table)
        );
    }

    @Test
    void rejectsInsertWithoutTimeOrMeasurements() {
        TableMeta noTime = new TableMeta("d1", new ArrayList<>());
        noTime.setSchema("root.sg");
        noTime.columns().add(new ColumnMeta("s1", "DOUBLE"));
        assertThrows(IllegalArgumentException.class, () -> new IotdbTreeConverter().generateInsertSQL(noTime));
    }

    @Test
    void mapsIotdbSourceTypesToCommonTypes() {
        IotdbTreeConverter converter = new IotdbTreeConverter();
        assertEquals("INT", converter.normalizeSourceColumn(new ColumnMeta("s2", "INT32"), "MYSQL").getType());
        assertEquals("BIGINT", converter.normalizeSourceColumn(new ColumnMeta("s3", "INT64"), "MYSQL").getType());
        assertEquals("TEXT", converter.normalizeSourceColumn(new ColumnMeta("s4", "TEXT"), "MYSQL").getType());
        assertEquals("DOUBLE", converter.normalizeSourceColumn(new ColumnMeta("s1", "DOUBLE"), "MYSQL").getType());
    }

    @Test
    void reportsSupportedTypes() {
        assertTrue(new IotdbTreeConverter().getSupportedTypes().contains("TEXT"));
        assertFalse(new IotdbTreeConverter().getSupportedTypes().contains("STRING"));
    }

    private static TableMeta treeTable() {
        TableMeta table = new TableMeta("d1", new ArrayList<>());
        table.setSchema("root.sg");
        table.columns().add(new ColumnMeta("ts", "TIMESTAMP"));
        table.columns().add(new ColumnMeta("s1", "DOUBLE"));
        table.columns().add(new ColumnMeta("s2", "INT32"));
        return table;
    }
}
