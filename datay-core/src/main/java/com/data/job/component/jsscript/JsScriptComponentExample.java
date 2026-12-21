package com.data.job.component.jsscript;

/**
 * JS 脚本组件使用示例。
 *
 * <p>集中维护组件默认模板与 AI 助手引用的示例脚本，保证前后端、提示词与文档一致。</p>
 */
public final class JsScriptComponentExample {

    private JsScriptComponentExample() {}

    /**
     * 组件默认脚本模板：处理 JSON 数组 / JSON 对象，并同步表元数据。
     */
    public static String defaultScript() {
        return """
            function process(flowFile, context) {
                var log = context.log;

                // 1. 处理 JSON 数组：逐条读取、修改并输出
                if (flowFile.getJsonArray() !== null) {
                    var records = flowFile.getJsonArray();
                    var result = [];
                    for (var i = 0; i < records.length; i++) {
                        var record = records[i];
                        // CDC 场景：UPDATE/DELETE 事件包含变更前数据 __before，先处理它
                        if (record.__before !== undefined && record.__before !== null) {
                            record.__before.__processed = true;
                            result.push(record.__before);
                        }
                        // 处理当前记录：新增/修改字段
                        record.processed = true;
                        record.process_time = Date.now();
                        result.push(record);
                    }
                    flowFile.setJsonArray(result);
                    // 新增字段后同步表元数据，确保下游组件能识别
                    flowFile.upsertColumnMeta("processed", "BOOLEAN");
                    flowFile.upsertColumnMeta("process_time", "BIGINT");
                    log.info("JSON数组处理完成，输出 " + result.length + " 条");
                }

                // 2. 处理单个 JSON 对象
                if (flowFile.getJsonObject() !== null) {
                    var record = flowFile.getJsonObject();
                    record.processed = true;
                    record.process_time = Date.now();
                    // 新增字段后同步表元数据，确保下游组件能识别
                    flowFile.upsertColumnMeta("processed", "BOOLEAN");
                    flowFile.upsertColumnMeta("process_time", "BIGINT");
                    log.info("JSON对象处理完成");
                }

                // 3. 其它格式（CSV/TEXT/BINARY）原样透传
                return flowFile;
            }""";
    }

    /**
     * 示例1：简单的属性处理脚本。
     */
    public static String simpleAttributeScript() {
        return """
            function process(flowFile, context) {
                // 添加处理时间戳
                flowFile.setAttribute("processed_time", Date.now());
                // 添加组件信息
                flowFile.setAttribute("processor_id", context.componentId);
                // 记录日志
                context.log.info("处理FlowFile，当前时间: " + Date.now());
                return flowFile;
            }""";
    }

    /**
     * 示例2：JSON 数据处理脚本。
     */
    public static String jsonDataProcessingScript() {
        return """
            function process(flowFile, context) {
                // 处理JSON数组数据
                if (flowFile.getJsonArray() !== null) {
                    var jsonArray = flowFile.getJsonArray();
                    var processedArray = [];
                    for (var i = 0; i < jsonArray.length; i++) {
                        var obj = jsonArray[i];
                        // 添加处理逻辑：为每个对象添加处理标记
                        obj.processed = true;
                        obj.process_timestamp = Date.now();
                        processedArray.push(obj);
                    }
                    flowFile.setJsonArray(processedArray);
                    // 新增字段后同步表元数据，确保下游组件能识别
                    flowFile.upsertColumnMeta("processed", "BOOLEAN");
                    flowFile.upsertColumnMeta("process_timestamp", "BIGINT");
                }

                // 处理JSON对象数据
                if (flowFile.getJsonObject() !== null) {
                    var jsonObject = flowFile.getJsonObject();
                    jsonObject.processed = true;
                    jsonObject.process_timestamp = Date.now();
                    // 新增字段后同步表元数据，确保下游组件能识别
                    flowFile.upsertColumnMeta("processed", "BOOLEAN");
                    flowFile.upsertColumnMeta("process_timestamp", "BIGINT");
                }

                return flowFile;
            }""";
    }

    /**
     * 示例3：按数据格式分发的复杂转换脚本。
     */
    public static String complexTransformationScript() {
        return """
            function process(flowFile, context) {
                var log = context.log;
                var format = flowFile.getDataFormat();
                try {
                    if (format === "JSON_ARRAY") {
                        var array = flowFile.getJsonArray();
                        log.info("处理JSON数组，大小: " + array.length);
                        return flowFile;
                    }
                    if (format === "JSON_OBJECT") {
                        var obj = flowFile.getJsonObject();
                        log.info("处理JSON对象");
                        return flowFile;
                    }
                    if (format === "CSV") {
                        var csv = flowFile.getCsvData();
                        log.info("处理CSV数据，长度: " + (csv === null ? 0 : csv.length));
                        return flowFile;
                    }
                    if (format === "TEXT") {
                        var text = flowFile.getTextData();
                        log.info("处理文本数据，长度: " + (text === null ? 0 : text.length));
                        return flowFile;
                    }
                    log.warn("不支持的数据格式: " + format);
                    return flowFile;
                } catch (e) {
                    log.error("数据处理失败: " + e.message);
                    return flowFile;
                }
            }""";
    }

    /**
     * 示例4：新增字段并同步表元数据。
     *
     * <p>对已有数据增加字段时，必须同时更新 FlowFile 的表元数据属性，
     * 否则下游组件读取不到新字段，导致数据丢失或结构不一致。</p>
     */
    public static String addFieldWithMetadataScript() {
        return """
            function process(flowFile, context) {
                var log = context.log;

                if (flowFile.getJsonArray() !== null) {
                    var records = flowFile.getJsonArray();
                    var result = [];
                    for (var i = 0; i < records.length; i++) {
                        var record = records[i];
                        // 基于上游已有字段 amount 计算并新增 tax_amount
                        if (typeof record.amount === "number") {
                            record.tax_amount = record.amount * 1.13;
                        }
                        result.push(record);
                    }
                    flowFile.setJsonArray(result);
                    // 关键：新增字段后同步表元数据，下游组件才能识别 tax_amount
                    flowFile.upsertColumnMeta("tax_amount", "DOUBLE");
                    log.info("已新增字段 tax_amount，共 " + result.length + " 条");
                }

                // 删除字段：flowFile.removeColumnMeta("字段名");
                // 重命名字段：flowFile.renameColumnMeta("旧名", "新名");
                return flowFile;
            }""";
    }
}
