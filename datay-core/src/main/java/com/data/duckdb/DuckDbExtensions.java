package com.data.duckdb;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * DuckDB 扩展安装工具。
 *
 * <p>扩展安装时优先使用本地离线包，只有本地不存在时才回退到 DuckDB 官方仓库。
 * 离线包目录按 DuckDB 官方布局组织：</p>
 *
 * <pre>
 * duckdb-extensions/
 *   v1.5.6/
 *     osx_arm64/
 *       httpfs.duckdb_extension.gz
 *       iceberg.duckdb_extension
 *       ...
 * </pre>
 *
 * <p>目录可以通过 {@code -Ddatay.duckdb.extensions.dir=...} 或环境变量
 * {@code DATAY_DUCKDB_EXTENSIONS_DIR} 指定，默认使用工作目录下的
 * {@code duckdb-extensions}。是否允许联网回退由
 * {@code -Ddatay.duckdb.extensions.fallback-remote} 或
 * {@code DATAY_DUCKDB_EXTENSIONS_FALLBACK_REMOTE} 控制，默认允许。</p>
 */
public final class DuckDbExtensions {

    private static final Logger LOG = LoggerFactory.getLogger(DuckDbExtensions.class);

    /** 业务代码使用到的 DuckDB 扩展（使用官方扩展文件名）。 */
    public static final List<String> REQUIRED_EXTENSIONS = List.of(
        "httpfs",
        "iceberg",
        "avro",
        "ducklake",
        "mysql_scanner",
        "postgres_scanner",
        "sqlite_scanner",
        "excel",
        "quack"
    );

    private static final Map<String, String> ALIASES = Map.of(
        "mysql", "mysql_scanner",
        "postgres", "postgres_scanner",
        "postgresql", "postgres_scanner",
        "sqlite", "sqlite_scanner"
    );

    private static final String DEFAULT_EXTENSION_DIR = "duckdb-extensions";

    private static final Object INSTALL_LOCK = new Object();

    private static final Set<String> INSTALLED = ConcurrentHashMap.newKeySet();

    private static volatile String configuredDir;
    private static volatile boolean fallbackRemote = true;
    private static volatile Environment environment;
    private static volatile Path resolvedRoot;

    private DuckDbExtensions() {}

    /**
     * 应用启动时注入配置。不会主动安装任何扩展，只影响后续按需安装时的查找路径。
     *
     * @param dir            离线包根目录，为空时使用环境变量或默认目录
     * @param fallbackRemote 本地离线包不存在时是否允许联网安装
     */
    public static void configure(String dir, boolean fallbackRemote) {
        synchronized (INSTALL_LOCK) {
            String normalized = dir == null ? null : dir.trim();
            if (normalized != null && normalized.isEmpty()) {
                normalized = null;
            }
            configuredDir = normalized;
            DuckDbExtensions.fallbackRemote = fallbackRemote;
            environment = null;
            resolvedRoot = null;
            INSTALLED.clear();
        }
    }

    /**
     * 确保扩展可用。已安装时直接返回；否则先尝试本地离线包，再按配置决定是否联网安装。
     */
    public static void install(Statement statement, String extension) throws SQLException {
        String name = canonicalName(extension);
        if (name == null || name.isEmpty()) {
            throw new SQLException("DuckDB 扩展名称不能为空");
        }

        synchronized (INSTALL_LOCK) {
            if (isInstalled(statement, name)) {
                return;
            }

            Environment env = environment(statement);
            Path root = findLocalRoot();
            Path local = findLocalExtension(root, env.version(), env.platform(), name);
            if (local != null) {
                try {
                    statement.execute("INSTALL '" + escapeSqlString(local.toString()) + "'");
                    INSTALLED.add(name);
                    LOG.info("DuckDB 扩展 {} 已从本地离线包安装: {}", name, local);
                    return;
                } catch (SQLException e) {
                    if (!fallbackRemote) {
                        throw new SQLException(
                            "DuckDB 扩展 " + name + " 本地离线包安装失败: " + local + "，" + e.getMessage(),
                            e
                        );
                    }
                    LOG.warn("DuckDB 扩展 {} 本地离线包安装失败，尝试联网安装: {}", name, e.getMessage());
                }
            }

            if (!fallbackRemote) {
                throw new SQLException(
                    "未找到 DuckDB 扩展 " + name + " 的本地离线包，且已禁用联网安装。"
                        + "请把离线包放到 " + extensionSearchHint(env) + "，"
                        + "或设置 DATAY_DUCKDB_EXTENSIONS_DIR 指向离线包目录。"
                );
            }

            try {
                statement.execute("INSTALL " + name);
                INSTALLED.add(name);
                LOG.info("DuckDB 扩展 {} 本地离线包不存在，已从互联网安装", name);
            } catch (SQLException e) {
                throw new SQLException(
                    "DuckDB 扩展 " + name + " 安装失败：本地离线包不存在，联网安装也失败。"
                        + "请检查网络，或把离线包放到 " + extensionSearchHint(env) + "。",
                    e
                );
            }
        }
    }

    /**
     * 确保扩展可用（自动创建并关闭 Statement）。
     */
    public static void install(Connection connection, String extension) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            install(statement, extension);
        }
    }

    /**
     * 扩展别名归一化为官方扩展文件名，例如 {@code mysql -> mysql_scanner}。
     */
    static String canonicalName(String extension) {
        if (extension == null) {
            return null;
        }
        String name = extension.trim().toLowerCase(Locale.ROOT);
        return ALIASES.getOrDefault(name, name);
    }

    /**
     * 在离线包根目录中查找扩展文件，支持带版本目录和扁平目录两种布局。
     */
    static Path findLocalExtension(Path root, String version, String platform, String extension) {
        if (root == null || version == null || platform == null || extension == null) {
            return null;
        }
        String name = canonicalName(extension);
        List<String> directories = List.of(
            version + "/" + platform,
            platform,
            ""
        );
        List<String> fileNames = List.of(
            name + ".duckdb_extension.gz",
            name + ".duckdb_extension"
        );
        for (String directory : directories) {
            Path dir = directory.isEmpty() ? root : root.resolve(directory);
            for (String fileName : fileNames) {
                Path candidate = dir.resolve(fileName);
                if (Files.isRegularFile(candidate)) {
                    return candidate.toAbsolutePath().normalize();
                }
            }
        }
        return null;
    }

    private static boolean isInstalled(Statement statement, String name) throws SQLException {
        if (INSTALLED.contains(name)) {
            return true;
        }
        try (ResultSet rs = statement.executeQuery("SELECT extension_name, installed FROM duckdb_extensions()")) {
            while (rs.next()) {
                if (rs.getBoolean(2)) {
                    INSTALLED.add(rs.getString(1));
                }
            }
        }
        return INSTALLED.contains(name);
    }

    private static Environment environment(Statement statement) throws SQLException {
        Environment cached = environment;
        if (cached != null) {
            return cached;
        }
        String version = querySingle(statement, "PRAGMA version");
        String platform = querySingle(statement, "PRAGMA platform");
        if (version == null || version.isBlank()) {
            version = querySingle(statement, "SELECT version()");
        }
        if (version == null || version.isBlank()) {
            version = defaultVersion();
        }
        if (platform == null || platform.isBlank()) {
            platform = detectPlatform();
        }
        Environment loaded = new Environment(normalizeVersion(version), platform);
        environment = loaded;
        return loaded;
    }

    private static String querySingle(Statement statement, String sql) {
        try (ResultSet rs = statement.executeQuery(sql)) {
            if (rs.next()) {
                return rs.getString(1);
            }
        } catch (SQLException e) {
            LOG.debug("查询 DuckDB 环境信息失败: {} - {}", sql, e.getMessage());
        }
        return null;
    }

    private static Path findLocalRoot() {
        Path cached = resolvedRoot;
        if (cached != null) {
            return cached;
        }
        List<String> candidates = new ArrayList<>();
        addCandidate(candidates, configuredDir);
        addCandidate(candidates, System.getProperty("datay.duckdb.extensions.dir"));
        addCandidate(candidates, System.getenv("DATAY_DUCKDB_EXTENSIONS_DIR"));
        addCandidate(candidates, DEFAULT_EXTENSION_DIR);
        addCandidate(candidates, jarDirectory() + "/" + DEFAULT_EXTENSION_DIR);

        for (String candidate : candidates) {
            try {
                Path path = Paths.get(candidate).toAbsolutePath().normalize();
                if (Files.isDirectory(path)) {
                    resolvedRoot = path;
                    return path;
                }
            } catch (RuntimeException e) {
                LOG.debug("忽略无效的 DuckDB 扩展目录 {}: {}", candidate, e.getMessage());
            }
        }
        return null;
    }

    private static void addCandidate(List<String> candidates, String candidate) {
        if (candidate == null) {
            return;
        }
        String value = candidate.trim();
        if (value.isEmpty() || candidates.contains(value)) {
            return;
        }
        candidates.add(value);
    }

    private static String jarDirectory() {
        try {
            Path location = Paths.get(
                DuckDbExtensions.class.getProtectionDomain().getCodeSource().getLocation().toURI()
            );
            if (Files.isRegularFile(location)) {
                location = location.getParent();
            }
            return location == null ? "" : location.toAbsolutePath().normalize().toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String extensionSearchHint(Environment env) {
        Path root = findLocalRoot();
        if (root == null) {
            return "<工作目录>/" + DEFAULT_EXTENSION_DIR + "/<version>/<platform>/";
        }
        return root + "/" + env.version() + "/" + env.platform() + "/";
    }

    private static String normalizeVersion(String version) {
        String value = version == null ? "" : version.trim();
        if (value.isEmpty()) {
            return "v" + defaultVersion();
        }
        return value.startsWith("v") ? value : "v" + value;
    }

    private static String defaultVersion() {
        // 仅在 PRAGMA version 不可用时兜底，正常路径会从 DuckDB 引擎读取实际版本。
        return "1.5.6";
    }

    private static String detectPlatform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean arm64 = arch.contains("aarch64") || arch.contains("arm64");
        if (os.contains("win")) {
            return "windows_amd64";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return arm64 ? "osx_arm64" : "osx_amd64";
        }
        return arm64 ? "linux_arm64" : "linux_amd64";
    }

    private static String escapeSqlString(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    /**
     * 当前连接对应的扩展安装环境。
     */
    private record Environment(String version, String platform) {}
}
