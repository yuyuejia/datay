package com.data.job.component;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.expression.ParameterUtil;
import com.data.job.ComponentField;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 全局变量组件。
 *
 * <p>接收上游 FlowFile，按配置解析变量值并写入当前任务的全局变量表。下游组件可以在
 * 文本类配置项中使用 {@code ${变量名}} 引用这些变量，例如认证接口获取 token 后，
 * 下游 HTTP 请求头写成 {@code Authorization: Bearer ${token}}。</p>
 *
 * <p>变量值支持动态参数：{@code ${字段名}} 取上游数据字段，{@code ${attr:属性名}} 取
 * FlowFile 属性，{@code #{...}} 取内置参数。未解析成功的变量值会直接报错，避免把
 * {@code ${access_token}} 原样写入全局变量。</p>
 *
 * <p>配置示例：</p>
 * <pre>
 * {
 *   "variables": [
 *     { "name": "token", "value": "${access_token}" }
 *   ]
 * }
 * </pre>
 *
 * <p>全局变量仅在本次任务运行期内有效，不写入检查点状态。组件会等待上游 FlowFile 到达后
 * 才设置变量，因此使用变量的组件应位于本组件的下游。</p>
 */
@ComponentRegister(
    value = "GlobalVariable",
    name = "全局变量",
    group = "数据处理",
    desc = "接收上游数据并按动态参数设置任务级全局变量，供下游组件通过 ${变量名} 引用，可用于 HTTP token 等运行期参数传递。",
    order = 23
)
public class GlobalVariable extends FlowComponent {

    /** 变量名允许的字符：字母、数字、下划线、点、中划线。 */
    private static final Pattern VARIABLE_NAME_PATTERN = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]*");

    /** 保留变量名，避免覆盖动态参数的内置数据对象。 */
    private static final Set<String> RESERVED_NAMES = Set.of("FLOW_FILE_DATA", "ROW_DATA");

    /** 需要设置的全局变量列表。 */
    @ComponentField(
        label = "全局变量",
        type = ComponentFieldType.CUSTOM,
        customComponent = "GlobalVariableField",
        group = "基础配置",
        order = 10,
        required = true,
        help = "变量名唯一；值支持 ${字段名}、${attr:属性名}、#{...} 等动态参数。设置后下游组件可用 ${变量名} 引用。"
    )
    private Object variables = new ArrayList<>();

    public GlobalVariable() {
        setType(ComponentType.OPERATOR);
    }

    @Override
    public void execute(FlowFile flowFile) {
        // 结束信号交由基类统一广播
        if (flowFile.getAttribute("_end") != null) {
            return;
        }

        if (getContext() == null) {
            throw new IllegalStateException("全局变量组件缺少执行上下文");
        }
        List<VariableDefinition> definitions = getVariableDefinitions();
        if (definitions.isEmpty()) {
            throw new IllegalArgumentException("全局变量组件未配置变量");
        }

        Map<String, Object> rowVariables = buildRowVariables(flowFile);
        Set<String> configuredNames = new HashSet<>();
        List<String> appliedNames = new ArrayList<>(definitions.size());

        for (VariableDefinition variable : definitions) {
            String name = validateVariableName(variable);
            if (!configuredNames.add(name)) {
                throw new IllegalArgumentException("全局变量名重复: " + name);
            }

            String template = variable.getValue() == null ? "" : variable.getValue();
            ParameterUtil.ReplacementResult result =
                ParameterUtil.replaceParametersStrict(template, flowFile, rowVariables, getContext());
            if (result.hasUnresolved()) {
                throw new IllegalArgumentException(
                    "全局变量 [" + name + "] 的值存在未解析的动态参数: "
                        + result.getUnresolvedParameters()
                        + "，模板: "
                        + template
                );
            }

            getContext().putGlobalVariable(name, result.getText());
            appliedNames.add(name);
        }

        // 只记录变量名，不记录变量值，避免 token 等敏感信息落日志
        logInfo("已设置全局变量: " + String.join(", ", appliedNames));

        // 无上游的静态变量组件由框架产生 _start 信号，不应把该信号继续下发给下游
        if (flowFile.getAttribute("_start") == null) {
            writeRecords(flowFile);
        }
    }

    /**
     * 构造上游数据变量：JSON 对象取全部顶层字段；JSON 数组默认取第一行。
     */
    private Map<String, Object> buildRowVariables(FlowFile flowFile) {
        Map<String, Object> variables = new LinkedHashMap<>();
        Object root = resolveRootData(flowFile);

        Object row = null;
        if (root instanceof JSONObject) {
            JSONObject object = (JSONObject) root;
            variables.putAll(object);
            row = object;
        } else if (root instanceof JSONArray) {
            JSONArray array = (JSONArray) root;
            if (array.size() > 1) {
                logWarn("上游数据包含 " + array.size() + " 行，全局变量默认取第一行解析；如需精确取值请在上游先做 JSONPath 提取");
            }
            if (!array.isEmpty()) {
                row = array.get(0);
                if (row instanceof JSONObject) {
                    variables.putAll((JSONObject) row);
                }
            }
        } else if (root != null) {
            row = root;
        }

        if (row != null) {
            variables.put("FLOW_FILE_DATA", row);
            variables.put("ROW_DATA", row);
        }
        return variables;
    }

    /**
     * 解析上游数据：JSON 对象/数组直接使用，文本格式尝试按 JSON 解析。
     */
    private Object resolveRootData(FlowFile flowFile) {
        Object data = flowFile.getData();
        if (data instanceof JSONObject || data instanceof JSONArray) {
            return data;
        }
        if (data instanceof String) {
            String text = ((String) data).trim();
            if (text.startsWith("{") || text.startsWith("[")) {
                try {
                    return JSON.parse(text);
                } catch (Exception ignored) {
                    // 非 JSON 文本按普通数据变量处理
                }
            }
        }
        return data;
    }

    /**
     * 校验变量名，返回去除首尾空白后的名称。
     */
    private String validateVariableName(VariableDefinition variable) {
        String name = variable == null || variable.getName() == null ? "" : variable.getName().trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("全局变量名不能为空");
        }
        if (RESERVED_NAMES.contains(name)) {
            throw new IllegalArgumentException("全局变量名不能使用保留名: " + name);
        }
        if (!VARIABLE_NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException(
                "全局变量名不合法: " + name + "，只能包含字母、数字、下划线、点和中划线，且不能以点或中划线开头"
            );
        }
        return name;
    }

    /**
     * 规范化前端/任务 JSON 传入的变量配置，兼容数组与对象两种写法。
     */
    private List<VariableDefinition> normalizeVariables(Object raw) {
        List<VariableDefinition> result = new ArrayList<>();
        if (raw == null) {
            return result;
        }
        if (raw instanceof String) {
            String text = ((String) raw).trim();
            if (text.isEmpty()) {
                return result;
            }
            try {
                return normalizeVariables(JSON.parse(text));
            } catch (Exception e) {
                throw new IllegalArgumentException("全局变量配置不是有效的 JSON: " + e.getMessage(), e);
            }
        }
        if (raw instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) raw).entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                result.add(new VariableDefinition(String.valueOf(entry.getKey()), entry.getValue() == null ? "" : String.valueOf(entry.getValue())));
            }
            return result;
        }
        if (raw instanceof Collection) {
            for (Object item : (Collection<?>) raw) {
                if (item instanceof VariableDefinition) {
                    VariableDefinition definition = (VariableDefinition) item;
                    result.add(new VariableDefinition(definition.getName(), definition.getValue()));
                } else if (item instanceof Map) {
                    Map<?, ?> map = (Map<?, ?>) item;
                    Object name = firstNonNull(map.get("name"), map.get("key"), map.get("variable"));
                    Object value = map.get("value");
                    if (name == null) {
                        continue;
                    }
                    result.add(new VariableDefinition(String.valueOf(name), value == null ? "" : String.valueOf(value)));
                }
            }
        }
        return result;
    }

    private Object firstNonNull(Object... values) {
        for (Object value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    public Object getVariables() {
        return variables;
    }

    public void setVariables(Object variables) {
        this.variables = variables;
    }

    /**
     * 获取规范化后的变量定义列表。
     */
    public List<VariableDefinition> getVariableDefinitions() {
        return normalizeVariables(variables);
    }

    /**
     * 单个全局变量配置。
     */
    public static class VariableDefinition {

        private String name;

        private String value;

        public VariableDefinition() {}

        public VariableDefinition(String name, String value) {
            this.name = name;
            this.value = value;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getValue() {
            return value;
        }

        public void setValue(String value) {
            this.value = value;
        }
    }
}
