package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.metadata.DBType;
import com.data.metadata.TypeConverter;
import java.util.List;
import java.util.Map;
import javax.sql.rowset.serial.SerialClob;
import org.junit.jupiter.api.Test;

class JdbcDataSourceProviderTest {

    @Test
    void eachDbTypeHasItsOwnProviderReusingJdbcBase() {
        for (DBType dbType : DBType.values()) {
            DataSourceProvider provider = DataSourceProviderFactory.provider(dbType.name());
            assertNotNull(provider, "缺少 Provider: " + dbType.name());
            assertInstanceOf(JdbcDataSourceProvider.class, provider);

            List<DataSourceTypeDescriptor> descriptors = provider.descriptors();
            assertTrue(descriptors.stream().anyMatch(d -> dbType.name().equals(d.getType()) && d.isJdbc()));
            assertTrue(provider.supports(dbType.name()));
        }
    }

    @Test
    void supportsOnlyItsOwnType() {
        MysqlDataSourceProvider provider = new MysqlDataSourceProvider();
        assertTrue(provider.supports("mysql"));
        assertTrue(provider.supports("MYSQL"));
        assertFalse(provider.supports("oracle"));
        assertFalse(provider.supports("elasticsearch"));
    }

    @Test
    void descriptorsReflectDbTypeMetadata() {
        DataSourceTypeDescriptor descriptor = new DmDataSourceProvider().descriptors().get(0);
        assertFalse(descriptor.isDriverPreinstalled());
        assertNotNull(descriptor.getJdbcUrlTemplate());
        assertNotNull(descriptor.getDriverClassName());
        assertFalse(descriptor.getSupportedVersions().isEmpty());
    }

    @Test
    void exposesTypeConverterByName() {
        TypeConverter converter = new MysqlDataSourceProvider().typeConverter("mysql");
        assertNotNull(converter);
    }

    @Test
    void hanaUsesDummyTestQueryAndUrlPrefix() {
        HanaDataSourceProvider provider = new HanaDataSourceProvider();
        assertEquals("SELECT 1 FROM DUMMY", provider.getTestQuery());
        assertTrue(provider.supportsUrl("jdbc:sap://localhost:30015/?databaseName=HXE"));
        assertFalse(provider.supportsUrl("jdbc:mysql://localhost:3306/test"));
    }

    @Test
    void postgresRewritesBatchedInsertsByDefault() {
        Map<String, String> props = new PostgresqlDataSourceProvider().dataSourceProperties();
        assertEquals("true", props.get("reWriteBatchedInserts"));
    }

    @Test
    void dmClobReadValueIsNormalizedToText() throws Exception {
        String text = "大文本-中文\n'引号' \"双引号\"\t反斜杠\\" + "x".repeat(100_000);
        SerialClob clob = new SerialClob(text.toCharArray());
        DmDataSourceProvider provider = new DmDataSourceProvider();
        assertEquals(text, provider.normalizeReadValue(null, clob));
        assertEquals("", provider.normalizeReadValue(null, new SerialClob(new char[0])));
        assertEquals(null, provider.normalizeReadValue(null, null));
    }

    @Test
    void clearTableSqlUsesTruncateByDefaultAndDeleteForUnsupportedDialects() {
        String qualified = "\"db\".\"t\"";
        // 默认使用 TRUNCATE：开销与数据量无关，避免大表 DELETE 导致的锁表与日志膨胀
        assertEquals("TRUNCATE TABLE " + qualified, new MysqlDataSourceProvider().clearTableSql(qualified));
        assertEquals("TRUNCATE TABLE " + qualified, new PostgresqlDataSourceProvider().clearTableSql(qualified));
        assertEquals("TRUNCATE TABLE " + qualified, new OracleDataSourceProvider().clearTableSql(qualified));
        assertEquals("TRUNCATE TABLE " + qualified, new SqlServerDataSourceProvider().clearTableSql(qualified));
        assertEquals("TRUNCATE TABLE " + qualified, new DuckDbDataSourceProvider().clearTableSql(qualified));
        assertEquals("TRUNCATE TABLE " + qualified, new DuckLakeDataSourceProvider().clearTableSql(qualified));
        assertEquals("TRUNCATE TABLE " + qualified, new DorisDataSourceProvider().clearTableSql(qualified));
        assertEquals("TRUNCATE TABLE " + qualified, new ClickHouseDataSourceProvider().clearTableSql(qualified));

        // 不支持 TRUNCATE 的方言回退 DELETE
        assertEquals("DELETE FROM " + qualified, new SqliteDataSourceProvider().clearTableSql(qualified));
        assertEquals("DELETE FROM " + qualified, new TdengineDataSourceProvider().clearTableSql(qualified));
        assertEquals("DELETE FROM " + qualified, new PolarisDataSourceProvider().clearTableSql(qualified));
        assertEquals("DELETE FROM " + qualified, new GenericJdbcDataSourceProvider().clearTableSql(qualified));
        assertEquals("DELETE FROM " + qualified, new AvroDataSourceProvider().clearTableSql(qualified));
    }
}
