package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class HiveConverterTest {

    private final HiveConverter converter = new HiveConverter();

    @Test
    void registersHiveConverter() {
        assertNotNull(DatabaseConverter.getConverter("HIVE"));
        assertInstanceOf(HiveConverter.class, DatabaseConverter.getConverter("hive"));
    }

    @Test
    void normalizesHiveSourceTypesForOtherTargets() {
        assertEquals("VARCHAR", normalize("STRING"));
        assertEquals("VARCHAR", normalize("ARRAY<STRING>"));
        assertEquals("VARCHAR", normalize("MAP<STRING, INT>"));
        assertEquals("VARCHAR", normalize("STRUCT<id: INT, name: STRING>"));
        assertEquals("BLOB", normalize("BINARY"));
        assertEquals("TIMESTAMP", normalize("TIMESTAMP"));
        assertEquals("DECIMAL(10,2)", normalize("DECIMAL(10,2)"));
        assertEquals("VARCHAR(20)", normalize("VARCHAR(20)"));
        assertEquals("INTEGER", normalize("INT"));
        assertEquals("BIGINT", normalize("BIGINT"));
    }

    @Test
    void mapsTargetColumnsToHivePhysicalTypes() {
        assertEquals("INT", toHive(new ColumnMeta("id", "INT")));
        assertEquals("TINYINT", toHive(new ColumnMeta("id", "TINYINT")));
        assertEquals("SMALLINT", toHive(new ColumnMeta("id", "SMALLINT")));
        assertEquals("INT", toHive(new ColumnMeta("id", "MEDIUMINT")));
        assertEquals("BIGINT", toHive(new ColumnMeta("id", "LONG")));
        assertEquals("FLOAT", toHive(new ColumnMeta("score", "REAL")));
        assertEquals("DOUBLE", toHive(new ColumnMeta("score", "FLOAT8")));
        assertEquals("BOOLEAN", toHive(new ColumnMeta("flag", "BOOL")));
        assertEquals("TIMESTAMP", toHive(new ColumnMeta("created_at", "DATETIME")));
        assertEquals("DATE", toHive(new ColumnMeta("day", "DATE")));
        assertEquals("STRING", toHive(new ColumnMeta("note", "TEXT")));
        assertEquals("STRING", toHive(new ColumnMeta("payload", "BLOB")));
        assertEquals("STRING", toHive(new ColumnMeta("clock", "TIME")));
        assertEquals("STRING", toHive(new ColumnMeta("tags", "ARRAY<STRING>")));
        assertEquals("STRING", toHive(new ColumnMeta("attrs", "MAP<STRING, STRING>")));
        assertEquals("DECIMAL(18,4)", toHive(new ColumnMeta("amount", "DECIMAL", 0, 18, 4)));
        assertEquals("DECIMAL(38,4)", toHive(new ColumnMeta("amount", "DECIMAL", 0, 50, 4)));
    }

    @Test
    void generatesHiveDdlWithBackticksAndParquetStorage() {
        TableMeta table = new TableMeta("Orders");
        table.setSchema("Default");
        table.setComment("orders 'table'");
        ColumnMeta id = new ColumnMeta("ID", "INT");
        id.setComment("primary id");
        table.addColumn(id);
        ColumnMeta name = new ColumnMeta("Name", "STRING");
        name.setComment("display 'name'");
        table.addColumn(name);
        table.addColumn(new ColumnMeta("Amount", "DECIMAL", 0, 18, 2));
        table.addColumn(new ColumnMeta("Data", "STRING"));
        table.addColumn(new ColumnMeta("CreatedAt", "TIMESTAMP"));

        assertEquals(
            "CREATE TABLE `default`.`orders` (\n" +
            "  `id` INT COMMENT 'primary id',\n" +
            "  `name` STRING COMMENT 'display ''name''',\n" +
            "  `amount` DECIMAL(18,2),\n" +
            "  `data` STRING,\n" +
            "  `createdat` TIMESTAMP\n" +
            ") COMMENT 'orders ''table''' STORED AS PARQUET",
            converter.generateTableDDL(table)
        );
    }

    @Test
    void generatesInsertSqlWithBacktickIdentifiers() {
        TableMeta table = new TableMeta("Orders");
        table.setSchema("Default");
        table.addColumn(new ColumnMeta("ID", "INT"));
        table.addColumn(new ColumnMeta("Name", "STRING"));

        assertEquals(
            "INSERT INTO `default`.`orders` VALUES (?, ?)",
            converter.generateInsertSQL(table)
        );
    }

    @Test
    void rejectsUpsertDeleteAndReplace() {
        TableMeta table = new TableMeta("orders");

        assertThrows(UnsupportedOperationException.class, () -> converter.generateUpsertSQL(table));
        assertThrows(UnsupportedOperationException.class, () -> converter.generateDeleteSQL(table));
        assertThrows(UnsupportedOperationException.class, () -> converter.generateReplaceSQL(table));
    }

    @Test
    void bindsBytesAsBase64ForStringColumns() throws SQLException {
        List<Object> values = new ArrayList<>();
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
            HiveConverterTest.class.getClassLoader(),
            new Class<?>[] { PreparedStatement.class },
            (proxy, method, args) -> {
                if ("setString".equals(method.getName())) {
                    values.add(args[1]);
                    return null;
                }
                return defaultValue(method.getReturnType());
            }
        );

        converter.bindParameter(statement, 1, new ColumnMeta("data", "STRING"), new byte[] { 1, 2, 3 });

        assertEquals(List.of("AQID"), values);
    }

    @Test
    void rejectsBytesForNonStringTargetColumns() {
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
            HiveConverterTest.class.getClassLoader(),
            new Class<?>[] { PreparedStatement.class },
            (proxy, method, args) -> defaultValue(method.getReturnType())
        );

        assertThrows(
            SQLException.class,
            () -> converter.bindParameter(statement, 1, new ColumnMeta("data", "BINARY"), new byte[] { 1 })
        );
    }

    private String normalize(String type) {
        return converter.normalizeSourceColumn(new ColumnMeta("value", type), "MYSQL").getType();
    }

    private String toHive(ColumnMeta column) {
        return converter.toTargetColumnType(column).getType();
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        return null;
    }
}
