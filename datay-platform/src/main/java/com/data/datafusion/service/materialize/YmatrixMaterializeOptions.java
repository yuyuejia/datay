package com.data.datafusion.service.materialize;

import com.data.datafusion.service.dto.MaterializeOptionChoiceDTO;
import com.data.datafusion.service.dto.MaterializeOptionDTO;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.YmatrixConverter;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * YMatrix 的模型物化配置（MARS3 / 分布 / 压缩）。
 */
@Component
public class YmatrixMaterializeOptions implements MaterializeOptionsProvider {

    private static final String GROUP_ENGINE = "存储引擎";
    private static final String GROUP_DISTRIBUTION = "分布策略";
    private static final String GROUP_COMPRESSION = "压缩";
    private static final String GROUP_MARS3 = "MARS3 参数";

    @Override
    public String dbType() {
        return "ymatrix";
    }

    @Override
    public List<MaterializeOptionDTO> describe() {
        List<MaterializeOptionDTO> options = new ArrayList<>();
        options.add(
            select(
                YmatrixConverter.OPTION_STORAGE_ENGINE,
                "存储引擎",
                "",
                GROUP_ENGINE,
                "默认堆表；时序/分析场景建议 MARS3。MARS3 需要先在目标数据库中手动执行 CREATE EXTENSION matrixts。",
                choice("", "默认堆表"),
                choice("MARS3", "MARS3")
            )
        );
        MaterializeOptionDTO orderBy = fields(
            YmatrixConverter.OPTION_ORDER_BY,
            "排序键",
            GROUP_ENGINE,
            "MARS3 排序键，建议按主要查询过滤字段设计；留空由数据库使用默认行为。",
            "默认不指定"
        );
        orderBy.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(orderBy);
        MaterializeOptionDTO uniqueMode = select(
            YmatrixConverter.OPTION_UNIQUE_MODE,
            "Unique Mode",
            "",
            GROUP_ENGINE,
            "开启后排序键即唯一键，相同键的后续写入会覆盖旧版本。",
            choice("", "默认"),
            choice("true", "开启"),
            choice("false", "关闭")
        );
        uniqueMode.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(uniqueMode);

        options.add(
            select(
                YmatrixConverter.OPTION_DISTRIBUTION_POLICY,
                "分布策略",
                "",
                GROUP_DISTRIBUTION,
                "留空由 YMatrix 按主键/首列自动选择；大表关联场景建议使用关联键作为 HASH 分布列。",
                choice("", "自动"),
                choice("HASH", "HASH"),
                choice("RANDOM", "RANDOMLY"),
                choice("REPLICATED", "REPLICATED")
            )
        );
        MaterializeOptionDTO distributionColumns = fields(
            YmatrixConverter.OPTION_DISTRIBUTION_COLUMNS,
            "分布列",
            GROUP_DISTRIBUTION,
            "HASH 分布时生效，建议选择高基数且常用于关联的字段。",
            "默认取主键列"
        );
        distributionColumns.withVisibleWhen(YmatrixConverter.OPTION_DISTRIBUTION_POLICY, "HASH");
        options.add(distributionColumns);

        MaterializeOptionDTO compressionType = select(
            YmatrixConverter.OPTION_COMPRESSION_TYPE,
            "压缩算法",
            "",
            GROUP_COMPRESSION,
            "AUTO 为类型化编码器（6.8.2+）；MARS3 默认 lz4；MXCUSTOM 需要填写编码链。",
            choice("", "默认"),
            choice("AUTO", "AUTO"),
            choice("NONE", "NONE"),
            choice("ZSTD", "ZSTD"),
            choice("ZLIB", "ZLIB"),
            choice("LZ4", "LZ4"),
            choice("RLE_TYPE", "RLE_TYPE"),
            choice("MXCUSTOM", "MXCUSTOM")
        );
        compressionType.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(compressionType);

        MaterializeOptionDTO compressionLevel = number(
            YmatrixConverter.OPTION_COMPRESSION_LEVEL,
            "压缩级别",
            "",
            GROUP_COMPRESSION,
            "ZSTD 1-19，ZLIB 1-9，RLE_TYPE 1-4；其他算法 0-19。",
            0,
            19
        );
        compressionLevel.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(compressionLevel);

        MaterializeOptionDTO autoMode = select(
            YmatrixConverter.OPTION_AUTO_MODE,
            "编码优先级",
            "",
            GROUP_COMPRESSION,
            "仅 compresstype=AUTO 时生效：1 压缩率优先，2 速度优先。",
            choice("", "默认"),
            choice("1", "1 压缩率优先"),
            choice("2", "2 速度优先")
        );
        autoMode.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(autoMode);

        MaterializeOptionDTO compressionThreshold = number(
            YmatrixConverter.OPTION_COMPRESS_THRESHOLD,
            "压缩阈值",
            "",
            GROUP_COMPRESSION,
            "每列一次压缩的元组数上限，越大压缩率越高但内存占用越高。",
            1,
            100000
        );
        compressionThreshold.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(compressionThreshold);

        MaterializeOptionDTO encodeChain = text(
            YmatrixConverter.OPTION_ENCODE_CHAIN,
            "编码链",
            "",
            GROUP_COMPRESSION,
            "仅 compresstype=MXCUSTOM 时使用，例如 LZ4、ZSTD、AUTO。"
        );
        encodeChain.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(encodeChain);

        MaterializeOptionDTO rowstoreSize = number(
            YmatrixConverter.OPTION_ROWSTORE_SIZE,
            "RowStore 大小",
            "",
            GROUP_MARS3,
            "L0 RowStore Run 大小，单位 MB，范围 8-4096。",
            8,
            4096
        );
        rowstoreSize.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(rowstoreSize);

        MaterializeOptionDTO loadMode = select(
            YmatrixConverter.OPTION_PREFER_LOAD_MODE,
            "加载模式",
            "",
            GROUP_MARS3,
            "normal 混合模式；bulk 适合大批量导入；single 适合低延迟小批量写入。",
            choice("", "默认"),
            choice("normal", "normal"),
            choice("bulk", "bulk"),
            choice("single", "single")
        );
        loadMode.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(loadMode);

        MaterializeOptionDTO levelSize = number(
            YmatrixConverter.OPTION_LEVEL_SIZE_AMPLIFIER,
            "Level 放大系数",
            "",
            GROUP_MARS3,
            "影响 compaction 频率与读放大，范围 1-1000。",
            1,
            1000
        );
        levelSize.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(levelSize);

        MaterializeOptionDTO buckets = number(
            YmatrixConverter.OPTION_NBUCKETS,
            "分桶数",
            "",
            GROUP_MARS3,
            "MARS3 Bucket 数，范围 1-128；仅 HASH 分布下有意义。",
            1,
            128
        );
        buckets.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(buckets);

        MaterializeOptionDTO extra = new MaterializeOptionDTO();
        extra.setKey(YmatrixConverter.OPTION_EXTRA_MARS3_OPTIONS);
        extra.setLabel("额外 MARS3 参数");
        extra.setType("textarea");
        extra.setGroup(GROUP_MARS3);
        extra.setDescription("每行一个 key=value，会合并到 mars3options。");
        extra.setPlaceholder("例如：\ndefault_brinkeys=30");
        extra.withVisibleWhen(YmatrixConverter.OPTION_STORAGE_ENGINE, "MARS3");
        options.add(extra);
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
            YmatrixConverter.OPTION_STORAGE_ENGINE,
            "YMatrix 存储引擎",
            "MARS3"
        );
        MaterializeOptionsSupport.enumValue(
            normalized,
            YmatrixConverter.OPTION_DISTRIBUTION_POLICY,
            "YMatrix 分布策略",
            "HASH",
            "RANDOM",
            "REPLICATED"
        );
        MaterializeOptionsSupport.enumValue(
            normalized,
            YmatrixConverter.OPTION_COMPRESSION_TYPE,
            "YMatrix 压缩算法",
            "AUTO",
            "NONE",
            "ZSTD",
            "ZLIB",
            "LZ4",
            "RLE_TYPE",
            "MXCUSTOM"
        );
        MaterializeOptionsSupport.booleanValue(
            normalized,
            YmatrixConverter.OPTION_UNIQUE_MODE,
            "YMatrix uniquemode"
        );
        String loadMode = normalized.get(YmatrixConverter.OPTION_PREFER_LOAD_MODE);
        if (loadMode != null) {
            normalized.put(YmatrixConverter.OPTION_PREFER_LOAD_MODE, loadMode.toLowerCase(Locale.ROOT));
        }
        MaterializeOptionsSupport.intValue(
            normalized,
            YmatrixConverter.OPTION_COMPRESSION_LEVEL,
            "YMatrix 压缩级别",
            0,
            19
        );
        MaterializeOptionsSupport.intValue(normalized, YmatrixConverter.OPTION_AUTO_MODE, "YMatrix automode", 1, 2);
        MaterializeOptionsSupport.intValue(
            normalized,
            YmatrixConverter.OPTION_COMPRESS_THRESHOLD,
            "YMatrix 压缩阈值",
            1,
            100000
        );
        MaterializeOptionsSupport.intValue(
            normalized,
            YmatrixConverter.OPTION_ROWSTORE_SIZE,
            "YMatrix rowstore_size",
            8,
            4096
        );
        MaterializeOptionsSupport.intValue(
            normalized,
            YmatrixConverter.OPTION_LEVEL_SIZE_AMPLIFIER,
            "YMatrix level_size_amplifier",
            1,
            1000
        );
        MaterializeOptionsSupport.intValue(
            normalized,
            YmatrixConverter.OPTION_NBUCKETS,
            "YMatrix nbuckets",
            1,
            128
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

    private MaterializeOptionDTO text(
        String key,
        String label,
        String defaultValue,
        String group,
        String description
    ) {
        return base(key, label, "text", defaultValue, group, description);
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
