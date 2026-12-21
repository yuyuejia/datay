package com.data.job.component.jsscript;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONReader;
import com.data.job.Component;
import com.data.job.FlowFile;
import java.util.Base64;
import java.util.Map;
import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.Callable;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.NativeJSON;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Undefined;

/**
 * JS 脚本执行上下文。
 *
 * <p>向脚本暴露纯 JavaScript 风格的 {@code flowFile} 与 {@code context} 对象，
 * 不直接暴露 Java 对象，避免脚本绕过沙箱访问 Java 类、文件系统或网络。</p>
 */
public class JsScriptContext {

    /** 单个 FlowFile 序列化输出上限（字符数），防止脚本构造超大对象耗尽内存。 */
    static final int MAX_OUTPUT_LENGTH = 16 * 1024 * 1024;

    private static final String FORMAT_JSON_ARRAY = "JSON_ARRAY";
    private static final String FORMAT_JSON_OBJECT = "JSON_OBJECT";
    private static final String FORMAT_CSV = "CSV";
    private static final String FORMAT_TEXT = "TEXT";
    private static final String FORMAT_BINARY = "BINARY";

    private static final Callable IDENTITY_REVIVER = (cx, scope, thisObj, args) ->
        args != null && args.length > 1 ? args[1] : Undefined.instance;

    private final FlowFile flowFile;
    private final Component component;

    private FlowFileFacade flowFileFacade;
    private NativeObject flowFileObject;

    public JsScriptContext(FlowFile flowFile, Component component) {
        this.flowFile = flowFile;
        this.component = component;
    }

    /**
     * 创建暴露给脚本的 flowFile 安全 facade。
     */
    public Scriptable createFlowFileObject(Context cx, Scriptable scope) {
        if (flowFileObject == null) {
            flowFileFacade = new FlowFileFacade(cx, scope, flowFile);
            flowFileObject = flowFileFacade.getObject();
        }
        return flowFileObject;
    }

    /**
     * 创建暴露给脚本的 context 对象（组件信息与日志函数）。
     */
    public Scriptable createContextObject() {
        NativeObject context = new NativeObject();
        putProperty(context, "componentId", component.getId());
        putProperty(context, "componentName", component.getName());

        NativeObject log = new NativeObject();
        putFunction(log, "info", (cx, scope, args) -> {
            component.logInfo(logMessage(args));
            return Undefined.instance;
        });
        putFunction(log, "warn", (cx, scope, args) -> {
            component.logWarn(logMessage(args));
            return Undefined.instance;
        });
        putFunction(log, "error", (cx, scope, args) -> {
            component.logError(logMessage(args));
            return Undefined.instance;
        });
        putProperty(context, "log", log);
        return context;
    }

    /**
     * 脚本成功返回后，把 facade 中的 JS 数据同步回 FlowFile。
     */
    public void persist(Context cx, Scriptable scope) {
        if (flowFileFacade != null) {
            flowFileFacade.persist(cx, scope);
        }
    }

    private static String logMessage(Object[] args) {
        if (args == null || args.length == 0) {
            return "";
        }
        return Context.toString(args[0]);
    }

    private static void putProperty(NativeObject target, String name, Object value) {
        target.put(name, target, value);
    }

    private static void putFunction(NativeObject target, String name, ScriptFunction function) {
        target.put(
            name,
            target,
            new BaseFunction() {
                @Override
                public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                    return function.apply(cx, scope, args == null ? new Object[0] : args);
                }
            }
        );
    }

    private static Object arg(Object[] args, int index) {
        return args != null && args.length > index ? args[index] : Undefined.instance;
    }

    private static String stringArg(Object[] args, int index) {
        Object value = arg(args, index);
        if (value == null || Undefined.isUndefined(value)) {
            return null;
        }
        return Context.toString(value);
    }

    @FunctionalInterface
    private interface ScriptFunction {
        Object apply(Context cx, Scriptable scope, Object[] args);
    }

    /**
     * FlowFile 的安全 JS facade：数据保存在 JS 对象中，脚本返回前统一写回。
     */
    private final class FlowFileFacade {

        private final NativeObject jsObject = new NativeObject();
        private String format;
        private Object jsData;

        private FlowFileFacade(Context cx, Scriptable scope, FlowFile source) {
            this.format = source.getDataFormat() == null ? null : source.getDataFormat().name();
            this.jsData = loadInitialData(cx, scope, source);
            bindGetSet(cx, scope);
            bindAttributes();
            bindMetadata();
        }

        private NativeObject getObject() {
            return jsObject;
        }

        private Object loadInitialData(Context cx, Scriptable scope, FlowFile source) {
            if (format == null) {
                return null;
            }
            switch (format) {
                case FORMAT_JSON_ARRAY:
                    return source.getJsonArray() == null
                        ? null
                        : parseJson(cx, scope, JSON.toJSONString(source.getJsonArray()));
                case FORMAT_JSON_OBJECT:
                    return source.getJsonObject() == null
                        ? null
                        : parseJson(cx, scope, JSON.toJSONString(source.getJsonObject()));
                case FORMAT_CSV:
                    return source.getCsvData();
                case FORMAT_TEXT:
                    return source.getTextData();
                case FORMAT_BINARY:
                    return source.getBinaryData() == null
                        ? null
                        : Base64.getEncoder().encodeToString(source.getBinaryData());
                default:
                    return null;
            }
        }

        private void bindGetSet(Context cx, Scriptable scope) {
            putFunction(jsObject, "getJsonArray", (callCx, callScope, args) ->
                FORMAT_JSON_ARRAY.equals(format) ? jsData : null
            );
            putFunction(jsObject, "setJsonArray", (callCx, callScope, args) -> {
                Object value = arg(args, 0);
                if (value == null || Undefined.isUndefined(value)) {
                    if (value == null) {
                        format = FORMAT_JSON_ARRAY;
                        jsData = null;
                        return Undefined.instance;
                    }
                    throw Context.reportRuntimeError("setJsonArray 参数必须是数组或 null");
                }
                String json = stringify(callCx, callScope, value);
                if (json == null || !json.trim().startsWith("[")) {
                    throw Context.reportRuntimeError("setJsonArray 参数必须是数组");
                }
                try {
                    if (JSON.parseArray(json) == null) {
                        throw Context.reportRuntimeError("setJsonArray 参数必须是数组");
                    }
                } catch (RuntimeException e) {
                    throw Context.reportRuntimeError("setJsonArray 参数必须是数组");
                }
                format = FORMAT_JSON_ARRAY;
                jsData = value;
                return Undefined.instance;
            });

            putFunction(jsObject, "getJsonObject", (callCx, callScope, args) ->
                FORMAT_JSON_OBJECT.equals(format) ? jsData : null
            );
            putFunction(jsObject, "setJsonObject", (callCx, callScope, args) -> {
                Object value = arg(args, 0);
                if (value == null || Undefined.isUndefined(value)) {
                    if (value == null) {
                        format = FORMAT_JSON_OBJECT;
                        jsData = null;
                        return Undefined.instance;
                    }
                    throw Context.reportRuntimeError("setJsonObject 参数必须是对象或 null");
                }
                String json = stringify(callCx, callScope, value);
                if (json == null || !json.trim().startsWith("{")) {
                    throw Context.reportRuntimeError("setJsonObject 参数必须是对象");
                }
                try {
                    if (JSON.parseObject(json) == null) {
                        throw Context.reportRuntimeError("setJsonObject 参数必须是对象");
                    }
                } catch (RuntimeException e) {
                    throw Context.reportRuntimeError("setJsonObject 参数必须是对象");
                }
                format = FORMAT_JSON_OBJECT;
                jsData = value;
                return Undefined.instance;
            });

            putFunction(jsObject, "getDataFormat", (callCx, callScope, args) -> format);
            putFunction(jsObject, "getData", (callCx, callScope, args) -> jsData);

            putFunction(jsObject, "getCsvData", (callCx, callScope, args) ->
                FORMAT_CSV.equals(format) ? jsData : null
            );
            putFunction(jsObject, "setCsvData", (callCx, callScope, args) -> {
                format = FORMAT_CSV;
                jsData = stringArg(args, 0);
                return Undefined.instance;
            });

            putFunction(jsObject, "getTextData", (callCx, callScope, args) ->
                FORMAT_TEXT.equals(format) ? jsData : null
            );
            putFunction(jsObject, "setTextData", (callCx, callScope, args) -> {
                format = FORMAT_TEXT;
                jsData = stringArg(args, 0);
                return Undefined.instance;
            });

            // 二进制数据以 Base64 字符串读写，避免向脚本暴露 byte[]
            putFunction(jsObject, "getBinaryData", (callCx, callScope, args) ->
                FORMAT_BINARY.equals(format) ? jsData : null
            );
            putFunction(jsObject, "setBinaryData", (callCx, callScope, args) -> {
                String value = stringArg(args, 0);
                if (value != null) {
                    try {
                        Base64.getDecoder().decode(value);
                    } catch (IllegalArgumentException e) {
                        throw Context.reportRuntimeError("setBinaryData 参数必须是合法的 Base64 字符串");
                    }
                }
                format = FORMAT_BINARY;
                jsData = value;
                return Undefined.instance;
            });
        }

        private void bindAttributes() {
            putFunction(jsObject, "getAttribute", (callCx, callScope, args) -> {
                String key = stringArg(args, 0);
                if (key == null) {
                    return null;
                }
                return toScriptValue(flowFile.getAttribute(key));
            });
            putFunction(jsObject, "setAttribute", (callCx, callScope, args) -> {
                String key = stringArg(args, 0);
                if (key == null) {
                    throw Context.reportRuntimeError("setAttribute 第一个参数（属性名）不能为空");
                }
                Object value = arg(args, 1);
                flowFile.setAttribute(key, toJavaAttributeValue(callCx, callScope, value));
                return Undefined.instance;
            });
            putFunction(jsObject, "getAttributes", (callCx, callScope, args) -> {
                NativeObject attributes = new NativeObject();
                for (Map.Entry<String, Object> entry : flowFile.getAttributeMap().entrySet()) {
                    putProperty(attributes, entry.getKey(), toScriptValue(entry.getValue()));
                }
                return attributes;
            });
        }

        private void bindMetadata() {
            putFunction(jsObject, "upsertColumnMeta", (callCx, callScope, args) -> {
                flowFile.upsertColumnMeta(stringArg(args, 0), stringArg(args, 1));
                return Undefined.instance;
            });
            putFunction(jsObject, "removeColumnMeta", (callCx, callScope, args) -> {
                flowFile.removeColumnMeta(stringArg(args, 0));
                return Undefined.instance;
            });
            putFunction(jsObject, "renameColumnMeta", (callCx, callScope, args) -> {
                flowFile.renameColumnMeta(stringArg(args, 0), stringArg(args, 1));
                return Undefined.instance;
            });
        }

        /**
         * 只把字符串、数字、布尔值直接写入属性；其它结构序列化为 JSON 字符串。
         */
        private Object toJavaAttributeValue(Context callCx, Scriptable callScope, Object value) {
            if (value == null || Undefined.isUndefined(value)) {
                return null;
            }
            if (value instanceof CharSequence) {
                return Context.toString(value);
            }
            if (value instanceof Boolean) {
                return value;
            }
            if (value instanceof Number) {
                double number = ((Number) value).doubleValue();
                if (!Double.isNaN(number) && !Double.isInfinite(number) && number == Math.rint(number)
                    && number >= Long.MIN_VALUE && number <= Long.MAX_VALUE) {
                    return (long) number;
                }
                return number;
            }
            return stringify(callCx, callScope, value);
        }

        /**
         * 读取属性时只暴露基础类型；Java 对象/集合统一转为 JSON 字符串，避免泄露内部对象。
         */
        private Object toScriptValue(Object value) {
            if (value == null) {
                return null;
            }
            if (value instanceof CharSequence || value instanceof Boolean) {
                return value;
            }
            if (value instanceof Number) {
                return ((Number) value).doubleValue();
            }
            return JSON.toJSONString(value);
        }

        private void persist(Context callCx, Scriptable callScope) {
            if (format == null) {
                return;
            }
            switch (format) {
                case FORMAT_JSON_ARRAY:
                    if (jsData == null || Undefined.isUndefined(jsData)) {
                        flowFile.setJsonArray(null);
                    } else {
                        String json = stringifyChecked(callCx, callScope, jsData);
                        JSONArray array;
                        try {
                            array = JSON.parseArray(json, JSONReader.Feature.UseDoubleForDecimals);
                        } catch (Exception e) {
                            throw new IllegalStateException("JSON数组数据无法序列化: " + e.getMessage(), e);
                        }
                        if (array == null) {
                            throw new IllegalStateException("JSON数组数据无法序列化");
                        }
                        flowFile.setJsonArray(array);
                    }
                    break;
                case FORMAT_JSON_OBJECT:
                    if (jsData == null || Undefined.isUndefined(jsData)) {
                        flowFile.setJsonObject(null);
                    } else {
                        String json = stringifyChecked(callCx, callScope, jsData);
                        JSONObject object;
                        try {
                            object = JSON.parseObject(json, JSONReader.Feature.UseDoubleForDecimals);
                        } catch (Exception e) {
                            throw new IllegalStateException("JSON对象数据无法序列化: " + e.getMessage(), e);
                        }
                        if (object == null) {
                            throw new IllegalStateException("JSON对象数据无法序列化");
                        }
                        flowFile.setJsonObject(object);
                    }
                    break;
                case FORMAT_CSV:
                    flowFile.setCsvData(jsData == null || Undefined.isUndefined(jsData) ? null : Context.toString(jsData));
                    break;
                case FORMAT_TEXT:
                    flowFile.setTextData(jsData == null || Undefined.isUndefined(jsData) ? null : Context.toString(jsData));
                    break;
                case FORMAT_BINARY:
                    if (jsData == null || Undefined.isUndefined(jsData)) {
                        flowFile.setBinaryData(null);
                    } else {
                        try {
                            flowFile.setBinaryData(Base64.getDecoder().decode(Context.toString(jsData)));
                        } catch (IllegalArgumentException e) {
                            throw new IllegalStateException("二进制数据不是合法的 Base64 字符串", e);
                        }
                    }
                    break;
                default:
                    // 未知格式不写回
                    break;
            }
        }

        private String stringifyChecked(Context callCx, Scriptable callScope, Object value) {
            String json = stringify(callCx, callScope, value);
            if (json == null) {
                throw new IllegalStateException("数据无法序列化为 JSON");
            }
            if (json.length() > MAX_OUTPUT_LENGTH) {
                throw new IllegalStateException("JS脚本输出数据过大，最多支持 " + MAX_OUTPUT_LENGTH + " 个字符");
            }
            return json;
        }

        private String stringify(Context callCx, Scriptable callScope, Object value) {
            Object json = NativeJSON.stringify(callCx, callScope, value, Undefined.instance, Undefined.instance);
            if (json == null || Undefined.isUndefined(json)) {
                return null;
            }
            return Context.toString(json);
        }

        private Object parseJson(Context callCx, Scriptable callScope, String json) {
            return NativeJSON.parse(callCx, callScope, json, IDENTITY_REVIVER);
        }
    }
}
