package com.data.metadata.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class IotdbJdbcSupportTest {

    @Test
    void recognizesUrlsAndDialects() {
        assertTrue(IotdbJdbcSupport.isIotdbUrl("jdbc:iotdb://localhost:6667/"));
        assertTrue(IotdbJdbcSupport.isIotdbUrl("JDBC:IOTDB://localhost:6667/"));
        assertFalse(IotdbJdbcSupport.isIotdbUrl("jdbc:mysql://localhost:3306/demo"));
        assertFalse(IotdbJdbcSupport.isIotdbUrl(null));

        assertTrue(IotdbJdbcSupport.isTableModelUrl("jdbc:iotdb://localhost:6667?sql_dialect=table"));
        assertTrue(IotdbJdbcSupport.isTableModelUrl("jdbc:iotdb://localhost:6667/?SQL_DIALECT=TABLE"));
        assertFalse(IotdbJdbcSupport.isTableModelUrl("jdbc:iotdb://localhost:6667/"));
        assertTrue(IotdbJdbcSupport.isTreeModelUrl("jdbc:iotdb://localhost:6667/"));
        assertTrue(IotdbJdbcSupport.isTreeModelUrl("jdbc:iotdb://localhost:6667?sql_dialect=tree"));
        assertFalse(IotdbJdbcSupport.isTreeModelUrl("jdbc:iotdb://localhost:6667?sql_dialect=table"));
    }

    @Test
    void normalizesTableDialectAndRejectsTreeDialect() {
        assertEquals(
            "jdbc:iotdb://localhost:6667?sql_dialect=table",
            IotdbJdbcSupport.ensureTableDialect("jdbc:iotdb://localhost:6667")
        );
        assertEquals(
            "jdbc:iotdb://localhost:6667/?sql_dialect=table",
            IotdbJdbcSupport.ensureTableDialect("jdbc:iotdb://localhost:6667/")
        );
        assertEquals(
            "jdbc:iotdb://localhost:6667?time_zone=UTC&sql_dialect=table",
            IotdbJdbcSupport.ensureTableDialect("jdbc:iotdb://localhost:6667?time_zone=UTC")
        );
        String tableUrl = "jdbc:iotdb://localhost:6667?sql_dialect=table";
        assertEquals(tableUrl, IotdbJdbcSupport.ensureTableDialect(tableUrl));
        assertThrows(
            IllegalArgumentException.class,
            () -> IotdbJdbcSupport.ensureTableDialect("jdbc:iotdb://localhost:6667?sql_dialect=tree")
        );

        String treeUrl = "jdbc:iotdb://localhost:6667/";
        assertEquals(treeUrl, IotdbJdbcSupport.ensureTreeDialect(treeUrl));
        assertThrows(
            IllegalArgumentException.class,
            () -> IotdbJdbcSupport.ensureTreeDialect(tableUrl)
        );
    }

    @Test
    void exposesDriverJarNames() {
        assertEquals("iotdb-jdbc-2.0.12-jar-with-dependencies.jar", IotdbJdbcSupport.driverJarName("2.0.12"));
        assertTrue(IotdbJdbcSupport.driverJars(List.of("1.3.7", "2.0.10")).containsKey("1.3.7"));
        assertEquals(IotdbJdbcSupport.URL_PREFIX, IotdbJdbcSupport.urlPrefixes().get(0));
    }

    @Test
    void quotesTableModelIdentifiers() {
        assertEquals("\"meters\"", IotdbJdbcSupport.quoteTableIdentifier("meters"));
        assertEquals("\"a\"\"b\"", IotdbJdbcSupport.quoteTableIdentifier("a\"b"));
        assertEquals("meters", IotdbJdbcSupport.quoteTableIdentifierIfNeeded("meters"));
        assertEquals("\"a b\"", IotdbJdbcSupport.quoteTableIdentifierIfNeeded("a b"));
        assertEquals("\"power\".\"meters\"", IotdbJdbcSupport.qualifiedTable("power", "meters"));
    }

    @Test
    void quotesTreePathsAndBuildsDevices() {
        assertEquals("root.sg.d1", IotdbJdbcSupport.quoteTreePath("root.sg.d1"));
        assertEquals("root.sg.`dev-1`", IotdbJdbcSupport.quoteTreePath("root.sg.dev-1"));
        assertEquals("root.sg.**", IotdbJdbcSupport.treePattern("root.sg"));
        assertEquals("root.sg.d1.*", IotdbJdbcSupport.treeDirectPattern("root.sg.d1"));
        assertEquals("root.sg.`dev-1`.*", IotdbJdbcSupport.treeDirectPattern("root.sg.dev-1"));
        assertEquals("root.sg.d1", IotdbJdbcSupport.treeDevicePath("root.sg", "d1"));
        assertEquals("root.sg", IotdbJdbcSupport.treeDevicePath(null, "root.sg"));
        assertEquals("`a-b`", IotdbJdbcSupport.quoteTreeIdentifier("a-b"));
    }
}
