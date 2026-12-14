package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.PreviewStatement;
import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.impl.Gbase8sConverter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class Gbase8sDataSourceProviderTest {

    @Test
    void declaresGbase8sType() {
        Gbase8sDataSourceProvider provider = new Gbase8sDataSourceProvider();

        assertEquals("GBASE8S", provider.typeName());
        assertEquals(DBType.GBASE8S, DBType.fromString("GBASE8S"));

        DataSourceTypeDescriptor descriptor = provider.descriptors().get(0);
        assertEquals("GBASE8S", descriptor.getType());
        assertEquals("GBase 8s", descriptor.getDisplayName());
        assertEquals("9088", descriptor.getDefaultPort());
        assertEquals("com.gbasedbt.jdbc.Driver", descriptor.getDriverClassName());
        assertEquals("jdbc:gbasedbt-sqli://{host}:{port}/{database}", descriptor.getJdbcUrlTemplate());
        assertEquals("/content/images/gbase8s.svg", descriptor.getIcon());
        assertTrue(descriptor.isJdbc());
        assertFalse(descriptor.isDriverPreinstalled());
        assertTrue(provider.supportsUrl("jdbc:gbasedbt-sqli://127.0.0.1:9088/test"));
        assertInstanceOf(
            Gbase8sDataSourceProvider.class,
            DataSourceProviderFactory.providerForUrl("jdbc:gbasedbt-sqli://127.0.0.1:9088/test")
        );
    }

    @Test
    void registersGbase8sDialect() {
        assertNotNull(DatabaseConverter.getConverter("GBASE8S"));
        assertInstanceOf(Gbase8sConverter.class, DatabaseConverter.getConverter("gbase8s"));
    }

    @Test
    void usesSystablesForConnectivityTest() {
        assertEquals("SELECT 1 FROM systables WHERE tabid = 1", new Gbase8sDataSourceProvider().getTestQuery());
    }

    @Test
    void appliesFirstRowLimit() {
        Gbase8sDataSourceProvider provider = new Gbase8sDataSourceProvider();

        assertEquals("SELECT FIRST 10 * FROM demo.orders", provider.applyRowLimit("SELECT * FROM demo.orders", 10));
        assertEquals("  SELECT FIRST 5 id FROM demo.orders", provider.applyRowLimit("  SELECT id FROM demo.orders", 5));
        assertEquals(
            "SELECT FIRST 3 * FROM (WITH x AS (SELECT 1) SELECT * FROM x) gbase8s_dt",
            provider.applyRowLimit("WITH x AS (SELECT 1) SELECT * FROM x", 3)
        );
        assertEquals("SELECT * FROM demo.orders", provider.applyRowLimit("SELECT * FROM demo.orders", 0));
    }

    @Test
    void buildsPreviewWithFirstSyntax() {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("GBASE8S");
        info.setUrl("jdbc:gbasedbt-sqli://localhost:9088/demo");

        PreviewStatement statement = DataSourceProviderFactory
            .require("GBASE8S")
            .buildPreviewStatement(info, "preview_demo", "events", 10);

        assertEquals("SELECT FIRST 10 * FROM \"preview_demo\".\"events\"", statement.sql());
        assertEquals("preview_demo.events", statement.table());
    }

    @Test
    void mergesExtraParamsIntoUrl() {
        String url = "jdbc:gbasedbt-sqli://localhost:9088/demo";

        Map<String, String> params = new LinkedHashMap<>();
        params.put("GBASEDBTSERVER", "gbase01");
        params.put("DB_LOCALE", "zh_CN.utf8");
        String merged = Gbase8sDataSourceProvider.mergeConnectionParams(url, params);

        assertEquals(
            "jdbc:gbasedbt-sqli://localhost:9088/demo:GBASEDBTSERVER=gbase01;DB_LOCALE=zh_CN.utf8;DELIMIDENT=y",
            merged
        );
        // 已存在的参数不重复追加
        assertSame(merged, Gbase8sDataSourceProvider.mergeConnectionParams(merged, Map.of("GBASEDBTSERVER", "other")));
    }

    @Test
    void parsesConnectionUrlWithExtraParams() {
        DatasourceInfo info = new DatasourceInfo();
        info.setUrl("jdbc:gbasedbt-sqli://10.0.0.8:9088/sales:GBASEDBTSERVER=gbase01;CLIENT_LOCALE=zh_CN.utf8");

        DatasourceInfo parsed = new Gbase8sDataSourceProvider().parseConnectionUrl(info);

        assertNotNull(parsed);
        assertEquals("10.0.0.8", parsed.getHostname());
        assertEquals("9088", parsed.getPort());
        assertEquals("sales", parsed.getDbschema());
    }

    @Test
    void foldsUnquotedNamesToLowerCaseAndQuotesMixedCaseSources() {
        Gbase8sDataSourceProvider provider = new Gbase8sDataSourceProvider();

        assertEquals("orders", provider.normalizeTargetTableName(new DatasourceInfo(), "ORDERS"));
        assertEquals("orders", provider.quoteSourceTableName("orders"));
        assertEquals("\"Orders\"", provider.quoteSourceTableName("Orders"));
    }
}
