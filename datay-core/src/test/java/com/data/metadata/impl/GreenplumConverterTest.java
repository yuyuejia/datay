package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.Test;

class GreenplumConverterTest {

    @Test
    void defaultDdlMatchesPostgresql() {
        TableMeta table = baseTable();

        String postgresDdl = new PostgresqlConverter().generateTableDDL(table);
        String greenplumDdl = new GreenplumConverter().generateTableDDL(table);

        assertEquals(postgresDdl, greenplumDdl);
        assertEquals(postgresDdl, DatabaseConverter.generateTableDDL("greenplum", table));
    }

    @Test
    void appliesHashDistribution() {
        TableMeta table = baseTable();
        table.putOption(GreenplumConverter.OPTION_DISTRIBUTION_POLICY, "HASH");
        table.putOption(GreenplumConverter.OPTION_DISTRIBUTION_COLUMNS, "region_id,id");

        String ddl = new GreenplumConverter().generateTableDDL(table);

        assertTrue(ddl.endsWith("DISTRIBUTED BY (\"region_id\", \"id\");"), ddl);
    }

    @Test
    void appliesRandomAndReplicatedDistribution() {
        TableMeta random = baseTable();
        random.putOption(GreenplumConverter.OPTION_DISTRIBUTION_POLICY, "RANDOM");
        assertTrue(new GreenplumConverter().generateTableDDL(random).endsWith("DISTRIBUTED RANDOMLY;"));

        TableMeta replicated = baseTable();
        replicated.putOption(GreenplumConverter.OPTION_DISTRIBUTION_POLICY, "REPLICATED");
        assertTrue(new GreenplumConverter().generateTableDDL(replicated).endsWith("DISTRIBUTED REPLICATED;"));
    }

    @Test
    void appliesAppendOptimizedStorageAndCompression() {
        TableMeta table = baseTable();
        table.putOption(GreenplumConverter.OPTION_STORAGE_MODE, "AO_COLUMN");
        table.putOption(GreenplumConverter.OPTION_COMPRESS_TYPE, "ZSTD");
        table.putOption(GreenplumConverter.OPTION_COMPRESS_LEVEL, "5");
        table.putOption(GreenplumConverter.OPTION_BLOCK_SIZE, "65536");

        String ddl = new GreenplumConverter().generateTableDDL(table);

        assertTrue(
            ddl.contains(
                ") WITH (appendoptimized=true, orientation=column, compresstype=ZSTD, compresslevel=5, blocksize=65536);"
            ),
            ddl
        );
    }

    @Test
    void rejectsInvalidStorageCombinations() {
        TableMeta compressionOnHeap = baseTable();
        compressionOnHeap.putOption(GreenplumConverter.OPTION_COMPRESS_TYPE, "ZSTD");
        assertThrows(IllegalArgumentException.class, () -> new GreenplumConverter().generateTableDDL(compressionOnHeap));

        TableMeta rleOnRow = baseTable();
        rleOnRow.putOption(GreenplumConverter.OPTION_STORAGE_MODE, "AO_ROW");
        rleOnRow.putOption(GreenplumConverter.OPTION_COMPRESS_TYPE, "RLE_TYPE");
        assertThrows(IllegalArgumentException.class, () -> new GreenplumConverter().generateTableDDL(rleOnRow));

        TableMeta badBlockSize = baseTable();
        badBlockSize.putOption(GreenplumConverter.OPTION_STORAGE_MODE, "AO_ROW");
        badBlockSize.putOption(GreenplumConverter.OPTION_BLOCK_SIZE, "10000");
        assertThrows(IllegalArgumentException.class, () -> new GreenplumConverter().generateTableDDL(badBlockSize));
    }

    @Test
    void rejectsInvalidDistribution() {
        TableMeta missingColumns = baseTable();
        missingColumns.putOption(GreenplumConverter.OPTION_DISTRIBUTION_POLICY, "HASH");
        assertThrows(IllegalArgumentException.class, () -> new GreenplumConverter().generateTableDDL(missingColumns));

        TableMeta unknownColumn = baseTable();
        unknownColumn.putOption(GreenplumConverter.OPTION_DISTRIBUTION_POLICY, "HASH");
        unknownColumn.putOption(GreenplumConverter.OPTION_DISTRIBUTION_COLUMNS, "missing");
        assertThrows(IllegalArgumentException.class, () -> new GreenplumConverter().generateTableDDL(unknownColumn));
    }

    private TableMeta baseTable() {
        TableMeta table = new TableMeta("orders");
        table.setSchema("dw");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        id.setNullable(false);
        table.addColumn(id);
        ColumnMeta regionId = new ColumnMeta("region_id", "BIGINT");
        table.addColumn(regionId);
        ColumnMeta amount = new ColumnMeta("amount", "DECIMAL");
        amount.setPrecision(18);
        amount.setScale(2);
        table.addColumn(amount);
        return table;
    }
}
