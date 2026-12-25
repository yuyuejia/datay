# JavaScriptComponent JAVA脚本组件

## 组件概述

`JavaScriptComponent`（展示名「JAVA脚本」）用于在任务中执行自定义 Java 代码处理 FlowFile，适合做 JSON 清洗、字段计算与重命名、按行过滤、格式转换等标准组件无法覆盖的数据处理逻辑。

> 注意区分：`JavaScriptComponent` 实际编写并执行的是 **Java 代码**（不是 JavaScript）；需要编写 JavaScript 时请使用 [`JsScriptComponent`](JsScriptComponent.md)（展示名「JS脚本」）。

处理流程：

1. 接收到 `_end` 结束标记时，不执行脚本，直接向下游广播结束信号；
2. 脚本为空时使用内置默认模板；首次执行时通过 JDK 编译器动态编译脚本并缓存，后续 FlowFile 复用编译结果；
3. 对每条 FlowFile 调用 `process(flowFile, context)`；
4. 将返回的 FlowFile 发送给下游；编译或执行失败时组件报错、任务失败。

## 核心特性

- 使用 Java 编写自定义数据处理逻辑，支持修改 `JSON_ARRAY` / `JSON_OBJECT` / `CSV` / `TEXT` / `BINARY` 数据、FlowFile 属性与表元数据。
- 运行时动态编译执行，无需重新部署服务；组件首次执行时编译一次并缓存。
- 可通过 `context` 中的 `ExecutionContext` 读取或写入任务级全局变量，与 [`GlobalVariable`](GlobalVariable.md) 组件配合使用。
- 默认可处理 CDC 的 `__before` 变更前记录（默认模板已包含，可在自定义脚本中按需处理）。
- 配置界面提供默认模板、基础结构校验以及可携带上游调试数据的 AI 代码生成助手。

## 配置参数

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
|--------|------|------|--------|------|
| `.id` | String | 是 | - | 组件唯一标识符 |
| `.name` | String | 是 | - | 组件名称，固定为 `JavaScriptComponent` |
| `scriptCode` | String | 否 | 默认模板 | Java 脚本源码；为空或仅空白时使用内置默认模板。配置界面文本框限制 10000 字符 |

## 脚本契约

脚本必须定义名为 `UserScript` 的公共类，并实现 `process` 方法：

```java
public class UserScript {
    public FlowFile process(FlowFile flowFile, Map<String, Object> context) {
        // 自定义处理逻辑
        return flowFile;
    }
}
```

约束说明：

- 不要声明 `package`，公共类名必须为 `UserScript`；
- 必须显式 `import` 用到的类，例如 `com.data.job.FlowFile`、`java.util.Map`；
- 方法签名必须为 `public FlowFile process(FlowFile flowFile, Map<String, Object> context)`；
- 必须返回 `FlowFile`（通常直接返回传入的 `flowFile`）；返回 `null` 或其他类型会报错；
- 可以使用私有方法、内部类、lambda、`switch` 等 JDK 17 语法；
- 支持在方法签名后声明 `throws` 或使用 `try/catch`；未捕获异常会导致组件失败、任务失败，需要容错时请在脚本内捕获异常并记录日志后返回 `flowFile`；
- 同一个脚本实例会被多条 FlowFile 复用并可能并发调用，不要使用可变的实例字段保存单条数据的处理状态，应使用局部变量或线程安全结构；
- 脚本源码本身不会做 `${变量名}` 动态参数替换，读取全局变量需通过 `executionContext`（见下文）。

## context 上下文

脚本的 `context` 参数是 `Map<String, Object>`，由 `ScriptContext` 初始化，包含以下键：

| 成员 | 类型 | 说明 |
|------|------|------|
| `componentId` | String | 当前组件 id |
| `componentName` | String | 当前组件名称 |
| `log` | `ScriptContext.LogFunction` | 日志输出，提供 `info(String)` / `warn(String)` / `error(String)`，分别以 `[INFO]` / `[WARN]` / `[ERROR]` 前缀写入组件日志 |
| `executionContext` | `com.data.job.ExecutionContext` | 当前任务执行上下文；仅当组件上下文存在时放入，可能为 `null` |

`ExecutionContext` 常用方法：

| 方法 | 说明 |
|------|------|
| `getGlobalVariable(String name)` | 读取全局变量，不存在返回 `null` |
| `containsGlobalVariable(String name)` | 判断全局变量是否存在 |
| `getGlobalVariables()` | 获取全部全局变量 Map |
| `putGlobalVariable(String name, Object value)` | 写入全局变量，下游组件可通过动态参数 `${变量名}` 引用 |
| `getJobCode()` / `getJobInstanceCode()` | 获取任务编码 / 任务实例编码 |

### 读取上游全局变量组件定义的变量

上游 `GlobalVariable` 组件在运行期写入全局变量后，JAVA 脚本可以通过 `executionContext` 读取：

```java
ExecutionContext executionContext = (ExecutionContext) context.get("executionContext");
if (executionContext != null) {
    Object token = executionContext.getGlobalVariable("token");
    if (token != null) {
        flowFile.setAttribute("authToken", String.valueOf(token));
    }
}
```

注意：全局变量只在当前任务运行期内存中有效，不会持久化；必须确保上游 `GlobalVariable` 组件已先处理过 FlowFile 完成写入，否则读取结果为 `null`。多分支或并发场景需避免脚本在变量设置前执行。

### 写入全局变量供下游引用

脚本中也可以写入全局变量：

```java
ExecutionContext executionContext = (ExecutionContext) context.get("executionContext");
if (executionContext != null) {
    executionContext.putGlobalVariable("resultToken", "abc123");
}
```

之后下游组件的文本类配置项即可使用 `${resultToken}` 引用，变量命名规则与使用约束见 [GlobalVariable 文档](GlobalVariable.md)。

## FlowFile 常用 API

| 分类 | 方法 | 说明 |
|------|------|------|
| 数据格式 | `getDataFormat()` | 返回 `FlowFile.DataFormat`：`JSON_ARRAY` / `JSON_OBJECT` / `CSV` / `TEXT` / `BINARY`，无数据时可能为 `null` |
| 通用数据 | `getData()` | 返回当前格式对应的数据对象（`JSONArray` / `JSONObject` / `String` / `byte[]`） |
| JSON | `getJsonArray()` / `setJsonArray(JSONArray)` | 读写 JSON 数组，元素类型为 `com.alibaba.fastjson2.JSONObject` |
| JSON | `getJsonObject()` / `setJsonObject(JSONObject)` | 读写单个 JSON 对象 |
| CSV | `getCsvData()` / `setCsvData(String)` | 读写 CSV 文本 |
| 文本 | `getTextData()` / `setTextData(String)` | 读写纯文本 |
| 二进制 | `getBinaryData()` / `setBinaryData(byte[])` | 读写二进制字节数组（Java 脚本中直接使用 `byte[]`，不是 Base64 字符串） |
| 属性 | `getAttribute(String)` / `setAttribute(String, Object)` / `getAttributeMap()` | 读写 FlowFile 属性；请勿随意覆盖 `_end`、`_start`、`_tableMetadata` 等内部属性 |
| 表元数据 | `upsertColumnMeta(String, String)` / `removeColumnMeta(String)` / `renameColumnMeta(String, String)` | 新增/修改、删除、重命名字段后同步表元数据；仅当 FlowFile 已携带 `_tableMetadata` 时生效，缺失时下游按数据自行推断 |

常用属性说明：

- `_tableMetadata`：表元数据（`TableMeta`），由上游携带；
- `_table` / `_database`：表名 / 库名；
- `_eventType`：CDC 事件类型（如 `INSERT` / `UPDATE` / `DELETE`）；
- `_end`：结束标记，组件收到后直接广播，不执行脚本。

## 使用示例

### 示例 1：JSON 数组字段计算并同步元数据

```java
import com.data.job.FlowFile;
import com.data.job.component.javascript.ScriptContext.LogFunction;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import java.util.Map;

public class UserScript {
    public FlowFile process(FlowFile flowFile, Map<String, Object> context) {
        LogFunction log = (LogFunction) context.get("log");

        JSONArray records = flowFile.getJsonArray();
        if (records != null) {
            JSONArray result = new JSONArray();
            for (Object item : records) {
                JSONObject record = (JSONObject) item;
                Object amount = record.get("amount");
                if (amount instanceof Number) {
                    double tax = ((Number) amount).doubleValue() * 0.13;
                    record.put("tax_amount", Math.round(tax * 100.0) / 100.0);
                }
                result.add(record);
            }
            flowFile.setJsonArray(result);
            // 新增字段后必须同步表元数据，下游组件才能识别
            flowFile.upsertColumnMeta("tax_amount", "DOUBLE");
            log.info("处理完成，共 " + result.size() + " 条");
        }

        // 其他格式原样透传
        return flowFile;
    }
}
```

### 示例 2：读取上游全局变量

前置 `GlobalVariable` 组件配置：

```json
[
  { "name": "token", "value": "${access_token}" }
]
```

JAVA 脚本读取全局变量并写入每条记录：

```java
import com.data.job.ExecutionContext;
import com.data.job.FlowFile;
import com.data.job.component.javascript.ScriptContext.LogFunction;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import java.util.Map;

public class UserScript {
    public FlowFile process(FlowFile flowFile, Map<String, Object> context) {
        LogFunction log = (LogFunction) context.get("log");
        ExecutionContext executionContext = (ExecutionContext) context.get("executionContext");

        if (executionContext == null) {
            log.warn("缺少执行上下文，无法读取全局变量");
            return flowFile;
        }

        Object token = executionContext.getGlobalVariable("token");
        if (token == null) {
            log.warn("全局变量 token 尚未设置");
            return flowFile;
        }

        JSONArray records = flowFile.getJsonArray();
        if (records != null) {
            for (Object item : records) {
                ((JSONObject) item).put("auth_token", String.valueOf(token));
            }
            flowFile.upsertColumnMeta("auth_token", "VARCHAR");
        } else {
            flowFile.setAttribute("authToken", String.valueOf(token));
        }

        return flowFile;
    }
}
```

### 示例 3：按数据格式分发处理

```java
import com.data.job.FlowFile;
import com.data.job.component.javascript.ScriptContext.LogFunction;
import java.util.Map;

public class UserScript {
    public FlowFile process(FlowFile flowFile, Map<String, Object> context) {
        LogFunction log = (LogFunction) context.get("log");

        if (flowFile.getDataFormat() == null) {
            return flowFile;
        }

        switch (flowFile.getDataFormat()) {
            case JSON_ARRAY:
                log.info("收到 JSON 数组，行数: " + flowFile.getJsonArray().size());
                break;
            case JSON_OBJECT:
                flowFile.getJsonObject().put("processed", true);
                flowFile.upsertColumnMeta("processed", "BOOLEAN");
                break;
            case CSV:
                log.info("收到 CSV 文本，长度: " + flowFile.getCsvData().length());
                break;
            case TEXT:
                flowFile.setTextData(flowFile.getTextData().trim());
                break;
            case BINARY:
            default:
                // 二进制等其他格式原样透传
                break;
        }

        return flowFile;
    }
}
```

## 默认模板

`scriptCode` 为空或仅空白时使用以下内置模板：对 `JSON_ARRAY` / `JSON_OBJECT` 增加 `processed` 字段和 `process_time` 时间戳，并处理 CDC 的 `__before` 记录；其他格式原样透传。

```java
import com.data.job.FlowFile;
import com.data.job.component.javascript.ScriptContext.LogFunction;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import java.util.Map;

public class UserScript {
    public FlowFile process(FlowFile flowFile, Map<String, Object> context) {
        LogFunction log = (LogFunction) context.get("log");

        // 1. 处理 JSON 数组：逐条读取、修改并输出
        if (flowFile.getJsonArray() != null) {
            JSONArray records = flowFile.getJsonArray();
            JSONArray result = new JSONArray();
            for (Object item : records) {
                JSONObject record = (JSONObject) item;
                // CDC 场景：UPDATE/DELETE 事件包含变更前数据 __before，先处理它
                JSONObject before = record.getJSONObject("__before");
                if (before != null) {
                    before.put("__processed", true);
                    result.add(before);
                }
                // 处理当前记录：新增/修改字段
                record.put("processed", true);
                record.put("process_time", System.currentTimeMillis());
                result.add(record);
            }
            flowFile.setJsonArray(result);
            // 新增字段后同步表元数据，确保下游组件能识别
            flowFile.upsertColumnMeta("processed", "BOOLEAN");
            flowFile.upsertColumnMeta("process_time", "BIGINT");
            log.info("JSON数组处理完成，输出 " + result.size() + " 条");
        }

        // 2. 处理单个 JSON 对象
        if (flowFile.getJsonObject() != null) {
            JSONObject record = flowFile.getJsonObject();
            record.put("processed", true);
            record.put("process_time", System.currentTimeMillis());
            // 新增字段后同步表元数据，确保下游组件能识别
            flowFile.upsertColumnMeta("processed", "BOOLEAN");
            flowFile.upsertColumnMeta("process_time", "BIGINT");
            log.info("JSON对象处理完成");
        }

        // 3. 其它格式（CSV/TEXT/BINARY）原样透传
        return flowFile;
    }
}
```

## 配置示例

任务 JSON 中的组件配置示例：

```json
{
  ".id": "java_script",
  ".name": "JavaScriptComponent",
  "scriptCode": "import com.data.job.FlowFile;\nimport java.util.Map;\n\npublic class UserScript {\n    public FlowFile process(FlowFile flowFile, Map<String, Object> context) {\n        flowFile.setAttribute(\"processed\", true);\n        return flowFile;\n    }\n}"
}
```

## 运行机制与限制

- 脚本依赖 JDK 自带的 Java 编译器（`ToolProvider.getSystemJavaCompiler()`），运行环境必须是 JDK，纯 JRE 环境无法动态编译；
- 组件首次执行时才编译脚本，编译成功后与方法、实例一起缓存；修改脚本后需重新运行任务生效；
- 脚本在 JVM 内直接编译执行，可访问运行时 classpath 上的类，**不是沙箱环境**；请仅用于纯数据处理，不要访问网络、文件系统或数据库；
- 脚本实例在组件内复用，可能被多个工作线程并发调用，编写时需保证线程安全；
- 编译失败、运行异常或返回值不是 `FlowFile` 时组件会记录错误并使任务失败，不会静默透传原 FlowFile。

## 配置界面说明

在 DataY Web 的 ETL 画布中双击 JAVA 脚本节点即可配置：

- **手写模式**：编辑 `scriptCode`，支持「加载默认模板」「验证语法」；“验证语法”会检查是否包含 `public class UserScript`、`process(FlowFile flowFile, Map<String, Object> context)`、`return flowFile` 以及必要 import，属于基础结构校验；
- **AI 助手**：描述数据处理需求即可生成 Java 脚本，可携带上游调试采样数据（字段名、类型与样例）提升字段准确性；生成前会自动做编译校验，确认后可一键应用到编辑器。

## 注意事项

- 组件编码是 `JavaScriptComponent`，但编写的是 Java 代码，不是 JavaScript；不要与 `JsScriptComponent` 混淆；
- 必须声明 `public class UserScript` 且不写 `package`，并实现 `public FlowFile process(FlowFile flowFile, Map<String, Object> context)`；
- 必须返回 `FlowFile`，通常直接 `return flowFile`；返回 `null` 或其他类型会导致任务失败；
- 新增、删除或重命名字段后必须调用 `upsertColumnMeta` / `removeColumnMeta` / `renameColumnMeta` 同步表元数据，否则下游组件可能无法识别字段变更；
- 处理 CDC 的 `UPDATE` / `DELETE` 事件时需注意 `__before` 变更前数据，默认模板已同时输出 `__before` 和当前记录；
- 脚本源码不会解析 `${变量名}`，读取全局变量需通过 `context.get("executionContext")` 强转为 `ExecutionContext` 后调用 `getGlobalVariable`；
- 全局变量只在任务运行期内存中有效，必须位于上游 `GlobalVariable` 组件之后读取，否则会得到 `null`；
- 脚本不是沙箱，且同一实例会被并发复用；避免访问外部资源，避免用可变实例字段保存单条数据状态。
