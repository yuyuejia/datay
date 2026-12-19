package com.data.datafusion.service.materialize;

import com.data.datafusion.service.dto.MaterializeOptionChoiceDTO;
import com.data.datafusion.service.dto.MaterializeOptionDTO;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.DorisConverter;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Apache Doris 的模型物化配置。
 */
@Component
public class DorisMaterializeOptions implements MaterializeOptionsProvider {

    private static final String GROUP_TABLE = "表结构";
    private static final String GROUP_PARTITION = "分区";
    private static final String GROUP_DISTRIBUTION = "分布与副本";
    private static final String GROUP_STORAGE = "存储与属性";
    private static final java.util.regex.Pattern COOLDOWN_TIME_PATTERN = java.util.regex.Pattern.compile(
        "\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"
    );

    @Override
    public String dbType() {
        return "doris";
    }

    @Override
    public List<MaterializeOptionDTO> describe() {
        List<MaterializeOptionDTO> options = new ArrayList<>();

        options.add(
            select(
                DorisConverter.OPTION_TABLE_MODEL,
                "表模型",
                "",
                GROUP_TABLE,
                "自动：有主键时使用 UNIQUE，否则使用 DUPLICATE。UNIQUE 支持按 KEY 覆盖写入，DUPLICATE 按追加方式存储。",
                choice("", "自动"), choice("UNIQUE", "UNIQUE KEY"), choice("DUPLICATE", "DUPLICATE KEY")
            )
        );
        options.add(
            fields(
                DorisConverter.OPTION_KEY_COLUMNS,
                "KEY 列",
                GROUP_TABLE,
                "Doris 要求 KEY 列是列定义的最左前缀，物化时会自动把所选列前置。留空时 UNIQUE 取主键列，DUPLICATE 不声明 KEY。",
                "默认取主键列 / 不声明"
            )
        );
        MaterializeOptionDTO partitionBy = new MaterializeOptionDTO();
        partitionBy.setKey(DorisConverter.OPTION_PARTITION_BY);
        partitionBy.setLabel("PARTITION BY");
        partitionBy.setType("textarea");
        partitionBy.setGroup(GROUP_PARTITION);
        partitionBy.setDefaultValue("");
        partitionBy.setDescription(
            "填写 PARTITION BY 之后的分区子句，按 Doris 语法自行书写，留空不分区。分区列必须是 KEY 列或列定义的最左前缀列。" +
            "支持 RANGE / LIST 及分区定义，例如 RANGE(`dt`) (PARTITION p202401 VALUES [('2024-01-01'), ('2024-02-01')))。"
        );
        partitionBy.setPlaceholder(
            "例如：\nRANGE(`dt`)\n(\n  PARTITION p202401 VALUES [('2024-01-01'), ('2024-02-01')),\n  PARTITION p202402 VALUES [('2024-02-01'), ('2024-03-01'))\n)"
        );
        options.add(partitionBy);
        options.add(
            select(
                DorisConverter.OPTION_DISTRIBUTION_TYPE,
                "分桶方式",
                "HASH",
                GROUP_DISTRIBUTION,
                "HASH 按分桶列的哈希值分布，RANDOM 随机分布（仅 DUPLICATE 模型可用）。",
                choice("HASH", "HASH"), choice("RANDOM", "RANDOM")
            )
        );
        options.add(
            fields(
                DorisConverter.OPTION_DISTRIBUTION_COLUMNS,
                "分桶列",
                GROUP_DISTRIBUTION,
                "HASH 分桶时生效，可多选；留空时取第一个 KEY 列或首列。",
                "默认取第一个 KEY 列"
            ).withVisibleWhen(DorisConverter.OPTION_DISTRIBUTION_TYPE, "HASH")
        );
        options.add(
            text(DorisConverter.OPTION_BUCKETS, "分桶数", "10", GROUP_DISTRIBUTION, "正整数或 AUTO；单机开发环境通常保持 10 即可。", "10 或 AUTO")
        );
        options.add(
            number(DorisConverter.OPTION_REPLICATION_NUM, "副本数", "1", GROUP_DISTRIBUTION, "单机 Doris 使用 1；生产多 BE 集群通常为 3。", 1, 10)
        );
        options.add(
            select(
                DorisConverter.OPTION_STORAGE_MEDIUM,
                "存储介质",
                "",
                GROUP_STORAGE,
                "留空使用集群默认介质。",
                choice("", "默认"), choice("SSD", "SSD"), choice("HDD", "HDD")
            )
        );
        options.add(
            text(
                DorisConverter.OPTION_STORAGE_COOLDOWN_TIME,
                "冷却时间",
                "",
                GROUP_STORAGE,
                "HDD 存储介质下可配置冷却时间，格式 yyyy-MM-dd HH:mm:ss。",
                "例如 2027-01-01 00:00:00"
            ).withVisibleWhen(DorisConverter.OPTION_STORAGE_MEDIUM, "HDD")
        );
        options.add(
            select(
                DorisConverter.OPTION_COMPRESSION,
                "压缩算法",
                "",
                GROUP_STORAGE,
                "留空使用 Doris 默认压缩。",
                choice("", "默认"), choice("LZ4", "LZ4"), choice("ZSTD", "ZSTD"), choice("ZLIB", "ZLIB"), choice("SNAPPY", "SNAPPY")
            )
        );
        MaterializeOptionDTO mergeOnWrite = select(
            DorisConverter.OPTION_MERGE_ON_WRITE,
            "Merge-on-Write",
            "",
            GROUP_STORAGE,
            "仅 UNIQUE 模型生效，开启后查询时无需合并多版本数据。",
            choice("", "默认"), choice("true", "开启"), choice("false", "关闭")
        ).withVisibleWhen(DorisConverter.OPTION_TABLE_MODEL, "", "UNIQUE");
        options.add(mergeOnWrite);
        options.add(
            select(
                DorisConverter.OPTION_LIGHT_SCHEMA_CHANGE,
                "Light Schema Change",
                "",
                GROUP_STORAGE,
                "控制加列/减列是否走轻量级 schema change。",
                choice("", "默认"), choice("true", "开启"), choice("false", "关闭")
            )
        );
        MaterializeOptionDTO extraProperties = new MaterializeOptionDTO();
        extraProperties.setKey(DorisConverter.OPTION_EXTRA_PROPERTIES);
        extraProperties.setLabel("附加 PROPERTIES");
        extraProperties.setType("textarea");
        extraProperties.setGroup(GROUP_STORAGE);
        extraProperties.setDescription("每行一个 key=value，会合并到建表 PROPERTIES 中；key 支持字母、数字、下划线和点号（如 dynamic_partition.enable）。");
        extraProperties.setPlaceholder("例如：\n\"disable_auto_compaction\" = \"false\"\n\"dynamic_partition.enable\" = \"true\"");
        options.add(extraProperties);

        return options;
    }

    @Override
    public void apply(TableMeta tableMeta, Map<String, String> options) {
        tableMeta.setOptions(normalize(options));
    }

    /**
     * 过滤空值并校验枚举/数值范围，避免把非法配置直接拼进 DDL。
     */
    public Map<String, String> normalize(Map<String, String> options) {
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

        normalizeEnum(normalized, DorisConverter.OPTION_TABLE_MODEL, "表模型", "UNIQUE", "DUPLICATE");
        normalizeEnum(normalized, DorisConverter.OPTION_DISTRIBUTION_TYPE, "分桶方式", "HASH", "RANDOM");
        normalizeEnum(normalized, DorisConverter.OPTION_STORAGE_MEDIUM, "存储介质", "SSD", "HDD");
        normalizeEnum(normalized, DorisConverter.OPTION_COMPRESSION, "压缩算法", "LZ4", "ZSTD", "ZLIB", "SNAPPY");
        normalizeBoolean(normalized, DorisConverter.OPTION_MERGE_ON_WRITE, "Merge-on-Write");
        normalizeBoolean(normalized, DorisConverter.OPTION_LIGHT_SCHEMA_CHANGE, "Light Schema Change");
        normalizeBuckets(normalized);
        normalizePositiveInt(normalized, DorisConverter.OPTION_REPLICATION_NUM, "副本数");
        normalizeCooldownTime(normalized);
        MaterializeOptionsSupport.rejectSqlSeparators(
            "Doris 分区表达式",
            normalized.get(DorisConverter.OPTION_PARTITION_BY)
        );
        return normalized;
    }

    private void normalizeCooldownTime(Map<String, String> options) {
        String value = options.get(DorisConverter.OPTION_STORAGE_COOLDOWN_TIME);
        if (value == null) {
            return;
        }
        if (!COOLDOWN_TIME_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("Doris 冷却时间格式应为 yyyy-MM-dd HH:mm:ss，当前值：" + value);
        }
    }

    private void normalizeEnum(Map<String, String> options, String key, String label, String... allowed) {
        String value = options.get(key);
        if (value == null) {
            return;
        }
        String upper = value.toUpperCase(Locale.ROOT);
        if (Arrays.stream(allowed).noneMatch(item -> item.equals(upper))) {
            throw new IllegalArgumentException("Doris " + label + "仅支持 " + String.join(" / ", allowed) + "，当前值：" + value);
        }
        options.put(key, upper);
    }

    private void normalizeBoolean(Map<String, String> options, String key, String label) {
        String value = options.get(key);
        if (value == null) {
            return;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (!"true".equals(lower) && !"false".equals(lower)) {
            throw new IllegalArgumentException("Doris " + label + "仅支持 true / false，当前值：" + value);
        }
        options.put(key, lower);
    }

    private void normalizeBuckets(Map<String, String> options) {
        String value = options.get(DorisConverter.OPTION_BUCKETS);
        if (value == null) {
            return;
        }
        if ("AUTO".equalsIgnoreCase(value)) {
            options.put(DorisConverter.OPTION_BUCKETS, "AUTO");
            return;
        }
        try {
            if (Integer.parseInt(value) <= 0) {
                throw new NumberFormatException("non-positive");
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Doris 分桶数必须为正整数或 AUTO，当前值：" + value);
        }
    }

    private void normalizePositiveInt(Map<String, String> options, String key, String label) {
        String value = options.get(key);
        if (value == null) {
            return;
        }
        try {
            if (Integer.parseInt(value) <= 0) {
                throw new NumberFormatException("non-positive");
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Doris " + label + "必须为正整数，当前值：" + value);
        }
    }

    private MaterializeOptionDTO select(
        String key,
        String label,
        String defaultValue,
        String group,
        String description,
        MaterializeOptionChoiceDTO... choices
    ) {
        MaterializeOptionDTO option = base(key, label, "select", defaultValue, group, description);
        option.setChoices(Arrays.asList(choices));
        return option;
    }

    private MaterializeOptionDTO fields(String key, String label, String group, String description, String placeholder) {
        MaterializeOptionDTO option = base(key, label, "fields", "", group, description);
        option.setMultiple(true);
        option.setPlaceholder(placeholder);
        return option;
    }

    private MaterializeOptionDTO text(
        String key,
        String label,
        String defaultValue,
        String group,
        String description,
        String placeholder
    ) {
        MaterializeOptionDTO option = base(key, label, "text", defaultValue, group, description);
        option.setPlaceholder(placeholder);
        return option;
    }

    private MaterializeOptionDTO number(
        String key,
        String label,
        String defaultValue,
        String group,
        String description,
        Integer min,
        Integer max
    ) {
        MaterializeOptionDTO option = base(key, label, "number", defaultValue, group, description);
        option.setMin(min);
        option.setMax(max);
        return option;
    }

    private MaterializeOptionDTO base(
        String key,
        String label,
        String type,
        String defaultValue,
        String group,
        String description
    ) {
        MaterializeOptionDTO option = new MaterializeOptionDTO();
        option.setKey(key);
        option.setLabel(label);
        option.setType(type);
        option.setDefaultValue(defaultValue);
        option.setGroup(group);
        option.setDescription(description);
        return option;
    }

    private MaterializeOptionChoiceDTO choice(String value, String label) {
        return new MaterializeOptionChoiceDTO(value, label);
    }
}
