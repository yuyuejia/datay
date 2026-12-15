package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import java.util.List;
import org.junit.jupiter.api.Test;

class Gbase8sConverterTest {

    @Test
    void registersGbase8sConverter() {
        assertNotNull(DatabaseConverter.getConverter("GBASE8S"));
        assertInstanceOf(Gbase8sConverter.class, DatabaseConverter.getConverter("gbase8s"));
    }

    @Test
    void mapsCommonTypesToGbase8sTypes() {
        Gbase8sConverter converter = new Gbase8sConverter();

        assertEquals("SMALLINT", converter.toTargetColumnType(new ColumnMeta("c", "TINYINT")).getType());
        assertEquals("INTEGER", converter.toTargetColumnType(new ColumnMeta("c", "INT")).getType());
        assertEquals("BIGINT", converter.toTargetColumnType(new ColumnMeta("c", "BIGINT")).getType());
        assertEquals("BOOLEAN", converter.toTargetColumnType(new ColumnMeta("c", "BOOLEAN")).getType());
        assertEquals("TEXT", converter.toTargetColumnType(new ColumnMeta("c", "JSON")).getType());
        assertEquals("BYTE", converter.toTargetColumnType(new ColumnMeta("c", "VARBINARY")).getType());
        assertEquals("DATETIME", converter.toTargetColumnType(new ColumnMeta("c", "TIMESTAMP")).getType());
        assertEquals("DATETIME", converter.toTargetColumnType(new ColumnMeta("c", "DATETIME")).getType());
    }

    @Test
    void widensLongStringsToLvarcharOrText() {
        Gbase8sConverter converter = new Gbase8sConverter();

        ColumnMeta shortText = converter.toTargetColumnType(new ColumnMeta("c", "VARCHAR", 64, 0, 0));
        assertEquals("VARCHAR", shortText.getType());
        assertEquals(64, shortText.getLength());

        ColumnMeta longText = converter.toTargetColumnType(new ColumnMeta("c", "VARCHAR", 1000, 0, 0));
        assertEquals("LVARCHAR", longText.getType());
        assertEquals(1000, longText.getLength());

        ColumnMeta unbounded = converter.toTargetColumnType(new ColumnMeta("c", "VARCHAR", 0, 0, 0));
        assertEquals("TEXT", unbounded.getType());

        ColumnMeta veryLong = converter.toTargetColumnType(new ColumnMeta("c", "VARCHAR", 100000, 0, 0));
        assertEquals("TEXT", veryLong.getType());

        ColumnMeta unboundedPk = new ColumnMeta("c", "VARCHAR", 0, 0, 0);
        unboundedPk.setPrimaryKey(true);
        assertEquals("LVARCHAR", converter.toTargetColumnType(unboundedPk).getType());
    }

    @Test
    void mapsBitWidthToIntegralTypes() {
        Gbase8sConverter converter = new Gbase8sConverter();

        assertEquals("BOOLEAN", converter.toTargetColumnType(new ColumnMeta("c", "BIT", 0, 0, 0)).getType());
        assertEquals("SMALLINT", converter.toTargetColumnType(new ColumnMeta("c", "BIT", 8, 0, 0)).getType());
        assertEquals("INTEGER", converter.toTargetColumnType(new ColumnMeta("c", "BIT", 24, 0, 0)).getType());
        assertEquals("BIGINT", converter.toTargetColumnType(new ColumnMeta("c", "BIT", 64, 0, 0)).getType());
    }

    @Test
    void generatesDdlAndWriteSql() {
        Gbase8sConverter converter = new Gbase8sConverter();
        ColumnMeta id = new ColumnMeta("id", "INTEGER");
        id.setPrimaryKey(true);
        id.setNullable(false);
        ColumnMeta amount = new ColumnMeta("amount", "DECIMAL", 0, 10, 2);
        TableMeta table = new TableMeta("orders", List.of(id, amount));
        table.setSchema("demo");

        assertEquals(
            "CREATE TABLE demo.orders (\n" +
            "  id INTEGER NOT NULL,\n" +
            "  amount DECIMAL(10,2),\n" +
            "  PRIMARY KEY (id) CONSTRAINT pk_orders\n" +
            ")",
            converter.generateTableDDL(table)
        );
        assertEquals(
            "INSERT INTO demo.orders (id, amount) VALUES (?, ?)",
            converter.generateInsertSQL(table)
        );
        assertEquals(
            "MERGE INTO demo.orders t USING (SELECT ? AS id, ? AS amount FROM systables WHERE tabid = 1) s " +
            "ON (t.id = s.id) WHEN MATCHED THEN UPDATE SET t.amount = s.amount " +
            "WHEN NOT MATCHED THEN INSERT (id, amount) VALUES (s.id, s.amount)",
            converter.generateUpsertSQL(table)
        );
        assertEquals("DELETE FROM demo.orders WHERE id = ?", converter.generateDeleteSQL(table));
    }

    @Test
    void fallsBackToInsertWhenNoPrimaryKey() {
        Gbase8sConverter converter = new Gbase8sConverter();
        TableMeta table = new TableMeta("orders", List.of(new ColumnMeta("amount", "DECIMAL", 0, 10, 2)));
        table.setSchema("demo");

        assertEquals(converter.generateInsertSQL(table), converter.generateUpsertSQL(table));
    }

    @Test
    void generatesUpdateSqlAndDetectsLobUpsertLimitation() {
        Gbase8sConverter converter = new Gbase8sConverter();
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        ColumnMeta name = new ColumnMeta("name", "LVARCHAR", 100, 0, 0);
        ColumnMeta content = new ColumnMeta("content", "TEXT");
        ColumnMeta payload = new ColumnMeta("payload", "BYTE");
        TableMeta table = new TableMeta("docs", List.of(id, name, content, payload));
        table.setSchema("demo");

        assertEquals(false, converter.supportsUpsertWithLobColumns(table));
        assertEquals(
            "UPDATE demo.docs SET name = ?, content = ?, payload = ? WHERE id = ?",
            converter.generateUpdateSQL(table)
        );

        TableMeta plain = new TableMeta("docs", List.of(id, name));
        plain.setSchema("demo");
        assertEquals(true, converter.supportsUpsertWithLobColumns(plain));
        assertEquals("UPDATE demo.docs SET name = ? WHERE id = ?", converter.generateUpdateSQL(plain));
    }

    @Test
    void normalizesInformixInternalTypes() {
        Gbase8sConverter converter = new Gbase8sConverter();

        assertEquals("INTEGER", converter.normalizeSourceColumn(new ColumnMeta("c", "serial"), null).getType());
        assertEquals("BIGINT", converter.normalizeSourceColumn(new ColumnMeta("c", "serial8"), null).getType());
        assertEquals("BIGINT", converter.normalizeSourceColumn(new ColumnMeta("c", "int8"), null).getType());
        assertEquals("FLOAT", converter.normalizeSourceColumn(new ColumnMeta("c", "smallfloat"), null).getType());
        assertEquals("BLOB", converter.normalizeSourceColumn(new ColumnMeta("c", "byte"), null).getType());
        assertEquals("BLOB", converter.normalizeSourceColumn(new ColumnMeta("c", "blob"), null).getType());
        assertEquals(
            "DATETIME",
            converter.normalizeSourceColumn(new ColumnMeta("c", "datetime year to fraction(5)"), null).getType()
        );
        assertEquals(
            "TIME",
            converter.normalizeSourceColumn(new ColumnMeta("c", "datetime hour to second"), null).getType()
        );
    }
}
