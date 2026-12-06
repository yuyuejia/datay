package com.data.datafusion.service.materialize;

import com.data.datafusion.service.dto.MaterializeOptionChoiceDTO;
import com.data.datafusion.service.dto.MaterializeOptionDTO;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.GreenplumConverter;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Greenplum 的模型物化配置。
 */
@Component
public class GreenplumMaterializeOptions implements MaterializeOptionsProvider {

    private static final String GROUP_DISTRIBUTION = "分布策略";
    private static final String GROUP_STORAGE = "存储与压缩";

    @Override
    public String dbType() {
        return "greenplum";
    }

    @Override
    public List<MaterializeOptionDTO> describe() {
        List<MaterializeOptionDTO> options = new ArrayList<>();
        options.add(
            select(
                GreenplumConverter.OPTION_DISTRIBUTION_POLICY,
                "分布策略",
                "",
                GROUP_DISTRIBUTION,
                "留空由 Greenplum 按主键/首列自动选择；数据量大且查询按固定维度关联时建议 HASH。",
                choice("", "自动"),
                choice("HASH", "HASH"),
                choice("RANDOM", "RANDOMLY"),
                choice("REPLICATED", "REPLICATED")
            )
        );
        MaterializeOptionDTO columns = fields(
            GreenplumConverter.OPTION_DISTRIBUTION_COLUMNS,
            "分布列",
            GROUP_DISTRIBUTION,
            "HASH 分布时生效，建议选择主键或高基数字段。",
            "默认取主键列"
        );
        columns.withVisibleWhen(GreenplumConverter.OPTION_DISTRIBUTION_POLICY, "HASH");
        options.add(columns);

        options.add(
            select(
                GreenplumConverter.OPTION_STORAGE_MODE,
                "存储模式",
                "",
                GROUP_STORAGE,
                "默认堆表适合频繁更新；AO_ROW / AO_COLUMN 为追加优化表，适合批量写入的分析场景。",
                choice("", "默认堆表"),
                choice("AO_ROW", "AO_ROW 追加优化行存"),
                choice("AO_COLUMN", "AO_COLUMN 追加优化列存")
            )
        );
        options.add(
            select(
                GreenplumConverter.OPTION_COMPRESS_TYPE,
                "压缩算法",
                "",
                GROUP_STORAGE,
                "仅追加优化表支持压缩；RLE_TYPE 仅支持列存。",
                choice("", "默认"),
                choice("NONE", "NONE"),
                choice("ZLIB", "ZLIB"),
                choice("ZSTD", "ZSTD"),
                choice("RLE_TYPE", "RLE_TYPE")
            )
        );
        options.add(
            number(
                GreenplumConverter.OPTION_COMPRESS_LEVEL,
                "压缩级别",
                "",
                GROUP_STORAGE,
                "ZLIB 1-9，ZSTD 1-19，RLE_TYPE 1-4。",
                1,
                19
            )
        );
        options.add(
            number(
                GreenplumConverter.OPTION_BLOCK_SIZE,
                "块大小",
                "",
                GROUP_STORAGE,
                "追加优化表块大小，8192-2097152 且必须是 8192 的倍数。",
                8192,
                2097152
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
        MaterializeOptionsSupport.enumValue(
            normalized,
            GreenplumConverter.OPTION_DISTRIBUTION_POLICY,
            "Greenplum 分布策略",
            "HASH",
            "RANDOM",
            "REPLICATED"
        );
        MaterializeOptionsSupport.enumValue(
            normalized,
            GreenplumConverter.OPTION_STORAGE_MODE,
            "Greenplum 存储模式",
            "HEAP",
            "AO_ROW",
            "AO_COLUMN"
        );
        MaterializeOptionsSupport.enumValue(
            normalized,
            GreenplumConverter.OPTION_COMPRESS_TYPE,
            "Greenplum 压缩算法",
            "NONE",
            "ZLIB",
            "ZSTD",
            "RLE_TYPE"
        );
        MaterializeOptionsSupport.intValue(
            normalized,
            GreenplumConverter.OPTION_COMPRESS_LEVEL,
            "Greenplum 压缩级别",
            1,
            19
        );
        MaterializeOptionsSupport.intValue(
            normalized,
            GreenplumConverter.OPTION_BLOCK_SIZE,
            "Greenplum 块大小",
            8192,
            2097152
        );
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

    private MaterializeOptionDTO fields(String key, String label, String group, String description, String placeholder) {
        MaterializeOptionDTO option = base(key, label, "fields", "", group, description);
        option.setMultiple(true);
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
