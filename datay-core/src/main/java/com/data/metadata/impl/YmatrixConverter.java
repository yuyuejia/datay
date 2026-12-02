package com.data.metadata.impl;

import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * YMatrix 方言转换器。
 *
 * <p>在 PostgreSQL 方言之上支持 YMatrix 的 MARS3 存储引擎、ORDER BY 排序键、
 * DISTRIBUTED 分布策略以及 MARS3 压缩参数。未配置任何选项时输出与 PostgreSQL 完全一致。</p>
 */
public class YmatrixConverter extends PostgresqlConverter {

    /** 存储引擎：留空为默认堆表，或 MARS3。 */
    public static final String OPTION_STORAGE_ENGINE = "ymatrix.storageEngine";
    /** 分布策略：HASH / RANDOM / REPLICATED。 */
    public static final String OPTION_DISTRIBUTION_POLICY = "ymatrix.distributionPolicy";
    /** HASH 分布的键列，逗号分隔。 */
    public static final String OPTION_DISTRIBUTION_COLUMNS = "ymatrix.distributionColumns";
    /** MARS3 排序键，逗号分隔。 */
    public static final String OPTION_ORDER_BY = "ymatrix.orderBy";
    /** 压缩算法：AUTO / NONE / ZSTD / ZLIB / LZ4 / RLE_TYPE / MXCUSTOM。 */
    public static final String OPTION_COMPRESSION_TYPE = "ymatrix.compressionType";
    /** 压缩级别。 */
    public static final String OPTION_COMPRESSION_LEVEL = "ymatrix.compressionLevel";
    /** 类型化编码优先级：1 压缩率优先，2 速度优先。 */
    public static final String OPTION_AUTO_MODE = "ymatrix.autoMode";
    /** 压缩阈值（元组数）。 */
    public static final String OPTION_COMPRESS_THRESHOLD = "ymatrix.compressThreshold";
    /** MXCUSTOM 编码链。 */
    public static final String OPTION_ENCODE_CHAIN = "ymatrix.encodeChain";
    /** MARS3 Unique Mode。 */
    public static final String OPTION_UNIQUE_MODE = "ymatrix.uniqueMode";
    /** MARS3 L0 RowStore Run 大小（MB）。 */
    public static final String OPTION_ROWSTORE_SIZE = "ymatrix.rowstoreSize";
    /** MARS3 数据加载模式。 */
    public static final String OPTION_PREFER_LOAD_MODE = "ymatrix.preferLoadMode";
    /** MARS3 Level 尺寸放大系数。 */
    public static final String OPTION_LEVEL_SIZE_AMPLIFIER = "ymatrix.levelSizeAmplifier";
    /** MARS3 分桶数。 */
    public static final String OPTION_NBUCKETS = "ymatrix.nbuckets";
    /** 额外 MARS3 参数，逗号分隔的 key=value。 */
    public static final String OPTION_EXTRA_MARS3_OPTIONS = "ymatrix.extraMars3Options";

    private static final String STORAGE_MARS3 = "MARS3";
    private static final Set<String> COMPRESSION_TYPES = Set.of(
        "AUTO",
        "NONE",
        "ZSTD",
        "ZLIB",
        "LZ4",
        "RLE_TYPE",
        "MXCUSTOM"
    );
    private static final Set<String> LOAD_MODES = Set.of("normal", "bulk", "single");
    private static final List<String> MARS3_ONLY_OPTIONS = List.of(
        OPTION_ORDER_BY,
        OPTION_COMPRESSION_TYPE,
        OPTION_COMPRESSION_LEVEL,
        OPTION_AUTO_MODE,
        OPTION_COMPRESS_THRESHOLD,
        OPTION_ENCODE_CHAIN,
        OPTION_UNIQUE_MODE,
        OPTION_ROWSTORE_SIZE,
        OPTION_PREFER_LOAD_MODE,
        OPTION_LEVEL_SIZE_AMPLIFIER,
        OPTION_NBUCKETS,
        OPTION_EXTRA_MARS3_OPTIONS
    );

    @Override
    protected String buildTableStorageClause(TableMeta table) {
        Map<String, String> options = table.getOptions() == null ? Collections.emptyMap() : table.getOptions();
        String engine = upper(option(options, OPTION_STORAGE_ENGINE));
        if (engine == null) {
            ensureNoMars3OnlyOptions(options);
            return null;
        }
        if (!STORAGE_MARS3.equals(engine)) {
            throw new IllegalArgumentException("YMatrix 存储引擎仅支持 MARS3，当前值：" + engine);
        }

        List<String> parameters = new ArrayList<>();
        String compressionType = upper(option(options, OPTION_COMPRESSION_TYPE));
        String compressionLevel = option(options, OPTION_COMPRESSION_LEVEL);
        String autoMode = option(options, OPTION_AUTO_MODE);
        String encodeChain = option(options, OPTION_ENCODE_CHAIN);
        if (compressionType == null) {
            if (compressionLevel != null) {
                throw new IllegalArgumentException("YMatrix 配置压缩级别前需要先选择压缩算法");
            }
            if (autoMode != null) {
                throw new IllegalArgumentException("YMatrix automode 仅在 compresstype=AUTO 时生效");
            }
            if (encodeChain != null) {
                throw new IllegalArgumentException("YMatrix encodechain 仅在 compresstype=MXCUSTOM 时生效");
            }
        } else {
            if (!COMPRESSION_TYPES.contains(compressionType)) {
                throw new IllegalArgumentException(
                    "YMatrix 压缩算法仅支持 " + String.join(" / ", COMPRESSION_TYPES) + "，当前值：" + compressionType
                );
            }
            parameters.add("compresstype=" + compressionType);
            if (compressionLevel != null) {
                parameters.add("compresslevel=" + validateCompressionLevel(compressionType, compressionLevel));
            }
            if (autoMode != null) {
                if (!"AUTO".equals(compressionType)) {
                    throw new IllegalArgumentException("YMatrix automode 仅在 compresstype=AUTO 时生效");
                }
                if (!"1".equals(autoMode) && !"2".equals(autoMode)) {
                    throw new IllegalArgumentException("YMatrix automode 仅支持 1 或 2，当前值：" + autoMode);
                }
                parameters.add("automode=" + autoMode);
            }
            if ("MXCUSTOM".equals(compressionType)) {
                if (encodeChain == null) {
                    throw new IllegalArgumentException("YMatrix compresstype=MXCUSTOM 时必须填写 encodechain");
                }
                parameters.add("encodechain=" + quoteOptionValue(encodeChain));
            } else if (encodeChain != null) {
                throw new IllegalArgumentException("YMatrix encodechain 仅在 compresstype=MXCUSTOM 时生效");
            }
        }

        addIfPresent(parameters, "compress_threshold", option(options, OPTION_COMPRESS_THRESHOLD));
        addBoolean(parameters, "uniquemode", option(options, OPTION_UNIQUE_MODE), "uniquemode");

        Map<String, String> mars3Options = new LinkedHashMap<>();
        putInt(mars3Options, "rowstore_size", option(options, OPTION_ROWSTORE_SIZE), 8, 4096, "rowstore_size");
        String loadMode = lower(option(options, OPTION_PREFER_LOAD_MODE));
        if (loadMode != null) {
            if (!LOAD_MODES.contains(loadMode)) {
                throw new IllegalArgumentException("YMatrix prefer_load_mode 仅支持 normal / bulk / single，当前值：" + loadMode);
            }
            mars3Options.put("prefer_load_mode", loadMode);
        }
        putInt(
            mars3Options,
            "level_size_amplifier",
            option(options, OPTION_LEVEL_SIZE_AMPLIFIER),
            1,
            1000,
            "level_size_amplifier"
        );
        putInt(mars3Options, "nbuckets", option(options, OPTION_NBUCKETS), 1, 128, "nbuckets");
        parseExtraMars3Options(mars3Options, option(options, OPTION_EXTRA_MARS3_OPTIONS));
        if (!mars3Options.isEmpty()) {
            List<String> entries = new ArrayList<>();
            mars3Options.forEach((key, value) -> entries.add(key + "=" + value));
            parameters.add("mars3options=" + quoteOptionValue(String.join(",", entries)));
        }

        StringBuilder clause = new StringBuilder("USING MARS3");
        if (!parameters.isEmpty()) {
            clause.append(" WITH (").append(String.join(", ", parameters)).append(")");
        }
        return clause.toString();
    }

    @Override
    protected String buildTableDistributionClause(TableMeta table) {
        Map<String, String> options = table.getOptions() == null ? Collections.emptyMap() : table.getOptions();
        String policy = upper(option(options, OPTION_DISTRIBUTION_POLICY));
        List<String> distributionColumns = parseColumns(option(options, OPTION_DISTRIBUTION_COLUMNS));
        List<String> orderByColumns = parseColumns(option(options, OPTION_ORDER_BY));
        if (!orderByColumns.isEmpty() && !isMars3(table)) {
            throw new IllegalArgumentException("YMatrix ORDER BY 排序键仅在 MARS3 存储引擎下支持");
        }

        List<String> clauses = new ArrayList<>();
        if (policy == null) {
            if (!distributionColumns.isEmpty()) {
                throw new IllegalArgumentException("YMatrix 配置分布列前需要先将分布策略选择为 HASH");
            }
        } else if ("HASH".equals(policy)) {
            if (distributionColumns.isEmpty()) {
                throw new IllegalArgumentException("YMatrix HASH 分布需要至少一个分布列");
            }
            clauses.add("DISTRIBUTED BY (" + quoteColumns(table, distributionColumns) + ")");
        } else if ("RANDOM".equals(policy)) {
            if (!distributionColumns.isEmpty()) {
                throw new IllegalArgumentException("YMatrix 仅 HASH 分布支持指定分布列");
            }
            clauses.add("DISTRIBUTED RANDOMLY");
        } else if ("REPLICATED".equals(policy)) {
            if (!distributionColumns.isEmpty()) {
                throw new IllegalArgumentException("YMatrix 仅 HASH 分布支持指定分布列");
            }
            clauses.add("DISTRIBUTED REPLICATED");
        } else {
            throw new IllegalArgumentException("YMatrix 分布策略仅支持 HASH / RANDOM / REPLICATED，当前值：" + policy);
        }

        if (!orderByColumns.isEmpty()) {
            clauses.add("ORDER BY (" + quoteColumns(table, orderByColumns) + ")");
        }
        return clauses.isEmpty() ? null : String.join(" ", clauses);
    }

    private void ensureNoMars3OnlyOptions(Map<String, String> options) {
        for (String key : MARS3_ONLY_OPTIONS) {
            if (option(options, key) != null) {
                throw new IllegalArgumentException("YMatrix 配置 " + key + " 前需要先选择 MARS3 存储引擎");
            }
        }
    }

    private boolean isMars3(TableMeta table) {
        if (table.getOptions() == null) {
            return false;
        }
        return STORAGE_MARS3.equals(upper(option(table.getOptions(), OPTION_STORAGE_ENGINE)));
    }

    private int validateCompressionLevel(String compressionType, String rawLevel) {
        int level;
        try {
            level = Integer.parseInt(rawLevel);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("YMatrix 压缩级别必须为整数，当前值：" + rawLevel);
        }
        switch (compressionType) {
            case "NONE":
                throw new IllegalArgumentException("YMatrix compresstype=NONE 不需要配置压缩级别");
            case "ZSTD":
                return level >= 1 && level <= 19 ? level : failLevel("ZSTD", 1, 19, level);
            case "ZLIB":
                return level >= 1 && level <= 9 ? level : failLevel("ZLIB", 1, 9, level);
            case "RLE_TYPE":
                return level >= 1 && level <= 4 ? level : failLevel("RLE_TYPE", 1, 4, level);
            default:
                if (level < 0 || level > 19) {
                    throw new IllegalArgumentException("YMatrix 压缩级别范围为 0-19，当前值：" + level);
                }
                return level;
        }
    }

    private int failLevel(String type, int min, int max, int level) {
        throw new IllegalArgumentException("YMatrix " + type + " 压缩级别范围为 " + min + "-" + max + "，当前值：" + level);
    }

    private void addIfPresent(List<String> parameters, String key, String value) {
        if (value == null) {
            return;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("YMatrix " + key + " 必须为整数，当前值：" + value);
        }
        if (parsed < 1 || parsed > 100000) {
            throw new IllegalArgumentException("YMatrix " + key + " 范围为 1-100000，当前值：" + parsed);
        }
        parameters.add(key + "=" + parsed);
    }

    private void addBoolean(List<String> parameters, String key, String value, String label) {
        if (value == null) {
            return;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (!"true".equals(lower) && !"false".equals(lower)) {
            throw new IllegalArgumentException("YMatrix " + label + " 仅支持 true / false，当前值：" + value);
        }
        parameters.add(key + "=" + lower);
    }

    private void putInt(Map<String, String> target, String key, String value, int min, int max, String label) {
        if (value == null) {
            return;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("YMatrix " + label + " 必须为整数，当前值：" + value);
        }
        if (parsed < min || parsed > max) {
            throw new IllegalArgumentException("YMatrix " + label + " 范围为 " + min + "-" + max + "，当前值：" + parsed);
        }
        target.put(key, String.valueOf(parsed));
    }

    private void parseExtraMars3Options(Map<String, String> target, String raw) {
        if (raw == null) {
            return;
        }
        for (String line : raw.split("[,\\n]")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int separator = trimmed.indexOf('=');
            if (separator <= 0 || separator == trimmed.length() - 1) {
                throw new IllegalArgumentException("YMatrix 额外 MARS3 参数需要按 key=value 格式填写：" + trimmed);
            }
            String key = trimmed.substring(0, separator).trim();
            String value = trimmed.substring(separator + 1).trim();
            if (!key.matches("[A-Za-z0-9_]+")) {
                throw new IllegalArgumentException("YMatrix MARS3 参数名只能包含字母、数字和下划线：" + key);
            }
            target.put(key, value);
        }
    }

    private String quoteColumns(TableMeta table, List<String> columns) {
        List<String> quoted = new ArrayList<>();
        for (String column : columns) {
            ColumnMeta resolved = resolveColumn(table, column);
            quoted.add(table.isQuoteIdentifiers() ? quoteIdentifier(resolved.getName()) : "\"" + resolved.getName().toLowerCase(Locale.ROOT) + "\"");
        }
        return String.join(", ", quoted);
    }

    private ColumnMeta resolveColumn(TableMeta table, String name) {
        for (ColumnMeta column : table.columns()) {
            if (column.getName().equalsIgnoreCase(name)) {
                return column;
            }
        }
        throw new IllegalArgumentException("YMatrix 列不存在：" + name);
    }

    private List<String> parseColumns(String raw) {
        List<String> columns = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return columns;
        }
        for (String item : raw.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                columns.add(trimmed);
            }
        }
        return columns;
    }

    private String quoteOptionValue(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private String option(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String upper(String value) {
        return value == null ? null : value.toUpperCase(Locale.ROOT);
    }

    private String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }
}
