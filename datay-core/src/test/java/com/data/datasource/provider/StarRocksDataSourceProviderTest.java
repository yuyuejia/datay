package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.StarRocksConverter;
import org.junit.jupiter.api.Test;

class StarRocksDataSourceProviderTest {

    @Test
    void primaryKeyColumnsAreMarkedAsPrimaryKey() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.addColumn(new ColumnMeta("name", "VARCHAR", 50, -1, -1));

        String ddl =
            "CREATE TABLE `t` (\n" +
            "  `id` bigint(20) NOT NULL,\n" +
            "  `name` varchar(50) NULL\n" +
            ") ENGINE=OLAP\n" +
            "PRIMARY KEY(`id`)\n" +
            "DISTRIBUTED BY HASH(`id`) BUCKETS 4";

        StarRocksDataSourceProvider.applyKeyFromDdl(table, ddl);

        assertTrue(table.columns().get(0).isPrimaryKey(), "id 应为 PRIMARY KEY 列");
        assertFalse(table.columns().get(1).isPrimaryKey(), "name 不是主键列");
        assertEquals(
            "PRIMARY",
            table.getOptions().get(StarRocksConverter.OPTION_TABLE_MODEL),
            "应记录表模型供 Stream Load 判断删除语义"
        );
    }

    @Test
    void uniqueKeyColumnsAreMarkedAsPrimaryKey() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));
        table.addColumn(new ColumnMeta("tenant_id", "BIGINT"));

        String ddl =
            "CREATE TABLE `t` (\n" +
            "  `id` bigint(20) NOT NULL,\n" +
            "  `tenant_id` bigint(20) NOT NULL\n" +
            ") ENGINE=OLAP\n" +
            "UNIQUE KEY(`id`, `tenant_id`)\n" +
            "DISTRIBUTED BY HASH(`id`) BUCKETS 4";

        StarRocksDataSourceProvider.applyKeyFromDdl(table, ddl);

        assertTrue(table.columns().get(0).isPrimaryKey(), "id 应为 UNIQUE KEY 列");
        assertTrue(table.columns().get(1).isPrimaryKey(), "tenant_id 应为 UNIQUE KEY 列");
        assertEquals(
            "UNIQUE",
            table.getOptions().get(StarRocksConverter.OPTION_TABLE_MODEL),
            "UNIQUE KEY 模型不具备 Stream Load __op='delete' 语义"
        );
    }

    @Test
    void duplicateKeyTableKeepsNoPrimaryKey() {
        TableMeta table = new TableMeta("t");
        table.addColumn(new ColumnMeta("id", "BIGINT"));

        String ddl =
            "CREATE TABLE `t` (`id` bigint(20)) ENGINE=OLAP\n" +
            "DUPLICATE KEY(`id`)\n" +
            "DISTRIBUTED BY HASH(`id`) BUCKETS 4";

        StarRocksDataSourceProvider.applyKeyFromDdl(table, ddl);

        assertFalse(table.columns().get(0).isPrimaryKey(), "DUPLICATE KEY 表没有唯一主键语义");
    }
}
