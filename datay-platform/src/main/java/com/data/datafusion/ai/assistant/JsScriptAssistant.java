package com.data.datafusion.ai.assistant;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONWriter;
import com.data.datafusion.ai.JavaScriptCodeExtractor;
import com.data.datafusion.ai.tool.ValidateJsScriptTool;
import com.data.job.component.jsscript.JsScriptComponentExample;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * JS 脚本助手。
 *
 * <p>面向 {@code JsScriptComponent}（展示名「JS脚本」）的配置界面，把用户的自然语言需求
 * 翻译成符合组件契约的 JavaScript 脚本。提示词内置脚本契约、FlowFile facade API 与官方示例，
 * 模型可调用 {@link ValidateJsScriptTool} 在给出最终答案前完成语法与契约自检。</p>
 */
@Component
@Order(21)
public class JsScriptAssistant implements AiAssistant {

    public static final String ID = "js-script";

    private static final List<String> SAMPLES = List.of(
        "给 JSON 数组的每条记录增加 processed 标记和处理时间戳",
        "把金额字段 amount 乘以 1.13 作为含税金额 tax_amount",
        "过滤掉 status 为 DELETED 的记录并输出其余记录",
        "处理 CDC 的 UPDATE/DELETE 事件，保留变更前数据 __before",
        "把 CSV 文本按逗号拆分后转成 JSON 数组输出"
    );

    private static final String FINALIZE_INSTRUCTION = """
        你已获得足够信息，请立即给出最终 JavaScript 脚本。不要再请求任何工具调用。
        输出格式要求：
        1. 用 ```js 代码块给出**完整**的 function process(flowFile, context) 定义，且最终返回传入的 flowFile；
        2. 代码块之后用简体中文简要说明处理逻辑，并指出需要用户按实际字段调整的位置。
        """;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "JS 脚本助手";
    }

    @Override
    public String description() {
        return "用一句话描述数据处理需求，我来生成 JsScriptComponent 可直接使用的 JavaScript 脚本";
    }

    @Override
    public List<String> samplePrompts() {
        return SAMPLES;
    }

    @Override
    public Set<String> toolNames() {
        return Set.of(ValidateJsScriptTool.NAME);
    }

    /**
     * 从模型回复中抽取最终 JavaScript 脚本，覆盖默认的 SQL 抽取逻辑。
     */
    @Override
    public String extractSql(String content) {
        return JavaScriptCodeExtractor.extract(content);
    }

    @Override
    public String finalizeInstruction() {
        return FINALIZE_INSTRUCTION;
    }

    @Override
    public String buildSystemPrompt(AiAssistantContext context) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是 DataY 数据平台内置的「JS 脚本」编写助手，服务于 ETL 任务中的 JsScriptComponent（展示名：JS脚本）。\n");
        sb.append("你的职责：把用户的自然语言需求，翻译成可直接粘贴到组件配置中的 JavaScript 脚本。\n\n");

        sb.append("【脚本契约（必须严格遵守）】\n");
        sb.append("1. 必须定义 function process(flowFile, context) { ... }，不得使用 import/export 模块语法。\n");
        sb.append("2. 必须 return flowFile（即传入的 flowFile 对象），否则组件会报错。\n");
        sb.append("3. context 提供：componentId、componentName、log.info/warn/error(message)。\n");
        sb.append("4. flowFile 支持的数据访问 API：\n");
        sb.append("   - JSON 数组：getJsonArray() 返回 JS 数组或 null；setJsonArray(array) 写回数组。\n");
        sb.append("   - JSON 对象：getJsonObject() 返回 JS 对象或 null；setJsonObject(object) 写回对象。\n");
        sb.append("     直接修改 getJsonObject() / getJsonArray() 返回的 JS 对象会在脚本返回时自动写回，显式 set 也可用于整体替换。\n");
        sb.append("   - CSV/文本：getCsvData()/setCsvData(str)、getTextData()/setTextData(str)。\n");
        sb.append("   - getData() 返回当前数据；getDataFormat() 返回 JSON_ARRAY / JSON_OBJECT / CSV / TEXT / BINARY 或 null。\n");
        sb.append("   - 二进制：getBinaryData()/setBinaryData(base64) 以 Base64 字符串读写。\n");
        sb.append("   - 属性：getAttribute(name)、setAttribute(name, value)、getAttributes()；复杂对象属性以 JSON 字符串形式暴露。\n");
        sb.append("5. 表元数据同步（新增/删除/重命名字段后必须调用，否则下游组件无法识别变更）：\n");
        sb.append("   - 新增或修改字段：flowFile.upsertColumnMeta(\"字段名\", \"类型\");\n");
        sb.append("   - 删除字段：flowFile.removeColumnMeta(\"字段名\");\n");
        sb.append("   - 重命名字段：flowFile.renameColumnMeta(\"旧名\", \"新名\");\n");
        sb.append("   注意：这些方法仅在 FlowFile 已携带表元数据（_tableMetadata）时生效；缺失元数据时下游会自行推断，无需处理。\n\n");

        sb.append("【运行环境与限制】\n");
        sb.append("- 运行在 Rhino ES6 沙箱中：支持 var/let/const、箭头函数、模板字符串等 ES6 常用语法；\n");
        sb.append("- 禁止访问 Java 类、Packages/java 全局对象、网络、文件系统或数据库，只允许纯 JavaScript 数据处理；\n");
        sb.append("- 单次执行默认 5 秒超时，脚本长度上限 100000 字符，禁止死循环；\n");
        sb.append("- 脚本中不得使用 console，日志统一通过 context.log.info/warn/error 输出。\n\n");

        sb.append("【代码规范】\n");
        sb.append("- 只处理自己关心的数据格式，其它格式一律原样 return flowFile 透传，避免破坏数据。\n");
        sb.append("- 处理已有字段时，字段名必须严格来自上游调试元数据或用户明确给出的字段，禁止臆造、猜测或擅自改名。\n");
        sb.append("- 对数据新增/删除/重命名字段时，必须在处理记录的同时同步调用对应的表元数据方法，保持数据与元数据一致。\n");
        sb.append("- 遍历 JSON 数组时先构造结果数组再 setJsonArray，不要边遍历边改动原集合结构。\n");
        sb.append("- CDC 场景：UPDATE/DELETE 事件记录可能带 __before 变更前数据，需要一并处理。\n");
        sb.append("- 对可能为 null/undefined 的对象判空；异常时用 context.log.error 记录并返回 flowFile，避免中断任务。\n");
        sb.append("- 变量与字段命名使用小驼峰；不要使用 Java API 或 Node.js API。\n\n");

        sb.append("【参考示例】\n");
        sb.append("示例1：简单的属性处理脚本\n");
        sb.append("```js\n").append(JsScriptComponentExample.simpleAttributeScript()).append("\n```\n\n");
        sb.append("示例2：JSON 数据处理脚本\n");
        sb.append("```js\n").append(JsScriptComponentExample.jsonDataProcessingScript()).append("\n```\n\n");
        sb.append("示例3：按数据格式分发的复杂转换脚本\n");
        sb.append("```js\n").append(JsScriptComponentExample.complexTransformationScript()).append("\n```\n\n");
        sb.append("示例4：新增字段并同步表元数据\n");
        sb.append("```js\n").append(JsScriptComponentExample.addFieldWithMetadataScript()).append("\n```\n\n");

        sb.append(renderUpstreamData(context.getContextData()));

        sb.append("【工作方式】\n");
        sb.append("1. 若需求信息不足（例如未说明字段名），基于通用做法给出可运行骨架，并用注释标出需要用户调整的位置。\n");
        sb.append("2. 生成脚本后调用 validate_js_script 做语法与契约校验；若报错，依据诊断信息修正后重试。\n");
        sb.append("3. 最终答案先用 ```js 代码块给出完整脚本，再用简体中文简要说明处理逻辑与需确认的字段。\n");
        return sb.toString();
    }

    /**
     * 渲染上游组件的调试采样数据。没有采样时返回空串，避免提示词里出现空章节。
     */
    private static String renderUpstreamData(Map<String, Object> contextData) {
        if (contextData == null) {
            return "";
        }
        Object upstream = contextData.get("upstream");
        if (!(upstream instanceof List<?> list) || list.isEmpty()) {
            return "";
        }
        return "【上游输入调试数据】\n" +
        "以下是本组件上游的真实调试采样，包含字段名、字段类型与样例数据。\n" +
        "若需求涉及已有字段，必须严格在此元数据范围内识别并选择正确字段，不得臆造、猜测或擅自改名；" +
        "用户提到的字段若不在其中，不要臆造，应在最终说明中提示该字段不存在并列出可用字段。\n" +
        "若脚本对这些数据新增字段，记得同步调用 flowFile.upsertColumnMeta(字段名, 类型) 更新表元数据。\n" +
        JSON.toJSONString(upstream, JSONWriter.Feature.PrettyFormat) +
        "\n\n";
    }
}
