package com.data.datasource;

/**
 * 数据源声明式表单字段。
 *
 * <p>简单连接器可以通过该结构把表单元数据下发给前端，无需企业 UI 编写专属组件；
 * 复杂连接器仍可通过前端扩展注册自定义表单片段。</p>
 */
public class DataSourceFormField {

    private String key;
    private String label;
    private String type;
    private boolean required;
    private String placeholder;
    private String defaultValue;
    private String description;

    public String getKey() {
        return key;
    }

    public DataSourceFormField setKey(String key) {
        this.key = key;
        return this;
    }

    public String getLabel() {
        return label;
    }

    public DataSourceFormField setLabel(String label) {
        this.label = label;
        return this;
    }

    public String getType() {
        return type;
    }

    public DataSourceFormField setType(String type) {
        this.type = type;
        return this;
    }

    public boolean isRequired() {
        return required;
    }

    public DataSourceFormField setRequired(boolean required) {
        this.required = required;
        return this;
    }

    public String getPlaceholder() {
        return placeholder;
    }

    public DataSourceFormField setPlaceholder(String placeholder) {
        this.placeholder = placeholder;
        return this;
    }

    public String getDefaultValue() {
        return defaultValue;
    }

    public DataSourceFormField setDefaultValue(String defaultValue) {
        this.defaultValue = defaultValue;
        return this;
    }

    public String getDescription() {
        return description;
    }

    public DataSourceFormField setDescription(String description) {
        this.description = description;
        return this;
    }
}
