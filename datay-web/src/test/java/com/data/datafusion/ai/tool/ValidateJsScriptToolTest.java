package com.data.datafusion.ai.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ValidateJsScriptToolTest {

    private final ValidateJsScriptTool tool = new ValidateJsScriptTool();

    @Test
    void exposesExpectedMetadata() {
        assertThat(tool.name()).isEqualTo("validate_js_script");
        assertThat(tool.mutating()).isFalse();
        assertThat(tool.parametersSchema()).containsKey("properties");
    }

    @Test
    void acceptsValidScript() {
        Map<String, Object> result = (Map<String, Object>) tool.execute(
            Map.of("code", "function process(flowFile, context) {\n  return flowFile;\n}"),
            null
        );
        assertThat(result).containsEntry("valid", true);
    }

    @Test
    void rejectsSyntaxErrorWithLineInfo() {
        Map<String, Object> result = (Map<String, Object>) tool.execute(
            Map.of("code", "function process(flowFile, context) {\n  var x = ;\n}"),
            null
        );
        assertThat(result).containsEntry("valid", false);
        assertThat(String.valueOf(result.get("error"))).contains("语法错误").contains("第 2 行");
    }

    @Test
    void rejectsScriptMissingProcessFunction() {
        Map<String, Object> result = (Map<String, Object>) tool.execute(
            Map.of("code", "var value = 1;"),
            null
        );
        assertThat(result).containsEntry("valid", false);
        assertThat(String.valueOf(result.get("error"))).contains("function process");
    }

    @Test
    void rejectsBlankScript() {
        Map<String, Object> result = (Map<String, Object>) tool.execute(Map.of("code", " "), null);
        assertThat(result).containsEntry("valid", false);
        assertThat(result).containsKey("error");
    }
}
