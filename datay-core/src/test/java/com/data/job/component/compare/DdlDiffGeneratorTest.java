package com.data.job.component.compare;

import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DdlDiffGeneratorTest {

    @Test
    void shouldGenerateAddColumnDdl() {
        TableMeta source = table(
            "src",
            "orders",
            idColumn(true),
            amountColumn(),
            column("new_col", "VARCHAR", 32, 0, 0, false, false, "'new'", null)
        );
        TableMeta target = table("dst", "orders", idColumn(true), amountColumn());

        List<String> statements = DdlDiffGenerator.generate(source, target, "mysql", "mysql", false);

        assertEquals(1, statements.size());
        assertTrue(statements.get(0).contains("ALTER TABLE `dst`.`orders` ADD COLUMN `new_col`"));
        assertTrue(statements.get(0).contains("VARCHAR(32)"));
        assertTrue(statements.get(0).contains("NOT NULL"));
        assertTrue(statements.get(0).contains("DEFAULT 'new'"));
    }

    @Test
    void shouldGenerateModifyColumnDdlForTypeAndCommentDifference() {
        TableMeta source = table(
            "src",
            "orders",
            idColumn(true),
            column("remark", "VARCHAR", 64, 0, 0, false, false, "'new-default'", "source comment")
        );
        TableMeta target = table(
            "dst",
            "orders",
            idColumn(true),
            column("remark", "VARCHAR", 32, 0, 0, true, false, null, "target comment")
        );

        List<String> statements = DdlDiffGenerator.generate(source, target, "mysql", "mysql", false);

        assertEquals(1, statements.size());
        assertTrue(statements.get(0).contains("ALTER TABLE `dst`.`orders` MODIFY COLUMN `remark`"));
        assertTrue(statements.get(0).contains("VARCHAR(64)"));
        assertTrue(statements.get(0).contains("NOT NULL"));
        assertTrue(statements.get(0).contains("DEFAULT 'new-default'"));
        assertTrue(statements.get(0).contains("COMMENT 'source comment'"));
    }

    @Test
    void shouldGenerateDropColumnDdlOnlyWhenEnabled() {
        TableMeta source = table("src", "orders", idColumn(true), amountColumn());
        TableMeta target = table(
            "dst",
            "orders",
            idColumn(true),
            amountColumn(),
            column("old_col", "INT", 0, 10, 0, true, false, null, null)
        );

        assertTrue(DdlDiffGenerator.generate(source, target, "mysql", "mysql", false).isEmpty());

        List<String> statements = DdlDiffGenerator.generate(source, target, "mysql", "mysql", true);
        assertEquals(1, statements.size());
        assertTrue(statements.get(0).contains("ALTER TABLE `dst`.`orders` DROP COLUMN `old_col`"));
    }

    @Test
    void shouldGeneratePrimaryKeyDdl() {
        TableMeta source = table(
            "src",
            "orders",
            idColumn(true),
            column("order_no", "VARCHAR", 32, 0, 0, false, true, null, null)
        );
        TableMeta target = table(
            "dst",
            "orders",
            idColumn(true),
            column("order_no", "VARCHAR", 32, 0, 0, false, false, null, null)
        );

        List<String> statements = DdlDiffGenerator.generate(source, target, "mysql", "mysql", false);

        assertEquals(2, statements.size());
        assertTrue(statements.get(0).contains("DROP PRIMARY KEY"));
        assertTrue(statements.get(1).contains("ADD PRIMARY KEY") && statements.get(1).contains("`id`, `order_no`"));
    }

    @Test
    void shouldReturnEmptyWhenSchemasAreIdentical() {
        TableMeta source = table("src", "orders", idColumn(true), amountColumn());
        TableMeta target = table("dst", "orders", idColumn(true), amountColumn());

        List<String> statements = DdlDiffGenerator.generate(source, target, "mysql", "mysql", true);

        assertTrue(statements.isEmpty(), "相同结构不应生成 DDL");
    }

    @Test
    void shouldSkipUnsupportedDatabaseTypes() {
        TableMeta source = table("src", "orders", idColumn(true));
        TableMeta target = table("dst", "orders", idColumn(true));

        assertTrue(DdlDiffGenerator.generate(source, target, "mysql", "duckdb", false).isEmpty());
        assertTrue(DdlDiffGenerator.supports("mysql", "mysql"));
        assertTrue(DdlDiffGenerator.supports("oracle", "mysql"));
        assertTrue(DdlDiffGenerator.supports("postgresql", "postgresql"));
        assertTrue(DdlDiffGenerator.supports("oracle", "dm"));
        assertFalse(DdlDiffGenerator.supports("mysql", "duckdb"));
        assertFalse(DdlDiffGenerator.supports("unknown", "mysql"));
    }

    @Test
    void shouldGeneratePostgresColumnDdl() {
        ColumnMeta sourceName = column("name", "VARCHAR", 64, 0, 0, false, false, "'new'", "source comment");
        sourceName.setDefaultValue("new");
        TableMeta source = table(
            "src",
            "orders",
            column("id", "INTEGER", 0, 10, 0, false, true, null, null),
            sourceName,
            column("amount", "NUMERIC", 0, 18, 2, true, false, null, null),
            column("new_col", "TEXT", 0, 0, 0, true, false, null, null)
        );
        TableMeta target = table(
            "dst",
            "orders",
            column("id", "INTEGER", 0, 10, 0, false, true, null, null),
            column("name", "VARCHAR", 32, 0, 0, true, false, null, "target comment"),
            column("amount", "NUMERIC", 0, 18, 1, true, false, null, null),
            column("old_col", "TEXT", 0, 0, 0, true, false, null, null)
        );

        String ddl = String.join("\n", DdlDiffGenerator.generate(source, target, "postgresql", "postgresql", true));

        assertTrue(ddl.contains("ADD COLUMN \"new_col\" TEXT"), ddl);
        assertTrue(ddl.contains("ALTER COLUMN \"name\" TYPE VARCHAR(64)"), ddl);
        assertTrue(ddl.contains("ALTER COLUMN \"name\" SET NOT NULL"), ddl);
        assertTrue(ddl.contains("ALTER COLUMN \"name\" SET DEFAULT 'new'"), ddl);
        assertTrue(ddl.contains("ALTER COLUMN \"amount\" TYPE NUMERIC(18,2)"), ddl);
        assertTrue(ddl.contains("DROP COLUMN \"old_col\""), ddl);
        assertTrue(ddl.contains("COMMENT ON COLUMN \"dst\".\"orders\".\"name\" IS 'source comment'"), ddl);
    }

    @Test
    void shouldGenerateOracleColumnDdl() {
        TableMeta source = table(
            "SRC",
            "ORDERS",
            column("ID", "NUMBER", 0, 10, 0, false, true, null, null),
            column("NAME", "VARCHAR2", 64, 0, 0, false, false, null, "source comment"),
            column("FIXED_COL", "VARCHAR2", 64, 0, 0, false, false, null, null),
            column("NULLABLE_COL", "VARCHAR2", 32, 0, 0, true, false, null, null),
            column("NEW_COL", "VARCHAR2", 32, 0, 0, true, false, null, null)
        );
        TableMeta target = table(
            "DST",
            "ORDERS",
            column("ID", "NUMBER", 0, 10, 0, false, true, null, null),
            column("NAME", "VARCHAR2", 32, 0, 0, true, false, null, "target comment"),
            column("FIXED_COL", "VARCHAR2", 32, 0, 0, false, false, null, null),
            column("NULLABLE_COL", "VARCHAR2", 32, 0, 0, false, false, null, null),
            column("OLD_COL", "VARCHAR2", 32, 0, 0, true, false, null, null)
        );

        String ddl = String.join("\n", DdlDiffGenerator.generate(source, target, "oracle", "oracle", true));

        assertTrue(ddl.contains("ADD (\"NEW_COL\" VARCHAR2(32))"), ddl);
        assertTrue(ddl.contains("MODIFY (\"NAME\" VARCHAR2(64) NOT NULL)"), ddl);
        assertTrue(ddl.contains("MODIFY (\"FIXED_COL\" VARCHAR2(64))"), ddl);
        assertTrue(ddl.contains("MODIFY (\"NULLABLE_COL\" VARCHAR2(32) NULL)"), ddl);
        assertTrue(ddl.contains("DROP COLUMN \"OLD_COL\""), ddl);
        assertTrue(ddl.contains("COMMENT ON COLUMN \"DST\".\"ORDERS\".\"NAME\" IS 'source comment'"), ddl);
    }

    @Test
    void shouldGenerateSqlServerColumnDdl() {
        TableMeta source = table(
            "dbo",
            "orders",
            column("id", "INT", 0, 10, 0, false, true, null, null),
            column("name", "NVARCHAR", 64, 0, 0, false, false, null, null),
            column("amount", "DECIMAL", 0, 18, 2, false, false, null, null),
            column("new_col", "NVARCHAR", 32, 0, 0, true, false, null, null)
        );
        TableMeta target = table(
            "dbo",
            "orders",
            column("id", "INT", 0, 10, 0, false, true, null, null),
            column("name", "NVARCHAR", 32, 0, 0, true, false, null, null),
            column("amount", "DECIMAL", 0, 18, 1, true, false, null, null),
            column("old_col", "INT", 0, 10, 0, true, false, null, null)
        );

        String ddl = String.join("\n", DdlDiffGenerator.generate(source, target, "sqlserver", "sqlserver", true));

        assertTrue(ddl.contains("ALTER TABLE [dbo].[orders] ADD [new_col] NVARCHAR(32)"), ddl);
        assertTrue(ddl.contains("ALTER TABLE [dbo].[orders] ALTER COLUMN [name] NVARCHAR(64) NOT NULL"), ddl);
        assertTrue(ddl.contains("ALTER TABLE [dbo].[orders] ALTER COLUMN [amount] DECIMAL(18,2) NOT NULL"), ddl);
        assertTrue(ddl.contains("ALTER TABLE [dbo].[orders] DROP COLUMN [old_col]"), ddl);
    }

    private TableMeta table(String schema, String tableName, ColumnMeta... columns) {
        TableMeta table = new TableMeta();
        table.setDbType("mysql");
        table.setSchema(schema);
        table.setTable(tableName);
        for (ColumnMeta column : columns) {
            table.addColumn(column);
        }
        return table;
    }

    private ColumnMeta idColumn(boolean primaryKey) {
        ColumnMeta id = column("id", "BIGINT", 0, 19, 0, false, primaryKey, null, null);
        return id;
    }

    private ColumnMeta amountColumn() {
        return column("amount", "DECIMAL", 0, 18, 2, false, false, null, null);
    }

    private ColumnMeta column(
        String name,
        String type,
        int length,
        int precision,
        int scale,
        boolean nullable,
        boolean primaryKey,
        String defaultDefinition,
        String comment
    ) {
        ColumnMeta column = new ColumnMeta(name, type, length, precision, scale);
        column.setNullable(nullable);
        column.setPrimaryKey(primaryKey);
        column.setDefaultDefinition(defaultDefinition);
        column.setComment(comment);
        return column;
    }
}
