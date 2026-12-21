package com.data.datafusion.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class JavaScriptCodeExtractorTest {

    private static final String SCRIPT = """
        function process(flowFile, context) {
            flowFile.setAttribute("processed", true);
            return flowFile;
        }
        """;

    @Test
    void extractsJavaScriptFencedBlock() {
        String content = "下面是脚本：\n\n```javascript\n" + SCRIPT + "```\n说明：直接使用即可。";
        assertThat(JavaScriptCodeExtractor.extract(content)).isEqualTo(SCRIPT.strip());
    }

    @Test
    void extractsJsFencedBlock() {
        String content = "下面是脚本：\n\n```js\n" + SCRIPT + "```";
        assertThat(JavaScriptCodeExtractor.extract(content)).isEqualTo(SCRIPT.strip());
    }

    @Test
    void skipsNonJavaScriptFenceBeforeJsFence() {
        String content = "先看结构：\n\n```text\nnot code\n```\n\n```js\n" + SCRIPT + "```";
        assertThat(JavaScriptCodeExtractor.extract(content)).isEqualTo(SCRIPT.strip());
    }

    @Test
    void extractsBareScriptWhenNoFence() {
        String content = "生成的脚本如下：\n" + SCRIPT + "\n以上脚本已完成处理。";

        String code = JavaScriptCodeExtractor.extract(content);

        assertThat(code).startsWith("function process(flowFile, context)");
        assertThat(code).endsWith("}");
        assertThat(code).doesNotContain("生成的脚本如下");
        assertThat(code).doesNotContain("以上脚本已完成处理");
    }

    @Test
    void returnsNullWhenNoJavaScriptPresent() {
        assertThat(JavaScriptCodeExtractor.extract("这里没有代码")).isNull();
        assertThat(JavaScriptCodeExtractor.extract("```sql\nSELECT 1\n```")).isNull();
        assertThat(JavaScriptCodeExtractor.extract(null)).isNull();
    }
}
