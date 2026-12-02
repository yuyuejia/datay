package com.data.metadata.impl;

import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Greenplum 方言转换器。
 *
 * <p>在 PostgreSQL 建表语法之上增加 Greenplum 特有的存储参数（appendoptimized /
 * orientation / 压缩）和分布策略（DISTRIBUTED BY / RANDOMLY / REPLICATED）。
 * 未配置任何选项时输出与 PostgreSQL 完全一致。</p>
 */
public class GreenplumConverter extends PostgresqlConverter {

    /** 分布策略：HASH / RANDOM / REPLICATED。 */
    public static final String OPTION_DISTRIBUTION_POLICY = "greenplum.distributionPolicy";
    /** HASH 分布的键列，逗号分隔。 */
    public static final String OPTION_DISTRIBUTION_COLUMNS = "greenplum.distributionColumns";
    /** 存储模式：HEAP / AO_ROW / AO_COLUMN。 */
    public static final String OPTION_STORAGE_MODE = "greenplum.storageMode";
    /** 压缩算法：NONE / ZLIB / ZSTD / RLE_TYPE。 */
    public static final String OPTION_COMPRESS_TYPE = "greenplum.compressType";
    /** 压缩级别。 */
    public static final String OPTION_COMPRESS_LEVEL = "greenplum.compressLevel";
    /** 块大小（字节），8192 的倍数。 */
    public static final String OPTION_BLOCK_SIZE = "greenplum.blockSize";

    private static final Set<String> STORAGE_MODES = Set.of("HEAP", "AO_ROW", "AO_COLUMN");
    private static final Set<String> COMPRESS_TYPES = Set.of("NONE", "ZLIB", "ZSTD", "RLE_TYPE");

    @Override
    protected String buildTableStorageClause(TableMeta table) {
        Map<String, String> options = table.getOptions() == null ? Collections.emptyMap() : table.getOptions();
        String storageMode = upper(option(options, OPTION_STORAGE_MODE));
        String compressType = upper(option(options, OPTION_COMPRESS_TYPE));
        String compressLevel = option(options, OPTION_COMPRESS_LEVEL);
        String blockSize = option(options, OPTION_BLOCK_SIZE);

        if (storageMode == null || storageMode.isEmpty() || "HEAP".equals(storageMode)) {
            if (compressType != null || compressLevel != null || blockSize != null) {
                throw new IllegalArgumentException("Greenplum 压缩与块大小仅支持追加优化表，请先选择 AO_ROW 或 AO_COLUMN 存储模式");
            }
            return null;
        }
        if (!STORAGE_MODES.contains(storageMode)) {
            throw new IllegalArgumentException("Greenplum 存储模式仅支持 HEAP / AO_ROW / AO_COLUMN，当前值：" + storageMode);
        }

        boolean columnOriented = "AO_COLUMN".equals(storageMode);
        List<String> parts = new ArrayList<>();
        parts.add("appendoptimized=true");
        parts.add("orientation=" + (columnOriented ? "column" : "row"));

        if (compressType != null && !compressType.isEmpty()) {
            if (!COMPRESS_TYPES.contains(compressType)) {
                throw new IllegalArgumentException(
                    "Greenplum 压缩算法仅支持 NONE / ZLIB / ZSTD / RLE_TYPE，当前值：" + compressType
                );
            }
            if ("RLE_TYPE".equals(compressType) && !columnOriented) {
                throw new IllegalArgumentException("Greenplum RLE_TYPE 压缩仅支持 AO_COLUMN 列存表");
            }
            parts.add("compresstype=" + compressType);
            if (compressLevel != null) {
                parts.add("compresslevel=" + validateCompressLevel(compressType, compressLevel));
            }
        } else if (compressLevel != null) {
            throw new IllegalArgumentException("Greenplum 配置压缩级别前需要先选择压缩算法");
        }

        if (blockSize != null) {
            parts.add("blocksize=" + validateBlockSize(blockSize));
        }
        return "WITH (" + String.join(", ", parts) + ")";
    }

    @Override
    protected String buildTableDistributionClause(TableMeta table) {
        Map<String, String> options = table.getOptions() == null ? Collections.emptyMap() : table.getOptions();
        String policy = upper(option(options, OPTION_DISTRIBUTION_POLICY));
        List<String> columns = parseColumns(option(options, OPTION_DISTRIBUTION_COLUMNS));

        if (policy == null || policy.isEmpty()) {
            if (!columns.isEmpty()) {
                throw new IllegalArgumentException("Greenplum 配置分布列前需要先将分布策略选择为 HASH");
            }
            return null;
        }
        if ("HASH".equals(policy)) {
            if (columns.isEmpty()) {
                throw new IllegalArgumentException("Greenplum HASH 分布需要至少一个分布列");
            }
            List<String> quoted = new ArrayList<>();
            for (String column : columns) {
                ColumnMeta resolved = resolveColumn(table, column);
                quoted.add(table.isQuoteIdentifiers() ? quoteIdentifier(resolved.getName()) : "\"" + resolved.getName().toLowerCase(Locale.ROOT) + "\"");
            }
            return "DISTRIBUTED BY (" + String.join(", ", quoted) + ")";
        }
        if (!columns.isEmpty()) {
            throw new IllegalArgumentException("Greenplum 仅 HASH 分布支持指定分布列");
        }
        if ("RANDOM".equals(policy)) {
            return "DISTRIBUTED RANDOMLY";
        }
        if ("REPLICATED".equals(policy)) {
            return "DISTRIBUTED REPLICATED";
        }
        throw new IllegalArgumentException("Greenplum 分布策略仅支持 HASH / RANDOM / REPLICATED，当前值：" + policy);
    }

    private int validateCompressLevel(String compressType, String rawLevel) {
        int level;
        try {
            level = Integer.parseInt(rawLevel);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Greenplum 压缩级别必须为整数，当前值：" + rawLevel);
        }
        int max = switch (compressType) {
            case "ZLIB" -> 9;
            case "ZSTD" -> 19;
            case "RLE_TYPE" -> 4;
            default -> 0;
        };
        if (max == 0) {
            throw new IllegalArgumentException("Greenplum 压缩算法 NONE 不需要配置压缩级别");
        }
        if (level < 1 || level > max) {
            throw new IllegalArgumentException("Greenplum " + compressType + " 压缩级别范围为 1-" + max + "，当前值：" + level);
        }
        return level;
    }

    private int validateBlockSize(String rawBlockSize) {
        int blockSize;
        try {
            blockSize = Integer.parseInt(rawBlockSize);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Greenplum 块大小必须为整数，当前值：" + rawBlockSize);
        }
        if (blockSize < 8192 || blockSize > 2097152 || blockSize % 8192 != 0) {
            throw new IllegalArgumentException("Greenplum 块大小必须在 8192-2097152 之间且为 8192 的倍数，当前值：" + blockSize);
        }
        return blockSize;
    }

    private ColumnMeta resolveColumn(TableMeta table, String name) {
        for (ColumnMeta column : table.columns()) {
            if (column.getName().equalsIgnoreCase(name)) {
                return column;
            }
        }
        throw new IllegalArgumentException("Greenplum 分布列不存在：" + name);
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
}
