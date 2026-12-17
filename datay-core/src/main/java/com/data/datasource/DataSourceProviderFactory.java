package com.data.datasource;

import cn.hutool.core.util.ClassUtil;
import cn.hutool.core.util.StrUtil;
import com.data.datasource.provider.AvroDataSourceProvider;
import com.data.datasource.provider.ClickHouseDataSourceProvider;
import com.data.datasource.provider.DmDataSourceProvider;
import com.data.datasource.provider.DorisDataSourceProvider;
import com.data.datasource.provider.DuckDbDataSourceProvider;
import com.data.datasource.provider.DuckLakeDataSourceProvider;
import com.data.datasource.provider.GaussDbDataSourceProvider;
import com.data.datasource.provider.Gbase8sDataSourceProvider;
import com.data.datasource.provider.GenericJdbcDataSourceProvider;
import com.data.datasource.provider.GreenplumDataSourceProvider;
import com.data.datasource.provider.HanaDataSourceProvider;
import com.data.datasource.provider.HiveDataSourceProvider;
import com.data.datasource.provider.IotdbDataSourceProvider;
import com.data.datasource.provider.IotdbTreeDataSourceProvider;
import com.data.datasource.provider.KingbaseDataSourceProvider;
import com.data.datasource.provider.MariaDbDataSourceProvider;
import com.data.datasource.provider.MysqlDataSourceProvider;
import com.data.datasource.provider.OceanBaseDataSourceProvider;
import com.data.datasource.provider.OracleDataSourceProvider;
import com.data.datasource.provider.PolarDbDataSourceProvider;
import com.data.datasource.provider.PolarisDataSourceProvider;
import com.data.datasource.provider.PostgresqlDataSourceProvider;
import com.data.datasource.provider.SqlServerDataSourceProvider;
import com.data.datasource.provider.SqliteDataSourceProvider;
import com.data.datasource.provider.StarRocksDataSourceProvider;
import com.data.datasource.provider.TdengineDataSourceProvider;
import com.data.datasource.provider.TidbDataSourceProvider;
import com.data.datasource.provider.TrinoDataSourceProvider;
import com.data.datasource.provider.VerticaDataSourceProvider;
import com.data.datasource.provider.YMatrixDataSourceProvider;
import com.data.datasource.provider.elasticsearch.ElasticsearchDataSourceProvider;
import com.data.datasource.provider.influxdb.InfluxDbDataSourceProvider;
import com.data.datasource.provider.milvus.MilvusDataSourceProvider;
import com.data.datasource.provider.mongodb.MongoDataSourceProvider;
import com.data.datasource.provider.redis.RedisDataSourceProvider;
import com.data.job.DatasourceInfo;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TypeConverter;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据源提供者注册表。
 *
 * <p>启动时扫描 {@code com.data.datasource.provider} 包（含子包）下所有标注
 * {@link DataSourceRegister} 的 {@link DataSourceProvider} 实现，按类型建立索引，
 * 供上层按 {@code DataSource.type} 解析到具体的 provider。
 *
 * <p>与 ETL {@code ComponentFactory} 一致采用包扫描而非 {@code ServiceLoader}，
 * 以便在 fat jar / 嵌套 jar 环境下稳定发现内置 provider；同时保留
 * {@link #register(DataSourceProvider)} 支持运行时手工扩展。
 */
public final class DataSourceProviderFactory {

    /** provider 扫描包。 */
    private static final String PROVIDER_PACKAGE = "com.data.datasource.provider";

    /** 数据源类型（大写）-> provider。 */
    private static final Map<String, DataSourceProvider> PROVIDERS_BY_TYPE = new LinkedHashMap<>();

    /** 数据源类型（大写）-> 类型描述。 */
    private static final Map<String, DataSourceTypeDescriptor> DESCRIPTORS_BY_TYPE = new LinkedHashMap<>();

    private static final List<DataSourceProvider> PROVIDERS = new ArrayList<>();

    /** provider -> 来源标识（builtin / enterprise / plugin）。 */
    private static final Map<DataSourceProvider, String> PROVIDER_SOURCES = new LinkedHashMap<>();

    static {
        try {
            scanAndRegister();
        } catch (Exception e) {
            System.err.println("自动扫描数据源 Provider 失败: " + e.getMessage());
        }
        // 兜底：扫描失败时保证内置 provider 可用
        if (PROVIDERS.isEmpty()) {
            registerBuiltins();
        }
    }

    /**
     * 注册内置 provider，仅在包扫描不可用时作为兜底。
     */
    private static void registerBuiltins() {
        register(new MysqlDataSourceProvider());
        register(new TidbDataSourceProvider());
        register(new MariaDbDataSourceProvider());
        register(new StarRocksDataSourceProvider());
        register(new OceanBaseDataSourceProvider());
        register(new PolarDbDataSourceProvider());
        register(new GaussDbDataSourceProvider());
        register(new SqliteDataSourceProvider());
        register(new OracleDataSourceProvider());
        register(new PostgresqlDataSourceProvider());
        register(new SqlServerDataSourceProvider());
        register(new DuckDbDataSourceProvider());
        register(new DuckLakeDataSourceProvider());
        register(new PolarisDataSourceProvider());
        register(new ClickHouseDataSourceProvider());
        register(new GreenplumDataSourceProvider());
        register(new YMatrixDataSourceProvider());
        register(new DorisDataSourceProvider());
        register(new AvroDataSourceProvider());
        register(new DmDataSourceProvider());
        register(new KingbaseDataSourceProvider());
        register(new HanaDataSourceProvider());
        register(new TdengineDataSourceProvider());
        register(new TrinoDataSourceProvider());
        register(new VerticaDataSourceProvider());
        register(new Gbase8sDataSourceProvider());
        register(new HiveDataSourceProvider());
        register(new IotdbDataSourceProvider());
        register(new IotdbTreeDataSourceProvider());
        register(new ElasticsearchDataSourceProvider());
        register(new MongoDataSourceProvider());
        register(new InfluxDbDataSourceProvider());
        register(new RedisDataSourceProvider());
        register(new MilvusDataSourceProvider());
        register(new GenericJdbcDataSourceProvider());
    }

    private DataSourceProviderFactory() {}

    private static void scanAndRegister() {
        for (Class<?> clazz : ClassUtil.scanPackage(PROVIDER_PACKAGE)) {
            DataSourceRegister annotation = clazz.getAnnotation(DataSourceRegister.class);
            if (
                annotation == null ||
                !DataSourceProvider.class.isAssignableFrom(clazz) ||
                Modifier.isAbstract(clazz.getModifiers()) ||
                clazz.isInterface()
            ) {
                continue;
            }
            try {
                DataSourceProvider provider = (DataSourceProvider) clazz.getDeclaredConstructor().newInstance();
                register(provider);
            } catch (Exception e) {
                System.err.println("实例化数据源 Provider 失败: " + clazz.getName() + " - " + e.getMessage());
            }
        }
    }

    /**
     * 注册一个数据源 provider，使用 provider 自己声明的来源。
     */
    public static synchronized void register(DataSourceProvider provider) {
        register(provider, provider == null ? "builtin" : provider.source());
    }

    /**
     * 注册一个数据源 provider。
     *
     * <p>内置 provider 保持原有“最后注册者为准”的行为；外部 provider（enterprise/plugin）
     * 遇到同类型冲突时默认快速失败，只有显式 {@link DataSourceProvider#override()} 才允许覆盖。</p>
     *
     * @param provider provider 实例
     * @param source   来源标识，用于诊断与冲突日志
     */
    public static synchronized void register(DataSourceProvider provider, String source) {
        if (provider == null) {
            return;
        }
        if (PROVIDERS.contains(provider)) {
            return;
        }
        String actualSource = StrUtil.isBlank(source) ? provider.source() : source;
        List<DataSourceTypeDescriptor> descriptors = provider.descriptors();
        if (descriptors == null) {
            descriptors = List.of();
        }
        for (DataSourceTypeDescriptor descriptor : descriptors) {
            if (descriptor == null || StrUtil.isBlank(descriptor.getType())) {
                continue;
            }
            String key = descriptor.getType().toUpperCase();
            DataSourceProvider existing = PROVIDERS_BY_TYPE.get(key);
            if (existing != null && existing != provider && !"builtin".equalsIgnoreCase(actualSource) && !provider.override()) {
                throw new IllegalStateException(
                    "数据源类型 " +
                    key +
                    " 已被 " +
                    existing.getClass().getName() +
                    " 注册，拒绝 " +
                    provider.getClass().getName() +
                    "（source=" +
                    actualSource +
                    "）；如确需覆盖，请显式实现 override()=true"
                );
            }
        }
        PROVIDERS.add(provider);
        PROVIDER_SOURCES.put(provider, actualSource);
        for (DataSourceTypeDescriptor descriptor : descriptors) {
            if (descriptor == null || StrUtil.isBlank(descriptor.getType())) {
                continue;
            }
            String key = descriptor.getType().toUpperCase();
            PROVIDERS_BY_TYPE.put(key, provider);
            DESCRIPTORS_BY_TYPE.put(key, descriptor);
        }

        // Provider 贡献的方言自动注册，新增数据源无需再修改 DatabaseConverter 的中心注册表。
        try {
            TypeConverter converter = provider.createTypeConverter();
            if (converter != null) {
                for (DataSourceTypeDescriptor descriptor : descriptors) {
                    if (descriptor != null && !StrUtil.isBlank(descriptor.getType())) {
                        DatabaseConverter.registerIfAbsent(descriptor.getType(), converter);
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("注册数据源方言失败: " + provider.getClass().getName() + " - " + e.getMessage());
        }
    }

    /**
     * 返回 provider 的来源标识。
     */
    public static String sourceOf(DataSourceProvider provider) {
        return PROVIDER_SOURCES.getOrDefault(provider, provider == null ? "unknown" : provider.source());
    }

    /**
     * 按类型查找 provider，不存在时返回 {@code null}。
     */
    public static DataSourceProvider provider(String type) {
        if (StrUtil.isBlank(type)) {
            return null;
        }
        return PROVIDERS_BY_TYPE.get(type.toUpperCase());
    }

    /**
     * 按类型查找 provider，不存在时抛出异常。
     */
    public static DataSourceProvider require(String type) {
        DataSourceProvider provider = provider(type);
        if (provider == null) {
            throw new IllegalArgumentException("未注册的数据源类型: " + type);
        }
        return provider;
    }

    public static boolean hasType(String type) {
        return provider(type) != null;
    }

    /**
     * 按连接地址解析 Provider（用于仅持有连接地址、无显式类型的场景），无匹配返回 {@code null}。
     */
    public static DataSourceProvider providerForUrl(String url) {
        if (StrUtil.isBlank(url)) {
            return null;
        }
        for (DataSourceProvider provider : PROVIDERS) {
            if (provider.supportsUrl(url)) {
                return provider;
            }
        }
        return null;
    }

    /**
     * 按连接地址解析数据源类型描述。用于 URL 推断类型、驱动类名、方言等场景，
     * 让新增 Provider 无需再修改 {@code DBUtils} 的中心分支。
     */
    public static DataSourceTypeDescriptor descriptorForUrl(String url) {
        DataSourceProvider provider = providerForUrl(url);
        if (provider == null) {
            return null;
        }
        List<DataSourceTypeDescriptor> descriptors = provider.descriptors();
        if (descriptors == null || descriptors.isEmpty()) {
            return null;
        }
        if (descriptors.size() == 1) {
            return descriptors.get(0);
        }
        // 多描述 Provider：优先返回 URL 模板前缀与地址匹配的描述。
        for (DataSourceTypeDescriptor descriptor : descriptors) {
            String prefix = descriptor == null ? null : urlPrefix(descriptor.getJdbcUrlTemplate());
            if (prefix != null && url.startsWith(prefix)) {
                return descriptor;
            }
        }
        return descriptors.get(0);
    }

    private static String urlPrefix(String jdbcUrlTemplate) {
        if (StrUtil.isBlank(jdbcUrlTemplate)) {
            return null;
        }
        int first = jdbcUrlTemplate.indexOf(':');
        if (first < 0) {
            return null;
        }
        int second = jdbcUrlTemplate.indexOf(':', first + 1);
        return second < 0 ? jdbcUrlTemplate.substring(0, first + 1) : jdbcUrlTemplate.substring(0, second + 1);
    }

    /**
     * 按 {@link DatasourceInfo#getType()} 建立连接。
     */
    public static DataSourceConnection connect(DatasourceInfo info) throws Exception {
        if (info == null || StrUtil.isBlank(info.getType())) {
            throw new IllegalArgumentException("数据源类型不能为空");
        }
        return require(info.getType()).connect(info);
    }

    /**
     * 所有已注册数据源类型的描述列表。
     */
    /**
     * 按类型查找已注册的数据源类型描述，不存在时返回 {@code null}。
     */
    public static DataSourceTypeDescriptor descriptor(String type) {
        if (StrUtil.isBlank(type)) {
            return null;
        }
        return DESCRIPTORS_BY_TYPE.get(type.toUpperCase());
    }

    public static List<DataSourceTypeDescriptor> descriptors() {
        return Collections.unmodifiableList(new ArrayList<>(DESCRIPTORS_BY_TYPE.values()));
    }

    /**
     * 所有已注册 provider。
     */
    public static List<DataSourceProvider> providers() {
        return Collections.unmodifiableList(new ArrayList<>(PROVIDERS));
    }
}
