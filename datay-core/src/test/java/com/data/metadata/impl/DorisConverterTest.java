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

class DorisConverterTest {

    private final DorisConverter converter = new DorisConverter();

    @Test
    void ignoresSqlServerDefaultConstraintForStringColumn() {
        // SQL Server 的 COLUMN_DEF 会返回 ((0))，Doris 建表时直接忽略默认值
        ColumnMeta column = new ColumnMeta("ddiscountname", "VARCHAR", 50, -1, -1);
        column.setNullable(false);
        column.setDefaultValue("((0))");

        assertEquals(
            "`ddiscountname` VARCHAR(50) NOT NULL",
            converter.generateColumnDDL(column)
        );
    }

    @Test
    void ignoresAllDefaultValues() {
        ColumnMeta empty = new ColumnMeta("remark", "VARCHAR", 50, -1, -1);
        empty.setDefaultValue("((''))");
        assertEquals("`remark` VARCHAR(50)", converter.generateColumnDDL(empty));

        ColumnMeta unicode = new ColumnMeta("status", "VARCHAR", 20, -1, -1);
        unicode.setDefaultValue("(N'待处理')");
        assertEquals("`status` VARCHAR(20)", converter.generateColumnDDL(unicode));

        ColumnMeta createdAt = new ColumnMeta("created_at", "DATETIME");
        createdAt.setDefaultValue("(getdate())");
        assertEquals("`created_at` DATETIME", converter.generateColumnDDL(createdAt));

        ColumnMeta amount = new ColumnMeta("amount", "DECIMAL", 0, 12, 2);
        amount.setDefaultValue("((0.00))");
        assertEquals("`amount` DECIMAL(12,2)", converter.generateColumnDDL(amount));

        ColumnMeta quantity = new ColumnMeta("quantity", "INT");
        quantity.setDefaultValue("((-1))");
        assertEquals("`quantity` INT", converter.generateColumnDDL(quantity));
    }

    @Test
    void preservesDateTimeFractionalSeconds() {
        ColumnMeta wholeSecond = new ColumnMeta("dt", "DATETIME", 19, 19, 0);
        ColumnMeta millis = new ColumnMeta("dt3", "DATETIME", 23, 23, 3);
        ColumnMeta micros = new ColumnMeta("dt6", "DATETIME", 26, 26, 6);
        ColumnMeta dorisInternal = new ColumnMeta("dt6v2", "DATETIMEV2", 26, 26, 6);

        assertEquals("`dt` DATETIME", converter.generateColumnDDL(wholeSecond));
        assertEquals("`dt3` DATETIME(3)", converter.generateColumnDDL(millis));
        assertEquals("`dt6` DATETIME(6)", converter.generateColumnDDL(micros));
        assertEquals("`dt6v2` DATETIME(6)", converter.generateColumnDDL(dorisInternal));
    }

    @Test
    void clampsDateTimeFractionalSecondsToDorisLimit() {
        ColumnMeta nanos = new ColumnMeta("dt9", "DATETIME", 29, 29, 9);
        assertEquals("`dt9` DATETIME(6)", converter.generateColumnDDL(nanos));
    }

    @Test
    void timestampScaleIsPreservedWhenMappedToDateTime() {
        ColumnMeta timestamp = new ColumnMeta("created_at", "TIMESTAMP", 26, 26, 6);

        ColumnMeta target = converter.toTargetColumnType(timestamp);

        assertEquals("DATETIME", target.getType());
        assertEquals(6, target.getScale());
        assertEquals("`created_at` DATETIME(6)", converter.generateColumnDDL(target));
    }

    @Test
    void dorisToDorisAutoCreateKeepsDateTimePrecision() {
        TableMeta source = new TableMeta("t_time_precision", new ArrayList<>(List.of(
            new ColumnMeta("dt", "DATETIME", 19, 19, 0),
            new ColumnMeta("dt3", "DATETIME", 23, 23, 3),
            new ColumnMeta("dt6", "DATETIME", 26, 26, 6)
        )));
        source.setSchema("src_db");
        source.setDbType("doris");

        TableMeta target = DatabaseConverter.convert("doris", "doris", source);
        target.setSchema("dst_db");
        target.setDbType("doris");

        String ddl = DatabaseConverter.generateTableDDL("doris", target);

        assertTrue(ddl.contains("`dt` DATETIME,"), ddl);
        assertTrue(ddl.contains("`dt3` DATETIME(3),"), ddl);
        assertTrue(ddl.contains("`dt6` DATETIME(6)"), ddl);
    }

    @Test
    void upsertUsesPlainInsertForUniqueKeyTable() {
        // Doris 2.x 不支持 MySQL 的 ON DUPLICATE KEY UPDATE 语法；
        // UNIQUE KEY 表上整行 INSERT 本身就是 UPSERT。
        TableMeta table = new TableMeta("t");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        ColumnMeta name = new ColumnMeta("name", "VARCHAR", 50, -1, -1);
        table.addColumn(id);
        table.addColumn(name);

        String sql = converter.generateUpsertSQL(table);

        assertEquals("INSERT INTO t (`id`, `name`) VALUES (?, ?)", sql);
        assertFalse(sql.toUpperCase().contains("ON DUPLICATE KEY"), sql);
        assertFalse(sql.toUpperCase().contains("REPLACE INTO"), sql);
    }

    @Test
    void generatesDefaultDdlWhenNoOptionsProvided() {
        TableMeta table = new TableMeta("t");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        ColumnMeta name = new ColumnMeta("name", "VARCHAR", 50, -1, -1);
        table.addColumn(id);
        table.addColumn(name);

        String ddl = converter.generateTableDDL(table);

        assertEquals(
            "CREATE TABLE IF NOT EXISTS t (\n" +
            "  `id` BIGINT,\n" +
            "  `name` VARCHAR(50)\n" +
            ")\n" +
            "UNIQUE KEY (`id`)\n" +
            "DISTRIBUTED BY HASH(id) BUCKETS 10\n" +
            "PROPERTIES (\n" +
            "    \"replication_num\" = \"1\"\n" +
            ")",
            ddl
        );
    }

    @Test
    void appliesDorisSpecificOptions() {
        TableMeta table = new TableMeta("orders");
        table.setSchema("dw");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        ColumnMeta tenantId = new ColumnMeta("tenant_id", "BIGINT");
        ColumnMeta name = new ColumnMeta("name", "VARCHAR", 50, -1, -1);
        name.setComment("名称");
        ColumnMeta amount = new ColumnMeta("amount", "DECIMAL", 0, 18, 2);
        table.addColumn(id);
        table.addColumn(tenantId);
        table.addColumn(name);
        table.addColumn(amount);
        table.putOption(DorisConverter.OPTION_TABLE_MODEL, "UNIQUE");
        table.putOption(DorisConverter.OPTION_KEY_COLUMNS, "tenant_id,id");
        table.putOption(DorisConverter.OPTION_DISTRIBUTION_TYPE, "HASH");
        table.putOption(DorisConverter.OPTION_DISTRIBUTION_COLUMNS, "tenant_id");
        table.putOption(DorisConverter.OPTION_BUCKETS, "20");
        table.putOption(DorisConverter.OPTION_REPLICATION_NUM, "3");
        table.putOption(DorisConverter.OPTION_COMPRESSION, "ZSTD");
        table.putOption(DorisConverter.OPTION_LIGHT_SCHEMA_CHANGE, "true");
        table.putOption(DorisConverter.OPTION_MERGE_ON_WRITE, "true");
        table.putOption(DorisConverter.OPTION_EXTRA_PROPERTIES, "disable_auto_compaction = false");

        String ddl = converter.generateTableDDL(table);

        assertTrue(ddl.contains("`tenant_id` BIGINT,\n  `id` BIGINT"), ddl);
        assertTrue(ddl.contains("UNIQUE KEY (`tenant_id`, `id`)"), ddl);
        assertTrue(ddl.contains("DISTRIBUTED BY HASH(tenant_id) BUCKETS 20"), ddl);
        assertTrue(ddl.contains("\"replication_num\" = \"3\""), ddl);
        assertTrue(ddl.contains("\"compression\" = \"ZSTD\""), ddl);
        assertTrue(ddl.contains("\"enable_unique_key_merge_on_write\" = \"true\""), ddl);
        assertTrue(ddl.contains("\"disable_auto_compaction\" = \"false\""), ddl);
        assertTrue(ddl.contains("`name` VARCHAR(50) COMMENT '名称'"), ddl);
    }

    @Test
    void supportsDuplicateKeyAndRandomDistribution() {
        TableMeta table = new TableMeta("logs");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        ColumnMeta dt = new ColumnMeta("dt", "DATE");
        ColumnMeta message = new ColumnMeta("message", "STRING");
        table.addColumn(id);
        table.addColumn(dt);
        table.addColumn(message);
        table.putOption(DorisConverter.OPTION_TABLE_MODEL, "DUPLICATE");
        table.putOption(DorisConverter.OPTION_KEY_COLUMNS, "dt,id");
        table.putOption(DorisConverter.OPTION_DISTRIBUTION_TYPE, "RANDOM");
        table.putOption(DorisConverter.OPTION_BUCKETS, "AUTO");

        String ddl = converter.generateTableDDL(table);

        assertTrue(ddl.contains("DUPLICATE KEY (`dt`, `id`)"), ddl);
        assertTrue(ddl.contains("DISTRIBUTED BY RANDOM BUCKETS AUTO"), ddl);
        assertFalse(ddl.contains("UNIQUE KEY"), ddl);
    }

    @Test
    void rejectsUnknownKeyColumn() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.putOption(DorisConverter.OPTION_KEY_COLUMNS, "missing");

        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> converter.generateTableDDL(table)
        );
        assertTrue(error.getMessage().contains("missing"), error.getMessage());
    }

    @Test
    void rejectsMergeOnWriteForDuplicateTable() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.putOption(DorisConverter.OPTION_TABLE_MODEL, "DUPLICATE");
        table.putOption(DorisConverter.OPTION_MERGE_ON_WRITE, "true");

        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> converter.generateTableDDL(table)
        );
        assertTrue(error.getMessage().contains("UNIQUE"), error.getMessage());
    }

    @Test
    void appliesStorageAndCompressionOptions() {
        TableMeta table = new TableMeta("t");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        table.addColumn(id);
        table.putOption(DorisConverter.OPTION_STORAGE_MEDIUM, "HDD");
        table.putOption(DorisConverter.OPTION_STORAGE_COOLDOWN_TIME, "2027-01-01 00:00:00");
        table.putOption(DorisConverter.OPTION_COMPRESSION, "ZSTD");
        table.putOption(DorisConverter.OPTION_LIGHT_SCHEMA_CHANGE, "false");

        String ddl = converter.generateTableDDL(table);

        assertTrue(ddl.contains("\"storage_medium\" = \"HDD\""), ddl);
        assertTrue(ddl.contains("\"storage_cooldown_time\" = \"2027-01-01 00:00:00\""), ddl);
        assertTrue(ddl.contains("\"compression\" = \"ZSTD\""), ddl);
        assertTrue(ddl.contains("\"light_schema_change\" = \"false\""), ddl);
    }

    @Test
    void extraPropertiesSupportMultipleLinesAndEscaping() {
        TableMeta table = new TableMeta("t");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        table.addColumn(id);
        table.putOption(DorisConverter.OPTION_EXTRA_PROPERTIES, "\"enable_profile\" = \"true\"\ncustom_prop = a\"b");

        String ddl = converter.generateTableDDL(table);

        assertTrue(ddl.contains("\"enable_profile\" = \"true\""), ddl);
        assertTrue(ddl.contains("\"custom_prop\" = \"a\\\"b\""), ddl);
    }

    @Test
    void extraPropertiesSupportDottedKeys() {
        TableMeta table = new TableMeta("t");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        table.addColumn(id);
        table.putOption(
            DorisConverter.OPTION_EXTRA_PROPERTIES,
            "dynamic_partition.enable = true\n" +
            "\"dynamic_partition.time_unit\" = \"DAY\"\n" +
            "function_column.sequence_col = update_time"
        );

        String ddl = converter.generateTableDDL(table);

        assertTrue(ddl.contains("\"dynamic_partition.enable\" = \"true\""), ddl);
        assertTrue(ddl.contains("\"dynamic_partition.time_unit\" = \"DAY\""), ddl);
        assertTrue(ddl.contains("\"function_column.sequence_col\" = \"update_time\""), ddl);
    }

    @Test
    void rejectsInvalidTableModel() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.putOption(DorisConverter.OPTION_TABLE_MODEL, "AGGREGATE");

        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> converter.generateTableDDL(table)
        );
        assertTrue(error.getMessage().contains("AGGREGATE"), error.getMessage());
    }

    @Test
    void rejectsUniqueTableWithoutKeyColumns() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.putOption(DorisConverter.OPTION_TABLE_MODEL, "UNIQUE");

        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> converter.generateTableDDL(table)
        );
        assertTrue(error.getMessage().contains("KEY"), error.getMessage());
    }

    @Test
    void rejectsInvalidBuckets() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.putOption(DorisConverter.OPTION_BUCKETS, "0");

        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> converter.generateTableDDL(table)
        );
        assertTrue(error.getMessage().contains("分桶数"), error.getMessage());
    }

    @Test
    void rejectsMalformedExtraProperty() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.putOption(DorisConverter.OPTION_EXTRA_PROPERTIES, "enable_profile");

        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> converter.generateTableDDL(table)
        );
        assertTrue(error.getMessage().contains("key=value"), error.getMessage());
    }

    @Test
    void rejectsInvalidExtraPropertyKey() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.putOption(DorisConverter.OPTION_EXTRA_PROPERTIES, "invalid-key = true");

        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> converter.generateTableDDL(table)
        );
        assertTrue(error.getMessage().contains("invalid-key"), error.getMessage());
    }

    @Test
    void supportsMultipleDistributionColumns() {        TableMeta table = new TableMeta("t");
        ColumnMeta a = new ColumnMeta("a", "BIGINT");
        ColumnMeta b = new ColumnMeta("b", "BIGINT");
        ColumnMeta c = new ColumnMeta("c", "VARCHAR", 20, -1, -1);
        table.addColumn(a);
        table.addColumn(b);
        table.addColumn(c);
        table.putOption(DorisConverter.OPTION_TABLE_MODEL, "DUPLICATE");
        table.putOption(DorisConverter.OPTION_DISTRIBUTION_COLUMNS, "a,b");

        String ddl = converter.generateTableDDL(table);

        assertTrue(ddl.contains("DISTRIBUTED BY HASH(a, b) BUCKETS 10"), ddl);
    }

    @Test
    void rejectsRandomDistributionForUniqueTable() {
        TableMeta table = new TableMeta("t");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        table.addColumn(id);
        table.putOption(DorisConverter.OPTION_DISTRIBUTION_TYPE, "RANDOM");

        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> converter.generateTableDDL(table)
        );
        assertTrue(error.getMessage().contains("DUPLICATE"), error.getMessage());
    }

    @Test
    void primaryKeyColumnsAreMovedToSchemaPrefix() {
        // 复现 "Key columns should be a ordered prefix of the schema" 报错场景：
        // 主键列 sType 位于普通列 didtype 之后，UNIQUE KEY 中 sType 不在列定义前缀位置上。
        TableMeta table = new TableMeta("t");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        ColumnMeta tenantId = new ColumnMeta("tenant_id", "BIGINT");
        tenantId.setPrimaryKey(true);
        ColumnMeta didType = new ColumnMeta("didtype", "VARCHAR", 50, -1, -1);
        ColumnMeta sType = new ColumnMeta("sType", "VARCHAR", 50, -1, -1);
        sType.setPrimaryKey(true);
        table.addColumn(id);
        table.addColumn(tenantId);
        table.addColumn(didType);
        table.addColumn(sType);

        String ddl = converter.generateTableDDL(table);

        // 主键列必须排在所有普通列之前，且保持原有相对顺序
        assertTrue(ddl.indexOf("`stype`") < ddl.indexOf("`didtype`"), ddl);
        assertTrue(ddl.contains("UNIQUE KEY (`id`, `tenant_id`, `stype`)"), ddl);
        assertTrue(ddl.indexOf("`id`") < ddl.indexOf("`stype`"), ddl);
        assertTrue(ddl.indexOf("`tenant_id`") < ddl.indexOf("`stype`"), ddl);
    }

    @Test
    void translatesDdlSchemaToTargetSchema() {
        assertEquals(
            "ALTER TABLE `target`.`t` ADD COLUMN c VARCHAR(20)",
            converter.translateDDL("ALTER TABLE `source`.`t` ADD COLUMN c VARCHAR(20)", "source", "target")
        );
        assertEquals(
            "ALTER TABLE `target`.t ADD COLUMN c INT",
            converter.translateDDL("ALTER TABLE source.t ADD COLUMN c INT", "source", "target")
        );
        // 源库与目标库相同时保持原样
        String sql = "ALTER TABLE test.t ADD COLUMN c INT";
        assertEquals(sql, converter.translateDDL(sql, "test", "test"));
    }

    @Test
    void generatedTableDdlDoesNotContainDefaults() {
        TableMeta table = new TableMeta("discount");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        ColumnMeta name = new ColumnMeta("ddiscountname", "VARCHAR", 50, -1, -1);
        name.setNullable(false);
        name.setDefaultValue("((0))");
        table.addColumn(id);
        table.addColumn(name);

        String ddl = converter.generateTableDDL(table);

        assertFalse(ddl.toUpperCase().contains("DEFAULT"), ddl);
        assertFalse(ddl.contains("(("), ddl);
    }

    @Test
    void appliesPartitionByBeforeDistribution() {
        TableMeta table = new TableMeta("orders");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        ColumnMeta dt = new ColumnMeta("dt", "DATE");
        dt.setPrimaryKey(true);
        table.addColumn(id);
        table.addColumn(dt);
        table.putOption(
            DorisConverter.OPTION_PARTITION_BY,
            "RANGE(`dt`) (PARTITION p202401 VALUES LESS THAN (\"2024-02-01\"))"
        );

        String ddl = converter.generateTableDDL(table);

        assertTrue(
            ddl.contains("PARTITION BY RANGE(`dt`) (PARTITION p202401 VALUES LESS THAN (\"2024-02-01\"))"),
            ddl
        );
        // Doris 语法要求分区子句位于 COMMENT 之后、DISTRIBUTED BY 之前
        assertTrue(ddl.indexOf("PARTITION BY") < ddl.indexOf("DISTRIBUTED BY"), ddl);
    }

    @Test
    void rejectsPartitionExpressionWithSqlSeparators() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.putOption(DorisConverter.OPTION_PARTITION_BY, "RANGE(id) (); DROP TABLE t");

        IllegalArgumentException error = org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> converter.generateTableDDL(table)
        );
        assertTrue(error.getMessage().contains("分区表达式"), error.getMessage());
    }
}
