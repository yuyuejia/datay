# SplitRecord 记录拆分组件

## 组件概述

`SplitRecord` 将一个 FlowFile 中的多条记录拆分为多个 FlowFile，适合把上游多行文本、CSV 数据或 JSON 数组交给需要逐条或分批处理的下游组件（如 `LlmComponent`、`EmbeddingComponent`、`KafkaProducer`、`HttpInvoke` 等）。默认每条记录输出一个 FlowFile，也可以通过 `batchSize` 将多条记录合并为一个 FlowFile 输出。

支持的数据格式：

| 输入格式 | 拆分方式 | 输出格式 |
| --- | --- | --- |
| `TEXT` | 按行拆分并按批合并 | `TEXT` |
| `CSV` | 按行拆分并按批合并；可保留表头 | `CSV` |
| `JSON_ARRAY` | 按元素拆分并按批合并 | `JSON_ARRAY` |
| `JSON_OBJECT` | 只有一条记录，原样透传 | 原格式 |
| `BINARY` / 其他 | 不支持按行拆分，原样透传 | 原格式 |

## 配置参数

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `.id` | String | 是 | - | 组件唯一标识符 |
| `.name` | String | 是 | - | 组件名称，固定为 `SplitRecord` |
| `recordSeparator` | String | 否 | `\n` | 记录分隔符；默认按换行拆分并兼容 `\n`、`\r\n`、`\r`，支持 `\t` 或自定义字符串（如 `~`、`||`） |
| `trim` | Boolean | 否 | `false` | 是否去除每条记录首尾空白；默认保留原始内容 |
| `skipEmpty` | Boolean | 否 | `true` | 是否跳过空行或仅包含空白的行 |
| `batchSize` | Integer | 否 | `1` | 每个输出 FlowFile 包含的记录数量，默认为 `1`；例如设为 `10` 时每 10 条记录合并为一个 FlowFile |
| `hasHeader` | Boolean | 否 | `false` | 仅 CSV 生效：首行作为表头，不单独输出，并拼接到每个输出 FlowFile 中 |

## 输出行为

- 每个输出 FlowFile 会复制上游 FlowFile 的全部属性；
- 每个输出 FlowFile 写入以下属性：
  - `_recordIndex`：当前输出 FlowFile 第一条记录在本次拆分中的序号，从 `0` 开始；
  - `_recordTotal`：本次拆分的记录总数；
  - `_recordCount`：当前输出 FlowFile 包含的记录数量；
- 可按 `batchSize` 将记录合并输出，默认 `1`，即每条记录一个 FlowFile；开启 `hasHeader` 时表头不参与 `batchSize` 计数，并保留到每个输出 FlowFile；
- 收到上游 `_end` 结束标记时原样透传给下游；
- 空数据或拆分后没有可输出记录时跳过并记录日志；
- 拆分完成后记录输出 FlowFile 数量日志。

## 使用示例

### 按行拆分文本

```json
{
  ".id": "split_1",
  ".name": "SplitRecord",
  "recordSeparator": "\\n",
  "trim": false,
  "skipEmpty": true
}
```

上游文本：

```text
第一行
第二行
第三行
```

输出 3 个 FlowFile，数据分别为 `第一行`、`第二行`、`第三行`，`_recordIndex` 依次为 `0`、`1`、`2`，`_recordTotal` 均为 `3`，`_recordCount` 均为 `1`。

### 按批拆分文本

```json
{
  ".id": "split_batch",
  ".name": "SplitRecord",
  "batchSize": 10
}
```

上游包含 25 行文本时输出 3 个 FlowFile，分别包含 10 行、10 行、5 行记录，`_recordIndex` 依次为 `0`、`10`、`20`，`_recordTotal` 均为 `25`，`_recordCount` 依次为 `10`、`10`、`5`。

### 拆分带表头的 CSV

```json
{
  ".id": "split_csv",
  ".name": "SplitRecord",
  "hasHeader": true
}
```

上游 CSV：

```csv
id,name
1,alice
2,bob
```

输出 2 个 FlowFile，内容分别为：

```csv
id,name
1,alice
```

```csv
id,name
2,bob
```

### 拆分 JSON 数组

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

输出 2 个 FlowFile，每个 FlowFile 仍是 `JSON_ARRAY`，包含对应批次的元素，方便下游按记录或分批处理。

### 自定义分隔符

上游文本以 `||` 分隔记录：

```json
{
  ".id": "split_custom",
  ".name": "SplitRecord",
  "recordSeparator": "||"
}
```

文本 `a||b||` 会拆分为 `a`、`b` 两个 FlowFile。

## 注意事项

- 文本和 CSV 按物理行拆分，不解析 CSV 引号字段中的换行；如需按 CSV 记录边界解析，请先确认上游数据格式或使用其他方式处理；
- CSV 开启 `hasHeader` 后，表头使用换行拼接到每个输出记录，便于下游 `DataFormatConvert` 解析；
- 上游文本末尾的分隔符不会产生多余的空记录；
- `batchSize` 默认为 `1`，小于 `1` 或非法配置会回退为 `1`；
- 输入为空或拆分结果为空时不会输出 FlowFile，下游仍会收到上游结束标记。
