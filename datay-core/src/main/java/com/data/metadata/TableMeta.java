package com.data.metadata;

import com.data.metadata.ColumnMeta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

public class TableMeta {

    private String dbType;
    private String catalog;
    private String schema;
    private String table;
    private String tableType;
    private String comment;
    private List<ColumnMeta> columns;
    private List<IndexMeta> indexes = new ArrayList<>();

    /**
     * 是否按调用方给定的名称原样引用标识符（加方言引号）。
     *
     * <p>数据迁移任务会先按命名策略转换表名/字段名，再设置该标记，避免转换器继续
     * 强制大小写或输出未加引号的标识符。</p>
     */
    private boolean quoteIdentifiers;

    /**
     * 目标数据库方言的建表参数，例如 Doris 的表模型、分桶方式、副本数等。
     *
     * <p>键名由各方言自行约定（如 {@code doris.buckets}），未识别的键会被忽略，
     * 因此同一份元数据可以安全地交给不同方言生成 DDL。</p>
     */
    private Map<String, String> options = new LinkedHashMap<>();

    public TableMeta() {
        columns = new ArrayList<>();
    }

    public TableMeta(String table, List<ColumnMeta> columns) {
        this.table = table;
        this.columns = columns;
    }

    public TableMeta(String schema, String table) {
        this.schema = schema;
        this.table = table;
    }

    public TableMeta(String table) {
        this.table = table;
        columns = new LinkedList<>();
    }

    public List<ColumnMeta> columns() {
        return columns;
    }

    public String getTable() {
        return table;
    }

    public void setTable(String table) {
        this.table = table;
    }

    /**
     * JDBC 元数据中的表类型，如 {@code TABLE}、{@code BASE TABLE}、{@code VIEW}。
     */
    public String getTableType() {
        return tableType;
    }

    public void setTableType(String tableType) {
        this.tableType = tableType;
    }

    public String getDbType() {
        return dbType;
    }

    public void setDbType(String dbType) {
        this.dbType = dbType;
    }

    public String getSchema() {
        return schema;
    }

    public void setSchema(String schema) {
        this.schema = schema;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }

    public void addColumn(ColumnMeta columnMeta) {
        columns.add(columnMeta);
    }

    public void setColumns(List<ColumnMeta> columns) {
        this.columns = columns;
    }

    public List<IndexMeta> getIndexes() {
        return indexes;
    }

    public void setIndexes(List<IndexMeta> indexes) {
        this.indexes = indexes;
    }

    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("TableMeta{\n");
        sb.append("  table='").append(getTable()).append("'\n");
        sb.append("  columns=[\n");
        for (ColumnMeta col : columns()) {
            sb
                .append("    {name='")
                .append(col.getName())
                .append("', type='")
                .append(col.getType())
                .append("', length=")
                .append(col.getLength())
                .append(", precision=")
                .append(col.getPrecision())
                .append(", scale=")
                .append(col.getScale())
                .append(", defaultValue=")
                .append(col.getDefaultValue())
                .append("},\n");
        }
        sb.append("  ]\n}");
        return sb.toString();
    }

    public String getCatalog() {
        return catalog;
    }

    public void setCatalog(String catalog) {
        this.catalog = catalog;
    }

    public Map<String, String> getOptions() {
        return options;
    }

    public void setOptions(Map<String, String> options) {
        this.options = options != null ? options : new LinkedHashMap<>();
    }

    public void putOption(String key, String value) {
        if (key == null || key.isBlank()) {
            return;
        }
        if (options == null) {
            options = new LinkedHashMap<>();
        }
        options.put(key, value);
    }

    /**
     * 是否按调用方给定的名称原样引用标识符。默认 {@code false}，保持历史建表行为。
     */
    public boolean isQuoteIdentifiers() {
        return quoteIdentifiers;
    }

    public void setQuoteIdentifiers(boolean quoteIdentifiers) {
        this.quoteIdentifiers = quoteIdentifiers;
    }
}
