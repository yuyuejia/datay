package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.data.metadata.ColumnMeta;
import org.junit.jupiter.api.Test;

class StreamJdbcOutputEnumTest {

    @Test
    void convertsEmptyStringToNullForNullableEnum() {
        ColumnMeta column = enumColumn(true, "ENUM", "enum('eq','in')");

        assertNull(StreamJdbcOutput.normalizeParameterValue(column, ""));
    }

    @Test
    void detectsEnumFromTypeDefinitionWhenTypeNameIsGeneric() {
        ColumnMeta column = enumColumn(true, "VARCHAR", "enum('eq','in')");

        assertNull(StreamJdbcOutput.normalizeParameterValue(column, ""));
    }

    @Test
    void keepsNonEmptyEnumValue() {
        ColumnMeta column = enumColumn(true, "ENUM", "enum('eq','in')");

        assertEquals("eq", StreamJdbcOutput.normalizeParameterValue(column, "eq"));
    }

    @Test
    void keepsEmptyStringForNonNullableEnum() {
        ColumnMeta column = enumColumn(false, "ENUM", "enum('eq','in')");

        assertEquals("", StreamJdbcOutput.normalizeParameterValue(column, ""));
    }

    @Test
    void keepsEmptyStringForNullableNonEnumColumn() {
        ColumnMeta column = enumColumn(true, "VARCHAR", "varchar(10)");

        assertEquals("", StreamJdbcOutput.normalizeParameterValue(column, ""));
    }

    @Test
    void keepsNullValueForNullableEnum() {
        ColumnMeta column = enumColumn(true, "ENUM", "enum('eq','in')");

        assertNull(StreamJdbcOutput.normalizeParameterValue(column, null));
    }

    @Test
    void keepsNullColumnReference() {
        Object value = "";
        assertSame(value, StreamJdbcOutput.normalizeParameterValue(null, value));
    }

    private static ColumnMeta enumColumn(boolean nullable, String type, String typeDefinition) {
        ColumnMeta column = new ColumnMeta("compareLogic", type);
        column.setNullable(nullable);
        column.setTypeDefinition(typeDefinition);
        return column;
    }
}
