package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.Test;

class PostgresqlConverterTest {

    private final PostgresqlConverter converter = new PostgresqlConverter();

    @Test
    void duckDbUnboundedVarcharFallsBackToText() {
        ColumnMeta zeroLength = new ColumnMeta("c", "VARCHAR");
        zeroLength.setLength(0);

        ColumnMeta converted = converter.toTargetColumnType(zeroLength, "duckdb");
        assertEquals("TEXT", converted.getType());

        TableMeta table = new TableMeta("t_varchar");
        table.addColumn(converted);
        assertTrue(
            DatabaseConverter.generateTableDDL("postgresql", table).contains("\"c\" TEXT"),
            DatabaseConverter.generateTableDDL("postgresql", table)
        );

        // DuckDB 某些版本会返回 Integer.MAX_VALUE，同样必须保持无界语义
        ColumnMeta unbounded = new ColumnMeta("c", "VARCHAR");
        unbounded.setLength(Integer.MAX_VALUE);
        unbounded.setPrecision(Integer.MAX_VALUE);
        ColumnMeta viaDatabaseConverter = DatabaseConverter.convert("duckdb", "postgresql", unbounded);
        assertEquals("TEXT", viaDatabaseConverter.getType());
    }

    @Test
    void keepsExplicitVarcharLengths() {
        ColumnMeta varchar = new ColumnMeta("c", "VARCHAR");
        varchar.setLength(100);

        ColumnMeta converted = converter.toTargetColumnType(varchar, "duckdb");
        assertEquals("VARCHAR", converted.getType());
        assertEquals(100, converted.getLength());

        TableMeta table = new TableMeta("t_varchar");
        table.addColumn(converted);
        assertTrue(
            DatabaseConverter.generateTableDDL("postgresql", table).contains("\"c\" VARCHAR(100)"),
            DatabaseConverter.generateTableDDL("postgresql", table)
        );
    }
}
