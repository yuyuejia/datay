package com.data.duckdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DuckDbExtensionsTest {

    @TempDir
    Path tempDir;

    @Test
    void canonicalNameMapsAliases() {
        assertEquals("mysql_scanner", DuckDbExtensions.canonicalName("mysql"));
        assertEquals("postgres_scanner", DuckDbExtensions.canonicalName("postgres"));
        assertEquals("postgres_scanner", DuckDbExtensions.canonicalName("postgresql"));
        assertEquals("sqlite_scanner", DuckDbExtensions.canonicalName("sqlite"));
        assertEquals("httpfs", DuckDbExtensions.canonicalName(" HTTPFS "));
        assertNull(DuckDbExtensions.canonicalName(null));
    }

    @Test
    void findsVersionedLayoutWithGzip() throws Exception {
        Path expected = tempDir.resolve("v1.5.6").resolve("linux_amd64").resolve("httpfs.duckdb_extension.gz");
        Files.createDirectories(expected.getParent());
        Files.createFile(expected);

        Path actual = DuckDbExtensions.findLocalExtension(tempDir, "v1.5.6", "linux_amd64", "httpfs");

        assertEquals(expected.toAbsolutePath().normalize(), actual);
    }

    @Test
    void findsVersionedLayoutWithUncompressedFile() throws Exception {
        Path expected = tempDir.resolve("v1.5.6").resolve("osx_arm64").resolve("mysql_scanner.duckdb_extension");
        Files.createDirectories(expected.getParent());
        Files.createFile(expected);

        Path actual = DuckDbExtensions.findLocalExtension(tempDir, "v1.5.6", "osx_arm64", "mysql");

        assertEquals(expected.toAbsolutePath().normalize(), actual);
    }

    @Test
    void findsFlatLayout() throws Exception {
        Path expected = tempDir.resolve("linux_amd64").resolve("excel.duckdb_extension.gz");
        Files.createDirectories(expected.getParent());
        Files.createFile(expected);

        Path actual = DuckDbExtensions.findLocalExtension(tempDir, "v1.5.6", "linux_amd64", "excel");

        assertEquals(expected.toAbsolutePath().normalize(), actual);
    }

    @Test
    void returnsNullWhenExtensionMissing() {
        assertNull(DuckDbExtensions.findLocalExtension(tempDir, "v1.5.6", "linux_amd64", "httpfs"));
    }
}
