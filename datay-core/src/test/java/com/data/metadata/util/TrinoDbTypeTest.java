package com.data.metadata.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import org.junit.jupiter.api.Test;

class TrinoDbTypeTest {

    @Test
    void recognizesTrinoJdbcUrl() {
        String url = "jdbc:trino://localhost:8080/hive/default";
        assertEquals(DBType.TRINO.toString(), DBUtils.getDBType(url));
        assertEquals(DBType.TRINO, DBUtils.getDBTypeEnum(url));
        assertEquals(DBType.TRINO.toString(), DBUtils.getDBType("TRINO", url));
        assertEquals("io.trino.jdbc.TrinoDriver", DBUtils.getDriverClassName(url));
    }

    @Test
    void parsesCatalogAndSchemaFromConnectionUrl() {
        DatasourceInfo info = new DatasourceInfo();
        info.setUrl("jdbc:trino://127.0.0.1:8080/iceberg/analytics");

        DatasourceInfo parsed = DBUtils.parseConnectionUrl(info);

        assertEquals("127.0.0.1", parsed.getHostname());
        assertEquals("8080", parsed.getPort());
        assertEquals("analytics", parsed.getDbschema());
    }

    @Test
    void parsesCatalogWhenSchemaIsAbsent() {
        DatasourceInfo info = new DatasourceInfo();
        info.setUrl("jdbc:trino://127.0.0.1:8080/iceberg");

        DatasourceInfo parsed = DBUtils.parseConnectionUrl(info);

        assertEquals("iceberg", parsed.getDbschema());
    }

    @Test
    void suggestsUploadedDriverVersions() {
        assertEquals("trino-jdbc-482.jar", DBType.TRINO.getDriverJarForVersion("default"));
        assertEquals("trino-jdbc-443.jar", DBType.TRINO.getDriverJarForVersion("443"));
        assertFalse(DBType.TRINO.isDriverPreinstalled());
    }
}
