package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import java.util.List;
import org.junit.jupiter.api.Test;

class StarRocksConverterTest {

    private static final StarRocksConverter converter = new StarRocksConverter();

    @Test
    void mysqlToStarRocksAutoDdlOmitsMysqlOnlyColumnClauses() {
        TableMeta source = new TableMeta("bank_1001");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        id.setNullable(false);
        id.setAutoIncrement(true);
        source.addColumn(id);

        ColumnMeta name = new ColumnMeta("name", "VARCHAR", 64, 64, 0);
        name.setNullable(false);
        name.setCharacterSet("utf8mb4");
        name.setCollation("utf8mb4_general_ci");
        name.setDefaultDefinition("'unknown'");
        source.addColumn(name);

        ColumnMeta updatedAt = new ColumnMeta("updated_at", "TIMESTAMP");
        updatedAt.setNullable(false);
        updatedAt.setScale(6);
        updatedAt.setDefaultDefinition("CURRENT_TIMESTAMP(6)");
        updatedAt.setExtra("DEFAULT_GENERATED on update CURRENT_TIMESTAMP(6)");
        source.addColumn(updatedAt);

        ColumnMeta amount = new ColumnMeta("amount", "DECIMAL");
        amount.setPrecision(12);
        amount.setScale(2);
        source.addColumn(amount);

        source.setDbType("mysql");

        TableMeta target = DatabaseConverter.convert("mysql", "starrocks", source);
        target.setSchema("tmp");
        target.setDbType("starrocks");

        ColumnMeta convertedId = target.columns().get(0);
        assertFalse(convertedId.isAutoIncrement());
        ColumnMeta convertedName = target.columns().get(1);
        assertNull(convertedName.getCharacterSet());
        assertNull(convertedName.getCollation());
        assertNull(convertedName.getDefaultDefinition());
        assertNull(convertedName.getExtra());

        String ddl = DatabaseConverter.generateTableDDL("starrocks", target);
        assertTrue(ddl.contains("CREATE TABLE IF NOT EXISTS tmp.bank_1001"), ddl);
        assertTrue(ddl.contains("`id` BIGINT NOT NULL"), ddl);
        assertTrue(ddl.contains("`name` VARCHAR(256) NOT NULL"), ddl);
        assertTrue(ddl.contains("`updated_at` DATETIME NOT NULL"), ddl);
        assertTrue(ddl.contains("`amount` DECIMAL(12,2)"), ddl);
        assertTrue(ddl.contains("PRIMARY KEY (`id`)"), ddl);
        assertTrue(ddl.contains("DISTRIBUTED BY HASH(`id`) BUCKETS 10"), ddl);
        assertTrue(ddl.contains("\"replication_num\" = \"1\""), ddl);

        assertFalse(ddl.contains("CHARACTER SET"), ddl);
        assertFalse(ddl.contains("COLLATE"), ddl);
        assertFalse(ddl.contains("AUTO_INCREMENT"), ddl);
        assertFalse(ddl.contains("ON UPDATE"), ddl);
        assertFalse(ddl.contains("DEFAULT"), ddl);
        assertFalse(ddl.contains("DATETIME(6)"), ddl);
    }

    @Test
    void starRocksUsesDedicatedConverterButKeepsMysqlParameterNormalization() {
        assertNotNull(DatabaseConverter.getConverter("starrocks"));
        assertTrue(DatabaseConverter.getConverter("starrocks") instanceof StarRocksConverter);
        assertFalse(DatabaseConverter.getConverter("starrocks") == DatabaseConverter.getConverter("mysql"));

        ColumnMeta timestamp = new ColumnMeta("modifiedtime", "TIMESTAMP");
        assertNull(
            DatabaseConverter.normalizeParameterValue("starrocks", timestamp, "0001-01-01 00:00:00")
        );
        assertNotNull(DatabaseConverter.normalizeParameterValue("mysql", timestamp, "2024-01-01 00:00:00"));
    }

    @Test
    void primaryKeyColumnsAreMovedToFrontAndForcedNotNull() {
        TableMeta table = new TableMeta("t_scattered_pk");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.addColumn(new ColumnMeta("didtype", "VARCHAR", 50, 50, 0));
        ColumnMeta sType = new ColumnMeta("stype", "VARCHAR", 50, 50, 0);
        sType.setPrimaryKey(true);
        table.addColumn(sType);
        ColumnMeta tenantId = new ColumnMeta("tenant_id", "BIGINT");
        tenantId.setPrimaryKey(true);
        table.addColumn(tenantId);
        table.addColumn(new ColumnMeta("amount", "DECIMAL", 0, 10, 2));
        ColumnMeta idColumn = table.columns().get(0);
        idColumn.setPrimaryKey(true);

        String ddl = converter.generateTableDDL(table);

        assertTrue(
            ddl.contains(
                "  `id` BIGINT NOT NULL,\n" +
                "  `stype` VARCHAR(50) NOT NULL,\n" +
                "  `tenant_id` BIGINT NOT NULL,\n" +
                "  `didtype` VARCHAR(50),\n" +
                "  `amount` DECIMAL(10,2)"
            ),
            ddl
        );
        assertTrue(ddl.contains("PRIMARY KEY (`id`, `stype`, `tenant_id`)"), ddl);
    }

    @Test
    void tableWithoutPrimaryKeyUsesDuplicateModelAndNullableColumns() {
        TableMeta table = new TableMeta("t_no_pk");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.addColumn(new ColumnMeta("name", "VARCHAR", 64, 64, 0));

        String ddl = converter.generateTableDDL(table);

        assertEquals(
            "CREATE TABLE IF NOT EXISTS t_no_pk (\n" +
            "  `id` BIGINT,\n" +
            "  `name` VARCHAR(64)\n" +
            ")\n" +
            "DISTRIBUTED BY HASH(`id`) BUCKETS 10\n" +
            "PROPERTIES (\n" +
            "    \"replication_num\" = \"1\"\n" +
            ")",
            ddl
        );
    }

    @Test
    void mapsMysqlUnsignedAndWideTypesToStarRocksTypes() {
        assertEquals("LARGEINT", DatabaseConverter.convert("mysql", "starrocks", new ColumnMeta("c", "BIGINT UNSIGNED")).getType());
        assertEquals("BIGINT", DatabaseConverter.convert("mysql", "starrocks", new ColumnMeta("c", "INT UNSIGNED")).getType());
        assertEquals("INT", DatabaseConverter.convert("mysql", "starrocks", new ColumnMeta("c", "SMALLINT UNSIGNED")).getType());
        assertEquals("SMALLINT", DatabaseConverter.convert("mysql", "starrocks", new ColumnMeta("c", "TINYINT UNSIGNED")).getType());
        assertEquals("INT", DatabaseConverter.convert("mysql", "starrocks", new ColumnMeta("c", "MEDIUMINT")).getType());
        ColumnMeta longText = DatabaseConverter.convert("mysql", "starrocks", new ColumnMeta("c", "LONGTEXT"));
        assertEquals("VARCHAR", longText.getType());
        assertEquals(1_048_576, longText.getLength());

        ColumnMeta text = DatabaseConverter.convert("mysql", "starrocks", new ColumnMeta("c", "TEXT"));
        text.setNullable(false);
        assertEquals("`c` VARCHAR(1048576) NOT NULL", converter.generateColumnDDL(text));

        ColumnMeta longVarchar = new ColumnMeta("c", "VARCHAR");
        longVarchar.setLength(2_000_000);
        ColumnMeta convertedVarchar = DatabaseConverter.convert("mysql", "starrocks", longVarchar);
        assertTrue(
            converter.generateColumnDDL(convertedVarchar).startsWith("`c` VARCHAR(1048576)"),
            converter.generateColumnDDL(convertedVarchar)
        );

        ColumnMeta decimal = new ColumnMeta("c", "DECIMAL");
        decimal.setPrecision(65);
        decimal.setScale(30);
        assertEquals("`c` DECIMAL(38,30)", converter.generateColumnDDL(decimal));
    }

    @Test
    void appliesStarRocksOptionsAndIgnoresMysqlSecondaryIndexes() {
        TableMeta table = new TableMeta("orders");
        table.setSchema("dw");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        ColumnMeta tenantId = new ColumnMeta("tenant_id", "BIGINT");
        ColumnMeta name = new ColumnMeta("name", "VARCHAR", 50, 50, 0);
        name.setComment("名称");
        table.addColumn(id);
        table.addColumn(tenantId);
        table.addColumn(name);
        table.putOption(StarRocksConverter.OPTION_TABLE_MODEL, "UNIQUE");
        table.putOption(StarRocksConverter.OPTION_KEY_COLUMNS, "tenant_id,id");
        table.putOption(StarRocksConverter.OPTION_DISTRIBUTION_TYPE, "HASH");
        table.putOption(StarRocksConverter.OPTION_DISTRIBUTION_COLUMNS, "tenant_id");
        table.putOption(StarRocksConverter.OPTION_BUCKETS, "20");
        table.putOption(StarRocksConverter.OPTION_REPLICATION_NUM, "3");
        table.putOption(StarRocksConverter.OPTION_COMPRESSION, "ZSTD");
        table.putOption(StarRocksConverter.OPTION_MERGE_ON_WRITE, "true");
        table.putOption(StarRocksConverter.OPTION_EXTRA_PROPERTIES, "dynamic_partition.enable = true");

        com.data.metadata.IndexMeta index = new com.data.metadata.IndexMeta("idx_name");
        index.addColumn("name");
        table.setIndexes(List.of(index));

        String ddl = converter.generateTableDDL(table);

        assertTrue(ddl.contains("CREATE TABLE IF NOT EXISTS dw.orders"), ddl);
        assertTrue(ddl.contains("`tenant_id` BIGINT NOT NULL,\n  `id` BIGINT NOT NULL"), ddl);
        assertTrue(ddl.contains("UNIQUE KEY (`tenant_id`, `id`)"), ddl);
        assertTrue(ddl.contains("DISTRIBUTED BY HASH(`tenant_id`) BUCKETS 20"), ddl);
        assertTrue(ddl.contains("\"replication_num\" = \"3\""), ddl);
        assertTrue(ddl.contains("\"compression\" = \"ZSTD\""), ddl);
        assertTrue(ddl.contains("\"enable_unique_key_merge_on_write\" = \"true\""), ddl);
        assertTrue(ddl.contains("\"dynamic_partition.enable\" = \"true\""), ddl);
        assertTrue(ddl.contains("`name` VARCHAR(50) COMMENT '名称'"), ddl);
        assertFalse(ddl.contains("KEY `idx_name`"), ddl);
        assertFalse(ddl.contains("idx_name"), ddl);
    }

    @Test
    void supportsDuplicateModelRandomDistributionAndQuotedIdentifiers() {
        TableMeta table = new TableMeta("OrderItems");
        table.setSchema("app");
        table.setQuoteIdentifiers(true);
        ColumnMeta dt = new ColumnMeta("OrderDate", "DATE");
        ColumnMeta orderId = new ColumnMeta("OrderId", "BIGINT");
        table.addColumn(orderId);
        table.addColumn(dt);
        table.putOption(StarRocksConverter.OPTION_TABLE_MODEL, "DUPLICATE");
        table.putOption(StarRocksConverter.OPTION_KEY_COLUMNS, "OrderDate,OrderId");
        table.putOption(StarRocksConverter.OPTION_DISTRIBUTION_TYPE, "RANDOM");

        String ddl = converter.generateTableDDL(table);

        assertTrue(ddl.contains("CREATE TABLE IF NOT EXISTS app.`OrderItems`"), ddl);
        assertTrue(ddl.contains("`OrderDate` DATE NOT NULL,\n  `OrderId` BIGINT NOT NULL"), ddl);
        assertTrue(ddl.contains("DUPLICATE KEY (`OrderDate`, `OrderId`)"), ddl);
        assertTrue(ddl.contains("DISTRIBUTED BY RANDOM BUCKETS 10"), ddl);
        assertTrue(
            converter.generateInsertSQL(table).contains("INSERT INTO app.`OrderItems` (`OrderId`, `OrderDate`) VALUES (?, ?)"),
            converter.generateInsertSQL(table)
        );
    }

    @Test
    void upsertAndReplaceUseInsertForPrimaryKeyOverwrite() {
        TableMeta table = new TableMeta("t");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        table.addColumn(id);
        table.addColumn(new ColumnMeta("name", "VARCHAR", 20, 20, 0));

        assertEquals("INSERT INTO t (`id`, `name`) VALUES (?, ?)", converter.generateUpsertSQL(table));
        assertEquals("INSERT INTO t (`id`, `name`) VALUES (?, ?)", converter.generateReplaceSQL(table));
    }

    @Test
    void rejectsInvalidStarRocksOptions() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.putOption(StarRocksConverter.OPTION_TABLE_MODEL, "AGGREGATE");
        assertThrows(IllegalArgumentException.class, () -> converter.generateTableDDL(table));

        TableMeta withoutKeys = new TableMeta("t");
        withoutKeys.addColumn(new ColumnMeta("id", "BIGINT"));
        withoutKeys.putOption(StarRocksConverter.OPTION_TABLE_MODEL, "PRIMARY");
        assertThrows(IllegalArgumentException.class, () -> converter.generateTableDDL(withoutKeys));

        TableMeta unique = new TableMeta("t");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        unique.addColumn(id);
        unique.addColumn(new ColumnMeta("name", "VARCHAR", 20, 20, 0));
        unique.putOption(StarRocksConverter.OPTION_TABLE_MODEL, "UNIQUE");
        unique.putOption(StarRocksConverter.OPTION_DISTRIBUTION_COLUMNS, "name");
        assertThrows(IllegalArgumentException.class, () -> converter.generateTableDDL(unique));

        TableMeta random = new TableMeta("t");
        ColumnMeta id2 = new ColumnMeta("id", "BIGINT");
        id2.setPrimaryKey(true);
        random.addColumn(id2);
        random.putOption(StarRocksConverter.OPTION_DISTRIBUTION_TYPE, "RANDOM");
        assertThrows(IllegalArgumentException.class, () -> converter.generateTableDDL(random));

        TableMeta badBuckets = new TableMeta("t");
        badBuckets.addColumn(new ColumnMeta("id", "BIGINT"));
        badBuckets.putOption(StarRocksConverter.OPTION_BUCKETS, "0");
        assertThrows(IllegalArgumentException.class, () -> converter.generateTableDDL(badBuckets));
    }

    @Test
    void mapsUnboundedDecimalToExplicitPrecisionAndScale() {
        ColumnMeta pgNumeric = DatabaseConverter.convert("postgresql", "starrocks", new ColumnMeta("c", "NUMERIC"));
        assertEquals("`c` DECIMAL(38,10)", converter.generateColumnDDL(pgNumeric));

        ColumnMeta oracleNumber = new ColumnMeta("c", "NUMBER");
        oracleNumber.setPrecision(0);
        oracleNumber.setScale(-127);
        ColumnMeta convertedOracle = converter.toTargetColumnType(oracleNumber, "oracle");
        assertEquals("DECIMAL", convertedOracle.getType());
        assertEquals(38, convertedOracle.getPrecision());
        assertEquals(10, convertedOracle.getScale());
        assertEquals("`c` DECIMAL(38,10)", converter.generateColumnDDL(convertedOracle));

        ColumnMeta explicitScale = new ColumnMeta("c", "DECIMAL");
        explicitScale.setPrecision(0);
        explicitScale.setScale(6);
        ColumnMeta convertedScale = converter.toTargetColumnType(explicitScale, "oracle");
        assertEquals(38, convertedScale.getPrecision());
        assertEquals(6, convertedScale.getScale());
        assertEquals("`c` DECIMAL(38,6)", converter.generateColumnDDL(convertedScale));
    }

    @Test
    void widensCharacterLengthsToUtf8BytesForAllSources() {
        ColumnMeta mysqlVarchar = DatabaseConverter.convert(
            "mysql", "starrocks", new ColumnMeta("c", "VARCHAR", 100, 100, 0)
        );
        assertEquals("VARCHAR", mysqlVarchar.getType());
        assertEquals(400, mysqlVarchar.getLength());

        ColumnMeta oracleVarchar = DatabaseConverter.convert(
            "oracle", "starrocks", new ColumnMeta("c", "VARCHAR2", 100, 100, 0)
        );
        assertEquals("VARCHAR", oracleVarchar.getType());
        assertEquals(400, oracleVarchar.getLength());

        ColumnMeta pgVarchar = DatabaseConverter.convert(
            "postgresql", "starrocks", new ColumnMeta("c", "VARCHAR", 100, 100, 0)
        );
        assertEquals("VARCHAR", pgVarchar.getType());
        assertEquals(400, pgVarchar.getLength());

        ColumnMeta charColumn = DatabaseConverter.convert(
            "mysql", "starrocks", new ColumnMeta("c", "CHAR", 50, 50, 0)
        );
        assertEquals("CHAR", charColumn.getType());
        assertEquals(200, charColumn.getLength());

        // CHAR(64) 按 4 倍放大为 256 字节，超过 StarRocks CHAR 上限 255，降级为 VARCHAR。
        ColumnMeta charOverflow = DatabaseConverter.convert(
            "mysql", "starrocks", new ColumnMeta("c", "CHAR", 64, 64, 0)
        );
        assertEquals("VARCHAR", charOverflow.getType());
        assertEquals(256, charOverflow.getLength());

        ColumnMeta wideChar = DatabaseConverter.convert(
            "mysql", "starrocks", new ColumnMeta("c", "CHAR", 200, 200, 0)
        );
        assertEquals("VARCHAR", wideChar.getType());
        assertEquals(800, wideChar.getLength());

        ColumnMeta clamped = DatabaseConverter.convert(
            "mysql", "starrocks", new ColumnMeta("c", "VARCHAR", 500_000, 500_000, 0)
        );
        assertEquals(1_048_576, clamped.getLength());
    }

    @Test
    void mapsBinaryTypesToStarRocksVarbinary() {
        for (String sourceDb : new String[] { "mysql", "postgresql", "oracle" }) {
            for (String type : new String[] { "BINARY", "VARBINARY", "BLOB", "TINYBLOB", "MEDIUMBLOB",
                "LONGBLOB", "BYTEA", "RAW", "LONG RAW" }) {
                ColumnMeta source = new ColumnMeta("c", type);
                source.setLength(16);
                ColumnMeta target = converter.toTargetColumnType(source, sourceDb);
                assertEquals("VARBINARY", target.getType(), sourceDb + " " + type);
            }
        }
        ColumnMeta blob = new ColumnMeta("c", "BLOB");
        blob.setLength(0);
        assertEquals("`c` VARBINARY", converter.generateColumnDDL(converter.toTargetColumnType(blob, "mysql")));

        ColumnMeta raw = new ColumnMeta("c", "RAW");
        raw.setLength(16);
        assertEquals("`c` VARBINARY(16)", converter.generateColumnDDL(converter.toTargetColumnType(raw, "oracle")));
    }

    @Test
    void sqliteDoesNotInheritMysqlCharacterSetClause() {
        TableMeta table = new TableMeta("t_sqlite");
        ColumnMeta name = new ColumnMeta("name", "VARCHAR", 64, 64, 0);
        name.setCharacterSet("utf8mb4");
        name.setCollation("utf8mb4_general_ci");
        table.addColumn(name);
        table.setDbType("sqlite");

        String ddl = DatabaseConverter.generateTableDDL("sqlite", table);
        assertFalse(ddl.contains("CHARACTER SET"), ddl);
        assertFalse(ddl.contains("COLLATE"), ddl);
        assertTrue(ddl.contains("`name` VARCHAR(64)"), ddl);
    }
}
