package com.data.metadata.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import org.junit.jupiter.api.Test;

class VerticaDbTypeTest {

    @Test
    void recognizesVerticaJdbcUrl() {
        String url = "jdbc:vertica://localhost:5433/analytics";
        assertEquals(DBType.VERTICA.toString(), DBUtils.getDBType(url));
        assertEquals(DBType.VERTICA, DBUtils.getDBTypeEnum(url));
        assertEquals(DBType.VERTICA.toString(), DBUtils.getDBType("VERTICA", url));
        assertEquals("com.vertica.jdbc.Driver", DBUtils.getDriverClassName(url));
    }

    @Test
    void parsesHostPortAndDatabaseFromConnectionUrl() {
        DatasourceInfo info = new DatasourceInfo();
        info.setUrl("jdbc:vertica://127.0.0.1:5433/analytics");

        DatasourceInfo parsed = DBUtils.parseConnectionUrl(info);

        assertEquals("127.0.0.1", parsed.getHostname());
        assertEquals("5433", parsed.getPort());
        assertEquals("analytics", parsed.getDbschema());
    }

    @Test
    void suggestsUploadedDriverVersions() {
        assertEquals("vertica-jdbc-24.4.0.jar", DBType.VERTICA.getDriverJarForVersion("default"));
        assertEquals("vertica-jdbc-23.3.0.jar", DBType.VERTICA.getDriverJarForVersion("23.3.0"));
        assertFalse(DBType.VERTICA.isDriverPreinstalled());
        assertTrue(DBType.VERTICA.isVersionSupported("24.1.0"));
        assertEquals("24.4.0", DBType.VERTICA.getDefaultVersion());
    }
}
