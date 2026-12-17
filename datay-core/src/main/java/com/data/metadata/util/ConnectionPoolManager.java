package com.data.metadata.util;

import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.provider.JdbcDataSourceProvider;
import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 连接池管理器
 * 支持不同数据源单独创建连接池，避免驱动类冲突
 * 支持按数据源类型和版本加载对应的驱动包
 */
public class ConnectionPoolManager {

    private static final Map<String, HikariDataSource> dataSourcePool = new ConcurrentHashMap<>();
    private static final Map<String, DriverClassLoader> driverClassLoaders = new ConcurrentHashMap<>();
    private static final Map<String, List<java.sql.Driver>> registeredDrivers = new ConcurrentHashMap<>();

    // 默认连接池配置
    private static final int DEFAULT_MAX_POOL_SIZE = 20;
    private static final int DEFAULT_MIN_IDLE = 2;
    private static final long DEFAULT_CONNECTION_TIMEOUT = 10000;
    private static final long DEFAULT_IDLE_TIMEOUT = 600000;
    private static final long DEFAULT_MAX_LIFETIME = 1800000;
    // 定期探活空闲连接，提前剔除被 NAT/防火墙静默断开的死连接；Hikari 要求不小于 30s
    private static final long DEFAULT_KEEPALIVE_TIME = 30000;


    /**
     * 获取数据库连接（使用连接池）- 带版本信息
     */
    public static Connection getConnection(String url, String user, String password, String version) throws SQLException {
        String poolKey = generatePoolKey(url, user, password, version);
        return getConnectionFromPool(poolKey, url, user, password, version);
    }

    /**
     * 获取数据库连接（使用连接池）- 带版本信息。
     *
     * <p>必须把 {@link DatasourceInfo#getType()} 传入连接池创建流程：Doris、StarRocks 等
     * 复用 MySQL 协议的数据源仅凭 URL 会被识别成 MySQL，从而应用错误的连接属性
     * （例如 Doris 必须关闭服务端预编译，否则多字节字符会乱码）。类型同时参与连接池键，
     * 避免同一 URL 下不同数据源类型共用连接池。
     */
    public static Connection getConnection(DatasourceInfo datasourceInfo, String version) throws SQLException {
        String type = normalizedType(datasourceInfo.getType());
        String poolKey = generatePoolKey(
            datasourceInfo.getUrl(),
            datasourceInfo.getUsername(),
            datasourceInfo.getPassword(),
            version
        );
        if (type != null) {
            poolKey = poolKey + "|" + type;
        }
        return getConnectionFromPool(
            poolKey,
            datasourceInfo.getUrl(),
            datasourceInfo.getUsername(),
            datasourceInfo.getPassword(),
            version,
            datasourceInfo.getType(),
            null,
            null,
            null
        );
    }

    /**
     * 获取数据库连接（使用连接池）- 通用 JDBC：显式指定驱动类、驱动 Jar 与测试语句。
     *
     * <p>用于「通用 JDBC」数据源：驱动类名任意，且驱动 Jar 可能不在平台类路径上，
     * 需要通过隔离类加载器从指定 Jar/目录加载。
     *
     * @param datasourceInfo  数据源（类型、URL、账号等）
     * @param driverClassName JDBC 驱动类名，可为 {@code null}（回退到类型/URL 推断）
     * @param driverJarPath   驱动 Jar 文件或目录路径，可为 {@code null}（使用平台类路径）
     * @param testQuery       连通性测试语句，可为 {@code null}（默认 SELECT 1）
     */
    public static Connection getConnection(
        DatasourceInfo datasourceInfo,
        String driverClassName,
        String driverJarPath,
        String testQuery
    ) throws SQLException {
        String poolKey = generatePoolKey(
            datasourceInfo.getUrl(),
            datasourceInfo.getUsername(),
            datasourceInfo.getPassword(),
            "default"
        );
        String type = normalizedType(datasourceInfo.getType());
        if (type != null) {
            poolKey = poolKey + "|" + type;
        }
        if (driverClassName != null && !driverClassName.isBlank()) {
            poolKey = poolKey + "|" + driverClassName;
        }
        return getConnectionFromPool(
            poolKey,
            datasourceInfo.getUrl(),
            datasourceInfo.getUsername(),
            datasourceInfo.getPassword(),
            "default",
            datasourceInfo.getType(),
            driverClassName,
            driverJarPath,
            testQuery
        );
    }

    /**
     * 获取数据库连接（使用连接池）- 不带版本信息（向后兼容）
     */
    public static Connection getConnection(String url, String user, String password) throws SQLException {
        return getConnection(url, user, password, "default");
    }

    /**
     * 获取数据库连接（使用连接池）- 不带版本信息（向后兼容）
     */
    public static Connection getConnection(DatasourceInfo datasourceInfo) throws SQLException {
        return getConnection(datasourceInfo, "default");
    }

    /**
     * 从连接池获取连接
     */
    private static Connection getConnectionFromPool(String poolKey, String url, String user, String password, String version)
        throws SQLException {
        return getConnectionFromPool(poolKey, url, user, password, version, null, null, null, null);
    }

    private static Connection getConnectionFromPool(
        String poolKey,
        String url,
        String user,
        String password,
        String version,
        String type,
        String driverClassName,
        String driverJarPath,
        String testQuery
    ) throws SQLException {
        HikariDataSource dataSource = dataSourcePool.get(poolKey);

        if (dataSource == null) {
            synchronized (ConnectionPoolManager.class) {
                dataSource = dataSourcePool.get(poolKey);
                if (dataSource == null) {
                    dataSource = createDataSource(poolKey, url, user, password, version, type, driverClassName, driverJarPath, testQuery);
                    dataSourcePool.put(poolKey, dataSource);
                }
            }
        }

        return TaskConnectionRegistry.track(dataSource, dataSource.getConnection());
    }

    /**
     * 创建HikariCP数据源。
     *
     * <p>与具体数据库相关的差异（URL 转换、账号密码、驱动属性、连通性测试语句、驱动加载）
     * 由类型或 URL 对应的 {@link JdbcDataSourceProvider} 提供；通用 JDBC 可通过
     * {@code driverClassName / driverJarPath / testQuery} 显式覆盖驱动与测试语句。
     */
    private static HikariDataSource createDataSource(
        String poolKey,
        String url,
        String user,
        String password,
        String version,
        String type,
        String driverClassName,
        String driverJarPath,
        String testQuery
    ) {
        HikariConfig config = new HikariConfig();

        JdbcDataSourceProvider provider = resolveJdbcProvider(type, url);
        String resolvedUrl = provider != null ? provider.resolveJdbcUrl(url) : url;

        config.setJdbcUrl(resolvedUrl);
        if (provider == null || provider.requiresCredentials()) {
            config.setUsername(user);
            config.setPassword(password);
        } else {
            config.setUsername(null);
            config.setPassword(null);
        }
        config.setPoolName("HikariPool-" + poolKey);

        config.setMaximumPoolSize(DEFAULT_MAX_POOL_SIZE);
        config.setMinimumIdle(DEFAULT_MIN_IDLE);
        config.setConnectionTimeout(DEFAULT_CONNECTION_TIMEOUT);
        config.setIdleTimeout(DEFAULT_IDLE_TIMEOUT);
        config.setMaxLifetime(DEFAULT_MAX_LIFETIME);
        config.setKeepaliveTime(DEFAULT_KEEPALIVE_TIME);

        if (testQuery != null && !testQuery.isBlank()) {
            config.setConnectionTestQuery(testQuery);
        } else {
            config.setConnectionTestQuery(provider != null ? provider.getTestQuery() : "SELECT 1");
        }
        config.setValidationTimeout(5000);

        if (provider != null) {
            provider.dataSourceProperties().forEach(config::addDataSourceProperty);
        }

        DriverClassLoader providerDriverClassLoader = null;
        String effectiveDriverClassName = null;
        if (driverClassName != null && !driverClassName.isBlank()) {
            loadCustomDriver(driverClassName, driverJarPath, version);
        } else {
            providerDriverClassLoader = loadDriverWithCustomClassLoader(provider, version);
            if (provider != null) {
                String providerDriverClassName = provider.driverClassName(version);
                if (
                    providerDriverClassName != null &&
                    !providerDriverClassName.isBlank() &&
                    !"Unknown".equals(providerDriverClassName)
                ) {
                    effectiveDriverClassName = providerDriverClassName;
                }
            }
        }

        ClassLoader originalClassLoader = Thread.currentThread().getContextClassLoader();
        if (providerDriverClassLoader != null) {
            Thread.currentThread().setContextClassLoader(providerDriverClassLoader);
        }
        try {
            if (effectiveDriverClassName != null) {
                // Hikari 在未显式指定驱动类时交给 DriverManager 选择驱动。多个数据源类型共用同一
                // URL 前缀/驱动类但加载了不同驱动版本时（如 IoTDB 表模型与树模型），后加载的驱动
                // 会被先注册的驱动遮蔽。这里固定当前 Provider 的驱动类，并在设置驱动类及创建
                // 连接池时把线程上下文类加载器切到该类型的隔离类加载器，让 Hikari 直接实例化
                // 正确的驱动。setDriverClassName 会立即按类加载器校验驱动类，因此必须在切换
                // 类加载器之后调用。
                config.setDriverClassName(effectiveDriverClassName);
            }
            return new HikariDataSource(config);
        } finally {
            if (providerDriverClassLoader != null) {
                Thread.currentThread().setContextClassLoader(originalClassLoader);
            }
        }
    }

    /**
     * 按数据源类型或 JDBC URL 解析对应的数据源 Provider，无法匹配时返回 {@code null}。
     */
    private static JdbcDataSourceProvider resolveJdbcProvider(String type, String url) {
        if (type != null && !type.isBlank()) {
            DataSourceProvider provider = DataSourceProviderFactory.provider(type);
            if (provider instanceof JdbcDataSourceProvider jdbcProvider) {
                return jdbcProvider;
            }
        }
        return resolveJdbcProvider(url);
    }

    /**
     * 按 JDBC URL 解析对应的数据源 Provider，无法匹配时返回 {@code null}。
     *
     * <p>先用数据库类型精确匹配，再回退到 URL 前缀扫描。TiDB、Doris 等
     * provider 同样使用 {@code jdbc:mysql:} 前缀，仅靠前缀扫描可能拿到非 MySQL
     * 的 provider（例如给 MySQL 连接套上 Doris 的会话参数）。</p>
     */
    private static JdbcDataSourceProvider resolveJdbcProvider(String url) {
        if (url == null) {
            return null;
        }
        DBType dbType = DBUtils.getDBTypeEnum(url);
        if (dbType != null) {
            DataSourceProvider typedProvider = DataSourceProviderFactory.provider(dbType.name());
            if (typedProvider instanceof JdbcDataSourceProvider jdbcProvider) {
                return jdbcProvider;
            }
        }
        DataSourceProvider provider = DataSourceProviderFactory.providerForUrl(url);
        return provider instanceof JdbcDataSourceProvider jdbcProvider ? jdbcProvider : null;
    }

    /**
     * 使用自定义类加载器加载驱动
     */
    private static DriverClassLoader loadDriverWithCustomClassLoader(JdbcDataSourceProvider provider, String version) {
        if (provider == null) {
            return null;
        }

        String driverClassName = provider.driverClassName(version);
        if (driverClassName == null || driverClassName.isBlank() || "Unknown".equals(driverClassName)) {
            return null;
        }

        String driverKey = generateDriverKey(provider.typeName(), version, driverClassName);
        DriverClassLoader classLoader = driverClassLoaders.get(driverKey);

        if (classLoader == null) {
            synchronized (ConnectionPoolManager.class) {
                classLoader = driverClassLoaders.get(driverKey);
                if (classLoader == null) {
                    DriverClassLoader candidate = new DriverClassLoader();
                    // 加载该数据源驱动目录下的驱动包（平台不再自动下载驱动）
                    loadDriverJars(provider.driverDirectory(version), candidate, provider.typeName(), version);

                    try {
                        // 使用自定义类加载器加载驱动类
                        Class<?> driverClass = candidate.loadClass(driverClassName);
                        // 注册驱动
                        java.sql.Driver driver = (java.sql.Driver) driverClass.getDeclaredConstructor().newInstance();
                        registerDriverProxy(driver, candidate, driverKey);
                        classLoader = candidate;
                        driverClassLoaders.put(driverKey, candidate);
                    } catch (Exception e) {
                        throw driverLoadException(provider, version, driverClassName, e);
                    }
                }
            }
        }
        return classLoader;
    }

    /**
     * 构建驱动加载失败异常。未上传驱动时给出明确的上传提示，避免只暴露 NoClassDefFoundError。
     */
    private static RuntimeException driverLoadException(
        JdbcDataSourceProvider provider,
        String version,
        String driverClassName,
        Exception cause
    ) {
        File dir = provider.driverDirectory(version);
        File[] jars = dir == null
            ? null
            : dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".jar"));
        boolean hasLocalJar = jars != null && jars.length > 0;
        if (!hasLocalJar && !isOnPlatformClasspath(driverClassName)) {
            return new RuntimeException(
                "JDBC 驱动未安装：" +
                driverClassName +
                "。请在数据源页面「JDBC 驱动」处上传对应的驱动 jar 后重试。",
                cause
            );
        }
        return new RuntimeException("Failed to load driver: " + driverClassName, cause);
    }

    private static boolean isOnPlatformClasspath(String driverClassName) {
        try {
            Class.forName(driverClassName, false, ConnectionPoolManager.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 加载通用 JDBC 自定义驱动：从指定 Jar/目录用隔离类加载器加载驱动类并注册。
     *
     * <p>驱动类名任意（不受内置类型前缀限制），通过 {@link DriverClassLoader#loadDriverClass(String)}
     * 子优先加载；未提供 Jar 时回退到平台类路径。
     */
    private static void loadCustomDriver(String driverClassName, String driverJarPath, String version) {
        String driverKey = generateDriverKey("jdbc", version, driverClassName) + "|" + (driverJarPath == null ? "" : driverJarPath);
        DriverClassLoader classLoader = driverClassLoaders.get(driverKey);
        if (classLoader != null) {
            return;
        }
        synchronized (ConnectionPoolManager.class) {
            classLoader = driverClassLoaders.get(driverKey);
            if (classLoader != null) {
                return;
            }
            classLoader = new DriverClassLoader();
            driverClassLoaders.put(driverKey, classLoader);

            if (driverJarPath != null && !driverJarPath.isBlank()) {
                loadDriverJars(new File(driverJarPath), classLoader, "jdbc", version);
            }

            try {
                Class<?> driverClass = classLoader.loadDriverClass(driverClassName);
                java.sql.Driver driver = (java.sql.Driver) driverClass.getDeclaredConstructor().newInstance();
                registerDriverProxy(driver, classLoader, driverKey);
                System.out.println("Loaded custom JDBC driver: " + driverClassName + " from " + driverJarPath);
            } catch (Exception e) {
                throw new RuntimeException("Failed to load driver: " + driverClassName, e);
            }
        }
    }

    /**
     * 将隔离加载的驱动注册到 {@link java.sql.DriverManager}。
     *
     * <p>{@code DriverManager} 会按「调用方类加载器」过滤已注册驱动（{@code isDriverAllowed}）。
     * 在 Spring Boot devtools 等重启类加载器环境下，本类由重启类加载器加载，而调用 JDBC 的
     * HikariCP 由系统类加载器加载，导致 {@link DriverProxy} 被过滤、报 “No suitable driver”。
     * 因此优先用系统类加载器加载 {@link DriverProxy} 并创建代理实例，确保过滤通过；
     * 若系统类加载器无法加载（如可执行 fat jar），则回退为当前类加载器直接注册。
     */
    private static void registerDriverProxy(
        java.sql.Driver driver,
        DriverClassLoader classLoader,
        String driverKey
    ) throws Exception {
        java.sql.Driver proxy = createDriverProxy(driver, classLoader);
        java.sql.DriverManager.registerDriver(proxy);
        registeredDrivers.computeIfAbsent(driverKey, key -> new CopyOnWriteArrayList<>()).add(proxy);
    }

    private static java.sql.Driver createDriverProxy(java.sql.Driver driver, DriverClassLoader classLoader) throws Exception {
        ClassLoader systemClassLoader = ClassLoader.getSystemClassLoader();
        if (systemClassLoader != null && DriverProxy.class.getClassLoader() != systemClassLoader) {
            try {
                Class<?> proxyClass = Class.forName(DriverProxy.class.getName(), true, systemClassLoader);
                if (proxyClass != DriverProxy.class) {
                    return (java.sql.Driver) proxyClass.getConstructor(java.sql.Driver.class).newInstance(driver);
                }
            } catch (Throwable e) {
                System.err.println(
                    "Failed to register driver proxy via system classloader, falling back to current classloader: " + e.getMessage()
                );
            }
        }
        return new DriverProxy(driver, classLoader);
    }

    /**
     * 加载指定目录（或单个 jar 文件）下的驱动 jar。
     *
     * <p>驱动目录解析由各数据源 Provider 提供（见
     * {@link JdbcDataSourceProvider#driverDirectory(String)}）；目录或文件不存在时仅告警，
     * 驱动类仍可能由平台类路径提供。
     */
    private static void loadDriverJars(File dir, DriverClassLoader classLoader, String dbType, String version) {
        if (dir == null || !dir.exists()) {
            return;
        }
        if (dir.isFile()) {
            if (dir.getName().toLowerCase().endsWith(".jar")) {
                loadDriverJar(dir, classLoader, dbType, version);
            } else {
                System.err.println("Driver file is not a jar: " + dir.getPath() + " for " + dbType);
            }
            return;
        }
        File[] jarFiles = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".jar"));
        if (jarFiles == null || jarFiles.length == 0) {
            System.err.println("No JAR files found in driver directory: " + dir.getPath() + " for " + dbType);
            return;
        }
        for (File jarFile : jarFiles) {
            loadDriverJar(jarFile, classLoader, dbType, version);
        }
    }

    private static void loadDriverJar(File jarFile, DriverClassLoader classLoader, String dbType, String version) {
        try {
            classLoader.addDriverJar(jarFile.getAbsolutePath());
            System.out.println(
                "Loaded driver JAR: " + jarFile.getAbsolutePath() + " for " + dbType + " version " + version
            );
        } catch (Exception e) {
            System.err.println("Failed to load driver JAR: " + jarFile.getAbsolutePath() + ", error: " + e.getMessage());
        }
    }

    /**
     * 生成连接池键（带版本信息和密码指纹）。
     *
     * <p>连接池键必须包含密码指纹：同一个 URL、用户名在密码变更后是不同的连接配置，
     * 若沿用旧键会继续复用旧密码建立的连接，表现为「配置已更新但连接仍失败/仍成功」。
     * 这里只保存密码的 SHA-256 摘要前缀，不落明文密码。
     */
    private static String generatePoolKey(String url, String user, String password, String version) {
        return poolKeyPrefix(url, user, version) + "|" + credentialFingerprint(password);
    }

    /**
     * 规范化数据源类型，用于连接池键与 Provider 解析；空白类型返回 {@code null}。
     */
    private static String normalizedType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        return type.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 连接池键的公共前缀（不含密码指纹），用于按数据源关闭其全部连接池。
     */
    private static String poolKeyPrefix(String url, String user, String version) {
        return String.valueOf(url) + "|" + String.valueOf(user) + "|" + version;
    }

    /**
     * 计算密码指纹，用于区分同一 URL + 用户名下的不同凭据。
     */
    private static String credentialFingerprint(String password) {
        String secret = password == null ? "" : password;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                builder.append(Character.forDigit((digest[i] >> 4) & 0xF, 16));
                builder.append(Character.forDigit(digest[i] & 0xF, 16));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(secret.hashCode());
        }
    }

    /**
     * 生成驱动键（带版本信息）
     */
    private static String generateDriverKey(String dbType, String version, String driverClassName) {
        return dbType + "|" + version + "|" + driverClassName;
    }

    /**
     * 设置驱动包根目录（可选）
     */
    public static void setDriverBaseDir(String baseDir) {
        // 可以动态修改驱动包根目录
        // 注意：需要在创建连接池之前调用此方法
    }

    /**
     * 手动添加驱动包
     */
    public static void addDriverJar(String dbType, String version, String jarPath) {
        String driverKey = dbType + "|" + version;
        // 可以手动添加特定版本的驱动包
    }

    /**
     * 关闭连接池（带版本信息）：关闭该 URL + 用户名 + 版本下所有密码指纹的连接池。
     */
    public static void closePool(String url, String user, String version) {
        closePoolsMatching(poolKeyPrefix(url, user, version) + "|");
    }

    /**
     * 关闭连接池（不带版本信息）：关闭该 URL + 用户名下所有版本、所有密码指纹的连接池。
     *
     * <p>数据源被修改或删除时调用，确保后续连接使用最新的地址与凭据。
     */
    public static void closePool(String url, String user) {
        closePoolsMatching(String.valueOf(url) + "|" + String.valueOf(user) + "|");
    }

    /**
     * 驱动上传/替换后清理该类型的驱动类加载器与连接池，使新驱动立即生效。
     *
     * @param type 数据源类型，如 {@code DM}、{@code TDENGINE}；通用 JDBC 传 {@code JDBC}
     */
    public static void invalidateDriver(String type) {
        String normalized = normalizedType(type);
        if (normalized == null) {
            return;
        }

        List<String> poolKeys = new ArrayList<>();
        String poolSuffix = "|" + normalized;
        for (String key : dataSourcePool.keySet()) {
            if (key.endsWith(poolSuffix) || key.contains(poolSuffix + "|")) {
                poolKeys.add(key);
            }
        }
        for (String key : poolKeys) {
            closeQuietly(dataSourcePool.remove(key));
        }

        String driverPrefix = normalized + "|";
        List<String> driverKeys = new ArrayList<>();
        for (String key : driverClassLoaders.keySet()) {
            if (key.startsWith(driverPrefix) || ("JDBC".equals(normalized) && key.startsWith("jdbc|"))) {
                driverKeys.add(key);
            }
        }
        for (String key : driverKeys) {
            driverClassLoaders.remove(key);
            List<java.sql.Driver> drivers = registeredDrivers.remove(key);
            if (drivers == null) {
                continue;
            }
            for (java.sql.Driver driver : drivers) {
                try {
                    java.sql.DriverManager.deregisterDriver(driver);
                } catch (Exception e) {
                    System.err.println("Failed to deregister driver: " + e.getMessage());
                }
            }
        }
    }

    /**
     * 关闭所有键以指定前缀开头的连接池。
     */
    private static void closePoolsMatching(String prefix) {
        List<String> keys = new ArrayList<>();
        for (String key : dataSourcePool.keySet()) {
            if (key.startsWith(prefix)) {
                keys.add(key);
            }
        }
        for (String key : keys) {
            closeQuietly(dataSourcePool.remove(key));
        }
    }

    private static void closeQuietly(HikariDataSource dataSource) {
        HikariPoolCloser.closeQuietly(dataSource);
    }

    /**
     * 关闭所有连接池
     */
    public static void closeAllPools() {
        for (HikariDataSource dataSource : dataSourcePool.values()) {
            closeQuietly(dataSource);
        }
        dataSourcePool.clear();
        driverClassLoaders.clear();
        registeredDrivers.values().forEach(drivers -> {
            for (java.sql.Driver driver : drivers) {
                try {
                    java.sql.DriverManager.deregisterDriver(driver);
                } catch (Exception ignored) {
                    // ignore
                }
            }
        });
        registeredDrivers.clear();
    }

    /**
     * 获取连接池统计信息（带版本信息）
     */
    public static Map<String, Object> getPoolStats(String url, String user, String version) {
        String prefix = poolKeyPrefix(url, user, version) + "|";
        for (Map.Entry<String, HikariDataSource> entry : dataSourcePool.entrySet()) {
            if (entry.getKey().startsWith(prefix) && entry.getValue() != null) {
                HikariDataSource dataSource = entry.getValue();
                Map<String, Object> stats = new java.util.HashMap<>();
                stats.put("activeConnections", dataSource.getHikariPoolMXBean().getActiveConnections());
                stats.put("idleConnections", dataSource.getHikariPoolMXBean().getIdleConnections());
                stats.put("totalConnections", dataSource.getHikariPoolMXBean().getTotalConnections());
                stats.put("threadsAwaitingConnection", dataSource.getHikariPoolMXBean().getThreadsAwaitingConnection());
                return stats;
            }
        }

        return java.util.Collections.emptyMap();
    }

    /**
     * 获取连接池统计信息（不带版本信息，向后兼容）
     */
    public static Map<String, Object> getPoolStats(String url, String user) {
        return getPoolStats(url, user, "default");
    }
}
