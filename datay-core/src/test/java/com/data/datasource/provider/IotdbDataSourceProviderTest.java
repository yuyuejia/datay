package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.PreviewStatement;
import com.data.job.DatasourceInfo;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.IotdbConverter;
import com.data.metadata.util.DBUtils;
import com.data.metadata.util.IotdbJdbcSupport;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class IotdbDataSourceProviderTest {

    @Test
    void isRegisteredForIotdbTableModel() {
        DataSourceProvider provider = DataSourceProviderFactory.provider("IOTDB");
        assertNotNull(provider);
        assertInstanceOf(IotdbDataSourceProvider.class, provider);
        assertTrue(DataSourceProviderFactory.hasType("IOTDB"));
        assertInstanceOf(IotdbConverter.class, DatabaseConverter.getConverter("IOTDB"));
        assertEquals("IOTDB", DBUtils.getDBType("IOTDB", "jdbc:mysql://localhost:3306/demo"));
        assertEquals("IOTDB", DBUtils.getDBType("jdbc:iotdb://localhost:6667?sql_dialect=table"));
        assertInstanceOf(
            IotdbDataSourceProvider.class,
            DataSourceProviderFactory.providerForUrl("jdbc:iotdb://localhost:6667?sql_dialect=table")
        );
    }

    @Test
    void declaresTableModelDescriptor() {
        DataSourceTypeDescriptor descriptor = new IotdbDataSourceProvider().descriptors().get(0);

        assertEquals("IOTDB", descriptor.getType());
        assertEquals("Apache IoTDB", descriptor.getDisplayName());
        assertEquals("6667", descriptor.getDefaultPort());
        assertEquals("org.apache.iotdb.jdbc.IoTDBDriver", descriptor.getDriverClassName());
        assertEquals(IotdbJdbcSupport.TABLE_URL_TEMPLATE, descriptor.getJdbcUrlTemplate());
        assertTrue(descriptor.isJdbc());
        assertFalse(descriptor.isDriverPreinstalled());
        assertEquals("2.0.12", descriptor.getDefaultVersion());
        assertEquals(
            "iotdb-jdbc-2.0.12-jar-with-dependencies.jar",
            descriptor.getDriverJarForVersion("2.0.12")
        );
        assertEquals("timeseries", descriptor.getCategory());
        assertEquals("sql", descriptor.getSqlDialect());
        assertEquals(Boolean.FALSE, descriptor.getUi().get("databaseEnabled"));
        assertEquals(Boolean.TRUE, descriptor.getUi().get("schemaEnabled"));
    }

    @Test
    void recognizesOnlyTableModelUrls() {
        IotdbDataSourceProvider provider = new IotdbDataSourceProvider();
        assertTrue(provider.supportsUrl("jdbc:iotdb://localhost:6667?sql_dialect=table"));
        assertTrue(provider.supportsUrl("jdbc:iotdb://localhost:6667/demo?sql_dialect=TABLE"));
        assertFalse(provider.supportsUrl("jdbc:iotdb://localhost:6667/"));
        assertFalse(provider.supportsUrl("jdbc:iotdb://localhost:6667?sql_dialect=tree"));
        assertFalse(provider.supportsUrl("jdbc:mysql://localhost:3306/demo"));
    }

    @Test
    void resolvesTableDialectOnConnectionUrl() {
        IotdbDataSourceProvider provider = new IotdbDataSourceProvider();
        assertEquals(
            "jdbc:iotdb://localhost:6667?sql_dialect=table",
            provider.resolveJdbcUrl("jdbc:iotdb://localhost:6667")
        );
        assertEquals(
            "jdbc:iotdb://localhost:6667?time_zone=UTC&sql_dialect=table",
            provider.resolveJdbcUrl("jdbc:iotdb://localhost:6667?time_zone=UTC")
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> provider.resolveJdbcUrl("jdbc:iotdb://localhost:6667?sql_dialect=tree")
        );
    }

    @Test
    void exposesTestQueryClearSqlAndNameRules() {
        IotdbDataSourceProvider provider = new IotdbDataSourceProvider();
        assertEquals("SHOW DATABASES", provider.getTestQuery());
        assertEquals("DELETE FROM \"power\".\"meters\"", provider.clearTableSql("\"power\".\"meters\""));
        assertEquals("meters", provider.normalizeTargetTableName(new DatasourceInfo(), "Meters"));
        assertEquals("\"power\".\"meters\"", provider.qualifiedTableName(new DatasourceInfo(), "power", "meters"));
        assertEquals("meters", provider.quoteSourceTableName("meters"));
        assertEquals("\"a b\"", provider.quoteSourceTableName("a b"));
    }

    @Test
    void buildsQuotedPreviewStatement() {
        IotdbDataSourceProvider provider = new IotdbDataSourceProvider();
        DatasourceInfo info = new DatasourceInfo();
        info.setType("IOTDB");
        info.setUrl("jdbc:iotdb://localhost:6667?sql_dialect=table");

        PreviewStatement statement = provider.buildPreviewStatement(info, "power", "meters", 10);

        assertEquals("SELECT * FROM \"power\".\"meters\" LIMIT 10", statement.sql());
        assertEquals("power.meters", statement.table());
    }

    @Test
    void rejectsGenericDeleteWrites() {
        IotdbDataSourceProvider provider = new IotdbDataSourceProvider();
        TableMeta table = new TableMeta("meters");
        table.setSchema("power");

        assertDoesNotThrow(() -> provider.validateWriteTarget(null, null, table, "INSERT"));
        assertDoesNotThrow(() -> provider.validateWriteTarget(null, null, table, "APPEND"));
        SQLException error = assertThrows(
            SQLException.class,
            () -> provider.validateWriteTarget(null, null, table, "DELETE")
        );
        assertTrue(error.getMessage().contains("SqlSink"));
    }
}
