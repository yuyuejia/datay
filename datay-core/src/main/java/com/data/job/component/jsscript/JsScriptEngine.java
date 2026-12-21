package com.data.job.component.jsscript;

import com.data.job.FlowFile;
import java.util.regex.Pattern;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.EvaluatorException;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.Script;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.WrappedException;

/**
 * JS 脚本引擎：使用 Rhino 在受限沙箱中编译与执行用户 JavaScript 脚本。
 *
 * <p>脚本契约：定义 {@code function process(flowFile, context)}，处理并返回传入的 flowFile。
 * 引擎按脚本内容缓存编译结果，每次执行创建独立作用域；禁止脚本访问任何 Java 类，并限制执行时间。</p>
 */
public class JsScriptEngine {

    /** 脚本最大长度（字符数）。 */
    public static final int MAX_SCRIPT_LENGTH = 100_000;

    /** 默认单次脚本执行超时时间（毫秒）。 */
    public static final long DEFAULT_TIMEOUT_MS = 5_000L;

    /** 可通过系统属性调整脚本执行超时时间。 */
    public static final String TIMEOUT_PROPERTY = "datay.js-script.timeout-ms";

    private static final int INSTRUCTION_OBSERVER_THRESHOLD = 10_000;

    /** 脚本必须显式定义 process 函数。 */
    private static final Pattern PROCESS_FUNCTION_PATTERN = Pattern.compile("\\bfunction\\s+process\\s*\\(");

    private static final String WRAPPER_PREFIX = "(function() {\n";

    private static final String WRAPPER_SUFFIX =
        "\n  if (typeof process !== 'function') {\n" +
        "    throw new Error('脚本必须定义 function process(flowFile, context)');\n" +
        "  }\n" +
        "  return process;\n" +
        "})()";

    private final long timeoutMs;

    /** 缓存最近一次成功编译的脚本，脚本内容变化时自动重新编译。 */
    private volatile CompiledScript compiled;

    public JsScriptEngine() {
        this(resolveDefaultTimeoutMs());
    }

    public JsScriptEngine(long timeoutMs) {
        this.timeoutMs = timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS;
    }

    private static long resolveDefaultTimeoutMs() {
        String configured = System.getProperty(TIMEOUT_PROPERTY);
        if (configured != null && !configured.isBlank()) {
            try {
                long value = Long.parseLong(configured.trim());
                if (value > 0) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // 配置非法时回退默认值
            }
        }
        return DEFAULT_TIMEOUT_MS;
    }

    /**
     * 编译脚本，检查语法并缓存编译结果。
     *
     * @param script 用户 JS 脚本源码
     * @throws ScriptException 脚本为空、过长或存在语法错误
     */
    public void compileScript(String script) throws ScriptException {
        getOrCompile(script);
    }

    /**
     * 校验脚本：语法可编译且声明了 process 函数，不执行脚本。
     *
     * @param script 用户 JS 脚本源码
     * @throws ScriptException 校验失败，消息包含行号或缺失契约说明
     */
    public void validateScript(String script) throws ScriptException {
        compileScript(script);
        if (!PROCESS_FUNCTION_PATTERN.matcher(script).find()) {
            throw new ScriptException("脚本必须定义 function process(flowFile, context)");
        }
    }

    /**
     * 执行用户自定义 JS 脚本。
     *
     * @param script        JS 脚本源码
     * @param flowFile      要处理的 FlowFile
     * @param scriptContext 脚本执行上下文（安全 facade）
     * @return 处理后的 FlowFile（与传入对象相同）
     * @throws ScriptException 脚本编译或执行失败
     */
    public FlowFile executeScript(String script, FlowFile flowFile, JsScriptContext scriptContext) throws ScriptException {
        CompiledScript current = getOrCompile(script);
        long deadlineNanos = System.nanoTime() + timeoutMs * 1_000_000L;
        ContextFactory factory = new DeadlineContextFactory(deadlineNanos, timeoutMs);
        Context cx = factory.enterContext();
        try {
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setInstructionObserverThreshold(INSTRUCTION_OBSERVER_THRESHOLD);
            cx.setClassShutter(className -> false);

            Scriptable scope = cx.initSafeStandardObjects();
            Object processObject = current.script().exec(cx, scope);
            if (!(processObject instanceof Function processFunction)) {
                throw new ScriptException("脚本必须定义 function process(flowFile, context)");
            }

            Scriptable flowFileObject = scriptContext.createFlowFileObject(cx, scope);
            Scriptable contextObject = scriptContext.createContextObject();
            Object result = processFunction.call(cx, scope, scope, new Object[] { flowFileObject, contextObject });

            if (result != flowFileObject) {
                throw new ScriptException("脚本 process 方法必须返回传入的 flowFile 对象");
            }
            scriptContext.persist(cx, scope);
            return flowFile;
        } catch (ScriptException e) {
            throw e;
        } catch (RhinoException e) {
            Throwable wrapped = e instanceof WrappedException wrappedException
                ? wrappedException.getWrappedException()
                : null;
            if (wrapped != null) {
                String message = wrapped.getMessage() == null || wrapped.getMessage().isBlank()
                    ? wrapped.getClass().getSimpleName()
                    : wrapped.getMessage();
                throw new ScriptException(message, wrapped);
            }
            throw mapRuntimeError(e, script);
        } catch (RuntimeException e) {
            String message = e.getMessage() == null || e.getMessage().isBlank()
                ? e.getClass().getSimpleName()
                : e.getMessage();
            throw new ScriptException(message, e);
        } finally {
            Context.exit();
        }
    }

    private CompiledScript getOrCompile(String script) throws ScriptException {
        if (script == null || script.trim().isEmpty()) {
            throw new ScriptException("JS脚本不能为空");
        }
        if (script.length() > MAX_SCRIPT_LENGTH) {
            throw new ScriptException("JS脚本过长，最多支持 " + MAX_SCRIPT_LENGTH + " 个字符");
        }
        CompiledScript current = compiled;
        if (current != null && current.source().equals(script)) {
            return current;
        }
        synchronized (this) {
            current = compiled;
            if (current == null || !current.source().equals(script)) {
                Script compiledScript = compileSource(script);
                current = new CompiledScript(script, compiledScript);
                compiled = current;
            }
            return current;
        }
    }

    protected Script compileSource(String script) throws ScriptException {
        ContextFactory factory = new ContextFactory();
        Context cx = factory.enterContext();
        try {
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setClassShutter(className -> false);
            return cx.compileString(wrap(script), "js-script", 1, null);
        } catch (RhinoException e) {
            if (e instanceof WrappedException wrapped && wrapped.getWrappedException() != null) {
                Throwable cause = wrapped.getWrappedException();
                String message = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
                throw new ScriptException(message, cause);
            }
            int line = userLine(e.lineNumber(), script);
            throw new ScriptException("JS脚本语法错误（第 " + line + " 行）：" + detailMessage(e), e);
        } catch (RuntimeException e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            throw new ScriptException(message, e);
        } finally {
            Context.exit();
        }
    }

    private static String wrap(String script) {
        return WRAPPER_PREFIX + script + WRAPPER_SUFFIX;
    }

    private ScriptException mapRuntimeError(RhinoException e, String script) {
        String details = detailMessage(e);
        if (details.contains("执行超时") || details.contains("脚本必须定义 function process")) {
            return new ScriptException(details, e);
        }
        int line = userLine(e.lineNumber(), script);
        return new ScriptException("JS脚本执行失败（第 " + line + " 行）：" + details, e);
    }

    private static String detailMessage(RhinoException e) {
        String message = e.details();
        if (message == null || message.isBlank()) {
            message = e.getMessage();
        }
        if (message == null || message.isBlank()) {
            message = e.getClass().getSimpleName();
        }
        return message;
    }

    /**
     * Rhino 行号包含包装脚本前缀，换算回用户脚本行号。
     */
    private static int userLine(int rhinoLine, String script) {
        long scriptLineCount = Math.max(1, script.lines().count());
        return (int) Math.min(scriptLineCount, Math.max(1, rhinoLine - 1));
    }

    private record CompiledScript(String source, Script script) {}

    /**
     * 脚本编译或执行异常。
     */
    public static class ScriptException extends Exception {

        public ScriptException(String message) {
            super(message);
        }

        public ScriptException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * 在脚本执行超过时限时主动中断，避免死循环拖垮任务线程。
     */
    private static final class DeadlineContextFactory extends ContextFactory {

        private final long deadlineNanos;

        private final long timeoutMs;

        private DeadlineContextFactory(long deadlineNanos, long timeoutMs) {
            this.deadlineNanos = deadlineNanos;
            this.timeoutMs = timeoutMs;
        }

        @Override
        protected void observeInstructionCount(Context cx, int instructionCount) {
            if (System.nanoTime() > deadlineNanos) {
                throw new EvaluatorException("JS脚本执行超时（超过 " + timeoutMs + " ms）");
            }
        }
    }
}
