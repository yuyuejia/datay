package com.data.datafusion.service.materialize;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 物化配置归一化的小工具，供各方言提供者复用。
 */
final class MaterializeOptionsSupport {

    private MaterializeOptionsSupport() {}

    static Map<String, String> trim(Map<String, String> options) {
        Map<String, String> normalized = new LinkedHashMap<>();
        if (options == null || options.isEmpty()) {
            return normalized;
        }
        for (Map.Entry<String, String> entry : options.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().trim().isEmpty()) {
                continue;
            }
            normalized.put(entry.getKey(), entry.getValue().trim());
        }
        return normalized;
    }

    static void enumValue(Map<String, String> options, String key, String label, String... allowed) {
        String value = options.get(key);
        if (value == null) {
            return;
        }
        String upper = value.toUpperCase(Locale.ROOT);
        for (String item : allowed) {
            if (item.equals(upper)) {
                options.put(key, upper);
                return;
            }
        }
        throw new IllegalArgumentException(label + "仅支持 " + String.join(" / ", allowed) + "，当前值：" + value);
    }

    static void booleanValue(Map<String, String> options, String key, String label) {
        String value = options.get(key);
        if (value == null) {
            return;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (!"true".equals(lower) && !"false".equals(lower)) {
            throw new IllegalArgumentException(label + "仅支持 true / false，当前值：" + value);
        }
        options.put(key, lower);
    }

    static void intValue(Map<String, String> options, String key, String label, int min, int max) {
        String value = options.get(key);
        if (value == null) {
            return;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + "必须为整数，当前值：" + value);
        }
        if (parsed < min || parsed > max) {
            throw new IllegalArgumentException(label + "范围为 " + min + "-" + max + "，当前值：" + parsed);
        }
    }

    static void rejectSqlSeparators(String label, String value) {
        if (value != null && (value.contains(";") || value.contains("--") || value.contains("/*"))) {
            throw new IllegalArgumentException(label + "不能包含 SQL 分隔符或注释：" + value);
        }
    }

    static List<String> csv(String raw) {
        List<String> values = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return values;
        }
        for (String item : raw.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                values.add(trimmed);
            }
        }
        return values;
    }
}
