package com.data.datasource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datasource.provider.JdbcDataSourceProvider;
import com.data.job.DatasourceInfo;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TypeConverter;
import com.data.metadata.impl.PostgresqlConverter;
import com.data.metadata.util.DBUtils;
import java.io.File;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 验证新增一个“最小 JDBC 数据源”只需要一个 Provider：
 * URL 识别、连接信息解析、驱动目录、方言注册和前端元数据都由 descriptor 自动派生。
 */
class DataSourceExtensionMechanismTest {

    private static final String TYPE = "EXTDEMO";

    @BeforeAll
    static void registerDemoProvider() {
        DataSourceProviderFactory.register(new DemoDataSourceProvider());
    }

    @Test
    void resolvesTypeFromUrlWithoutDbTypeEntry() {
        assertEquals(TYPE, DBUtils.getDBType("jdbc:extdemo://db.example.com:9999/demo"));
        assertEquals(TYPE, DBUtils.getDBType(TYPE, "jdbc:mysql://db.example.com:3306/demo"));
        assertTrue(DataSourceProviderFactory.hasType(TYPE));
    }

    @Test
    void parsesConnectionUrlFromDescriptorTemplate() {
        DatasourceInfo info = new DatasourceInfo();
        info.setType(TYPE);
        info.setUrl("jdbc:extdemo://db.example.com:9999/demo");

        DatasourceInfo parsed = DBUtils.parseConnectionUrl(info);

        assertEquals("db.example.com", parsed.getHostname());
        assertEquals("9999", parsed.getPort());
        assertEquals("demo", parsed.getDbschema());
    }

    @Test
    void doesNotApplyTemplateParseToKnownFileBasedType() {
        DatasourceInfo info = new DatasourceInfo();
        info.setType("DUCKDB");
        info.setUrl("jdbc:duckdb:/tmp/demo.duckdb");

        DatasourceInfo parsed = DBUtils.parseConnectionUrl(info);

        // DuckDB 的 {database} 是文件路径，不能当作默认 schema 回填
        assertNull(parsed.getDbschema());
    }

    @Test
    void exposesDescriptorMetadataAndDriverDirectory() {
        DataSourceTypeDescriptor descriptor = DataSourceProviderFactory.descriptor(TYPE);
        assertNotNull(descriptor);
        assertEquals("Extension Demo", descriptor.getDisplayName());
        assertEquals("9999", descriptor.getDefaultPort());
        assertEquals("postgresql", descriptor.getSqlDialect());
        assertTrue(descriptor.getCategories().contains("relational"));

        DemoDataSourceProvider provider = new DemoDataSourceProvider();
        File dir = provider.driverDirectory("1.0");
        assertNotNull(dir);
        assertTrue(dir.getPath().replace('\\', '/').endsWith("drivers/extdemo/default"));
    }

    @Test
    void autoRegistersProviderConverter() {
        TypeConverter converter = DatabaseConverter.getConverter(TYPE);
        assertNotNull(converter);
        assertTrue(converter instanceof PostgresqlConverter);
    }

    private static final class DemoDataSourceProvider extends JdbcDataSourceProvider {

        @Override
        protected DataSourceTypeDescriptor descriptor() {
            return new DataSourceTypeDescriptor()
                .setType(TYPE)
                .setDisplayName("Extension Demo")
                .setJdbc(true)
                .setSupportedVersions(List.of("1.0", "2.0"))
                .setDefaultPort("9999")
                .setDriverClassName("com.example.Driver")
                .setJdbcUrlTemplate("jdbc:extdemo://{host}:{port}/{database}")
                .setDriverPreinstalled(false)
                .setCategories(List.of("relational"))
                .setSqlDialect("postgresql")
                .setSqlFormatterDialect("postgresql")
                .setIcon("/content/images/extdemo.svg");
        }

        @Override
        public TypeConverter createTypeConverter() {
            return new PostgresqlConverter();
        }
    }
}
