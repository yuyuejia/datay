package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import org.junit.jupiter.api.Test;

/**
 * PostgreSQL/Kingbase 自动建表时，默认值格式必须与 JDBC 元数据返回的表达式形态保持一致。
 */
class PostgresqlConverterDefaultValueTest {

    private final PostgresqlConverter converter = new PostgresqlConverter();

    private static ColumnMeta varcharColumn(String defaultValue) {
        ColumnMeta column = new ColumnMeta("status", "VARCHAR", 10, 0, 0);
        column.setDefaultValue(defaultValue);
        return column;
    }

    @Test
    void keepsKingbaseCastDefaultAsExpression() {
        String ddl = converter.generateColumnDDL(varcharColumn("'0'::CHARACTER VARYING"));

        assertTrue(ddl.contains("DEFAULT '0'::CHARACTER VARYING"), ddl);
        assertFalse(ddl.contains("''0'"), ddl);
    }

    @Test
    void keepsPostgresCastDefaultsAsExpressions() {
        assertTrue(converter.generateColumnDDL(varcharColumn("NULL::text")).contains("DEFAULT NULL::text"));
        assertTrue(converter.generateColumnDDL(varcharColumn("'abc'::text")).contains("DEFAULT 'abc'::text"));
        assertTrue(converter.generateColumnDDL(varcharColumn("ARRAY[]::text[]")).contains("DEFAULT ARRAY[]::text[]"));
    }

    @Test
    void keepsFunctionDefaultsAsExpressions() {
        String ddl = converter.generateColumnDDL(varcharColumn("now()"));

        assertTrue(ddl.contains("DEFAULT now()"), ddl);
        assertFalse(ddl.contains("'now()'"), ddl);
    }

    @Test
    void quotesPlainLiteralDefaults() {
        assertTrue(converter.generateColumnDDL(varcharColumn("0")).contains("DEFAULT '0'"));
        assertTrue(converter.generateColumnDDL(varcharColumn("a::b")).contains("DEFAULT 'a::b'"));
        assertTrue(converter.generateColumnDDL(varcharColumn("O'Reilly")).contains("DEFAULT 'O''Reilly'"));
    }

    @Test
    void keepsKingbaseBpcharLength() {
        ColumnMeta column = new ColumnMeta("code", "BPCHAR", 3, 0, 0);
        column.setDefaultValue("'A'::BPCHAR");

        String ddl = converter.generateColumnDDL(column);

        assertTrue(ddl.contains("\"code\" BPCHAR(3)"), ddl);
        assertTrue(ddl.contains("DEFAULT 'A'::BPCHAR"), ddl);
    }
}
