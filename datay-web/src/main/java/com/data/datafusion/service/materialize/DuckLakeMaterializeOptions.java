package com.data.datafusion.service.materialize;

import com.data.datafusion.service.dto.MaterializeOptionChoiceDTO;
import com.data.datafusion.service.dto.MaterializeOptionDTO;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.DuckLakeConverter;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * DuckLake 的模型物化配置（表级 WITH 选项）。
 */
@Component
public class DuckLakeMaterializeOptions implements MaterializeOptionsProvider {

    private static final String GROUP_PARQUET = "Parquet 文件";
    private static final String GROUP_WRITE = "写入与压缩";

    private static final List<String> COMPRESSIONS = List.of(
        "uncompressed",
        "snappy",
        "gzip",
        "zstd",
        "brotli",
        "lz4",
        "lz4_raw"
    );

    @Override
    public String dbType() {
        return "ducklake";
    }

    @Override
    public List<MaterializeOptionDTO> describe() {
        List<MaterializeOptionDTO> options = new ArrayList<>();
        List<MaterializeOptionChoiceDTO> compressionChoices = new ArrayList<>();
        compressionChoices.add(new MaterializeOptionChoiceDTO("", "默认"));
        for (String compression : COMPRESSIONS) {
            compressionChoices.add(new MaterializeOptionChoiceDTO(compression, compression));
        }
        MaterializeOptionDTO compression = base(
            DuckLakeConverter.OPTION_PARQUET_COMPRESSION,
            "Parquet 压缩",
            "select",
            "",
            GROUP_PARQUET,
            "留空使用 DuckLake 默认值 snappy。"
        );
        compression.setChoices(compressionChoices);
        options.add(compression);

        options.add(
            number(
                DuckLakeConverter.OPTION_PARQUET_COMPRESSION_LEVEL,
                "压缩级别",
                "",
                GROUP_PARQUET,
                "zstd 压缩级别；其他算法忽略该值。",
                1,
                22
            )
        );
        options.add(
            number(
                DuckLakeConverter.OPTION_PARQUET_ROW_GROUP_SIZE,
                "Row group 行数",
                "",
                GROUP_PARQUET,
                "每个 Parquet row group 的行数，默认 122880。",
                1,
                Integer.MAX_VALUE
            )
        );
        options.add(
            text(
                DuckLakeConverter.OPTION_TARGET_FILE_SIZE,
                "目标文件大小",
                "",
                GROUP_PARQUET,
                "写入和 compaction 的目标数据文件大小，例如 512MB、1GB。"
            )
        );

        options.add(
            number(
                DuckLakeConverter.OPTION_DATA_INLINING_ROW_LIMIT,
                "数据内联上限",
                "",
                GROUP_WRITE,
                "小批量写入直接内联到元数据的行数上限，0 表示关闭内联。",
                0,
                Integer.MAX_VALUE
            )
        );
        options.add(
            select(
                DuckLakeConverter.OPTION_SORT_ON_INSERT,
                "插入时排序",
                "",
                GROUP_WRITE,
                "是否按表的 SORTED BY 在写入时排序。",
                choice("", "默认"),
                choice("true", "开启"),
                choice("false", "关闭")
            )
        );
        options.add(
            select(
                DuckLakeConverter.OPTION_PER_THREAD_OUTPUT,
                "每线程独立文件",
                "",
                GROUP_WRITE,
                "并行写入时是否每个线程生成独立数据文件。",
                choice("", "默认"),
                choice("true", "开启"),
                choice("false", "关闭")
            )
        );
        options.add(
            select(
                DuckLakeConverter.OPTION_AUTO_COMPACT,
                "自动 compaction",
                "",
                GROUP_WRITE,
                "是否允许该表参与自动 compaction。",
                choice("", "默认"),
                choice("true", "开启"),
                choice("false", "关闭")
            )
        );
        options.add(
            select(
                DuckLakeConverter.OPTION_HIVE_FILE_PATTERN,
                "Hive 目录结构",
                "",
                GROUP_WRITE,
                "分区数据是否按 Hive 风格目录结构写入。",
                choice("", "默认"),
                choice("true", "开启"),
                choice("false", "关闭")
            )
        );
        return options;
    }

    @Override
    public void apply(TableMeta tableMeta, Map<String, String> options) {
        tableMeta.setOptions(normalize(options));
    }

    public Map<String, String> normalize(Map<String, String> options) {
        Map<String, String> normalized = MaterializeOptionsSupport.trim(options);
        String compression = normalized.get(DuckLakeConverter.OPTION_PARQUET_COMPRESSION);
        if (compression != null) {
            String lower = compression.toLowerCase(Locale.ROOT);
            if (!COMPRESSIONS.contains(lower)) {
                throw new IllegalArgumentException(
                    "DuckLake Parquet 压缩算法仅支持 " + String.join(" / ", COMPRESSIONS) + "，当前值：" + compression
                );
            }
            normalized.put(DuckLakeConverter.OPTION_PARQUET_COMPRESSION, lower);
        }
        MaterializeOptionsSupport.intValue(
            normalized,
            DuckLakeConverter.OPTION_PARQUET_COMPRESSION_LEVEL,
            "DuckLake Parquet 压缩级别",
            1,
            22
        );
        MaterializeOptionsSupport.intValue(
            normalized,
            DuckLakeConverter.OPTION_PARQUET_ROW_GROUP_SIZE,
            "DuckLake Parquet row group 行数",
            1,
            Integer.MAX_VALUE
        );
        MaterializeOptionsSupport.intValue(
            normalized,
            DuckLakeConverter.OPTION_DATA_INLINING_ROW_LIMIT,
            "DuckLake 数据内联行数上限",
            0,
            Integer.MAX_VALUE
        );
        MaterializeOptionsSupport.booleanValue(
            normalized,
            DuckLakeConverter.OPTION_SORT_ON_INSERT,
            "DuckLake sort_on_insert"
        );
        MaterializeOptionsSupport.booleanValue(
            normalized,
            DuckLakeConverter.OPTION_PER_THREAD_OUTPUT,
            "DuckLake per_thread_output"
        );
        MaterializeOptionsSupport.booleanValue(
            normalized,
            DuckLakeConverter.OPTION_AUTO_COMPACT,
            "DuckLake auto_compact"
        );
        MaterializeOptionsSupport.booleanValue(
            normalized,
            DuckLakeConverter.OPTION_HIVE_FILE_PATTERN,
            "DuckLake hive_file_pattern"
        );
        String targetFileSize = normalized.get(DuckLakeConverter.OPTION_TARGET_FILE_SIZE);
        if (
            targetFileSize != null &&
            !targetFileSize.matches("(?i)\\d+(\\.\\d+)?\\s*(B|KB|MB|GB|TB|KIB|MIB|GIB|TIB)")
        ) {
            throw new IllegalArgumentException("DuckLake 目标文件大小格式示例：512MB、1GB，当前值：" + targetFileSize);
        }
        return normalized;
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

    private MaterializeOptionDTO text(
        String key,
        String label,
        String defaultValue,
        String group,
        String description
    ) {
        return base(key, label, "text", defaultValue, group, description);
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
