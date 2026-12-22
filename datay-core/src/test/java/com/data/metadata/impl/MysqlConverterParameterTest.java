package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class MysqlConverterParameterTest {

    private final MysqlConverter converter = new MysqlConverter();

    @Test
    void convertsEmptyStringToNullForNullableEnum() {
        ColumnMeta column = enumColumn(true, "ENUM", "enum('eq','in')");

        assertNull(converter.normalizeParameterValue(column, ""));
    }

    @Test
    void detectsEnumFromTypeDefinitionWhenTypeNameIsGeneric() {
        ColumnMeta column = enumColumn(true, "VARCHAR", "enum('eq','in')");

        assertNull(converter.normalizeParameterValue(column, ""));
    }

    @Test
    void keepsNonEmptyEnumValue() {
        ColumnMeta column = enumColumn(true, "ENUM", "enum('eq','in')");

        assertEquals("eq", converter.normalizeParameterValue(column, "eq"));
    }

    @Test
    void keepsEmptyStringForNonNullableEnum() {
        ColumnMeta column = enumColumn(false, "ENUM", "enum('eq','in')");

        assertEquals("", converter.normalizeParameterValue(column, ""));
    }

    @Test
    void keepsEmptyStringForNullableNonEnumColumn() {
        ColumnMeta column = enumColumn(true, "VARCHAR", "varchar(10)");

        assertEquals("", converter.normalizeParameterValue(column, ""));
    }

    @Test
    void keepsNullValueForNullableEnum() {
        ColumnMeta column = enumColumn(true, "ENUM", "enum('eq','in')");

        assertNull(converter.normalizeParameterValue(column, null));
    }

    @Test
    void keepsNullColumnReference() {
        Object value = "";
        assertSame(value, converter.normalizeParameterValue(null, value));
    }

    @Test
    void convertsZeroDateRoundSentinelToStringNullForTemporalColumns() {
        ColumnMeta modifiedTime = temporalColumn("modifiedtime", "TIMESTAMP", false);

        assertNull(converter.normalizeParameterValue(modifiedTime, "0001-01-01 00:00:00"));
        assertNull(converter.normalizeParameterValue(modifiedTime, "0000-00-00 00:00:00"));
        assertNull(converter.normalizeParameterValue(modifiedTime, LocalDateTime.of(1, 1, 1, 0, 0)));
        assertNull(converter.normalizeParameterValue(modifiedTime, Timestamp.valueOf("0001-01-01 00:00:00")));

        ColumnMeta date = temporalColumn("d", "DATE", true);
        assertNull(converter.normalizeParameterValue(date, LocalDate.of(1, 1, 1)));
    }

    @Test
    void keepsValidTemporalValue() {
        ColumnMeta modifiedTime = temporalColumn("modifiedtime", "TIMESTAMP", false);
        LocalDateTime valid = LocalDateTime.of(2022, 7, 7, 18, 35, 42);

        assertEquals(valid, converter.normalizeParameterValue(modifiedTime, valid));
        assertEquals("2022-07-07 18:35:42", converter.normalizeParameterValue(modifiedTime, "2022-07-07 18:35:42"));
    }

    @Test
    void doesNotTreatTimeColumnAsZeroDate() {
        ColumnMeta time = temporalColumn("t", "TIME", false);

        assertEquals("0001-01-01", converter.normalizeParameterValue(time, "0001-01-01"));
    }

    @Test
    void databaseConverterDispatchesByTargetDbType() {
        ColumnMeta column = temporalColumn("modifiedtime", "TIMESTAMP", false);

        assertNull(DatabaseConverter.normalizeParameterValue("mysql", column, "0001-01-01 00:00:00"));
        assertEquals("0001-01-01 00:00:00", DatabaseConverter.normalizeParameterValue("postgresql", column, "0001-01-01 00:00:00"));
    }

    @Test
    void mysqlCompatibleDialectsApplyMysqlNormalization() {
        ColumnMeta enumColumn = enumColumn(true, "ENUM", "enum('eq','in')");
        ColumnMeta timestamp = temporalColumn("modifiedtime", "TIMESTAMP", false);

        for (String dbType : new String[] { "mysql", "mariadb", "tidb", "starrocks", "oceanbase", "polardb" }) {
            assertNull(DatabaseConverter.normalizeParameterValue(dbType, enumColumn, ""), dbType);
            assertNull(DatabaseConverter.normalizeParameterValue(dbType, timestamp, "0001-01-01 00:00:00"), dbType);
        }
    }

    @Test
    void otherDatabasesKeepValuesUnchanged() {
        ColumnMeta enumColumn = enumColumn(true, "ENUM", "enum('eq','in')");
        ColumnMeta timestamp = temporalColumn("modifiedtime", "TIMESTAMP", false);
        String[] otherDbTypes = {
            "postgresql", "kingbase", "gaussdb", "greenplum", "ymatrix", "vertica",
            "oracle", "dm", "sqlserver", "duckdb", "ducklake", "polaris", "clickhouse",
            "doris", "avro", "hana", "tdengine", "trino", "sqlite", "gbase8s", "hive",
            "common", "unknown-db"
        };

        for (String dbType : otherDbTypes) {
            assertEquals("", DatabaseConverter.normalizeParameterValue(dbType, enumColumn, ""), dbType);
            assertEquals(
                "0001-01-01 00:00:00",
                DatabaseConverter.normalizeParameterValue(dbType, timestamp, "0001-01-01 00:00:00"),
                dbType
            );
        }
    }

    private static ColumnMeta enumColumn(boolean nullable, String type, String typeDefinition) {
        ColumnMeta column = new ColumnMeta("compareLogic", type);
        column.setNullable(nullable);
        column.setTypeDefinition(typeDefinition);
        return column;
    }

    private static ColumnMeta temporalColumn(String name, String type, boolean nullable) {
        ColumnMeta column = new ColumnMeta(name, type);
        column.setNullable(nullable);
        return column;
    }
}
