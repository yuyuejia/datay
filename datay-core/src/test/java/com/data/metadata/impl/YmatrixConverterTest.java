package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.Test;

class YmatrixConverterTest {

    @Test
    void defaultDdlMatchesPostgresql() {
        TableMeta table = baseTable();

        String postgresDdl = new PostgresqlConverter().generateTableDDL(table);
        String ymatrixDdl = new YmatrixConverter().generateTableDDL(table);

        assertEquals(postgresDdl, ymatrixDdl);
        assertEquals(postgresDdl, DatabaseConverter.generateTableDDL("ymatrix", table));
    }

    @Test
    void appliesMars3Options() {
        TableMeta table = baseTable();
        table.putOption(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        table.putOption(YmatrixConverter.OPTION_DISTRIBUTION_POLICY, "HASH");
        table.putOption(YmatrixConverter.OPTION_DISTRIBUTION_COLUMNS, "dev_id");
        table.putOption(YmatrixConverter.OPTION_ORDER_BY, "dev_id,ts");
        table.putOption(YmatrixConverter.OPTION_COMPRESSION_TYPE, "ZSTD");
        table.putOption(YmatrixConverter.OPTION_COMPRESSION_LEVEL, "5");
        table.putOption(YmatrixConverter.OPTION_COMPRESS_THRESHOLD, "1200");
        table.putOption(YmatrixConverter.OPTION_UNIQUE_MODE, "true");
        table.putOption(YmatrixConverter.OPTION_ROWSTORE_SIZE, "64");
        table.putOption(YmatrixConverter.OPTION_PREFER_LOAD_MODE, "bulk");
        table.putOption(YmatrixConverter.OPTION_LEVEL_SIZE_AMPLIFIER, "8");
        table.putOption(YmatrixConverter.OPTION_NBUCKETS, "2");

        YmatrixConverter converter = new YmatrixConverter();
        String ddl = converter.generateTableDDL(table);

        assertTrue(ddl.contains("USING MARS3"), ddl);
        assertTrue(
            ddl.contains(
                "WITH (compresstype=ZSTD, compresslevel=5, compress_threshold=1200, uniquemode=true, " +
                "mars3options='rowstore_size=64,prefer_load_mode=bulk,level_size_amplifier=8,nbuckets=2')"
            ),
            ddl
        );
        assertTrue(ddl.contains("DISTRIBUTED BY (\"dev_id\") ORDER BY (\"dev_id\", \"ts\")"), ddl);
    }

    @Test
    void supportsAutoEncodingOptions() {
        TableMeta table = baseTable();
        table.putOption(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        table.putOption(YmatrixConverter.OPTION_COMPRESSION_TYPE, "AUTO");
        table.putOption(YmatrixConverter.OPTION_AUTO_MODE, "1");

        String ddl = new YmatrixConverter().generateTableDDL(table);

        assertTrue(ddl.contains("USING MARS3 WITH (compresstype=AUTO, automode=1)"), ddl);
    }

    @Test
    void supportsDistributionWithoutMars3() {
        TableMeta table = baseTable();
        table.putOption(YmatrixConverter.OPTION_DISTRIBUTION_POLICY, "HASH");
        table.putOption(YmatrixConverter.OPTION_DISTRIBUTION_COLUMNS, "region_id");

        String ddl = new YmatrixConverter().generateTableDDL(table);

        assertFalse(ddl.contains("USING MARS3"), ddl);
        assertTrue(ddl.contains("DISTRIBUTED BY (\"region_id\")"), ddl);

        TableMeta random = baseTable();
        random.putOption(YmatrixConverter.OPTION_DISTRIBUTION_POLICY, "RANDOM");
        assertTrue(new YmatrixConverter().generateTableDDL(random).contains("DISTRIBUTED RANDOMLY"));

        TableMeta replicated = baseTable();
        replicated.putOption(YmatrixConverter.OPTION_DISTRIBUTION_POLICY, "REPLICATED");
        assertTrue(new YmatrixConverter().generateTableDDL(replicated).contains("DISTRIBUTED REPLICATED"));
    }

    @Test
    void rejectsInvalidMars3Combinations() {
        TableMeta orderByWithoutMars3 = baseTable();
        orderByWithoutMars3.putOption(YmatrixConverter.OPTION_ORDER_BY, "id");
        assertThrows(IllegalArgumentException.class, () -> new YmatrixConverter().generateTableDDL(orderByWithoutMars3));

        TableMeta compressionOnHeap = baseTable();
        compressionOnHeap.putOption(YmatrixConverter.OPTION_COMPRESSION_TYPE, "ZSTD");
        assertThrows(IllegalArgumentException.class, () -> new YmatrixConverter().generateTableDDL(compressionOnHeap));

        TableMeta mxCustomWithoutChain = baseTable();
        mxCustomWithoutChain.putOption(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        mxCustomWithoutChain.putOption(YmatrixConverter.OPTION_COMPRESSION_TYPE, "MXCUSTOM");
        assertThrows(IllegalArgumentException.class, () -> new YmatrixConverter().generateTableDDL(mxCustomWithoutChain));

        TableMeta autoModeWithZstd = baseTable();
        autoModeWithZstd.putOption(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        autoModeWithZstd.putOption(YmatrixConverter.OPTION_COMPRESSION_TYPE, "ZSTD");
        autoModeWithZstd.putOption(YmatrixConverter.OPTION_AUTO_MODE, "2");
        assertThrows(IllegalArgumentException.class, () -> new YmatrixConverter().generateTableDDL(autoModeWithZstd));

        TableMeta unknownColumn = baseTable();
        unknownColumn.putOption(YmatrixConverter.OPTION_DISTRIBUTION_POLICY, "HASH");
        unknownColumn.putOption(YmatrixConverter.OPTION_DISTRIBUTION_COLUMNS, "missing");
        assertThrows(IllegalArgumentException.class, () -> new YmatrixConverter().generateTableDDL(unknownColumn));

        TableMeta invalidBuckets = baseTable();
        invalidBuckets.putOption(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        invalidBuckets.putOption(YmatrixConverter.OPTION_NBUCKETS, "200");
        assertThrows(IllegalArgumentException.class, () -> new YmatrixConverter().generateTableDDL(invalidBuckets));
    }

    private TableMeta baseTable() {
        TableMeta table = new TableMeta("metrics");
        table.setSchema("dw");
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        id.setNullable(false);
        table.addColumn(id);
        table.addColumn(new ColumnMeta("dev_id", "BIGINT"));
        table.addColumn(new ColumnMeta("region_id", "BIGINT"));
        ColumnMeta ts = new ColumnMeta("ts", "TIMESTAMP");
        table.addColumn(ts);
        return table;
    }
}
