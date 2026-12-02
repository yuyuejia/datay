package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.Test;

/**
 * 数据迁移开启标识符引用后，表名与字段名必须保留调用方给定大小写并加方言引号。
 */
class QuotedIdentifierDdlTest {

    private TableMeta quotedTable() {
        TableMeta table = new TableMeta("OrderItems");
        table.setSchema("app");
        table.setQuoteIdentifiers(true);
        ColumnMeta id = new ColumnMeta("OrderId", "BIGINT");
        id.setPrimaryKey(true);
        table.addColumn(id);
        ColumnMeta userName = new ColumnMeta("UserName", "VARCHAR");
        userName.setLength(50);
        table.addColumn(userName);
        return table;
    }

    @Test
    void mysqlQuotesTableAndColumns() {
        MysqlConverter converter = new MysqlConverter();
        TableMeta table = quotedTable();

        String ddl = converter.generateTableDDL(table);
        assertTrue(ddl.contains("CREATE TABLE app.`OrderItems`"), ddl);
        assertTrue(ddl.contains("`OrderId` BIGINT"), ddl);
        assertTrue(ddl.contains("`UserName` VARCHAR(50)"), ddl);
        assertTrue(ddl.contains("PRIMARY KEY (`OrderId`)"), ddl);

        String insert = converter.generateInsertSQL(table);
        assertTrue(insert.contains("INSERT INTO app.`OrderItems` (`OrderId`, `UserName`)"), insert);
    }

    @Test
    void postgresqlQuotesTableAndColumns() {
        PostgresqlConverter converter = new PostgresqlConverter();
        TableMeta table = quotedTable();

        String ddl = converter.generateTableDDL(table);
        assertTrue(ddl.contains("CREATE TABLE app.\"OrderItems\""), ddl);
        assertTrue(ddl.contains("\"OrderId\" BIGINT"), ddl);
        assertTrue(ddl.contains("\"UserName\" VARCHAR(50)"), ddl);
        assertTrue(ddl.contains("CONSTRAINT \"pk_OrderItems\" PRIMARY KEY (\"OrderId\")"), ddl);

        String insert = converter.generateInsertSQL(table);
        assertTrue(insert.contains("INSERT INTO app.\"OrderItems\" (\"OrderId\", \"UserName\")"), insert);
    }

    @Test
    void oracleQuotesTableAndColumns() {
        OracleConverter converter = new OracleConverter();
        TableMeta table = quotedTable();
        table.setSchema("APP");

        String ddl = converter.generateTableDDL(table);
        assertTrue(ddl.contains("CREATE TABLE APP.\"OrderItems\""), ddl);
        assertTrue(ddl.contains("\"OrderId\""), ddl);
        assertTrue(ddl.contains("\"UserName\""), ddl);
        assertTrue(ddl.contains("CONSTRAINT \"PK_OrderItems\" PRIMARY KEY (\"OrderId\")"), ddl);

        String insert = converter.generateInsertSQL(table);
        assertTrue(insert.contains("INSERT INTO APP.\"OrderItems\" (\"OrderId\", \"UserName\")"), insert);
    }

    @Test
    void dmQuotesTableAndColumns() {
        DmConverter converter = new DmConverter();
        TableMeta table = quotedTable();
        table.setSchema("APP");

        String ddl = converter.generateTableDDL(table);
        assertTrue(ddl.contains("CREATE TABLE \"APP\".\"OrderItems\""), ddl);
        assertTrue(ddl.contains("CONSTRAINT \"PK_OrderItems\" PRIMARY KEY (\"OrderId\")"), ddl);
    }

    @Test
    void duckDbQuotesTableAndColumns() {
        DuckDBConverter converter = new DuckDBConverter();
        TableMeta table = quotedTable();
        table.setSchema(null);

        String ddl = converter.generateTableDDL(table);
        assertTrue(ddl.contains("CREATE TABLE \"OrderItems\""), ddl);
        assertTrue(ddl.contains("\"OrderId\" BIGINT"), ddl);
        assertTrue(ddl.contains("\"UserName\" VARCHAR"), ddl);
        assertTrue(ddl.contains("PRIMARY KEY (\"OrderId\")"), ddl);

        String insert = converter.generateInsertSQL(table);
        assertTrue(insert.contains("INSERT OR REPLACE INTO \"OrderItems\" (\"OrderId\", \"UserName\")"), insert);
    }

    @Test
    void dorisQuotesTableAndColumns() {
        DorisConverter converter = new DorisConverter();
        TableMeta table = quotedTable();

        String ddl = converter.generateTableDDL(table);
        assertTrue(ddl.contains("CREATE TABLE IF NOT EXISTS app.`OrderItems`"), ddl);
        assertTrue(ddl.contains("`OrderId` BIGINT"), ddl);
        assertTrue(ddl.contains("`UserName` VARCHAR(50)"), ddl);
    }
}
