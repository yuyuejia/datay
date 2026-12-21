package com.data.datafusion.ai.tool;

import com.data.job.component.jsscript.JsScriptEngine;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * JS 脚本校验工具（只读）。
 *
 * <p>复用 {@link JsScriptEngine} 的沙箱编译能力，让模型在给出最终脚本前做一次语法与契约自检：
 * 脚本必须能通过 Rhino 语法编译并声明 {@code function process(flowFile, context)}。
 * 工具不会执行脚本，也不会产生任何副作用。</p>
 */
@Component
public class ValidateJsScriptTool implements AiTool {

    /** 工具名常量，供助手显式声明工具集合时引用，避免字符串拼写漂移。 */
    public static final String NAME = "validate_js_script";

    private static final Logger LOG = LoggerFactory.getLogger(ValidateJsScriptTool.class);

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return """
            校验一段 JsScriptComponent 脚本能否通过语法编译并满足脚本契约。工具不会执行脚本，也不会产生任何副作用：
            - 脚本必须定义 function process(flowFile, context) 并返回传入的 flowFile 对象；
            - 校验通过返回 valid=true；失败返回 valid=false 及行号、错误原因。
            请在给出最终脚本前调用本工具自检，若校验失败请依据报错修改后重试。
            """;
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        Map<String, Object> props = new LinkedHashMap<>();
        Map<String, Object> code = new LinkedHashMap<>();
        code.put("type", "string");
        code.put("description", "待校验的完整 JavaScript 脚本源码");
        props.put("code", code);
        schema.put("properties", props);
        schema.put("required", List.of("code"));
        return schema;
    }

    @Override
    public Object execute(Map<String, Object> arguments, AiToolContext context) {
        String code = arguments == null || arguments.get("code") == null
            ? null
            : String.valueOf(arguments.get("code"));

        Map<String, Object> result = new LinkedHashMap<>();
        if (code == null || code.isBlank()) {
            result.put("valid", false);
            result.put("error", "脚本源码不能为空");
            return result;
        }

        try {
            new JsScriptEngine().validateScript(code);
            result.put("valid", true);
            result.put("message", "脚本语法校验通过");
        } catch (Exception e) {
            LOG.debug("AI tool validate_js_script rejected script: {}", e.getMessage());
            result.put("valid", false);
            result.put("error", e.getMessage());
        }
        return result;
    }
}
