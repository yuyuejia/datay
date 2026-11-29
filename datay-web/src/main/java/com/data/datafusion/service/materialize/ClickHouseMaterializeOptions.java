package com.data.datafusion.service.materialize;

import com.data.datafusion.service.dto.MaterializeOptionChoiceDTO;
import com.data.datafusion.service.dto.MaterializeOptionDTO;
import com.data.metadata.TableMeta;
import com.data.metadata.impl.ClickHouseConverter;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ClickHouse 的模型物化配置。
 */
@Component
public class ClickHouseMaterializeOptions implements MaterializeOptionsProvider {

    private static final String GROUP_ENGINE = "表引擎";
    private static final String GROUP_ORDER = "排序与分区";
    private static final String GROUP_SETTINGS = "查询设置";

    private static final List<String> ENGINES = List.of(
        "MergeTree",
        "ReplacingMergeTree",
        "SummingMergeTree",
        "AggregatingMergeTree",
        "CollapsingMergeTree",
        "VersionedCollapsingMergeTree"
    );
    private static final Set<String> EXPRESSION_OPTIONS = Set.of(
        ClickHouseConverter.OPTION_ENGINE_ARGS,
        ClickHouseConverter.OPTION_PARTITION_BY,
        ClickHouseConverter.OPTION_ORDER_BY,
        ClickHouseConverter.OPTION_PRIMARY_KEY,
        ClickHouseConverter.OPTION_SAMPLE_BY,
        ClickHouseConverter.OPTION_TTL,
        ClickHouseConverter.OPTION_SETTINGS
    );

    @Override
    public String dbType() {
        return "clickhouse";
    }

    @Override
    public List<MaterializeOptionDTO> describe() {
        List<MaterializeOptionDTO> options = new ArrayList<>();
        List<MaterializeOptionChoiceDTO> engineChoices = new ArrayList<>();
        for (String engine : ENGINES) {
            engineChoices.add(new MaterializeOptionChoiceDTO(engine, engine));
        }
        MaterializeOptionDTO engine = base(
            ClickHouseConverter.OPTION_ENGINE,
            "表引擎",
            "select",
            "MergeTree",
            GROUP_ENGINE,
            "MergeTree 为默认引擎；ReplacingMergeTree 按排序键保留最新一行；SummingMergeTree 按排序键预聚合。"
        );
        engine.setChoices(engineChoices);
        options.add(engine);
        options.add(
            text(
                ClickHouseConverter.OPTION_ENGINE_ARGS,
                "引擎参数",
                "",
                GROUP_ENGINE,
                "例如 ReplacingMergeTree 的版本列 ver，或 SummingMergeTree 的聚合列 (amount, qty)；相关字段需在字段表勾选「非空」。"
            )
        );
        options.add(
            text(
                ClickHouseConverter.OPTION_ON_CLUSTER,
                "ON CLUSTER",
                "",
                GROUP_ENGINE,
                "多节点集群建表时指定集群名；单机留空。"
            )
        );

        options.add(
            text(
                ClickHouseConverter.OPTION_ORDER_BY,
                "ORDER BY",
                "",
                GROUP_ORDER,
                "排序键，留空时使用主键列；支持字段名或 ClickHouse 表达式，多个用逗号分隔。"
            )
        );
        options.add(
            text(
                ClickHouseConverter.OPTION_PRIMARY_KEY,
                "PRIMARY KEY",
                "",
                GROUP_ORDER,
                "可选主键，必须是 ORDER BY 的前缀；留空不单独声明。"
            )
        );
        options.add(
            text(
                ClickHouseConverter.OPTION_PARTITION_BY,
                "PARTITION BY",
                "",
                GROUP_ORDER,
                "分区表达式，例如 toYYYYMM(order_date)。"
            )
        );
        options.add(
            text(
                ClickHouseConverter.OPTION_SAMPLE_BY,
                "SAMPLE BY",
                "",
                GROUP_ORDER,
                "采样表达式，通常使用主键中的整型字段。"
            )
        );
        options.add(
            text(
                ClickHouseConverter.OPTION_TTL,
                "TTL",
                "",
                GROUP_ORDER,
                "数据过期表达式，例如 dt + INTERVAL 30 DAY；TTL 使用的日期字段需在字段表勾选「非空」。"
            )
        );

        MaterializeOptionDTO settings = new MaterializeOptionDTO();
        settings.setKey(ClickHouseConverter.OPTION_SETTINGS);
        settings.setLabel("SETTINGS");
        settings.setType("textarea");
        settings.setGroup(GROUP_SETTINGS);
        settings.setDescription("每行一个 key=value，会追加到建表的 SETTINGS 子句。");
        settings.setPlaceholder("例如：\nindex_granularity = 8192");
        options.add(settings);
        return options;
    }

    @Override
    public void apply(TableMeta tableMeta, Map<String, String> options) {
        tableMeta.setOptions(normalize(options));
    }

    public Map<String, String> normalize(Map<String, String> options) {
        Map<String, String> normalized = MaterializeOptionsSupport.trim(options);
        String engine = normalized.get(ClickHouseConverter.OPTION_ENGINE);
        if (engine != null) {
            String canonical = ENGINES
                .stream()
                .filter(item -> item.equalsIgnoreCase(engine))
                .findFirst()
                .orElseThrow(() ->
                    new IllegalArgumentException("ClickHouse 表引擎仅支持 " + String.join(" / ", ENGINES) + "，当前值：" + engine)
                );
            normalized.put(ClickHouseConverter.OPTION_ENGINE, canonical);
        }
        String cluster = normalized.get(ClickHouseConverter.OPTION_ON_CLUSTER);
        if (cluster != null && !cluster.matches("[A-Za-z0-9_.-]+")) {
            throw new IllegalArgumentException("ClickHouse 集群名包含非法字符：" + cluster);
        }
        for (String key : EXPRESSION_OPTIONS) {
            MaterializeOptionsSupport.rejectSqlSeparators("ClickHouse " + key, normalized.get(key));
        }
        return normalized;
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
}
