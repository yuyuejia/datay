package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.PreviewStatement;
import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class HiveDataSourceProviderTest {

    @Test
    void declaresHiveDescriptorAndUrl() {
        HiveDataSourceProvider provider = new HiveDataSourceProvider();

        assertEquals("HIVE", provider.typeName());
        assertEquals(DBType.HIVE, DBType.fromString("HIVE"));

        DataSourceTypeDescriptor descriptor = provider.descriptors().get(0);
        assertEquals("HIVE", descriptor.getType());
        assertEquals("Apache Hive", descriptor.getDisplayName());
        assertEquals("org.apache.hive.jdbc.HiveDriver", descriptor.getDriverClassName());
        assertEquals("jdbc:hive2://{host}:{port}/{database}", descriptor.getJdbcUrlTemplate());
        assertEquals("10000", descriptor.getDefaultPort());
        assertEquals("hive", descriptor.getSqlDialect());
        assertEquals("hive", descriptor.getSqlFormatterDialect());
        assertFalse(descriptor.isDriverPreinstalled());
        assertEquals("SELECT 1", provider.getTestQuery());
    }

    @Test
    void recognizesHiveUrlAndRegistersProvider() {
        String url = "jdbc:hive2://127.0.0.1:10000/default";
        HiveDataSourceProvider provider = new HiveDataSourceProvider();

        assertTrue(provider.supportsUrl(url));
        assertInstanceOf(HiveDataSourceProvider.class, DataSourceProviderFactory.providerForUrl(url));
        assertInstanceOf(HiveDataSourceProvider.class, DataSourceProviderFactory.provider("HIVE"));
        assertTrue(DataSourceProviderFactory.hasType("hive"));
    }

    @Test
    void foldsTargetNamesToLowerCaseAndQuotesSourceNames() {
        HiveDataSourceProvider provider = new HiveDataSourceProvider();

        assertEquals("orders", provider.normalizeTargetTableName(new DatasourceInfo(), "ORDERS"));
        assertNull(provider.normalizeTargetTableName(new DatasourceInfo(), null));
        assertEquals("`orders`", provider.quoteSourceTableName("ORDERS"));
        assertEquals(
            "`analytics`.`orders`",
            provider.qualifiedTableName(new DatasourceInfo(), "Analytics", "Orders")
        );
    }

    @Test
    void buildsPreviewWithBacktickIdentifiers() {
        HiveDataSourceProvider provider = new HiveDataSourceProvider();
        DatasourceInfo info = new DatasourceInfo();
        info.setType("HIVE");
        info.setUrl("jdbc:hive2://localhost:10000/default");

        PreviewStatement statement = provider.buildPreviewStatement(info, "Analytics", "Events", 5);

        assertNotNull(statement);
        assertEquals("SELECT * FROM `analytics`.`events` LIMIT 5", statement.sql());
        assertEquals("Analytics.Events", statement.table());
    }

    @Test
    void overwriteIsHandledByWriterInsteadOfClearSql() {
        HiveDataSourceProvider provider = new HiveDataSourceProvider();

        assertEquals("", provider.clearTableSql("`default`.`orders`"));
        assertTrue(provider.handlesEmptyOverwrite());
    }

    @Test
    void validatesWriteModesAndRejectsViews() throws SQLException {
        HiveDataSourceProvider provider = new HiveDataSourceProvider();
        DatasourceInfo info = new DatasourceInfo();
        TableMeta table = new TableMeta("orders");

        assertTrue(provider.supportsTableWrite(info, table, "INSERT"));
        assertTrue(provider.supportsTableWrite(info, table, "APPEND"));
        assertTrue(provider.supportsTableWrite(info, table, "OVERWRITE"));
        assertFalse(provider.supportsTableWrite(info, table, "UPDATE"));
        provider.validateWriteTarget(info, null, table, "INSERT");

        assertThrows(SQLException.class, () -> provider.validateWriteTarget(info, null, table, "UPDATE"));
        assertThrows(SQLException.class, () -> provider.validateWriteTarget(info, null, table, "DELETE"));

        TableMeta view = new TableMeta("orders_view");
        view.setTableType("VIEW");
        assertThrows(SQLException.class, () -> provider.validateWriteTarget(info, null, view, "INSERT"));
    }
}
