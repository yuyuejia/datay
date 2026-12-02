package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * MySQL → Oracle 建表模拟验证。
 *
 * <p>MySQL 的 {@code MEDIUMTEXT/MEDIUMBLOB} 以及超长 {@code VARCHAR/DECIMAL} 直接映射到
 * Oracle 会生成超过 Oracle 硬性上限的 DDL（如 {@code VARCHAR2(16777215)}、
 * {@code NUMBER(64)}），导致保存任务时建表失败。本测试校验这些类型会被安全降级。</p>
 */
class MysqlToOracleDdlTest {

    private final OracleConverter converter = new OracleConverter();

    @Test
    void mediumTextAndBlobMapToLob() {
        assertEquals("CLOB", toOracleColumn("MEDIUMTEXT", 16777215).getType());
        assertEquals("BLOB", toOracleColumn("MEDIUMBLOB", 16777215).getType());
        assertEquals("CLOB", toOracleColumn("TINYTEXT", 255).getType());
        assertEquals("BLOB", toOracleColumn("TINYBLOB", 255).getType());
    }

    @Test
    void oversizedVarcharBecomesClob() {
        assertEquals("CLOB", toOracleColumn("VARCHAR", 5000).getType());
    }

    @Test
    void mysqlCharacterLengthIsWidenedToUtf8Mb4Bytes() {
        ColumnMeta varchar = toOracleColumn("VARCHAR", 100);
        assertEquals("VARCHAR2", varchar.getType());
        assertEquals(400, varchar.getLength());

        ColumnMeta max = toOracleColumn("VARCHAR", 1000);
        assertEquals("VARCHAR2", max.getType());
        assertEquals(4000, max.getLength());

        ColumnMeta clob = toOracleColumn("VARCHAR", 1001);
        assertEquals("CLOB", clob.getType());

        ColumnMeta chineseChar = toOracleColumn("CHAR", 500);
        assertEquals("CHAR", chineseChar.getType());
        assertEquals(2000, chineseChar.getLength());
    }

    @Test
    void oversizedVarcharPrimaryKeyFallsBackToMaxVarchar2() {
        // CLOB 不能作为主键，主键列必须保留有长度上限的 VARCHAR2
        ColumnMeta target = toOracleColumn("VARCHAR", 5000, true);

        assertEquals("VARCHAR2", target.getType());
        assertEquals(4000, target.getLength());

        ColumnMeta wideKey = toOracleColumn("VARCHAR", 2000, true);
        assertEquals("VARCHAR2", wideKey.getType());
        assertEquals(4000, wideKey.getLength());
    }

    @Test
    void oversizedCharDegradesBeforeBecomingClob() {
        // 600 个字符最多 2400 字节，超过 CHAR 上限后降级为 VARCHAR2
        ColumnMeta medium = toOracleColumn("CHAR", 600);
        assertEquals("VARCHAR2", medium.getType());
        assertEquals(2400, medium.getLength());

        assertEquals("CLOB", toOracleColumn("CHAR", 1200).getType());
    }

    @Test
    void oversizedBinaryBecomesBlob() {
        assertEquals("BLOB", toOracleColumn("VARBINARY", 3000).getType());
        assertEquals("BLOB", toOracleColumn("BINARY", 3000).getType());
    }

    @Test
    void numberPrecisionIsClampedToOracleLimit() {
        ColumnMeta target = toOracleColumn("DECIMAL", 0, 64, 0);

        assertEquals("NUMBER", target.getType());
        assertEquals(38, target.getPrecision());
    }

    @Test
    void numberScaleIsClampedToPrecision() {
        ColumnMeta target = toOracleColumn("DECIMAL", 0, 64, 50);

        assertEquals(38, target.getPrecision());
        assertEquals(38, target.getScale());
    }

    @Test
    void generatedDdlNeverEmitsIllegalOracleLengthOrPrecision() {
        List<ColumnMeta> columns = new ArrayList<>();
        columns.add(column("id", "BIGINT", 19, 0, 0, true));
        columns.add(column("content", "MEDIUMTEXT", 16777215, 0, 0, false));
        columns.add(column("payload", "MEDIUMBLOB", 16777215, 0, 0, false));
        columns.add(column("long_name", "VARCHAR", 5000, 0, 0, false));
        columns.add(column("amount", "DECIMAL", 0, 64, 0, false));

        TableMeta source = new TableMeta("t_mysql");
        source.setColumns(columns);

        TableMeta target = DatabaseConverter.convert("mysql", "oracle", source);
        target.setSchema("DATAY");
        target.setDbType("oracle");
        target.setTable("t_mysql");

        String ddl = converter.generateTableDDL(target);

        assertTrue(ddl.contains("\"CONTENT\" CLOB"), ddl);
        assertTrue(ddl.contains("\"PAYLOAD\" BLOB"), ddl);
        assertTrue(ddl.contains("\"LONG_NAME\" CLOB"), ddl);
        assertTrue(ddl.contains("\"AMOUNT\" NUMBER(38)"), ddl);
        assertFalse(ddl.contains("16777215"), ddl);
        assertFalse(ddl.contains("VARCHAR2(5000)"), ddl);
        assertFalse(ddl.contains("NUMBER(64"), ddl);
    }

    private ColumnMeta toOracleColumn(String type, int length) {
        return toOracleColumn(type, length, false);
    }

    private ColumnMeta toOracleColumn(String type, int length, boolean primaryKey) {
        return toOracleColumn(type, length, -1, -1, primaryKey);
    }

    private ColumnMeta toOracleColumn(String type, int length, int precision, int scale) {
        return toOracleColumn(type, length, precision, scale, false);
    }

    private ColumnMeta toOracleColumn(String type, int length, int precision, int scale, boolean primaryKey) {
        return DatabaseConverter.convert("mysql", "oracle", column("c", type, length, precision, scale, primaryKey));
    }

    private ColumnMeta column(
        String name,
        String type,
        int length,
        int precision,
        int scale,
        boolean primaryKey
    ) {
        ColumnMeta column = new ColumnMeta(name, type, length, precision, scale);
        column.setPrimaryKey(primaryKey);
        return column;
    }
}
