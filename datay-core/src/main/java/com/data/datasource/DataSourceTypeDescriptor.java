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

    /** 类型分类，例如 relational / analytical / lakehouse / timeseries / document。 */
    private String category;

    /** 厂商或来源，例如 MySQL、Snowflake、DataY。 */
    private String vendor;

    /** 图标标识或 classpath 资源路径，供前端类型选择器使用。 */
    private String icon;

    /** 企业 License 特性码；社区连接器为空。 */
    private String licenseFeature;

    /** 文档链接。 */
    private String docsUrl;

    /** 连接器能力声明，例如 cdc / ddl / transaction / stream / batch / query。 */
    private Map<String, Object> capabilities = new LinkedHashMap<>();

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

    public String getCategory() {
        return category;
    }

    public DataSourceTypeDescriptor setCategory(String category) {
        this.category = category;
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

    public List<DataSourceFormField> getFormFields() {
        return formFields;
    }

    public DataSourceTypeDescriptor setFormFields(List<DataSourceFormField> formFields) {
        this.formFields = formFields == null ? new ArrayList<>() : formFields;
        return this;
    }
}
