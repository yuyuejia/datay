package com.data.metadata.util;

import cn.hutool.core.collection.ArrayIter;
import cn.hutool.core.exceptions.ExceptionUtil;
import cn.hutool.core.io.IoUtil;
import cn.hutool.core.lang.func.Func1;
import cn.hutool.db.DbUtil;
import cn.hutool.db.StatementUtil;
import cn.hutool.db.handler.BeanListHandler;
import cn.hutool.db.handler.RsHandler;
import cn.hutool.db.sql.NamedSql;
import cn.hutool.db.sql.SqlBuilder;
import cn.hutool.db.sql.SqlExecutor;
import cn.hutool.crypto.digest.DigestUtil;
import com.alibaba.fastjson2.JSONObject;
import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.provider.JdbcDataSourceProvider;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.IndexMeta;
import com.data.metadata.TableMeta;
import com.zaxxer.hikari.pool.HikariProxyConnection;
import com.zaxxer.hikari.pool.ProxyConnection;
import org.duckdb.DuckDBAppender;

import java.lang.reflect.Field;
import java.io.File;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL执行器，全部为静态方法，执行查询或非查询的SQL语句<br>
 * 此方法为JDBC的简单封装，与数据库类型无关
 *
 */
public class DBUtils {

    private static final String URL = "jdbc:mysql://127.0.0.1:3306/?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai";
    private static final String USER = "root";
    private static final String PASSWORD = "1234qwer";

    static {
        try {
            // 手动加载驱动类（可选）
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException e) {
            e.printStackTrace();
        }
    }

    //    public static Connection getConnection() throws SQLException {
    //        return DriverManager.getConnection(URL, USER, PASSWORD);
    //    }
    //
    //    /**
    //     * 获取数据库连接
    //     * @return 数据库连接对象
    //     * @throws SQLException 如果获取连接时出现 SQL 异常
    //     */
    //    public static Connection getConnection(DataSourceDTO dataSource) throws SQLException {
    //        Connection conn = DriverManager.getConnection(dataSource.getUrl(), dataSource.getUsername(), dataSource.getPassword());
    //        // 设置流式读取参数
    //        //        if (url.contains("mysql:")) {
    //        //            conn.setAutoCommit(false);
    //        //            conn.createStatement().execute("SET net_write_timeout=120");
    //        //        }
    //        return conn;
    //    }
    //
    //    /**
    //     * 获取数据库连接
    //     * @return 数据库连接对象
    //     * @throws SQLException 如果获取连接时出现 SQL 异常
    //     */
    //    public static Connection getConnection(String url, String user, String password) throws SQLException {
    //        Connection conn = DriverManager.getConnection(url, user, password);
    //        // 设置流式读取参数
    //        //        if (url.contains("mysql:")) {
    //        //            conn.setAutoCommit(false);
    //        //            conn.createStatement().execute("SET net_write_timeout=120");
    //        //        }
    //        return conn;
    //    }
    //
    //    public static Connection getConnection(DatasourceInfo datasourceInfo) throws SQLException {
    //        Connection conn = DriverManager.getConnection(datasourceInfo.getUrl(), datasourceInfo.getUsername(), datasourceInfo.getPassword());
    //        return conn;
    //    }

    /**
     * 获取默认数据库连接（使用连接池）
     */
    public static Connection getConnection() throws SQLException {
        return ConnectionPoolManager.getConnection(URL, USER, PASSWORD);
    }

    /**
     * 获取数据库连接（使用连接池）
     * @return 数据库连接对象
     * @throws SQLException 如果获取连接时出现 SQL 异常
     */
    public static Connection getConnection(String url, String user, String password) throws SQLException {
        return ConnectionPoolManager.getConnection(url, user, password);
    }

    /**
     * 获取数据库连接（使用连接池）。
     *
     * <p>连接建立及 DuckLake / Quack 等特殊初始化由对应数据源 Provider 负责。
     */
    public static Connection getConnection(DatasourceInfo datasourceInfo) throws SQLException {
        JdbcDataSourceProvider jdbcProvider = resolveJdbcProvider(datasourceInfo);
        if (jdbcProvider != null) {
            return jdbcProvider.openConnection(datasourceInfo);
        }
        return ConnectionPoolManager.getConnection(datasourceInfo);
    }

    public static final String DUCKLAKE_CATALOG = "ducklake";
    public static final String QUACK_CATALOG = "quack";
    public static final String POLARIS_CATALOG = "polaris";

    // DuckLake 本地挂载文件目录（相对于工作目录）
    private static final String DUCKLAKE_LOCAL_DIR = "log/ducklake";
    // Polaris 本地挂载文件目录（相对于工作目录）
    private static final String POLARIS_LOCAL_DIR = "log/polaris";

    /**
     * 计算 DuckLake 元数据位置（用于生成本地挂载文件与串行锁）。
     *
     * <p>DuckLake 元数据（文件或 postgres/mysql/sqlite 元数据库）在同一进程内只能被挂载一次，
     * 因此本地挂载文件必须以元数据位置为唯一键，而不能包含 s3 等扩展参数，
     * 否则同一元数据会生成多个 DuckDB 实例并相互冲突（Unique file handle conflict）。
     */
    public static String resolveDuckLakeMetadataLocation(DatasourceInfo datasourceInfo) {
        String meta = datasourceInfo.getUrl();
        if (meta == null) {
            return "";
        }
        if (meta.startsWith("ducklake:")) {
            meta = meta.substring("ducklake:".length());
        }
        String lower = meta.toLowerCase(Locale.ROOT);
        boolean remoteMetadata =
            lower.startsWith("postgres:") ||
            lower.startsWith("mysql:") ||
            lower.startsWith("sqlite:") ||
            lower.startsWith("duckdb:");
        if (!remoteMetadata) {
            File file = new File(meta);
            if (!file.isAbsolute()) {
                file = new File(System.getProperty("user.dir"), meta);
            }
            try {
                // getCanonicalPath 会解析符号链接并统一 Windows 盘符/大小写，
                // 避免同一元数据因相对路径、绝对路径或大小写不同而生成多个 DuckDB 实例。
                meta = file.getCanonicalPath();
            } catch (java.io.IOException e) {
                meta = file.toPath().normalize().toAbsolutePath().toString();
            }
        }
        return meta;
    }

    /**
     * 根据 DuckLake 元数据位置计算其本地 DuckDB 文件的 JDBC URL。
     *
     * <p>不同的 DuckLake 使用不同的本地 DuckDB 文件；同一个 DuckLake 元数据始终复用同一文件，
     * 避免同一元数据被重复挂载时触发 DuckDB 的 "Unique file handle conflict"。
     */
    public static String resolveDuckLakeJdbcUrl(DatasourceInfo datasourceInfo) {
        String hash = DigestUtil.sha256Hex(resolveDuckLakeMetadataLocation(datasourceInfo)).substring(0, 16);

        File dir = new File(System.getProperty("user.dir"), DUCKLAKE_LOCAL_DIR);
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw new IllegalStateException("无法创建 DuckLake 本地挂载目录: " + dir.getAbsolutePath());
        }
        File dbFile = new File(dir, "ducklake_" + hash + ".duckdb");
        return "jdbc:duckdb:" + dbFile.getAbsolutePath();
    }

    /**
     * 根据 Polaris 数据源配置计算其本地 DuckDB scratch 文件的 JDBC URL。
     *
     * <p>Polaris 的读写实际由 DuckDB 完成：每个 Polaris 数据源使用独立的本地 DuckDB 文件，
     * 在其中 {@code ATTACH} 对应的 Iceberg REST Catalog。连接池以该文件路径为键，
     * 因此必须把连接地址与 Catalog 相关配置纳入哈希，避免不同 Polaris 实例共用连接池。</p>
     */
    public static String resolvePolarisJdbcUrl(DatasourceInfo datasourceInfo) {
        StringBuilder identity = new StringBuilder();
        identity.append(String.valueOf(datasourceInfo.getUrl()));
        Map<String, String> extraParams = datasourceInfo.getExtraParams();
        if (extraParams != null) {
            identity.append('|').append(String.valueOf(extraParams.get("polaris.catalog_uri")));
            identity.append('|').append(String.valueOf(extraParams.get("polaris.scope")));
            identity.append('|').append(String.valueOf(extraParams.get("polaris.oauth2_server_uri")));
        }
        String hash = DigestUtil.sha256Hex(identity.toString()).substring(0, 16);

        File dir = new File(System.getProperty("user.dir"), POLARIS_LOCAL_DIR);
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw new IllegalStateException("无法创建 Polaris 本地挂载目录: " + dir.getAbsolutePath());
        }
        File dbFile = new File(dir, "polaris_" + hash + ".duckdb");
        return "jdbc:duckdb:" + dbFile.getAbsolutePath();
    }

    /**
     * 判断连接是否挂载了 Quack 远程 catalog。
     */
    public static boolean isQuackConnection(Connection conn) {
        try {
            try (ResultSet rs = conn.getMetaData().getCatalogs()) {
                while (rs.next()) {
                    // 部分驱动（如 IoTDB 1.3.x）的 getCatalogs 结果列名与 JDBC 规范不一致，
                    // 直接按 TABLE_CAT 读取会抛 NPE；getCatalogs 第一列就是 catalog 名。
                    if (QUACK_CATALOG.equals(rs.getString(1))) {
                        return true;
                    }
                }
            }
        } catch (SQLException | RuntimeException ignored) {
            // ignore
        }
        return false;
    }

    /**
     * 判断连接是否挂载了 DuckLake catalog。
     */
    public static boolean isDuckLakeConnection(Connection conn) {
        try {
            try (ResultSet rs = conn.getMetaData().getCatalogs()) {
                while (rs.next()) {
                    if (DUCKLAKE_CATALOG.equals(rs.getString(1))) {
                        return true;
                    }
                }
            }
        } catch (SQLException | RuntimeException ignored) {
            // ignore
        }
        return false;
    }

    /**
     * 判断连接是否挂载了 Polaris（Iceberg REST）catalog。
     */
    public static boolean isPolarisConnection(Connection conn) {
        try {
            try (ResultSet rs = conn.getMetaData().getCatalogs()) {
                while (rs.next()) {
                    if (POLARIS_CATALOG.equals(rs.getString("TABLE_CAT"))) {
                        return true;
                    }
                }
            }
        } catch (SQLException ignored) {
            // ignore
        }
        return false;
    }

    /**
     * 将 SQL 包装为 Quack 远程查询。
     *
     * <p>本地把远端挂载为 catalog {@code quack}，但 Quack 1.5.3 对
     * {@code "quack"."schema"."table"} 形式的表引用有缺陷（会丢失 schema）。
     * 这里去掉本地 catalog 限定符并交给 {@code quack.query()} 在远端执行。
     */
    public static String wrapQuackQuery(String sql) {
        String remoteSql = sql.replaceAll("(?i)(?<![A-Za-z0-9_])\"?quack\"?\\s*\\.\\s*", "");
        String tag = "$quack$";
        if (remoteSql.contains(tag)) {
            tag = "$quack_query$";
        }
        if (remoteSql.contains(tag)) {
            return "SELECT * FROM quack.query('" + remoteSql.replace("'", "''") + "')";
        }
        return "SELECT * FROM quack.query(" + tag + remoteSql + tag + ")";
    }

    /**
     * 在 Quack 远端执行非查询语句（DDL/DML）。
     *
     * @return 远端返回的结果行数
     */
    public static int executeQuack(Connection conn, String sql) throws SQLException {
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(wrapQuackQuery(sql))) {
            int rows = 0;
            while (rs.next()) {
                rows++;
            }
            return rows;
        }
    }

    /**
     * 获取数据库连接（不使用连接池，保持向后兼容性）
     * @return 数据库连接对象
     * @throws SQLException 如果获取连接时出现 SQL 异常
     * @deprecated 建议使用连接池版本，此方法仅用于向后兼容
     */
    @Deprecated
    public static Connection getDirectConnection(String url, String user, String password) throws SQLException {
        Connection conn = DriverManager.getConnection(url, user, password);
        return conn;
    }

    /**
     * 反射获取 HikariProxyConnection 中的底层真实连接
     */
    public static Connection getRawConnection(HikariProxyConnection proxyConn) throws SQLException {
        try {
            // Hikari 5.1 中，HikariProxyConnection 的底层连接存储在 "delegate" 私有字段中
            Field delegateField = ProxyConnection.class.getDeclaredField("delegate");
            delegateField.setAccessible(true); // 允许访问私有字段
            return (Connection) delegateField.get(proxyConn);
        } catch (NoSuchFieldException e) {
            throw new SQLException("Hikari 版本不兼容，未找到 delegate 字段", e);
        } catch (IllegalAccessException e) {
            throw new SQLException("反射访问 delegate 字段失败", e);
        }
    }

    private static final Pattern OFFSET_SPACE_PATTERN = Pattern.compile("(?<=\\d) +([+-]\\d{2}:?\\d{2})$");

    /** 非 ISO 历史格式的兜底解析器；静态复用，避免每次解析重复创建。 */
    private static final DateTimeFormatter[] LEGACY_DATE_TIME_FORMATTERS = {
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.S"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
    };

    // 在类中添加日期时间处理方法
    public static LocalDateTime parseDateTime(String dateTimeStr) {
        if (dateTimeStr == null || dateTimeStr.trim().isEmpty()) {
            return null;
        }

        String trimmed = dateTimeStr.trim();

        // SQL Server datetime2/datetimeoffset 等驱动的字符串形如
        // "2026-10-24 12:34:56.1234567" / "2026-10-24 12:34:56 +08:00"，
        // 统一为 ISO-8601 形式后再解析，避免精度位或时区偏移导致解析失败。
        String normalized = trimmed;
        if (normalized.length() > 10 && normalized.charAt(10) == ' ') {
            normalized = normalized.substring(0, 10) + "T" + normalized.substring(11).trim();
        }
        normalized = OFFSET_SPACE_PATTERN.matcher(normalized).replaceFirst("$1");

        // 常见 ISO 格式按形态直接解析，避免用异常驱动格式尝试。
        // 日期时间解析位于 CDC 热路径，异常构造和栈填充的开销远高于格式判断。
        try {
            if (normalized.length() == 10) {
                return LocalDate.parse(normalized).atStartOfDay();
            }
            if (normalized.length() > 10) {
                if (hasUtcOffset(normalized)) {
                    return OffsetDateTime.parse(normalized).toLocalDateTime();
                }
                return LocalDateTime.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            }
        } catch (Exception ignored) {
            // 非常见格式，走下方历史格式兜底
        }

        for (DateTimeFormatter formatter : LEGACY_DATE_TIME_FORMATTERS) {
            try {
                return LocalDateTime.parse(trimmed, formatter);
            } catch (Exception ignored) {
                // 继续尝试下一种格式
            }
        }

        throw new IllegalArgumentException("无法解析日期时间格式: " + trimmed);
    }

    /**
     * 判断 ISO 日期时间字符串在时间部分之后是否带 UTC 偏移（{@code Z}、{@code +08:00}、{@code -05:00} 等）。
     */
    private static boolean hasUtcOffset(String text) {
        int timeSeparator = text.indexOf('T');
        if (timeSeparator < 0) {
            return false;
        }
        for (int i = timeSeparator + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == 'Z' || c == '+' || c == '-') {
                return true;
            }
        }
        return false;
    }

    /**
     * 为单条记录构建字段访问器。
     *
     * <p>批量写入时应每行只构建一次，再对每个目标字段复用，避免逐字段遍历整条记录：
     * 大小写不一致时由 O(列数 × 字段数) 降为 O(列数 + 字段数)。</p>
     */
    public static RecordLookup recordLookup(JSONObject record) {
        return new RecordLookup(record);
    }

    /**
     * 记录字段访问器：精确匹配为 O(1)；首次大小写不匹配时才建立一次忽略大小写的索引。
     */
    public static final class RecordLookup {

        private final JSONObject record;
        private Map<String, String> actualKeysByLowerCase;

        private RecordLookup(JSONObject record) {
            this.record = record;
        }

        public boolean contains(String columnName) {
            if (record == null || columnName == null) {
                return false;
            }
            if (record.containsKey(columnName)) {
                return true;
            }
            return index().containsKey(columnName.toLowerCase(Locale.ROOT));
        }

        public Object get(String columnName) {
            if (record == null || columnName == null) {
                return null;
            }
            if (record.containsKey(columnName)) {
                return record.get(columnName);
            }
            String actualKey = index().get(columnName.toLowerCase(Locale.ROOT));
            return actualKey == null ? null : record.get(actualKey);
        }

        private Map<String, String> index() {
            if (actualKeysByLowerCase == null) {
                Map<String, String> keys = new HashMap<>(Math.max(16, record.size() * 2));
                for (String key : record.keySet()) {
                    if (key != null) {
                        // 同名字段仅大小写不同时，保留首次出现的 key，避免索引被覆盖
                        keys.putIfAbsent(key.toLowerCase(Locale.ROOT), key);
                    }
                }
                actualKeysByLowerCase = keys;
            }
            return actualKeysByLowerCase;
        }
    }

    /**
     * 从记录中按字段名取值（单次调用）。
     * <p>批量场景请先调用 {@link #recordLookup(JSONObject)} 复用索引。</p>
     */
    public static Object getRecordValue(JSONObject record, String columnName) {
        if (record == null || columnName == null) {
            return null;
        }
        if (record.containsKey(columnName)) {
            return record.get(columnName);
        }
        for (String key : record.keySet()) {
            if (key != null && key.equalsIgnoreCase(columnName)) {
                return record.get(key);
            }
        }
        return null;
    }

    /**
     * 记录中是否包含指定字段（忽略大小写，单次调用）。
     */
    public static boolean containsColumn(JSONObject record, String columnName) {
        if (record == null || columnName == null) {
            return false;
        }
        if (record.containsKey(columnName)) {
            return true;
        }
        for (String key : record.keySet()) {
            if (key != null && key.equalsIgnoreCase(columnName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 按目标列从记录中取值并写入 Appender。
     *
     * <p>字段名忽略大小写匹配；记录中没有该字段且目标列有默认值时写入数据库默认值，
     * 避免目标表独有字段被显式写成 NULL。记录中显式给出 {@code null} 时仍写入 NULL。</p>
     */
    public static void appendRecordValue(DuckDBAppender appender, ColumnMeta column, JSONObject record)
        throws SQLException {
        appendRecordValue(appender, column, recordLookup(record));
    }

    /**
     * 按目标列从记录中取指定源字段的值并写入 Appender。
     */
    public static void appendRecordValue(DuckDBAppender appender, ColumnMeta column, JSONObject record,
                                         String sourceColumnName) throws SQLException {
        appendRecordValue(appender, column, recordLookup(record), sourceColumnName);
    }

    /**
     * 使用已构建的记录访问器写入 Appender，避免每列重复遍历记录字段。
     */
    public static void appendRecordValue(DuckDBAppender appender, ColumnMeta column, RecordLookup lookup)
        throws SQLException {
        appendRecordValue(appender, column, lookup, column == null ? null : column.getName());
    }

    /**
     * 使用已构建的记录访问器按指定源字段写入 Appender。
     */
    public static void appendRecordValue(DuckDBAppender appender, ColumnMeta column, RecordLookup lookup,
                                         String sourceColumnName) throws SQLException {
        if (column == null) {
            appender.appendNull();
            return;
        }
        RecordLookup values = lookup == null ? recordLookup(null) : lookup;
        if (!values.contains(sourceColumnName) && hasDefaultValue(column)) {
            appender.appendDefault();
            return;
        }
        appendValue(appender, column, values.get(sourceColumnName));
    }

    public static boolean hasDefaultValue(ColumnMeta column) {
        String defaultValue = column.getDefaultValue();
        return defaultValue != null && !defaultValue.isBlank();
    }

    /**
     * 按列元数据把值写入 DuckDB Appender。
     *
     * <p>DuckDB 的 Appender 对 {@code DECIMAL} 要求 BigDecimal 的 scale 与目标列完全一致：
     * 例如 {@code DECIMAL(10,2)} 列必须写入 scale=2 的 BigDecimal。Oracle、PostgreSQL 等
     * 驱动对整数金额常返回 scale=0 的 BigDecimal（如 {@code 60}），直接写入会报
     * {@code invalid decimal scale}。这里按目标列 scale 统一归一化，避免跨库同步时
     * 因驱动返回的 scale 不同而失败。</p>
     */
    public static void appendValue(DuckDBAppender appender, ColumnMeta column, Object value) throws SQLException {
        if (value == null) {
            appender.appendNull();
            return;
        }
        String type = column == null || column.getType() == null ? "" : column.getType().toUpperCase().trim();
        if (type.startsWith("DECIMAL") || type.startsWith("NUMERIC")) {
            int scale = column.getScale();
            if (scale < 0) {
                // DuckDB 裸 DECIMAL 的默认 scale 为 3
                scale = 3;
            }
            appender.append(toBigDecimal(value).setScale(scale, RoundingMode.HALF_UP));
            return;
        }
        appendValue(appender, column == null ? null : column.getType(), value);
    }

    public static void appendValue(DuckDBAppender appender, String fieldType, Object value) throws SQLException {
        if (value == null) {
            appender.appendNull();
            return;
        }
        String type = fieldType == null ? "" : fieldType.toUpperCase().trim();

        try {
            if ("BIGINT".equals(type) || type.endsWith("BIGINT")) {
                appender.append(toLong(value));
            } else if ("TINYINT".equals(type) || "UTINYINT".equals(type) || type.endsWith("TINYINT")) {
                appender.append(toByte(value));
            } else if ("SMALLINT".equals(type) || "USMALLINT".equals(type) || type.endsWith("SMALLINT")) {
                appender.append(toShort(value));
            } else if ("INTEGER".equals(type) || "INT".equals(type) || type.endsWith("INTEGER")) {
                appender.append(toInt(value));
            } else if ("HUGEINT".equals(type)) {
                // DuckDB JDBC 的 append(long) 按 BIGINT 发送，写入 HUGEINT 列会类型不匹配；
                // 必须使用 BigInteger 重载，由驱动转换为 HUGEINT。
                appender.append(toBigInteger(value));
            } else if ("DOUBLE".equals(type) || type.endsWith("DOUBLE")) {
                appender.append(toDouble(value));
            } else if ("FLOAT".equals(type) || "REAL".equals(type) || type.endsWith("FLOAT")) {
                appender.append(toFloat(value));
            } else if (type.startsWith("DECIMAL") || type.startsWith("NUMERIC")) {
                appender.append(toBigDecimal(value));
            } else if ("BOOLEAN".equals(type) || type.endsWith("BOOLEAN")) {
                appender.append(toBoolean(value));
            } else if ("BIT".equals(type)) {
                appender.append((byte) (toBoolean(value) ? 1 : 0));
            } else if ("BLOB".equals(type) || "BINARY".equals(type) || "VARBINARY".equals(type)) {
                appender.append(toByteArray(value));
            } else if ("UUID".equals(type)) {
                appender.append(toUuid(value));
            } else if ("TIMESTAMP_NS".equals(type)) {
                appender.append(toLocalDateTime(value));
            } else if ("TIMESTAMPTZ".equals(type) || type.contains("WITH TIME ZONE")) {
                appender.append(toOffsetDateTime(value));
            } else if ("DATE".equals(type)) {
                appender.append(toLocalDate(value));
            } else if ("TIME".equals(type)) {
                appender.append(toLocalTime(value));
            } else if ("DATETIME".equals(type) || "TIMESTAMP".equals(type) || type.endsWith("TIMESTAMP")) {
                appender.append(toLocalDateTime(value));
            } else {
                appender.append(toStringValue(value));
            }
        } catch (Exception e) {
            appender.append(toStringValue(value));
        }
    }

    /**
     * 转换为字符串：MySQL Binlog 对 TEXT 等字符串类型可能返回 {@code byte[]}，按 UTF-8 解码。
     */
    private static String toStringValue(Object value) {
        if (value instanceof byte[]) {
            return new String((byte[]) value, java.nio.charset.StandardCharsets.UTF_8);
        }
        if (value instanceof java.sql.Blob) {
            return new String(blobToByteArray((java.sql.Blob) value), java.nio.charset.StandardCharsets.UTF_8);
        }
        if (value instanceof java.nio.ByteBuffer) {
            return new String(byteBufferToByteArray((java.nio.ByteBuffer) value), java.nio.charset.StandardCharsets.UTF_8);
        }
        return value.toString();
    }

    /**
     * 判断目标字段类型是否为文本类型。供写入组件在构建列计划时一次性预计算，
     * 避免逐行逐列重复判断。
     */
    public static boolean isTextType(String fieldType) {
        String type = fieldType == null ? "" : fieldType.toUpperCase().trim();
        int parameterStart = type.indexOf('(');
        if (parameterStart > 0) {
            type = type.substring(0, parameterStart).trim();
        }
        return (
            type.equals("VARCHAR") ||
            type.equals("CHAR") ||
            type.equals("BPCHAR") ||
            type.equals("CHARACTER") ||
            type.equals("CHARACTER VARYING") ||
            type.equals("NAME") ||
            type.equals("CITEXT") ||
            type.equals("TEXT") ||
            type.endsWith("TEXT") ||
            type.equals("STRING") ||
            type.equals("CLOB") ||
            type.equals("JSON") ||
            type.equals("JSONB") ||
            type.equals("UUID")
        );
    }

    /**
     * 转换为 LocalDateTime。兼容 MySQL Binlog 采集返回的 {@link java.util.Date}
     * （其内部按 UTC 记录源库无时区的日期时间，需按 UTC 还原墙上时间）。
     */
    private static LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof LocalDateTime) {
            return (LocalDateTime) value;
        }
        if (value instanceof java.sql.Timestamp) {
            return ((java.sql.Timestamp) value).toLocalDateTime();
        }
        if (value instanceof java.sql.Date) {
            // JDBC DATE 是本地墙上日期，写入 TIMESTAMP 时应取当天 00:00，而不是按 UTC 换算。
            return ((java.sql.Date) value).toLocalDate().atStartOfDay();
        }
        if (value instanceof java.util.Date) {
            return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(((java.util.Date) value).getTime()), ZoneOffset.UTC);
        }
        return parseDateTime(value.toString());
    }

    private static LocalDate toLocalDate(Object value) {
        if (value instanceof LocalDate) {
            return (LocalDate) value;
        }
        if (value instanceof LocalDateTime) {
            return ((LocalDateTime) value).toLocalDate();
        }
        if (value instanceof java.sql.Date) {
            return ((java.sql.Date) value).toLocalDate();
        }
        if (value instanceof java.sql.Timestamp) {
            // JDBC 结果集返回的 Timestamp 是本地墙上时间（如 Oracle DATE），
            // 必须按本地时区取日期，不能像 Binlog 的 java.util.Date 那样按 UTC 还原，
            // 否则 +08:00 时区下凌晨时间会被回退到前一天。
            return ((java.sql.Timestamp) value).toLocalDateTime().toLocalDate();
        }
        if (value instanceof java.util.Date) {
            // MySQL Binlog 的 java.util.Date 内部按 UTC 记录源库无时区的墙上时间，需按 UTC 还原。
            return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(((java.util.Date) value).getTime()), ZoneOffset.UTC).toLocalDate();
        }
        String text = value.toString().trim();
        try {
            return LocalDate.parse(text);
        } catch (Exception ignored) {
            // 兼容 "yyyy-MM-dd HH:mm:ss" / ISO 日期时间字符串，按日期时间解析后取日期部分。
            return parseDateTime(text).toLocalDate();
        }
    }

    private static LocalTime toLocalTime(Object value) {
        if (value instanceof LocalTime) {
            return (LocalTime) value;
        }
        if (value instanceof java.sql.Time) {
            // MySQL Binlog 的 TIME 以 UTC 记录墙上时间，需按 UTC 还原，避免时区偏移。
            // 注意：java.sql.Time.toInstant() 会抛 UnsupportedOperationException，故用 epoch 毫秒。
            return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(((java.util.Date) value).getTime()), ZoneOffset.UTC).toLocalTime();
        }
        if (value instanceof java.util.Date) {
            return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(((java.util.Date) value).getTime()), ZoneOffset.UTC).toLocalTime();
        }
        return LocalTime.parse(value.toString());
    }

    private static UUID toUuid(Object value) {
        if (value instanceof UUID) {
            return (UUID) value;
        }
        return UUID.fromString(value.toString().trim());
    }

    private static OffsetDateTime toOffsetDateTime(Object value) {
        if (value instanceof OffsetDateTime) {
            return (OffsetDateTime) value;
        }
        if (value instanceof java.time.ZonedDateTime) {
            return ((java.time.ZonedDateTime) value).toOffsetDateTime();
        }
        if (value instanceof LocalDateTime) {
            // pgoutput 下发的 timestamptz 是 UTC 墙上时间，解码后为无时区 LocalDateTime，
            // 写入 TIMESTAMP WITH TIME ZONE 目标列时按 UTC 还原，避免回退成字符串导致类型不匹配。
            return ((LocalDateTime) value).atOffset(ZoneOffset.UTC);
        }
        if (value instanceof java.sql.Timestamp) {
            return ((java.sql.Timestamp) value).toInstant().atOffset(ZoneOffset.UTC);
        }
        if (value instanceof java.util.Date) {
            return ((java.util.Date) value).toInstant().atOffset(ZoneOffset.UTC);
        }
        String text = value.toString().trim();
        // 兼容 "2026-10-24 12:34:56.1234567 +08:00" 这类带空格的表示
        text = text.replaceFirst(" ", "T").replaceAll("\\s+(?=[+-]\\d{2}:?\\d{2}$)", "");
        try {
            return OffsetDateTime.parse(text);
        } catch (Exception ignored) {
            // 无偏移的日期时间同样按 UTC 处理
            return parseDateTime(text).atOffset(ZoneOffset.UTC);
        }
    }

    /**
     * 把来自 CDC 等场景的原始值规范化为 JDBC 可写入的目标类型。
     * <p>主要处理 MySQL Binlog 采集返回的 {@link java.util.Date}（按 UTC 记录无时区时间），
     * 依据目标字段类型转换为 DATE/TIME/TIMESTAMP 对应的 Java 时间类型。
     */
    public static Object normalizeParameter(String fieldType, Object value) {
        if (value == null) {
            return null;
        }
        // DuckDB 等驱动会把 BLOB 返回为 java.sql.Blob / ByteBuffer，先统一成 byte[]，
        // 避免 MySQL 写入空 BLOB、PostgreSQL 走大对象接口、DuckDB 写入 Blob.toString()。
        if (value instanceof java.sql.Blob) {
            value = blobToByteArray((java.sql.Blob) value);
        } else if (value instanceof java.nio.ByteBuffer) {
            value = byteBufferToByteArray((java.nio.ByteBuffer) value);
        }
        String type = fieldType == null ? "" : fieldType.toUpperCase().trim();
        // CDC（如 pgoutput 的 timestamptz）解码后是无时区的 UTC 墙上时间，绑定到带时区
        // 目标列时必须显式补上 UTC 偏移，否则 DuckDB 等驱动会按会话时区解释，产生整体偏移。
        if ("TIMESTAMPTZ".equals(type) || type.contains("WITH TIME ZONE")) {
            if (value instanceof LocalDateTime) {
                return ((LocalDateTime) value).atOffset(ZoneOffset.UTC);
            }
            if (value instanceof LocalDate) {
                return ((LocalDate) value).atStartOfDay().atOffset(ZoneOffset.UTC);
            }
        }
        if ("BIT".equals(type)) {
            return toBitValue(value);
        }
        if (value instanceof byte[]) {
            // MySQL Binlog 对 TEXT 等字符串类型返回 byte[]，文本目标列按 UTF-8 解码
            if (isTextType(fieldType)) {
                return new String((byte[]) value, java.nio.charset.StandardCharsets.UTF_8);
            }
            return value;
        }
        // ClickHouse 无符号数可能以驱动私有 Number 子类返回；文本目标必须转成数字字符串，
        // 否则 MySQL 会把 Serializable 对象直接序列化为 BLOB 写入 VARCHAR 列。
        if (
            value instanceof Number &&
            !(value instanceof BigInteger) &&
            value.getClass().getName().startsWith("com.clickhouse.data.value.Unsigned")
        ) {
            value = new BigInteger(value.toString());
        }
        if (value instanceof BigInteger) {
            return normalizeBigIntegerParameter(type, fieldType, (BigInteger) value);
        }
        if (value instanceof Boolean && (type.contains("INT") || type.startsWith("DECIMAL") || type.startsWith("NUMERIC"))) {
            return ((Boolean) value) ? 1 : 0;
        }
        if (isTextType(fieldType) && !(value instanceof String) && !(value instanceof Number) && !(value instanceof Boolean)) {
            // 时间、时区、UUID 等对象写入文本目标列时统一转字符串
            return value.toString();
        }
        // CDC 采集的 Oracle DATE 等类型会以 ISO 字符串下发；按目标列类型还原为
        // 对应的时间对象，DATE 目标列在此处截断时间，TIMESTAMP 目标列完整保留。
        if (value instanceof CharSequence) {
            String text = value.toString();
            try {
                if ("DATE".equals(type)) {
                    return toLocalDate(text);
                }
                if ("TIME".equals(type)) {
                    return toLocalTime(text);
                }
                if (isTimestampTypeName(type)) {
                    return toLocalDateTime(text);
                }
            } catch (Exception ignored) {
                // 非常规日期字符串（如零日期）保持原值，交给目标驱动处理
            }
            return value;
        }
        if (!(value instanceof java.util.Date)) {
            return value;
        }
        if ("DATE".equals(type)) {
            return toLocalDate(value);
        }
        if ("TIME".equals(type)) {
            return toLocalTime(value);
        }
        if (isTimestampTypeName(type)) {
            return toLocalDateTime(value);
        }
        return value;
    }

    /**
     * 判断目标列类型是否为不带时区的时间戳。
     *
     * <p>Oracle 的 JDBC 元数据会返回带精度的类型名（如 {@code TIMESTAMP(6)}），
     * 仅用 {@code endsWith("TIMESTAMP")} 无法识别，会把 ISO 时间字符串直接绑定到
     * TIMESTAMP 列，触发 {@code ORA-01843}。带时区类型不在此处理，避免丢失偏移信息。</p>
     */
    private static boolean isTimestampTypeName(String type) {
        if (type == null) {
            return false;
        }
        String upper = type.toUpperCase(java.util.Locale.ROOT).trim();
        if ("DATETIME".equals(upper) || "TIMESTAMP".equals(upper)) {
            return true;
        }
        if (upper.startsWith("DATETIME(") || upper.startsWith("TIMESTAMP(")) {
            return !upper.contains("TIME ZONE");
        }
        return false;
    }

    /**
     * BigInteger 目标类型归一化：文本列保留完整数字字符串，DECIMAL 转 BigDecimal，
     * 整数列在 long 范围内转 Long，超出范围时保留 BigDecimal 交给驱动判断。
     */
    private static Object normalizeBigIntegerParameter(String type, String fieldType, BigInteger value) {
        if (isTextType(fieldType)) {
            return value.toString();
        }
        if (type.startsWith("DECIMAL") || type.startsWith("NUMERIC") || "NUMBER".equals(type)) {
            return new BigDecimal(value);
        }
        if (type.contains("INT")) {
            try {
                return value.longValueExact();
            } catch (ArithmeticException e) {
                return new BigDecimal(value);
            }
        }
        return value;
    }

    private static long toLong(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? 1L : 0L;
        }
        return Long.parseLong(value.toString().trim());
    }

    private static int toInt(Object value) {
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? 1 : 0;
        }
        return Integer.parseInt(value.toString().trim());
    }

    private static short toShort(Object value) {
        if (value instanceof Number) {
            return ((Number) value).shortValue();
        }
        if (value instanceof Boolean) {
            return (short) (((Boolean) value) ? 1 : 0);
        }
        return Short.parseShort(value.toString().trim());
    }

    private static byte toByte(Object value) {
        if (value instanceof Number) {
            return ((Number) value).byteValue();
        }
        if (value instanceof Boolean) {
            return (byte) (((Boolean) value) ? 1 : 0);
        }
        return Byte.parseByte(value.toString().trim());
    }

    private static double toDouble(Object value) {
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? 1.0d : 0.0d;
        }
        return Double.parseDouble(value.toString().trim());
    }

    private static float toFloat(Object value) {
        if (value instanceof Number) {
            return ((Number) value).floatValue();
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? 1.0f : 0.0f;
        }
        return Float.parseFloat(value.toString().trim());
    }

    private static BigInteger toBigInteger(Object value) {
        if (value instanceof BigInteger) {
            return (BigInteger) value;
        }
        if (value instanceof BigDecimal) {
            return ((BigDecimal) value).toBigInteger();
        }
        if (value instanceof Number) {
            return new BigDecimal(value.toString()).toBigInteger();
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? BigInteger.ONE : BigInteger.ZERO;
        }
        return new BigInteger(value.toString().trim());
    }

    private static BigDecimal toBigDecimal(Object value) {
        if (value instanceof BigDecimal) {
            return (BigDecimal) value;
        }
        if (value instanceof Number) {
            return new BigDecimal(value.toString());
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? BigDecimal.ONE : BigDecimal.ZERO;
        }
        return new BigDecimal(value.toString().trim());
    }

    private static boolean toBoolean(Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue() != 0;
        }
        if (value instanceof java.util.BitSet) {
            java.util.BitSet bits = (java.util.BitSet) value;
            return bits.length() > 0 && bits.get(0);
        }
        String s = value.toString().trim().toLowerCase();
        return "true".equals(s) || "1".equals(s) || "yes".equals(s);
    }

    private static byte toBitValue(Object value) {
        if (value instanceof java.util.BitSet) {
            java.util.BitSet bits = (java.util.BitSet) value;
            return (byte) (bits.length() > 0 && bits.get(0) ? 1 : 0);
        }
        return (byte) (toBoolean(value) ? 1 : 0);
    }

    private static byte[] toByteArray(Object value) {
        if (value instanceof byte[]) {
            return (byte[]) value;
        }
        if (value instanceof java.sql.Blob) {
            return blobToByteArray((java.sql.Blob) value);
        }
        if (value instanceof java.nio.ByteBuffer) {
            return byteBufferToByteArray((java.nio.ByteBuffer) value);
        }
        if (value instanceof String) {
            return ((String) value).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        return value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static byte[] blobToByteArray(java.sql.Blob blob) {
        try {
            long length = blob.length();
            if (length == 0) {
                return new byte[0];
            }
            if (length > 0 && length <= Integer.MAX_VALUE) {
                return blob.getBytes(1, (int) length);
            }
        } catch (Exception ignored) {
            // 回退到流式读取
        }
        try (
            java.io.InputStream input = blob.getBinaryStream();
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()
        ) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static byte[] byteBufferToByteArray(java.nio.ByteBuffer buffer) {
        java.nio.ByteBuffer copy = buffer.duplicate();
        byte[] bytes = new byte[copy.remaining()];
        copy.get(bytes);
        return bytes;
    }

    /**
     * 关闭连接池
     */
    public static void closePool(String url, String user) {
        ConnectionPoolManager.closePool(url, user);
    }

    /**
     * 关闭所有连接池
     */
    public static void closeAllPools() {
        ConnectionPoolManager.closeAllPools();
    }

    /**
     * 测试数据源连接（通过URL、用户名、密码）
     * @param url 数据库URL
     * @param username 用户名
     * @param password 密码
     * @return 连接测试结果，true表示连接成功，false表示连接失败
     */
    public static boolean testConnection(String url, String username, String password) {
        try (Connection connection = getConnection(url, username, password)) {
            // 执行一个简单的查询来验证连接
            try (Statement statement = connection.createStatement()) {
                String testQuery = getTestQuery(url);
                try (ResultSet resultSet = statement.executeQuery(testQuery)) {
                    return true; // 查询执行成功，连接有效
                }
            }
        } catch (SQLException e) {
            //            LOG.error("数据源连接测试失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 测试数据源连接（支持 DuckLake / Quack 等需要额外初始化步骤的数据源）
     * @param datasourceInfo 数据源信息
     * @return 连接测试结果，true表示连接成功，false表示连接失败
     */
    public static boolean testConnection(DatasourceInfo datasourceInfo) {
        try (Connection connection = getConnection(datasourceInfo)) {
            try (Statement statement = connection.createStatement()) {
                String testQuery = getTestQuery(datasourceInfo.getUrl());
                try (ResultSet resultSet = statement.executeQuery(testQuery)) {
                    return true;
                }
            }
        } catch (SQLException e) {
            return false;
        }
    }

    /** 默认流式读取的游标预取行数（Oracle / SQL Server / PostgreSQL 协议等）。 */
    private static final int DEFAULT_STREAM_FETCH_SIZE = 1000;

    /**
     * 使用 MySQL 协议（MySQL Connector/J）的数据源类型。
     * <p>这些类型仅凭正数 {@code fetchSize} 不会流式读取，必须使用 {@link Integer#MIN_VALUE}。
     */
    private static final Set<String> MYSQL_PROTOCOL_TYPES = Set.of(
        DBType.MYSQL.name(),
        DBType.TIDB.name(),
        DBType.DORIS.name(),
        DBType.MARIADB.name(),
        DBType.STARROCKS.name(),
        DBType.OCEANBASE.name(),
        DBType.POLARDB.name()
    );

    /**
     * 使用 PostgreSQL 协议的数据源类型。
     * <p>PostgreSQL 驱动只有在 {@code autoCommit=false} 时才会使用服务端游标，
     * 否则 {@code setFetchSize} 会被忽略并把全部结果加载到内存。
     */
    private static final Set<String> POSTGRESQL_PROTOCOL_TYPES = Set.of(
        DBType.POSTGRESQL.name(),
        DBType.KINGBASE.name(),
        DBType.GREENPLUM.name(),
        DBType.GAUSSDB.name(),
        DBType.YMATRIX.name()
    );

    /**
     * 创建用于大批量读取的流式 {@link Statement}（只进、只读游标）。
     *
     * <p>不同驱动的流式读取开关不同：
     * <ul>
     *   <li>MySQL 协议（MySQL/MariaDB/TiDB/Doris/StarRocks/OceanBase/PolarDB）使用
     *       {@link Integer#MIN_VALUE} 开启逐行流式读取；</li>
     *   <li>PostgreSQL 协议（PostgreSQL/Kingbase/Greenplum/GaussDB/YMatrix）必须先关闭
     *       {@code autoCommit}，否则 {@code fetchSize} 不生效并全量加载；</li>
     *   <li>Oracle / SQL Server / 其他驱动按 {@link #DEFAULT_STREAM_FETCH_SIZE} 分批预取
     *       （SQL Server 依赖驱动默认的 {@code responseBuffering=adaptive}；DuckDB 由
     *       数据源 Provider 设置 {@code jdbc_stream_results=true} 后按 chunk 流式返回）。</li>
     * </ul>
     */
    public static Statement createStreamStatement(String dbType, Connection conn) throws SQLException {
        String type = dbType == null ? "" : dbType.trim().toUpperCase(Locale.ROOT);

        // PostgreSQL 协议：游标模式要求关闭自动提交，否则 fetchSize 被驱动忽略
        if (POSTGRESQL_PROTOCOL_TYPES.contains(type) && conn.getAutoCommit()) {
            conn.setAutoCommit(false);
        }

        Statement statement = conn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
        if (MYSQL_PROTOCOL_TYPES.contains(type)) {
            statement.setFetchSize(Integer.MIN_VALUE);
        } else {
            statement.setFetchSize(DEFAULT_STREAM_FETCH_SIZE);
        }
        return statement;
    }

    /**
     * 根据数据库URL获取测试查询语句（由对应数据源 Provider 提供）。
     * @param url 数据库URL
     * @return 适合该数据库的测试查询语句
     */
    public static String getTestQuery(String url) {
        JdbcDataSourceProvider provider = resolveJdbcProvider(url);
        return provider != null ? provider.getTestQuery() : "SELECT 1";
    }

    /**
     * 给查询 SQL 追加行数限制，具体语法由对应数据源 Provider 决定。
     *
     * @param sql            原始查询
     * @param datasourceInfo 数据源配置，用于解析 Provider
     * @param limit          最大返回行数
     * @return 追加行数限制后的查询
     */
    public static String applyRowLimit(String sql, DatasourceInfo datasourceInfo, int limit) {
        if (sql == null || limit <= 0) {
            return sql;
        }
        JdbcDataSourceProvider provider = resolveJdbcProvider(datasourceInfo);
        return provider != null ? provider.applyRowLimit(sql, limit) : sql + " LIMIT " + limit;
    }

    //获取schema信息（由对应数据源 Provider 提供）
    public static List<String> getSchemas(Connection conn) throws SQLException {
        JdbcDataSourceProvider provider = resolveJdbcProvider(conn);
        return provider != null ? provider.getSchemas(conn) : JdbcMetadata.readSchemas(conn);
    }

    //获取catalog信息
    public static List<String> getCatalogs(Connection conn) throws SQLException {
        return JdbcMetadata.getCatalogs(conn);
    }

    //获取表列表
    public static List<TableMeta> getTableList(Connection conn, String schema) throws SQLException {
        return getTableList(conn, schema, null, null);
    }

    public static List<TableMeta> getTableList(Connection conn, String schema, Integer limit) throws SQLException {
        return getTableList(conn, schema, limit, null);
    }

    public static List<TableMeta> getTableList(Connection conn, String schema, Integer limit, String search) throws SQLException {
        JdbcDataSourceProvider provider = resolveJdbcProvider(conn);
        if (provider != null) {
            return provider.getTables(conn, schema, limit, search);
        }
        // 通用 JDBC 连接的 URL 无法反查 Provider，这里按驱动能力选择 catalog/schema 型读取：
        // getSchemas() 有返回视为 schema 型，否则按 catalog 型（如 TDengine 以数据库为 catalog）。
        // 读取 schema 失败时保持原有 schema 型行为。
        boolean schemaBased;
        try {
            schemaBased = !JdbcMetadata.readSchemas(conn).isEmpty();
        } catch (SQLException e) {
            schemaBased = true;
        }
        String[] types = new String[] { "TABLE", "VIEW" };
        if (!schemaBased) {
            return JdbcMetadata.readTableList(conn, schema, null, types, limit, search, false);
        }
        return JdbcMetadata.readTableList(conn, null, schema, types, limit, search, false);
    }

    /**
     * 获取基表列表（排除视图）。CDC 等只支持基表的场景使用。
     *
     * <p>注意：{@code limit} 会在过滤视图之前生效，需要精确数量时请传 {@code null}。
     */
    public static List<TableMeta> getBaseTableList(Connection conn, String schema) throws SQLException {
        return getBaseTableList(conn, schema, null, null);
    }

    public static List<TableMeta> getBaseTableList(Connection conn, String schema, Integer limit) throws SQLException {
        return getBaseTableList(conn, schema, limit, null);
    }

    public static List<TableMeta> getBaseTableList(Connection conn, String schema, Integer limit, String search) throws SQLException {
        List<TableMeta> tables = getTableList(conn, schema, limit, search);
        List<TableMeta> baseTables = new ArrayList<>(tables.size());
        for (TableMeta table : tables) {
            String tableType = table.getTableType();
            // 兼容 VIEW / SYSTEM VIEW / MATERIALIZED VIEW 等类型
            if (tableType != null && tableType.toUpperCase(Locale.ROOT).endsWith("VIEW")) {
                continue;
            }
            baseTables.add(table);
        }
        return baseTables;
    }

    /**
     * 获取指定 schema 下包含指定字段名的表清单（字段名忽略大小写）。
     * 具体数据源可覆写为更高效的实现。
     */
    public static List<String> getTableNamesWithColumn(Connection conn, String schema, String columnName)
        throws SQLException {
        JdbcDataSourceProvider provider = resolveJdbcProvider(conn);
        if (provider != null) {
            return provider.getTableNamesWithColumn(conn, schema, columnName);
        }
        return JdbcMetadata.readTableNamesWithColumn(conn, null, schema, columnName);
    }

    public static TableMeta getTableMetaData(Connection conn, String schema, String table) throws SQLException {
        JdbcDataSourceProvider provider = resolveJdbcProvider(conn);
        if (provider != null) {
            return provider.getTableMeta(conn, schema, table);
        }
        return JdbcMetadata.readTableMeta(conn, schema, null, table);
    }

    /**
     * 按数据源配置读取表结构。
     *
     * <p>部分数据源（如 Doris）使用 MySQL 协议，仅凭 JDBC URL 只能解析到 MySQL Provider，
     * 无法触发数据源特有的元数据补充（例如从 UNIQUE KEY 解析主键）。因此优先按
     * {@link DatasourceInfo#getType()} 解析 Provider。</p>
     */
    public static TableMeta getTableMetaData(DatasourceInfo datasourceInfo, Connection conn, String schema, String table)
        throws SQLException {
        JdbcDataSourceProvider provider = resolveJdbcProvider(datasourceInfo);
        if (provider != null) {
            return provider.getTableMeta(conn, schema, table);
        }
        return getTableMetaData(conn, schema, table);
    }

    /**
     * 读取结果集的列名，优先返回 SQL 中的列别名。
     *
     * <p>部分驱动（如 MySQL）的 {@link ResultSetMetaData#getColumnName(int)} 返回原列名，
     * 对 {@code SELECT no AS car_no} 会得到 {@code no}，而
     * {@link ResultSetMetaData#getColumnLabel(int)} 才返回别名 {@code car_no}。
     * 这里统一按别名取值，别名缺失时回退为原列名，保证结果集元数据、输出记录与
     * 下游组件按同一套字段名处理。</p>
     *
     * @param metaData 结果集元数据
     * @param index    列索引（从 1 开始）
     * @return 列标签（别名），缺失时返回原列名
     */
    public static String getResultColumnName(ResultSetMetaData metaData, int index) throws SQLException {
        String label = metaData.getColumnLabel(index);
        if (label != null && !label.trim().isEmpty()) {
            return label;
        }
        String name = metaData.getColumnName(index);
        return name == null ? "" : name;
    }

    /**
     * 从ResultSet元数据构建TableMeta
     */
    public static TableMeta getTableMetaFromResultSet(ResultSetMetaData metaData) throws SQLException {
        return getTableMetaFromResultSet(metaData, null);
    }

    /**
     * 从ResultSet元数据构建TableMeta，并根据上游元数据补充主键信息。
     *
     * <p>结果集本身不携带主键约束，直接使用会丢失上游的主键标记。这里按字段名
     * （忽略大小写）把上游元数据中的主键列回填到结果集列上；改名的列不会继承主键。
     *
     * @param metaData   结果集元数据
     * @param sourceMeta 上游表元数据，可为 null；为 null 时仅按结果集推导
     */
    public static TableMeta getTableMetaFromResultSet(ResultSetMetaData metaData, TableMeta sourceMeta) throws SQLException {
        TableMeta tableMeta = new TableMeta();
        int columnCount = metaData.getColumnCount();

        for (int i = 1; i <= columnCount; i++) {
            String columnName = getResultColumnName(metaData, i);
            String columnType = metaData.getColumnTypeName(i);
            int columnSize = metaData.getPrecision(i);
            int scale = metaData.getScale(i);

            ColumnMeta column = new ColumnMeta(columnName, columnType);
            // 对结果集列来说，getPrecision 对字符串是长度、对 DECIMAL/NUMERIC 是精度。
            // 同时写入 length 与 precision，避免 DECIMAL 结果集落到目标库时丢失精度/小数位。
            column.setLength(columnSize);
            column.setPrecision(columnSize);
            column.setScale(scale);
            column.setNullable(metaData.isNullable(i) == ResultSetMetaData.columnNullable);

            tableMeta.addColumn(column);
        }

        applyPrimaryKeys(tableMeta, sourceMeta);
        fillCharacterColumnLengths(tableMeta, sourceMeta);
        return tableMeta;
    }

    /**
     * 用上游表元数据补全结果集中字符字段的长度。
     *
     * <p>DuckDB 的 {@code VARCHAR} 结果集元数据不携带长度（JDBC 返回
     * {@link Integer#MAX_VALUE}），处理组件从 DuckDB 重新读取元数据后会丢失原始
     * {@code VARCHAR(n)} 长度。这里按字段名（忽略大小写）从上游元数据回填实际长度，
     * 保证下游建表时仍能使用原始长度，而不是退化成无限长字符串。
     *
     * @param targetMeta  从 DuckDB 结果集构建的目标元数据
     * @param sourceMetas 上游表元数据，可包含多张表
     */
    public static void fillCharacterColumnLengths(TableMeta targetMeta, Collection<TableMeta> sourceMetas) {
        if (targetMeta == null || sourceMetas == null || sourceMetas.isEmpty()) {
            return;
        }
        for (ColumnMeta target : targetMeta.columns()) {
            if (!isCharacterColumn(target) || hasUsableLength(target.getLength())) {
                continue;
            }
            int length = findCharacterLength(target.getName(), sourceMetas);
            if (hasUsableLength(length)) {
                target.setLength(length);
                target.setPrecision(length);
            }
        }
    }

    /**
     * 用单个或多个上游表元数据补全字符字段长度。
     */
    public static void fillCharacterColumnLengths(TableMeta targetMeta, TableMeta... sourceMetas) {
        if (sourceMetas == null) {
            return;
        }
        fillCharacterColumnLengths(targetMeta, Arrays.asList(sourceMetas));
    }

    private static int findCharacterLength(String columnName, Collection<TableMeta> sourceMetas) {
        if (columnName == null || columnName.trim().isEmpty()) {
            return 0;
        }
        for (TableMeta source : sourceMetas) {
            if (source == null) {
                continue;
            }
            for (ColumnMeta column : source.columns()) {
                if (
                    column.getName() != null &&
                    column.getName().equalsIgnoreCase(columnName) &&
                    isCharacterColumn(column)
                ) {
                    int length = column.getLength() > 0 ? column.getLength() : column.getPrecision();
                    if (hasUsableLength(length)) {
                        return length;
                    }
                }
            }
        }
        return 0;
    }

    private static boolean isCharacterColumn(ColumnMeta column) {
        if (column == null || column.getType() == null) {
            return false;
        }
        String type = column.getType().trim().toUpperCase(Locale.ROOT);
        return type.startsWith("VARCHAR") || type.contains("CHAR");
    }

    private static boolean hasUsableLength(int length) {
        return length > 0 && length < Integer.MAX_VALUE;
    }

    /**
     * 按字段名（忽略大小写）把上游元数据中的主键标记回填到目标表元数据。
     *
     * <p>部分数据库（例如 Doris 通过 MySQL 协议读取 UNIQUE KEY 表时）不返回主键元数据，
     * 但自动建表所依据的上游元数据仍然携带主键，需要回填后才能正确生成 DELETE / UPDATE 语句。</p>
     */
    public static void applyPrimaryKeys(TableMeta targetMeta, TableMeta sourceMeta) {
        if (sourceMeta == null || sourceMeta.columns().isEmpty()) {
            return;
        }
        Set<String> primaryKeyNames = new HashSet<>();
        for (ColumnMeta column : sourceMeta.columns()) {
            if (column.isPrimaryKey() && column.getName() != null) {
                primaryKeyNames.add(column.getName().toLowerCase(Locale.ROOT));
            }
        }
        if (primaryKeyNames.isEmpty()) {
            return;
        }
        for (ColumnMeta column : targetMeta.columns()) {
            if (column.getName() != null) {
                column.setPrimaryKey(primaryKeyNames.contains(column.getName().toLowerCase(Locale.ROOT)));
            }
        }
    }

    public static TableMeta getTableMetaData(Connection conn, String catalog, String schema, String table) throws SQLException {
        return JdbcMetadata.readTableMeta(conn, catalog, schema, table);
    }

    /**
     * 获取表详细信息：字段、索引、表注释等（由对应数据源 Provider 提供）。
     */
    public static TableMeta getTableDetail(Connection conn, String schema, String table) throws SQLException {
        JdbcDataSourceProvider provider = resolveJdbcProvider(conn);
        if (provider != null) {
            return provider.getTableDetail(conn, schema, table);
        }
        TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, schema, null, table);
        tableMeta.setCatalog(schema);
        tableMeta.setComment(JdbcMetadata.getTableComment(conn, schema, null, table));
        tableMeta.setIndexes(JdbcMetadata.getTableIndexes(conn, schema, null, table));
        return tableMeta;
    }

    /**
     * 获取表注释。
     */
    public static String getTableComment(Connection conn, String catalog, String schema, String table) {
        JdbcDataSourceProvider provider = resolveJdbcProviderQuietly(conn);
        return provider != null
            ? provider.getTableComment(conn, catalog, schema, table)
            : JdbcMetadata.getTableComment(conn, catalog, schema, table);
    }

    /**
     * 获取表索引信息。
     */
    public static List<IndexMeta> getTableIndexes(Connection conn, String catalog, String schema, String table) throws SQLException {
        return JdbcMetadata.getTableIndexes(conn, catalog, schema, table);
    }

    /**
     * 解析数据库类型，优先使用数据源声明的类型。
     *
     * <p>Doris、StarRocks 等数据库复用 MySQL 协议，仅凭 {@code jdbc:mysql://} 无法与 MySQL
     * 区分，此时必须使用数据源自身的类型标识；仅当声明类型没有注册方言转换器时（如历史数据
     * 缺失类型标识），才回退到 URL 推断。
     *
     * @param declaredType 数据源类型，可为空
     * @param jdbcUrl      JDBC 连接串
     * @return 规范化的数据库类型（大写），无法识别时返回 {@code Unknown}
     */
    public static String getDBType(String declaredType, String jdbcUrl) {
        if (declaredType != null && !declaredType.trim().isEmpty()) {
            String normalized = declaredType.trim().toUpperCase(Locale.ROOT);
            if (DatabaseConverter.getConverter(normalized) != null || DataSourceProviderFactory.hasType(normalized)) {
                return normalized;
            }
        }
        return jdbcUrl == null ? "Unknown" : getDBType(jdbcUrl);
    }

    // 根据 JDBC URL 判断数据库类型
    public static String getDBType(String jdbcUrl) {
        if (jdbcUrl == null) {
            return "Unknown";
        }
        if (TdengineJdbcSupport.isTdengineUrl(jdbcUrl)) {
            return DBType.TDENGINE.toString();
        }
        if (jdbcUrl.startsWith("jdbc:mysql:")) {
            return DBType.MYSQL.toString();
        } else if (jdbcUrl.startsWith("jdbc:oracle:")) {
            return DBType.ORACLE.toString();
        } else if (jdbcUrl.startsWith("jdbc:postgresql:")) {
            return DBType.POSTGRESQL.toString();
        } else if (jdbcUrl.startsWith("jdbc:sqlserver:")) {
            return DBType.SQLSERVER.toString();
        } else if (jdbcUrl.startsWith("jdbc:dm:")) {
            return DBType.DM.toString();
        } else if (jdbcUrl.startsWith("jdbc:kingbase8:")) {
            return DBType.KINGBASE.toString();
        } else if (jdbcUrl.startsWith("jdbc:sap:")) {
            return DBType.HANA.toString();
        } else if (jdbcUrl.startsWith("jdbc:duckdb:") || jdbcUrl.startsWith("quack:")) {
            return DBType.DUCKDB.toString();
        } else if (jdbcUrl.startsWith("ducklake:")) {
            return DBType.DUCKLAKE.toString();
        } else if (jdbcUrl.startsWith("polaris:")) {
            return DBType.POLARIS.toString();
        } else if (jdbcUrl.startsWith("jdbc:sqlite:")) {
            return DBType.SQLITE.toString();
        } else if (jdbcUrl.startsWith("jdbc:trino:")) {
            return DBType.TRINO.toString();
        } else if (jdbcUrl.startsWith("jdbc:vertica:")) {
            return DBType.VERTICA.toString();
        } else if (jdbcUrl.startsWith("jdbc:gbasedbt-sqli:")) {
            return DBType.GBASE8S.toString();
        } else if (jdbcUrl.startsWith("jdbc:hive2:")) {
            return DBType.HIVE.toString();
        }
        // 未在中心表中登记的新 Provider：按声明的 URL 模板/前缀识别
        DataSourceTypeDescriptor descriptor = DataSourceProviderFactory.descriptorForUrl(jdbcUrl);
        if (descriptor != null && descriptor.getType() != null && !descriptor.getType().isBlank()) {
            return descriptor.getType().toUpperCase(Locale.ROOT);
        }
        return "Unknown";
    }

    /**
     * 根据 JDBC URL 判断数据库类型，返回 DBType 枚举
     */
    public static DBType getDBTypeEnum(String jdbcUrl) {
        if (jdbcUrl == null) {
            return null;
        }
        if (TdengineJdbcSupport.isTdengineUrl(jdbcUrl)) {
            return DBType.TDENGINE;
        }
        if (jdbcUrl.startsWith("jdbc:mysql:")) {
            return DBType.MYSQL;
        } else if (jdbcUrl.startsWith("jdbc:oracle:")) {
            return DBType.ORACLE;
        } else if (jdbcUrl.startsWith("jdbc:postgresql:")) {
            return DBType.POSTGRESQL;
        } else if (jdbcUrl.startsWith("jdbc:sqlserver:")) {
            return DBType.SQLSERVER;
        } else if (jdbcUrl.startsWith("jdbc:dm:")) {
            return DBType.DM;
        } else if (jdbcUrl.startsWith("jdbc:kingbase8:")) {
            return DBType.KINGBASE;
        } else if (jdbcUrl.startsWith("jdbc:sap:")) {
            return DBType.HANA;
        } else if (jdbcUrl.startsWith("jdbc:duckdb:") || jdbcUrl.startsWith("quack:")) {
            return DBType.DUCKDB;
        } else if (jdbcUrl.startsWith("jdbc:clickhouse:")) {
            return DBType.CLICKHOUSE;
        } else if (jdbcUrl.startsWith("jdbc:greenplum:")) {
            return DBType.GREENPLUM;
        } else if (jdbcUrl.startsWith("jdbc:doris:")) {
            return DBType.DORIS;
        } else if (jdbcUrl.startsWith("ducklake:")) {
            return DBType.DUCKLAKE;
        } else if (jdbcUrl.startsWith("polaris:")) {
            return DBType.POLARIS;
        } else if (jdbcUrl.startsWith("jdbc:sqlite:")) {
            return DBType.SQLITE;
        } else if (jdbcUrl.startsWith("jdbc:trino:")) {
            return DBType.TRINO;
        } else if (jdbcUrl.startsWith("jdbc:vertica:")) {
            return DBType.VERTICA;
        } else if (jdbcUrl.startsWith("jdbc:gbasedbt-sqli:")) {
            return DBType.GBASE8S;
        } else if (jdbcUrl.startsWith("jdbc:hive2:")) {
            return DBType.HIVE;
        }
        // 新 Provider 尚未登记 DBType 时返回 null，调用方应改用字符串类型/descriptor 路径
        DataSourceTypeDescriptor descriptor = DataSourceProviderFactory.descriptorForUrl(jdbcUrl);
        if (descriptor != null && descriptor.getType() != null) {
            return DBType.fromString(descriptor.getType());
        }
        return null;
    }

    /**
     * 按数据源配置解析对应的 JDBC Provider：优先使用显式类型，缺失或非 JDBC 时按 URL 前缀识别。
     */
    public static JdbcDataSourceProvider resolveJdbcProvider(DatasourceInfo datasourceInfo) {
        if (datasourceInfo == null) {
            return null;
        }
        DataSourceProvider provider = null;
        if (datasourceInfo.getType() != null && !datasourceInfo.getType().isBlank()) {
            provider = DataSourceProviderFactory.provider(datasourceInfo.getType());
        }
        if (!(provider instanceof JdbcDataSourceProvider) && datasourceInfo.getUrl() != null) {
            // URL 能明确识别数据库类型时优先按类型选择 Provider。
            // 例如 Doris 也使用 MySQL 协议，providerForUrl 可能先匹配到 Doris；
            // 对 jdbc:mysql: 地址应解析为 MySQL，而不是套用 Doris 的会话参数。
            DBType dbType = getDBTypeEnum(datasourceInfo.getUrl());
            if (dbType != null) {
                provider = DataSourceProviderFactory.provider(dbType.name());
            }
        }
        if (!(provider instanceof JdbcDataSourceProvider) && datasourceInfo.getUrl() != null) {
            provider = DataSourceProviderFactory.providerForUrl(datasourceInfo.getUrl());
        }
        return provider instanceof JdbcDataSourceProvider jdbcProvider ? jdbcProvider : null;
    }

    /**
     * 按 JDBC URL 解析对应的数据源 Provider，用于把库表元数据、连通性测试、表存在性等
     * 与具体数据库相关的能力委托到各数据源 Provider 实现。
     */
    private static JdbcDataSourceProvider resolveJdbcProvider(String jdbcUrl) {
        if (jdbcUrl == null) {
            return null;
        }
        DataSourceProvider provider = null;
        DBType dbType = getDBTypeEnum(jdbcUrl);
        if (dbType != null) {
            provider = DataSourceProviderFactory.provider(dbType.name());
        }
        if (provider == null) {
            // 未在中心表中登记的类型，改由各 Provider 依据自身 URL 前缀识别
            provider = DataSourceProviderFactory.providerForUrl(jdbcUrl);
        }
        return provider instanceof JdbcDataSourceProvider jdbcProvider ? jdbcProvider : null;
    }

    private static JdbcDataSourceProvider resolveJdbcProvider(Connection conn) throws SQLException {
        return resolveJdbcProvider(conn.getMetaData().getURL());
    }

    private static JdbcDataSourceProvider resolveJdbcProviderQuietly(Connection conn) {
        try {
            return resolveJdbcProvider(conn);
        } catch (SQLException e) {
            return null;
        }
    }

    /**
     * 解析数据库连接URL，提取主机名、端口、数据库名等信息
     */
    public static DatasourceInfo parseConnectionUrl(DatasourceInfo datasourceInfo) {
        DatasourceInfo info = new DatasourceInfo();
        if (datasourceInfo.getUrl() == null || datasourceInfo.getUrl().trim().isEmpty()) {
            return datasourceInfo;
        }
        String urlLower = datasourceInfo.getUrl().toLowerCase();
        info.setType(datasourceInfo.getType());
        info.setVersion(datasourceInfo.getVersion());
        info.setUrl(datasourceInfo.getUrl());
        info.setExtraParams(datasourceInfo.getExtraParams());
        info.setUsername(datasourceInfo.getUsername());
        info.setPassword(datasourceInfo.getPassword());
        info.setDbschema(datasourceInfo.getDbschema());

        // MySQL URL格式: jdbc:mysql://hostname:port/database
        if (urlLower.contains("mysql")) {
            Pattern pattern = Pattern.compile("jdbc:mysql://([^:/]+)(?::(\\d+))?(?:/([^?]+))?");
            Matcher matcher = pattern.matcher(datasourceInfo.getUrl());
            if (matcher.find()) {
                info.setHostname(matcher.group(1));
                info.setPort(matcher.group(2));
                if (matcher.group(3) != null && !matcher.group(3).isEmpty()) {
                    info.setDbschema(matcher.group(3));
                }
            }
        }
        // PostgreSQL URL格式: jdbc:postgresql://hostname:port/database
        else if (urlLower.contains("postgresql")) {
            Pattern pattern = Pattern.compile("jdbc:postgresql://([^:/]+)(?::(\\d+))?(?:/([^?]+))?");
            Matcher matcher = pattern.matcher(datasourceInfo.getUrl());
            if (matcher.find()) {
                info.setHostname(matcher.group(1));
                info.setPort(matcher.group(2));
                info.setDbschema(matcher.group(3));
            }
        }
        // SQLite URL格式: jdbc:sqlite:filepath
        else if (urlLower.contains("sqlite")) {
            Pattern pattern = Pattern.compile("jdbc:sqlite:(.+)");
            Matcher matcher = pattern.matcher(datasourceInfo.getUrl());
            if (matcher.find()) {
                info.setDatabase(matcher.group(1));
            }
        }
        // SQL Server URL格式: jdbc:sqlserver://hostname:port;databaseName=database
        else if (urlLower.contains("sqlserver")) {
            Pattern pattern = Pattern.compile("jdbc:sqlserver://([^:;]+)(?::(\\d+))?.*databaseName=([^;]+)");
            Matcher matcher = pattern.matcher(datasourceInfo.getUrl());
            if (matcher.find()) {
                info.setHostname(matcher.group(1));
                info.setPort(matcher.group(2));
                info.setDatabase(matcher.group(3));
            }
        }
        // 达梦 URL格式: jdbc:dm://hostname:port[/schema]
        else if (urlLower.startsWith("jdbc:dm:")) {
            Pattern pattern = Pattern.compile("jdbc:dm://([^:/?]+)(?::(\\d+))?(?:/([^?]+))?");
            Matcher matcher = pattern.matcher(datasourceInfo.getUrl());
            if (matcher.find()) {
                info.setHostname(matcher.group(1));
                info.setPort(matcher.group(2));
                if (matcher.group(3) != null && !matcher.group(3).isEmpty()) {
                    info.setDbschema(matcher.group(3));
                }
            }
        }
        // 人大金仓 URL格式: jdbc:kingbase8://hostname:port/database
        else if (urlLower.startsWith("jdbc:kingbase8:")) {
            Pattern pattern = Pattern.compile("jdbc:kingbase8://([^:/?]+)(?::(\\d+))?(?:/([^?]+))?");
            Matcher matcher = pattern.matcher(datasourceInfo.getUrl());
            if (matcher.find()) {
                info.setHostname(matcher.group(1));
                info.setPort(matcher.group(2));
                if (matcher.group(3) != null && !matcher.group(3).isEmpty()) {
                    info.setDbschema(matcher.group(3));
                }
            }
        }
        // Trino URL格式: jdbc:trino://hostname:port/catalog[/schema]
        else if (urlLower.startsWith("jdbc:trino:")) {
            Pattern pattern = Pattern.compile("jdbc:trino://([^:/?]+)(?::(\\d+))?(?:/([^?/]+)(?:/([^?/]+))?)?");
            Matcher matcher = pattern.matcher(datasourceInfo.getUrl());
            if (matcher.find()) {
                info.setHostname(matcher.group(1));
                info.setPort(matcher.group(2));
                if (matcher.group(3) != null && !matcher.group(3).isEmpty()) {
                    info.setDatabase(matcher.group(3));
                }
                if (matcher.group(4) != null && !matcher.group(4).isEmpty()) {
                    info.setDbschema(matcher.group(4));
                }
            }
        }
        // Vertica URL格式: jdbc:vertica://hostname:port/database
        else if (urlLower.startsWith("jdbc:vertica:")) {
            Pattern pattern = Pattern.compile("jdbc:vertica://([^:/?]+)(?::(\\d+))?(?:/([^?]+))?");
            Matcher matcher = pattern.matcher(datasourceInfo.getUrl());
            if (matcher.find()) {
                info.setHostname(matcher.group(1));
                info.setPort(matcher.group(2));
                if (matcher.group(3) != null && !matcher.group(3).isEmpty()) {
                    info.setDatabase(matcher.group(3));
                }
            }
        }
        // GBase 8s URL格式: jdbc:gbasedbt-sqli://hostname:port/database:GBASEDBTSERVER=server;...
        // 数据库名在第一个冒号或分号处截断，后续为连接参数。
        else if (urlLower.startsWith("jdbc:gbasedbt-sqli:")) {
            Pattern pattern = Pattern.compile("jdbc:gbasedbt-sqli://([^:/;?]+)(?::(\\d+))?(?:/([^:;?]+))?");
            Matcher matcher = pattern.matcher(datasourceInfo.getUrl());
            if (matcher.find()) {
                info.setHostname(matcher.group(1));
                info.setPort(matcher.group(2));
                if (matcher.group(3) != null && !matcher.group(3).isEmpty()) {
                    info.setDatabase(matcher.group(3));
                }
            }
        }
        // Hive URL格式: jdbc:hive2://hostname:port/database
        // Hive 的 database 同时承担 schema 角色，URL 路径作为默认 schema 兜底。
        else if (urlLower.startsWith("jdbc:hive2:")) {
            Pattern pattern = Pattern.compile("jdbc:hive2://([^:/;?]+)(?::(\\d+))?(?:/([^;?]+))?");
            Matcher matcher = pattern.matcher(datasourceInfo.getUrl());
            if (matcher.find()) {
                info.setHostname(matcher.group(1));
                info.setPort(matcher.group(2));
                if (matcher.group(3) != null && !matcher.group(3).isEmpty()) {
                    String database = matcher.group(3).trim();
                    // Hive 的 database 同时是平台的 schema；仅在未显式配置默认 Schema 时回填。
                    if (info.getDbschema() == null || info.getDbschema().isBlank()) {
                        info.setDbschema(database);
                    }
                }
            }
        }

        // 未在中心分支/DBType 中登记的 Provider：按声明的 JDBC URL 模板通用解析。
        // 已知类型（如 DuckDB 的 {database} 实际是文件路径）继续走各自分支，避免改变既有语义。
        if (
            info.getHostname() == null &&
            info.getDbschema() == null &&
            DBType.fromString(getDBType(datasourceInfo.getUrl())) == null
        ) {
            DataSourceProvider provider = DataSourceProviderFactory.providerForUrl(datasourceInfo.getUrl());
            if (provider != null) {
                DatasourceInfo parsed = provider.parseConnectionUrl(datasourceInfo);
                if (parsed != null) {
                    return parsed;
                }
            }
        }

        return info;
    }

    /**
     * 获取驱动类名（向后兼容方法）
     */
    public static String getDriverClassName(String url) {
        if (TdengineJdbcSupport.isTdengineUrl(url)) {
            return TdengineJdbcSupport.driverClassName(url);
        }
        DBType dbType = getDBTypeEnum(url);
        if (dbType != null) {
            return dbType.getDriverClassName();
        }
        DataSourceTypeDescriptor descriptor = DataSourceProviderFactory.descriptorForUrl(url);
        if (descriptor != null && descriptor.getDriverClassName() != null && !descriptor.getDriverClassName().isBlank()) {
            return descriptor.getDriverClassName();
        }
        return "Unknown";
    }

    /**
     * 获取驱动类名（带版本信息）
     */
    public static String getDriverClassName(String url, String version) {
        if (TdengineJdbcSupport.isTdengineUrl(url)) {
            return TdengineJdbcSupport.driverClassName(url);
        }
        DBType dbType = getDBTypeEnum(url);
        if (dbType != null) {
            return dbType.getDriverClassNameForVersion(version);
        }
        DataSourceTypeDescriptor descriptor = DataSourceProviderFactory.descriptorForUrl(url);
        if (descriptor != null && descriptor.getDriverClassName() != null && !descriptor.getDriverClassName().isBlank()) {
            return descriptor.getDriverClassName();
        }
        return "Unknown";
    }

    /**
     * 获取指定版本的驱动包路径
     */
    public static String getDriverJarForVersion(String url, String version) {
        DBType dbType = getDBTypeEnum(url);
        if (dbType != null) {
            return dbType.getDriverJarForVersion(version);
        }
        DataSourceTypeDescriptor descriptor = DataSourceProviderFactory.descriptorForUrl(url);
        return descriptor == null ? null : descriptor.getDriverJarForVersion(version);
    }

    /**
     * 检查是否支持指定版本
     */
    public static boolean isVersionSupported(String url, String version) {
        DBType dbType = getDBTypeEnum(url);
        if (dbType != null) {
            return dbType.isVersionSupported(version);
        }
        DataSourceTypeDescriptor descriptor = DataSourceProviderFactory.descriptorForUrl(url);
        return descriptor != null && !descriptor.getSupportedVersions().isEmpty() && descriptor.isVersionSupported(version);
    }

    /**
     * 获取支持的版本列表
     */
    public static List<String> getSupportedVersions(String url) {
        DBType dbType = getDBTypeEnum(url);
        if (dbType != null) {
            return dbType.getSupportedVersions();
        }
        DataSourceTypeDescriptor descriptor = DataSourceProviderFactory.descriptorForUrl(url);
        return descriptor == null ? Collections.emptyList() : descriptor.getSupportedVersions();
    }

    /**
     * 构建 JDBC URL（带版本信息）
     */
    public static String buildJdbcUrl(String url, String version) {
        DBType dbType = getDBTypeEnum(url);
        if (dbType != null) {
            return dbType.buildJdbcUrl(url, version);
        }
        return url;
    }

    /**
     * 获取默认版本
     */
    public static String getDefaultVersion(String url) {
        DBType dbType = getDBTypeEnum(url);
        if (dbType != null) {
            return dbType.getDefaultVersion();
        }
        DataSourceTypeDescriptor descriptor = DataSourceProviderFactory.descriptorForUrl(url);
        if (descriptor != null && !descriptor.getSupportedVersions().isEmpty()) {
            return descriptor.getDefaultVersion();
        }
        return "default";
    }

    /**
     * 获取数据库显示名称
     */
    public static String getDatabaseDisplayName(String url) {
        DBType dbType = getDBTypeEnum(url);
        if (dbType != null) {
            return dbType.getDisplayName();
        }
        DataSourceTypeDescriptor descriptor = DataSourceProviderFactory.descriptorForUrl(url);
        if (descriptor != null && descriptor.getDisplayName() != null && !descriptor.getDisplayName().isBlank()) {
            return descriptor.getDisplayName();
        }
        return "Unknown";
    }

    /**
     * 获取所有支持的数据库类型
     */
    public static List<DBType> getAllSupportedDBTypes() {
        return Arrays.asList(DBType.values());
    }

    /**
     * 执行非查询语句<br>
     * 语句包括 插入、更新、删除<br>
     * 此方法不会关闭Connection
     *
     * @param conn 数据库连接对象
     * @param sql SQL，使用name做为占位符，例如:name
     * @param paramMap 参数Map
     * @return 影响的行数
     * @throws SQLException SQL执行异常
     * @since 4.0.10
     */
    public static int execute(Connection conn, String sql, Map<String, Object> paramMap) throws SQLException {
        final NamedSql namedSql = new NamedSql(sql, paramMap);
        return execute(conn, namedSql.getSql(), namedSql.getParams());
    }

    /**
     * 执行非查询语句<br>
     * 语句包括 插入、更新、删除<br>
     * 此方法不会关闭Connection
     *
     * @param conn 数据库连接对象
     * @param sql SQL
     * @param params 参数
     * @return 影响的行数
     * @throws SQLException SQL执行异常
     */
    public static int execute(Connection conn, String sql, Object... params) throws SQLException {
        // Quack 直接执行 DELETE/TRUNCATE 会报 “Can only delete from base table”，改由远端执行
        if ((params == null || params.length == 0) && isQuackConnection(conn) && needsQuackRemoteExec(sql)) {
            return executeQuack(conn, sql);
        }
        try (PreparedStatement ps = StatementUtil.prepareStatement(conn, sql, params)) {
            return ps.executeUpdate();
        }
    }

    private static boolean needsQuackRemoteExec(String sql) {
        if (sql == null) {
            return false;
        }
        String s = sql.trim().toUpperCase();
        return s.startsWith("DELETE") || s.startsWith("TRUNCATE");
    }

    /**
     * 执行调用存储过程<br>
     * 此方法不会关闭Connection
     *
     * @param conn 数据库连接对象
     * @param sql SQL
     * @param params 参数
     * @return 如果执行后第一个结果是ResultSet，则返回true，否则返回false。
     * @throws SQLException SQL执行异常
     */
    public static boolean call(Connection conn, String sql, Object... params) throws SQLException {
        CallableStatement call = null;
        try {
            call = StatementUtil.prepareCall(conn, sql, params);
            return call.execute();
        } finally {
            DbUtil.close(call);
        }
    }

    /**
     * 执行调用存储过程<br>
     * 此方法不会关闭Connection
     *
     * @param conn 数据库连接对象
     * @param sql SQL
     * @param params 参数
     * @return ResultSet
     * @throws SQLException SQL执行异常
     * @since 4.1.4
     */
    public static ResultSet callQuery(Connection conn, String sql, Object... params) throws SQLException {
        return StatementUtil.prepareCall(conn, sql, params).executeQuery();
    }

    /**
     * 执行非查询语句，返回主键<br>
     * 发查询语句包括 插入、更新、删除<br>
     * 此方法不会关闭Connection
     *
     * @param conn 数据库连接对象
     * @param sql SQL
     * @param paramMap 参数Map
     * @return 主键
     * @throws SQLException SQL执行异常
     * @since 4.0.10
     */
    public static Long executeForGeneratedKey(Connection conn, String sql, Map<String, Object> paramMap) throws SQLException {
        final NamedSql namedSql = new NamedSql(sql, paramMap);
        return executeForGeneratedKey(conn, namedSql.getSql(), namedSql.getParams());
    }

    /**
     * 执行非查询语句，返回主键<br>
     * 发查询语句包括 插入、更新、删除<br>
     * 此方法不会关闭Connection
     *
     * @param conn 数据库连接对象
     * @param sql SQL
     * @param params 参数
     * @return 主键
     * @throws SQLException SQL执行异常
     */
    public static Long executeForGeneratedKey(Connection conn, String sql, Object... params) throws SQLException {
        PreparedStatement ps = null;
        ResultSet rs = null;
        try {
            ps = StatementUtil.prepareStatement(conn, sql, params);
            ps.executeUpdate();
            rs = ps.getGeneratedKeys();
            if (rs != null && rs.next()) {
                try {
                    return rs.getLong(1);
                } catch (SQLException e) {
                    // 可能会出现没有主键返回的情况
                }
            }
            return null;
        } finally {
            DbUtil.close(ps);
            DbUtil.close(rs);
        }
    }

    /**
     * 批量执行非查询语句<br>
     * 语句包括 插入、更新、删除<br>
     * 此方法不会关闭Connection
     *
     * @param conn 数据库连接对象
     * @param sql SQL
     * @param paramsBatch 批量的参数
     * @return 每个SQL执行影响的行数
     * @throws SQLException SQL执行异常
     * @deprecated 重载导致编译器无法区分
     */
    @Deprecated
    public static int[] executeBatch(Connection conn, String sql, Object[]... paramsBatch) throws SQLException {
        return executeBatch(conn, sql, new ArrayIter<>(paramsBatch));
    }

    /**
     * 批量执行非查询语句<br>
     * 语句包括 插入、更新、删除<br>
     * 此方法不会关闭Connection
     *
     * @param conn 数据库连接对象
     * @param sql SQL
     * @param paramsBatch 批量的参数
     * @return 每个SQL执行影响的行数
     * @throws SQLException SQL执行异常
     */
    public static int[] executeBatch(Connection conn, String sql, Iterable<Object[]> paramsBatch) throws SQLException {
        PreparedStatement ps = null;
        try {
            ps = StatementUtil.prepareStatementForBatch(conn, sql, paramsBatch);
            return ps.executeBatch();
        } finally {
            DbUtil.close(ps);
        }
    }

    /**
     * 批量执行非查询语句<br>
     * 语句包括 插入、更新、删除<br>
     * 此方法不会关闭Connection
     *
     * @param conn 数据库连接对象
     * @param sqls SQL列表
     * @return 每个SQL执行影响的行数
     * @throws SQLException SQL执行异常
     * @since 4.5.6
     */
    public static int[] executeBatch(Connection conn, String... sqls) throws SQLException {
        return executeBatch(conn, new ArrayIter<>(sqls));
    }

    /**
     * 批量执行非查询语句<br>
     * 语句包括 插入、更新、删除<br>
     * 此方法不会关闭Connection
     *
     * @param conn 数据库连接对象
     * @param sqls SQL列表
     * @return 每个SQL执行影响的行数
     * @throws SQLException SQL执行异常
     * @since 4.5.6
     */
    public static int[] executeBatch(Connection conn, Iterable<String> sqls) throws SQLException {
        Statement statement = null;
        try {
            statement = conn.createStatement();
            for (String sql : sqls) {
                statement.addBatch(sql);
            }
            return statement.executeBatch();
        } finally {
            DbUtil.close(statement);
        }
    }

    /**
     * 执行查询语句，例如：select * from table where field1=:name1 <br>
     * 此方法不会关闭Connection
     *
     * @param <T> 处理结果类型
     * @param conn 数据库连接对象
     * @param sql 查询语句，使用参数名占位符，例如:name
     * @param rsh 结果集处理对象
     * @param paramMap 参数对
     * @return 结果对象
     * @throws SQLException SQL执行异常
     * @since 4.0.10
     */
    public static <T> T query(Connection conn, String sql, RsHandler<T> rsh, Map<String, Object> paramMap) throws SQLException {
        final NamedSql namedSql = new NamedSql(sql, paramMap);
        return query(conn, namedSql.getSql(), rsh, namedSql.getParams());
    }

    /**
     * 执行查询语句<br>
     * 此方法不会关闭Connection
     *
     * @param <T> 处理结果类型
     * @param conn 数据库连接对象
     * @param sqlBuilder SQL构建器，包含参数
     * @param rsh 结果集处理对象
     * @return 结果对象
     * @throws SQLException SQL执行异常
     * @since 5.5.3
     */
    public static <T> T query(Connection conn, SqlBuilder sqlBuilder, RsHandler<T> rsh) throws SQLException {
        return query(conn, sqlBuilder.build(), rsh, sqlBuilder.getParamValueArray());
    }

    public static <T> List<T> query2Bean(Connection connection, String sql, Class<T> clazz) throws SQLException {
        return SqlExecutor.query(connection, sql, new BeanListHandler<T>(clazz));
    }


    /**
     * 执行查询语句<br>
     * 此方法不会关闭Connection
     *
     * @param <T> 处理结果类型
     * @param conn 数据库连接对象
     * @param sql 查询语句
     * @param rsh 结果集处理对象
     * @param params 参数
     * @return 结果对象
     * @throws SQLException SQL执行异常
     */
    public static <T> T query(Connection conn, String sql, RsHandler<T> rsh, Object... params) throws SQLException {
        PreparedStatement ps = null;
        try {
            ps = StatementUtil.prepareStatement(conn, sql, params);
            return executeQuery(ps, rsh);
        } finally {
            DbUtil.close(ps);
        }
    }

    /**
     * 执行自定义的{@link PreparedStatement}，结果使用{@link RsHandler}处理<br>
     * 此方法主要用于自定义场景，如游标查询等
     *
     * @param <T> 处理结果类型
     * @param conn 数据库连接对象
     * @param statementFunc 自定义{@link PreparedStatement}创建函数
     * @param rsh 自定义结果集处理
     * @return 结果
     * @throws SQLException SQL执行异常
     * @since 5.7.17
     */
    public static <T> T query(Connection conn, Func1<Connection, PreparedStatement> statementFunc, RsHandler<T> rsh) throws SQLException {
        PreparedStatement ps = null;
        try {
            ps = statementFunc.call(conn);
            return executeQuery(ps, rsh);
        } catch (Exception e) {
            if (e instanceof SQLException) {
                throw (SQLException) e;
            }
            throw ExceptionUtil.wrapRuntime(e);
        } finally {
            DbUtil.close(ps);
        }
    }

    // -------------------------------------------------------------------------------------- Execute With PreparedStatement
    /**
     * 用于执行 INSERT、UPDATE 或 DELETE 语句以及 SQL DDL（数据定义语言）语句，例如 CREATE TABLE 和 DROP TABLE。<br>
     * INSERT、UPDATE 或 DELETE 语句的效果是修改表中零行或多行中的一列或多列。<br>
     * executeUpdate 的返回值是一个整数（int），指示受影响的行数（即更新计数）。<br>
     * 对于 CREATE TABLE 或 DROP TABLE 等不操作行的语句，executeUpdate 的返回值总为零。<br>
     * 此方法不会关闭PreparedStatement
     *
     * @param ps PreparedStatement对象
     * @param params 参数
     * @return 影响的行数
     * @throws SQLException SQL执行异常
     */
    public static int executeUpdate(PreparedStatement ps, Object... params) throws SQLException {
        StatementUtil.fillParams(ps, params);
        return ps.executeUpdate();
    }

    /**
     * 可用于执行任何SQL语句，返回一个boolean值，表明执行该SQL语句是否返回了ResultSet。<br>
     * 如果执行后第一个结果是ResultSet，则返回true，否则返回false。<br>
     * 此方法不会关闭PreparedStatement
     *
     * @param ps PreparedStatement对象
     * @param params 参数
     * @return 如果执行后第一个结果是ResultSet，则返回true，否则返回false。
     * @throws SQLException SQL执行异常
     */
    public static boolean execute(PreparedStatement ps, Object... params) throws SQLException {
        StatementUtil.fillParams(ps, params);
        return ps.execute();
    }

    /**
     * 执行查询语句<br>
     * 此方法不会关闭PreparedStatement
     *
     * @param <T> 处理结果类型
     * @param ps PreparedStatement
     * @param rsh 结果集处理对象
     * @param params 参数
     * @return 结果对象
     * @throws SQLException SQL执行异常
     */
    public static <T> T query(PreparedStatement ps, RsHandler<T> rsh, Object... params) throws SQLException {
        StatementUtil.fillParams(ps, params);
        return executeQuery(ps, rsh);
    }

    /**
     * 执行查询语句并关闭PreparedStatement
     *
     * @param <T> 处理结果类型
     * @param ps PreparedStatement
     * @param rsh 结果集处理对象
     * @param params 参数
     * @return 结果对象
     * @throws SQLException SQL执行异常
     */
    public static <T> T queryAndClosePs(PreparedStatement ps, RsHandler<T> rsh, Object... params) throws SQLException {
        try {
            return query(ps, rsh, params);
        } finally {
            DbUtil.close(ps);
        }
    }

    // -------------------------------------------------------------------------------------------------------------------------------- Private method start
    /**
     * 执行查询
     *
     * @param ps {@link PreparedStatement}
     * @param rsh 结果集处理对象
     * @return 结果对象
     * @throws SQLException SQL执行异常
     * @since 4.1.13
     */
    private static <T> T executeQuery(PreparedStatement ps, RsHandler<T> rsh) throws SQLException {
        ResultSet rs = null;
        try {
            rs = ps.executeQuery();
            return rsh.handle(rs);
        } finally {
            DbUtil.close(rs);
        }
    }

    public static void close(Object... objsToClose) {
        for (Object obj : objsToClose) {
            if (null != obj) {
                if (obj instanceof AutoCloseable) {
                    IoUtil.close((AutoCloseable) obj);
                }
            }
        }
    }

    public static boolean tableExists(Connection conn, String schema, String table) throws SQLException {
        JdbcDataSourceProvider provider = resolveJdbcProvider(conn);
        if (provider != null) {
            return provider.tableExists(conn, schema, table);
        }
        return tableExists(conn, schema, null, table);
    }

    // 判断表是否存在
    public static boolean tableExists(Connection conn, String catalog, String schema, String table) {
        try {
            DatabaseMetaData meta = conn.getMetaData();
            try (
                ResultSet rs = meta.getTables(
                    catalog,
                    escapeSearchPattern(meta, schema),
                    escapeSearchPattern(meta, table),
                    null
                )
            ) {
                while (rs.next()) {
                    String found = rs.getString("TABLE_NAME");
                    if (found != null && found.equalsIgnoreCase(table)) {
                        return true;
                    }
                }
                return false;
            }
        } catch (SQLException e) {
            throw new RuntimeException("表存在性检查失败", e);
        }
    }

    private static String escapeSearchPattern(DatabaseMetaData meta, String value) throws SQLException {
        if (value == null) {
            return null;
        }
        String escape = meta.getSearchStringEscape();
        if (escape == null || escape.isEmpty()) {
            return value;
        }
        return value
            .replace(escape, escape + escape)
            .replace("_", escape + "_")
            .replace("%", escape + "%");
    }

    // 判断表是否存在
    public static boolean schemaExists(Connection conn, String schema) {
        try {
            DatabaseMetaData meta = conn.getMetaData();
            try (ResultSet rs = meta.getSchemas(null, schema)) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("schema存在性检查失败", e);
        }
    }
}
