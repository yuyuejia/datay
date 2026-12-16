package com.data.datafusion.service.metric;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把指标业务限定改写进聚合表达式。
 *
 * <p>目标库支持 SQL 标准聚合 FILTER 子句时，改写为 {@code SUM(amount) FILTER (WHERE ...)}；
 * 不支持时（MySQL、Oracle、SQL Server 等）改写为等价的 {@code SUM(CASE WHEN ... THEN amount END)}，
 * 保证指标业务限定在所有数据源上都能生效。
 */
public final class MetricAggregateFilterRewriter {

    /** 支持业务限定下推的聚合函数。 */
    private static final Set<String> AGGREGATE_FUNCTIONS = Set.of(
        "SUM",
        "COUNT",
        "AVG",
        "MIN",
        "MAX",
        "STDDEV",
        "STDDEV_POP",
        "STDDEV_SAMP",
        "VAR_POP",
        "VAR_SAMP",
        "VARIANCE",
        "MEDIAN",
        "PRODUCT",
        "STRING_AGG",
        "GROUP_CONCAT",
        "LIST",
        "ARRAY_AGG",
        "ANY_VALUE",
        "FIRST",
        "LAST",
        "BIT_AND",
        "BIT_OR",
        "BOOL_AND",
        "BOOL_OR",
        "APPROX_COUNT_DISTINCT"
    );

    /** 聚合函数内部的分隔符 / 排序修饰子句。 */
    private static final Pattern AGGREGATE_MODIFIER = Pattern.compile("(?i)\\s+(?:ORDER\\s+BY|SEPARATOR)\\s+");

    private MetricAggregateFilterRewriter() {}

    /**
     * 使用聚合 FILTER 子句改写：{@code SUM(amount)} + {@code status = 'PAID'}
     * → {@code SUM(amount) FILTER (WHERE status = 'PAID')}。
     */
    public static String withFilterClause(String formula, String predicate) {
        String rewritten = rewrite(
            formula,
            predicate,
            (function, inner, filterPredicate) -> function + "(" + inner + ") FILTER (WHERE " + filterPredicate + ")"
        );
        return rewritten == null ? "(" + formula + ")" : "(" + rewritten + ")";
    }

    /**
     * 使用 {@code CASE WHEN} 改写：{@code SUM(amount)} + {@code status = 'PAID'}
     * → {@code SUM(CASE WHEN status = 'PAID' THEN amount END)}。
     */
    public static String withConditionalAggregate(String formula, String predicate) {
        String rewritten = rewrite(formula, predicate, (function, inner, filterPredicate) -> {
            String arguments = conditionalArguments(function, inner, filterPredicate);
            return arguments == null ? null : function + "(" + arguments + ")";
        });
        return rewritten == null ? "(" + formula + ")" : "(" + rewritten + ")";
    }

    /** 公式中是否包含可下推业务限定的聚合函数。 */
    public static boolean hasAggregateFunction(String formula) {
        if (formula == null || formula.isBlank()) {
            return false;
        }
        int index = 0;
        int length = formula.length();
        while (index < length) {
            char current = formula.charAt(index);
            if (isQuote(current)) {
                index = skipQuoted(formula, index);
                continue;
            }
            if (!isIdentifierStart(current)) {
                index++;
                continue;
            }
            int start = index;
            while (index < length && isIdentifierPart(formula.charAt(index))) {
                index++;
            }
            String word = formula.substring(start, index);
            int open = skipWhitespace(formula, index);
            if (open < length && formula.charAt(open) == '(' && isAggregateFunction(word)) {
                return true;
            }
        }
        return false;
    }

    private static String rewrite(String formula, String predicate, AggregateRewriter rewriter) {
        if (formula == null || formula.isBlank()) {
            return null;
        }
        StringBuilder result = new StringBuilder();
        int index = 0;
        int length = formula.length();
        boolean applied = false;
        while (index < length) {
            char current = formula.charAt(index);
            if (isQuote(current)) {
                int next = skipQuoted(formula, index);
                result.append(formula, index, next);
                index = next;
                continue;
            }
            if (!isIdentifierStart(current)) {
                result.append(current);
                index++;
                continue;
            }
            int start = index;
            while (index < length && isIdentifierPart(formula.charAt(index))) {
                index++;
            }
            String word = formula.substring(start, index);
            int open = skipWhitespace(formula, index);
            if (open < length && formula.charAt(open) == '(' && isAggregateFunction(word)) {
                int close = matchParenthesis(formula, open);
                if (close > open) {
                    String inner = formula.substring(open + 1, close);
                    String replacement = rewriter.rewrite(word, inner, predicate);
                    if (replacement != null) {
                        result.append(replacement);
                        applied = true;
                        index = close + 1;
                        continue;
                    }
                }
            }
            result.append(word);
        }
        return applied ? result.toString() : null;
    }

    private static String conditionalArguments(String function, String inner, String predicate) {
        String trimmed = inner == null ? "" : inner.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String upperFunction = function.toUpperCase(Locale.ROOT);
        boolean distinct =
            trimmed.regionMatches(true, 0, "DISTINCT", 0, "DISTINCT".length()) &&
            trimmed.length() > "DISTINCT".length() &&
            Character.isWhitespace(trimmed.charAt("DISTINCT".length()));
        String body = distinct ? trimmed.substring("DISTINCT".length()).trim() : trimmed;
        if (body.isEmpty()) {
            return null;
        }
        if ("COUNT".equals(upperFunction) && "*".equals(body)) {
            return "CASE WHEN " + predicate + " THEN 1 END";
        }
        List<String> arguments = splitArguments(body);
        if (arguments.isEmpty() || arguments.stream().anyMatch(String::isBlank)) {
            return null;
        }
        List<String> rewritten = new ArrayList<>();
        if (distinct && "COUNT".equals(upperFunction)) {
            // COUNT(DISTINCT a, b) 需要逐个参数包 CASE，NULL 组合行才会被排除。
            for (String argument : arguments) {
                rewritten.add(wrapValue(argument, predicate));
            }
        } else {
            rewritten.add(wrapValue(arguments.get(0), predicate));
            for (int i = 1; i < arguments.size(); i++) {
                rewritten.add(arguments.get(i).trim());
            }
        }
        String joined = String.join(", ", rewritten);
        return distinct ? "DISTINCT " + joined : joined;
    }

    /**
     * 包裹聚合函数的第一个参数，同时保留 {@code ORDER BY} / {@code SEPARATOR} 修饰子句的位置。
     */
    private static String wrapValue(String expression, String predicate) {
        String trimmed = expression == null ? "" : expression.trim();
        if (trimmed.isEmpty()) {
            return trimmed;
        }
        Matcher matcher = AGGREGATE_MODIFIER.matcher(trimmed);
        while (matcher.find()) {
            if (!isTopLevel(trimmed, matcher.start())) {
                continue;
            }
            String value = trimmed.substring(0, matcher.start()).trim();
            String modifier = trimmed.substring(matcher.start());
            return "CASE WHEN " + predicate + " THEN " + value + " END" + modifier;
        }
        return "CASE WHEN " + predicate + " THEN " + trimmed + " END";
    }

    private static List<String> splitArguments(String text) {
        List<String> arguments = new ArrayList<>();
        int depth = 0;
        int start = 0;
        int index = 0;
        while (index < text.length()) {
            char current = text.charAt(index);
            if (isQuote(current)) {
                index = skipQuoted(text, index);
                continue;
            }
            if (current == '(') {
                depth++;
            } else if (current == ')') {
                depth--;
            } else if (current == ',' && depth == 0) {
                arguments.add(text.substring(start, index).trim());
                start = index + 1;
            }
            index++;
        }
        arguments.add(text.substring(start).trim());
        return arguments;
    }

    private static boolean isTopLevel(String text, int position) {
        int depth = 0;
        int index = 0;
        while (index < position) {
            char current = text.charAt(index);
            if (isQuote(current)) {
                int next = skipQuoted(text, index);
                if (next > position) {
                    return false;
                }
                index = next;
                continue;
            }
            if (current == '(') {
                depth++;
            } else if (current == ')') {
                depth--;
            }
            index++;
        }
        return depth == 0;
    }

    private static boolean isAggregateFunction(String word) {
        return AGGREGATE_FUNCTIONS.contains(word.toUpperCase(Locale.ROOT));
    }

    private static boolean isIdentifierStart(char value) {
        return Character.isLetter(value) || value == '_';
    }

    private static boolean isIdentifierPart(char value) {
        return Character.isLetterOrDigit(value) || value == '_';
    }

    private static boolean isQuote(char value) {
        return value == '\'' || value == '"' || value == '`';
    }

    /** 跳过字符串字面量，支持连续两个引号转义。 */
    private static int skipQuoted(String text, int start) {
        char quote = text.charAt(start);
        int index = start + 1;
        while (index < text.length()) {
            char current = text.charAt(index);
            if (current == quote) {
                if (index + 1 < text.length() && text.charAt(index + 1) == quote) {
                    index += 2;
                    continue;
                }
                return index + 1;
            }
            index++;
        }
        return text.length();
    }

    private static int skipWhitespace(String text, int index) {
        int i = index;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    /** 返回与 {@code openIndex} 处左括号配对的右括号下标，找不到返回 -1。 */
    private static int matchParenthesis(String text, int openIndex) {
        int depth = 0;
        int index = openIndex;
        while (index < text.length()) {
            char current = text.charAt(index);
            if (isQuote(current)) {
                index = skipQuoted(text, index);
                continue;
            }
            if (current == '(') {
                depth++;
            } else if (current == ')') {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
            index++;
        }
        return -1;
    }

    @FunctionalInterface
    private interface AggregateRewriter {
        /** 返回改写后的聚合调用；返回 {@code null} 表示保持原样。 */
        String rewrite(String function, String inner, String predicate);
    }
}
