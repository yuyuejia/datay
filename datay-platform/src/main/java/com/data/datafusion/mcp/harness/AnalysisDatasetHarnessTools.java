package com.data.datafusion.mcp.harness;

import static com.data.datafusion.mcp.harness.DatayHarnessArgs.boolVal;
import static com.data.datafusion.mcp.harness.DatayHarnessArgs.clamp;
import static com.data.datafusion.mcp.harness.DatayHarnessArgs.intVal;
import static com.data.datafusion.mcp.harness.DatayHarnessArgs.reqStr;
import static com.data.datafusion.mcp.harness.DatayHarnessArgs.str;
import static com.data.datafusion.mcp.harness.DatayHarnessSchema.bool;
import static com.data.datafusion.mcp.harness.DatayHarnessSchema.enumeration;
import static com.data.datafusion.mcp.harness.DatayHarnessSchema.freeObject;
import static com.data.datafusion.mcp.harness.DatayHarnessSchema.integer;
import static com.data.datafusion.mcp.harness.DatayHarnessSchema.object;
import static com.data.datafusion.mcp.harness.DatayHarnessSchema.properties;
import static com.data.datafusion.mcp.harness.DatayHarnessSchema.string;

import com.data.datafusion.domain.AnalysisDataset;
import com.data.datafusion.service.AnalysisDatasetService;
import com.data.datafusion.service.dto.AnalysisDatasetDTO;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

/**
 * 分析数据集对象的 Harness 工具族（增删改查）。
 *
 * <p>行为对齐 {@code /api/analysis-datasets} 下的 REST 接口：定义校验、编码唯一性、
 * 目录归属与删除前引用检查全部交给 {@link AnalysisDatasetService}，本类只负责入参搬运、
 * 定义 JSON 兼容以及更新时的部分字段合并。
 *
 * <p>数据集支持两种类型：{@code METRIC}（指标数据集）与 {@code SQL}（SQL 数据集）。
 * {@code definition} 既接受 JSON 字符串，也接受直接传入的 JSON 对象，避免模型重复转义。
 */
@Configuration
public class AnalysisDatasetHarnessTools {

    private static final String DEFINITION_HINT =
        "数据集定义，支持 JSON 对象或 JSON 字符串。" +
        "指标数据集（METRIC）形如 {\"metricQuery\":{\"metricCodes\":[\"sales_amount\"]," +
        "\"dimensions\":[{\"dimensionModelCode\":\"dim_store\",\"dimensionFieldNames\":[\"city_name\"]}]," +
        "\"filterConfig\":{...},\"timeRange\":{\"start\":\"2026-01-01\",\"end\":\"2026-01-31\"}}}；" +
        "SQL 数据集（SQL）形如 {\"sql\":\"SELECT ... WHERE day = ${day}\",\"params\":[\"day\"]}，" +
        "且必须绑定数据源 dataSourceId（顶层或定义内均可）";

    private final AnalysisDatasetService datasetService;
    private final ObjectMapper objectMapper;

    public AnalysisDatasetHarnessTools(AnalysisDatasetService datasetService, ObjectMapper objectMapper) {
        this.datasetService = datasetService;
        this.objectMapper = objectMapper;
    }

    @Bean
    DatayHarnessTool analysisDatasetListHarnessTool() {
        return DatayHarnessTool.read(
            "analysis_dataset_list",
            "分页列出当前租户的分析数据集（指标数据集 METRIC 与 SQL 数据集 SQL），支持按名称/编码/描述搜索与按目录筛选。" +
            "列表只返回概要信息；需要查看 definition 与 fields 请调用 analysis_dataset_get。",
            object(
                properties(
                    "page", integer("页码，从 0 开始，默认 0"),
                    "size", integer("每页条数，默认 20，最大 200"),
                    "search", string("可选关键字，按名称 / 编码 / 描述模糊过滤"),
                    "directoryId", string("可选目录 ID，包含子目录")
                )
            ),
            (args, context) -> {
                int pageIndex = Math.max(0, intVal(args, "page", 0));
                int size = clamp(intVal(args, "size", 20), 1, 200);
                Page<AnalysisDatasetDTO> page = datasetService.findAll(
                    PageRequest.of(pageIndex, size),
                    str(args, "search"),
                    str(args, "directoryId")
                );
                return DatayHarnessViews.page(page, DatayHarnessViews::analysisDataset);
            }
        );
    }

    @Bean
    DatayHarnessTool analysisDatasetGetHarnessTool() {
        return DatayHarnessTool.read(
            "analysis_dataset_get",
            "按 ID 查询分析数据集详情，返回完整元数据、definition 定义 JSON、fields 字段缓存及持久化运行态信息。",
            object(properties("id", string("分析数据集 ID")), "id"),
            (args, context) -> DatayHarnessViews.analysisDatasetDetail(requireDataset(reqStr(args, "id")))
        );
    }

    @Bean
    DatayHarnessTool analysisDatasetCreateHarnessTool() {
        return DatayHarnessTool.write(
            "analysis_dataset_create",
            "创建分析数据集。type 支持 METRIC（指标数据集，默认）与 SQL（SQL 数据集）。" +
            "指标数据集需在 definition.metricQuery 中给出 metricCodes；SQL 数据集必须绑定数据源 dataSourceId 且 SQL 为只读查询。" +
            "编码 code 可选，缺省自动生成，只能包含字母、数字、下划线和中划线。",
            object(
                datasetProperties(),
                "name",
                "definition"
            ),
            (args, context) -> {
                AnalysisDatasetDTO dto = new AnalysisDatasetDTO();
                dto.setName(reqStr(args, "name"));
                applyDatasetFields(dto, args);
                return DatayHarnessViews.analysisDatasetDetail(datasetService.save(dto));
            }
        );
    }

    @Bean
    DatayHarnessTool analysisDatasetUpdateHarnessTool() {
        return DatayHarnessTool.write(
            "analysis_dataset_update",
            "按 ID 更新分析数据集，只提交需要修改的字段，未提交的字段沿用原值（内部先合并再走平台的完整校验）。" +
            "修改 definition 后原字段缓存会被清空，待下次预览重建。",
            object(
                datasetProperties(),
                "id"
            ),
            (args, context) -> {
                String id = reqStr(args, "id");
                AnalysisDatasetDTO dto = requireDataset(id);
                applyDatasetFields(dto, args);
                // 未显式提交 fields 时交给服务判断：定义未变沿用旧缓存，定义变化清空缓存。
                if (!args.containsKey("fields")) {
                    dto.setFields(null);
                }
                return datasetService
                    .update(id, dto)
                    .map(DatayHarnessViews::analysisDatasetDetail)
                    .orElseThrow(() -> new IllegalArgumentException("分析数据集不存在: " + id));
            }
        );
    }

    @Bean
    DatayHarnessTool analysisDatasetDeleteHarnessTool() {
        return DatayHarnessTool.write(
            "analysis_dataset_delete",
            "按 ID 删除分析数据集。若数据集正被看板引用或已发布为数据服务，平台会拒绝删除（需先解除引用）。",
            object(properties("id", string("分析数据集 ID")), "id"),
            (args, context) -> {
                String id = reqStr(args, "id");
                AnalysisDatasetDTO existing = requireDataset(id);
                datasetService.delete(id);
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("success", true);
                result.put("deletedId", id);
                result.put("code", existing.getCode());
                result.put("name", existing.getName());
                return result;
            }
        );
    }

    // ---------------------------------------------------------------- schema

    private static Map<String, Object> datasetProperties() {
        return properties(
            "id", string("分析数据集 ID（更新时必填）"),
            "name", string("数据集名称"),
            "code", string("数据集编码，唯一，仅字母/数字/下划线/中划线（可选，创建时缺省自动生成）"),
            "description", string("数据集描述（可选）"),
            "type", enumeration(List.of(AnalysisDataset.TYPE_METRIC, AnalysisDataset.TYPE_SQL), "数据集类型：METRIC 指标数据集 / SQL SQL 数据集，缺省 METRIC"),
            "dataSourceId", string("绑定的数据源 ID（SQL 数据集必填）"),
            "directoryId", string("所属目录 ID（可选，创建与更新时传空字符串可移动到未分类）"),
            "definition", freeObject(DEFINITION_HINT),
            "status", enumeration(List.of(AnalysisDataset.STATUS_ENABLED, AnalysisDataset.STATUS_DISABLED), "状态：ENABLED / DISABLED，缺省 ENABLED"),
            "persistEnabled", bool("是否启用结果持久化（可选，默认 false）"),
            "persistTargetDataSourceId", string("持久化目标数据源 ID（可选）"),
            "persistTargetSchema", string("持久化目标 schema（可选）"),
            "persistTargetTable", string("持久化目标表（可选）"),
            "persistWriteMode", enumeration(
                List.of(AnalysisDataset.PERSIST_MODE_REPLACE, AnalysisDataset.PERSIST_MODE_APPEND),
                "持久化写入模式：REPLACE / APPEND（可选）"
            ),
            "persistCron", string("持久化任务 cron，留空表示仅手动执行（可选）")
        );
    }

    // ---------------------------------------------------------------- helpers

    private AnalysisDatasetDTO requireDataset(String id) {
        return datasetService
            .findOne(id)
            .orElseThrow(() -> new IllegalArgumentException("分析数据集不存在: " + id));
    }

    /**
     * 把入参搬到 DTO 上：只覆盖显式给出的字段，未给出的保持原值，
     * 因此既可用于新建，也可用于更新的部分合并。
     */
    private void applyDatasetFields(AnalysisDatasetDTO dto, Map<String, Object> args) {
        if (args.containsKey("name")) {
            dto.setName(str(args, "name"));
        }
        if (args.containsKey("code")) {
            dto.setCode(str(args, "code"));
        }
        if (args.containsKey("description")) {
            dto.setDescription(str(args, "description"));
        }
        if (args.containsKey("type")) {
            dto.setType(str(args, "type"));
        }
        if (args.containsKey("dataSourceId")) {
            dto.setDataSourceId(str(args, "dataSourceId"));
        }
        if (args.containsKey("directoryId")) {
            // 服务层约定：null 表示保持原目录，空字符串表示移动到未分类。
            String directoryId = str(args, "directoryId");
            dto.setDirectoryId(directoryId == null ? "" : directoryId);
        }
        if (args.containsKey("definition")) {
            dto.setDefinition(definitionJson(args.get("definition")));
        }
        if (args.containsKey("status")) {
            dto.setStatus(str(args, "status"));
        }
        if (args.containsKey("persistEnabled")) {
            dto.setPersistEnabled(boolVal(args, "persistEnabled", false));
        }
        if (args.containsKey("persistTargetDataSourceId")) {
            dto.setPersistTargetDataSourceId(str(args, "persistTargetDataSourceId"));
        }
        if (args.containsKey("persistTargetSchema")) {
            dto.setPersistTargetSchema(str(args, "persistTargetSchema"));
        }
        if (args.containsKey("persistTargetTable")) {
            dto.setPersistTargetTable(str(args, "persistTargetTable"));
        }
        if (args.containsKey("persistWriteMode")) {
            dto.setPersistWriteMode(str(args, "persistWriteMode"));
        }
        if (args.containsKey("persistCron")) {
            dto.setPersistCron(str(args, "persistCron"));
        }
    }

    /**
     * 兼容 definition 以 JSON 对象或 JSON 字符串两种形式传入。
     */
    private String definitionJson(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String text) {
            return text;
        }
        if (raw instanceof Map<?, ?> || raw instanceof List<?>) {
            try {
                return objectMapper.writeValueAsString(raw);
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("数据集定义序列化失败：" + e.getOriginalMessage());
            }
        }
        throw new IllegalArgumentException("参数 definition 需要是 JSON 对象或 JSON 字符串");
    }
}
