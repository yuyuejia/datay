# JsScriptComponent JS 脚本组件

## 组件概述

`JsScriptComponent`（展示名「JS脚本」）使用 JavaScript 自定义数据处理逻辑，支持修改 FlowFile 的 JSON/CSV/文本/二进制数据、属性与表元数据。脚本运行在 Rhino ES6 受限沙箱中，不能访问 Java 类、文件系统、网络或数据库。

## 配置参数

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
|--------|------|------|--------|------|
| `.id` | String | 是 | - | 组件唯一标识符 |
| `.name` | String | 是 | - | 组件名称，固定为 `JsScriptComponent` |
| `scriptCode` | String | 否 | 默认模板 | JavaScript 脚本源码，为空时使用默认模板 |

## 脚本契约

脚本必须定义 `function process(flowFile, context)` 并返回传入的 `flowFile`：

```javascript
function process(flowFile, context) {
    flowFile.setAttribute("processed", true);
    context.log.info("处理完成");
    return flowFile;
}
```

## flowFile 常用 API

- `getJsonArray()` / `setJsonArray(array)`：读写 JSON 数组；
- `getJsonObject()` / `setJsonObject(object)`：读写 JSON 对象；直接修改返回对象会在脚本返回时自动写回；
- `getCsvData()` / `setCsvData(str)`：读写 CSV 文本；
- `getTextData()` / `setTextData(str)`：读写纯文本；
- `getBinaryData()` / `setBinaryData(base64)`：以 Base64 字符串读写二进制数据；
- `getData()` / `getDataFormat()`：读取当前数据与格式（`JSON_ARRAY` / `JSON_OBJECT` / `CSV` / `TEXT` / `BINARY`）；
- `getAttribute(name)` / `setAttribute(name, value)` / `getAttributes()`：读写属性；
- `upsertColumnMeta(name, type)` / `removeColumnMeta(name)` / `renameColumnMeta(oldName, newName)`：同步表元数据，新增/删除/重命名字段后必须调用。

## context 常用成员

- `context.componentId`、`context.componentName`；
- `context.log.info(message)` / `warn(message)` / `error(message)`。

## 默认模板

```javascript
function process(flowFile, context) {
    var log = context.log;

    if (flowFile.getJsonArray() !== null) {
        var records = flowFile.getJsonArray();
        var result = [];
        for (var i = 0; i < records.length; i++) {
            var record = records[i];
            if (record.__before !== undefined && record.__before !== null) {
                record.__before.__processed = true;
                result.push(record.__before);
            }
            record.processed = true;
            record.process_time = Date.now();
            result.push(record);
        }
        flowFile.setJsonArray(result);
        flowFile.upsertColumnMeta("processed", "BOOLEAN");
        flowFile.upsertColumnMeta("process_time", "BIGINT");
        log.info("JSON数组处理完成，输出 " + result.length + " 条");
    }

    if (flowFile.getJsonObject() !== null) {
        var record = flowFile.getJsonObject();
        record.processed = true;
        record.process_time = Date.now();
        flowFile.upsertColumnMeta("processed", "BOOLEAN");
        flowFile.upsertColumnMeta("process_time", "BIGINT");
        log.info("JSON对象处理完成");
    }

    return flowFile;
}
```

## 运行限制

- 单次执行默认 5 秒超时，可通过 `datay.js-script.timeout-ms` 系统属性调整；
- 脚本最大 100000 字符，单个 FlowFile 序列化输出上限 16 MiB 字符；
- 支持 Rhino ES6 常用语法，不支持访问 Java/Node.js API；
- 配置界面支持手写、默认模板、结构校验以及 AI 代码生成助手（可携带上游调试数据）；
- JS 脚本的 `context` 不暴露 `ExecutionContext`，暂不支持读取全局变量；需要读取全局变量请使用 [JavaScriptComponent](JavaScriptComponent.md)（JAVA脚本）。
