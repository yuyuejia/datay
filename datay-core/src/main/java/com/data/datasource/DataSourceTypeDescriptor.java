package com.data.datasource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据源类型描述元数据。
 *
 * <p>由各 {@link DataSourceProvider} 声明，供注册表与前端数据源表单消费。
 * 非 JDBC 数据源（如 Elasticsearch）将 {@link #isJdbc()} 置为 {@code false}，
 * 驱动、JDBC URL 模板等字段留空。
 */
public class DataSourceTypeDescriptor {

    private String type;
    private String displayName;
    private boolean jdbc = true;
    private List<String> supportedVersions = new ArrayList<>();
    private String defaultPort;
    private String driverClassName;
    private String jdbcUrlTemplate;
    private boolean driverPreinstalled = true;

    /** 版本 -> 驱动 jar 文件名；未预置驱动的类型可借此提示用户上传对应版本。 */
    private Map<String, String> driverJars = new LinkedHashMap<>();

    /** 类型分类，例如 relational / analytical / lakehouse / timeseries / document。 */
    private String category;

    /** 类型分类列表；一个数据源可同时属于多个分类，优先于 {@link #category}。 */
    private List<String> categories = new ArrayList<>();

    /** 厂商或来源，例如 MySQL、Snowflake、DataY。 */
    private String vendor;

    /** 图标标识或 classpath 资源路径，供前端类型选择器使用。 */
    private String icon;

    /**
     * SQL 编辑器方言，取值见前端 {@code SqlEditorDialect}：
     * {@code mysql / mariadb / postgresql / duckdb / transactsql / plsql / sql}。
     */
    private String sqlDialect;

    /**
     * SQL 格式化方言（sql-formatter language），例如 {@code mysql / clickhouse / postgresql}。
     * 为空时前端按 {@link #sqlDialect} 推导。
     */
    private String sqlFormatterDialect;

    /** 企业 License 特性码；社区连接器为空。 */
    private String licenseFeature;

    /** 文档链接。 */
    private String docsUrl;

    /** 连接器能力声明，例如 cdc / ddl / transaction / stream / batch / query。 */
    private Map<String, Object> capabilities = new LinkedHashMap<>();

    /** 前端表单/展示扩展配置（network/credentials/schemaEnabled 等），避免前端为每个类型写分支。 */
    private Map<String, Object> ui = new LinkedHashMap<>();

    /** 声明式表单字段；复杂连接器可以留空并由前端扩展提供表单。 */
    private List<DataSourceFormField> formFields = new ArrayList<>();

    public String getType() {
        return type;
    }

    public DataSourceTypeDescriptor setType(String type) {
        this.type = type;
        return this;
    }

    public String getDisplayName() {
        return displayName;
    }

    public DataSourceTypeDescriptor setDisplayName(String displayName) {
        this.displayName = displayName;
        return this;
    }

    public boolean isJdbc() {
        return jdbc;
    }

    public DataSourceTypeDescriptor setJdbc(boolean jdbc) {
        this.jdbc = jdbc;
        return this;
    }

    public List<String> getSupportedVersions() {
        return supportedVersions;
    }

    public DataSourceTypeDescriptor setSupportedVersions(List<String> supportedVersions) {
        this.supportedVersions = supportedVersions == null ? new ArrayList<>() : supportedVersions;
        return this;
    }

    public String getDefaultPort() {
        return defaultPort;
    }

    public DataSourceTypeDescriptor setDefaultPort(String defaultPort) {
        this.defaultPort = defaultPort;
        return this;
    }

    public String getDriverClassName() {
        return driverClassName;
    }

    public DataSourceTypeDescriptor setDriverClassName(String driverClassName) {
        this.driverClassName = driverClassName;
        return this;
    }

    public String getJdbcUrlTemplate() {
        return jdbcUrlTemplate;
    }

    public DataSourceTypeDescriptor setJdbcUrlTemplate(String jdbcUrlTemplate) {
        this.jdbcUrlTemplate = jdbcUrlTemplate;
        return this;
    }

    public boolean isDriverPreinstalled() {
        return driverPreinstalled;
    }

    public DataSourceTypeDescriptor setDriverPreinstalled(boolean driverPreinstalled) {
        this.driverPreinstalled = driverPreinstalled;
        return this;
    }

    public Map<String, String> getDriverJars() {
        return driverJars;
    }

    public DataSourceTypeDescriptor setDriverJars(Map<String, String> driverJars) {
        this.driverJars = driverJars == null ? new LinkedHashMap<>() : driverJars;
        return this;
    }

    public String getCategory() {
        return category;
    }

    public DataSourceTypeDescriptor setCategory(String category) {
        this.category = category;
        return this;
    }

    public List<String> getCategories() {
        return categories;
    }

    public DataSourceTypeDescriptor setCategories(List<String> categories) {
        this.categories = categories == null ? new ArrayList<>() : categories;
        return this;
    }

    public String getVendor() {
        return vendor;
    }

    public DataSourceTypeDescriptor setVendor(String vendor) {
        this.vendor = vendor;
        return this;
    }

    public String getIcon() {
        return icon;
    }

    public DataSourceTypeDescriptor setIcon(String icon) {
        this.icon = icon;
        return this;
    }

    public String getSqlDialect() {
        return sqlDialect;
    }

    public DataSourceTypeDescriptor setSqlDialect(String sqlDialect) {
        this.sqlDialect = sqlDialect;
        return this;
    }

    public String getSqlFormatterDialect() {
        return sqlFormatterDialect;
    }

    public DataSourceTypeDescriptor setSqlFormatterDialect(String sqlFormatterDialect) {
        this.sqlFormatterDialect = sqlFormatterDialect;
        return this;
    }

    public String getLicenseFeature() {
        return licenseFeature;
    }

    public DataSourceTypeDescriptor setLicenseFeature(String licenseFeature) {
        this.licenseFeature = licenseFeature;
        return this;
    }

    public String getDocsUrl() {
        return docsUrl;
    }

    public DataSourceTypeDescriptor setDocsUrl(String docsUrl) {
        this.docsUrl = docsUrl;
        return this;
    }

    public Map<String, Object> getCapabilities() {
        return capabilities;
    }

    public DataSourceTypeDescriptor setCapabilities(Map<String, Object> capabilities) {
        this.capabilities = capabilities == null ? new LinkedHashMap<>() : capabilities;
        return this;
    }

    public Map<String, Object> getUi() {
        return ui;
    }

    public DataSourceTypeDescriptor setUi(Map<String, Object> ui) {
        this.ui = ui == null ? new LinkedHashMap<>() : ui;
        return this;
    }

    public List<DataSourceFormField> getFormFields() {
        return formFields;
    }

    public DataSourceTypeDescriptor setFormFields(List<DataSourceFormField> formFields) {
        this.formFields = formFields == null ? new ArrayList<>() : formFields;
        return this;
    }

    /**
     * 默认版本：取声明版本列表的最后一项（与 {@link com.data.metadata.DBType} 保持一致），
     * 无版本声明时返回 {@code default}。
     */
    public String getDefaultVersion() {
        return supportedVersions.isEmpty() ? "default" : supportedVersions.get(supportedVersions.size() - 1);
    }

    /**
     * 将 {@code default} / 空值解析为具体默认版本。
     */
    public String resolveVersion(String version) {
        return version == null || version.isBlank() || "default".equalsIgnoreCase(version)
            ? getDefaultVersion()
            : version;
    }

    public boolean isVersionSupported(String version) {
        return supportedVersions.contains(version);
    }

    /**
     * 按版本查找驱动 jar 文件名；未配置时返回 {@code null}，由调用方回退到通用提示。
     */
    public String getDriverJarForVersion(String version) {
        if (driverJars.isEmpty()) {
            return null;
        }
        String resolved = resolveVersion(version);
        return driverJars.getOrDefault(resolved, driverJars.get(getDefaultVersion()));
    }
}
