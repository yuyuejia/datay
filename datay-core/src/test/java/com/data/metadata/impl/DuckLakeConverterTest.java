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

    /**
     * Oracle 的 NUMBER 未声明精度时（如 MLOG$ 的 XID$$）JDBC 返回 precision=0、scale=-127。
     * 若生成裸 DECIMAL，DuckDB 会退化为 DECIMAL(18,3)，写入 19 位以上的值时报
     * {@code invalid decimal precision, max expected: 18}。
     */
    @Test
    void mapsOracleNumberWithoutPrecisionToExplicitDecimal() {
        ColumnMeta source = new ColumnMeta("XID$$", "NUMBER");
        source.setPrecision(0);
        source.setScale(-127);

        ColumnMeta target = DatabaseConverter.convert("oracle", "ducklake", source);
        assertEquals("DECIMAL", target.getType());
        assertEquals(38, target.getPrecision());
        assertEquals(10, target.getScale());

        // DDL 必须带明确精度，不能是裸 DECIMAL
        String columnDdl = new DuckLakeConverter().generateColumnDDL(target);
        assertEquals("XID$$ DECIMAL(38,10)", columnDdl);

        ColumnMeta noMeta = new ColumnMeta("XID$$", "DECIMAL");
        noMeta.setPrecision(0);
        noMeta.setScale(-1);
        assertTrue(new DuckLakeConverter().generateColumnDDL(noMeta).contains("DECIMAL(38,10)"));
    }

    @Test
    void mapsOracleMlogTableToExplicitDecimalDdl() {
        TableMeta source = new TableMeta("MLOG$_T_RGJJ_DJB");
        source.addColumn(new ColumnMeta("ID", "NUMBER", 12, 12, 0));
        source.addColumn(new ColumnMeta("SNAPTIME$$", "DATE", 7, -1, -1));
        source.addColumn(new ColumnMeta("DMLTYPE$$", "VARCHAR2", 1, -1, -1));
        source.addColumn(new ColumnMeta("OLD_NEW$$", "VARCHAR2", 1, -1, -1));
        source.addColumn(new ColumnMeta("CHANGE_VECTOR$$", "RAW", 255, -1, -1));
        ColumnMeta xid = new ColumnMeta("XID$$", "NUMBER");
        xid.setPrecision(0);
        xid.setScale(-127);
        source.addColumn(xid);

        TableMeta target = DatabaseConverter.convert("oracle", "ducklake", source);
        target.setCatalog("ducklake");
        target.setSchema("main");
        target.setTable("mlog$_t_rgjj_djb");
        String ddl = new DuckLakeConverter().generateTableDDL(target);

        assertTrue(ddl.contains("ID BIGINT"), ddl);
        assertTrue(ddl.contains("XID$$ DECIMAL(38,10)"), ddl);
        assertFalse(ddl.contains("XID$$ DECIMAL,"), ddl);
    }

    @Test
    void mapsOnlyOracleDateToTimestampToKeepTime() {
        // Oracle DATE 含时分秒，映射为 TIMESTAMP；其他库的 DATE 只有日期，保持 DATE。
        ColumnMeta oracleDate = DatabaseConverter.convert("oracle", "ducklake", new ColumnMeta("SNAPTIME$$", "DATE"));
        assertEquals("TIMESTAMP", oracleDate.getType());
        assertEquals("SNAPTIME$$ TIMESTAMP", new DuckLakeConverter().generateColumnDDL(oracleDate));

        assertEquals("DATE", DatabaseConverter.convert("mysql", "ducklake", new ColumnMeta("d", "DATE")).getType());
        assertEquals("DATE", DatabaseConverter.convert("postgresql", "ducklake", new ColumnMeta("d", "DATE")).getType());
        assertEquals("DATE", DatabaseConverter.convert("duckdb", "ducklake", new ColumnMeta("d", "DATE")).getType());
        assertEquals(
            "TIMESTAMP",
            DatabaseConverter.convert("oracle", "ducklake", new ColumnMeta("ts", "TIMESTAMP")).getType()
        );
    }

    @Test
    void mapsOracleRawToBlob() {
        // Oracle RAW 是二进制类型，映射为 BLOB 以保留原始字节
        ColumnMeta oracleRaw = DatabaseConverter.convert(
            "oracle",
            "ducklake",
            new ColumnMeta("CHANGE_VECTOR$$", "RAW", 255, -1, -1)
        );
        assertEquals("BLOB", oracleRaw.getType());
        assertEquals("CHANGE_VECTOR$$ BLOB", new DuckLakeConverter().generateColumnDDL(oracleRaw));

        // 非 Oracle 源保持原有 RAW -> VARCHAR 映射
        assertEquals("VARCHAR", new DuckLakeConverter().toTargetColumnType(new ColumnMeta("raw_col", "RAW")).getType());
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
