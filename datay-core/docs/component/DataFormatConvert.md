# DataFormatConvert 数据格式转换组件配置文档

## 组件概述

`DataFormatConvert` 用于把上游的 CSV 文本 / 文本数据转换为 JSON 数组，输出 FlowFile 的数据格式统一为 `JSON_ARRAY`。

典型场景：

- `HttpListener` 接收 CSV 请求体，转换为 JSON 数组后写入数据库；
- `GenerateFlowFile` 生成 CSV 调试数据，转换为 JSON 数组后交给 `DataTransform` 处理；
- 上游 `TEXT` 中实际是 JSON 文本，直接解析为 JSON 数组。

支持的输入格式：

| 源格式 | 说明 |
| --- | --- |
| `AUTO` | 根据上游 FlowFile 的数据格式自动判断 |
| `CSV` | 读取 CSV 数据并按 CSV 规则解析 |
| `TEXT` | 优先尝试按 JSON 解析，失败后按 CSV 解析 |
| `JSON_ARRAY` | 直接透传，保留原有表元数据 |
| `JSON_OBJECT` | 包装为单元素 JSON 数组 |

输出格式固定为 `JSON_ARRAY`。

## 配置参数说明

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `.id` | String | 是 | - | 组件唯一标识符 |
| `.name` | String | 是 | - | 组件名称，固定为 `DataFormatConvert` |
| `sourceFormat` | String | 否 | `AUTO` | 源数据格式：`AUTO` / `CSV` / `TEXT` / `JSON_ARRAY` / `JSON_OBJECT` |
| `sourceField` | String | 否 | - | 从上游 JSON 记录中提取文本的字段名，例如 KafkaConsumer 的 `_value`；留空表示直接使用上游文本 |
| `recordSeparator` | String | 否 | `\n` | 记录分隔符，默认换行；支持 `\r\n`、`\n` 或单个字符（如 `~`） |
| `delimiter` | String | 否 | `,` | CSV 分隔符，支持单个字符或 `\t` 表示制表符 |
| `recordTerminator` | String | 否 | - | 可选的记录结束标记，例如 `||`；转换前会先从文本末尾移除 |
| `hasHeader` | Boolean | 否 | `true` | 是否把 CSV 首行作为字段名 |
| `columnNames` | String | 否 | - | 无表头时使用的列名，多个列名用逗号分隔；未配置的列自动命名为 `col_N` |
| `trimFields` | Boolean | 否 | `true` | 是否去除字段首尾空格 |
| `skipEmptyLines` | Boolean | 否 | `true` | 是否跳过所有字段均为空的行 |
| `inferTypes` | Boolean | 否 | `false` | 是否把数字、布尔值转换为 JSON 原生类型；默认关闭，避免编码前导零丢失 |

## CSV 解析规则

- 支持引号字段、字段内逗号、字段内换行、双引号转义（`""`）；
- 支持 `\r\n`、`\n` 或自定义记录分隔符（如 `~`）；
- 可选记录结束标记（如 `||`）会在解析前移除；
- 自动移除 UTF-8 BOM；
- 表头为空时自动使用 `column_N`；
- 表头重复时自动追加后缀，例如 `id`、`id_2`；
- 数据行列数少于表头时补空字符串，多于表头时自动扩展列名；
- 引号未闭合会抛出异常，任务按失败处理。

## 类型推断

`inferTypes=false` 时，所有 CSV 字段按字符串写入 JSON，数据保真度最高。

`inferTypes=true` 时：

- `true` / `false` 转换为布尔值；
- 整数转换为 `Long`；
- 小数、科学计数法转换为 `BigDecimal`；
- 带前导零的数字（如 `00123`）仍保持字符串，避免编码被破坏。

## 自定义记录分隔符

上游文本如果以 `~`、`||` 等非换行字符分隔记录，可设置 `recordSeparator`：

```json
{
  ".name": "DataFormatConvert",
  "sourceFormat": "TEXT",
  "recordSeparator": "~",
  "recordTerminator": "||",
  "delimiter": ";",
  "hasHeader": false
}
```

例如文本：

```text
a;b~c;d~||
```

会转换为：

```json
[
  { "col_1": "a", "col_2": "b" },
  { "col_1": "c", "col_2": "d" }
]
```

## Kafka 文本消息场景

KafkaConsumer 消费到非 JSON 文本消息时，会把消息体放在 FlowFile 的 `_value` 字段中，此时可通过 `sourceField` 提取：

```json
{
  ".name": "DataFormatConvert",
  "sourceFormat": "TEXT",
  "sourceField": "_value",
  "recordSeparator": "~",
  "recordTerminator": "||",
  "delimiter": ";",
  "hasHeader": false,
  "trimFields": true,
  "skipEmptyLines": true,
  "inferTypes": false
}
```

上游 FlowFile 示例：

```json
[
  { "_value": "152526000006;xxxx;2026-11-23 17:50:00~||" },
  { "_value": "152526000006;10000000801MN0021024A07;0021;一采区790中段东风井二氧化氮;PPm;004;2~||" }
]
```

组件会逐条提取 `_value`，按 `~` 拆分记录、按 `;` 拆分字段，将所有记录合并成一个 JSON 数组后下发。Kafka 位点状态会随 FlowFile 保留，下游写入成功后正常提交。

## 配置示例

```json
{
  ".id": "format_convert",
  ".name": "DataFormatConvert",
  "sourceFormat": "AUTO",
  "delimiter": ",",
  "hasHeader": true,
  "trimFields": true,
  "skipEmptyLines": true,
  "inferTypes": false
}
```

输入 CSV：

```csv
id,name,age
1,alice,20
2,bob,30
```

输出 JSON 数组：

```json
[
  { "id": "1", "name": "alice", "age": "20" },
  { "id": "2", "name": "bob", "age": "30" }
]
```

## 完整任务片段

```json
{
  "units": [
    {
      ".id": "source",
      ".name": "GenerateFlowFile",
      "dataFormat": "CSV",
      "inputData": "id,name\n1,alice\n2,bob\n",
      "hasHeader": true,
      "delimiter": ","
    },
    {
      ".id": "format_convert",
      ".name": "DataFormatConvert",
      "sourceFormat": "CSV",
      "delimiter": ",",
      "hasHeader": true,
      "trimFields": true,
      "skipEmptyLines": true,
      "inferTypes": false
    },
    {
      ".id": "log",
      ".name": "LogFlowFile"
    }
  ],
  "connections": [
    { "sourceId": "source", "targetId": "format_convert" },
    { "sourceId": "format_convert", "targetId": "log" }
  ]
}
```

## 注意事项

- 组件按 FlowFile 逐个转换，不做跨批次聚合；
- 转换结果会复制上游属性与状态，并重建表元数据，便于下游 JDBC 写入组件自动建表；
- 上游为 `JSON_ARRAY` 时直接透传，保留原有表元数据；
- 上游为空数据时组件跳过该 FlowFile 并记录告警。
