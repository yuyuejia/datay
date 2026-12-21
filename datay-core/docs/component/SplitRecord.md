# SplitRecord 记录拆分组件

## 组件概述

`SplitRecord` 仅支持将 `JSON_ARRAY` 数据按数组元素拆分为多个 FlowFile，适合把上游 JSON 数组交给需要逐条或分批处理的下游组件（如 `LlmComponent`、`EmbeddingComponent`、`KafkaProducer`、`HttpInvoke` 等）。默认每个元素输出一个 FlowFile，也可以通过 `batchSize` 将多个元素合并为一个 FlowFile 输出。

其他数据格式（`TEXT`、`CSV`、`JSON_OBJECT`、`BINARY` 等）暂不支持拆分，原样透传给下游。

## 配置参数

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `.id` | String | 是 | - | 组件唯一标识符 |
| `.name` | String | 是 | - | 组件名称，固定为 `SplitRecord` |
| `batchSize` | Integer | 否 | `1` | 每个输出 FlowFile 包含的 JSON 数组元素数量，默认为 `1`；例如设为 `10` 时每 10 个元素合并为一个 FlowFile |

## 输出行为

- 每个输出 FlowFile 会复制上游 FlowFile 的全部属性；
- 每个输出 FlowFile 写入以下属性：
  - `_recordIndex`：当前输出 FlowFile 第一条记录在本次拆分中的序号，从 `0` 开始；
  - `_recordTotal`：本次拆分的记录总数；
  - `_recordCount`：当前输出 FlowFile 包含的记录数量；
- 可按 `batchSize` 将元素合并输出，默认 `1`，即每个元素一个 FlowFile；
- 收到上游 `_end` 结束标记时原样透传给下游；
- 上游 `JSON_ARRAY` 为空时跳过并记录日志；
- 非 `JSON_ARRAY` 数据格式原样透传并记录警告日志；
- 拆分完成后记录输出 FlowFile 数量日志。

## 使用示例

### 按元素拆分 JSON 数组

```json
{
  ".id": "split_json",
  ".name": "SplitRecord"
}
```

上游 JSON 数组：

```json
[
  { "id": 1, "name": "alice" },
  { "id": 2, "name": "bob" }
]
```

输出 2 个 FlowFile，每个 FlowFile 仍是 `JSON_ARRAY`，包含对应批次的元素，`_recordIndex` 依次为 `0`、`1`，`_recordTotal` 均为 `2`，`_recordCount` 均为 `1`。

### 按批拆分 JSON 数组

```json
{
  ".id": "split_batch",
  ".name": "SplitRecord",
  "batchSize": 10
}
```

上游包含 25 个元素的 `JSON_ARRAY` 时输出 3 个 FlowFile，分别包含 10、10、5 个元素，`_recordIndex` 依次为 `0`、`10`、`20`，`_recordTotal` 均为 `25`，`_recordCount` 依次为 `10`、`10`、`5`。

### 其他格式透传

上游为 `TEXT`、`CSV`、`JSON_OBJECT`、`BINARY` 等格式时，组件不进行拆分，直接将原 FlowFile 透传给下游，同时记录警告日志。

## 注意事项

- 仅支持 `JSON_ARRAY` 数据格式，其他格式暂不拆分；
- `batchSize` 默认为 `1`，小于 `1` 或非法配置会回退为 `1`；
- 上游 `JSON_ARRAY` 为空时会跳过并记录日志；
- 输入为空或拆分结果为空时不会输出 FlowFile，下游仍会收到上游结束标记。
