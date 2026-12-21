package com.data.job.component.jsscript;

import com.data.job.ComponentRegister;
import com.data.job.ExceptionUtils;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;

/**
 * JS 脚本组件 - 使用用户自定义 JavaScript 脚本处理 FlowFile 的数据和属性。
 *
 * <p>脚本运行在 Rhino 受限沙箱中，通过安全的 {@code flowFile} / {@code context} facade
 * 访问数据、属性、表元数据与日志，不能访问 Java 类、文件系统或网络。</p>
 */
@ComponentRegister(
    value = "JsScriptComponent",
    name = "JS脚本",
    group = "数据处理",
    desc = "使用用户自定义 JavaScript 脚本处理 FlowFile 的数据和属性，支持受限沙箱运行与语法校验。",
    order = 24
)
public class JsScriptComponent extends FlowComponent {

    private String scriptCode;
    private final JsScriptEngine engine;

    public JsScriptComponent() {
        setType(ComponentType.OPERATOR);
        this.engine = new JsScriptEngine();
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (flowFile.getAttribute("_end") != null) {
            writeRecords(flowFile);
            return;
        }

        String code = scriptCode == null || scriptCode.trim().isEmpty()
            ? JsScriptComponentExample.defaultScript()
            : scriptCode;

        try {
            JsScriptContext scriptContext = new JsScriptContext(flowFile, this);
            FlowFile result = engine.executeScript(code, flowFile, scriptContext);
            writeRecords(result);
        } catch (Exception e) {
            String message = "JS脚本执行错误: " + ExceptionUtils.describe(e);
            logError(message);
            throw new RuntimeException(message, e);
        }
    }

    /**
     * 获取默认脚本模板。
     */
    public static String getDefaultScript() {
        return JsScriptComponentExample.defaultScript();
    }

    /**
     * 校验 JS 脚本语法与 process 函数契约（不执行脚本）。
     *
     * @return 校验是否通过
     */
    public boolean validateScriptCode() {
        if (scriptCode == null || scriptCode.trim().isEmpty()) {
            return false;
        }
        try {
            engine.validateScript(scriptCode);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 设置用户自定义 JS 脚本代码。
     *
     * @param scriptCode JavaScript 源代码
     */
    public void setScriptCode(String scriptCode) {
        this.scriptCode = scriptCode;
    }

    /**
     * 获取用户自定义 JS 脚本代码。
     *
     * @return JavaScript 源代码
     */
    public String getScriptCode() {
        return scriptCode;
    }
}
