# GlobalVariable 全局变量组件

## 组件概述

GlobalVariable（全局变量）是一个**数据处理组件**。它接收上游 FlowFile，按配置解析动态参数并写入当前任务的全局变量表，供下游组件在文本类配置项中通过 `${变量名}` 引用。

典型场景：先用 HttpInvoke 调用认证接口获取 token，再把 token 交给全局变量组件保存，后续所有 HttpInvoke 请求头都可以直接写：

```text
Authorization: Bearer ${token}
```

全局变量仅在**本次任务运行期内**有效，不写入检查点状态，任务重启后需要由上游组件重新设置。

## 处理流程

1. 接收上游 FlowFile；
2. 将上游 JSON 对象（或 JSON 数组第一行）的字段作为变量，供动态参数解析；
3. 逐个解析配置的变量值；
4. 写入当前任务的全局变量表；
5. 原 FlowFile 不做数据修改，继续发送给下游。

## 配置参数说明

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
|--------|------|------|--------|------|
| `.id` | String | 是 | - | 组件唯一标识符 |
| `.name` | String | 是 | - | 组件名称，固定为 `GlobalVariable` |
| `variables` | Array | 是 | - | 全局变量列表，每项包含 `name` 和 `value` |

`variables` 配置示例：

```json
[
  { "name": "token", "value": "${access_token}" },
  { "name": "tenantId", "value": "${attr:tenant_id}" }
]
```

也兼容对象写法：

```json
{
  "token": "${access_token}"
}
```

## 变量值支持的动态参数

| 写法 | 说明 |
|------|------|
| `${字段名}` | 取上游数据字段；上游是 JSON 数组时默认取第一行 |
| `${attr:属性名}` | 取 FlowFile 属性 |
| `${FLOW_FILE_DATA}` | 取当前 FlowFile 的完整数据内容 |
| `${ROW_DATA}` | 取当前行的完整数据内容 |
| `#{...}` | 内置参数，例如 `#{UUID}`、`#{TIMESTAMP}`、`#{NOW - 1d, yyyy-MM-dd}` |

变量值解析失败（存在未解析的动态参数）时组件会直接报错，避免把 `${access_token}` 原样写入全局变量。

## 下游引用

设置完成后，下游组件直接使用普通动态参数写法：

```text
${token}
${tenantId}
```

参数解析优先级：

```text
当前行字段 > FlowFile 属性 > 全局变量
```

因此如果上游数据或属性中已经存在同名 `token` 字段，会优先使用上游数据。建议全局变量使用不易冲突的名称，例如 `authToken`、`apiToken`。

## 在 JAVA 脚本组件中读取

`JavaScriptComponent`（JAVA脚本）的脚本源码不会做 `${变量名}` 动态替换，需要从 `context` 取出 `ExecutionContext` 主动读取：

```java
ExecutionContext executionContext = (ExecutionContext) context.get("executionContext");
Object token = executionContext == null ? null : executionContext.getGlobalVariable("token");
```

脚本中也可以通过 `executionContext.putGlobalVariable("name", value)` 写入全局变量供下游 `${name}` 引用。详见 [JavaScriptComponent 文档](JavaScriptComponent.md)。

## 使用示例：HTTP 认证后取数

```text
HttpInvoke（认证接口）
  → GlobalVariable
      token = ${access_token}
  → HttpInvoke（取数接口）
      Header: Authorization = Bearer ${token}
  → StreamJdbcOutput（写入数据库）
```

认证接口返回：

```json
{
  "code": 0,
  "access_token": "abc123",
  "expires_in": 7200
}
```

全局变量组件配置：

```json
[
  { "name": "token", "value": "${access_token}" }
]
```

下游取数接口请求头：

```json
{
  "Authorization": "Bearer ${token}"
}
```

## 注意事项

- 全局变量只存在于当前任务运行的内存中，不会持久化，也不会写入日志中的变量值。
- 全局变量组件必须位于使用方的上游数据链路中。引擎不会等待变量被设置；如果使用方在变量设置前执行，会按未解析参数处理并报错。
- 如果使用方存在多个上游分支，请确保先经过全局变量组件，或在该组件之后再汇合，避免其他分支的数据提前触发使用方。
- 变量名只能包含字母、数字、下划线、点和中划线，且不能使用保留名 `FLOW_FILE_DATA`、`ROW_DATA`。
- 上游数据为多行 JSON 数组时，默认使用第一行解析变量；需要精确取值时，建议先在上游使用 JSONPath 提取组件。
