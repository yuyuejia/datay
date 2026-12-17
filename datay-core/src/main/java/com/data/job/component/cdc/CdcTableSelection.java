package com.data.job.component.cdc;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * CDC 表选择配置的解析与匹配工具。
 *
 * <p>兼容前端多选组件输出的逗号分隔字符串、字符串数组，以及
 * {@code [{table: "..."}]} / {@code [{tableName: "..."}]} 形式的对象数组；
 * 表名匹配不区分大小写，并兼容 {@code SCHEMA.TABLE}、双引号和反引号写法。</p>
 */
final class CdcTableSelection {

    private CdcTableSelection() {}

    /**
     * 解析表选择配置为去重后的表名列表（保留首次出现的写法）。
     */
    static List<String> parseTableNames(Object value) {
        List<String> names = new ArrayList<>();
        if (value == null) {
            return names;
        }
        Set<String> seen = new LinkedHashSet<>();
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                addTableName(names, seen, extractTableName(item));
            }
        } else if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                addTableName(names, seen, extractTableName(Array.get(value, i)));
            }
        } else {
            for (String part : value.toString().split(",")) {
                addTableName(names, seen, part);
            }
        }
        return names;
    }

    /**
     * 归一化表名集合（大写、去重），空集合返回 {@code null}。
     */
    static Set<String> normalize(Collection<String> tableNames) {
        if (tableNames == null || tableNames.isEmpty()) {
            return null;
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String name : tableNames) {
            if (name == null || name.trim().isEmpty()) {
                continue;
            }
            normalized.add(name.trim().toUpperCase(Locale.ROOT));
        }
        return normalized.isEmpty() ? null : normalized;
    }

    /**
     * 判断表名是否在归一化后的显式表集合中。
     */
    static boolean contains(Set<String> normalizedNames, String table) {
        if (normalizedNames == null || normalizedNames.isEmpty() || table == null || table.trim().isEmpty()) {
            return false;
        }
        return normalizedNames.contains(table.trim().toUpperCase(Locale.ROOT));
    }

    private static String extractTableName(Object item) {
        if (item == null) {
            return null;
        }
        if (item instanceof Map<?, ?> map) {
            for (String key : new String[] { "table", "tableName", "name", "srcTableName" }) {
                Object value = map.get(key);
                if (value != null && !value.toString().trim().isEmpty()) {
                    return value.toString();
                }
            }
            return null;
        }
        return item.toString();
    }

    private static void addTableName(List<String> names, Set<String> seen, String raw) {
        if (raw == null) {
            return;
        }
        String name = raw.trim();
        if (name.isEmpty()) {
            return;
        }
        // 兼容 SCHEMA.TABLE 与带双引号/反引号的写法，最终只保留表名
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            name = name.substring(dot + 1).trim();
        }
        if (name.length() >= 2 && isQuoted(name)) {
            name = name.substring(1, name.length() - 1).trim();
        }
        if (name.isEmpty()) {
            return;
        }
        if (seen.add(name.toUpperCase(Locale.ROOT))) {
            names.add(name);
        }
    }

    private static boolean isQuoted(String name) {
        char first = name.charAt(0);
        char last = name.charAt(name.length() - 1);
        return (first == '"' && last == '"') || (first == '`' && last == '`');
    }
}
