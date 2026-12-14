package com.data.metadata;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public enum DBType {
    MYSQL(
        "MySQL",
        Arrays.asList("5.7", "8.0", "8.1", "8.2", "8.3", "8.4"),
        "com.mysql.cj.jdbc.Driver",
        "jdbc:mysql://{host}:{port}/{database}?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai",
        Map.of(
            "5.7",
            "mysql-connector-java-5.1.49.jar",
            "8.0",
            "mysql-connector-java-8.0.33.jar",
            "8.1",
            "mysql-connector-java-8.1.0.jar",
            "8.2",
            "mysql-connector-java-8.2.0.jar",
            "8.3",
            "mysql-connector-java-8.3.0.jar",
            "8.4",
            "mysql-connector-java-8.4.0.jar"
        )
    ),

    /**
     * TiDB（MySQL 协议兼容的分布式数据库）。
     * <p>使用 MySQL Connector/J 驱动与 {@code jdbc:mysql://} URL 模板，默认端口 4000。
     */
    TIDB(
        "TiDB",
        Arrays.asList("5.4", "6.1", "6.5", "7.1", "7.5", "8.0"),
        "com.mysql.cj.jdbc.Driver",
        "jdbc:mysql://{host}:{port}/{database}?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai",
        Map.of(
            "5.4",
            "mysql-connector-java-8.0.33.jar",
            "6.1",
            "mysql-connector-java-8.0.33.jar",
            "6.5",
            "mysql-connector-java-8.0.33.jar",
            "7.1",
            "mysql-connector-java-8.0.33.jar",
            "7.5",
            "mysql-connector-java-8.0.33.jar",
            "8.0",
            "mysql-connector-java-8.0.33.jar"
        )
    ),

    ORACLE(
        "Oracle Database",
        Arrays.asList("11g", "12c", "18c", "19c", "21c", "23c"),
        "oracle.jdbc.driver.OracleDriver",
        "jdbc:oracle:thin:@//{host}:{port}/{database}",
        Map.of("11g", "ojdbc6.jar", "12c", "ojdbc7.jar", "18c", "ojdbc8.jar", "19c", "ojdbc8.jar", "21c", "ojdbc8.jar", "23c", "ojdbc8.jar")
    ),

    POSTGRESQL(
        "PostgreSQL",
        Arrays.asList("9.6", "10", "11", "12", "13", "14", "15", "16"),
        "org.postgresql.Driver",
        "jdbc:postgresql://{host}:{port}/{database}",
        Map.of(
            "9.6",
            "postgresql-9.4.1212.jar",
            "10",
            "postgresql-42.2.24.jar",
            "11",
            "postgresql-42.2.24.jar",
            "12",
            "postgresql-42.2.24.jar",
            "13",
            "postgresql-42.5.0.jar",
            "14",
            "postgresql-42.6.0.jar",
            "15",
            "postgresql-42.7.0.jar",
            "16",
            "postgresql-42.7.0.jar"
        )
    ),

    SQLSERVER(
        "Microsoft SQL Server",
        Arrays.asList("2008", "2012", "2014", "2016", "2017", "2019", "2022"),
        "com.microsoft.sqlserver.jdbc.SQLServerDriver",
        "jdbc:sqlserver://{host}:{port};databaseName={database}",
        Map.of(
            "2008",
            "sqljdbc4.jar",
            "2012",
            "sqljdbc42.jar",
            "2014",
            "sqljdbc42.jar",
            "2016",
            "mssql-jdbc-9.4.1.jre8.jar",
            "2017",
            "mssql-jdbc-9.4.1.jre8.jar",
            "2019",
            "mssql-jdbc-12.4.1.jre11.jar",
            "2022",
            "mssql-jdbc-12.4.1.jre11.jar"
        ),
        false
    ),

    DUCKDB(
        "DuckDB",
        Arrays.asList("0.8", "0.9", "1.0"),
        "org.duckdb.DuckDBDriver",
        "jdbc:duckdb:{database}",
        Map.of("0.8", "duckdb_jdbc-0.8.1.jar", "0.9", "duckdb_jdbc-0.9.2.jar", "1.0", "duckdb_jdbc-1.0.0.jar")
    ),

    DUCKLAKE(
        "DuckLake",
        Arrays.asList("0.3", "0.4"),
        "org.duckdb.DuckDBDriver",
        "jdbc:duckdb:{database}",
        Map.of("0.3", "duckdb_jdbc-0.3.0.jar", "0.4", "duckdb_jdbc-0.4.0.jar")
    ),

    /**
     * Apache Polaris（Iceberg REST Catalog）。
     *
     * <p>底层通过 DuckDB 的 {@code iceberg} 扩展挂载 Polaris Catalog，读写均经由 DuckDB 完成。
     * URL 形如 {@code polaris://host:8181/warehouse}，其中 {@code warehouse} 为 Polaris 的
     * Catalog 名称；用户名/密码分别对应 OAuth2 的 Client ID / Client Secret。
     */
    POLARIS(
        "Apache Polaris",
        Arrays.asList("1.0"),
        "org.duckdb.DuckDBDriver",
        "polaris://{host}:{port}/{database}",
        Map.of("1.0", "duckdb_jdbc-1.5.6.0.jar")
    ),

    CLICKHOUSE(
        "ClickHouse",
        Arrays.asList("21.8", "22.3", "23.3", "24.1"),
        "com.clickhouse.jdbc.ClickHouseDriver",
        "jdbc:clickhouse://{host}:{port}/{database}",
        Map.of(
            "21.8",
            "clickhouse-jdbc-0.3.2.jar",
            "22.3",
            "clickhouse-jdbc-0.4.6.jar",
            "23.3",
            "clickhouse-jdbc-0.4.6.jar",
            "24.1",
            "clickhouse-jdbc-0.4.6.jar"
        ),
        false
    ),

    GREENPLUM(
        "Greenplum",
        Arrays.asList("5", "6", "7"),
        "org.postgresql.Driver",
        "jdbc:postgresql://{host}:{port}/{database}",
        Map.of("5", "postgresql-42.2.24.jar", "6", "postgresql-42.5.0.jar", "7", "postgresql-42.7.0.jar")
    ),

    /**
     * YMatrix（Greenplum 系超融合时序数据库）。
     * <p>兼容 PostgreSQL / Greenplum 协议，使用 pgJDBC 驱动与 {@code jdbc:postgresql://} URL，
     * 默认端口 5432；高可用地址可写成 {@code host1:port1,host2:port2}。
     */
    YMATRIX(
        "YMatrix",
        Arrays.asList("4.8", "5.0", "5.3", "6.0", "6.8"),
        "org.postgresql.Driver",
        "jdbc:postgresql://{host}:{port}/{database}",
        Map.of(
            "4.8",
            "postgresql-42.7.0.jar",
            "5.0",
            "postgresql-42.7.0.jar",
            "5.3",
            "postgresql-42.7.0.jar",
            "6.0",
            "postgresql-42.7.0.jar",
            "6.8",
            "postgresql-42.7.0.jar"
        )
    ),

    DORIS(
        "Doris",
        Arrays.asList("1.2", "2.0", "2.1"),
        "com.mysql.cj.jdbc.Driver",
        "jdbc:mysql://{host}:{port}/{database}",
        Map.of("1.2", "mysql-connector-java-8.0.33.jar", "2.0", "mysql-connector-java-8.0.33.jar", "2.1", "mysql-connector-java-8.0.33.jar")
    ),

    /**
     * MariaDB（MySQL 协议兼容）。复用 MySQL Connector/J 驱动与 {@code jdbc:mysql://} URL 模板。
     */
    MARIADB(
        "MariaDB",
        Arrays.asList("10.6", "10.11", "11.4"),
        "com.mysql.cj.jdbc.Driver",
        "jdbc:mysql://{host}:{port}/{database}",
        Map.of("10.6", "mysql-connector-java-8.0.33.jar", "10.11", "mysql-connector-java-8.0.33.jar", "11.4", "mysql-connector-java-8.0.33.jar")
    ),

    /**
     * StarRocks（MySQL 协议兼容，FE 查询端口默认 9030）。
     */
    STARROCKS(
        "StarRocks",
        Arrays.asList("2.5", "3.0", "3.1", "3.2"),
        "com.mysql.cj.jdbc.Driver",
        "jdbc:mysql://{host}:{port}/{database}",
        Map.of(
            "2.5",
            "mysql-connector-java-8.0.33.jar",
            "3.0",
            "mysql-connector-java-8.0.33.jar",
            "3.1",
            "mysql-connector-java-8.0.33.jar",
            "3.2",
            "mysql-connector-java-8.0.33.jar"
        )
    ),

    /**
     * OceanBase（MySQL 模式，OBServer SQL 端口默认 2881）。
     */
    OCEANBASE(
        "OceanBase",
        Arrays.asList("3.2", "4.0", "4.2", "4.3"),
        "com.mysql.cj.jdbc.Driver",
        "jdbc:mysql://{host}:{port}/{database}",
        Map.of(
            "3.2",
            "mysql-connector-java-8.0.33.jar",
            "4.0",
            "mysql-connector-java-8.0.33.jar",
            "4.2",
            "mysql-connector-java-8.0.33.jar",
            "4.3",
            "mysql-connector-java-8.0.33.jar"
        )
    ),

    /**
     * PolarDB（MySQL 版，MySQL 协议兼容）。
     */
    POLARDB(
        "PolarDB",
        Arrays.asList("5.6", "5.7", "8.0"),
        "com.mysql.cj.jdbc.Driver",
        "jdbc:mysql://{host}:{port}/{database}",
        Map.of("5.6", "mysql-connector-java-8.0.33.jar", "5.7", "mysql-connector-java-8.0.33.jar", "8.0", "mysql-connector-java-8.0.33.jar")
    ),

    /**
     * GaussDB / openGauss（PostgreSQL 协议兼容，默认端口 8000）。
     */
    GAUSSDB(
        "GaussDB",
        Arrays.asList("2.0", "3.0", "5.0", "6.0"),
        "org.postgresql.Driver",
        "jdbc:postgresql://{host}:{port}/{database}",
        Map.of(
            "2.0",
            "postgresql-42.7.0.jar",
            "3.0",
            "postgresql-42.7.0.jar",
            "5.0",
            "postgresql-42.7.0.jar",
            "6.0",
            "postgresql-42.7.0.jar"
        )
    ),

    /**
     * SQLite（嵌入式文件数据库，驱动随平台打包）。
     */
    SQLITE(
        "SQLite",
        Arrays.asList("3.45.1.0", "3.46.1.0", "3.47.1.0"),
        "org.sqlite.JDBC",
        "jdbc:sqlite:{database}",
        Map.of("3.45.1.0", "sqlite-jdbc-3.45.1.0.jar", "3.46.1.0", "sqlite-jdbc-3.46.1.0.jar", "3.47.1.0", "sqlite-jdbc-3.47.1.0.jar")
    ),

    AVRO(
        "Apache Avro",
        Arrays.asList("1.8", "1.9", "1.10", "1.11"),
        "org.apache.avro.jdbc.AvroDriver",
        "jdbc:avro://{host}:{port}/{database}",
        Map.of("1.8", "avro-jdbc-1.8.2.jar", "1.9", "avro-jdbc-1.9.2.jar", "1.10", "avro-jdbc-1.10.2.jar", "1.11", "avro-jdbc-1.11.3.jar"),
        false
    ),

    /**
     * 达梦数据库（DaMeng / DM）。
     * <p>JDBC 驱动未随平台预置，需由用户上传到驱动目录（见 {@link com.data.metadata.util.DriverStore}）。
     */
    DM(
        "达梦数据库",
        Arrays.asList("8.1.1.193", "8.1.2.79", "8.1.2.141", "8.1.2.192", "8.1.3.62", "8.1.3.140"),
        "dm.jdbc.driver.DmDriver",
        "jdbc:dm://{host}:{port}",
        Map.of(
            "8.1.1.193",
            "DmJdbcDriver18-8.1.1.193.jar",
            "8.1.2.79",
            "DmJdbcDriver18-8.1.2.79.jar",
            "8.1.2.141",
            "DmJdbcDriver18-8.1.2.141.jar",
            "8.1.2.192",
            "DmJdbcDriver18-8.1.2.192.jar",
            "8.1.3.62",
            "DmJdbcDriver18-8.1.3.62.jar",
            "8.1.3.140",
            "DmJdbcDriver18-8.1.3.140.jar"
        ),
        false
    ),

    /**
     * 人大金仓 KingbaseES（PostgreSQL 协议兼容）。
     *
     * <p>使用 Kingbase 官方 JDBC 驱动 {@code com.kingbase8.Driver}，默认端口 54321，
     * 连接串形如 {@code jdbc:kingbase8://host:54321/database}。驱动未随平台预置，需由用户
     * 上传 kingbase8 jar 到驱动目录（见 {@link com.data.metadata.util.DriverStore}）。
     *
     * <p>元数据、DDL 与写入 SQL 复用 PostgreSQL 方言，建议数据库使用 PostgreSQL 兼容模式。
     */
    KINGBASE(
        "人大金仓 KingbaseES",
        Arrays.asList("V8R3", "V8R6", "V9R1"),
        "com.kingbase8.Driver",
        "jdbc:kingbase8://{host}:{port}/{database}",
        Map.of(
            "V8R3",
            "kingbase8-8.2.0-V008R003C002B0100.jar",
            "V8R6",
            "kingbase8-8.6.0.jar",
            "V9R1",
            "kingbase8-9.0.1.jar"
        ),
        false
    ),

    /**
     * SAP HANA 数据库。
     * <p>JDBC 驱动（ngdbc）未随平台预置，需由用户上传到驱动目录
     * （见 {@link com.data.metadata.util.DriverStore}）。
     * <p>JDBC URL 形如 {@code jdbc:sap://host:30015/?databaseName=HXE}，SQL 端口为 {@code 3<instance>15}。
     */
    HANA(
        "SAP HANA",
        Arrays.asList("2.22.12", "2.23.10", "2.24.8", "2.25.9"),
        "com.sap.db.jdbc.Driver",
        "jdbc:sap://{host}:{port}/?databaseName={database}",
        Map.of(
            "2.22.12",
            "ngdbc-2.22.12.jar",
            "2.23.10",
            "ngdbc-2.23.10.jar",
            "2.24.8",
            "ngdbc-2.24.8.jar",
            "2.25.9",
            "ngdbc-2.25.9.jar"
        ),
        false
    ),

    /**
     * TDengine 时序数据库。
     *
     * <p>JDBC 驱动未随平台预置，需用户上传 {@code -dist} 完整包
     * （已包含 Jackson、Guava、WebSocket 等依赖）。支持三种连接协议：
     * <ul>
     *   <li>WebSocket（默认）：{@code jdbc:TAOS-WS://host:6041/db}，驱动
     *       {@code com.taosdata.jdbc.ws.WebSocketDriver}；</li>
     *   <li>REST：{@code jdbc:TAOS-RS://host:6041/db}，驱动
     *       {@code com.taosdata.jdbc.rs.RestfulDriver}；</li>
     *   <li>原生：{@code jdbc:TAOS://host:6030/db}，驱动
     *       {@code com.taosdata.jdbc.TSDBDriver}，依赖本机 TDengine 客户端原生库。</li>
     * </ul>
     */
    TDENGINE(
        "TDengine",
        Arrays.asList("3.5.2", "3.6.3", "3.8.4", "3.9.2", "3.10.0"),
        "com.taosdata.jdbc.ws.WebSocketDriver",
        "jdbc:TAOS-WS://{host}:{port}/{database}",
        Map.of(
            "3.5.2",
            "taos-jdbcdriver-3.5.2-dist.jar",
            "3.6.3",
            "taos-jdbcdriver-3.6.3-dist.jar",
            "3.8.4",
            "taos-jdbcdriver-3.8.4-dist.jar",
            "3.9.2",
            "taos-jdbcdriver-3.9.2-dist.jar",
            "3.10.0",
            "taos-jdbcdriver-3.10.0-dist.jar"
        ),
        false
    ),

    /**
     * Trino 分布式 SQL 查询引擎。
     *
     * <p>JDBC 驱动未随平台预置，需用户上传 {@code trino-jdbc-<version>.jar}
     * （见 {@link com.data.metadata.util.DriverStore}）。连接串形如
     * {@code jdbc:trino://host:8080/catalog}，可追加 {@code /schema}。
     *
     * <p>Trino 的元数据层级为 catalog → schema → table，JDBC 元数据查询需要显式传入
     * catalog，否则可能扫描全部 catalog。首版以数据查询与 ETL 读取为主。
     */
    TRINO(
        "Trino",
        Arrays.asList("443", "451", "458", "468", "475", "482"),
        "io.trino.jdbc.TrinoDriver",
        "jdbc:trino://{host}:{port}/{database}",
        Map.of(
            "443",
            "trino-jdbc-443.jar",
            "451",
            "trino-jdbc-451.jar",
            "458",
            "trino-jdbc-458.jar",
            "468",
            "trino-jdbc-468.jar",
            "475",
            "trino-jdbc-475.jar",
            "482",
            "trino-jdbc-482.jar"
        ),
        false
    ),

    /**
     * Vertica 列式分析型数据库。
     *
     * <p>JDBC 驱动未随平台预置，需用户上传 {@code vertica-jdbc-<version>.jar}
     * （见 {@link com.data.metadata.util.DriverStore}）。连接串形如
     * {@code jdbc:vertica://host:5433/database}，默认 SQL 端口为 {@code 5433}。
     *
     * <p>Vertica 的 SQL 语法与 PostgreSQL 接近（双引号标识符、{@code LIMIT}、
     * {@code TRUNCATE}、{@code COMMENT ON}），但不支持 {@code ON CONFLICT}，因此
     * UPSERT/REPLACE 由方言明确拒绝；二进制类型使用 {@code VARBINARY} 而非 {@code BYTEA}。
     */
    VERTICA(
        "Vertica",
        Arrays.asList("12.0.4", "23.3.0", "23.4.0", "24.1.0", "24.2.0", "24.3.0", "24.4.0"),
        "com.vertica.jdbc.Driver",
        "jdbc:vertica://{host}:{port}/{database}",
        Map.of(
            "12.0.4",
            "vertica-jdbc-12.0.4.jar",
            "23.3.0",
            "vertica-jdbc-23.3.0.jar",
            "23.4.0",
            "vertica-jdbc-23.4.0.jar",
            "24.1.0",
            "vertica-jdbc-24.1.0.jar",
            "24.2.0",
            "vertica-jdbc-24.2.0.jar",
            "24.3.0",
            "vertica-jdbc-24.3.0.jar",
            "24.4.0",
            "vertica-jdbc-24.4.0.jar"
        ),
        false
    ),

    /**
     * GBase 8s 事务型数据库（南大通用，基于 Informix 技术栈）。
     *
     * <p>JDBC 驱动未随平台预置，需由用户上传 {@code gbasedbtjdbc_3.6.*.jar}
     * （见 {@link com.data.metadata.util.DriverStore}）。连接串形如
     * {@code jdbc:gbasedbt-sqli://host:9088/database:GBASEDBTSERVER=server;DB_LOCALE=zh_CN.utf8}，
     * 其中 {@code GBASEDBTSERVER} 为数据库实例名，默认 SQL 端口为 {@code 9088}。
     *
     * <p>未加引号的标识符折叠为小写；双引号标识符需要在连接参数中设置
     * {@code DELIMIDENT=y}。行数限制使用 {@code SELECT FIRST n} / {@code SKIP m FIRST n}，
     * 不支持 {@code LIMIT}。
     */
    GBASE8S(
        "GBase 8s",
        Arrays.asList("V8.8"),
        "com.gbasedbt.jdbc.Driver",
        "jdbc:gbasedbt-sqli://{host}:{port}/{database}",
        Map.of("V8.8", "gbasedbtjdbc_3.6.5.jar"),
        false
    ),

    /**
     * Apache Hive 数据仓库。
     *
     * <p>JDBC 驱动未随平台预置，需用户上传 {@code hive-jdbc-<version>-standalone.jar}
     * （见 {@link com.data.metadata.util.DriverStore}）。连接串形如
     * {@code jdbc:hive2://host:10000/database}，默认 HiveServer2 端口为 {@code 10000}。
     *
     * <p>Hive 的 database 对应平台的 schema，catalog 为空；标识符使用反引号。Hive JDBC
     * 不支持 {@code addBatch}，写入由 {@code HiveDataSourceProvider} 的专用写入器完成。
     * 首期支持 INSERT/APPEND/OVERWRITE，UPSERT/REPLACE/DELETE 由方言明确拒绝。
     */
    HIVE(
        "Apache Hive",
        Arrays.asList("2.3.9", "3.1.3", "4.0.1"),
        "org.apache.hive.jdbc.HiveDriver",
        "jdbc:hive2://{host}:{port}/{database}",
        Map.of(
            "2.3.9",
            "hive-jdbc-2.3.9-standalone.jar",
            "3.1.3",
            "hive-jdbc-3.1.3-standalone.jar",
            "4.0.1",
            "hive-jdbc-4.0.1-standalone.jar"
        ),
        false
    );

    private final String displayName;
    private final List<String> supportedVersions;
    private final String driverClassName;
    private final String jdbcUrlTemplate;
    private final Map<String, String> versionToDriverJar;
    private final boolean driverPreinstalled;

    DBType(
        String displayName,
        List<String> supportedVersions,
        String driverClassName,
        String jdbcUrlTemplate,
        Map<String, String> versionToDriverJar
    ) {
        this(displayName, supportedVersions, driverClassName, jdbcUrlTemplate, versionToDriverJar, true);
    }

    DBType(
        String displayName,
        List<String> supportedVersions,
        String driverClassName,
        String jdbcUrlTemplate,
        Map<String, String> versionToDriverJar,
        boolean driverPreinstalled
    ) {
        this.displayName = displayName;
        this.supportedVersions = supportedVersions;
        this.driverClassName = driverClassName;
        this.jdbcUrlTemplate = jdbcUrlTemplate;
        this.versionToDriverJar = versionToDriverJar;
        this.driverPreinstalled = driverPreinstalled;
    }

    public String getDisplayName() {
        return displayName;
    }

    public List<String> getSupportedVersions() {
        return Collections.unmodifiableList(supportedVersions);
    }

    public String getDriverClassName() {
        return driverClassName;
    }

    public String getJdbcUrlTemplate() {
        return jdbcUrlTemplate;
    }

    public String getDriverClassNameForVersion(String version) {
        // 对于大多数数据库，驱动类名不随版本变化
        // 如果需要版本特定的驱动类名，可以在这里实现
        return driverClassName;
    }

    public String getDriverJarForVersion(String version) {
        String resolved = (version == null || version.isBlank() || "default".equalsIgnoreCase(version)) ? getDefaultVersion() : version;
        return versionToDriverJar.getOrDefault(resolved, versionToDriverJar.get(getDefaultVersion()));
    }

    /**
     * 驱动是否随平台预置（平台 classpath 已包含）。预置驱动无需用户上传；
     * 未预置的类型会展示「上传驱动」入口，由用户上传到本地驱动目录。
     */
    public boolean isDriverPreinstalled() {
        return driverPreinstalled;
    }

    /**
     * 将版本占位符（含 {@code default}）解析为具体版本号。
     */
    public String resolveVersion(String version) {
        return (version == null || version.isBlank() || "default".equalsIgnoreCase(version)) ? getDefaultVersion() : version;
    }

    public boolean isVersionSupported(String version) {
        return supportedVersions.contains(version);
    }

    public String getDefaultVersion() {
        // 返回最新版本作为默认版本
        return supportedVersions.isEmpty() ? "default" : supportedVersions.get(supportedVersions.size() - 1);
    }

    public String buildJdbcUrl(String baseUrl, String version) {
        // 这里可以添加版本特定的URL参数
        // 例如：对于MySQL，可以添加版本特定的连接参数
        if (this == MYSQL) {
            if (version.startsWith("5.")) {
                return baseUrl + "&useSSL=false&serverTimezone=UTC";
            } else {
                return baseUrl + "&useSSL=true&serverTimezone=Asia/Shanghai";
            }
        }
        return baseUrl;
    }

    public static DBType fromString(String name) {
        try {
            return valueOf(name.toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static List<DBType> getTypesWithVersionSupport() {
        return Arrays.asList(
            MYSQL,
            TIDB,
            MARIADB,
            STARROCKS,
            OCEANBASE,
            POLARDB,
            GAUSSDB,
            SQLITE,
            ORACLE,
            POSTGRESQL,
            SQLSERVER,
            DUCKDB,
            CLICKHOUSE,
            GREENPLUM,
            YMATRIX,
            DORIS,
            DM,
            KINGBASE,
            HANA,
            TDENGINE,
            TRINO,
            VERTICA,
            GBASE8S,
            HIVE
        );
    }

    public static DBType getByDisplayName(String displayName) {
        for (DBType type : values()) {
            if (type.getDisplayName().equalsIgnoreCase(displayName)) {
                return type;
            }
        }
        return null;
    }
}
