package com.data.datafusion.ai;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从模型回复中抽取最终 JavaScript 代码。
 *
 * <p>优先匹配带有 {@code js}/{@code javascript} 标注的围栏代码块，其次匹配任意包含
 * {@code process} 脚本契约的围栏代码块，最后对无围栏的裸脚本按 {@code function process}
 * 起点兜底截取，尽量剔除模型附带的自然语言说明。</p>
 */
public final class JavaScriptCodeExtractor {

    /** 匹配 ```js / ```javascript 围栏代码块。 */
    private static final Pattern JS_FENCE = Pattern.compile(
        "```(?:js|javascript|JavaScript|JS)[ \\t]*\\n?(.*?)```",
        Pattern.DOTALL
    );

    /** 匹配任意 ``` ... ``` 围栏代码块，作为未标注语言时的兜底。 */
    private static final Pattern ANY_FENCE = Pattern.compile("```[ \\t]*\\n?(.*?)```", Pattern.DOTALL);

    /** 裸代码起点：function process 声明或 process 函数表达式赋值。 */
    private static final Pattern CODE_START = Pattern.compile(
        "(?m)^[ \\t]*(?:function\\s+process\\s*\\(|(?:var|let|const)\\s+process\\s*=)"
    );

    /** 函数表达式形式的 process 定义。 */
    private static final Pattern PROCESS_ASSIGNMENT = Pattern.compile("\\b(?:var|let|const)\\s+process\\s*=");

    private JavaScriptCodeExtractor() {}

    /**
     * 抽取 JavaScript 代码，抽取失败时返回 null。
     */
    public static String extract(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }

        String fenced = firstFence(JS_FENCE, content);
        if (fenced == null) {
            fenced = firstFence(ANY_FENCE, content);
        }
        if (fenced != null) {
            return fenced.strip();
        }

        String bare = extractBare(content);
        return looksLikeJavaScript(bare) ? bare.strip() : null;
    }

    /**
     * 判断文本是否像一段 JS 脚本：包含 process 定义并涉及 flowFile。
     */
    public static boolean looksLikeJavaScript(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        boolean hasProcess = text.contains("function process") || PROCESS_ASSIGNMENT.matcher(text).find();
        boolean hasFlowFile = text.contains("flowFile") || text.contains("flow_file");
        return hasProcess && hasFlowFile;
    }

    private static String firstFence(Pattern pattern, String content) {
        Matcher matcher = pattern.matcher(content);
        while (matcher.find()) {
            String candidate = matcher.group(1);
            if (looksLikeJavaScript(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 无围栏时的兜底：从首个 process 定义截取到最后一个右花括号（或分号）。
     */
    private static String extractBare(String content) {
        Matcher matcher = CODE_START.matcher(content);
        if (!matcher.find()) {
            return null;
        }
        int start = matcher.start();
        int end = content.lastIndexOf('}');
        if (end <= start) {
            end = content.lastIndexOf(';');
        }
        if (end <= start) {
            return null;
        }
        return content.substring(start, end + 1);
    }
}
