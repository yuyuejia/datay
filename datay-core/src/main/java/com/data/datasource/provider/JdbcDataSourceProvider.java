package com.data.datasource.provider;

import com.alibaba.fastjson2.JSONArray;
import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datasource.PreviewStatement;
import com.data.datasource.provider.jdbc.JdbcDataSourceConnection;
import com.data.datasource.provider.jdbc.JdbcMetadata;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;
import com.data.metadata.util.ConnectionPoolManager;
import com.data.metadata.util.DBUtils;
import com.data.metadata.util.DriverStore;
import java.io.File;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JDBC 数据源 Provider 基类，收敛所有关系型数据库共用的标准能力。
 *
 * <p>各具体数据源（MySQL、Oracle、PostgreSQL、DuckDB、达梦等）继承本类并实现
 * {@link #descriptor()} 声明自身类型元数据，即可复用：
 * <ul>
 *   <li>基于 {@link JdbcDataSourceConnection} 的连接与查询能力；</li>
 *   <li>按类型解析方言（DDL / 写 SQL 生成）；</li>
 *   <li>数据库特定的表写入能力（{@link #supportsTableWrite(DatasourceInfo, TableMeta, String)} /
 *       {@link #writeTable(DatasourceInfo, Connection, TableMeta, JSONArray, String, Map)}）、catalog/表名限定与清表方式；</li>
 *   <li>标准的库表元数据读取（{@link JdbcMetadata}），以及连通性测试查询。</li>
 * </ul>
 *
 * <p>扩展新数据源时，只需新增一个 Provider 类并实现 {@link #descriptor()}（可直接用
 * {@link #descriptorOf(DBType)} 复用 {@link DBType} 元数据，也可完全自定义），
 * 标注 {@code @DataSourceRegister} 即可被自动发现，无需改动任何中心化分支逻辑。
 *
 * <p>数据库特有的行为（如 Oracle 的 {@code SELECT 1 FROM DUAL}、MySQL 用 catalog 代替 schema、
 * DuckDB/Quack/DuckLake 的特殊连接与元数据）由各子类覆写相应方法实现。
 */
public abstract class JdbcDataSourceProvider implements DataSourceProvider {

    /**
     * 该数据源的描述元数据（类型标识、显示名、驱动、URL 模板等）。
     */
    protected abstract DataSourceTypeDescriptor descriptor();

    /**
     * 该 Provider 负责的数据源类型标识（如 {@code MYSQL}）。
     */
    public String typeName() {
        return descriptor().getType();
    }

    @Override
    public String providerId() {
        return typeName().toLowerCase();
    }

    @Override
    public List<DataSourceTypeDescriptor> descriptors() {
        return List.of(descriptor());
    }

    @Override
    public boolean supports(String type) {
        return type != null && typeName().equalsIgnoreCase(type);
    }

    @Override
    public boolean supportsUrl(String url) {
        if (url == null) {
            return false;
        }
        for (String prefix : urlPrefixes()) {
            if (prefix != null && !prefix.isEmpty() && url.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 该数据源 JDBC URL 的前缀集合，用于按连接地址识别数据源类型。
     * 默认由 {@link DataSourceTypeDescriptor#getJdbcUrlTemplate()} 推导（如 {@code jdbc:mysql:}）。
     */
    protected List<String> urlPrefixes() {
        String prefix = deriveUrlPrefix(descriptor().getJdbcUrlTemplate());
        return prefix == null ? List.of() : List.of(prefix);
    }

    @Override
    public DataSourceConnection connect(DatasourceInfo info) throws Exception {
        return new JdbcDataSourceConnection(this, info);
    }

    @Override
    public TypeConverter typeConverter(String type) {
        return DatabaseConverter.getConverter(type);
    }

    /**
     * 写入前校验目标表是否满足当前数据源的写入约束。默认无校验。
     *
     * <p>例如 TDengine 超级表不能直接执行普通 INSERT，需要提前给出明确错误。</p>
     */
    public void validateWriteTarget(DatasourceInfo info, Connection connection, TableMeta table, String eventType)
        throws SQLException {}

    /**
     * 自动建表前的目标命名空间准备。默认无操作。
     *
     * <p>部分数据源要求目标 schema / namespace 预先存在（如 Iceberg REST Catalog），
     * 或需要切换到正确的 database，由对应 Provider 覆写。</p>
     */
    public void prepareTableCreate(DatasourceInfo info, Connection connection, String catalog, String schema)
        throws SQLException {}

    /**
     * 当前数据源是否对该事件类型提供专用表写入能力。
     *
     * <p>默认 {@code false}，由 ETL Sink 使用通用逐行 JDBC 写入；数据库特有的高效写入方式
     * （如 DuckDB Appender / 集合写入）由对应 Provider 覆写。</p>
     */
    public boolean supportsTableWrite(DatasourceInfo info, TableMeta table, String eventType) {
        return false;
    }

    /**
     * 执行数据库特有的表写入。仅当 {@link #supportsTableWrite(DatasourceInfo, TableMeta, String)}
     * 返回 {@code true} 时由 ETL Sink 调用，默认实现直接拒绝。
     *
     * <p>返回 {@code null} 表示专用写入方式本次不可用且尚未写入任何数据（例如 Appender 创建失败），
     * 调用方应回退到通用 JDBC 写入；若已开始写入后失败，必须抛出异常而不是返回 {@code null}。</p>
     *
     * @param info          目标数据源配置
     * @param connection    目标库连接
     * @param table         目标表元数据
     * @param records       待写入记录
     * @param eventType     INSERT / UPDATE / DELETE / APPEND / OVERWRITE 等写入模式
     * @param columnMapping 目标字段 -> 源字段映射，可为 {@code null}
     * @return 写入方式描述，用于调用方日志；{@code null} 表示回退通用 JDBC 写入
     */
    public String writeTable(DatasourceInfo info, Connection connection, TableMeta table, JSONArray records,
                             String eventType, Map<String, String> columnMapping) throws SQLException {
        throw new UnsupportedOperationException("当前数据源未提供专用表写入能力: " + typeName());
    }

    /**
     * 规范化写入目标表名。默认原样返回；需要遵循数据库命名习惯的数据源覆写
     * （例如 MySQL 默认使用小写表名，保证自动建表 DDL 与后续 DML 使用同一名称）。
     */
    public String normalizeTargetTableName(DatasourceInfo info, String tableName) {
        return tableName;
    }

    /**
     * 按源端方言引用需要保留大小写的表名。
     *
     * <p>默认原样返回；会把未加引号的标识符折叠为统一大小写的数据库（PostgreSQL / Oracle /
     * Vertica 等）由对应 Provider 覆写。新增数据源无需再修改 ETL 输入组件的中心 switch。</p>
     *
     * @param tableName 源表名（不含 schema）
     * @return 可直接拼入 SQL 的表名
     */
    public String quoteSourceTableName(String tableName) {
        return tableName;
    }

    /**
     * 按源端方言引用需要保留原样或包含特殊字符的 schema 名。
     *
     * <p>默认原样返回；MySQL 等允许数据库名包含连字符（如 {@code ry-vue}）的数据源
     * 由对应 Provider 覆写，在 SQL 中以反引号引用。</p>
     *
     * @param schemaName 源 schema / 数据库名
     * @return 可直接拼入 SQL 的 schema 名
     */
    public String quoteSourceSchemaName(String schemaName) {
        return schemaName;
    }

    /**
     * 生成源端查询使用的限定表名，分别由数据源方言引用 schema 与表名。
     *
     * <p>{@link #qualifiedTableName(DatasourceInfo, String, String)} 默认复用本方法；
     * 需要显式 catalog 或固定括号写法（如 SQL Server）的数据源可单独覆写目标端方法。</p>
     */
    public String qualifiedSourceTableName(DatasourceInfo info, String schema, String table) {
        String quotedTable = quoteSourceTableName(table);
        if (schema == null || schema.isBlank()) {
            return quotedTable;
        }
        return quoteSourceSchemaName(schema) + "." + quotedTable;
    }

    /**
     * 使用当前数据源方言引用标识符，供 Provider 实现 {@link #quoteSourceTableName(String)} 时复用。
     */
    protected String quoteSourceIdentifier(String identifier) {
        TypeConverter converter = typeConverter(typeName());
        if (converter != null) {
            return converter.quoteIdentifier(identifier);
        }
        return "\"" + (identifier == null ? "" : identifier.replace("\"", "\"\"")) + "\"";
    }

    /**
     * 新建表 / 写入表时需要限定的 catalog。默认 {@code null}，表示使用 schema.table；
     * Quack、DuckLake 等需要显式 catalog 的数据源覆写。
     */
    public String targetCatalog(DatasourceInfo info) {
        return null;
    }

    /**
     * 生成 DDL / 写入使用的限定表名。默认复用源端限定表名规则（按方言引用 schema 与表名）；
     * 需要额外 catalog 层级或固定标识符写法（如 SQL Server 方括号）的数据源覆写。
     */
    public String qualifiedTableName(DatasourceInfo info, String schema, String table) {
        return qualifiedSourceTableName(info, schema, table);
    }

    /**
     * 读取源端结果集中的列值。默认直接使用 {@link ResultSet#getObject(int)}；
     * 数据库驱动返回专有类型或存在时区差异时由对应 Provider 覆写
     * （例如 SQL Server 的 {@code DATE/TIME/TIMESTAMP/DATETIMEOFFSET}）。
     *
     * <p>该钩子用于全量快照、CDC 等需要按源库驱动特性读取值的场景，避免在通用组件中
     * 按数据库类型写分支。</p>
     *
     * @param rs       结果集
     * @param index    列下标（1 开始）
     * @param sqlType  JDBC 类型
     * @param typeName 数据库类型名
     * @param column   列元数据，可为 {@code null}
     */
    public Object readSourceValue(ResultSet rs, int index, int sqlType, String typeName, ColumnMeta column)
        throws SQLException {
        return rs.getObject(index);
    }

    /**
     * 读取查询结果集中的列值。默认直接使用 {@link ResultSet#getObject(int)}；
     * 驱动返回专有类型（如 Oracle 的 {@code TIMESTAMP WITH TIME ZONE}）时由对应 Provider 覆写，
     * 避免数据查询预览出现 {@code oracle.sql.TIMESTAMPTZ@...} 之类的对象地址。
     *
     * @param rs       结果集
     * @param index    列下标（1 开始）
     * @param sqlType  JDBC 类型
     * @param typeName 数据库类型名
     */
    public Object readQueryValue(ResultSet rs, int index, int sqlType, String typeName) throws SQLException {
        return rs.getObject(index);
    }

    /**
     * 语句返回结果集后，是否可以安全地继续调用 {@link Statement#getMoreResults()} /
     * {@link Statement#getUpdateCount()} 收集后续结果。
     *
     * <p>部分驱动（如 Hive JDBC 4.x）在结果集读完后继续查询操作状态会阻塞，因此由 Provider
     * 声明结果集已经是最终结果；默认仍按 JDBC 标准继续收集。</p>
     */
    public boolean completesAfterResultSet() {
        return false;
    }

    /**
     * 归一化从源表读取到的列值，用于全量同步写入 FlowFile / 目标库。默认原样返回；
     * 驱动返回值需要转成通用结构（如 ClickHouse 数组、Map、无符号整数）的数据源覆写。
     *
     * @param column 列元数据，可为 {@code null}
     * @param value  JDBC 驱动返回的原始值
     */
    public Object normalizeReadValue(ColumnMeta column, Object value) {
        return value;
    }

    /**
     * 生成 overwrite 模式清空目标表的 SQL。默认使用 {@code TRUNCATE TABLE}，
     * 其开销与数据量无关，避免大表 {@code DELETE} 导致的 undo/redo 膨胀与长时间锁表。
     *
     * <p>不支持 {@code TRUNCATE} 的数据源（如 SQLite、TDengine、Iceberg）覆写为 {@code DELETE}。</p>
     *
     * @param qualifiedTableName 已按目标方言生成的限定表名（含 catalog/schema/引号）
     */
    public String clearTableSql(String qualifiedTableName) {
        return "TRUNCATE TABLE " + qualifiedTableName;
    }

    /**
     * 空批次 {@code OVERWRITE} 是否交由专用写入器处理。
     *
     * <p>默认 {@code false}：通用路径在准备目标表时已执行 {@link #clearTableSql(String)}，
     * 空批次无需再写入。Hive 为避免外部表 {@code TRUNCATE} 限制而跳过通用清表，
     * 覆写为 {@code true}，由 {@link #writeTable} 在空批次时完成覆盖语义。</p>
     */
    public boolean handlesEmptyOverwrite() {
        return false;
    }

    // ------------------------------------------------------------------ 模型预览

    /**
     * 生成模型物理表预览语句。默认以 {@code SELECT * FROM catalog.schema.table} 查询并追加
     * {@link #previewSelectSql(String, int)}；标识符引用与 catalog 由各 provider 覆写钩子决定。
     */
    @Override
    public PreviewStatement buildPreviewStatement(DatasourceInfo info, String schema, String table, int limit) {
        String normalizedSchema = normalizePreviewSchema(info, schema);
        String qualifiedTable = qualifiedPreviewTable(info, normalizedSchema, table);
        return new PreviewStatement(
            previewSelectSql(qualifiedTable, limit),
            previewDisplayTable(info, normalizedSchema, table)
        );
    }

    /**
     * 模型预览需要限定的 catalog。默认与写入目标一致；Quack 等读取时无需 catalog 的数据源覆写。
     */
    protected String previewCatalog(DatasourceInfo info) {
        return targetCatalog(info);
    }

    /**
     * 规范化模型配置中的 schema：去掉历史配置里重复携带的 catalog 前缀与标识符引号。
     */
    protected String normalizePreviewSchema(DatasourceInfo info, String schema) {
        if (schema == null || schema.isBlank()) {
            return null;
        }
        String value = schema.trim();
        String catalog = previewCatalog(info);
        if (catalog != null && !catalog.isBlank()) {
            String stripped = Pattern.compile(
                "^[\"`\\[]?" + Pattern.quote(catalog) + "[\"`\\]]?\\s*\\.",
                Pattern.CASE_INSENSITIVE
            ).matcher(value).replaceFirst("");
            if (!stripped.equals(value)) {
                value = stripped.trim();
            }
        }
        value = unquotePreviewIdentifier(value);
        return value.isBlank() ? null : value;
    }

    /**
     * 生成预览使用、带标识符引用的物理表名。
     */
    protected String qualifiedPreviewTable(DatasourceInfo info, String schema, String table) {
        List<String> parts = new ArrayList<>();
        String catalog = previewCatalog(info);
        if (catalog != null && !catalog.isBlank()) {
            parts.add(quotePreviewIdentifier(catalog));
        }
        if (schema != null && !schema.isBlank()) {
            parts.add(quotePreviewIdentifier(schema));
        }
        parts.add(quotePreviewIdentifier(table));
        return String.join(".", parts);
    }

    /**
     * 生成带行数限制的预览查询。默认使用 {@code LIMIT}；Oracle / SQL Server 等覆写为各自语法。
     */
    protected String previewSelectSql(String qualifiedTable, int limit) {
        return "SELECT * FROM " + qualifiedTable + " LIMIT " + limit;
    }

    /**
     * 预览结果中展示的物理表名（不含引号）。
     */
    protected String previewDisplayTable(DatasourceInfo info, String schema, String table) {
        List<String> parts = new ArrayList<>();
        String catalog = previewCatalog(info);
        if (catalog != null && !catalog.isBlank()) {
            parts.add(catalog);
        }
        if (schema != null && !schema.isBlank()) {
            parts.add(schema);
        }
        if (table != null && !table.isBlank()) {
            parts.add(table);
        }
        return String.join(".", parts);
    }

    /**
     * 预览语句中的标识符引用。默认使用双引号；MySQL / ClickHouse 等使用反引号的数据源覆写。
     */
    protected String quotePreviewIdentifier(String identifier) {
        return "\"" + (identifier == null ? "" : identifier.replace("\"", "\"\"")) + "\"";
    }

    /**
     * 使用反引号引用标识符，供 MySQL 系与 ClickHouse 等 provider 复用。
     */
    protected static String backtickIdentifier(String identifier) {
        return "`" + (identifier == null ? "" : identifier.replace("`", "``")) + "`";
    }

    private static String unquotePreviewIdentifier(String value) {
        String trimmed = value.trim();
        if (trimmed.length() < 2) {
            return trimmed;
        }
        char first = trimmed.charAt(0);
        char last = trimmed.charAt(trimmed.length() - 1);
        if ((first == '"' && last == '"') || (first == '`' && last == '`') || (first == '[' && last == ']')) {
            return trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    // ------------------------------------------------------------------ JDBC 标准能力

    /**
     * 打开与该数据源的物理连接。默认使用连接池；需要额外初始化（Quack / DuckLake）的子类覆写。
     */
    public Connection openConnection(DatasourceInfo info) throws SQLException {
        return ConnectionPoolManager.getConnection(info);
    }

    // ------------------------------------------------------------------ 连接池配置（数据库特定）

    /**
     * 解析用于建立连接池的 JDBC URL。默认原样返回；需要转换的子类覆写
     * （如 Quack 复用 DuckDB 驱动、DuckLake 生成本地挂载文件）。
     */
    public String resolveJdbcUrl(String url) {
        return url;
    }

    /**
     * 建立连接是否使用账号密码。默认使用；本地 DuckDB / DuckLake 等无账号数据的类型覆写为 {@code false}，
     * 避免以不同 user 配置打开同一 DuckDB 文件导致 {@code different configuration} 错误。
     */
    public boolean requiresCredentials() {
        return true;
    }

    /**
     * 连接池底层数据源的驱动属性（数据库特定性能参数）。默认无。
     */
    public Map<String, String> dataSourceProperties() {
        return Collections.emptyMap();
    }

    /**
     * 驱动类名（按版本）。默认取 {@link #descriptor()} 声明，驱动类名不随版本变化。
     */
    public String driverClassName(String version) {
        return descriptor().getDriverClassName();
    }

    /**
     * 驱动 jar 所在目录。默认按 {@link #descriptor()} 声明的类型直接计算
     * （{@code drivers/<type>/default}），不再依赖 {@link DBType} 是否登记。
     * 返回 {@code null} 表示无需自定义类加载。
     */
    public File driverDirectory(String version) {
        String type = descriptor().getType();
        return type == null || type.isBlank() ? null : DriverStore.getDriverDir(type);
    }

    /**
     * 由 {@link #descriptor()} 的类型标识解析对应的 {@link DBType}，未登记时返回 {@code null}。
     */
    protected DBType resolveDbType() {
        return DBType.fromString(descriptor().getType());
    }

    /**
     * 连通性测试查询。默认 {@code SELECT 1}；Oracle 等需覆写。
     */
    public String getTestQuery() {
        return "SELECT 1";
    }

    /**
     * 执行前对语句做数据源方言准备。
     *
     * <p>默认原样返回；需要远端执行包装等特殊处理的数据源由对应 Provider 覆写，
     * 调用方无需感知具体是哪种数据库。
     */
    public String prepareStatement(Connection conn, String sql) {
        return sql;
    }

    /**
     * 给查询 SQL 追加行数限制，用于调试模式采样，避免从源库读取全量数据。
     *
     * <p>默认使用通用的 {@code LIMIT n} 语法；不支持该语法的数据库由对应 Provider 覆写
     * （如 Oracle 使用 {@code ROWNUM}，SQL Server / HANA 使用 {@code TOP}）。</p>
     *
     * @param sql   原始查询
     * @param limit 最大返回行数，{@code <= 0} 时原样返回
     * @return 追加行数限制后的查询
     */
    public String applyRowLimit(String sql, int limit) {
        if (sql == null || limit <= 0) {
            return sql;
        }
        return sql + " LIMIT " + limit;
    }

    /**
     * 使用 {@code SELECT TOP n * FROM (sql) t} 包装查询以限制行数。
     */
    protected String wrapWithTopRowLimit(String sql, int limit) {
        if (sql == null || limit <= 0) {
            return sql;
        }
        return "SELECT TOP " + limit + " * FROM (" + sql + ") t";
    }

    /**
     * 使用 Oracle 的 {@code ROWNUM} 包装查询以限制行数。
     */
    protected String wrapWithRownumRowLimit(String sql, int limit) {
        if (sql == null || limit <= 0) {
            return sql;
        }
        return "SELECT * FROM (" + sql + ") t WHERE ROWNUM <= " + limit;
    }

    /**
     * 列出 catalog。默认无 catalog 概念，返回空列表；DuckDB 等支持挂载库的数据源可覆写。
     */
    public List<String> getCatalogs(Connection conn) throws SQLException {
        return Collections.emptyList();
    }

    /**
     * 列出 schema。默认读取标准 {@code DatabaseMetaData.getSchemas()}。
     */
    public List<String> getSchemas(Connection conn) throws SQLException {
        return JdbcMetadata.readSchemas(conn);
    }

    /**
     * 列出指定 catalog 下的 schema。默认忽略 catalog。
     */
    public List<String> getSchemas(Connection conn, String catalog) throws SQLException {
        return getSchemas(conn);
    }

    /**
     * 列出表。默认以 schema 作为 schema 参数读取普通表和视图。
     */
    public List<TableMeta> getTables(Connection conn, String schema, Integer limit, String search) throws SQLException {
        return JdbcMetadata.readTableList(conn, null, schema, new String[] { "TABLE", "VIEW" }, limit, search, false);
    }

    /**
     * 列出指定 catalog + schema 下的表。默认忽略 catalog。
     */
    public List<TableMeta> getTables(Connection conn, String catalog, String schema, Integer limit, String search) throws SQLException {
        return getTables(conn, schema, limit, search);
    }

    /**
     * 列出指定 schema 下包含指定字段名的表（字段名忽略大小写）。
     *
     * <p>默认基于标准 JDBC 元数据实现；库表数量较大的数据源可覆写为一次系统表查询，
     * 避免逐表读取字段元数据。</p>
     */
    public List<String> getTableNamesWithColumn(Connection conn, String schema, String columnName) throws SQLException {
        return JdbcMetadata.readTableNamesWithColumn(conn, null, schema, columnName);
    }

    /**
     * 读取表结构。默认以 {@code (schema, null, table)} 组合读取。
     */
    public TableMeta getTableMeta(Connection conn, String schema, String table) throws SQLException {
        TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, schema, null, table);
        tableMeta.setDbType(typeName());
        return tableMeta;
    }

    /**
     * 读取指定 catalog 下的表结构。默认忽略 catalog。
     */
    public TableMeta getTableMeta(Connection conn, String catalog, String schema, String table) throws SQLException {
        return getTableMeta(conn, schema, table);
    }

    /**
     * 同步/迁移前按源库特有能力补充表元数据。
     *
     * <p>默认不处理；需要按数据内容推断字段长度的数据源可覆写（例如 DuckDB 的无界 VARCHAR）。</p>
     */
    public void enrichTableMetaForSync(Connection conn, String schema, String table, TableMeta tableMeta)
        throws SQLException {}

    /**
     * 读取表详细信息（结构 + 注释 + 索引）。默认以 {@code (schema, null, table)} 组合读取。
     */
    public TableMeta getTableDetail(Connection conn, String schema, String table) throws SQLException {
        TableMeta tableMeta = JdbcMetadata.readTableMeta(conn, schema, null, table);
        tableMeta.setDbType(typeName());
        tableMeta.setCatalog(schema);
        tableMeta.setComment(JdbcMetadata.getTableComment(conn, schema, null, table));
        tableMeta.setIndexes(JdbcMetadata.getTableIndexes(conn, schema, null, table));
        return tableMeta;
    }

    /**
     * 读取指定 catalog 下表的详细信息。默认忽略 catalog。
     */
    public TableMeta getTableDetail(Connection conn, String catalog, String schema, String table) throws SQLException {
        return getTableDetail(conn, schema, table);
    }

    /**
     * 读取表注释。默认委托 {@link JdbcMetadata}；需要按连接当前 catalog 补全
     * 元数据查询条件的数据源（如 Trino）可覆写。
     */
    public String getTableComment(Connection conn, String catalog, String schema, String table) {
        return JdbcMetadata.getTableComment(conn, catalog, schema, table);
    }

    /**
     * 获取表健康信息。默认不支持，支持 Iceberg 等表格式的数据源可覆写。
     */
    public Map<String, Object> getTableHealth(Connection conn, String catalog, String schema, String table)
        throws SQLException {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("supported", false);
        result.put("message", "当前数据源不支持表健康监控");
        return result;
    }

    /**
     * 获取表可用的运维操作。默认不支持。
     */
    public List<Map<String, Object>> getTableMaintenanceActions(
        Connection conn,
        String catalog,
        String schema,
        String table
    ) throws SQLException {
        return List.of();
    }

    /**
     * 执行表运维操作。默认不支持。
     */
    public Map<String, Object> executeTableMaintenance(
        Connection conn,
        String catalog,
        String schema,
        String table,
        String action,
        Map<String, Object> params
    ) throws SQLException {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("message", "当前数据源不支持表运维操作");
        return result;
    }

    /**
     * 获取 Catalog 级运维操作。默认不支持。
     */
    public List<Map<String, Object>> getCatalogMaintenanceActions(Connection conn) throws SQLException {
        return List.of();
    }

    /**
     * 执行 Catalog 级运维操作。默认不支持。
     */
    public Map<String, Object> executeCatalogMaintenance(
        Connection conn,
        String action,
        Map<String, Object> params
    ) throws SQLException {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("message", "当前数据源不支持 Catalog 级运维操作");
        return result;
    }

    /**
     * 判断表是否存在。默认以 {@code (schema, null, table)} 组合查询。
     */
    public boolean tableExists(Connection conn, String schema, String table) throws SQLException {
        return tableExists(conn, schema, null, table);
    }

    /**
     * 以指定 catalog/schema 组合判断表是否存在，统一复用 {@link DBUtils#tableExists(Connection, String, String, String)}
     * 的精确匹配实现。
     */
    protected static boolean tableExists(Connection conn, String catalog, String schema, String table) {
        return DBUtils.tableExists(conn, catalog, schema, table);
    }

    /**
     * 基于声明式 JDBC URL 模板解析主机、端口、库名。
     *
     * <p>例如模板 {@code jdbc:example://{host}:{port}/{database}} 可直接解析
     * {@code jdbc:example://db.example.com:1234/demo}。复杂 URL（Oracle SID、SQL Server
     * {@code databaseName}、多级 catalog/schema）由具体 Provider 覆写。</p>
     */
    @Override
    public DatasourceInfo parseConnectionUrl(DatasourceInfo info) {
        if (info == null || info.getUrl() == null || info.getUrl().isBlank()) {
            return null;
        }
        String template = descriptor().getJdbcUrlTemplate();
        if (template == null || template.isBlank()) {
            return null;
        }
        int queryIndex = template.indexOf('?');
        String baseTemplate = queryIndex < 0 ? template : template.substring(0, queryIndex);
        if (
            !baseTemplate.contains("{host}") &&
            !baseTemplate.contains("{file}") &&
            !baseTemplate.contains("{database}")
        ) {
            return null;
        }
        List<String> placeholders = new ArrayList<>();
        Matcher matcher = compileUrlTemplate(baseTemplate, placeholders).matcher(info.getUrl());
        if (!matcher.find()) {
            return null;
        }
        DatasourceInfo parsed = copyConnectionInfo(info);
        for (int i = 0; i < placeholders.size(); i++) {
            String value = matcher.group(i + 1);
            if (value == null || value.isBlank()) {
                continue;
            }
            switch (placeholders.get(i)) {
                case "host" -> parsed.setHostname(value);
                case "port" -> parsed.setPort(value);
                case "database", "file" -> parsed.setDatabase(value);
                default -> {
                    // 未知占位符不处理
                }
            }
        }
        return parsed;
    }

    private static DatasourceInfo copyConnectionInfo(DatasourceInfo info) {
        DatasourceInfo copy = new DatasourceInfo();
        copy.setType(info.getType());
        copy.setVersion(info.getVersion());
        copy.setUrl(info.getUrl());
        copy.setUsername(info.getUsername());
        copy.setPassword(info.getPassword());
        copy.setExtraParams(info.getExtraParams());
        copy.setDbschema(info.getDbschema());
        return copy;
    }

    /**
     * 把 {@code {host}} / {@code {port}} / {@code {database}} / {@code {file}} 模板编译为正则，
     * 并记录占位符顺序，便于按捕获组回填。
     */
    private static Pattern compileUrlTemplate(String template, List<String> placeholders) {
        StringBuilder regex = new StringBuilder("^");
        Matcher placeholderMatcher = Pattern.compile("\\{(host|port|database|file)\\}").matcher(template);
        boolean network = template.contains("://");
        int last = 0;
        while (placeholderMatcher.find()) {
            regex.append(Pattern.quote(template.substring(last, placeholderMatcher.start())));
            String name = placeholderMatcher.group(1);
            placeholders.add(name);
            switch (name) {
                case "host" -> regex.append("([^:/?;]+)");
                case "port" -> regex.append("(\\d+)");
                case "database" -> regex.append(network ? "([^?/;]+)" : "(.+)");
                case "file" -> regex.append("(.+)");
                default -> regex.append("(.+?)");
            }
            last = placeholderMatcher.end();
        }
        regex.append(Pattern.quote(template.substring(last)));
        // 允许模板未声明的 JDBC 连接参数（;key=value 或 ?key=value）
        regex.append("(?:[?;].*)?$");
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE);
    }

    /**
     * 由 {@link DBType} 元数据构建类型描述，供内置 JDBC Provider 复用。
     */
    public static DataSourceTypeDescriptor descriptorOf(DBType dbType) {
        Map<String, String> driverJars = new LinkedHashMap<>();
        for (String version : dbType.getSupportedVersions()) {
            String jar = dbType.getDriverJarForVersion(version);
            if (jar != null) {
                driverJars.put(version, jar);
            }
        }
        return new DataSourceTypeDescriptor()
            .setType(dbType.name())
            .setDisplayName(dbType.getDisplayName())
            .setJdbc(true)
            .setSupportedVersions(dbType.getSupportedVersions())
            .setDriverClassName(dbType.getDriverClassName())
            .setJdbcUrlTemplate(dbType.getJdbcUrlTemplate())
            .setDriverPreinstalled(dbType.isDriverPreinstalled())
            .setDriverJars(driverJars);
    }

    /**
     * 由 JDBC URL 模板推导前缀：取前两个冒号，如 {@code jdbc:mysql://... -> jdbc:mysql:}、{@code ducklake:... -> ducklake:}。
     */
    public static String deriveUrlPrefix(String jdbcUrlTemplate) {
        if (jdbcUrlTemplate == null) {
            return null;
        }
        int first = jdbcUrlTemplate.indexOf(':');
        if (first < 0) {
            return null;
        }
        int second = jdbcUrlTemplate.indexOf(':', first + 1);
        return second < 0 ? jdbcUrlTemplate.substring(0, first + 1) : jdbcUrlTemplate.substring(0, second + 1);
    }
}
