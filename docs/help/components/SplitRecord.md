# SplitRecord 记录拆分组件

## 组件概述

`SplitRecord`（展示名「记录拆分」）将一个 FlowFile 中的多条记录拆分为多个 FlowFile，适合把上游多行文本、CSV 数据或 JSON 数组交给需要逐条或分批处理的下游组件。默认每条记录输出一个 FlowFile，也可以通过「每批记录数」将多条记录合并为一个 FlowFile 输出。

支持的输入格式：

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
| `trim` | Boolean | 否 | `false` | 是否去除每条记录首尾空白 |
| `skipEmpty` | Boolean | 否 | `true` | 是否跳过空行或仅包含空白的行 |
| `batchSize` | Integer | 否 | `1` | 每个输出 FlowFile 包含的记录数量；例如设为 `10` 时每 10 条记录合并为一个 FlowFile |
| `hasHeader` | Boolean | 否 | `false` | 仅 CSV 生效：首行作为表头，不单独输出，并拼接到每个输出 FlowFile 中 |

## 输出属性

每个输出 FlowFile 会复制上游 FlowFile 的全部属性，并写入：

| 属性 | 说明 |
| --- | --- |
| `_recordIndex` | 当前输出 FlowFile 第一条记录在本次拆分中的序号，从 `0` 开始 |
| `_recordTotal` | 本次拆分的记录总数 |
| `_recordCount` | 当前输出 FlowFile 包含的记录数量 |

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

上游文本 `第一行\n第二行\n第三行` 会输出 3 个 FlowFile，每个 FlowFile 包含一行文本。

### 按批拆分文本

```json
{
  ".id": "split_batch",
  ".name": "SplitRecord",
  "batchSize": 10
}
```

上游包含 25 行文本时会输出 3 个 FlowFile，分别包含 10 行、10 行和 5 行记录；它们的 `_recordCount` 依次为 `10`、`10`、`5`，`_recordIndex` 依次为 `0`、`10`、`20`，`_recordTotal` 均为 `25`。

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

输出 2 个 FlowFile，内容分别为 `id,name\n1,alice` 和 `id,name\n2,bob`。

### 拆分 JSON 数组

上游 `JSON_ARRAY` 中的元素按 `batchSize` 合并输出为 `JSON_ARRAY` 类型的 FlowFile；默认每个元素输出为一个单元素 `JSON_ARRAY`。

### 自定义分隔符

```json
{
  ".id": "split_custom",
  ".name": "SplitRecord",
  "recordSeparator": "||"
}
```

文本 `a||b||` 会拆分为 `a`、`b` 两个 FlowFile。

## 注意事项

- 文本和 CSV 按物理行拆分，不解析 CSV 引号字段中的换行；
- 开启 `hasHeader` 时，每个输出 FlowFile 都会带上表头，表头不参与 `batchSize` 计数；
- 上游文本末尾的分隔符不会产生多余的空记录；
- `batchSize` 默认为 `1`，小于 `1` 或非法配置会回退为 `1`；
- 收到 `_end` 结束标记时会原样透传给下游；
- 输入为空或拆分结果为空时不会输出 FlowFile。
