package com.data.metadata.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import org.junit.jupiter.api.Test;

class Gbase8sDbTypeTest {

    @Test
    void recognizesGbase8sJdbcUrl() {
        String url = "jdbc:gbasedbt-sqli://localhost:9088/testdb";
        assertEquals(DBType.GBASE8S.toString(), DBUtils.getDBType(url));
        assertEquals(DBType.GBASE8S, DBUtils.getDBTypeEnum(url));
        assertEquals(DBType.GBASE8S.toString(), DBUtils.getDBType("GBASE8S", url));
        assertEquals("com.gbasedbt.jdbc.Driver", DBUtils.getDriverClassName(url));
    }

    @Test
    void parsesHostPortAndDatabaseFromConnectionUrl() {
        DatasourceInfo info = new DatasourceInfo();
        info.setUrl(
            "jdbc:gbasedbt-sqli://127.0.0.1:9088/analytics:GBASEDBTSERVER=gbase01;DB_LOCALE=zh_CN.utf8"
        );

        DatasourceInfo parsed = DBUtils.parseConnectionUrl(info);

        assertEquals("127.0.0.1", parsed.getHostname());
        assertEquals("9088", parsed.getPort());
        // 数据库名在第一个冒号处截断，不包含连接参数
        assertEquals("analytics", parsed.getDbschema());
    }

    @Test
    void suggestsUploadedDriverVersions() {
        assertEquals("gbasedbtjdbc_3.6.5.jar", DBType.GBASE8S.getDriverJarForVersion("default"));
        assertEquals("gbasedbtjdbc_3.6.5.jar", DBType.GBASE8S.getDriverJarForVersion("V8.8"));
        assertFalse(DBType.GBASE8S.isDriverPreinstalled());
        assertTrue(DBType.GBASE8S.isVersionSupported("V8.8"));
        assertEquals("V8.8", DBType.GBASE8S.getDefaultVersion());
    }
}
