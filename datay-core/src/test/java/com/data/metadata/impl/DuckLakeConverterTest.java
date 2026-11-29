package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.Test;

import java.util.List;

class DuckLakeConverterTest {

    @Test
    void mapsSqlServerPhysicalTypesWithoutDegradingToVarchar() {
        DuckLakeConverter converter = new DuckLakeConverter();
        assertEquals("FLOAT", converter.toTargetColumnType(new ColumnMeta("c", "real")).getType());
        assertEquals("TIMESTAMP", converter.toTargetColumnType(new ColumnMeta("c", "datetime2")).getType());
        assertEquals("TIMESTAMP", converter.toTargetColumnType(new ColumnMeta("c", "smalldatetime")).getType());
        assertEquals("TIMESTAMP", converter.toTargetColumnType(new ColumnMeta("c", "datetimeoffset")).getType());
        assertEquals("VARCHAR", converter.toTargetColumnType(new ColumnMeta("c", "ntext")).getType());
        assertEquals("BLOB", converter.toTargetColumnType(new ColumnMeta("c", "image")).getType());
    }

    @Test
    void convertsSqlServerPhysicalTypesThroughDatabaseConverter() {
        assertEquals("FLOAT", DatabaseConverter.convert("sqlserver", "ducklake", new ColumnMeta("c", "real")).getType());
        assertEquals("TIMESTAMP", DatabaseConverter.convert("sqlserver", "ducklake", new ColumnMeta("c", "datetime2")).getType());
        assertEquals(
            "TIMESTAMP",
            DatabaseConverter.convert("sqlserver", "ducklake", new ColumnMeta("c", "smalldatetime")).getType()
        );
        assertEquals(
            "TIMESTAMP",
            DatabaseConverter.convert("sqlserver", "ducklake", new ColumnMeta("c", "datetimeoffset")).getType()
        );
    }

    @Test
    void keepsDecimalPrecisionWhenConvertingSqlServerDecimal() {
        ColumnMeta decimal = new ColumnMeta("amount", "DECIMAL");
        decimal.setPrecision(18);
        decimal.setScale(4);
        ColumnMeta converted = DatabaseConverter.convert("sqlserver", "ducklake", decimal);
        assertEquals("DECIMAL", converted.getType());
        assertEquals(18, converted.getPrecision());
        assertEquals(4, converted.getScale());
    }

    @Test
    void appliesDuckLakeTableOptions() {
        TableMeta table = new TableMeta("events");
        table.setCatalog("ducklake");
        table.setSchema("main");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.addColumn(new ColumnMeta("payload", "VARCHAR"));
        table.putOption(DuckLakeConverter.OPTION_PARQUET_COMPRESSION, "zstd");
        table.putOption(DuckLakeConverter.OPTION_PARQUET_COMPRESSION_LEVEL, "5");
        table.putOption(DuckLakeConverter.OPTION_PARQUET_ROW_GROUP_SIZE, "1000");
        table.putOption(DuckLakeConverter.OPTION_TARGET_FILE_SIZE, "512MB");
        table.putOption(DuckLakeConverter.OPTION_DATA_INLINING_ROW_LIMIT, "0");
        table.putOption(DuckLakeConverter.OPTION_SORT_ON_INSERT, "true");
        table.putOption(DuckLakeConverter.OPTION_PER_THREAD_OUTPUT, "false");
        table.putOption(DuckLakeConverter.OPTION_AUTO_COMPACT, "false");
        table.putOption(DuckLakeConverter.OPTION_HIVE_FILE_PATTERN, "false");

        DuckLakeConverter converter = new DuckLakeConverter();
        String ddl = converter.generateTableDDL(table);

        assertFalse(ddl.contains("WITH ("), ddl);
        assertEquals(
            List.of(
                "CALL ducklake.set_option('parquet_compression', 'zstd', schema => 'main', table_name => 'events')",
                "CALL ducklake.set_option('parquet_compression_level', 5, schema => 'main', table_name => 'events')",
                "CALL ducklake.set_option('parquet_row_group_size', 1000, schema => 'main', table_name => 'events')",
                "CALL ducklake.set_option('target_file_size', '512MB', schema => 'main', table_name => 'events')",
                "CALL ducklake.set_option('data_inlining_row_limit', 0, schema => 'main', table_name => 'events')",
                "CALL ducklake.set_option('sort_on_insert', true, schema => 'main', table_name => 'events')",
                "CALL ducklake.set_option('per_thread_output', false, schema => 'main', table_name => 'events')",
                "CALL ducklake.set_option('auto_compact', false, schema => 'main', table_name => 'events')",
                "CALL ducklake.set_option('hive_file_pattern', false, schema => 'main', table_name => 'events')"
            ),
            converter.generatePostCreateStatements(table)
        );
    }

    @Test
    void rejectsInvalidDuckLakeOptions() {
        TableMeta badCompression = new TableMeta("t");
        badCompression.addColumn(new ColumnMeta("id", "BIGINT"));
        badCompression.putOption(DuckLakeConverter.OPTION_PARQUET_COMPRESSION, "gzip2");
        assertThrows(IllegalArgumentException.class, () -> new DuckLakeConverter().generatePostCreateStatements(badCompression));

        TableMeta badSize = new TableMeta("t");
        badSize.addColumn(new ColumnMeta("id", "BIGINT"));
        badSize.putOption(DuckLakeConverter.OPTION_TARGET_FILE_SIZE, "512");
        assertThrows(IllegalArgumentException.class, () -> new DuckLakeConverter().generatePostCreateStatements(badSize));

        TableMeta badLevel = new TableMeta("t");
        badLevel.addColumn(new ColumnMeta("id", "BIGINT"));
        badLevel.putOption(DuckLakeConverter.OPTION_PARQUET_COMPRESSION_LEVEL, "99");
        assertThrows(IllegalArgumentException.class, () -> new DuckLakeConverter().generatePostCreateStatements(badLevel));
    }

    @Test
    void generatesDuckLakeCatalogQualifiedDdl() {        TableMeta table = new TableMeta("customers");
        table.setCatalog("ducklake");
        table.setSchema("main");
        ColumnMeta id = new ColumnMeta("id", "INT");
        id.setNullable(false);
        table.addColumn(id);
        ColumnMeta amount = new ColumnMeta("amount", "DECIMAL");
        amount.setPrecision(18);
        amount.setScale(4);
        table.addColumn(amount);

        String ddl = new DuckLakeConverter().generateTableDDL(table);
        assertTrue(ddl.startsWith("CREATE TABLE ducklake.main.customers"));
        assertTrue(ddl.contains("amount DECIMAL(18,4)"));
    }
}
