package com.data.datasource.provider.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * MySQL Connector/J 对 DATETIME(3)/TIME(3) 返回 DECIMAL_DIGITS=0，
 * 需要从 COLUMN_SIZE 推导小数秒精度。
 */
public class JdbcMetadataTest {

    @Test
    public void shouldDeriveFractionalSecondScaleFromColumnSize() {
        assertEquals(3, JdbcMetadata.resolveTemporalScale("DATETIME", 23));
        assertEquals(6, JdbcMetadata.resolveTemporalScale("DATETIME", 26));
        assertEquals(3, JdbcMetadata.resolveTemporalScale("DATETIMEV2", 23));
        assertEquals(6, JdbcMetadata.resolveTemporalScale("DATETIMEV2", 26));
        assertEquals(3, JdbcMetadata.resolveTemporalScale("TIMESTAMP", 23));
        assertEquals(3, JdbcMetadata.resolveTemporalScale("TIME", 12));
        assertEquals(6, JdbcMetadata.resolveTemporalScale("TIME", 15));
    }

    @Test
    public void shouldNotAddScaleForWholeSecondsOrUnknownTypes() {
        assertEquals(0, JdbcMetadata.resolveTemporalScale("DATETIME", 19));
        assertEquals(0, JdbcMetadata.resolveTemporalScale("TIME", 8));
        assertEquals(0, JdbcMetadata.resolveTemporalScale("TIMESTAMP WITH TIME ZONE", 35));
    }

    @Test
    public void shouldEscapeJdbcSearchPatternWildcards() throws Exception {
        DatabaseMetaData metaData = (DatabaseMetaData) Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] { DatabaseMetaData.class },
            (proxy, method, args) -> {
                if ("getSearchStringEscape".equals(method.getName())) {
                    return "\\";
                }
                throw new UnsupportedOperationException(method.getName());
            }
        );

        assertEquals("t\\_relevant\\_rg\\_pkg", JdbcMetadata.escapePattern(metaData, "t_relevant_rg_pkg"));
        assertEquals("a\\%b\\\\c\\_d", JdbcMetadata.escapePattern(metaData, "a%b\\c_d"));
    }

    @Test
    public void shouldReadColumnsOnlyFromExactTableWhenSimilarTableExists() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:")) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE TABLE t_relevant_rg_pkg (id BIGINT, code VARCHAR(100))");
                stmt.execute("CREATE TABLE t_relevant_rg2pkg (id BIGINT, rule_pkg_id BIGINT, rule_group_id BIGINT)");
            }

            TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, conn.getCatalog(), conn.getSchema(), "t_relevant_rg_pkg");

            List<String> columnNames = tableMeta.columns().stream().map(ColumnMeta::getName).collect(Collectors.toList());
            assertEquals(List.of("id", "code"), columnNames);
        }
    }
}
