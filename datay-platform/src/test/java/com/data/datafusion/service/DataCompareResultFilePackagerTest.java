package com.data.datafusion.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.service.DataCompareResultFilePackager.PackagedFile;
import com.data.datafusion.service.dto.DataCompareResultDTO;
import com.data.datafusion.service.dto.DataCompareTableResultDTO;
import com.data.file.FileStorageStrategy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

class DataCompareResultFilePackagerTest {

    @Test
    void shouldPackageAllTableSummariesInTableOrder() throws Exception {
        FileStorageStrategy storage = mock(FileStorageStrategy.class);
        Map<String, byte[]> files = Map.of(
            "out/summary_0.csv",
            "summary-0".getBytes(StandardCharsets.UTF_8),
            "out/summary_1.csv",
            "summary-1".getBytes(StandardCharsets.UTF_8)
        );
        mockStorage(storage, files);
        DataCompareResultFilePackager packager = new DataCompareResultFilePackager(storage);

        DataCompareResultDTO result = new DataCompareResultDTO();
        result.setTables(
            new ArrayList<>(
                List.of(
                    table(1, "customers", "customers_bak", "out/diff_1.parquet", "out/summary_1.csv"),
                    table(0, "orders", "orders_bak", "out/diff_0.csv", "out/summary_0.csv")
                )
            )
        );

        List<PackagedFile> packaged = packager.resolveFiles(result, true);
        assertEquals(2, packaged.size());
        assertEquals("001_orders__orders_bak_summary_0.csv", packaged.get(0).entryName());
        assertEquals("002_customers__customers_bak_summary_1.csv", packaged.get(1).entryName());

        Map<String, byte[]> entries = writeZip(packager, packaged);
        assertEquals(List.of(packaged.get(0).entryName(), packaged.get(1).entryName()), new ArrayList<>(entries.keySet()));
        assertArrayEquals("summary-0".getBytes(StandardCharsets.UTF_8), entries.get(packaged.get(0).entryName()));
        assertArrayEquals("summary-1".getBytes(StandardCharsets.UTF_8), entries.get(packaged.get(1).entryName()));
    }

    @Test
    void shouldPackageDiffFilesAndSkipMissingOnes() throws Exception {
        FileStorageStrategy storage = mock(FileStorageStrategy.class);
        mockStorage(storage, Map.of("out/diff_0.csv", "diff-0".getBytes(StandardCharsets.UTF_8)));
        DataCompareResultFilePackager packager = new DataCompareResultFilePackager(storage);

        DataCompareResultDTO result = new DataCompareResultDTO();
        result.setTables(
            new ArrayList<>(
                List.of(
                    table(0, "orders", "orders_bak", "out/diff_0.csv", "out/summary_0.csv"),
                    table(1, "missing", "missing_bak", "out/diff_missing.csv", "out/summary_missing.csv")
                )
            )
        );

        List<PackagedFile> packaged = packager.resolveFiles(result, false);
        assertEquals(1, packaged.size());
        assertEquals("001_orders__orders_bak_diff_0.csv", packaged.get(0).entryName());
        Map<String, byte[]> entries = writeZip(packager, packaged);
        assertArrayEquals("diff-0".getBytes(StandardCharsets.UTF_8), entries.get(packaged.get(0).entryName()));
    }

    @Test
    void shouldReturnEmptyWhenNoFilesExist() {
        FileStorageStrategy storage = mock(FileStorageStrategy.class);
        when(storage.exists(anyString())).thenReturn(false);
        DataCompareResultFilePackager packager = new DataCompareResultFilePackager(storage);

        DataCompareResultDTO result = new DataCompareResultDTO();
        result.setTables(new ArrayList<>(List.of(table(0, "orders", "orders_bak", "out/diff.csv", "out/summary.csv"))));

        assertTrue(packager.resolveFiles(result, false).isEmpty());
        assertTrue(packager.resolveFiles(result, true).isEmpty());
    }

    @Test
    void shouldSanitizeTableNamesInEntryNames() throws Exception {
        FileStorageStrategy storage = mock(FileStorageStrategy.class);
        mockStorage(
            storage,
            Map.of(
                "out/a/diff_0.csv",
                "a".getBytes(StandardCharsets.UTF_8),
                "out/b/diff_0.csv",
                "b".getBytes(StandardCharsets.UTF_8)
            )
        );
        DataCompareResultFilePackager packager = new DataCompareResultFilePackager(storage);
        DataCompareResultDTO result = new DataCompareResultDTO();
        result.setTables(
            new ArrayList<>(
                List.of(
                    table(0, "a/b:c", "right?", "out/a/diff_0.csv", null),
                    table(1, "a/b:c", "right?", "out/b/diff_0.csv", null)
                )
            )
        );

        List<PackagedFile> packaged = packager.resolveFiles(result, false);
        assertEquals(2, packaged.size());
        assertEquals("001_a_b_c__right__diff_0.csv", packaged.get(0).entryName());
        assertEquals("002_a_b_c__right__diff_0.csv", packaged.get(1).entryName());

        DataCompareResultDTO duplicateTables = new DataCompareResultDTO();
        duplicateTables.setTables(
            new ArrayList<>(
                List.of(
                    table(0, "orders", "orders_bak", "out/a/diff_0.csv", null),
                    table(1, "orders", "orders_bak", "out/b/diff_0.csv", null)
                )
            )
        );
        List<PackagedFile> duplicates = packager.resolveFiles(duplicateTables, false);
        assertEquals("001_orders__orders_bak_diff_0.csv", duplicates.get(0).entryName());
        assertEquals("002_orders__orders_bak_diff_0.csv", duplicates.get(1).entryName());
        assertEquals(2, writeZip(packager, duplicates).size());
    }

    private static DataCompareTableResultDTO table(
        int index,
        String leftTable,
        String rightTable,
        String resultPath,
        String summaryPath
    ) {
        DataCompareTableResultDTO table = new DataCompareTableResultDTO();
        table.setIndex(index);
        table.setLeftTable(leftTable);
        table.setRightTable(rightTable);
        table.setResultPath(resultPath);
        table.setSummaryPath(summaryPath);
        return table;
    }

    private static void mockStorage(FileStorageStrategy storage, Map<String, byte[]> files) {
        when(storage.exists(anyString())).thenAnswer(invocation -> files.containsKey(invocation.getArgument(0, String.class)));
        when(storage.download(anyString()))
            .thenAnswer(invocation -> new ByteArrayInputStream(files.get(invocation.getArgument(0, String.class))));
    }

    private static Map<String, byte[]> writeZip(DataCompareResultFilePackager packager, List<PackagedFile> files)
        throws Exception {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        packager.writeZip(files, outputStream);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zipInputStream = new ZipInputStream(new ByteArrayInputStream(outputStream.toByteArray()))) {
            ZipEntry entry;
            while ((entry = zipInputStream.getNextEntry()) != null) {
                entries.put(entry.getName(), zipInputStream.readAllBytes());
                zipInputStream.closeEntry();
            }
        }
        return entries;
    }
}
