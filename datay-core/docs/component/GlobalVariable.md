# GlobalVariable 全局变量组件配置文档

## 组件概述

GlobalVariable（全局变量）是一个**数据处理组件**。它接收上游 FlowFile，按配置解析动态参数并写入当前任务的全局变量表，下游组件可通过 `${变量名}` 引用。

全局变量仅在当前任务运行期内有效，不写入检查点状态。

## 配置参数说明

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
|--------|------|------|--------|------|
| `.id` | String | 是 | - | 组件唯一标识符 |
| `.name` | String | 是 | - | 组件名称，固定为 `GlobalVariable` |
| `variables` | Array | 是 | - | 全局变量列表，每项包含 `name`（变量名）和 `value`（值，支持动态参数） |

配置示例：

```json
{
  ".id": "gv",
  ".name": "GlobalVariable",
  "variables": [
    { "name": "token", "value": "${access_token}" }
  ]
}
```

也兼容对象写法：

```json
{
  "variables": {
    "token": "${access_token}"
  }
}
```

## 动态参数

变量值支持：

- `${字段名}`：上游 JSON 对象字段；上游是 JSON 数组时默认取第一行
- `${attr:属性名}`：FlowFile 属性
- `${FLOW_FILE_DATA}` / `${ROW_DATA}`：当前 FlowFile / 当前行数据
- `#{...}`：内置参数，如 `#{UUID}`、`#{TIMESTAMP}`

变量值存在未解析参数时组件直接报错。

## 下游引用

下游组件直接使用 `${变量名}` 引用，例如：

```json
{
  "headers": {
    "Authorization": "Bearer ${token}"
  }
}
```

解析优先级为：当前行字段 > FlowFile 属性 > 全局变量。若上游存在同名 `token` 字段，会优先使用上游数据。

## 使用约束

- 全局变量组件应位于使用方的上游；引擎不会等待变量设置。
- 上游多行 JSON 数组默认取第一行解析变量。
- 变量名只能包含字母、数字、下划线、点和中划线，且不能使用 `FLOW_FILE_DATA`、`ROW_DATA` 等保留名。
- 变量值不会写入日志，避免 token 泄漏。
