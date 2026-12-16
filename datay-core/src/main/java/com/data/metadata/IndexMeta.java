package com.data.metadata;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 表索引元数据。
 */
public class IndexMeta {

    private String name;
    private List<String> columns = new ArrayList<>();
    private boolean unique;
    private String type;
    /** 索引列前缀长度（MySQL 前缀索引），key 为列名，未设置表示整列。 */
    private Map<String, Integer> columnPrefixes = new LinkedHashMap<>();

    public IndexMeta() {}

    public IndexMeta(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<String> getColumns() {
        return columns;
    }

    public void setColumns(List<String> columns) {
        this.columns = columns;
    }

    public void addColumn(String column) {
        if (column != null) {
            this.columns.add(column);
        }
    }

    public void addColumn(String column, Integer prefixLength) {
        if (column != null) {
            this.columns.add(column);
            if (prefixLength != null && prefixLength > 0) {
                this.columnPrefixes.put(column, prefixLength);
            }
        }
    }

    public Map<String, Integer> getColumnPrefixes() {
        return columnPrefixes;
    }

    public void setColumnPrefixes(Map<String, Integer> columnPrefixes) {
        this.columnPrefixes = columnPrefixes == null ? new LinkedHashMap<>() : columnPrefixes;
    }

    public boolean isUnique() {
        return unique;
    }

    public void setUnique(boolean unique) {
        this.unique = unique;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }
}
