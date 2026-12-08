package com.data.metadata.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import org.junit.jupiter.api.Test;

class HiveDbTypeTest {

    @Test
    void recognizesHiveJdbcUrl() {
        String url = "jdbc:hive2://localhost:10000/default";
        assertEquals(DBType.HIVE.toString(), DBUtils.getDBType(url));
        assertEquals(DBType.HIVE, DBUtils.getDBTypeEnum(url));
        assertEquals(DBType.HIVE.toString(), DBUtils.getDBType("HIVE", url));
        assertEquals("org.apache.hive.jdbc.HiveDriver", DBUtils.getDriverClassName(url));
    }

    @Test
    void parsesDatabaseAndSchemaFromConnectionUrl() {
        DatasourceInfo info = new DatasourceInfo();
        info.setUrl("jdbc:hive2://127.0.0.1:10000/analytics;principal=hive/_HOST@EXAMPLE.COM");

        DatasourceInfo parsed = DBUtils.parseConnectionUrl(info);

        assertEquals("127.0.0.1", parsed.getHostname());
        assertEquals("10000", parsed.getPort());
        assertEquals("analytics", parsed.getDbschema());
    }

    @Test
    void keepsExplicitSchemaWhenUrlHasDatabase() {
        DatasourceInfo info = new DatasourceInfo();
        info.setUrl("jdbc:hive2://127.0.0.1:10000/default");
        info.setDbschema("custom_schema");

        DatasourceInfo parsed = DBUtils.parseConnectionUrl(info);

        assertEquals("127.0.0.1", parsed.getHostname());
        assertEquals("10000", parsed.getPort());
        assertEquals("custom_schema", parsed.getDbschema());
    }

    @Test
    void keepsConfiguredSchemaWhenUrlHasNoDatabase() {
        DatasourceInfo info = new DatasourceInfo();
        info.setUrl("jdbc:hive2://127.0.0.1:10000");
        info.setDbschema("custom_schema");

        DatasourceInfo parsed = DBUtils.parseConnectionUrl(info);

        assertEquals("127.0.0.1", parsed.getHostname());
        assertEquals("10000", parsed.getPort());
        assertEquals("custom_schema", parsed.getDbschema());
    }

    @Test
    void declaresSupportedVersionsAndUploadedDriverJars() {
        assertEquals("hive-jdbc-2.3.9-standalone.jar", DBType.HIVE.getDriverJarForVersion("2.3.9"));
        assertEquals("hive-jdbc-3.1.3-standalone.jar", DBType.HIVE.getDriverJarForVersion("3.1.3"));
        assertEquals("hive-jdbc-4.0.1-standalone.jar", DBType.HIVE.getDriverJarForVersion("4.0.1"));
        assertFalse(DBType.HIVE.isDriverPreinstalled());
        assertTrue(DBType.HIVE.getSupportedVersions().contains("3.1.3"));
    }
}
