# JsScriptComponent JS 脚本组件

## 组件概述

`JsScriptComponent` 使用用户自定义 JavaScript 处理上游 FlowFile 的数据和属性，适合做 JSON 清洗、字段计算与重命名、按行过滤、格式转换等自定义数据处理。

组件运行在 Rhino ES6 受限沙箱中：脚本只能通过安全的 `flowFile`、`context` facade 访问数据、属性、表元数据和日志，不能访问 Java 类、文件系统、网络或数据库。

## 配置参数

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
|--------|------|------|--------|------|
| `.id` | String | 是 | - | 组件唯一标识符 |
| `.name` | String | 是 | - | 组件名称，固定为 `JsScriptComponent` |
| `scriptCode` | String | 否 | 默认模板 | JavaScript 脚本源码，为空时使用默认模板 |

## 脚本契约

脚本必须定义 `process(flowFile, context)` 函数，并返回传入的 `flowFile` 对象：

```javascript
function process(flowFile, context) {
    // 读取/修改数据与属性
    return flowFile;
}
```

- 不使用 `import` / `export` 模块语法；
- 必须返回传入的 `flowFile`，返回其他值或 `undefined` 会导致组件报错；
- 单次执行默认 5 秒超时，可通过系统属性 `datay.js-script.timeout-ms` 调整；
- 脚本最大长度 100000 字符，单个 FlowFile 序列化输出上限 16 MiB 字符。

## flowFile API

### JSON 数据

| 方法 | 说明 |
|------|------|
| `getJsonArray()` | 返回 JS 数组；当前格式不是 `JSON_ARRAY` 或数据为空时返回 `null` |
| `setJsonArray(array)` | 整体写入 JSON 数组并切换格式为 `JSON_ARRAY`，参数不是数组时抛错 |
| `getJsonObject()` | 返回 JS 对象；当前格式不是 `JSON_OBJECT` 或数据为空时返回 `null` |
| `setJsonObject(object)` | 整体写入 JSON 对象并切换格式为 `JSON_OBJECT`，参数不是对象时抛错 |

直接修改 `getJsonObject()` / `getJsonArray()` 返回的 JS 对象或数组，会在脚本成功返回时自动写回 FlowFile；也可以用 `setJsonObject` / `setJsonArray` 整体替换。

### CSV / 文本 / 二进制

| 方法 | 说明 |
|------|------|
| `getCsvData()` / `setCsvData(str)` | 读取/写入 CSV 文本 |
| `getTextData()` / `setTextData(str)` | 读取/写入纯文本 |
| `getBinaryData()` / `setBinaryData(base64)` | 以 Base64 字符串读取/写入二进制数据 |
| `getData()` | 返回当前格式对应的数据（二进制为 Base64 字符串） |
| `getDataFormat()` | 返回 `JSON_ARRAY` / `JSON_OBJECT` / `CSV` / `TEXT` / `BINARY` 或 `null` |

### 属性

| 方法 | 说明 |
|------|------|
| `getAttribute(name)` | 读取属性；基础类型原样返回，复杂对象返回 JSON 字符串 |
| `setAttribute(name, value)` | 写入属性；对象/数组会序列化为 JSON 字符串 |
| `getAttributes()` | 返回全部属性的浅拷贝 JS 对象 |

### 表元数据

新增、删除、重命名字段后必须同步表元数据，否则下游组件可能无法识别字段变更：

```javascript
flowFile.upsertColumnMeta("tax_amount", "DOUBLE");
flowFile.removeColumnMeta("old_field");
flowFile.renameColumnMeta("old_name", "new_name");
```

## context API

| 成员 | 说明 |
|------|------|
| `context.componentId` | 当前组件 id |
| `context.componentName` | 当前组件名称 |
| `context.log.info(message)` | 输出 INFO 日志 |
| `context.log.warn(message)` | 输出 WARN 日志 |
| `context.log.error(message)` | 输出 ERROR 日志 |

## 运行示例

### 处理 JSON 数组并同步元数据

```javascript
function process(flowFile, context) {
    if (flowFile.getJsonArray() !== null) {
        var records = flowFile.getJsonArray();
        var result = [];
        for (var i = 0; i < records.length; i++) {
            var record = records[i];
            // CDC 场景：UPDATE/DELETE 事件包含变更前数据 __before
            if (record.__before !== undefined && record.__before !== null) {
                result.push(record.__before);
            }
            record.processed = true;
            result.push(record);
        }
        flowFile.setJsonArray(result);
        flowFile.upsertColumnMeta("processed", "BOOLEAN");
        context.log.info("处理完成，输出 " + result.length + " 条");
    }
    return flowFile;
}
```

### 派生字段

```javascript
function process(flowFile, context) {
    if (flowFile.getJsonArray() !== null) {
        var records = flowFile.getJsonArray();
        for (var i = 0; i < records.length; i++) {
            var record = records[i];
            if (typeof record.amount === "number") {
                record.tax_amount = record.amount * 1.13;
            }
        }
        flowFile.upsertColumnMeta("tax_amount", "DOUBLE");
    }
    return flowFile;
}
```

### CSV 转 JSON 数组

```javascript
function process(flowFile, context) {
    var csv = flowFile.getCsvData();
    if (csv !== null) {
        var rows = csv.split("\n");
        var result = [];
        for (var i = 0; i < rows.length; i++) {
            var parts = rows[i].split(",");
            result.push({ id: parts[0], name: parts[1] });
        }
        flowFile.setJsonArray(result);
        flowFile.upsertColumnMeta("id", "VARCHAR");
        flowFile.upsertColumnMeta("name", "VARCHAR");
    }
    return flowFile;
}
```

## 配置示例

```json
{
  ".id": "js_script_1",
  ".name": "JsScriptComponent",
  "scriptCode": "function process(flowFile, context) {\n  flowFile.setAttribute('processed', true);\n  return flowFile;\n}"
}
```

## 沙箱与安全说明

- 使用 Rhino 解释模式（`optimizationLevel = -1`）并初始化安全标准对象；
- `ClassShutter` 拒绝所有 Java 类名访问，`java`、`Packages` 等全局对象不可用；
- 不向脚本暴露 Java `FlowFile`、`ExecutionContext` 等内部对象；
- 限制执行时间、脚本长度与输出数据大小，避免死循环和内存滥用；
- AI 助手生成的脚本会先通过 `validate_js_script` 做语法与契约校验，不会执行脚本。
