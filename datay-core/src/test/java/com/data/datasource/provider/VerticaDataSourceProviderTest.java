package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import org.junit.jupiter.api.Test;

class VerticaDataSourceProviderTest {

    @Test
    void declaresVerticaDescriptorAndUrl() {
        VerticaDataSourceProvider provider = new VerticaDataSourceProvider();

        assertEquals("VERTICA", provider.typeName());
        assertEquals(DBType.VERTICA, DBType.fromString("VERTICA"));

        DataSourceTypeDescriptor descriptor = provider.descriptors().get(0);
        assertEquals("VERTICA", descriptor.getType());
        assertEquals("Vertica", descriptor.getDisplayName());
        assertEquals("com.vertica.jdbc.Driver", descriptor.getDriverClassName());
        assertEquals("jdbc:vertica://{host}:{port}/{database}", descriptor.getJdbcUrlTemplate());
        assertEquals("5433", descriptor.getDefaultPort());
        assertEquals("analytical", descriptor.getCategory());
        assertFalse(descriptor.isDriverPreinstalled());
        assertEquals("SELECT 1", provider.getTestQuery());
    }

    @Test
    void recognizesVerticaUrlAndRegistersProvider() {
        String url = "jdbc:vertica://127.0.0.1:5433/analytics";
        VerticaDataSourceProvider provider = new VerticaDataSourceProvider();

        assertNotNull(provider);
        assertTrue(provider.supportsUrl(url));
        assertInstanceOf(
            VerticaDataSourceProvider.class,
            DataSourceProviderFactory.providerForUrl(url)
        );
        assertInstanceOf(
            VerticaDataSourceProvider.class,
            DataSourceProviderFactory.provider("VERTICA")
        );
    }

    @Test
    void foldsTargetTableNameToLowerCase() {
        VerticaDataSourceProvider provider = new VerticaDataSourceProvider();

        assertEquals("orders", provider.normalizeTargetTableName(new DatasourceInfo(), "ORDERS"));
        assertNull(provider.normalizeTargetTableName(new DatasourceInfo(), null));
    }
}
