package com.data.metadata;

public class ColumnMeta {

    private String name;
    private String comment;
    private String type;
    private int length;

    private String defaultValue;
    private boolean nullable = true;

    private int precision;
    private int scale;

    /**
     * 源库原始类型定义，例如 MySQL 的 {@code enum('a','b')} / {@code set('x','y')}。
     * 用于 CDC 解析 Binlog 中的枚举下标、集合位图，其它场景可为空。
     */
    private String typeDefinition;

    /** 源库默认值的原始 SQL 表达式（如 MySQL SHOW CREATE TABLE 中的 DEFAULT 子句）。 */
    private String defaultDefinition;

    private boolean isPrimaryKey;

    /** 是否为自增列（MySQL 的 AUTO_INCREMENT）。 */
    private boolean autoIncrement;

    /** 源库列扩展属性，如 MySQL 的 {@code DEFAULT_GENERATED on update CURRENT_TIMESTAMP(6)}。 */
    private String extra;

    /** MySQL 字符列的字符集（information_schema.COLUMNS.CHARACTER_SET_NAME）。 */
    private String characterSet;

    /** MySQL 字符列的排序规则（information_schema.COLUMNS.COLLATION_NAME）。 */
    private String collation;

    public void setPrimaryKey(boolean isPrimaryKey) {
        this.isPrimaryKey = isPrimaryKey;
    }

    public boolean isPrimaryKey() {
        return isPrimaryKey;
    }

    public boolean isAutoIncrement() {
        return autoIncrement;
    }

    public void setAutoIncrement(boolean autoIncrement) {
        this.autoIncrement = autoIncrement;
    }

    public String getExtra() {
        return extra;
    }

    public void setExtra(String extra) {
        this.extra = extra;
    }

    public String getCharacterSet() {
        return characterSet;
    }

    public void setCharacterSet(String characterSet) {
        this.characterSet = characterSet;
    }

    public String getCollation() {
        return collation;
    }

    public void setCollation(String collation) {
        this.collation = collation;
    }

    public String getTypeDefinition() {
        return typeDefinition;
    }

    public void setTypeDefinition(String typeDefinition) {
        this.typeDefinition = typeDefinition;
    }

    public String getDefaultDefinition() {
        return defaultDefinition;
    }

    public void setDefaultDefinition(String defaultDefinition) {
        this.defaultDefinition = defaultDefinition;
    }

    public ColumnMeta(String name, String type, int length, int precision, int scale) {
        this.name = name;
        this.type = type;
        this.length = length;
        this.precision = precision;
        this.scale = scale;
    }

    public ColumnMeta(String id, String type) {
        this.name = id;
        this.type = type;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }

    public int getLength() {
        return length;
    }

    public void setLength(int length) {
        this.length = length;
    }

    public int getPrecision() {
        return precision;
    }

    public void setPrecision(int precision) {
        this.precision = precision;
    }

    public int getScale() {
        return scale;
    }

    public void setScale(int scale) {
        this.scale = scale;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public boolean isNullable() {
        return nullable;
    }

    public void setNullable(boolean nullable) {
        this.nullable = nullable;
    }

    public void setDefaultValue(String defaultValue) {
        this.defaultValue = defaultValue;
    }

    public String getDefaultValue() {
        return defaultValue;
    }
}
